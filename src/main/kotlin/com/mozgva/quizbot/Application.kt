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

    // Колбэки для API → Telegram
    val onGameStarted: suspend (Long) -> Unit = { chatId ->
        botHandler.sendMessage(chatId, "🎮 Игра началась! Сейчас появится первый вопрос — напиши ответ сюда.")
    }

    val onQuestionAsked: suspend (Long, Int, Int) -> Unit = { chatId, tour, question ->
        botHandler.sendMessage(chatId, "📺 <b>Тур $tour · Вопрос $question</b>\nЖду твой ответ!")
    }

    val onAnswerReceived: suspend (Long, Boolean) -> Unit = { chatId, correct ->
        if (correct) {
            botHandler.sendMessage(chatId, "✅ <b>Правильно!</b> Молодец! 🎉")
        } else {
            botHandler.sendMessage(chatId, "❌ <b>Неправильно.</b> Смотри правильный ответ на телевизоре.")
        }
    }

    val onTourStarted: suspend (Long, Int) -> Unit = { chatId, tour ->
        botHandler.sendMessage(chatId, "🏆 <b>Тур $tour</b> начинается! Смотри на телевизор.")
    }

    val onGameFinished: suspend (Long, Int, Int) -> Unit = { chatId, score, total ->
        botHandler.sendMessage(chatId, "🏁 <b>Игра завершена!</b>\nСчёт: $score из $total\n\nЧтобы сыграть ещё — запусти новую игру на телевизоре.")
    }

    val server = embeddedServer(Netty, port = 8080) {
        install(ContentNegotiation) {
            json(Json { ignoreUnknownKeys = true; isLenient = true })
        }
        routing {
            apiRoutes(sessionManager, onGameStarted, onQuestionAsked, onAnswerReceived, onTourStarted, onGameFinished)
        }
    }.start(wait = false)

    println("=== Quiz Telegram Bot ===")
    println("HTTP API: http://0.0.0.0:8080")
    println("Эндпоинты:")
    println("  POST /api/session              — создать сессию")
    println("  GET  /api/session/{code}       — статус сессии")
    println("  POST /api/session/{code}/start — начать игру")
    println("  POST /api/session/{code}/next-question — новый вопрос (ждём ответ)")
    println("  POST /api/session/{code}/between       — между вопросами")
    println("  GET  /api/session/{code}/answer        — получить ответ юзера")
    println("  POST /api/session/{code}/answer-result — результат ответа")
    println("  POST /api/session/{code}/finish        — завершить игру")

    runBlocking {
        launch {
            while (isActive) {
                delay(60_000)
                sessionManager.cleanupExpired()
            }
        }
        botHandler.startPolling()
    }
}
