# syntax=docker/dockerfile:1
# Worker Service: registers with the Control Service and runs k6 segments in limited containers through
# the Docker socket proxy (containerization/images.md).
# Build from the repository root, because the Maven reactor needs the parent POM and common/:
#   docker build -f worker-service/Dockerfile -t ltp/worker:dev .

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
# Sources last: they change most often. Only the modules this image needs.
COPY common/src common/src
COPY worker-service/src worker-service/src
# The BuildKit cache keeps ~/.m2 between builds, so a code change does not download dependencies again.
# The fat jar is split into Spring Boot layers, from least to most often changed.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -q -pl worker-service -am package -DskipTests \
    && java -Djarmode=tools -jar worker-service/target/worker-service.jar \
        extract --layers --launcher --destination /layers

# ---- Stage 2: runtime (ltp/java-base: JRE, non-root user ltp, JVM options, start command) -------------
FROM ${JAVA_BASE}
LABEL org.opencontainers.image.title="ltp-worker" \
      org.opencontainers.image.description="LTP Worker Service" \
      org.opencontainers.image.licenses="GPL-3.0-or-later" \
      org.opencontainers.image.source="https://github.com/UndeswardLicht/orchestration-platform"
# Mount point of the k6-io named volume, shared with the k6 containers (ADR-0007): the worker writes
# scripts there, k6 (another user) writes results. Sticky bit: nobody removes another user's files.
USER root
RUN mkdir -p /k6-io && chmod 1777 /k6-io
USER ltp
# One image layer per Spring Boot layer, least often changed first: a code change replaces only the last,
# small one. Files stay owned by root, so the service user cannot change its own code.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
EXPOSE 8081
# User, working directory /app, JAVA_OPTS and the start command (exec java ... JarLauncher) come from the base
