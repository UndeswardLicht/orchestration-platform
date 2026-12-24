-- Run history (US-18): the runs of one scenario, newest first, optionally of one status or verdict and in a time
-- range, through GET /api/v1/runs?scenarioId=…&verdict=…&from=…&to=…; the run list of all scenarios takes the
-- same filters. A run belongs to its scenario through its version (runs.scenario_version_id), so the history
-- reads every version's runs (author decision of 23 Dec 2026: join scenario_versions, no copy of scenario_id
-- on runs). Only indexes: no new table or column, so no grants, privilege matrix or demo rows change.
--
-- Already there for the other paths: runs (scenario_version_id, created_at DESC) for a scenario's history
-- without a verdict filter (V2), runs (created_at DESC) for the list of all runs (V2), runs (status) (V2).

-- A scenario's runs of one verdict, newest first ("filter by verdict FAIL", the acceptance criterion): one range
-- per version of the scenario, already in created_at order
CREATE INDEX runs_version_verdict_created_idx ON runs (scenario_version_id, verdict, created_at DESC);

-- The runs of all scenarios with one verdict, newest first (the run list's verdict filter)
CREATE INDEX runs_verdict_created_idx ON runs (verdict, created_at DESC);
