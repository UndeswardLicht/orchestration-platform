-- Run limits (US-22, NFR-06).

-- The request-rate cap a run was started with (settings.max_rps at that moment). k6 enforces it at run
-- time: each worker gets an equal share (--rps). Stored per run, because the admin may change the limit
-- later and the run must stay reproducible (KPI-5). NULL only for runs started before this migration,
-- which had no cap. Each worker needs at least 1 request/s of it.
ALTER TABLE runs
    ADD COLUMN rps_limit integer,
    ADD CONSTRAINT runs_rps_limit_ck CHECK (rps_limit IS NULL OR rps_limit >= worker_count);

-- The limits are numbers in a text column: the database refuses anything else, whoever writes it.
-- Nested CASE, because PostgreSQL does not promise to check the pattern before the cast in an AND.
ALTER TABLE settings
    ADD CONSTRAINT settings_limits_ck CHECK (
        CASE key
            WHEN 'max_rps' THEN
                CASE WHEN value ~ '^[0-9]{1,6}$' THEN value::integer BETWEEN 1 AND 100000 ELSE false END
            WHEN 'max_duration_sec' THEN
                CASE WHEN value ~ '^[0-9]{1,5}$' THEN value::integer BETWEEN 10 AND 86400 ELSE false END
            ELSE true
        END);
