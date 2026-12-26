# Logical schema

![LTP logical database schema](logical-schema.svg)

Also as [PNG](logical-schema.png). The diagram is drawn by
[`tools/draw_logical_schema.py`](tools/draw_logical_schema.py) from the tables of migrations V1–V18; column
details are in the [data dictionary](data-dictionary.md).

**Reading the diagram**

- Each coloured block is one area of the model (below). The header of a table has the colour of its
  area; a note on the right of the header marks special tables (*immutable*, *append-only*, metrics
  layers).
- In each table the key columns come first: **PK** primary key, **FK** foreign key, **UK** part of a
  unique key. *Italic grey* columns may be NULL; all others are `NOT NULL`.
- Lines are foreign keys, drawn from the referencing column to the referenced table, with crow's-foot
  ends (legend at the top).

## Areas

| Area | Tables | Role in the system |
|---|---|---|
| **Users and settings** (blue) | `users`, `settings`, `api_tokens` | Who may do what (ADMIN, DEVELOPER, VIEWER); platform limits that every run copies at its start; the API tokens CI pipelines sign in with (only their hash is kept) |
| **Scenarios** (green) | `scenarios`, `scenario_versions`, `baselines`, `rules` | k6 scripts. A scenario has numbered versions that never change once saved, and one baseline run that later runs are compared with; the ones it replaced stay as history. Its threshold rules say how far a run may be from the baseline |
| **Runs and execution** (orange) | `targets`, `runs`, `run_segments`, `run_segment_attempts`, `workers` | A run executes one scenario version against a host whose owner proved control of it (a verified target); it is split into one segment per worker; a segment moved away from a lost worker keeps its earlier attempts |
| **Metrics** (purple) | `metric_points` → `run_metrics` → `run_summary` | Raw per-worker seconds, cluster seconds, and the result of the run: three layers |
| **Verdicts** (red) | `verdicts`, `verdict_rule_results` | The result of comparing an ended run with its scenario's baseline by the rules, computed once; each rule's result keeps a copy of the rule as it was checked |
| **Audit** (grey) | `audit_log` | Append-only record of actions; deliberately not linked to `users` |

## Relationships

| Child (FK column) | Parent | Cardinality (parent : child) | Meaning |
|---|---|---|---|
| `settings.updated_by` | `users` | 0..1 : 0..n | Admin who last changed a limit (NULL for the defaults) |
| `api_tokens.user_id` | `users` | 1 : 0..n | The owner of an API token; the token acts as this user, with DEVELOPER rights at most |
| `scenarios.created_by` | `users` | 1 : 0..n | Author of a scenario |
| `scenario_versions.scenario_id` | `scenarios` | 1 : 1..n | Versions of a scenario (version 1 is saved together with the scenario) |
| `scenario_versions.created_by` | `users` | 1 : 0..n | Who saved a version |
| `baselines.scenario_id` | `scenarios` | 1 : 0..n | A scenario's baselines: at most one active, the rest replaced |
| `baselines.run_id` | `runs` | 1 : 0..n | The run that is (or was) the baseline; in practice once per scenario |
| `baselines.set_by` | `users` | 1 : 0..n | Who made the run the baseline |
| `rules.scenario_id` | `scenarios` | 1 : 0..n | A scenario's threshold rules: one per metric and direction; at least one once the scenario has a baseline |
| `rules.created_by` | `users` | 1 : 0..n | Who added a rule (for the default rules: who set the first baseline) |
| `rules.updated_by` | `users` | 0..1 : 0..n | Who changed a rule last |
| `runs.scenario_version_id` | `scenario_versions` | 1 : 0..n | The exact script a run executes |
| `runs.started_by` | `users` | 1 : 0..n | Who started a run |
| `runs.cancelled_by` | `users` | 0..1 : 0..n | Who cancelled it, if anyone |
| `runs.target_id` (with `target_host`) | `targets` | 0..1 : 0..n | The verified target a run was started against; NULL for runs from before V11. The key is the pair (`id`, `host`), so a run's host always is its target's host |
| `targets.created_by` | `users` | 1 : 0..n | Who added the host (and may verify and delete it) |
| `targets.deleted_by` | `users` | 0..1 : 0..n | Who deleted the target, if anyone |
| `run_segments.run_id` | `runs` | 1 : 1..n | A run is split into `worker_count` segments |
| `run_segments.worker_id` | `workers` | 1 : 0..n | Worker of the current attempt; at most one active segment per worker |
| `run_segment_attempts.run_segment_id` | `run_segments` | 1 : 0..n | Earlier attempts of a reissued segment |
| `run_segment_attempts.worker_id` | `workers` | 1 : 0..n | Worker that lost the attempt |
| `metric_points.run_segment_id` | `run_segments` | 1 : 0..n | Seconds measured by a segment |
| `metric_points.run_id` | `runs` | 1 : 0..n | Copy of the segment's run, for per-run reads |
| `run_metrics.run_id` | `runs` | 1 : 0..n | Cluster seconds of a run |
| `run_summary.run_id` | `runs` | 1 : 0..1 | The result of an ended run |
| `verdicts.run_id` | `runs` | 1 : 0..1 | The verdict of an ended run; none while it goes, and for runs that ended before V15 |
| `verdicts.baseline_id` | `baselines` | 0..1 : 0..n | The baseline the run was compared with |
| `verdict_rule_results.run_id` | `verdicts` | 1 : 0..n | One result per rule checked; none when the run was not compared. `rule_id` has no foreign key: the rule may change or go, the result stays |

`runs` and `workers` are in a many-to-many relationship through `run_segments`, which carries its own
attributes (position, status, attempt, times).

`audit_log` has no foreign keys on purpose: an entry keeps its meaning after a user is renamed or deleted,
refusals are written in their own transaction while the caller may hold locks on user rows, and a failed
sign-in names a login that may not exist.

## Normalisation

The schema is in third normal form, with these deliberate exceptions, all of them derived data that the
application writes and can rebuild:

| Where | What is redundant | Why it is kept |
|---|---|---|
| `metric_points.run_id` | Derivable from `run_segment_id` | Per-run reads of every second need no join; rows are never updated |
| `run_metrics` | Derivable from `metric_points` | Merging t-digests on every read of the live view would be repeated work |
| `run_summary` | Derivable from `run_metrics` | Read by run history and comparisons; computed once when the run ends |
| `runs.verdict` | Copy of `verdicts.verdict` (or PENDING) | The run list shows it, and filters by it (US-18), without a join; set once, by trigger only to the stored verdict |
| `verdict_rule_results.metric`, `operator`, `tolerance_type`, `tolerance` | Copies of the `rules` row | Not redundant in time: the rule may change or be deleted, the result must keep what was checked |
| `runs.rps_limit`, `k6_cpus`, `k6_mem_mb`, `warmup_sec` | Copies of `settings` values | Not redundant in time: the settings may change later, and the run must keep the values it ran with |

## Same model as a Mermaid ER diagram

GitHub renders this block; it shows the same tables and relationships without the area colours.

```mermaid
erDiagram
    users |o--o{ settings : "updated_by"
    users ||--o{ api_tokens : "user_id"
    users ||--o{ scenarios : "created_by"
    users ||--o{ scenario_versions : "created_by"
    scenarios ||--|{ scenario_versions : "scenario_id"
    scenario_versions ||--o{ runs : "scenario_version_id"
    users ||--o{ runs : "started_by"
    users |o--o{ runs : "cancelled_by"
    targets |o--o{ runs : "target_id"
    users ||--o{ targets : "created_by"
    users |o--o{ targets : "deleted_by"
    runs ||--|{ run_segments : "run_id"
    workers ||--o{ run_segments : "worker_id"
    run_segments ||--o{ run_segment_attempts : "run_segment_id"
    workers ||--o{ run_segment_attempts : "worker_id"
    run_segments ||--o{ metric_points : "run_segment_id"
    runs ||--o{ metric_points : "run_id"
    runs ||--o{ run_metrics : "run_id"
    runs ||--o| run_summary : "run_id"
    scenarios ||--o{ baselines : "scenario_id"
    runs ||--o{ baselines : "run_id"
    users ||--o{ baselines : "set_by"
    scenarios ||--o{ rules : "scenario_id"
    users ||--o{ rules : "created_by"
    users |o--o{ rules : "updated_by"
    runs ||--o| verdicts : "run_id"
    baselines |o--o{ verdicts : "baseline_id"
    verdicts ||--o{ verdict_rule_results : "run_id"

    users {
        bigint id PK
        varchar login UK
        varchar email
        varchar password_hash
        varchar role
        timestamptz created_at
        timestamptz deleted_at
    }
    settings {
        varchar key PK
        bigint updated_by FK
        varchar value
        timestamptz updated_at
    }
    api_tokens {
        bigint id PK
        bigint user_id FK
        varchar token_hash UK
        varchar name
        varchar prefix
        timestamptz created_at
        timestamptz expires_at
        timestamptz last_used_at
        timestamptz revoked_at
    }
    scenarios {
        bigint id PK
        bigint created_by FK
        varchar name UK
        varchar description
        timestamptz created_at
    }
    scenario_versions {
        bigint id PK
        bigint scenario_id FK
        bigint created_by FK
        int version
        text script
        varchar sha256
        timestamptz created_at
    }
    baselines {
        bigint id PK
        bigint scenario_id FK
        bigint run_id FK
        bigint set_by FK
        boolean active
        timestamptz set_at
        timestamptz replaced_at
    }
    rules {
        bigint id PK
        bigint scenario_id FK
        bigint created_by FK
        bigint updated_by FK
        varchar metric
        varchar operator
        varchar tolerance_type
        float8 tolerance
        smallint confirm_runs
        timestamptz created_at
        timestamptz updated_at
    }
    workers {
        bigint id PK
        varchar name UK
        varchar status
        float8 cpus
        int mem_mb
        varchar version
        varchar secret_hash
        timestamptz last_heartbeat_at
        timestamptz registered_at
    }
    targets {
        bigint id PK
        bigint created_by FK
        bigint deleted_by FK
        varchar host UK
        varchar token UK
        timestamptz created_at
        timestamptz verified_at
        varchar verified_by_method
        timestamptz last_check_at
        varchar last_error
        timestamptz deleted_at
    }
    runs {
        bigint id PK
        bigint started_by FK
        bigint cancelled_by FK
        bigint scenario_version_id FK
        bigint target_id FK
        varchar target_url
        varchar target_host
        varchar profile_type
        int vus
        int rate
        int pre_allocated_vus
        int max_vus
        int duration_sec
        int worker_count
        int rps_limit
        numeric k6_cpus
        int k6_mem_mb
        int warmup_sec
        varchar status
        varchar failure_reason
        varchar k6_errors
        varchar verdict
        varchar source
        timestamptz created_at
        timestamptz started_at
        timestamptz finished_at
        timestamptz cancel_requested_at
        boolean reassigned
        bigint version
    }
    run_segments {
        bigint id PK
        bigint run_id FK
        bigint worker_id FK
        int idx
        varchar segment
        varchar sequence
        int attempt
        varchar status
        timestamptz assigned_at
        timestamptz started_at
        timestamptz finished_at
        int exit_code
    }
    run_segment_attempts {
        bigint run_segment_id PK, FK
        int attempt PK
        bigint worker_id FK
        timestamptz assigned_at
        timestamptz started_at
        timestamptz ended_at
        varchar ended_because
    }
    metric_points {
        bigint run_segment_id PK, FK
        int attempt PK
        timestamptz second PK
        bigint run_id FK
        bytea digest
        bigint reqs
        bigint failed
        int vus
        timestamptz received_at
    }
    run_metrics {
        bigint run_id PK, FK
        timestamptz second PK
        int workers
        bigint reqs
        bigint failed
        int vus
        float8 p50
        float8 p95
        float8 p99
        float8 mean
        bytea digest
        timestamptz updated_at
    }
    run_summary {
        bigint run_id PK, FK
        timestamptz window_from
        timestamptz window_to
        int seconds
        boolean warmup_left_out
        int gap_seconds
        bigint reqs
        bigint failed
        float8 rps
        float8 error_rate
        float8 p50
        float8 p95
        float8 p99
        float8 mean
        float8 max
        bytea digest
        boolean partial
        int points
        timestamptz computed_at
    }
    verdicts {
        bigint run_id PK, FK
        bigint baseline_id FK
        varchar verdict
        varchar reason
        timestamptz last_report_at
        timestamptz computed_at
    }
    verdict_rule_results {
        bigint id PK
        bigint run_id FK
        bigint rule_id
        varchar metric
        varchar operator
        varchar tolerance_type
        float8 tolerance
        float8 baseline_value
        float8 actual_value
        float8 limit_value
        float8 diff_pct
        varchar status
    }
    audit_log {
        bigint id PK
        timestamptz at
        varchar action
        varchar actor_kind
        varchar actor
        varchar ip
        json details
    }
```
