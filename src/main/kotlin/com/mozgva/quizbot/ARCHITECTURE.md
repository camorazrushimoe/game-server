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
     │                          │                            │
     │                          │←─ POST .../next-question ─┤ (вопрос 1)
     │←─ "Тур 1 · Вопрос 1" ───┤                            │
     │                          │                            │
     ├─ "Париж" ───────────────→│ (AWAITING_ANSWER)         │
     │←─ "✅ Ответ принят!" ───┤                            │
     │                          │←─ GET .../answer ─────────┤ (polling)
     │                          ├─ ответ: "Париж" ──────────→│
     │                          │←─ POST .../answer-result ─┤
     │←─ "✅ Правильно!" ──────┤                            │
     │                          │                            │
     │  ... (след. вопросы) ...│                            │
     │                          │←─ POST .../finish ────────┤
     │←─ "Игра завершена!" ────┤                            │
```

## Два канала в одном процессе

| Канал | Технология | Порт/адрес |
|---|---|---|
| Telegram Bot | Ktor HttpClient + long-polling | `api.telegram.org` |
| HTTP API для ТВ | Ktor Server (Netty) | `0.0.0.0:8080` |

Оба канала разделяют `SessionManager` (in-memory `ConcurrentHashMap`).

## Статусы сессии и поведение бота

| Статус | Когда | Ответ бота на сообщение |
|---|---|---|
| `WAITING` | Сессия создана, ждём код | (нет сессии → дефолт / попытка кода) |
| `CONNECTED` | Код введён, ждём ОК на ТВ | (не должен получать сообщения) |
| `PLAYING` | Игра стартовала, вопрос скоро появится | «Игра идёт! Жди вопрос на ТВ» |
| `AWAITING_ANSWER` | ТВ показал вопрос, ждём ответ | Принимает ответ → `ANSWERED` |
| `ANSWERED` | Ответ получен, ТВ показывает результат | «Ответ уже принят» |
| `BETWEEN_QUESTIONS` | Пауза между вопросами | «Нажми ОК на ТВ для след. вопроса» |
| `FINISHED` | Игра завершена | «Игра завершена! Запусти новую» |

```
WAITING → CONNECTED → PLAYING → AWAITING_ANSWER ↔ ANSWERED → ... → FINISHED
                                    ↕
                              BETWEEN_QUESTIONS
```

## In-memory сессии

```kotlin
SessionManager {
    sessions: ConcurrentHashMap<String, GameSession>

    createSession(): GameSession    // 6-значный код
    getSession(code): GameSession?
    getSessionByChatId(chatId): GameSession?
    connectSession(code, chatId)    // WAITING → CONNECTED
    startGame(code)                 // CONNECTED → PLAYING
    awaitAnswer(code)               // → AWAITING_ANSWER
    submitAnswer(code, answer)      // AWAITING_ANSWER → ANSWERED
    fetchAnswer(code): String?      // забрать ответ (для API polling)
    betweenQuestions(code)          // → BETWEEN_QUESTIONS
    finishGame(code)                // → FINISHED
    cleanupExpired(ttl=300s)
}
```

## Эндпоинты HTTP API

| Метод | Путь | Описание |
|---|---|---|
| `POST` | `/api/session` | Создать сессию |
| `GET` | `/api/session/{code}` | Статус сессии |
| `POST` | `/api/session/{code}/start` | Начать игру |
| `POST` | `/api/session/{code}/next-question?tour=N&question=M` | Новый вопрос |
| `POST` | `/api/session/{code}/between` | Между вопросами |
| `GET` | `/api/session/{code}/answer` | Polling: получить ответ юзера |
| `POST` | `/api/session/{code}/answer-result?correct=true` | Результат ответа |
| `POST` | `/api/session/{code}/new-tour?tour=N` | Новый тур |
| `POST` | `/api/session/{code}/finish?score=N&total=M` | Завершить игру |
