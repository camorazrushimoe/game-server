package com.mozgva.quizbot.session

import com.mozgva.quizbot.events.EventBus
import com.mozgva.quizbot.protocol.GameEvent
import io.ktor.server.websocket.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

/**
 * Статусы игровой сессии:
 * WAITING           — создана, ждёт ввода кода в Telegram
 * CONNECTED         — пользователь ввёл код
 * PLAYING           — игра идёт (начальный статус после старта)
 * AWAITING_ANSWER   — ТВ показал вопрос, ждём ответ в Telegram
 * ANSWERED          — пользователь ответил, ТВ ещё не показал результат
 * BETWEEN_QUESTIONS — между вопросами, ответы не принимаются
 * FINISHED          — игра завершена
 */
enum class SessionStatus {
    WAITING,
    CONNECTED,
    PLAYING,
    AWAITING_ANSWER,
    ANSWERED,
    BETWEEN_QUESTIONS,
    FINISHED
}

data class GameSession(
    val code: String,
    var status: SessionStatus,
    var telegramChatId: Long? = null,
    var lastAnswer: String? = null,
    val createdAt: Instant = Instant.now(),
    var lastActivityAt: Instant = Instant.now(),  // обновляется при каждом взаимодействии с ТВ
    var wsSession: WebSocketServerSession? = null        // WebSocket-соединение TV (V2)
)

class SessionManager {

    private val sessions = ConcurrentHashMap<String, GameSession>()
    private val mutex = Mutex()

    /** Создаёт новую сессию с 6-значным кодом */
    fun createSession(): GameSession {
        val code = generateCode()
        val session = GameSession(code = code, status = SessionStatus.WAITING)
        sessions[code] = session
        println("[Session] $code: created")
        EventBus.instance.emit(GameEvent.SessionCreated(code))
        return session
    }

    /** Привязать WebSocket к сессии (TV подключился) */
    fun attachWebSocket(code: String, ws: WebSocketServerSession) {
        sessions[code]?.wsSession = ws
        println("[WS → TV] $code: ws attached")
    }

    /** Отвязать WebSocket от сессии (TV отключился) */
    fun detachWebSocket(code: String) {
        sessions[code]?.wsSession = null
        println("[WS] $code: ws detached")
    }

    /** Находит сессию по коду */
    fun getSession(code: String): GameSession? = sessions[code]

    /** Находит сессию по chatId (для проверки статуса в боте) */
    fun getSessionByChatId(chatId: Long): GameSession? =
        sessions.values.find { it.telegramChatId == chatId }

    /** Обновляет lastActivityAt — сессия активна, не удаляем */
    private fun touch(code: String) {
        sessions[code]?.lastActivityAt = Instant.now()
    }

    /** Привязывает Telegram chatId к сессии. Старая сессия с тем же chatId — отвязывается. */
    suspend fun connectSession(code: String, chatId: Long): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.WAITING) return false

        // Отвязываем старую сессию этого же chatId (если есть)
        sessions.values
            .filter { it.telegramChatId == chatId && it.code != code }
            .forEach {
                it.telegramChatId = null
                it.status = SessionStatus.FINISHED
                println("[Session] Старая сессия ${it.code} отвязана от chatId=$chatId")
            }

        session.telegramChatId = chatId
        session.status = SessionStatus.CONNECTED
        session.lastActivityAt = Instant.now()
        println("[Session] $code: WAITING → CONNECTED (chatId=$chatId)")
        EventBus.instance.emit(GameEvent.PlayerConnected(code, chatId))
        true
    }

    /** Помечает игру как начатую (ТВ нажал ОК после pairing) */
    suspend fun startGame(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.CONNECTED) return false
        session.status = SessionStatus.PLAYING
        session.lastActivityAt = Instant.now()
        println("[Session] $code: CONNECTED → PLAYING")
        EventBus.instance.emit(GameEvent.GameStarted(code))
        true
    }

    /** ТВ показывает новый вопрос → бот ждёт ответ */
    suspend fun awaitAnswer(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.AWAITING_ANSWER
        session.lastAnswer = null
        session.lastActivityAt = Instant.now()
        println("[Session] $code: → AWAITING_ANSWER")
        true
    }

    /** Пользователь отправил ответ в Telegram */
    suspend fun submitAnswer(code: String, answer: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.AWAITING_ANSWER) return false
        session.lastAnswer = answer
        session.status = SessionStatus.ANSWERED
        session.lastActivityAt = Instant.now()
        println("[Session] $code: ответ «$answer»")
        EventBus.instance.emit(GameEvent.AnswerSubmitted(code, answer))
        true
    }

    /** Получить ответ и очистить (вызывается из API polling) */
    suspend fun fetchAnswer(code: String): String? = mutex.withLock {
        val session = sessions[code] ?: return null
        if (session.status != SessionStatus.ANSWERED) return null
        val answer = session.lastAnswer
        session.lastAnswer = null
        session.lastActivityAt = Instant.now()
        return answer
    }

    /** ТВ перешёл в режим «между вопросами» */
    suspend fun betweenQuestions(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status == SessionStatus.BETWEEN_QUESTIONS) {
            // Уже между вопросами — дубликат, игнорируем
            return true
        }
        session.status = SessionStatus.BETWEEN_QUESTIONS
        session.lastAnswer = null
        session.lastActivityAt = Instant.now()
        println("[Session] $code: → BETWEEN_QUESTIONS (was ${session.status})")
        EventBus.instance.emit(GameEvent.BetweenQuestions(code))
        true
    }

    /** Проверка статуса сессии (polling) — тоже активность */
    suspend fun touchSession(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.lastActivityAt = Instant.now()
        true
    }

    /** Игра завершена */
    suspend fun finishGame(code: String, score: Int = 0, total: Int = 0): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.FINISHED
        session.telegramChatId = null
        session.wsSession = null
        println("[Session] $code: → FINISHED (score=$score/$total)")
        EventBus.instance.emit(GameEvent.GameFinished(code, score, total))
        true
    }

    /** Reconnect: восстановить WS-соединение для существующей сессии */
    suspend fun reconnectSession(code: String, ws: WebSocketServerSession): GameSession? = mutex.withLock {
        val session = sessions[code] ?: return null
        session.wsSession = ws
        session.lastActivityAt = Instant.now()
        println("[Session] $code: reconnected (status=${session.status})")
        session
    }

    /** Удаляет сессии без активности дольше ttlSeconds */
    fun cleanupExpired(ttlSeconds: Long = 300) {
        val cutoff = Instant.now().minusSeconds(ttlSeconds)
        val before = sessions.size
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

    /** Количество активных сессий (для health check) */
    fun activeSessions(): Int = sessions.size

    private fun generateCode(): String {
        val first = Random.nextInt(1, 9)
        val rest = (1..5).map { Random.nextInt(0, 9) }.joinToString("")
        return "$first$rest"
    }
}
