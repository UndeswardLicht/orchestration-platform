-- LTP demo and test data (database/test-data.md).
--
-- Fills every table with a small, consistent history that shows the application working and covers the
-- edge cases of the schema: users of every role (one deleted, one login reused), scenarios with several
-- versions (one going back to an earlier script), workers in every final state, and runs that completed,
-- failed before and during the test, were cancelled, lost a worker and got it replaced, or come from before
-- the limits existed. The metrics of each run are filled in all three layers.
--
-- Load it into a database the Control Service has already migrated, in ONE transaction (from PowerShell: see database/test-data.md):
--   docker compose -f deploy/docker-compose.yml exec -T postgres \
--     sh -c 'psql -v ON_ERROR_STOP=1 --single-transaction -U "$POSTGRES_USER" -d "$POSTGRES_DB"' < database/seed/demo-data.sql
--
-- * It writes with the application's privileges (SET LOCAL ROLE ltp_app_write), so the rows pass through the
--   same grants, constraints and triggers as the application's own.
-- * It loads once: a second load stops at the first row (unique login) and, as one transaction, changes
--   nothing.
-- * Every name starts with "demo-" or "Demo:". Times are fixed (18 November to 3 December 2026), so every load is the same.
-- * Nobody can sign in as a demo user: they share the bcrypt hash of a random password that was thrown away.
--   Sign in as the admin from deploy/.env to see the data. Demo workers and API tokens likewise have no usable secret.
-- * Plain SQL only (no psql commands, no DO blocks), so the tests can run it too (DemoDataTests).

SET LOCAL ROLE ltp_app_write;

-- Users ----------------------------------------------------------------------------------------------------

INSERT INTO users (login, email, password_hash, role, created_at, deleted_at)
SELECT v.login, v.email, '{bcrypt}$2a$10$vBc8xoOD10n6LTsNXVGsT.gP9usZCDkUC.89h01/Fg/QMFgcYxSVO', v.role,
       v.created_at::timestamptz, v.deleted_at::timestamptz
FROM (VALUES
    ('demo-admin',            'demo-admin@example.com',     'ADMIN',     '2026-11-18 08:00:00+00', NULL),
    ('demo-developer',        'demo.developer@example.com', 'DEVELOPER', '2026-11-18 08:05:00+00', NULL),
    -- Mixed case and no e-mail: logins are unique ignoring case; e-mail is optional
    ('Demo-Viewer',           NULL,                         'VIEWER',    '2026-11-18 08:10:00+00', NULL),
    -- Deleted after writing a scenario and starting runs, which keep their reference (soft delete)
    ('demo-former-developer', 'former.developer@example.com', 'DEVELOPER', '2026-11-19 09:00:00+00', '2026-12-03 18:00:00+00'),
    -- The same login twice: a deleted account's login may be used again
    ('demo-reused',           'reused.old@example.com',     'DEVELOPER', '2026-11-19 09:30:00+00', '2026-11-28 12:00:00+00'),
    ('demo-reused',           'reused@example.com',         'VIEWER',    '2026-11-29 10:00:00+00', NULL)
) AS v(login, email, role, created_at, deleted_at);

-- Scenarios and their immutable versions -------------------------------------------------------------------

INSERT INTO scenarios (name, description, created_by, created_at)
SELECT v.name, v.description, u.id, v.created_at::timestamptz
FROM (VALUES
    ('Demo: Product catalogue', 'Browse the catalogue: the product list, then one product page', 'demo-developer', '2026-11-20 10:00:00+00'),
    -- No description; written by the user who was deleted later
    ('Demo: Checkout',          NULL,                                                           'demo-former-developer', '2026-11-21 11:00:00+00'),
    ('Demo: Smoke test',        'One request per iteration, for a quick check',                 'demo-developer', '2026-11-26 09:00:00+00'),
    -- A pipeline's scenario with a longer run history (US-18)
    ('Demo: Search',            'Search the products by name, started by a pipeline every 6 hours', 'demo-developer', '2026-11-25 17:00:00+00')
) AS v(name, description, author, created_at)
JOIN users u ON u.login = v.author;

-- sha256 is computed here exactly as the application does (hex SHA-256 of the UTF-8 script)
INSERT INTO scenario_versions (scenario_id, version, script, sha256, created_by, created_at)
SELECT s.id, v.version, v.script, encode(sha256(convert_to(v.script, 'UTF8')), 'hex'), u.id, v.created_at::timestamptz
FROM (VALUES
    ('Demo: Product catalogue', 1, 'import http from "k6/http";

export default function () {
  http.get(__ENV.BASE_URL + "/products");
  http.get(__ENV.BASE_URL + "/products/" + (1 + Math.floor(Math.random() * 20)));
}
', 'demo-developer', '2026-11-20 10:00:00+00'),
    ('Demo: Product catalogue', 2, 'import http from "k6/http";
import { sleep } from "k6";

export default function () {
  http.get(__ENV.BASE_URL + "/products");
  http.get(__ENV.BASE_URL + "/products/" + (1 + Math.floor(Math.random() * 20)));
  sleep(0.5);
}
', 'demo-developer', '2026-11-22 15:30:00+00'),
    -- Back to the script of version 1: a new version with the same sha256 (allowed, not unique)
    ('Demo: Product catalogue', 3, 'import http from "k6/http";

export default function () {
  http.get(__ENV.BASE_URL + "/products");
  http.get(__ENV.BASE_URL + "/products/" + (1 + Math.floor(Math.random() * 20)));
}
', 'demo-admin', '2026-11-24 09:15:00+00'),
    ('Demo: Checkout', 1, 'import http from "k6/http";

export default function () {
  const body = JSON.stringify({ items: [{ productId: 3, quantity: 2 }] });
  http.post(__ENV.BASE_URL + "/checkout", body, { headers: { "Content-Type": "application/json" } }).json();
}
', 'demo-former-developer', '2026-11-21 11:00:00+00'),
    -- Version 1 aborts when the home page is down: so does the run of 2 December
    ('Demo: Smoke test', 1, 'import http from "k6/http";
import exec from "k6/execution";

export default function () {
  const home = http.get(__ENV.BASE_URL + "/");
  if (home.status !== 200) exec.test.abort("the home page answered " + home.status);
}
', 'demo-developer', '2026-11-26 09:00:00+00'),
    ('Demo: Smoke test', 2, 'import http from "k6/http";

export default function () {
  http.get(__ENV.BASE_URL + "/");
}
', 'demo-developer', '2026-12-03 09:00:00+00'),
    ('Demo: Search', 1, 'import http from "k6/http";

export default function () {
  http.get(__ENV.BASE_URL + "/products?name=lamp");
}
', 'demo-developer', '2026-11-25 17:00:00+00')
) AS v(scenario, version, script, author, created_at)
JOIN scenarios s ON s.name = v.scenario
JOIN users u ON u.login = v.author;

-- Workers: only final states, so the heartbeat monitor and new runs leave them alone ----------------------

INSERT INTO workers (name, status, cpus, mem_mb, version, secret_hash, last_heartbeat_at, registered_at)
SELECT v.name, v.status, v.cpus, v.mem_mb, v.version,
       -- SHA-256 of a random value nobody keeps: these workers cannot authenticate
       encode(sha256(convert_to(gen_random_uuid()::text, 'UTF8')), 'hex'),
       v.last_heartbeat_at::timestamptz, v.registered_at::timestamptz
FROM (VALUES
    ('demo-worker-1', 'OFFLINE', 2.0, 4096, '0.1.0', '2026-12-03 16:00:00+00', '2026-11-20 08:00:00+00'),
    ('demo-worker-2', 'OFFLINE', 2.0, 4096, '0.1.0', '2026-12-03 16:00:00+00', '2026-11-20 08:00:00+00'),
    -- Lost twice on 3 December and never came back; fractional CPUs
    ('demo-worker-3', 'LOST',    1.5, 2048, '0.1.0', '2026-12-03 15:00:40+00', '2026-11-27 12:00:00+00'),
    -- Newer software version; took over the segment of demo-worker-3
    ('demo-worker-4', 'OFFLINE', 4.0, 8192, '0.1.1', '2026-12-03 16:00:00+00', '2026-12-02 08:00:00+00')
) AS v(name, status, cpus, mem_mb, version, last_heartbeat_at, registered_at);

-- Targets: hosts whose ownership was proven (US-21) ---------------------------------------------------------
-- Tokens are fixed here (43 characters, like the application's base64url tokens). Covered: verified by file
-- and by DNS; verified, then a later re-check failed (still verified, D13); never checked; checked and failed;
-- added by a user who was deleted later; an IPv4 address; deleted and added again with a new token; and the
-- Demo Target, verified for a day and then deleted, whose runs keep their reference (below, after the runs).

INSERT INTO targets (host, token, created_by, created_at, verified_at, verified_by_method, last_check_at, last_error,
                     deleted_at, deleted_by)
SELECT v.host, rpad(v.token, 43, 'x'), creator.id, v.created_at::timestamptz, v.verified_at::timestamptz,
       v.method, v.last_check_at::timestamptz, v.last_error, v.deleted_at::timestamptz, deleter.id
FROM (VALUES
    ('demo-api.example.test',      'demo-api',       'demo-developer',        '2026-12-02 08:00:00+00', '2026-12-02 08:04:00+00', 'HTTP',
     '2026-12-02 08:04:00+00', NULL, NULL, NULL),
    ('demo-dns.example.test',      'demo-dns',       'demo-admin',            '2026-12-02 08:30:00+00', '2026-12-02 09:10:00+00', 'DNS',
     '2026-12-03 09:00:00+00', 'DNS: no TXT record at _ltp-challenge.demo-dns.example.test', NULL, NULL),
    ('demo-pending.example.test',  'demo-pending',   'demo-developer',        '2026-12-03 11:00:00+00', NULL, NULL, NULL, NULL, NULL, NULL),
    ('demo-failed.example.test',   'demo-failed',    'demo-former-developer', '2026-12-02 12:00:00+00', NULL, NULL,
     '2026-12-02 12:05:00+00', 'HTTPS: connection refused; HTTP: status 404', NULL, NULL),
    ('10.20.30.40',                'demo-ip',        'demo-admin',            '2026-12-02 13:00:00+00', '2026-12-02 13:01:00+00', 'HTTP',
     '2026-12-02 13:01:00+00', NULL, NULL, NULL),
    ('demo-readded.example.test',  'demo-readded-1', 'demo-developer',        '2026-12-02 14:00:00+00', '2026-12-02 14:02:00+00', 'HTTP',
     '2026-12-02 14:02:00+00', NULL, '2026-12-02 16:00:00+00', 'demo-developer'),
    ('demo-readded.example.test',  'demo-readded-2', 'demo-developer',        '2026-12-03 08:00:00+00', NULL, NULL, NULL, NULL, NULL, NULL),
    ('demo-target',                'demo-target',    'demo-admin',            '2026-12-03 09:00:00+00', '2026-12-03 09:02:00+00', 'HTTP',
     '2026-12-03 09:02:00+00', NULL, '2026-12-03 18:30:00+00', 'demo-admin')
) AS v(host, token, created_by, created_at, verified_at, method, last_check_at, last_error, deleted_at, deleted_by)
JOIN users creator ON creator.login = v.created_by
LEFT JOIN users deleter ON deleter.login = v.deleted_by;

-- API tokens for CI (US-24) --------------------------------------------------------------------------------
-- Covered: active with 90 days and recently used; never expiring and never used; revoked; expired (a 7-day
-- lifetime: the table allows any, the application offers 30, 90 and 365 days); and one of a deleted user,
-- which no longer signs in. None of them can sign in: each hash is the SHA-256 of "demo-token-" and the
-- prefix, text that is not a token. Their creation and the revocation are in the audit log below, and so is
-- a call made with a token (actor kind TOKEN).

INSERT INTO api_tokens (user_id, name, token_hash, prefix, created_at, expires_at, last_used_at, revoked_at)
SELECT owner.id, v.name, encode(sha256(convert_to('demo-token-' || v.prefix, 'UTF8')), 'hex'), v.prefix,
       v.created_at::timestamptz, v.expires_at::timestamptz, v.last_used_at::timestamptz, v.revoked_at::timestamptz
FROM (VALUES
    ('demo-developer',        'Demo CI: checkout pipeline',   'ltp_DemoCi01', '2026-12-01 08:00:00+00', '2027-03-01 08:00:00+00',
     '2026-12-03 15:00:00+00', NULL),
    ('demo-developer',        'Demo nightly smoke',           'ltp_DemoNs02', '2026-12-02 07:00:00+00', NULL, NULL, NULL),
    ('demo-developer',        'Demo old laptop script',       'ltp_DemoOl03', '2026-11-19 10:00:00+00', '2026-12-19 10:00:00+00',
     '2026-11-25 18:20:00+00', '2026-11-28 12:00:00+00'),
    ('demo-admin',            'Demo one-week trial',          'ltp_DemoWk04', '2026-11-20 09:00:00+00', '2026-11-27 09:00:00+00',
     '2026-11-26 09:00:00+00', NULL),
    ('demo-former-developer', 'Demo token of a deleted user', 'ltp_DemoFd05', '2026-11-22 11:00:00+00', '2027-11-22 11:00:00+00',
     '2026-12-02 11:00:00+00', NULL)
) AS v(owner, name, prefix, created_at, expires_at, last_used_at, revoked_at)
JOIN users owner ON owner.login = v.owner AND owner.created_at <= v.created_at::timestamptz;

INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT t.created_at, 'token.created', 'USER', owner.login, '192.0.2.20',
       json_build_object('tokenId', t.id, 'prefix', t.prefix, 'name', t.name,
                         'expiresAt', coalesce(to_char(t.expires_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'), 'never'))
FROM api_tokens t
JOIN users owner ON owner.id = t.user_id
WHERE t.prefix LIKE 'ltp_Demo%'
UNION ALL
SELECT t.revoked_at, 'token.revoked', 'USER', owner.login, '192.0.2.20',
       json_build_object('tokenId', t.id, 'prefix', t.prefix, 'name', t.name)
FROM api_tokens t
JOIN users owner ON owner.id = t.user_id
WHERE t.prefix LIKE 'ltp_Demo%' AND t.revoked_at IS NOT NULL
UNION ALL
-- A pipeline asked for more than the limit with its token: the owner is the actor, the token's prefix comes last
SELECT '2026-12-03 15:00:00+00'::timestamptz, 'run.refused', 'TOKEN', 'demo-developer', '203.0.113.5',
       json_build_object('reason', 'max_rps', 'limit', 1000, 'requested', 1500, 'token', 'ltp_DemoCi01');

-- Runs: each one is identified below by its created_at -----------------------------------------------------

INSERT INTO runs (scenario_version_id, target_url, target_host, profile_type, vus, rate, pre_allocated_vus, max_vus,
                  duration_sec, worker_count, rps_limit, k6_cpus, k6_mem_mb, warmup_sec, status, failure_reason,
                  started_by, source, created_at, started_at, finished_at, cancelled_by, cancel_requested_at, reassigned,
                  verdict)
SELECT sv.id, 'http://demo-target:8090', 'demo-target', v.profile_type, v.vus::integer, v.rate::integer,
       v.pre_allocated_vus::integer, v.max_vus::integer, v.duration_sec, v.worker_count, v.rps_limit::integer,
       v.k6_cpus::numeric, v.k6_mem_mb::integer, v.warmup_sec::integer, v.status, v.failure_reason, starter.id, v.source,
       v.created_at::timestamptz, v.started_at::timestamptz, v.finished_at::timestamptz, canceller.id,
       v.cancel_requested_at::timestamptz, v.reassigned,
       -- R8 ended before automatic verdicts existed (US-13): no verdict. The others start PENDING; their
       -- verdicts are stored below, after the baselines and rules they were computed from
       CASE WHEN v.rps_limit IS NULL THEN NULL ELSE 'PENDING' END
FROM (VALUES
    -- R1 Completed: constant VUs on two workers
    ('2026-12-01 09:00:00+00', 'Demo: Product catalogue', 2, 'constant-vus', '20', NULL, NULL, NULL, 30, 2, '1000', '1.00', '512', '5',
     'COMPLETED', NULL, 'demo-developer', 'UI', '2026-12-01 09:00:04+00', '2026-12-01 09:00:36+00', NULL, NULL, false),
    -- R2 Completed: arrival-rate profile, started through the API (CI)
    ('2026-12-01 10:15:00+00', 'Demo: Product catalogue', 3, 'constant-arrival-rate', NULL, '50', '10', '40', 20, 2, '1000', '1.00', '512', '5',
     'COMPLETED', NULL, 'demo-admin', 'API', '2026-12-01 10:15:03+00', '2026-12-01 10:15:25+00', NULL, NULL, false),
    -- R3 Failed before it started: no started_at, no metrics
    ('2026-12-01 11:00:00+00', 'Demo: Checkout', 1, 'constant-vus', '10', NULL, NULL, NULL, 60, 2, '1000', '1.00', '512', '10',
     'FAILED', 'Not every worker started k6 within 30 s: ''demo-worker-2'' (segment 2 of 2)',
     'demo-former-developer', 'UI', NULL, '2026-12-01 11:00:31+00', NULL, NULL, false),
    -- R4 Failed during its warm-up (the script aborted); smaller k6 containers that morning; its last second has no request
    ('2026-12-02 09:30:00+00', 'Demo: Smoke test', 1, 'constant-vus', '5', NULL, NULL, NULL, 60, 1, '1000', '0.50', '256', '10',
     'FAILED', 'k6 on worker ''demo-worker-1'' (segment 1 of 1) ended with exit code 108: the script aborted the test',
     'demo-developer', 'UI', '2026-12-02 09:30:03+00', '2026-12-02 09:30:10+00', NULL, NULL, false),
    -- R5 Cancelled; one worker did not confirm the stop in time; higher request limit that afternoon
    ('2026-12-02 14:00:00+00', 'Demo: Product catalogue', 2, 'constant-vus', '40', NULL, NULL, NULL, 60, 2, '2000', '1.00', '512', '5',
     'CANCELLED', 'Worker ''demo-worker-2'' did not confirm within 10 s that its k6 container stopped',
     'demo-developer', 'UI', '2026-12-02 14:00:04+00', '2026-12-02 14:00:27+00', 'demo-admin', '2026-12-02 14:00:16+00', false),
    -- R6 Completed after losing a worker: its segment moved to another worker (5 seconds with one worker)
    ('2026-12-03 10:00:00+00', 'Demo: Smoke test', 2, 'constant-vus', '8', NULL, NULL, NULL, 40, 2, '1000', '1.00', '512', '5',
     'COMPLETED', NULL, 'demo-developer', 'API', '2026-12-03 10:00:04+00', '2026-12-03 10:00:46+00', NULL, NULL, true),
    -- R7 Completed although its only worker was lost 8 s before the end: too late to move, the segment ended LOST
    ('2026-12-03 15:00:00+00', 'Demo: Checkout', 1, 'constant-vus', '4', NULL, NULL, NULL, 60, 1, '1000', '1.00', '512', '10',
     'COMPLETED', NULL, 'demo-former-developer', 'UI', '2026-12-03 15:00:03+00', '2026-12-03 15:00:55+00', NULL, NULL, true),
    -- R8 From before the limits (V3, V4, V6) and the metrics (V5) existed: those columns are NULL, no metrics
    ('2026-11-25 16:00:00+00', 'Demo: Product catalogue', 1, 'constant-vus', '10', NULL, NULL, NULL, 60, 1, NULL, NULL, NULL, NULL,
     'COMPLETED', NULL, 'demo-developer', 'UI', '2026-11-25 16:00:03+00', '2026-11-25 16:01:05+00', NULL, NULL, false),
    -- R9 Completed: the pipeline's run of the product catalogue against its baseline R2 (same version and profile)
    ('2026-12-03 16:00:00+00', 'Demo: Product catalogue', 3, 'constant-arrival-rate', NULL, '50', '10', '40', 20, 2, '1000', '1.00', '512', '5',
     'COMPLETED', NULL, 'demo-developer', 'API', '2026-12-03 16:00:03+00', '2026-12-03 16:00:25+00', NULL, NULL, false),
    -- R10 Completed: the pipeline's next run, its p95 about 19 % above its baseline R2's (verdict WARN, below)
    ('2026-12-03 17:30:00+00', 'Demo: Product catalogue', 3, 'constant-arrival-rate', NULL, '50', '10', '40', 20, 2, '1000', '1.00', '512', '5',
     'COMPLETED', NULL, 'demo-developer', 'API', '2026-12-03 17:30:03+00', '2026-12-03 17:30:25+00', NULL, NULL, false)
) AS v(created_at, scenario, version, profile_type, vus, rate, pre_allocated_vus, max_vus, duration_sec, worker_count, rps_limit,
       k6_cpus, k6_mem_mb, warmup_sec, status, failure_reason, started_by, source, started_at, finished_at,
       cancelled_by, cancel_requested_at, reassigned)
JOIN scenarios s ON s.name = v.scenario
JOIN scenario_versions sv ON sv.scenario_id = s.id AND sv.version = v.version
JOIN users starter ON starter.login = v.started_by
LEFT JOIN users canceller ON canceller.login = v.cancelled_by;

-- H0 to H19: the run history of "Demo: Search" (US-18), 20 runs of a pipeline, one every 6 hours from 26 November
-- 03:00 to 30 November 21:00. All completed; what makes some of them FAIL is in the metrics plan below. Run n is
-- requested at 26 November 03:00 + n * 6 hours; the statements below use the same formula to find it.
INSERT INTO runs (scenario_version_id, target_url, target_host, profile_type, rate, pre_allocated_vus, max_vus, duration_sec,
                  worker_count, rps_limit, k6_cpus, k6_mem_mb, warmup_sec, status, started_by, source, created_at, started_at,
                  finished_at, verdict)
SELECT sv.id, 'http://demo-target:8090', 'demo-target', 'constant-arrival-rate', 20, 5, 20, 20, 1, 1000, 1.00, 512, 5, 'COMPLETED',
       starter.id, 'API', t.at, t.at + interval '3 seconds', t.at + interval '25 seconds', 'PENDING'
FROM generate_series(0, 19) AS n
CROSS JOIN LATERAL (SELECT (to_char(timestamp '2026-11-26 03:00' + n * interval '6 hours', 'YYYY-MM-DD HH24:MI:SS') || '+00')::timestamptz AS at) t
JOIN scenarios s ON s.name = 'Demo: Search'
JOIN scenario_versions sv ON sv.scenario_id = s.id
JOIN users starter ON starter.login = 'demo-developer'
ORDER BY n;

-- What k6 logged as errors (T-15): why the script aborted R4; and R7, COMPLETED although some of its iterations threw,
-- because a checkout without an answer has no JSON
UPDATE runs r SET k6_errors = v.k6_errors
FROM (VALUES
    ('2026-12-02 09:30:00+00', 'Demo: Smoke test',
     'test aborted: the home page answered 503 at default (script.js:6:43(22))'),
    ('2026-12-03 15:00:00+00', 'Demo: Checkout',
     E'GoError: the body is null so we can''t transform it to JSON - this likely was because of a request error getting the response\n  at reflect.methodValueCall (native)\n  at default (script.js:5:106(28))')
) AS v(created_at, scenario, k6_errors)
JOIN scenarios s ON s.name = v.scenario
JOIN scenario_versions sv ON sv.scenario_id = s.id
WHERE r.scenario_version_id = sv.id AND r.created_at = v.created_at::timestamptz;

-- The runs of 3 December went to the Demo Target while it was verified; they keep the reference after its deletion
UPDATE runs r SET target_id = t.id
FROM targets t
WHERE t.host = 'demo-target' AND t.token = rpad('demo-target', 43, 'x')
  AND r.target_host = 'demo-target' AND r.created_at BETWEEN t.verified_at AND t.deleted_at
  AND r.started_by IN (SELECT id FROM users WHERE login LIKE 'demo-%');

-- Segments: one per worker of a run -------------------------------------------------------------------------

INSERT INTO run_segments (run_id, idx, segment, sequence, worker_id, attempt, status, assigned_at, started_at, finished_at, exit_code)
SELECT r.id, v.idx, v.segment, v.sequence, w.id, v.attempt, v.status, v.assigned_at::timestamptz, v.started_at::timestamptz,
       v.finished_at::timestamptz, v.exit_code::integer
FROM (VALUES
    ('2026-12-01 09:00:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'FINISHED', '2026-12-01 09:00:00+00', '2026-12-01 09:00:04+00', '2026-12-01 09:00:35+00', '0'),
    ('2026-12-01 09:00:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-2', 1, 'FINISHED', '2026-12-01 09:00:00+00', '2026-12-01 09:00:04+00', '2026-12-01 09:00:36+00', '0'),
    ('2026-12-01 10:15:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'FINISHED', '2026-12-01 10:15:00+00', '2026-12-01 10:15:03+00', '2026-12-01 10:15:24+00', '0'),
    ('2026-12-01 10:15:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-2', 1, 'FINISHED', '2026-12-01 10:15:00+00', '2026-12-01 10:15:03+00', '2026-12-01 10:15:25+00', '0'),
    -- R3: one worker started k6, the other never did (no start time, no exit code)
    ('2026-12-01 11:00:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'FAILED',   '2026-12-01 11:00:00+00', '2026-12-01 11:00:02+00', '2026-12-01 11:00:31+00', NULL),
    ('2026-12-01 11:00:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-2', 1, 'FAILED',   '2026-12-01 11:00:00+00', NULL,                     '2026-12-01 11:00:31+00', NULL),
    ('2026-12-02 09:30:00+00', 0, '0:1',   '0,1',     'demo-worker-1', 1, 'FAILED',   '2026-12-02 09:30:00+00', '2026-12-02 09:30:03+00', '2026-12-02 09:30:09+00', '108'),
    ('2026-12-02 14:00:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'CANCELLED', '2026-12-02 14:00:00+00', '2026-12-02 14:00:04+00', '2026-12-02 14:00:17+00', NULL),
    ('2026-12-02 14:00:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-2', 1, 'CANCELLED', '2026-12-02 14:00:00+00', '2026-12-02 14:00:04+00', '2026-12-02 14:00:27+00', NULL),
    ('2026-12-03 10:00:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'FINISHED', '2026-12-03 10:00:00+00', '2026-12-03 10:00:04+00', '2026-12-03 10:00:45+00', '0'),
    -- R6: the second attempt of segment 2, on demo-worker-4 (attempt 1 is in run_segment_attempts)
    ('2026-12-03 10:00:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-4', 2, 'FINISHED', '2026-12-03 10:00:23+00', '2026-12-03 10:00:24+00', '2026-12-03 10:00:45+00', '0'),
    ('2026-12-03 15:00:00+00', 0, '0:1',   '0,1',     'demo-worker-3', 1, 'LOST',     '2026-12-03 15:00:00+00', '2026-12-03 15:00:03+00', '2026-12-03 15:00:55+00', NULL),
    ('2026-11-25 16:00:00+00', 0, '0:1',   '0,1',     'demo-worker-1', 1, 'FINISHED', '2026-11-25 16:00:00+00', '2026-11-25 16:00:03+00', '2026-11-25 16:01:04+00', '0'),
    ('2026-12-03 16:00:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'FINISHED', '2026-12-03 16:00:00+00', '2026-12-03 16:00:03+00', '2026-12-03 16:00:24+00', '0'),
    ('2026-12-03 16:00:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-2', 1, 'FINISHED', '2026-12-03 16:00:00+00', '2026-12-03 16:00:03+00', '2026-12-03 16:00:25+00', '0'),
    ('2026-12-03 17:30:00+00', 0, '0:1/2', '0,1/2,1', 'demo-worker-1', 1, 'FINISHED', '2026-12-03 17:30:00+00', '2026-12-03 17:30:03+00', '2026-12-03 17:30:24+00', '0'),
    ('2026-12-03 17:30:00+00', 1, '1/2:1', '0,1/2,1', 'demo-worker-2', 1, 'FINISHED', '2026-12-03 17:30:00+00', '2026-12-03 17:30:03+00', '2026-12-03 17:30:25+00', '0')
) AS v(run_created_at, idx, segment, sequence, worker, attempt, status, assigned_at, started_at, finished_at, exit_code)
JOIN runs r ON r.created_at = v.run_created_at::timestamptz
JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
JOIN workers w ON w.name = v.worker;

-- H0 to H19: one worker each
INSERT INTO run_segments (run_id, idx, segment, sequence, worker_id, attempt, status, assigned_at, started_at, finished_at, exit_code)
SELECT r.id, 0, '0:1', '0,1', w.id, 1, 'FINISHED', r.created_at, r.started_at, r.finished_at, 0
FROM runs r
JOIN scenario_versions sv ON sv.id = r.scenario_version_id
JOIN scenarios s ON s.id = sv.scenario_id AND s.name = 'Demo: Search'
JOIN workers w ON w.name = 'demo-worker-1'
ORDER BY r.id;

-- R6: attempt 1 of segment 2, taken from demo-worker-3 when it was lost
INSERT INTO run_segment_attempts (run_segment_id, attempt, worker_id, assigned_at, started_at, ended_at, ended_because)
SELECT s.id, 1, w.id, '2026-12-03 10:00:00+00', '2026-12-03 10:00:04+00', '2026-12-03 10:00:23+00', 'LOST'
FROM runs r
JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
JOIN run_segments s ON s.run_id = r.id AND s.idx = 1
JOIN workers w ON w.name = 'demo-worker-3'
WHERE r.created_at = '2026-12-03 10:00:00+00';

-- Metrics: all three layers in one statement ----------------------------------------------------------------
--
-- What the workers measured is generated from a fixed plan: per segment attempt, which seconds after the run's
-- start it reported, how many requests per second, their median response time and the share that failed.
-- Response times are log-normal with a slow tail (like the Demo Target), from pseudo-random numbers derived
-- from each request's position, so every load gives the same values. Times are whole milliseconds.
--
-- From these requests the statement writes
--   metric_points  one row per segment attempt and second, with a t-digest of its requests;
--   run_metrics    one row per run and second: all workers merged;
--   run_summary    one row per run over its steady seconds, by the application's rules (ClusterMath):
--                  from all workers started + warm-up to the first start + duration; all seconds if none of
--                  them is steady (warmup_left_out = false); for a run that lost a worker, seconds with
--                  fewer workers are left out (gap_seconds).
-- A t-digest is stored in its "small" encoding (t-digest 3.3, MergingDigest.asSmallBytes): code 2, min, max,
-- compression 200, array sizes, centroid count, then weight and mean of each centroid as floats. Here each
-- distinct response time is one centroid, weighted by its number of requests, so the digest is exact. As
-- t-digest requires, the smallest and the largest request are centroids of their own (weight 1).
-- Percentiles are exact (percentile_cont); the application's t-digest estimates agree within a few percent.

WITH plan (run_created_at, idx, attempt, first_second, last_second, requests, median_ms, error_rate, vus, quiet_from) AS (
    VALUES
        ('2026-12-01 09:00:00+00', 0, 1, 0, 29, 20,  40, 0.005, 10, NULL),
        ('2026-12-01 09:00:00+00', 1, 1, 0, 29, 20,  40, 0.005, 10, NULL),
        ('2026-12-01 10:15:00+00', 0, 1, 0, 19, 25,  45, 0.010,  6, NULL),
        ('2026-12-01 10:15:00+00', 1, 1, 0, 19, 25,  45, 0.010,  6, NULL),
        -- R4: the script errors out; no request ends in its last second (empty digest, NULL percentiles)
        ('2026-12-02 09:30:00+00', 0, 1, 0,  5, 10,  25, 0.000,  5,    5),
        ('2026-12-02 14:00:00+00', 0, 1, 0, 11, 20,  60, 0.020, 20, NULL),
        ('2026-12-02 14:00:00+00', 1, 1, 0, 11, 20,  60, 0.020, 20, NULL),
        ('2026-12-03 10:00:00+00', 0, 1, 0, 39, 16,  15, 0.000,  4, NULL),
        -- R6: segment 2 on demo-worker-3 until it was lost, then on demo-worker-4 from second 20
        ('2026-12-03 10:00:00+00', 1, 1, 0, 14, 16,  15, 0.000,  4, NULL),
        ('2026-12-03 10:00:00+00', 1, 2, 20, 39, 16, 15, 0.000,  4, NULL),
        ('2026-12-03 15:00:00+00', 0, 1, 0, 36, 10, 120, 0.030,  4, NULL),
        -- R9: as R2, its baseline, with a median 1 ms slower: within every rule
        ('2026-12-03 16:00:00+00', 0, 1, 0, 19, 25,  46, 0.010,  6, NULL),
        ('2026-12-03 16:00:00+00', 1, 1, 0, 19, 25,  46, 0.010,  6, NULL),
        -- R10: as R2 with a median of 57 ms instead of 45: p95 about 19 % above R2's, beyond the 15 % of its rule
        ('2026-12-03 17:30:00+00', 0, 1, 0, 19, 25,  57, 0.010,  6, NULL),
        ('2026-12-03 17:30:00+00', 1, 1, 0, 19, 25,  57, 0.010,  6, NULL)
    UNION ALL
    -- H0 to H19: H0 is the baseline. H5 and H6, H13, H17 and H18 are much slower, H10 has failing requests: FAIL
    SELECT to_char(timestamp '2026-11-26 03:00' + n * interval '6 hours', 'YYYY-MM-DD HH24:MI:SS') || '+00',
           0, 1, 0, 19, 20,
           (ARRAY[40, 39, 40, 40, 38, 55, 56, 40, 39, 40, 40, 39, 40, 58, 40, 39, 38, 60, 61, 39])[n + 1],
           CASE WHEN n = 10 THEN 0.060 ELSE 0.000 END, 2, NULL
    FROM generate_series(0, 19) AS n
),
worker_seconds AS (
    SELECT r.id AS run_id, s.id AS run_segment_id, p.attempt, p.run_created_at, p.idx, o AS offset_s,
           r.started_at + make_interval(secs => o) AS second,
           CASE WHEN o >= coalesce(p.quiet_from, 2147483647) THEN 0 ELSE p.requests END AS requests,
           p.median_ms, p.error_rate, p.vus
    FROM plan p
    JOIN runs r ON r.created_at = p.run_created_at::timestamptz
    JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
    JOIN run_segments s ON s.run_id = r.id AND s.idx = p.idx
    CROSS JOIN generate_series(p.first_second, p.last_second) AS o
),
random AS (
    SELECT ws.*, k,
           md5(concat_ws(':', ws.run_created_at, ws.idx, ws.attempt, ws.offset_s, k)) AS h1,
           md5(concat_ws(':', ws.run_created_at, ws.idx, ws.attempt, ws.offset_s, k, 'b')) AS h2
    FROM worker_seconds ws
    CROSS JOIN generate_series(1, ws.requests) AS k
),
uniform AS (
    SELECT r.*,
           ('x' || lpad(substr(h1, 1, 8), 16, '0'))::bit(64)::bigint / 4294967296.0 AS u1,
           ('x' || lpad(substr(h1, 9, 8), 16, '0'))::bit(64)::bigint / 4294967296.0 AS u2,
           ('x' || lpad(substr(h1, 17, 8), 16, '0'))::bit(64)::bigint / 4294967296.0 AS u3,
           ('x' || lpad(substr(h1, 25, 8), 16, '0'))::bit(64)::bigint / 4294967296.0 AS u4,
           ('x' || lpad(substr(h2, 1, 8), 16, '0'))::bit(64)::bigint / 4294967296.0 AS u5,
           ('x' || lpad(substr(h2, 9, 8), 16, '0'))::bit(64)::bigint / 4294967296.0 AS u6
    FROM random r
),
requests AS (
    -- z: about standard normal (sum of four uniforms); 2 % of requests are 5 times slower
    SELECT run_id, run_segment_id, attempt, second, k,
           greatest(1, round(median_ms * exp(0.35 * (u1 + u2 + u3 + u4 - 2) * sqrt(3.0))
                                       * CASE WHEN u5 < 0.02 THEN 5 ELSE 1 END))::double precision AS ms,
           u6 < error_rate AS failed
    FROM uniform
),

-- Raw layer: metric_points
-- Centroids: requests of equal response time, in pieces: 0 is the fastest request alone, 2 the slowest alone
worker_centroids AS (
    SELECT run_segment_id, attempt, second, ms, piece, count(*) AS weight
    FROM (SELECT rq.*,
                 CASE WHEN row_number() OVER (PARTITION BY run_segment_id, attempt, second ORDER BY ms, k) = 1 THEN 0
                      WHEN row_number() OVER (PARTITION BY run_segment_id, attempt, second ORDER BY ms DESC, k DESC) = 1 THEN 2
                      ELSE 1 END AS piece
          FROM requests rq) pieces
    GROUP BY run_segment_id, attempt, second, ms, piece
),
worker_digests AS (
    SELECT run_segment_id, attempt, second,
           int4send(2) || float8send(min(ms)) || float8send(max(ms)) || float4send(200::real)
               || int2send(greatest(410, count(*))::smallint) || int2send(2050::smallint) || int2send(count(*)::smallint)
               || string_agg(float4send(weight::real) || float4send(ms::real), ''::bytea ORDER BY ms, piece) AS digest
    FROM worker_centroids GROUP BY run_segment_id, attempt, second
),
worker_counts AS (
    SELECT run_segment_id, attempt, second, count(*) AS reqs, count(*) FILTER (WHERE failed) AS failed
    FROM requests GROUP BY run_segment_id, attempt, second
),
raw_layer AS (
    INSERT INTO metric_points (run_segment_id, attempt, second, run_id, digest, reqs, failed, vus, received_at)
    SELECT ws.run_segment_id, ws.attempt, ws.second, ws.run_id,
           -- An empty t-digest (min +Infinity, max -Infinity, no centroids), as the worker sends it
           coalesce(d.digest, '\x000000027ff0000000000000fff000000000000043480000019a08020000'::bytea),
           coalesce(c.reqs, 0), coalesce(c.failed, 0), ws.vus, ws.second + interval '2 seconds'
    FROM worker_seconds ws
    LEFT JOIN worker_digests d USING (run_segment_id, attempt, second)
    LEFT JOIN worker_counts c USING (run_segment_id, attempt, second)
    RETURNING run_id
),

-- Aggregated layer: run_metrics
cluster_seconds AS (
    SELECT run_id, second, count(*) AS workers, sum(vus) AS vus FROM worker_seconds GROUP BY run_id, second
),
cluster_stats AS (
    SELECT run_id, second, count(*) AS reqs, count(*) FILTER (WHERE failed) AS failed,
           percentile_cont(0.50) WITHIN GROUP (ORDER BY ms) AS p50,
           percentile_cont(0.95) WITHIN GROUP (ORDER BY ms) AS p95,
           percentile_cont(0.99) WITHIN GROUP (ORDER BY ms) AS p99,
           avg(ms) AS mean
    FROM requests GROUP BY run_id, second
),
cluster_centroids AS (
    SELECT run_id, second, ms, piece, count(*) AS weight
    FROM (SELECT rq.*,
                 CASE WHEN row_number() OVER (PARTITION BY run_id, second ORDER BY ms, run_segment_id, attempt, k) = 1 THEN 0
                      WHEN row_number() OVER (PARTITION BY run_id, second
                                              ORDER BY ms DESC, run_segment_id DESC, attempt DESC, k DESC) = 1 THEN 2
                      ELSE 1 END AS piece
          FROM requests rq) pieces
    GROUP BY run_id, second, ms, piece
),
cluster_digests AS (
    SELECT run_id, second,
           int4send(2) || float8send(min(ms)) || float8send(max(ms)) || float4send(200::real)
               || int2send(greatest(410, count(*))::smallint) || int2send(2050::smallint) || int2send(count(*)::smallint)
               || string_agg(float4send(weight::real) || float4send(ms::real), ''::bytea ORDER BY ms, piece) AS digest
    FROM cluster_centroids GROUP BY run_id, second
),
aggregated_layer AS (
    INSERT INTO run_metrics (run_id, second, workers, reqs, failed, vus, p50, p95, p99, mean, digest, updated_at)
    SELECT cs.run_id, cs.second, cs.workers, coalesce(st.reqs, 0), coalesce(st.failed, 0), cs.vus,
           st.p50, st.p95, st.p99, st.mean,
           coalesce(d.digest, '\x000000027ff0000000000000fff000000000000043480000019a08020000'::bytea),
           cs.second + interval '3 seconds'
    FROM cluster_seconds cs
    LEFT JOIN cluster_stats st USING (run_id, second)
    LEFT JOIN cluster_digests d USING (run_id, second)
    RETURNING run_id
),

-- Mart layer: run_summary
facts AS (
    SELECT r.id AS run_id, r.status, r.finished_at,
           r.started_at + make_interval(secs => coalesce(r.warmup_sec, 0)) AS window_from,
           least((SELECT min(s.started_at) FROM run_segments s WHERE s.run_id = r.id),
                 (SELECT min(a.started_at) FROM run_segment_attempts a
                  JOIN run_segments s ON s.id = a.run_segment_id WHERE s.run_id = r.id))
               + make_interval(secs => r.duration_sec - 1) AS window_to,
           CASE WHEN r.reassigned THEN r.worker_count ELSE 0 END AS full_workers,
           (SELECT count(*) FROM worker_seconds ws WHERE ws.run_id = r.id) AS points
    FROM runs r
    WHERE r.id IN (SELECT run_id FROM worker_seconds)
),
in_window AS (
    SELECT cs.run_id, cs.second, cs.workers, f.full_workers,
           cs.second BETWEEN f.window_from AND f.window_to AS steady
    FROM cluster_seconds cs JOIN facts f USING (run_id)
),
used AS (
    -- The steady seconds; all seconds if there are none
    SELECT w.*, bool_or(w.steady) OVER (PARTITION BY w.run_id) AS warmup_left_out
    FROM in_window w
),
used_only AS (
    SELECT u.*,
           bool_or(u.workers >= u.full_workers) OVER (PARTITION BY u.run_id) AS any_full,
           bool_and(u.workers >= u.full_workers) OVER (PARTITION BY u.run_id) AS all_full
    FROM used u
    WHERE u.steady OR NOT u.warmup_left_out
),
kept AS (
    -- Seconds with fewer workers than the run had are gaps, unless no second has them all
    SELECT run_id, second, warmup_left_out,
           any_full AND NOT all_full AND workers < full_workers AS gap
    FROM used_only
),
covered AS (
    SELECT run_id, bool_or(warmup_left_out) AS warmup_left_out,
           min(second) FILTER (WHERE NOT gap) AS window_from, max(second) FILTER (WHERE NOT gap) AS window_to,
           count(*) FILTER (WHERE NOT gap) AS seconds, count(*) FILTER (WHERE gap) AS gap_seconds
    FROM kept GROUP BY run_id
),
span AS (
    SELECT c.*,
           extract(epoch FROM c.window_to - c.window_from)::integer + 1
               - (SELECT count(*) FROM kept k WHERE k.run_id = c.run_id AND k.gap
                  AND k.second BETWEEN c.window_from AND c.window_to) AS span_seconds
    FROM covered c
),
summary_requests AS (
    SELECT rq.* FROM requests rq JOIN kept k ON k.run_id = rq.run_id AND k.second = rq.second AND NOT k.gap
),
summary_stats AS (
    SELECT run_id, count(*) AS reqs, count(*) FILTER (WHERE failed) AS failed,
           percentile_cont(0.50) WITHIN GROUP (ORDER BY ms) AS p50,
           percentile_cont(0.95) WITHIN GROUP (ORDER BY ms) AS p95,
           percentile_cont(0.99) WITHIN GROUP (ORDER BY ms) AS p99,
           avg(ms) AS mean, max(ms) AS max
    FROM summary_requests GROUP BY run_id
),
summary_centroids AS (
    SELECT run_id, ms, piece, count(*) AS weight
    FROM (SELECT sr.*,
                 CASE WHEN row_number() OVER (PARTITION BY run_id ORDER BY ms, run_segment_id, attempt, second, k) = 1 THEN 0
                      WHEN row_number() OVER (PARTITION BY run_id
                                              ORDER BY ms DESC, run_segment_id DESC, attempt DESC, second DESC, k DESC) = 1 THEN 2
                      ELSE 1 END AS piece
          FROM summary_requests sr) pieces
    GROUP BY run_id, ms, piece
),
summary_digests AS (
    SELECT run_id,
           int4send(2) || float8send(min(ms)) || float8send(max(ms)) || float4send(200::real)
               || int2send(greatest(410, count(*))::smallint) || int2send(2050::smallint) || int2send(count(*)::smallint)
               || string_agg(float4send(weight::real) || float4send(ms::real), ''::bytea ORDER BY ms, piece) AS digest
    FROM summary_centroids GROUP BY run_id
)
INSERT INTO run_summary (run_id, window_from, window_to, seconds, warmup_left_out, gap_seconds, reqs, failed, rps,
                         error_rate, p50, p95, p99, mean, max, digest, partial, points, computed_at)
SELECT f.run_id, sp.window_from, sp.window_to, sp.seconds, sp.warmup_left_out, sp.gap_seconds, st.reqs, st.failed,
       st.reqs::double precision / sp.span_seconds,
       CASE WHEN st.reqs = 0 THEN 0 ELSE st.failed::double precision / st.reqs END,
       st.p50, st.p95, st.p99, st.mean, st.max, d.digest,
       f.status <> 'COMPLETED', f.points, f.finished_at + interval '2 seconds'
FROM facts f
JOIN span sp USING (run_id)
JOIN summary_stats st USING (run_id)
JOIN summary_digests d USING (run_id);

-- Audit log: what the application would have recorded ------------------------------------------------------

INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT v.at::timestamptz, v.action, v.actor_kind, v.actor, v.ip, v.details::json
FROM (VALUES
    ('2026-11-18 08:00:00+00', 'user.created', 'SYSTEM', NULL, NULL,
     '{"login": "demo-admin", "role": "ADMIN"}'),
    ('2026-11-18 08:05:00+00', 'user.created', 'USER', 'demo-admin', '192.0.2.10',
     '{"login": "demo-developer", "role": "DEVELOPER"}'),
    ('2026-11-18 08:10:00+00', 'user.created', 'USER', 'demo-admin', '192.0.2.10',
     '{"login": "Demo-Viewer", "role": "DEVELOPER"}'),
    ('2026-11-19 07:55:00+00', 'user.role_changed', 'USER', 'demo-admin', '192.0.2.10',
     '{"login": "Demo-Viewer", "role": "DEVELOPER->VIEWER"}'),
    -- A login that does not exist, from an IPv6 address (the longest form the column holds is 45 characters)
    ('2026-11-30 22:14:09+00', 'auth.sign_in_failed', 'ANONYMOUS', 'demo-admln', '2001:db8:85a3::8a2e:370:7334',
     '{"reason": "bad_credentials"}'),
    ('2026-12-01 08:58:30+00', 'auth.sign_in_failed', 'ANONYMOUS', 'Demo-Viewer', '198.51.100.23',
     '{"reason": "bad_credentials"}'),
    -- Refused runs leave no row in runs, only these entries
    ('2026-12-01 09:58:00+00', 'run.refused', 'USER', 'demo-developer', '192.0.2.20',
     '{"reason": "max_rps", "limit": 1000, "requested": 2000}'),
    ('2026-12-01 10:02:00+00', 'run.refused', 'USER', 'demo-developer', '192.0.2.20',
     '{"reason": "host_unknown", "host": "example.com"}'),
    ('2026-12-02 09:00:00+00', 'limits.changed', 'USER', 'demo-admin', '192.0.2.10',
     '{"maxRps": "1000->1000", "maxDurationSec": "1800->1800", "k6Cpus": "1.0->0.50", "k6MemoryMb": "512->256", "warmupSec": "10->10"}'),
    ('2026-12-02 09:45:00+00', 'limits.changed', 'USER', 'demo-admin', '192.0.2.10',
     '{"maxRps": "1000->1000", "maxDurationSec": "1800->1800", "k6Cpus": "0.50->1.0", "k6MemoryMb": "256->512", "warmupSec": "10->10"}'),
    ('2026-12-02 13:00:00+00', 'limits.changed', 'USER', 'demo-admin', '192.0.2.10',
     '{"maxRps": "1000->2000", "maxDurationSec": "1800->1800", "k6Cpus": "1.0->1.0", "k6MemoryMb": "512->512", "warmupSec": "10->10"}'),
    ('2026-12-02 17:00:00+00', 'limits.changed', 'USER', 'demo-admin', '192.0.2.10',
     '{"maxRps": "2000->1000", "maxDurationSec": "1800->1800", "k6Cpus": "1.0->1.0", "k6MemoryMb": "512->512", "warmupSec": "10->10"}'),
    ('2026-12-03 06:00:00+00', 'audit.purged', 'SYSTEM', NULL, NULL,
     '{"deleted": 3, "olderThan": "2026-09-04T06:00:00Z", "retentionDays": 90}')
) AS v(at, action, actor_kind, actor, ip, details);

-- One run.started entry per run since the audit log exists (R8 is older), with the facts the application writes
INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT r.created_at, 'run.started', 'USER', starter.login, CASE r.source WHEN 'UI' THEN '192.0.2.20' ELSE '203.0.113.5' END,
       json_strip_nulls(json_build_object(
           'run', r.id, 'scenario', sv.scenario_id, 'version', sv.version, 'host', r.target_host,
           'profile', r.profile_type, 'rate', r.rate, 'durationSec', r.duration_sec, 'workers', r.worker_count,
           'rpsLimit', r.rps_limit, 'k6Cpus', r.k6_cpus::text, 'k6MemoryMb', r.k6_mem_mb, 'warmupSec', r.warmup_sec,
           'source', r.source))
FROM runs r
JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
JOIN scenario_versions sv ON sv.id = r.scenario_version_id
WHERE r.rps_limit IS NOT NULL;

INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT r.cancel_requested_at, 'run.cancelled', 'USER', canceller.login, '192.0.2.10',
       json_build_object('run', r.id, 'status', 'RUNNING', 'host', r.target_host)
FROM runs r
JOIN users canceller ON canceller.id = r.cancelled_by AND canceller.login LIKE 'demo-%';

-- The system's own entries when a worker was lost (R6: moved to another worker; R7: too late, ended LOST)
INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT v.at::timestamptz, 'run.reassigned', 'SYSTEM', NULL, NULL,
       CASE WHEN v.outcome IS NULL
            THEN json_build_object('run', r.id, 'segment', v.segment, 'from', 'demo-worker-3', 'because', 'LOST',
                                   'to', 'demo-worker-4', 'attempt', 2)
            ELSE json_build_object('run', r.id, 'segment', v.segment, 'from', 'demo-worker-3', 'because', 'LOST',
                                   'outcome', v.outcome, 'secondsLeft', 8)
       END
FROM (VALUES
    ('2026-12-03 10:00:00+00', '2026-12-03 10:00:23+00', 2, NULL),
    ('2026-12-03 15:00:00+00', '2026-12-03 15:00:55+00', 1, 'LOST')
) AS v(run_created_at, at, segment, outcome)
JOIN runs r ON r.created_at = v.run_created_at::timestamptz
JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%';

-- Baselines (US-11) ----------------------------------------------------------------------------------------
-- The product catalogue's baseline was R1 (version 2), then R2 (version 3) replaced it: one active baseline and
-- one in history, of different versions (a baseline belongs to the scenario). The smoke test and checkout have
-- none. R8, from before the metrics, could not be one: it has no summary (the database refuses it). The first run
-- of Demo: Search (H0) is that scenario's baseline.
INSERT INTO baselines (scenario_id, run_id, active, set_by, set_at, replaced_at)
SELECT sv.scenario_id, r.id, v.replaced_at IS NULL, setter.id, v.set_at::timestamptz, v.replaced_at::timestamptz
FROM (VALUES
    ('2026-12-01 09:00:00+00', 'demo-developer', '2026-12-01 09:05:00+00', '2026-12-01 10:20:00+00'),
    ('2026-12-01 10:15:00+00', 'demo-admin', '2026-12-01 10:20:00+00', NULL),
    ('2026-11-26 03:00:00+00', 'demo-developer', '2026-11-26 08:00:00+00', NULL)
) AS v(run_created_at, set_by, set_at, replaced_at)
JOIN runs r ON r.created_at = v.run_created_at::timestamptz
JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
JOIN scenario_versions sv ON sv.id = r.scenario_version_id
JOIN users setter ON setter.login = v.set_by
ORDER BY v.set_at;

INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT b.set_at, 'baseline.set', 'USER', setter.login, '192.0.2.20',
       json_build_object('run', b.run_id, 'scenario', b.scenario_id, 'version', sv.version,
                         'previous', (SELECT p.run_id FROM baselines p
                                      WHERE p.scenario_id = b.scenario_id AND p.replaced_at = b.set_at))
FROM baselines b
JOIN users setter ON setter.id = b.set_by AND setter.login LIKE 'demo-%'
JOIN runs r ON r.id = b.run_id
JOIN scenario_versions sv ON sv.id = r.scenario_version_id;

-- Threshold rules (US-12) ------------------------------------------------------------------------------------
-- The product catalogue got the two default rules when its first baseline was set (p95 <= baseline + 10 %,
-- error rate <= baseline + 1 pp); an admin later widened the p95 tolerance to 15 %, and a developer added a
-- throughput rule, then made the p95 rule fail only on 2 runs in a row (US-14). Checkout and the smoke test have
-- no baseline: their rules were prepared in advance, one with the smallest tolerance (0, by a user deleted since)
-- and one with the largest absolute tolerance and the most runs a rule may ask for (5). Demo: Search keeps the two
-- defaults unchanged.
INSERT INTO rules (scenario_id, metric, operator, tolerance_type, tolerance, confirm_runs, created_by, created_at, updated_by,
                   updated_at)
SELECT s.id, v.metric, v.operator, v.tolerance_type, v.tolerance, v.confirm_runs, creator.id, v.created_at::timestamptz,
       changer.id, v.updated_at::timestamptz
FROM (VALUES
    ('Demo: Product catalogue', 'P95',        'LTE', 'PERCENT',  15,      2, 'demo-developer',        '2026-12-01 09:05:00+00', 'demo-developer', '2026-12-03 17:00:00+00'),
    ('Demo: Product catalogue', 'ERROR_RATE', 'LTE', 'ABSOLUTE', 1,       1, 'demo-developer',        '2026-12-01 09:05:00+00', NULL,             NULL),
    ('Demo: Product catalogue', 'RPS',        'GTE', 'PERCENT',  5,       1, 'demo-developer',        '2026-12-02 09:00:00+00', NULL,             NULL),
    ('Demo: Checkout',          'P99',        'LTE', 'ABSOLUTE', 0,       1, 'demo-former-developer', '2026-11-25 14:00:00+00', NULL,             NULL),
    ('Demo: Smoke test',        'AVG',        'LTE', 'ABSOLUTE', 1000000, 5, 'demo-developer',        '2026-11-27 10:00:00+00', NULL,             NULL),
    ('Demo: Search',            'P95',        'LTE', 'PERCENT',  10,      1, 'demo-developer',        '2026-11-26 08:00:00+00', NULL,             NULL),
    ('Demo: Search',            'ERROR_RATE', 'LTE', 'ABSOLUTE', 1,       1, 'demo-developer',        '2026-11-26 08:00:00+00', NULL,             NULL)
) AS v(scenario, metric, operator, tolerance_type, tolerance, confirm_runs, created_by, created_at, updated_by, updated_at)
JOIN scenarios s ON s.name = v.scenario
JOIN users creator ON creator.login = v.created_by
LEFT JOIN users changer ON changer.login = v.updated_by;

-- Their audit entries, as the application writes them: rule.created (`default` for the two that came with the
-- first baseline), then rule.updated with what the rule `was`. Column `was` holds 'default' for the defaults.
INSERT INTO audit_log (at, action, actor_kind, actor, ip, details)
SELECT v.at::timestamptz, v.action, 'USER', v.actor, '192.0.2.20',
       CASE WHEN v.action = 'rule.updated'
            THEN json_build_object('rule', r.id, 'scenario', r.scenario_id, 'condition', v.condition, 'was', v.was)
            ELSE json_build_object('rule', r.id, 'scenario', r.scenario_id, 'condition', v.condition, 'default', v.was IS NOT NULL)
       END
FROM (VALUES
    ('2026-12-01 09:05:00+00', 'rule.created', 'demo-developer',        'Demo: Product catalogue', 'P95',        'p95 <= baseline + 10 %',         'default'),
    ('2026-12-01 09:05:00+00', 'rule.created', 'demo-developer',        'Demo: Product catalogue', 'ERROR_RATE', 'error rate <= baseline + 1 pp',  'default'),
    ('2026-12-02 08:30:00+00', 'rule.updated', 'demo-admin',            'Demo: Product catalogue', 'P95',        'p95 <= baseline + 15 %',         'p95 <= baseline + 10 %'),
    ('2026-12-03 17:00:00+00', 'rule.updated', 'demo-developer',        'Demo: Product catalogue', 'P95',        'p95 <= baseline + 15 %, fails on 2 runs in a row', 'p95 <= baseline + 15 %'),
    ('2026-12-02 09:00:00+00', 'rule.created', 'demo-developer',        'Demo: Product catalogue', 'RPS',        'rps >= baseline - 5 %',          NULL),
    ('2026-11-25 14:00:00+00', 'rule.created', 'demo-former-developer', 'Demo: Checkout',          'P99',        'p99 <= baseline + 0 ms',         NULL),
    ('2026-11-27 10:00:00+00', 'rule.created', 'demo-developer',        'Demo: Smoke test',        'AVG',        'avg <= baseline + 1000000 ms, fails on 5 runs in a row', NULL),
    ('2026-11-26 08:00:00+00', 'rule.created', 'demo-developer',        'Demo: Search',            'P95',        'p95 <= baseline + 10 %',         'default'),
    ('2026-11-26 08:00:00+00', 'rule.created', 'demo-developer',        'Demo: Search',            'ERROR_RATE', 'error rate <= baseline + 1 pp',  'default')
) AS v(at, action, actor, scenario, metric, condition, was)
JOIN scenarios s ON s.name = v.scenario
JOIN rules r ON r.scenario_id = s.id AND r.metric = v.metric;

-- Verdicts (US-13) -------------------------------------------------------------------------------------------
-- Every run that ended since verdicts exist has one, as the application computes it a moment after the end
-- (RegressionDetector): R1 ended before the product catalogue had a baseline, R6 and R7 belong to scenarios
-- without one (NO_BASELINE); R3, R4 and R5 did not COMPLETE (ERROR). R2 was compared with R1 under the two
-- default rules as they were then: its p95 is about 12 % above R1's, beyond the 10 % that day (FAIL), which is
-- why the admin widened the tolerance to 15 % the next morning; its copy of the rule keeps the 10 %. R9 was
-- compared with R2 under the three rules of 3 December and kept all of them (PASS). R10 broke the p95 rule an hour
-- after it was set to fail only on 2 runs in a row: the run before against the same baseline, R9, kept it, so R10
-- is the first of a streak (WARN, US-14). R8 has none (above). Of Demo: Search, H0 ended before it became the
-- baseline (NO_BASELINE); the other 19 were compared with it: 6 FAIL, 13 PASS.
INSERT INTO verdicts (run_id, verdict, baseline_id, reason, last_report_at, computed_at)
SELECT r.id, v.verdict, b.id, v.reason, r.finished_at, r.finished_at + interval '1 second'
FROM (VALUES
    ('2026-12-01 09:00:00+00', 'NO_BASELINE', NULL,
     'The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.'),
    ('2026-12-01 10:15:00+00', 'FAIL', '2026-12-01 09:00:00+00', NULL),
    ('2026-12-01 11:00:00+00', 'ERROR', NULL,
     'The run FAILED, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.'),
    ('2026-12-02 09:30:00+00', 'ERROR', NULL,
     'The run FAILED, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.'),
    ('2026-12-02 14:00:00+00', 'ERROR', NULL,
     'The run was CANCELLED, so it is not compared with the baseline. Only a COMPLETED run gets PASS or FAIL.'),
    ('2026-12-03 10:00:00+00', 'NO_BASELINE', NULL,
     'The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.'),
    ('2026-12-03 15:00:00+00', 'NO_BASELINE', NULL,
     'The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.'),
    ('2026-12-03 16:00:00+00', 'PASS', '2026-12-01 10:15:00+00', NULL),
    ('2026-12-03 17:30:00+00', 'WARN', '2026-12-01 10:15:00+00', NULL),
    ('2026-11-26 03:00:00+00', 'NO_BASELINE', NULL,
     'The scenario has no baseline yet, so there is nothing to compare with. Set a COMPLETED run as its baseline; the runs after it are compared with it.')
    UNION ALL
    SELECT to_char(timestamp '2026-11-26 03:00' + n * interval '6 hours', 'YYYY-MM-DD HH24:MI:SS') || '+00',
           CASE WHEN n IN (5, 6, 10, 13, 17, 18) THEN 'FAIL' ELSE 'PASS' END, '2026-11-26 03:00:00+00', NULL
    FROM generate_series(1, 19) AS n
) AS v(run_created_at, verdict, baseline_run_created_at, reason)
JOIN runs r ON r.created_at = v.run_created_at::timestamptz
JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
LEFT JOIN runs br ON br.created_at = v.baseline_run_created_at::timestamptz
    AND br.started_by IN (SELECT id FROM users WHERE login LIKE 'demo-%')
LEFT JOIN baselines b ON b.run_id = br.id;

-- One result per rule the run was checked against, with the rule as it was and the values of both summaries.
-- The limit is the baseline's value moved by the tolerance (percent of it, or points of the error rate), computed
-- in decimal like the application; the database checks that the status agrees with it. No demo rule that asks for
-- more than 1 run was broken on the run before against the same baseline, so a broken rule counts 1 run in a row:
-- FAIL when the rule asked for 1 run (the count stops there), WARN when it asked for more (US-14).
INSERT INTO verdict_rule_results (run_id, rule_id, metric, operator, tolerance_type, tolerance, baseline_value, actual_value,
                                  limit_value, diff_pct, status, confirm_runs, in_a_row)
SELECT c.run_id, c.rule_id, c.metric, c.operator, c.tolerance_type, c.tolerance, c.baseline_value, c.actual_value, c.limit_value,
       CASE WHEN c.baseline_value = 0 THEN NULL ELSE (c.actual_value - c.baseline_value) / c.baseline_value * 100 END,
       CASE WHEN c.kept THEN 'PASS' WHEN c.confirm_runs = 1 THEN 'FAIL' ELSE 'WARN' END,
       c.confirm_runs,
       CASE WHEN c.kept THEN 0 ELSE 1 END
FROM (
    SELECT l.*,
           (l.operator = 'LTE' AND l.actual_value <= l.limit_value) OR (l.operator = 'GTE' AND l.actual_value >= l.limit_value) AS kept
    FROM (
    SELECT x.*,
           (x.baseline_value::numeric
               + CASE x.operator WHEN 'LTE' THEN 1 ELSE -1 END
                 * CASE WHEN x.tolerance_type = 'PERCENT' THEN x.baseline_value::numeric * x.tolerance / 100
                        WHEN x.metric = 'ERROR_RATE' THEN x.tolerance / 100
                        ELSE x.tolerance END)::double precision AS limit_value
    FROM (
        SELECT r.id AS run_id, rule.id AS rule_id, v.metric, v.operator, v.tolerance_type, v.tolerance::numeric AS tolerance,
               CASE v.metric WHEN 'P95' THEN bs.p95 WHEN 'P99' THEN bs.p99 WHEN 'AVG' THEN bs.mean
                             WHEN 'ERROR_RATE' THEN bs.error_rate ELSE bs.rps END AS baseline_value,
               CASE v.metric WHEN 'P95' THEN rs.p95 WHEN 'P99' THEN rs.p99 WHEN 'AVG' THEN rs.mean
                             WHEN 'ERROR_RATE' THEN rs.error_rate ELSE rs.rps END AS actual_value,
               v.position, v.confirm_runs
        FROM (VALUES
            -- R2 under the rules of 1 December: the two defaults
            ('2026-12-01 10:15:00+00', 1, 'P95',        'LTE', 'PERCENT',  10, 1),
            ('2026-12-01 10:15:00+00', 2, 'ERROR_RATE', 'LTE', 'ABSOLUTE', 1,  1),
            -- R9 under the rules of 3 December, 16:00: p95 widened to 15 %, throughput rule added
            ('2026-12-03 16:00:00+00', 1, 'P95',        'LTE', 'PERCENT',  15, 1),
            ('2026-12-03 16:00:00+00', 2, 'ERROR_RATE', 'LTE', 'ABSOLUTE', 1,  1),
            ('2026-12-03 16:00:00+00', 3, 'RPS',        'GTE', 'PERCENT',  5,  1),
            -- R10 under today's rules: p95 fails only on 2 runs in a row
            ('2026-12-03 17:30:00+00', 1, 'P95',        'LTE', 'PERCENT',  15, 2),
            ('2026-12-03 17:30:00+00', 2, 'ERROR_RATE', 'LTE', 'ABSOLUTE', 1,  1),
            ('2026-12-03 17:30:00+00', 3, 'RPS',        'GTE', 'PERCENT',  5,  1)
            UNION ALL
            -- H1 to H19 under the two defaults
            SELECT to_char(timestamp '2026-11-26 03:00' + n * interval '6 hours', 'YYYY-MM-DD HH24:MI:SS') || '+00', d.*
            FROM generate_series(1, 19) AS n
            CROSS JOIN (VALUES (1, 'P95', 'LTE', 'PERCENT', 10, 1), (2, 'ERROR_RATE', 'LTE', 'ABSOLUTE', 1, 1)) AS d
        ) AS v(run_created_at, position, metric, operator, tolerance_type, tolerance, confirm_runs)
        JOIN runs r ON r.created_at = v.run_created_at::timestamptz
        JOIN users starter ON starter.id = r.started_by AND starter.login LIKE 'demo-%'
        JOIN verdicts vd ON vd.run_id = r.id
        JOIN baselines b ON b.id = vd.baseline_id
        JOIN run_summary bs ON bs.run_id = b.run_id
        JOIN run_summary rs ON rs.run_id = r.id
        JOIN scenario_versions sv ON sv.id = r.scenario_version_id
        JOIN rules rule ON rule.scenario_id = sv.scenario_id AND rule.metric = v.metric AND rule.operator = v.operator
    ) AS x
    ) AS l
) AS c
ORDER BY c.run_id, c.position;

-- runs.verdict is the copy for lists, set once from PENDING to the stored verdict
UPDATE runs r SET verdict = v.verdict
FROM verdicts v
WHERE v.run_id = r.id;
