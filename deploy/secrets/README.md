# Secret files (production)

`docker-compose.prod.yml` reads every password and token from a file in this folder instead of from
`deploy/.env`. Everything here except this README is ignored by Git and by Docker builds.

One file per secret, containing only the value (a trailing newline is ignored by the services):

| File | Used by | What |
|---|---|---|
| `postgres_password` | postgres | PostgreSQL superuser, administration only |
| `db_migrator_password` | postgres, control | Login `ltp_migrator` (Flyway migrations) |
| `db_app_password` | postgres, control | Login `ltp_app` (the Control Service) |
| `db_readonly_password` | postgres | Login `ltp_readonly` (reports, support) |
| `worker_registration_token` | control, worker | Shared secret of the workers |
| `admin_password` | control | First administrator, until an admin exists |
| `demo_admin_token` | demo-target | Admin endpoints of the Demo Target (empty file = switched off) |

Create them on the server. **This folder** is open only to the user that runs Compose (`chmod 700`); **the
files** in it must be readable for everyone (`chmod 444`). Compose bind-mounts each file into its containers
with the host's permissions, and the services run as their own users (`ltp` = uid 10001, `postgres` = uid 70):
a `0600` file of the deploy user gives them "Permission denied", and the Control Service, the workers and the
database roles do not start. The closed folder keeps every other user of the server away from the files. On
the production VM, [`deploy/server/setup-server.sh`](../server/setup-server.sh) does this; by hand:

```sh
cd ~/ltp/deploy/secrets
chmod 700 .
for s in postgres_password db_migrator_password db_app_password db_readonly_password \
         worker_registration_token admin_password demo_admin_token; do
  [ -f "$s" ] || openssl rand -base64 32 | tr -d '\n' > "$s"
  chmod 444 "$s"
done
```

Compose mounts each file only into the containers that list it, at `/run/secrets/<NAME>`
([containerization/security.md](../../containerization/security.md#secrets)).
