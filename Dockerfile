# syntax=docker/dockerfile:1
# =====================================================================
# Sesi 12 - Docker multi-stage build
#   Stage build   : JDK + Maven -> compile & package
#   Stage runtime : hanya JRE + aplikasi (image kecil, tanpa compiler/source/cache Maven)
#   Layered jar   : dependency (~58 MB, jarang berubah) dipisah dari kode aplikasi (kecil, berubah
#                   tiap commit) -> deploy hanya mengunduh layer yang berubah
# =====================================================================

# ---- build stage ----
FROM maven:3.10.0-eclipse-temurin-25 AS build
WORKDIR /src
# Copy pom.xml dulu -> layer dependency di-cache selama pom tidak berubah
COPY pom.xml .
RUN --mount=type=cache,target=/root/.m2 mvn -q -B dependency:go-offline
COPY src ./src
# Test dijalankan di CI (butuh Docker untuk Testcontainers), bukan di dalam image build
RUN --mount=type=cache,target=/root/.m2 mvn -q -B package -DskipTests
# Pecah fat jar per layer Spring Boot: dependencies, spring-boot-loader, snapshot-dependencies, application
RUN java -Djarmode=tools -jar target/app.jar extract --layers --launcher --destination target/extracted

# ---- runtime stage (image kecil, tanpa JDK & Maven) ----
FROM eclipse-temurin:25-jre-alpine AS runtime

ARG VERSION=dev
ARG REVISION=unknown
ARG BRANCH=unknown
# URL repo -> GHCR otomatis menautkan package ke repository (akses tulis untuk GITHUB_TOKEN)
ARG SOURCE=https://github.com/hendisantika/belajar-sesi12
LABEL org.opencontainers.image.title="book-service" \
      org.opencontainers.image.source="${SOURCE}" \
      org.opencontainers.image.description="Book REST API - Sesi 12 Docker, CI/CD & Observability" \
      org.opencontainers.image.version="${VERSION}" \
      org.opencontainers.image.revision="${REVISION}" \
      org.opencontainers.image.authors="hendisantika"

WORKDIR /app
# Patch paket OS (temuan Trivy: busybox/openssl HIGH yang sudah ada fix-nya),
# lalu buat user non-root
RUN apk upgrade --no-cache \
 && addgroup -S app && adduser -S app -G app
# Urutan: paling jarang berubah -> paling sering berubah (layer awal tetap ter-cache di registry & server)
COPY --from=build --chown=app:app /src/target/extracted/dependencies/ ./
COPY --from=build --chown=app:app /src/target/extracted/spring-boot-loader/ ./
COPY --from=build --chown=app:app /src/target/extracted/snapshot-dependencies/ ./
COPY --from=build --chown=app:app /src/target/extracted/application/ ./
USER app

EXPOSE 8080

# MaxRAMPercentage -> heap mengikuti limit memori container (hindari OOMKilled)
# UseG1GC -> tanpa flag ini JVM memilih Serial GC bila memori container < ~1.8 GB / CPU < 2 (ergonomics)
# APP_VERSION = build-arg VERSION (GitHub run number dari CI) -> versi di Swagger & /actuator/info
# GIT_COMMIT / GIT_BRANCH = build-arg REVISION / BRANCH dari CI -> /actuator/info (git)
ENV JAVA_TOOL_OPTIONS="-XX:+UseG1GC -XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError" \
    SPRING_PROFILES_ACTIVE=docker \
    APP_VERSION="${VERSION}" \
    GIT_COMMIT="${REVISION}" \
    GIT_BRANCH="${BRANCH}"

# Liveness probe untuk `docker ps` / Compose (busybox wget tersedia di alpine)
HEALTHCHECK --interval=10s --timeout=3s --start-period=40s --retries=5 \
  CMD wget -qO- http://127.0.0.1:8080/actuator/health/liveness | grep -q '"UP"' || exit 1

ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
