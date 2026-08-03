package com.mozgva.quizbot.telegram

import com.mozgva.quizbot.session.SessionManager
import com.mozgva.quizbot.session.SessionStatus
import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.engine.cio.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class BotHandler(
    private val token: String,
    private val sessionManager: SessionManager
) {
    private val client = HttpClient(CIO)
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val baseUrl = "https://api.telegram.org/bot$token"

    @Serializable
    data class SendMessageRequest(
        val chat_id: String,
        val text: String,
        val parse_mode: String = "HTML"
    )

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
    data class TgChat(val id: Long = 0)

    @Serializable
    data class TgResponse<T>(
        val ok: Boolean = false,
        val result: List<T> = emptyList()
    )

    /** Отправить сообщение в чат */
    suspend fun sendMessage(chatId: Long, text: String) {
        try {
            val body = json.encodeToString(SendMessageRequest.serializer(), SendMessageRequest(chatId.toString(), text))
            client.post("$baseUrl/sendMessage") {
                contentType(ContentType.Application.Json)
                setBody(body)
            }
            println("[Bot] → chatId=$chatId: ${text.take(80)}")
        } catch (e: Exception) {
            println("[Bot] Ошибка отправки: ${e.message}")
        }
    }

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
                println("[Bot] Ошибка polling: ${e.message}")
                delay(5_000)
            }
            delay(1_000)
        }
    }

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

        println("[Bot] ← chatId=$chatId: $text")

        // 6-значный код — всегда пытаемся начать новую игру
        if (text.length == 6 && text.all { it.isDigit() }) {
            // Завершаем старую сессию этого chatId, если есть
            val oldSession = sessionManager.getSessionByChatId(chatId)
            if (oldSession != null && oldSession.status != SessionStatus.FINISHED) {
                sessionManager.finishGame(oldSession.code)
                println("[Bot] chatId=$chatId: старая сессия ${oldSession.code} завершена, начинаем новую $text")
            }
            handlePairingMessage(chatId, text)
            return
        }

        // Ищем активную сессию по chatId
        val activeSession = sessionManager.getSessionByChatId(chatId)

        if (activeSession != null) {
            handleInGameMessage(chatId, text.trim(), activeSession.code)
        } else {
            handlePairingMessage(chatId, text.trim())
        }
    }

    /** Сообщение без активной сессии — пытаемся спарить по коду */
    private suspend fun handlePairingMessage(chatId: Long, text: String) {
        if (text.length == 6 && text.all { it.isDigit() }) {
            val connected = sessionManager.connectSession(text, chatId)
            if (connected) {
                sendMessage(chatId, "✅ Соединено! Игра с кодом <b>$text</b> подключена.\nТеперь нажми ОК на телевизоре чтобы начать!")
            } else {
                sendMessage(chatId, "❌ Код $text не найден или уже используется.\nПроверь код на экране телевизора.")
            }
        } else {
            sendMessage(
                chatId,
                "👋 Привет! Давай поиграем в Мозгву!\n\n" +
                "Чтобы начать — запусти игру на телевизоре.\n" +
                "На экране появится 6-значный код — отправь его сюда."
            )
        }
    }

    /** Сообщение в активной игровой сессии */
    private suspend fun handleInGameMessage(chatId: Long, text: String, code: String) {
        val session = sessionManager.getSession(code) ?: return

        when (session.status) {
            SessionStatus.AWAITING_ANSWER -> {
                // Принимаем ответ!
                val ok = sessionManager.submitAnswer(code, text)
                if (ok) {
                    sendMessage(chatId, "✅ Ответ принят! Жди результат на телевизоре.")
                } else {
                    sendMessage(chatId, "🤔 Не получилось принять ответ. Попробуй ещё раз или проверь телевизор.")
                }
            }
            SessionStatus.ANSWERED -> {
                sendMessage(chatId, "⏳ Ответ уже принят. Дождись следующего вопроса на телевизоре.")
            }
            SessionStatus.BETWEEN_QUESTIONS -> {
                sendMessage(chatId, "⏸ Сейчас пауза между вопросами. Нажми <b>ОК</b> на телевизоре чтобы перейти к следующему вопросу.")
            }
            SessionStatus.PLAYING -> {
                sendMessage(chatId, "🎮 Игра идёт! Сейчас появится вопрос на телевизоре — напиши ответ сюда.")
            }
            SessionStatus.FINISHED -> {
                sendMessage(
                    chatId,
                    "🏁 Игра завершена! Чтобы сыграть ещё — запусти новую игру на телевизоре.\n" +
                    "На экране появится новый 6-значный код."
                )
            }
            else -> {
                // WAITING, CONNECTED — не должны сюда попадать, но на всякий случай
                sendMessage(chatId, "🤔 Неожиданный статус. Попробуй перезапустить игру на телевизоре.")
            }
        }
    }
}
