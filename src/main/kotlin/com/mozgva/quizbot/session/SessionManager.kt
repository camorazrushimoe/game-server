package com.mozgva.quizbot.session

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
    var lastAnswer: String? = null,     // последний ответ пользователя
    val createdAt: Instant = Instant.now()
)

class SessionManager {

    private val sessions = ConcurrentHashMap<String, GameSession>()
    private val mutex = Mutex()

    /** Создаёт новую сессию с 6-значным кодом */
    fun createSession(): GameSession {
        val code = generateCode()
        val session = GameSession(code = code, status = SessionStatus.WAITING)
        sessions[code] = session
        println("[Session] Создана сессия: $code")
        return session
    }

    /** Находит сессию по коду */
    fun getSession(code: String): GameSession? = sessions[code]

    /** Находит сессию по chatId (для проверки статуса в боте) */
    fun getSessionByChatId(chatId: Long): GameSession? =
        sessions.values.find { it.telegramChatId == chatId }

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
        println("[Session] Сессия $code подключена к chatId=$chatId")
        true
    }

    /** Помечает игру как начатую (ТВ нажал ОК после pairing) */
    suspend fun startGame(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.CONNECTED) return false
        session.status = SessionStatus.PLAYING
        println("[Session] Игра $code началась!")
        true
    }

    /** ТВ показывает новый вопрос → бот ждёт ответ */
    suspend fun awaitAnswer(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.AWAITING_ANSWER
        session.lastAnswer = null
        println("[Session] $code: ждём ответ...")
        true
    }

    /** Пользователь отправил ответ в Telegram */
    suspend fun submitAnswer(code: String, answer: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.AWAITING_ANSWER) return false
        session.lastAnswer = answer
        session.status = SessionStatus.ANSWERED
        println("[Session] $code: получен ответ «$answer»")
        true
    }

    /** Получить ответ и очистить (вызывается из API polling) */
    suspend fun fetchAnswer(code: String): String? = mutex.withLock {
        val session = sessions[code] ?: return null
        if (session.status != SessionStatus.ANSWERED) return null
        val answer = session.lastAnswer
        session.lastAnswer = null
        return answer
    }

    /** ТВ перешёл в режим «между вопросами» */
    suspend fun betweenQuestions(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.BETWEEN_QUESTIONS
        session.lastAnswer = null
        println("[Session] $code: между вопросами")
        true
    }

    /** Игра завершена */
    suspend fun finishGame(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.FINISHED
        session.telegramChatId = null  // отвязываем чат, чтобы бот принимал новые коды
        println("[Session] Игра $code завершена, чат отвязан")
        true
    }

    /** Удаляет просроченные сессии */
    fun cleanupExpired(ttlSeconds: Long = 300) {
        val cutoff = Instant.now().minusSeconds(ttlSeconds)
        sessions.entries.removeIf { it.value.createdAt.isBefore(cutoff) }
    }

    private fun generateCode(): String {
        val first = Random.nextInt(1, 9)
        val rest = (1..5).map { Random.nextInt(0, 9) }.joinToString("")
        return "$first$rest"
    }
}
