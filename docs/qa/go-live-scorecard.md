# e-Keneya go-live scorecard: first hospital, Burkina Faso

**Refreshed 2026-12-04 on evidence only, no new test** (r66–r82, the dev restore drill, the owner's prod tests of 2026-11-26, the merged PRs since 2026-11-20 and sync #14; see « Changes 2026-12-04 » at the end). Earlier: updated 2026-11-21 after r66–r69 (see « Changes since r65 »). Rebuilt on 2026-11-15 on the agreed 40-line checklist. **Reconciled 2026-11-17** with the r55–r57 dev reports, the owner's prod tests of 2026-11-15/16 and the merged Codex work (all X1–X8 PRs merged by 2026-11-17, see `docs/plan/codex-go-live-status-2026-11-15.md`). Merged code never counts as PASS by itself: each line moves only on a dated dev or prod test. The r58 dev re-test of the 2026-11-16/17 merges (#1179–#1195) is running.

**Sources:**
- the QA reports in this folder (r43 to r82);
- `docs/runbooks/dr-drill-2026-11-26-dev.md`, `docs/compliance/data-procedures.md`, `release-exceptions-register.md` and the research reports in `reports/`;
- the merged PRs since 2026-11-20 (`gh pr list`);
- `no-tested.md` and `approvals-register.md`;
- the session handoff;
- a code check of what is built;
- GitHub security alerts.

**Scope:** French is mandatory and English is secondary. Spanish is out of scope, so ES-only defects are ignored.

**What prod runs (2026-12-04):** main b7f1ad76b = sync #14 of develop 70812e570 (346 changeSets), then d5316b7f8 after three automatic portal dependency bumps; rollback point 850d305fd; migrations clean, health 200. The prod backend had to be redeployed from source after the sync push. Prod SMS now goes through Ikoddi with sender e-keneya (allowlist empty). Sync #14 carries the r82 fixes, which were **not re-tested on dev** before it (r83 pending). Prod still has no hospital and no clinical activity.

**Earlier state (2026-11-19 15:15 UTC):** main 2724b58de, sync #7 = develop fa30a5c60, Liquibase to V317 (V306, V315, V316, V317 ran), rollback point 171023877. Earlier: main bd0e5dcbf (sync #2, 2026-11-16 01:15, Liquibase to V301; rollback point 8a219950b). Sync #1 on 2026-11-15 brought #1172 (V299) and #1174 (V300) to prod. Prod has had no clinical activity. **Update 2026-11-21:** prod is on sync #9 (main d75d03af4), which contains everything tested in r66–r69. The sync #7 line above is the state at the r65 update. All PASS evidence below is still from dev; prod has had no QA round (G4).

## Rules

- **PASS** needs a passing QA report on the running app, or a test by the owner, **and** a verification date. A line with no date cannot PASS. A screen that only loads does not count.
- **FAIL** is everything else, including features that are built but untested, and lines whose evidence covers only part of the requirement.
- **N/A** needs a written reason, and comes off the denominator.
- **Score:** PASS ÷ (40 − N/A).
- **Dev evidence:** every PASS below was verified on **dev**, except S5 (a repository scan, GitHub API) and O1, O4, G2 and D5 (owner tests and read-only checks on **prod**). Prod has never had a QA round, which line G4 covers.
- **A later failing test reopens a line.** A PASS goes back to FAIL when a later round finds a Medium or higher defect on the clause the line names; a merged fix does not restore it until it is re-tested on the running app (C4 on 2026-12-04).
- **Owners:** no person is named anywhere in the repo for clinical, finance, security, privacy, support or on-call duties. Where the approvals register names only a **role**, the owner is "UNASSIGNED (role: …)".
  - "Project owner" is the person who decides syncs and prod.
  - "Engineering QA" is the team's dev QA rounds (Claude/Codex agents).

## Headline

| Measure | PASS | Denominator | Score |
|---|---|---|---|
| **Overall** | 27 | 41 − 3 N/A (C3, D4, M6 until a hospital) = 38 | **71 %** (C1 firm after PR #1514 merged 2026-12-06; C2 follows C1) |
| **Day-one blockers only** (26 lines after C3 N/A) | 21 | 26 | **81 %** |

| Area | PASS / lines | Score |
|---|---|---|
| Clinical | 3 / 5 | 60 % |
| Security | 5 / 6 | 83 % |
| Patient-facing | 4 / 5 | 80 % |
| Money | 5 / 5 | 100 % |
| Communications | 1 / 4 | 25 % |
| Operations | 2 / 5 | 40 % |
| Data | 2 / 4 | 50 % |
| Go-live | 1 / 4 | 25 % |

**Where it stands on 2026-12-05 (night, après la résolution de C1):** **24 / 38 overall (63.2 %) and 19 / 26 day-one (73.1 %)**. C1 moved to « PASS (provisoire — règles générales, 05/12) »: all 68 clinical rules are sourced (59) or explicitly decided as an e-Keneya convention with a rationale (9), none is left « à valider ». **This PASS is conditional on draft PR #1514 (`2e2197393`) merging** (malaria fever threshold at 37.5 °C, qSOFA read with NEWS2, the 15 unregistered rules added to the sign-off registry, guard test); if it is dropped, C1 goes back to FAIL and the totals to 23 / 38 and 18 / 26. Like M1 and D2 it rests on a provisional sign-off, to be re-signed by the médecin-chef at onboarding. C2 was NOT moved (see « Changements du 05/12 (C1, résolution) »). The base before this change was 23 / 38 and 18 / 26 (D2 passed on r93 the same night), not 22 / 38 and 17 / 26. **Earlier reading (night, after r93, D2 PASS provisoire):** 23 / 38 overall (61 %) and 18 / 26 day-one (69 %). The next paragraph is the reading before r93 and is kept for history.

**Where it stood on 2026-12-05 (evening, after r91):** 22 / 38 overall (58 %) and 17 / 26 day-one (65 %): P4 and K1 passed with the owner present (r91). C1 and D2 were then reviewed with general, sourced defaults and both stay FAIL (see « Changements du 05/12 (C1 et D2, règles générales) »): the totals do not move. Earlier the same day: 20 / 38 and 15 / 26 after the general-rules decision. One line moved, M1, to « PASS (provisoire — règles générales, 05/12) »; see « Changements du 05/12 (règles générales) ». **Ceiling for the day-one score:** the PASS of M1 rests on a provisional sign-off, so it must be re-signed by the hospital's finance lead at onboarding (the line goes back to FAIL if the hospital rejects a default). The paragraph below is the 2026-12-04 reading, kept for history.

**Where it stood on 2026-12-04:** 17 / 38 overall and 12 / 26 day-one. The last written figures were 18 / 38 and 13 / 26 (2026-11-26, after r79); C4 went back to FAIL on r82 evidence and no other line moved. Of the 14 day-one FAIL lines, 2 close on a dev re-test alone (C4, C5), 6 need the owner present (P4, K1, O3, O5, D1, G1) and 6 need a hospital or a clinician (C1, C2, M1, D2, G3, G4). So the most that engineering can reach alone is 14 / 26 (54 %); with the owner's six, 20 / 26 (77 %).

Correction: the r65 headline said 7/27 (26 %) day-one. The checklist has 27 day-one lines including C3, which is N/A, so the denominator is 26 and the r65 figure was 7/26 (27 %). **Why the score was so low at r65:** the binary rule turns every "works but not proven in full" into FAIL. Many lines miss on one sub-clause, for example C2, C5, P2, P3, P4, M3 and S2. The clinical flows themselves passed r53/r54. What is missing is mostly approvals, prod proof, operations and named owners, not new code.

## Checklist

### Clinical

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| C1 | Each hospital's enabled clinical rules are signed by its own médecin-chef (plus lead midwife / pharmacist for their rule packs) during onboarding; until signed, rules show their published source and « à valider par le médecin-chef » | yes | Hospital médecin-chef at onboarding (owner 2026-11-20: sign-off moves to onboarding; no platform-level clinician recruitment needed) | **PASS (provisoire — règles générales, 05/12)** — sous réserve de la fusion de la PR #1514 | The per-hospital sign-off is built (#1279, V356). r70 (2026-11-22): 0/43 rule sets signed at A, B and C; screens show « Provisoire — source … À valider par ». r81 platform (2026-11-27): the register for hospital A lists 52 rules and the sign-off pack PDF downloads; no sign-off saved. Rules cite published sources (reports/Burkina clinic policy decisions.md). No hospital is onboarded, so no médecin-chef has signed. **2026-12-05 (owner decision, general rules):** 68 clinical rules listed (53 registry sets + 15 alerting rules outside the registry), 54 sourced provisionally, **14 « à valider »** with no published reference (n° 10, 13, 14, 20, 22, 25, 35, 36, 39, 40, 41, 51, 60, 62), 5 code-vs-source gaps to correct; see « Validation provisoire (règles générales) 05/12/2026 » in `docs/qa/regles-cliniques-provisoires.md`. Stays FAIL **2026-12-05 (nuit, résolution) :** plus aucune règle « à valider ». Sur 68 règles cliniques : 59 sourcées et 9 décidées « convention e-Keneya (provisoire) » avec un motif (n° 10, 14, 22, 25, 35, 36, 41, 60, 62). Des 14 lignes sans référence, 5 ont reçu une source (n° 13, 20, 39, 40, 51). Écarts code / source : n° 2, 3 et 6 étaient déjà corrigés (CR-01 à CR-08) et gardent les valeurs du propriétaire (06/11 et 07/11) ; n° 54 (fièvre du paludisme à 37,5 °C, OMS) et n° 57 (qSOFA lu avec le NEWS2, SSC 2021) sont corrigés par la PR #1514 (brouillon, `2e2197393`), qui inscrit aussi les 15 règles hors registre (73 jeux au lieu de 58) avec un test de garde. **Le PASS dépend de la fusion de cette PR** ; il reste provisoire, à re-signer par le médecin-chef à l'intégration (0 jeu signé à ce jour). Détail : `regles-cliniques-provisoires.md`, « Résolution du 05/12 (soir) » | 2026-12-05 |
| C2 | Prescribing, dispensing and administration enforce the **approved** patient, medicine, dose, route, timing and allergy rules | yes | Engineering QA; rule approval UNASSIGNED | **PASS (provisoire, suit C1 — 06/12)**: la signature des règles se fait à l'intégration avec C1 (PR #1514 fusionnée, `30202a4b0`) | Testing part passes. r79 (2026-11-26): D2552 FIXED (an adult dose for a 12 kg child is refused; it needs a reasoned override and a second person's dose review; the dispense check refuses a wrong strength). r78: eMAR side. r82 clinical (2026-11-28): paracetamol 4 g/day across prescriptions refused, 10-character override reasons on the guarded fields (Low D4903 on two more fields; #1417 merged, not re-tested). Stays FAIL only because the rule sets are unapproved (C1) | 2026-11-28 |
| C3 | Blood compatibility, emergency release, bedside checks and reaction reporting pass end to end | yes | UNASSIGNED (role: transfusion lead) | N/A | Owner 2026-11-18: blood transfusion is not in launch scope for the first hospital; the blood-bank module stays hidden for it. Re-open this line before enabling transfusion anywhere | 2026-11-18 |
| C4 | Maternal and newborn alerts are consistent across observations, nursing views and clinician panels | yes | Engineering QA | **PASS** | **PASS on r83 (dev, 2026-12-04):** D4900, D4902 and D4910 FIXED (worse readings re-alert every holder, first notice reaches the hospital's doctors and midwife, a later normal set closes newborn alerts). Open Low D5002 (post-partum tab shows no trace of the mother's open alerts), D5000, D5001. **Back to FAIL on r82 evidence.** r82 clinical (2026-11-28, develop 06349ca61): labour, partograph, MEWS, delivery, newborn and postpartum pass, and the r81 ladder Mediums D4100–D4105 are FIXED. But two Mediums contradict this line: D4900 (a worse newborn or NEWS2 reading does not reach the clinicians who already hold the alert, and their item keeps the first value) and D4902 (an on-call shift in any department takes the obstetric and newborn first notices away from the maternity team). D4910 (Low): a newborn-assessment alert is not closed by a later normal set. Fixes merged (#1414, #1422) and on prod since sync #14, **not re-tested on dev**. Closes on a dev re-test. Earlier PASS: r66/r67 (2026-11-21) | 2026-11-28 |
| C5 | Lab and imaging release, corrections and critical-result escalation through acknowledgment, with absence cover | yes | Engineering QA | **PASS** | **PASS on r83 (dev, 2026-12-04):** D4951, D4145 FIXED; D4152 FIXED on the critical lists (its sibling D5020 is an access defect, counted on S1). Four-eyes release, correction notice and the ladder still pass. Absence cover is no longer the gap. r81 lab (2026-11-27): release with four eyes PASS (workflow 4); critical result, read-back acknowledgement, escalation ladder and cover for a prescriber on approved leave PASS (workflow 8). r82 lab (2026-11-28): a correction needs a reason and shows the replaced value (D4143 FIXED), a report and an image need a started exam (D4142 FIXED), critical imaging ladder PASS. Still FAIL on one Medium on the acknowledgement clause: D4951 (the radiologist who signed a critical finding can acknowledge it himself, which ends the escalation). Also open at r82: D4145 (a completed culture order shows no result to the clinician), D4152 (decision). Fixes merged 2026-12-03 (#1411, #1416), **not re-tested on dev**. The cover rule itself is provisional (C1) | 2026-11-28 |
| C6 | Death recording, correction, disputes and order reconfirmation keep an auditable, consistent state | yes | Engineering QA | **PASS** | r82 clinical (2026-11-28), workflow 14: death recorded, disputed by a second doctor and marked « saisi par erreur » by the admin, all through the screens, each step with a confirm dialog; D4117 FIXED (a no-op amendment is refused); a deceased patient's walk-in is refused with the reason. r81 clinical (2026-11-27): the same flow end to end. Held orders (continue / stop / replace) last proven in r65. Low D4909 | 2026-11-28 |

### Patient-facing

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| P1 | Registration, identity matching and duplicate handling (deliberately similar names) and hospital attribution keep the right patient | yes | Engineering QA | **PASS** | r79 (2026-11-26, dev): near-miss spellings (one space, one letter, swapped names, case and accent) with the same birth date all raise the duplicate review; saving needs a reason; national-ID search works with or without spaces; hospital B gets 404, 0 results and 0 candidates. D2520 and D2521 FIXED. #1321 (audited duplicate decisions) seen in r76 | 2026-11-26 |
| P2 | Patient and caregiver access shows only authorised records; consent and restricted-record rules enforced; denied cases tested | yes | Engineering QA | **PASS** | r82 security (2026-11-28): family-access grants PASS (the grantee reads only the granted section; revoke is immediate), minors' rights by age band PASS, record copy PASS (another patient, another hospital and desk roles refused), content of a restricted visit withheld from the other hospital on 35 read paths (the r81 Critical of this class is FIXED), refused reads add no row to « Qui a consulté mon dossier ». Earlier: r66/r67. Open: D4803 (Medium, a gap: no desk path gives a parent access to a child's record; built in #1410, merged 2026-12-03, not re-tested), D4804 (Low) | 2026-11-28 |
| P3 | Booking, rescheduling and cancellation work with no duplicate appointments after retries | no | Engineering QA | **PASS** | r65 reception (2026-11-20): double-click on booking, reschedule, cancel, check-in and walk-in each left one row; an API retry with the same booking id returned the same appointment. r82 (2026-11-28): D4220 FIXED (a finished or cancelled appointment can no longer be moved), D4229 FIXED (the same patient twice on the waiting list refused), a second same-day consultation in the same department refused (D4115). The double-click and retry checks were not re-run since r65 | 2026-11-20 (retries); 2026-11-28 (integrity) |
| P4 | Main journeys complete in French (and English): no missing translations, correct dates, units and FCFA | yes | Engineering QA | PASS | **PASS (2026-12-05, owner present):** invoice e-mail TWP-2026-000084 received in the owner's real mailbox (dev, 16:26 UTC), subject, dates and F CFA amounts in French (r91). Same single gap: no invoice e-mail has been read in a real mailbox. r82 billing (2026-11-28): invoice mails go to `*.test` addresses only (« needs owner present »). r76–r82 walked every lane in French with English spot-checks; #1324 localised server refusals and documents. Open Lows: a few English labels in the French interface (r82 security), mixed date formats (D4195, D4161). Closes when one invoice e-mail is received in a real mailbox and its subject, dates and F CFA amounts are seen in French | 2026-11-28 |
| P5 | Main journeys pass keyboard, accessibility (agreed WCAG AA scope), mobile layout and form-validation checks, including the patient apps on a real phone | no | Engineering QA (scope agreed in #1357); real-phone test: Project owner | FAIL | #1357 (merged 2026-11-27) records the agreed WCAG 2.1 AA scope for the main journeys, gated in CI at 390/768/1440; #1299 and #1318 add keyboard and announced-refusal tests. r82 route sweep (2026-11-28): 167 of 171 routes visited at three widths. Still FAIL: the patient apps were never tested on a real phone (the mobile parity PRs #1470–#1477, merged 2026-12-03/04, are untested), and D4062 (slow first load) is open | 2026-11-28 (web only) |

### Money

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| M1 | Price list, coverage, balances and rounding match hospital-approved worked examples | yes | Hospital finance lead at onboarding (re-sign); provisional sign-off by general rules 2026-12-05 | **PASS (provisoire — règles générales, 05/12)** | Engineering side, r82 billing (2026-11-28): consultation tariffs by department and the night rate are right (D4221 FIXED); insurer claims work end to end with claimed = paid + re-billed + written off + outstanding. The 2026-11-28 opens are closed on dev: D4753 FIXED (r83), D4228 FIXED (r83), D4850 and D4851 FIXED (r84a); pharmacy returns D5040, D5041 FIXED (r85). The only remaining blocker was a hospital's approval of the worked examples. **2026-12-05 (owner decision):** no finance lead exists, so the 14 worked examples and the hospital choices (till tolerance 500 F, thresholds, write-off tiers on SYSCOHADA/CGI practice) are validated provisionally with general defaults, in `docs/plan/test-hospital/m1-exemples-chiffres.md`, marked « provisoire — à revoir à la mise en service avec l'établissement ». **Not enforced by the application yet** (to implement): till tolerance, price-override threshold, refund and write-off tiers, write-off reason codes and art. 18-i export, default limit of the « à facturer » credit. The pharmacy claim payment roles were aligned by #1502 (merged 2026-12-05), **not re-tested on dev** | 2026-12-05 (provisional); engineering evidence 2026-11-28 to 2026-12-05 |
| M2 | Payments stay correct under retries, duplicate or delayed callbacks, interrupted and concurrent submissions (card/PCI N/A unless in scope) | yes | Engineering QA | **PASS** | r66 highs (2026-11-21): D2704 FIXED (a second identical payment needs confirmDuplicate). r81 and r82 billing (2026-11-27/28): every amount checked by hand matches the application and the PDF, no regression; insurer payment with partial allocation, reversal by a second person. The lost-answer, double-click and same-key race checks were last run in r65. Card payments are not in scope | 2026-11-21; no regression 2026-11-28 |
| M3 | Refunds, reversals and cancellations need authorisation and keep the original history | no | Engineering QA | **PASS** | r66 highs (2026-11-21): D2702 FIXED (reason required, requester cannot approve, payout only after approval, till shows the reversal). r82 billing (2026-11-28): reversal of an insurer payment by a second person, write-offs with four eyes, whole-share refusal by finance only; no regression. Lows: D4230 (two refusal texts), D4232 (the refund receipt shows no reason or approver) | 2026-11-21; no regression 2026-11-28 |
| M4 | Pharmacy sales, returns, stock movements and controlled-drug balances reconcile | no | UNASSIGNED (pharmacy lead) | PASS | **r85 (dev, 2026-12-05, #1482 a1f032ebd):** D5041 and D5040 FIXED — partial and repeated insured returns reduce the claim by the insurer share and refund only the patient share, shares sum to the net sale, a return after PAID raises CLAIM_CREDIT_DUE and clearing works, CSV/FHIR carry original/returned/net, reconciliation matches the ledger. Lows D5300–D5304 → debt. Earlier: **Reopened by r83 (dev, 2026-12-04):** D4753 FIXED, but D5041 (Medium): a return on an insured fill refunds the patient and leaves the insurer claim whole, and the reconciliation flags nothing. r82 pharmacy (2026-11-28): stock count in the portal (the clerk counts, the pharmacist confirms, own confirmation refused), balance-reconciliation list and refusals, consumption report with CSV, till close, transfers carry the price, an unpriced outpatient fill is refused (r81 High D4181 FIXED), receipts reopen. r81 pharmacy (2026-11-27): the witness's own confirmation on controlled movements (#1369), transfers booked on both sides. Not testable on dev: a real balance repair (no drift exists). Open, outside this line's clause: D4753 (High, insurer share at the pharmacy, see M1), ward stock D2681 (#1413 merged, not re-tested) | 2026-11-28 |
| M5 | Daily reports and cash close reconcile with receipts, provider settlements and the ledger | yes | UNASSIGNED (finance) | **PASS** | r82 (2026-11-28): pharmacy till close (close without counts refused, a shortfall needs an explanation, a closed till refuses a sale, session PDF, accountant review, reopening needs a reason, day CSV and PDF); insurer receivables ageing and reconciliation with CSV. Earlier: r66 highs and r67 smoke (D2325, D2326, D2714 FIXED). Lows: D4231 (raw codes in the day CSV), D4752 | 2026-11-28 |
| M6 | Certified e-invoicing (FEC): each hospital's tax attachment (DGE/DME/RSI/CME) is verified; a DGE/DME hospital has a compliant FEC route (its own certified billing unit, or later homologated software) before go-live, and e-Keneya never presents a document without the control module's security elements as a fiscal invoice | yes (per hospital; blocking only for DGE/DME) | Project owner + hospital accountant | N/A until the first hospital (platform part: FAIL) | Research 2026-12-05 (`research_notes/FEC facture electronique cliniques/notes.md`): CGI art. 564-566, arrêtés 2025-0047/48/49; RNI (≥ 50 M FCFA) clinics must be equipped now (sales opened 2 Nov 2026), DGE enforced from 1 Jan 2027; medical VAT exemption does not remove the obligation (medium confidence). Platform gap: e-Keneya receipts and invoices carry no « document non fiscal » notice for FEC-bound hospitals. Homologating e-Keneya itself = separate 2027 project | 2026-12-05 |

### Security

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| S1 | Frontend and backend enforce the approved role matrix, including read-only admin clinical access and no clinical actions by a super-admin alone | yes | Engineering QA | PASS | **r87 (dev, 2026-12-05, develop 7f805933d):** D5020 FIXED (r84b, #1481) and D5204 FIXED (#1487): a session acts only where its sign-in role is held (403 at the other hospital by header and by param, writes included), admin sessions see no lab values, the second factor is asked for admins whatever role they pick, bootstrap lists only the session's hospitals; single-hospital staff and patient portal unaffected. Lows D5400–D5402 → debt. Earlier: **Reopened by r83 (dev, 2026-12-04):** D5020 (Medium): a hospital admin still reads lab result values on another admin screen (detail in the private copy). r65 platform (2026-11-20): the super-admin alone got 403 on 8 clinical writes; hospital and org admins 403 on all 9. Re-confirmed in part: r81 lab (2026-11-27) admins read-only on imaging, role boundaries on lab, imaging and blood bank; r82 lab (2026-11-28) nurse and midwife imaging requests wait for a physician (r81 High D4140 FIXED), role and hospital boundaries on the new endpoints PASS; r82 route sweep: 167 routes, refusal checked for other roles. Open decision: D4152 (what an admin sees of a critical value; #1411 merged, not re-tested) | 2026-11-20 (full matrix); 2026-11-28 (partial) |
| S2 | Cross-hospital **and cross-organisation** isolation deny unauthorised access, including direct API calls | yes | Engineering QA | **PASS** | r82 security (2026-11-28): 75 calls by hospital B's doctor, nurse, receptionist and admin naming hospital A or its patients and staff wrote nothing and returned no identity (workflow 10); restricted-visit content withheld across hospitals on 35 read paths (workflow 12). The two r81 Criticals of this class are FIXED (details kept private). Cross-organisation run: r65 (208 calls, 2026-11-20). Not exercised on the running app: staff who are also patients at another hospital (D4806, cannot be set up; #1410 merged, not re-tested) | 2026-11-28 |
| S3 | Login, MFA, lockout, session expiry, logout, account recovery and removal of departed staff pass positive and negative tests | yes | Engineering QA + Project owner | **PASS** | r81 security (2026-11-27): MFA enrolment and challenge PASS (wrong, reused and backup codes, lock after 5), session per tab PASS, departed staff PASS (the open session loses access at once; refresh and sign-in refused). r82 security (2026-11-28): idle lock held by the server PASS (r81 High FIXED), password lockout, password rule and forgotten username PASS. r76: temporary passwords and 12 h sessions. Open Mediums, not on the controls this line names: D4802 and D4805 (#1412 merged 2026-12-01, not re-tested; one dev setting waits for the owner's OK), D4268 (owner decision). Real delivery of reset and reminder messages needs the owner present | 2026-11-28 |
| S4 | A documented security assessment (OWASP ASVS scope) passes | no | Engineering (assessment written by Claude); no independent assessor | FAIL (re-assessed 2026-12-05) | OWASP ASVS 4.0.3 Level 2 assessment (2026-11-23) and its written re-assessment (2026-12-05, develop 739c6f42b), both kept in the private repository because this one is public. Re-assessment verdict FAIL: of 258 L2 requirements, 153 PASS, 58 partial, 26 FAIL, 20 N/A, 1 not assessed (2026-11-23: 117 / 78 / 42). Of the original findings, 4 of 6 High and 12 of 20 Medium are closed or down to Low; 2 High and 5 Medium stay open, listed neutrally in `release-exceptions-register.md`. Remediation merged since 2026-11-23: #1310, #1311, #1312, #1317, #1325, #1326, #1327, #1350, #1351, #1352, #1359, #1361, #1381, #1387, #1412, #1483, #1484, #1486, #1487 | 2026-12-05 (re-assessment, verdict FAIL) |
| S5 | Dependency and application scans have no unresolved release-blocking findings | yes | Engineering | **PASS** | GitHub API 2026-12-04: 0 open Dependabot alerts, 0 open secret-scanning alerts, 1 open CodeQL alert (medium, in a developer merge script under `scripts/`, not part of the shipped application; open since 2026-11-20; to fix or dismiss with a written reason). The fix, #1499, is MERGED to develop (3e74e2955, 2026-12-05); the alert is tracked on `main` and closes at the next develop→main sync. CI green on the sync #14 commit b7f1ad76b; Project Quality Gates and CodeQL green on develop 31b4ed68e (the iOS app workflow fails on that head) | 2026-12-04 |
| S6 | Sensitive actions produce protected audit events with no secrets; prod admin credentials rotated; test accounts removed | yes | Project owner | **PASS** | r65 platform (2026-11-20): no password, key, webhook secret or MFA secret in the audit trail. Prod super-admin rotated 2026-11-15, unused super-admins deleted 2026-11-18. Since then: audit rows are append-only (#1351, merged 2026-11-26, not tested on dev); r82 security (2026-11-28): sign-in, sign-out and refused sign-in are now audited; one Medium on audit detail is open (D4800, details private; #1412 merged, not re-tested). Lows: D2772, D4283, D4808 | 2026-11-20 |

### Communications

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| K1 | Activation, reset, appointment, result and care notifications reach the right person in the right language **on prod**, by email and SMS | yes | Project owner | PASS | **PASS (2026-12-05, owner present):** prod password reset by SMS delivered via Ikoddi to the owner's Moov number (log 17:11:41 UTC « issued by SMS »); prod reset e-mail delivered (16:25 UTC); dev appointment reminder + lab-result SMS + verification code received on a real phone (r91). Note: a phone number on two accounts gets no reset by design. Prod (owner): reset e-mail and SMS delivered through Orange (2026-11-15/16). 2026-12-04: prod SMS switched to Ikoddi with sender e-keneya at sync #14 (allowlist empty, confirmed in the log); **the owner's real prod SMS test is still pending**. Dev: an activation SMS to a Moov number was accepted by Orange and never arrived (D4711, r82 platform 2026-11-28); after the switch to Ikoddi the owner confirmed delivery on dev to a Moov number (2026-12-04, owner's word, no report). Appointment, result and care notifications were never tested on prod (prod has no hospital and no patient) | 2026-11-16 (prod: reset and recovery only) |
| K2 | Consent, contact preferences, opt-outs and recipient verification enforced per channel | no | Engineering QA + Project owner (real recipient) | FAIL | r79 (2026-11-26): enforcement passes (the desk records channel choices with who and when; 15 switches stored; unverified recipients get nothing; opt-out rows dated with their subject). r73/r74: recorder identity scoped to the viewer's hospital (D3700 FIXED). Missing: one recipient verification completed end to end with a real code, then one message sent to that recipient (needs a reachable phone or mailbox, so the owner present); the pharmacy opt-out row has no subject. Lows D4063, D4064 | 2026-11-26 |
| K3 | Delivery failures, retries and duplicate prevention tested and visible to operators | no | Engineering QA | FAIL | r79 (2026-11-26): the operator view /patient-notifications works (counters, filter, reasons, retry rules, tenancy), but no failed send can be produced on dev. r82 clinical (2026-11-28): a prescription SMS the provider refuses is recorded as failed and the user is told. Delivery outcome of activation SMS is now recorded (#1424, merged 2026-12-01, not re-tested). Missing: one failed row, its retry and the no-duplicate proof; activation messages have no operator view | 2026-11-28 |
| K4 | Messages, attachments and links disclose the minimum; urgent clinical messages need acknowledgment and escalation | no | Engineering QA; clinical lead UNASSIGNED | PASS | **2026-12-05 r92 (dev 02342e19a): K4-M1 re-test complete** — r90 passed the behaviour, r92 passed the wording fix D5700 (#1513): FR/EN/ES alert titles without raw codes, reason and threshold in the body, the alert is withdrawn on restock, one alert per shortage. 0 Medium or higher open; Lows D5900–D5902 and the 6 earlier Lows are standing debt. Earlier: Audited as a whole on 2026-11-26 (kept private; public inventory in `docs/security/message-disclosure-inventory.md` and `urgent-message-escalation.md` on develop). **Re-checked finding by finding on 2026-12-05** (develop 739c6f42b, private paper): all 3 High and all 4 Medium findings are fixed in code (#1309, #1361, #1370, #1385, #1393, #1411, #1414, #1422, #1485, #1488); 0 Medium or higher open; 6 Lows open (standing debt). Dev evidence: r74, r81, r82, r83 (ladder, acknowledgement, recipients, links), r87 (K4-M3 FIXED). Still FAIL only because K4-M1 (#1485, merged 2026-12-05) has no dev re-test yet; one dated dev re-test of it moves the line to PASS | 2026-12-05 (re-check) |

### Operations

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| O1 | Prod monitoring covers availability, errors, latency, queues, integrations and certificate expiry, and reaches a named on-call owner | no | Project owner (on-call) | **PASS** | Prod, 2026-11-26: during the read-only test the rule « e-Keneya prod server errors (5xx) high » went pending at 18:51 and FIRING at 18:55:30 UTC, routed to « e-Keneya on-call (IRM app) »; the owner confirmed the push on his phone. In place since 2026-11-18: health and portal synthetic checks, « prod down » and certificate-expiry rules, slow-response rule, logs, metrics and traces from the prod backend; a « patient SMS/email sends failing » rule covers the queue side | 2026-11-26 (prod) |
| O2 | Load and slow-network tests meet agreed targets | no | UNASSIGNED | FAIL | r79 (2026-11-26): load PASS (10 users, 3 min, read lanes: 1 164 requests, 0 failures, p95 598 ms against a 1 s target). Slow network (400 kbit/s, 400 ms) FAIL: first feedback after 3.7–5.7 s against a 3 s target, login usable after about 25 s. D1636 blank page gone. Open: D4062; write lanes not measured; targets proposed, not agreed | 2026-11-26 |
| O3 | An isolated restore recovers records, documents and images within the agreed RTO/RPO | yes | Project owner (decides RTO/RPO); drill run by Engineering | FAIL | **RTO/RPO agreed 2026-12-05: option B (RPO 1 h / RTO 1 h).** Runbook, uploads copy job and prod drill checklist merged in #1501 (6073c9441); decision recorded in #1506. Remaining: owner enables the hourly uploads copy and the weekly/monthly backup schedules, then one prod drill passes. Dev drill 2026-11-26 (`docs/runbooks/dr-drill-2026-11-26-dev.md`): an on-demand dump of dev restored into isolated containers; 302/302 tables identical by count and hash, 241 encrypted values decrypt, 35/35 files copied, backend healthy; RTO 3 min 29 s against a 30 min target. The same day the owner switched on prod backups (point-in-time recovery and volume schedules on both prod databases; a second uploads bucket with a 90-day lock). Restore tooling merged (#1313). Still FAIL: no drill has restored a real prod backup; RTO/RPO are not agreed by the owner; the daily uploads copy job is not built; the runbook still describes the old state; secret escrow is unverified | 2026-11-26 (dev dump only) |
| O4 | Downtime and read-only behaviour pass a scheduled test approved by the environment owner | no | Project owner (environment owner per register) | **PASS** | Prod, 2026-11-26: the owner switched « Mode lecture seule (maintenance) » on from /super-admin/emergency at about 18:47 UTC. Checked from outside: health 200, public reads 200, writes refused with 503; the owner saw the banner. Lifted by the owner after the alert test. Low D4061 (page layout and wording) | 2026-11-26 (prod) |
| O5 | Named support staff have tested the incident, escalation and recovery runbooks | yes | Project owner (support, owner 2026-11-18) | PASS (avec corrections ; PR #1515 fusionnée le 2026-12-06, 74e96ba4e) | **2026-12-05 tabletop signed by the owner** (scenarios A prod down + rollback, B SMS + Orange fallback, C database restore; record kept privately). Support person and backup named (private contacts file); mail = Brevo, SMS = Ikoddi, Railway: all held by the owner. Several steps were coached; the runbook corrections are in PR #1515 (cheat sheet, Railway click paths, migration line in each sync record, clinic SMS text, restore click path). Follow-ups: Ikoddi balance alert (no API), give the backup person the cheat sheet. Earlier: The owner is the named support person (2026-11-18). No incident, escalation or recovery runbook exists on develop (`docs/runbooks/` read 2026-12-04), so none has been exercised. Related practice only: the prod read-only test, the alert test and the rollback rehearsal of 2026-11-26 (O1, O4, G2) | — |

### Data

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| D1 | Data inventory (purposes, lawful grounds, processors, hosting) exists; Burkina Faso CIL obligations confirmed | yes | Project owner (decisions and filings); data-protection lead UNASSIGNED | FAIL | **Inventory half done (2026-12-05):** `docs/compliance/inventaire-donnees-loi-037-2026.md` lists 17 processings, hosting and transfers, and now gives a provisional general position (« Positions provisoires (sans avocat) », §7) to the 31 lawyer questions, marked « provisoire — à revoir à la mise en service ». **Blocker rewritten:** what is left is not a lawyer question but the owner's own decision and filings: the ARCOD pre-consultation or authorisation route, the hosting derogation (art. 43 al. 5) and the transfer authorisation (art. 37, 46), the DPO and representative designations. **No real patient data goes on prod until the owner has decided that route** (a precondition, not a default). Nothing is filed | 2026-12-05 (inventory and provisional positions); 2026-11-26 (research) |
| D2 | Medicines, lab definitions, reference ranges and clinical config (incl. paediatric dose limits) have traceable per-hospital approval and versions | yes | UNASSIGNED (pharmacist / lab director per hospital) | PASS (provisoire — règles générales, 05/12) | **2026-12-05 r93 (dev, test clinic): loaded through the two-person circuit.** 17/17 lab definitions are v2 ACTIVE with a source on every range, 12 critical limits on the CBC and others, paediatric ranges for glucose and haemoglobin, 13 CBC components; 20/20 active medicines carry an APPROVED dose-limit version with its source; Doctoline 10 deactivated. Read back by GET; no « FICTIF, non validées » left. Provisional: the hospital's pharmacist and lab director re-sign at onboarding (the line goes back to FAIL if they reject a default). Residuals in `dev-qa-run-2026-12-05-r93-d2-load.md`. Earlier: The mechanism is built and tested on dev: formulary and dose limits change only through a version approved by a second person (#1360; r81 pharmacy 2026-11-27; r82 national-list lane 2026-11-28, where approving a national entry still needs the owner present); lab definitions and ranges cannot change without a new approval (r81 lab, workflow 6). No real hospital pharmacist or lab director has approved anything, and prod has no hospital. **2026-12-05 (owner decision, general rules):** dev config audited read-only; 17/17 lab definitions and 20/21 medicines now have a sourced provisional value in `docs/plan/test-hospital/d2-referentiel-clinique.md` and `d2-valeurs-proposees.csv` (62 rows, not loaded). Stays FAIL: Doctoline 10 (fictitious, no INN/ATC) cannot be sourced, and dev still carries « FICTIF, non validées », `source = null` | 2026-12-05 (provisional audit); 2026-11-28 (mechanism) |
| D3 | Retention, deletion, residency, export and patient access or correction requests follow approved, tested procedures; no analytics or session recording captures patient data | no | Project owner (decisions); data-protection lead UNASSIGNED | FAIL | Procedures written 2026-11-26 as a DRAFT (`docs/compliance/data-procedures.md`), not approved: nine owner decisions are open (its §11). Tested: copy and correction requests (r73, 2026-11-24); the patient downloads the approved copy (r82 security 2026-11-28, D4270 FIXED). Not tested: retention, deletion, tenant purge, a capture of the telemetry traffic. An analytics beacon injected at the edge was seen on dev (D3751) and must be switched off and checked on prod | 2026-11-28 (access clause only) |
| D4 | A migration rehearsal reconciles counts, identifiers, relationships and history (**N/A** if hospitals start with no prior records) | no | Project owner | N/A | Owner 2026-11-18: the first hospital starts with no prior electronic records to import (paper files stay on paper, patients registered as they come) | 2026-11-18 |
| D5 | Prod has no unauthorised test accounts, synthetic records or demo config; historical anomalies documented with an approved mitigation | yes | Project owner | **PASS** | Prod read-only checks 2026-11-18 (owner « D5 yes », counts only): duplicate active labours 0; D1941 0; D819 0; D824 0. Prod held 1 organisation, 0 hospitals, 0 patients, 0 staff; the 3 unused super-admins deleted by the owner and verified. No new check since. Handoff 2026-12-04: prod still has no demo clinic (it waits on the owner's decision). Re-run the counts before the first hospital, and after any demo clinic is created on prod | 2026-11-18 |

### Go-live

| ID | Requirement (short) | Day-one | Owner | Status | Evidence | Verified |
|---|---|---|---|---|---|---|
| G1 | The release commit and artefacts are recorded with CI, security and regression gates green; no release-blocking defect; exceptions have an approver, mitigation and expiry | yes | Project owner | FAIL | Release records are now automatic (#1314; evidence for sync #12 and #13 in #1330 and #1337; « Sync evidence record » green on b7f1ad76b, sync #14, 2026-12-04). The exceptions register (`docs/qa/release-exceptions-register.md`) was refreshed on 2026-12-04 after r83 and is still a PROPOSAL: no exception is approved or dated (the approver is the project owner, not a lawyer or a finance lead; two class-A points, #1484 and #1485, are also still open). It lists 34 open Medium-or-higher QA ids: 9 (A) to fix before the first hospital (D5020, D5040, D5041, D4802, D4268 open; D4950, D5002–D5004 of r82 fix merged, re-test pending) and 25 (B) proposed exceptions with mitigation and expiry; 13 private security findings without an up-to-date status; 183 open Lows proposed as one block. **Refreshed 2026-12-08 (after r95, develop `e5f8f5fbe` = main sync #20): the register is rebuilt as an « À approuver » summary with 22 open Medium-or-higher items (0 Critical, 3 High: D6900 awaiting re-test of #1572, S4-H2, S4-H3; 19 Medium), 8 class-A points to fix or witness, 9 fixes awaiting re-test, 5 class-B exceptions and 373 Lows for the owner to approve and date, so G1 stays FAIL until the owner signs.** | 2026-12-04 |
| G2 | Prod config, secrets, certificates and integration endpoints verified; deploy, migration and rollback rehearsed with named owners | yes | Project owner | **PASS** | Prod, 2026-11-26: rollback rehearsed by the owner (sync #13 back to sync #12 and forward again, health 200 each way); the owner is named for every release step; no DHIS2 endpoint is configured on prod (per-hospital setting, validated at save and at push). Prod on Railway config-as-code since 2026-11-27 (plan: 0 add, 6 change, 0 destroy). Sync #14 (2026-12-04): main b7f1ad76b, migrations clean, health 200, rollback point 850d305fd; the prod backend did not build from the sync push and was redeployed from source (now a post-sync check) | 2026-12-04 (prod) |
| G3 | Hospital staff complete acceptance testing, finish training and receive launch communications | yes | Project owner (hospital-side lead until the hospital names one, owner 2026-11-18) | FAIL | No hospital is onboarded. The onboarding flow exists (#1246; r68–r70) and two French presentation decks exist. No training material and no acceptance test by hospital staff | — |
| G4 | Clinical, security/privacy, finance and ops owners give dated go/no-go decisions; post-deploy smoke tests, launch monitoring and rollback triggers assigned | yes | Project owner for every area until hospital owners are named (owner 2026-11-18); clinical go/no-go still needs a clinician | FAIL | No go/no-go owners exist beyond the project owner, and the clinical decision needs a clinician. There has been no QA round on prod | — |

## Arithmetic

As of 2026-12-05 (this block supersedes the 2026-12-04 count of 17, which predates r85, r87 and the general-rules decision).

- **Overall:** PASS = C4, C5, C6, P1, P2, P3, M1 (provisoire), M2, M3, M4, M5, S1, S2, S3, S5, S6, O1, O4, D2 (provisoire), D5, G2, P4, K1, K4 (r92), O5 (tabletop 05/12) C1 (provisoire, PR #1514 merged 2026-12-06) and C2 (provisoire, follows C1) = 27. N/A = C3, D4 and M6 (until a hospital) = 3. 27 / 38 = **71.1 %**.
- **Day-one lines (26 after C3 N/A):**
  - C1, C2, C4, C5, C6;
  - P1, P2, P4;
  - M1, M2, M5;
  - S1, S2, S3, S5, S6;
  - K1;
  - O3, O5;
  - D1, D2, D5;
  - G1–G4.
  - PASS = C4, C5, C6, P1, P2, P4, M1 (provisoire), M2, D2 (provisoire), M5, S1, S2, S3, S5, S6, K1, D5, G2, O5 (tabletop 05/12), C1 (provisoire, PR #1514 merged) and C2 (provisoire, follows C1) = 21, so 21 / 26 = **80.8 %**.
  - FAIL = C2, O3, O5, D1, G1, G3 and G4 = 7.
- **Per area:** Clinical 4/5 (C1 provisoire, C4, C5, C6), Patient-facing 4/5 (P1, P2, P3, P4), Money 5/5 (M1, M2, M3, M4, M5), Security 5/6 (S1, S2, S3, S5, S6), Communications 2/4 (K1, K4), Operations 3/5 (O1, O4, O5), Data 2/4 (D2, D5), Go-live 1/4 (G2). 4 + 4 + 5 + 5 + 2 + 3 + 2 + 1 = 26 (K4 added after r92). (Recomputed 2026-12-05 after the C1/D2 review: the day-one and per-area lines had not been moved for P4 and K1.)
- **History:** 8 / 38 (r65, 2026-11-20) → 14 (r66–r69, 2026-11-21) → 16 then 17 (owner prod tests O4, O1, G2, 2026-11-26) → 18 (P1, r79, 2026-11-26) → 17 (C4 reopened by r82, recorded 2026-12-04) → 17 (r83: C4, C5 PASS; M4, S1 reopened by new Mediums). Day-one: 7 → 11 → 12 → 13 → 12 → 13. Then 18 / 14 after r85 and r87 (M4, S1), then **20 / 15 on 2026-12-05 (M1, provisoire)**, 22 / 17 (P4, K1, r91), 23 / 18 (D2, provisoire, r93), 24 / 19 (C1, provisoire, sous réserve de la PR #1514), **27 / 21 on 2026-12-06 (O5 firm after #1515, C1 firm after #1514, C2 follows C1)**.

## Changes since r65 (2026-11-21)

Sources: `dev-qa-run-2026-11-20-r66-highs.md` (r66 highs), `dev-qa-run-2026-11-20-r66-policy.md`, `dev-qa-run-2026-11-21-r67-retest.md`, `dev-qa-run-2026-11-21-r68-platform-design.md`, `dev-qa-run-2026-11-21-r69-recheck.md`. All on dev. Prod is on sync #9 (main d75d03af4), which contains the fixes tested there. Totals went from 8/38 (21 %) to 14/38 (37 %) overall, and from 7/26 (27 %) to 11/26 (42 %) day-one.

**Lines moved FAIL to PASS (6):**

| Line | Why |
|---|---|
| C4 | The r65 failures D2580, D2581, D2582, D2594 and D2583 are all FIXED in r66 highs (steps in the line). Alert consistency already held in r65. D2584 and D2585 (Medium) not re-tested |
| P2 | The two r65 failures D2730 and D2550 are FIXED in r66 highs; r66 policy (#1242) re-tested proxy, minor-release and revocation denials; D2901 FIXED in r67 |
| M2 | The one r65 failure, D2704, is FIXED in r66 highs |
| M3 | The one r65 failure, D2702, is FIXED in r66 highs |
| M4 | D2670–D2676 FIXED in r66 highs; the sibling D2950 (refund not on the till) FIXED in r67. Controlled-drug movements not tested on their own |
| M5 | D2325, D2326, D2714 FIXED in r66 highs; r67 smoke closed the tills with difference 0 |

**Lines with new evidence, verdict unchanged (FAIL):**

| Line | Why it stays FAIL |
|---|---|
| C5 | D2623, D2183, D2614, D2610, D2951, D2952 FIXED, but absence cover is still an open clinical decision. D2613 not re-tested |
| M1 | D2700 FIXED, but D2701 not re-tested and hospital-approved worked examples are still missing |

**Not re-tested since r65, verdict kept:** C1, C2 (D2552), C6, P1 (D2520, D2521), P3, P4, P5, S1, S2, S3, S4, S5, S6, K1–K4, O1–O5, D1–D3, D5, G1–G4. C3 and D4 stay N/A. C1 and the other clinician sign-offs stay as they are: sign-off happens at each hospital's onboarding.

**Other r66–r69 findings, no line moved:** r68 and r69 (platform, onboarding, design system) found and fixed 12 defects (D3050–D3060, D3062), all re-checked FIXED in r69; they do not touch a scorecard line. Open Lows: D3100 (invoice prints 3 times), D3000, D3001, D2903 (partly fixed), D2931 (not re-tested).

## Changes since r70 (2026-11-23)

Sources: `dev-qa-run-2026-11-23-r71-clinical-lab-pharmacy.md`, `dev-qa-run-2026-11-23-r71-front-billing-platform.md`, `dev-qa-run-2026-11-23-r72-retest.md` (develop ac615524f, dev deployment 8005876284).

- **No line changes status.** Score stays 14 / 38 (37 %), day-one 11 / 26 (42 %).
- **M1 (still FAIL, owner/finance):** r72 shows the engineering side holds. Hospital B's own insurer agreement is found (D3600). A hand-priced imaging line gets the imaging rate (50 %) and a lab line the lab rate (60 %) (D3603). The insurer claim after issue is 7 750 F, which is right. M1 still needs worked examples approved by the hospital.
- **C2 (still FAIL):** the eMAR accepts French, English and Spanish dosage-form words and still refuses a wrong strength, form, drug or prefix (D3552, r72). The doctor-side dose rule and rule approval (C1) remain open.
- **M4 (PASS, unchanged):** the counter sale works at 768 px (D3550). D3650 (Low) is the goods-receipt lot table not using plurals.
- **D3602 (O2 slow network):** a stalled API now shows a message by about 24 s on login, billing and patients. Uploads get 120 s and exports 180 s. O2 stays FAIL until the k6/throttle targets are measured.
- **Open Lows (debt):** D3601 partial (« à vérifier » card has no formule), D3650, D3651, D3553–D3555.

## UNASSIGNED owners (a finding in itself)

*(Table of 2026-11-15. Since then the project owner holds O1, O4, O5, G2 and, until a hospital names its own people, G3 and G4; the other rows still stand.)*

There are **21 lines** with no person responsible:

| Lines | Missing owner |
|---|---|
| C1, C3 | Clinical approvers: the register names roles only, no people |
| C2 | Rule approval, for the testing part (Engineering QA owns the tests) |
| P5 | Accessibility scope |
| M1, M5 | Finance |
| M4 | Pharmacy lead |
| S4 | Security assessor |
| K2, K3 | Messaging operations |
| K4 | Clinical lead |
| O1 | On-call |
| O2 | Performance owner |
| O3 | Backup and restore owner |
| O5 | Support staff |
| D1 | Data-protection lead / CIL |
| D2 | Per-hospital pharmacist and lab director |
| D3 | Data-rights procedures |
| G3 | Hospital-side lead |
| G4 | Go/no-go owners for clinical, security/privacy, finance and operations |

## Next action per day-one FAIL line (2026-12-04)

Who: **(a)** Claude alone on dev or in code; **(b)** needs the owner present (a real mailbox, a real phone, prod, a decision or a filing); **(c)** needs a hospital or a clinician. This replaces the « cheapest conversions » and « lines the owner must confirm » tables of 2026-11-15, whose questions are answered (D4 N/A, S6 and D5 done, O1 done, C3 N/A).

| Line | Smallest next action | Who |
|---|---|---|
| S1 | DONE 2026-12-05 (r87): D5020 and D5204 FIXED on dev | — |
| P4 | The owner opens one invoice e-mail sent from dev to his own mailbox and confirms the subject, dates and F CFA amounts are French | (b) |
| K1 | The owner receives, from prod, on a real phone and mailbox: activation by SMS, then one appointment, one result and one care notice. This needs a demo clinic and a consented test patient on prod (his decision) | (b) |
| O3 | The owner agrees RTO/RPO and allows a restore of one real prod backup into a new, isolated service; Claude runs the drill with the #1313 tooling and corrects the runbook | (b) |
| O5 | The owner, as the named support person, walks through an incident, an escalation and a recovery once (tabletop). The runbook must be written first, which Claude can do alone | (b) |
| D1 | The inventory is re-based and has provisional positions (2026-12-05). The owner decides and files the ARCOD pre-consultation or authorisation route, the hosting derogation and the transfer authorisation; no real patient data on prod before that | (b) |
| G1 | The owner approves and dates the exceptions register once the two class-A points (#1484, #1485) are merged or accepted in writing (D3220 closed: #1500, r89 PASS 2026-12-05) | (b) |
| C1 | A hospital's médecin-chef (and lead midwife, pharmacist) signs the rule packs at onboarding | (c) |
| C2 | Moves with C1: the same signature approves the prescribing rules | (c) |
| M1 | DONE provisionally 2026-12-05 (general defaults). At onboarding the hospital's finance lead re-signs the pack; Claude can implement the « À implémenter » list in `m1-exemples-chiffres.md` | (c) |
| D2 | The hospital's pharmacist and lab director approve the formulary, dose limits and lab definitions through the approval screens | (c) |
| G3 | A hospital's staff run acceptance tests and training | (c) |
| G4 | A clinician gives the clinical go/no-go; the owner gives the others; one smoke round on prod | (c) |

**(a) actions ranked by day-one lines moved to PASS:**

1. **Fix D5020 and re-test** (r83 done 2026-12-04: C4, C5 PASS): **1 line** (S1). Alongside, fix D5041 and D5040 (M4, not day-one) and refresh the exceptions register for G1 (no Critical or High open after r83).
2. Everything else Claude can do alone moves **0 day-one lines by itself**; it only shortens an owner or hospital step: the incident runbook (O5), the worked-examples pack (M1), the refreshed exceptions register (G1), the data inventory re-based on Loi 037-2026 (D1), the corrected DR runbook and the daily uploads copy job (O3), fixing or dismissing the one open code-scanning alert (keeps S5).

**Not day-one, Claude alone:** K3 (a failing-gateway stub on dev to prove failed row, retry, no duplicate), K4 (re-check the audit findings one by one after the r83 re-test), S4 (re-assess against develop), O2 (slow-network target), D3 (run its §12 checklist). **Not day-one, owner present:** K2 (one verification with a real code), P5 (the apps on a real phone).

## Changes from r83 (2026-12-04, dev, report dev-qa-run-2026-12-04-r83-retest.md)

- **C4 → PASS:** D4900, D4902, D4910 FIXED. Open Lows D5000, D5001, D5002.
- **C5 → PASS:** D4951, D4145 FIXED; D4152 FIXED on the critical lists. Its sibling D5020 is an access defect and is counted on S1.
- **S1 → FAIL:** D5020 (Medium), a hospital admin still reads lab result values on another admin screen.
- **M4 → FAIL (not day-one):** D5041 (Medium), an insured return refunds the patient but leaves the insurer claim whole. D5040 (Medium), the top-up receipt mislabels an earlier patient payment as the insurer share. D4753 FIXED.
- **S3 unchanged (PASS):** D4805 FIXED; D4802 stays open on dev because the per-client limit settings are not set there (owner step).
- **G1:** no Critical or High open after r83.
- **Score:** 17 of 38 (45 %), unchanged; day-one 13 of 26 (50 %), up from 12.

## Changes 2026-11-26 (owner prod tests, maintenance window)

- **O4 → PASS (2026-11-26, prod).** Owner switched « Mode lecture seule (maintenance) » on from /super-admin/emergency at ~18:47 UTC. Verified from outside: health 200, public reads 200, writes refused with 503; owner saw the banner « LE MODE LECTURE SEULE EST ACTIF. Test de maintenance planifié… ». Lifted by the owner after the alert test. Follow-up D4061 (Low): the emergency-controls page layout and technical English wording.
- **O1 → PASS (2026-11-26, prod).** The refused writes during read-only mode made the rule « e-Keneya prod server errors (5xx) high » go pending at 18:51 and FIRING at 18:55:30 UTC, routed to « e-Keneya on-call (IRM app) »; the owner confirmed the push on the phone. Remaining O1 gaps (queue/integration alerts) are tracked by the existing « patient SMS/email sends failing » rule.
- Prod session store: Redis added on prod (2026-11-26 16:20 UTC) — token revocation, lockout and idle tracking survive restarts (S4 M7, #1352 pending merge).
- **Score:** PASS goes from 14 to 16 of 38 (42 %); day-one is unchanged at 11 of 26 (O1 and O4 are not day-one lines).
- **G2 rollback rehearsal (2026-11-26, prod):** owner rolled hms-backend-core back from sync #13 (be7df38c8) to sync #12 (f78475d5b, deployment f22bc7c6) at 19:01 UTC: the old code started on the newer schema (only V368, an index, differs), health 200 at 19:02:38, auth endpoint 200. Rolled forward to sync #13 (deployment 0884a583) at ~19:04: health 200, portal 200. Code rollback rehearsed and works; no migration rollback was needed. G2 stays FAIL only on « DHIS2 base URLs on prod never checked » and named owners per step.
- **G2 → PASS (2026-11-26, prod).** Owner named as owner of every release step (deploy, migration, rollback, post-deploy checks). DHIS2: the base URL is per-hospital configuration (`Dhis2FacilityConfig`), not an environment variable; prod has no DHIS2 variable and no hospital, so no DHIS2 endpoint is configured on prod. Any URL saved later is validated at save and again at push time (D898). Other integrations: Orange SMS verified by delivered SMS (2026-11-15/16), Redis session store verified 2026-11-26, certificate expiry monitored (O1). Rollback rehearsed today (above).
- **Score now:** PASS = 17 of 38 (45 %). Day-one: G2 is a day-one line, so 12 of 26 (46 %).

## Changes from r79 (2026-11-26, dev, report dev-qa-run-2026-11-26-r79-scorecard.md)

- **P1 → PASS (2026-11-26, dev).** Near-miss spellings (one space, one letter, swapped names, case/accent) with the same birth date all raise the duplicate review; saving needs a reason; national-ID search works with or without spaces; hospital B gets 404 / 0 results / 0 candidates. D2520, D2521 fixed.
- **C2 (still FAIL, approval only):** the testing part passes — D2552's adult dose for a 12 kg child is blocked at creation, needs a reasoned override plus a second-person dose review; the dispense check refuses a wrong-strength lot. Stays FAIL until rules are approved (C1, onboarding).
- **K2 (still FAIL):** enforcement passes (desk records channel choices with who/when; 15 switches stored; unverified recipients get nothing; opt-out rows dated with subject for appointments). Missing: an end-to-end recipient verification (no reachable test recipient on dev), and the pharmacy opt-out row has no subject.
- **K3 (still FAIL):** the operator view /patient-notifications works (counters, filter, reasons, retry rules, tenancy), but no failed send can be produced on dev to prove the failed row, the retry and no duplicate. Needs a failing-gateway test recipient on dev. Activation messages have no operator view.
- **O2 (still FAIL):** load PASS (10 users, 3 min, read lanes: 1 164 requests, 0 failures, p95 598 ms vs 1 s target). Slow network (400 kbit/s, 400 ms) FAIL: first feedback 3.7–5.7 s vs 3 s target, login usable after ~25 s (885 kB first load). D1636 blank page gone. New Low D4062.
- **Score:** PASS = 18 of 38 (47 %); day-one 13 of 26 (50 %) — P1 is a day-one line.
- **Prod backups enabled (2026-11-26, owner, prod):** hms-Postgres-prod and hms-keycloak-prod-db — PITR enabled (continuous WAL archive; restore to any moment into a NEW Postgres service, the running one stays up), volume backup schedule active (next backup shown), first backups taken (Postgres 15:59 local, 1.18 GB; Keycloak 16:01 local, 1.1 GB, locked). Uploads: second bucket ekeneya-uploads-prod-backup created, current prod object copied (1/1, 0 errors), 90-day bucket lock « protect-backups ». Daily automatic copy job still to build. **O3 stays FAIL** until a drill restores one of these real backups (planned on dev first) and the runbook is corrected.

## Changes 2026-12-04 (evidence refresh, no new test)

Sources: `dev-qa-run-2026-11-27-r81-*.md` (6 lanes), `dev-qa-run-2026-11-28-r82-*.md` (8 lanes), `dev-qa-run-2026-11-26-r79-scorecard.md`, r73–r78, `docs/runbooks/dr-drill-2026-11-26-dev.md`, `docs/compliance/data-procedures.md`, `release-exceptions-register.md`, `reports/Burkina personal data obligations.md`, the merged PRs since 2026-11-20, the handoff entries of 2026-11-21 to 2026-12-04, and the GitHub alerts read on 2026-12-04.

- **Score:** 17 / 38 (45 %) overall, 12 / 26 (46 %) day-one. Before this refresh the file said 18 / 38 and 13 / 26 in its change notes (its headline table still showed the 2026-11-21 figures, 14 and 11).
- **C4 PASS → FAIL.** r82 clinical found two Mediums on the line's own clause (D4900, D4902). The fixes are merged and on prod, but not re-tested on dev.
- **No line moved to PASS.** C5 came closest: absence cover, release, correction and the ladder all have PASS evidence in r81/r82; one Medium on acknowledgement (D4951) was open at r82 and its fix is not re-tested.
- **PASS lines confirmed by newer evidence:** C6, P2, M4, M5, S2, S3 (r81/r82), S5 (2026-12-04), G2 (sync #14). **PASS lines resting on older evidence:** P3, M2, M3, S1, S6 (r65/r66 for the core checks; r81/r82 found no regression), D5 (2026-11-18).
- **PASS lines to watch (judgement calls, said openly):** S3 keeps PASS with two open Mediums (D4802, D4805) because every control the line names passed in r81/r82; S5 keeps PASS with one open medium code-scanning alert in a developer script that is not shipped; M4 keeps PASS although the r82 pharmacy lane was « not ready », because its High (D4753) is a coverage fault counted under M1.
- **FAIL lines with new evidence, verdict unchanged:** C1 (sign-off screen built), C2 (testing part passes), M1, K1 (prod SMS on Ikoddi, owner test pending), K2, K3, K4 (audited as a whole), S4 (assessment exists, verdict FAIL), O3 (dev drill passes, prod backups on), D1 (research done), D2 (approval mechanism tested), D3 (draft procedures), P5 (WCAG scope agreed), G1 (release records automatic, register unapproved).
- **Risk to record:** sync #14 put the r82 fixes on prod before any dev re-test. Prod has no hospital, so no patient is exposed, but G1 cannot pass on that basis.

## Changes from r85 (2026-12-05, dev, #1482 merged a1f032ebd)

- **M4 → PASS (not day-one):** D5041 and D5040 FIXED on dev (docs/qa/dev-qa-run-2026-12-05-r85-d5041.md). New Lows D5300–D5304 go to standing debt.
- **Score:** 18 of 38 (47 %); day-one unchanged at 13 of 26 (50 %). Money 4/5 (M2, M3, M4, M5).
- **Day-one still open for engineering:** S1 waits on #1487 (D5204) + re-test.

## Changes from r87 (2026-12-05, dev, develop 7f805933d)

- **S1 → PASS (day-one):** D5204 FIXED (#1487) on top of D5020 (#1481). Report: docs/qa/dev-qa-run-2026-12-05-r87-d5204-k4m3.md. K4-M3 (#1488) also FIXED on dev; the real SMS body needs the owner with an allowlisted partner phone.
- **Score:** 19 of 38 (50 %); day-one 14 of 26 (54 %), the most engineering can reach alone. Security 5/6 (S1, S2, S3, S5, S6).
- **Remaining day-one FAIL lines** all need the owner (P4, K1, O3, O5, D1, G1) or a hospital/clinician (C1, C2, M1, D2, G3, G4).

## Changements du 05/12 (règles générales)

Décision du propriétaire, 2026-12-05 : e-Keneya n'a ni avocat ni responsable financier pour l'instant. Chaque ligne qui n'attendait que leur signature est fermée avec des règles générales de pratique courante, marquées « provisoire — à revoir à la mise en service avec l'établissement ». Aucune ligne n'a été montée si un vrai travail ou un dépôt du propriétaire restait nécessaire.

**Ligne montée (1) :**

| Ligne | Avant | Après | Pourquoi |
|---|---|---|---|
| M1 | FAIL | **PASS (provisoire — règles générales, 05/12)** | Le seul blocage restant était l'absence d'exemples chiffrés approuvés par un responsable financier. Les 14 exemples et les choix de l'établissement (tolérance de caisse 500 F, seuils, paliers de passage en perte appuyés sur le CGI et le SYSCOHADA) sont validés provisoirement dans `docs/plan/test-hospital/m1-exemples-chiffres.md`. À re-signer par le responsable financier à l'intégration. Les seuils et la tolérance ne sont pas encore codés (liste « À implémenter » du dossier) |

**Lignes examinées et laissées inchangées (jugement) :**

| Ligne | Statut | Blocage réécrit |
|---|---|---|
| D1 | FAIL | Plus de question juridique en attente : l'inventaire a des positions provisoires. Reste la décision et le dépôt du propriétaire (voie ARCOD, dérogation d'hébergement, autorisation de transfert) ; aucune donnée de patient réel en production avant |
| K4 (dont K4-M3) | FAIL | Les points du juriste de K4-M3 sont réglés par la politique de #1488 (positions provisoires). K4 reste FAIL : K4-M1 (#1485) est ouvert et les constats de l'audit n'ont pas été re-vérifiés un par un |
| G1 | FAIL | La signature du registre est celle du propriétaire (ni juriste ni responsable financier) ; deux points de classe (A), #1484 et #1485, restent ouverts |
| D3 | FAIL | Les durées de conservation ont des valeurs par défaut (inventaire, Q18 à Q20), mais conservation, effacement et télémétrie n'ont pas été testés et la balise d'analytique reste à vérifier sur prod |
| C1, C2, D2, G3, G4 | FAIL | Il faut un clinicien ou un hôpital réel, pas un juriste ni un responsable financier |
| S5 | PASS (inchangé) | #1499 fusionnée sur develop (3e74e2955) ; l'alerte CodeQL (suivie sur main) se ferme à la prochaine synchronisation |

**Fusionné aujourd'hui :**
- **#1500 (D3220)** : le bandeau groupe sanguin et allergies sur la carte d'accouchement une fois l'accouchement enregistré. **r89 PASS (2026-12-05, dev 751e47955)** : D3220 fermé. #1502 (rôles de paiement pharmacie) également r89 PASS ; Lows D5600–D5602 en dette.
- **#1502** : rôles de paiement des demandes pharmacie alignés sur la décision de facturation (comptable ou administrateur). À re-tester sur dev.
- **#1499 (S5)** : **toujours ouverte**, en attente d'une approbation de revue obligatoire (`REVIEW_REQUIRED`) ; non fusionnée.

**Totaux recalculés :** 20 / 38 (**53 %**) au total, 15 / 26 (**58 %**) pour le jour un. Argent 5 / 5. Les tableaux d'en-tête de ce fichier retardaient sur r85 et r87 (17 et 13 affichés) : ils sont recalés sur le décompte de la section « Arithmetic ». **Mise en garde :** M1 est un PASS provisoire ; si l'établissement réel refuse une valeur par défaut, la ligne retourne à FAIL et les totaux à 19 / 38 et 14 / 26.

## Changements du 05/12 (réévaluation S4 et re-vérification K4)

Sources : réévaluation ASVS et re-vérification K4 du 2026-12-05 sur develop `739c6f42b`, gardées dans le dépôt privé (ce dépôt est public). Contrôles en direct sur dev seulement, en lecture, sans compte ; prod non testée.

| Ligne | Avant | Après | Pourquoi |
|---|---|---|---|
| S4 | FAIL (évaluation du 23/11) | **FAIL (réévaluée le 05/12)** | Exigences L2 en échec : 42 → 26 ; partielles : 78 → 58 ; conformes : 117 → 153. Constats ouverts : 2 High et 5 Medium (registre des exceptions) |
| K4 | FAIL | **FAIL (re-vérifiée le 05/12)** | Tous les constats High et Medium sont corrigés dans le code ; 0 Medium ou plus ouvert ; 6 Lows en dette. Reste un re-test sur dev de #1485 (K4-M1) |

**Totaux recalculés :** aucune ligne ne change de statut. 20 / 38 (**53 %**) au total, 15 / 26 (**58 %**) pour le jour un (S4 et K4 ne sont pas des lignes du jour un). Sécurité 5 / 6, Communications 0 / 4.

## Changements du 05/12 (C1 et D2, règles générales)

Décision du propriétaire, 2026-12-05 : e-Keneya n'a pas encore de clinicien pour signer. C1 et D2 sont examinées avec des valeurs par défaut générales et sourcées, marquées « provisoire — à re-signer par le médecin-chef (et la sage-femme principale) à l'intégration ». C'est la démarche de M1 et de D1. Règle appliquée : la ligne ne passe que si **chaque** règle active et **chaque** élément configuré a une valeur provisoire sourcée.

| Ligne | Avant | Après | Pourquoi |
|---|---|---|---|
| C1 | FAIL | **FAIL (revue provisoire du 05/12)** | Détail dans `docs/qa/regles-cliniques-provisoires.md`, section « Validation provisoire (règles générales) 05/12/2026 ». **68 règles cliniques** relevées sur `origin/develop` `02342e19a` : les 53 jeux cliniques du registre (les 5 jeux de facturation relèvent de M1) et 15 règles qui alertent hors registre (BPA, CDS, poste infirmier). **54 sont sourcées**, dont 5 où le code s'écarte de sa source : nouveau-né (CR-04 à CR-06), paracétamol (CR-01 à CR-03), classification périnatale (CR-07, CR-08), fièvre du paludisme à 38,5 °C au lieu de 37,5 °C (OMS), qSOFA seul (SSC 2021). **14 restent « à valider »**, faute de référence publique : contestation d'un décès (n° 10), motif d'allergie (n° 13), motif de 10 caractères (n° 14), seuil de 13 ans en travail (n° 20), fenêtre de doublon d'imagerie de 30 jours (n° 22), âge de confidentialité de 12 ans (n° 25), délai de 30 min entre deux appels MEWS (n° 35), fenêtre de 24 h de l'ordonnance de sortie (n° 36), âge obstétrical minimal de 8 ans (n° 39), heures fixes (n° 40), anciens comptes rendus d'échographie (n° 41), âges de 13 et 15 ans du portail des mineurs (n° 51), fenêtre de doublon de prescription de 7 jours (n° 60), limites par constante du poste infirmier, sans limite pédiatrique (n° 62). Les 15 règles hors registre n'apparaissent pas à l'écran de signature |
| D2 | FAIL | **PASS (provisoire — règles générales, 05/12)** | r93, dev, établissement de test : valeurs chargées par le circuit à deux personnes (nouvelle version, revue qualité, approbation et activation du directeur du laboratoire ; proposition d'un pharmacien et approbation d'un second). **17 analyses sur 17** actives en v2 avec une source sur chaque plage, **20 médicaments sur 20** actifs avec une limite de dose APPROVED et sa source, **Doctoline 10 désactivé**. Relu par GET : plus de « FICTIF, non validées », plus de `source = null`. Reste (voir le rapport r93) : plage de grossesse, titres Widal/TPHA/ECBU, créatinine et transaminases de l'enfant, 4 indicateurs LNME ; re-signature par le pharmacien et le directeur du laboratoire à l'intégration |

**Totaux recalculés :** aucune ligne ne change de statut. **22 / 38 (57,9 %)** au total, **17 / 26 (65,4 %)** pour le jour un. Clinique 3 / 5, Données 1 / 4. Le bloc « Arithmetic » est recalé : il comptait encore 15 / 26 pour le jour un, sans P4 ni K1.

**r93 (05/12, nuit) :** D2 passe à « PASS (provisoire — règles générales, 05/12) ». **Totaux recalculés : 23 / 38 (60,5 %)** au total, **18 / 26 (69,2 %)** pour le jour un. Données 2 / 4. Le détail de la preuve est dans `dev-qa-run-2026-12-05-r93-d2-load.md`.

**Ce qui ferait passer les lignes :**

- **D2 :** désactiver ou remplacer Doctoline, puis charger le CSV par le circuit d'approbation à deux personnes, avec le champ `source` renseigné. Ce travail est faisable sans clinicien.
- **C1 (fait le 05/12, nuit ; voir « Changements du 05/12 (C1, résolution) ») :** donner une référence aux 14 règles « à valider », ou faire trancher ces choix de plateforme par un clinicien. Corriger les 5 écarts reste conseillé, mais ne conditionne pas la ligne si la valeur provisoire retenue est celle de la source.
- **C2** suit C1.

## Changements du 05/12 (C1, résolution)

Suite de la revue du matin : les 14 règles « à valider » ont été recherchées une à une, les écarts code / source traités et les 15 règles hors registre inscrites. Règle appliquée, inchangée : la ligne ne passe que si chaque règle active est sourcée ou décidée explicitement, et si les corrections du code sont au moins dans une PR ouverte.

| Ligne | Avant | Après | Pourquoi |
|---|---|---|---|
| C1 | FAIL (revue provisoire du 05/12) | **PASS (provisoire — règles générales, 05/12)**, sous réserve de la fusion de la PR #1514 | 68 règles : 59 sourcées, 9 conventions e-Keneya (provisoires) avec motif, 0 « à valider ». 5 écarts : 3 déjà corrigés (valeurs du propriétaire conservées), 2 corrigés par la PR #1514 (`2e2197393`, brouillon). Les 15 règles hors registre y sont inscrites, avec un test de garde. Détail dans `regles-cliniques-provisoires.md`, « Résolution du 05/12 (soir) » |
| C2 | FAIL | **FAIL (inchangée)** | La ligne dit « suit C1 », mais elle n'a pas été déplacée ici : le PASS de C1 est encore conditionnel (PR non fusionnée) et la décision de faire suivre C2 revient au coordinateur. Une fois la PR #1514 fusionnée, C2 peut recevoir le même PASS provisoire (+1 au total, +1 au jour un) |

**Totaux recalculés : 24 / 38 (63,2 %)** au total, **19 / 26 (73,1 %)** pour le jour un. Clinique 4 / 5. Base avant ce changement : 23 / 38 et 18 / 26 (D2, r93). Si la PR #1514 n'est pas fusionnée, C1 retombe à FAIL et les totaux à 23 / 38 et 18 / 26. Si le médecin-chef refuse une valeur à l'intégration, C1 retombe à FAIL.
