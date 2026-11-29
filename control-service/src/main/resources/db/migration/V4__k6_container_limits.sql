-- CPU and memory of each k6 container (US-08, NFR-05).

-- The limits a run's k6 containers got (settings.k6_cpu and k6_mem_mb at the start). Stored per run,
-- because they change what a worker can generate and the admin may change them later (KPI-5). NULL only
-- for runs started before this migration, whose workers used their own configuration.
ALTER TABLE runs
    ADD COLUMN k6_cpus numeric(4, 2),
    ADD COLUMN k6_mem_mb integer,
    -- Both or neither; written so that one NULL cannot make the check NULL (which would pass)
    ADD CONSTRAINT runs_k6_limits_ck CHECK (
        (k6_cpus IS NULL) = (k6_mem_mb IS NULL)
        AND (k6_cpus IS NULL OR (k6_cpus BETWEEN 0.1 AND 16 AND k6_mem_mb BETWEEN 128 AND 65536)));

-- Same rule as V3 for the two k6 keys: numbers in range, whoever writes them. Nested CASE, because
-- PostgreSQL does not promise to check the pattern before the cast in an AND.
ALTER TABLE settings DROP CONSTRAINT settings_limits_ck;
ALTER TABLE settings
    ADD CONSTRAINT settings_limits_ck CHECK (
        CASE key
            WHEN 'max_rps' THEN
                CASE WHEN value ~ '^[0-9]{1,6}$' THEN value::integer BETWEEN 1 AND 100000 ELSE false END
            WHEN 'max_duration_sec' THEN
                CASE WHEN value ~ '^[0-9]{1,5}$' THEN value::integer BETWEEN 10 AND 86400 ELSE false END
            WHEN 'k6_cpu' THEN
                CASE WHEN value ~ '^[0-9]{1,2}(\.[0-9]{1,2})?$' THEN value::numeric BETWEEN 0.1 AND 16 ELSE false END
            WHEN 'k6_mem_mb' THEN
                CASE WHEN value ~ '^[0-9]{1,5}$' THEN value::integer BETWEEN 128 AND 65536 ELSE false END
            ELSE true
        END);
