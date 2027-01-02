# Disaster Recovery Runbook

> v2.0, 2026-12-05. Go-live scorecard line **O3**: "an isolated restore
> recovers records, documents and images within the agreed RTO/RPO".
>
> v1.0 of this page described Railway snapshots that were not switched on at
> the time, used service names that are not the real ones and listed 15
> encrypted columns. This version describes what runs today and how to restore
> it. Read the live state with § 1.2 before trusting any line of it.
>
> Companion pages:
> - [`dr-prod-restore-drill.md`](./dr-prod-restore-drill.md): the drill
>   checklist (steps, timings, evidence, tear-down).
> - [`dr-drill-log.md`](./dr-drill-log.md) and `scripts/restore/`: the
>   offline restore tooling (#1313) for a restore on a workstation.
> - [`object-storage.md`](./object-storage.md): the uploads bucket.
> - [`clamav.md`](./clamav.md): the scanner service.
> - [`railway-config-as-code.md`](./railway-config-as-code.md): `.railway/railway.ts`.
> - [`incident-response.md`](./incident-response.md): who decides, who is told.

## When to use this runbook

| Situation | Section |
|---|---|
| Rows deleted or corrupted, bad migration, a table dropped | § 3.1 (point-in-time restore into a new service) |
| A database volume is lost or the database will not start | § 3.5 (volume backup, last resort) |
| Uploaded documents or images deleted or overwritten | § 4 (uploads) |
| Scanner or Redis lost | § 5 |
| One application service broken, data fine | § 6 (redeploy) |
| Whole Railway project or account lost | § 7 (rebuild) |
| Encrypted fields unreadable after a restore | § 8 (keys) |

Never restore **over** a running prod service. Every procedure below restores
into a **new** service, verifies it, and only then moves traffic. The damaged
original is kept, untouched, for the incident review.

---

## 1. What exists today

### 1.1 Inventory

Railway project `e-keneya`, environment `prod` (dev has the same shape with
`-dev` names). Names as shown by `railway service list -e prod`.

| Asset | Where | Durable state | Protection | Restore path |
|---|---|---|---|---|
| Application DB | `hms-Postgres-prod`, PostgreSQL **17**, volume `postgres-volume` | all clinical, billing and audit data | Railway **point-in-time recovery (PITR)**: continuous WAL archive into the Railway bucket `Postgres-PITR` plus a daily base backup; and a daily volume backup schedule | § 3.1 |
| Keycloak DB | `hms-keycloak-prod-db`, PostgreSQL **18**, volume `postgres-volume-vFKN` | realms, clients, users, credentials | same as the application DB | § 3.1, then § 3.4 |
| Uploads | Cloudflare R2, the bucket named by `S3_BUCKET` on `hms-backend-core` | documents, images, photos, attachments, FHIR exports (`object-storage.md`) | a second R2 bucket with a **90-day bucket lock**; one full copy taken 2026-11-26; the scheduled copy is `.github/workflows/uploads-backup-copy.yml` (§ 4.1, **not enabled yet**) | § 4.2 |
| Scanner | `clamav-prod`, volume at `/var/lib/clamav` | **none**: signature files only, downloaded again by freshclam | none needed | § 5.1 |
| Redis | `Redis` (Redis 8.2, volume `redis-volume`) | **none durable**: sign-out token blacklist, login-attempt counters, idle-session timestamps | none needed | § 5.2 |
| Backend, frontend, Keycloak | `hms-backend-core`, `hms-frontend-prod`, `hms-keycloak-prod` | none: images built from `main` | git | § 6 |
| Build and deploy settings | `.railway/railway.ts` | config | git | § 6.3, § 7 |
| Variables and secrets | Railway dashboard (`railway.ts` declares `variables: { managed: false }`) | keys, credentials | the owner's escrow outside Railway (§ 8.1, **to be confirmed by the owner**) | § 8 |
| Old uploads volume | `hospital-core-volume`, detached, about 1 GB | pre-R2 copies of uploads | none | not a backup; delete only with the owner's OK |

Not durable by design: tenant purge archives (JVM temp directory) and
in-flight FHIR bulk-export scratch files (`object-storage.md`).

### 1.2 Read the state (read-only commands)

```bash
# PITR status, coverage and "Restorable up to"
railway postgres pitr status        -s hms-Postgres-prod    -e prod
railway postgres pitr status        -s hms-keycloak-prod-db -e prod
# Automatic base-backup schedule and its retention
railway postgres pitr schedule list -s hms-Postgres-prod    -e prod
railway postgres pitr schedule list -s hms-keycloak-prod-db -e prod
# Base backups that exist
railway postgres pitr backup list   -s hms-Postgres-prod    -e prod
railway postgres pitr backup list   -s hms-keycloak-prod-db -e prod
# Services of the environment
railway service list -e prod
```

What these showed on **2026-12-05, about 11:50 UTC**:

| | `hms-Postgres-prod` | `hms-keycloak-prod-db` |
|---|---|---|
| PITR | enabled, bucket wired, archiver enabled | enabled, bucket wired, archiver enabled |
| Base backup sets | 9, latest 2026-12-04 21:03 UTC | 9, latest 2026-12-04 21:03 UTC |
| Schedule | DAILY, retention 518,400 s (**6 days**) | DAILY, retention 6 days |
| Restorable up to | about **1 minute** before the reading | the **last base backup**, about 15 h before the reading |

Two consequences for § 2:

- The **recovery window is 6 days.** Damage noticed later cannot be rolled
  back from Railway. Weekly (kept 27 days) and monthly (kept 89 days) volume
  backup schedules can be added next to the daily one.
- The Keycloak DB writes little, so its restorable point trails: at that
  moment it was the daily base backup. The drill measures it; if the agreed
  RPO is under a day, check the Keycloak DB's `Restorable up to` in every
  drill.

### 1.3 `.railway/railway.ts` and DR

- Railway does not read `railway.ts` during a deploy. It changes prod only
  when someone runs `railway config apply` (`railway-config-as-code.md`;
  never without the owner).
- **Apply deletes every resource of the environment that the file does not
  list.** So:
  - a service created by a restore (`*-restored-*`) must be **deleted by
    hand** at tear-down, or added to the file if it becomes the live
    database. Never run apply while one exists that is not in the file;
  - `clamav-prod` runs in prod but is **not** in `prodResources()` on
    `develop` at the time of writing; #1503 adds it with its volume. Until
    that is merged, an apply against prod would plan to delete it. Treat any
    `Delete` line in `railway config plan` as a stop.
- After a project loss (§ 7), `railway.ts` recreates services, databases,
  volumes and buckets; data comes from the backups, variables from the escrow.

---

## 2. RPO / RTO: options (the owner decides)

RPO = how much recent work may be lost. RTO = how long until staff work again
on restored data. Measured so far: the 2026-11-26 dev drill restored a 29 MB
database and its files into isolated containers in **3 min 29 s** of machine
time. The prod database volume is about 1.2 GB, so the prod drill re-measures.

| | **A. RPO 24 h / RTO 4 h** | **B. RPO 1 h / RTO 1 h** (recommended) | C. RPO ≈ 0 / RTO 15 min |
|---|---|---|---|
| Application DB | daily base backup | **PITR**, already on (restorable to about 1 min) | Railway HA cluster (replicas, automatic failover) plus PITR |
| Keycloak DB | daily base backup | PITR, plus a drill check that `Restorable up to` stays within 1 h; otherwise its RPO is the daily backup (realm configuration is also in git) | HA cluster |
| Uploads | copy job, **daily** | copy job, **hourly** (same workflow, `UPLOADS_BACKUP_CADENCE=hourly`) | bucket replication or dual writes in the application (code change) |
| Retention | daily, 6 days | daily 6 days **+ weekly 27 days + monthly 89 days** | as B |
| Restore | § 3.1 by an engineer, within a working day | § 3.1 rehearsed; the drill checklist timed and kept current | automatic failover; restores only for logical damage |
| Who must be reachable | owner within a working day | owner or engineer within 15 minutes (the phone alert already set up in Grafana IRM) | a staffed on-call rota |
| Running cost (estimate at today's sizes) | already paid: PITR archive and daily backups (incremental, billed at Railway's volume price); second R2 bucket of a few GB at R2's storage price; GitHub Actions minutes are free on a public repository | A + weekly/monthly backups (incremental, a few GB at volume price: a few USD a month); 24 short copy runs a day, still free; R2 operations far inside the free tier | at least doubles the two databases' compute and storage bill, plus days of development for file replication |
| Work to reach it | enable the copy job | A + two schedules in the dashboard + one drill finishing under 45 min | days of work + a higher monthly bill |

**Recommendation: B.** Most of it already runs (PITR on both databases, a
locked second bucket). What remains is enabling the copy job hourly, adding
the weekly and monthly schedules, and one drill that proves the restore ends
well inside the hour. With A, a clinic could lose a full day of consultations,
prescriptions and payments and have to re-enter them from paper. C costs more
than a first hospital needs.

Not covered by any option: loss of the **Railway account itself** (every
Railway backup sits in the same account). § 7 relies on the monthly encrypted
dump of § 3.6, kept by the owner outside Railway. It costs about 15 minutes of
owner time a month and is recommended with every option.

**Decision (owner):** option **B** (RPO 1 h / RTO 1 h), agreed on 2026-12-05 by the
project owner. Recorded on scorecard line O3. Still to do for B: enable the
hourly uploads copy (§ 4.1), add the weekly and monthly backup schedules on
both prod databases, and pass one prod restore drill.

---

## 3. Database restore

### 3.1 Point-in-time restore into a NEW service (default path)

The restore creates a **new** Postgres service in the same environment. The
running database is not touched and stays up.

1. **Pick the moment** just before the damage (UTC, RFC 3339). Check it lies
   between the oldest base backup and `Restorable up to`
   (`railway postgres pitr status`, § 1.2).
2. **Restore** (same for `hms-keycloak-prod-db`):

   ```bash
   railway postgres pitr restore -s hms-Postgres-prod -e prod \
     --at 2026-12-05T10:00:00Z \
     --new-service-name hms-Postgres-restored-20261205-1000
   ```

   Note the start time. Wait until the new service is SUCCESS
   (`railway service list -e prod`). Add **no** TCP proxy and **no** public
   domain to it.
3. **Verify** with § 3.2 before anything points at it.
4. **Cut over** (incident only, never in a drill): § 3.3.
5. Keep the damaged database **stopped but not deleted** until the incident
   review closes.

### 3.2 Verification queries

Run them **inside Railway** so no data leaves it, and read aggregates only.
Open a shell in the restored service and start `psql` there; the connection
string stays inside the container and is never printed:

```bash
railway ssh -s hms-Postgres-restored-20261205-1000 -e prod
# then, inside the container:
psql "$DATABASE_URL" -X
```

```sql
SET default_transaction_read_only = on;

-- 1. Liquibase: latest changesets equal the release that was live at the restore point; lock free
SELECT id, filename, dateexecuted FROM databasechangelog ORDER BY orderexecuted DESC LIMIT 3;
SELECT locked FROM databasechangeloglock;

-- 2. Diagnostic only: the newest audit event in the copy. The recovery point is verified with
--    watermarks written before and after the target (dr-prod-restore-drill.md, A1-B5)
SELECT max(event_timestamp) FROM support.audit_event_logs;

-- 3. Exact rows per table (table names and counts only)
SELECT table_schema || '.' || table_name AS tbl,
       (xpath('/row/c/text()', query_to_xml(format('SELECT count(*) AS c FROM %I.%I',
              table_schema, table_name), false, true, '')))[1]::text::bigint AS row_count
FROM information_schema.tables
WHERE table_type = 'BASE TABLE' AND table_schema NOT IN ('pg_catalog', 'information_schema')
ORDER BY 1;

-- 4. Schema objects
SELECT (SELECT count(*) FROM pg_indexes WHERE schemaname NOT IN ('pg_catalog','information_schema')) AS indexes,
       (SELECT count(*) FROM pg_constraint c JOIN pg_namespace n ON n.oid = c.connamespace
         WHERE n.nspname NOT IN ('pg_catalog','information_schema')) AS constraints,
       (SELECT count(*) FROM pg_sequences) AS sequences;

-- 5. Stored files the copy refers to (count per table; the keys themselves are not shown)
SELECT 'clinical.patients.photo_file_path', count(photo_file_path) FROM clinical.patients;
```

Save the output of queries 1, 2 and 4 and the table of query 3 as evidence
(table names and numbers only; no row content).

How to judge them against the source (in a drill, the same read-only queries
run on `hms-Postgres-prod`):

- query 1 and 4: **equal**, unless a release went out after the restore point;
- query 3: every count in the copy **≤** the source (prod kept writing); a
  table that is larger in the copy, or empty in the copy and not in the
  source, is a failure;
- query 2: diagnostic; the recovery point and RPO come from the watermarks
  of the drill checklist (B5), and the files from its D1 check.

Keycloak DB (same way, in the restored Keycloak service):

```sql
SET default_transaction_read_only = on;
SELECT name, enabled FROM realm ORDER BY 1;
SELECT count(*), to_timestamp(max(created_timestamp) / 1000) FROM user_entity;  -- diagnostic only
SELECT count(*) FROM client;
```

Encrypted fields: the copy carries the same ciphertext, readable only by a
backend that has the **same** `APP_ENCRYPTION_KEY` and `TOTP_ENCRYPTION_KEY`
(§ 8). The row-level proof is step C of the drill checklist.

### 3.3 Cut-over (incident only)

1. Announce the window (`incident-response.md`).
2. On `hms-backend-core`, point `SPRING_DATASOURCE_URL` (and `LIQUIBASE_URL`
   if it is set), `SPRING_DATASOURCE_USERNAME` and `SPRING_DATASOURCE_PASSWORD`
   at the restored service with Railway **reference variables** to that
   service, so no value is copied by hand. For Keycloak, the same with
   `KC_DB_URL`, `KC_DB_USERNAME`, `KC_DB_PASSWORD` on `hms-keycloak-prod`.
3. Deploy; wait for `/api/actuator/health` = UP and a staff sign-in.
4. Add the restored database (and its volume) to `prodResources()` in
   `.railway/railway.ts` before any later apply, so apply does not delete the
   live database.

**Rollback of the cut-over:** set the previous values back (the service's
deployment history keeps them) and redeploy. Nothing was deleted, so the
original database is still there.

### 3.4 Keycloak after a database restore

Accounts created and passwords changed after the Keycloak restore point are
missing from Keycloak, while the application database may still have the
accounts. Compare the application's users created after that point with
`user_entity` and send those people a password reset. The realm configuration
is also exported in git (`keycloak/prod/`); a realm that is wrong after a
restore can be re-imported (`keycloak-realm-sync.md`).

### 3.5 Volume backup (last resort: volume lost)

Railway restores a volume backup **onto the same service**: it creates a new
volume from the backup, mounts it in place of the current one (which is kept,
unmounted, under its name) and stages a redeploy. It is therefore never used in
a drill, and in prod only when the volume is lost or the database will not
start and PITR cannot help.

1. Service → **Backups** → the backup by date → **Restore**.
2. Review the staged change (project canvas → **Details**), then **Deploy**.
3. Verify with § 3.2 on that service.
4. Rollback: mount the previous volume again and redeploy.

### 3.6 Copy outside Railway (monthly, owner)

Only for § 7. From a trusted machine, through the database's TCP proxy, with
a PostgreSQL 17 client for the application DB and 18 for the Keycloak DB (an
older client is refused):

```bash
PGSSLMODE=require pg_dump --format=custom --no-owner --no-privileges --file app-YYYYMMDD.dump "$APP_DB_URL"
pg_restore --list app-YYYYMMDD.dump > /dev/null    # the archive opens
sha256sum app-YYYYMMDD.dump > app-YYYYMMDD.dump.sha256
age -r "$OWNER_AGE_PUBLIC_KEY" -o app-YYYYMMDD.dump.age app-YYYYMMDD.dump && rm app-YYYYMMDD.dump
```

`PGSSLMODE=require` makes the client refuse a connection that is not
encrypted: this copy crosses the public internet through the TCP proxy.
`APP_DB_URL` is read into the shell from the Railway variables, never typed or
echoed. Keep the `.age` file and its hash outside Railway and outside the R2
account. `scripts/restore/restore_drill.py` restores such a dump into an
isolated local container (`dr-drill-log.md`).

---

## 4. Uploads (Cloudflare R2)

### 4.0 Continuous copy (Worker)

**Status: active since 2027-01-02** (free-plan path). The 10-minute Cron Trigger
and the `SWEEP_STATE` KV namespace were deployed with `wrangler deploy`; a test
file put in the production uploads bucket at 16:17 UTC was read back identical
from the backup bucket at 16:20 UTC. The event notification is not set up (it
needs Workers Paid and is optional).
The Worker in `infra/cloudflare/uploads-backup-worker/` copies each new upload into the backup bucket within seconds, from R2 event
notifications (no access key: both buckets are bindings; never deletes or
overwrites; counts-only logs). Set-up and operation: its `README.md`.

**Free-plan path (RPO <= 1 h): the Worker's Cron Trigger every 10 minutes** (`*/10 * * * *`)
lists both buckets and copies whatever the backup lacks; it needs no queue and
no Workers Paid. The R2 event notification stays optional (seconds instead of
an hour) once Workers Paid is bought. Owner steps to deploy the cron: Workers &
Pages -> `uploads-backup-worker` -> Edit code -> paste `src/index.js` -> Deploy;
Settings -> Triggers -> Cron Triggers -> add `*/10 * * * *` (one of the 5 Cron Triggers a free account may hold); also create a KV namespace and bind it to the Worker as `SWEEP_STATE` (the sweep's resume checkpoint, README). Verify: Logs show an
`uploads-backup-sweep {...}` line every 10 minutes, and a test file uploaded on dev
appears in the backup bucket within the hour. Drain rate: about 398 copies per run, six runs an hour, so about 2,390 new
objects an hour keep the 1-hour RPO; a larger burst drains in the following
runs and the daily job is the backstop. Limits it is built for (README, with the
doc link): 1,000 Cloudflare-service calls and 10 ms CPU per invocation on free.

Why: GitHub fires the hourly copy job's schedule only every 8–14 hours in
practice, so the job alone cannot meet the agreed 1-hour RPO for files. The
job below stays as the daily safety net and the full one-way check.

### 4.1 The copy job

`.github/workflows/uploads-backup-copy.yml` copies every object of the uploads
bucket into the backup bucket with `rclone copy --immutable`:

- it **never deletes** in the backup bucket and never overwrites an object
  there (the bucket lock refuses both for 90 days anyway);
- it is scheduled every hour; with `UPLOADS_BACKUP_CADENCE=daily` only the
  02:xx UTC run copies, the other runs end at once;
- the public run log shows **counts only**: no object key (keys can carry a
  patient's words), bucket name or credential;
- the run fails (red, and GitHub e-mails the person who last changed the
  workflow's schedule) when an object of the uploads bucket is still missing
  from the backup after the copy, or when an object changed under the same key.

**It is not enabled.** Enabling it (owner, once):

1. Cloudflare R2 → Manage API tokens: one token **Object Read only** scoped to
   the uploads bucket; one token **Object Read & Write** scoped to the backup
   bucket.
2. GitHub → Settings → Environments → new environment `uploads-backup`,
   deployment branches limited to `main`, with these secrets (names only):
   `UPLOADS_SRC_ENDPOINT`, `UPLOADS_SRC_BUCKET`, `UPLOADS_SRC_ACCESS_KEY_ID`,
   `UPLOADS_SRC_SECRET_ACCESS_KEY`, `UPLOADS_DST_ENDPOINT`,
   `UPLOADS_DST_BUCKET`, `UPLOADS_DST_ACCESS_KEY_ID`,
   `UPLOADS_DST_SECRET_ACCESS_KEY`.
3. GitHub → Settings → Variables (repository): `UPLOADS_BACKUP_ENABLED` =
   `true`, and `UPLOADS_BACKUP_CADENCE` = `hourly` (option B) or `daily`
   (option A).
4. Actions → "Uploads backup copy" → **Run workflow** once. The run summary
   shows the source and backup object counts, 0 missing, 0 changed.

To stop it, set `UPLOADS_BACKUP_ENABLED` to anything other than `true`.
Scheduled runs use the workflow file on the default branch (`main`), so the
schedule starts after the next develop → main sync; a manual run works from
`main` only, because the environment is limited to it.

### 4.2 Restoring files

Restore **only the keys that are missing or damaged**, never a bulk overwrite
of the uploads bucket.

1. Build the list of keys the database expects (storage columns listed in
   `dr-drill-log.md`, "File references are discovered from …") and that the
   uploads bucket lacks. Keep the list in a temporary folder; delete it after.
2. Copy those keys back, with `rclone` remotes configured from environment
   variables exactly as in the workflow (`BACKUP` read-only, `UPLOADS` read &
   write):

   ```bash
   rclone copy "BACKUP:$BACKUP_BUCKET" "UPLOADS:$UPLOADS_BUCKET" \
     --files-from missing-keys.txt --immutable --no-update-modtime \
     --log-file "$TMPDIR/restore.log"
   ```

3. Open the affected documents through the application.

#### 4.2.1 Replacing a damaged object (separate, scoped procedure)

Use this **only** for keys whose content in the uploads bucket is known to be
damaged (wrong bytes, truncated, overwritten), one incident at a time. Unlike
§ 4.2 it **replaces** the object, so `--immutable` is not used, and it is
limited to an explicit list.

1. Write the damaged keys, one per line, to `damaged-keys.txt` in a temporary
   folder. Every key on it must be confirmed damaged (size or SHA-256 differs
   from the value the database stored, or the file does not open) and must
   exist in the backup bucket. Have a second person (the owner) check the
   count.
2. Record the current state first: `rclone hashsum md5 "UPLOADS:$UPLOADS_BUCKET"
   --files-from damaged-keys.txt > before.txt` (kept in the temporary folder,
   for the incident review).
3. Replace from the backup, for that list only:

   ```bash
   rclone copy "BACKUP:$BACKUP_BUCKET" "UPLOADS:$UPLOADS_BUCKET"      --files-from damaged-keys.txt --no-traverse --checksum --no-update-modtime      --log-file "$TMPDIR/replace.log"
   ```

   Never run it without `--files-from`, and never with `sync`.
4. Verify the content: `rclone check "BACKUP:$BACKUP_BUCKET"
   "UPLOADS:$UPLOADS_BUCKET" --files-from damaged-keys.txt --download
   --one-way` must report 0 differences (`--download` compares the bytes, not
   only the hashes). Then compare each file's SHA-256 with the value stored in
   the database for that file, where one is stored.
5. Open the affected documents through the application. Delete the temporary
   folder once the incident record has the counts.

No rollback to the damaged bytes: once replaced they are gone, and
`before.txt` keeps only their hashes. If the damaged content is evidence (a
suspected tampering), download those keys into the incident's access-controlled
folder before step 3. If step 4 reports a difference, repeat step 3 for that
key; the backup copy stays unchanged under the 90-day lock.

Database and files go together: a database restored to time T refers to files
up to T. Files uploaded after T stay in the bucket unused (harmless). Files
deleted from the uploads bucket after the last copy run are lost: that interval
is the uploads RPO.

---

## 5. Stateless services

### 5.1 ClamAV (`clamav-prod`)

Nothing to back up. If the service or its volume is lost, recreate it per
`clamav.md` (image, 3 GB memory, private networking only, a volume at
`/var/lib/clamav`, which may be new and empty), wait one to three minutes for
freshclam to fetch the signatures, and check `/api/actuator/health/clamav` =
UP. While it is down, uploads fail closed with a 503; everything else works.

### 5.2 Redis

Nothing to back up. If lost, recreate it from `railway.ts` (`redisDb`, the
start command with `--requirepass`), keep the `REDIS_PASSWORD`/`REDIS_URL`
wiring and redeploy the backend. Effect: tokens revoked by sign-out before the
loss work again until they expire, and login-attempt counters reset. If that
matters for the incident (a stolen session), rotate `JWT_SECRET` (§ 8) to end
every session.

---

## 6. Service-level redeploy

### 6.1 Roll back a broken release

1. The service's **Deployments** tab → the last SUCCESS before the
   regression → **Redeploy**.
2. Health checks (as in `railway.ts`): backend `/api/actuator/health`,
   frontend `/`, Keycloak `/realms/master/`.

A code rollback does not roll back a migration. If the release ran a Liquibase
change the older code cannot read, restore the database (§ 3).

### 6.2 Build cache

If redeploys keep failing with the wrong Dockerfile, clear the build cache
(service settings) and redeploy (`railway-services.md`).

### 6.3 Settings drift

`railway config plan` (read-only) against `.railway/railway.ts` shows drift.
Apply only with the owner, per `railway-config-as-code.md`.

---

## 7. Whole project or account lost

Needs, from outside Railway: GitHub (code, `railway.ts`, realm export), the
secrets escrow (§ 8.1), the latest dumps of § 3.6, and the R2 buckets (another
provider, not affected).

1. New Railway project; `railway config apply` of `.railway/railway.ts` for
   `prod` (services, databases, volumes, buckets).
2. Set the variables from the escrow.
3. Restore the two dumps (`pg_restore --no-owner --no-privileges`; client 17
   for the application DB, 18 for Keycloak).
4. Point `S3_*` at the existing uploads bucket (or, if it is lost, restore it
   from the backup bucket first, § 4.2).
5. Deploy Keycloak, backend, frontend, ClamAV; move the custom domains.
6. Verify (§ 3.2), then a staff sign-in, a patient chart and a document
   download.

RPO in this scenario = the age of the last § 3.6 dump.

---

## 8. Keys and secrets

### 8.1 What a restore needs

A restored database is useless without the keys that wrote it. The owner keeps
these **outside Railway** (this public repository does not say where):

| Variable | Service | Why |
|---|---|---|
| `APP_ENCRYPTION_KEY` | backend | every attribute with `EncryptedStringConverter`; list them with `grep -rn "EncryptedStringConverter.class" hospital-core/src/main/java` (94 usages on 2026-12-05) |
| `TOTP_ENCRYPTION_KEY` | backend | `security.user_mfa_enrollments.totp_secret` (`TotpSecretEncryptor`) |
| `JWT_SECRET` | backend | session tokens; rotating it signs everyone out, no data loss |
| `S3_*` | backend | uploads bucket access |
| `KC_DB_*`, Keycloak admin credentials | Keycloak | database and admin access |
| the eight `UPLOADS_*` secrets | GitHub environment `uploads-backup` | § 4.1 |

### 8.2 Lost or wrongly rotated key

1. Restore the previous value from the escrow and redeploy.
2. If the key is gone for good, the encrypted fields of every row are gone;
   the other columns remain. Treat it as a data-protection incident
   (`incident-response.md`).

Rotation is offline only: stop the backend, re-encrypt every encrypted column
with a one-off job, change the key, restart. A half-rotated database is
unreadable.

---

## 9. Decision tree

```
Is /api/actuator/health UP?
├── No → § 6 redeploy. Database will not start? → § 3.1, else § 3.5.
├── Yes, data wrong or missing
│   ├── inside the 6-day window → § 3.1 PITR into a new service
│   └── older                    → § 3.6 dump, if one exists
├── Yes, documents or images missing → § 4.2
├── Yes, encrypted fields unreadable → § 8
└── Uploads answer 503 "security check" → § 5.1
```

## 10. Drill history

| Date | What | RTO measured | RPO measured |
|---|---|---|---|
| 2026-11-26 | dev: on-demand dump restored into isolated local containers; 302/302 tables identical by count and hash; encrypted values decrypt; files copied; backend healthy | 3 min 29 s (machine time) | 0 (dump taken on demand) |
| _pending_ | prod: a real Railway backup restored into a new service (`dr-prod-restore-drill.md`) | | |
