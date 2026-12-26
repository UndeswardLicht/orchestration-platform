-- What k6 logged as errors during a run (T-15, testing recommendation R-2): the script line and the message, which
-- the exit code in runs.failure_reason does not tell ("exit code 107: the script threw an error").
--
-- A column of its own, not part of failure_reason: a COMPLETED run has errors too (k6 ends normally when the script
-- throws in its iterations, and runs_failure_reason_ck forbids a reason there), and the VIEWER's masking of URLs
-- applies to k6's text only (author decisions of 26 Dec 2026). One text per run, not per segment: every segment runs
-- the same script. The worker sends at most 10 different messages, 4000 characters.
--
-- No grant needed: the application role's rights on runs (V10) are on the table, so they include new columns.

ALTER TABLE runs
    ADD COLUMN k6_errors varchar(4000),
    -- "No errors" has one form: NULL
    ADD CONSTRAINT runs_k6_errors_ck CHECK (btrim(k6_errors, E' \n\t') <> '');
