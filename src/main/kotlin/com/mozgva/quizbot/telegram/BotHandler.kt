package com.mozgva.quizbot.telegram

import com.mozgva.quizbot.session.SessionManager
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

class BotHandler(
    private val token: String,
    private val sessionManager: SessionManager
) {
    private val client = HttpClient(CIO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val baseUrl = "https://api.telegram.org/bot$token"

    // -- Telegram API модели (минимально) --

    @Serializable
    data class TgUpdate(
        val update_id: Long = 0,
        val message: TgMessage? = null
    )

    @Serializable
    data class TgMessage(
        val message_id: Long = 0,
        val chat: TgChat? = null,
        val text: String? = null
    )

    @Serializable
    data class TgChat(
        val id: Long = 0
    )

    @Serializable
    data class TgResponse<T>(
        val ok: Boolean = false,
        val result: List<T> = emptyList()
    )

    @Serializable
    data class SendMessageRequest(
        val chat_id: String,
        val text: String,
        val parse_mode: String = "HTML"
    )

    // -- Публичный API --

    /** Отправить сообщение в чат (вызывается из API routes) */
    suspend fun sendMessage(chatId: Long, text: String) {
        try {
            val body = json.encodeToString(SendMessageRequest.serializer(), SendMessageRequest(chatId.toString(), text))
            client.post("$baseUrl/sendMessage") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            println("[Bot] Сообщение отправлено в chatId=$chatId: $text")
        } catch (e: Exception) {
            println("[Bot] Ошибка отправки: ${e.message}")
        }
    }

    /** Long-polling: слушает сообщения и обрабатывает коды */
    suspend fun startPolling() {
        println("[Bot] Запущен long-polling...")
        var lastUpdateId = 0L

        while (true) {
            try {
                val updates = getUpdates(lastUpdateId + 1)
                for (update in updates) {
                    lastUpdateId = update.update_id
                    handleUpdate(update)
                }
            } catch (e: Exception) {
                println("[Bot] Ошибка polling: ${e.message}, переподключаюсь через 5с...")
                delay(5_000)
            }
            delay(1_000)
        }
    }

    // -- Приватное --

    private suspend fun getUpdates(offset: Long): List<TgUpdate> {
        val response: HttpResponse = client.get("$baseUrl/getUpdates") {
            parameter("offset", offset)
            parameter("timeout", 30)
            parameter("allowed_updates", """["message"]""")
        }
        val body = response.bodyAsText()
        val parsed = json.decodeFromString<TgResponse<TgUpdate>>(body)
        return if (parsed.ok) parsed.result else emptyList()
    }

    private suspend fun handleUpdate(update: TgUpdate) {
        val msg = update.message ?: return
        val text = msg.text ?: return
        val chatId = msg.chat?.id ?: return

        println("[Bot] Получено от chatId=$chatId: $text")

        // Пробуем распарсить 6-значный код
        val code = text.trim()
        if (code.length == 6 && code.all { it.isDigit() }) {
            val connected = sessionManager.connectSession(code, chatId)
            if (connected) {
                sendMessage(chatId, "✅ Соединено! Игра с кодом *$code* подключена.\nТеперь нажми ОК на телевизоре чтобы начать!")
                println("[Bot] Сессия $code подключена к chatId=$chatId")
            } else {
                sendMessage(chatId, "❌ Код $code не найден или уже используется. Проверь код на экране телевизора.")
            }
        } else {
            // Любое другое сообщение → дефолтный ответ
            sendMessage(
                chatId,
                "👋 Привет! Давай поиграем в Мозгву!\n\n" +
                "Чтобы начать — запусти игру на телевизоре.\n" +
                "На экране появится 6-значный код — отправь его сюда."
            )
        }
    }
}
