# Архитектура Quiz Telegram Bot

> ⚠️ **Связан с кодом.** Меняешь код → обнови этот файл.

## Поток управления

```
📱 Telegram                🤖 Бот (Ktor)                📺 Pub Quiz TV
     │                          │                            │
     ├─ "привет" ──────────────→│                            │
     │←─ дефолтный ответ ──────┤                            │
     │                          │                            │
     │                          │←─ POST /api/session ──────┤
     │                          ├─ создаёт код "450385" ────→│
     │                          │                         Pair Screen
     │                          │←─ GET /api/session/450385─┤ (polling 2с)
     │                          │                            │
     ├─ "450385" ──────────────→│                            │
     │                          ├─ связывает chatId + код    │
     │←─ "✅ Соединено!" ──────┤                            │
     │                          ├─ ответ: CONNECTED ────────→│
     │                          │                         "Нажми ОК"
     │                          │←─ POST .../450385/start ──┤
     │←─ "🎮 Игра началась!" ──┤                            │
     │                          │                         Игра стартует
```

## Два канала в одном процессе

Бот работает в одном JVM-процессе, объединяя:

| Канал | Технология | Порт/адрес |
|---|---|---|
| Telegram Bot | Ktor HttpClient + long-polling | `api.telegram.org` |
| HTTP API для ТВ | Ktor Server (Netty) | `0.0.0.0:8080` |

Оба канала разделяют `SessionManager` (in-memory `ConcurrentHashMap`).

## In-memory сессии

```kotlin
SessionManager {
    sessions: ConcurrentHashMap<String, GameSession>

    createSession(): GameSession    // генерирует 6-значный код
    getSession(code): GameSession?  // поиск по коду
    connectSession(code, chatId)    // WAITING → CONNECTED
    startGame(code)                 // CONNECTED → PLAYING
    finishGame(code)                // PLAYING → FINISHED
    cleanupExpired(ttl=300s)        // удаляет просроченные
}
```

**Статусы:** `WAITING → CONNECTED → PLAYING → FINISHED`

## Эндпоинты HTTP API

| Метод | Путь | Ответ | Описание |
|---|---|---|---|
| `POST` | `/api/session` | `201 { code, status }` | Создать сессию (ТВ перед показом кода) |
| `GET` | `/api/session/{code}` | `200 { code, status }` | Проверить статус (polling с ТВ) |
| `POST` | `/api/session/{code}/start` | `200 { code, status }` | Начать игру (после нажатия ОК на ТВ) |

Ошибки: `404` — код не найден, `409` — неверный статус для операции.

## Telegram Bot Handler

- **Метод:** `getUpdates` long-polling (timeout=30с)
- **Обработка сообщений:**
  - `6 цифр` → попытка подключения к сессии
  - Любое другое → дефолтный ответ-приглашение
- **Отправка:** `sendMessage` с `parse_mode=HTML`

## Зависимости

| Библиотека | Для чего |
|---|---|
| `ktor-server-netty` | HTTP API для ТВ |
| `ktor-server-content-negotiation` | JSON-сериализация ответов |
| `ktor-client-cio` | HTTP-клиент для Telegram API |
| `kotlinx-serialization-json` | Парсинг/генерация JSON |
| `kotlinx-coroutines` | Асинхронность (polling + API) |
| `logback-classic` | Логирование |

## Запуск

```bash
export TELEGRAM_BOT_TOKEN="..."
./run-bot.sh
# или
./gradlew run
```

HTTP API будет доступен на `http://localhost:8080`.
