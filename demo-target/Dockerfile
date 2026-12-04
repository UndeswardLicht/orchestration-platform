# syntax=docker/dockerfile:1
# Demo Target: the system under test for demos and experiments, with latency and error knobs
# (containerization/images.md).
# Build from the repository root, because the Maven reactor needs the parent POM:
#   docker build -f demo-target/Dockerfile -t ltp/demo-target:dev .

# ---- Stage 1: build (JDK + Maven, discarded) ----------------------------------------------------------
FROM maven:3.9.16-eclipse-temurin-25-noble AS build
WORKDIR /src
# POMs first: they change rarely. Maven reads every module's POM, even with -pl.
COPY pom.xml .
COPY common/pom.xml common/
COPY control-service/pom.xml control-service/
COPY worker-service/pom.xml worker-service/
COPY demo-target/pom.xml demo-target/
# Sources last: they change most often. The Demo Target does not use common/.
COPY demo-target/src demo-target/src
# The BuildKit cache keeps ~/.m2 between builds, so a code change does not download dependencies again.
# The fat jar is split into Spring Boot layers, from least to most often changed.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl demo-target package -DskipTests \
    && java -Djarmode=tools -jar demo-target/target/demo-target.jar \
        extract --layers --launcher --destination /layers

# ---- Stage 2: runtime (JRE only) ---------------------------------------------------------------------
FROM eclipse-temurin:25.0.5.1_2-jre-noble
LABEL org.opencontainers.image.title="ltp-demo-target" \
      org.opencontainers.image.description="LTP Demo Target (system under test)" \
      org.opencontainers.image.licenses="GPL-3.0-or-later" \
      org.opencontainers.image.source="https://github.com/UndeswardLicht/orchestration-platform"
# Security updates of the base packages; curl for the Compose health check and the admin calls by hand.
# Package lists are removed in the same layer, so they never reach the image.
RUN apt-get update \
    && apt-get upgrade -y \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system ltp \
    && useradd --system --gid ltp --no-create-home --shell /usr/sbin/nologin ltp
WORKDIR /app
# One image layer per Spring Boot layer: a code change replaces only the last, small one.
# Files stay owned by root, so the service user cannot change its own code.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
# JVM options; override with -e JAVA_OPTS=... The heap follows the container's memory limit.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8090
USER ltp
# exec: java becomes PID 1 and receives SIGTERM directly (graceful shutdown, server.shutdown=graceful)
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS org.springframework.boot.loader.launch.JarLauncher"]
