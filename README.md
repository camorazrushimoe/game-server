# Quiz Telegram Bot — сервер сопряжения с Мозгва TV

Бот-прослойка между Telegram и Android TV игрой. Создаёт сессии, связывает игроков в Telegram с играми на ТВ через 6-значный код.

> ⚠️ **Связан с кодом.** Меняешь код → обнови этот файл и ARCHITECTURE.md.

## Быстрый старт

```bash
# 1. Установить токен
export TELEGRAM_BOT_TOKEN="8663370274:..."

# 2. Запустить
./run-bot.sh

# 3. Написать боту @quiz_pair_bot
```

HTTP API: `http://localhost:8080`

## Структура

```
src/main/kotlin/com/mozgva/quizbot/
├── Application.kt          ← точка входа, запуск HTTP + Telegram polling
├── ARCHITECTURE.md         ← архитектура и поток управления
├── session/
│   └── SessionManager.kt   ← in-memory сессии, 6-значные коды
├── api/
│   └── ApiRoutes.kt        ← REST API: /api/session
└── telegram/
    └── BotHandler.kt       ← Telegram long-polling, ответы

src/main/resources/
├── application.conf        ← конфигурация Ktor (порт 8080)
└── logback.xml             ← логирование
```

## Как это работает

1. 📺 ТВ делает `POST /api/session` → получает 6-значный код
2. 📺 ТВ показывает код и начинает polling `GET /api/session/{code}`
3. 📱 Игрок отправляет код боту в Telegram
4. 🤖 Бот связывает Telegram-чат с игровой сессией
5. 📺 Polling видит `CONNECTED` → игрок нажимает ОК
6. 📺 ТВ делает `POST /api/session/{code}/start`
7. 🤖 Бот отправляет «Игра началась!» в Telegram

## Зависимости

| Библиотека | Для чего |
|---|---|
| `ktor-server-netty` | HTTP сервер |
| `ktor-client-cio` | HTTP клиент (Telegram API) |
| `kotlinx-serialization-json` | JSON |
| `kotlinx-coroutines` | Асинхронность |
| `logback-classic` | Логи |

## Важные нюансы

1. **Сессии в памяти:** перезапуск бота = все сессии теряются. Для MVP норм.
2. **TTL сессий:** 5 минут бездействия. Сессия продлевается при каждом запросе от ТВ (ping, вопросы, ответы). Во время активной игры не истекает.
3. **Keep-alive:** `POST /api/session/{code}/ping` — ТВ пингует каждые 2 минуты во время игры.
3. **Локальный хостинг:** из эмулятора Android ТВ доступен через `10.0.2.2:8080`.
4. **Один процесс:** HTTP-сервер и Telegram polling работают в одной JVM, разделяя SessionManager.
