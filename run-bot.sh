#!/bin/bash
# Запуск Quiz Telegram Bot
# Токен читается из ~/.zshrc (TELEGRAM_BOT_TOKEN)

set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR"

# ── Проверка API-контракта ──
CONTRACT="$SCRIPT_DIR/api-contract/src/main/kotlin/mozgva/api/BotApi.kt"
if [ ! -f "$CONTRACT" ]; then
    echo "❌ API-контракт не найден: $CONTRACT"
    echo "   Создай файл с интерфейсом BotApi и SessionStatus"
    exit 1
fi
echo "✅ API-контракт: $CONTRACT"

# Java из Android Studio
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"

# Загружаем токен из .zshrc
if [ -z "$TELEGRAM_BOT_TOKEN" ]; then
    source ~/.zshrc 2>/dev/null || true
fi

if [ -z "$TELEGRAM_BOT_TOKEN" ]; then
    echo "❌ TELEGRAM_BOT_TOKEN не установлен!"
    echo "Добавь в ~/.zshrc: export TELEGRAM_BOT_TOKEN=\"твой_токен\""
    exit 1
fi

echo "🚀 Запуск Quiz Telegram Bot..."
echo "   HTTP API: http://0.0.0.0:8080"
echo ""

./gradlew run
