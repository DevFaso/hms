# Watch agents

Agents that follow what people do in pharmacy and billing, and list the problems they confirm. On for the dev
environment only (`app.watch.enabled`, variable `WATCH_AGENTS_ENABLED`). Page: `/super-admin/watch`, super admin only.

## How it works

1. `WatchActivityInterceptor` notes each finished request on a watched route: method, route pattern, response code, time
   taken. No patient, user, body or query string.
2. Every 15 seconds the watch agents (`PharmacyWatchAgent`, `BillingWatchAgent`) report what looks wrong.
3. The main agent (`MainWatchAgent`) asks the agent that reported it to check again after 30 seconds.
4. Found again: confirmed, numbered, in the Excel file under its severity. Not found again: dismissed. Not used enough
   since: asked again later, and the function stays orange; after 24 hours it is dismissed. A refused request (4xx)
   counts neither way.

A second check only reads. It never repeats a person's action, so it cannot create a payment or a dispense.

| Rule | Reported when | Confirmed when | Severity |
| --- | --- | --- | --- |
| Failed action | a write answers 5xx | at the second check, whether or not anybody repeats it | High |
| Failed read | a read (GET, or a search the endpoint declares `@ReadsOnly`) answers 5xx | it fails again more than 10 seconds later, or was dismissed or marked as fixed in the last 24 hours | Medium |
| Slow response | a success takes over 8 seconds | most of 3 or more later requests are slow too | Low |
| Dispense without stock movement | a fill from a lot has no dispense movement of that lot within 30 seconds | still so when read again | High |
| Duplicate payment | same invoice or fill, amount, method, reference and person within 15 seconds; for a counter sale, same buyer or pharmacy within 5 seconds | still so when read again | Critical |

A payment a patient declared is compared with the ones declared beside it when it is confirmed, however late.
A record the database refuses is answered 400 but counted as a server error (500), except a duplicate. "Mark as fixed"
closes an issue; what failed before it opens no new one. A payment or a dispense is reported once only, so correct the
record first; a dismissed payment is reported again only if it then repeats another one.

These are fixed rules. No AI model is called and nothing leaves the server.

## Limits

- Requests are seen, not clicks that send nothing or errors that stay in the browser.
- Not watched: billing settings (`/billing`), patient insurance (`/patient-insurances`), the patient portal
  (`/me/patient`), the reception desk (`/reception`), prescriptions (`/prescriptions`, `/refills`), medication history
  (`/medication-history`), and the pharmacy directories (`/pharmacies`, `/pharmacy-registry`). A test fails when a new
  pharmacy or billing route is neither watched nor listed here.
- A repeat the cashier confirmed on purpose within 15 seconds is listed too: the confirmation is not stored.
- A stock movement has no link to its dispense, so two dispenses of one lot within 30 seconds can hide a missing one.
- When rounds stop for a while, the log keeps the first and the last 99 unread failures of each route, and the last 5,000
  other requests: no failing route is lost, but an older slow response can be.
- Request counts live in one instance's memory and restart with it. Move them to a shared store before turning the agents
  on where more than one instance runs.

## Turning it on in production

Set `WATCH_AGENTS_ENABLED=true` on the backend service. The table (V745) is already there; the page shows that the agents
are off until then.
