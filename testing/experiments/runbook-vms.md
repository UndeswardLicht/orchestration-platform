# Runbook: the KPI-3 experiment on separate VMs

KPI-3 asks whether the platform gets faster with more workers. On one machine the workers, the Demo Target and
the platform share the same CPUs, so the answer would be about that machine. Here every part has a VM of its own:

```mermaid
flowchart LR
    you["Your machine<br/>kpi.py kpi3 --site site.toml"]
    subgraph net["Google Cloud network ltp-net (private 10.10.0.0/24)"]
        platform["ltp-vm · 2 vCPU<br/>Caddy, Control Service, PostgreSQL"]
        target["ltp-exp-target · 2 vCPU<br/>Demo Target"]
        w["ltp-exp-worker-1 … 4 · 1 vCPU each<br/>worker + its k6"]
    end
    you -->|"HTTPS: start runs, read results"| platform
    you -->|"SSH: docker kill / start"| w
    w -->|"8080: heartbeats, metrics"| platform
    w -->|"8090: load"| target
    platform -->|"80: ownership check (US-21)"| target
```

8 vCPUs in total, exactly what the free trial lets run at once. Ports 80, 8080 and 8090 are open inside the
network only. The extra VMs cost about $0.30 per hour together.

| Who | Time |
|---|---|
| You | about 30 minutes: 15 before, 10 after, a look now and then |
| The machines | `scale` with 5 rounds about 2 h, `kill` with 10 repetitions about 25 min |

## Before

1. **The platform runs on the VM** ([deploy/gcp](../../deploy/gcp/README.md)) with a version that has
   `deploy/docker-compose.experiment.yml` (this runbook is on `main` and was deployed).
2. **Nobody needs the site** for these hours: its own workers and Demo Target are stopped, and the VM gets smaller.
3. **Switch CD off**, so a push to `main` does not undo the set-up: GitHub → *Settings → Secrets and variables →
   Actions → Variables* → `LTP_DEPLOY_ENABLED` = `false`.
4. **Make the platform VM smaller** (4 → 2 vCPUs; the site is down for about 2 minutes, the stack starts by itself):

   ```sh
   Z="--zone europe-west1-b"
   gcloud compute instances stop ltp-vm $Z
   gcloud compute instances set-machine-type ltp-vm $Z --machine-type e2-standard-2
   gcloud compute instances start ltp-vm $Z
   ```

5. **Create the VMs and join them** (Git Bash, repository root). `create` stops with an explanation if the vCPUs do
   not fit. `connect` waits for the VMs' first boot (about 3 minutes):

   ```sh
   export GCP_PROJECT=<project id>
   bash deploy/gcp/experiment-vms.sh create
   bash deploy/gcp/experiment-vms.sh connect        # writes testing/experiments/site.toml
   ```

   The images must be public in GHCR (or run `docker login ghcr.io` on each VM first,
   [server README, step 2](../../deploy/server/README.md#2--let-the-vm-pull-the-images)).

The VMs **delete themselves after 12 hours** (`EXPERIMENT_HOURS`), so a forgotten one costs a few dollars, not the credit.

## Run

```sh
S="--site testing/experiments/site.toml"
# 1. About 10 minutes: does it all work, and what does one worker hold with 0.3 CPU for its k6?
python testing/experiments/kpi.py kpi3 $S --part scale --worker-counts 1 --reps 1 --k6-cpus 0.3 --first-rate 150 --out /tmp/kpi3-check
# 2. The experiment: 5 rounds with 1, 2 and 4 workers, with the --k6-cpus chosen as below
python testing/experiments/kpi.py kpi3 $S --part scale --k6-cpus 0.3 --first-rate 150
python testing/experiments/kpi.py kpi3 $S --part kill         # 10 repetitions
python testing/experiments/kpi.py kpi1 $S                     # optional: KPI-1 and KPI-4 on the same VMs, about 5 h
```

A short loss of your internet connection does no harm: the script waits and goes on. If the script itself was stopped, repeat the same
command with `--resume` ([Interruptions](README.md#interruptions)). Keep the VMs' 12 hours in mind.

**Why smaller load generators.** The Demo Target needs 0.4 to 0.7 CPU per 1 000 requests/s (measured in the dry run on a
laptop; a cloud vCPU is slower), so its 2 vCPUs are full at about 3 000 requests/s, while one k6 with a whole CPU
already makes about 2 400. Four of them would only measure the target. Choose `--k6-cpus` so that **4 × what one worker holds
stays below about 2 000 requests/s**. The efficiency compares 4 workers with 1 worker of the same size, so the
size itself does not matter, but the thesis must name it (it is in `environment-kpi3-scale.json`).

**Watch the Demo Target while 4 workers are loading it**, to be sure:

```sh
gcloud compute ssh ltp-exp-target $Z --command "docker stats --no-stream"      # below about 150 % of its 200 %
gcloud compute ssh ltp-exp-worker-1 $Z --command "docker stats --no-stream"    # here the k6 container should be the busy one
```

Write what you see into the notes of the run. If the target is busier than that, repeat `scale` with a smaller `--k6-cpus`.

## After

1. Results are in `testing/experiments/results/`: `kpi3-probes.csv`, `kpi3-scale.csv`, `kpi3-kill.csv`,
   `environment-kpi3-scale.json`, `environment-kpi3-kill.json`, `kpi3-scale-state.json`, `kpi3-kill-state.json`. Commit them.
2. **Delete the VMs and put the platform back** (its own workers and Demo Target start, port 8080 closes):

   ```sh
   bash deploy/gcp/experiment-vms.sh delete
   bash deploy/gcp/experiment-vms.sh status         # only ltp-vm is left
   ```

3. Platform VM back to 4 vCPUs (step 4 with `e2-standard-4`), `LTP_DEPLOY_ENABLED` = `true`.

## If something goes wrong

| What you see | Why, and what to do |
|---|---|
| `create`: *Quota 'CPUS_ALL_REGIONS' exceeded* | Another VM is running in the project. `gcloud compute instances list`, stop it |
| `connect`: *… is not ready after 7 minutes* | `gcloud compute instances get-serial-port-output ltp-exp-worker-1 $Z \| grep -i cloud-init`; repeat `connect` |
| `connect`: *unauthorized* or *denied* when pulling | The GHCR images are private: make them public or sign in on that VM |
| Workers do not appear on the Workers page | On the worker: `docker logs ltp-worker-1`; `curl -s http://<platform private ip>:8080/actuator/health` must answer |
| *… could not be verified* | The Control Service must reach port 80 of the target: is the rule `ltp-net-allow-experiment` there? |
| The script stopped in the middle of `scale` | Repeat the command with `--resume`. This also puts the platform's rate limit and k6 CPUs back if your machine went off before the script could. To give up instead, set both back in *Settings* (`limitsBefore` in `kpi3-scale-state.json`) |
| The script stopped in the middle of `kill` | Repeat the command with `--resume`: it starts the killed worker again and does the missing repetitions |
| The VMs were deleted by the time limit | Run `delete` anyway: it removes the rules and puts the platform back |
