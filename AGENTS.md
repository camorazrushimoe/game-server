# Game Server — Ktor-сервер для Pub Quiz TV

Сервер для связи Android TV и Telegram-бота. Управляет игровыми сессиями, маршрутизирует WS-сообщения.

> 🆕 **V2:** WebSocket + EventBus + Docker. HTTP API — legacy (будет удалён).

## Быстрый старт

```bash
# Docker (рекомендуется)
export TELEGRAM_BOT_TOKEN="твой_токен"
docker compose up -d
curl http://localhost:8080/health  # → {"status":"ok"}

# Локально без Docker (быстрая разработка)
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./run-bot.sh
```

## Стек

- **Kotlin**, Ktor + Netty (HTTP + WebSocket)
- `kotlinx-serialization-json`
- `kotlinx-coroutines` + `SharedFlow` (EventBus)
- Docker-упаковка (fat-jar через shadowJar)
- Telegram Bot API через long-polling

## Эндпоинты

| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/health` | Health check |
| `WS` | `/ws` | WebSocket для TV-клиента |
| `POST` | `/api/session` | HTTP API (legacy) |
| `GET/POST` | `/api/session/{code}/*` | HTTP API (legacy) |

## Структура

```
src/main/kotlin/com/mozgva/quizbot/
├── Application.kt              ← точка входа: HTTP + WS + health + Telegram
├── ws/
│   └── GameWebSocket.kt        ← WS-обработчик + state machine валидация
├── events/
│   └── EventBus.kt             ← внутренняя шина событий (SharedFlow)
├── protocol/
│   └── Messages.kt             ← типы WS-сообщений (ClientMessage, ServerMessage, GameEvent)
├── session/
│   └── SessionManager.kt       ← управление сессиями (event-driven)
├── api/
│   └── ApiRoutes.kt            ← REST API (legacy, будет удалён)
└── telegram/
    └── BotHandler.kt           ← Telegram long-polling
```

## Архитектура V2

```
📺 TV ←──WebSocket──→ 🖥️ Server (Ktor, :8080) ←──Polling──→ 📱 Telegram Bot API
```

- TV использует `WsBotApi` (WebSocket) с авто-реконнектом
- EventBus (SharedFlow) для внутренней коммуникации
- Graceful degradation: сервер работает без Telegram-токена
- Сессии in-memory, TTL 5 минут

## Сессия (конечный автомат)

```
WAITING → CONNECTED → PLAYING → AWAITING_ANSWER → ANSWERED → BETWEEN_QUESTIONS
                                                      ↓ (finish)
                                                  FINISHED
```

Серверная стейт-машина устойчива к рассинхрону: принимает сообщения в расширенном наборе состояний (AWAITING_ANSWER для `answer_result`, ANSWERED для `next_question`).

## Тесты

```bash
./gradlew test
# → ~30 тестов: EventBus, SessionManager, StateMachine
```

## Документация

| Файл | Что внутри |
|---|---|
| [DOCKER.md](DOCKER.md) | Docker-сборка и деплой |
| [docs/ARCHITECTURE-V2.md](docs/ARCHITECTURE-V2.md) | Полная спецификация WS-архитектуры |
| [docs/TECHDEBT.md](docs/TECHDEBT.md) | Технический долг |
| [.pi/hygiene/architecture.md](.pi/hygiene/architecture.md) | Краткий обзор компонентов |

## Технический долг

- Удалить HTTP API (ApiRoutes.kt) после стабилизации WS
- Заменить BotHandler на TelegramAdapter (EventBus-only)
- Добавить интеграционные WS-тесты

---
⚠️ **For AI agents:** if you change code related to this file — update this document.
Keep the file ≤200 lines. If more is needed — split into `.pi/hygiene/` sub-files.
