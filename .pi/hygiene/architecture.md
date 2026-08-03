> 📁 **Hygiene:** [AGENTS.md](../AGENTS.md) → **architecture.md**

# Архитектура Game Server (V2: WebSocket)

## Компоненты и связи

```
📺 TV (Android)
    │ WebSocket (ws://)
    ↓
┌─────────────────────────────────┐
│         Application.kt          │  ← точка входа, запуск Ktor
│  ┌───────────┐  ┌────────────┐  │
│  │GameWebSocket│  │ ApiRoutes  │  │  ← HTTP API (legacy)
│  │ /ws        │  │ /api/...   │  │
│  └─────┬─────┘  └────────────┘  │
│        │                         │
│  ┌─────┴──────────────────────┐ │
│  │       EventBus             │ │  ← SharedFlow<GameEvent>
│  │  (внутренняя шина событий)  │ │
│  └─────┬──────────────────────┘ │
│        │                         │
│  ┌─────┴─────────┐  ┌─────────┐ │
│  │ SessionManager │  │BotHandler│ │  ← Telegram long-polling
│  │ (сессии)       │  │(legacy)  │ │
│  └───────────────┘  └────┬────┘ │
└──────────────────────────┼──────┘
                           │ HTTP (Bot API)
                           ↓
                     📱 Telegram
```

## Ключевые компоненты

### Application.kt
Точка входа. Конфигурирует Ktor: HTTP API, WebSocket (`/ws`), health check (`/health`).
Запускает Telegram long-polling (если задан `TELEGRAM_BOT_TOKEN`).
Graceful degradation: работает без токена (WS есть, pairing — нет).

### GameWebSocket.kt
Обработчик WS-соединений на `/ws`.
- Принимает `ClientMessage` (JSON), валидирует через state machine
- Отправляет `ServerMessage` (JSON) — push событий
- State machine: проверяет, что сообщение разрешено в текущем статусе сессии
- Устойчив к рассинхрону: AWAITING_ANSWER принимает `answer_result`, ANSWERED принимает `next_question`

### EventBus.kt
Внутренняя шина событий: `MutableSharedFlow<GameEvent>`.
Компоненты подписываются и публикуют события:
```
GameWebSocket → EventBus ← SessionManager → EventBus ← BotHandler
```
События: `SessionCreated`, `PlayerConnected`, `GameStarted`, `QuestionAsked`, `AnswerSubmitted`, `AnswerResult`, `GameFinished`, `SessionExpired`.

### SessionManager.kt
Управление сессиями в памяти. Event-driven.
- Статусы: `WAITING → CONNECTED → PLAYING → AWAITING_ANSWER → ANSWERED → BETWEEN_QUESTIONS → FINISHED`
- TTL: 5 минут бездействия → сессия удаляется
- Хранит: код сессии, статус, chatId Telegram, последний ответ, ссылку на WS-соединение

### Messages.kt (protocol)
Сериализуемые типы WS-сообщений:

```kotlin
// TV → Server
@Serializable sealed class ClientMessage {
    CreateSession, StartGame, NextQuestion, AnswerResult,
    BetSelected, FinishGame, Ping, Reconnect
}

// Server → TV
@Serializable sealed class ServerMessage {
    SessionCreated, PlayerConnected, AnswerReceived, Reconnected,
    SessionExpired, Pong, Error
}

// Внутренние события
@Serializable sealed class GameEvent { ... }
```

### BotHandler.kt (legacy)
Telegram long-polling. Принимает код сессии от игрока → связывает chatId с сессией.
Будет заменён на `TelegramAdapter` (EventBus-only).
Бот: `@quiz_pair_bot`.

### ApiRoutes.kt (legacy)
HTTP API: `POST /api/session`, `GET /api/session/{code}`, etc.
Будет удалён после стабилизации WS.

## Поток: полный игровой цикл

```
1. TV → WS: create_session
2. SessionManager: создаёт сессию WAITING, генерирует 6-значный код
3. Server → TV: session_created (код на экране)
4. Юзер в Telegram: отправляет код боту
5. BotHandler → SessionManager: связывает chatId с сессией → CONNECTED
6. EventBus: PlayerConnected → GameWebSocket → Server → TV: player_connected
7. TV → WS: start_game → SessionManager: PLAYING
8. Игровой цикл:
   TV → next_question → SessionManager: AWAITING_ANSWER
   Юзер → Telegram → BotHandler → SessionManager → ANSWERED
   EventBus: AnswerSubmitted → TV: answer_received
   TV → answer_result → SessionManager: BETWEEN_QUESTIONS
9. TV → finish_game → SessionManager: FINISHED
```

## Сборка и деплой

```bash
# Fat-jar (все зависимости внутри)
./gradlew shadowJar  # → build/libs/game-server-all.jar

# Docker
docker compose up -d  # порт 8080

# Health check
curl http://localhost:8080/health
```

## Тесты

| Файл | Что тестирует |
|---|---|
| `EventBusTest.kt` | Публикация/подписка на события |
| `SessionManagerTest.kt` | Жизненный цикл сессий, TTL, переходы |
| `GameWebSocketStateMachineTest.kt` | Валидация сообщений по статусам |

---
⚠️ **For AI agents:** if you change code related to this file — update this document.
Keep the file ≤150 lines. If more is needed — split into sub-files and update navigation.
