# Heuristic evaluation of the web UI

An expert review of the web UI against Nielsen's 10 usability heuristics. It is the project's only usability check:
there is no study with real users ([strategy.md §3](strategy.md#3-scope)).

| | |
|---|---|
| **Build** | cycle-1 build (`4996212`) in the QA stack; screenshots from cycle 1 and session ES-01 |
| **Evaluator** | Claude (AI assistant), one evaluator. Nielsen advises 3–5 evaluators, who together find about 75 % of the problems. One evaluator finds fewer, so this list is a lower bound. |
| **Tasks walked through** | T1 sign in and create a scenario · T2 change the script and save a version · T3 start a run on 4 workers and read the results · T4 cancel a run · T5 find out why a run failed · T6 as admin, change a limit and find it in the audit log · T7 do T3 on a phone (360 px) |
| **Severity scale** | Nielsen's: 0 not a problem · 1 cosmetic · 2 minor · 3 major (fix soon) · 4 catastrophe (fix before release) |

## Findings

| ID | Heuristic | Where | Problem | Sev. | Evidence | Action |
|---|---|---|---|---|---|---|
| HE-01 | H1 Visibility of system status | Run page | A run in which every request failed shows a green COMPLETED badge and p95 0 ms | 3 | [P3-other-host.png](exploratory/evidence/session-01/P3-other-host.png) | DEF-08, fixed |
| HE-02 | H9 Help users recognise, diagnose and recover from errors | Run page | DEF-01's reason shows a Java class name: "Cannot start k6: org.apache.hc.core5.http.NoHttpResponseException: socket-proxy:2375 failed to respond". The user cannot tell if they can retry | 2 | [P8-failed-run.png](exploratory/evidence/session-01/P8-failed-run.png) | the cause is fixed (DEF-01). R-3 fixed in Sprint 5 (T-15): reasons in plain words, with what to do next |
| HE-03 | H9 | Run page | A script error gives only "exit code 107: the script threw an error", not the line or k6's message | 3 | [P4-syntax-error.png](exploratory/evidence/session-01/P4-syntax-error.png) | R-2 / I-1 fixed in Sprint 5 (T-15): k6's message and the script line are on the run page |
| HE-04 | H9 | Launch page | "Must not be null." under *Scenario* | 2 | [DEF-04-must-not-be-null.png](manual/evidence/cycle-1/DEF-04-must-not-be-null.png) | DEF-04, fixed |
| HE-05 | H5 Error prevention | Launch page | Duration 0 is silently changed to 1 and the run starts | 3 | [TC-17-0.png](manual/evidence/cycle-1/TC-17-0.png) | DEF-02, fixed |
| HE-06 | H5 / H1 | Launch page | 3 VUs on 4 workers: the preview says "0–1 VUs" instead of warning; the error comes only after *Start run* | 2 | [TC-14-3-vus.png](manual/evidence/cycle-1/TC-14-3-vus.png) | DEF-03, fixed |
| HE-07 | H2 Match between system and the real world | Workers, run page | Workers are named by container ids (`4cddda36941e`). An operator cannot tell which machine it is | 2 | [TC-12-workers.png](manual/evidence/cycle-1/TC-12-workers.png) | recommendation R-4: `LTP_WORKER_NAME` (default: the host name) |
| HE-08 | H2 | Run page | The segment column shows k6 notation (`0:1/4`, `1/4:2/4`) | 1 | [TC-16-results.png](manual/evidence/cycle-1/TC-16-results.png) | keep it (the k6 term is useful to experts). The *Load* column already says it in words |
| HE-09 | H8 Aesthetic and minimalist design | Audit log | "Limits changed" lists every field, also unchanged ones (`maxDurationSec 1800->1800`). The real change is hard to find | 2 | [TC-26-limits.changed.png](manual/evidence/cycle-1/TC-26-limits.changed.png) | fixed: unchanged fields are left out |
| HE-10 | H4 Consistency and standards | Audit log | At 1 280 px the *Who* column breaks the login in the middle ("admi / n") | 1 | [TC-26-limits.changed.png](manual/evidence/cycle-1/TC-26-limits.changed.png) | fixed: the login does not wrap |
| HE-11 | H4 | Launch page, run page | "1 VUs" | 1 | TC-20 observation, [P4-syntax-error.png](exploratory/evidence/session-01/P4-syntax-error.png) ("1 (1 VUs each)") | DEF-05, fixed |
| HE-12 | H2 | Run page, results | "Over 18 s" for a 30-second run: the warm-up and the tail are left out. The text under the tiles explains it, but *Requests* (697) then differs from the workers' "Reported" (1 192) | 1 | [TC-16-results.png](manual/evidence/cycle-1/TC-16-results.png) | keep (a US-10 rule). The shaded chart areas show the left-out seconds |
| HE-13 | H6 Recognition rather than recall | Audit log | The *User* filter needs the exact login. The login in each row is a link that sets the filter, which helps | 1 | [TC-26-run.refused.png](manual/evidence/cycle-1/TC-26-run.refused.png) | keep |
| HE-14 | H10 Help and documentation | all | No link to help or the API docs in the UI. Field descriptions in the form answer most questions | 1 | — | recommendation R-5 |

**Summary by severity:** 0 × 4 (catastrophe) · 4 × 3 (major: HE-01, 03, 05 and DEF-01's cause behind HE-02) ·
5 × 2 · 5 × 1. Of these, 8 are fixed for cycle 2. HE-03 and HE-07 needed changes in the worker, so they were
recommendations; HE-03 was fixed in Sprint 5 (T-15). HE-08, 12 and 13 were judged and left as they are.

## Cycle 2: check of the fixes and new findings

On the cycle-2 build ([cycle-2.md](execution/cycle-2.md)) the fixed findings were looked at again: HE-01 (warning
for failed requests, [DEF-08-retest.png](execution/cycle-2/DEF-08-retest.png)), HE-04, HE-05, HE-06 (warning in the
preview, [TC-14-3-vus.png](manual/evidence/cycle-2/TC-14-3-vus.png)), HE-09 (only the changed limit,
[TC-26-limits.changed.png](manual/evidence/cycle-2/TC-26-limits.changed.png)), HE-11 ("1 VU"). All resolved.

HE-10 was fixed twice. The first fix (the *Who* cell does not wrap) made the audit page scroll sideways at 1 280 px
when a login is very long: the e2e check "has no horizontal scrolling" failed on the long login of its test data.
The second fix gives the cell a minimum width of 12 characters, so short logins stay whole and long ones wrap
([HE-10-retest.png](execution/cycle-2/HE-10-retest.png)).

| ID | Heuristic | Where | Problem | Sev. | Evidence | Action |
|---|---|---|---|---|---|---|
| HE-15 | H4 Consistency and standards | Audit log | Most actions have a label ("Run started", "Limits changed"), but *run.cancelled* and *run.reassigned* show their raw keys | 1 | [HE-10-retest.png](execution/cycle-2/HE-10-retest.png) | recommendation R-5; **fixed** after the Sprint 3 exit demo (by then 10 actions had no label): every action has one, and `web/src/audit/labels.test.ts` fails when the Control Service writes an action without one |
| HE-16 | H1 / H4 | Run list, workers, segments | A badge was cut to "CANCE…", "v", "LOS…" when a long cell took the width | 2 | [DEF-10-cut-status.png](execution/cycle-2/DEF-10-cut-status.png) | DEF-10, fixed |

## Cycle 3: the screens since 5 December

The second evaluation, on 31 December 2026, with the same method, severity scale and evaluator. It covers the screens that did not
exist in cycle 1.

| | |
|---|---|
| **Build** | the build of cycle 3 (`6970131`) in the QA stack with demo data; screenshots of cycle 3, session ES-03 and [heuristic-walk-2.mjs](heuristic-walk-2.mjs), at 1 280 and 360 px |
| **Tasks walked through** | T8 add a host and verify it · T9 create an API token for a pipeline · T10 watch a run live, on its page and on the overview · T11 make a run the baseline and change a rule · T12 find out why a run got FAIL · T13 find the failed runs of a scenario and compare one with the baseline · T14 read the p95 trend · T15 find the error in a script from the run page |

| ID | Heuristic | Where | Problem | Sev. | Evidence | Action |
|---|---|---|---|---|---|---|
| HE-17 | H1 Visibility of system status | Run page, *Results* | A run that lost its last seconds shows PASS without a word, or says that workers were lost although none was | 3 | [R3-run-page.png](exploratory/evidence/session-03/R3-run-page.png) | DEF-17, fixed |
| HE-18 | H1 | Run page | A short outage replaces the whole page with "Could not load the run (HTTP 502)" | 2 | [R1-run-page-while-down.png](exploratory/evidence/session-03/R1-run-page-while-down.png) | DEF-18, fixed |
| HE-19 | H1 | Run page, *Now* | In the first 10 s *Requests/s* is far too low: at a constant 50 requests/s it climbs from 0.3 to 50, because the sum is always divided by 10 s. *Results* below shows another number, or "Waiting for the first seconds" while the chart already has four | 2 | [run-first-seconds.png](manual/evidence/heuristics-2/run-first-seconds.png), [TC-35-live.png](manual/evidence/cycle-3/TC-35-live.png) (84.6 and 211.5) | fixed: divided by the seconds there are; the tile names them ("last 4 s") |
| HE-20 | H4 Consistency and standards | Run list, run page, compare | The baseline run shows the badges BASELINE and NO BASELINE side by side: it had none when it ended. That reads as a contradiction | 2 | [TC-35-scenario.png](manual/evidence/cycle-3/TC-35-scenario.png) | fixed: "Not compared" |
| HE-21 | H8 Aesthetic and minimalist design | Run list, run page | The outcome is weaker than the status: a run with the verdict FAIL has a large green COMPLETED and a white badge with a small red dot | 2 | [TC-45-bar.png](manual/evidence/cycle-3/TC-45-bar.png), [TC-43-fail.png](manual/evidence/cycle-3/TC-43-fail.png) | fixed: FAIL and WARN are filled badges |
| HE-22 | H8 | Scenario page | The editor is 480 px high also for a script of 6 lines. The run history, the most used part, starts after 2 screens at 1 280 px and after 3.3 at 360 px | 2 | [scenario.png](manual/evidence/heuristics-2/scenario.png), [scenario-360.png](manual/evidence/heuristics-2/scenario-360.png) | fixed: as high as the script, at most 480 px |
| HE-23 | H10 Help and documentation | API tokens | A new token shows only the header to send. Nothing leads to the ready script for pipelines (`ltp-gate.sh`) or to the API docs (see HE-14) | 2 | [token-new.png](manual/evidence/heuristics-2/token-new.png) | fixed: names `scripts/ltp-gate.sh` and links the API documentation |
| HE-24 | H8 | Run page, chart | The label "Baseline p95 …" lies over the lines; at 360 px it is hard to read | 1 | [TC-40-viewer-360.png](manual/evidence/cycle-3/TC-40-viewer-360.png) | fixed: the value stands above the chart |
| HE-25 | H1 | Targets | "Added demo-target. Publish its token …, then press Verify now" stays after the host is verified | 1 | [TC-29-verified.png](manual/evidence/cycle-3/TC-29-verified.png) | known issue |
| HE-26 | H2 Match between system and the real world | Audit log | Details use technical names and UTC (`expiresAt 2027-03-31T17:10:51.591922Z`, `reason host_unknown`) next to a column in local time. The introduction does not name targets, tokens, baselines and rules | 1 | [TC-33-token-created.png](manual/evidence/cycle-3/TC-33-token-created.png), [TC-29-run-refused.png](manual/evidence/cycle-3/TC-29-run-refused.png) | fixed: introduction complete, times in local time. The technical names stay: they are the names in the API |
| HE-27 | H4 | several | Small differences in writing: the filter offers "CANCELLED" but "Fail"; "1000 requests/s" next to "1 000"; "At most 1 requests/s"; "baseline - 5 %" next to "−5.3 %" | 1 | [TC-44-none.png](manual/evidence/cycle-3/TC-44-none.png), [TC-45-partial.png](manual/evidence/cycle-3/TC-45-partial.png), [TC-25-rps-1.png](manual/evidence/cycle-3/TC-25-rps-1.png) | fixed, except in messages of the API ("1000 requests/s") |
| HE-28 | H4 | Compare | The run page shades the warm-up in its chart; the comparison only mentions it in the text | 1 | [TC-45-compare.png](manual/evidence/cycle-3/TC-45-compare.png) | known issue |
| HE-29 | H8 | Run list at 360 px | On the card of a baseline run the verdict badge covers the edge of the link "Run #69" | 1 | [runs-360.png](manual/evidence/heuristics-2/runs-360.png) | fixed: the badges wrap |
| HE-30 | H8 | Targets | The instructions of every host that is not verified are always open: three such hosts fill about two screens | 1 | [targets.png](manual/evidence/heuristics-2/targets.png), [targets-360.png](manual/evidence/heuristics-2/targets-360.png) | known issue |

**Summary by severity:** 0 × 4 · 1 × 3 (HE-17) · 6 × 2 · 7 × 1. DEF-15, the chart shading in the dark theme, is listed with the
defects only. 11 of the 14 were fixed on 1 January 2027 and looked at again
([screenshots](execution/cycle-3/fixes/)); HE-25, HE-28 and HE-30 are [known issues](../KNOWN_ISSUES.md).

**Checked and not a problem:** the line numbers of the script editor looked shifted on two screenshots at 360 px. That came from
resizing the window for the screenshot; opened at 360 px, every number is at its line ([notes.json](manual/evidence/heuristics-2/notes.json)).

## What works well (keep it)

| Heuristic | Strength | Evidence |
|---|---|---|
| H1 | The run status changes on its own (QUEUED → RUNNING → COMPLETED) with a hint for each state. Heartbeats say "2 s ago" | [TC-15-running.png](manual/evidence/cycle-1/TC-15-running.png), [TC-12-workers.png](manual/evidence/cycle-1/TC-12-workers.png) |
| H3 User control and freedom | Leaving the editor with changes asks first; a cancel asks for confirmation; the audit log has *Clear filters* | [TC-11-guard.png](manual/evidence/cycle-1/TC-11-guard.png) |
| H5 | *Save* is disabled while nothing changed; limits and free workers are shown before you type; a double click starts one run | [TC-10-unchanged.png](manual/evidence/cycle-1/TC-10-unchanged.png), ES-01 P1 |
| H9 | Refusals say what is wrong and what to do: "Host 'example.com' may not be load-tested. Allowed for now: demo-target. An administrator can add hosts …"; "5 workers were requested, but only 4 are free … Start more workers or ask for fewer." | [TC-19-1.png](manual/evidence/cycle-1/TC-19-1.png), [TC-20-5-workers.png](manual/evidence/cycle-1/TC-20-5-workers.png) |
| H2 | Percentile tiles say what they mean ("95 % of requests were faster"); the results note says percentiles come from merged measurements, not averages | [TC-16-results.png](manual/evidence/cycle-1/TC-16-results.png) |
| H1, new screens | The live overview keeps its last values in an outage and says that they are old; a verdict appears without a reload | [R1-live-while-down.png](exploratory/evidence/session-03/R1-live-while-down.png), [TC-15-completed.png](manual/evidence/cycle-3/TC-15-completed.png) |
| H5, new screens | The rule form says in one sentence what later runs must keep; the last rule of a scenario with a baseline cannot be deleted | [TC-37-form.png](manual/evidence/cycle-3/TC-37-form.png), [TC-38-last.png](manual/evidence/cycle-3/TC-38-last.png) |
| H9, new screens | A script error shows k6's message and the line; the comparison says which differences have other causes than the system | [TC-47-load-error.png](manual/evidence/cycle-3/TC-47-load-error.png), [TC-45-partial.png](manual/evidence/cycle-3/TC-45-partial.png) |
| H7 Flexibility | *Start run* on a scenario pre-fills the form; deep links survive sign-in; the same actions exist as an API | [TC-05-after-sign-in.png](manual/evidence/cycle-1/TC-05-after-sign-in.png) |
| H4 / adaptivity | At 360 px: burger menu, tables become cards, no horizontal scrolling (NFR-08) | [TC-27-menu.png](manual/evidence/cycle-1/TC-27-menu.png), [TC-27-run.png](manual/evidence/cycle-1/TC-27-run.png) |

## Limits of this evaluation
One evaluator, who also knows the code: this person may miss problems that a new user would hit. No study with
real users was done, so nothing here says how quickly a new user succeeds. Accessibility is only partly covered
here. The Playwright e2e suite runs axe-core on the main pages (`web/e2e`), but there was no screen-reader
walk-through.
