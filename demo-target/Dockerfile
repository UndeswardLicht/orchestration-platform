# syntax=docker/dockerfile:1
# Demo Target: the system under test for demos and experiments, with latency and error knobs
# (containerization/images.md).
# Build from the repository root, because the Maven reactor needs the parent POM:
#   docker build -f demo-target/Dockerfile -t ltp/demo-target:dev .

# Runtime base, built from docker/java-base (Compose builds it first; see that Dockerfile)
ARG JAVA_BASE=ltp/java-base:25.0.5-1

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

# ---- Stage 2: runtime (ltp/java-base: JRE, non-root user ltp, JVM options, start command) -------------
FROM ${JAVA_BASE}
LABEL org.opencontainers.image.title="ltp-demo-target" \
      org.opencontainers.image.description="LTP Demo Target (system under test)" \
      org.opencontainers.image.licenses="GPL-3.0-or-later" \
      org.opencontainers.image.source="https://github.com/UndeswardLicht/orchestration-platform"
# curl for the admin calls by hand (docker compose exec demo-target curl ...); the health check uses wget
USER root
RUN apk add --no-cache curl
USER ltp
# One image layer per Spring Boot layer, least often changed first: a code change replaces only the last,
# small one. Files stay owned by root, so the service user cannot change its own code.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
EXPOSE 8090
# User, working directory /app, JAVA_OPTS and the start command (exec java ... JarLauncher) come from the base
