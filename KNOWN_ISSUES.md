# Known issues

What is known and not fixed, as of test cycle 3 (1 January 2027). Each entry says what happens, what limits the harm, and what you can do.
How the defects were found: [testing/execution/defects.md](testing/execution/defects.md).

## Protection of other hosts

LTP stops a run whose script calls a host other than its verified target. It checks the address of every request in k6's output, after
the request was sent. So the first requests do reach the other host (measured: stopped after 1.0 s in the median, 2.8 s at most), and three ways
round the check are known:

| | What is not seen |
|---|---|
| Gap 1 | a request with a `name` tag that looks like the target's address |
| Gap 2 | k6's `hosts` option, which sends the target's name to another IP address |
| [DEF-13](testing/execution/defects.md#def-13) (Medium) | a gRPC `connect` without a call: it opens connections, sends no request |

- **What limits it:** only signed-in developers and admins can write scripts; versions never change and name their author; every start is in the
  audit log; CPU, memory and duration of k6 are limited, and any developer can cancel the run.
- **What to do:** do not share one installation between people who do not trust each other. An egress proxy would close all three; it is
  future work.

## Restarts and outages of the Control Service

| What happens | What to do |
|---|---|
| A restart, for example a deployment, signs everybody out: sessions are kept in memory. API tokens go on working | sign in again |
| If the service is away for more than about 2 minutes at the end of a run, the run is FAILED and its verdict is ERROR, because results are missing | start the run again |
| `scripts/ltp-gate.sh` gives up after 5 calls in a row without an answer, about 20 s with its default. A slower restart then fails the build (exit 2) | `--poll 10` doubles the time, or repeat the job |

## Small things in the web app and the API

| ID | What |
|---|---|
| HE-25 | Targets: "Added …, then press Verify now" stays on the page after the host is verified, until the page is opened again |
| HE-28 | Compare: the chart does not shade the warm-up; the text says that it is left out |
| HE-30 | Targets: the instructions of every host that is not verified are always open, so the page gets long |
| – | Messages of the API write numbers without a space ("1000 requests/s"), the web app with one ("1 000") |
| – | A start refused because too few workers are free is not in the audit log. Refusals that protect a host or a limit are |

Details of the HE items: [heuristic evaluation](testing/heuristic-evaluation.md#cycle-3-the-screens-since-5-december).
