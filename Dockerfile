# syntax=docker/dockerfile:1

# ---- Build stage ----
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw

COPY src/ src/
# Tests run in CI (they need Docker for Testcontainers), so skip them here.
RUN --mount=type=cache,target=/root/.m2 \
    ./mvnw -B -DskipTests package \
 && cp target/*.jar application.jar \
 && java -Djarmode=tools -jar application.jar extract --layers --launcher --destination extracted

# ---- Runtime stage ----
FROM eclipse-temurin:21-jre
WORKDIR /application

# curl is only used by the container HEALTHCHECK below.
RUN apt-get update \
 && apt-get install -y --no-install-recommends curl \
 && rm -rf /var/lib/apt/lists/* \
 && groupadd --system --gid 10001 spring \
 && useradd --system --uid 10001 --gid spring --no-create-home --shell /usr/sbin/nologin spring \
 && mkdir -p /app/bootstrap /app/uploads \
 && chown spring:spring /app/bootstrap /app/uploads \
 && chmod 700 /app/bootstrap \
 && chmod 750 /app/uploads

# Fixed uid/gid 10001: the host folder mounted at /app/bootstrap (first OWNER password)
# must belong to this uid. See deploy/README.md.

# Uploaded product images (app.storage.local-dir). Mount a NAMED volume here so the images
# survive a rebuild: a new named volume copies this folder, so it belongs to "spring" too.
# A host folder (bind mount) instead must belong to uid 10001.
ENV APP_STORAGE_LOCAL_DIR=/app/uploads
VOLUME /app/uploads

# Copy layers from least to most frequently changed for better caching.
COPY --from=build /workspace/extracted/dependencies/ ./
COPY --from=build /workspace/extracted/spring-boot-loader/ ./
COPY --from=build /workspace/extracted/snapshot-dependencies/ ./
COPY --from=build /workspace/extracted/application/ ./

USER spring:spring

ENV SPRING_PROFILES_ACTIVE=prod
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=60s --retries=3 \
  CMD curl -fsS "http://localhost:${SERVER_PORT:-8080}/actuator/health/readiness" || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "org.springframework.boot.loader.launch.JarLauncher"]
