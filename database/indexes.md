# Indexes

Every index in the schema and the query or rule it exists for. Primary keys and unique constraints
create their index implicitly; all other indexes are created explicitly in the migrations.

**Convention:** every foreign-key column is the leading column of some index (its own or a composite
one), so joins from the parent and the existence check on a parent delete never scan the child table.

## Users and settings

| Index | Table (columns) | Kind | Why |
|---|---|---|---|
| `users_pkey` | `users (id)` | PK | |
| `users_login_uq` | `users (lower(login)) WHERE deleted_at IS NULL` | unique, expression, partial | Rule: logins are unique ignoring case among active accounts. Also serves sign-in, which looks up the active account by `lower(login)` |
| `settings_pkey` | `settings (key)` | PK | Limits are read by key on every run start |
| `settings_updated_by_idx` | `settings (updated_by)` | | Foreign key |

## Scenarios

| Index | Table (columns) | Kind | Why |
|---|---|---|---|
| `scenarios_pkey` | `scenarios (id)` | PK | |
| `scenarios_name_uq` | `scenarios (lower(name))` | unique, expression | Rule: names are unique ignoring case. Also serves the name check when a scenario is created or renamed |
| `scenarios_created_by_idx` | `scenarios (created_by)` | | Foreign key |
| `scenario_versions_pkey` | `scenario_versions (id)` | PK | |
| `scenario_versions_scenario_version_uq` | `scenario_versions (scenario_id, version)` | unique | Rule: one number per version. Also serves "latest version of a scenario" (`ORDER BY version DESC LIMIT 1`), the version list, and the `scenario_id` foreign key |
| `baselines_pkey` | `baselines (id)` | PK | |
| `baselines_active_uq` | `baselines (scenario_id) WHERE active` | unique, partial | Rule: one active baseline per scenario (DB-5). Also "the scenario's baseline" on every run page and every set (one row per scenario) |
| `baselines_scenario_idx` | `baselines (scenario_id, set_at DESC)` | composite | A scenario's baseline history, newest first; also the `scenario_id` foreign key |
| `baselines_run_idx` | `baselines (run_id)` | | Foreign key |
| `baselines_set_by_idx` | `baselines (set_by)` | | Foreign key |
| `rules_pkey` | `rules (id)` | PK | |
| `rules_metric_uq` | `rules (scenario_id, metric, operator)` | unique, composite | Rule: one rule per metric and direction (US-12). Also serves "the rules of a scenario" (the rules editor, every verdict) and the `scenario_id` foreign key |
| `rules_created_by_idx` | `rules (created_by)` | | Foreign key |
| `rules_updated_by_idx` | `rules (updated_by)` | | Foreign key |
| `scenario_versions_created_by_idx` | `scenario_versions (created_by)` | | Foreign key |

## Runs and execution

| Index | Table (columns) | Kind | Why |
|---|---|---|---|
| `runs_pkey` | `runs (id)` | PK | Run page; row locks by id |
| `runs_created_idx` | `runs (created_at DESC)` | | Run list, newest first, paged |
| `runs_scenario_version_created_idx` | `runs (scenario_version_id, created_at DESC)` | composite | Run history of a scenario (US-18) and its last runs for the p95 trend (US-20), newest first: one range per version of the scenario; also the `scenario_version_id` foreign key |
| `runs_version_verdict_created_idx` | `runs (scenario_version_id, verdict, created_at DESC)` | composite | A scenario's runs of one verdict, newest first ("filter by FAIL", US-18). Used when the scenario has a small share of all runs |
| `runs_verdict_created_idx` | `runs (verdict, created_at DESC)` | composite | The run list of all scenarios filtered by verdict, newest first (US-18); PostgreSQL also takes it for a scenario that has most of the runs |
| `runs_status_idx` | `runs (status)` | | The watchdog's searches for QUEUED and RUNNING runs (few rows among many ended ones) |
| `runs_cancelling_idx` | `runs (cancel_requested_at) WHERE status = 'CANCELLING'` | partial | The watchdog's 10 s check for cancels not confirmed in time; holds only the few CANCELLING runs |
| `runs_started_by_idx` | `runs (started_by)` | | Foreign key |
| `runs_cancelled_by_idx` | `runs (cancelled_by)` | | Foreign key |
| `runs_target_idx` | `runs (target_id)` | | Foreign key (`target_id`, `target_host`): its leading column; also "runs against this target" |
| `runs_verdict_pending_idx` | `runs (id) WHERE verdict = 'PENDING'` | partial | The verdict check every 0.5 s looks for ended runs still PENDING; holds only the few runs that are going or just ended (US-13) |
| `api_tokens_pkey` | `api_tokens (id)` | PK | Revoke by id |
| `api_tokens_token_hash_key` | `api_tokens (token_hash)` | unique | Every call with a token looks its hash up here; also: a token is never stored twice |
| `api_tokens_user_idx` | `api_tokens (user_id)` | | Foreign key; the owner's token list and the revocation when the owner becomes a VIEWER |
| `targets_pkey` | `targets (id)` | PK | Target page, verify and delete by id; row lock during a check |
| `targets_token_key` | `targets (token)` | unique | Rule: tokens are never reused |
| `targets_id_host_uq` | `targets (id, host)` | unique | The key `runs` refers to; makes the database check that a run's host is its target's host |
| `targets_host_live_uq` | `targets (host) WHERE deleted_at IS NULL` | unique, partial | Rule: one live target per host. Also serves the check on every run start ("is this host verified?") |
| `targets_created_by_idx` | `targets (created_by)` | | Foreign key |
| `targets_deleted_by_idx` | `targets (deleted_by)` | | Foreign key |
| `run_segments_pkey` | `run_segments (id)` | PK | Worker reports address a segment by id |
| `run_segments_run_idx_uq` | `run_segments (run_id, idx)` | unique | Rule: one segment per position. Also serves "segments of a run in order" and the `run_id` foreign key |
| `run_segments_one_active_per_worker_uq` | `run_segments (worker_id) WHERE status IN ('ASSIGNED','RUNNING')` | unique, partial | Rule: a worker runs one segment at a time (the safety net when two runs start at once). Also serves the free-worker query's `NOT EXISTS` check |
| `run_segments_active_status_idx` | `run_segments (status) WHERE status IN ('ASSIGNED','RUNNING')` | partial | Finding active segments (heartbeat commands, reassignment) without touching finished ones |
| `run_segments_worker_idx` | `run_segments (worker_id)` | | Foreign key; all segments a worker ran |
| `run_segment_attempts_pkey` | `run_segment_attempts (run_segment_id, attempt)` | PK | Earlier attempts of a segment; the check that late metrics come from the worker that had that attempt; also the `run_segment_id` foreign key |
| `run_segment_attempts_worker_idx` | `run_segment_attempts (worker_id)` | | Foreign key |
| `workers_pkey` | `workers (id)` | PK | |
| `workers_name_key` | `workers (name)` | unique | Rule: one row per worker name. A worker that registers again is found by name |
| `workers_status_idx` | `workers (status)` | | Free-worker query (`status = 'ONLINE'`) and the heartbeat monitor (`ONLINE`, `BUSY`) |

## Metrics

| Index | Table (columns) | Kind | Why |
|---|---|---|---|
| `metric_points_pkey` | `metric_points (run_segment_id, attempt, second)` | PK | Rule: one row per segment attempt and second; the conflict target that makes resent batches harmless. Also the per-segment reads and the `run_segment_id` foreign key |
| `metric_points_run_second_idx` | `metric_points (run_id, second)` | composite | The aggregator reads all workers' rows of a run second by second; also the `run_id` foreign key |
| `run_metrics_pkey` | `run_metrics (run_id, second)` | PK | The live chart and the run page read a run's seconds in order; also the upsert target |
| `run_summary_pkey` | `run_summary (run_id)` | PK | One summary per run, read by id |

## Verdicts

| Index | Table (columns) | Kind | Why |
|---|---|---|---|
| `verdicts_pkey` | `verdicts (run_id)` | PK | One verdict per run, read with the run; also the `run_id` foreign key |
| `verdicts_baseline_idx` | `verdicts (baseline_id)` | | Foreign key; later the runs compared with one baseline |
| `verdict_rule_results_pkey` | `verdict_rule_results (id)` | PK | |
| `verdict_rule_results_rule_uq` | `verdict_rule_results (run_id, metric, operator)` | unique, composite | Rule: one result per rule of a scenario. Also the rule results of a run (the run page) and the `run_id` foreign key |

## Audit

| Index | Table (columns) | Kind | Why |
|---|---|---|---|
| `audit_log_pkey` | `audit_log (id)` | PK | |
| `audit_log_at_idx` | `audit_log (at DESC, id DESC)` | composite | The audit page, newest first, paged; `id` makes the order stable for equal times. Also the retention job's `DELETE … WHERE at < :cutoff` |
| `audit_log_action_at_idx` | `audit_log (action, at DESC)` | composite | Filter by action, newest first |
| `audit_log_actor_at_idx` | `audit_log (lower(actor), at DESC)` | composite, expression | Filter by user, ignoring case, newest first |

## Deliberately not indexed

| Column | Why not |
|---|---|
| `workers.secret_hash` | Looked up on every worker request, but the table holds a handful of rows; a sequential scan is cheaper than maintaining an index |
| `audit_log.details` | Only displayed, never searched |
| `runs.target_host` | Not filtered on. Run starts look the host up in `targets` (`targets_host_live_uq`), and runs of a target are found by `target_id` |
