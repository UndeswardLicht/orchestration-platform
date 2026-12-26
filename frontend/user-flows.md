# User flows and navigation

## Navigation map

Every page except the login sits inside the layout: a header with the user's login, role and "Sign out",
and a navigation menu (a side bar from 768 px, a burger menu below). "Audit log" appears only for
administrators, "API tokens" for developers and administrators.

```mermaid
flowchart LR
  start((Open the app)) --> signedIn{Signed in?}
  signedIn -- no --> login[/login/]
  login -- "sign in" --> back[The page asked for, or /scenarios]
  signedIn -- yes --> back

  subgraph App["Layout: header + navigation"]
    live["/live<br/>active runs"]
    scenarios["/scenarios"] --> newScenario["/scenarios/new"]
    scenarios --> scenario["/scenarios/:id<br/>versions · editor"]
    newScenario -- "created" --> scenario
    scenario -- "Start run" --> launch["/runs/new"]
    runs["/runs<br/>filter · pages"] --> launch
    runs --> run["/runs/:id<br/>live results"]
    launch -- "started" --> run
    live --> run
    run -- "scenario link" --> scenario
    targets["/targets<br/>add · verify"]
    launch -. "target not verified" .-> targets
    workers["/workers"]
    settings["/settings<br/>run limits"]
    tokens["/tokens<br/>Developer, Admin"]
    audit["/audit<br/>Admin only"]
    audit -- "run link" --> run
  end

  back --> App
  App -- "Sign out, or session ended (401)" --> login
```

## Flows

### 1. Sign in and come back

1. The user opens any address, for example a link to `/runs/481`.
2. `RequireAuth` asks `GET /api/v1/auth/me`. Without a session it sends the user to `/login` and remembers
   `/runs/481`.
3. The user signs in (`POST /api/v1/auth/login`) and lands on `/runs/481`.
4. When the session ends later (timeout, restart, role changed), the next API call answers 401: the user is
   sent to `/login` with the reason ("Your session has ended. Sign in again.") and comes back afterwards.

### 2. Write a scenario and change it (Developer, Admin)

1. **Scenarios → New scenario**: name, description, k6 script (code editor with a sample, or
   upload a `.js` file). The fields are checked before sending; the server's field errors also appear next
   to the fields.
2. **Create** → the scenario page with version 1.
3. **Edit** the script → **Save as new version**: versions are never changed, each save makes version N+1.
   If someone saved a newer version meanwhile, the page says so and offers to load it.
4. Leaving the page with unsaved changes asks for confirmation.

### 3. Run a load test and follow it

1. From a scenario: **Start run**, or **Runs → Start run**.
2. The form: scenario and version, target URL (a verified target), load profile (virtual users or
   requests per second), duration, workers. It shows the free workers, each worker's share of the load and
   the administrator's limits, and checks the values before sending.
3. **Start run** → `/runs/:id`. The run is QUEUED, then RUNNING, without reloading: the run's live stream
   pushes status changes and every second's metrics (response-time percentiles, requests, errors).
4. **Cancel** (with confirmation) stops the run on every worker: CANCELLING, then CANCELLED.
5. When the run ends, the summary appears (p50, p90, p95, p99 from merged t-digests). About a second later
   the **verdict** follows, without reloading: *Pass* or *Fail* against the scenario's baseline, with one
   row per threshold rule (baseline value, actual value, limit, difference, *Kept* or *Broken*; a card per
   rule below 992 px), or *No baseline* (with how to set one) or *Error* (the run did not complete or could
   not be compared). Then the stream closes. The verdict never changes afterwards; it is also in the run
   header and the run list. The page names the scenario's baseline and draws its p95 as a dashed line in the response-time chart;
   it warns when the baseline ran another version of the script.
   A run that failed says why in words, and **What k6 reported** shows k6's message with the script line. A completed run
   whose script threw errors has the same lines in an orange note, because its results may be useless.
6. **Set as baseline** (Developer, Admin; with confirmation) on a COMPLETED run with complete results makes
   it the scenario's baseline: later runs are compared with it. The confirmation names the baseline it
   replaces and warns about many failed requests or a lost worker. The run gets a **Baseline** badge here and
   in the run list; the scenario page lists every baseline, the replaced ones too. A scenario without
   threshold rules gets two with its first baseline: p95 ≤ baseline + 10 % and error rate ≤ baseline + 1
   percentage point; the confirmation says so.
7. **Threshold rules** on the scenario page (Developer, Admin) say how far a later run may be from the
   baseline: **Add rule** asks for the metric (p95, p99, mean response time, error rate, requests per second),
   the direction (chosen with the metric: at least for throughput, at most for the rest) and the tolerance in
   percent of the baseline or absolute (ms, req/s; the error rate in percentage points), and shows the
   condition as it will be checked. Out-of-range values are named at the field before sending; a second rule
   for the same metric and direction is refused with the rule to change instead. **Change** and **Delete**
   (with confirmation) are on each rule; the last rule of a scenario with a baseline cannot be deleted.
8. **Runs** lists all runs, newest first, with their verdict, filters (status, verdict, dates) and pages; a scenario's page has the same list for its own runs (**Run history**), so its failed runs are one filter away; **Live** shows every
   active run.
9. To see what got worse, **tick two runs** in a scenario's run history and press **Compare** (the bar stays in view while
   the list scrolls), or press **Compare with the baseline** on an ended run. The page shows each metric of both runs, the
   difference in percent and whether it is better, worse or about the same, warns when the runs were set up differently or
   did not complete, and draws the p95 of both over time. Every role may compare.
10. To see whether a scenario gets slower little by little, open it: **p95 trend** draws the p95 of its last 20 runs (10, 50 or
   100 are a choice, kept in the address) with the baseline as a dashed line, and says how far the newest run is from it.
   A run with the verdict Warn or Fail and one that did not complete have their own shapes; a hollow mark ran with another
   load, duration, number of workers or target. **Show the values** lists the same runs with links. New runs appear by
   themselves.

### 4. Verify a target (Developer, Admin)

1. **Targets → Add host**.
2. The page shows a DNS TXT record and a file URL with a token. The owner of the host publishes one of them.
3. **Verify now** → VERIFIED. Only verified hosts can be load-tested; a start against another host is
   refused with a link to Targets.
4. **Delete** on the card names the tests that are loading the host now, with links, because confirming cancels them. Their
   run pages then say that the target was deleted, and by whom.

### 5. Get an API token for CI (Developer, Admin)

1. **API tokens**: name the token after the pipeline that will use it, choose when it expires (30 days,
   90 days by default, 1 year, or never).
2. **Create token** → the token appears once, with a copy button. The user stores it as a secret of the
   pipeline and confirms **I have copied it**; afterwards only its prefix (`ltp_` and 8 characters) is shown.
3. The pipeline calls the API with `Authorization: Bearer <token>`. The list shows when the token was last
   used.
4. **Revoke** (with confirmation) → REVOKED: the next call with the token is refused (401).

### 6. Administer (Admin)

- **Settings**: run limits (most requests per second, longest duration, k6 container CPUs and memory per
  worker, warm-up). Other roles see the values read-only.
- **Audit log**: who did what and when (run starts and refusals, changes of limits and users, failed sign-ins),
  filtered by action, user and dates, 50 per page. Filters are in the address, so a filtered view can be
  shared.
- **Workers**: every worker with status, last heartbeat and resources, and the free capacity.

## What each role sees

| | Viewer | Developer | Admin |
|---|---|---|---|
| Scenarios, runs and their verdicts, live, targets, workers, settings | read | read | read |
| Create scenarios and versions, start and cancel runs, set baselines, add, change and delete threshold rules, add and verify targets | — | ✓ | ✓ |
| API tokens (acting with Developer rights at most) | — | ✓ | ✓ |
| Change run limits | — | — | ✓ |
| Audit log | — | — | ✓ |

Buttons a role may not use are hidden; the Control Service checks the role on every call anyway, and a
refused call shows the "Not allowed" toast. For a Viewer, the server masks other users' logins and the
secret parts of target URLs.
