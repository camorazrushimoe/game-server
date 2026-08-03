package com.mozgva.quizbot.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.*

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

    // ── Лобби: добавление игроков ──

    @Test
    fun `addPlayerToLobby transitions WAITING to LOBBY`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")
        assertNotNull(playerId)
        assertEquals(SessionStatus.LOBBY, manager.getSession(session.code)?.status)
        assertEquals(1, manager.getSession(session.code)?.playerCount)
    }

    @Test
    fun `addPlayerToLobby fails on wrong code`() = runTest {
        assertNull(manager.addPlayerToLobby("000000", 123L, "user1"))
    }

    @Test
    fun `addPlayerToLobby supports up to MAX_PLAYERS`() = runTest {
        val session = manager.createSession()
        for (i in 1..SessionManager.MAX_PLAYERS) {
            val pid = manager.addPlayerToLobby(session.code, i.toLong(), "user$i")
            assertNotNull(pid, "player $i should join")
        }
        // 6-й — отказ
        assertNull(manager.addPlayerToLobby(session.code, 999L, "extra"))
        assertEquals(SessionManager.MAX_PLAYERS, manager.getSession(session.code)?.playerCount)
    }

    @Test
    fun `addPlayerToLobby fails if game already started`() = runTest {
        val session = manager.createSession()
        manager.addPlayerToLobby(session.code, 123L, "user1")
        manager.startGame(session.code)
        assertNull(manager.addPlayerToLobby(session.code, 456L, "user2"))
    }

    // ── Название команды ──

    @Test
    fun `setTeamName updates player name`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")!!
        assertTrue(manager.setTeamName(session.code, playerId, "Мозгвичи"))
        assertEquals("Мозгвичи", manager.getSession(session.code)?.players?.find { it.id == playerId }?.teamName)
    }

    // ── Старт игры ──

    @Test
    fun `startGame transitions LOBBY to PLAYING`() = runTest {
        val session = manager.createSession()
        manager.addPlayerToLobby(session.code, 123L, "user1")
        assertTrue(manager.startGame(session.code))
        assertEquals(SessionStatus.PLAYING, manager.getSession(session.code)?.status)
    }

    @Test
    fun `startGame fails if not LOBBY or WAITING`() = runTest {
        val session = manager.createSession()
        manager.addPlayerToLobby(session.code, 123L, "user1")
        manager.startGame(session.code) // → PLAYING
        assertFalse(manager.startGame(session.code)) // двойной start
    }

    // ── Игровой цикл ──

    @Test
    fun `awaitAnswer transitions to AWAITING_ANSWER`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")!!
        manager.startGame(session.code)
        assertTrue(manager.awaitAnswer(session.code))
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(session.code)?.status)
    }

    @Test
    fun `submitAnswer with single player transitions to ANSWERED`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")!!
        manager.startGame(session.code)
        manager.awaitAnswer(session.code)

        val allAnswered = manager.submitAnswer(session.code, playerId, "Париж")
        assertTrue(allAnswered) // единственный игрок → сразу ANSWERED
        assertEquals(SessionStatus.ANSWERED, manager.getSession(session.code)?.status)
    }

    @Test
    fun `submitAnswer with multiple players waits for all`() = runTest {
        val session = manager.createSession()
        val p1 = manager.addPlayerToLobby(session.code, 111L, "u1")!!
        val p2 = manager.addPlayerToLobby(session.code, 222L, "u2")!!
        manager.startGame(session.code)
        manager.awaitAnswer(session.code)

        // Первый отвечает
        val firstResult = manager.submitAnswer(session.code, p1, "Париж")
        assertFalse(firstResult) // ещё не все
        assertEquals(SessionStatus.AWAITING_ANSWER, manager.getSession(session.code)?.status)

        // Второй отвечает
        val secondResult = manager.submitAnswer(session.code, p2, "Лондон")
        assertTrue(secondResult) // все ответили
        assertEquals(SessionStatus.ANSWERED, manager.getSession(session.code)?.status)
    }

    @Test
    fun `submitAnswer fails if not AWAITING_ANSWER`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")!!
        manager.startGame(session.code) // PLAYING
        assertFalse(manager.submitAnswer(session.code, playerId, "test"))
    }

    @Test
    fun `submitAnswer ignores wrong playerId`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")!!
        manager.startGame(session.code)
        manager.awaitAnswer(session.code)
        assertFalse(manager.submitAnswer(session.code, 999, "test"))
    }

    // ── Завершение игры ──

    @Test
    fun `finishGame transitions to FINISHED`() = runTest {
        val session = manager.createSession()
        manager.addPlayerToLobby(session.code, 123L, "user1")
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

    // ── Between questions ──

    @Test
    fun `betweenQuestions works from ANSWERED`() = runTest {
        val session = manager.createSession()
        val playerId = manager.addPlayerToLobby(session.code, 123L, "user1")!!
        manager.startGame(session.code)
        manager.awaitAnswer(session.code)
        manager.submitAnswer(session.code, playerId, "Париж")
        assertTrue(manager.betweenQuestions(session.code))
        assertEquals(SessionStatus.BETWEEN_QUESTIONS, manager.getSession(session.code)?.status)
    }
}
