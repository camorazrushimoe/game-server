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

    // ── Состояние бота: ждём название команды ────────

    /** chatId → код сессии, для которой ждём название команды */
    private val awaitingTeamName = mutableMapOf<Long, String>()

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
        println("[Bot] Запущен long-polling (V3 multiplayer)...")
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
        val text = msg.text?.trim() ?: return
        val chatId = msg.chat?.id ?: return

        println("[Bot] ← chatId=$chatId: $text")

        // 1. Ждём название команды?
        val pendingCode = awaitingTeamName[chatId]
        if (pendingCode != null) {
            handleTeamName(chatId, text, pendingCode)
            return
        }

        // 2. 6-значный код — пытаемся зайти в лобби
        if (text.length == 6 && text.all { it.isDigit() }) {
            handleLobbyJoin(chatId, text, msg)
            return
        }

        // 3. Игровое сообщение (ответ на вопрос)
        val activeSession = sessionManager.getSessionByChatId(chatId)
        if (activeSession != null) {
            handleInGameMessage(chatId, text, activeSession.code, activeSession)
        } else {
            // Нет активной сессии — игра закончилась или не начиналась
            sendMessage(
                chatId,
                "👋 Привет! Давай поиграем в Мозгву!\n\n" +
                "Чтобы начать — запусти игру на телевизоре.\n" +
                "На экране появится 6-значный код — отправь его сюда."
            )
        }
    }

    // ── Вход в лобби ─────────────────────────────────

    private suspend fun handleLobbyJoin(chatId: Long, code: String, msg: TgMessage) {
        val username = msg.chat?.id?.toString()?.takeLast(4) ?: "???"

        // Пробуем добавить игрока
        val playerId = sessionManager.addPlayerToLobby(code, chatId, username)

        if (playerId != null) {
            // Успешно! Просим название команды
            awaitingTeamName[chatId] = code
            sendMessage(chatId, "✅ Ты в лобби! Игра с кодом <b>$code</b>.\n\nПридумайте название вашей команды:")
        } else {
            val session = sessionManager.getSession(code)
            when {
                session == null -> {
                    // Сессия не найдена — возможно, сервер перезапустился или истекла
                    // Сбрасываем состояние игрока, если он был в ожидании названия команды
                    awaitingTeamName.remove(chatId)
                    sendMessage(chatId, "❌ Игра с кодом <b>$code</b> не найдена.\n\nВозможно, сервер перезапустился или сессия истекла.\nЗапусти игру на телевизоре заново и пришли новый код.")
                }
                session.status != SessionStatus.WAITING && session.status != SessionStatus.LOBBY ->
                    sendMessage(chatId, "❌ Игра <b>$code</b> уже началась. Новые игроки не принимаются.")
                session.playerCount >= SessionManager.MAX_PLAYERS ->
                    sendMessage(chatId, "❌ Лобби <b>$code</b> заполнено (максимум ${SessionManager.MAX_PLAYERS} команд).")
                else -> sendMessage(chatId, "❌ Не удалось подключиться к игре <b>$code</b>.")
            }
        }
    }

    // ── Название команды ─────────────────────────────

    private suspend fun handleTeamName(chatId: Long, name: String, code: String) {
        if (name.length > 30) {
            sendMessage(chatId, "📝 Название слишком длинное. Придумай покороче (до 30 символов):")
            return
        }

        val session = sessionManager.getSession(code)
        if (session == null) {
            // Сессия исчезла (сервер перезапущен, истекла)
            awaitingTeamName.remove(chatId)
            sendMessage(chatId, "❌ Игра с кодом <b>$code</b> больше не активна.\n\nЗапусти игру на телевизоре заново и пришли новый код.")
            return
        }

        val player = session.players.find { it.chatId == chatId }

        if (player != null && sessionManager.setTeamName(code, player.id, name)) {
            awaitingTeamName.remove(chatId)
            val playerCount = session.playerCount
            val allNamed = session.allNamed()
            sendMessage(
                chatId,
                "🎉 Команда <b>$name</b> зарегистрирована!\n\n" +
                if (allNamed) "Все команды готовы! Жми <b>«Начать игру»</b> на телевизоре."
                else "Ждём остальных игроков... ($playerCount/${SessionManager.MAX_PLAYERS})"
            )
        } else {
            sendMessage(chatId, "❌ Не удалось установить название. Возможно, игра уже началась.")
            awaitingTeamName.remove(chatId)
        }
    }

    // ── Игровые сообщения ────────────────────────────

    private suspend fun handleInGameMessage(chatId: Long, text: String, code: String, session: com.mozgva.quizbot.session.GameSession) {
        val player = session.players.find { it.chatId == chatId }

        when (session.status) {
            SessionStatus.AWAITING_ANSWER -> {
                if (player != null) {
                    sessionManager.submitAnswer(code, player.id, text)
                    sendMessage(chatId, "✅ Ответ принят! Жди результат на телевизоре.")
                }
            }
            SessionStatus.ANSWERED -> {
                sendMessage(chatId, "⏳ Ответ уже принят. Дождись следующего вопроса на телевизоре.")
            }
            SessionStatus.BETWEEN_QUESTIONS -> {
                sendMessage(chatId, "⏸ Пауза между вопросами. Жми <b>ОК</b> на телевизоре.")
            }
            SessionStatus.PLAYING -> {
                sendMessage(chatId, "🎮 Игра идёт! Сейчас появится вопрос — напиши ответ сюда.")
            }
            SessionStatus.FINISHED -> {
                // Очищаем состояние игрока
                awaitingTeamName.remove(chatId)
                sendMessage(chatId, "🏁 Игра завершена! Чтобы сыграть ещё — запусти новую игру на телевизоре и пришли новый код.")
            }
            else -> {
                sendMessage(chatId, "🤔 Неожиданный статус игры. Попробуй перезапустить.")
            }
        }
    }
}
