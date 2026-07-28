package mozgva.api

/**
 * Контракт API между Pub Quiz TV и Telegram-ботом.
 * 
 * ⚠️ ЕДИНЫЙ ИСТОЧНИК ПРАВДЫ для обоих проектов:
 *   - quiz-telegram-bot (реализация HTTP API)
 *   - pub-quiz-tv (клиент через KtorBotApi)
 * 
 * При изменении:
 *   1. Обнови этот файл
 *   2. Обнови реализацию в боте
 *   3. Обнови KtorBotApi в TV-приложении
 *   4. Запусти тесты в ОБОИХ проектах
 */

/** API для связи с Telegram-ботом */
interface BotApi {

    /** Создать сессию → 6-значный код */
    suspend fun createSession(): String

    /** Проверить статус сессии */
    suspend fun getSessionStatus(code: String): SessionStatus

    /** Начать игру */
    suspend fun startGame(code: String)

    /** Сообщить о новом вопросе */
    suspend fun nextQuestion(code: String, tour: Int, question: Int)

    /** Получить ответ юзера (null если ещё нет) */
    suspend fun getUserAnswer(code: String): String?

    /** Сообщить результат ответа */
    suspend fun answerResult(code: String, correct: Boolean)

    /** Пауза между вопросами */
    suspend fun betweenQuestions(code: String)

    /** Keep-alive: продлить TTL сессии (на случай длинных пауз) */
    suspend fun ping(code: String)

    /** Завершить игру */
    suspend fun finishGame(code: String, score: Int, total: Int)
}

/** Статус игровой сессии */
data class SessionStatus(
    val status: String,      // "WAITING" | "CONNECTED"
    val answer: String? = null
)
