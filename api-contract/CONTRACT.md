# API-контракт между Pub Quiz TV и Game Server

> ⚠️ **HTTP API — legacy.** Основной протокол V2: WebSocket (`ws/GameWebSocket.kt`, `protocol/Messages.kt`).
> HTTP API (`api-contract/BotApi.kt`) будет удалён после стабилизации WS.

📁 `api-contract/src/main/kotlin/mozgva/api/BotApi.kt`

## Как это работает

```
quiz-telegram-bot/api-contract/   ← ЕДИНЫЙ ИСТОЧНИК ПРАВДЫ
        │
        ├── используется БОТОМ (реализация HTTP API)
        │
        └── используется TV-приложением (sourceSets в build.gradle.kts)
                pub-quiz-tv → typealias BotApi = mozgva.api.BotApi
```

## Как менять API

1. **Измени** `BotApi.kt` в `api-contract/`
2. **Обнови реализацию** в боте (HTTP-обработчики)
3. **Обнови KtorBotApi** в TV-приложении (если нужно)
4. **Запусти тесты**:
   ```bash
   # TV-приложение
   cd ~/Projects/pub-quiz-tv && ./gradlew test
   
   # Бот (если есть тесты)
   cd ~/Projects/quiz-telegram-bot && ./gradlew test
   ```
5. **Проверь вручную** (запусти бота + TV-приложение, пройди одну игру)

## Авто-проверки

- **TV-приложение**: `./gradlew preBuild` → `checkApiContract` — проверяет что контракт существует
- **Бот**: `./run-bot.sh` — проверяет что контракт существует перед запуском
- **CI (если будет)**: те же проверки на каждом PR

## Не забыть

- ⚠️ При добавлении нового метода в BotApi → обнови KtorBotApi и HTTP-обработчики бота
- ⚠️ При изменении протокола (формат ответов) → обнови SessionStatus
- ⚠️ Если что-то сломалось → проверь что `api-contract/` совпадает в обоих проектах
