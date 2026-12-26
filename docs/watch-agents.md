# Watch agents

Agents that follow what people do in pharmacy, billing, prescribing, the laboratory, hospital stays, the blood bank and sign-in, and list the
problems they confirm. On for the dev environment only (`app.watch.enabled`, variable `WATCH_AGENTS_ENABLED`). Page:
`/super-admin/watch`, super admin only.

## How it works

1. `WatchActivityInterceptor` notes each finished request on a watched route: method, route pattern, response code, time
   taken. No patient, user, body or query string.
2. Every 15 seconds the watch agents (`PharmacyWatchAgent`, `BillingWatchAgent`, `PrescribingWatchAgent`,
   `LabWatchAgent`, `StayWatchAgent`, `BloodBankWatchAgent`,
   `SignInWatchAgent`) report what looks wrong.
3. The main agent (`MainWatchAgent`) asks the agent that reported it to check again after 30 seconds.
4. Found again: confirmed, numbered, in the Excel file under its severity. Not found again: dismissed. Not used enough
   since: asked again later, and the function stays orange; after 24 hours it is dismissed. A refused request (4xx)
   counts neither way.

On the page, the graph moves: a dot goes from each function in use to its agent, and the agents' sentences appear in
turn, each one travelling to whom it is said. It shows what the panel says in words, and can be paused; it starts paused
for someone whose device asks for less motion.

A second check only reads. It never repeats a person's action, so it cannot create a payment or a dispense.

| Rule | Reported when | Confirmed when | Severity |
| --- | --- | --- | --- |
| Failed action | a write answers 5xx | at the second check, whether or not anybody repeats it | High |
| Database refusal | the database refuses what the server wrote, other than a duplicate; people are told 400 | as a failed action for a write, as a failed read for a read | High for a write, Medium for a read |
| Failed read | a read (GET, or a search the endpoint declares `@ReadsOnly`) answers 5xx | it fails again more than 10 seconds later, or was dismissed or marked as fixed in the last 24 hours | Medium |
| Slow response | a success takes over 8 seconds | most of 3 or more later requests are slow too | Low |
| Dispense without stock movement | a fill from a lot has no dispense movement of that lot within 30 seconds | still so when read again | High |
| Duplicate payment | same invoice or fill, amount, method, reference and person within 15 seconds; for a counter sale, same pharmacy and buyer (or no buyer on either) within 5 seconds; a pharmacy payment or sale also has the same currency, whatever its case and spaces | still so when read again | Critical |
| Medicine check broke | a check of the order being written throws (`CdsRuleEngine`); whether that order was held or went on depends on the check, and the finding does not say | at the second check, whether or not it breaks again | High |
| Signed without signature | a prescription has a signing time but no signer or no digest | still so when read again | High |
| Critical result without alert | a released lab result is flagged critical and has no alert stamp | still so when read again | Critical |
| Closed stay holds a bed | a stay that was discharged, cancelled, or closed by a death or in error still has an open bed stay | still so when read again | High |
| Transfusion without a safeguard | a transfusion was hung and checked by the same staff member, or names nobody for one of the two, or its bag was issued for another request, or its patient is not that of the request | still so when read again | Critical |
| Burst of locked accounts | 5 accounts or sign-in names are locked after wrong passwords within 10 minutes | at the second check, whether or not it goes on | High |

A payment a patient declared is compared with the ones declared beside it when it is confirmed, however late.
A database refusal is an issue of its own, apart from a server error on the same route, and keeps the 400 people
got. "Mark as fixed" closes an issue and can name the pull request that fixed it: a number only, so no name can be typed
there; it is in the Excel file. What failed before it opens no new one. A payment or a dispense is reported once only,
so correct the record first; a dismissed payment is reported again only if it then repeats another one.

How often each function worked today is kept in `platform.watch_uses` (V772): each server adds its own count every
15 seconds and when it stops, so a deployment no longer shows every function as unused.

A failure waits in the database too (V776). The server that met it saves it to `platform.watch_failures_waiting` every
15 seconds and when it stops; the round reads the table, whichever server runs it, and deletes each row with the finding
it made, in one transaction, so a failure is read once. A row carries what a finding names and no more: the rule, the
function, the method, the route pattern, the response code and the time. When account locks happened is kept the same
way in `platform.watch_account_locks`: the time only, deleted once no rule can read it any more (40 minutes).

The prescribing agent follows prescriptions, refills and the medicine checks. A check that broke is named by its fixed
code (for instance `adult-paracetamol`), shown where a request has its route; it has no response code, because no request
was answered wrongly. Of a prescription the agent reads the signing time and whether the signer and the digest are
there, never the medicine, the dose or the patient. Whether the prescriber reviewed the warnings is not recorded on the
order, so no rule can read it.

The laboratory agent follows lab orders and samples, lab results and cultures, and the bench (instruments, inventory,
quality control, the analyser link). The release of a critical result writes its alert and the stamp
`critical_notified_at` with the result; a released result flagged critical without that stamp reached the chart and
nobody was told. The agent reads the release time, the flag and the stamp, never the test, the value or the patient. A
result that is critical only by its test definition's limits, with no flag, is not read. The stamp says that the alert
step ran with the release, not who was reached: where the prescriber has no account the step tells the nurse in charge
and the cover and stamps all the same, and whether anybody answered is the escalation sweep's matter, not the agent's.
The lab settings (`/lab-test-definitions`, `/lab-reflex-rules`), a patient's own results
(`/patients/{patientId}/lab-results`) and the platform's list of lab orders (`/super-admin/lab-orders`) are not watched.

The stays agent follows admissions and order sets, discharges and transfers. Closing a stay ends its bed stay in the
same transaction; one left open keeps the bed from the next patient. This rule reads every open bed stay, whenever its
stay was closed, through the index V680 already built. The agent reads the stay's status and the bed stay's end, never
the patient, the reason or the notes. A transferred stay is not read.

The blood bank agent follows the blood stock and groups, blood requests (crossmatch, issue, releases) and what is given
at the bedside. The application refuses a transfusion one person checks alone, a bag issued for another request and a
patient who is not the request's; the rule reads the saved transfusion for the same three, by id, so a path that went
round those checks shows. It does not judge compatibility: that needs the groups, which the agent never reads.

The sign-in agent follows signing in and out, the second step, and passwords and account access. The sign-in throttle
tells it that an account was locked, and nothing else: no name, no account, no address. Five locks within ten minutes
are reported once, as a count; every further lock in the same burst adds one to it. The ten minutes end at each lock,
not at the round that reads them. A colleague's confirmation at a bedside that locks is not counted: their sign-in stays
open. A burst can be people guessing passwords or a
sign-in that stopped working. The locks of every server are counted together, and a restart forgets none that was
saved. The routes asked all
the time (`/auth/ping`, `/auth/token/refresh`, `/auth/csrf-token`) are not watched: they would push the other requests
out of the log.

These are fixed rules. No AI model is called and nothing leaves the server. To find a duplicate, the payment rule compares
who paid, who recorded it and the reference typed; a finding keeps none of them, only the ids of the two payments.

## Limits

- Requests are seen, not clicks that send nothing or errors that stay in the browser.
- Not watched: billing settings (`/billing`), patient insurance (`/patient-insurances`), the patient portal
  (`/me/patient`), the reception desk (`/reception`), and the pharmacy directories (`/pharmacies`,
  `/pharmacy-registry`). A test fails when a new pharmacy or billing route is neither watched nor listed here.
- A repeat the cashier confirmed on purpose within 15 seconds is listed too: the confirmation is not stored.
- A stock movement has no link to its dispense, so two dispenses of one lot within 30 seconds can hide a missing one.
- Between two saves, a server keeps the first and the last 99 failures of each route, the last 500 account locks and
  the last 5,000 other requests in memory: no failing route is lost, but an older slow response can be. A round reads
  1,000 waiting failures, oldest first, and the rest at the next. Once 20,000 rows wait, a server saves no more and
  keeps what it noted in that bounded memory, so rounds that cannot run fill no table. The limit is a guard,
  not a quota: servers that save at the same instant can each pass it by one bounded batch.
- The day's counts, the findings, the failures and the account locks are shared by every instance. The requests that
  worked are not: each instance reports the slow responses it answered itself and checks again with its own requests,
  so a second check can take longer where several instances run. Every instance saves its failures, its locks and its
  count on its own schedule, whichever instance runs the round and whatever the round did, and once more when it
  stops; a server that is killed loses what happened since its last save, 15 seconds at most.
- A failure saved after its issue was dismissed is counted on it, and has the issue checked again when with it the
  problem lasted longer than 10 seconds. It is set aside when the problem was marked as fixed since, or is already
  being followed again.
- A lock that another server saves after a later lock was already counted completes a burst but adds nothing to a
  count that is already open.

## Turning it on in production

Install the version that brings V750 to V753 and V773 to V775 while the cash desk, the pharmacy, prescribing and the
laboratory are quiet: each builds an index, and waits for the rows being saved in its table while new ones wait behind it.

Then set `WATCH_AGENTS_ENABLED=true` on the backend service. The tables (V745, V772, V776) are already there; the page shows
that the agents are off until then.
