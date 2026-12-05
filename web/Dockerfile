# syntax=docker/dockerfile:1
# Web: Caddy serves the built React UI and is the only public entry point; it proxies /api to the Control
# Service and terminates TLS (containerization/images.md).
# Build from the repository root (the Caddyfile lives in deploy/):
#   docker build -f web/Dockerfile -t ltp/web:dev .

# ---- Stage 1: build the UI (Node, discarded) ---------------------------------------------------------
FROM node:24.22.3-alpine AS build
WORKDIR /web
# Lock files first: the npm ci layer is reused until a dependency changes. The npm cache is a BuildKit
# cache, so it never reaches a layer.
COPY web/package.json web/package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci
# Sources last (.dockerignore keeps node_modules, dist and test reports out)
COPY web/ ./
RUN npm run build

# ---- Stage 2: runtime (Caddy + static files) ---------------------------------------------------------
FROM caddy:2.11.9-alpine
LABEL org.opencontainers.image.title="ltp-web" \
      org.opencontainers.image.description="LTP web UI and reverse proxy (Caddy)" \
      org.opencontainers.image.licenses="GPL-3.0-or-later" \
      org.opencontainers.image.source="https://github.com/UndeswardLicht/orchestration-platform"
# Security updates of the base packages (no cache left behind), and a non-root user that owns Caddy's
# state directories (/data: certificates, /config: autosaved config; both are Compose volumes).
# Ports 80/443 need no root: Docker lets containers bind ports below 1024 (ip_unprivileged_port_start=0).
RUN apk upgrade --no-cache \
    && addgroup -S caddy \
    && adduser -S -D -H -G caddy -s /sbin/nologin caddy \
    && chown -R caddy:caddy /data /config
COPY deploy/Caddyfile /etc/caddy/Caddyfile
COPY --from=build /web/dist /srv
EXPOSE 80 443 443/udp
USER caddy
# The base image's command (caddy run --config /etc/caddy/Caddyfile) handles SIGTERM with a graceful stop.
