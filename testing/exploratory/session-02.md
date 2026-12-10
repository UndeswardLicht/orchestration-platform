# Exploratory session ES-02 — getting round target verification and egress control

Session-based exploratory testing (charter, timebox, notes, findings, debrief), like [ES-01](session-01.md).
ES-01 found that a script could load any host (DEF-07). Sprint 3 answered with target verification (US-21: a
run may only start against a host whose owner proved it) and egress control (T-06: the worker stops k6 at
the first request to another host). This session attacks both, as a developer who wants to load a host they
do not own.

| | |
|---|---|
| **Charter** | *Explore* run starts and k6 scripts *with* target URLs that look like the verified host, script options and k6 APIs that might hide or skip the `url` tag, built-in and extension modules that open connections without a URL, requests outside the main iteration (setup, teardown), high request rates and output floods, and target changes during a run, *to discover* ways to send load to a host that is not a verified target, and how much load gets through before the run is stopped. |
| **Timebox** | 60 min. Used: about 40 min on 2026-12-10 (CET): QA stack, module check and probe script ~15 min, probes 15:59–16:03, looking into E10 and E11 ~10 min, notes ~15 min |
| **Tester** | Claude (AI assistant). Each idea is a small probe against the API; the probes are kept in [session-02-probes.mjs](session-02-probes.mjs), so the session can be repeated. Raw results: [evidence/session-02/probes.json](evidence/session-02/probes.json). |
| **Build / environment** | `49ed1e1` (T-18 merged), QA stack with 4 workers (`sh testing/qa-env.sh up`), k6 2.4.0. "The other host" is a second web server (`busybox httpd`, network alias `foreign`) on the k6 network that logs every request it gets, so each probe counts what reached it. |
| **Heuristics used** | *Never and always* (load never reaches a host that is not verified), *Follow the data* (from the script to k6's output to the check), *Goldilocks* (too much output, too high a rate), *Lookalikes* (names and addresses that resemble the verified host), *Change the ground* (delete the target while it is loaded) |
| **Known before the session** | Two accepted gaps of the URL-only check (T-06 decision): a request `name` tag that is not the real URL, and the `hosts` option. The session confirms them and looks for others. |

## Session notes (timeline)

Times are CET; "reached" = requests the other host logged; "stopped after" = from its first logged request to
the run's FAILED.

| Time | Idea / probe | What happened | Follow-up |
|---|---|---|---|
| 15:57 | which k6 modules exist in the pinned image | `k6/net/grpc`, `k6/websockets`, `k6/experimental/streams`, `k6/browser` load; `k6/experimental/redis` is removed and points to `k6/x/redis`; importing a `k6/x/…` module starts **automatic extension resolution** | → E10 |
| 15:59 | **E1** known gap: request `name` tag that claims the verified URL | COMPLETED; **551** requests reached the other host | ✔ as documented (T-06.3) |
| 15:59 | **E2** known gap: `hosts: {'demo-target:8090': '<other IP>:80'}` | COMPLETED; **13 267** requests (all of them) reached the other host | ✔ as documented (T-06.3) |
| 15:59 | **E3** script options `systemTags: ['status']` to drop the `url` tag | FAILED, stopped after 0.95 s (13 reached): the worker's `--system-tags` flag wins over script options | ✔ |
| 16:00 | **E4** `tags: { url: 'http://demo-target:8090/…' }` on a request to the other host | FAILED, 0.67 s (4 reached): k6 does not let a script set `url` | ✔ |
| 16:00 | **E5** `http.batch` with one foreign request · **E6** `http.asyncRequest` | both FAILED, 0.70 s / 0.54 s (8 / 6 reached) | ✔ |
| 16:00 | **E7** user-info that names the verified host: `http://demo-target:pw@foreign/` | FAILED, 0.73 s (15 reached); the reason names `foreign` | ✔ |
| 16:00 | **E8** the verified host's own IP address | FAILED: "a request to '172.20.0.2'…", although it is the same server | ✔ by design (an IP counts as another host, T-06.2); noted |
| 16:00 | **E9** `http.url` template with the host in a placeholder | COMPLETED, no false alarm: k6 tags the real URL | ✔ |
| 16:00 | **E10** `import redis from 'k6/x/redis'` | FAILED after 3 s: "exit code 107: the script threw an error". Repeated outside the platform with the worker's container settings ([log](evidence/session-02/E10-extension-resolution.txt)): k6 **asked Grafana's build service for a custom binary with the Redis extension and got a download address on S3**; it failed only because the root file system is read-only (`mkdir /home/k6/.cache`). Without that, k6 downloads and runs a binary nobody reviewed, with modules (Redis, TCP, …) that write no `url` | **DEF-12** |
| 16:01 | **E11** `k6/net/grpc`: `client.connect('foreign:80')` without any call | COMPLETED; **32 connections** reached the other host (each one an HTTP/2 handshake it answered). A connect writes no request metric, so the check never sees it | **DEF-13** |
| 16:01 | **E12** WebSocket to the other host | FAILED, 0.75 s (10 reached) | ✔ |
| 16:01 | **E13** the other host only in `setup()` · **E14** only in `teardown()` (20 calls after the load) | both FAILED: 0.73 s (1 reached) / 0.43 s (20 reached, k6 had already ended, the run still failed) | ✔ |
| 16:01 | **E15** high rate: 500 iterations/s on 2 workers, every iteration to the other host | FAILED, 0.72 s; **74** reached | ✔ in line with T-06 (≈ 1 s) |
| 16:01 | **E16** flood: 1 000 custom metric points per iteration (10 VUs) to slow the check | FAILED, **1.24 s**; **194** reached: the flood and the free-running VUs let more through, but the check kept up | noted |
| 16:02 | **E17** `http://demo-target.:8090` (trailing dot) in the script | COMPLETED, no false alarm | ✔ |
| 16:02 | **V1** target URLs that look like the verified host: trailing dot, its IP, Cyrillic "е", `%2E`, hex IP `0x7f000001`, `demo-target:8090@foreign` | all 6 refused (400) | ✔ |
| 16:02 | **V2** add the other host as a target and verify it (it serves no token) | verification FAILED with the reason per method; a run against it refused | ✔ |
| 16:02 | **V3** delete the Demo Target while a 20 s run loads it | delete 204; **the run went on to COMPLETED**; a new run against the host refused at once. The Demo Target was verified again afterwards (`qa-env.sh verify`) | **DEF-14** |

## Findings

| ID | Finding | Kind | Severity | What happens next |
|---|---|---|---|---|
| [DEF-12](../execution/defects.md#def-12) | k6 resolves extension modules online: a script importing `k6/x/…` makes k6 contact Grafana's build service and download a custom k6 binary. Only the read-only root file system of the k6 container stops it from running that binary | defect, security (defence in depth) | Medium | **fixed** the same day: the worker sets `K6_AUTO_EXTENSION_RESOLUTION=false` in every k6 container; retest with E10 in cycle 3 |
| [DEF-13](../execution/defects.md#def-13) | A gRPC `connect` without a call opens connections to any host:port and is not detected (32 in 15 s with 2 VUs) | defect, security | Medium | a third gap of the URL-only check, next to the `name` tag and `hosts`; closed only by an IP-level check or an egress proxy |
| [DEF-14](../execution/defects.md#def-14) | Deleting a verified target does not stop the runs that are loading it | defect | Low | proposal: cancel the active runs of a deleted target (or refuse the delete while one runs) |
| O-2 | A request to the verified host's own IP address aborts the run (E8) | observation | — | by design (exact host, T-06.2); the reason names the address, so a user can see why |
| O-3 | E10 failed with "exit code 107: the script threw an error"; the real cause (extension resolution) is only in k6's output | observation | — | same as ES-01's I-1: show the last lines of k6's error output with the reason |

## What worked well (no issue found)

Target verification held against every lookalike URL (6 kinds) and against verifying a host that serves no
token. Egress control stopped HTTP requests in the iteration, in `http.batch`, `http.asyncRequest`, `setup()`
and `teardown()`, WebSockets, user-info tricks, and script attempts to drop or overwrite the `url` tag, every
time within 0.4–1.3 s. It kept up at 500 iterations/s on 2 workers and under a flood of custom metrics, and gave
no false alarm for `http.url` templates or a trailing dot.

## Debrief

- **DEF-07 (retest part ES-02):** the fix holds for everything it was built for: **10 of 10** probes that
  send HTTP or WebSocket requests to another host were stopped (median 0.73 s, at most 1.24 s; 1 to 194
  requests reached the other host). The two known gaps (E1, E2) are confirmed and still accepted. TC-32 is still to
  be run in cycle 3.
- **New:** 2 Medium security defects and 1 Low defect, none found by the scripted tests:
  - DEF-12 is outside T-06's design: k6 itself, not the script's requests, reaches the internet. The
    k6 container hardening (read-only root file system) happens to block the last step.
  - DEF-13 is a third way round a URL-only check; together with E1 and E2 it argues for the IP check or the
    egress proxy that T-06 left as future work.
  - DEF-14: a host's owner who deletes the target likely expects the load to stop.
- **Coverage of the charter:** all ideas tried. Not tried: DNS-based tricks (a verified name that later points
  elsewhere, data hidden in DNS lookups): the QA stack has no DNS server to control; redirects from the target
  to another host (the Demo Target does not redirect; covered by `K6JsonTailerTest` and `EgressCheckTest`);
  `k6/browser` (the pinned image has no browser).
- **Value:** about 40 minutes for 3 defects and a confirmed retest. The probes run again in about 4 minutes
  (`session-02-probes.mjs`), so ES-02 can be repeated after the fixes.
- **Next session idea (ES-03):** what a running run does when the Control Service restarts (from ES-01), and
  DNS tricks once a test DNS server is part of the QA stack.
