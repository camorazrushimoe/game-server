package com.mozgva.quizbot

import com.mozgva.quizbot.api.apiRoutes
import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.telegram.BotHandler
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.engine.*
import io.ktor.server.netty.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.routing.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.Json

fun main() {
    val token = System.getenv("TELEGRAM_BOT_TOKEN")
        ?: throw IllegalStateException("TELEGRAM_BOT_TOKEN не установлен! Установи: export TELEGRAM_BOT_TOKEN=<твой_токен>")

    val sessionManager = SessionManager()
    val botHandler = BotHandler(token, sessionManager)

    // Колбэк для API: когда игра стартует → шлём сообщение в Telegram
    val onGameStarted: suspend (Long) -> Unit = { chatId ->
        botHandler.sendMessage(chatId, "🎮 Игра началась! Удачи!\nСледи за вопросами на телевизоре.")
    }

    val server = embeddedServer(Netty, port = 8080) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
        routing {
            apiRoutes(sessionManager, onGameStarted)
        }
    }.start(wait = false)

    println("=== Quiz Telegram Bot ===")
    println("HTTP API: http://0.0.0.0:8080")
    println("Эндпоинты:")
    println("  POST /api/session         — создать сессию (вызывается с ТВ)")
    println("  GET  /api/session/{code}  — проверить статус (polling с ТВ)")
    println("  POST /api/session/{code}/start — начать игру")

    // Запускаем Telegram long-polling (блокирует)
    runBlocking {
        // Фоновая очистка просроченных сессий каждую минуту
        launch {
            while (isActive) {
                delay(60_000)
                sessionManager.cleanupExpired()
            }
        }
        botHandler.startPolling()
    }
}
