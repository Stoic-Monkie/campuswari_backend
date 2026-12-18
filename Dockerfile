# syntax=docker/dockerfile:1
# CampusWari backend image. Build context = project root. See docs/docker/replicate.md.

# ---- build stage: compiles the jar (tests are run by ./mvnw verify on your machine, not here) ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace
COPY .mvn .mvn
COPY mvnw pom.xml ./
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q dependency:go-offline
COPY src src
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -DskipTests package

# ---- runtime stage: JRE + curl (health check) + openssl (JWT key generation) + jq (reads the SILO key file) ----
FROM eclipse-temurin:21-jre
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl openssl jq \
    && rm -rf /var/lib/apt/lists/* \
    && (getent group 1000 >/dev/null || groupadd --system --gid 1000 secrets) \
    && groupadd --system --gid 10001 campuswari \
    && useradd --system --uid 10001 --gid campuswari --groups 1000 --no-create-home --shell /usr/sbin/nologin campuswari
WORKDIR /app
COPY --from=build --chown=campuswari:campuswari /workspace/target/*.jar /app/app.jar
COPY --chmod=755 generate-keys.sh deploy/docker-entrypoint.sh /app/

# Never run as root. (compose.yaml runs the container as your own user id so it can write the mounted ./secrets.)
USER campuswari

# headless: image processing needs no display. ExitOnOutOfMemoryError: die and restart instead of limping.
ENV JAVA_TOOL_OPTIONS="-Djava.awt.headless=true -XX:MaxRAMPercentage=70 -XX:+ExitOnOutOfMemoryError" \
    SPRING_PROFILES_ACTIVE=prod

EXPOSE 8080
# The actuator listens on a separate port (8081) that is never published outside the container.
HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD curl -fsS http://localhost:8081/actuator/health/readiness || exit 1

ENTRYPOINT ["/app/docker-entrypoint.sh"]
