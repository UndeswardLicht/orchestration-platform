# Authentication and security

How a client proves who it is, what each role may do, what the API hides from whom, and what to keep in
mind when you script against it. Tried out step by step in [Getting started](getting-started.md#3-sign-in-from-the-command-line).

## Overview

| Caller | Paths | Credential | Where it comes from |
|---|---|---|---|
| People in a browser | `/api/v1/**` | Session cookie `LTP_SESSION` + CSRF header on changes | `POST /api/v1/auth/login` with login and password |
| Scripts and CI jobs | `/api/v1/**` except token management and admin areas | `Authorization: Bearer ltp_...`, no cookie, no CSRF header | An [API token](#api-tokens) the user created on the API tokens page or with `POST /api/v1/tokens` |
| Workers (internal; Caddy answers 404 from outside) | `/internal/v1/**` | `X-Registration-Token` to register, then `Authorization: Bearer <workerSecret>` | The shared `LTP_WORKER_REGISTRATION_TOKEN`; the secret from the registration answer |
| Anyone | `/actuator/health`, `/v3/api-docs*`, `/swagger-ui/**`, `auth/csrf`, `auth/login`, `auth/logout` | none | — |
| Administrators | other `/actuator/**` (not passed on by Caddy: inside the stack's network only) | Session, role ADMIN | — |

A script may also sign in with a password like a person does, but an API token is better: it can be
revoked on its own, expires, never has admin rights, and keeps the password out of the pipeline.

## Sessions

```mermaid
sequenceDiagram
    autonumber
    participant C as Client
    participant A as Control Service
    C->>A: GET /api/v1/auth/csrf
    A-->>C: 204 + Set-Cookie XSRF-TOKEN
    C->>A: POST /api/v1/auth/login {login, password}<br/>X-XSRF-TOKEN: <cookie value>
    A-->>C: 200 {id, login, role} + Set-Cookie LTP_SESSION (new id), XSRF-TOKEN (new)
    C->>A: GET /api/v1/runs (cookie only)
    A-->>C: 200
    C->>A: POST /api/v1/runs (cookie + X-XSRF-TOKEN)
    A-->>C: 202
    C->>A: POST /api/v1/auth/logout (cookie + X-XSRF-TOKEN)
    A-->>C: 204, session ended
```

| Property | Value |
|---|---|
| Cookie | `LTP_SESSION`, `HttpOnly`, `Secure`, `SameSite=Lax`, path `/` |
| Lifetime | Ends after 8 h without a request (`LTP_SESSION_TIMEOUT`); every request resets the clock |
| On sign-in | A new session id (no session fixation) and a new CSRF token |
| Ended by | `POST /api/v1/auth/logout`; the timeout; an administrator changing your role (every session of the user ends at once: `401 Your access has changed. Sign in again.`); a restart of the Control Service, for example a new deployment: sessions are kept in memory. API tokens go on working |
| Who am I | `GET /api/v1/auth/me` |
| Parallel sessions | Allowed (a browser and a CI job may use the same account) |

`Secure` cookies travel only over HTTPS; browsers also accept them on `http://localhost`. Only a
plain-HTTP setup on another host needs `LTP_SECURE_COOKIES=false`
([environment variables](../../containerization/environment.md)).

**Passwords** are stored as bcrypt hashes, 12 to 72 bytes long. A failed sign-in answers
`401 Invalid login or password` whether the login or the password was wrong, and it is written to the
audit log with the client address (`GET /api/v1/admin/audit?action=auth.sign_in_failed`). There is no account
lock-out yet; keep the stack behind your network's access rules.

## API tokens

For scripts and CI pipelines (US-24, since API 1.3.0). A DEVELOPER or ADMIN creates a token on the
**API tokens** page of the web app, or with `POST /api/v1/tokens` while signed in with a password, and
stores it as a secret of the pipeline. Every call then sends it:

```bash
curl -sS -H "Authorization: Bearer $LTP_TOKEN" https://localhost/api/v1/scenarios
```

```mermaid
sequenceDiagram
    autonumber
    participant U as You (browser, password sign-in)
    participant A as Control Service
    participant P as CI pipeline
    U->>A: POST /api/v1/tokens {name, expiry}
    A-->>U: 201 {value: "ltp_…", token: {id, prefix, expiresAt}} (shown once)
    U->>P: store the value as a pipeline secret
    P->>A: POST /api/v1/runs, Authorization: Bearer ltp_…
    A-->>P: 202 (no cookie, no CSRF header)
    U->>A: DELETE /api/v1/tokens/{id}
    A-->>U: 204
    P->>A: GET /api/v1/runs/7, Authorization: Bearer ltp_…
    A-->>P: 401 This API token was revoked.
```

| Property | Value |
|---|---|
| Format | `ltp_` + 43 letters and digits (47 characters). Easy to spot if it leaks; safe in shells and URLs |
| Shown | Once, in the answer to `POST /api/v1/tokens`. The server stores only its SHA-256 and the prefix (`ltp_` + 8 characters), which the list shows so you can tell tokens apart |
| Rights | Those of its owner, **at most DEVELOPER**: scenarios, targets, runs, results. Never users, run limits, the audit log or other tokens (`403 API tokens have DEVELOPER rights at most…`) |
| Lifetime | 30, 90 (default) or 365 days, or no expiry, chosen at creation |
| Stops working | When you revoke it (`DELETE /api/v1/tokens/{id}`), when it expires, when your role becomes VIEWER (all your tokens are revoked then), or when your account is deleted |
| Sessions and CSRF | None: the token is checked on every call, and as a browser never adds the header by itself, there is nothing for CSRF to protect. A call with a bearer token never uses a session cookie |
| Managing tokens | Only with a password sign-in, and only your own: a token cannot list, create or revoke tokens, and an admin does not see other users' tokens |
| Last use | `lastUsedAt` in the list, updated at most once a minute |
| Audit | Creating and revoking are audited (`token.created`, `token.revoked`). What a token does is audited as actor kind `TOKEN`: your login as the actor and the token's prefix as `token` in the details |

A call with a token that does not sign in answers `401` and says why:

| Detail | Meaning |
|---|---|
| `Not an LTP API token. Tokens start with ltp_ and are 47 characters long.` | Wrong value copied (or a worker secret, a GitHub token…) |
| `Unknown API token.` | No such token, or its owner was deleted |
| `This API token was revoked. Create a new one on the API tokens page.` | Revoked by you, or when your role became VIEWER |
| `This API token has expired. Create a new one on the API tokens page.` | Past `expiresAt` |

## CSRF token

Every change (`POST`, `PUT`, `PATCH`, `DELETE`) made with the session cookie must carry the CSRF token,
also sign-in and sign-out. Calls with an [API token](#api-tokens) need none.
The server sets it in the `XSRF-TOKEN` cookie (readable by scripts, not `HttpOnly`); the client sends the
same value in the `X-XSRF-TOKEN` header. A page of another site can neither read the cookie nor set the
header, so it cannot make a signed-in browser change anything.

| Client | What to do |
|---|---|
| Browser app | Read `XSRF-TOKEN` from `document.cookie` and send it as `X-XSRF-TOKEN` on every change (the web app does this in `web/src/api/`) |
| curl | Keep a cookie jar (`-c jar -b jar`), call `GET /api/v1/auth/csrf` first, send the jar's `XSRF-TOKEN` value; read it again after sign-in, the token changes |
| PowerShell | `-SessionVariable s` once, then `-WebSession $s`; take the token from `$s.Cookies` ([example](../examples/first-load-test.ps1)) |

Without it: `403 Missing or invalid CSRF token. Send the XSRF-TOKEN cookie value in the X-XSRF-TOKEN
header.` Get the token and repeat.

## Roles

Each user has one role. A higher role may do everything a lower one may.

| Role | May | May not |
|---|---|---|
| **VIEWER** | Read: scenarios and scripts, targets, runs, results, live views, workers, run limits | Change anything; sees logins and target URLs masked (below) |
| **DEVELOPER** | + Create scenarios and versions, add targets, verify and delete **own** targets, start and cancel runs | Users, run limits, audit log, other users' targets |
| **ADMIN** | + Users and roles, run limits, audit log, any target, `/actuator/**` | — |

| Operation group | VIEWER | DEVELOPER | ADMIN |
|---|---|---|---|
| `GET` under `/api/v1` (except below) | ✓ | ✓ | ✓ |
| `POST/PUT/PATCH/DELETE` under `/api/v1` (except below) | — | ✓ | ✓ |
| Verify or delete a target someone else added | — | — | ✓ |
| `/api/v1/users/**`, `PUT /api/v1/settings/limits`, `/api/v1/admin/audit/**` | — | — | ✓ |
| `/api/v1/tokens/**` (own tokens only, password sign-in) | — | ✓ | ✓ |

An [API token](#api-tokens) acts in the DEVELOPER column, whatever its owner's role.

A refused role gets `403 Your role does not allow this action.`; every operation in the
[reference](../reference/README.md) names the role it needs in its 403 answer. The OpenAPI document does
not carry roles in a machine-readable form ([gaps](documentation-strategy.md#known-gaps)).

## What a VIEWER does not see

Viewers watch results; they do not need to know who did what or the secrets in a URL. For a VIEWER the
API masks, in every answer and live event:

| Value | Shown as | Where |
|---|---|---|
| Logins (`startedBy` and `cancelledBy` of runs, `createdBy` of targets, scenarios and versions) | First letter + `***`: `dana` → `d***` | Runs, targets, scenarios and their versions, live streams and overview |
| Verification token of a target (`proof`) | Left out | Targets: only the user who added it and admins see it |
| Target URL | Without user-info, query and fragment: `https://user:pw@api.example.com/x?key=1` → `https://api.example.com/x` | Runs, live streams |

DEVELOPER and ADMIN see the values as stored (a DEVELOPER sees `proof` only of own targets).

## Worker credentials (internal)

Workers are services of the platform, not clients; `/internal/v1` is documented for completeness
([Worker protocol](../reference/worker-protocol-internal.md)).

1. A worker registers with `X-Registration-Token: <LTP_WORKER_REGISTRATION_TOKEN>`, a secret shared by
   the stack (`deploy/.env`, no default: the Control Service does not start without it).
2. The answer carries `workerId` and a random `workerSecret`; the server stores only its hash.
3. Every later call sends `Authorization: Bearer <workerSecret>`. A `401` means "register again"
   (the secret is unknown, for example after the worker was removed).

Sessions and API tokens do not work on `/internal/v1`, and worker secrets do not work on `/api/v1`.

## Security checklist for clients

- Use HTTPS. The stack serves only HTTPS through Caddy; do not turn certificate checks off except for
  the local stack's self-signed certificate (`-k`, `-SkipCertificateCheck`).
- Use an [API token](#api-tokens) per pipeline, named after it, with the shortest lifetime that works;
  revoke it when the pipeline goes away or the token may have leaked. A DEVELOPER account is enough.
- Keep tokens and passwords out of command lines and logs: read them from an environment variable or a
  secret store, as the [examples](../examples/) do. The server never logs a token, only its prefix.
- If a script signs in with a password instead, sign out at the end (`POST /api/v1/auth/logout`) and
  delete the cookie jar.
- Do not put secrets into a target URL: VIEWERs do not see them, but the run stores them.
- Send an `X-Correlation-Id` per job to find its calls in the server logs ([conventions](conventions.md#correlation-ids)).
- What the server does on its side (headers, hashing, container hardening):
  [containerization/security.md](../../containerization/security.md).
