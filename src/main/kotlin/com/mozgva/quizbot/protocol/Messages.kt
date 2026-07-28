package com.mozgva.quizbot.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement

/**
 * WebSocket-протокол между TV и сервером.
 *
 * Все сообщения — JSON с полем "type" + опциональными параметрами.
 * TV → Server: ClientMessage
 * Server → TV: ServerMessage
 */

// ── TV → Server ────────────────────────────────────────

@Serializable
data class ClientMessage(
    val type: String,
    val code: String? = null,
    val tour: Int? = null,
    val question: Int? = null,
    val correct: Boolean? = null,
    val score: Int? = null,
    val total: Int? = null,
    val multiplier: Int? = null
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun fromJson(text: String): ClientMessage =
            json.decodeFromString<ClientMessage>(text)
    }
}

// ── Server → TV ────────────────────────────────────────

@Serializable
data class ServerMessage(
    val type: String,
    val code: String? = null,
    val answer: String? = null,
    val status: String? = null,
    val message: String? = null,
    val score: Int? = null,
    val total: Int? = null
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun toJson(msg: ServerMessage): String =
            json.encodeToString(ServerMessage.serializer(), msg)

        fun sessionCreated(code: String) = ServerMessage("session_created", code = code)
        fun playerConnected(code: String) = ServerMessage("player_connected", code = code)
        fun answerReceived(code: String, answer: String) = ServerMessage("answer_received", code = code, answer = answer)
        fun reconnected(code: String, status: String) = ServerMessage("reconnected", code = code, status = status)
        fun sessionExpired(code: String) = ServerMessage("session_expired", code = code)
        fun playerDisconnected(code: String) = ServerMessage("player_disconnected", code = code)
        fun pong(code: String) = ServerMessage("pong", code = code)
        fun error(code: String?, message: String) = ServerMessage("error", code = code, message = message)
    }
}

// ── Внутренние типы событий (EventBus) ─────────────────

/** События игрового сервера. Слушаются GameWebSocket'ом и TelegramAdapter'ом. */
sealed class GameEvent {
    data class SessionCreated(val code: String) : GameEvent()
    data class PlayerConnected(val code: String, val chatId: Long) : GameEvent()
    data class GameStarted(val code: String) : GameEvent()
    data class QuestionAsked(val code: String, val tour: Int, val question: Int) : GameEvent()
    data class AnswerSubmitted(val code: String, val answer: String) : GameEvent()
    data class AnswerResult(val code: String, val correct: Boolean) : GameEvent()
    data class BetweenQuestions(val code: String) : GameEvent()
    data class GameFinished(val code: String, val score: Int, val total: Int) : GameEvent()
    data class SessionExpired(val code: String) : GameEvent()
    data class PlayerDisconnected(val code: String) : GameEvent()
}
