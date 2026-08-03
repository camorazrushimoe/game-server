package com.mozgva.quizbot.session

import com.mozgva.quizbot.events.EventBus
import com.mozgva.quizbot.protocol.AnswerInfo
import com.mozgva.quizbot.protocol.GameEvent
import com.mozgva.quizbot.protocol.PlayerInfo
import io.ktor.server.websocket.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Статусы игровой сессии (V3: мультиплеер):
 * WAITING           — создана, ждёт ввода кода в Telegram
 * LOBBY             — первый игрок подключился, можно подключать ещё (до 5)
 * PLAYING           — игра началась (ведущий нажал «Начать игру»)
 * AWAITING_ANSWER   — ТВ показал вопрос, ждём ответы
 * ANSWERED          — все ответили (или таймер)
 * BETWEEN_QUESTIONS — пауза между вопросами
 * FINISHED          — игра завершена
 */
enum class SessionStatus {
    WAITING,
    LOBBY,
    PLAYING,
    AWAITING_ANSWER,
    ANSWERED,
    BETWEEN_QUESTIONS,
    FINISHED
}

/** Игрок (команда) в сессии */
data class Player(
    val id: Int,
    val chatId: Long,
    val username: String,
    var teamName: String? = null,
    var score: Int = 0
) {
    fun toInfo() = PlayerInfo(id = id, username = username, teamName = teamName, score = score)
}

data class GameSession(
    val code: String,
    var status: SessionStatus,
    val players: MutableList<Player> = mutableListOf(),
    val answersReceived: MutableMap<Int, String> = mutableMapOf(),  // playerId → answer
    val createdAt: Instant = Instant.now(),
    var lastActivityAt: Instant = Instant.now(),
    var wsSession: WebSocketServerSession? = null
) {
    /** Для обратной совместимости: первый игрок = telegramChatId */
    val telegramChatId: Long?
        get() = players.firstOrNull()?.chatId

    val playerCount: Int get() = players.size

    /** Все игроки с названиями команд */
    fun allNamed(): Boolean = players.all { it.teamName != null }
}

class SessionManager {

    private val sessions = ConcurrentHashMap<String, GameSession>()
    private val mutex = Mutex()
    private var nextPlayerId = 1

    companion object {
        const val MAX_PLAYERS = 5
    }

    // ── Управление сессиями ──────────────────────────

    fun createSession(): GameSession {
        val code = generateCode()
        val session = GameSession(code = code, status = SessionStatus.WAITING)
        sessions[code] = session
        println("[Session] $code: created (V3 multiplayer)")
        EventBus.instance.emit(GameEvent.SessionCreated(code))
        return session
    }

    fun attachWebSocket(code: String, ws: WebSocketServerSession) {
        sessions[code]?.wsSession = ws
        println("[WS → TV] $code: ws attached")
    }

    fun detachWebSocket(code: String) {
        sessions[code]?.wsSession = null
        println("[WS] $code: ws detached")
    }

    fun getSession(code: String): GameSession? = sessions[code]

    fun getSessionByChatId(chatId: Long): GameSession? =
        sessions.values.find { s -> s.players.any { it.chatId == chatId } }

    fun activeSessions(): Int = sessions.size

    // ── Лобби: подключение игроков ───────────────────

    /** Добавить игрока в лобби. Возвращает player id или null. */
    suspend fun addPlayerToLobby(code: String, chatId: Long, username: String): Int? = mutex.withLock {
        val session = sessions[code] ?: return null
        if (session.status != SessionStatus.WAITING && session.status != SessionStatus.LOBBY)
            return null
        if (session.playerCount >= MAX_PLAYERS) return null
        // Не даём подключиться дважды с одного chatId
        if (session.players.any { it.chatId == chatId }) return null

        val playerId = nextPlayerId++
        session.players.add(Player(id = playerId, chatId = chatId, username = username))
        session.status = SessionStatus.LOBBY
        session.lastActivityAt = Instant.now()
        println("[Session] $code: player $playerId joined (@$username) — lobby ${session.playerCount}/$MAX_PLAYERS")
        EventBus.instance.emit(GameEvent.PlayerJoinedLobby(code, playerId, chatId, username))
        playerId
    }

    /** Установить название команды */
    suspend fun setTeamName(code: String, playerId: Int, name: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        val player = session.players.find { it.id == playerId } ?: return false
        player.teamName = name
        session.lastActivityAt = Instant.now()
        println("[Session] $code: team $playerId = «$name»")
        EventBus.instance.emit(GameEvent.TeamNameSet(code, playerId, name))
        true
    }

    // ── Игра ─────────────────────────────────────────

    /** Начать игру (закрыть лобби) */
    suspend fun startGame(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.LOBBY && session.status != SessionStatus.WAITING) return false
        // Если никого нет — переводим WAITING → LOBBY и разрешаем старт
        session.status = SessionStatus.PLAYING
        session.lastActivityAt = Instant.now()
        println("[Session] $code: → PLAYING (${session.playerCount} players)")
        EventBus.instance.emit(GameEvent.GameStarted(code))
        true
    }

    /** ТВ показывает вопрос — ждём ответы */
    suspend fun awaitAnswer(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.AWAITING_ANSWER
        session.answersReceived.clear()
        session.lastActivityAt = Instant.now()
        println("[Session] $code: → AWAITING_ANSWER (waiting for ${session.playerCount} players)")
        true
    }

    /** Игрок отправил ответ. Возвращает true если это был последний ответ. */
    suspend fun submitAnswer(code: String, playerId: Int, answer: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.AWAITING_ANSWER) return false
        if (session.players.none { it.id == playerId }) return false

        session.answersReceived[playerId] = answer
        session.lastActivityAt = Instant.now()
        println("[Session] $code: answer from $playerId = «$answer» (${session.answersReceived.size}/${session.playerCount})")
        EventBus.instance.emit(GameEvent.AnswerSubmitted(code, playerId, answer))

        // Все ответили?
        if (session.answersReceived.size >= session.playerCount) {
            session.status = SessionStatus.ANSWERED
            val answers = session.answersReceived.map { AnswerInfo(it.key, it.value) }
            println("[Session] $code: all answered! → ANSWERED")
            EventBus.instance.emit(GameEvent.AllAnswersIn(code, answers))
            true
        } else false
    }

    /** Форсировать all_answered (таймер истёк на TV) */
    suspend fun forceAllAnswered(code: String): List<AnswerInfo> = mutex.withLock {
        val session = sessions[code] ?: return emptyList()
        session.status = SessionStatus.ANSWERED
        val answers = session.answersReceived.map { AnswerInfo(it.key, it.value) }
        println("[Session] $code: forced all_answered (${answers.size}/${session.playerCount})")
        EventBus.instance.emit(GameEvent.AllAnswersIn(code, answers))
        answers
    }

    /** Переход между вопросами */
    suspend fun betweenQuestions(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status == SessionStatus.BETWEEN_QUESTIONS) return true
        session.status = SessionStatus.BETWEEN_QUESTIONS
        session.answersReceived.clear()
        session.lastActivityAt = Instant.now()
        println("[Session] $code: → BETWEEN_QUESTIONS")
        true
    }

    /** Завершить игру */
    suspend fun finishGame(code: String, score: Int = 0, total: Int = 0): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.FINISHED
        session.wsSession = null
        println("[Session] $code: → FINISHED (score=$score/$total)")
        EventBus.instance.emit(GameEvent.GameFinished(code, score, total))
        true
    }

    // ── Утилиты ──────────────────────────────────────

    suspend fun reconnectSession(code: String, ws: WebSocketServerSession): GameSession? = mutex.withLock {
        val session = sessions[code] ?: return null
        session.wsSession = ws
        session.lastActivityAt = Instant.now()
        println("[Session] $code: reconnected (status=${session.status})")
        session
    }

    fun cleanupExpired(ttlSeconds: Long = 300) {
        val cutoff = Instant.now().minusSeconds(ttlSeconds)
        val expired = sessions.entries.filter { it.value.lastActivityAt.isBefore(cutoff) }
        expired.forEach { (code, session) ->
            session.wsSession = null
            sessions.remove(code)
            EventBus.instance.emit(GameEvent.SessionExpired(code))
        }
        if (expired.isNotEmpty()) {
            println("[Session] Очистка: удалено ${expired.size} неактивных сессий (TTL ${ttlSeconds}с)")
            println("[Session] Активных сессий: ${sessions.size}")
        }
    }

    private fun generateCode(): String {
        val first = Random.nextInt(1, 9)
        val rest = (1..5).map { Random.nextInt(0, 9) }.joinToString("")
        return "$first$rest"
    }
}
