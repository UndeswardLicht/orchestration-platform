# Exploratory session ES-01 — starting and watching runs under unusual use

Session-based exploratory testing (charter, timebox, notes, findings, debrief). Scripted cases check what we
expected. This session looks for what we did not expect, where the risk analysis says the harm is
greatest: starting runs (R1 wrong load, R4 misuse) and reading their outcome (R2 wrong results).

| | |
|---|---|
| **Charter** | *Explore* the run launch (form and API) and the run page *with* double submits, target URLs built to get round the allow-list, scripts that are broken or call other hosts, parallel edits and cancels, and odd names, *to discover* runs that start when they should not, outcomes that mislead, and messages that do not help. |
| **Timebox** | 45 min (one short session). Used: about 40 min, 16:39–17:20 on 2026-12-05 |
| **Tester** | Claude (AI assistant). Each idea was tried as a small probe in a real browser or against the API; the probes are kept in [session-01-probes.mjs](session-01-probes.mjs), so the session can be repeated. |
| **Build / environment** | cycle-1 build (`4996212`), QA stack with 4 workers, as in [cycle-1.md](../execution/cycle-1.md) |
| **Heuristics used** | *Goldilocks* (too little, too much, just right), *Interrupt / repeat* (double click, two cancels), *Follow the data* (from the form to the k6 output), *Never and always* (a run never starts against a host that is not allowed), *CRUD in parallel* |
| **Split** | setting up ~10 % · testing and bug investigation ~70 % · writing notes ~20 % |

## Session notes (timeline)

| Time | Idea / probe | What happened | Follow-up |
|---|---|---|---|
| 16:39 | Open `/runs/new` with a wrong `?scenario=` value, then *Start run* | "Must not be null." under *Scenario*; with `?scenario=99999`: "No scenario with id 99999" | **DEF-04** written up |
| 16:41 | 3 VUs on 4 workers, press *Start run* this time | refused "At least 4, one per worker." — so TC-14's failure is a preview problem only | DEF-03 lowered to Low |
| 16:45 | **P1** double click on *Start run* | one run (#14), not two | ✔ no issue |
| 16:45 | **P2** 12 target URLs that try to trick the allow-list: user-info `demo-target@example.com`, fragment `example.com#@demo-target`, sub-domain `demo-target.example.com`, host in the query, `127.0.0.1`, `localhost`, `[::1]`, cloud metadata `169.254.169.254`, the Control Service `control:8080`, `../` in the path, spaces around, `HTTP://` | the 9 that point to another host are all refused (400). The 3 that point to `demo-target` are accepted (#15–17); the path and the spaces do not change the host | ✔ the check parses the host properly |
| 16:45 | **P3** the script ignores `BASE_URL` and calls `https://host.docker.internal:18543` (another host, our own machine) | the run is accepted and COMPLETED; k6 sent **745 requests to that host** (all failed only because the port listens on 127.0.0.1). The k6 network `ltp-qa-k6` is not `internal`, so nothing stops a script from reaching any host | **DEF-07** (security) |
| 16:46 | look at the page of run #18 (P3) | green COMPLETED, **p95 0 ms**, error rate 100 %. At a glance it looks like a fast, good run | **DEF-08** |
| 16:46 | **P6** a scenario named `<img src=x onerror=…>` with `<script>` as description | shown as text, no script ran, the page title stayed "LTP" | ✔ React escapes |
| 16:46 | **P6** names of 300 and 200 characters | 300 refused by the API with the raw text "size must be between 0 and 200"; 200 accepted, no horizontal overflow at 360 px ([shot](evidence/session-01/P6-names-360.png)) | note O-1 |
| 16:46 | **P7** two cancels of the same run at the same moment | both 202, run CANCELLED once | ✔ idempotent |
| 16:46 | **P8** page of FAILED run #7 | shows "The run failed" and the reason in plain words ([shot](evidence/session-01/P8-failed-run.png)) | ✔ |
| 16:46 | **P9** all 4 workers in a run, then start another | the first run (#21) **FAILED at the start: DEF-01 again**, so the workers were free and the second start was accepted. Inconclusive | repeat |
| 16:46 | **P4** a script with a syntax error (`http.get(` without its end) | saved as a scenario without complaint; the run (#19) failed — **DEF-01 again**, not because of the script | repeat |
| 16:47 | repeat **P4** (a helper now starts once more if DEF-01 strikes; it struck again: #23) | run #24 FAILED: "k6 … ended with exit code 107: the script threw an error". Neither the line nor k6's message is shown ([shot](evidence/session-01/P4-syntax-error.png)) | improvement I-1 |
| 16:47 | **P5** two sessions save the same scenario from version 1 at once | one gets version 2, the other 409: "Your changes are based on version 1, but version 2 is the latest. Load it and apply your changes again." | ✔ optimistic locking works |
| 16:47 | repeat **P9** | the second start: 409 "1 worker was requested, but only 0 are free …"; the launch page says "0 free now" | ✔ |
| 16:49 | count DEF-01 | runs #7, #10, #19, #21, #23: **5 of 24 runs (21 %)** in this build, on 2 different workers | DEF-01 severity confirmed High |

## Findings

| ID | Finding | Kind | Severity | What happens next |
|---|---|---|---|---|
| DEF-01 | Same defect as in cycle 1, now seen 5 times in 24 runs and on 2 workers | defect (known) | High | fixed; retest in cycle 2 |
| DEF-04 | "Must not be null." after a broken link | defect | Low | fixed |
| [DEF-07](../execution/defects.md#def-07) | A script can send load to any host: only the *Target URL* field is checked | defect, security | High | **deferred** to Sprint 3 with US-21 (see below) |
| [DEF-08](../execution/defects.md#def-08) | A run in which every request failed looks like a good run (green, p95 0 ms) | defect, usability | Medium | fixed: warning on the run page |
| O-1 | The API passes Bean Validation texts through ("size must be between 0 and 200"). The web form stops these values earlier, so only API clients see them | observation | — | recommendation in [report.md](../report.md#8-conclusions-and-recommendations) |
| I-1 | A script error gives only "exit code 107: the script threw an error"; the user must run k6 locally to find the line | improvement | — | recommendation: show the last lines of k6's error output with the reason |

**Why DEF-07 is not fixed in this cycle.** The requirements already name this gap (project overview §10.2,
"ownership check vs. script content") and leave the design decision to Sprint 3. The two options are an
egress proxy with an allow-list for the k6 network, or checking the hosts in k6's output and aborting the
run. Both are bigger than a defect fix. Until then the risk is lowered by the deployment: only signed-in
developers can start runs, every start is in the audit log, and the per-run rate and duration limits also
apply to such a script. The test strategy records it as an accepted, known risk ([strategy.md §5](../strategy.md#5-risk-analysis-and-priorities), R4).

## What worked well (no issue found)
Double submit, 9 kinds of allow-list tricks, parallel saves, parallel cancels, markup in names, long names at
360 px, the "no free workers" refusal, and the explanation of a failed run.

## Debrief
- **Coverage of the charter:** all ideas tried. Not tried for lack of time: very large scripts in the editor (the
  API boundary of 1 MB is covered by Postman folder 4), runs longer than 10 min, and a dropped network
  between the browser and the server.
- **Value of the session:** 2 new defects (one of them a security gap) and 1 improvement that the 28 scripted
  cases did not find. DEF-01 was reproduced 3 more times, which raised its priority.
- **Next session idea (ES-02):** after US-21, try to get round target verification. Also the upgrade path:
  what a running run does when the Control Service restarts.
