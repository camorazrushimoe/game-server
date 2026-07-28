FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

COPY build/libs/game-server-*-all.jar app.jar

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --retries=3 \
    CMD wget -qO- http://localhost:8080/health || exit 1

ENTRYPOINT ["java", "-jar", "app.jar"]
