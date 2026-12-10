# syntax=docker/dockerfile:1

# --- budowanie -----------------------------------------------------------------------
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon --quiet help
COPY src/main src/main
RUN ./gradlew --no-daemon bootJar

# --- uruchamianie ----------------------------------------------------------------------
FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 --home-dir /app mindspen \
    && mkdir -p /app /data/blobs \
    && chown -R mindspen /app /data/blobs
WORKDIR /app
COPY --from=build --chown=mindspen /src/build/libs/app.jar app.jar
USER mindspen
# Pamięć JVM jako ułamek limitu kontenera; przy braku pamięci restart zamiast zawieszenia
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+ExitOnOutOfMemoryError" \
    BLOBS_DIR=/data/blobs \
    PORT=8080
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
