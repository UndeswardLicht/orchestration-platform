# Database

LTP stores everything in one **PostgreSQL 18** database. The schema is created and changed only by
**Flyway migrations** kept in Git. This is a **transactional (OLTP)** database: users edit scenarios, start and cancel runs, and workers report
metrics concurrently, and the database keeps all of that consistent.

| | |
|---|---|
| DBMS | PostgreSQL 18.7 (`postgres:18.7-alpine`, same image in Compose and in the tests) |
| Schema source | [`control-service/src/main/resources/db/migration/`](../control-service/src/main/resources/db/migration) (`V1__init.sql` … `V18__run_k6_errors.sql`) |
| Applied by | Flyway, when the Control Service starts; Hibernate only validates (`ddl-auto: validate`) |
| Tables | 18 tables + Flyway's own `flyway_schema_history` |
| Owner of the data | `control-service` (the only service that connects to the database) |
| Access | Three roles, none a superuser: `ltp_owner` (schema), `ltp_app_write` (the application), `ltp_app_read` (read-only, no personal data) |

## Materials

| Document | Contents |
|---|---|
| [Logical schema](logical-schema.md) | Colour-coded diagram of all tables and relationships ([SVG](logical-schema.svg)), plus the same model as a Mermaid ER diagram |
| [Data dictionary](data-dictionary.md) | Every table and column: type, NULL, default, key, constraints, meaning, and data quality expectations |
| [Integrity and transactions](integrity-and-transactions.md) | Which rules the database enforces, the triggers, and how transactions and locks keep concurrent work consistent |
| [Indexes](indexes.md) | Every index and the query it exists for |
| [Roles and access](roles-and-access.md) | Database roles and logins, what each may do with each table, passwords, how to set them up |
| [Test data](test-data.md) | Reference data, and a demo data script ([`seed/demo-data.sql`](seed/demo-data.sql)) that fills every table with edge cases; how to load it |
| [Migrations](../control-service/src/main/resources/db/migration) | The DDL: the only way the schema is created or changed |

## Why PostgreSQL

- **The data is relational and has strict rules.** Users write scenarios, scenarios have numbered
  versions, a run executes exactly one version and is split into segments on workers, and metrics belong
  to segments. These are foreign keys, unique keys and cross-column rules (for example, "a FAILED run
  always has a reason"). A relational DBMS checks them for every writer.
- **Concurrency needs transactions and row locks.** Two users starting runs at the same moment must not
  book the same worker, and two editors must not create the same version number. PostgreSQL provides
  row locks (`SELECT … FOR UPDATE`, with `SKIP LOCKED`) and partial unique indexes for this
  (see [Integrity and transactions](integrity-and-transactions.md)).
- **The metrics volume is small.** A run produces at most one row per worker and second: 4 workers ×
  30 min ≈ 7 200 rows. Percentiles are computed by merging t-digests in the application, which no
  time-series database would do for us. A second DBMS (TimescaleDB, InfluxDB, ClickHouse) would add a
  service to run on a 2 vCPU VM without a real benefit, so it was rejected.
- **No NoSQL.** None of the data is schemaless. The one JSON column (`audit_log.details`) is justified in
  the [data dictionary](data-dictionary.md#audit_log).

## Schema areas

The [logical schema](logical-schema.md) groups the 16 tables into five areas, each with its own colour:

| Area | Tables | What it holds |
|---|---|---|
| Users and settings | `users`, `settings`, `api_tokens` | Accounts with roles; limits the admin can change; API tokens for CI |
| Scenarios | `scenarios`, `scenario_versions`, `baselines`, `rules` | k6 scripts; versions are immutable; each scenario's baseline run and the ones it replaced; threshold rules relative to the baseline |
| Runs and execution | `targets`, `runs`, `run_segments`, `run_segment_attempts`, `workers` | Hosts whose ownership was proven, a load test against one of them, its split into segments, and the workers that ran them |
| Metrics | `metric_points`, `run_metrics`, `run_summary` | Per-worker seconds → cluster seconds → one summary per run |
| Verdicts | `verdicts`, `verdict_rule_results` | The result of comparing an ended run with its scenario's baseline by the rules, with one result per rule; insert-only |
| Audit | `audit_log` | Who did what; append-only |

## Data layers in the metrics area

The metrics tables form three layers, each built only from the one before it:

```
metric_points  (raw)        one row per segment attempt and second, as the worker sent it
      │ merge the workers' t-digests of each second
      ▼
run_metrics    (aggregated) one row per run and second: the whole cluster
      │ merge the steady seconds (after warm-up, up to the planned end)
      ▼
run_summary    (mart)       one row per run: the numbers the UI, history and comparisons read
```

Why layers here: the raw rows are never changed (a resent batch is ignored), so the two layers above
them can always be recomputed. A late second rewrites its `run_metrics` row, and a summary is recomputed
when more raw rows arrive than it was built from (`run_summary.points`). Percentiles are never averaged:
each layer merges the t-digests of the layer below. Other areas are plain transactional tables and need
no layers.

## How the schema is created and versioned

- **Only migrations change the schema.** Each change is a new file `V<n>__<what>.sql` in
  [`db/migration`](../control-service/src/main/resources/db/migration). Nothing is created by hand or
  by Hibernate.
- **Flyway applies them on start**, in version order, each in its own transaction. It records every
  applied migration in `flyway_schema_history` (version, description, checksum, when, by whom, success).
- **Applied migrations never change.** Flyway compares checksums on every start and refuses to start if
  an applied file was edited.
- **The code must match the schema.** Hibernate runs with `ddl-auto: validate`: the Control Service does
  not start if an entity and the schema disagree.
- **Migrations run as the owner role, not as a superuser.** Flyway signs in as `ltp_migrator` and works
  as `ltp_owner`; a migration that adds a table grants on it in the same file
  ([Roles and access](roles-and-access.md)).
- **Every migration has a test.** `SchemaV1Tests` … `SchemaV13Tests` run the migrations on a fresh
  PostgreSQL (Testcontainers, same image as production) and check that the constraints and triggers
  accept valid rows and refuse invalid ones. CI (`mvn verify`) runs them on every pull request and on
  every push to `main`.
- **Git keeps the history.** Each migration is added in the pull request of the user story that needs
  it, so `git log` and the PR show why the schema changed.

| Migration | Story | Change |
|---|---|---|
| `V1__init.sql` | T-03 | `users`, `scenarios`, `scenario_versions` (immutable by trigger), `workers`, `settings` with default limits |
| `V2__runs.sql` | US-03 | `runs` with typed load profile, `run_segments`; one active segment per worker |
| `V3__run_limits.sql` | US-22 | `runs.rps_limit`; range check on the limit settings |
| `V4__k6_container_limits.sql` | US-08 | `runs.k6_cpus`, `runs.k6_mem_mb`; range check extended |
| `V5__metric_points.sql` | T-05 | `metric_points` (raw layer) |
| `V6__cluster_metrics.sql` | US-10 | `run_metrics`, `run_summary`, `runs.warmup_sec` |
| `V7__audit_log.sql` | NFR-06 | `audit_log`, append-only by trigger |
| `V8__run_cancel.sql` | US-04 | CANCELLING / CANCELLED states, `runs.cancelled_by`, `runs.cancel_requested_at` |
| `V9__run_reassign.sql` | US-07 | `run_segment_attempts`, LOST segments, `runs.reassigned`, `run_summary.gap_seconds` |
| `V10__roles_and_privileges.sql` | — | Privileges of `ltp_app_write` and `ltp_app_read` on every table (the roles come from [`10-ltp-roles.sh`](../deploy/postgres/initdb/10-ltp-roles.sh)) |
| `V11__targets.sql` | US-21 | `targets` (hosts whose ownership was verified, soft-deleted), `runs.target_id`; grants on the new table |
| `V12__api_tokens.sql` | US-24 | `api_tokens` (hash and prefix of tokens for CI, revoked by marking); grants without hash, owner and name for the read role |
| `V13__baselines.sql` | US-11 | `baselines` (a scenario's known good run; one active per scenario by a partial unique index, the replaced ones kept as history by trigger); grants without `set_by` for the read role |
| `V14__rules.sql` | US-12 | `rules` (threshold rules relative to the baseline; enums and tolerance ranges as CHECKs, one per metric and direction, the last rule of a scenario with a baseline kept by trigger); default rules for scenarios that had a baseline; grants without `created_by`/`updated_by` for the read role |
| `V15__verdicts.sql` | US-13 | `verdicts`, `verdict_rule_results` (insert-only by trigger, a copy of each rule as it was checked, status agrees with the limit by CHECK), `runs.verdict` (PENDING, then set once to the stored verdict; NULL for runs that ended before); grants: insert-only for the application, all of it for the read role (no personal data) |
| `V16__verdict_confirmation.sql` | US-14 | `verdict_rule_results.confirm_runs`, `in_a_row` (the rule's confirmation as it was, and on how many runs in a row it was broken; CHECKs tie them to the status; old results filled once), deferred trigger: the verdict follows its rule results (FAIL, else WARN, else PASS); grants unchanged (the table grants of V15 cover the new columns) |
| `V17__run_history_indexes.sql` | US-18 | Two indexes on `runs` for the run history filtered by verdict: per scenario version, and over all scenarios. No new table or column, so grants are unchanged |
| `V18__run_k6_errors.sql` | T-15 | `runs.k6_errors`: what k6 logged as errors, with the script line. The column belongs to a table whose rights are granted for the whole table, so grants are unchanged |

## Run it and look inside

Start the stack as described in the [main README](../README.md#run-locally). On its first start the
database container creates the roles; the Control Service then creates the schema. A database created
before V10 needs the roles once by hand ([how](roles-and-access.md#setting-up-and-changing)). To see
the application with data in it, load the [demo data](test-data.md#load-the-demo-data). To open
`psql` in the database container as the superuser:

```sh
docker compose -f deploy/docker-compose.yml exec postgres sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
```

Useful queries:

```sql
-- Which migrations are applied
SELECT installed_rank, version, description, installed_on, success FROM flyway_schema_history ORDER BY installed_rank;

-- Tables, and the full definition of one of them (columns, constraints, indexes, triggers)
\dt
\d+ runs

-- Reference data inserted by V1
SELECT * FROM settings ORDER BY key;

-- Roles
\du ltp_*
```

To read the data as the read-only role instead (asks for `LTP_DB_READONLY_PASSWORD`):

```sh
docker compose -f deploy/docker-compose.yml exec postgres psql -h localhost -U ltp_readonly -d ltp
```
