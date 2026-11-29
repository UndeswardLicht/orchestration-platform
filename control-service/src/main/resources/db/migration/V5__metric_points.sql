-- Per-second metrics of each worker (T-05). One row per segment attempt and UTC second: a t-digest of
-- http_req_duration (ms) and counters. Kept per worker, so cluster values and run summaries can be
-- recomputed by merging digests (US-10); percentiles are never averaged.
--
-- second is the whole UTC second the samples belong to, from k6's own timestamps on the worker. All
-- workers use the same clock axis, so their rows for one second describe the same moment.
CREATE TABLE metric_points (
    run_segment_id bigint      NOT NULL REFERENCES run_segments (id),
    attempt        integer     NOT NULL CHECK (attempt >= 1),
    second         timestamptz NOT NULL CHECK (second = date_trunc('second', second)),
    -- Same as the segment's run; repeated so a run's seconds are read without a join (US-09, US-10)
    run_id         bigint      NOT NULL REFERENCES runs (id),
    -- DigestCodec bytes (t-digest asSmallBytes); an empty digest when no request ended in this second
    digest         bytea       NOT NULL CHECK (octet_length(digest) BETWEEN 1 AND 65536),
    reqs           bigint      NOT NULL CHECK (reqs >= 0),
    failed         bigint      NOT NULL CHECK (failed >= 0),
    vus            integer     NOT NULL CHECK (vus >= 0),
    received_at    timestamptz NOT NULL DEFAULT now(),
    -- A resent batch writes the same keys again; the first copy is kept
    PRIMARY KEY (run_segment_id, attempt, second)
);

-- Cluster values of a run, second by second
CREATE INDEX metric_points_run_second_idx ON metric_points (run_id, second);
