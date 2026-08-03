package com.mozgva.quizbot.ws

import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.session.SessionStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * Тесты стейт-машины SessionManager (V3: мультиплеер).
 *
 * TODO #WS-TEST: добавить интеграционные тесты WS-протокола
 * с ktor-server-test-host + WebSocket-клиентом.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class GameWebSocketStateMachineTest {

    private val manager = SessionManager()

    // ── create_session ──

    @Test
    fun `createSession always works`() = runTest {
        val session = manager.createSession()
        assertNotNull(session)
        assertEquals(SessionStatus.WAITING, session.status)
    }

    // ── start_game: из LOBBY или WAITING ──

    @Test
    fun `startGame works from LOBBY`() = runTest {
        val s = manager.createSession()
        manager.addPlayerToLobby(s.code, 123L, "user1")
        assertTrue(manager.startGame(s.code))
        assertEquals(SessionStatus.PLAYING, manager.getSession(s.code)?.status)
    }

    @Test
    fun `startGame fails from PLAYING`() = runTest {
        val s = manager.createSession()
        manager.addPlayerToLobby(s.code, 123L, "user1")
        manager.startGame(s.code)
        assertFalse(manager.startGame(s.code))
    }

    // ── awaitAnswer: из PLAYING или BETWEEN_QUESTIONS ──

    @Test
    fun `awaitAnswer works from PLAYING`() = runTest {
        val s = manager.createSession()
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        manager.startGame(s.code)
        assertTrue(manager.awaitAnswer(s.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
    }

    @Test
    fun `awaitAnswer works from BETWEEN_QUESTIONS`() = runTest {
        val s = manager.createSession()
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, pid, "test")
        manager.betweenQuestions(s.code)
        assertTrue(manager.awaitAnswer(s.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
    }

    // ── submitAnswer ──

    @Test
    fun `submitAnswer fails from PLAYING`() = runTest {
        val s = manager.createSession()
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        manager.startGame(s.code)
        assertFalse(manager.submitAnswer(s.code, pid, "test"))
    }

    @Test
    fun `submitAnswer fails when already ANSWERED`() = runTest {
        val s = manager.createSession()
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, pid, "test1")
        assertFalse(manager.submitAnswer(s.code, pid, "test2"))
    }

    // ── betweenQuestions ──

    @Test
    fun `betweenQuestions works from ANSWERED`() = runTest {
        val s = manager.createSession()
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, pid, "test")
        assertTrue(manager.betweenQuestions(s.code))
        assertEquals(SessionStatus.BETWEEN_QUESTIONS, manager.getSession(s.code)?.status)
    }

    // ── finishGame ──

    @Test
    fun `finishGame works from PLAYING`() = runTest {
        val s = manager.createSession()
        manager.addPlayerToLobby(s.code, 123L, "user1")
        manager.startGame(s.code)
        assertTrue(manager.finishGame(s.code, 3, 6))
        assertEquals(SessionStatus.FINISHED, manager.getSession(s.code)?.status)
    }

    @Test
    fun `finishGame works from BETWEEN_QUESTIONS`() = runTest {
        val s = manager.createSession()
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, pid, "test")
        manager.betweenQuestions(s.code)
        assertTrue(manager.finishGame(s.code, 3, 6))
    }

    // ── Полный игровой цикл (дымовой тест) ──

    @Test
    fun `full game cycle state transitions`() = runTest {
        val s = manager.createSession()
        assertEquals(SessionStatus.WAITING, s.status)

        // Подключаемся
        val pid = manager.addPlayerToLobby(s.code, 123L, "user1")!!
        assertEquals(SessionStatus.LOBBY, manager.getSession(s.code)?.status)

        // Название команды
        manager.setTeamName(s.code, pid, "Мозгвичи")

        // Старт
        manager.startGame(s.code)
        assertEquals(SessionStatus.PLAYING, manager.getSession(s.code)?.status)

        // Вопрос 1
        manager.awaitAnswer(s.code)
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
        manager.submitAnswer(s.code, pid, "Paris")
        assertEquals(SessionStatus.ANSWERED, manager.getSession(s.code)?.status)
        manager.betweenQuestions(s.code)
        assertEquals(SessionStatus.BETWEEN_QUESTIONS, manager.getSession(s.code)?.status)

        // Вопрос 2
        manager.awaitAnswer(s.code)
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)
        manager.submitAnswer(s.code, pid, "London")
        manager.betweenQuestions(s.code)

        // Завершение
        manager.finishGame(s.code, 2, 2)
        assertEquals(SessionStatus.FINISHED, manager.getSession(s.code)?.status)
    }

    // ── Мультиплеер: ответы от нескольких игроков ──

    @Test
    fun `multiplayer waits for all players`() = runTest {
        val s = manager.createSession()
        val p1 = manager.addPlayerToLobby(s.code, 111L, "u1")!!
        val p2 = manager.addPlayerToLobby(s.code, 222L, "u2")!!
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)

        assertFalse(manager.submitAnswer(s.code, p1, "ans1"))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(s.code)?.status)

        assertTrue(manager.submitAnswer(s.code, p2, "ans2"))
        assertEquals(SessionStatus.ANSWERED, manager.getSession(s.code)?.status)
    }

    // ── forceAllAnswered ──

    @Test
    fun `forceAllAnswered returns partial answers`() = runTest {
        val s = manager.createSession()
        val p1 = manager.addPlayerToLobby(s.code, 111L, "u1")!!
        manager.addPlayerToLobby(s.code, 222L, "u2")
        manager.startGame(s.code)
        manager.awaitAnswer(s.code)
        manager.submitAnswer(s.code, p1, "only one")

        val answers = manager.forceAllAnswered(s.code)
        assertEquals(1, answers.size)
        assertEquals(SessionStatus.ANSWERED, manager.getSession(s.code)?.status)
    }
}
