package com.mozgva.quizbot.events

import com.mozgva.quizbot.protocol.GameEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Внутренняя шина событий игрового сервера.
 *
 * GameWebSocket и TelegramAdapter подписываются на события
 * и реагируют: WS пушит на TV, Telegram отправляет сообщения юзеру.
 *
 * Использует MutableSharedFlow с replay=0 — события получают только
 * активные подписчики (новые подписчики не получают историю).
 */
object EventBus {

    private val _events = MutableSharedFlow<GameEvent>(extraBufferCapacity = 64)
    val events: SharedFlow<GameEvent> = _events.asSharedFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Отправить событие */
    fun emit(event: GameEvent) {
        scope.launch {
            _events.emit(event)
        }
    }

    /** Подписаться на события */
    fun subscribe(onEvent: suspend (GameEvent) -> Unit) {
        scope.launch {
            events.collect { event ->
                onEvent(event)
            }
        }
    }
}
