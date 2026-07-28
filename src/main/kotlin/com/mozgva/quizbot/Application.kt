package com.mozgva.quizbot

import com.mozgva.quizbot.api.apiRoutes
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
        // Пока HTTP API продолжает использовать колбэки для совместимости,
        // но WS будет пушить через EventBus → Telegram тоже слушает
        EventBus.instance.subscribe { event ->
            when (event) {
                is GameEvent.GameStarted -> {
                    val chatId = sessionManager.getSession(event.code)?.telegramChatId ?: return@subscribe
                    handler.sendMessage(chatId, "🎮 Игра началась! Сейчас появится первый вопрос — напиши ответ сюда.")
                }
                is GameEvent.QuestionAsked -> {
                    val chatId = sessionManager.getSession(event.code)?.telegramChatId ?: return@subscribe
                    handler.sendMessage(chatId, "📺 <b>Тур ${event.tour} · Вопрос ${event.question}</b>\nЖду твой ответ!")
                }
                is GameEvent.AnswerResult -> {
                    val chatId = sessionManager.getSession(event.code)?.telegramChatId ?: return@subscribe
                    if (event.correct) {
                        handler.sendMessage(chatId, "✅ <b>Правильно!</b> Молодец! 🎉")
                    } else {
                        handler.sendMessage(chatId, "❌ <b>Неправильно.</b> Смотри правильный ответ на телевизоре.")
                    }
                }
                is GameEvent.GameFinished -> {
                    val chatId = sessionManager.getSession(event.code)?.telegramChatId ?: return@subscribe
                    handler.sendMessage(chatId, "🏁 <b>Игра завершена!</b>\nСчёт: ${event.score} из ${event.total}\n\nЧтобы сыграть ещё — запусти новую игру на телевизоре.")
                }
                else -> {}
            }
        }
    } else {
        println("[TG] ⚠️ TELEGRAM_BOT_TOKEN not set — pairing disabled, Telegram unavailable")
        botHandler = null
    }

    // Колбэки для HTTP API → Telegram (существующий механизм, остаётся для обратной совместимости)
    val onGameStarted: suspend (Long) -> Unit = { chatId ->
        botHandler?.sendMessage(chatId, "🎮 Игра началась! Сейчас появится первый вопрос — напиши ответ сюда.")
    }

    val onQuestionAsked: suspend (Long, Int, Int) -> Unit = { chatId, tour, question ->
        botHandler?.sendMessage(chatId, "📺 <b>Тур $tour · Вопрос $question</b>\nЖду твой ответ!")
    }

    val onAnswerReceived: suspend (Long, Boolean) -> Unit = { chatId, correct ->
        botHandler?.let {
            if (correct) it.sendMessage(chatId, "✅ <b>Правильно!</b> Молодец! 🎉")
            else it.sendMessage(chatId, "❌ <b>Неправильно.</b> Смотри правильный ответ на телевизоре.")
        }
    }

    val onTourStarted: suspend (Long, Int) -> Unit = { chatId, tour ->
        botHandler?.sendMessage(chatId, "🏆 <b>Тур $tour</b> начинается! Смотри на телевизор.")
    }

    val onGameFinished: suspend (Long, Int, Int) -> Unit = { chatId, score, total ->
        botHandler?.sendMessage(chatId, "🏁 <b>Игра завершена!</b>\nСчёт: $score из $total\n\nЧтобы сыграть ещё — запусти новую игру на телевизоре.")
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

            // HTTP API (существующий, для обратной совместимости)
            apiRoutes(sessionManager, onGameStarted, onQuestionAsked, onAnswerReceived, onTourStarted, onGameFinished)

            // WebSocket API (новый, V2)
            gameWebSocket(sessionManager)
        }
    }.start(wait = false)

    println("=== Mozgva Game Server ===")
    println("HTTP API:  http://0.0.0.0:8080")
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
