package com.mozgva.quizbot.session

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

enum class SessionStatus {
    WAITING,    // создана, ждёт ввода кода в Telegram
    CONNECTED,  // пользователь ввёл код в боте
    PLAYING,    // игра началась
    FINISHED    // игра завершена
}

data class GameSession(
    val code: String,
    var status: SessionStatus,
    var telegramChatId: Long? = null,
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

    /** Привязывает Telegram chatId к сессии — пользователь ввёл код в боте */
    suspend fun connectSession(code: String, chatId: Long): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.WAITING) return false
        session.telegramChatId = chatId
        session.status = SessionStatus.CONNECTED
        println("[Session] Сессия $code подключена к chatId=$chatId")
        true
    }

    /** Помечает игру как начатую */
    suspend fun startGame(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        if (session.status != SessionStatus.CONNECTED) return false
        session.status = SessionStatus.PLAYING
        println("[Session] Игра $code началась!")
        true
    }

    /** Помечает игру как завершённую */
    suspend fun finishGame(code: String): Boolean = mutex.withLock {
        val session = sessions[code] ?: return false
        session.status = SessionStatus.FINISHED
        println("[Session] Игра $code завершена")
        true
    }

    /** Удаляет просроченные сессии (старше ttl) */
    fun cleanupExpired(ttlSeconds: Long = 300) {
        val cutoff = Instant.now().minusSeconds(ttlSeconds)
        sessions.entries.removeIf { it.value.createdAt.isBefore(cutoff) }
    }

    private fun generateCode(): String {
        // 6 случайных цифр, первая не ноль
        val first = Random.nextInt(1, 9)
        val rest = (1..5).map { Random.nextInt(0, 9) }.joinToString("")
        return "$first$rest"
    }
}
