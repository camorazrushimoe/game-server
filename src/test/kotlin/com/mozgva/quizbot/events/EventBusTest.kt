package com.mozgva.quizbot.events

import com.mozgva.quizbot.protocol.GameEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class EventBusTest {

    // Используем Unconfined чтобы события доставлялись синхронно в runTest
    private val bus = EventBus(Dispatchers.Unconfined)

    @Test
    fun `subscriber receives emitted event`() = runTest {
        val received = mutableListOf<GameEvent>()
        bus.subscribe { received.add(it) }
        bus.emit(GameEvent.SessionCreated("123456"))
        assertEquals(1, received.size)
        assertEquals("123456", (received[0] as GameEvent.SessionCreated).code)
    }

    @Test
    fun `multiple subscribers receive same event`() = runTest {
        val received1 = mutableListOf<GameEvent>()
        val received2 = mutableListOf<GameEvent>()

        bus.subscribe { received1.add(it) }
        bus.subscribe { received2.add(it) }
        bus.emit(GameEvent.PlayerConnected("450385", 123L))

        assertEquals(1, received1.size)
        assertEquals(1, received2.size)
        assertEquals("450385", (received1[0] as GameEvent.PlayerConnected).code)
        assertEquals(123L, (received2[0] as GameEvent.PlayerConnected).chatId)
    }

    @Test
    fun `subscriber receives multiple events`() = runTest {
        val received = mutableListOf<GameEvent>()
        bus.subscribe { received.add(it) }

        bus.emit(GameEvent.SessionCreated("code1"))
        bus.emit(GameEvent.PlayerConnected("code1", 1L))
        bus.emit(GameEvent.GameStarted("code1"))

        assertEquals(3, received.size)
        assertEquals("SessionCreated", received[0]::class.simpleName)
        assertEquals("PlayerConnected", received[1]::class.simpleName)
        assertEquals("GameStarted", received[2]::class.simpleName)
    }

    @Test
    fun `late subscriber does not get past events`() = runTest {
        val received = mutableListOf<GameEvent>()

        bus.emit(GameEvent.SessionCreated("old_event"))
        bus.subscribe { received.add(it) }
        bus.emit(GameEvent.SessionCreated("new_event"))

        // Должен получить только new_event (replay=0)
        assertEquals(1, received.size)
        assertEquals("new_event", (received[0] as GameEvent.SessionCreated).code)
    }
}
