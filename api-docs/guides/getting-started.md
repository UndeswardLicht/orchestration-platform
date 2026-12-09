# Getting started

Ten minutes from nothing to your first authenticated API call. Afterwards, the
[tutorial](tutorial-first-load-test.md) runs a whole load test through the API.

**You need:** Docker with Compose v2, `curl` (and `jq` for the scripts), a clone of the repository.

## 1. Start a stack

The API is served by the **Control Service** behind **Caddy**, which adds HTTPS. Pick one:

| Stack | Start | Base URL | Admin password |
|---|---|---|---|
| Local | `cp deploy/.env.example deploy/.env`, set every value marked REQUIRED, then `docker compose -f deploy/docker-compose.yml --profile demo up -d` | `https://localhost` | `LTP_ADMIN_PASSWORD` in `deploy/.env` |
| QA (4 workers, Demo Target already verified) | `sh testing/qa-env.sh up` | `https://localhost:18543` | `sh testing/qa-env.sh password` |

Both use a **self-signed certificate**: add `--insecure` (`-k`) to curl, `-SkipCertificateCheck` in
PowerShell, or accept it once in the browser. Never do that against a production host.

Check that it is up (no sign-in needed):

```sh
curl -k https://localhost/actuator/health
# {"groups":["liveness","readiness"],"status":"UP"}
```

## 2. Open the interactive reference

`https://localhost/swagger-ui.html` lists every operation with its examples. Sign in with
`POST /api/v1/auth/login` there ("Try it out"); Swagger UI then sends the session cookie and the CSRF
token itself. The same document as a file: [`reference/openapi.yaml`](../reference/openapi.yaml), or
`GET /v3/api-docs` (JSON) and `GET /v3/api-docs.yaml` on the running stack.

## 3. Sign in from the command line

The API uses a **session cookie** and, for every change, a **CSRF token**
([why and how](authentication.md)). With curl, a cookie jar keeps both:

```sh
BASE=https://localhost
JAR=$(mktemp)
xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$JAR" | tail -1; }

# 3a. Get the CSRF cookie (204, no body)
curl -sk -c "$JAR" -b "$JAR" "$BASE/api/v1/auth/csrf"

# 3b. Sign in: the token goes in the X-XSRF-TOKEN header
read -rs LTP_PASSWORD   # type the admin password; it stays out of the shell history
curl -sk -c "$JAR" -b "$JAR" -H "X-XSRF-TOKEN: $(xsrf)" -H "Content-Type: application/json" \
     -d "{\"login\": \"admin\", \"password\": \"$LTP_PASSWORD\"}" "$BASE/api/v1/auth/login"
# {"id":1,"login":"admin","role":"ADMIN"}
```

The answer sets `LTP_SESSION` (HTTP-only) and a **new** `XSRF-TOKEN`: always read the token from the
jar right before a change, as `xsrf` does.

## 4. Make your first calls

```sh
# Who am I? (any signed-in user)
curl -sk -b "$JAR" "$BASE/api/v1/auth/me"

# The load generators and their status
curl -sk -b "$JAR" "$BASE/api/v1/workers"
# [{"id":1,"name":"ltp-worker-1","status":"ONLINE","cpus":2.0,"memMb":4096,...}]

# The newest runs, 5 per page
curl -sk -b "$JAR" "$BASE/api/v1/runs?page=0&size=5"
# {"items":[...],"page":0,"size":5,"total":0}
```

Every answer carries an `X-Correlation-Id` header. When a call fails, the body is a
[problem document](errors.md) with the same `correlationId`: quote it when you report the problem.

## 5. Sign out

```sh
curl -sk -c "$JAR" -b "$JAR" -X POST -H "X-XSRF-TOKEN: $(xsrf)" "$BASE/api/v1/auth/logout"   # 204
rm "$JAR"
```

## Next steps

- [Tutorial: run your first load test through the API](tutorial-first-load-test.md)
- [Authentication and roles](authentication.md) · [Errors](errors.md) · [Conventions](conventions.md)
- [API reference](../reference/README.md)
