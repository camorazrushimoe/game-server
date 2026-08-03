package com.mozgva.quizbot.protocol

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * WebSocket-протокол между TV и сервером (V3: мультиплеер до 5 команд).
 *
 * Все сообщения — JSON с полем "type" + опциональными параметрами.
 */

// ── Модель игрока ──────────────────────────────────────

@Serializable
data class PlayerInfo(
    val id: Int,
    val username: String? = null,
    val teamName: String? = null,
    val score: Int = 0
)

@Serializable
data class AnswerInfo(
    val playerId: Int,
    val answer: String? = null
)

@Serializable
data class AnswerResultInfo(
    val playerId: Int,
    val correct: Boolean,
    val multiplier: Int = 1,
    val scoreDelta: Int = 0
)

@Serializable
data class BetInfo(
    val playerId: Int,
    val multiplier: Int
)

// ── TV → Server ────────────────────────────────────────

@Serializable
data class ClientMessage(
    val type: String,
    val code: String? = null,
    val tour: Int? = null,
    val question: Int? = null,
    // Одиночные (обратная совместимость / соло-игра)
    val correct: Boolean? = null,
    val score: Int? = null,
    val total: Int? = null,
    val multiplier: Int? = null,
    // Мультиплеер
    val playerId: Int? = null,
    val results: List<AnswerResultInfo>? = null,
    val bets: List<BetInfo>? = null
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
    val status: String? = null,
    val message: String? = null,
    // Одиночный игрок (обратная совместимость)
    val answer: String? = null,
    val score: Int? = null,
    val total: Int? = null,
    // Мультиплеер
    val playerId: Int? = null,
    val username: String? = null,
    val teamName: String? = null,
    val players: List<PlayerInfo>? = null,
    val answers: List<AnswerInfo>? = null,
    val results: List<AnswerResultInfo>? = null
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }

        fun toJson(msg: ServerMessage): String =
            json.encodeToString(ServerMessage.serializer(), msg)

        // ── Фабрики сообщений ──

        fun sessionCreated(code: String) =
            ServerMessage("session_created", code = code)

        fun playerConnected(code: String) =
            ServerMessage("player_connected", code = code)

        fun playerJoined(code: String, playerId: Int, username: String?, teamName: String?) =
            ServerMessage("player_joined", code = code, playerId = playerId,
                username = username, teamName = teamName)

        fun teamNameSet(code: String, playerId: Int, teamName: String) =
            ServerMessage("team_name_set", code = code, playerId = playerId, teamName = teamName)

        fun lobbyUpdate(code: String, players: List<PlayerInfo>) =
            ServerMessage("lobby_update", code = code, players = players)

        fun answerReceivedSingle(code: String, answer: String) =
            ServerMessage("answer_received", code = code, answer = answer)

        fun answerReceivedMulti(code: String, playerId: Int, teamName: String, answer: String) =
            ServerMessage("answer_received", code = code, playerId = playerId,
                teamName = teamName, answer = answer)

        fun allAnswered(code: String, answers: List<AnswerInfo>) =
            ServerMessage("all_answered", code = code, answers = answers)

        fun reconnected(code: String, status: String) =
            ServerMessage("reconnected", code = code, status = status)

        fun sessionExpired(code: String) =
            ServerMessage("session_expired", code = code)

        fun playerDisconnected(code: String) =
            ServerMessage("player_disconnected", code = code)

        fun pong(code: String) =
            ServerMessage("pong", code = code)

        fun error(code: String?, message: String) =
            ServerMessage("error", code = code, message = message)
    }
}

// ── Внутренние события (EventBus) ──────────────────────

sealed class GameEvent {
    data class SessionCreated(val code: String) : GameEvent()
    data class PlayerConnected(val code: String, val chatId: Long) : GameEvent()
    data class PlayerJoinedLobby(val code: String, val playerId: Int, val chatId: Long, val username: String) : GameEvent()
    data class TeamNameSet(val code: String, val playerId: Int, val teamName: String) : GameEvent()
    data class GameStarted(val code: String) : GameEvent()
    data class QuestionAsked(val code: String, val tour: Int, val question: Int) : GameEvent()
    data class AnswerSubmitted(val code: String, val playerId: Int, val answer: String) : GameEvent()
    data class AllAnswersIn(val code: String, val answers: List<AnswerInfo>) : GameEvent()
    data class AnswerResult(val code: String, val playerId: Int, val correct: Boolean) : GameEvent()
    data class GameFinished(val code: String, val score: Int, val total: Int) : GameEvent()
    data class SessionExpired(val code: String) : GameEvent()
    data class PlayerDisconnected(val code: String) : GameEvent()
}
