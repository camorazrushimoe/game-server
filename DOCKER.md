# Docker для Mozgva Game Server

## Локальная разработка

```bash
# 1. Собрать fat-jar
export JAVA_HOME="/Applications/Android Studio.app/Contents/jbr/Contents/Home"
./gradlew shadowJar

# 2. Собрать Docker-образ
docker build -t mozgva-game-server .

# 3. Запустить
export TELEGRAM_BOT_TOKEN="твой_токен"
docker compose up -d

# 4. Проверить
curl http://localhost:8080/health
# → {"status":"ok","sessions":"0","uptime":"5"}

wscat -c ws://localhost:8080/ws
# → отправить: {"type":"create_session"}
# → получить: {"type":"session_created","code":"450385"}

# 5. Остановить
docker compose down
```

## Продакшен

```bash
# На VPS:
docker compose -f docker-compose.yml up -d

# С Caddy для TLS:
# docker compose -f docker-compose.yml -f docker-compose.prod.yml up -d
```
