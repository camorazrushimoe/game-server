# Технический долг

> Создан в рамках миграции с HTTP на WebSocket (feature/websocket-server, feature/websocket-client).

## ⏳ Удалить HTTP API после стабилизации WS

| Файл | Что удалить | Критерий готовности |
|---|---|---|
| `ApiRoutes.kt` | Все HTTP-ручки `/api/session/*` | WS стабилен 48ч, 0 ошибок |
| `KtorBotApi.kt` (TV) | HTTP-клиент целиком | WS стабилен 48ч |
| `BotApi.kt` (контракт) | Интерфейс + typealias | HTTP-ручки удалены |
| `MockBotApi.kt` (TV-тесты) | Мок HTTP-клиента | Заменён на WS-мок |
| `GameViewModelTest.kt` | Тесты, использующие MockBotApi | Переписаны под WS |
| `buildConfigField USE_WEBSOCKET` | Feature-flag | HTTP удалён, флаг не нужен |

## 🧪 Добавить тесты

| # | Тест | Сложность | Статус |
|---|---|---|---|
| 1 | `WsBotApiTest` — интеграционный WS-тест (ktor-server-test-host) | Высокая | ⏳ TODO #WS-TEST |
| 2 | `GameViewModelWsTest` — полный сценарий через WS | Высокая | ⏳ TODO #WS-TEST |
| 3 | `GameWebSocketTest` — e2e WS-протокол (JSON → handler → JSON) | Высокая | ⏳ TODO #WS-TEST |

## 🧹 Общее

| Задача | Когда |
|---|---|
| Удалить `api-contract/BotApi.kt` | После удаления HTTP API |
| Удалить HTTP-колбэки из `Application.kt` | После удаления ApiRoutes |
| Убрать дублирующую логику WS/HTTP в `GameViewModel` | После удаления HTTP |
| Заменить `BotHandler` на `TelegramAdapter` (EventBus-only) | Этап 2 |
