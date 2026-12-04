-- What each database role may do with each table (database/roles-and-access.md).
--
-- The roles themselves are created by deploy/postgres/initdb/10-ltp-roles.sh, not here: roles belong to
-- the whole PostgreSQL cluster rather than to this schema, and their passwords must not be in Git. On a
-- database without them this migration fails with "role ... does not exist".
--
-- Flyway runs as ltp_owner, which owns every table, so the grants below are the owner's. A migration that
-- adds a table grants on it in the same file; SchemaV10Tests fails for a table the roles cannot use.

-- Nothing for PUBLIC: every right is granted to a role by name
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM PUBLIC;

-- ltp_app_write: what the Control Service does, and no more.
--   * No DELETE, except on audit_log for the retention job (the append-only trigger refuses every other
--     delete). Users are soft-deleted; runs, scenarios and metrics are history.
--   * No UPDATE on rows that never change: scenario versions, audit entries, raw metric seconds and earlier
--     segment attempts. Same rule as the triggers and the code, enforced a second time.
--   * No INSERT into settings: its keys are reference data added by migrations.
--   * No TRUNCATE, REFERENCES or TRIGGER, and no DDL (only ltp_owner may create in the schema).
-- UPDATE on a table is also what SELECT ... FOR UPDATE needs (row locks on users, scenarios, runs, workers).
GRANT SELECT, INSERT, UPDATE ON users                TO ltp_app_write;
GRANT SELECT, UPDATE         ON settings             TO ltp_app_write;
GRANT SELECT, INSERT, UPDATE ON scenarios            TO ltp_app_write;
GRANT SELECT, INSERT         ON scenario_versions    TO ltp_app_write;
GRANT SELECT, INSERT, UPDATE ON workers              TO ltp_app_write;
GRANT SELECT, INSERT, UPDATE ON runs                 TO ltp_app_write;
GRANT SELECT, INSERT, UPDATE ON run_segments         TO ltp_app_write;
GRANT SELECT, INSERT         ON run_segment_attempts TO ltp_app_write;
GRANT SELECT, INSERT         ON metric_points        TO ltp_app_write;
GRANT SELECT, INSERT, UPDATE ON run_metrics          TO ltp_app_write;
GRANT SELECT, INSERT, UPDATE ON run_summary          TO ltp_app_write;
GRANT SELECT, INSERT, DELETE ON audit_log            TO ltp_app_write;

-- The identity sequences behind the id columns, now and for tables added later
GRANT USAGE, SELECT ON ALL SEQUENCES IN SCHEMA public TO ltp_app_write;
ALTER DEFAULT PRIVILEGES IN SCHEMA public GRANT USAGE, SELECT ON SEQUENCES TO ltp_app_write;

-- ltp_app_read: reports and support. Everything except secrets and personal data: no password or worker
-- secret hashes, no logins or e-mail addresses, and not who did what in the audit log (actor, address,
-- details naming users). Read-only: no INSERT, UPDATE or DELETE anywhere.
GRANT SELECT ON settings, scenarios, scenario_versions, runs, run_segments, run_segment_attempts,
    metric_points, run_metrics, run_summary TO ltp_app_read;
GRANT SELECT (id, role, created_at, deleted_at) ON users TO ltp_app_read;
GRANT SELECT (id, name, status, cpus, mem_mb, version, last_heartbeat_at, registered_at) ON workers TO ltp_app_read;
GRANT SELECT (id, at, action, actor_kind) ON audit_log TO ltp_app_read;
