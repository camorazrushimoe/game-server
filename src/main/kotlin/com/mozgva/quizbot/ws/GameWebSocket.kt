package com.mozgva.quizbot.ws

import com.mozgva.quizbot.events.EventBus
import com.mozgva.quizbot.protocol.*
import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.session.SessionStatus
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.ClosedReceiveChannelException

/**
 * WebSocket-обработчик для TV-клиента (V3: мультиплеер).
 *
 * Один WebSocket на игровую сессию.
 * Принимает ClientMessage, валидирует state machine, вызывает SessionManager,
 * и пушит ServerMessage обратно.
 */
fun Route.gameWebSocket(sessionManager: SessionManager) {
    webSocket("/ws") {

        var currentCode: String? = null

        // Подписываемся на события EventBus
        val eventJob = launch {
            EventBus.instance.events.collect { event ->
                when (event) {
                    is GameEvent.PlayerJoinedLobby -> {
                        if (event.code == currentCode) {
                            val session = sessionManager.getSession(event.code)
                            val player = session?.players?.find { it.id == event.playerId }
                            sendToTv(ServerMessage.playerJoined(
                                event.code, event.playerId, event.username, player?.teamName
                            ))
                            // И полный список
                            session?.let {
                                sendToTv(ServerMessage.lobbyUpdate(event.code, it.players.map { p -> p.toInfo() }))
                            }
                        }
                    }
                    is GameEvent.TeamNameSet -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.teamNameSet(event.code, event.playerId, event.teamName))
                    }
                    is GameEvent.AnswerSubmitted -> {
                        if (event.code == currentCode) {
                            val session = sessionManager.getSession(event.code)
                            val player = session?.players?.find { it.id == event.playerId }
                            sendToTv(ServerMessage.answerReceivedMulti(
                                event.code, event.playerId,
                                player?.teamName ?: "???", event.answer
                            ))
                        }
                    }
                    is GameEvent.AllAnswersIn -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.allAnswered(event.code, event.answers))
                    }
                    is GameEvent.SessionExpired -> {
                        if (event.code == currentCode)
                            sendToTv(ServerMessage.sessionExpired(event.code))
                    }
                    else -> {}
                }
            }
        }

        try {
            println("[WS] ← connected (V3 multiplayer)")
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
                        "ping" -> { sendToTv(ServerMessage.pong(msg.code ?: currentCode ?: "")); touchSession(msg, sessionManager) }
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

// ── Обработчики сообщений ──────────────────────────────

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

    // Восстанавливаем состояние лобби
    if (session.status == SessionStatus.LOBBY) {
        sendToTv(ServerMessage.lobbyUpdate(code, session.players.map { it.toInfo() }))
    }

    // Если уже все ответили — сразу пушим
    if (session.status == SessionStatus.ANSWERED) {
        val answers = session.answersReceived.map { AnswerInfo(it.key, it.value) }
        sendToTv(ServerMessage.allAnswered(code, answers))
    }
}

private suspend fun WebSocketServerSession.handleStartGame(
    msg: ClientMessage,
    sessionManager: SessionManager
) {
    val code = msg.code ?: throw InvalidStateException("Missing 'code'")
    val session = sessionManager.getSession(code)
        ?: throw InvalidStateException("Session not found")

    // V3: LOBBY или WAITING → PLAYING
    if (session.status != SessionStatus.LOBBY && session.status != SessionStatus.WAITING) {
        throw InvalidStateException(
            "Invalid state for 'start_game': expected LOBBY/WAITING, got ${session.status}"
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
        && session.status != SessionStatus.ANSWERED) {
        throw InvalidStateException(
            "Invalid state for 'next_question': expected PLAYING/BETWEEN_QUESTIONS/ANSWERED, got ${session.status}"
        )
    }

    // Переход между вопросами (если нужно)
    if (session.status != SessionStatus.PLAYING) {
        sessionManager.betweenQuestions(code)
        sessionManager.awaitAnswer(code)
    } else {
        sessionManager.awaitAnswer(code)
    }

    val tour = msg.tour ?: 1
    val question = msg.question ?: 1
    EventBus.instance.emit(GameEvent.QuestionAsked(code, tour, question))
}

private suspend fun WebSocketServerSession.handleAnswerResult(
    msg: ClientMessage,
    sessionManager: SessionManager
) {
    val code = msg.code ?: throw InvalidStateException("Missing 'code'")
    val session = sessionManager.getSession(code)
        ?: throw InvalidStateException("Session not found")

    // V3: принимаем массив результатов
    val results = msg.results

    when (session.status) {
        SessionStatus.ANSWERED,
        SessionStatus.AWAITING_ANSWER -> {
            if (results != null) {
                // Мультиплеер: пушим результаты по каждому игроку
                for (r in results) {
                    EventBus.instance.emit(GameEvent.AnswerResult(code, r.playerId, r.correct))
                }
            } else {
                // Соло-игра (обратная совместимость)
                val correct = msg.correct ?: false
                val playerId = session.players.firstOrNull()?.id ?: 0
                EventBus.instance.emit(GameEvent.AnswerResult(code, playerId, correct))
            }
            sessionManager.betweenQuestions(code)
        }
        SessionStatus.BETWEEN_QUESTIONS -> {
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

    if (session.status != SessionStatus.PLAYING
        && session.status != SessionStatus.BETWEEN_QUESTIONS
        && session.status != SessionStatus.LOBBY) {
        throw InvalidStateException(
            "Invalid state for 'finish_game': expected PLAYING/BETWEEN_QUESTIONS/LOBBY, got ${session.status}"
        )
    }
    val score = msg.score ?: 0
    val total = msg.total ?: 0
    sessionManager.finishGame(code, score, total)
}

private suspend fun touchSession(msg: ClientMessage, sessionManager: SessionManager) {
    msg.code?.let { sessionManager.getSession(it)?.let { s -> s.lastActivityAt = java.time.Instant.now() } }
}

// ── Хелперы ────────────────────────────────────────────

private suspend fun WebSocketServerSession.sendToTv(msg: ServerMessage) {
    val json = ServerMessage.toJson(msg)
    println("[WS → TV] ${msg.type} code=${msg.code}")
    send(Frame.Text(json))
}

class InvalidStateException(message: String) : Exception(message)
