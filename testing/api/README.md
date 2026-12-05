# API tests (Postman + Newman)

Functional tests of the public API of the Control Service, through Caddy, the way the web app calls it:
session cookie, CSRF token, JSON. The collection is a normal Postman collection: open it in Postman to read
or run it by hand, or run it with **Newman** (Postman's command-line runner) as the pipeline does.

| File | What it is |
|---|---|
| [ltp.postman_collection.json](ltp.postman_collection.json) | The collection: 8 folders, 72 requests, about 240 assertions |
| [qa.postman_environment.json](qa.postman_environment.json) | Environment of the QA stack: `baseUrl`, `adminLogin`. `adminPassword` is empty on purpose |
| [package.json](package.json) | Newman 6.2.3, pinned; `npm test` runs the collection with the CLI and JUnit reporters. No JSON reporter: it would write the environment, the password included, into the report |
| `reports/` (not committed) | `newman-junit.xml` of the last run. The reports of each test cycle are copied to `testing/execution/cycle-N/` |

## Run

Against the QA stack (`sh testing/qa-env.sh up`, 4 workers, https://localhost:18543):

```sh
cd testing/api
npm ci
npm test --silent -- --env-var "adminPassword=$(sh ../qa-env.sh password)"
```

`--silent` keeps npm from echoing the command line, which holds the password. Against another stack: add `--env-var baseUrl=https://host:port`. The stack must have **4 workers** (one request
starts a run on 4) and allow the host `demo-target` (`LTP_RUN_ALLOWED_HOSTS`), like the test and QA stacks do.
`--insecure` (in `npm test`) accepts the self-signed certificate of these stacks.

The pipeline runs the same command in job **5 · Deploy · test environment** against the stack it has just
deployed, with the admin password from that run's random `deploy/.env` (masked in the log). Reports:
artifact `report-api-tests` and "API tests · Postman/Newman" in the run summary.

## Configuration and design

- **No secrets in files.** `adminPassword` is given on the command line only. The users that the suite creates
  get a random password per run (collection pre-request script), and unique names (`suffix`), so the
  suite can run again and again on the same stack without clean-up.
- **CSRF like a browser.** The collection pre-request script sends the `XSRF-TOKEN` cookie back as the
  `X-XSRF-TOKEN` header on every change. Requests with the header `X-Test-Without-Csrf` skip this, to check that
  the server refuses them.
- **Checks on every response** (collection test script): the response time is below 2 s, and the newest CSRF
  token is kept.
- **Order and data.** The folders build on each other: folder 2 signs in, folder 4 creates the scenario that
  folder 6 starts runs with (`scenarioId`), folder 7 creates the users of each role. Waiting for a run uses
  `setNextRequest` with a try counter (`tries`), not fixed sleeps, so the suite is not timing-dependent;
  this is why Newman executes 83 requests for 72 in the collection.
- **Design techniques** (see [test-design.md](../test-design.md)): boundary values for the password and login
  length (folder 3), max requests/s (folder 5) and the run limits (folder 6); a decision table of role × action
  for the roles (folder 7); state transitions of a run (start, cancel, finish) in folder 6.

| Folder | Requirements | What it checks |
|---|---|---|
| 1 · Security without sign-in | NFR-05, US-17 | Health check public; the OpenAPI document lists the API; anonymous API calls refused; the worker protocol not reachable from outside; sign-in without CSRF header refused; wrong password refused |
| 2 · Admin signs in | US-23 | CSRF cookie, sign-in, current user |
| 3 · Users | US-23 | Password length 11 / 12 / 72 / 73 (BVA); login with a space and "!" refused; same login in other letter case refused |
| 4 · Scenarios and immutable versions | US-01, US-02 | Name unique ignoring case, empty name refused; script of 1 MB accepted, 1 MB + 1 byte refused (BVA); new version, same script gives no new version, a save based on an old version refused (409), version 1 unchanged |
| 5 · Run limits | US-22 | Max requests/s 0 / 1 / 100 000 / 100 001 (BVA), then restored |
| 6 · Runs | US-03–05, US-10, US-22 | Host not allowed, scheme, duration 0 and limit + 1, rate limit + 1, VUs < workers, more workers than free (409); a run of 40 VUs on 4 workers: 10 VUs and an own segment each, COMPLETED, consistent cluster results, per-second metrics; cancel a 60 s run within 10 s; cancelling an ended run refused (409) |
| 7 · Roles | US-23 | Decision table role × action: viewer reads but cannot create a scenario, start or cancel a run; developer reads the limits but cannot change them, read the audit log or create users |
| 8 · Audit log | NFR-06 | Refused starts and started runs (with their parameters) are in the audit log |

## Results

| Cycle | Requests | Assertions | Failed | Report |
|---|---|---|---|---|
| 1 | 83 | 239 | 0 | [cycle-1/newman-cli.txt](../execution/cycle-1/newman-cli.txt), [JUnit](../execution/cycle-1/newman-junit.xml) |
| 2 | see [cycle-2.md](../execution/cycle-2.md) | | | [cycle-2/](../execution/cycle-2/) |

The API refused duration 0 already in cycle 1 (folder 6), while the form changed it to 1 s (DEF-02): an
example of why the UI is tested by hand as well ([report.md](../report.md#7-comparison-of-methods)).
