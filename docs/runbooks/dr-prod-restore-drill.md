# Prod restore drill (scorecard O3): checklist

What this drill proves: a **real prod backup** (Railway point-in-time recovery)
restores into **new, isolated services**, the data is complete up to a known
point, the encrypted fields are readable with the escrowed keys, and the
uploads backup holds the files the restored records refer to, all within the
RTO/RPO the owner agreed (`disaster-recovery.md` § 2).

The only writes to prod are the two watermark users in Keycloak's master realm
and the owner's own sign-in (step A1); both markers are deleted at tear-down.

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
| A1 | **Watermark M1** (with the owner's OK, the only writes to prod in this drill, both undone at tear-down): at `T0`, (a) in the Keycloak admin console, **master** realm (not the application realm), create a **disabled** user `dr-marker-<yyyymmdd>-m1`, no credentials, no roles; (b) the owner signs in once to the application, which writes one `LOGIN` audit row for the owner's account. Record `T0` from the console clock (UTC) | 3 min | `T0`; the marker username; the owner's sign-in time |
| A2 | Wait 2 minutes, then read `Restorable up to` for both databases (§ 1.2). Choose `T` = `T0` + 1 min. **Watermark M2** at `T` + 1 min: a second disabled master-realm user `dr-marker-<yyyymmdd>-m2` (it must be **absent** from the copy) | 3 min | each `Restorable up to`; `T`; time of M2 |
| A3 | **Start the clock (`Tr`).** `railway postgres pitr restore -s hms-Postgres-prod -e prod --at <T> --new-service-name hms-Postgres-drill-<yyyymmdd>`, then the same for `hms-keycloak-prod-db` → `hms-keycloak-prod-db-drill-<yyyymmdd>`. If the Keycloak DB's `Restorable up to` is earlier than `T`, restore it at that `Restorable up to` instead (`T_kc`) and expect M1 to be missing from it | 2 min | both command outputs, including the target time Railway reports |
| A4 | Wait for both new services to be SUCCESS (`railway service list -e prod`). Check neither has a public domain or a TCP proxy (dashboard → Settings → Networking) | 10–30 min (to be measured: prod volume about 1.2 GB) | time to SUCCESS for each; networking screenshot |
| B1 | App DB copy: `disaster-recovery.md` § 3.2 queries 1–5 inside `hms-Postgres-drill-*` (`railway ssh`, then `psql "$DATABASE_URL"`) | 5 min | outputs (table names and counts only) |
| B2 | Same queries, read-only, inside `hms-Postgres-prod` | 5 min | outputs |
| B3 | Compare: Liquibase rows and object counts equal; every table count in the copy ≤ prod; no table empty in the copy that is not empty in prod. **App DB watermark:** the owner's `LOGIN` audit row of A1 is in the copy (`SELECT count(*) FROM support.audit_event_logs WHERE event_type = 'LOGIN' AND user_id = '<owner user id>' AND event_timestamp >= '<T0 − 1 min>'` ≥ 1) and no audit row is later than `T` + a few seconds (`max(event_timestamp)`, diagnostic) | 5 min | comparison table; watermark yes/no |
| B4 | Keycloak copy: § 3.2 Keycloak queries in the copy and, read-only, in `hms-keycloak-prod-db`; realms equal, counts in the copy ≤ prod. **Keycloak watermark:** `SELECT username FROM user_entity WHERE username LIKE 'dr-marker-<yyyymmdd>-%'` in the copy returns **m1 only** (restored at `T`) or **none** (restored at `T_kc` < `T0`); `m2` present means the copy is past `T` and the check fails | 5 min | outputs; watermark result |
| B5 | **Measured RPO**, per database, from the verified watermarks, not from any account's creation time: the copy's recovery point `R` is the target Railway reported, accepted only when the watermarks agree (M1 present, M2 absent ⇒ `T0` ≤ `R` < M2). Worst-case RPO of a real incident at `Tr` = `Tr` − the `Restorable up to` read at A2. Keycloak: when restored at `T_kc`, its RPO = `Tr` − `T_kc`. `max(created_timestamp)` of `user_entity` and `max(event_timestamp)` are recorded as diagnostics only | 2 min | `R` and RPO for each database |
| C1 | Encrypted fields: start a **drill backend** on the copy (below). Its start-up must show Liquibase "up to date", Hibernate validation passing and `/api/actuator/health` UP when called from inside the service (`railway ssh -s hms-backend-drill-* -e prod`, then `curl -s localhost:$PORT/api/actuator/health`) | 10 min | start-up log lines (no values), health output |
| C2 | Keys: the owner confirms that the key values on the drill backend equal the escrowed ones. Start-up alone does not decrypt any row; the row-level decryption of every encrypted column was proven on dev (2026-11-26) with the same code. A prod row-level read through the API needs a signed-in clinical user on a reachable drill backend; it is out of scope unless the owner asks for it | 5 min | owner's yes/no; no patient data recorded |
| C3 | **Stop the clock** when B1–B5 and C1 pass: that is the measured RTO for "restored data ready" | — | RTO |
| D1 | **Files, every current reference** (below): every reference held by an owning record in the restored app DB is resolved to its canonical storage key (the column's own prefix, exactly as the application resolves it; no name matching) and must exist in the backup bucket. `scripts/restore/check_backup_references.py` prints counts only (referenced, present, missing, unresolvable) per column and in total. PASS = RESULT PASS. FAIL on any missing or unresolvable reference. **UNVERIFIED** (O3 does not pass) when the check cannot run or a storage column is not in its map. Upload-ledger entries (`support.upload_records`, which keep objects deleted on purpose, such as replaced photos) and bucket object counts are diagnostics only | 15 min | the script's count table and RESULT line |
| E | Tear-down (below) | 10 min | `railway service list -e prod` after tear-down |

### File check (D1)

All intermediate files hold storage keys (they can carry a patient's words): an
access-controlled temporary folder on the operator machine, nothing printed,
deleted at the end.

```bash
umask 077; W=$(mktemp -d)
# 1. Every reference in the RESTORED copy (read-only), streamed from inside Railway
railway ssh -s hms-Postgres-drill-<yyyymmdd> -e prod -- \
  sh -c 'psql "$DATABASE_URL" -X -q -A -t -F "$(printf "\t")" -f -' \
  < scripts/restore/backup_references.sql > "$W/refs.tsv"
# 2. Every key of the BACKUP bucket (read-only token, rclone remote from env vars as in the workflow)
rclone lsf -R --files-only --fast-list "BACKUP:$BACKUP_BUCKET" > "$W/keys.txt"
# 3. Counts only
python scripts/restore/check_backup_references.py --references "$W/refs.tsv" --bucket-keys "$W/keys.txt"
rm -rf "$W"
```

Check the transport on the drill copy before relying on it: `wc -l < "$W/refs.tsv"`
must be greater than 0 and equal to the sum of distinct non-empty values of the
storage columns counted inside the copy. If `railway ssh` does not pass standard
input or `psql` is missing in the service, the check is not run and D1 is
**UNVERIFIED**. Exit 1 (missing or unresolvable references) fails D1; exit 2
(a column with references that the script's `OWNING_COLUMNS` map does not
cover) is UNVERIFIED until the map is extended from the code that writes and
reads that column.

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

- [ ] Delete the two marker users `dr-marker-<yyyymmdd>-m1` and `-m2` from the
      **master** realm of prod Keycloak.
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
| Measured RTO (A3 → C3) | |
| Watermarks: M1 present / M2 absent (app DB, Keycloak DB) | |
| Measured RPO: app DB / Keycloak DB / uploads | |
| Tables compared / failures | |
| Files: referenced / present / missing / unresolvable; ledger diagnostic; PASS, FAIL or UNVERIFIED | |
| Decryption confirmed (C1, C2) | |
| Tear-down confirmed | |
| Met the agreed targets? | |
| Follow-ups (owner, date) | |

O3 passes when the measured RTO and RPO are within the agreed targets, the
watermarks agree, D1 reports `missing` 0 (an UNVERIFIED file check means O3
does not pass), every other check passes or has an owner-accepted reason, and
the tear-down is confirmed.
