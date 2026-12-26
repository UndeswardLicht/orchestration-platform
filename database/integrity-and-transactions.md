# Data integrity and transactions

The database is the last line of defence: every rule that can be stated on the data is a constraint or
a trigger, so it holds for any writer (the application, a migration, someone in `psql`). The application
checks the same rules first to give friendly error messages, and turns the rare violation that slips
through a race into an HTTP 409.

## Means used

| Means | Where | Example |
|---|---|---|
| Primary keys | every table | identity `id`, or composite natural keys such as `(run_segment_id, attempt, second)` |
| Foreign keys | 18, see [logical schema](logical-schema.md#relationships) | `runs.scenario_version_id → scenario_versions` |
| `NOT NULL` | every column that must have a value | all keys and statuses |
| `UNIQUE`, including expression and partial unique indexes | names, version numbers, positions, active segments | `lower(login) WHERE deleted_at IS NULL` |
| `CHECK` on one column | value sets, ranges, formats | `status IN (…)`, `sha256 ~ '^[0-9a-f]{64}$'` |
| `CHECK` across columns | rules that tie columns to a status | a FAILED run always has a reason |
| Defaults | creation times, counters | `created_at DEFAULT now()`, `attempt DEFAULT 1` |
| Triggers | rules no constraint can express | immutable scenario versions, append-only audit log |
| Transactions and row locks | every write | see [Transactions](#transactions) |
| Privileges | every table | the application's role cannot delete history, change immutable rows or alter the schema ([Roles and access](roles-and-access.md)) |

**No cascading deletes.** All foreign keys use the default `NO ACTION`. The application deletes nothing
except old audit entries (which nothing references), users and targets are soft-deleted, and a run's history must
outlive any change elsewhere. A delete that would leave an orphan is refused by the database.

## Rules enforced by the database

| Rule | How |
|---|---|
| Scenario versions never change (US-02) | Triggers reject `UPDATE`, `DELETE` and `TRUNCATE` on `scenario_versions`; `ltp_app_write` has no `UPDATE` or `DELETE` on it |
| One version number per scenario | `UNIQUE (scenario_id, version)` |
| Script size 1 B – 1 MB, counted in bytes | `CHECK (script <> '' AND octet_length(script) <= 1048576)` |
| Scenario names unique ignoring case | Unique index on `lower(name)` |
| Logins unique ignoring case, reusable after deletion | Partial unique index on `lower(login) WHERE deleted_at IS NULL` |
| Only salted password hashes, never plain text | `CHECK (password_hash ~ '^\{(bcrypt\|argon2[^}]*)\}.+')` |
| Only known roles, statuses, sources, profile types | `CHECK (… IN (…))` |
| A target is a bare lower-case host (no scheme, port, path); one live target per host; tokens are 43 base64url characters and never reused (US-21) | `targets_host_check`, partial unique index `targets_host_live_uq`, `targets_token_check`, `UNIQUE (token)` |
| A verified target says how and has a check; deletion records who | `targets_verified_ck`, `targets_checked_ck`, `targets_deleted_ck` |
| A run's host is its target's host | Composite foreign key `runs (target_id, target_host) → targets (id, host)` |
| Limits are numbers in range, whoever writes them | `settings_limits_ck` (one branch per key) |
| Each load profile has exactly its own fields | `runs_profile_fields_ck` |
| Status and times agree: a FAILED run has a reason; ended runs have `finished_at`; started runs have `started_at` | `runs_failure_reason_ck`, `runs_finished_ck`, `runs_started_ck` |
| Who cancelled and when are set together, exactly for CANCELLING / CANCELLED | `runs_cancel_ck` |
| A run has both k6 resources or neither | `runs_k6_limits_ck` |
| Each worker gets at least 1 request/s of the run's limit | `runs_rps_limit_ck` |
| **A worker runs at most one segment at a time** | Partial unique index `run_segments_one_active_per_worker_uq` on `worker_id WHERE status IN ('ASSIGNED','RUNNING')` |
| One segment per position of a run | `UNIQUE (run_id, idx)` |
| An ended segment has an end time | `run_segments_finished_ck` |
| Earlier attempts say why they ended; their times are in order | `CHECK` on `ended_because`, `run_segment_attempts_order_ck` |
| One raw row per segment attempt and second; a resent second is ignored | Primary key `(run_segment_id, attempt, second)` + `ON CONFLICT DO NOTHING` |
| Seconds are whole UTC seconds; digests have a sane size; counts are not negative | `CHECK` on `metric_points`, `run_metrics`, `run_summary` |
| One cluster row per run and second, one summary per run | Primary keys of `run_metrics`, `run_summary` |
| Error rate between 0 and 1 | `CHECK (error_rate BETWEEN 0 AND 1)` |
| **At most one active baseline per scenario** (US-11) | Partial unique index `baselines_active_uq` on `scenario_id WHERE active` |
| A baseline is a COMPLETED run of its own scenario with complete results; replaced rows say when | Trigger `baselines_run_check`; `baselines_replaced_ck`, `baselines_order_ck` |
| Rules use the API's enums; tolerances stay in range; error rate only in points (US-12) | `rules_metric_ck`, `rules_operator_ck`, `rules_tolerance_type_ck`, `rules_tolerance_ck`, `rules_error_rate_ck`, `rules_confirm_runs_ck` |
| **One rule per metric and direction; a scenario with a baseline keeps at least one rule** (US-12) | Unique index `rules_metric_uq`; trigger `rules_keep_one` |
| **A verdict is computed once and never changes** (US-13, D-2) | Triggers `verdicts_insert_only`, `verdict_rule_results_insert_only`, the `TRUNCATE` triggers, `runs_verdict_once`; `ltp_app_write` has no `UPDATE`/`DELETE` on them |
| A verdict belongs to an ended run; one that did not COMPLETE is ERROR; a compared one names an active baseline of the run's scenario and has no reason | Trigger `verdicts_run_check`; `verdicts_verdict_ck`, `verdicts_compared_ck`, `verdicts_reason_ck` |
| A rule result's status agrees with its values and limit; one result per rule; rule results only for compared verdicts | `verdict_rule_results_status_limit_ck`, `verdict_rule_results_rule_uq`, trigger `verdict_rule_results_verdict_check` |
| Audit entries are never changed; only the retention job deletes old ones | Triggers on `audit_log`, see below; `ltp_app_write` has no `UPDATE` on it |
| Every audit entry names its actor, except the system's; actions are `area.verb`; details are a JSON object | `audit_log_actor_ck`, `CHECK` on `action` and `details` |

## Triggers and functions

| Function | Trigger | Business rule |
|---|---|---|
| `reject_scenario_version_change()` (V1) | `scenario_versions_immutable` `BEFORE UPDATE OR DELETE … FOR EACH ROW`; `scenario_versions_no_truncate` `BEFORE TRUNCATE` | A saved version is the exact script that runs used; changing it would make their results meaningless. Raises `restrict_violation` |
| `check_baseline_run()` (V13) | `baselines_run_check` `BEFORE INSERT … FOR EACH ROW` | Only a COMPLETED run of the same scenario with a stored, complete (not partial) summary can be a baseline: comparing with a run that did not finish would mislead. Raises `check_violation` |
| `reject_baseline_change()` (V13) | `baselines_history` `BEFORE UPDATE OR DELETE … FOR EACH ROW` | The history stays as it was: the only change is replacing the active row (`active` → false, `replaced_at` set). Raises `restrict_violation` |
| `keep_one_rule()` (V14) | `rules_keep_one` `BEFORE DELETE … FOR EACH ROW` | A scenario with an active baseline keeps at least one rule, so a quality gate never passes without a check. Raises `restrict_violation` |
| `reject_rule_move()` (V14) | `rules_stay` `BEFORE UPDATE … FOR EACH ROW` | A rule keeps its id, scenario, creator and creation time; only what it checks changes. Raises `restrict_violation` |
| `check_verdict_run()` (V15) | `verdicts_run_check` `BEFORE INSERT … FOR EACH ROW` | A verdict is for a run that has ended; a run that did not COMPLETE is not compared (ERROR only); the baseline it names is of the run's own scenario and was active when the verdict was computed. Raises `check_violation` |
| `check_rule_result_verdict()` (V15) | `verdict_rule_results_verdict_check` `BEFORE INSERT … FOR EACH ROW` | Rule results only for a verdict that came from a comparison (PASS, WARN, FAIL). Raises `check_violation` |
| `reject_verdict_change()`, `reject_verdict_truncate()` (V15) | `verdicts_insert_only`, `verdict_rule_results_insert_only` `BEFORE UPDATE OR DELETE … FOR EACH ROW`; `…_no_truncate` `BEFORE TRUNCATE` | Verdicts are history (computed once, D-2). A `DELETE` passes only when the run row is already gone, i.e. the cascade of a run deleted by the owner. Raises `restrict_violation` |
| `check_verdict_rule_statuses()` (V16) | `verdict_rule_results_statuses_check` `AFTER INSERT … FOR EACH ROW`, a constraint trigger `DEFERRABLE INITIALLY DEFERRED` | The verdict follows its rule results: FAIL if a rule failed, else WARN if one warned, else PASS (US-14). Checked at commit, as the verdict row is written before its results. Raises `check_violation` |
| `check_run_verdict()` (V15) | `runs_verdict_once` `BEFORE INSERT OR UPDATE OF verdict … FOR EACH ROW` | A new run starts PENDING; `runs.verdict` changes once, from PENDING to the stored `verdicts.verdict` of the run. Raises `check_violation` / `restrict_violation` |
| `reject_audit_log_change()` (V7) | `audit_log_append_only` `BEFORE UPDATE OR DELETE … FOR EACH ROW`; `audit_log_no_truncate` `BEFORE TRUNCATE` | The audit log is append-only. A `DELETE` passes only in a transaction that has set `ltp.audit_purge = 'on'` (`SET LOCAL`), which only the retention job does |

## Transactions

PostgreSQL runs at its default isolation level, **READ COMMITTED**. Where that alone would allow a race,
the code takes an explicit row lock or relies on a unique constraint, as listed below.

**Boundaries.** Each service method that changes data is one transaction (Spring `@Transactional`):
the change and its audit entry commit together or not at all. Reads use read-only transactions.
Scheduled jobs (heartbeat monitor, run watchdog, cluster aggregator) work in short transactions of their
own; the aggregator uses one transaction per run, so one broken run cannot hold up the others.

**Migrations** are transactional too: PostgreSQL supports transactional DDL, and Flyway applies each
migration in its own transaction, so a failing migration leaves no half-changed schema.

### Concurrency cases

| Situation | What could go wrong | How it is prevented |
|---|---|---|
| Two users start runs at the same moment | Both book the same free worker | Free workers are selected with `SELECT … FOR UPDATE OF w SKIP LOCKED`: the second start skips workers the first has locked instead of waiting. The partial unique index on active segments is the safety net; its violation becomes "Another run took one of the free workers" (409). Tested by `RunConcurrencyTests` |
| Two editors save a new version of one scenario | Both get the same version number, or one overwrites the other's change | The scenario row is locked (`PESSIMISTIC_WRITE`) before the next number is computed; the editor must name the version they started from, otherwise 409. `UNIQUE (scenario_id, version)` is the safety net. Tested by `ScenarioVersionConcurrencyTests` |
| Heartbeats, finish reports, cancel and the watchdog change one run at once | Decisions made on stale state, e.g. completing a run that was just cancelled | Every change locks the run row first (`SELECT … FOR UPDATE`) and reads its segments only after that. `runs.version` (JPA `@Version`, optimistic locking) is a second guard |
| Two users add the same host at once | Two live targets for one host | Partial unique index `targets_host_live_uq`; the violation becomes "host already added" (409) |
| A run starts while the target's owner deletes it | A run against a host that is no longer verified | The run start reads the live target with `SELECT … FOR SHARE`; delete and verify lock it with `FOR UPDATE`, so one waits for the other: the run is either refused, or saved first and then cancelled by the delete (next row) |
| A target is deleted while runs load its host | Load goes on against a host that nobody allows any more | The delete locks the target, then its QUEUED and RUNNING runs (`SELECT … FOR UPDATE`, ordered by id) and cancels them in the same transaction, so either all of it happens or nothing. `runs.cancel_requested_at` then equals `targets.deleted_at`, which is how such a run is recognised. Tested by `TargetDeletionApiTests` and `TargetDeletionConcurrencyTests` |
| Two users set different baselines of one scenario at once | Two active baselines, or one replacing a row the other just replaced | The scenario row is locked (`SELECT … FOR UPDATE`) before the active baseline is read and replaced, so the second waits and then replaces the first one's. The partial unique index `baselines_active_uq` is the safety net |
| Two users delete the last two rules of a scenario with a baseline at once | No rule left, so the gate passes without a check | The scenario row is locked (`SELECT … FOR UPDATE`) before the rules are counted; the second delete waits and is refused (409). Trigger `rules_keep_one` is the safety net. Setting a first baseline takes the same lock before it adds the default rules |
| Two Control Service instances (or two passes) compute the verdict of one run | Two verdicts, or a verdict that changes | The pass locks the run with `SELECT … FOR UPDATE OF r SKIP LOCKED` and decides only while it is PENDING; the other skips it. The primary key of `verdicts` and the set-once trigger stop a second one in any case |
| A baseline is replaced or a rule changed while a verdict is computed | A verdict against a mix of the old and the new | The verdict pass reads the scenario row `FOR SHARE` before the baseline and the rules; setting a baseline and changing rules lock it `FOR UPDATE`, so one waits for the other |
| Two admins demote each other | No admin left | The active admin rows are locked (`PESSIMISTIC_WRITE`) while counting them; the last admin keeps the role |
| Two requests create the same login or scenario name | Duplicates | Unique (expression) indexes; the violation becomes a 409 |
| A worker resends a metrics batch after a timeout | Seconds counted twice | `INSERT … ON CONFLICT (run_segment_id, attempt, second) DO NOTHING`: the operation is idempotent |
| A worker's second arrives after the cluster second was written | Stale cluster values | `run_metrics` and `run_summary` are written with `INSERT … ON CONFLICT DO UPDATE`; a second whose raw rows changed is merged again |
| A heartbeat arrives while the monitor marks silent workers LOST | A live worker marked LOST | One conditional `UPDATE … WHERE status IN ('ONLINE','BUSY') AND last_heartbeat_at < :cutoff` re-checks the condition at write time |

### Audit entries and rollbacks

- A successful action writes its audit entry **in the same transaction** as the change: if the change
  rolls back, so does the entry.
- A refused action (a run over the limit, a failed sign-in) writes its entry in a **separate
  transaction** (`REQUIRES_NEW`), so the entry survives the rollback that the refusal causes.
- The retention job deletes old entries in one transaction that sets `ltp.audit_purge = 'on'` with
  `SET LOCAL`; the setting ends with that transaction.

## How this is verified

- `SchemaV1Tests` … `SchemaV9Tests` and `SchemaV11Tests` … `SchemaV18Tests` insert valid and invalid rows directly with SQL on a real PostgreSQL
  (Testcontainers) and check that each constraint and trigger accepts or refuses them.
- `RunConcurrencyTests` and `ScenarioVersionConcurrencyTests` start the competing operations in parallel
  threads and check that exactly one wins and the other gets a 409.
- `EntityMappingTests` and `ddl-auto: validate` check that the JPA entities match the schema.
- All integration tests run as `ltp_app`, so they also prove that its privileges are enough;
  `SchemaV10Tests` checks that they are not more ([Roles and access](roles-and-access.md#tests)).
