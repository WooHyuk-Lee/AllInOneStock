FROM eclipse-temurin:17-jdk-alpine AS build
WORKDIR /source
COPY AllInOneStocks/gradle gradle
COPY AllInOneStocks/gradlew AllInOneStocks/build.gradle AllInOneStocks/settings.gradle ./
COPY AllInOneStocks/src src
RUN sh gradlew --no-daemon test bootJar

FROM eclipse-temurin:17-jre-alpine
RUN apk add --no-cache curl && addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --from=build /source/build/libs/*-SNAPSHOT.jar /app/app.jar
COPY deploy/application-container.yml /app/config.yml
USER app
EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=5s --start-period=90s --retries=12 CMD curl --fail --silent http://127.0.0.1:8080/api/health >/dev/null || exit 1
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=65", "-jar", "/app/app.jar", "--spring.config.location=file:/app/config.yml"]
