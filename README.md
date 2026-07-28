# Mozgva Game Server — Ktor-сервер с WebSocket

Сервер для связи Android TV и Telegram-бота. Управляет игровыми сессиями, маршрутизирует сообщения между клиентами.

> ⚠️ **Связан с кодом.** Меняешь код → обнови этот файл и `docs/ARCHITECTURE-V2.md`.

## Архитектура V2 (текущая)

**TV ↔ WebSocket ↔ Server (Docker) ↔ Telegram Bot API**

- WebSocket заменяет HTTP polling — мгновенный push событий
- EventBus (SharedFlow) для внутренней коммуникации
- SessionManager event-driven
- Docker-упаковка (один контейнер, порт 8080)
- Graceful degradation: сервер работает без Telegram-токена

**Спецификация:** `docs/ARCHITECTURE-V2.md`
**Техдолг:** `docs/TECHDEBT.md`

## Быстрый старт

```bash
# 1. Собрать fat-jar
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew shadowJar

# 2. Запустить в Docker
export TELEGRAM_BOT_TOKEN="твой_токен"
docker compose up -d

# 3. Проверить
curl http://localhost:8080/health
# → {"status":"ok","sessions":"0","uptime":"5"}

# 4. Локально без Docker (для быстрой разработки)
./run-bot.sh
```

## Эндпоинты

| Метод | Путь | Назначение |
|---|---|---|
| `GET` | `/health` | Health check |
| `WS` | `/ws` | 🆕 WebSocket для TV-клиента |
| `POST` | `/api/session` | HTTP API (legacy) |
| `GET` | `/api/session/{code}` | HTTP API (legacy) |
| ... | `/api/session/{code}/*` | HTTP API (legacy, будет удалён) |

## Структура

```
src/main/kotlin/com/mozgva/quizbot/
├── Application.kt           ← точка входа, HTTP + WS + health + Telegram
├── ws/
│   └── GameWebSocket.kt     ← 🆕 WS-обработчик + state machine валидация
├── events/
│   └── EventBus.kt          ← 🆕 Внутренняя шина событий (SharedFlow)
├── protocol/
│   └── Messages.kt          ← 🆕 Типы WS-сообщений + GameEvent
├── session/
│   └── SessionManager.kt    ← Управление сессиями (event-driven)
├── api/
│   └── ApiRoutes.kt         ← REST API (legacy, будет удалён)
└── telegram/
    └── BotHandler.kt        ← Telegram long-polling (станет TelegramAdapter)
```

## Как это работает (V2)

1. 📺 TV подключается через WebSocket к `ws://server/ws`
2. 📺 TV отправляет `{"type":"create_session"}` → сервер создаёт сессию, возвращает 6-значный код
3. 📱 Игрок отправляет код боту в Telegram
4. 🤖 Бот связывает Telegram-чат с сессией → EventBus пушит `PlayerConnected`
5. Сервер пушит `{"type":"player_connected"}` на TV через WS
6. 📺 Игрок нажимает ОК → TV отправляет `{"type":"start_game"}`
7. Игровой цикл: TV → `next_question`, юзер → ответ в Telegram → сервер → `answer_received` на TV
8. 📺 TV → `{"type":"finish_game"}` — конец

**Ключевое отличие от V1:** TV не делает HTTP polling. Сервер пушит `player_connected` и `answer_received` мгновенно через WebSocket.

## Зависимости

| Библиотека | Для чего |
|---|---|
| `ktor-server-netty` | HTTP + WebSocket сервер |
| `ktor-server-websockets` | 🆕 WebSocket |
| `ktor-client-cio` | HTTP клиент (Telegram API) |
| `kotlinx-serialization-json` | JSON |
| `kotlinx-coroutines` | Асинхронность + Flow |
| `logback-classic` | Логи |

## Тесты

```bash
./gradlew test
# → 30 тестов: EventBus, SessionManager, StateMachine
```

## Важные нюансы

1. **Сессии в памяти:** перезапуск = все сессии теряются. Для альфы норм.
2. **TTL сессий:** 5 минут бездействия. Сессия продлевается при любом взаимодействии.
3. **WebSocket vs HTTP:** WS — основной протокол. HTTP API оставлен для обратной совместимости.
4. **Без Telegram:** сервер стартует даже без токена (WS работает, pairing — нет).
5. **Docker:** health check каждые 30с через `GET /health`.
