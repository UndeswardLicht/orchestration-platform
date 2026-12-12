# Getting started

Ten minutes from nothing to your first authenticated API call. Afterwards, the
[tutorial](tutorial-first-load-test.md) runs a whole load test through the API.

**You need:** Docker with Compose 5.6 or newer, `curl` (and `jq` for the scripts), a clone of the repository.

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
token itself. Or choose **Authorize** and paste an API token (`apiToken`). The same document as a file: [`reference/openapi.yaml`](../reference/openapi.yaml), or
`GET /v3/api-docs` (JSON) and `GET /v3/api-docs.yaml` on the running stack.

## 3. Get an API token

Scripts sign in with an **API token** ([why and how](authentication.md#api-tokens)). Create one once:

- **In the web app** (easiest): sign in, open **API tokens**, choose **Create token**, give it a name and a
  lifetime, and copy the token. It is shown only this once.
- **From the command line**: managing tokens needs a password sign-in, so sign in with a session and a
  CSRF token first ([details](authentication.md#csrf-token)):

```sh
BASE=https://localhost
JAR=$(mktemp)
xsrf() { awk '$6 == "XSRF-TOKEN" { print $7 }' "$JAR" | tail -1; }

curl -sk -c "$JAR" -b "$JAR" "$BASE/api/v1/auth/csrf"                      # 204, sets XSRF-TOKEN
read -rs LTP_PASSWORD   # type the admin password; it stays out of the shell history
curl -sk -c "$JAR" -b "$JAR" -H "X-XSRF-TOKEN: $(xsrf)" -H "Content-Type: application/json" \
     -d "{\"login\": \"admin\", \"password\": \"$LTP_PASSWORD\"}" "$BASE/api/v1/auth/login"
# {"id":1,"login":"admin","role":"ADMIN"}

curl -sk -c "$JAR" -b "$JAR" -H "X-XSRF-TOKEN: $(xsrf)" -H "Content-Type: application/json" \
     -d '{"name": "my laptop", "expiry": "DAYS_30"}' "$BASE/api/v1/tokens"
# {"value":"ltp_4fQ9xZ2bK7mN1pR8sT3vW6yA0cE5gH2jL9nQ4rU7wXz","token":{"id":12,"prefix":"ltp_4fQ9xZ2b",...}}

curl -sk -c "$JAR" -b "$JAR" -X POST -H "X-XSRF-TOKEN: $(xsrf)" "$BASE/api/v1/auth/logout"   # 204
rm "$JAR"
```

Keep the token in an environment variable, never on a command line:

```sh
read -rs LTP_TOKEN && export LTP_TOKEN   # paste the token
```

## 4. Make your first calls

```sh
AUTH="Authorization: Bearer $LTP_TOKEN"

# Who am I? With a token the role is the token's rights: DEVELOPER at most
curl -sk -H "$AUTH" "$BASE/api/v1/auth/me"
# {"id":1,"login":"admin","role":"DEVELOPER"}

# The load generators and their status
curl -sk -H "$AUTH" "$BASE/api/v1/workers"
# [{"id":1,"name":"ltp-worker-1","status":"ONLINE","cpus":2.0,"memMb":4096,...}]

# The newest runs, 5 per page
curl -sk -H "$AUTH" "$BASE/api/v1/runs?page=0&size=5"
# {"items":[...],"page":0,"size":5,"total":0}
```

No cookie jar and no CSRF header: the token goes with every call, changes included. Every answer carries
an `X-Correlation-Id` header. When a call fails, the body is a [problem document](errors.md) with the same
`correlationId`: quote it when you report the problem.

## 5. Revoke the token when you are done

On the **API tokens** page choose **Revoke**, or (signed in with your password) call
`DELETE /api/v1/tokens/{id}`. The next call with the token answers `401 This API token was revoked.`

## Next steps

- [Tutorial: run your first load test through the API](tutorial-first-load-test.md)
- [Authentication and roles](authentication.md) · [Errors](errors.md) · [Conventions](conventions.md)
- [API reference](../reference/README.md)
