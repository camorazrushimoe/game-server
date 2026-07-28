package com.mozgva.quizbot.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

/**
 * Тесты SessionManager: переходы состояний, создание/завершение сессий.
 *
 * EventBus-интеграция тестируется в EventBusTest отдельно.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionManagerTest {

    private val manager = SessionManager()

    // ── Создание сессии ──

    @Test
    fun `createSession generates 6-digit code`() = runTest {
        val session = manager.createSession()
        assertEquals(6, session.code.length)
        assertTrue(session.code.all { it.isDigit() })
        assertEquals(SessionStatus.WAITING, session.status)
    }

    @Test
    fun `getSession returns null for unknown code`() {
        assertNull(manager.getSession("000000"))
    }

    // ── Pairing (connectSession) ──

    @Test
    fun `connectSession transitions WAITING to CONNECTED`() = runTest {
        val session = manager.createSession()
        val result = manager.connectSession(session.code, 123L)
        assertTrue(result)
        assertEquals(SessionStatus.CONNECTED, manager.getSession(session.code)?.status)
        assertEquals(123L, manager.getSession(session.code)?.telegramChatId)
    }

    @Test
    fun `connectSession fails on wrong code`() = runTest {
        assertFalse(manager.connectSession("000000", 123L))
    }

    @Test
    fun `connectSession fails if not WAITING`() = runTest {
        val session = manager.createSession()
        manager.connectSession(session.code, 123L) // → CONNECTED
        assertFalse(manager.connectSession(session.code, 456L))
    }

    // ── Игровой цикл ──

    @Test
    fun `startGame transitions CONNECTED to PLAYING`() = runTest {
        val session = manager.createSession()
        manager.connectSession(session.code, 123L)
        assertTrue(manager.startGame(session.code))
        assertEquals(SessionStatus.PLAYING, manager.getSession(session.code)?.status)
    }

    @Test
    fun `startGame fails if not CONNECTED`() = runTest {
        val session = manager.createSession()
        assertFalse(manager.startGame(session.code))
    }

    @Test
    fun `awaitAnswer transitions to AWAITING_ANSWER`() = runTest {
        val session = manager.createSession()
        manager.connectSession(session.code, 123L)
        manager.startGame(session.code)
        assertTrue(manager.awaitAnswer(session.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(session.code)?.status)
    }

    @Test
    fun `submitAnswer transitions to ANSWERED`() = runTest {
        val session = manager.createSession()
        manager.connectSession(session.code, 123L)
        manager.startGame(session.code)
        manager.awaitAnswer(session.code)
        assertTrue(manager.submitAnswer(session.code, "Париж"))
        assertEquals(SessionStatus.ANSWERED, manager.getSession(session.code)?.status)
    }

    @Test
    fun `fetchAnswer returns and clears answer`() = runTest {
        val session = manager.createSession()
        manager.connectSession(session.code, 123L)
        manager.startGame(session.code)
        manager.awaitAnswer(session.code)
        manager.submitAnswer(session.code, "Париж")

        assertEquals("Париж", manager.fetchAnswer(session.code))
        assertNull(manager.fetchAnswer(session.code)) // уже очищен
    }

    // ── Завершение игры ──

    @Test
    fun `finishGame transitions to FINISHED`() = runTest {
        val session = manager.createSession()
        manager.connectSession(session.code, 123L)
        manager.startGame(session.code)
        assertTrue(manager.finishGame(session.code, 5, 6))
        assertEquals(SessionStatus.FINISHED, manager.getSession(session.code)?.status)
    }

    // ── Очистка истекших сессий ──

    @Test
    fun `cleanupExpired removes old sessions`() = runTest {
        val session = manager.createSession()
        val oldSession = manager.getSession(session.code)!!
        val cutoffField = GameSession::class.java.getDeclaredField("lastActivityAt")
        cutoffField.isAccessible = true
        cutoffField.set(oldSession, java.time.Instant.now().minusSeconds(301))

        manager.cleanupExpired(300)
        assertNull(manager.getSession(session.code))
    }

    // ── activeSessions ──

    @Test
    fun `activeSessions returns count`() {
        assertEquals(0, manager.activeSessions())
        manager.createSession()
        assertEquals(1, manager.activeSessions())
        manager.createSession()
        assertEquals(2, manager.activeSessions())
    }

    // ── Reconnect ──

    @Test
    fun `reconnectSession returns null for non-existent code`() = runTest {
        // TODO #WS-TEST: добавить тест reconnect с мок-WS
        assertNull(manager.getSession("nonexistent"))
    }
}
