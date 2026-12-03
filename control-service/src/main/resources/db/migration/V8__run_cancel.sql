-- Cancel a run (US-04). A cancelled run is CANCELLING until every worker has confirmed that its k6
-- container is gone (or did not confirm within the timeout), then CANCELLED. Its segments keep their
-- status (ASSIGNED, RUNNING) until their worker confirms, so the worker counts as busy and gets no new
-- run while its container is still being stopped; then they are CANCELLED.

ALTER TABLE runs DROP CONSTRAINT runs_status_check;
ALTER TABLE runs ADD CONSTRAINT runs_status_check
    CHECK (status IN ('QUEUED', 'RUNNING', 'CANCELLING', 'COMPLETED', 'FAILED', 'CANCELLED'));

ALTER TABLE runs
    -- Who pressed Cancel, and when; set together, once, for CANCELLING and CANCELLED runs only
    ADD COLUMN cancelled_by        bigint REFERENCES users (id),
    ADD COLUMN cancel_requested_at timestamptz,
    ADD CONSTRAINT runs_cancel_ck CHECK (
        (cancelled_by IS NULL) = (cancel_requested_at IS NULL)
        AND (status IN ('CANCELLING', 'CANCELLED')) = (cancel_requested_at IS NOT NULL));

-- A FAILED run always says why. A CANCELLED run may say which workers did not confirm the stop. No
-- other status has a reason.
ALTER TABLE runs DROP CONSTRAINT runs_failure_reason_ck;
ALTER TABLE runs ADD CONSTRAINT runs_failure_reason_ck CHECK (
    (status = 'FAILED' AND failure_reason IS NOT NULL)
    OR status = 'CANCELLED'
    OR (status <> 'FAILED' AND failure_reason IS NULL));

-- A run may be cancelled before every worker started k6
ALTER TABLE runs DROP CONSTRAINT runs_started_ck;
ALTER TABLE runs ADD CONSTRAINT runs_started_ck
    CHECK (status IN ('QUEUED', 'FAILED', 'CANCELLING', 'CANCELLED') OR started_at IS NOT NULL);

ALTER TABLE runs DROP CONSTRAINT runs_finished_ck;
ALTER TABLE runs ADD CONSTRAINT runs_finished_ck
    CHECK ((status IN ('COMPLETED', 'FAILED', 'CANCELLED')) = (finished_at IS NOT NULL));

ALTER TABLE run_segments DROP CONSTRAINT run_segments_status_check;
ALTER TABLE run_segments ADD CONSTRAINT run_segments_status_check
    CHECK (status IN ('ASSIGNED', 'RUNNING', 'FINISHED', 'FAILED', 'CANCELLED'));

ALTER TABLE run_segments DROP CONSTRAINT run_segments_finished_ck;
ALTER TABLE run_segments ADD CONSTRAINT run_segments_finished_ck
    CHECK ((status IN ('FINISHED', 'FAILED', 'CANCELLED')) = (finished_at IS NOT NULL));

-- One index on every foreign key column (V1 convention)
CREATE INDEX runs_cancelled_by_idx ON runs (cancelled_by);
-- The watchdog looks for cancels that were not confirmed in time
CREATE INDEX runs_cancelling_idx ON runs (cancel_requested_at) WHERE status = 'CANCELLING';
