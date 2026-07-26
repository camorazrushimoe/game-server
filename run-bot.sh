#!/bin/bash
# Запуск Quiz Telegram Bot
# Токен читается из ~/.zshrc (TELEGRAM_BOT_TOKEN)

set -e

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
cd "$SCRIPT_DIR"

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
