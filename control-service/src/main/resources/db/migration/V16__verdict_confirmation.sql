-- Confirmation before FAIL (US-14): a rule with confirm_runs = N fails a run only when it was broken on N runs
-- in a row (this run and the compared runs right before it, against the same baseline); before that the run's
-- result for the rule is WARN. rules.confirm_runs (1 to 5) exists since V14. A rule result now keeps, like the
-- rest of its copy of the rule, how many runs the rule needed then and on how many in a row it was broken, so
-- the run page can say "broken on 1 of 2 runs" and history never changes when the rule does (decisions of
-- 13 Dec: runs that were not compared are skipped, an edited rule starts counting again, no min_samples).

ALTER TABLE verdict_rule_results
    ADD COLUMN confirm_runs smallint NOT NULL DEFAULT 1,
    -- 0 when the run kept the rule; otherwise 1 .. confirm_runs (counting stops at what the decision needs)
    ADD COLUMN in_a_row     smallint NOT NULL DEFAULT 0;

-- The results stored before this version: every rule needed one run, and a broken one was broken on this run.
-- The table is insert-only (V15); its owner lifts the guard for this one-time fill only.
ALTER TABLE verdict_rule_results DISABLE TRIGGER verdict_rule_results_insert_only;
UPDATE verdict_rule_results SET in_a_row = 1 WHERE status <> 'PASS';
ALTER TABLE verdict_rule_results ENABLE TRIGGER verdict_rule_results_insert_only;

-- From now on the application writes both values
ALTER TABLE verdict_rule_results
    ALTER COLUMN confirm_runs DROP DEFAULT,
    ALTER COLUMN in_a_row DROP DEFAULT;

ALTER TABLE verdict_rule_results
    ADD CONSTRAINT verdict_rule_results_confirm_runs_ck CHECK (confirm_runs BETWEEN 1 AND 5),
    -- PASS: kept, so no streak; WARN: broken on fewer runs than needed; FAIL: broken on all of them (so in_a_row is
    -- always 0 .. confirm_runs)
    ADD CONSTRAINT verdict_rule_results_confirmation_ck CHECK (CASE status
        WHEN 'PASS' THEN in_a_row = 0
        WHEN 'WARN' THEN in_a_row BETWEEN 1 AND confirm_runs - 1
        ELSE in_a_row = confirm_runs END);

-- The verdict follows its rule results: FAIL if a rule failed, else WARN if one warned, else PASS (US-14). Checked
-- when the transaction commits, as the verdict row is written before its results.
CREATE FUNCTION check_verdict_rule_statuses() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    stored   varchar;
    expected varchar;
BEGIN
    SELECT v.verdict,
           CASE WHEN bool_or(vr.status = 'FAIL') THEN 'FAIL'
                WHEN bool_or(vr.status = 'WARN') THEN 'WARN'
                ELSE 'PASS' END
      INTO stored, expected
      FROM verdicts v
      JOIN verdict_rule_results vr ON vr.run_id = v.run_id
     WHERE v.run_id = NEW.run_id
     GROUP BY v.verdict;
    IF stored IS DISTINCT FROM expected THEN
        RAISE EXCEPTION 'the verdict of run % is %, but its rule results give %', NEW.run_id, stored, expected
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER verdict_rule_results_statuses_check
    AFTER INSERT ON verdict_rule_results
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW EXECUTE FUNCTION check_verdict_rule_statuses();

-- Privileges: unchanged. The table-level grants of V15 (ltp_app_write: SELECT, INSERT; ltp_app_read: SELECT)
-- cover the new columns; still no UPDATE or DELETE.
