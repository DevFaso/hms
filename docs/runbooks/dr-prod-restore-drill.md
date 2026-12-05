# Prod restore drill (scorecard O3): checklist

What this drill proves: a **real prod backup** (Railway point-in-time recovery)
restores into **new, isolated services**, the data is complete up to a known
point, the encrypted fields are readable with the escrowed keys, and the
uploads backup holds the files the restored records refer to, all within the
RTO/RPO the owner agreed (`disaster-recovery.md` § 2).

What it never does: change, restart or redeploy a prod service; point any
prod service at the restored copy; copy prod data off Railway or off R2;
send mail or SMS; run `railway config apply`.

Claude runs it only after the owner's explicit OK **for that date**, with the
owner reachable for the whole drill (about 90 minutes).

## Before the day

- [ ] Owner has chosen the RTO/RPO option (`disaster-recovery.md` § 2) and the
      result is written there.
- [ ] Owner OK recorded (date, scope: "PITR restore of both prod databases into
      new services in `prod`, read-only checks, tear-down the same day").
- [ ] Owner confirms the escrow holds `APP_ENCRYPTION_KEY` and
      `TOTP_ENCRYPTION_KEY` and can compare them with the Railway values
      (step C); the drill does not read the escrow itself.
- [ ] The uploads copy job has run at least once successfully (`disaster-recovery.md` § 4.1).
- [ ] No prod release, migration or `railway config apply` planned during the drill.
- [ ] Railway CLI logged in on the operator machine; `railway service list -e prod` works.
- [ ] Observer named (the owner by default).

## Steps

Times are the expected durations; write the actual start and end of each.

| # | Step | Expected | Evidence to capture |
|---|---|---|---|
| A0 | Read the state: § 1.2 commands for both databases (`pitr status`, `schedule list`, `backup list`) and `railway service list -e prod` | 2 min | output saved (no secrets in it) |
| A1 | Choose the restore point `T` = now − 15 min (UTC); check it lies inside the window of **both** databases. If the Keycloak DB's `Restorable up to` is older than `T`, take its latest restorable point as `T_kc` and record the gap | 2 min | `T`, `T_kc`, each `Restorable up to` |
| A2 | **Start the clock.** `railway postgres pitr restore -s hms-Postgres-prod -e prod --at <T> --new-service-name hms-Postgres-drill-<yyyymmdd>` | 1 min | command output (service name) |
| A3 | Same for `hms-keycloak-prod-db` → `hms-keycloak-prod-db-drill-<yyyymmdd>` at `T_kc` | 1 min | command output |
| A4 | Wait for both new services to be SUCCESS (`railway service list -e prod`). Check neither has a public domain or a TCP proxy (dashboard → Settings → Networking) | 10–30 min (to be measured: prod volume about 1.2 GB) | time to SUCCESS for each; networking screenshot |
| B1 | App DB copy: `disaster-recovery.md` § 3.2 queries 1–5 inside `hms-Postgres-drill-*` (`railway ssh`, then `psql "$DATABASE_URL"`) | 5 min | outputs (table names and counts only) |
| B2 | Same queries, read-only, inside `hms-Postgres-prod` | 5 min | outputs |
| B3 | Compare: Liquibase rows and object counts equal; every table count in the copy ≤ prod; no table empty in the copy that is not empty in prod; `max(event_timestamp)` in the copy within the agreed RPO of `T` | 5 min | comparison table, the measured RPO |
| B4 | Keycloak copy: § 3.2 Keycloak queries in the copy and, read-only, in `hms-keycloak-prod-db`; realms equal, counts in the copy ≤ prod | 5 min | outputs; Keycloak RPO = `T` − newest `created_timestamp` |
| C1 | Encrypted fields: start a **drill backend** on the copy (below). Its start-up must show Liquibase "up to date", Hibernate validation passing and `/api/actuator/health` UP when called from inside the service (`railway ssh -s hms-backend-drill-* -e prod`, then `curl -s localhost:$PORT/api/actuator/health`) | 10 min | start-up log lines (no values), health output |
| C2 | Keys: the owner confirms that the key values on the drill backend equal the escrowed ones. Start-up alone does not decrypt any row; the row-level decryption of every encrypted column was proven on dev (2026-11-26) with the same code. A prod row-level read through the API needs a signed-in clinical user on a reachable drill backend; it is out of scope unless the owner asks for it | 5 min | owner's yes/no; no patient data recorded |
| C3 | **Stop the clock** when B1–B4 and C1 pass: that is the measured RTO for "restored data ready" | — | RTO |
| D1 | Files: in the copy, count the stored-file references (§ 3.2 query 5 and the other storage columns listed in `dr-drill-log.md`) created up to `T`; compare with the latest copy-job summary (backup count ≥ uploads count, 0 missing). If the owner allows a key-level check: run the reference list and a listing of the backup bucket through a script that prints counts only (present / missing), in a temporary folder deleted afterwards | 10 min | counts only |
| E | Tear-down (below) | 10 min | `railway service list -e prod` after tear-down |

### The drill backend (C1)

A temporary service `hms-backend-drill-<yyyymmdd>` in `prod`, created from the
**same image** as `hms-backend-core` (Railway: duplicate the service, then edit
before the first deploy). Before deploying it:

- create a **disposable Redis** first, `Redis-drill-<yyyymmdd>` (Railway → New
  → Database → Redis; private networking only, no TCP proxy). It is isolated
  from the prod `Redis`, so drill sign-ins, sign-outs and lockouts never mix
  with live sessions; it is deleted at tear-down;
- **remove** every variable except: `SPRING_PROFILES_ACTIVE`, the datasource
  variables (as reference variables to `hms-Postgres-drill-*`),
  `APP_ENCRYPTION_KEY`, `TOTP_ENCRYPTION_KEY`, `JWT_SECRET`, the OIDC issuer
  variables, and the Redis variables below;
- keep the shared session store **on**, as the prod profile requires
  (`SessionStoreStartupGuard` refuses to start otherwise; never bypass it):
  `REDIS_TOKEN_BLACKLIST_ENABLED=true`, `AUTH_IDLE_TRACKING_ENABLED=true`, and
  `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` as reference variables to
  `Redis-drill-*` (its private host, **never** the prod `Redis`);
- set `MAIL_OUTBOX_ENABLED=false`, `PATIENT_NOTIFICATIONS_ENABLED=false`,
  `APPOINTMENT_REMINDER_ENABLED=false`, `PHARMACY_READY_REMINDER_ENABLED=false`,
  `IKODDI_ENABLED=false`, and leave **no** mail, SMS (`ORANGE_SMS_*`,
  `IKODDI_*`), S3, Kafka, HL7 or Splunk credentials, so nothing can leave the
  service even if a sweep runs;
- no public domain, no TCP proxy, no custom domain; one replica;
- `APP_STORAGE_TYPE` left at `local` (no bucket access).

If the duplicate cannot be stripped like this before its first deploy, skip C1
and record "not run" rather than deploy a second backend with prod's outbound
credentials.

## Tear-down (same day)

- [ ] Delete `hms-backend-drill-*`, `Redis-drill-*`, `hms-Postgres-drill-*`,
      `hms-keycloak-prod-db-drill-*` (`railway service delete` or the dashboard),
      **including their volumes**.
- [ ] `railway service list -e prod` shows exactly the services listed before A0.
- [ ] Prod services untouched: their last deployment IDs equal those recorded
      at A0; `/api/actuator/health` on prod UP.
- [ ] `railway postgres pitr status` on both prod databases: PITR still
      enabled, archiver enabled.
- [ ] Temporary files on the operator machine deleted (outputs kept are table
      names, counts and timestamps only).
- [ ] No `railway config apply` was run. If a restored service could not be
      deleted, it is reported to the owner at once (an apply would remove it,
      and it costs money while it exists).

**Rollback** if anything goes wrong mid-drill: stop, delete the drill
services, check the prod list and health as above. Because nothing in prod was
changed, there is nothing else to roll back.

## Result

Record in `disaster-recovery.md` § 10 and on scorecard line O3:

| Field | Value |
|---|---|
| Date, operator, observer | |
| Owner OK (date) | |
| Agreed RTO / RPO | |
| `T`, `T_kc` | |
| Restore time to SUCCESS: app DB / Keycloak DB | |
| Measured RTO (A2 → C3) | |
| Measured RPO: app DB / Keycloak DB / uploads | |
| Tables compared / failures | |
| Files referenced / present in backup / missing | |
| Decryption confirmed (C1, C2) | |
| Tear-down confirmed | |
| Met the agreed targets? | |
| Follow-ups (owner, date) | |

O3 passes when the measured RTO and RPO are within the agreed targets, every
check above passes or has an owner-accepted reason, and the tear-down is
confirmed.
