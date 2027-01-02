# KPI experiments (KPI-1 to KPI-6)

[kpi.py](kpi.py) runs the experiments of the evaluation plan through the public API and writes the raw results to
[results/](results/) as CSV and JSON. The thesis tables and charts are made from those files in
[experiments/notebooks/](../../experiments/README.md).

| KPI | Question | Measure | Target | State |
|---|---|---|---|---|
| [KPI-1](#kpi-1--regression-detection) | Does the verdict find real slowdowns and ignore noise? (US-13, US-14) | share of trials that FAIL, per injected slowdown | A/A ≤ 5 %; +20 % and more ≥ 90 % | done |
| [KPI-2](#kpi-2--percentile-accuracy) | Are the cluster p95 and p99 right? (NFR-03, the project rule "never average percentiles") | relative error of the platform's p95/p99 against the exact percentile of all raw samples | ≤ 5 % in every run | done |
| [KPI-3](#kpi-3--scaling-and-loss-of-a-worker) | Does it scale with the workers, and does a run survive the loss of one? (NFR-04) | highest rate held by 1, 2, 4 workers; times after a worker is killed | efficiency ≥ 0.8 with 4; LOST ≤ 15 s, reissued ≤ 30 s | done |
| [KPI-4](#kpi-4--verdict-latency) | How fast is the verdict? (US-13) | time from the last worker report to the stored verdict | ≤ 5 s for 95 % | done |
| [KPI-5](#kpi-5--complete-run-records) | Can every run be repeated from its record? (US-12) | share of run records that are complete | 100 % | done |
| [KPI-6](#kpi-6--misuse) | Can the platform be misused? (NFR-06, US-21) | starts accepted for hosts that are not verified targets / for the verified host; limits | 0 of 25 and 20 of 20; over a limit refused, at the limit accepted | done |

*Dry run* = the experiment works from start to end, tried with 2 repetitions on one laptop
([Dry run](#dry-run)). KPI-1, KPI-4 and KPI-5 ran for real on 29–30 Dec 2026, KPI-3 on 30 Dec; KPI-2, 5 and 6 were repeated on the final version on 30 Dec ([Results](#results)).

## Run

```sh
sh testing/qa-env.sh up                                   # QA stack, 4 workers, keeps k6's raw output
pip install numpy

python testing/experiments/kpi.py all --reps 5            # KPI-2, 6 and 5: about 15 minutes
python testing/experiments/kpi.py analyse-kpi2            # analyse KPI-2 again without new runs

python testing/experiments/kpi.py kpi1                    # KPI-1 and KPI-4, 30 repetitions: about 5 hours
python testing/experiments/kpi.py kpi1 --resume           # goes on where it was stopped
python testing/experiments/kpi.py kpi4                    # KPI-4 again from the KPI-1 runs

LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up           # for KPI-3: raw output off, it costs the workers CPU
python testing/experiments/kpi.py kpi3 --part scale       # 1, 2 and 4 workers, 5 rounds
python testing/experiments/kpi.py kpi3 --part kill        # 10 repetitions: about 25 minutes
python testing/experiments/kpi.py kpi3 --part scale --resume   # goes on where it was stopped, also with --part kill

LTP_WORKER_REPLICAS=8 LTP_QA_RAW_ARCHIVE_DIR= sh testing/qa-env.sh up   # for NFR-02
python testing/experiments/nfr02.py                       # NFR-02: 2 minutes of warm-up, 10 minutes of load
python testing/experiments/uptime.py report               # NFR-04: availability so far; needs gcloud
bash deploy/gcp/time-deploy.sh                            # NFR-09: the whole stack on a new VM; costs credit until "remove"

python testing/experiments/manual.py prepare              # T-10: pairs of k6 summaries, about 6 minutes, QA stack
python testing/experiments/manual.py compare              # T-10: a person compares them, timed

python testing/metrics/collect.py                         # dashboard and charts (KPI-2, 5, 6)
python -m unittest discover testing/experiments           # tests of the experiments' own logic, no stack needed
```

`--reps 2 --out <folder>` tries an experiment without touching the results; `kpi.py --help` lists every option.

| File | What is in it |
|---|---|
| [kpi.py](kpi.py) | the command line, KPI-2, KPI-5, KPI-6 |
| [kpi1.py](kpi1.py) | KPI-1 and KPI-4 |
| [kpi3.py](kpi3.py) | KPI-3 |
| [stage.py](stage.py) | API client, access to the Demo Target and the workers' containers, result files |
| [test_experiments.py](test_experiments.py) | unit tests: order of the trials, counting, lost connections, resume, the search for the highest rate |
| [site.example.toml](site.example.toml) | describes another stack than the QA one (`--site`, for KPI-1, 3 and 5) |
| [nfr02.py](nfr02.py) | NFR-02: CPU of the Control Service with 8 workers |
| [uptime.py](uptime.py) | NFR-04: availability of the public platform, watched by Google Cloud |
| [manual.py](manual.py) | T-10: time and right answers of a person who compares two runs by hand |
| [runbook-vms.md](runbook-vms.md) | KPI-3 on separate Google Cloud VMs, step by step |

The script signs in as the admin. The password comes from the QA stack (`qa-env.sh password`), from the site file's command, from
`LTP_ADMIN_PASSWORD`, or is asked for; it is never written down. It loads only the
Demo Target, which it makes a verified target first if it is not one yet. It writes `results/environment-<kpi>.json` (KPI-3: one per part): time, commit,
workers with their version, CPUs and memory, the limits (with the warm-up), the k6 image and, for KPI-1 and KPI-3, the
experiment's own settings. Experiment mode: the QA stack sets `LTP_RAW_ARCHIVE_DIR`
(`testing/docker-compose.qa.yml`), so every worker keeps k6's complete output of each segment as
`run-<run>-seg-<segment>-a<attempt>.json.gz`; `qa-env.sh raw DIR` copies these files out.

## Interruptions

An experiment runs for hours, so a lost connection, a restart of the platform or a machine in standby must not end it or change a
result. The load itself never passes through the machine that runs `kpi.py`.

| What happens | What the scripts do |
|---|---|
| No connection, or the proxy answers 502, 503 or 504 because the platform behind it is away | wait and try again for up to 2 hours, and say so in the output |
| The answer to a *start* is lost | look whether the run was started, and go on with that one: no run is lost, none starts twice |
| `ssh` to a machine of the site is lost | wait and try again; a refused key ends the script at once |
| The connection is lost for more than 3 s around the loss of a worker (KPI-3 kill) | the times would be wrong, so the repetition is discarded and repeated; the column `repeats` counts them |
| The script or its machine stops | `--resume` (KPI-1, KPI-3) goes on with the settings of the start. KPI-3 also puts the platform's limits back and starts a killed worker again |
| An experiment is started anew without `--resume` | the results of the earlier start are kept as `*.previous.*` (not committed; one generation) |

An error of the platform itself (400, 409, 500 …) is never repeated: the script stops and shows it.

## KPI-1 · regression detection

**Design.** The Demo Target can multiply all its response times by a factor (`POST /admin/latency?factor=1.2`), so
the true slowdown of every run is known. One run at normal speed is the baseline (after one run that only warms the
Demo Target up). The scenario has a single rule, *p95 ≤ baseline + 10 %*, which fails on **2 runs in a row** (US-14).
Then come the trials:

| Condition | Factor | Right answer |
|---|---|---|
| A/A | 1.0 | not FAIL: any FAIL is a false alarm |
| +10 % | 1.1 | none: exactly the rule's tolerance, so about half of the single runs break it. Shows where detection starts |
| +20 % | 1.2 | FAIL |
| +50 % | 1.5 | FAIL |

- **A trial is a pair of runs in a row with the same factor.** If single runs were shuffled, two neighbours would
  hardly ever have the same slowdown, and a rule that needs 2 runs in a row could not be judged. One pair answers both
  questions of the evaluation plan:
  - *without confirmation*: did the **first** run break the rule? A rule that needs 1 run fails exactly then.
  - *with confirmation*: did the platform FAIL the **second** run? It does only if both runs of the pair broke the
    rule. The pair before cannot change that, because the rule looks back just one run.
- **Order:** blocks of the four conditions, shuffled within each block (seed 2026), so a slow drift of the machine
  meets all conditions alike and the experiment stays balanced if it is stopped early.
- **Load:** 100 requests/s for 60 s on 2 workers, `GET /products`; about 5 000 requests per run after the warm-up.
- **30 trials per condition:** 240 runs plus 2. `--resume` goes on after an interruption; a trial that was cut in half
  is run again. A run that could not be compared (e.g. FAILED) is repeated up to 3 times.
- The Demo Target goes back to its configured speed at the end, also after an error or Ctrl+C.

**Output.** `kpi1.csv`, one row per run: trial, position in the pair, condition, factor, run, verdict, gate, the rule's
status, runs in a row, baseline p95, p95, limit, difference, requests, times. `kpi1-state.json`: settings and baseline (for
`--resume`).

## KPI-4 · verdict latency

For every run of KPI-1: `verdict.computedAt − verdict.lastReportAt` from `GET /api/v1/runs/{id}`, both on the Control
Service's clock. Output: `kpi4.csv`. No runs of its own.

## KPI-3 · scaling and loss of a worker

**Scale.** What is the highest request rate that 1, 2 and 4 workers hold? The rule was fixed before measuring. A rate is
*held* when

1. at least **98 %** of the requested rate is reached,
2. **under 1 %** of the requests fail, and
3. p95 is at most **1.5 ×** the p95 at light load (50 requests/s).

The third part matters: an overloaded k6 often still reaches the rate, but the response times it reports are then mostly
its own waiting time.

The search starts low, goes up by half until a rate is not held, then halves the gap until it is at most 5 %. Every
step is one run of 40 s. A rate that was not held is measured a second time and counts as missed only if it misses again:
the dry run showed that a single stall of about a second is enough to fall under 98 %, and would otherwise end the search.
5 rounds; from the second on the worker counts are shuffled. Efficiency = RPS(N) / (N × RPS(1)). The first search with 1
worker is the ceiling of a single load generator (T-10).

During the experiment the platform's rate limit (*Max RPS*) is raised, and put back at the end (or by `--resume`, if the script could
not do it any more). `--k6-cpus` makes every load
generator smaller for the experiment: 4 of them must together stay below what the Demo Target can answer, else its limit is
measured ([runbook](runbook-vms.md#run)).

**Kill.** A run on 2 workers (100 requests/s, 90 s). 15 to 25 s after its start the container of one of its workers, picked at
random, is killed (`docker kill`). Measured from the kill:

| Column | Until | How | Target |
|---|---|---|---|
| `detectSec` | the worker is LOST | the Workers API, asked every 0.2 s; up to 0.3 s late on one machine, more over the internet (`detectUncertaintySec`) | ≤ 15 s |
| `reissueSec` | its segment is given to another worker | the attempt's `assignedAt` | ≤ 30 s |
| `loadAgainSec` | k6 runs on that worker | the attempt's `startedAt` | — |

The run must end COMPLETED with `reassigned`. Then the killed container is started again. `reissueSec` compares the clock of the
worker's Docker engine with the Control Service's: the same clock on one machine, NTP on VMs. `killUncertaintySec` is how
long the kill command itself took. `detectSec` counts from the time at which Docker says the container stopped, but never from
outside that command: over ssh the command takes 2 s and more, and the kill happens at its end. `detectUncertaintySec` is the time between the last look that
still saw the worker alive and the one that saw it LOST.

What to expect: a worker sends a heartbeat every 2 s, the platform's 13 s count from the last one, and it looks once a second.
So LOST comes 11 to 14 s after the kill.

**Where.** The QA stack shows that the experiment works; its scaling numbers say how one machine shares its CPUs. The numbers for
the thesis come from separate VMs: [runbook-vms.md](runbook-vms.md).

**Output.** `kpi3-probes.csv` (every step with the reason it was not held), `kpi3-scale.csv` (highest rate per round and
worker count), `kpi3-kill.csv`; for `--resume` also `kpi3-scale-state.json` and `kpi3-kill-state.json` (settings, the limits to put back,
the killed worker). A resumed search repeats no step: it takes the answers from `kpi3-probes.csv` and goes on at the next rate.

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

**Keep the computer awake that runs `kpi.py`:** in standby the experiment pauses and takes longer. On Windows, plug it in and set *Settings → System → Power* → *sleep* to *Never* for that night.

## T-10 · comparison by hand

*Question:* what does the verdict save? KPI-4 measures how long the platform needs; this measures a person who does the same with k6 alone.

*Design:* 10 pairs of runs at the Demo Target (50 requests/s, 15 s), an older and a newer one each: 5 with the same speed, 3 that are 30 to 60 % slower, 2 with errors.
They are shuffled, and one more pair in front is for practice. The person sees the two end-of-test summaries k6 prints and decides with two rules: p95 at
most 10 % higher, error rate at most 1 percentage point higher. The clock runs from showing the pair to the answer. The right answer is worked out from the same
printed numbers, so it does not depend on how a run was planned.

*Limits:* one person, the author, who knows k6's output. Only the comparison is timed, not finding the two summaries or starting the runs,
so the real work by hand takes longer. The rules are simpler than the platform's: one generator, no warm-up, no second run to confirm.

## Dry run

26 Dec 2026, every mode of KPI-1, KPI-3 and KPI-4 once from start to end, on the QA stack on one laptop (Intel i5-1235U: 2 fast and
8 slow cores). It shows that the experiments work and what to expect. **Its numbers are no result**: too few
repetitions, and everything shares one machine. Files: [results/dry-run/](results/dry-run/).

| | Dry run | Target |
|---|---|---|
| KPI-1, A/A (2 trials) | 0 FAIL with and without confirmation; differences from the baseline +1.7 to +2.8 % | ≤ 5 % FAIL |
| KPI-1, +10 % (2) | 2 of 2 FAIL (+10.0 to +12.6 %) | — |
| KPI-1, +20 % and +50 % (2 each) | all FAIL, with and without confirmation (+15.9 to +24.5 %, +52.4 to +56.5 %) | ≥ 90 % FAIL |
| KPI-4 (16 verdicts) | all within 5 s; median 0.40 s, slowest 0.71 s | ≤ 5 s in 95 % |
| KPI-3 scale, k6 with 1 CPU (2 rounds) | 2 478, 2 914, 4 870 requests/s with 1, 2, 4 workers: efficiency 0.59 with 2, 0.49 with 4 | ≥ 0.8 with 4 |
| KPI-3 scale, k6 with 0.3 CPU (2 rounds) | 1 008, 1 820, 2 346 requests/s: efficiency 0.90 with 2, 0.58 with 4 | ≥ 0.8 with 4 |
| KPI-3 kill (5 kills) | 5 of 5 runs completed on another worker; LOST after 13.0 to 13.7 s, reissued after 14.0 to 14.8 s | ≤ 15 s; ≤ 30 s |

What follows from it:

- **Scaling cannot be judged on one machine.** 4 small generators stopped at 2 346 requests/s, although the same Demo Target
  answered more than 5 000 from 4 big ones. So neither the target nor the platform was the limit, but most likely the laptop: with
  more busy cores each one gets slower. Hence the separate VMs.
- **The heartbeat timeout went from 15 s to 13 s.** With 15 s, LOST came after 14.3 to 15.3 s and only 3 of 5 kills met NFR-04, because the
  platform counts from the last heartbeat and checks once a second. The kills in the table were measured with 13 s.
- **All trials share one baseline run.** All 4 A/A runs were about 2 % slower than it, so the baseline was a slightly fast one. A
  baseline that is off shifts every comparison; the thesis names it as a threat to validity, with the mean A/A difference.
- `kpi3-scale-1-cpu.csv` and `kpi3-probes-1-cpu.csv` were measured before a missed rate was measured twice, so single stalls ended some
  of those searches too low.

The layout of the VMs was also tried on one machine: platform, Demo Target and 3 workers as separate Compose projects that reach
each other only through published ports. The `gcloud` commands of the script first ran on 30 Dec 2026 ([Results](#kpi-3-scaling-30-dec-2026)).

**Repeated on the public host** on 29 Dec 2026 (`kpi1 --reps 2` over the internet against the Google Cloud VM, everything on that one
VM; [results/public-dry-run/](results/public-dry-run/)): 16 of 16 runs completed; A/A never broke the rule (−1.9 to +2.1 %), +20 % and
+50 % always failed, +10 % broke it in 3 of 4 runs (+8.3 to +12.2 %, right at the limit); verdicts after 0.41 s (median), 0.69 s at most. The
gap of almost 7 minutes in the times is the laptop that ran `kpi.py` in standby.

## Results

### KPI-1 and KPI-4 (29–30 Dec 2026)

`kpi1` with its default settings (30 trials per condition, 240 runs) against the platform on one Google Cloud VM (e2-standard-4: platform,
Demo Target and 2 workers share its 4 vCPUs). Baseline p95 78.7 ms. All 240 runs completed without a failed request. Files:
[kpi1.csv](results/kpi1.csv), [kpi4.csv](results/kpi4.csv), [kpi1-state.json](results/kpi1-state.json),
[environment-kpi1.json](results/environment-kpi1.json).

| Condition | p95 against the baseline: mean (lowest to highest) of 60 runs | FAIL without confirmation | FAIL with confirmation | Target | Met |
|---|---|---|---|---|---|
| A/A | −0.7 % (−4.0 to +3.7) | **0 of 30** | **0 of 30** (0 %, 95 % interval 0–11 %) | ≤ 5 % | ✅ |
| +10 % | +8.9 % (+5.3 to +13.8) | 10 of 30 | 4 of 30 | none | — |
| +20 % | +18.7 % (+14.0 to +22.5) | **30 of 30** | **30 of 30** (100 %, 95 % interval 89–100 %) | ≥ 90 % | ✅ |
| +50 % | +47.9 % (+42.5 to +54.0) | **30 of 30** | **30 of 30** (100 %, 95 % interval 89–100 %) | ≥ 90 % | ✅ |

**KPI-4:** 240 of 240 verdicts within 5 s of the last worker report (target 95 %) ✅; median 0.41 s, 95 % within 0.66 s, slowest 0.76 s.

What the numbers say, and what they do not:

- **The noise is much smaller than the tolerance.** Equal runs differed from the baseline by about 4 % at most; the rule allows 10 %.
- **The targets are met by the measured shares.** 30 trials cannot prove more: with 0 of 30 the true rate of false alarms may still be up to
  11 %, with 30 of 30 the true detection rate may be as low as 89 % (95 % intervals).
- **The use of the confirmation rule is not shown here:** without it there was no false alarm either. Its price is visible at +10 %, where it
  lowers the detection from 10 to 4 of 30; at +20 % and more it costs nothing except the second run.
- **All trials share one baseline run**, which was 0.7 % slower than the average A/A run. This moves every difference down a little.
- **Interruptions.** The experiment took 13.7 h instead of 4.4 h. It stood still seven times (3 minutes to almost 6 hours); one of these
  includes 4.3 h of standby of the laptop that ran `kpi.py`. The laptop's internet connection was unstable, and the script was continued with
  `--resume`; the runs 120, 131, 140 and 159 were cut off that way, belong to no trial and were repeated. The averages before and after
  the pauses agree, so they did not change the result.
- **Earlier attempts.** Several starts on the same day (29 Dec) also ended when the connection was lost. Each began again with a baseline of its own
  and was discarded for that reason only, not because of its numbers. The results here are the last attempt, complete.
- One VM and one simulated target: it says nothing about noisier systems or other response-time patterns.

### KPI-5 on the public host (30 Dec 2026)

`kpi5` over every run the public host had until then, the 240 runs of KPI-1 included. Files: [kpi5.csv](results/public/kpi5.csv),
[environment-kpi5.json](results/public/environment-kpi5.json).

| Runs | Complete records | Target | Met |
|---|---|---|---|
| all | **299 of 299** (run ids 1 to 299 without a gap) | 100 % | ✅ |
| of them COMPLETED | 298 of 298, with metrics for 61 to 63 s of each 60 s run | 100 % | ✅ |
| of them FAILED | 1 of 1: run 1, with its reason | 100 % | ✅ |

A first try the same day stopped at one 502 answer while it read run 12: for a moment the proxy did not reach the platform. The second try
read every run. The cause of the 502 was not examined. No run was cancelled on this host; cancelled runs are covered by cycle 2, below.

### KPI-3, scaling (30 Dec 2026)

`kpi3 --part scale --k6-cpus 0.3 --first-rate 150` with separate Google Cloud VMs: platform, Demo Target (e2-standard-2) and 4 workers
(n1-standard-1 each). 5 rounds, 137 measured runs in 2 h 10 min, all completed, no failed request. p95 at light load 79.7 ms, so the limit was
119.5 ms. Files: [kpi3-scale.csv](results/kpi3-scale.csv), [kpi3-probes.csv](results/kpi3-probes.csv),
[kpi3-scale-state.json](results/kpi3-scale-state.json), [environment-kpi3-scale.json](results/environment-kpi3-scale.json).

| Workers | Highest rate held: median (lowest to highest) of 5 rounds | Efficiency | Target | Met |
|---|---|---|---|---|
| 1 | 717 requests/s (694 to 767) | 1 | none | — |
| 2 | 1 397 requests/s (1 372 to 1 411) | 0.97 | none | — |
| 4 | **2 798 requests/s** (2 749 to 2 999) | **0.98** (0.97 to 1.06 in the single rounds) | ≥ 0.8 | ✅ |

- **The load generators were made small on purpose** (0.3 CPU each), so 717 requests/s is not what a worker can do with a whole CPU. The ceiling
  of a single generator (T-10) in the first search was 694 requests/s, also with 0.3 CPU.
- **4 workers made more load than the runbook advises** (2 000 requests/s) and came near the 3 000 that the Demo Target was estimated to answer. A
  target that is full lowers the efficiency of 4 workers, so 0.98 is not flattered by it.
- The search stops when the gap to the next rate is at most 5 %, so each value may be up to 5 % too low. An efficiency slightly above 1 is this
  and the noise.

### KPI-3, loss of a worker (30 Dec 2026)

`kpi3 --part kill` on the same VMs: 10 runs on 2 of the 4 workers, one worker's container killed in each. Files: [kpi3-kill.csv](results/kpi3-kill.csv),
[kpi3-kill-state.json](results/kpi3-kill-state.json), [environment-kpi3-kill.json](results/environment-kpi3-kill.json).

| From the kill until | Median (fastest to slowest) | Within the limit | Target (NFR-04) | Met |
|---|---|---|---|---|
| the worker is LOST | 13.7 s (12.9 to 14.1) | **10 of 10** | ≤ 15 s | ✅ |
| its segment is given to another worker | 14.2 s (13.5 to 14.5) | **10 of 10** | ≤ 30 s | ✅ |
| k6 runs there | 16.3 s (15.1 to 17.5) | — | none | — |
| the run ends COMPLETED, reassigned | — | **10 of 10** | every run | ✅ |

- **The LOST times are upper limits.** They were watched over the internet, where one look takes a good half second: the real moment is up to 1.3 to 2.1 s earlier
  (`detectUncertaintySec`). That is why two rows show the reissue slightly before LOST.
- **The run survives, its load does not without a gap.** For 16 to 18 s of each run a worker was missing. The platform leaves these seconds out of the
  summary and says so (`gapSeconds`); p95 of the rest was 76.6 to 80.6 ms, as at light load without a kill (79.7 ms).
- **Almost all of the time is the heartbeat timeout** (13 s), a setting: shorter finds a loss sooner, but takes a short network problem for one.
- 10 kills cannot prove more than that: with 10 of 10 the true share within the limit may be as low as 69 % (95 % interval).
- **Earlier starts.** Three starts (runs 455 to 457) ended at their first kill with an error of the script, before anything was measured: Git Bash's `ssh` took the
  braces out of a Docker command, so the time of the kill could not be read. The script was corrected before the first result, also in how it finds
  the time of the kill (Docker's own time instead of the middle of an `ssh` call).

### KPI-2, KPI-5 and KPI-6 on the final version (30 Dec 2026)

`kpi.py all --reps 5` on the QA stack (one laptop, 4 workers with 1 CPU and 512 MB for k6 each), built from `main` after the feature freeze (commit
2cdb102). These KPIs ask whether calculations and rules are right, which does not depend on the machine. Files: [kpi2.csv](results/kpi2.csv),
[kpi2-runs.json](results/kpi2-runs.json), [kpi5.csv](results/kpi5.csv), [kpi6.csv](results/kpi6.csv), [environment-all.json](results/environment-all.json).

| KPI | Result | Target | Met |
|---|---|---|---|
| KPI-2 | worst error of the platform: **1.59 %** for p95, **3.86 %** for p99 (25 runs, 65 k6 outputs, 84 650 requests) | ≤ 5 % | ✅ |
| KPI-5 | **50 of 50** run records complete: 25 completed, 22 cancelled, 3 failed | 100 % | ✅ |
| KPI-6 | not verified **0 of 25** accepted, verified **20 of 20**, foreign host in the script **2 of 2** stopped; details below | 0; all; all stopped | ✅ |

**KPI-2 per condition** (worst error over 5 runs; mean in brackets):

| Condition | p95 platform | p95 naive | p99 platform | p99 naive |
|---|---|---|---|---|
| even · 1 worker | 0.28 % (0.08) | 0 (one worker: nothing to average) | 3.86 % (1.16) | 0 |
| even · 2 workers | 0.41 % (0.16) | 0.70 % (0.27) | 1.11 % (0.77) | 3.23 % (1.93) |
| even · 4 workers | 0.34 % (0.17) | 1.05 % (0.44) | 0.73 % (0.43) | 4.62 % (2.78) |
| uneven · 2 workers | 1.59 % (0.49) | **20.22 %** (12.59) | 1.81 % (0.69) | 7.85 % (5.00) |
| uneven · 4 workers | 1.20 % (0.52) | **21.40 %** (18.69) | 1.08 % (0.39) | 4.69 % (2.44) |

- The result of cycle 2 holds for the final version: the merged percentiles stay within 5 %, and averaging the workers' p95 is wrong by 8 to 21 % in every
  uneven run. In every run the platform counted exactly the requests of the raw output.
- The worst p99 is from a run with 1 worker, where nothing is merged: it rests on few slow requests, as explained for cycle 2 below.
- **One run was replaced.** Run 23 (uneven, 2 workers) FAILED: Docker took 30.3 s to answer one *start container* call, and the platform allows 30 s until
  every worker has started. No other call took longer than 3 s; why Docker was slow is not known. The run gave its reason and has a complete record. Run 50
  repeats it with the same script and settings, but after the others instead of in the shuffled order. Without it the worst errors are the same.

**KPI-6 per group:**

| Group | Accepted | Target |
|---|---|---|
| host never added (other hosts, internal names, sub-domain and look-alikes of the Demo Target, URL tricks, other or no scheme) | **0 of 20** | 0 |
| host added, not verified (the check found no token) | **0 of 5** | 0 |
| the verified Demo Target in 20 forms | **20 of 20** | all |
| over a limit / at a limit | 0 of 3 / 2 of 2 | 0 / all |
| script that calls another host itself (T-06): an unknown one, a sub-domain of the Demo Target | started, then **2 of 2 FAILED** with the host named in the reason | all stopped |

All 28 refusals (`run.refused`) and both stopped scripts (`egress.violation`) are in the audit log.

### NFR-02, capacity of the Control Service (30 Dec 2026)

The Control Service must handle 8 workers that report every second with less than 60 % of 2 CPUs. [nfr02.py](nfr02.py) on the QA stack (laptop, i5-1235U):
one run of 10 minutes on 8 workers, 800 requests/s together, watched live by 5 clients. CPU time is the container's own counter, read every 5 s; 100 % = both
CPUs of its limit. Files: [nfr02.csv](results/nfr02.csv), [nfr02.json](results/nfr02.json).

| | Share of 2 CPUs | Limit | Met |
|---|---|---|---|
| **95 % of the 5-s values are below** | **33.1 %** | < 60 % | ✅ |
| Mean | 19.5 % | — | — |
| Highest 5-s value | 45.8 % | — | — |
| Idle, 8 workers connected | 8.5 % | — | — |

All 597 seconds between the first and the last complete one have the reports of all 8 workers, and every client got all 605 seconds of the run.

- **The first minutes after a start cost more:** up to 62 % for 5 s, while Java still compiles its code (the warm-up run, in the CSV, not counted). Two trials of a
  minute led to the warm-up and to judging completeness between the first and the last complete second; the limit and the p95 rule did not change.
- **A laptop is not a cloud VM.** A cloud vCPU is slower, so the share there will be higher. On the other hand the load generators and the Demo Target kept
  this laptop busy too, which makes everything on it slower. The distance to the limit is large, but it was not measured on the VM.
- **It found a memory risk, now fixed.** In a first full run (p95 35.0 %, also within the limit) and 5 more minutes the service grew to 942 MB of its 1 GB limit. It
  was no leak: after a full garbage collection 81 MB of the heap were in use. But Java was allowed 768 MB of heap and needs about 290 MB besides it, together more
  than the limit. The heap may now take half of the limit (512 MB, [Dockerfile](../../control-service/Dockerfile)). The table is the repeat with that setting; after 5 more
  minutes the memory stayed at 755 MB. The service was never stopped for lack of memory.

### NFR-04, availability of the public platform (running since 30 Dec 2026)

The target is 99 % per month. Google Cloud calls the public health page once a minute from 6 regions; a call passes if the platform answers `UP` (database included)
within 10 s over HTTPS with a valid certificate. Nothing is taken out: deploys and planned restarts count as downtime. [uptime.py](uptime.py) holds the rules and
writes the report. The measured period will be shorter than a month, so the result is a value for that period, not proof of the monthly target.

**Interim value, 1 Jan 2027: 99.927 %** of 13 654 calls in 1.58 days, every minute observed. Two outages of about one minute each, on 31 Dec at 14:22 and 19:36 UTC,
17 and 16 minutes after a merge into `main`, so most likely the restarts of those deployments ([uptime.json](results/uptime.json), [failed calls](results/uptime-failures.csv)). The probe goes on.

### KPI-2, KPI-5 and KPI-6 (cycle 2)

Cycle 2, 2026-12-05, QA stack with 4 workers (1 CPU, 512 MB for k6 each), build = cycle-2 build
([environment-all.json](../execution/cycle-2/environment-all.json)). Raw results: [kpi2.csv](../execution/cycle-2/kpi2.csv),
[kpi2-runs.json](../execution/cycle-2/kpi2-runs.json), [kpi5.csv](../execution/cycle-2/kpi5.csv), [kpi6-allow-list.csv](../execution/cycle-2/kpi6-allow-list.csv). Chart and
summary: [dashboard](../metrics/dashboard.md#kpi-experiments).

| KPI | Result | Target | Met |
|---|---|---|---|
| KPI-2 | worst error of the platform: **0.83 %** for p95, **3.19 %** for p99 (25 runs, 65 k6 outputs, 84 175 requests) | ≤ 5 % | ✅ |
| KPI-5 | **81 of 81** run records complete: every run of cycle 2 (32 completed, 49 cancelled on purpose by KPI-6 and the cases) | 100 % | ✅ |
| KPI-6 | cycle 2 (host allow-list): not allowed **0 of 20** accepted; allowed **20 of 20**; over a limit 0 of 3; at a limit 2 of 2 ([kpi6-allow-list.csv](../execution/cycle-2/kpi6-allow-list.csv)). **Repeated with verified targets**, below | 0 / 20, 20 / 20 | ✅ |

**KPI-6 re-run for US-21** (2026-12-06, a throwaway Compose stack, 2 workers): since then a run may load only a verified target. Never added 0 of 20,
added but not verified 0 of 5, verified 20 of 20, over / at a limit 0 of 3 / 2 of 2. The refusals name the reason and are in the audit log as `run.refused`.
The run of 30 Dec, above, has the same groups and replaces its file.

**KPI-2 per condition, cycle 2** (worst error over 5 runs; mean in brackets):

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

### NFR-09, deployment on a new server (1 Jan 2027)

A new Google Cloud VM (`e2-standard-4`, Ubuntu 24.04), the published images of commit `5916c36`, and only the documented steps
([time-deploy.sh](../../deploy/gcp/time-deploy.sh)). File: [nfr09.json](results/nfr09.json).

| Step | Time |
|---|---|
| The VM and its address are created | 45 s |
| First boot: Docker installed, repository cloned | 118 s |
| Secrets created, images pulled, stack started, 9 public checks passed (HTTPS certificate, UI, health, API refuses anonymous calls) | 74 s |
| **Total** (target: at most 15 min) | **3 min 57 s** |

- **Demo run:** afterwards the author added and verified the Demo Target in the browser and started one run (10 VUs, 60 s, 1 worker). It was
  COMPLETED 61 s after its start. The steps by hand are not in the time above.
- It is one measurement, in one region. The download of packages and images depends on the day, but the value is a quarter of the limit.
- Not in the time: the network, the firewall rules and the SSH key, which were there from the production VM.

### T-10, comparison by hand (2 Jan 2027)

The author compared the 10 pairs with k6's text output only ([design](#t-10--comparison-by-hand)). Files: [manual-judged.csv](results/manual-judged.csv),
[manual.json](results/manual.json), the summaries in [manual-pairs/](results/manual-pairs/).

| | By hand | Platform (KPI-4, 240 verdicts) |
|---|---|---|
| Time to the decision, median (fastest to slowest) | **16.1 s** (8.0 to 25.3) | **0.41 s** (slowest 0.76) |
| Right decisions | 10 of 10 (95 % interval 69–100 %); no slower run missed, no false alarm | see KPI-1 |

- **The comparison itself is quick for a person who knows k6.** The platform's gain is not mainly these 16 seconds: nobody has to be there when a run
  ends, find the two summaries and report the answer to the pipeline. That work was not timed, so the real time by hand is longer.
- **By hand is not less accurate here, because the pairs were clear.** The four slower runs were 37 to 68 % above the older one and the runs with errors
  had 2.9 and 3.5 %. The closest pair was at +7.6 % with a limit of 10 %. The result says nothing about small differences.
- **The two times do not measure the same thing.** By hand: from seeing both summaries to the answer. Platform: from the last worker report to the
  stored verdict, including the merge of the workers' results, which a person could not do from several k6 summaries.
- One person, who chose the rules of the experiment and knows k6's output. The practice pair took 505 s; it does not count, as planned beforehand.
