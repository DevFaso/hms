# Pharmacy Dispense — Performance Baseline

## Go-live registration, consultation and billing scripts (C-O2)

The scripts `scripts/perf/registration-k6.js`, `consultation-k6.js` and
`billing-k6.js` add reproducible load profiles. These are **proposed acceptance
targets, not measurements**: Codex has not run them on dev. Claude owns the dev
run and records the commit, fixture set, hardware, concurrency and measured
percentiles before any scorecard PASS.

Each profile ramps to 10 concurrent users over 30 seconds, holds for 2 minutes,
then ramps down for 30 seconds. Proposed server targets: read p95 below 1 second,
synthetic draft creation p95 below 2 seconds and HTTP failures below 1%. Start
with one virtual user when checking fixtures; agree a peak-load profile with
operations before increasing concurrency. Browser startup is measured separately:
visible loading feedback within 3 seconds under Slow 3G, with a slow-connection
message after 20 seconds. That target does not promise interactive startup in
3 seconds or change the pharmacy targets below.

The default is read-only. Set `BASE_URL` explicitly to localhost `/api` or
`https://dev.e-keneya.com/api`; other hosts and redirects are refused. Supply a
test `AUTH_TOKEN` and fixture `HOSPITAL_ID` via the process environment. Tokens,
response bodies and real patient fixtures must never be committed or printed.

Example after the owner has approved the dev load window:

```powershell
# AUTH_TOKEN and HOSPITAL_ID are supplied privately to this process.
$env:BASE_URL = 'https://dev.e-keneya.com/api'
k6 run scripts/perf/registration-k6.js
k6 run scripts/perf/consultation-k6.js
k6 run scripts/perf/billing-k6.js
```

Synthetic writes require all of `ALLOW_SYNTHETIC_WRITES=yes`, a unique `RUN_ID`,
`MOCK_GATEWAYS_CONFIRMED=yes` and `FIXTURE_FILE` pointing to a private JSON
request fixture. This flag is the operator's assertion, not a remote check:
verify that SMS/e-mail gateways are mocked before opting in. Use an isolated
fixture hospital and a suitably scoped test role (receptionist, doctor or
accountant respectively), never real patient data. Each fixture can contain
`{{RUN_ID}}`, `{{VU}}` and `{{ITER}}` to make identifiers unique. Registration
fixtures must use synthetic identity/contact data; consultation fixtures must
refer only to seeded synthetic patients, staff and departments. Billing fixtures
must explicitly have `status: "DRAFT"`; the script refuses any other status.
No script posts payments, checkout, refunds or insurance settlements, retries
writes automatically, or deletes records. The dev owner plans fixture cleanup
and verifies outbound communications before and after the run.

Each script uses the actual list/create controller paths (`/patients`,
`/encounters`, `/billing-invoices/hospital/{hospitalId}` and
`/billing-invoices`). Save aggregate k6 metrics with the acceptance evidence;
the scripts discard response bodies and label metrics by fixed operation names.

## Portal first load on a slow link (go-live O2, QA D4062)

QA round 79 (2026-11-26) found the sign-in page slow on a poor connection:
first feedback after 3.7 to 5.7 s and a usable form after about 25 s on a
simulated 400 kbit/s, 400 ms link.

**Proposed targets (owner to agree):**

| Link                              | First visible feedback | Sign-in form usable |
| --------------------------------- | ---------------------- | ------------------- |
| 400 kbit/s, 400 ms                | 3 s or less            | 10 s or less        |
| "Fast 3G" (1.6 Mbit/s, 150 ms)    | 3 s or less            | 5 s or less         |

**How to measure.** `hospital-portal/scripts/measure-first-load.mjs` serves the
built portal as the image's nginx does (gzip level 6, the same cache headers),
opens `/login` in a cold Chromium under Chromium's own network throttle and
prints the median of the runs, with every file downloaded before the form was
usable:

```bash
cd hospital-portal
npm run build                      # not a bare `ng build`: the npm hook writes the boot strings
npm run perf:first-load            # both links, 3 cold runs each
npm run perf:first-load -- --runs 5 --profile slow --json first-load.json
npm run perf:first-load -- --lang en --no-remote-fonts
```

"Usable" means the user-name field is on screen and enabled, its label shows
real words, and the boot screen is gone. The throttle caps bandwidth and adds a
fixed delay per request; it has no TLS handshake, packet loss or slow start, and
the server is local. Read the numbers as a comparison between two builds, not as
what a given phone will see: QA's 25 s on the deployed site became about 15.7 s
in this harness for the same code.

**Measured 2026-12-13** (production build, French, median of 5 cold runs, Google
fonts reached for real):

| Link               | Measure              | Before   | After   | Target |
| ------------------ | -------------------- | -------- | ------- | ------ |
| 400 kbit/s, 400 ms | first feedback       | 0.51 s   | 0.54 s  | 3 s    |
| 400 kbit/s, 400 ms | sign-in form usable  | 15.7 s   | 7.4 s   | 10 s   |
| 1.6 Mbit/s, 150 ms | first feedback       | 0.22 s   | 0.23 s  | 3 s    |
| 1.6 Mbit/s, 150 ms | sign-in form usable  | 4.5 s    | 2.3 s   | 5 s    |

Bytes on the wire before the form is usable: 643 kB before, 251 kB after.

| What                                   | Before  | After                      |
| -------------------------------------- | ------- | -------------------------- |
| Application code (main, polyfills, sign-in page) | 228 kB  | 228 kB          |
| Language file                          | 280 kB  | 8 kB (boot strings)        |
| Monitoring SDK (Faro)                  | 71 kB   | after the first screen     |
| Inter font file                        | 49 kB   | after the first screen     |
| Styles, page, font stylesheets         | 15 kB   | 15 kB                      |

**What changed.**

- _Boot strings._ `scripts/build-i18n-boot.mjs` writes, before every build,
  `assets/i18n/boot/<lang>.json`: the namespaces the sign-in page and the
  always-loaded shell code can show (`BOOT_KEYS`). Opened on `/login`, the
  portal starts from that file; the whole language file is downloaded once the
  form is up, while the reader types, and merged. Every route but `/login`
  waits for that merge, so no other screen can show a raw key
  (`shared/i18n/boot-first-translate-loader.ts`, `withFullTranslations` in
  `app.config.ts`). Opened anywhere else, the whole file is read at once, as
  before. `scripts/i18n-boot.test.mjs` fails when code loaded with the sign-in
  page uses a string outside `BOOT_KEYS`.
  When the whole file cannot be downloaded (asked for three times, or no answer
  within 30 s), the route stays closed and a retry screen worded from the boot
  strings takes its place (`shared/i18n/language-retry.component.ts`): a page
  is never opened on the boot strings alone.
- _Nothing waits in line._ `index.html` asks for the boot strings with the
  scripts, and `main.ts` asks for the sign-in page's code as soon as it runs,
  instead of after the language file and the start-up checks.
- _First screen first._ The monitoring SDK, the web fonts (first visit only)
  and the rest of the language file start when the first route has settled
  (`core/first-screen.ts`). Errors raised before the SDK starts are kept and
  handed to it. A browser that already has the fonts switches them on at once.

**Not done** (each would need its own change): the 165 kB main bundle is
Angular itself for about 70 % and the sign-in library for about 10 %; the
sign-in page's thirteen small chunks arrive in three round trips; nginx serves
gzip, not Brotli (the image has no Brotli module); the 317 kB icon font is
still one file. The first page after sign-in was not measured here.

---

> Roadmap row: **v1.0 / Pharmacy / T-72 perf baseline** ([`docs/roadmap.csv`](../roadmap.csv))
>
> What this is: a recorded, reproducible measurement of how the dispense path
> behaves under a realistic peak load (50 concurrent virtual pharmacists). The
> numbers below are the floor we promise — any future change that regresses them
> by more than 15 % must be discussed in the PR before merge.

## Headline numbers (target)

| Operation | Endpoint | p95 target | Why this number |
| --- | --- | --- | --- |
| Browse the work queue | `GET /pharmacy/dispense/work-queue` | **< 800 ms** | Pharmacist refreshes this constantly; perceptible UI lag begins around 1 s. |
| Open one prescription | `GET /pharmacy/dispense/prescription/{id}` | **< 800 ms** | Same UX justification — opening a card should feel instant. |
| Dispense (write) | `POST /pharmacy/dispense` | **< 1500 ms** | Includes stock decrement + `Dispense` insert + audit event emit; some headroom is fine. |
| HTTP error rate (overall) | — | **< 1 %** | A pharmacist losing one in a hundred clicks is unacceptable. |

These are server-side timings as reported by k6 (`http_req_duration`). Browser
RUM measured via Faro should land within ~50 ms of these on a healthy LAN.

## Load model

The baseline simulates the agreed peak of **50 concurrent dispensers per
hospital cluster**:

- 1 minute ramp 0 → 50 VUs
- 3 minutes hold @ 50 VUs (the actual measurement window)
- 30 second ramp down

Within that window three scenarios run in parallel, weighted to mirror what the
[Faro RUM dashboard](https://grafana.bitnesttechs.com/d/hms-pharmacy-rum) shows
during a typical morning shift:

| Scenario | Executor | VUs | Operation | Share |
| --- | --- | --- | --- | --- |
| `work_queue_browse` | ramping | 0 → 50 | `GET /pharmacy/dispense/work-queue` | ≈ 60 % |
| `get_dispense_by_id` | ramping | 0 → 50 | `GET /pharmacy/dispense/prescription/{id}` | ≈ 30 % |
| `post_dispense` | constant | 5 | `POST /pharmacy/dispense` | ≈ 10 % |

The write scenario is intentionally smaller (5 VUs) because each call mutates
stock — a 50-VU write storm would deplete the seeded lot in seconds and start
returning expected `400 insufficient stock` responses, which would be noise in
the latency distribution.

## Reproducing the baseline

### Local (against a `docker-compose up` backend)

```bash
brew install k6   # or apt-get install k6 / choco install k6
k6 run \
  -e BASE_URL=http://localhost:8081 \
  -e AUTH_TOKEN="$(./scripts/seed-keycloak.ps1 -PrintTokenFor pharmacist)" \
  -e PRESCRIPTION_ID=00000000-0000-0000-0000-000000000001 \
  -e PATIENT_ID=00000000-0000-0000-0000-000000000002 \
  -e PHARMACY_ID=00000000-0000-0000-0000-000000000003 \
  -e STOCK_LOT_ID=00000000-0000-0000-0000-000000000004 \
  -e MEDICATION_CATALOG_ITEM_ID=00000000-0000-0000-0000-000000000005 \
  scripts/perf/dispense-baseline.js
```

The IDs map to the seeded fixtures in
[`hospital-core/src/main/resources/db/migration`](../../hospital-core/src/main/resources/db/migration);
update them when the seed migration changes.

### Read-only smoke (no seeded fixtures)

If you don't have seeded IDs, omit them. The script auto-detects this and skips
the `post_dispense` scenario, running the two read scenarios only:

```bash
k6 run -e BASE_URL=https://dev.e-keneya.com/api \
       -e AUTH_TOKEN="$KC_PHARMACIST_JWT" \
       scripts/perf/dispense-baseline.js
```

This is what the manual `perf-baseline` GitHub Actions workflow runs against
dev — see [`.github/workflows/perf-baseline.yml`](../../.github/workflows/perf-baseline.yml).

### CI invocation

The workflow is `workflow_dispatch` only — it never runs on push, because environment
credentials must not be exposed in PR runs from forks. Trigger it from the
Actions tab and pass the environment (`dev` or `prod`) as input. Output:

- A one-line summary in the workflow log (`[perf-baseline] work_queue_p95=…`).
- The full k6 JSON summary uploaded as the `perf-baseline-summary` artifact.

## Recorded results

> Re-run after every infra change (DB upgrade, JVM flag tweak, Hikari pool
> resize). Append a row — never delete — so we can see drift.

| Date | Branch / commit | Environment | Work-queue p95 | Get p95 | Post p95 | HTTP fail % | Notes |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 2026-05-10 | `feat/v1.0-finishing-rows-4-5-6-8` | UAT (initial) | _to be filled by first scheduled run_ | | | | First baseline. |

## What we deliberately do **not** measure here

- **Cold start** — k6 pre-warms with a 1-minute ramp; we want steady-state numbers.
  Cold-start is tracked separately in the Railway service health check.
- **End-to-end browser timing** — that is Faro RUM's job; this script is
  back-end / API-only.
- **Database internals** — slow query analysis lives in the
  [Grafana Postgres dashboard](https://grafana.bitnesttechs.com/d/hms-pg-slow);
  this script will surface the symptom (latency spike) but not the cause.

## Related runbooks

- [Grafana observability](../runbooks/grafana-observability.md) — where these
  metrics show up in dashboards.
- [Pharmacy runbook](../pharmacy-runbook.md) — operational context for the
  dispense workflow being measured.
