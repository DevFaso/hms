# Watch agents: data checks

The watch agents ([watch-agents.md](watch-agents.md)) judge requests: failed, refused by the database, slow, not used
today. A request can succeed and leave a wrong record. The data checks read the records themselves: each one is a rule
that must always hold, and a record that breaks it is a finding. Same switch (`app.watch.enabled`), same page
(`/super-admin/watch`), same audience: super admin only.

## How it works

- `WatchDataCheck` lists the checks. Each is one `SELECT` that returns the id of the record and the id of its hospital,
  and nothing else. No name, no phone number, no typed text is read, kept, logged or sent to the page.
- `WatchDataCheckScheduler` runs them every 5 minutes (`app.watch.data-checks.every`), 30 seconds after start, under a
  scheduler lock. No request of a person ever runs a check.
- `WatchDataCheckRunner` reads each check in its own read-only transaction with a 10-second limit, 50 records at most
  (one more is asked for, only to say « there are more »). A check that cannot be read is marked as such and does not
  stop the others.
- A check ends `ORDER BY <its period column> DESC, id`: the latest records first, and the order the index of the
  period gives, so the cap stops the read early. Ordered by id alone, PostgreSQL walks the primary key instead.
- A check bounded by a period reads the last 14 days (`app.watch.data-checks.lookback`).
- Nothing is saved. Each round reads every check whole again, so a record that breaks a rule is one finding for as
  long as it does, and it leaves the page once the record is right again or older than the period. The last round is
  kept in the memory of the server that ran it; after a restart the page says « not run » until the first round.
- Nothing is ever corrected.

## What the page shows

One card per agent: the sentence of each check (« what I check »), and what the last round found.

| Card | Meaning |
| --- | --- |
| Every check ran and found nothing | all of the agent's checks were read in the last 15 minutes and none found a record |
| Requests succeed, but a data check found records | the count, then the record ids by hospital. « Requests succeed » is said only by an agent with a function used today and working, and none with an issue; otherwise the card says only that a data check found records |
| Checks not run | a check was never read, was read more than 3 rounds ago, could not be read, or checks something switched off on this server: nothing is known |

A check lists 50 records at most. When it has more, every count that includes it reads « 50+ », never a bare 50.
An agent's total counts each record once: an invoice that breaks both billing rules is one wrong record.

A check line says one of: nothing found, wrong records, not run, could not be run, or « not run: what it checks is
switched off on this server » (`OFF`). `MESSAGE_NOT_SENT` is `OFF` where `app.patient-notifications.enabled` is
false: nothing is sent there, so every message waits and the check would report the setting, not a wrong record.

On the graph, an agent with no request issue whose data check found records says so instead of « everything I follow
works », with the same rule for « my requests succeed ».

## The checks

| Check | Agent | Rule | Bound |
| --- | --- | --- | --- |
| `INVOICE_TOTAL_NOT_ITS_LINES` | Billing | an issued invoice (sent, partially paid, paid) that has lines: its total equals the sum of its lines less its standing discounts, waivers and credit notes | invoices written in the period, index V778 |
| `INVOICE_REFUNDED_ABOVE_RECEIVED` | Billing | the amount refunded is never above the amount received | invoices written in the period, index V778 |
| `TRANSFUSED_ABOVE_THE_BAG` | Blood bank | the volume transfused is never above the volume of the bag | transfusions started in the period, index V775 |
| `QC_ACCEPTED_AGAINST_ITS_OWN_RULE` | Laboratory | an accepted control run is not stored as beyond 3 deviations from its target (`OUTSIDE_3SD`) nor with a Westgard rejection rule (`1_3S`, `2_2S`, `R_4S`, `4_1S`) | runs dated in the period, `idx_qc_events_recorded_at` |
| `DISCHARGED_BEFORE_ADMITTED` | Stays | a discharged stay's discharge time is not before its admission time | stays recorded in the period, `idx_admissions_created_at_desc` (V91) |
| `TWO_OPEN_STAYS` | Stays | a patient has one open stay at most at one hospital; of a pair, the one recorded later is reported (by when it was recorded, not by its admission time, which can be typed in the past) | stays recorded in the period, `idx_admissions_created_at_desc` (V91) |
| `STOCK_BELOW_ZERO` | Pharmacy | a medicine's stock on hand at a pharmacy is not below zero | no period: a stock that went below zero long ago is still wrong and must stay on the page. The stock summaries (one row per medicine and pharmacy) are read whole |
| `MESSAGE_NOT_SENT` | Patient messages | a message to a patient is not still waiting more than 15 minutes after it was due. Not read where sending is switched off | messages due in the period, `idx_pnd_dispatch` |

## Limits

- An invoice with no line keeps the total typed for it and is not compared.
- « Paid above the total » is not a check: a credit note on a paid invoice, or a check-in copay above the visit's
  total, leaves more money than the bill on purpose (the refund due).
- A transfusion or a bag with no volume recorded is not compared.
- A control run accepted with no target is not reported: with no target nothing rejects it, and the operator's
  decision stands by design. A run with a `1_2S` warning only is not reported either. Only what is stored on the run
  is compared; nothing is recalculated.
- A stay recorded more than 14 days ago is not read, for its discharge time or as the second open stay of a pair.
- A stock lot cannot go below zero: the database refuses it (`chk_sl_remaining_nonneg`). Only the summary is read.
- Only messages to patients (`patient_notification_deliveries`) are read; the mail outbox and SMS receipts are not.
- With more than one server, only the one that ran the last round shows it; the other says « not run ».

## Adding a check

Add a constant to `WatchDataCheck` (its agent and its query, ordered by its period then id; and, if it checks
something a setting can switch off, the name of that setting), its sentence in `fr.json`, `en.json` and `es.json` under
`WATCH.DATA_CHECK`, one sound and one broken record in `WatchDataChecksIT`, and a row above. The runner, the API and
the page need no change.
`WatchDataCheckGuardTest` refuses a check that writes, selects anything but two ids, has no bound, is not ordered by its period, or has no
sentence.
