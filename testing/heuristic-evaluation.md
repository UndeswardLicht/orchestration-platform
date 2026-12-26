# Heuristic evaluation of the web UI

An expert review of the web UI against Nielsen's 10 usability heuristics. It is the qualitative usability check
of this criterion. NFR-07 (5+ users, SUS ≥ 70) needs real test users and is planned for Sprint 6; see
[strategy.md §3](strategy.md#3-scope).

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

## What works well (keep it)

| Heuristic | Strength | Evidence |
|---|---|---|
| H1 | The run status changes on its own (QUEUED → RUNNING → COMPLETED) with a hint for each state. Heartbeats say "2 s ago" | [TC-15-running.png](manual/evidence/cycle-1/TC-15-running.png), [TC-12-workers.png](manual/evidence/cycle-1/TC-12-workers.png) |
| H3 User control and freedom | Leaving the editor with changes asks first; a cancel asks for confirmation; the audit log has *Clear filters* | [TC-11-guard.png](manual/evidence/cycle-1/TC-11-guard.png) |
| H5 | *Save* is disabled while nothing changed; limits and free workers are shown before you type; a double click starts one run | [TC-10-unchanged.png](manual/evidence/cycle-1/TC-10-unchanged.png), ES-01 P1 |
| H9 | Refusals say what is wrong and what to do: "Host 'example.com' may not be load-tested. Allowed for now: demo-target. An administrator can add hosts …"; "5 workers were requested, but only 4 are free … Start more workers or ask for fewer." | [TC-19-1.png](manual/evidence/cycle-1/TC-19-1.png), [TC-20-5-workers.png](manual/evidence/cycle-1/TC-20-5-workers.png) |
| H2 | Percentile tiles say what they mean ("95 % of requests were faster"); the results note says percentiles come from merged measurements, not averages | [TC-16-results.png](manual/evidence/cycle-1/TC-16-results.png) |
| H7 Flexibility | *Start run* on a scenario pre-fills the form; deep links survive sign-in; the same actions exist as an API | [TC-05-after-sign-in.png](manual/evidence/cycle-1/TC-05-after-sign-in.png) |
| H4 / adaptivity | At 360 px: burger menu, tables become cards, no horizontal scrolling (NFR-08) | [TC-27-menu.png](manual/evidence/cycle-1/TC-27-menu.png), [TC-27-run.png](manual/evidence/cycle-1/TC-27-run.png) |

## Limits of this evaluation
One evaluator, who also knows the code: this person may miss problems that a new user would hit. So the
SUS study with 5+ real users (NFR-07) is still needed, and is planned. Accessibility is only partly covered
here. The Playwright e2e suite runs axe-core on the main pages (`web/e2e`), but there was no screen-reader
walk-through.
