# syntax=docker/dockerfile:1
# ltp/java-base: the shared runtime base of the three Java services (control, worker, demo-target)
# (containerization/images.md#ltpjava-base--custom-base-image).
# Everything the services have in common is set up once here: a Java 25 runtime (JRE only), current
# security updates, the non-root user, the working directory, JVM options and the start command. A
# service image only adds its application layers and its port.
#
# Built automatically by Compose before the services (additional_contexts in deploy/docker-compose.yml),
# or by hand:  docker build -t ltp/java-base:25.0.5-1 docker/java-base
# Tag = <Java version>-<revision of this file>. Raise the revision with every change here and in the
# JAVA_BASE argument of the service Dockerfiles; never retag an existing version.

FROM eclipse-temurin:25.0.5.1_2-jre-alpine-3.24
LABEL org.opencontainers.image.title="ltp-java-base" \
      org.opencontainers.image.description="LTP Java runtime base: Temurin 25 JRE on Alpine, non-root user" \
      org.opencontainers.image.version="25.0.5-1" \
      org.opencontainers.image.licenses="GPL-3.0-or-later" \
      org.opencontainers.image.source="https://github.com/UndeswardLicht/orchestration-platform"
# Security updates of the Alpine packages (no package cache kept), and the system user ltp without home
# directory or login shell. BusyBox wget, already in Alpine, serves the health checks: no curl needed.
RUN apk upgrade --no-cache \
    && addgroup -S -g 10001 ltp \
    && adduser -S -D -H -u 10001 -G ltp -s /sbin/nologin ltp
WORKDIR /app
# JVM options; override with -e JAVA_OPTS=... The heap follows the container's memory limit.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
USER ltp
# The service images copy an extracted Spring Boot jar (layers) into /app. exec: java becomes PID 1 and
# receives SIGTERM directly, so Spring shuts down gracefully.
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
