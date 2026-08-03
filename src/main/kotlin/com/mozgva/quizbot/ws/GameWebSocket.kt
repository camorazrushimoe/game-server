package com.mozgva.quizbot.ws

import com.mozgva.quizbot.events.EventBus
import com.mozgva.quizbot.protocol.ClientMessage
import com.mozgva.quizbot.protocol.GameEvent
import com.mozgva.quizbot.protocol.ServerMessage
import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.session.SessionStatus
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ClosedReceiveChannelException

/**
 * WebSocket-обработчик для TV-клиента.
 *
 * Один WebSocket на всю игровую сессию.
 * Принимает ClientMessage, валидирует state machine, вызывает SessionManager,
 * и пушит ServerMessage обратно через тот же сокет.
 */
fun Route.gameWebSocket(sessionManager: SessionManager) {
    webSocket("/ws") {

        var currentCode: String? = null

        // Подписываемся на события игрового сервера (player_connected, answer_received, ...)
        val eventJob = launch {
            EventBus.instance.events.collect { event ->
                when (event) {
                    is GameEvent.PlayerConnected -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.playerConnected(event.code))
                    }
                    is GameEvent.AnswerSubmitted -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.answerReceived(event.code, event.answer))
                    }
                    is GameEvent.SessionExpired -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.sessionExpired(event.code))
                    }
                    is GameEvent.PlayerDisconnected -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.playerDisconnected(event.code))
                    }
                    else -> { /* остальные события не для WS */ }
                }
            }
        }

        try {
            println("[WS] ← connected")
            for (frame in incoming) {
                if (frame !is Frame.Text) continue

                val text = frame.readText()
                val msg = try {
                    ClientMessage.fromJson(text)
                } catch (e: Exception) {
                    sendToTv(ServerMessage.error(null, "Invalid JSON: ${e.message}"))
                    continue
                }

                println("[WS ← TV] ${msg.type} code=${msg.code}")

                try {
                    when (msg.type) {
                        "create_session" -> handleCreateSession(sessionManager) { currentCode = it }
                        "reconnect" -> handleReconnect(msg, sessionManager) { currentCode = it }
                        "start_game" -> handleStartGame(msg, sessionManager)
                        "next_question" -> handleNextQuestion(msg, sessionManager)
                        "answer_result" -> handleAnswerResult(msg, sessionManager)
                        "finish_game" -> handleFinishGame(msg, sessionManager)
                        "ping" -> sendToTv(ServerMessage.pong(msg.code ?: currentCode ?: ""))
                        else -> sendToTv(ServerMessage.error(currentCode, "Unknown message type: ${msg.type}"))
                    }
                } catch (e: InvalidStateException) {
                    sendToTv(ServerMessage.error(currentCode, e.message ?: "Invalid state"))
                } catch (e: Exception) {
                    println("[WS] Error handling ${msg.type}: ${e.message}")
                    sendToTv(ServerMessage.error(currentCode, "Internal error: ${e.message}"))
                }
            }
        } catch (e: ClosedReceiveChannelException) {
            println("[WS] → disconnected (client closed)")
        } catch (e: Exception) {
            println("[WS] → error: ${e.message}")
        } finally {
            eventJob.cancel()
            currentCode?.let { sessionManager.detachWebSocket(it) }
            println("[WS] connection closed, code=$currentCode")
        }
    }
}

// ── Обработчики сообщений (extension на WebSocketServerSession) ──

private suspend fun WebSocketServerSession.handleCreateSession(
    sessionManager: SessionManager,
    setCode: (String) -> Unit
) {
    val session = sessionManager.createSession()
    sessionManager.attachWebSocket(session.code, this)
    setCode(session.code)
    sendToTv(ServerMessage.sessionCreated(session.code))
}

private suspend fun WebSocketServerSession.handleReconnect(
    msg: ClientMessage,
    sessionManager: SessionManager,
    setCode: (String) -> Unit
) {
    val code = msg.code ?: run {
        sendToTv(ServerMessage.error(null, "Missing 'code' for reconnect"))
        return
    }
    val session = sessionManager.reconnectSession(code, this)
    if (session == null) {
        sendToTv(ServerMessage.error(code, "Session not found"))
        return
    }
    setCode(code)
    sendToTv(ServerMessage.reconnected(code, session.status.name))

    // Если ответ уже получен (пока TV переподключался) — сразу пушим
    if (session.status == SessionStatus.ANSWERED && session.lastAnswer != null) {
        sendToTv(ServerMessage.answerReceived(code, session.lastAnswer!!))
    }
}

private suspend fun WebSocketServerSession.handleStartGame(
    msg: ClientMessage,
    sessionManager: SessionManager
) {
    val code = msg.code ?: throw InvalidStateException("Missing 'code'")
    val session = sessionManager.getSession(code)
        ?: throw InvalidStateException("Session not found")
    if (session.status != SessionStatus.CONNECTED) {
        throw InvalidStateException(
            "Invalid state for 'start_game': expected CONNECTED, got ${session.status}"
        )
    }
    sessionManager.startGame(code)
}

private suspend fun WebSocketServerSession.handleNextQuestion(
    msg: ClientMessage,
    sessionManager: SessionManager
) {
    val code = msg.code ?: throw InvalidStateException("Missing 'code'")
    val session = sessionManager.getSession(code)
        ?: throw InvalidStateException("Session not found")
    if (session.status != SessionStatus.PLAYING 
        && session.status != SessionStatus.BETWEEN_QUESTIONS
        && session.status != SessionStatus.ANSWERED) {  // ← принимаем если answer_result запоздал
        throw InvalidStateException(
            "Invalid state for 'next_question': expected PLAYING/BETWEEN_QUESTIONS/ANSWERED, got ${session.status}"
        )
    }
    if (session.status == SessionStatus.ANSWERED) {
        println("[WS] ⚠️ next_question при ANSWERED — форсируем BETWEEN_QUESTIONS перед AWAITING_ANSWER")
        sessionManager.betweenQuestions(code)
    }
    val tour = msg.tour ?: 1
    val question = msg.question ?: 1
    sessionManager.awaitAnswer(code)
    EventBus.instance.emit(GameEvent.QuestionAsked(code, tour, question))
}

private suspend fun WebSocketServerSession.handleAnswerResult(
    msg: ClientMessage,
    sessionManager: SessionManager
) {
    val code = msg.code ?: throw InvalidStateException("Missing 'code'")
    val session = sessionManager.getSession(code)
        ?: throw InvalidStateException("Session not found")
    
    val correct = msg.correct ?: false
    
    when (session.status) {
        SessionStatus.ANSWERED -> {
            // Нормальный путь
            sessionManager.betweenQuestions(code)
            EventBus.instance.emit(GameEvent.AnswerResult(code, correct))
        }
        SessionStatus.AWAITING_ANSWER -> {
            // Рассинхрон: answer_result пришёл, а submitAnswer — нет (или не завершился)
            // Принимаем результат и идём дальше
            println("[WS] ⚠️ answer_result при AWAITING_ANSWER — форсируем переход")
            sessionManager.betweenQuestions(code)
            EventBus.instance.emit(GameEvent.AnswerResult(code, correct))
        }
        SessionStatus.BETWEEN_QUESTIONS -> {
            // Уже в BETWEEN_QUESTIONS — дубликат answer_result, игнорируем
            println("[WS] ⚠️ answer_result при BETWEEN_QUESTIONS — игнорируем (дубликат)")
        }
        else -> {
            throw InvalidStateException(
                "Invalid state for 'answer_result': expected ANSWERED/AWAITING_ANSWER/BETWEEN_QUESTIONS, got ${session.status}"
            )
        }
    }
}

private suspend fun WebSocketServerSession.handleFinishGame(
    msg: ClientMessage,
    sessionManager: SessionManager
) {
    val code = msg.code ?: throw InvalidStateException("Missing 'code'")
    val session = sessionManager.getSession(code)
        ?: throw InvalidStateException("Session not found")
    if (session.status != SessionStatus.PLAYING && session.status != SessionStatus.BETWEEN_QUESTIONS) {
        throw InvalidStateException(
            "Invalid state for 'finish_game': expected PLAYING/BETWEEN_QUESTIONS, got ${session.status}"
        )
    }
    val score = msg.score ?: 0
    val total = msg.total ?: 0
    sessionManager.finishGame(code, score, total)
}

// ── Хелперы ────────────────────────────────────────────

private suspend fun WebSocketServerSession.sendToTv(msg: ServerMessage) {
    val json = ServerMessage.toJson(msg)
    println("[WS → TV] ${msg.type} code=${msg.code}")
    send(Frame.Text(json))
}

class InvalidStateException(message: String) : Exception(message)
