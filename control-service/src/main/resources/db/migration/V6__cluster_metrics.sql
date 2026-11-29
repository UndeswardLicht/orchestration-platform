-- Cluster values per second and the run summary (US-10, NFR-03). Both come from merging the workers'
-- t-digests (metric_points, V5); percentiles are never averaged. Both can be rebuilt from metric_points.

-- The warm-up a run started with (settings.warmup_sec at that moment): the summary leaves out the first
-- warmup_sec seconds after every worker had started. Stored per run, because the admin may change it
-- later (KPI-5). NULL only for runs from before this migration.
ALTER TABLE runs
    ADD COLUMN warmup_sec integer CHECK (warmup_sec BETWEEN 0 AND 600);

-- One row per run and UTC second: the workers' digests of that second merged. Written once every worker
-- has reported the second (or a few seconds after its end at the latest) and rewritten if a worker's
-- second arrives later. workers and reqs tell which worker rows it holds: metric_points rows are only
-- ever added, so a second whose rows no longer match them is merged again.
CREATE TABLE run_metrics (
    run_id     bigint           NOT NULL REFERENCES runs (id),
    second     timestamptz      NOT NULL CHECK (second = date_trunc('second', second)),
    workers    integer          NOT NULL CHECK (workers >= 1),
    reqs       bigint           NOT NULL CHECK (reqs >= 0),
    failed     bigint           NOT NULL CHECK (failed >= 0),
    -- Sum of the workers' active VUs
    vus        integer          NOT NULL CHECK (vus >= 0),
    -- Response times in ms; NULL when no request ended in this second
    p50        double precision,
    p95        double precision,
    p99        double precision,
    mean       double precision,
    digest     bytea            NOT NULL CHECK (octet_length(digest) BETWEEN 1 AND 1048576),
    updated_at timestamptz      NOT NULL,
    PRIMARY KEY (run_id, second)
);

-- The run's numbers over its steady seconds: from (all workers started + warm-up) to (all workers
-- started + duration). partial = the run did not COMPLETE. Written when the run ends; recomputed if a
-- second changes afterwards.
CREATE TABLE run_summary (
    run_id       bigint           PRIMARY KEY REFERENCES runs (id),
    window_from  timestamptz      NOT NULL,
    window_to    timestamptz      NOT NULL CHECK (window_to >= window_from),
    seconds      integer          NOT NULL CHECK (seconds >= 1),
    warmup_left_out boolean       NOT NULL,
    reqs         bigint           NOT NULL CHECK (reqs >= 0),
    failed       bigint           NOT NULL CHECK (failed >= 0),
    rps          double precision NOT NULL CHECK (rps >= 0),
    error_rate   double precision NOT NULL CHECK (error_rate BETWEEN 0 AND 1),
    p50          double precision,
    p95          double precision,
    p99          double precision,
    mean         double precision,
    max          double precision,
    digest       bytea            NOT NULL CHECK (octet_length(digest) BETWEEN 1 AND 1048576),
    partial      boolean          NOT NULL,
    -- Worker-seconds (metric_points rows) of the run when it was computed; more rows later = recompute
    points       integer          NOT NULL CHECK (points >= 1),
    computed_at  timestamptz      NOT NULL
);

-- Same rule as V3/V4 for the warm-up: a whole number of seconds from 0 to 600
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
            WHEN 'warmup_sec' THEN
                CASE WHEN value ~ '^[0-9]{1,3}$' THEN value::integer BETWEEN 0 AND 600 ELSE false END
            ELSE true
        END);
