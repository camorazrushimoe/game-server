# Архитектура V2: Game Server + WebSocket

> 📅 Создано: 2026-07-29
> 🎯 Цель: подготовка к альфа-версии — замена HTTP-polling на WebSocket, выделение game-сервера, Docker-упаковка.

---

## 1. Мотивация

**Текущая архитектура (V1)** — HTTP polling между TV и ботом:

```
📺 TV (Android)                    🤖 Бот (Ktor, localhost:8080)
      │                                      │
      ├─ POST /api/session ────────────────→│
      ├─ GET /api/session/{code} (≈2s) ────→│  ← polling!
      ├─ GET .../answer (≈1.5s) ───────────→│  ← polling!
      └─ ...                                │
```

**Проблемы:**
1. **HTTP polling** — TV долбит сервер каждые 1.5-2с. Задержка ответа до 2с, лишний трафик.
2. **localhost** — бот привязан к машине с эмулятором. Реальное ТВ-устройство не достучится.
3. **Монолит** — бот одновременно HTTP-сервер, Telegram-клиент и менеджер сессий.
4. **Сессии в памяти теряются** при перезапуске. Для альфы — больно.
5. **Нет real-time пуша** — сервер не может инициировать отправку данных на TV.

**Целевая архитектура (V2):**

```
┌──────────────────────────────────────────────────────────┐
│                    🌐 Game Server                        │
│                    (Ktor + Netty)                        │
│                                                          │
│  ┌─────────────┐  ┌──────────────┐  ┌────────────────┐  │
│  │ WebSocket   │  │   Session    │  │   Telegram     │  │
│  │ Hub         │  │   Manager    │  │   Adapter      │  │
│  │ (EventBus)  │  │ (In-Memory)  │  │ (Bot API)      │  │
│  └──────┬──────┘  └──────────────┘  └────────────────┘  │
│         │                                                │
└─────────┼────────────────────────────────────────────────┘
          │ WebSocket (wss://)
     ┌────┴────────────┐
     │                 │
  ┌──┴───┐        ┌───┴──────────┐
  │ 📺   │        │ 📱 Telegram   │
  │ TV   │        │ (через Bot    │
  │      │        │  API, polling)│
  └──────┘        └──────────────┘
```

**Ключевые изменения:**
- **WebSocket** вместо HTTP polling — мгновенный push событий
- **Сервер публичный** (Docker на VPS) — доступен из интернета
- **Telegram = плагин** — не ядро, а адаптер внутри сервера
- **Event-driven** — сервер пушит события клиентам

---

## 2. План миграции (3 этапа)

### Этап 1: WebSocket без отрыва от бота ⭐ (СЕЙЧАС)

**Цель:** заменить HTTP polling на WebSocket, минимальные изменения.

**Что делаем:**
- В текущий Ktor-сервер добавляем `webSocket("/ws/session/{code}")`
- TV заменяет `KtorBotApi` (HTTP-клиент) на `WsBotApi` (WebSocket-клиент)
- `SessionManager` становится event-driven: изменения статуса → push в WebSocket
- HTTP-ручки **оставляем** для обратной совместимости

**Объём изменений:**
| Компонент | Изменение |
|---|---|
| `ApiRoutes.kt` | + `webSocket("/ws/session/{code}")` |
| `SessionManager.kt` | + `Flow<SessionEvent>` или listener-паттерн |
| `GameViewModel.kt` | `KtorBotApi` → `WsBotApi` в режиме WS |
| `BotApi.kt` (контракт) | Не трогаем, для WS будет отдельный протокол |
| TV: `KtorBotApi.kt` | Останется как fallback, добавится `WsBotApi.kt` |

**WebSocket-протокол (JSON):**

```json
// ── TV → Server ──
{"type": "create_session"}
{"type": "get_status", "code": "450385"}
{"type": "start_game", "code": "450385"}
{"type": "next_question", "code": "450385", "tour": 1, "question": 3}
{"type": "answer_result", "code": "450385", "correct": true}
{"type": "finish_game", "code": "450385", "score": 5, "total": 6}
{"type": "ping", "code": "450385"}

// ── Server → TV (push!) ──
{"type": "session_created", "code": "450385"}
{"type": "player_connected", "code": "450385"}
{"type": "answer_received", "code": "450385", "answer": "Париж"}
{"type": "error", "code": "450385", "message": "Session not found"}
{"type": "pong", "code": "450385"}
```

### Этап 2: Разделение сервер/бот

**Цель:** архитектурно разделить серверную логику и Telegram-адаптер.

**Что делаем:**
- Выделяем `GameServer` как ядро (WebSocket + SessionManager + GameEngine)
- Telegram-бот становится `TelegramAdapter` — получает события от сервера, пересылает в Telegram
- Оба запускаются в одном процессе (экономия), но архитектурно разделены
- Появляется чёткий `EventBus` между компонентами

```
GameServer ←→ EventBus ←→ TelegramAdapter
                ↕
           SessionManager
```

**Объём изменений:**
- Рефакторинг, не ломающий API
- Можно запустить сервер без Telegram-адаптера (например, для тестов)

### Этап 3: Персистентность и скейлинг (НЕ СЕЙЧАС)

**Когда понадобится:** 1000+ одновременных игр или несколько инстансов сервера.

**Что добавим:**
- **Redis** — хранение сессий + Pub/Sub между инстансами
- **PostgreSQL** — история игр, статистика, рейтинги
- **Nginx** — termination TLS + балансировка

```
           ┌─ Nginx (TLS) ─┐
           ├─ Server #1 ───┤
           │               ├─ Redis ── PostgreSQL
           ├─ Server #2 ───┤
           └─ Server #N ───┘
```

---

## 3. WebSocket-протокол (детально)

### 3.1 Формат сообщений

Все сообщения — JSON с обязательным полем `type`:

```kotlin
@Serializable
data class WsMessage(
    val type: String,        // тип сообщения
    val code: String? = null, // код сессии (опционально, для initial)
    // payload зависит от типа
)
```

### 3.2 Жизненный цикл соединения

```
TV подключается:  ws://server/ws
  │
  ├─ TV → Server:  {"type": "create_session"}
  ├─ Server → TV:  {"type": "session_created", "code": "450385"}
  │
  │  TV показывает код на экране
  │  ... юзер вводит код в Telegram ...
  │
  ├─ Server → TV:  {"type": "player_connected", "code": "450385"}  ← PUSH!
  │
  ├─ TV → Server:  {"type": "start_game", "code": "450385"}
  │
  │  [игровой цикл]
  ├─ TV → Server:  {"type": "next_question", "code": "450385", "tour": 1, "question": 1}
  │  ... юзер пишет ответ в Telegram ...
  ├─ Server → TV:  {"type": "answer_received", "code": "450385", "answer": "Париж"}  ← PUSH!
  │
  ├─ TV → Server:  {"type": "answer_result", "code": "450385", "correct": true}
  │
  │  ... (повтор для каждого вопроса) ...
  │
  ├─ TV → Server:  {"type": "finish_game", "code": "450385", "score": 5, "total": 6}
  │
  └─ Соединение можно закрыть или переиспользовать для новой сессии
```

### 3.3 Типы сообщений (полный список)

#### TV → Server

| type | Параметры | Когда |
|---|---|---|
| `create_session` | — | TV заходит в режим Pairing |
| `start_game` | `code` | Игрок нажал ОК после pairing |
| `next_question` | `code`, `tour`, `question` | Переход к новому вопросу |
| `answer_result` | `code`, `correct` | Fuzzy-сверка завершена |
| `bet_selected` | `code`, `multiplier` | Игрок выбрал ставку (ТВ-пульт) |
| `finish_game` | `code`, `score`, `total` | Игра завершена |
| `ping` | `code` | Keep-alive (каждые 30с) |

#### Server → TV

| type | Параметры | Когда |
|---|---|---|
| `session_created` | `code` | Сессия создана, показываем код |
| `player_connected` | `code` | Юзер ввёл код в Telegram |
| `answer_received` | `code`, `answer` | Юзер отправил ответ |
| `error` | `code`, `message` | Ошибка (сессия не найдена и т.д.) |
| `pong` | `code` | Ответ на ping |
| `session_expired` | `code` | Сессия истекла (5 мин бездействия) |
| `player_disconnected` | `code` | Telegram-юзер отвалился |

### 3.4 Heartbeat (keep-alive)

TV отправляет `ping` каждые 30 секунд. Сервер отвечает `pong`.
Если сервер не получил ping за 60 секунд — закрывает соединение.
Если TV не получил pong за 10 секунд — переподключается.

---

## 4. Серверная архитектура

### 4.1 Компоненты

```
src/main/kotlin/com/mozgva/gameserver/
├── Application.kt            ← точка входа, запуск Ktor
├── ws/
│   └── GameWebSocket.kt      ← обработчик WS-соединений, маршрутизация сообщений
├── session/
│   └── SessionManager.kt     ← управление сессиями (эволюция текущего)
├── events/
│   └── EventBus.kt           ← внутренняя шина событий
├── telegram/
│   └── TelegramAdapter.kt    ← связь с Telegram Bot API
├── protocol/
│   └── Messages.kt           ← @Serializable-типы WS-сообщений
└── config/
    └── ServerConfig.kt       ← конфигурация (порт, TTL, и т.д.)
```

### 4.2 Поток событий (пример: ответ на вопрос)

```
1. TV → WS: next_question
2. GameWebSocket → SessionManager.awaitAnswer(code)
3. SessionManager → EventBus.emit(QuestionAsked(code, tour, qNum))
4. TelegramAdapter слушает EventBus → sendMessage(chatId, "Тур 1 · Вопрос 1")
5. Юзер пишет ответ в Telegram
6. TelegramAdapter получает ответ → SessionManager.submitAnswer(code, answer)
7. SessionManager → EventBus.emit(AnswerSubmitted(code, answer))
8. GameWebSocket слушает EventBus → push в WS: answer_received
9. TV делает fuzzy-сверку → TV → WS: answer_result
10. GameWebSocket → SessionManager.markAnswered(code)
11. SessionManager → EventBus.emit(AnswerResult(code, correct))
12. TelegramAdapter → sendMessage(chatId, "✅ Правильно!")
```

### 4.3 EventBus

```kotlin
// Внутренние события сервера
sealed class GameEvent {
    data class SessionCreated(val code: String) : GameEvent()
    data class PlayerConnected(val code: String, val chatId: Long) : GameEvent()
    data class GameStarted(val code: String) : GameEvent()
    data class QuestionAsked(val code: String, val tour: Int, val question: Int) : GameEvent()
    data class AnswerSubmitted(val code: String, val answer: String) : GameEvent()
    data class AnswerResult(val code: String, val correct: Boolean) : GameEvent()
    data class GameFinished(val code: String, val score: Int, val total: Int) : GameEvent()
    data class SessionExpired(val code: String) : GameEvent()
}
```

### 4.4 Сессии

```kotlin
data class GameSession(
    val code: String,
    var status: SessionStatus,
    var telegramChatId: Long? = null,
    var lastAnswer: String? = null,
    val createdAt: Instant = Instant.now(),
    var lastActivityAt: Instant = Instant.now(),
    // Новое в V2:
    var wsConnection: WebSocketSession? = null  // ссылка на WS TV-клиента
)

enum class SessionStatus {
    WAITING,           // создана, ждём ввода кода в Telegram
    CONNECTED,         // пользователь ввёл код
    PLAYING,           // игра идёт
    AWAITING_ANSWER,   // ТВ показал вопрос, ждём ответ
    ANSWERED,          // пользователь ответил
    BETWEEN_QUESTIONS, // пауза между вопросами
    FINISHED           // игра завершена
}
```

---

## 5. Docker

### 5.1 Dockerfile

```dockerfile
FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
COPY build/libs/game-server-all.jar app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
```

### 5.2 docker-compose.yml (MVP)

```yaml
version: "3.8"

services:
  game-server:
    build: .
    ports:
      - "8080:8080"
    environment:
      - TELEGRAM_BOT_TOKEN=${TELEGRAM_BOT_TOKEN}
      - SERVER_PORT=8080
      - SERVER_HOST=0.0.0.0
      - SESSION_TTL=300
    restart: unless-stopped
```

### 5.3 Локальная разработка

```bash
# Сборка
cd ~/Projects/quiz-telegram-bot
./gradlew shadowJar    # fat-jar
docker build -t mozgva-game-server .

# Запуск
export TELEGRAM_BOT_TOKEN="8663370274:..."
docker compose up -d

# Проверка WebSocket (localhost)
wscat -c ws://localhost:8080/ws
# → отправить: {"type":"create_session"}
# → получить: {"type":"session_created","code":"450385"}

# TV в эмуляторе цепляется к:
# ws://10.0.2.2:8080/ws   (из Android эмулятора)
# ws://192.168.0.X:8080/ws (из реального устройства, локальная сеть)
```

### 5.4 Продакшен-деплой (для девопса)

```yaml
# docker-compose.prod.yml
services:
  game-server:
    image: registry.example.com/mozgva-game-server:latest
    ports:
      - "8080:8080"
    environment:
      - TELEGRAM_BOT_TOKEN=${TELEGRAM_BOT_TOKEN}
      - SERVER_HOST=0.0.0.0
    restart: always

  # TLS termination через Caddy (проще чем nginx)
  caddy:
    image: caddy:alpine
    ports:
      - "80:80"
      - "443:443"
    volumes:
      - ./Caddyfile:/etc/caddy/Caddyfile
    depends_on:
      - game-server

# Caddyfile:
# quiz.example.com {
#     reverse_proxy game-server:8080
# }
```

TV будет подключаться к: `wss://quiz.example.com/ws`

---

## 6. Клиентская сторона (Android TV)

### 6.1 Новый WebSocket-клиент

```kotlin
// WsBotApi.kt (новый файл в TV-приложении)
class WsBotApi(private val serverUrl: String = "ws://10.0.2.2:8080/ws") : AutoCloseable {

    private val client = HttpClient(OkHttp) {
        install(WebSockets)
        install(ContentNegotiation) { json(Json { ignoreUnknownKeys = true }) }
    }

    private var session: WebSocketSession? = null

    // Подключиться и слушать события
    suspend fun connect(onEvent: (ServerMessage) -> Unit) {
        client.webSocket(serverUrl) {
            session = this
            for (frame in incoming) {
                if (frame is Frame.Text) {
                    val msg = Json.decodeFromString<ServerMessage>(frame.readText())
                    onEvent(msg)
                }
            }
        }
    }

    // Отправить сообщение на сервер
    suspend fun send(message: ClientMessage) {
        val json = Json.encodeToString(message)
        session?.send(Frame.Text(json))
    }
}
```

### 6.2 Интеграция с GameViewModel

```kotlin
// GameViewModel.kt — изменения
class GameViewModel(application: Application) : AndroidViewModel(application) {

    // Было: private val botApi: BotApi = KtorBotApi(app)
    // Стало:
    private val wsApi = WsBotApi()
    private var currentCode: String? = null

    init {
        viewModelScope.launch {
            wsApi.connect { event ->
                handleServerEvent(event)
            }
        }
    }

    private fun handleServerEvent(event: ServerMessage) {
        when (event.type) {
            "session_created" -> {
                currentCode = event.code
                _state.value = _state.value.copy(
                    screen = Screen.PAIRING,
                    sessionCode = event.code
                )
            }
            "player_connected" -> {
                _state.value = _state.value.copy(pairingReady = true)
            }
            "answer_received" -> {
                val userAnswer = event.answer ?: return
                val correct = fuzzyMatch(userAnswer, currentQuestion.correctAnswer)
                _state.value = _state.value.copy(
                    screen = Screen.ANSWERED,
                    lastAnswer = userAnswer,
                    lastAnswerCorrect = correct
                )
                viewModelScope.launch {
                    wsApi.send(ClientMessage("answer_result", currentCode, correct = correct))
                }
            }
            // ... остальные события
        }
    }

    fun selectGame(game: Game) {
        viewModelScope.launch {
            wsApi.send(ClientMessage("create_session"))
        }
    }
}
```

### 6.3 Fallback на HTTP

На время миграции `KtorBotApi.kt` остаётся. Можно переключать режим через флаг:

```kotlin
val useWebSocket = true // feature flag
val botApi = if (useWebSocket) WsBotApi() else KtorBotApi(app)
```

---

## 7. Ответы на вопросы

### Нужен ли выделенный сервер?

**Да.** Но он эволюционирует из текущего бота. Бот уже на Ktor — мы не пишем с нуля, а «приподнимаем» его.

### Нужны ли WebSocket'ы?

**Да.** Заменят 9 HTTP-ручек на одно постоянное соединение с мгновенным push'ем событий. Без WebSocket — либо polling (латенси до 2с), либо постоянные переподключения.

### Нужен ли Redis?

**Нет, для альфы не нужен.** In-memory сессий достаточно. Ktor + корутины отлично держат сотни одновременных WS-соединений. Redis понадобится только при горизонтальном скейлинге (несколько инстансов) — это далеко не альфа-сценарий.

### Нужна ли база данных?

**Нет, для альфы не нужна.** Сессии живут в памяти. История игр пока не нужна. Логи пишем в stdout → Docker их собирает.

### Docker?

**Да, с первого дня.** Один Dockerfile + docker-compose.yml. Локально тестируем на `localhost`, продакшен — devops меняет `wss://quiz.example.com`.

---

## 8. План действий (ближайшие шаги)

- [x] 1. Утвердить эту спецификацию
- [x] 2. Добавить WebSocket в Ktor-сервер (бот) — `GameWebSocket.kt`
- [x] 3. Добавить `EventBus` и event-driven `SessionManager`
- [x] 4. Реализовать `WsBotApi` на TV-стороне
- [x] 5. Интегрировать `WsBotApi` в `GameViewModel` с feature flag
- [x] 6. Протестировать на эмуляторе (`ws://10.0.2.2:8080/ws`)
- [x] 7. Dockerfile + docker-compose.yml
- [x] 8. Протестировать локально через Docker
- [x] 9. Смерджить в master
- [ ] 10. (devops) Деплой на VPS + домен
- [ ] 11. Переключить TV на `wss://quiz.example.com/ws`

---

## 9. Риски и контрибьюция

| Риск | Митигация |
|---|---|
| WebSocket нестабилен на реальном ТВ | Feature-flag для отката на HTTP |
| Docker сложно для локальной разработки | Оставить `./run-bot.sh` как альтернативу |
| Сложный EventBus убивает простоту MVP | EventBus — просто `MutableSharedFlow<GameEvent>`, не Kafka |
| WS-клиент в Android сырой | Ktor WebSocket client — стабильный, проверен |

---

## 10. Связанные файлы

| Файл | Что внутри |
|---|---|
| `pub-quiz-tv/.../ARCHITECTURE.md` | Текущая архитектура TV (V1) |
| `quiz-telegram-bot/README.md` | Текущая архитектура бота (V1) |
| `quiz-telegram-bot/api-contract/CONTRACT.md` | HTTP API-контракт |
| `quiz-telegram-bot/api-contract/src/.../BotApi.kt` | Kotlin-интерфейс API |
| `pub-quiz-tv/.../KtorBotApi.kt` | HTTP-клиент на TV |
| `pub-quiz-tv/.../GameViewModel.kt` | Вся логика игры на TV |

---

## 11. Reconnection (переподключение)

WS-соединение может упасть посреди игры: моргнула сеть, сервер перезапустился, ТВ вышел из сна.

### 11.1 Стратегия на TV

```
Потеря соединения
  │
  ├─ Попытка 1: переподключение через 1с
  ├─ Попытка 2: через 2с
  ├─ Попытка 3: через 4с
  ├─ Попытка 4+: через 15с (максимум)
  │
  └─ После подключения:
      └─ TV → Server: {"type": "reconnect", "code": "450385"}
```

### 11.2 Поведение сервера при reconnect

```
Сервер получает reconnect
  │
  ├─ Сессия найдена и жива → восстанавливаем WS-ссылку
  │   └─ Server → TV: {"type": "reconnected", "code": "450385", "status": "PLAYING"}
  │
  ├─ Сессия найдена, но истекла (TTL 5 мин)
  │   └─ Server → TV: {"type": "session_expired", "code": "450385"}
  │   └─ TV показывает «Сессия истекла» → возврат в лобби
  │
  └─ Сессия не найдена
      └─ Server → TV: {"type": "error", "message": "Session not found"}
      └─ TV показывает «Ошибка» → возврат в лобби
```

### 11.3 Сообщения (дополнение к протоколу)

```json
// TV → Server
{"type": "reconnect", "code": "450385"}

// Server → TV
{"type": "reconnected", "code": "450385", "status": "PLAYING"}
```

### 11.4 Важно

- При reconnect'е сервер **не перезапускает** игровой цикл — он просто восстанавливает WS-канал
- Если вопрос был активен (AWAITING_ANSWER) и ответ уже получен — сервер сразу пушит `answer_received` после `reconnected`
- Таймер на TV работает локально (не зависит от сервера) — reconnect не сбрасывает таймер вопроса

---

## 12. Валидация сообщений и конечный автомат сессии

### 12.1 Конечный автомат (State Machine)

```
                    ┌─────────────┐
                    │   WAITING   │ ← создана, ждём код из Telegram
                    └──────┬──────┘
                           │ [connect: юзер ввёл код]
                           ↓
                    ┌─────────────┐
                    │  CONNECTED  │ ← код принят, ждём ОК на ТВ
                    └──────┬──────┘
                           │ [start: ТВ нажал ОК]
                           ↓
                    ┌─────────────┐
              ┌─────│   PLAYING   │←──────────────────────┐
              │     └──────┬──────┘                       │
              │            │ [next_question: ТВ показал]   │
              │            ↓                              │
              │     ┌──────────────┐                      │
              │     │AWAITING_ANSWER│ ← ждём ответ в TG   │
              │     └──────┬───────┘                      │
              │            │ [submitAnswer: юзер ответил]  │
              │            ↓                              │
              │     ┌──────────────┐                      │
              │     │   ANSWERED   │ ← ответ получен      │
              │     └──────┬───────┘                      │
              │            │ [answer_result: ТВ показал]   │
              │            ↓                              │
              │     ┌──────────────────┐                  │
              │     │BETWEEN_QUESTIONS │ ← пауза          │
              │     └──────┬───────────┘                  │
              │            │ [next_question: след. вопрос] │
              │            └──────────────────────────────┘
              │
              │ [finish: игра завершена]
              ↓
       ┌──────────────┐
       │   FINISHED   │ ← конец игры
       └──────────────┘

   Любой статус ──[expire: TTL 5 мин]──→ (удаляется)
```

### 12.2 Разрешённые переходы

| Откуда | Действие | Куда |
|---|---|---|
| `WAITING` | `connect` (юзер ввёл код) | `CONNECTED` |
| `CONNECTED` | `start` (ТВ нажал ОК) | `PLAYING` |
| `PLAYING` | `next_question` | `AWAITING_ANSWER` |
| `AWAITING_ANSWER` | `submit_answer` (юзер ответил) | `ANSWERED` |
| `ANSWERED` | `answer_result` | `BETWEEN_QUESTIONS` |
| `BETWEEN_QUESTIONS` | `next_question` | `AWAITING_ANSWER` |
| `PLAYING` / `BETWEEN_QUESTIONS` | `finish` | `FINISHED` |
| Любой | `expire` (TTL) | удаление |

### 12.3 Валидация на сервере

```kotlin
// GameWebSocket.kt — проверка перед обработкой сообщения
fun validateState(session: GameSession, expected: SessionStatus, action: String): Boolean {
    if (session.status != expected) {
        sendError(session, "Invalid state for '$action': expected $expected, got ${session.status}")
        return false
    }
    return true
}

// Пример:
"next_question" -> {
    if (!validateState(session, SessionStatus.PLAYING, "next_question")
        && !validateState(session, SessionStatus.BETWEEN_QUESTIONS, "next_question")) return
    // ... обработка
}
```

### 12.4 Валидация JSON

- Невалидный JSON → `{"type": "error", "message": "Invalid JSON: ..."}`
- Неизвестный `type` → `{"type": "error", "message": "Unknown message type: ..."}`
- Отсутствует обязательное поле → `{"type": "error", "message": "Missing required field: code"}`
- Соединение не разрывается при ошибке — только сообщение `error`

---

## 13. Health Check

```
GET /health
→ 200 {"status": "ok", "sessions": 3, "uptime": 3600}
```

Используется:
- Docker healthcheck (`HEALTHCHECK` в Dockerfile)
- Балансировщиком (будущее) — проверять живы ли инстансы
- Девопсом для мониторинга

### 13.1 Docker HEALTHCHECK

```dockerfile
HEALTHCHECK --interval=30s --timeout=3s --retries=3 \
    CMD wget -qO- http://localhost:8080/health || exit 1
```

---

## 14. Сборка fat-jar (shadowJar)

Текущий `build.gradle.kts` бота собирает тонкий jar (без зависимостей). Для Docker нужен fat-jar со всеми зависимостями.

### 14.1 Изменения в `build.gradle.kts`

```kotlin
// quiz-telegram-bot/build.gradle.kts
plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    id("com.github.johnrengelman.shadow") version "8.1.1"
    application
}

application {
    mainClass.set("com.mozgva.quizbot.ApplicationKt")
}

// Настройка shadowJar
tasks.shadowJar {
    archiveBaseName.set("game-server")
    archiveClassifier.set("all")
    mergeServiceFiles()
}
```

### 14.2 Команды сборки

```bash
# Fat-jar для Docker
./gradlew shadowJar
# → build/libs/game-server-all.jar

# Локальный запуск (без Docker)
java -jar build/libs/game-server-all.jar
```

---

## 15. Логирование

### 15.1 Формат логов

Все логи — структурированные, в stdout (Docker их собирает):

```
[2026-07-29 14:32:01] [SERVER] Server started on 0.0.0.0:8080
[2026-07-29 14:32:01] [TG] Telegram adapter: OK (bot @quiz_pair_bot)
[2026-07-29 14:32:15] [WS] ← connected: session=abc123
[2026-07-29 14:32:15] [Session] 450385: created
[2026-07-29 14:32:15] [WS → TV] 450385: session_created
[2026-07-29 14:32:42] [TG ←] chatId=123456: "450385"
[2026-07-29 14:32:42] [Session] 450385: WAITING → CONNECTED (chatId=123456)
[2026-07-29 14:32:42] [WS → TV] 450385: player_connected
[2026-07-29 14:32:50] [WS ← TV] 450385: start_game
[2026-07-29 14:32:50] [Session] 450385: CONNECTED → PLAYING
[2026-07-29 14:32:50] [TG →] chatId=123456: "🎮 Игра началась!"
...
[2026-07-29 14:35:00] [Session] Очистка: удалено 2 неактивных сессий (TTL 300с)
```

### 15.2 Уровни логирования

| Уровень | Что логируется |
|---|---|
| INFO | Старт сервера, создание/удаление сессий, connect/disconnect |
| DEBUG | Все WS-сообщения (type + code), переходы состояний |
| WARN | Невалидные сообщения, ошибки Telegram API |
| ERROR | Краши соединений, критические ошибки |

### 15.3 Просмотр логов в Docker

```bash
docker compose logs -f          # все логи
docker compose logs -f game-server  # только сервер
```

---

## 16. Graceful Degradation (сервер без Telegram)

Сервер должен запускаться даже если Telegram-токен не задан или Telegram API недоступен.

### 16.1 Поведение

```kotlin
// Application.kt — псевдокод
fun main() {
    val token = System.getenv("TELEGRAM_BOT_TOKEN")
    val telegramAdapter = if (token != null) {
        println("[TG] Telegram adapter: OK")
        TelegramAdapter(token, sessionManager, eventBus)
    } else {
        println("[TG] ⚠️ TELEGRAM_BOT_TOKEN not set — pairing disabled")
        null // No-op adapter
    }
    
    // Сервер стартует в любом случае
    startServer(sessionManager, eventBus, telegramAdapter)
}
```

### 16.2 Что работает без Telegram

| Функция | Без Telegram |
|---|---|
| WS-соединение TV | ✅ Да |
| Health check `/health` | ✅ Да |
| Создание сессии (`create_session`) | ✅ Да (код генерируется) |
| Pairing (player_connected) | ❌ Нет (некому ввести код) |
| Игровой цикл | ❌ Нет (нет игрока) |

### 16.3 Use-case

Полезно для:
- Локальной разработки WS-клиента без Telegram
- CI/CD (юнит-тесты сервера без токена)
- Быстрой проверки WS-протокола через `wscat`

---

## 17. Сборка TV-клиента: debug vs release

### 17.1 Как это работает в Android

Android из коробки имеет два build types:

| | **debug** | **release** |
|---|---|---|
| **Подпись** | Debug-ключ (авто) | Твой release-ключ |
| **Минификация** | Выкл | R8/ProGuard |
| **Отладка** | `android:debuggable=true` | `false` |
| **Кому** | Тебе (локально, эмулятор, своё ТВ) | Всем (Play Store / APK) |

Через `buildConfigField` мы задаём разные URL для каждого типа:

```kotlin
// pub-quiz-tv/app/build.gradle.kts
android {
    buildTypes {
        debug {
            buildConfigField("String", "SERVER_URL", "\"ws://10.0.2.2:8080/ws\"")
            buildConfigField("Boolean", "USE_WEBSOCKET", "true")
        }
        release {
            buildConfigField("String", "SERVER_URL", "\"wss://quiz.example.com/ws\"")
            buildConfigField("Boolean", "USE_WEBSOCKET", "true")
            isMinifyEnabled = true
            proguardFiles(...)
        }
    }
}
```

### 17.2 Использование в коде

```kotlin
// GameViewModel.kt — автоматически подхватывает нужный URL
class GameViewModel(application: Application) : AndroidViewModel(application) {
    private val serverUrl = BuildConfig.SERVER_URL
    // debug:   ws://10.0.2.2:8080/ws
    // release: wss://quiz.example.com/ws

    private val wsApi = if (BuildConfig.USE_WEBSOCKET) {
        WsBotApi(serverUrl)
    } else {
        null // fallback на HTTP (временно)
    }
}
```

### 17.3 Процесс тестирования и публикации

```
Ты меняешь код → ./gradlew assembleDebug
  │
  ├─ debug APK: app/build/outputs/apk/debug/app-debug.apk
  │   └─ Устанавливаешь на эмулятор/ТВ, тестируешь
  │       ws://10.0.2.2:8080/ws (эмулятор)
  │       ws://192.168.0.X:8080/ws (реальное ТВ в локальной сети)
  │
  └─ Всё работает → ./gradlew assembleRelease
      └─ release APK: app/build/outputs/apk/release/app-release.apk
          └─ wss://quiz.example.com/ws
          └─ Готов к загрузке в Play Console
```

### 17.4 Смена URL без пересборки (опционально)

Можно добавить экран настроек на TV для ручного ввода URL сервера. Полезно для тестирования:

```kotlin
// SharedPreferences, сохраняется между сессиями
val prefs = application.getSharedPreferences("mozgva", Context.MODE_PRIVATE)
val customUrl = prefs.getString("server_url", null)
val serverUrl = customUrl ?: BuildConfig.SERVER_URL
```

Это позволит на одном и том же debug APK тестировать:
- `ws://10.0.2.2:8080/ws` (эмулятор)
- `ws://192.168.0.11:8080/ws` (реальное ТВ, локальная сеть)
- `wss://staging.example.com/ws` (стенд перед продакшеном)

---

## 18. Технический долг: удаление HTTP API

### 18.1 Что нужно удалить ПОСЛЕ стабилизации WebSocket

| Компонент | Файл | Когда удалять |
|---|---|---|
| HTTP-ручки сервера | `ApiRoutes.kt` (POST/GET `/api/session/...`) | После Этапа 1, когда WS стабилен |
| HTTP-клиент TV | `KtorBotApi.kt` | После Этапа 1, когда WS стабилен |
| HTTP polling в VM | `GameViewModel.kt` (весь код `botApi.*`) | Вместе с KtorBotApi |
| Feature-flag | `BuildConfig.USE_WEBSOCKET`, `useWebSocket` | Когда HTTP не нужен |
| API-контракт (HTTP) | `api-contract/BotApi.kt` (интерфейс) | После удаления HTTP-ручек |

### 18.2 Критерии готовности к удалению

- [ ] Все пользовательские сценарии проходят через WS без ошибок
- [ ] Reconnection работает стабильно
- [ ] 0 обращений к HTTP-ручкам в логах за 48 часов
- [ ] Альфа-тестеры подтвердили стабильность

### 18.3 Что останется после удаления HTTP

- `GET /health` — health check (не часть game API)
- `webSocket("/ws")` — единственный game-эндпоинт
- `SessionManager` — без изменений
- `ApiRoutes.kt` — удаляется целиком
- `BotApi.kt` (интерфейс) — удаляется. WS-сообщения описаны в `protocol/Messages.kt`

---

## 19. Локальное тестирование: полный сценарий

### 19.1 Что должно получиться на выходе

После Этапа 1 ты сможешь:

```bash
# 1. Запустить сервер локально (Docker или java -jar)
export TELEGRAM_BOT_TOKEN="8663370274:..."
docker compose up -d

# 2. Запустить эмулятор Android TV
# 3. Установить debug APK на эмулятор

# 4. Пройти полный пользовательский сценарий:
#    - ТВ: лобби → выбрать игру → показ кода
#    - Telegram: отправить код → ✅ Соединено!
#    - ТВ: нажать ОК → игра началась
#    - Telegram: получать вопросы, отправлять ответы
#    - ТВ: видеть ответы мгновенно (WS push!)
#    - ТВ: финальные результаты
```

### 19.2 Чеклист локального тестирования

- [ ] Docker запускается (`docker compose up -d`)
- [ ] `GET /health` → 200
- [ ] TV подключается по WS (`ws://10.0.2.2:8080/ws`)
- [ ] Создаётся сессия → TV показывает код
- [ ] Telegram бот отвечает на `/start`
- [ ] Ввод кода в Telegram → pairing
- [ ] Полный игровой цикл (все вопросы)
- [ ] Reconnection: выключить Wi-Fi на 5 сек → игра продолжается
- [ ] Завершение игры → результаты на TV + сообщение в Telegram
- [ ] Неактивная сессия истекает через 5 мин

### 19.3 Что НЕ будет работать локально (и это ок)

| Сценарий | Почему |
|---|---|
| Реальное ТВ устройство → `localhost` | Нужен IP в локальной сети или деплой |
| WSS (шифрование) | Нужен домен + TLS-сертификат (будет на проде) |

---

## 20. Итоговый список секций

| # | Секция | Статус |
|---|---|---|
| 1 | Мотивация | ✅ |
| 2 | План миграции (3 этапа) | ✅ |
| 3 | WebSocket-протокол | ✅ |
| 4 | Серверная архитектура | ✅ |
| 5 | Docker | ✅ |
| 6 | Клиентская сторона (Android TV) | ✅ |
| 7 | Ответы на вопросы (Redis, БД) | ✅ |
| 8 | План действий | ✅ |
| 9 | Риски | ✅ |
| 10 | Связанные файлы | ✅ |
| 11 | Reconnection | ✅ |
| 12 | Валидация + конечный автомат | ✅ |
| 13 | Health check | ✅ |
| 14 | Сборка fat-jar (shadowJar) | ✅ |
| 15 | Логирование | ✅ |
| 16 | Graceful degradation (без Telegram) | ✅ |
| 17 | Сборка TV: debug vs release | ✅ |
| 18 | Техдолг: удаление HTTP API | ✅ |
| 19 | Локальное тестирование | ✅ |
| 20 | Итоговый список секций | ✅ |
