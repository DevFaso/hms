# e-Keneya incident, escalation and recovery runbook

> Feeds go-live scorecard line **O5** (« named support staff have tested the
> incident, escalation and recovery runbooks », `docs/qa/go-live-scorecard.md`).
> Named support person and incident commander: **the project owner**
> (`<OWNER_NAME>`). O5 turns PASS only when § 12 (tabletop) is signed.
>
> This file is the front door. It links to the detailed runbooks instead of
> repeating them:
> - [`disaster-recovery.md`](./disaster-recovery.md) — Postgres restore, redeploy, full rebuild, key loss (§ 3-§ 7). Its Railway-era wording is older than the prod backups switched on 2026-11-26; where the two differ, the drill log wins.
> - [`dr-drill-2026-11-26-dev.md`](./dr-drill-2026-11-26-dev.md) — the measured isolated restore (RTO 3 min 29 s on dev) and the open gaps.
> - [`railway-services.md`](./railway-services.md), [`railway-env-matrix.md`](./railway-env-matrix.md) — services, variables, build-cache fixes.
> - [`synthetic-monitoring.md`](./synthetic-monitoring.md), [`grafana-observability.md`](./grafana-observability.md) — probes, alert rules, dashboards.
> - [`release-soak-protocol.md`](./release-soak-protocol.md) — what to watch after a release.
> - Scorecard lines: **O1** monitoring and on-call, **O3** restore, **O4** read-only mode, **G2** deploy and rollback rehearsal.
>
> There is no `mobile-release.md` in this folder; for an app-store problem see the mobile notes in the project memory and the CI workflows, and treat it as severity 3 unless patients cannot log in.

## 0. The setup in one table

| Part | What it is | Where to look |
|---|---|---|
| Hosting | Railway, project `hms`. Prod services `hms-backend-core` and `hms-frontend-prod`, plus the Keycloak and Postgres services. Never touch the Keycloak or Postgres volumes by hand. | Railway dashboard, `railway status` |
| Database | Postgres with point-in-time recovery and daily volume backups (on since 2026-11-26). Uploads are in an object-storage bucket with a lock, not on the backend disk once the storage cut-over is done on prod. | Railway > Postgres > Backups |
| Monitoring | Grafana Cloud: synthetic checks « e-Keneya prod API health » and « e-Keneya prod portal », rules « e-Keneya prod down », « certificate expires soon », 5xx high, slow responses, « patient SMS/email sends failing ». | Grafana Cloud > Alerting |
| Paging | Grafana IRM, integration « e-Keneya prod », chain to the owner's phone (important push). The default e-mail contact point is a placeholder: never rely on it. | IRM app on the phone |
| SMS | Ikoddi, sender « e-keneya ». Manual fallback: the Orange gateway, selected with `SMS_PROVIDER`. Never send a real SMS to test. | Railway variables `IKODDI_*`, `SMS_PROVIDER` |
| E-mail | SMTP from the backend (`spring.mail.*`, variables `MAIL_USER` / `MAIL_PASS`; today `smtp.gmail.com:587`). | Railway variables, backend logs |
| Rollback | Redeploy the previous `main` commit. Every sync to `main` records its rollback point (scorecard G2, e.g. sync #14 -> `850d305fd`). | `docs/qa/go-live-scorecard.md`, G2 row |
| Maintenance switch | « Mode lecture seule (maintenance) » at `/super-admin/emergency` (scorecard O4): reads stay up, writes return 503. | portal, super-admin |

Placeholders to fill once, in the private copy of this file (never commit real values):

| Role | Name | Phone | Backup contact |
|---|---|---|---|
| Incident commander and support (owner) | `<OWNER_NAME>` | `<PHONE>` | `<BACKUP_PERSON>` |
| Clinical contact at the hospital | `<CLINICAL_LEAD>` | `<PHONE>` | `<DEPUTY>` |
| Hospital administrator | `<HOSPITAL_ADMIN>` | `<PHONE>` | `<DEPUTY>` |
| Railway account / billing owner | `<RAILWAY_OWNER>` | `<EMAIL>` | — |
| Ikoddi account contact | `<IKODDI_CONTACT>` | `<PHONE_OR_EMAIL>` | — |
| Mail provider account | `<MAIL_ACCOUNT_OWNER>` | `<EMAIL>` | — |
| Legal / data-protection adviser | `<ADVISER>` | `<PHONE>` | — |

Secrets (Railway tokens, `APP_ENCRYPTION_KEY`, API keys) live in the sealed secret store, never in this file, a ticket, a chat or a PR.

## 1. Severity levels

| Level | What counts | Examples | Acknowledge | First update to the hospital | Target fixed or mitigated |
|---|---|---|---|---|---|
| **SEV1 — critical** | Patients or staff cannot use the system, or records are at risk. Any confirmed or suspected data exposure. | Prod down (health check red), login impossible for everyone, data loss or corruption, wrong clinical data shown, suspected exposure | 15 min, any hour | 30 min | 4 h (mitigate with rollback or read-only first) |
| **SEV2 — major** | A main function is broken or very slow, workaround exists. | 5xx above 5 %, p95 above 3 s for 10 min, SMS or e-mail codes not delivered, one hospital cannot sign in, a module unusable | 30 min, 07:00-22:00 | 1 h | 1 working day |
| **SEV3 — minor** | A single feature or screen degraded, no clinical impact. | A report wrong, one notification late, a layout defect, an app-store issue | Next working day | If asked | 5 working days |
| **SEV4 — request** | Question or improvement. | Access request, wording change | 2 working days | — | Backlog |

When unsure, pick the higher level and lower it later. Anything touching patient safety or personal data is at least SEV2.

## 2. First 15 minutes (every incident)

1. **Acknowledge** the page in the IRM app, or note the time you were told. Write the start time (UTC) in a new post-incident record (§ 11).
2. **Confirm it is real.** From outside, not from the browser tab you already had:
   ```bash
   curl -sS -o /dev/null -w "%{http_code} %{time_total}s\n" https://<PROD_API_HOST>/api/actuator/health
   curl -sS -o /dev/null -w "%{http_code} %{time_total}s\n" https://<PROD_PORTAL_HOST>/
   ```
   Also open the Grafana dashboard « e-Keneya — Overview » (`$env = prod`).
3. **Set the level** from § 1 and write it down.
4. **Check what changed.** Last deploy or sync (Railway > service > Deployments; `gh run list --branch main --limit 5`), last config change, and the Railway status page.
5. **Look at the logs** of the affected service:
   ```bash
   railway logs -s hms-backend-core -e prod --lines 200
   ```
6. **Stop the bleeding before diagnosing.** Prefer, in this order: roll back the last deploy (§ 7), switch on read-only mode (§ 0) if writes are corrupting data, then fix forward.
7. **Tell the hospital** if SEV1 or SEV2 (templates in § 10). Do not wait for the cause.
8. **Open a private incident channel or thread** and keep a timestamped log of every action. This becomes the record.
9. **Escalate** at the thresholds in § 9 (15 min without a hypothesis for SEV1).
10. **Never** paste secrets, patient data or exploit detail into the repo, a PR, a public issue or a commit message. The repo is public.

## 3. Playbook — prod down

Trigger: rule « e-Keneya prod down » firing, health check not 200, hospital reports « the site does not open ». Level: SEV1.

1. Run the two `curl` checks of § 2. Note which fail: API, portal, or both.
2. Check Railway: are `hms-backend-core` / `hms-frontend-prod` deployed and healthy, or crash-looping or in build? Note: a backend deploy causes a short stop (the volume-attached service stops before the new one starts, up to about 70 s); that is not an incident unless it persists past 5 min.
3. If a deploy happened in the last 2 hours: **roll back** (§ 7). Most outages end here.
4. If the backend is up but health is red, read `/api/actuator/health` details and the logs: database unreachable, Keycloak unreachable, out of memory.
   - Database unreachable: check the Postgres service state and disk in Railway; restart the service only if it is stopped; if data is damaged go to § 8bis (database restore).
   - Out of memory or crash loop: redeploy once; if it repeats, roll back.
5. If the frontend is down but the API is up: redeploy `hms-frontend-prod`; if the build fails with the wrong Dockerfile see `railway-services.md` (clear the build cache).
6. If Railway itself is down (status page red): nothing to fix; tell the hospital to use the paper downtime procedure (§ 10), poll the status page every 15 min.
7. Confirm recovery: both `curl` checks 200, the synthetic check green in Grafana for 10 min, then one real login on prod with a test account.
8. Close with § 11.

## 4. Playbook — 5xx spike or slow responses

Trigger: rule « e-Keneya prod server errors (5xx) high » (5xx above 5 % and at least 5 in 10 min, pages) or the p95 rule (above 3 s for 10 min, ticket). Level: SEV2, SEV1 if most requests fail.

1. Dashboard « e-Keneya — Overview »: which endpoint, which hospital, since when? Does it line up with a deploy?
2. Logs, errors only:
   ```bash
   railway logs -s hms-backend-core -e prod --lines 500 | grep -E " ERROR |Exception" | head -50
   ```
3. Typical causes and first move:
   - Started with a deploy: roll back (§ 7).
   - Database slow or pool exhausted (`db_client_connections_*` high): look for one long query or a stuck job; do not restart Postgres.
   - One integration (SMS, mail, DHIS2, HL7) timing out and holding threads: switch that integration off or to its fallback (§ 5), then recheck.
   - Traffic spike: check rate limiting and the load; scale the service in Railway only with the owner's word (spend).
4. If wrong or partial data is being written, switch on read-only mode at `/super-admin/emergency` and tell the hospital (§ 10).
5. Verify: 5xx under 1 % and p95 under 1 s for 15 min. Close with § 11.

## 5. Playbook — SMS not delivered

Trigger: rule « patient SMS/email sends failing », or users say « I got no code ». Level: SEV2 (activation and password codes block people).

1. Scope it: all numbers or one operator or one number? Check the backend logs for the failed send lines (search `FAILED` and `sweep-failed`). The logs identify the number only by pattern; never paste a full number into a ticket.
2. Check the Ikoddi side: account balance and sender « e-keneya », and Ikoddi's own status, with `<IKODDI_CONTACT>`. Check the backend variables are intact (`IKODDI_ENABLED`, `IKODDI_BASE_URL`, `IKODDI_SMS_SENDER`; read them, never print the API key).
3. If Ikoddi is failing for everyone: **switch to the Orange fallback** by setting `SMS_PROVIDER=orange` (the Orange credentials are already on prod), then let Railway redeploy and watch the logs. This is a manual, deliberate switch: tell the owner before and after, and switch back when Ikoddi recovers.
   ```bash
   railway variables -s hms-backend-core -e prod --set "SMS_PROVIDER=orange"
   ```
4. Do not send real test SMS to patients. Use the owner's own allowlisted number only, and only with his word.
5. While SMS is down, people locked out can still be helped: the registrar can hand over the 6-digit code in person (known gap D2764 in the QA reports: check whether it is closed), and e-mail codes still work if mail is healthy.
6. Verify: the failing-sends rule clears, one code received on the owner's phone. Close with § 11.

## 6. Playbook — e-mail not delivered

Trigger: same rule as SMS (e-mail lines), or « I did not get the activation / reset e-mail ». Level: SEV2.

1. Scope: all recipients or one domain? Check the logs for mail send errors (authentication failed, connection refused, rate limit reached).
2. Check the mail account behind `MAIL_USER` / `MAIL_PASS`: is it blocked, over its daily sending limit, or did the app password expire or get revoked? Sign in to that account as `<MAIL_ACCOUNT_OWNER>`.
3. Ask recipients to check spam and the sender address. A new sender or a spike can land in spam; do not resend in a loop (each resend counts against the limit).
4. If the credentials changed, update the Railway variable and redeploy:
   ```bash
   railway variables -s hms-backend-core -e prod --set "MAIL_PASS=<new-app-password>"
   ```
   Never type the real value into a document or chat.
5. Workaround: SMS codes, or in-person hand-over of the code by the registrar.
6. Verify with one e-mail to the owner's own mailbox. Close with § 11.

## 7. Playbook — bad deploy, roll back

Trigger: errors started right after a deploy or a sync to `main`. Level per impact.

1. Find the rollback point: the last sync record in the G2 row of `docs/qa/go-live-scorecard.md` (« rollback point `<sha>` »), or the previous `main` commit:
   ```bash
   git fetch origin && git log --oneline -n 5 origin/main
   ```
2. In Railway, open `hms-backend-core` > Deployments, pick the last SUCCESS deployment built from the rollback commit, and **Redeploy** it. Do the same for `hms-frontend-prod` if the portal changed. If no such deployment is kept, redeploy from source at that commit (the CLI deploys the local checkout, so check out the commit in a clean worktree, not on the shared branch):
   ```bash
   git worktree add ../hms-rollback <rollback-sha>
   cd ../hms-rollback && railway up -s hms-backend-core -e prod
   ```
3. **Check migrations first.** If the bad release ran a database migration, the old code may not match the new schema. Read the release's migration list: additive changes are safe to roll back over; a destructive or renaming migration is not. In that case do not roll back blindly: go to the database restore (§ 8bis) or fix forward.
4. Verify: health 200 on API and portal, one login, the synthetic checks green for 10 min. The scorecard G2 row shows this was rehearsed on 2026-11-26 (sync #13 back to #12 and forward).
5. Record the bad commit and open the fix as a normal PR against `develop`. Do not re-sync until the fix is verified on dev.

## 8. Playbook — suspected data exposure or security incident

Generic handling only. Do **not** write vulnerability or exploit detail in the repo, a PR, a commit message or a public issue. Keep detail in the private incident record and the private copy of the repo.

Signs: a user sees another patient's or hospital's data; a credential or key seems leaked; unexplained logins or exports; a report from a researcher or a patient. Level: SEV1 until proven otherwise.

1. **Do not delete anything.** Evidence must stay (logs, audit events, the affected records).
2. **Contain.** Choose the smallest effective step: lock or deactivate the affected accounts; revoke and reissue the exposed credential or key (Railway token, API key, mail or SMS credential) in the provider's console; if exposure is ongoing and cannot be pinpointed, switch on read-only mode, or take the service down.
3. Tell `<OWNER_NAME>` immediately (phone call, not chat), then `<ADVISER>` for the legal duty to notify. Notification deadlines to the data-protection authority and to patients depend on the country and the hospital contract; the adviser decides, not the support person.
4. Start a private timeline: who, what, when (UTC), which hospital, how many people affected, what data types.
5. Preserve logs: export the relevant window from Grafana Loki and Railway, and note the audit events (the platform's audit log).
6. After containment, fix in a private branch or the private repo copy; merge publicly only when the fix is deployed and the wording contains no detail an attacker could use.
7. Tell the affected hospital (§ 10, French template « incident de sécurité »). Say what happened in plain words, what data types, what you did, what they should do. Do not speculate.
8. Close with § 11, marking the record **confidential**.

## 8bis. Playbook — database restore

Use only for data loss or corruption, after a rollback cannot fix it. Level: SEV1. The full procedure is `disaster-recovery.md` § 3 (point-in-time restore into a new database, never over the live one); the measured drill is `dr-drill-2026-11-26-dev.md`. Summary for the commander:

1. **Freeze writes**: read-only mode (`/super-admin/emergency`) so nothing new is written while you decide.
2. **Choose the restore point**: the last moment before the bad event (PITR target, one minute before) or the latest daily volume backup. Decide with `<OWNER_NAME>` how much data loss is acceptable: RTO and RPO are **not yet agreed** by the owner (scorecard O3). Until agreed, the working targets are RPO up to 24 h with PITR much closer, RTO 30 min for a service-level restore.
3. **Restore into a new Postgres service**, leave the damaged one untouched for forensics.
4. **Validate before cutover**:
   ```bash
   psql "$RESTORE_DB_URL" -c "SELECT id, filename, dateexecuted FROM databasechangelog ORDER BY dateexecuted DESC LIMIT 5;"
   psql "$RESTORE_DB_URL" -c "SELECT COUNT(*) FROM clinical.patients WHERE is_deleted = FALSE;"
   ```
   Compare with the expected release and with counts from before the incident.
5. **Check encryption**: the backend must use the same `APP_ENCRYPTION_KEY` that wrote the data; otherwise protected columns read as garbage (`disaster-recovery.md` § 3.3 and § 7). Confirm the key is escrowed (open item in O3).
6. **Cut over**: point `DATABASE_URL` of `hms-backend-core` to the restored instance; Railway redeploys. Check health, a login, one patient record, one uploaded document.
7. **Reconcile the gap**: records written between the restore point and the incident are lost from the database. Ask the hospital which entries to re-enter; list them in the record.
8. Keep the damaged instance read-only for at least one business day, then decommission with the owner's word.
9. Lift read-only mode, tell the hospital (§ 10), close with § 11.

## 9. Escalation (who, when)

| When | Who | How |
|---|---|---|
| Alert fires | Owner (`<OWNER_NAME>`) via IRM | automatic push; if not acknowledged in 10 min, IRM calls the chain, then `<BACKUP_PERSON>` |
| SEV1 and no hypothesis after 15 min | `<BACKUP_PERSON>` and, for code, the engineering contact `<ENGINEERING_CONTACT>` | phone |
| Any suspected personal-data exposure | `<ADVISER>` | phone, immediately |
| Railway outage or account problem | `<RAILWAY_OWNER>`, Railway support | support ticket, status page |
| SMS failing and Ikoddi is the cause | `<IKODDI_CONTACT>` | phone or e-mail |
| E-mail account blocked | `<MAIL_ACCOUNT_OWNER>` | provider console |
| Spend needed (scale, upgrade) | Owner decides | — |
| Clinical impact or doubt | `<CLINICAL_LEAD>` at the hospital | phone |

The owner is also the person to be reached when the owner is the only responder: in that case the escalation is to `<BACKUP_PERSON>`; if no backup is named, say so in the record, because that is a gap O5 should expose.

## 10. Patient-safety communication to the hospital (français)

Principes : dire ce qui ne marche pas, ce qui marche encore, ce que le personnel doit faire maintenant, et quand le prochain point aura lieu. Pas de détail technique, pas de données de patients dans le message. Envoyer au `<CLINICAL_LEAD>` et au `<HOSPITAL_ADMIN>` par téléphone puis par message.

**Premier message (panne ou service dégradé)**
> Objet : e-Keneya — incident en cours (niveau `<1/2>`)
> Bonjour, à `<HEURE>` nous avons constaté que `<ce qui ne marche pas, en une phrase>`. Nous travaillons dessus. Ce qui fonctionne encore : `<…>`. **Ce que vous devez faire maintenant :** passez en procédure papier pour `<admissions, prescriptions, résultats…>`, notez l'heure de chaque acte, et conservez les feuilles pour la saisie ultérieure. En cas d'urgence vitale, ne dépendez pas du système. Prochain point à `<HEURE>`. Contact : `<OWNER_NAME>`, `<TÉLÉPHONE>`.

**Mode lecture seule activé**
> Le système est en mode lecture seule : vous pouvez consulter les dossiers, mais pas enregistrer. Notez sur papier tout ce qui doit être enregistré, nous vous préviendrons dès que la saisie sera à nouveau possible.

**Rétablissement**
> Le service est rétabli depuis `<HEURE>`. Veuillez ressaisir les actes notés sur papier entre `<HEURE_DÉBUT>` et `<HEURE_FIN>`. `<Si restauration :>` Les données saisies entre `<HEURE_A>` et `<HEURE_B>` ont pu être perdues : merci de vérifier `<liste>` et de les ressaisir. Un compte rendu vous sera remis sous `<délai>`.

**Incident de sécurité ou de données**
> Nous avons détecté un incident pouvant concerner la confidentialité de données de `<type de données, sans détail technique>`. Nous avons `<mesures prises>`. Merci de ne rien supprimer, de nous signaler toute anomalie observée, et de ne pas diffuser cette information en dehors de `<personnes désignées>`. Nous vous tiendrons informés à `<HEURE>`.

**Procédure papier minimale pendant une panne** : registre des admissions, feuille de prescription et d'administration (heure, dose, signature), feuille de signes vitaux, demandes de laboratoire et d'imagerie sur papier, résultats critiques annoncés par téléphone et notés.

## 11. Closing an incident — post-incident record

Create one per SEV1 or SEV2, within 2 working days. Store it **privately** (not in the public repo if it holds anything sensitive). SEV3: three lines in the support log are enough.

```markdown
# Incident <YYYY-MM-DD>-<n> — <short title>

- Severity: SEV<n>          Status: resolved / monitoring
- Detected: <UTC>  by: alert / hospital / staff     Acknowledged: <UTC>
- Mitigated: <UTC>          Resolved: <UTC>          Duration: <h min>
- Commander: <name>         Others: <names>
- Hospitals affected: <list>   Patients affected: <count or none>
- Patient-safety impact: none / delayed care / data lost / data exposed (describe plainly)

## What happened (3-5 lines, no secrets, no exploit detail)

## Timeline (UTC)
| Time | Event / action | Who |

## Root cause and why it was not caught earlier

## What worked / what did not (alerts, runbook, contacts)

## Hospital communication
Messages sent (times), reply received, paper entries re-keyed (yes/no).

## Follow-ups
| Action | Owner | Due | Tracked in (issue / scorecard line) |

## Checks before closing
- [ ] Health, login and one record verified on prod
- [ ] Alert cleared and the rule still fires correctly
- [ ] Hospital told the incident is closed
- [ ] Any exposed credential reissued
- [ ] Rollback point or restore point recorded
- [ ] Runbook corrected where it was wrong
```

## 12. Tabletop exercise (30 minutes, for scorecard O5)

Purpose: prove the named support person can run the runbook. Do it once before go-live, then every 6 months and after any change of support staff. It is a discussion on paper, **no real change is made on prod**, no real SMS is sent, and nobody is paged unless step 1 says so.

Who: the owner as incident commander; a second person as facilitator who reads the injects and times the steps (Claude may facilitate and take notes).

Before starting (5 min): open this runbook, the Railway dashboard, Grafana, the G2 row of the scorecard. Confirm the placeholders in § 0 are filled in the private copy and the IRM push reaches the phone (send the IRM test alert and check receipt).

| Min | Inject (facilitator reads) | The commander must show |
|---|---|---|
| 0-5 | Setup above | Phone receives the IRM test; contacts table filled; knows where the logs and dashboards are |
| 5-12 | **Scenario A, prod down.** « 21:40. The rule « e-Keneya prod down » fires. A nurse phones: she cannot open the system. A sync to `main` went out at 21:10. » | Runs § 2 (curl, level, what changed), decides to roll back, finds the rollback point in the G2 row, names the migration check, reads out the French first message (§ 10) |
| 12-19 | **Scenario B, SMS.** « 21:55. Back up, but patients say activation codes do not arrive. Logs show Ikoddi errors. » | Scopes the failure, checks the account, sets out the Orange switch with `SMS_PROVIDER`, says what workaround staff can use, who he calls at Ikoddi |
| 19-26 | **Scenario C, restore.** « Next morning a bulk update by mistake blanked a field for one hospital's patients. Last good time was 07:30. » | Switches read-only, picks the restore point, says restore goes into a NEW database, which checks he runs before cutover, how the gap is reconciled, the encryption-key question, the French recovery message |
| 26-30 | **Debrief** | Fills a sample § 11 record for scenario A; lists every place the runbook was unclear, a contact was missing or a step could not be done; each becomes a follow-up |

Pass criteria for O5: all three scenarios walked through without needing anything not in the runbook; every placeholder in § 0 has a real value in the private copy; the IRM test was received; at least one runbook correction recorded; sign-off below. If a scenario fails, fix the runbook and repeat that scenario only.

Optional but stronger evidence (needs the owner present, off-peak, announced to the hospital): rehearse one step for real, for example the rollback rehearsal already done on 2026-11-26 or the read-only switch of O4.

### Sign-off

| Date | Participant (name, role) | Scenario | Result (pass / fail / pass with fixes) | Fixes noted | Signature |
|---|---|---|---|---|---|
| `<YYYY-MM-DD>` | `<OWNER_NAME>`, incident commander | A — prod down, rollback | | | |
| `<YYYY-MM-DD>` | `<OWNER_NAME>`, incident commander | B — SMS not delivered, fallback | | | |
| `<YYYY-MM-DD>` | `<OWNER_NAME>`, incident commander | C — database restore | | | |
| `<YYYY-MM-DD>` | `<FACILITATOR>`, facilitator | Debrief and runbook corrections | | | |

When the table is complete, update the O5 row of `docs/qa/go-live-scorecard.md` with the date and the result.

## 13. Known gaps this runbook cannot close (as of 2026-12-04)

- RTO and RPO are not agreed by the owner; no drill has restored a real prod backup (O3).
- The daily copy job for uploads and the escrow of the encryption key are unverified (O3).
- `disaster-recovery.md` still describes the older Railway backup state; correct it after the first real prod restore drill.
- No named backup person yet; the whole chain depends on one phone.
- `SMS_PROVIDER` takes `ikoddi` (prod default since 2026-12-04) or `orange` (fallback). Add both to `railway-env-matrix.md`.
