# Test data

Two kinds of data fill a new database:

| Data | Tables | Where | When |
|---|---|---|---|
| **Reference data** | `settings` (the limits: maximum request rate and duration, k6 container CPUs and memory, warm-up) | Migration [`V1__init.sql`](../control-service/src/main/resources/db/migration/V1__init.sql) | Always: Flyway inserts it when it creates the schema, so every database has it. Its values are range-checked (`settings_limits_ck`, see the [data dictionary](data-dictionary.md#settings)) |
| **Demo and test data** | Every other table | [`seed/demo-data.sql`](seed/demo-data.sql) | On request, into a database the Control Service has already migrated |

`settings` is the only reference table: the other fixed value sets (roles, statuses, load profiles) are
`CHECK` constraints, not lookup tables ([conventions](data-dictionary.md#conventions)).

## Load the demo data

1. Start the stack and let the Control Service start once, so that the schema exists
   ([main README](../README.md#run-locally)).
2. Load the script into the database container, in one transaction:

   ```sh
   docker compose -f deploy/docker-compose.yml exec -T postgres \
     sh -c 'psql -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < database/seed/demo-data.sql
   ```

   PowerShell has no `<`; pipe the file instead:

   ```powershell
   Get-Content -Raw database/seed/demo-data.sql | docker compose -f deploy/docker-compose.yml exec -T postgres sh -c 'psql -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
   ```

3. Sign in with the admin login from `deploy/.env` and open the run history. Nobody can sign in as a demo
   user (see below).

**Rules the script keeps**

- **It writes as the application.** Its first statement is `SET LOCAL ROLE ltp_app_write`, so every row
  passes the same privileges, constraints and triggers as the application's own writes
  ([Roles and access](roles-and-access.md)). The superuser only opens the connection.
- **It loads once.** A second load stops at the first row (`users_login_uq`) and, being one transaction,
  changes nothing.
- **It is repeatable.** Times are fixed (18 November to 3 December 2026) and the "random" response times
  come from hashes of each request's position, so every load produces the same rows and the same numbers.
  Every name starts with `demo-` or `Demo:`.
- **It holds no secret.** All demo users share the bcrypt hash of a random password that was thrown away;
  each demo worker's secret hash is the SHA-256 of a random value nobody keeps.
- **Plain SQL.** No psql commands or `DO` blocks, so the tests run the same file (below).

**Removing it.** The application's role may not delete history (runs, versions, metrics, audit entries), so
there is no "unload" script. For a database without demo data, start from a new database volume.

## What it contains

| Table | Rows | |
|---|--:|---|
| `users` | 6 | `demo-admin`, `demo-developer`, `Demo-Viewer`, `demo-former-developer` (deleted), `demo-reused` twice (one deleted) |
| `scenarios` | 4 | Demo: Product catalogue, Demo: Checkout, Demo: Smoke test, Demo: Search |
| `scenario_versions` | 7 | Catalogue v1–v3, Checkout v1, Smoke test v1–v2, Search v1 |
| `workers` | 4 | `demo-worker-1` … `demo-worker-4` |
| `targets` | 8 | Hosts whose ownership was proven, or not yet (see the edge cases below) |
| `api_tokens` | 5 | Three of `demo-developer`, one of `demo-admin`, one of the deleted `demo-former-developer` (see the edge cases below) |
| `baselines` | 3 | Product catalogue: the run of 1 Dec 09:00 (v2), replaced by the run of 1 Dec 10:15 (v3), which is active. Search: its first run (26 Nov 03:00), active |
| `rules` | 7 | Product catalogue: the two default rules of its first baseline (p95 widened to 15 % later, then set to fail only on 2 runs in a row), rps ≥ baseline − 5 %; Checkout and Smoke test: one prepared rule each (the smoke test's asks for 5 runs in a row); Search: the two default rules |
| `runs` | 30 | Ten in the table below and the 20 runs of Search under it; the four of 3 December refer to their verified target |
| `run_segments` | 37 | One per worker of each run |
| `run_segment_attempts` | 1 | The attempt that a lost worker left behind |
| `metric_points` | 722 | Raw layer: one per segment attempt and second |
| `run_metrics` | 585 | Aggregated layer: one per run and second |
| `run_summary` | 28 | Mart layer: one per run with metrics |
| `audit_log` | 64 | Sign-ins that failed, users created, limits changed, runs started, refused, cancelled and reassigned, a purge, tokens created and revoked, a call with a token, three baselines set, rules created and changed |
| `verdicts` | 29 | One per run that ended since verdicts exist (all but the run of 25 Nov): 22 compared (7 FAIL, 14 PASS, 1 WARN), four NO_BASELINE, three ERROR |
| `verdict_rule_results` | 46 | Two for each of the 19 compared runs of Search; the run of 1 Dec 10:15 under the two default rules (p95 broken); the run of 3 Dec 16:00 under the three rules of that afternoon (all kept); the run of 3 Dec 17:30 under today's rules (p95 broken on 1 of 2 runs: WARN) |

### The runs

| Started | Scenario | Load | Workers | Outcome | What it shows |
|---|---|---|--:|---|---|
| 25 Nov 16:00 | Catalogue v1 | 10 VUs, 60 s | 1 | COMPLETED | A run from before the limits (V3, V4, V6) and metrics (V5) existed: `rps_limit`, `k6_cpus`, `k6_mem_mb`, `warmup_sec` are NULL; no metrics, no audit entry |
| 1 Dec 09:00 | Catalogue v2 | 20 VUs, 30 s, warm-up 5 s | 2 | COMPLETED | A normal run from the UI: 1 000 requests in the steady window, p95 ≈ 76 ms |
| 1 Dec 10:15 | Catalogue v3 | 50 requests/s (arrival rate, 10–40 VUs), 20 s | 2 | COMPLETED | The other load profile; started through the API (CI) |
| 1 Dec 11:00 | Checkout v1 | 10 VUs, 60 s | 2 | FAILED | Failed before it started: no `started_at`, no metrics; one worker never started k6. Started by a user who was deleted later |
| 2 Dec 09:30 | Smoke test v1 | 5 VUs, 60 s, warm-up 10 s | 1 | FAILED | The script aborted the test after 6 s (exit code 108; `k6_errors` has the line and why), still in warm-up: the summary uses all seconds (`warmup_left_out = false`) and is `partial`; the last second has no requests (empty digest, NULL percentiles); smaller k6 containers (0.50 CPU, 256 MB) |
| 2 Dec 14:00 | Catalogue v2 | 40 VUs, 60 s | 2 | CANCELLED | Cancelled by another user after 12 s; one worker did not confirm the stop; request limit 2 000/s that afternoon; `partial` summary |
| 3 Dec 10:00 | Smoke test v2 | 8 VUs, 40 s | 2 | COMPLETED | `demo-worker-3` was lost; its segment moved to `demo-worker-4` (attempt 2, the first attempt is in `run_segment_attempts`). The 5 seconds with one worker are left out of the summary (`gap_seconds = 5`) |
| 3 Dec 15:00 | Checkout v1 | 4 VUs, 60 s, warm-up 10 s | 1 | COMPLETED | Its only worker was lost 8 s before the end: too late to move, the segment ended LOST. Error rate 4.4 %; the failed requests made the script throw (`k6_errors`), which does not fail a run |
| 3 Dec 16:00 | Catalogue v3 | 50 requests/s (arrival rate, 10–40 VUs), 20 s, warm-up 5 s | 2 | COMPLETED | A pipeline's run (API) against the baseline of 1 Dec 10:15, with the same version and profile and a median 1 ms slower: PASS |
| 3 Dec 17:30 | Catalogue v3 | as 3 Dec 16:00 | 2 | COMPLETED | The pipeline's next run, with a median of 57 ms instead of 45: p95 about 19 % above the baseline's: WARN |

**The run history (US-18).** "Demo: Search" has 20 runs, one every 6 hours from 26 Nov 03:00 to 30 Nov 21:00,
started by a pipeline (API): 20 iterations/s for 20 s with a warm-up of 5 s on one worker, all COMPLETED. The
first one has the verdict NO_BASELINE and became the baseline at 08:00. Of the 19 others, 13 PASS and 6 FAIL: five
were too slow (p95 more than 10 % above the baseline: 27 Nov 09:00 and 15:00, 29 Nov 09:00, 30 Nov 09:00 and 15:00) and one, 28 Nov
15:00, had about 4 % errors. Times are UTC. To see the acceptance criterion on demo data, open the scenario and
filter its history by the verdict *Fail*: 6 runs, newest first.

**Verdicts (US-13).** As the application decides them a moment after each end:

| Run | Verdict | Why |
|---|---|---|
| 25 Nov 16:00 | none (NULL) | Ended before verdicts existed; nothing is computed after the fact |
| 1 Dec 09:00 | NO_BASELINE | The catalogue had no baseline yet (this run became its first one later) |
| 1 Dec 10:15 | FAIL | Compared with 1 Dec 09:00 under the two default rules: p95 about 12 % above the baseline, more than the 10 % of that day. The admin widened the rule to 15 % the next morning; the result keeps the 10 % |
| 1 Dec 11:00, 2 Dec 09:30 | ERROR | FAILED: not compared |
| 2 Dec 14:00 | ERROR | CANCELLED: not compared |
| 3 Dec 10:00, 3 Dec 15:00 | NO_BASELINE | Smoke test and Checkout have no baseline |
| Search, 26 Nov 03:00 | NO_BASELINE | The first run of its scenario; it became the baseline later that morning |
| Search, the 19 later runs | 13 PASS, 6 FAIL | Compared with 26 Nov 03:00 under the two default rules (p95 ≤ +10 %, error rate ≤ +1 pp) |
| 3 Dec 16:00 | PASS | Compared with 1 Dec 10:15 (the active baseline) under p95 ≤ +15 %, error rate ≤ +1 pp and rps ≥ −5 % |
| 3 Dec 17:30 | WARN | A developer set the p95 rule to fail only on 2 runs in a row at 17:00 (US-14). The run broke it; the run before against the same baseline (16:00) kept it, so this is 1 of 2 runs in a row: WARN, not FAIL |

### Other edge cases

| Case | Where |
|---|---|
| A user of every role; logins unique ignoring case (`Demo-Viewer` in mixed case) | `users` |
| E-mail is optional | `Demo-Viewer` has none |
| A deleted user keeps the scenario and runs they made (soft delete) | `demo-former-developer` |
| A deleted user's login is used again | Two `demo-reused` rows, one deleted |
| A scenario without description | Demo: Checkout |
| A new version with the same script as an older one (same `sha256`, new number) | Catalogue v3 = v1 |
| Workers in final states, one with fractional CPUs, two software versions | `demo-worker-3` LOST with 1.5 CPUs; `demo-worker-4` on 0.1.1 |
| Targets verified by file and by DNS; never checked; checked and failed; an IPv4 address; added by a user who was deleted later | `demo-api`, `demo-dns`, `demo-pending`, `demo-failed`.example.test, `10.20.30.40` |
| A verified target whose later re-check failed stays verified (D13), with the error kept | `demo-dns.example.test` |
| A deleted host added again: one live row per host, a new token | Two `demo-readded.example.test` rows |
| Runs keep their target after it is deleted; runs from before V11 have none | `demo-target`, verified 3 Dec 09:02, deleted 18:30; the runs of 3 Dec refer to it, older runs do not |
| API tokens: active (90 days, recently used), never expiring and never used, revoked, expired (a 7-day lifetime, which only the table allows), and one of a deleted user. None can sign in: each hash is of text that is not a token | `api_tokens`, prefixes `ltp_Demo…` |
| Baselines: one active and one replaced, of different versions of the same scenario; scenarios without one (Checkout, Smoke test). The run of 25 Nov could not be one: it has no summary | `baselines` |
| Rules: the defaults that came with a first baseline, one changed later (by another user), a `GTE` rule, rules prepared on scenarios without a baseline, the smallest tolerance (0) and the largest absolute one (1 000 000 ms), one of a deleted user | `rules` |
| Verdicts of every kind; a run without one (from before V15); a verdict against a baseline that was replaced later; a rule result that keeps a rule as it was, not as it is today | `verdicts`, `verdict_rule_results` |
| A scenario with 20 runs (one page of the run list) and FAIL among PASS, twice two in a row | Demo: Search |
| Audit entries by users, by the system, by anonymous callers and through an API token; an IPv6 address; refused runs, which leave no row in `runs` | `audit_log` |

## How the metrics are made

The script writes all three metrics layers in one statement, from a small plan per segment attempt (which
seconds, how many requests per second, median response time, error rate):

1. It generates every request: log-normal response times in whole milliseconds, with 2 % of requests five
   times slower (like the Demo Target), and failures at the planned rate.
2. **`metric_points`**: per segment attempt and second, the counts and a t-digest of the requests.
3. **`run_metrics`**: per run and second, all workers together, with exact percentiles (`percentile_cont`)
   and mean.
4. **`run_summary`**: per run, over the steady window by the application's own rules: from all workers
   started plus warm-up to the first start plus the duration; all seconds if none is steady; seconds with
   fewer workers than the run had are gaps, left out.

A t-digest is written in t-digest 3.3's own binary format (`MergingDigest.asSmallBytes`). Each distinct
response time is one centroid, and the fastest and the slowest request are centroids of their own, as the
library requires. The digests are therefore exact, and the application can merge them like any digest a
worker sends.

## How it is verified

`DemoDataTests` (control-service, runs in `mvn verify`) loads the script on the test database, which has the
same roles as production, each test in a transaction that is rolled back:

| Test | Checks |
|---|---|
| `loadsWithTheApplicationsPrivilegesAndFillsEveryTable` | The rows per table above; every table except `settings` gets rows; the script works as `ltp_app_write` |
| `loadsOnlyOnce` | A second load fails on `users_login_uq` and changes nothing |
| `coversTheEdgeCases` | Each edge case listed on this page is present |
| `everyDigestHoldsItsRequests` | Every digest decodes with the application's codec; its weight equals the row's request count; its first and last centroids hold one request; the summary's `max` is the digest's |
| `theMetricsAreWhatTheApplicationComputesFromTheRawRows` | Deletes the seeded `run_metrics` and `run_summary`, lets the application's aggregator (`ClusterService`) rebuild them from `metric_points`, and compares. Counts, windows, gap seconds, request rate, error rate, mean, max, `partial` and `points` are equal. Percentiles: the application estimates them from t-digests, the script computes them exactly, so the application's value must lie within two requests of the exact one (by rank) |
| `theVerdictsAreWhatTheApplicationDecides` | For every demo verdict, the application's `RegressionDetector` decides again from the stored summaries of the run and of the baseline the verdict names, and the copies of the rules: the same verdict, reason, limits and statuses, and, with the results of the runs compared before against the same baseline, the same counts of broken runs in a row (US-14) |
