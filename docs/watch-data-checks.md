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

An **information** check lists records that are as the product allows and that somebody should still know of. Its
line reads « for information » (`NOTED`) with the ids; the card never counts them as wrong records, the graph never
speaks of them, and a card with nothing else to say reads « no wrong record; points worth knowing are listed below ».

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
| `BLOOD_UNIT_GIVEN_YET_IN_STOCK` | Blood bank | a bag that was hung at the bedside is not still offered by the stock (on hand, reserved for a request, returned as unused) | transfusions started in the period, index V775 |
| `CROSSMATCH_USED_AFTER_INVALIDATED` | Blood bank | a bag is not hung on a crossmatch marked as no longer standing (group corrected, antibodies found) before the transfusion started, unless an emergency release was made once it was marked | transfusions started in the period, index V775 |
| `DOSE_GIVEN_WITHOUT_TIME` | Stays | a dose recorded as given carries the time it was given (every path that records one saves it) | doses due in the period, `idx_mar_scheduled` |
| `DOSE_GIVEN_WITHOUT_GIVER` | Stays | **information**: a dose recorded as given with nobody named as having given it. The product accepts it; it usually points at a nurse's account with no staff record at that hospital | doses due in the period, `idx_mar_scheduled` |
| `STAFF_GONE_WITH_WORK_LEFT` | Sign-in | a person no longer active (staff record off, account off or deleted, or assignment off) has no work certainly still to come at their hospital: a free slot starting more than a day from now, an active weekly template, a scheduled shift or an open visit not flagged for reassignment dated tomorrow or later | no period: the staff records that are off, and for each its work from tomorrow on |
| `TILL_DIFFERENCE_NOT_REVIEWED` | Billing | a till closed with a difference in its last count is reviewed within 48 hours (`app.watch.data-checks.review-due`) | tills closed in the period; no index of its own (see Limits) |
| `DISPENSED_ABOVE_PRESCRIBED` | Pharmacy | a fill gives no more than it was asked for, and no more than its whole prescription allows (same unit, one unit of margin) | fills recorded in the period, `idx_disp_created_at` |
| `RESULT_RELEASED_AFTER_REJECTED_QC` | Laboratory | after a rejected control run, no result of that test at that laboratory is released without a recorded override before a run of the same level is accepted; the run is the record named | runs dated in the period, `idx_qc_events_recorded_at`; orders recorded in the period, `idx_lab_orders_created_at_desc` |
| `ACTIVATION_SMS_NOT_DELIVERED` | Sign-in | an activation SMS the provider accepted and the operator reported as impossible to deliver is not left as it is while the invitation still waits on that code: no newer code, no later SMS accepted, nothing done at the desk. The delivery receipt is the record named | SMS accepted in the period, `idx_sms_delivery_receipts_state` |
| `INVITATION_PAST_ITS_CODE` | Sign-in | **information**: a staff invitation still waiting although its code is dead (the life the assignment service gives a code: its constant `CONFIRMATION_CODE_EXPIRY_HOURS`, 48 hours, read by the check and not copied) | codes sent in the period; no index of its own (see Limits) |
| `MEDICINE_WITHOUT_STRENGTH` | Pharmacy | **information**: an active medicine of the catalogue records no strength | no period: the catalogue, a list of medicines |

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
- A bag cannot be transfused twice: the database refuses a second transfusion of one bag (`uq_admin_unit`, V134).
  `BLOOD_UNIT_GIVEN_YET_IN_STOCK` reads the step before. A bag whose transfusion ended and that is still « issued »
  is not reported.
- `CROSSMATCH_USED_AFTER_INVALIDATED` does not see a crossmatch done again since: a new result on the pair clears
  the mark. A mark put after the bag was hung is not a finding.
- The sentences on the page name no delay: the delays are settings (`overdue`, `review-due`) or the product's own (the life of a code), and the
  page does not know their value.
- Not checked yet: a prescription-only medicine sold at the counter without a paper prescription (its columns are
  not merged), and a hand-over made against a strength conflict (the conflict is computed at hand-over and not
  stored: no read of saved records can decide it).
- A dose is saved as given without a giver when the account that recorded it has no staff record at that hospital:
  the product accepts it, so `DOSE_GIVEN_WITHOUT_GIVER` is information and counts no wrong record; it points at that
  account. Only a given dose with no time (`DOSE_GIVEN_WITHOUT_TIME`) is reported as wrong. A dose due more than 14
  days ago is not read by either.
- `STAFF_GONE_WITH_WORK_LEFT`: a deactivation hands the work to come over at once and a catch-up does it every six
  hours for the paths that skipped it, so one found is work neither has taken. The product's own list
  (`StaffRepository.findNoLongerActiveWithWorkLeft`) is wider, from yesterday on, and its hand-over then decides with
  the hospital's clock; the check reads only work dated tomorrow or later (a slot: more than a day from now), because
  a shift already started when its holder was switched off, a slot of this morning or a visit of today nobody closed
  stay as they are and are no fault. Work left for later the same day is therefore not seen. A person switched off
  with nothing left, and an invitation still waiting with no work planned, are not reported. Someone invited and not
  yet active who has a shift or a slot planned is listed: the server normally refuses to schedule them. « Tomorrow »
  and « a day from now » are cut on the server's clock (UTC): for a hospital ahead of UTC, a shift of the hospital's
  own today can be listed during at most that offset.
- `TILL_DIFFERENCE_NOT_REVIEWED` reads only the count of the last closing; a till reopened and closed again balanced
  is not reported. The till table has no index on the closing time: the check reads the table (one row per cashier,
  till and day).
- `DISPENSED_ABOVE_PRESCRIBED` reads the prescription as it is today: nothing stored says what it allowed when the
  fill was made, so a fill within an order that was reduced afterwards is reported.
- `DISPENSED_ABOVE_PRESCRIBED` does not add up several fills of one prescription, and does not compare a fill
  counted in another unit than its order unless the fill records its count in the order's unit.
- `RESULT_RELEASED_AFTER_REJECTED_QC` is the costliest check: about two seconds on a heavy synthetic load, under the
  ten the runner allows.
- `RESULT_RELEASED_AFTER_REJECTED_QC` knows the test and the laboratory, like the release gate, and not the
  instrument: a result does not carry it. Between two runs given the same time, the later is the one entered last, as
  for the gate. A run entered afterwards with an earlier time reads as if it had been there
  when the result was released. A run that could not be judged (no target) is neither rejected nor accepted.
  Results of orders recorded more than 14 days ago are not looked at.
- `ACTIVATION_SMS_NOT_DELIVERED` reads the activation SMS only (not the e-mail, not other SMS), and only where the
  operator sends delivery receipts: an SMS accepted with no receipt, or one whose delivery is uncertain, is not
  reported. A person whose welcome e-mail carried the code is still listed until they
  activate.
- `INVITATION_PAST_ITS_CODE` takes the life of a code from the assignment service's constant, a value fixed at build
  time and not a setting: changing it there changes the check with it.
- `INVITATION_PAST_ITS_CODE` reads staff invitations only, and the assignment table has no index on when a code was
  sent: the check reads the table (one row per account, role and hospital).
- With more than one server, only the one that ran the last round shows it; the other says « not run ».

## Adding a check

Add a constant to `WatchDataCheck` (its agent and its query, ordered by its period then id; if it checks
something a setting can switch off, the name of that setting; `Kind.INFORMATION` if what it lists is not wrong), its
sentence in `fr.json`, `en.json` and `es.json` under
`WATCH.DATA_CHECK`, one sound and one broken record in `WatchDataChecksIT`, and a row above. The runner, the API and
the page need no change.
`WatchDataCheckGuardTest` refuses a check that writes, selects anything but two ids, has no bound, is not ordered by its period, or has no
sentence.
