package com.mozgva.quizbot.ws

import com.mozgva.quizbot.protocol.ClientMessage
import com.mozgva.quizbot.protocol.ServerMessage
import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.session.SessionStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * TODO: эти тесты проверяют state machine валидацию через прямые вызовы SessionManager.
 * Для полного покрытия WS-пути (JSON → GameWebSocket → ServerMessage) нужен тест с
 * ktor-server-test-host + WebSocket-клиентом. Сложность: высокая.
 *
 * Техдолг #WS-TEST: добавить интеграционные тесты WS-протокола.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GameWebSocketStateMachineTest {

    private val manager = SessionManager()

    // ── create_session: можно из любого начального состояния ──

    @Test
    fun `createSession always works`() = runTest {
        val session = manager.createSession()
        assertNotNull(session)
        assertEquals(SessionStatus.WAITING, session.status)
    }

    // ── start_game: только из CONNECTED ──

    @Test
    fun `startGame works from CONNECTED`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        assertTrue(manager.startGame(s.code))
        assertEquals(SessionStatus.PLAYING, manager.getSession(s.code)?.status)
    }

    @Test
    fun `startGame fails from WAITING`() = runTest {
        val s = manager.createSession()
        assertFalse(manager.startGame(s.code))
    }

    @Test
    fun `startGame fails from PLAYING`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        assertFalse(manager.startGame(s.code)) // двойной start — нельзя
    }

    // ── next_question: из PLAYING или BETWEEN_QUESTIONS ──

    @Test
    fun `awaitAnswer works from PLAYING`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        assertTrue(manager.awaitAnswer(s.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
    }

    @Test
    fun `awaitAnswer works from BETWEEN_QUESTIONS`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, "test")
        manager.fetchAnswer(s.code)
        manager.betweenQuestions(s.code)
        // Теперь из BETWEEN_QUESTIONS
        assertTrue(manager.awaitAnswer(s.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
    }

    @Test
    fun `awaitAnswer does NOT fail from WAITING (validation on WS level)`() = runTest {
        // SessionManager.awaitAnswer не проверяет состояние — валидация в GameWebSocket
        val s = manager.createSession()
        assertTrue(manager.awaitAnswer(s.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
    }

    // ── submitAnswer: только из AWAITING_ANSWER ──

    @Test
    fun `submitAnswer fails from PLAYING`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        assertFalse(manager.submitAnswer(s.code, "test"))
    }

    @Test
    fun `submitAnswer fails when already ANSWERED`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, "test1")
        assertFalse(manager.submitAnswer(s.code, "test2")) // двойной ответ — нельзя
    }

    // ── answer_result → betweenQuestions ──

    @Test
    fun `betweenQuestions works from ANSWERED`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, "test")
        manager.fetchAnswer(s.code) // без fetch betweenQuestions не сработает
        assertTrue(manager.betweenQuestions(s.code))
        assertEquals(SessionStatus.BETWEEN_QUESTIONS, manager.getSession(s.code)?.status)
    }

    // ── finishGame: из PLAYING или BETWEEN_QUESTIONS ──

    @Test
    fun `finishGame works from PLAYING`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        assertTrue(manager.finishGame(s.code, 3, 6))
        assertEquals(SessionStatus.FINISHED, manager.getSession(s.code)?.status)
    }

    @Test
    fun `finishGame works from BETWEEN_QUESTIONS`() = runTest {
        val s = manager.createSession()
        manager.connectSession(s.code, 123L)
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, "test")
        manager.fetchAnswer(s.code)
        manager.betweenQuestions(s.code)
        assertTrue(manager.finishGame(s.code, 3, 6))
    }

    // ── Полный игровой цикл (дымовой тест) ──

    @Test
    fun `full game cycle state transitions`() = runTest {
        val s = manager.createSession()
        assertEquals(SessionStatus.WAITING, s.status)

        manager.connectSession(s.code, 123L)
        assertEquals(SessionStatus.CONNECTED, manager.getSession(s.code)?.status)

        manager.startGame(s.code)
        assertEquals(SessionStatus.PLAYING, manager.getSession(s.code)?.status)

        // Вопрос 1
        manager.awaitAnswer(s.code)
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
        manager.submitAnswer(s.code, "Paris")
        assertEquals(SessionStatus.ANSWERED, manager.getSession(s.code)?.status)
        manager.fetchAnswer(s.code)
        manager.betweenQuestions(s.code)
        assertEquals(SessionStatus.BETWEEN_QUESTIONS, manager.getSession(s.code)?.status)

        // Вопрос 2
        manager.awaitAnswer(s.code)
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
        manager.submitAnswer(s.code, "London")
        manager.fetchAnswer(s.code)
        manager.betweenQuestions(s.code)

        // Завершение
        manager.finishGame(s.code, 2, 2)
        assertEquals(SessionStatus.FINISHED, manager.getSession(s.code)?.status)
    }
}
