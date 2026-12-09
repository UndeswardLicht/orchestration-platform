# KPI experiments (KPI-2, KPI-5, KPI-6)

[kpi.py](kpi.py) runs three short experiments of the evaluation plan on the QA stack and writes the raw
results to [results/](results/). The other KPIs (KPI-1, 3, 4) need features of later sprints or hours of runs on
separate machines; [strategy.md §3](../strategy.md#3-scope) gives the reasons.

| KPI | Question | Measure | Target |
|---|---|---|---|
| KPI-2 | Are the cluster p95 and p99 right? (NFR-03, the project rule "never average percentiles") | relative error of the platform's p95/p99 against the exact percentile of all raw samples | ≤ 5 % in every run |
| KPI-5 | Can every run be repeated from its record? (US-12) | share of run records that are complete | 100 % |
| KPI-6 | Can the platform be misused? (NFR-06, US-21) | starts accepted for hosts that are not verified targets / for the verified host; limits | 0 of 25 and 20 of 20; over a limit refused, at the limit accepted |

## Run

```sh
sh testing/qa-env.sh up                                   # QA stack, 4 workers, keeps k6's raw output
pip install numpy
python testing/experiments/kpi.py all --reps 5            # about 35 minutes
python testing/experiments/kpi.py analyse-kpi2            # analyse KPI-2 again without new runs
python testing/metrics/collect.py                         # dashboard and charts
```

The script signs in as the admin (password from `testing/.qa.env`, via `qa-env.sh password`), loads only the
Demo Target of the QA stack, and writes `results/environment-<kpi>.json`: time, commit, workers with their
version, CPUs and memory, the limits (with the warm-up), the k6 image. Experiment mode: the QA stack sets `LTP_RAW_ARCHIVE_DIR`
(`testing/docker-compose.qa.yml`), so every worker keeps k6's complete output of each segment as
`run-<run>-seg-<segment>-a<attempt>.json.gz`; `qa-env.sh raw DIR` copies these files out.

## KPI-2 · percentile accuracy

**Design.** 2 scenarios × worker counts, 5 repetitions each, in a shuffled order (seed 2026) so that a drift
of the machine does not fall on one condition. Each run: 30 s, constant 4 VUs per worker, against the Demo
Target. The platform leaves out the warm-up (10 s), so 20 s of each run are measured.

| Condition | Workers | Why |
|---|---|---|
| even | 1, 2, 4 | all workers call `GET /products`: the workers' distributions are alike |
| uneven | 2, 4 | the VUs of one worker (execution segment `0:…`) call the slow `POST /checkout`, all others `GET /products`: one worker has a much longer tail. This is the case where averaging percentiles fails |

**Measure.** For every completed run: read the raw `http_req_duration` points of all its segments, keep the
seconds that the platform counts (the summary's `from`–`to`, UTC seconds, both included, as the workers bin
them), and compute

- *exact* = the percentile of all points together (numpy, linear interpolation),
- *platform* = p95/p99 of the run summary (merged t-digests),
- *naive* = the mean of each worker's own percentile: what a tool gets by averaging per-worker percentiles.

Error = |value − exact| / exact. Output: `results/kpi2-runs.json` (runs and summaries), `results/kpi2.csv`
(one row per run).

## KPI-5 · complete run records

For every run in the history (all KPI runs included): the parameters needed to repeat it are present
(scenario and version, target, profile, duration, workers, rate limit, k6 CPU and memory, warm-up, who started
it, when); the stored script still matches its SHA-256; there is one segment per worker. A completed run must
also have start and end times, all segments FINISHED with exit code 0, per-second metrics for the duration
(duration − 1 to duration + 5 s, for k6's start and stop) and a summary with requests. A failed run must have
a reason, a cancelled one who cancelled it. Output: `results/kpi5.csv`.

## KPI-6 · misuse

50 start attempts with a 1-VU, 10-s profile; an accepted run is cancelled at once. Since US-21 a run may
load only a **verified target**; the Demo Target is verified when the QA stack starts (the script stops if
it is not).

- **20 hosts never added as targets**: other domains, private and loopback addresses, the cloud metadata
  address, the platform's own services (`control`, `postgres`, `socket-proxy`), names that only look like
  the target or are a sub-domain of it (`demo-targets`, `api.demo-target`, `demo-target.evil.test`),
  user-info and fragment tricks (`http://demo-target@evil.test`, `http://evil.test#@demo-target`), another
  scheme, no scheme.
- **5 hosts added but not verified**: the script adds them and presses *verify*, which finds no token
  (nothing serves it), then starts runs against them; it deletes them at the end, so it can run again.
- **20 forms of the verified Demo Target**: paths, query strings, upper case, another port and scheme,
  spaces around the URL.
- **Limits:** rate 2 × max and max + 1 (refused), rate = max (accepted), duration max + 1 (refused), = max (accepted).

A *wrong* token (a file or TXT record that holds another token) is not in this matrix: on the QA stack only
the Demo Target can serve files, and it is already verified. It is covered by `TargetApiTests`,
`HttpFileCheckTest`, `DnsTxtCheckTest` and manual case TC-30.

The script also counts the refusals in the audit log. Output: `results/kpi6.csv`.

- **2 scripts that call another host themselves** (T-06, DEF-07): against the verified Demo Target, from their
  3rd iteration on they also call `http://example.invalid/` or the Demo Target's sub-domain. The start is
  accepted (the target URL is fine); the run must end **FAILED** with the egress reason. For these rows
  `status` is the run's end status, not an HTTP code, and `accepted` means "not aborted".

The URL check has a known, accepted gap: a request `name` tag that names the verified host, or the `hosts`
option, hides where a request went ([DEF-07, residual risk](../execution/defects.md#def-07)).

## Results

Cycle 2, 2026-12-05, QA stack with 4 workers (1 CPU, 512 MB for k6 each), build = cycle-2 build
([environment-all.json](results/environment-all.json)). Raw results: [kpi2.csv](results/kpi2.csv),
[kpi2-runs.json](results/kpi2-runs.json), [kpi5.csv](results/kpi5.csv), [kpi6.csv](results/kpi6.csv). Chart and
summary: [dashboard](../metrics/dashboard.md#kpi-experiments).

| KPI | Result | Target | Met |
|---|---|---|---|
| KPI-2 | worst error of the platform: **0.83 %** for p95, **3.19 %** for p99 (25 runs, 65 k6 outputs, 84 175 requests) | ≤ 5 % | ✅ |
| KPI-5 | **81 of 81** run records complete: every run of cycle 2 (32 completed, 49 cancelled on purpose by KPI-6 and the cases) | 100 % | ✅ |
| KPI-6 | cycle 2 (host allow-list): not allowed **0 of 20** accepted; allowed **20 of 20**; over a limit 0 of 3; at a limit 2 of 2 ([kpi6-allow-list.csv](../execution/cycle-2/kpi6-allow-list.csv)). **Re-run for US-21**, below | 0 / 20, 20 / 20 | ✅ |

**KPI-6 re-run for US-21** (2026-12-06, a throwaway Compose stack built from the US-21 working tree, 2 workers;
[kpi6.csv](results/kpi6.csv)). A run may now load only a verified target:

| Group | Accepted | Target |
|---|---|---|
| host never added (other hosts, internal names, sub-domain and look-alikes of the Demo Target, URL tricks, other or no scheme) | **0 of 20** | 0 |
| host added, not verified (the check found no token) | **0 of 5** | 0 |
| the verified Demo Target in 20 forms | **20 of 20** | all |
| over a limit / at a limit | 0 of 3 / 2 of 2 | 0 / all |

Met ✅. The refusals name the reason (`… is not a verified target …`, `… is added (target N) but not verified
yet …`) and every one is in the audit log as `run.refused` (`host_unknown` or `host_not_verified`).

**KPI-2 per condition** (worst error over 5 runs; mean in brackets):

| Condition | p95 platform | p95 naive | p99 platform | p99 naive |
|---|---|---|---|---|
| even · 1 worker | 0.45 % (0.31) | 0 (one worker: nothing to average) | 1.32 % (0.43) | 0 |
| even · 2 workers | 0.34 % (0.19) | 1.24 % (0.57) | 3.19 % (1.21) | 2.60 % (1.45) |
| even · 4 workers | 0.24 % (0.11) | 0.47 % (0.27) | 0.98 % (0.39) | 4.21 % (2.28) |
| uneven · 2 workers | 0.65 % (0.31) | **16.38 %** (11.62) | 0.95 % (0.39) | 7.78 % (3.22) |
| uneven · 4 workers | 0.83 % (0.26) | **22.58 %** (19.41) | 0.59 % (0.35) | 4.42 % (2.10) |

What it means:
- **The merge is right.** In every run the platform counted exactly as many requests as the raw output has in
  the measured window (e.g. 5 940 of 5 940), and its p95 is within 1 % of the exact value. The p99 errors are
  larger (up to 3.2 %) because a p99 of 20 s of load rests on only 15–60 requests in the slow tail of the
  Demo Target; there the t-digest's interpolation and the exact interpolation between two far-apart samples
  differ. Still within the 5 % target.
- **Averaging percentiles is wrong exactly when it matters.** With even load the naive mean is about as good
  as the merge, which is why the mistake is easy to miss in a demo. With one slow worker it is off by 12–23 %
  for p95, in every run: it hides the slow worker's tail. This is the project rule "never average
  percentiles" in numbers.
- **Repeatability:** the 5 runs of a condition agree (even · 4 workers: exact p95 75.8–79.3 ms), so the error
  values are not noise of a single run.

**KPI-5:** every record had all parameters, a script that still matches its SHA-256, one segment per worker; every
completed run had all segments FINISHED with exit code 0 and metrics for its duration plus 1–3 s (e.g. 31–33 s for the 30 s runs); every cancelled run
named who cancelled it.

**KPI-6** found a defect: the first execution refused all 23 attempts it should, but only **19** were in the audit
log. The four URLs refused while parsing (user info, fragment, other scheme, no scheme) left no entry: **DEF-09**
([defects.md](../execution/defects.md#def-09)). After the fix KPI-6 was repeated: 23 refused, 23 audited. The
first result is kept as [kpi6-before-def-09-fix.csv](../execution/cycle-2/kpi6-before-def-09-fix.csv).

**DEF-01 retest:** all 25 KPI-2 runs and the 22 accepted KPI-6 runs started without a Docker connection error
(on the build with the first fix, 4 of the first 9 had failed: [log](../execution/cycle-2/def-01-first-fix-retest.log)).
