# Exploratory session ES-03 — the Control Service restarts at a bad moment

Session-based exploratory testing (charter, timebox, notes, findings, debrief), like [ES-01](session-01.md) and
[ES-02](session-02.md). Both ended with the same open question: what happens to a run when the Control Service restarts?
Every deployment of the public host restarts it.

| | |
|---|---|
| **Charter** | *Explore* running, queued, ending and cancelled runs, the pages that show them, the quality gate, baselines and rules *with* restarts, a slow restart and a kill of the Control Service, gate calls at odd moments, and baseline and rule changes while a run goes, *to discover* lost or wrong results, load that runs twice, wrong verdicts, and messages that mislead. |
| **Timebox** | 45 min. Used: about 45 min on 2026-12-31 (CET): reading how the code handles an outage ~10 min, probes 19:20–19:40, notes ~15 min |
| **Tester** | Claude (AI assistant). Each idea is a small probe; they are kept in [session-03-probes.mjs](session-03-probes.mjs), so the session can be repeated. Raw results: [evidence/session-03/probes.json](evidence/session-03/probes.json) (times in UTC). |
| **Build / environment** | The build of cycle 3 (commit `6970131`), a fresh QA stack with 4 workers and the demo data. Only the container of the Control Service was restarted: the database of this stack is in memory. |
| **Heuristics used** | *Interrupt* (stop, slow restart, kill), *Change the ground* (rules and baseline during a run), *Follow the data* (from the worker's buffer to the verdict), *Goldilocks* (short and long outages), *Never and always* (a gate never passes without a full check) |

## Session notes (timeline)

"Away" = from the stop until the service answers again. Runs have a constant rate of 20 requests/s on 2 workers.

| Time | Idea / probe | What happened | Follow-up |
|---|---|---|---|
| 19:20 | **R0** restart with nothing running | away 10.5 s; all workers ONLINE again; the session is gone (200 → 401) | O-1 |
| 19:20 | **R3**, first try: k6 of a 20 s run ends while the service is away for 36 s | COMPLETED, no message at all; the workers logged "8 second(s) of metrics could not be delivered and are lost"; the results cover **2 s** instead of about 9 | **DEF-17**; repeat with a baseline |
| 19:23 | **G1** gate right after the start, while RUNNING, while CANCELLING, right at the end; wrong ids | PENDING with the state each time, then PASS 0.7 s after the end; a cancelled run gives ERROR; 404 or 400 for wrong ids | ✔ |
| 19:23 | **B1** another baseline while a run goes; the running run itself as baseline | the verdict uses the baseline at the end and names it; the running run is refused (409) | ✔ |
| 19:23 | **B3** set the baseline and change a rule 448 times each while a run ends | every call 200, no error in the log, one verdict; the baseline history has one entry | ✔ |
| 19:24 | **R1** restart in a 60 s run, run page and live overview open | the run COMPLETED with all 49 s: the workers kept the seconds and sent them later. The run page replaced everything with "Could not load the run (HTTP 502)" after 3 s ([shot](evidence/session-03/R1-run-page-while-down.png)); the live overview kept its last values with a warning ([shot](evidence/session-03/R1-live-while-down.png)). Both then went to the sign-in page | **DEF-18**, O-1 |
| 19:25 | **R2** away 39 s in a 90 s run | COMPLETED with all 79 s | ✔ |
| 19:27 | **R3** again, now with a baseline; away 35 s | results over **2 s**, verdict **PASS**. The page says that both workers "were lost"; none was ([shot](evidence/session-03/R3-run-page.png)) | **DEF-17** |
| 19:29 | **R5** restart right after *Start run* | the run waits as QUEUED, then runs and COMPLETED | ✔ |
| 19:30 | **R6** cancel and restart in the same second | CANCELLED when the service is back, with an honest note that the stop was not confirmed in time; the workers stopped k6 at once | ✔ |
| 19:30 | **R7** `ltp-gate.sh` waits for a run during a restart (away 16 s) | two calls answered 502, "trying again", then the result; exit 0 | ✔, O-2 |
| 19:31 | **R8** `docker kill` in a 60 s run | COMPLETED, 48 s of results | ✔ |
| 19:32 | **B2** change one rule and delete the other during a run; then delete all rules | the verdict uses the rules at the end; the last rule cannot be deleted (409, with the reason) | ✔ |
| 19:34 | **R4** kill in the half second between COMPLETED and the verdict | the verdict is stored after the restart: PASS | ✔ |
| 19:35 | **R9** four restarts of about 20 s in one 170 s run: is a busy worker taken for lost and its load started twice? | no: never more than 2 k6 containers, no segment moved, 159 s of results. Idle workers did show LOST for a moment | O-3 |
| 19:38 | **R10** an ordinary restart (away 14–15 s) that begins 4 s before the end, three times | **3 of 3**: 5 to 7 s lost per worker, results over 4, 5 and 4 s instead of 9, verdict PASS, no message | **DEF-17** confirmed |

R4 missed its moment at the first try (the verdict was already stored), and B2 and B3 first used rules that the API refused;
the probes were corrected and repeated. The table shows the repeats.

## Findings

| ID | Finding | Kind | Severity | What happens next |
|---|---|---|---|---|
| [DEF-17](../execution/defects.md#def-17) | When k6 ends while the Control Service is away for more than about 7 s, the last seconds are lost without a message, and the verdict is made from the rest | defect | Medium | fixed on 1 Jan 2027; retest: [cycle 3](../execution/cycle-3.md#defects) |
| [DEF-18](../execution/defects.md#def-18) | The run page throws away the results it shows as soon as one read fails | defect | Low | fixed on 1 Jan 2027, retested with R1 |
| O-1 | A restart signs everybody out: sessions are kept in memory. API tokens go on working. The guide [authentication.md](../../api-docs/guides/authentication.md) does not say so | observation | — | done, 1 Jan 2027 |
| O-2 | `ltp-gate.sh` gives up after 5 failed calls in a row, about 20 s with its default of 5 s. A restart took 10 to 20 s, so a slower one fails the build (exit 2) | observation | — | [known issue](../../KNOWN_ISSUES.md) |
| O-3 | After an outage of more than 13 s, the first check marks workers as LOST before they could send a heartbeat. They are back within about 2 s. In 8 restarts under load this never touched a busy worker of a running run, but the code does not rule it out | observation | — | closed with the fix of DEF-17: no worker is marked LOST in the first 13 s after a start |

## What worked well (no issue found)

Runs in progress survive a restart, a 39 s outage and a kill: the workers go on, keep the seconds and send them later. A queued
run starts, a cancelled run ends, and a missing verdict is made up for. No load ran twice. The gate said PENDING until there
was a verdict. Rules and baselines could not be changed into a gate without a check.

## Debrief

- **Coverage of the charter:** all ideas tried. Not tried: a restart of the database (it is in memory here), a full deployment
  that also replaces the workers, and a cut network between a worker and the Control Service.
- **Value:** 2 defects that the 48 scripted cases did not find. DEF-17 matters most: a quality gate can pass on a part of the
  data. It needs an outage in a run's last seconds, so it is rare, but nobody would notice it.
- **Next session idea:** a deployment of the whole stack while a run goes.
