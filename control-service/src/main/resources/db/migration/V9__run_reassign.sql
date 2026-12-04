-- Reassign the work of a lost worker (US-07). The segment keeps its row: a reissue moves it to another
-- worker with attempt + 1, and the attempt it leaves behind is kept in run_segment_attempts. A segment
-- whose worker was lost too close to the planned end to reissue it ends LOST.

-- The run lost a worker during its course: a segment was reissued or ended LOST
ALTER TABLE runs ADD COLUMN reassigned boolean NOT NULL DEFAULT false;

ALTER TABLE run_segments DROP CONSTRAINT run_segments_status_check;
ALTER TABLE run_segments ADD CONSTRAINT run_segments_status_check
    CHECK (status IN ('ASSIGNED', 'RUNNING', 'FINISHED', 'FAILED', 'CANCELLED', 'LOST'));

ALTER TABLE run_segments DROP CONSTRAINT run_segments_finished_ck;
ALTER TABLE run_segments ADD CONSTRAINT run_segments_finished_ck
    CHECK ((status IN ('FINISHED', 'FAILED', 'CANCELLED', 'LOST')) = (finished_at IS NOT NULL));

-- Earlier attempts of a segment, one row per attempt that was taken away from its worker. The current
-- attempt stays in run_segments.
CREATE TABLE run_segment_attempts (
    run_segment_id bigint      NOT NULL REFERENCES run_segments (id),
    attempt        integer     NOT NULL CHECK (attempt >= 1),
    worker_id      bigint      NOT NULL REFERENCES workers (id),
    assigned_at    timestamptz NOT NULL,
    started_at     timestamptz,
    ended_at       timestamptz NOT NULL,
    -- LOST: no heartbeat; OFFLINE: the worker shut down; RESTARTED: the worker came back idle
    ended_because  varchar(16) NOT NULL CHECK (ended_because IN ('LOST', 'OFFLINE', 'RESTARTED')),
    PRIMARY KEY (run_segment_id, attempt),
    CONSTRAINT run_segment_attempts_order_ck CHECK (
        ended_at >= assigned_at AND (started_at IS NULL OR started_at BETWEEN assigned_at AND ended_at))
);

-- One index on every foreign key column (V1 convention); run_segment_id leads the primary key
CREATE INDEX run_segment_attempts_worker_idx ON run_segment_attempts (worker_id);

-- How many seconds of the summary window were left out because a worker was missing (US-07, D8)
ALTER TABLE run_summary ADD COLUMN gap_seconds integer NOT NULL DEFAULT 0 CHECK (gap_seconds >= 0);
