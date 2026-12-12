# Roles and access

The application never connects as a superuser. Each login gets only the privileges of its job, and the
database refuses everything else, whoever sends the statement.

## Roles

**Group roles** say *what* may be done. Nobody signs in as them (`NOLOGIN`).

| Group role | Course criterion | May |
|---|---|---|
| `ltp_owner` | admin | Own the schema: create and change tables, functions, indexes. All tables, functions and `flyway_schema_history` belong to it |
| `ltp_app_write` | app_write | Read and write data, exactly as the Control Service needs (matrix below). No DDL |
| `ltp_app_read` | app_read | Read data, without secrets and personal data. Nothing else |

**Login roles** say *who* signs in. Each is a member of one group role. None is a superuser, and none may
create roles or databases, replicate, or bypass row security.

| Login | Member of | Used by |
|---|---|---|
| `ltp_migrator` | `ltp_owner` | Flyway, when the Control Service starts. It switches to the owner role (`spring.flyway.init-sqls: SET ROLE ltp_owner`), so the objects belong to the role, not to the login |
| `ltp_app` | `ltp_app_write` | The Control Service at run time (`spring.datasource`) |
| `ltp_readonly` | `ltp_app_read` | People and tools that only read: reports, support, `psql` |

The PostgreSQL superuser (`POSTGRES_USER`) exists because the database image needs it. It is used only to
create the roles and for administration, never by the application.

Splitting groups from logins keeps passwords and privileges apart: another person or tool that needs read
access gets a login of its own and `GRANT ltp_app_read`, without sharing a password or repeating grants.

## Privileges

### `ltp_app_write` (the Control Service)

| Table | SELECT | INSERT | UPDATE | DELETE | Why not more |
|---|:-:|:-:|:-:|:-:|---|
| `users` | ✓ | ✓ | ✓ | | Accounts are soft-deleted |
| `settings` | ✓ | | ✓ | | The keys are reference data added by migrations |
| `scenarios` | ✓ | ✓ | ✓ | | Scenarios are history of runs |
| `scenario_versions` | ✓ | ✓ | | | Immutable (also a trigger) |
| `workers` | ✓ | ✓ | ✓ | | A returning worker reuses its row |
| `targets` | ✓ | ✓ | ✓ | | Targets are soft-deleted: runs keep referring to them (V11) |
| `api_tokens` | ✓ | ✓ | ✓ | | Tokens are revoked, not deleted: the list and the audit keep them (V12) |
| `baselines` | ✓ | ✓ | ✓ | | Replaced, not deleted: the history stays (V13; also a trigger) |
| `rules` | ✓ | ✓ | ✓ | ✓ | Rules are settings: changed and deleted; the verdict keeps a copy of what it checked. The last rule of a scenario with a baseline stays (V14; trigger) |
| `runs` | ✓ | ✓ | ✓ | | History |
| `run_segments` | ✓ | ✓ | ✓ | | History |
| `run_segment_attempts` | ✓ | ✓ | | | Earlier attempts never change |
| `metric_points` | ✓ | ✓ | | | Raw layer: rows are only added |
| `run_metrics` | ✓ | ✓ | ✓ | | Rewritten when a late second arrives (upsert) |
| `run_summary` | ✓ | ✓ | ✓ | | Recomputed when more raw rows arrive (upsert) |
| `verdicts` | ✓ | ✓ | | | Computed once, never changed (V15; also a trigger) |
| `verdict_rule_results` | ✓ | ✓ | | | Insert-only, like the verdict (V15; also a trigger) |
| `audit_log` | ✓ | ✓ | | ✓ | DELETE only for the retention job; the append-only trigger refuses every other delete |
| `flyway_schema_history` | | | | | Only Flyway reads it |

Also: `USAGE, SELECT` on the identity sequences. No `TRUNCATE`, `REFERENCES` or `TRIGGER` anywhere, and no
`CREATE` in the schema. `UPDATE` on `users`, `scenarios`, `targets`, `runs` and `workers` is also what the row locks
(`SELECT … FOR UPDATE`) need.

### `ltp_app_read` (read-only)

`SELECT` on every table except `flyway_schema_history`, with these columns left out:

| Table | Hidden columns | Why |
|---|---|---|
| `users` | `login`, `email`, `password_hash` | Personal data; secret |
| `workers` | `secret_hash` | Secret |
| `targets` | `token`, `created_by`, `deleted_by` | The token proves ownership until it is published; who added or deleted a target is not needed for reports (V11) |
| `api_tokens` | `token_hash`, `user_id`, `name` | The hash identifies a secret; the owner leads to a person, and names often hold project or person names (V12) |
| `baselines` | `set_by` | Leads to a person; reports need which run is the baseline, not who chose it (V13) |
| `rules` | `created_by`, `updated_by` | Lead to a person; reports need the rule, not who wrote it (V14) |
| `audit_log` | `actor`, `ip`, `details` | Personal data: who did what, from where |

### Database and schema

- `CONNECT` on the database only for the three group roles (revoked from `PUBLIC`).
- On schema `public`: `USAGE, CREATE` for `ltp_owner`, `USAGE` for the other two; nothing for `PUBLIC`.

## Where this is defined

| What | Where | Why there |
|---|---|---|
| Roles, logins, passwords, database and schema rights | [`deploy/postgres/initdb/10-ltp-roles.sh`](../deploy/postgres/initdb/10-ltp-roles.sh), run as superuser | Roles belong to the PostgreSQL cluster, not to the schema; passwords come from `deploy/.env` and must not be in Git |
| Which role may do what with each table | [`V10__roles_and_privileges.sql`](../control-service/src/main/resources/db/migration/V10__roles_and_privileges.sql); later tables in their own migration (`V11__targets.sql`, `V12__api_tokens.sql`, `V13__baselines.sql`, `V14__rules.sql`, `V15__verdicts.sql`) | Grants change together with the tables, so they are migrations |
| Which login the application and Flyway use | [`application.yml`](../control-service/src/main/resources/application.yml), [`docker-compose.yml`](../deploy/docker-compose.yml) | |

**When a migration adds a table**, it grants on it in the same file. `SchemaV10Tests` fails until it does:
it compares the tables in the schema with the list of tables it has privileges for, and the privileges of
`ltp_app` with the matrix above. Sequences of new tables are covered automatically
(`ALTER DEFAULT PRIVILEGES … ON SEQUENCES TO ltp_app_write`); tables deliberately are not, so that every
new table gets an explicit decision.

## Passwords

- The three login passwords are set in `deploy/.env` (`LTP_DB_MIGRATOR_PASSWORD`, `LTP_DB_APP_PASSWORD`,
  `LTP_DB_READONLY_PASSWORD`), which is not in Git, and so is the superuser's (`POSTGRES_PASSWORD`).
  `.env.example` holds placeholders only.
- **No password has a default** in `docker-compose.yml` or `application.yml`. A missing one stops the
  start instead of falling back to a well-known value: the database container refuses to initialise, and
  the Control Service cannot connect or migrate.
- PostgreSQL stores them as **SCRAM-SHA-256** verifiers (its default `password_encryption`), not in plain
  text and not as MD5. `SchemaV10Tests` checks this.
- Application users' passwords are a separate matter: bcrypt hashes in `users.password_hash`
  (see the [data dictionary](data-dictionary.md#users)).

## Setting up and changing

**New database.** Nothing to do by hand: on its first start, the postgres container runs every script in
`deploy/postgres/initdb/`, and the Control Service then migrates as `ltp_migrator`.

**Database created before V10** (its tables belong to the superuser). Once, before starting the new
version of the Control Service:

```sh
# 1. Add the three LTP_DB_*_PASSWORD values to deploy/.env, then recreate postgres so it sees them
docker compose -f deploy/docker-compose.yml up -d postgres
# 2. Create the roles and hand the existing tables and functions to ltp_owner
docker compose -f deploy/docker-compose.yml exec postgres sh /docker-entrypoint-initdb.d/10-ltp-roles.sh
# 3. Start the rest; Flyway applies V10 as ltp_migrator
docker compose -f deploy/docker-compose.yml up -d
```

**Change a password.** Edit `deploy/.env`, run steps 1 and 2 again, then restart the Control Service if it
was the migrator or app password. The script can be run any number of times.

**Look at the data read-only:**

```sh
docker compose -f deploy/docker-compose.yml exec postgres psql -h localhost -U ltp_readonly -d ltp
```

**Check the roles** (as the superuser):

```sql
\du ltp_*
SELECT grantee, table_name, string_agg(privilege_type, ', ' ORDER BY privilege_type)
FROM information_schema.role_table_grants
WHERE grantee LIKE 'ltp\_%' GROUP BY grantee, table_name ORDER BY grantee, table_name;
```

## Tests

The integration tests use the same roles as production: the test database runs
`10-ltp-roles.sh` on start, Flyway migrates as `ltp_migrator`, and the application connects as `ltp_app`.
So every test of the API also proves that `ltp_app`'s privileges are enough.

Two test-only additions let tests do what the application may not:
- The tests of the schema itself (`SchemaV1Tests` … `SchemaV9Tests`, annotated `@AsDatabaseOwner`) switch
  to `ltp_owner` inside their transaction. Otherwise "permission denied" would hide the constraint or
  trigger under test.
- Clean-up that deletes users or runs goes through `DatabaseOwner`.

Both rely on a grant that exists only in the test database
(`GRANT ltp_owner TO ltp_app WITH INHERIT FALSE, SET TRUE`, in `src/test/resources/db/initdb/`).
`INHERIT FALSE` means `ltp_app` still has only `ltp_app_write`'s privileges unless a test switches
explicitly.

`SchemaV10Tests` checks:
- the application connects as `ltp_app`, which is not privileged;
- no LTP login is a superuser, and every password is a SCRAM hash;
- every table and function belongs to `ltp_owner`;
- `ltp_app` has exactly the privileges in the matrix above, and every table has a decision;
- `ltp_app` cannot create, alter or drop tables, delete history, change immutable rows, insert settings,
  truncate, or read Flyway's table;
- `ltp_readonly` reads, but cannot write or see the hidden columns.
