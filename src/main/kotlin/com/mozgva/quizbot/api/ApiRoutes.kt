package com.mozgva.quizbot.api

import com.mozgva.quizbot.session.SessionManager
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val json = Json { ignoreUnknownKeys = true }

@Serializable
data class SessionResponse(
    val code: String,
    val status: String,
    val answer: String? = null   // ответ пользователя (если есть)
)

@Serializable
data class ErrorResponse(
    val error: String
)

fun Route.apiRoutes(
    sessionManager: SessionManager,
    onGameStarted: suspend (chatId: Long) -> Unit = { _ -> },
    onQuestionAsked: suspend (chatId: Long, tour: Int, question: Int) -> Unit = { _, _, _ -> },
    onAnswerReceived: suspend (chatId: Long, isCorrect: Boolean) -> Unit = { _, _ -> },
    onTourStarted: suspend (chatId: Long, tour: Int) -> Unit = { _, _ -> },
    onGameFinished: suspend (chatId: Long, score: Int, total: Int) -> Unit = { _, _, _ -> }
) {
    // ── Pairing ────────────────────────────────────────

    post("/api/session") {
        val session = sessionManager.createSession()
        call.respond(HttpStatusCode.Created, SessionResponse(session.code, session.status.name))
    }

    get("/api/session/{code}") {
        val code = call.parameters["code"] ?: ""
        val session = sessionManager.getSession(code)
        if (session == null) call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
        else {
            sessionManager.touchSession(code)  // polling тоже активность
            call.respond(SessionResponse(session.code, session.status.name))
        }
    }

    post("/api/session/{code}/start") {
        val code = call.parameters["code"] ?: ""
        if (!sessionManager.startGame(code)) {
            call.respond(HttpStatusCode.Conflict, ErrorResponse("Session not in CONNECTED state"))
            return@post
        }
        val session = sessionManager.getSession(code)!!
        session.telegramChatId?.let { onGameStarted(it) }
        call.respond(SessionResponse(code, session.status.name))
    }

    // ── Игровой цикл ───────────────────────────────────

    post("/api/session/{code}/next-question") {
        val code = call.parameters["code"] ?: ""
        val session = sessionManager.getSession(code)
        if (session == null) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
            return@post
        }
        sessionManager.awaitAnswer(code)
        val tour = call.request.queryParameters["tour"]?.toIntOrNull() ?: 1
        val qNum = call.request.queryParameters["question"]?.toIntOrNull() ?: 1
        session.telegramChatId?.let { onQuestionAsked(it, tour, qNum) }
        call.respond(SessionResponse(code, session.status.name))
    }

    post("/api/session/{code}/between") {
        val code = call.parameters["code"] ?: ""
        if (!sessionManager.betweenQuestions(code)) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
            return@post
        }
        call.respond(SessionResponse(code, "BETWEEN_QUESTIONS"))
    }

    // ── Polling ответа (ТВ проверяет, ответил ли юзер) ─

    get("/api/session/{code}/answer") {
        val code = call.parameters["code"] ?: ""
        val answer = sessionManager.fetchAnswer(code)
        val session = sessionManager.getSession(code)
        if (session == null) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
        } else {
            call.respond(SessionResponse(code, session.status.name, answer))
        }
    }

    // ── Результат ответа (ТВ сообщает боту: правильно/нет) ─

    post("/api/session/{code}/answer-result") {
        val code = call.parameters["code"] ?: ""
        val session = sessionManager.getSession(code) ?: run {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
            return@post
        }
        val correct = call.request.queryParameters["correct"]?.toBoolean() ?: false
        session.telegramChatId?.let { onAnswerReceived(it, correct) }
        call.respond(SessionResponse(code, session.status.name))
    }

    // ── Новый тур ──────────────────────────────────────

    post("/api/session/{code}/new-tour") {
        val code = call.parameters["code"] ?: ""
        val session = sessionManager.getSession(code) ?: run {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
            return@post
        }
        val tour = call.request.queryParameters["tour"]?.toIntOrNull() ?: 1
        session.telegramChatId?.let { onTourStarted(it, tour) }
        call.respond(SessionResponse(code, session.status.name))
    }

    // ── Завершение игры ────────────────────────────────

    /** Keep-alive: ТВ продлевает TTL сессии (на случай длинных пауз между вопросами) */
    post("/api/session/{code}/ping") {
        val code = call.parameters["code"] ?: ""
        if (!sessionManager.touchSession(code)) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
            return@post
        }
        call.respond(SessionResponse(code, "OK"))
    }

    post("/api/session/{code}/finish") {
        val code = call.parameters["code"] ?: ""
        if (!sessionManager.finishGame(code)) {
            call.respond(HttpStatusCode.NotFound, ErrorResponse("Session not found"))
            return@post
        }
        val score = call.request.queryParameters["score"]?.toIntOrNull() ?: 0
        val total = call.request.queryParameters["total"]?.toIntOrNull() ?: 6
        val session = sessionManager.getSession(code)!!
        session.telegramChatId?.let { onGameFinished(it, score, total) }
        call.respond(SessionResponse(code, "FINISHED"))
    }
}
