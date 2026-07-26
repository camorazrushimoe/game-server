package com.mozgva.quizbot.api

import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.session.SessionStatus
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true }

@Serializable
data class SessionResponse(
    val code: String,
    val status: String
)

@Serializable
data class ErrorResponse(
    val error: String
)

fun Route.apiRoutes(
    sessionManager: SessionManager,
    onGameStarted: suspend (chatId: Long) -> Unit = {}
) {
    // Создать новую сессию → возвращает 6-значный код
    post("/api/session") {
        val session = sessionManager.createSession()
        call.respond(HttpStatusCode.Created, SessionResponse(session.code, session.status.name))
    }

    // Проверить статус сессии (polling с ТВ)
    get("/api/session/{code}") {
        val code = call.parameters["code"] ?: ""
        val session = sessionManager.getSession(code)

        if (session == null) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
        } else {
            call.respond(SessionResponse(session.code, session.status.name))
        }
    }

    // Начать игру (после того как соединились и нажали ОК)
    post("/api/session/{code}/start") {
        val code = call.parameters["code"] ?: ""

        if (!sessionManager.startGame(code)) {
            call.respond(
                HttpStatusCode.Conflict,
                ErrorResponse("Session not in CONNECTED state")
            )
            return@post
        }

        val session = sessionManager.getSession(code)!!
        val chatId = session.telegramChatId

        // Отправляем сообщение в Telegram: игра началась
        if (chatId != null) {
            onGameStarted(chatId)
        }

        call.respond(SessionResponse(code, session.status.name))
    }
}
