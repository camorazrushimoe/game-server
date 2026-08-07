package com.mozgva.quizbot

import com.mozgva.quizbot.events.EventBus
import com.mozgva.quizbot.protocol.GameEvent
import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.telegram.BotHandler
import com.mozgva.quizbot.ws.gameWebSocket
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import kotlinx.coroutines.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.Instant

fun main() {
    val token = System.getenv("TELEGRAM_BOT_TOKEN")
    val sessionManager = SessionManager()

    // Telegram-бот (опционально — сервер работает и без него)
    val botHandler: BotHandler?
    if (token != null) {
        println("[TG] Telegram adapter: OK (bot @quiz_pair_bot)")
        val handler = BotHandler(token, sessionManager)
        botHandler = handler

        // Подписываем Telegram на события сервера (EventBus)
        EventBus.instance.subscribe { event ->
            when (event) {
                is GameEvent.GameStarted -> {
                    val session = sessionManager.getSession(event.code) ?: return@subscribe
                    for (player in session.players) {
                        handler.sendMessage(player.chatId, "🎮 Игра началась! Сейчас появится первый вопрос — напиши ответ сюда.\n\nТвоя команда: <b>${player.teamName ?: "???"}</b>")
                    }
                }
                is GameEvent.QuestionAsked -> {
                    val session = sessionManager.getSession(event.code) ?: return@subscribe
                    for (player in session.players) {
                        handler.sendMessage(player.chatId, "📺 <b>Тур ${event.tour} · Вопрос ${event.question}</b>\nЖду твой ответ!")
                    }
                }
                is GameEvent.AnswerResult -> {
                    val session = sessionManager.getSession(event.code) ?: return@subscribe
                    val player = session.players.find { it.id == event.playerId } ?: return@subscribe
                    if (event.correct) {
                        handler.sendMessage(player.chatId, "✅ <b>Правильно!</b> Молодец! 🎉")
                    } else {
                        handler.sendMessage(player.chatId, "❌ <b>Неправильно.</b> Смотри правильный ответ на телевизоре.")
                    }
                }
                is GameEvent.GameFinished -> {
                    val session = sessionManager.getSession(event.code) ?: return@subscribe
                    for (player in session.players.sortedByDescending { it.score }) {
                        val medal = when (session.players.sortedByDescending { it.score }.indexOf(player)) {
                            0 -> "🥇"
                            1 -> "🥈"
                            2 -> "🥉"
                            else -> "  "
                        }
                        handler.sendMessage(player.chatId, "🏁 <b>Игра завершена!</b>\n$medal Команда <b>${player.teamName ?: "???"}</b>: ${player.score} очков\n\nЧтобы сыграть ещё — запусти новую игру на телевизоре.")
                    }
                }
                else -> {}
            }
        }
    } else {
        println("[TG] ⚠️ TELEGRAM_BOT_TOKEN not set — pairing disabled, Telegram unavailable")
        botHandler = null
    }

    val serverStartTime = Instant.now()

    val server = embeddedServer(Netty, port = 8080) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
        install(WebSockets)
        routing {
            // Health check
            get("/health") {
                call.respond(
                    mapOf(
                        "status" to "ok",
                        "sessions" to sessionManager.activeSessions().toString(),
                        "uptime" to (Instant.now().epochSecond - serverStartTime.epochSecond).toString()
                    )
                )
            }

            // Webhook для Hermes (Bonny Factory)
            post("/hook/linear") {
                println("[Webhook] 🔔 Пинг от Hermes!")
                call.respond(mapOf("status" to "ok", "message" to "Dev 1 notified"))
            }

            // WebSocket API
            gameWebSocket(sessionManager)
        }
    }.start(wait = false)

    println("=== Mozgva Game Server ===")
    println("WebSocket: ws://0.0.0.0:8080/ws")
    println("Health:    http://0.0.0.0:8080/health")
    println("Telegram:  ${if (botHandler != null) "OK" else "DISABLED"}")

    runBlocking {
        launch {
            while (isActive) {
                delay(60_000)
                sessionManager.cleanupExpired()
            }
        }
        if (botHandler != null) {
            botHandler.startPolling()
        } else {
            // Без Telegram просто держим сервер живым
            while (isActive) {
                delay(60_000)
            }
        }
    }
}
