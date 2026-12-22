# Web Portal Achievement Assessment & Gap Tasklist â€” 2026-08-18

> Full cross-reference of the Angular portal (`hospital-portal`) against the backend API surface
> (`hospital-core`: 97 controllers, ~730 endpoints). Assessment: the portal is mature for core
> operations (auth/RBAC shell, dashboards, patients, appointments, encounters, admissions, lab
> suite, reception, nurse station, chat/notifications via STOMP, patient portal, i18n EN/FR/ES,
> Playwright e2e) â€” but roughly a third of the backend's user-facing domains have **no web UI at
> all**, several shipped workflows are missing their closing half, and test/i18n/a11y quality
> lags behind the feature surface.

## Scorecard

| Area | Status |
| --- | --- |
| Core ops (patients, appointments, encounters, admissions, reception, nurse station) | âœ… Built |
| Lab suite (orders, results, approval queue, QC, ops, config, instruments, inventory) | âœ… Built (depth gaps: specimens, sign/ack, critical results, reflex rules) |
| Patient portal (14 `my-*` pages) | âœ… Built |
| Admin (users, roles, orgs, hospitals, platform, audit, feature flags) | ðŸŸ¡ Partial (governance suite missing) |
| Discharge approvals + summaries | âŒ No UI |
| Imaging **results** (orders only) | âŒ No UI |
| Maternity suite (~70 endpoints: maternal history, ultrasound, birth plans, prenatal, postpartum, newborn, OB/GYN referrals, high-risk plans) | âŒ No UI |
| Medical history (social/family/immunizations, 24 EP) | âŒ No UI |
| Patient education (32 EP), procedure orders, medication history/pharmacy fills, insurance mgmt, registrations | âŒ No UI |
| Unit tests | ðŸŸ¡ 48 specs / 131 files (~37%); billing, imaging, encounters, admissions, consultations, scheduling, auth all untested |
| i18n | ðŸŸ¡ ES missing 342 keys, FR missing 13; hardcoded EN strings in login/billing/forms |
| Accessibility | ðŸŸ¡ aria-labels present; no skip-link, only 2 `aria-live`, no reduced-motion |

---

## Gaps in Priority Order

### P0 â€” Integrity risks in what's already shipped

1. **Hardcoded client-side permission map** â€” `hospital-portal/src/app/core/permission.service.ts` duplicates roleâ†’permission mapping in TS; drift already gutted LAB_MANAGER's sidebar once (see lab-role section below). Backend exposes `/roles/{id}/permissions`.
2. **Unreachable pages** â€” routes with no sidebar/nav entry: `analytics`, `feature-flags`, `digital-signatures`, `lab-staff`, `lab-instruments`, `lab-inventory`, `my-care-team`, `my-documents`, `my-family-access`, `my-notifications`, `notification-settings`; `force-change-password` component has no route at all.
3. **Mixed API prefixing** â€” 6 newer services hardcode `/api/...` while the rest rely on `apiPrefixInterceptor` (`auth.interceptor.ts:48`); double-prefix fragility.
4. **Silent 403 swallowing** â€” `error.interceptor.ts` suppresses 403s on 11 URL patterns, masking real authorization failures as "working" UI.
5. **Placeholder GA id `G-XXXXXXXXXX`** shipped in `index.html` + `environment.prod.ts`.

### P1 â€” Shipped workflows missing their closing half

6. **Discharge approvals + summaries** â€” `/discharge-approvals` (8 EP) and `/discharge-summaries` (11 EP incl. finalize, pending-results) have zero UI; admission/discharge exists but the approval + summary loop is broken.
7. **Imaging results** â€” portal only places orders; `/imaging/results` (view, status, critical-acknowledge) unconsumed. Ordering without resulting is half a workflow.
8. **Lab depth** â€” specimens (collect/receive), result **sign/acknowledge**, critical results (`hospital/{id}/critical[/unacknowledged]`), sequential result comparison, reflex rules: all backend-ready, no UI.
9. **Patient chart depth** â€” structured allergies/diagnoses CRUD, chart-updates, doctor-record/timeline, `/patients/search` unconsumed; portal treats allergies as a free-text field.
10. **Encounter transitions** â€” `complete-examination`, `ready-for-discharge`, AVS retrieval, note addendums not wired.

### P2 â€” Whole backend domains with no web UI

11. **Maternity suite** (~70 EP) â€” biggest single gap; MIDWIFE role exists in the portal but has no maternity pages.
12. **Medical history** â€” social/family history + immunizations (24 EP, incl. overdue/reminders).
13. **Patient education** (32 EP) + **procedure orders** (9 EP).
14. **Medication history / pharmacy fills** (6 EP) + pharmacy directory â€” PHARMACIST role only gets the prescriptions page.
15. **Insurance management** (6 EP) + multi-hospital **registrations** (6 EP) â€” reception only has issues/attest.
16. **Admin governance** â€” permission-matrix snapshots/audit, org security policies/rules (16 EP), super-admin user governance/credentials/security (15 EP), assignment admin CRUD + bulk-import, reference catalogs, service translations.
17. **Digital signatures actions** â€” UI lists + audit-trail only; sign/verify/revoke flows missing. **Billing depth** â€” invoice email, search, standalone payment recording.

### P3 â€” Quality & maturity

18. **Unit tests** â€” ~37% file coverage; entire domains untested (billing, imaging, consultations, treatment-plans, encounters, admissions, prescriptions, scheduling, auth, admin CRUD pages).
19. **i18n** â€” ES: 342 missing keys (PORTAL.*, RECEPTION.*); FR: 13 (PORTAL.SUMMARIES.*); hardcoded EN in `login.html`, `billing.html:294-361`, form placeholders, checkout dialog.
20. **Accessibility** â€” add skip-link, `aria-live` on toasts/async regions, shared `sr-only` utility, `prefers-reduced-motion`, focus-visible styles.
21. **Realtime consistency** â€” dashboard, nurse-station, patient-tracker poll via `setInterval` while STOMP infra already exists.

---

## Task List

### Phase 1 â€” P0 hardening (small, do first) â€” âœ… DONE 2026-08-18 (`feature/web-p0-hardening`)

- [x] 1. Drive UI permissions from backend: `PermissionService.loadFromBackend()` now fetches `GET /me/dashboard-config` `mergedPermissions` (union with static map as fallback; alias table bridges backendâ†”frontend permission names; nav rebuilds reactively via `effect()`)
- [x] 2. Nav entries added for orphaned routes (analytics, feature-flags, digital-signatures, lab-staff, lab-instruments, lab-inventory, my-care-team, my-documents, my-family-access; patient nav now uses `/my-notifications`). Note: `notification-settings` and `profile` were already reachable in-page â€” not gaps. `force-change-password` was dead code superseded by `account-setup` â†’ deleted
- [x] 3. Stripped hardcoded `/api/` from dashboard, patient-portal, patient-tracker, in-basket, digital-signatures, assignment-public services (+ affected specs). Kept: auth refresh (intentional absolute URL) and SockJS `/api/ws-chat` (not HTTP-intercepted)
- [x] 4. Silenced 403s now reported once-per-URL to `POST /frontend-audit` (`type: SILENT_403`); errors still propagate to callers; `/frontend-audit` itself excluded from the 403 redirect
- [x] 5. GA: static gtag snippet removed from `index.html`; `AnalyticsService` bootstraps gtag at runtime only for a real `G-â€¦` id; prod placeholder replaced with empty (disabled) + key added to dev/uat envs

### Phase 2 â€” Close broken workflows (P1) â€” âœ… DONE 2026-08-18 (`feature/web-p0-hardening`)

- [x] 6. `/discharge` page: approval queue (nurse request w/ auto-resolved registration, doctor approve/reject, cancel) + summary editor (unfinalized & pending-results worklists, med reconciliation / pending tests / follow-ups, finalize w/ signature, delete)
- [x] 7. Imaging Results view: hospital report list (status/modality/critical filters), report detail w/ measurements + status history, status updates, critical acknowledge, view-report from completed orders
- [x] 8. Lab: specimen collect/receive per order; result sign + acknowledge; Critical (unacknowledged) tab; comparison modal (trend, % change, significance); Reflex Rules manager in lab-test-config
- [x] 9. Patient chart tab: structured allergies CRUD (+audited deactivation), doctor-managed problem list, versioned chart-updates feed, audited doctor timeline; `PatientService.search()` added (list page still on `/patients?search=` â€” kept, both are server-side)
- [x] 10. Encounter detail: complete-examination + ready-for-discharge, AVS viewer, note history + addendums (also fixed addAddendum payload contract bug)
- [x] 11. Unit specs shipped with each feature (36 new service tests; 566 total green). E2E: deferred â€” Playwright flows for discharge/imaging-results/lab-depth need seeded backend fixtures (follow-up)

### Phase 3 â€” New modules (P2, by clinical value)

- [x] 12. Maternity module v1: maternal history (+ high-risk board, risk calc, mark-reviewed) and OB/GYN referrals with messaging â€” âœ… DONE (`/maternity` page: worklist board with risk badges + calculate-risk/mark-reviewed, versioned history form, referral lifecycle + messaging; referral attachments and high-risk care plans deferred)
- [x] 13. Maternity module v2: ultrasound orders/reports/templates, birth plans, prenatal scheduling, postpartum + newborn assessments â€” âœ… DONE (four new `/maternity` tabs: ultrasound worklists + report entry w/ NT & anatomy templates + review/notify, birth-plan CRUD + provider review, prenatal cadence generation + reschedule/reminders, postpartum observations + newborn assessments w/ backend alerts)
- [x] 14. Medical History tab on patient detail: social, family, immunizations (with overdue/upcoming) â€” âœ… DONE (History tab: versioned social summary+form, family worklists w/ genetic/screening filters, immunizations w/ client-computed overdue + mark-reminder-sent; roles mirror backend reads exactly)
- [x] 15. Pharmacy: medication-history timeline + pharmacy-fill recording (PHARMACIST workspace) â€” âœ… DONE (`/medication-history` page: timeline w/ overlap+interaction detection, polypharmacy warnings, fill record/edit; roles mirror backend exactly)
- [x] 16. Procedure orders page (order â†’ consent-pending â†’ scheduled â†’ cancel) â€” âœ… DONE (`/procedure-orders`: status worklists + pending-consent, create modal, detail w/ schedule/consent/start/complete/postpone/site-mark/cancel; detail renders from list rows since HOSPITAL_ADMIN cannot GET-by-id)
- [x] 17. Insurance management + multi-hospital registration UI (reception + patient detail) â€” âœ… DONE (`/registrations` admin page w/ multi-hospital panel + Coverage tab on patient detail for insurance link/edit/delete and registration history; fixed the latent findActiveRegistration bare-array bug)
- [x] 18. Patient education: resource management + assignment/progress views â€” âœ… DONE (`/patient-education` page: resource library CRUD w/ category/type/search filters, evidence & warning-sign flags, view/completion/rating stats; per-patient assignment (POST progress NOT_STARTED) + progress/comprehension tracking w/ provider notes; Q&A + visit-documentation blocks deferred)
- [x] 19. Admin governance: assignment admin (CRUD, bulk-import, regenerate-code), permission-matrix snapshots/audit, org security policies/rules, super-admin governance (user import, credential health, security baselines) â€” âœ… DONE (`/admin-assignments`: paged worklist + filters, single/multi-scope create, edit, regenerate-code w/ verification-reset warning, resend, deactivate/delete, CSV bulk import; `/admin-governance` console (SUPER_ADMIN): permission-matrix snapshots w/ prefill+publish+audit trail, security policies/rules CRUD, user CSV import + force-password-reset + rotation health, credential health (read-only, MFA/recovery upserts deferred), baselines + export, rule-set templates/import/simulation)
- [x] 20. ✅ DONE (reconciled 2026-09-12: 5a27d3c3 / PR #408 — `DigitalSignatureController` verify + revoke, `InvoiceEmailController`, `BillingInvoiceController` /search). Digital signatures: sign/verify/revoke flows; billing: invoice email + search

### Phase 4 â€” Quality floor (P3, parallelizable)

- [x] 21. Raise spec coverage: prioritize billing, encounters, admissions, imaging, consultations, scheduling, auth interceptors; enforce via `coverage-thresholds.json` ratchet â€” DONE (`feature/coverage-ratchet`): 120 new specs took billing/scheduling/imaging/consultations/encounters from 0% and interceptors from 30%â†’95%; `scripts/check-coverage.mjs` enforces global + per-module floors from `coverage-thresholds.json`; CI runs `test:coverage` + `coverage:check`. Follow-up: encounter-note-form + eligibility-check-dialog sub-components still untested (encounters floor pinned at 47%)
- [x] 22. i18n: backfill 342 ES + 13 FR keys; sweep hardcoded EN strings; add key-parity CI check â€” DONE (`feature/i18n-backfill`): FR was already 100%; ES backfilled 515 keys (NAV/PORTAL/RECEPTION/PHARMACY) to 100%, removed 1 orphan ES key; swept hardcoded EN out of `login.html`/`login.ts`, `billing.html`, checkout dialog (46 new keys Ã—3 locales); CI gate switched from 99%/89% thresholds to strict key parity (`npm run i18n:parity`)
- [x] 23. A11y pass: skip-link, `aria-live` regions, global `sr-only`, reduced-motion, focus-visible â€” DONE (`feature/a11y-pass`): skip-link + focus-visible were already shipped (row 11); this pass added live-region toasts (`role="alert"` for errors, `role="status"` otherwise, aria-hidden icons, labelled close button), a global `.sr-only` utility in `styles.scss` (local copies in stock-routing/pre-checkin removed), and a global `prefers-reduced-motion: reduce` kill-switch (0.01ms durations so end-events still fire)
- [x] 24. Migrate dashboard/nurse-station/patient-tracker polling to STOMP topics â€” DONE (`feature/live-flow-updates`): patient-tracker was already STOMP-driven (WS-gated 120s/30s poll); `PatientTrackerWsService` is now ref-counted so tracker + dashboard + nurse-station share one socket; clinician dashboard (previously manual-refresh only) and nurse-station now subscribe to `/topic/patient-tracker/{hospitalId}` and refresh their encounter-driven panels within seconds (debounced). Polling retained as heartbeat for time-driven data (vitals due, MAR) â€” no backend events exist for those domains yet (follow-up: publishers for MAR/vitals/tasks/inbox/orders/handoffs/announcements/admissions)

---
---

# Patient Tracker Board & Discharge â†’ Encounter Auto-Complete

> Two bugs reported: Patient Tracker Board ignores carry-over encounters
> from prior days, and discharging an admission doesn't auto-complete the
> linked encounter.

## User Stories

### Story 1 â€” Carry-over encounters appear on the tracker board
**As a** Doctor/Nurse viewing the Patient Tracker Board,  
**I want** active encounters from prior days (e.g., IN_PROGRESS from yesterday) to appear on today's board,  
**So that** I can see all patients still in the clinic regardless of which day their encounter started.

**Acceptance Criteria:**
- Encounters in a non-terminal status (anything except COMPLETED/CANCELLED) that started before today still appear on the tracker board
- No duplicate entries when an encounter is from today AND active
- Board count and average wait reflect all active encounters (including carry-overs)

### Story 2 â€” Discharge auto-completes the associated encounter
**As a** Doctor/Nurse discharging a patient,  
**I want** the patient's active encounter(s) to automatically move to COMPLETED when I discharge them,  
**So that** discharged patients don't remain stuck as "In Progress" on the encounter list.

**Acceptance Criteria:**
- After admission discharge, any non-terminal encounters for the same patient+hospital are completed
- checkoutTimestamp is set to the discharge time
- Already-completed encounters are not affected

---

## Root Cause Analysis

| Bug | Root Cause |
|-----|-----------|
| Tracker empty for carry-overs | `PatientTrackerServiceImpl.getTrackerBoard()` queries `findAllByHospitalAndDateRange(today)` â€” encounters from yesterday are not included |
| Encounter stuck after discharge | `AdmissionServiceImpl.dischargePatient()` only sets admission status; no code touches the encounter |

---

## Task List

- [x] 1. Add `findCarryOverEncounters()` query to EncounterRepository â€” âœ… DONE (commit 31239f72)
- [x] 2. Update PatientTrackerServiceImpl to merge carry-over encounters â€” âœ… DONE (ID-deduped merge; counts/avg-wait include carry-overs)
- [x] 3. Inject EncounterRepository into AdmissionServiceImpl â€” âœ… DONE (since refactored to shared `EncounterAutoCompletionService`)
- [x] 4. Auto-complete active encounters in dischargePatient() â€” âœ… DONE (+ follow-up: discharge-approval `approve()` now also completes encounters, and both paths publish tracker WS events)
- [x] 5. Add JUnit tests for carry-over encounters (PatientTrackerServiceImplTest) â€” âœ… DONE (3 cases)
- [x] 6. Add JUnit tests for discharge auto-complete (AdmissionServiceImplTest) â€” âœ… DONE (+ EncounterAutoCompletionServiceTest, DischargeApprovalServiceImplTest coverage)
- [x] 7. Build, format, test, lint, JaCoCo â€” âœ… DONE
- [x] 8. Commit and push â€” âœ… DONE

> Follow-up (2026-08-19, `fix/tracker-discharge-residual-gaps`): today's staff-less encounters were still invisible on the board â€” `findAllByHospitalAndDateRange` used inner `JOIN FETCH e.staff` while the carry-over query used LEFT JOIN, so an unassigned walk-in only appeared the *next* day as a carry-over. Both queries now LEFT JOIN. Discharge via the approval flow now completes encounters too, and tracker boards get WebSocket pushes on discharge instead of waiting for the next poll.

---
---

# Lab Role Permission â€” Gap Analysis & Task List

> Generated from code audit against the Feature Ã— Lab Role matrix.  
> Roles: **LAB_TECHNICIAN**, **LAB_SCIENTIST**, **LAB_MANAGER**, **LAB_DIRECTOR**, **QUALITY_MANAGER**  
> **Status: âœ… ALL GAPS FIXED (controller + service layer + i18n)** â€” branch `fix/lab-role-permission-gaps`

---

## Summary

| Metric              | Count |
|---------------------|-------|
| **Total gaps found**| 12    |
| **Gaps fixed**      | 8     |
| **No action needed**| 4     |
| **Backend gaps**    | 5     |
| **Frontend gaps**   | 7     |
| **High-risk flags** | 1     |

---

## Gap 1 â€” âœ… FIXED â€” `ROLE_LAB_MANAGER` missing from frontend `permission.service.ts`

**Impact:** LAB_MANAGER sees **zero** permission-gated nav items (Patients, Staff, Lab, Departments, Scheduling, etc.) â€” the entire sidebar is gutted.

| Expected (matrix) | Actual (code) |
|---|---|
| âœ… Patients, Lab, Staff, Departments, Scheduling, etc. | âŒ No entry in `ROLE_PERMISSIONS` map |

**File:** `hospital-portal/src/app/core/permission.service.ts`  
**Fix:** Add `ROLE_LAB_MANAGER` entry with: `View Dashboard`, `View Lab`, `Process Lab Tests`, `View Patient Records`, `View Staff`, `View Staff Schedules`, `View Departments`, `View Notifications`

---

## Gap 2 â€” âœ… FIXED â€” Lab Approval Queue nav hidden from `LAB_SCIENTIST` and `LAB_MANAGER`

**Impact:** LAB_SCIENTIST and LAB_MANAGER cannot reach the Lab Approval Queue from the sidebar, even though the route guard and backend allow them.

| Expected (matrix) | Actual (shell.ts) |
|---|---|
| LAB_SCIENTIST âœ…, LAB_MANAGER âœ… | âŒ Nav only shown for `ROLE_LAB_DIRECTOR` and `ROLE_QUALITY_MANAGER` |

**File:** `hospital-portal/src/app/shell/shell.ts` (lines ~349-370)  
**Fix:** Expand the `hasAnyRole` guard for the Lab Approval Queue + QC Dashboard nav block to include `ROLE_LAB_SCIENTIST` and `ROLE_LAB_MANAGER`.

**Note:** The route guard in `app.routes.ts` already allows `ROLE_LAB_SCIENTIST` and `ROLE_LAB_MANAGER` for `lab-approval-queue`, so this is nav-only.

---

## Gap 3 â€” âœ… FIXED â€” QC Dashboard nav hidden from `LAB_MANAGER`

**Impact:** LAB_MANAGER cannot see the QC Dashboard nav link despite the route guard in `app.routes.ts` allowing `ROLE_LAB_MANAGER`.

| Expected (matrix) | Actual (shell.ts) |
|---|---|
| LAB_MANAGER âœ… | âŒ Nav only shown for `ROLE_LAB_DIRECTOR` and `ROLE_QUALITY_MANAGER` |

**File:** `hospital-portal/src/app/shell/shell.ts` (same block as Gap 2)  
**Fix:** Already addressed by Gap 2 fix â€” expanding the `hasAnyRole` guard.

---

## Gap 4 â€” âœ… FIXED â€” Ops Dashboard nav missing from shell.ts entirely

**Impact:** No role can see the Ops Dashboard in the sidebar nav. The route exists in `app.routes.ts` and the component exists (`lab-ops-dashboard/`), but there is no nav item for it.

| Expected (matrix) | Actual (shell.ts) |
|---|---|
| LAB_MANAGER âœ…, LAB_DIRECTOR âœ…, QUALITY_MANAGER âœ… | âŒ No nav item exists |

**File:** `hospital-portal/src/app/shell/shell.ts`  
**Fix:** Add an Ops Dashboard nav item gated by `hasAnyRole(['ROLE_LAB_DIRECTOR', 'ROLE_LAB_MANAGER', 'ROLE_QUALITY_MANAGER'])`.

---

## Gap 5 â€” âœ… FIXED â€” `LabTestDefinitionController` MANAGE_ROLES missing `LAB_DIRECTOR`

**Impact:** LAB_DIRECTOR cannot create or edit test definitions. Matrix says âœ….

| Expected (matrix) | Actual (code) |
|---|---|
| LAB_DIRECTOR âœ… for create/edit | âŒ `MANAGE_ROLES = "hasAnyRole('HOSPITAL_ADMIN', 'LAB_MANAGER', 'LAB_SCIENTIST', 'SUPER_ADMIN')"` |

**File:** `hospital-core/src/main/java/com/example/hms/controller/LabTestDefinitionController.java` (line 47)  
**Fix:** Add `'LAB_DIRECTOR'` to the `MANAGE_ROLES` constant.

---

## Gap 6 â€” âœ… FIXED â€” `LabTestDefinitionController` MANAGE_ROLES missing `QUALITY_MANAGER`

**Impact:** QUALITY_MANAGER cannot create or edit test definitions. Matrix says âœ….

| Expected (matrix) | Actual (code) |
|---|---|
| QUALITY_MANAGER âœ… for create/edit | âŒ Not in `MANAGE_ROLES` |

**File:** `hospital-core/src/main/java/com/example/hms/controller/LabTestDefinitionController.java` (line 47)  
**Fix:** Add `'QUALITY_MANAGER'` to the `MANAGE_ROLES` constant. *(Can combine with Gap 5 fix)*

---

## Gap 7 â€” âœ… FIXED â€” `LabResultController` create/update missing `LAB_DIRECTOR` and `QUALITY_MANAGER`

**Impact:** LAB_DIRECTOR and QUALITY_MANAGER cannot create or update lab results. Matrix says âœ… for "Lab Results (enter/verify)".

| Endpoint | Expected | Actual |
|---|---|---|
| `POST /lab-results` (create) | LAB_DIRECTOR âœ…, QM âœ… | âŒ Both missing |
| `PUT /lab-results/{id}` (update) | LAB_DIRECTOR âœ…, QM âœ… | âŒ Both missing |

**File:** `hospital-core/src/main/java/com/example/hms/controller/LabResultController.java` (lines 49, 86)  
**Fix:** Add `'LAB_DIRECTOR'`, `'QUALITY_MANAGER'` to the `@PreAuthorize` for create and update endpoints.

---

## Gap 8 â€” `LabTestDefinitionController` view route guard missing `QUALITY_MANAGER` in `app.routes.ts`

**Impact:** The `lab-test-config` frontend route allows `LAB_DIRECTOR`, `LAB_MANAGER`, `LAB_SCIENTIST` â€” but NOT `QUALITY_MANAGER`. Matrix says QUALITY_MANAGER gets âŒ for "Lab Test Config", so this is **actually correct per the matrix** and NOT a gap.

**Status:** âœ… No action needed â€” matrix confirms QUALITY_MANAGER should NOT have Lab Test Config access.

---

## Gap 9 â€” âœ… FIXED â€” Backend `DashboardConfigService` missing default permissions for 3 roles

**Impact:** When the backend merges persisted permissions with defaults, `LAB_TECHNICIAN`, `LAB_DIRECTOR`, and `QUALITY_MANAGER` get zero defaults. If those roles have no DB-persisted permissions, they have an empty permission set on the API side.

| Role | In `DashboardConfigService.createDefaultPermissions()` |
|---|---|
| LAB_TECHNICIAN | âŒ Missing |
| LAB_DIRECTOR | âŒ Missing |
| QUALITY_MANAGER | âŒ Missing |
| LAB_SCIENTIST | âœ… Present |
| LAB_MANAGER | âœ… Present |

**File:** `hospital-core/src/main/java/com/example/hms/service/DashboardConfigService.java`  
**Fix:** Add default permissions for `ROLE_LAB_TECHNICIAN`, `ROLE_LAB_DIRECTOR`, and `ROLE_QUALITY_MANAGER` mirroring the frontend `permission.service.ts` entries.

---

## Gap 10 â€” âœ… FIXED â€” `LabResultController` pending-review missing `LAB_TECHNICIAN` and `LAB_MANAGER`

**Impact:** LAB_TECHNICIAN and LAB_MANAGER cannot view lab results pending review. This seems intentional per the matrix (Lab Approval Queue is âŒ for Technician, âœ… for Manager).

| Role | Expected (matrix) | Actual |
|---|---|---|
| LAB_TECHNICIAN | âŒ Lab Approval Queue | âŒ Not in pending-review â€” **Correct** |
| LAB_MANAGER | âœ… Lab Approval Queue | âŒ Not in pending-review `@PreAuthorize` |

**File:** `hospital-core/src/main/java/com/example/hms/controller/LabResultController.java` (line 77)  
**Fix:** Add `'LAB_MANAGER'` to the `pending-review` endpoint `@PreAuthorize`. LAB_TECHNICIAN exclusion is correct.

---

## Gap 11 â€” `LabResultController` release missing `LAB_TECHNICIAN`

**Impact:** LAB_TECHNICIAN cannot release lab results. Matrix says âœ… for "Lab Results (enter/verify)" â€” however, "release" is a supervisory action distinct from "enter/verify".

| Expected (matrix) | Actual (code) |
|---|---|
| Ambiguous â€” matrix says "enter/verify" âœ… | âŒ LAB_TECHNICIAN not in release `@PreAuthorize` |

**Status:** âš ï¸ Intentional â€” release is an elevated action. LAB_TECHNICIAN should enter/verify but not release. **No action needed** unless matrix explicitly requires release for Technician.

---

## Gap 12 â€” `LabQcEventController` summary missing `LAB_SCIENTIST`

**Impact:** LAB_SCIENTIST cannot view QC summary (aggregated stats). Matrix says QC Events review/approve âŒ for LAB_SCIENTIST, so this is **correct per the matrix**.

**Status:** âœ… No action needed.

---

## Confirmed Correct (No Gaps)

These were investigated and confirmed matching the matrix:

| Feature | Status |
|---|---|
| Lab Orders (view/enter) â€” all 5 roles | âœ… Correct |
| QC Events (record) â€” all 5 roles | âœ… Correct |
| QC Events (review/approve) â€” only MANAGER, DIRECTOR, QM | âœ… Correct |
| Validation Studies â€” excludes LAB_TECHNICIAN | âœ… Correct |
| Lab Instruments â€” TECH, MANAGER, DIRECTOR (not SCIENTIST, QM) | âœ… Correct |
| Lab Inventory â€” TECH, MANAGER, DIRECTOR (not SCIENTIST, QM) | âœ… Correct |
| Consent Management â€” only DIRECTOR, QM | âœ… Correct |
| Staff Scheduling (view) â€” all 5 roles | âœ… Correct |
| Staff (create/update) â€” MANAGER, DIRECTOR | âœ… Correct |
| Staff (delete) â€” DIRECTOR only | âœ… Correct |
| Lab Test Config route â€” DIRECTOR, MANAGER, SCIENTIST (not QM, TECH) | âœ… Correct |
| Test Definitions (approve) â€” DIRECTOR, MANAGER, SCIENTIST, QM (not TECH) | âœ… Correct |
| Test Definitions (view) â€” all 5 roles | âœ… Correct |

---

## Actionable Fix Tasks (Ordered by Dependency)

### Backend

| # | Task | File | Roles to Add |
|---|---|---|---|
| 1 | Add `LAB_DIRECTOR`, `QUALITY_MANAGER` to `MANAGE_ROLES` | `LabTestDefinitionController.java:47` | `LAB_DIRECTOR`, `QUALITY_MANAGER` |
| 2 | Add `LAB_DIRECTOR`, `QUALITY_MANAGER` to create `@PreAuthorize` | `LabResultController.java:49` | `LAB_DIRECTOR`, `QUALITY_MANAGER` |
| 3 | Add `LAB_DIRECTOR`, `QUALITY_MANAGER` to update `@PreAuthorize` | `LabResultController.java:86` | `LAB_DIRECTOR`, `QUALITY_MANAGER` |
| 4 | Add `LAB_MANAGER` to pending-review `@PreAuthorize` | `LabResultController.java:77` | `LAB_MANAGER` |
| 5 | Add default permissions for `LAB_TECHNICIAN`, `LAB_DIRECTOR`, `QUALITY_MANAGER` | `DashboardConfigService.java` | â€” |

### Frontend

| # | Task | File | Change |
|---|---|---|---|
| 6 | Add `ROLE_LAB_MANAGER` to `ROLE_PERMISSIONS` map | `permission.service.ts` | New entry with lab/staff/dept permissions |
| 7 | Expand Lab Approval Queue + QC Dashboard `hasAnyRole` in shell | `shell.ts:~349` | Add `ROLE_LAB_SCIENTIST`, `ROLE_LAB_MANAGER` |
| 8 | Add Ops Dashboard nav item | `shell.ts` | New nav block for DIRECTOR, MANAGER, QM |

### Tests

| # | Task | File |
|---|---|---|
| 9 | Update `LabTestDefinitionController` tests for new roles | Backend test files |
| 10 | Update `LabResultController` tests for new roles | Backend test files |
| 11 | Update `permission.service.spec.ts` for `ROLE_LAB_MANAGER` | Frontend test files |
| 12 | Update `shell.spec.ts` for new nav items | Frontend test files |

---

## Patient Access Analysis â€” Which Lab Roles Don't Need Patient Records?

| Role | Needs Patient Records? | Reason |
|---|---|---|
| **LAB_TECHNICIAN** | âš ï¸ Debatable | Technicians process specimens, not patients directly. They need the **lab order** (which references a patient) but rarely need to browse the full patient chart. Current access: âœ… â€” could be **downgraded to read-only lab-order context** if PHI minimization is a priority. |
| **LAB_SCIENTIST** | âœ… Yes | Scientists verify results in clinical context â€” they need patient history, allergies, and prior results to validate abnormal findings. |
| **LAB_MANAGER** | âœ… Yes | Managers oversee lab operations and occasionally review patient-related quality issues. |
| **LAB_DIRECTOR** | âœ… Yes | Directors are responsible for lab compliance and need access for audits and escalations. |
| **QUALITY_MANAGER** | âš ï¸ Debatable | QMs focus on process quality (QC events, SOPs, accreditation) not individual patient care. They may need **aggregate/anonymized** data rather than individual patient records. Current access: âœ… â€” could be reviewed for PHI minimization. |

### Recommendation

- **Keep access** for LAB_SCIENTIST, LAB_MANAGER, LAB_DIRECTOR â€” clinical and operational need.
- **Review for restriction** on LAB_TECHNICIAN and QUALITY_MANAGER â€” they could potentially work with lab-order-scoped views instead of full patient records. However, this would be a future enhancement, not a bug fix.

---

## Service-Layer Alignment (PR Review Follow-up)

Copilot PR review identified that controller-level `@PreAuthorize` expansions were ineffective because **service-layer enforcement** was more restrictive. Fixed:

### Fix A â€” `LabTestDefinitionServiceImpl.assertUserCanManageHospital()`

**Problem:** Role set only included `HOSPITAL_ADMIN`, `LAB_MANAGER`, `SUPER_ADMIN`, `LAB_SCIENTIST`. LAB_DIRECTOR and QUALITY_MANAGER would get `AccessDeniedException` on create/update/delete despite passing the controller gate.

**Fix:** Added `ROLE_LAB_DIRECTOR` and `ROLE_QUALITY_MANAGER` to the `Set.of(...)` in `assertUserCanManageHospital()`.

### Fix B â€” `LabResultServiceImpl.validateLabScientistOrMidwife()`

**Problem:** Only allowed `ROLE_LAB_SCIENTIST` or midwife. All other roles in the controller `@PreAuthorize` (DOCTOR, LAB_TECHNICIAN, LAB_MANAGER, LAB_DIRECTOR, QUALITY_MANAGER, NURSE) would get `BusinessException` on create/update.

**Fix:** Renamed to `validateLabResultAuthor()` and expanded to all roles from the controller gate: LAB_SCIENTIST, MIDWIFE, DOCTOR, NURSE, LAB_TECHNICIAN, LAB_MANAGER, LAB_DIRECTOR, QUALITY_MANAGER.

### Fix C â€” Missing i18n key `NAV.OPS_DASHBOARD`

**Problem:** The new Ops Dashboard nav item used `translationKey: 'NAV.OPS_DASHBOARD'` but the key was missing from all locale files, rendering the raw key in the UI.

**Fix:** Added `OPS_DASHBOARD` to `en.json` ("Ops Dashboard"), `fr.json` ("Tableau de Bord OpÃ©rationnel"), `es.json` ("Panel de Operaciones").

---

*Last updated: 2026-04-07 â€” all gaps fixed (controller + service layer + i18n) on `fix/lab-role-permission-gaps`*

---

# Epic-Alignment P0 â€” Shipped (2026-04-28)

> All four interoperability blockers (FHIR R4, HL7 v2 MLLP, CDS Hooks,
> SMART-on-FHIR) landed in PR #139, promoted to `main` via #140 (developâ†’uat)
> and #141 (uatâ†’main). See `claude/finding-gaps.md` for the full audit.

## Done

- [x] **P0.1 â€” FHIR R4 read API** at `/api/fhir/*` (HAPI 7.4.5). Patient, Encounter, Observation (vitals + labs), Condition, MedicationRequest, Immunization. â€” `docs/fhir.md`
- [x] **P0.2 â€” HL7 v2 MLLP TCP listener** (off by default, bounded thread pool, ORU^R01 + ADT^A01/A04/A08, framed AA/AE/AR ACK). â€” `docs/hl7-mllp.md`
- [x] **P0.3 â€” CDS Hooks 1.0** services at `/api/cds-services` (`hms-patient-view`, `hms-medication-allergy-check`). â€” `docs/cds-hooks.md`
- [x] **P0.4 â€” SMART-on-FHIR App Launch 1.0** discovery + CapabilityStatement OAuth security extension. â€” `docs/smart-on-fhir.md`

Quality gates (PR #139): 13/13 GitHub CI checks, SonarCloud gate clean (0 PR issues after 26 â†’ 2 â†’ 0 cleanup), JaCoCo 80% threshold satisfied, 17 new backend tests.

---

# Epic-Alignment P1 â€” Active queue

Top-down priority. Each item ships as one PR per the foundation-pass pattern in [`.claude/skills/pr-review-response/SKILL.md`](.claude/skills/pr-review-response/SKILL.md) + [`.claude/skills/liquibase-migration/SKILL.md`](.claude/skills/liquibase-migration/SKILL.md) (backend + tests + Liquibase + frontend in the same PR). West-Africa context lives in `claude/finding-gaps.md`.

- [x] **P1.1 â€” Terminology binding** (gap #5) ✅ DONE (reconciled 2026-09-12, second look: all four ship — LOINC on `LabTestDefinition`; ICD-10/11 validated on every problem write by `PatientServiceImpl.normalizeDiagnosisCode` / `DiagnosisCodeValidator` (a curated ICD catalog would need a WHO-licensed source and is not fabricated here); `atcCode` + `rxnormCode` on `MedicationCatalogItem` since V43; the FHIR mappers advertise the systems).
  - [x] LOINC on `LabTestDefinition` (column + DTO + Liquibase + UI) — `loincCode` + `idx_lab_testdef_loinc`
  - [x] ICD-10/11 on `PatientProblem` (already has `icdVersion` â€” wire validation + admin curation)
  - [x] WHO ATC + RxNorm on `MedicationCatalogItem`
  - [x] Update FHIR mappers to advertise the bound systems — `LabCodes`, `ConditionFhirMapper`, `MedicationRequestFhirMapper` do; (`http://loinc.org`, `http://hl7.org/fhir/sid/icd-10`, `http://www.nlm.nih.gov/research/umls/rxnorm`, WHO ATC)

- [x] **P1.2 â€” MLLP / FHIR persistence** ✅ DONE (reconciled 2026-09-12: `MllpInboundLabServiceImpl` resolves OBR-3 and persists ORU^R01 as `LabResult` rows, multi-OBX in #484; ADT projection via `Hl7MessageDispatcher` + `AdtVisitSyncProperties`, A40 merge = Tier 2 #41; per-facility allowlist in `MllpProperties`).
  - [x] Resolve OBR-3 â†’ `LabOrder.id` from analyzer messages (with allowlisted facility mapping)
  - [x] Persist ORU^R01 results as `LabResult` rows via the existing `LabResultService`
  - [x] Project ADT^A01/A04/A08 into `Patient` + `Encounter` via the EMPI service
  - [x] Per-facility allowlist (sending facility â†’ hospital)

- [x] **P1.3 â€” CDS rule engine** (gap #3 expanded) ✅ DONE (reconciled 2026-09-12: `cdshooks/rules` = `DrugDrugInteractionRule`, `DuplicateMedicationOrderRule`, `PediatricDoseRule`; `cdshooks/bpa` = malaria, sepsis qSOFA, OB haemorrhage, NEWS protocol rules).
  - [x] Drug-drug interaction check on `order-sign` (depends on P1.1 RxNorm)
  - [x] Duplicate-order detection on `order-sign`
  - [x] Pediatric dose check (uses `Patient.dateOfBirth` + bound dose)
  - [x] BPA scaffolding for protocol cards (malaria, sepsis, OB hemorrhage)

- [x] **P1.4 â€” CPOE order-set builder** (gap #6) â€” versioned templates, search-driven picker ✅ DONE (reconciled 2026-09-12: PR #161 `feature/p1-cpoe-order-sets`, `OrderSetItemDispatcher`, order-catalog UX 11a5f71b).

- [x] **P1.5 â€” Storyboard patient banner** (gap #15) â€” persistent allergy / problem / encounter / code-status header on every chart route ✅ DONE (reconciled 2026-09-12: `PatientStoryboardController` + the storyboard banner on the chart).

- [x] **P1.6 â€” Chart Review tabbed viewer** (gap #16) â€” Encounters / Notes / Results / Meds / Imaging / Procedures with timeline ✅ DONE (reconciled 2026-09-12: `ChartReviewController` + the chart-review tab).

- [x] **P1.7 â€” Cadence visual scheduling grid** (gap #17) â€” FullCalendar multi-resource block view ✅ DONE (reconciled 2026-09-12: `scheduling` module on `@fullcalendar/angular`).

- [x] **P1.8 â€” Inpatient eMAR** (gap #10) â€” barcode-scan administration loop on top of pharmacy + MAR entities ✅ DONE (reconciled 2026-09-12: `MedicationAdministrationRecord` + `nurse-station/emar` barcode loop; V139 pharmacist-verification gate in front of it).

- [x] **P1.9 â€” Break-the-glass workflow** (gap #21) + **granular consent scopes** (gap #22) ✅ DONE (reconciled 2026-09-12: break-the-glass = E9 #62 (`BreakGlassGate`, reason-bearing sessions); granular consent scopes WITHDRAWN by decision D7 — the consent-grant machinery was deleted in #617/#618).

- [x] **P1.10 â€” Telehealth low-bandwidth** (gap #12) â€” audio + photo + chat reusing the chat module ✅ DONE (reconciled 2026-09-12: merged 2026-05-01, 97a8799e — audio + photo on the chat module).

- [x] **P1.11 â€” DHIS2 ADX export** (gap #14) â€” immunization, ANC, malaria reporting tied to FHIR `Immunization` ✅ DONE (reconciled 2026-09-12: `Dhis2ExportController` + `Dhis2AdminController`, integration schema).

- [x] **P1.12 â€” Referral lifecycle** (gap #13) â€” accept / decline / complete states on `GeneralReferral` ✅ DONE (reconciled 2026-09-12: shipped in PRs #139–#141, as the entry itself records).

P2 backlog (gaps #9, #11, #18, #19, #20, #23, #24) tracked in `claude/finding-gaps.md`.

*Last updated: 2026-04-28 â€” P0 shipped to main via #139/#140/#141*

---
---

# Epic Parity Gap Tasklist â€” 2026-08-20

> Derived from the **HMS Ã— Epic Parity Ledger** audit (13 inspection agents, develop @ 63ddd536,
> 197 present / 113 absent capabilities verified with file-level evidence):
> <https://claude.ai/code/artifact/a2d071f3-8b46-49a6-b2f1-10ad85ae87f2>
> Ranked by risk-to-clinical-truth first, then leverage. One item = one PR into develop unless noted.
> Deliberate LMIC non-goals (NOT tasks): Surescripts/NCPDP, X12 837/835, US registries, SNOMED,
> video visits, full revenue cycle (roadmap: partner with a billing vendor).

## P0 â€” Clinical-truth risks (fabricated or dead-end data in production UI)

- [x] 1. **Nurse handoffs: real entity or removal** â€” âœ… DONE (PR #431 `feature/nurse-station-real-data`, V108 + V110): â€” `NurseTaskServiceImpl` fabricates handoff rows ("still synthetic, entity arrives in MVP 2"); completion buttons operate on generated data. Build the handoff entity (SBAR/I-PASS fields) + endpoints + wire the existing UI, or pull the surface until it's real.
- [x] 2. **Nurse order-task queue: real entity or removal** â€” âœ… DONE (PR #431): queue and dashboard counts now derive from real lab/imaging/procedure orders. â€” same file, "Orders â€” still synthetic (MVP 3)"; dashboard counts derive from fabricated lists. Same treatment as #1 (can share a PR if the entity work overlaps).
- [x] 3. **Lab pending-review: delete the hardcoded endpoint** â€” âœ… DONE (PR #432 `fix/lab-pending-review-synthetic`): â€” `LabResultServiceImpl.getPendingReviewResults` returns invented patients ("Ava Johnson", "Michael Chen"); the real queue is `/me/results/review-queue`. Remove or redirect the fake path and any consumer.
- [x] 4. **Bed/ward decision** â€” âœ… DONE (PR #433 `feature/bed-management`), built rather than dropped: â€” schema (V25), repositories, and an occupancy dashboard exist with **zero writers** (`bed_id` never populated; admissions use free-text `roomBed`). Either build bed CRUD + assignment workflow (unlocks census/bed board, in-app transfers) or drop the tables + occupancy tiles. Decide before any inpatient-logistics work.
- [x] 5. **Critical-value escalation chain** â€” âœ… CLOSED 2026-08-22 (PR #462 `fix/reassessment-p0-p1`): the mismatch read-back now persists through a `REQUIRES_NEW` transaction that reloads the row inside the inner transaction (a `BusinessException` in the caller no longer rolls it back); `acknowledgeResult` refuses a critical result with no read-back; `signPrescription`-style bypass closed on `signLabResult` too (lab attestation no longer auto-silences the ordering-clinician receipt); `criticalReadBackValue` surfaced through mapper â†’ DTO â†’ portal. Was reopened 2026-08-21: a mismatched read-back is *never persisted* â€” `recordReadBack` is `@Transactional` and throws `BusinessException` (a `RuntimeException`), so the row it just wrote rolls back, while `CriticalValueNotificationService.java:217-218` and `V116â€¦sql:41-42` both assert the mismatch is stored "verbatim so a mismatch is auditable". `critical_readback_value` is therefore write-only. Read-back is also never *required*: `acknowledgeResult` sets `acknowledged=true` with no critical-value guard, and the sweep exits on `acknowledged=false`, so acknowledging still silences a critical result without any read-back. Previously recorded as: âœ… DONE (PR #434, completed by PR #451 `feature/critical-value-readback-escalation`): â€” results are flagged + acknowledgeable but nothing notifies the ordering provider; add the notify â†’ read-back â†’ timer/escalation loop (IKODDI SMS + in-app; PR #430 gives the transport).

## P1 â€” Complete the specialty core + turn on what's already built

- [x] 6. **Labor & delivery: partograph + delivery record** â€” âœ… DONE (`feature/labor-delivery-partograph`): `clinical.labor_episodes` + `labor_partograph_entries` + `delivery_records` (V111), WHO alert/action-line evaluation with URGENT notifications, PPH/APGAR/stillbirth alerts, Labor & Delivery tab with SVG partograph chart, `NewbornAssessment.delivery_record_id` back-link (the audit's deferred pregnancy FK), episode outcome = the audit's missing `Pregnancy.outcome`.
- [x] 7. **Appointment reminders over SMS** â€” âœ… DONE (`feature/appointment-sms-reminders`): 15-min sweep reminds patients of appointments starting within 24 h â€” in-app push + IKODDI SMS (`deliversRealSms()` guard), `reminder_sent_at` exactly-once stamp (V112), first dispatch path to honour the stored `APPOINTMENT_REMINDER` notification preferences, FR-default localized message, manual trigger `POST /appointments/reminders/run`.
- [x] 8. **EMPI: finish probabilistic matching + merge** â€” âœ… DONE (`feature/empi-confirm-merge`): `/empi` admin controller (merge-by-patient w/ identity provisioning, identity merge, by-patient lookup); merge now reassigns aliases (fixes post-merge MRN lookups resolving to the dead identity), emits `PATIENT_MERGE` audit, rejects cross-tenant merges; matcher candidates scoped to the caller's hospital (tenant leak fixed); confirm-match navigates to the existing patient + `(confirm)` output; admin two-click merge mode in the panel; three stale "matcher returns empty" docs corrected. Out of scope (stated): clinical deep-merge, undo, HL7 A40 inbound.
- [x] 9. **Web parity: cancel/reschedule + proxy views** â€” âœ… CLOSED 2026-08-22 (PR #462): proxy appointments now flow through a new `AppointmentService.getAppointmentsForVerifiedPatient(patientId)` (no username resolution â€” the proxy layer has already verified access), the `isNull()`-stubbed test re-written against the real method; grant form gained the missing `expiresOn` date input (end-of-day, min today). Was reopened 2026-08-21: the proxy viewer's Appointments tab throws at runtime. `PatientPortalServiceImpl.java:1259` passes a null username into `AppointmentServiceImpl.java:755`, which calls `getUserOrThrow(username)` unconditionally. `PatientPortalServiceImplProxyTest.java:114` stubs that call with `isNull()`, so the contract is *asserted* rather than exercised and no test fails. Cancel/reschedule themselves verify clean. Previously recorded as: âœ… DONE (`feature/web-appointment-proxy-parity`): patient-portal cancel + reschedule modals wired to the previously dead `PUT /me/patient/appointments/{cancel,reschedule}` service methods (all four reschedule fields sent â€” Android omits `newEndTime` and silently 400s); cancelled appointments now stay visible in Past instead of vanishing; new proxy data viewer (`/my-family-access/:patientId`) consuming all five `proxy-access/{patientId}/â€¦` endpoints with permission-driven tabs. Two bugs fixed: the web grant form emitted a scope vocabulary (`APPOINTMENTS`) the backend never matches (`VIEW_APPOINTMENTS`) so every non-`ALL` web grant 403'd â€” form corrected + legacy tokens normalized server-side; and `expiresAt`/`EXPIRED` were stored but never enforced, so expired grants still read PHI.
- [x] 10. **Patient-facing education delivery** â€” âœ… DONE (`feature/patient-education-delivery`): new `/me/patient/education*` self-service API (list assigned + read one + record progress/rating/understanding + ask & list questions), all IDOR-safe via `resolvePatientId`; a `PatientEducationProgress` row IS the assignment record, so no entity or migration was needed. New `/my-education` portal page: to-read / completed / questions tabs, warning-sign safety banner, reader with mark-read â†’ confirm-understanding â†’ rate, and patient-authored questions (the entity, service method and Swagger description existed but no patient could reach them). Security fix: `GET /patient-education/progress/{id}` and `/questions/{id}` were `isAuthenticated()` with no ownership check â€” an IDOR the moment patients hold tokens; now staff-only. Dead columns `completionCount`/`ratingCount` (always 0) are now written on patient completion/rating.

### Field-reported fixes (not numbered â€” found in production, outside the audit's scope)

- [x] **Refill approval queue was unreachable** â€” âœ… DONE (`fix/refill-approval-reachability`): the whole chain existed and worked â€” patient submits, `notifyCareTeamForRefillRequest` emails and in-app-notifies the prescriber, `GET /refills` returns their queue, approve/reject enforce prescriber + status â€” but no click anywhere in the portal reached `/refills`. No sidebar entry, both dashboard "Refills" tiles pointed at `/prescriptions`, and the one `router.navigate(['/refills'])` fired on an inbox category `ResultReviewServiceImpl` never emitted (its `RefillRequestRepository` was injected and unused). Added the sidebar entry, corrected both tile routes, added a doctor tile with the pending count, and wrote the missing `REFILL_REQUEST` inbox emitter. Also added the missing **pause/hold** state (`RefillStatus.PAUSED`, `PUT /refills/{id}/pause`, reason mandatory since the patient is told): a held request stays actionable, the patient can still cancel it, and it drops out of the inbox so the queue clears. The `pharmacy-refill.spec.ts` E2E masked all of this â€” it deep-links to `/refills`, and asserted a `PENDING` filter that neither the component nor the enum has.
  - **Still open, deliberately:** approval is terminal â€” it writes `APPROVED` and creates no downstream prescription or pharmacy order â€” and `DISPENSED` is declared but nothing ever writes it. That's a workflow decision, not a wiring bug.

### Verification pass â€” 2026-08-21

All ten P0/P1 items re-verified against develop with code evidence rather than
checkboxes (the P0 boxes above were stale: every one of items 1â€“5 had shipped in
PRs #431â€“#434 and none had been ticked). Seven were genuinely closed. Three were
partial and have been completed:

- **#5 critical-value escalation** â€” read-back did not exist (the acknowledge
  endpoint takes no body, so nothing recorded *what* the clinician was told), and
  the escalation re-notified the same provider once then stamped a flag the sweep
  excluded on, so an unacknowledged critical result went permanently silent after
  two alerts to one person. Closed by PR #451 (V116).
- **#6 labor & delivery** â€” the `NewbornAssessment.delivery_record_id` back-link
  was persistence-only: column, FK and `@ManyToOne` with nothing setting or
  reading them. Closed by PR #450. Note the remaining half-bridge:
  `DeliveryRecord` holds no reference to a newborn patient at all, so nothing can
  populate the link automatically yet â€” that is a maternity-workflow design
  decision, not wiring.
- **#8 EMPI** â€” the merge panel shipped unclickable (no nav entry anywhere, the
  same defect class as the refill queue), and the merge endpoints checked the two
  identities against each other but never against the caller, so a hospital-A
  admin could merge hospital-B patients. Closed by PR #449.

Also landed alongside: PR #447 (one orphaned `patient_id` returned 500 for the
entire registrations desk) and PR #448 (the foreign key that would have prevented
it â€” the schema has none at all, because V1 came from Hibernate SchemaExport).

Open decisions left for a human, all stated in the relevant PR bodies:
`app.empi.probabilistic.enabled` still defaults to false; the surviving orphaned
registration row is untouched; FK coverage beyond `patient_id` needs a call on
what a hospital delete should do to its registrations.

## P2 â€” Structural gaps with high leverage

- [x] 11. **Slot inventory for scheduling** â€” âœ… CLOSED 2026-08-22 (PR #467 `feature/slot-inventory-population`, no migration): the model can now be populated end-to-end â€” visit-type + session-template CRUD (`/visit-types`, `/session-templates`: duplicate code refused pointing at reactivate, retired visit type refused, window-shorter-than-one-slot refused because generation would silently produce nothing, unscoped super-admin refused, foreign staff/department/rows 404) and the `/slot-admin` portal page (HOSPITAL_ADMIN/SUPER_ADMIN), first caller of all five `/slots` endpoints (generate, search, hold, release, block-with-reason). `capacity_per_slot` deliberately not exposed (unimplementable under `uq_slot_staff_start`); booking an Appointment from a slot still open (which model owns the time â€” blocks #22). Was âš  REOPENED 2026-08-21 (see Reassessment): the model cannot be populated. There is no CRUD, service or seed for `visit_types` or `session_templates`, and `VisitTypeRepository` has zero callers â€” so no row can enter either parent table, `POST /slots/generate` can only ever return `slotsCreated=0`, and `GET /slots/search` only ever returns empty. All five `/slots` endpoints have no portal caller and no nav entry. `appointment_slots.appointment_id`, `SlotStatus.BOOKED`, `session_templates.capacity_per_slot` (unimplementable under `uq_slot_staff_start`) and `visit_types.patient_bookable` all ship dead. Previously recorded as: âœ… FOUNDATION DONE (PR #459 `feature/slot-inventory-foundation`, V121): visit types â†’ session templates â†’ generated slots, idempotent generation, open-slot search, hold/release/block, expired-hold reclaim. Real FKs (new tables). Deliberately deferred to follow-ups: booking an Appointment from a slot (the two models need reconciling on which owns the time), patient self-scheduling, waitlist auto-offer (#22), utilisation reporting. â€” visit types â†’ session templates â†’ searchable open slots. Unlocks real self-scheduling, waitlist auto-offer, and utilization reporting in one model. (Biggest single build in this list â€” consider a foundation-pass PR series.)
- [x] 12. **Referral â†’ appointment linkage** â€” âœ… DONE (PR #453, V117): scheduling a referral now creates and links a real Appointment. Null when the referral targets an external facility with no receiving provider or department â€” Appointment requires staff, department AND assignment. â€” referral completion stores a timestamp + free-text location but never creates the Appointment row; create + link it.
- [x] 13. **Orphan-read writers** â€” âœ… DONE (PR #456): `/on-call` CRUD (overlap-refusing, HOSPITAL_ADMIN writes) and `/advance-directives` CRUD (revoke, never delete). No migration â€” both tables existed; only the writers were missing. Portal surfaces landed 2026-08-22 (PR #465): `/on-call` page (route + nav roles mirror backend READ_ROLES exactly; writes gated in-component to WRITE_ROLES; overlap refusal surfaced verbatim) and an Advance Directives tab on patient detail (revoke ceremony, never delete; only ACTIVE/PENDING editable). Also fixed the storyboard banner, which rendered REVOKED/EXPIRED directives as an active code status â€” it now filters to active ones and marks PENDING. â€” on-call schedule (read by `GET /me/on-call-status`, written by nothing) and advance directives (read by storyboard/record-sharing, no controller): add minimal CRUD for each.
- [x] 14. **Drug-interaction KB expansion** â€” âœ… DONE (PR #458, V120): 12 â†’ 29 pairs covering the warfarin, rifampicin-induction, QT, statin-myopathy, electrolyte and serotonergic sets, each citing BNF 86 / WHO Model Formulary 2024 / NICE. âš  THE SEED NEEDS A PHARMACIST'S SIGN-OFF. The durable half is the new `/drug-interactions` admin API so pharmacy can curate without a migration. Admin UI landed 2026-08-22 (PR #466): `/pharmacy/drug-interactions` page (RxCUI-validated create, deactivate with a confirm that owns the blast radius, reactivate on retired rows, platform-scope banner) plus backend fixes â€” `PUT /{id}/reactivate`, a duplicate guard that now also catches retired pairs ("reactivate it instead of re-creating it"), the severity+includeInactive list no longer returning only-inactive rows, and notes/monitoring-interval actually persisted. Closes the one-tenant-can-permanently-silence-a-MAJOR-interaction finding; platform-vs-tenant scoping itself is still an open decision. â€” checking pipeline is real at prescribe/dispense/CDS-Hooks layers but the local KB is a 12-pair seed; curate a WHO-essential-medicines-scale interaction set.
- [x] 15. **Controlled-substance enforcement** â€” âœ… CLOSED 2026-08-22 (PR #463 `fix/reassessment-p2-security`): `controlledSubstance`/`requiresCosign` got writers (request DTO fields, set-only mapping â€” a flag once true cannot be edited off; cancel and rewrite instead); `POST /prescriptions/{id}/cosign` second-prescriber ceremony added (DOCTOR/NURSE_PRACTITIONER, cosigner must differ from prescriber); the duplicated rule folded into one `ControlledSubstanceGuard` component used by both prescribe and dispense paths, with the gate test pinning the component directly. Two-factor transport still an open decision â€” ships fail-closed; the portal deliberately offers only `requiresCosign` so no UI path can brick a prescription. Was reopened 2026-08-21 â€” the gate can never fire: nothing in `src/main` ever calls `setControlledSubstance` or `setRequiresCosign`. `PrescriptionRequestDTO` has no such field and `PrescriptionMapper` never maps one, so no API path can flag a prescription as controlled; the gate's condition is unreachable by construction. There is also no writer for `twoFactorVerifiedAt`/`cosignedAt`/`cosignedBy` and no cosign or two-factor endpoint in any controller, so a row that *is* flagged (legacy or hand-edited) can never be cleared and is permanently unsignable. The gates themselves are correct â€” they simply guard a flag nothing can set. Previously recorded as: âœ… DONE (PR #454): gates at prescribe (status-keyed) and dispense (irreversible step). Both needed â€” RefillApprovalServiceImpl writes SIGNED directly, bypassing the prescribe path. â€” flags, two-factor and co-sign columns exist; nothing enforces them. Add the prescribe/dispense gates.
- [x] 16. **Server-side prescription signing ceremony** â€” âœ… CLOSED 2026-08-22 (PR #463): client-assertable statuses whitelisted to `DRAFT / PENDING_SIGNATURE / PENDING_CLARIFICATION / CANCELLED / DISCONTINUED` â€” `TRANSMITTED` (dispensable, and reachable only through the hole) and every other workflow status now refuse with a message naming the owning endpoint; signature evidence (signedAt / cosign state / two-factor state / pre-V118 marker) rendered in the portal detail panel; `TRANSMITTED` removed from the edit dropdown. Was reopened 2026-08-21: three separate comments claim this is "the only path" to a dispensable state, and it is not. `rejectClientAssertedSignature` blocks only `SIGNED`, while a client-asserted `TRANSMITTED` is still copied onto the entity by `PrescriptionMapper.java:96-98` â€” and `TRANSMITTED` is dispensable. So the ceremony is bypassable for the exact purpose it exists to serve. A prescription created as `TRANSMITTED` and later refill-approved also reaches `SIGNED` via `RefillApprovalServiceImpl.java:199` with `signature_value` NULL, making it indistinguishable from the documented "signed before V118, unverifiable" case. Signature evidence is dead on the wire (the mapper emits it; no portal file reads it). Previously recorded as: âœ… DONE (PR #455, V118): `POST /prescriptions/{id}/sign` is the only path to SIGNED; records signer, instant and a SHA-256 digest. Create/update now REFUSE a client-asserted SIGNED. Pre-V118 rows deliberately NOT backfilled â€” `signature_value IS NULL` on a SIGNED row means "signed before V118, unverifiable". â€” "signed" is currently a client-supplied status; require an authenticated server-side sign action (reuse the hash-based e-signature layer).
- [x] 17. **HL7 outbound transport** â€” âœ… DONE (PR #457, V119): MllpOutboundSender + dispatch sweep, mirroring the inbound listener and reusing MllpFrameCodec. MSA-1 parsed (AA/CA only); negative ACK terminal, transport failure retried to a ceiling. Off by default. Observability landed 2026-08-22 (PR #464): `GET /lab-instrument-outbox` scoped page + per-status counts, `GET /{id}` full payload, retry-from-ERROR (resets attempts, keeps lastError), transport-config endpoint, and the `/lab-outbox` portal page â€” first reader of `last_error`/`attempts`; `GET /orders/{id}` no longer filters to PENDING (it silently absorbed ERROR rows), and the read-role list now matches the security filter (LAB_DIRECTOR/QUALITY_MANAGER were 403'd by the method guard the filter admitted them past). â€” OML/ORU messages are built and queued in the instrument outbox but never transmitted; add the MLLP sender (mirror of the inbound listener).

### P2 execution â€” 2026-08-21

All seven P2 items landed as PRs #453â€“#459. Notes that outlive the tickets:

- **#11 is a foundation pass, not the whole feature** â€” the tasklist anticipated
  a series. What exists is the model and its inventory operations; what does not
  is booking an Appointment from a slot, which needs a decision on whether the
  slot or the appointment owns the time. Everything in #22 waits on that.
- **#14's seed needs a pharmacist's sign-off** before anyone relies on it. The
  rows are transcribed from standard references and each names its source, but
  clinical content belongs to a pharmacist rather than to whoever wrote the
  migration. The admin API is the part that makes the KB maintainable.
- **#15 and #16 each carry a copy of the controlled-substance rule.** Neither
  path covers the other â€” a prescription signed through #16's endpoint never
  passes #15's create/update gate â€” so both are needed until they merge and can
  be folded into one helper.
- **New tables carry real foreign keys.** V117, V118, V119 and V121 all add
  constraints, which the tables V1 generated cannot (V1 came from Hibernate
  SchemaExport, which emits none). Every new migration is verified against a
  real postgres:16-alpine in `LiquibaseSchemaIT` â€” the H2 suite builds tables
  FROM the entities, so it can never catch a column a migration forgot, and prod
  runs ddl-auto=validate against the Liquibase-built schema.

### Deploy incident â€” 2026-08-21

Merging the P2 tier broke `develop` and took the dev deployment down. Two
distinct faults, both of which reached develop through PRs whose CI was red.

**1. Three migrations shipped unregistered.** V116, V117 and V118 were written,
reviewed and merged (#451, #453, #455) and none was ever added to
`changelog.xml`. A `.sql` file under `db/migration` is inert until the changelog
lists it, so Liquibase ran 114 changesets, logged *"Database is up to date, no
changesets to execute"*, and the entities then declared columns the database had
never been told to create. `ddl-auto=validate` refused to build the
SessionFactory:

```text
Schema-validation: missing column [critical_escalation_level] in table [lab.lab_results]
```

which fails `FhirConfig` â†’ the application context â†’ Tomcat. A total outage from
three files that were present in the diff, in the directory listing and in the
review. #457 carried the identical bug with V119.

**2. `develop` did not compile.** PR #455 shipped `signPrescription` on the
interface, the controller, the entity columns, the DTO, the mapper and six tests
â€” but never `PrescriptionServiceImpl.signPrescription`. Every branch cut from
develop failed the same way until PR #460 restored it, written against the tests
that #455 had shipped, which were the real specification.

**The structural cause, which is not fixed.** Every migration's `<changeSet>` is
appended immediately before the closing tag of one ~1800-line `changelog.xml`, so
any two branches that add a migration edit the same lines. Resolving that overlap
by taking develop drops the branch's own changeset while leaving its `.sql` on
disk â€” the file is plainly there and the diff looks untouched, so nothing reads as
wrong. GitHub's **"Update branch" button resolves it exactly that way**: V120 was
lost once and V121 twice, the second time minutes after being restored.

> **Avoid "Update branch" on any branch carrying a migration.** Merge develop
> locally and confirm the registered set afterwards.

**The guard.** `hospital-core/src/test/java/com/example/hms/db/MigrationRegistrationTest.java`
fails on any migration that is unregistered, referenced-but-absent, empty, or
misnamed. Nothing else can catch this: the H2 test profile builds its schema FROM
the entities with `create-drop`, so the columns always exist there regardless of
what the changelog says. It caught V120 on #458 and V121 on #459 â€” in both cases
converting what would have been a silent production defect into a red build. On
PR #458 the loss would have left the drug-interaction checker running against
V63's 12-pair seed while reporting green â€” worse than no checker at all.

**Deferred, needs a decision:** the durable fix is to move *new* changesets into
per-file fragments under an `includeAll` directory so two branches never touch the
same lines. It is not done here because Liquibase identifies a changeset by
`(id, author, file path)` â€” relocating the existing 119 would make it treat them
all as new and **re-run every migration against production**. Applied to new
migrations only it is safe, but it is a change to migration infrastructure and
belongs in its own PR.

**Two findings surfaced by the guard and by verifying the sign endpoint, both
left unfixed on purpose:**

- **`R__prod_role_grants.sql` has never run.** Its header says it is *"a Liquibase
  'repeatable' changeset (R__ prefix)"*. `R__` is **Flyway's** convention;
  Liquibase discovers nothing by filename and spells repeatable as
  `runOnChange="true"` on a changeSet it lists. Nothing references the file, so
  `hms_app` / `hms_readonly` / `hms_migrator` hold only whatever privileges were
  granted by hand. Registering it would make every deploy attempt those `GRANT`s
  and fail where the roles do not exist â€” an operational call.
- **Only `ROLE_DOCTOR` can sign a prescription.** `ROLE_NURSE_PRACTITIONER`
  appears in four `@PreAuthorize` expressions on `PrescriptionController` and
  behind `RoleValidator.isNursePractitioner`, but that role is never seeded â€” it
  exists only as a `JobTitle`. `ROLE_MIDWIFE` *is* seeded and midwives prescribe
  throughout the OB module, but is not on the sign annotation. Doctors-only may be
  correct; it should be a decision rather than an accident of an unseeded name.

**Portal side of #16.** The prescription edit form offered `SIGNED` in its status
`<select>` â€” which is how "signed" came to mean a clinician picked a word from a
dropdown. With the backend now refusing a client-asserted signature, that option
was a control that always fails; it is removed, and a sign action added, because
the endpoint otherwise had no caller anywhere.

### Reassessment â€” 2026-08-21 (code evidence, 23 agents)

All seventeen P0/P1/P2 items re-verified against merged `develop`, with every
non-DONE verdict handed to an adversarial challenger told to *refute* the gap.
**No challenge overturned a finding.** Result: **6 clean, 11 partial**, five of
which are reopened above because their central claim does not hold.

| Tier | Clean | Partial |
| --- | --- | --- |
| P0 | #1 #2 #3 #4 | **#5** |
| P1 | #7 | #6 #8 **#9** #10 |
| P2 | #12 | **#11** #13 #14 **#15** **#16** #17 |

Bold = checkbox reopened. The rest shipped and work; they carry gaps worth a
follow-up, not a retraction.

**The pattern is not that the work was not done â€” it is that the last mile was
not.** Ten of the eleven partials are the same three shapes this list has been
tracking all along: a surface with no caller, a column with no reader, and a
comment asserting behaviour the code does not implement. The features are real;
what is missing is the wiring that lets anyone use them.

**Unreachable from the portal** â€” built, tested, merged, no way in:

- `/on-call` and `/advance-directives` (#13) â€” no nav entry, no route, no portal
  service. A HOSPITAL_ADMIN cannot create a rota entry and a clinician cannot
  record a DNR from the UI; the tables are still read-only in practice, which is
  the exact condition #13 existed to fix.
- `/drug-interactions` admin API (#14) â€” the "durable half" of that PR, per its
  own body, has no caller anywhere.
- All five `/slots` endpoints (#11), `GET /lab-instrument-outbox/orders/{id}`
  (#17), `GET /empi/identities/by-patient/{id}` and `POST
  /empi/identities/{id}/merge` (#8), and `POST /appointments/reminders/run` (#7,
  which the sweep otherwise passed clean).

**Dead columns** â€” written, never read: `critical_readback_value` (#5),
`last_error` (#17, the column V119's own header justifies as the fix for
"status = ERROR with no reason is a dead end at 3am"),
`NurseHandoff.completedAt`/`completedByName` (#1),
`labor_partograph_entries.original_entry_time` (#6), plus the four dead fields
listed under #11.

**#6's linkage is still not wired.** PR #450 was supposed to close
`NewbornAssessment.deliveryRecordId`; the column and mapping exist, but
`postpartum-tab.ts:257-260` never sets it, no UI carries a delivery id from the
Labor tab, and no template renders the field. It remains what the previous
verification pass called it: persistence-only.

#### Cross-cutting findings the per-item sweep could not see

- **Two security issues.** `AdvanceDirectiveServiceImpl.java:50-51` resolves the
  patient with a bare `findById` and no hospital scoping, while the same file's
  `resolveHospital` (`:102-103`) explicitly warns a client-supplied id "would
  otherwise be a cross-tenant write vector" â€” a clinician at hospital A can
  record a DNR against hospital B's patient. And `LookupController.java:25` is
  `isAuthenticated()` with no `SecurityConfig` rule; it returns `patientName`,
  `patientEmail`, `patientPhone` and appointment `reason` for any supplied
  email/phone/MRN. Pre-existing, but newly reachable now that patients hold
  tokens.
- **The drug-interaction KB is platform-global and tenant-writable.**
  `DrugInteraction` has no `hospital_id` and the admin service has no tenant
  scoping, yet writes are open to `ROLE_PHARMACIST`. With no reactivate path
  (`deactivate()` exists; every read hard-filters `active = true`), one tenant's
  pharmacist can permanently silence a MAJOR interaction for every hospital in
  the deployment.
- **No new P0â€“P2 write surface emits an audit event** â€” signing, read-back,
  directives, on-call, slot holds, KB edits. EMPI merge is the sole exception,
  and this list called that convention out at the time.
- **Three check-then-act races.** Slot hold reads `isOfferable` then saves with
  no `@Version` and no lock, so two receptionists both win. The reminder sweep
  and its manual trigger have the same shape, under a javadoc asserting "each
  appointment is stamped exactly once". There is no ShedLock anywhere.
- **`LiquibaseSchemaIT` does not do what I wrote on it.** Its comment claims it
  catches columns a migration forgot "because prod runs ddl-auto=validate while
  H2 builds tables FROM the entities". It never boots Hibernate â€” it applies the
  changelog and hand-checks five named objects. Every test profile is
  `create-drop`; `validate` appears only in dev/local/prod/uat. **Nothing in CI
  compares entities to the migrated schema**, which is precisely the second half
  of the outage recorded above. `MigrationRegistrationTest` proves a file is
  *listed*, never that its contents match the model. Defect class 3, on the file
  written to prevent the recurrence.
- **`docs/roadmap.csv` / `roadmap.md` were last touched 2026-05-17**, three
  months before PRs #431â€“#460. The entire P0â€“P2 tier is absent from the file the
  `roadmap-sync-workflow` skill designates as the status source of truth, and
  `roadmap.csv:25` still records the stale "EMPI matcher returns empty" claim.
- **Backend i18n is broadly unkeyed.** 27 of the 53 dotted keys thrown as
  exception messages are missing from `messages.properties`, so
  `GlobalExceptionHandler` returns the raw key to the client. The missing
  `prescription.sign.ceremony.required` is the house norm, not a #16 regression.
  The portal, by contrast, is clean: 6755 keys Ã— 3 locales, zero drift.

### Promotion â€” 2026-08-21

`develop dfc01f9e` â†’ `uat 313b3e82` â†’ `main 4952824c`, carrying #448â€“#460.

Verified **before** promoting, not after: V115â€“V121 all registered in
`changelog.xml`, `MigrationRegistrationTest` green, and `LiquibaseSchemaIT`
applying the full changelog to a real `postgres:16-alpine`.

### Post-reassessment fixes â€” 2026-08-22

Every reassessment finding with a **REOPENED** checkbox is closed, in two PRs:

- **PR #462 `fix/reassessment-p0-p1`** â€” all P0/P1 findings: critical read-back
  persists (REQUIRES_NEW) and is *required* to acknowledge or sign-silence a
  critical result; newborn `deliveryRecordId` got its first writer (delivery
  select + single-delivery preselect on the postpartum tab); EMPI nav hoisted out
  of the receptionist-only gate (NURSE/DOCTOR reachability specs); proxy
  appointments no longer throw (`getAppointmentsForVerifiedPatient`); proxy grant
  expiry input; education library staff-only (incl. MIDWIFE + RECEPTIONIST);
  completed handoffs readable via `?status=`; stale `roadmap.csv:25` corrected.
- **PR #463 `fix/reassessment-p2-security`** â€” #15/#16 closures above, plus the
  two cross-cutting security findings: `AdvanceDirectiveServiceImpl.create` now
  requires the patient registered at the caller's hospital (404 idiom), and
  `/lookup` is staff-only (was `isAuthenticated()` returning patient
  name/email/phone to any token-holder, including patients).

Promoted: `develop 0ef4e9ef` â†’ `uat 7d72a4a5` â†’ `main 4ce54e64`
(MigrationRegistrationTest + LiquibaseSchemaIT verified on develop first).

**SonarCloud is green again (2026-08-22).** `SONAR_TOKEN` was regenerated and
stored as a repo secret; the `Build and analyze` job on develop (run 32545107632)
completed **success** â€” first green Sonar since May. Expect a backlog of real
findings on the next few analyses rather than a clean pass. âš  The token was
pasted in a chat transcript during rotation â€” revoke it in SonarCloud (My
Account â†’ Security), issue a fresh one, and update the secret.

The second adversarial re-verification of the seven #462 fix claims (13 agents,
verify â†’ refute â†’ coverage-critic) completed 2026-08-22: **five DONE and
challenge-survived** (newborn-delivery link, EMPI nav, proxy appointments, grant
expiry, education gates) and **two PARTIAL** â€” critical read-back evidence was
persisted but rendered nowhere, with the read-back button shown to lab roles the
endpoint 403s and hidden from the admins it authorizes; and the completed-handoffs
`?status=` filter had zero portal callers. Both closed by **PR #468
`fix/p0-p1-last-mile`** (read-back evidence + mismatch panels, `canReadBack`
role gate, Pending/Completed handoff toggle with completion metadata), plus a
challenger-found stale-response race in the postpartum delivery loader.
With PR #468 merged, **P0/P1 are done end-to-end**.

The P2 remainder landed the same day, one PR each, all gates green incl. Sonar:
**PR #464** outbox observability (#17), **PR #465** on-call + advance-directive
portal surfaces (#13), **PR #466** drug-KB admin UI (#14), **PR #467** slot
population (#11) â€” evidence recorded on the items above. Promoted to uat/main
2026-08-22 (second sync of the day; MigrationRegistrationTest +
LiquibaseSchemaIT verified green on develop `b1e26153` first).

## P3 â€” Broader parity, pick by demand

With P0â€“P2 closed end-to-end (promoted 2026-08-22), this tier is the working
list. All P3 items are now closed: the final batch (22, 24, 25) shipped
2026-08-22 as the stacked PRs #476 â†’ #477 â†’ #478 (V128â€“V130).

- [x] 18. Growth charts (needs a height column on vitals) + flowsheets/I&O grids â€” âœ… DONE 2026-08-22, two PRs. **PR #469** (V122): `height_cm` + `head_circumference_cm` on the vitals bundle, wired through all four write paths incl. the triage form's `heightCm` (accepted and silently DISCARDED since it shipped â€” first reader); FHIR LOINC 8302-2/9843-4; weight floor 1.0â†’0.2 kg (NICU); `GET /patients/{id}/growth-chart` (ageDays server-side; birth-weight seed from single-infant deliveries only, hospital-scoped) + pediatric-only Growth tab (inline-SVG trajectory, months/years axis). âš  WHO percentile curves DELIBERATELY deferred: LMS reference tables must be imported from a verified source with clinical sign-off (the V120 seed precedent) â€” never fabricated. Also fixed en passant: the patient-detail vitals tab rendered NO metric in production (portal interface invented field names the wire never carried; specs mocked the wrong shape and stayed green) â€” `VitalSignService` now mirrors the response DTO field-for-field. **PR #470** (V123, was stacked on #469): `clinical.intake_output_entries`, the first NUMERIC I&O surface (the old INTAKE_OUTPUT was a free-text task category with no volumes); route enum carries its category so intake/output mismatch is unrepresentable; `POST`/`GET /patients/{id}/intake-output` with server-computed window totals + balance (default 24 h); I&O patient-detail tab, modal-per-timepoint (labor/postpartum pattern). Deferred: per-shift totals (no shift-boundary concept exists anywhere), consuming the still-dead `RECORD_INTAKE_OUTPUT` catalog permission (role-gates kept for consistency â€” permission-model decision flagged, not made), entry amendment/retraction.
- [x] 19. Microbiology (cultures, susceptibilities) â€” âœ… DONE 2026-08-22 (**PR #472**, V124: `lab.micro_culture_results` / `micro_isolates` / `micro_susceptibilities`, real FKs into lab_orders/lab_specimens). Culture report on a lab order with PRELIMINARYâ†’FINALâ†’CORRECTED lifecycle (ImagingReportStatus naming): finalize requires a growth result, GROWTH requires â‰¥1 isolate, post-FINAL mutations demand a correction reason and stamp CORRECTED permanently. S/I/R susceptibility rows per isolate (duplicate antibiotic per isolate unrepresentable). Finalized GROWTH notifies the ordering provider best-effort â€” non-numeric "Positive" values are invisible to the numeric critical chain. New `/micro-cultures` root deliberately NOT under `/lab-orders/**` (that POST matcher 403s all lab roles first-match â€” live defect on transition/specimen endpoints, documented not fixed); 404-not-403 on reads AND writes (the lab-results acknowledge/read-back cross-tenant hole was NOT copied). Portal: `/microbiology` workbench (first caller of every endpoint) + patient-detail Micro tab (roles mirror controller; PHARMACIST included for stewardship); MICRO i18n 93 keys Ã—3. âš  Deferred: micro HL7 ingest (its prerequisite â€” the ORU parser reading only the FIRST OBX/OBR and ACKing AA while dropping the rest â€” was FIXED 2026-08-23 in the V131 multi-OBX PR; the micro-specific ingest mapping itself remains open), FHIR DiagnosticReport (none exists anywhere), organism/antibiotic coded vocabularies.
- [x] 20. Note co-sign workflow (student/resident attestation) â€” âœ… DONE 2026-08-22 (**PR #473**, V125, was stacked on #472; GitHub did not retarget after #472 merged so the merge landed on the feature branch â€” carried into develop by merge `a56c0bc0`). EncounterNote signature was fully client-asserted (applySignature copied signedAt/signedByName from the request; the form stamped a browser time and promised a lock that didn't exist). Now: `POST /encounters/{id}/notes/sign` (author-only 403, server identity, SHA-256 digest, re-sign refused) + `/notes/cosign` (DOCTOR; requires declared requiresCosign + signed note; self-cosign refused; co-signer staff resolved AT THE NOTE'S HOSPITAL â€” the prescription-cosign anywhere-lookup gap fixed rather than copied). Signed note LOCKS the upsert (incl. pre-V125 asserted rows); client-asserted signature refused loudly naming the endpoint; requiresCosign set-only; addendum signedAt server-stamped. Pending co-signs feed the Clinical Inbox `DOCUMENT_TO_SIGN` category (existing SIGN routing = zero new queue UI), minus the viewer's own. `signature_value IS NULL` on a signed row = "asserted pre-V125, unverifiable" (V118 stance, no backfill). Portal: form's free-text Signer fieldset â†’ set-only requires-cosign checkbox; sign/cosign buttons + evidence on the encounter panel; chart-review co-sign pill. âš  Deferred: STUDENT/RESIDENT roles (none exist â€” role-model decision, the NP-unseeded precedent), staff-to-staff supervision relation (queue is hospital-wide role-based like DischargeApproval), NursingNote co-sign, AuditEventLog integration (EncounterNoteHistory NOTE_SIGNED/NOTE_COSIGNED rows are the audit substrate).
- [x] 21. Registration extras: patient photo capture, consent-to-treat e-sign at check-in, guarantor accounts â€” âœ… DONE 2026-08-22 (**PR #474**, V126: photo columns on clinical.patients + `patient_treatment_consents` + `patient_guarantors`, real FKs). Photo binaries live OUTSIDE the upload tree and stream only through authenticated `GET /patients/{id}/photo` â€” because `GET /uploads/**` is permitAll and serves the whole upload dir statically (âš  existing profile images + patient documents are downloadable UNAUTHENTICATED with semi-guessable names â€” flagged, separate security decision, NOT fixed here). LIVE BUG FIXED: pre-check-in `consentAcknowledged` was REQUIRED by the portal form and silently DISCARDED by the backend â€” now persisted, idempotent per appointment. Consent is a RECORD, not a gate (blocking check-in/walk-ins on missing consent = open clinical decision); revoke-never-delete + SHA-256 digest on ELECTRONIC captures; recorded from check-in dialog (best-effort, never blocks the desk), pre-check-in, and manual endpoints. Guarantors: deactivate-never-delete, one primary per patient+hospital (invoice linkage deferred). Portal: photo component (authenticated blob fetch â€” `<img src>` carries no bearer token; file upload + webcam frame-grab), check-in consent step, coverage-tab guarantor+consent panels; +58 i18n keys Ã—3. Guarantor PUT deliberately omits SUPER_ADMIN (the `PUT /patients/**` chain matcher hard-denies it). Sonar round: `PhotoPayload` recordâ†’class (S6218) + coverage top-up.
- [x] 22. Recall lists + waitlist auto-offer (depends on #11) â€” âœ… DONE 2026-08-22 (**PR #476**, V128), built on the same-day decision (user): **the Appointment owns the time**. Slot booking: `POST /slots/{id}/book` creates a normal Appointment (mandatory-assignment refusal per the AppointmentServiceImpl contract, referral-recipe builder) and stamps the slot BOOKED + appointment_id â€” first writer of the dead column and `SlotStatus.BOOKED`; new `@Version` column turns the double-book race into "That slot was just taken" (saveAndFlush INSIDE the tx so the rollback takes the appointment insert with it); free-on-cancel wired into BOTH cancel paths (confirmOrCancelAppointment CANCELLED/RESCHEDULED + patient-portal cancelMyAppointment); a freed slot whose time already passed re-enters as BLOCKED, never OPEN (searchOpen would hide it but the rota must read honestly). Waitlist offers grew teeth: offer now takes a CONCRETE slot (picker = searchOpen filtered by the entry's dept/provider/date window), HOLDs it for the offer window (default 48 h, capped at slot start â€” a stale accept must not book the past), stamps offered_slot_id/offer_expires_at and notifies the patient via new `PatientOutreachNotifier` (AppointmentReminderService channel contract: in-app needs portal account, SMS only over `deliversRealSms()` â€” mock transport logs bodies, never PHI â€” both honouring APPOINTMENT_REMINDER preferences, 320-char cap); desk accept releases-the-hold-then-books and closes the entry, decline frees + rewaits, and a reconcile sweep returns lapsed offers to WAITING (SlotHoldReclaimScheduler already frees the slot side; nothing flipped the entry). No inbound SMS reply channel exists â†’ v1 is offer + expiry + desk confirm, by design. Recalls: `scheduling.patient_recalls` (+ named FKs, partial idx_recall_due) + `/recalls` endpoints (close/cancel-never-delete; link-appointmentâ†’SCHEDULED with same-patient guard; CLASS-level @PreAuthorize â€” /recalls rides anyRequest().authenticated() so a forgotten method annotation fails OPEN incl. ROLE_PATIENT) + RecallReminderService sweep (V112 exactly-once notifiedAt stamp â€” stamped even when every channel skipped, so it converges; no clinical reason in the SMS body) + reception-cockpit Recalls tab (overdue flags, manual add, status filters). LIVE BUG FIXED: checkout's FollowUpAppointmentRequest (reason/preferredDate/notes) was REQUIRED by the AVS flow since MVP 6 and silently DISCARDED at EncounterServiceImpl â€” now feeds a CHECKOUT-source recall (best-effort try/catch, never fails the checkout â€” the referral-appointment precedent). +40 i18n keys Ã—3. âš  Deferred: patient self-service accept/decline (needs an inbound reply channel), automatic offer matching (v1 is desk-driven; the sweep only reconciles), recallâ†’booking one-click shortcut (book + link-appointment are two calls today).
- [x] 23. Downtime/read-only continuity mode; wristband & label printing â€” âœ… DONE 2026-08-22 (**PR #475**, V127, was stacked on #474; the base branch was not deleted before merging so GitHub again did not retarget â€” carried into develop by merge `20ea151c`; NEXT TIME: delete the base branch immediately after merging the bottom PR). Downtime: `platform.platform_downtime_state` singleton (V80 pattern, seeded, fail-open) + `ReadOnlyModeFilter` blocking POST/PUT/PATCH/DELETE with 503 + `X-Readonly-Mode` discriminator; deliberately HTTP-layer, NOT DB-level read-only (login writes lastLoginAt; the audit logger swallows failures â€” DB-level would break auth and silently drop the compliance trail); allowlist is /api-PREFIXED (servlet filters see the context path â€” pinned by test) and keeps auth/telemetry/the toggle open. Registered via FilterRegistrationBean in a @Configuration, NOT @Component â€” a Filter @Component with a service dependency breaks every @WebMvcTest slice (found on the first full-suite run). Portal: persistent non-dismissible shell banner (60s poll â€” survives login, unlike the STOMP broadcast), error interceptor insta-marks the banner on a readonly 503, offline-dispense interceptor now REFUSES to queue X-Readonly-Mode 503s (bare 503 would silently queue pharmacy dispenses for doomed replay), super-admin Emergency page toggle card. Printing: `WristbandPdfService` (pdfbox+zxing already on classpath â€” zero new deps); wristband QR = BARE patient UUID (FiveRightsVerificationService does UUID.fromString on the raw scan â€” pinned by test; MRN human-readable only); specimen label QR = `barcode_value` ("LAB-"+accession) â€” that column's first reader since V27. Print buttons on patient-detail header + lab specimen table. âš  Deferred: downtime packet PDF (census/MAR aggregation), PlatformReleaseWindow.freeze_changes enforcement (still decorative), scan-to-receive lookup endpoints. Sonar round: volatileâ†’AtomicReference (S3077).
- [x] 24. FHIR bulk `$export` completion; FHIR enable-runbook â€” âœ… DONE 2026-08-22 (**PR #477**, V129, stacked on #476). The foundation pass queued jobs into a ConcurrentHashMap that nothing ever ran: statuses IN_PROGRESS/COMPLETED/FAILED were unreachable, the poll endpoint returned 202 forever without reading job state, and a restart forgot every job. Now: `platform.fhir_bulk_export_jobs` + `fhir_bulk_export_files` (V129, platform-schema infra precedent) + `FhirBulkExportRunner` â€” a `@Scheduled` sweep (house pattern; deliberately NOT `@Async`, which would require `@EnableAsync` and silently activate the codebase's one dormant `@Async` method) claiming QUEUED jobs via atomic conditional UPDATE (safe without ShedLock), streaming NDJSON write-as-you-page through the same five hospital-scoped queries + FHIR mappers `$everything` uses, one file per resource type, empty types leaving neither files nor manifest rows. Output on LOCAL DISK under `app.fhir.operations.bulk-export.storage-dir` â€” a SIBLING of the upload tree (V126 photo precedent), never under permitAll `/uploads/**`; no S3 client exists on the classpath, so S3 stays deferred honestly instead of implied. Poll endpoint finally has all spec branches: 202+X-Progress (real N/M patient counts), **200+manifest** (`transactionTime`/`request`/`requiresAccessToken:true`/`output[]`), 500+OperationOutcome on FAILED, 404 for cancelled (row KEPT â€” deactivate-never-delete â€” but polls 404 per the spec's post-DELETE contract), plus the authenticated download endpoint (file name resolved from the DB row, never raw client input). Kickoff hardened: requires an active hospital (the null-tenant dead-job hole closed with a 400), rejects unsupported `_type` and `_outputFormat` at kickoff (400 â€” silent dropping would fake completeness), and **requires SUPER_ADMIN/HOSPITAL_ADMIN** (mass PHI extract; `/fhir/**` has no role gate of its own â€” checked in the service; the status controller mirrors it class-level, since `/fhir-bulk-status/**` otherwise rode `anyRequest().authenticated()` down to ROLE_PATIENT). Flag-off flipped 405â†’**501** exactly as the foundation pass documented it would ("ships with the async runner"); ITs updated. Cancel mid-run aborts at the next patient page and discards partial output; failure marks FAILED + message + cleanup, no auto-retry. docs/fhir-bulk.md rewritten with the **enable runbook** (env-var flags + restart, NOT DB flags; storage-dir rules; role requirements); stale "V103 in the next free slot" and fhir.md's "not yet" fixed. âš  Deferred: Group-level $export (no Group resource), canonical poll-URL mounting under /api/fhir/*, S3 target, retry/DLQ, output retention sweep.
- [x] 25. Analytics: report builder / scheduled reports; NEWS2/MEWS early-warning scores â€” âœ… DONE 2026-08-22 (**PR #478**, V130, stacked on #477). **25a Scheduled reports**: no report concept existed. `platform.report_definitions` (per-hospital config, Dhis2FacilityConfig shape) + `report_runs` with **UNIQUE (definition, period_token)** â€” the run row is inserted-and-flushed as GENERATING BEFORE generation, so the constraint IS the claim and two sweep instances (no ShedLock) can never email one period twice (deliberately NOT the check-then-act reminder-stamp idiom; deliberately no outer tx so the claim commits before the slow work). Two canned types v1 (ENCOUNTER_ACTIVITY, APPOINTMENT_ACTIVITY), **AGGREGATE-ONLY by design** â€” counts per day, never patient rows, because the delivery channel is an email attachment and email must not carry PHI (the recall-SMS stance applied to the second untrusted channel). commons-csv (on classpath since ever, first use) + EmailService.sendWithAttachment; hourly sweep emits the prior CLOSED period (DAILY yyyy-MM-dd / WEEKLY ISO yyyy-Www / MONTHLY yyyyMM, DHIS token idiom); manual run-now may RETRY a FAILED period (row reuse) but REFUSES a duplicate of a SUCCEEDED one; unparseable token = refusal not guess. `/reports` controller class-level @PreAuthorize(HOSPITAL_ADMIN, SUPER_ADMIN) â€” no SecurityConfig matcher, would fail OPEN â€” + `/reports` portal page (first caller of every endpoint: create modal, run history, run-now, stop/resume) + nav. **25b NEWS2**: patient_vital_signs had 5 of 7 parameters â€” no supplemental-oxygen flag, no consciousness. V130 adds `on_oxygen` + `consciousness_level` (ACVPU incl. NEW_CONFUSION), wired through ALL clinical write paths (vitals mapper, nurse capture, triage DTO+builder â€” the item-18 heightCm lesson applied preemptively) and portal capture (triage form + nurse-station dialog: ACVPU select + Oâ‚‚ checkbox). `NewsScoreCalculator` (RCP 2017 tables, boundary-pinned tests): **partial scores are explicit, never silent** â€” missing parameters are NAMED and flagged incomplete ("the true score can only be equal or higher"), because silent partial under-scores exactly the deteriorating patients the score exists to catch, while refusing to score would hide what IS known. Score computed on READ (mapper â†’ response DTO), never stored â€” no staleness. Write paths auto-flag `clinicallySignificant` at NEWS2 â‰¥5 (the aggregate catches multi-parameter deterioration the legacy per-vital thresholds miss). `NewsScoreProtocolRule` BPA card (V130-seeded NEWS2_EWS protocol row â€” a missing row would silently no-op the rule) fires at MEDIUM/any-single-3, WARNING only (BPA contract forbids CRITICAL), **excludes PATIENT_REPORTED home readings**; patient-detail vitals cards get a band-coloured NEWS2 chip with an explicit Incomplete marker. âš  Deferred: SpOâ‚‚ scale 2 (needs a per-patient hypercapnic care-plan flag that doesn't exist), tiered escalation of NEWSâ‰¥7 through the CriticalValueNotificationService chain (its stamps/rounds live on lab_results â€” a vitals-side escalation ledger is its own migration; v1 surfaces via significant-flag worklists + BPA card), custom report query builder (v1 is canned types), report output download endpoint (email is the delivery channel; no CSV is stored).

*Source audit + full evidence: artifact above. Related work already landed: PR #429 (cross-hospital
link-at-registration), PR #430 (phone-first registration + IKODDI SMS OTP).*

---

# Role-Base Consistency Audit â€” 2026-08-23

Source: 14-agent adversarially-verified audit (workflow `wf_d102eb4a`) run after
the ACCOUNTANT fix (PR #485) â€” every role checked for the same defect classes:
dead nav (visible entry whose route guard 403s), guaranteed-403 dashboard HTTP
calls, matcherâ†”annotation drift, unreachable shipped features. All `broken`
findings were CONFIRMED with file:line evidence on both sides. Verdicts:
clean = RECEPTIONIST, PATIENT Â· degraded = SUPER_ADMIN, HOSPITAL_ADMIN, DOCTOR,
NURSE, LAB_SCIENTIST, LAB_DIRECTOR, QUALITY_MANAGER, STAFF Â· **broken** =
ADMIN, PHYSICIAN, SURGEON, MIDWIFE, LAB_TECHNICIAN, LAB_MANAGER, RADIOLOGIST,
PHARMACIST, PHARMACY_VERIFIER, CLAIMS_REVIEWER, ANESTHESIOLOGIST,
PHYSIOTHERAPIST.

## A. Portal mechanical consistency (one PR, no product decisions) â€” PRIORITY 1

- [x] A1. Guard-mirroring `roles` lists on every permission-only nav item
  (Appointments, Encounters, Admissions, Prescriptions, Consultations,
  Treatment Plans, Referrals, Imaging, Laboratory, Lab Results, Audit Logs) â€”
  generalizes the PR #485 Patients/Billing pattern; kills every dead sidebar
  entry for PHYSICIAN/SURGEON (9 each), RADIOLOGIST (3), ANESTHESIOLOGIST (5),
  PHYSIOTHERAPIST (3), PHARMACY_VERIFIER (1), LAB_DIRECTOR/QUALITY_MANAGER
  (audit-logs) without changing anyone's access.
- [x] A2. Gate the Messages nav item on the backend chat role set (today's
  CHAT_ROLES) â€” 8 staff roles currently open a chat page whose every API call
  403s. (Widening chat itself is decision D4.)
- [x] A3. `canAccessRoute('/appointments')` gate on the dashboard appointments
  fetch (mirror of the PR #485 recent-patients fix) â€” removes the guaranteed
  403 fired on every load for RADIOLOGIST, ANESTHESIOLOGIST, PHYSIOTHERAPIST,
  PHYSICIAN, SURGEON.
- [x] A4. Filter dashboard workflow tiles through `canAccessRoute` (lab view's
  Encounters tile, pharmacist/radiologist Patients+Encounters tiles) and fix
  the pharmacist tiles' stale routes (Dispense â†’ /pharmacy/dispensing,
  Interactions â†’ /pharmacy/drug-interactions, Inventory â†’ /pharmacy/inventory;
  Reports tile removed â€” no page exists).
- [x] A5. Route-guard additions where the BACKEND already admits the role (the
  guard is the only broken layer): /prescriptions + /imaging +
  /treatment-plans + /referrals for ROLE_MIDWIFE; /appointments for ROLE_STAFF;
  /staff for ROLE_QUALITY_MANAGER; /patients (guard + nav mirror) for
  ROLE_LAB_TECHNICIAN. Also drop 'Create Prescriptions' from the midwife static
  map (POST /prescriptions excludes midwife â€” avoid trading dead nav for a
  dead button).
- [x] A6. LAB_TECHNICIAN lands on the lab view: `isLabScientist` includes
  ROLE_LAB_TECHNICIAN (dashboard.ts one-liner; spec drove the flag by hand and
  masked it). LAB_MANAGER gets a flag + lands on the lab view + its own label.
- [x] A7. Missing nav for shipped features: eMAR (roles mirror /emar guard â€”
  the bedside five-rights loop is URL-only today), Pharmacy Claims + Checkout +
  MTM Review (unlocks CLAIMS_REVIEWER's entire purpose), Dispensing + Stock
  Routing for PHARMACY_VERIFIER, super-admin Integration Messages + Cost/
  Chargeback console entries, Scheduling for LAB_SCIENTIST ('View Staff
  Schedules' grant), Imaging for DOCTOR + NURSE ('View Imaging Studies' grant).
- [x] A8. Role labels instead of generic "Staff": LAB_TECHNICIAN, LAB_MANAGER,
  PHARMACY_VERIFIER, CLAIMS_REVIEWER, ANESTHESIOLOGIST, PHYSIOTHERAPIST
  (EN/FR/ES). Remove the duplicate patient "Documents" nav entry.

## B. Backend matcher/annotation alignments (one PR, PR #483 class) â€” PRIORITY 2

- [x] B1. Narrow `GET /staff/scheduling/**` matcher above `/staff/**` carrying
  StaffSchedulingController's role union (STAFF, PHARMACIST, RADIOLOGIST are
  stranded by first-match-wins today).
- [x] B2. DepartmentController GET annotations aligned with the /departments
  matcher's role list (lab roles admitted by the matcher 403 at the
  annotation â€” LAB_MANAGER's Departments page is fully dead).
- [x] B3. `GET /staff/{id}/active` widened to the same read roles as GET /staff
  (staff detail is a dead click for every non-admin role).
- [x] B4. POST /me/alerts/{id}/acknowledge admits NURSE + MIDWIFE (they receive
  actionRequired alerts; the nurse view renders the Ack button for them and it
  silently 403s) + error toast on failure.

## C. Decisions required (blocked on user) â€” PRIORITY 3

- [x] C1. RESOLVED (real-world): ADMIN = back-office ops. ROLE_ADMIN contract: the role is seeded and real but has zero
  permissions in both maps, its /admin landing fires a SUPER_ADMIN-only
  endpoint, and SecurityConfig has no ADMIN matcher anywhere. Define what an
  ADMIN operates (or retire the role).
- [x] C2. RESOLVED (real-world): doctor-equivalent via authority expansion. PHYSICIAN / SURGEON role model: treat as DOCTOR everywhere (shared
  DOCTOR_LIKE_ROLES constant across guards, nav, matchers, annotations) or
  retire/alias to ROLE_DOCTOR at assignment time.
- [x] C3. RESOLVED (real-world): chat open to all authenticated users. Chat scope: open CHAT_ROLES + matcher to all staff roles (pharmacist,
  radiologist, physician, surgeon, anesthesiologist, physiotherapist,
  verifier, claims reviewer) or keep the current list (A2 hides the nav
  either way).
- [x] C4. RESOLVED (real-world): physiotherapist admitted end-to-end. PHYSIOTHERAPIST treatment plans: its core duty is rejected by the
  guard AND every backend endpoint while both permission maps grant it â€”
  admit the role end-to-end or strip the grant.
- [x] C5. RESOLVED (real-world): nurse station is clinical-only, grant removed. Nurse Station for HOSPITAL_ADMIN: nav+guard admit, /nurse/** matcher
  rejects â€” read-only oversight (add matcher roles) or drop the permission.
- [x] C6. RESOLVED (real-world): lab leadership reads audit trail; controller gained its FIRST @PreAuthorize. Audit-log access for LAB_DIRECTOR / QUALITY_MANAGER: guard rejects,
  static maps grant â€” widen the guard + add real @PreAuthorize to
  AuditEventLogController, or remove the grant (A1 hides the entry meanwhile).
- [x] C7. RESOLVED (real-world): ROLE_STAFF (+PHARMACY_VERIFIER, CLAIMS_REVIEWER) seeded. ROLE_STAFF: not seeded, no backend defaults â€” seed it or document as
  inheritance-only pseudo-role. Its lab-order read grant is portal-unreachable.

## D. Follow-ups (after Aâ€“C)

- [x] D1. Fallback-view work cards: dispense queue for PHARMACY_VERIFIER,
  claims list for CLAIMS_REVIEWER. DONE 2026-08-23 (**PR #496**). Both
  endpoints already admitted the role (DispenseController work-queue lists
  PHARMACY_VERIFIER, PharmacyClaimController's CLAIMS_ROLES lists
  CLAIMS_REVIEWER) - the roles simply had a sidebar entry and nothing to start
  from on the dashboard. Counts read with size=1 so a total costs one row, not
  a page of rows nothing renders.
- [x] D2. Pharmacist / radiologist / lab stat strips. DONE 2026-08-23
  (**PR #496**). NINE hardcoded em-dashes across the three views; seven now
  carry real numbers and TWO CARDS WERE REMOVED rather than left as permanent
  placeholders - DISPENSED_TODAY and REPORTED_TODAY have no data source (no
  endpoint returns dispenses for today, and the imaging order projection
  carries no report timestamp). A dash that can never fill is a claim the
  product makes and cannot keep; deleting it is the honest fix, and the
  numbers can come back with the endpoints that would feed them.
  Lab strip needed a backend change: /dashboard/lab-ops/summary excluded
  LAB_SCIENTIST and LAB_TECHNICIAN - the exact roles the lab VIEW is built
  for - so the only summary endpoint available to that view 403'd its own
  audience. Widened (aggregate counts for the caller's hospital, no PHI).
  Radiologist counts are derived client-side from the hospital-wide imaging
  order list: pending = ORDERED+SCHEDULED, awaiting-report = COMPLETED (the
  gap before RESULTS_AVAILABLE). No imaging dashboard summary endpoint exists
  and two honest counts beat three invented ones.
- [x] D3. `findRouteRecursive` cannot resolve nested paths, so canAccessRoute
  passes stale nested links (the dead PHYSICIAN 'Register Patient' hero
  action) â€” walk path segments/children. DONE 2026-08-23 (**PR #489**).
  Replaced with `collectRouteRoles`, which consumes path SEGMENTS and handles
  all three shapes the table uses: multi-segment entries declared in one route
  ('pharmacy/dispensing'), empty-path wrappers that consume none, and ':param'
  segments. It returns the `data.roles` of EVERY route on the matched chain,
  not just the leaf - Angular activates a child only after each ancestor guard
  passes, so `/patients/new` inherits the `/patients` gate. An unresolvable
  route is now reported INACCESSIBLE rather than open: a tile pointing at a
  route the table cannot match is a dead click, and the old permissive default
  is exactly what let stale links through. Specs now run against the REAL route
  table (a stub config proved nothing), plus a guard test asserting every route
  literal the dashboard links to still resolves - so a renamed route fails
  loudly here instead of silently emptying a role's dashboard.

- [x] D4. Reconcile DashboardConfigService per-role defaults with SecurityConfig
  matchers (roles granted 'View Lab'/'View Patient Records' the matchers 403).
  DONE 2026-08-23 (**PR #489**), resolved real-world: where the product backs
  the claim, fix the enforcement; where it does not, drop the claim.
  * FIXED (real breakage): the shared `<app-patient-picker>` lives under
    `/patients/**`, and RADIOLOGIST (/imaging) + PHYSIOTHERAPIST
    (/treatment-plans) reach those pages through their route guards while
    `/patients/search` + `/patients/lookup` rejected them - a dead search box on
    two shipped pages. Both now admitted at the matcher and in a new
    PATIENT_PICKER_ROLES constant, joining PHARMACIST who was already there for
    exactly this reason. The physiotherapist case means audit decision C4 had
    admitted the role to treatment plans without the picker it needs.
  * DROPPED (false claim): 'View Patient Records' for RADIOLOGIST,
    ANESTHESIOLOGIST and PHYSIOTHERAPIST in BOTH permission maps, plus
    'Update Patient Records' for the latter two. The /patients page is not
    wired for these roles - its vitals, encounters, appointments and
    record-sharing panels each 403 - so admitting them to the chart would have
    traded one 403 for four. Mirrors the ACCOUNTANT / BILLING_SPECIALIST
    precedent. Giving them the chart properly is D7.
  * The four patient-read annotations are folded into PATIENT_READ_ROLES /
    PATIENT_PICKER_ROLES (S1192); list and detail had drifted into two
    hand-maintained copies of one set. A new drift guard pins both, and pins
    that picker-only roles do NOT get the chart.
  DEFERRED, deliberately: lab read (D5), imaging read (D6), chart access (D7).
- [x] D5. Lab read for RADIOLOGIST + ANESTHESIOLOGIST.
  DONE 2026-08-23 (**PR #495**), resolved real-world: they read labs from the
  PATIENT'S RECORD, not from /lab. The open question was whether read-only
  clinicians belong in an order-entry workbench; the answer is no. /lab is the
  queue the lab team works, and a radiologist checking renal function before
  contrast opens the patient, not the lab's worklist. Chart Review already
  carries a RESULTS section fed by the same LabResult queries, hospital-scoped
  with no per-endpoint role gate - so the fix was ChartReviewController's role
  list, not the ~7 LabOrder/LabResult annotations D4 feared. The /lab and
  /lab-results guards are deliberately unchanged.
- [x] D6. Imaging read for ANESTHESIOLOGIST.
  DONE 2026-08-23 (**PR #495**), same resolution and same one-line surface:
  Chart Review's IMAGING section. ImagingOrderController and the /imaging
  route guard are deliberately unchanged - /imaging is the radiology
  worklist, not a chart view.

  D5+D6 also exposed a LOOSE END IN D7: widening the five backend reads was
  necessary but not sufficient, because the chart TAB gates use a different
  vocabulary. Two of them gated a READ tab on a WRITE permission -
  canViewVitals on 'Update Vital Signs' and canViewEncounters on 'Create
  Encounters' - which is the exact trap canViewGrowth's own comment documents.
  So D7 widened the vitals endpoints while the vitals TAB stayed hidden from
  every read-only role. Both now mirror their controller's read list
  (VITALS_VIEW_ROLES / ENCOUNTER_VIEW_ROLES in chart-access.ts), and Chart
  Review got its own CHART_REVIEW_VIEW_ROLES because its backend list is
  broader than the encounters one - sharing a flag hid that the lab and
  pharmacy roles read the record without being able to open encounters.
  LESSON: when widening a backend read, grep the PORTAL gate too; a role list
  and a permission string are different vocabularies and drift silently.
- [x] D7. Patient chart for the treating clinicians who are NOT on the care
  team's core loop: RADIOLOGIST, ANESTHESIOLOGIST, PHYSIOTHERAPIST.
  DONE 2026-08-23 (**PR #492**), resolved real-world: in a real hospital all
  three read the chart, so the product now lets them.
  The reason D4 refused to do it in one line: the chart page is not one
  endpoint. Opening it fans out to FIVE independently guarded reads - the
  patient, vitals, encounters, appointments, and the caller's hospital scope
  (/me/hospital, which every authenticated page resolves). Admitting the route
  alone would have moved the 403 from the route to four empty panels, which is
  worse because the page then LOOKS available. All five moved together.
  Read-only, deliberately: recording vitals, opening encounters and booking
  appointments stay with the treating team. Two of those writes were sharing a
  role literal with a read endpoint, so widening the read would have silently
  handed them the write - each now carries its own named constant
  (ENCOUNTER_CREATE_ROLES, APPOINTMENT_BOOK_ROLES) and a test asserts the
  separation holds. `ConsultingClinicianChartAccessTest` pins all five layers
  as a set so a future change cannot widen one and forget the rest.
  'View Patient Records' is restored in both permission maps - D4 had removed
  it precisely because the grant was a promise the panels could not keep.

---

# Epic Parity Tier 2 — 2026-08-24

> Successor to the **Epic Parity Gap Tasklist — 2026-08-20** (items 1–25, all closed
> and promoted). Source audit: <https://claude.ai/code/artifact/a2d071f3-8b46-49a6-b2f1-10ad85ae87f2>
> — but that artifact is now **stale as a document**, so every item below was
> re-verified by search against `develop @ 30f07e8f` rather than taken from it.
> One item = one PR into develop unless noted. Next free migration: **V139**
> (V132–V138 consumed by items 26, 27, 28, 29, 32, 30 and 34 in that order).
> **Never stack PRs**: branch every one off develop and pre-allocate the
> migration number. Four strands were lost to stacking; #509 had to be
> re-cut as #512. And after ANY merge into a branch carrying a migration or
> i18n, diff registered-vs-disk changesets and count keys per locale by hand
> — `changelog.xml` and `assets/i18n/*.json` are pure append points, so git
> resolves a collision as EITHER/OR and a clean auto-merge is not proof.

**What the ledger's own "if the goal is closing the gaps that matter" top-8 became:**
all eight shipped — synthetic surfaces (#431/#432), bed decision (#433),
L&D (#437), turn-on-what's-built (#438/#439/#457), slot inventory (#459/#467),
critical values (#434/#451/#462), web cancel/reschedule + proxy (#440),
patient education (#441). Since then PRs #472 microbiology, #473 note co-sign,
#474 registration extras, #475 downtime + printing, #476 recalls/waitlist,
#477 bulk export and #478 report builder + NEWS2 closed most of what the
ledger listed as absent. **Anything the artifact still shows red should be
checked against this list before it is believed.**

## E0 — A loop that cannot close (clinical truth)

- [x] 26. **Radiology reading room — imaging reports can never be created.**
  ✅ DONE 2026-08-24 (**PR #508** `feature/imaging-report-authoring`, V132).
  `POST /imaging/results` + `PUT /{id}` (content only) + `POST /{id}/sign`
  (the only path to FINAL: server identity, server clock, SHA-256 digest,
  re-sign refused, locks the report) + a study with a signed read accepting
  only ADDENDUM/CORRECTED/AMENDED. Signing promotes the order to
  RESULTS_AVAILABLE. The request DTO lost `signedByStaffId`, `signedAt`,
  `criticalResultAckByStaffId`, `criticalResultAcknowledgedAt`,
  `reportVersion`, `latestVersion` and `lockedForEditing` — all
  client-assertable before. FOUR defects fixed in the same surface:
  (1) `acknowledge-critical` could NEVER succeed (forwarded a status payload
  with no status → 400 every time; never touched the acknowledgement columns;
  took the clinician as a query param); (2) NO tenant guard anywhere — bare
  `findById` on every read and write, and `getReportsByHospital` trusted a
  path variable, so any authenticated caller could read or rewrite a foreign
  hospital's report by UUID (now 404-not-403, #483's stance); (3)
  `ResourceNotFoundException` was passed prose instead of a message key, so
  every 404 rendered as `[Missing translation] ...` (#490's defect class);
  (4) the mapper blind-copied `signedAt`/`criticalResultAcknowledgedAt` from
  the request, so an update omitting them NULLED a server-stamped signature.
  `updateReportStatus` is now administrative only (CANCELLED/ERROR, reason
  mandatory, signed reports refused) — FINAL there would have been #463's
  TRANSMITTED hole again. Permissions `CREATE_RADIOLOGY_REPORTS` /
  `SIGN_IMAGING_REPORTS` already existed in PermissionCatalog, granted to
  RADIOLOGY_OPERATIONS, never built against; class-level `@PreAuthorize`
  because there is no `/imaging/**` matcher. Portal: authoring modal, sign +
  digest chip, read-only once signed, 23 i18n keys ×3. Original finding:
  ⚠ NEW FINDING, not in the 2026-08-20 audit (which recorded only "no
  report-authoring UI"). The truth is worse: `ImagingReportService.createReport`
  and `updateReport` have **zero production callers**. The only references
  anywhere are the interface, `ImagingReportServiceImpl`, and
  `ImagingReportServiceImplTest`. `ImagingResultController` exposes reads,
  `PUT /{reportId}/status`, and `acknowledge-critical` — no create, no update.
  `ImagingReportUpsertRequestDTO` is referenced by nothing but its own mapper
  and those same files. So an imaging order is placed, the radiologist has no
  path to enter findings, and `/imaging`'s Results view is a worklist over rows
  that cannot exist. This is the built-but-unreachable defect class in its
  purest form and it breaks a whole clinical loop.
  Scope: `POST`/`PUT` endpoints (mirror the microbiology root-path decision —
  a `POST /imaging/**` matcher may 403 the radiology roles first-match, check
  before choosing the path), a radiologist authoring surface (technique /
  comparison / findings / impression), and the PRELIMINARY→FINAL→ADDENDUM
  lifecycle plus version demotion the impl **already implements** and nothing
  can reach. Attachments go through the authenticated document path (#482
  precedent), never `/uploads/**`.
- [x] 27. **Critical imaging findings have no escalation loop.**
  ✅ DONE 2026-08-25 (**PR #512** `feature/imaging-critical-escalation`, V133).
  Originally opened as #509 stacked on #508; it merged into the feature base
  AFTER #508 had already reached develop, so none of its content landed. #512
  is the re-target into develop. Fourth strand of its kind — stacking is now
  banned outright rather than mitigated.
  `ImagingCriticalNotificationService` + `ImagingCriticalEscalationScheduler`,
  modelled directly on the lab pair so the two behave identically when a
  clinician meets them. Notify-on-flag hooks into all three authoring paths
  (create / revise / sign), idempotent on `criticalNotifiedAt` so repeated
  saves raise exactly one first alert. The sweep **repeats** (no round cap)
  and **widens** to hospital admins from round 2 with the ordering provider
  staying on the list — both copied deliberately, because the lab loop only
  acquired them after the 2026-08-21 reassessment found a one-shot escalation
  that re-notified the same person and then went permanently silent. Manual
  trigger `POST /imaging/results/critical-escalation/run` (the lab twin).
  V133 gives imaging its OWN ledger columns — the lab stamps live on
  `lab.lab_results`, the same reason V130 deferred tiering vitals through
  that service. NO read-back column, deliberately: a read-back catches
  mis-transcription of a NUMBER relayed by phone, and an imaging impression
  is prose read in the chart — the radiology analogue ("communicated to Dr X
  at HH:MM") is already `criticalResultAcknowledgedBy`/`...At` from item 26.
  SMS carries a truncated impression, never full findings (the recall-SMS
  stance). Portal: the critical banner now shows who was called and how many
  rounds have fired. Original finding:
  `acknowledgeCriticalResult` exists; nothing notifies anyone that there is
  something to acknowledge. Lab has the full notify → read-back → timer →
  widen chain (V109/V116, `CriticalValueNotificationService`); imaging has the
  flag and the acknowledge button and nothing between them. Note the shape
  problem the NEWS2 deferral already hit: the escalation stamps/rounds live on
  `lab.lab_results`, so imaging needs its own ledger columns rather than a
  reused one. Depends on #26 (a report has to exist before a finding can).

## E1 — The specialty's own emergencies

The ledger's own verdict is that this is "a maternal-newborn EHR with
generalist modules". Both items below are the missing halves of workflows the
OB suite already models.

- [x] 28. **Blood bank / transfusion.**
  ✅ DONE 2026-08-25 (**PR #510** `feature/blood-bank-transfusion`, V134).
  Six tables, the type & screen → request → crossmatch → issue →
  administration → reaction chain, and `AboGroup.isCompatible` as the safety
  core with 43 tests covering all 16 ABO pairs in **both** directions —
  because the rule inverts between components: red cells carry antigens (O
  universal donor) while plasma carries antibodies (AB universal donor).
  ⚠️ **Platelet compatibility is a POLICY CHOICE awaiting a haematologist's
  sign-off** — the conservative reading (plasma-side ABO + Rh) is implemented;
  it is not a clinical fact and should be confirmed before go-live.
  Original finding: verified zero code: `Transfusion`,
  `BloodBank`, `CrossMatch` return nothing; `bloodProductsRequired` is one
  boolean on `ProcedureOrder` and that is the entire footprint. #437 shipped
  the partograph with PPH alerts — and postpartum haemorrhage is the leading
  cause of maternal death — so the product raises the alarm and then has
  nowhere to record the intervention. Scope v1: ABO/Rh + antibody screen on the
  patient record, transfusion request → crossmatch → unit issue →
  administration verified through the **existing** five-rights barcode service
  → transfusion-reaction report. Deliberately NOT donor recruitment or a donor
  inventory chain: that is a blood-bank LIS, not an EHR.
- [x] 29. **Death & mortality workflow.**
  ✅ DONE 2026-08-25 (**PR #511** `feature/death-mortality`, V135).
  `clinical.patients.deceased_at` (the flag every sweep reads) plus
  `clinical.death_records` (the certificate, one per patient). Recording a
  death cascades: closes admissions — the first-ever writer of
  `AdmissionStatus.DECEASED`, which had existed since V1 with no writer —
  closes encounters, cancels **future-only** appointments (a past one the
  patient attended is history), and closes recalls. The reminder and recall
  sweeps now exclude the deceased, which is what stops the SMS to the family.
  `isWhoMaternalDeath()` excludes LATE_MATERNAL both in Java and in the JPQL
  feeding DHIS2: 42 days to a year falls OUTSIDE the WHO definition, and
  counting it in would overstate the ratio the facility is judged on.
  Deferred: deceased banner on the chart, certificate PDF, DHIS2 export
  mapping. Original finding: verified zero code: no `dateOfDeath`,
  no `DeathRecord`, no deceased state anywhere. A patient who dies stays ACTIVE
  — open encounters, live appointments, and recall/reminder sweeps that will
  cheerfully SMS the family. It also blocks the maternal and perinatal
  mortality indicators the DHIS2 ADX export otherwise exists to report. Scope:
  death record (datetime, place, immediate + underlying cause ICD-10,
  certifier), a state transition that closes admissions/encounters/appointments
  and stops every outreach sweep, and maternal/perinatal death flags feeding the
  reporting tier.

## E2 — Inpatient logistics remainder (unblocked by #433)

- [x] 30. **In-app transfer orders (bed→bed, ward→ward).**
  ✅ DONE 2026-08-25 (**PR #515** `feature/transfer-orders`, V137;
  corrected by **PR #516**).
  `clinical.transfer_orders` + `/transfers` (request / complete / cancel /
  pending / per-admission history). **Two steps, because the person who
  orders a move is not the person who makes it**: `REQUESTED` holds the
  destination as `RESERVED` so the ward clerk cannot allocate it to somebody
  else in the interval — that hold is the entire reason the order is worth
  having rather than a log written afterwards. Two partial unique indexes
  (`WHERE status = 'REQUESTED'`) stop a bed being promised twice and stop one
  admission having two live orders. `from_bed_id`/`from_ward_id` are a
  **snapshot, not a join**: read back off the admission later they would show
  where the patient is NOW, so for a completed transfer "where did they come
  from" would answer itself with the destination. Isolation is **recorded,
  not prevented** — airborne (V136) into a non-isolation ward is refused
  unless overridden with a reason, because refusing outright pushes the
  decision outside the system where nothing records it. Every bed-status
  write still goes through `BedAssignmentService`, which gained `reserveBed`
  / `releaseReservation` and a `Set<BedStatus>` overload so the completing
  transfer can claim the bed it reserved while ordinary assignment still
  refuses a RESERVED one. Two defects found after merge and fixed in #516:
  (1) `.formatted` binds tighter than `+`, so it applied to the SECOND
  literal of a concatenated refusal and the clinician was told "bed %s is not
  in an isolation ward" — the test asserted on text from the first literal
  and missed it; (2) both `assignBed` overloads called each other through
  `this`, so the `@Transactional` proxy was bypassed on the delegating path
  (now a private `doAssign`). #516 also added the seven `BedAssignmentService`
  tests that should have existed with #515: `TransferServiceImplTest` mocks
  that class, so the reservation transitions had **no direct test at all** —
  including that cancelling a stale transfer must not evict a patient who has
  since been put in the destination. Original finding: verified zero code:
  `TransferOrder`, `transferPatient`, `InternalTransfer` all empty. Transfers
  exist ONLY as inbound HL7 A02. `BedAssignmentService` already owns the
  `Admission.bed` ↔ `Bed.status` invariant, so this is an orchestration +
  audit layer over an invariant that already holds — not new schema risk.
- [x] 31. **Bed board / census.**
  ✅ DONE 2026-08-25 (**PR #514** `feature/isolation-and-bed-board`, no
  migration).
  `GET /bed-board` → ward → room → bed with occupant, length of stay,
  expected discharge, attending, and the isolation flags from #32. Three
  queries joined in memory rather than one wide join, so a ward with no
  admissions still renders its empty beds. **The census reports its own
  disagreement instead of hiding it.** Inpatients are counted from
  `admissions`, occupied beds from `Bed.status` — two independently written
  numbers that should agree — and `orphanedOccupiedBeds` surfaces
  `max(0, occupied − inpatients)` on the board rather than silently
  preferring one source. A bed left OCCUPIED after a discharge is a bed the
  clerk cannot allocate and nobody can see is wrong; that was exactly the
  pre-#433 failure and the board now names it. `isolationMismatch` marks a
  patient on airborne precautions sitting in a ward that cannot contain
  them. Sonar caught a real MAJOR here (`java:S8700`): length of stay used
  `Duration.between` on two `LocalDateTime`s, which ignores DST and could
  report a 3-day stay as 2 — the house `utility/ElapsedTime` exists for
  precisely this and I had reached past it. Portal: `/bed-board` with ward
  and availability filters, guarded **wider** than `/bed-management` because
  the people who need to read a board are not the people who administer
  wards. 71 BED_BOARD i18n keys ×3. Original finding:
  #433 gave beds real writers; what is still
  missing is the ward-level board (grid by ward → room → bed with occupant,
  isolation flag, expected discharge) and a census number the admin dashboard
  can trust. Check what the existing occupancy tiles show post-#433 before
  scoping — they were built against the orphan schema.
- [x] 32. **Isolation precautions.**
  ✅ DONE 2026-08-25 (**PR #514** `feature/isolation-and-bed-board`, V136).
  `clinical.isolation_precautions` + `/isolation/precautions` (order /
  discontinue / active / history). CONTACT, DROPLET, AIRBORNE, PROTECTIVE.
  **Its own table, not `Admission.metadata`** — whose column comment
  suggested exactly this use and is the wrong home: a precaution has to be
  queryable (the board filters on it), indexable (the board loads a whole
  ward at once), constrained (a closed clinical vocabulary, not free text)
  and auditable (who ordered it, who stopped it, when). **A child table, not
  an enum column**, because concurrent precautions are normal — a viral
  haemorrhagic fever is contact AND droplet, a neutropenic patient on
  protective isolation may also be on contact for a colonising organism, and
  collapsing that to one value forces a clinician to choose which risk to
  under-communicate. Active is `ended_at IS NULL`; precautions are
  discontinued, never deleted, so partial indexes carry the active reads and
  a unique partial index stops the same type being ordered twice on one
  patient. Only `AIRBORNE` returns true from `requiresIsolationWard()` —
  contact and droplet are practice, not placement — and PROTECTIVE inverts
  the direction entirely: it shields the patient FROM the ward, so it must
  never be read as a containment requirement. That asymmetry is why the check
  is a method on the enum rather than a set membership test at each call
  site. Original finding: verified zero code (every `Isolation` hit
  is `TenantIsolationMode` or social history). For TB, cholera, Lassa and
  measles this is a storyboard banner + bed-board flag + a nursing-task
  modifier — a cross-cutting attribute, not a module. Pairs naturally with #31.

## E3 — Safety gates that are absent, not merely unenforced

- [x] 33. **Pharmacist verification gate before eMAR.**
  ✅ DONE 2026-08-26 (**PR #524** `feature/pharmacist-verification`, V139).
  Verified zero code before starting (`pharmacistVerified`,
  `verifiedByPharmacist` — nothing), so a SIGNED prescription was immediately
  administrable and the step between prescriber and nurse did not exist.
  **The decision the ⚠ asked for was made and it is SCOPED, not universal:**
  the gate blocks only controlled substances and prescriptions already flagged
  `requiresCosign`; everything else administers exactly as before with an
  advisory marker. A universal gate needs a dispensary pharmacist reachable
  whenever a dose falls due, and nothing here models dispensary staffing or
  cover — so it could never fail open, and with one dispensary it would block
  every night-time dose. (Community *pharmacies de garde* run a real rotating
  roster, but they serve the public and do not verify an inpatient MAR — noted
  in the migration so a later reader does not mistake them for a reason to
  widen the gate.) **Verification does not survive an edit** — `update` has no
  status guard, so drug/dose/frequency stay mutable on a SIGNED row, and a
  stamp that outlived that would assert a check nobody performed. **Only GIVEN
  is blocked**: HELD, REFUSED and MISSED always record, because they are facts
  about the patient and holding the dose is the right action when it cannot be
  verified. Portal half: verify ceremony on the prescriptions page (modal with
  the optional note, so the note is reachable rather than a field nothing
  sends), pending/verified state in the detail panel, and the eMAR refuses
  GIVEN with the reason stated **before** the scan steps and a chip in the
  queue. **No override on the eMAR side** — the server refuses regardless, so
  an override box would only manufacture a reason for a certain refusal.
  ⚠ Found on the way in: `ROLE_PHARMACY_VERIFIER` is on the backend endpoint
  and seeded since V43, but the `prescriptions` route guard rejected it — the
  role that exists to do this job could not reach the page it is done on.
  Fixed in the same PR.
- [x] 34. **Dispense-time barcode verification.**
  ✅ DONE 2026-08-25 (**PR #518** `feature/dispense-verification`, V138).
  `DispenseVerificationService` mirroring `FiveRightsVerificationService`, so
  the two ends of one medication chain read the same way to whoever audits
  them. **Three checks, not five** — dose, route and time are administration
  questions the eMAR already owns; what a pharmacist can verify handing a
  pack across a counter is who it is for, that it is the right drug, and
  that it is fit to give. **The scan is optional, the server checks are
  not**: requiring a scanner would take every paper-fallback site offline
  rather than make it safer, so expiry and drug-match — both answerable from
  the lot the pharmacist already named — run on every dispense regardless.
  Overrides: EXPIRY and PATIENT never; DRUG only as a recorded substitution,
  reusing the `substitution`/`substitutionReason` the request already models
  rather than inventing a second override with its own audit event (a bare
  `substitution=true` with no reason is not an override). Load is split from
  consume so a refusal happens BEFORE stock moves. VERIFIED is keyed on a
  scan having HAPPENED, not on the checks having passed — the checks run
  every time, so letting them alone stamp VERIFIED would put it on nearly
  every row and it would stop meaning anything.
  ⚠️ **The original finding understated this badly. FOUR defects, three of
  them pre-existing:** (1) `StockLot.expiryDate` was written at goods-in and
  **read by nothing anywhere in the application** — `findAvailableLotsByFEFO`
  filters `expiry_date >= CURRENT_DATE` and the dispense path called
  `findById` straight past it, so a lot two years out of date dispensed
  normally; (2) the lot's drug was never compared to the prescription's, only
  its pharmacy; (3) `medicationName` was free text on the request flowing
  into the row, the audit entry and the patient's ready-for-pickup SMS; and
  (4) **the lot picker never worked** — it listed inventory items and bound
  their ids to `stockLotId`, so the backend 404'd every time. That fourth one
  is why the first three went unnoticed: in practice every dispense went
  through with no lot, so no stock decrement either, and the code path that
  would have exposed them was unreachable. Also **the claimed scan target
  only half existed**: #475's wristband is the patient half, but there is no
  medication barcode anywhere and no medication label printed. V138 mints one
  per LOT (not per catalogue item — the lot is what gets picked up and what
  carries the expiry), server-side rather than a manufacturer GTIN, because
  stock arrives from government allocation, donation and local purchase so
  barcodes are inconsistent where present at all. Same shape as
  `lab.lab_specimens.barcode_value`, through the same label renderer;
  `GET /pharmacy/stock-lots/{id}/label.pdf` backfills pre-V138 lots on first
  print. Original finding: The five-rights scan is
  server-authoritative and fail-closed at the MAR; dispensing has no scan at
  all. #475's wristband and specimen-label printing means the scan targets now
  physically exist.

## E4 — Population health, on this product's terms

Epic calls it Healthy Planet; here it is defaulter tracing and programme
cohorts. The DHIS2 ADX export is already wired, so these feed a reporting path
that exists rather than inventing one.

- [x] 35. **Disease registries / cohorts** ✅ DONE (reconciled 2026-09-12: PR #541 `feat/disease-registries` — `ProgramRegistryController`, `CareProgram`, portal `registries`). — HIV, TB, malaria, hypertension,
  diabetes, ANC. Enrolment + status + programme visit cadence.
- [x] 36. **Care-gap worklist + defaulter tracing.** ✅ DONE (reconciled 2026-09-12: PR #543 `feat/care-gap-defaulter-tracing` — `CareGapTraceService`, `PatientRecallController`). A care gap is structurally
  the same row as a recall with a rule behind it instead of a clinician, and
  `PatientOutreachNotifier` (#476) is already the transport with preference
  and SMS-guard handling solved.
- [x] 37. **Panel management** ✅ DONE (reconciled 2026-09-12: PR #549 `feat/panel-management` — `PatientPanelController`, `PanelWorklistController`, portal `panel`). — provider / CHW panels, empanelment.
  _("Verified zero code for all three" was true when written and stale since
  #541/#543/#549 — the item-39 lesson: read the shipped surface before sizing.)_

## E5 — Records, identity, HIM

- [x] 38. **Demographics depth** — ethnicity, preferred language, address
  history. ✅ DONE 2026-09-03 (`feat/demographics-depth`, V150).
  The entry was one-third stale (the item-39 lesson again): the LANGUAGE
  third had already shipped — `PatientLanguage` (fr/en/es + bm/dyu/mos with
  `hasMessageBundle`) and `PatientLocaleResolver`, read by the appointment,
  recall and reception dispatch paths; a Mooré/Dioula/Bambara SMS still
  needs a commissioned bundle, which is a translation task, not code.
  What V150 added: `clinical.patients.ethnicity` — self-reported FREE TEXT
  on purpose (an enum of ethnic groups would be the schema inventing a
  taxonomy; V146 cadence stance) — and `clinical.patient_address_history`,
  written by both patient-update paths only when the address components
  actually change (first fill-in of a blank address and re-statements
  record nothing; the composed `address` string is derived formatting and
  deliberately not part of the comparison). Read surface:
  GET /patients/{id}/address-history + a lazy expander on the chart's
  demographics card; ethnicity on the registration form and chart.
- [x] 39. **Disclosure accounting.**
  ✅ DONE 2026-08-26 (**PR #528** `feature/disclosure-accounting`, V141).
  The entry said "the patient-facing report over that existing ledger" and
  "verified zero code". Both were wrong, and in the direction that matters:
  **the report already shipped and was already reachable** —
  `/me/patient/access-log` → `my-sharing` → "Who Viewed My Records", behind
  a `ROLE_PATIENT` guard. It was broken in four separate ways at once, and
  each one on its own would have been enough to make it untrustworthy.
  ⚠ **THE LEDGER COULD NOT BE QUERIED BY PATIENT.** The list asked for
  `(entityType='PATIENT', resourceId=patientId)` — a *convention*, which
  only three of the six emitters that write patient-related audit rows
  follow. Break-the-glass keys on the **session id**; eligibility checks key
  on the **check id**. So the page a patient opens to find out who read
  their chart **omitted every emergency override** — the one category it
  exists for — and every disclosure to an insurer, with nothing saying the
  list was partial. V141 adds the `patient_id` column the query should
  always have had, and backfills the three derivable shapes (including
  historic break-glass, by joining the session table). No FK: an audit row
  must outlive a purged patient.
  ⚠ **THE RELEASE AUDIT NAMED THE PATIENT AS THE DISCLOSER.**
  `PatientRecordSharingServiceImpl` built its `RECORD_SHARE` row with
  `.user(patient.getUser())` and had no view of the security context at all,
  so the patient's own portal told them *they* had shared their chart with
  another hospital. Where the patient has no portal account — the common
  case here — `getUser()` is null, `deriveActorFields()` stamps
  `actorType=SYSTEM`, and a cross-hospital release of a full chart recorded
  **no human at all**. Now resolved from `RoleValidator`; null stays null
  rather than being substituted, because naming the wrong person is worse
  than naming nobody — only one of the two is legible as a gap.
  ⚠ **EVERY ROW RENDERED BLANK.** The Angular `AccessLogEntry` interface
  (`accessedBy`, `accessType`, `accessedAt`…) shared **not one field name**
  with the `AccessLogEntryDTO` on the wire (`actor`, `eventType`,
  `timestamp`…), and the DTO never set `id`, so `track entry.id` tracked
  `undefined`. The sole spec stubbed `getMyAccessLog: () => of([])` — it
  only ever exercised the empty state, which is precisely why this survived.
  ⚠ **AND THE AUDIT SERVICE SILENTLY DROPPED WRITES.** Pre-existing, found
  by the new tests: `resolvePatientResourceName` called a bare
  `UUID.fromString(resourceId)`, so a `PATIENT`-typed event whose resource id
  wasn't a UUID threw — and `logEvent` catches and swallows, so **the audit
  row vanished entirely**. An audit trail that discards the writes it cannot
  label is the worst failure mode it has. Now guarded: lose the key, never
  the row.
  `DisclosureCategory` is a **whitelist, not a fallthrough** —
  `accountableEventTypes()` is what the query filters on, so keying a new
  event type by patient cannot publish it to patients without someone
  deciding to; a test pins the switch and the whitelist together in both
  directions. It takes the **entity type as well as the event type**, because
  `PATIENT_ACCESS` means a clinician opening the chart in one emitter and a
  disclosure to an insurance scheme in another, and those must not share a
  label. The portal's `catchError(() => of([]))` is gone: an outage used to
  render as *"Nobody has accessed your records yet"*, an affirmatively false
  statement about a privacy-critical fact.
- [x] 39b. **Release of information — request workflow.**
  ✅ DONE 2026-09-04 (`feat/roi-requests`, V151). The other half of the
  original #39, wired into it by construction: fulfilment emits a
  PATIENT_EXPORT audit row keyed by patient, which the V141 whitelist
  classifies as COPY_RELEASED — every fulfilled request lands on the
  patient's own "Who Viewed My Records" with no further wiring; denials
  stay off it (nothing was disclosed). `clinical.roi_requests` (encrypted
  requester/purpose/scope/decision narrative; @Version per the #549
  concurrency lesson; NO delete cascade — a request is a record of an
  exchange with an outside party and must survive scrutiny). Intake under
  /patients/{id}/roi-requests (the desk logs paper requests; RECEPTIONIST
  in), triage worklist + fulfil/deny/cancel under /roi-requests (decisions
  tightened to DOCTOR/HOSPITAL_ADMIN/SUPER_ADMIN; deny REQUIRES the
  reason — it is the outcome the requester is told). Patients file and
  track their own via /me/patient/roi-requests. Portal /roi page:
  status-tabbed queue oldest-first, intake on the shared picker, scope
  chip for super-admins.
- [x] 40. **Provider credentialing renewal.**
  ✅ DONE 2026-08-26 (**PR #525** `feature/provider-credentialing`, V140).
  The gap was worse than "nothing verifies": `license_number` and
  `license_expiry_date` have been on `hospital.staff` since V1,
  `StaffRepository` has a query literally named *"MVP 19: License expiry
  alerts"*, and `HospitalAdminDashboardServiceImpl` already graded each result
  EXPIRED / CRITICAL / WARNING. **The alert existed and had no delivery and no
  action** — an administrator learned a doctor's licence had expired by
  opening a dashboard page and noticing, which in practice means learning it
  when somebody else did. **A HISTORY TABLE, deliberately the opposite call
  from V139's three-columns-no-child-table:** a licence is renewed repeatedly,
  and the question after an incident is not "is this clinician licensed now"
  but *"was this clinician licensed on the day they prescribed that"* — only a
  history answers it, and overwriting the expiry in place destroys the
  evidence that somebody practised past theirs. **`license_alert_stage` keeps
  the alert an alert**: the nightly sweep fires only when the grade *advances*
  (nothing → WARNING → CRITICAL → EXPIRED), because a daily re-notification
  trains an administrator to filter the category and the one that mattered
  goes with it. Renewal clears the stage. Notifies the practitioner as well as
  the administrators — the practitioner is the only person who can actually
  obtain the renewal. **Scheduler defaults ON** (`matchIfMissing = true`);
  shipping the fix off-by-default would have reproduced the exact finding one
  config key further away. ✅ **DECIDED 2026-08-26 — an expired licence does
  NOT block clinical work, and that is the chosen behaviour, not an unfinished
  edge.** It still prescribes, signs and logs in. An administrator who forgets
  to enter a renewal would otherwise take a working doctor offline mid-shift
  in a hospital that may have one, and that failure costs more than a lapsed
  date going unenforced by software. Recorded in
  `CredentialRenewalService`'s javadoc; do not add a block without a new
  decision. Thresholds moved out of the dashboard's inline if/else into
  `LicenseAlertStage` so the sweep and the screen cannot drift.
- [x] 41. **HL7 A40 patient-merge inbound.**
  ✅ DONE 2026-08-26 (**PR #527** `feature/hl7-a40-patient-merge`, no migration).
  The merge service, alias reassignment and PATIENT_MERGE audit did already
  exist from #439/#449, so this is the inbound trigger — but it is **not** the
  thin adapter the entry implied, and the reason is a security one.
  ⚠ **EVERY EMPI TENANT GUARD IS A NO-OP ON AN MLLP THREAD.** *(No longer
  true, 2026-09-26: the guards now THROW or refuse on a thread with no
  context, so every inbound A40 may be refused — see batch 3's first item in
  Standing platform debt, `fix/hl7-a40-merge-scope`.)*
  `EmpiServiceImpl.isVisibleToCaller` resolves the caller's hospital from the
  security context and treats a **null** active hospital as "unscoped, allow";
  `requirePatientInTenant` returns early on the same null. There is no security
  context on an MLLP worker thread, so wiring A40 straight through to
  `mergePatients` would have handed an allowlisted sender the ability to merge
  **any two patients in the system** — the allowlist decides which sender may
  connect, nothing would have decided which patients they may merge. So
  `MllpInboundMergeServiceImpl` enforces the boundary itself: **BOTH** patients
  must be registered at the receiving hospital. Both, not just the survivor —
  merging a stranger's record INTO a local patient is as damaging as the
  reverse. **Direction is the other risk:** in an A40 the PID survives and MRG-1
  is retired; backwards merges away the patient that was meant to survive, and
  it is not reversible from the receiving side. Named rather than positional in
  `ParsedMergeMessage`, and pinned by tests at both the parser and the service.
  A40 gets its **own dispatcher branch**, deliberately not another entry in
  `ACCEPTED_ADT_EVENTS`: routed through `handleAdt` it would have parsed the
  PID, never looked for MRG, and silently applied a demographic update instead
  of a merge — a quiet wrong-thing rather than a reject. Merges are
  `AUTOMATED`, never `MANUAL`: no human made the call and `mergedBy` is null on
  this path, so the sender and MSH-10 go in the notes as the row's only
  provenance. Unknown identifiers are rejected, never provisioned. A resend
  after the merge is ACCEPTED (both MRNs resolve to one patient by then) so a
  repeat does not park a permanent AE in the sender's queue.

## E6 — Interop breadth that fits this deployment

- [x] 42. **FHIR DiagnosticReport + ServiceRequest providers.** ✅ DONE (reconciled 2026-09-12: PR #542 — `DiagnosticReportFhirResourceProvider`, `ServiceRequestFhirResourceProvider`). Seven providers
  exist (Patient, Encounter, Condition, Observation, Immunization,
  MedicationRequest). Orders and reports — labs, the new microbiology cultures,
  the #26 imaging reports — have no FHIR face at all.
- [x] 43. **FHIR Appointment + Slot providers.** ✅ DONE (reconciled 2026-09-12: PR #544 — `AppointmentFhirResourceProvider`, `SlotFhirResourceProvider`). Newly populatable: V121/V128
  gave slots a real inventory and a booking writer, which is why the audit
  correctly called this absent at the time and why it is now cheap.
- [x] 44. **FHIR DocumentReference + patient record download.** ✅ DONE (reconciled 2026-09-12: PR #548 — `DocumentReferenceFhirResourceProvider`, `PatientRecordExportController`; staff read of patient uploads 39e96a91). The portal is
  print-only. #477's bulk exporter already streams NDJSON through
  patient-scoped queries, so a single-patient download is a narrow lift.
- [x] 45. **Outbound webhooks / API-key management** for third-party clients.
  `apiKeyReference` exists on `PlatformService` as a pointer with no issuance,
  rotation or verification behind it.
  ✔ 2026-09-04 (V152): `platform.api_keys` — issue (SHA-256 hash at rest, raw
  shown once), rotate, revoke-never-delete, optional expiry; verification via
  `ApiKeyAuthenticationFilter` (X-API-Key) gating the new `/partner/**`
  surface (ping + own delivery log — the verify path has a real caller).
  Outbound webhooks: hospital-scoped endpoints (HTTPS-public-only SSRF gate,
  encrypted HMAC secret shown once), thin id-reference payloads (no PHI in
  transit), `X-HMS-Webhook-Signature` = HMAC-SHA256 over `timestamp.body`,
  instrument-outbox retry sweep, auto-disable on consecutive failures,
  emitters on all four appointment write paths, portal `/webhooks` admin
  page. Also FIXED the pre-existing leak: `apiKeyReference` /
  `credentialsReference` now encrypted at rest, write-only in responses, and
  dropped from the Kafka event payload.

## E7 — Engagement

- [ ] 46. **Day-of self check-in / kiosk.** ⏸ **DEFERRED by the user
  2026-08-27 — not needed for now.** Not a non-goal: the reasoning below still
  holds and it can be picked up when arrival volume asks for it. Do not
  propose it as pickable work in the meantime.
  E-check-in with dynamic questionnaires covers BEFORE the visit; arrival at
  the desk has no self-service path. Verified zero code (`SelfCheckIn`,
  `Kiosk`).
- [x] 47. **Standardized PROs — starting with EPDS.** Behavioral health is
  entirely absent (no PHQ-9, no GAD-7 anywhere). The one that belongs in this
  product first is the **Edinburgh Postnatal Depression Scale** in the
  postpartum module, where there is already a care plan, an alert engine and a
  visit cadence to hang it on. PHQ-9/GAD-7 follow as generic instruments.
  ✔ 2026-09-04 (V153): `clinical.pro_instruments / _items / _options /
  _texts / pro_responses`. **The instrument is data, not code** — every
  option carries its own score, `critical_item_no` marks the item that
  escalates regardless of the total (EPDS item 10), and the engine only sums,
  compares to `positive_threshold` and checks that item. **No instrument text
  is seeded** (V120 rule): EPDS wording, option scores and cutoffs enter
  through `PUT /pro-instruments/{code}` (SUPER_ADMIN, structural validation)
  from the validated source, EN original + validated FR translation, with
  attribution; until loaded, `GET /pro-instruments` hides the instrument and
  the postpartum "Administer" button stays off. Responses stored (answers /
  notes / ack note encrypted, scores plain for the trend); self-harm-positive
  → notify recorder + panel owners on save, re-escalate by sweep until
  acknowledged (`hms.pro.critical-escalation.*`, fallback role when no
  recorder/panel resolves — patient self-report). Cadence hook on
  `PostpartumScheduleDTO.screening` (due / last result / escalation open).
  Portal: shared `<app-pro-instrument-form>` renderer (labels only, never a
  score), postpartum-tab screening card + administer/acknowledge modals,
  patient `/my-screenings` self-report — **deliberately score-free** for the
  mother (she sees "care team alerted" / "follow-up planned", never a
  number). Bambara/Dioula/Mooré texts need commissioned human translation.

## E8 — Cross-hospital record access, on Epic's treatment-relationship model

> ⚠ **The access posture below was revised on 2026-09-08.** The default is now
> *announced availability plus an explicit pull*, not the silent automatic
> merge this preamble describes; automatic merge is kept for emergency
> encounters and for hospitals that have classified their departments. The
> reasoning — the fail-open classifier default with nothing classified, the
> French-derived jurisdiction, and how Epic's two mechanisms actually differ —
> is in `docs/compliance/cross-hospital-record-access-decision-record.md`.
> Items #48, #51, #52 and #53 are unaffected; #50 is re-scoped in place.
> ⚠ **Superseded again on 2026-09-11 by E9 (#55–#69):** the default is the
> Epic same-instance model — automatic merge on registration at the acting
> hospital, no consent gate, sensitive categories behind a stated reason.

**The decision (user, 2026-09-07):** stop treating a patient's consent as the
gate on one hospital reading another's chart, and adopt the model Epic runs in
a shared instance — *the record follows the treatment relationship, and access
is controlled by role security, segmentation and audit rather than by a
facility-pairing handshake*. Epic does not ask "may hospital B see hospital A's
notes?"; it asks "is this clinician treating this patient?" and then, second,
"does this record carry a category that needs its own authorisation?"

**What is NOT being removed.** Consent stays where Epic keeps it, and deleting
it wholesale would break things that are legally load-bearing:

- `TreatmentConsent` / consent-to-treat at check-in gates **treatment**, never
  record access. Untouched.
- ROI requests (V151) stay — that is disclosure to people *outside* the
  treatment relationship (insurers, lawyers, a non-treating provider), which
  is exactly the case Epic still requires an authorisation for.
- Disclosure accounting (V141) stays and gets *more* to record, not less.
- What goes is consent as a precondition for a treating clinician to see the
  chart, and the per-facility grant idea with it. ⚠ **Size the superseded
  surface before committing:** `PatientRecordSharingServiceImpl` is **1648
  lines** with a live controller and its own DTOs. Read it first and decide
  what it becomes — the consent-grant half retires, but its cross-hospital
  *fetch* half is plausibly what #49 should be built on rather than beside.
  Retiring
  `ConsentType.REFERRAL` is NOT a code deletion: the column is
  `@Enumerated(STRING)` over `VARCHAR(50)` (V33), so existing `'REFERRAL'` rows
  fail enum conversion on load, and the portal hard-codes the value in
  `consent-management.component.ts` and `record-sharing.service.ts`. Needs a
  backfill migration plus both portal edits — or keep the value readable and
  merely stop writing it.

**Applies only to `ROW_LEVEL` tenants** — but the carve-out is a *decision*,
not a mechanism that exists yet. V97 is metadata only: the connection-provider
plumbing is gated by `app.tenancy.schema-isolation.enabled`, which is set
nowhere and defaults off (roadmap row 33 is still `started`). A SCHEMA-flagged
hospital's rows sit in the shared schema today, so #49's widened filter WOULD
return them. #49 must exclude `isolation_mode = 'SCHEMA'` explicitly; relying
on "they are in another schema" is relying on something unbuilt. For those, sharing remains an explicit export
via referral or ROI. Every item below is scoped to row-level tenancy and has
to say so in its guard.

⚠ **Legal sign-off is a prerequisite, not a follow-up.** Epic's model rests on
HIPAA's treatment-payment-operations provision, which has no Burkinabè
equivalent that I have verified. Burkina Faso's tradition is French-derived,
and France's DMP is markedly *more* patient-controlled than the US model —
document-level masking, access by a matrix of professional categories. The
opposite pole exists too (UK Summary Care Record, Australia My Health Record:
opt-out national models). **Get counsel and the CIL to confirm that
treatment-purpose access without patient authorisation is lawful here before
#49 ships.** If the answer is no, #52 is the escape hatch: it makes the
posture configurable per hospital, and an opt-in jurisdiction is one setting
rather than a rewrite. **#52 ships before #49 regardless of how the legal
answer lands** — the patient opt-out is part of the model, not a contingency
for a slow lawyer.

Per the lesson at the foot of this page: budget the first pass of each item for
finding out what already ships. `BreakGlassSession` (V67), the disclosure
whitelist (V141), `PatientAccessAuditInterceptor` and `PanelAssignment` (V149)
all exist and are reachable.

- [x] 48. **Treatment-relationship resolver.** _(shipped: `TreatmentRelationshipResolver` + `RecordAccessPolicy`, decay rule in `app.record-access.*`, probe at `GET /patients/{id}/record-access`; nothing consumes it until #49)_ The single predicate the whole
  model rests on: *does this actor have a live clinical relationship with this
  patient, at the hospital they are acting in?* Carriers already in the schema
  — an `Encounter` in a non-terminal status, an `Appointment` today or
  scheduled, an active `Admission`, a `PanelAssignment` (V149), the ordering /
  attending staff on an open order, and `PatientHospitalRegistration`.
  ⚠ The 148 sites split two ways and only the smaller half is about
  registration: ~25 `isRegisteredInHospital` calls ask "is this patient known
  at my hospital", while ~123 `findByPatient_IdAndHospital_Id` calls filter the
  **clinical row's own `hospital_id`** — row provenance, not a relationship.
  #48's predicate governs part of the first group only: roughly 13 of the ~22
  `isRegisteredInHospital` call sites are WRITE guards, which #49 leaves alone,
  so the predicate actually lands on ~9. The ~81 `findByPatient_IdAndHospital_Id`
  call sites across 35 entity repositories are what #49 has to rewrite, and no
  decision about registration changes them. Registration itself is the weakest carrier — "known here", not
  "being treated here" — so decide explicitly whether it counts, and if it
  does, make sure #52's opt-out reaches it; otherwise it is a second
  authorisation path around the switch. One injectable, one method, one cache per
  request; no controller may hand-roll it.
  ⚠ **Not quite "alone": #52's opt-out is honoured inside this predicate**,
  not bolted onto each caller, so either build the opt-out flag with #48 or
  accept reopening #48 when #52 lands. Prefer the former — the predicate is
  the one place the switch is enforceable. Decide and write down the decay
  rule — a relationship that never expires is not a relationship, and Epic's
  own answer (schedule/admission-bounded, with a tail after discharge) is the
  place to start. This is the item to build first and alone: #49 through #53
  are all consumers of it.
- [~] 49. **Replace the hospital-scoped read filter.** _(pass 1: `RecordAccessPolicy.readableHospitalIds` + the doctor timeline widened for encounters, prescriptions and lab results, LIVE since #600 removed `app.record-access.cross-hospital-reads-enabled` (E9 #58, 2026-09-12) — there is no flag; `readableHospitalIds` widens unconditionally once `decide` permits; 26 of 29 single-hospital finders still unwidened, ratcheted by `CrossHospitalReadFilterCoverageTest`)_ Today ~148 call sites
  gate patient reads on `isRegisteredInHospital` / `findByPatient_IdAndHospital_Id`.
  ⚠ Raw grep says 148, but ~42 of those are the repository declarations
  themselves and 3 are definitions: the real **call-site** surface is ~103, of
  which ~81 are the derived finders below. Use the smaller figure when sizing —
  the inflated one is what the "cannot be hand-edited" argument leaned on.
  The new rule: rows from the actor's own hospital as now, PLUS rows from other
  `ROW_LEVEL` hospitals when #48 says a treatment relationship exists. The
  count is the risk.
  ⚠ **Not all ~103 are reads.** Many `isRegisteredInHospital` sites guard
  WRITES — `AdvanceDirective`, `Guarantor`, `PatientRecall`, `IntakeOutput`,
  `SlotInventory`, `NurseTask` create paths among them. A blanket replacement
  widens cross-hospital *writes*, which this decision does not authorise.
  Classify the ~103 first; the write guards stay as they are.
  ⚠ **A tenant-filter framework ships, but it does not reach this population
  — and that is the crux of the item.** `TenantRepositoryConfig` sets
  `repositoryBaseClass = TenantAwareJpaRepository`, so all 35 repositories
  already extend it; opt-in is entity-level (`implements TenantScoped`, carried
  by 7 entities so far). It intercepts only the `Specification` query paths
  plus `findById` / `existsById` / `getReferenceById`. **Derived finders and
  `@Query` methods bypass it entirely** — and every `findByPatient_IdAndHospital_Id`
  is a derived finder. So "adopt the existing filter" is not a drop-in
  mitigation for the ~81 sites that matter; the real work is converting those
  finders to the Specification path (or giving them a marker the base class can
  act on) so the framework can see them at all. `PatientRepository`'s own
  reference to the class is the Javadoc on `findByIdUnscoped`, documenting a
  deliberate bypass — read that before designing around it.
  ⚠ **The guard test has no marker to scan for.** `SchedulerLockCoverageTest`
  works because `@Scheduled` is enumerable; nothing means "patient-scoped
  query". Defining that marker is part of this item, or the only stated
  mitigation for ~103 sites does not transfer. Expect the first pass to be a survey:
  some of those 148 are already correct, some are the tenant-isolation bug
  class and must be fixed *first*.
  ⚠ **Blocked on the triage-scoping entry in Standing platform debt.** That
  hole is NOT "contained pending this item" — it is already cross-tenant for
  writes today: `submitTriage` / `completeTriage` resolve by `findById` with no
  hospital check, so a nurse holding an encounter id from another hospital can
  write vitals into that chart right now, with no read access at all. Fix it on
  its own schedule, not as part of this epic.
  ⚠ **Also blocked by #51 (the withhold half) and #52 (posture + opt-out),
  both numbered after it.** Working top-down through this section ships the
  widened filter before the sensitive-category withhold exists — do not.
- [x] 50. **Announced availability + provenance on the chart.** ⛔ WITHDRAWN 2026-09-12 — E9 (decided 2026-09-11) supersedes announced availability with the same-instance model; the provenance half shipped as E9 #61 (PR #611). ⚠ **Re-scoped
  2026-09-08 — see `docs/compliance/cross-hospital-record-access-decision-record.md`.**
  The default is no longer a silent merge: the chart states that records exist
  elsewhere (hospital, count, most-recent date — no PHI) and loads them on an
  explicit click, which writes the `RECORD_SHARE` row. Emergency encounters
  merge automatically; a hospital whose departments are classified can be moved
  to automatic merge via `RecordAccessPosture`. Outside rows still land in the
  normal chart surfaces — timeline, results, medications, problems — never a
  separate "other hospitals" tab, because Epic's experience is that clinicians
  do not open the tab.
  **Row-level provenance contract (mandatory, visible without a click):**
  hospital name, staff name, date, what happened. Hospital name
  (`metadata.sourceHospitalName`), date (`occurredAt`) and summary ship
  already; staff name is present for encounters (`clinician`), imaging
  (`orderedBy` / `scanPerformedBy` / `reportFinalizedBy`) and surgical history
  (`performedBy`), and is **missing for prescriptions and lab results** — both
  fillable from `Prescription.staff` and `LabOrder.orderingStaff`, no
  migration needed. ⚠ NOT `LabResult.releasedByDisplay` — that is the
  releaser, often `"Autoverification"` or a bare email, never the treating
  clinician.
  ⚠ **Blocking defect:** the portal's `TimelineEntry`
  (`hospital-portal/src/app/services/patient.service.ts:222`) declares no
  `metadata` field, so #582's provenance reaches the wire and is discarded.
  Nothing above can render until that type carries it. The portal work is the
  larger half of this item.
- [~] 51. **Sensitive-category segmentation.** _(withhold half shipped: `SensitivityCategory` + tag on encounters/admissions/consultations/problems/nursing notes + per-department default (V158), `SensitivityClassifier` with default-withhold; ENFORCEMENT lands with #49, and granular ROI-authorised release is the later pass)_ The carve-out Epic still gates
  on explicit authorisation: substance use, behavioural health / the EPDS rows
  from #47, HIV, reproductive health. These do NOT travel on the treatment
  presumption. Needs a category tag on the clinical row (not a guess from the
  ICD code at read time), a default-withhold rule cross-hospital, and a
  patient-authorised release path. ROI (V151) is the nearest existing
  vehicle, but the preamble scopes ROI to NON-treating parties while this item
  would use it for a treating clinician at another hospital. Decide which:
  widen ROI's stated scope, or give the sensitive-category release its own
  authorisation record. Leaving both readings standing is how one gets built
  by accident. Flagged in the
  industry as incompletely solved; scope it to *withhold correctly* first and
  treat granular release as a later pass. Do not ship #49 without at least the
  withhold half, or the first cross-hospital read discloses a category that
  should never have moved.
- [x] 52. **Per-hospital access posture + patient opt-out.** _(shipped API-only in V157: `hospital.hospitals.record_access_posture` + `clinical.patient_record_sharing_optouts`, both honoured inside the predicate; portal toggle lands with #50)_ The genuinely
  Epic-shaped part: two Epic sites run different consent models because it is
  configuration. A hospital-level setting — `TREATMENT_PRESUMED` (this
  decision) vs `EXPLICIT_CONSENT` (the opt-in jurisdictions) — plus a patient
  opt-out flag that excludes their record from cross-hospital reads while
  leaving in-hospital access untouched. ⚠ "Their own hospital" is singular and
  the schema is not: a patient holds many `PatientHospitalRegistration` rows.
  Define it as *every hospital where they are registered keeps its own access;
  the treatment-relationship widening is what switches off* — the other reading
  (one home hospital) would silently cut access at facilities that legitimately
  hold their chart. Opt-out must be honoured by
  #48's predicate, not bolted onto each caller.
  **Build this before #49, unconditionally.** An earlier draft made it
  conditional on the legal answer being slow; that was wrong — the patient
  opt-out is not a legal contingency, it is part of the model. A fast legal
  yes must not let an implementer ship the widened filter with no way for a
  patient to decline it.
- [~] 53. **Disclosure accounting for every cross-hospital read.** _(pass 1: the timeline emits one RECORD_SHARE per foreign source hospital with actor, acting hospital, source hospital and rows surfaced; the other read surfaces follow as #49 widens them)_
  Record the *reach*: actor, actor's hospital, the record's hospital and the
  relationship that authorised it, so the patient's disclosure report (#39)
  answers "who outside my hospital opened my chart, and why were they
  allowed to?".
  ⚠ **The reach cannot come from `PatientAccessAuditInterceptor`.** Its
  `afterCompletion` sees the request path, never the response body — and once
  #50 merges foreign rows into the chart, a single response spans several
  facilities while the hook can stamp only the actor's own. The source has to
  be #49's filter — but note it knows which hospitals are *permitted*, not
  which ones produced rows. Recording the permitted set would over-report on a
  patient-facing legal document ("hospital C accessed your record" when nothing
  of C's was returned). The reach must be the distinct hospitals of the rows
  actually served.
  ⚠ **That interceptor is also best-effort by construction**, which this model
  cannot tolerate once audit is the ONLY remaining check on access: it skips
  principals that are not `CustomUserDetails` (OIDC / `JwtAuthenticationToken`
  — a case `ControllerAuthUtils` handles precisely because it occurs), dedupes
  on a 30-minute actor+patient window, returns silently when the audit bean is
  absent, and swallows failures to a warn. Hardening those four is part of this
  item, not an assumption behind it — see [[out-of-session-lazy-proxies]] for
  how these rows were silently dropped once already.
- [x] 54. **Break-the-glass for restricted charts.** ✅ DONE 2026-09-12 (V160) — `patients.chart_restricted` (+ reason, at, by) set by `POST /patients/{id}/chart-restriction` (HOSPITAL_ADMIN / SUPER_ADMIN); `RecordAccessPolicyImpl` refuses a restricted chart with `CHART_RESTRICTED` unless a live session exists (then the relationship is BREAK_GLASS), read only after a relationship is found; `PatientChartAccess` turns that refusal into a 403 with code `CHART_RESTRICTED` (loud, not the 404) and the portal answers it with the declaration prompt; sessions carry `reviewed_at / reviewed_by / review_outcome / review_note`, `PATCH /break-glass/{id}/review` signs them off and `GET /break-glass/audit?reviewed=false` is the queue behind the new `/break-glass-review` page (Administration). Pinned by `RecordAccessPolicyImplTest`, `PatientChartAccessRestrictedTest`, `BreakGlassServiceImplReviewTest`, `RestrictedChartGuardTest`. Residual: a super-admin in global view opens restricted charts without a session (platform operator; the restriction is hospital-scoped). Distinct from everything
  above and easy to conflate — this is intra-organisational. VIPs, staff
  members, a clinician's own record or a family member's: access requires a
  stated reason, is time-boxed, and is flagged loudly. `BreakGlassSession`
  (V67) exists.
  ⚠ **The reason prompt already ships** — `BreakGlassSession.reason` is
  `nullable=false`, the controller documents the 400, and the portal banner
  carries a labelled textarea with a ≥10-character check. This entry claiming
  otherwise is the page's own closing lesson repeating itself: check the
  shipped surface before building. Genuinely missing are the
  **chart-restriction flag** (no sensitivity or restricted field exists on the
  patient row anywhere) — and, for the review side, a **portal screen and a
  reviewed / sign-off state**, not the query: `GET /break-glass/audit` ships
  admin-only and paginated, most-recent-first, with `auditCount` and revocation
  fields, documented as being for compliance review screens. That is twice in
  one item; read the endpoint list before writing the next one. Matters more once #49 widens the default reach, because
  the population of people who can technically reach a given chart grows.

## E9 — Le dossier suit le patient (one patient, one chart, many hospitals)

**Decided by the user on 2026-09-11**, after the access-model audit
(artifact: <https://claude.ai/code/artifact/edd6f774-af3b-4db9-8934-60973b0602e7>).
This section supersedes the E8 posture where the two disagree: E8's
"announced availability plus explicit pull" (#50) is withdrawn in favour of
the Epic **same-instance** model — one shared chart, access by role and
treatment relationship, a sensitive-category carve-out unlocked by a stated
reason, and audit. **There is no consent gate.** Burkina Faso has no HIPAA;
the applicable frame is the 2021 data-protection law and the CIL, with the
care-purpose basis under medical secrecy (the French *secret partagé* within
the *équipe de soins*), which counsel confirms in parallel, not as a blocker.

**What the audit found (2026-09-11, develop 17530891 = prod ee22135b):** no
clinical row crosses a hospital boundary today, for any role, consent or not —
the wall is the row's `hospital_id` (85 `findByPatient_IdAndHospital_Id`
finders in 38 services, 34 registration guards, `Patient.hospitalId` = first
hospital as tenant key for 7 entities). The E8 `RecordAccessPolicy` reaches one
read (the doctor timeline) behind a flag that is OFF on prod. The consent-grant
machinery (`PatientConsent` + `ConsentResolutionService` + `/records/*` +
Consent Management + portal Record Sharing, 2,988 lines) is a parallel path the
chart never calls, and `BreakGlassSession` unlocks only that path. 1,117
endpoints / 167 controllers; 111 guards carry permission tokens no user can
hold; 5 phantom role codes in guards; 9 seeded roles guard nothing.

**Decisions taken (D1–D8, user "ok" on the recommendations):**

- **D1** Registration at the acting hospital IS the automatic treatment
  relationship (Tier A). Reception creates it on arrival; every write already
  requires it.
- **D2** A clinician may open an unregistered patient's chart with a stated
  reason (Tier B) — `BreakGlassSession` is the grant: time-boxed, revocable,
  every read stamped.
- **D3** HIV, behavioural health, substance use and reproductive health
  (`SensitivityCategory`, V158) do NOT travel automatically; they open through
  the same reason box. Untagged rows travel (Epic behaviour). Classification
  is by department default; the English keyword heuristic is deleted.
- **D4** The patient opt-out (V157) is KEPT as the single patient control —
  objection, not consent. The portal access log / disclosure report stays.
  The patient-side "grant sharing to hospital X" flow is removed.
- **D5** HOSPITAL_ADMIN becomes administrative-only on the chart (break-glass
  available). Today it reads AND writes diagnoses and allergies.
- **D6** SUPER_ADMIN keeps inherited clinical roles for now, but ONE
  inheritance list (JWT path has 7, login path 14) and every read audited as
  cross-tenant (already the case).
- **D7** The consent-grant machinery is DELETED, not parked. Consent-to-treat
  (V126) and ROI requests (V151) stay — they gate treatment and external
  disclosure, not clinician access. Existing `REFERRAL` consent rows stay
  readable; no data is deleted.
- **D8** Counsel / CIL confirmation runs in parallel.

**Invariants:** writes stay at the acting hospital and still require
registration there; SCHEMA-isolated tenants never cross; every cross-hospital
read writes a `RECORD_SHARE` disclosure row; provenance (hospital, clinician,
date) is visible on every foreign row without a click. Every item is one PR
off develop, drafted until `/code-review` + `/security-review`, never stacked.
**Next free migration: V159.**

### Phase 0 — prerequisites (same work under any decision)

- [x] 55. **Live hospital scope.** ✅ DONE 2026-09-12 (backend, PR #597 79e9f20a; the portal half is 55b, still open). Permitted / primary hospital ids are baked
  into the JWT at login (`CLAIM_PERMITTED_HOSPITAL_IDS`,
  `CLAIM_PRIMARY_HOSPITAL_ID` = first row of an unordered query) and never
  refreshed; `ControllerAuthUtils.resolveHospitalScope` reads the live
  assignment table instead. The two disagree after any assignment change
  until logout — root cause of the nurse's FHIR "not registered" and "failed
  to load history" on dev (2026-09-10). Resolve the permitted set and the
  active hospital from `user_role_hospital_assignment` per request (one query,
  request-cached), keep `X-Hospital-Id` validated against that live set, make
  `resolveHospitalScope` and `HospitalContextHolder` ONE resolver, and delete
  the dead `extractHospitalIdFromJwt`. No migration. Needs `/security-review`.
  _(backend half in PR #597; the portal half is 55b)_
- [x] 55b. **Portal rehydrates scope from the session, not the token.** ✅ DONE 2026-09-12 — `SessionScopeService.hydrate()` (GET `/auth/session/bootstrap`) on app bootstrap, login, MFA completion, the OIDC redirect and impersonation start/stop; the stored profile is the only fallback; `getPermittedHospitalIds()` and the JWT branch of `getHospitalId()` deleted; non-admins keep every permitted hospital.
  `app.component.ts` decodes the stored JWT on every bootstrap for
  `permittedHospitalIds` / `primaryHospitalId` and, for non-admin roles,
  collapses the list to ONE hospital ("non-admin staff always get exactly one
  permitted hospital"), so the picker shows a stale or truncated set the
  server now ignores. Hydrate from `GET /auth/session/bootstrap` (live
  assignments, already exists) on bootstrap, MFA challenge, login and
  impersonation; drop the JWT-decoding fallbacks in `auth.service.ts`
  (`getHospitalId`, `getPermittedHospitalIds`) once nothing reads them.
- [x] 56. **One allergy store.** ✅ DONE 2026-09-12 (PR #598 9dd86bfc). Three stores never sync: free-text
  `patients.allergies` (Medical tab, `PatientMapper`), structured
  `patient_allergies` scoped by hospital (storyboard `loadAllergies`), and
  `PatientMedicalHistory.allergies`. "No known allergies" beside "peanuts,
  garlic" on one screen (dev, 2026-09-10). Make `patient_allergies`
  patient-wide (drop the hospital scope on READ; provenance kept as a column),
  backfill the free-text column into rows (V159, additive; the column stays
  but is no longer written), point Medical tab / storyboard / FHIR
  AllergyIntolerance / mapper at the one store. Patient-safety fix, and the
  first thing that travels cross-hospital by construction.
  _(PR #598 — NO migration after all: the column is encrypted at rest, so the
  backfill is a Java startup runner (`LegacyAllergyTextBackfill`, one
  transaction per patient, idempotent) rather than SQL; structured rows are the
  truth, the column is a derived summary kept by `PatientAllergySummarySync`;
  storyboard / GET allergies / doctor record / timeline read patient-wide with
  provenance; GET allergies writes RECORD_SHARE for foreign rows. Storyboard
  and chart-review still surface foreign allergies without a ledger row — see
  #60.)_
- [x] 57. **Stop keying `Patient` on its first hospital.** ✅ DONE 2026-09-12 (PR #599 23ae632f). `Patient implements
  TenantScoped` on `hospitalId` (= first registration) makes a multi-hospital
  patient vanish from the second hospital's scoped finders; #591 papered over
  the chart tabs only. Registration-based scope for `Patient` and the six
  other `TenantScoped` entities (`ImagingOrder`, `ImagingReport`,
  `UltrasoundOrder`, `UltrasoundReport`, `EmpiMasterIdentity`,
  `EmpiMergeEvent`). No migration.

### Phase 1 — flip the policy

- [x] 58. **`RecordAccessPolicy` on the decided rule.** ✅ DONE 2026-09-12 (PR #600 0295d7fc, flag removed). Relationship = active
  registration at the acting hospital, else an E8 resolver carrier, else a
  live `BreakGlassSession` for this patient+hospital. Remove
  `app.record-access.cross-hospital-reads-enabled` (the widening ships behind
  nothing; dev first, prod in a deliberate sync). Opt-out honoured. SCHEMA
  excluded. `EXPLICIT_CONSENT` stays in the enum and column, hidden from the
  portal. `PatientChartAccess.require` delegates to the policy for reads: 404
  only when there is neither registration nor session. Supersedes E8 #49's
  gating and #52's posture toggle.
- [x] 59. **Widen the read finders, one domain per PR.** ✅ DONE 2026-09-12 — all five domains shipped (a #603, b #604, c #605, d, e); the residuals are listed inline below. The 26 unwidened
  patient+hospital finders (`CrossHospitalReadFilterCoverageTest` budget → 0)
  become `…HospitalIdIn(readable)` on READ paths only: (a) chart — problems,
  allergies, vitals, notes, chart updates; (b) orders and results — lab,
  imaging, procedures, consultations, referrals; (c) medications — prescriptions,
  eMAR history, medication history; (d) maternity and registries; (e) discharge
  and admissions. Write guards untouched. Each PR: the finder, the service,
  the `RECORD_SHARE` row, a tenancy test that fails when the widening is
  reverted.
  **(a) chart shipped 2026-09-12 (PR #603)**: problems, surgical history,
  directives, nursing notes, chart updates; `CrossHospitalRows.maySurface` is
  D3 in code and `CrossHospitalReachRecorder` the one ledger writer. **(b)
  orders and results shipped 2026-09-12**: lab orders, lab results (patient
  path), imaging orders, procedure orders, consultations (D3 applied),
  referrals (originating hospital). **(c) medications shipped 2026-09-12**:
  prescription list + page, patient medications, medication timeline
  (prescriptions + pharmacy fills; the date-ranged fill query had NO hospital
  predicate at all — fixed), doctor-record medications (a foreign
  keyword-sensitive prescription is withheld and does not flag the section).
  Deliberately still local: the MTM polypharmacy count (a write-path
  derivation, no row surfaced — widening it means a RECORD_SHARE on review
  creation, decide with #60) and the CDS/BPA rule engines (#60). eMAR has no
  patient-list read to widen. **(d) maternity and immunizations shipped
  2026-09-12**: labour episodes, newborn assessments, postpartum observations
  (no local plan), birth plans, high-risk care plans, maternal history, OB/GYN
  referrals, ultrasound orders, the doctor record's and timeline's imaging,
  immunizations (list + by vaccine). Seven of those read EVERY tenant before
  (no hospital predicate at all) — brought onto the policy. Still
  patient-wide, recorded here: the immunization schedule reads (overdue,
  upcoming, reminders, incomplete series — JPQL with no hospital predicate)
  and the postpartum care-plan resolver (the plan is the acting hospital's
  object). Maternity rows carry no sensitivity tag; D3's "reproductive
  health" is #63's department classification (family planning), not
  pregnancy care as such — pregnancy care travels by design. **(e) discharge
  and admissions shipped 2026-09-12**: discharge summaries; admissions and
  encounters by patient (both read EVERY tenant before and both carry a
  sensitivity category, so D3 applies through the classifier). Deliberately
  still local: the current-admission lookup (the acting hospital's bed/tracker
  question, not a record that travels). Still unscoped, for #60: the
  storyboard's, snapshot's and mortality service's encounter reads. ⚠ The ratchet is
  a CEILING and walks the
  repository subfolders — 28 single-hospital finders remain, not the 26 this
  bullet first counted; a widened finder whose single sibling still has a
  caller (CDS hooks, FHIR `$everything`, bulk export, record sharing) stays
  until #60/#65 retire the caller. ⚠ Lab and imaging rows carry NO sensitivity
  tag (V158 tagged encounters, admissions, consultations, problems, notes
  only), so an HIV viral load travels cross-hospital today — that is #63's
  department classification, or a tag on `LabTestDefinition`, to decide.
- [x] 60. **Whole-chart surfaces on the readable set.** ✅ DONE 2026-09-12 — (a) in-app surfaces and (b) FHIR `$everything` both on the readable set with a ledger row each; residuals inline below. ⚠ Since #56 the
  storyboard and chart review already surface foreign ALLERGY rows with no
  `RECORD_SHARE` (those calls carry no requester); wiring the ledger through
  these surfaces is part of this item, not optional. FHIR `$everything` /
  `fhir-record` export (`PatientEverythingService.resolveHospitalScopeOrForbid`
  fails closed on the stale context today), storyboard, chart review, timeline
  (already), snapshot. Every one writes the disclosure row.
  **(a) in-app surfaces shipped 2026-09-12**: storyboard (now writes the
  RECORD_SHARE row #56/#59a left out — one per source hospital across
  allergies, problems, directives), chart review (every section on the
  readable set, D3 on encounters, one ledger row per review), snapshot (every
  section on the readable set when an acting hospital is given; allergies
  stay patient-wide per #56; one ledger row per snapshot). Deliberately still
  local: the storyboard's active-encounter lookup (the acting hospital's
  tracker question) and the legacy `patient_diagnoses` read (V14-era,
  read-only). **(b) FHIR `$everything` / `fhir-record` export shipped
  2026-09-12**: every section (Encounter, Observation — vitals and results,
  Condition, MedicationRequest, DocumentReference — discharge summaries) reads
  the readable set through the SectionContext; a foreign encounter or
  condition in a sensitive category is withheld (D3); one RECORD_SHARE per
  source hospital per page, beside the PATIENT_EXPORT audit.
  `resolveHospitalScopeOrForbid` still fails closed with no context — an
  export needs an acting hospital, by design. `$export` (bulk) is a hospital's
  own data and stays local by design; uploaded documents are patient-anchored
  (no hospital column) and stay patient-wide.
- [x] 61. **Provenance on the row (portal).** ✅ DONE 2026-09-12 (PR #611 6ecce0b9; the flip was lost in a web-side merge and is restored here). `TimelineEntry.metadata` is not
  declared in `patient.service.ts`, so #582's provenance reaches the wire and
  is discarded — the blocking defect from the E8 record. Type it, render
  hospital · clinician · date on every foreign row in timeline, results,
  medications, problems; fill the two missing staff names (prescription from
  `Prescription.staff`, lab from `LabOrder.orderingStaff`, NOT
  `releasedByDisplay`). Absorbs the surviving half of E8 #50.

### Phase 2 — sensitive categories and break-the-glass

- [x] 62. **Break-the-glass wired into the policy.** ✅ DONE 2026-09-12 — (a) and (b) below. Tier B (unregistered
  patient) and the sensitive-row unlock consume `BreakGlassSession`; the
  consent resolver stops being its only consumer. Reads under a session are
  stamped with the session id in the disclosure row. Absorbs E8 #54.
  **(a) shipped 2026-09-12**: `BreakGlassGate` (one live-session question,
  request-cached, a session declared at another hospital does not count);
  `RecordAccessPolicy` grants a Tier B relationship of kind `BREAK_GLASS`
  when no registration and no carrier exist — opt-out and the staff gate
  still hold; `CrossHospitalReachRecorder` stamps `breakGlassSessionId` on
  every disclosure row written under a session; the D3 sites already on
  develop (diagnoses, timeline, doctor record, nursing notes, consultations,
  admissions, encounters) take an `unlocked` flag. **(b) shipped 2026-09-12**:
  the same flag at the whole-chart sites — storyboard problems, chart-review
  encounters, snapshot encounters and active diagnoses, FHIR `$everything`
  Encounter and Condition sections (carried on the SectionContext). The
  portal's declare flow already exists (`break-glass-banner`); the restricted
  rows UI that tells a clinician something is withheld and offers the
  declaration is #64. E8 #54 absorbed.
- [x] 63. **Department classification screen + heuristic deletion.** ✅ DONE
  2026-09-12. The department page carries a "Sensitive category" card for
  HOSPITAL_ADMIN / SUPER_ADMIN (the four D3 categories or none) on the
  existing `GET`/`PUT /departments/{id}/default-sensitivity`; the hospital
  admin's onboarding checklist names the step. `SENSITIVE_KEYWORDS`,
  `SENSITIVE_DEPARTMENTS` and `HIGH_ALERT_MEDICATION_KEYWORDS` are gone from
  `PatientServiceImpl`: a row is sensitive when the classifier says so
  (problems, notes, encounters, and prescriptions/results through their
  encounter); allergies keep the life-threatening flag and ultrasound rows
  their structured high-risk/anomaly flags — clinical alerts, not privacy;
  surgical history and directives carry no tag and are never withheld.
  Previously recorded as: `PUT /departments/{id}/default-sensitivity` exists;
  the HOSPITAL_ADMIN screen does not. Add it, put it on the hospital
  onboarding checklist, and delete the keyword sets (English substring
  matching against French text; never fired).
- [x] 64. **Restricted rows on the chart (portal).** ✅ DONE 2026-09-12.
  A read that withholds a row under D3 now says so: `WithheldRows` tallies
  the refused rows per recording hospital and department and the storyboard
  and doctor timeline responses carry `restrictedRows` (where and how many,
  never the row). The portal renders each line as *Dossier restreint
  (hôpital, département, n)* with one *Ouvrir avec motif* action that opens
  the existing break-glass banner's declaration modal and its reason
  textarea; a declared or ended session re-reads the storyboard and the
  chart. In-hospital behaviour unchanged: the tally is empty, nothing renders.
  Not counted, by design: the chart's bare-array reads (`/diagnoses`, the
  doctor record sections) have no envelope for the summary, and the
  imaging rows withheld on structured high-risk flags carry no category.
  Previously recorded as: foreign rows whose effective category is set
  render as *Dossier restreint (hôpital, département, n)* with *Ouvrir avec
  motif*, reusing the break-glass banner and its reason textarea.

### Phase 3 — retire the consent grants (D7)

- [x] 65. **Backend removal.** ✅ DONE 2026-09-12. Gone: `PatientConsentController`
  grant / revoke / active / from-hospital / to-hospital, `ConsentResolutionService`
  and its three tiers, `PatientRecordSharingController` with
  `/records/share|resolve|aggregate|export` and the 1,648-line
  `PatientRecordSharingServiceImpl`, `ShareScope`, the share and consent request
  DTOs, `POST/DELETE /me/patient/consents`. Kept one release, read-only:
  `GET /patient-consents`, `GET /patient-consents/patient/{id}`,
  `GET /me/patient/consents`, the super-admin dashboard feed, the entity,
  repository, table and `ConsentType` (REFERRAL rows exist). ROI and treatment
  consent untouched. Residuals: the portal's Consent Management pages, the
  patient-detail Sharing tab and the patient portal's grant/revoke still call
  the removed endpoints until #66 (do not sync main between the two); the
  Android/iOS patient apps call `/me/patient/consents` grant/revoke and need
  the same pruning; `BreakGlassService.consumeIfLive` lost its only production
  caller (the resolver) and is dead behind its tests.
  Previously recorded as: `PatientConsentController` grant/revoke,
  `ConsentResolutionService` tiers, `/records/share|resolve|aggregate|export`,
  `PatientRecordSharingServiceImpl` (1,648 lines), `POST/DELETE
  /me/patient/consents`; read endpoints for existing consent rows may stay one
  release; ⚠ `ConsentType.REFERRAL` rows exist; keep the enum value readable.
- [x] 66. **Portal removal.** ✅ DONE 2026-09-12. Gone: the Consent Management
  pages and their routes/nav, `record-sharing.service.ts`, the patient-detail
  Sharing tab (resolve / grant / export) and its styles, the e2e spec, the
  `CONSENT.*` and `SHARED_RECORDS.*` trees and the `PATIENTS.SHARING*` keys in
  EN/FR/ES. Patient "Record Sharing" is now "Who accessed my record": the
  opt-out card on the V157 API (`/patients/{id}/record-sharing/opt-out`,
  patient-scoped) above the disclosure list; the consent list and grant form
  are gone (`/me/patient/consents` GET stays server-side one release, #65).
  Release of Information keeps its own pages (`/roi`). Residual: the
  Android/iOS patient apps still carry the consent screens (#65 note).
  Previously recorded as: Consent Management becomes Release of Information
  only; patient "Record Sharing" becomes "Who accessed my record" plus the
  opt-out toggle (V157, API shipped, no UI yet); the two i18n trees pruned.

### Phase 4 — role hygiene (independent of the model)

- [x] 67. **D5 + D6.** ✅ DONE 2026-09-12 (three PRs, below). HOSPITAL_ADMIN off the clinical chart (one constant per
  surface: `CLINICAL_CHART_ROLES`); one SUPER_ADMIN inheritance list shared by
  `JwtTokenProvider` and `SecurityConfig.authoritiesMapper`; a guard test that
  fails when the two lists diverge. Needs `/security-review`.
  **(a) D6 shipped 2026-09-12**: `RoleExpansion` (security) is the one place a
  principal's roles widen — `SUPER_ADMIN_INHERITS` (the JWT path's seven; the
  login path's fourteen never reached a token, only the login role picker,
  which now shows the same eight) and doctor equivalence — called by both
  `JwtTokenProvider.getAuthenticationFromJwt` and
  `SecurityConfig.authoritiesMapper`; `RoleExpansionTest` fails the build if
  either file grows a list of its own again.
  **(b1) D5 shipped 2026-09-12** — the patient chart page and what it opens
  onto: the `/patients/{id}` clinical sub-resources (allergies, diagnoses,
  chart updates, storyboard, chart review, vitals, lab results, medications,
  micro-cultures, FHIR record, growth, intake/output), encounters and their
  treatments and notes, nursing notes, admissions (not the order-set catalog),
  applying an order set, discharge summaries and approvals, transfers,
  isolation, consultations, referrals (not the expire-overdue sweep or the OB
  reports summary), the in-basket, CDS acknowledgements — 89 guards across 24
  controllers, with the matcher layer narrowed the same way (chart patterns
  matched ahead of the `/patients/**` blanket, vitals POST/GET) and the portal
  mirrors (`chart-access.ts`, patient-detail growth/fluid/download/micro, the
  six route guards and nav entries, discharge page). Pinned by
  `HospitalAdminOffChartTest` (annotations, with the keeps asserted too) and
  `SecurityConfigChartMatcherTest`. Keeps: demographics, registration,
  coverage, photo, wristband, documents, catalogs, ops sweeps, break-glass.
  **(b2) D5 shipped 2026-09-12** — orders, results, imaging, medications,
  maternity care, procedures, transfusion, report signatures, per-patient
  panels and programmes, PRO responses, chart attachments: 108 guards across
  30 controllers, the eight clinical lab matchers, the three service-level
  gates (`RoleValidator.canCreatePrescription`, `BirthPlanServiceImpl`,
  `HighRiskPregnancyCarePlanServiceImpl`), and the portal mirrors (directive,
  maternity, imaging, lab, lab-results, prescriptions, mortality role lists;
  ten route guards and nav entries). Pinned by `HospitalAdminOffOrdersTest` +
  `SecurityConfigLabMatcherTest`. Keeps, asserted: the two escalation sweeps,
  the delete-only corrections, the mortality register, signature governance,
  admin panel views, prenatal and recall scheduling, catalogs, tagging,
  labels, lookups, lab configuration. D6 is PR #619. With b2, item 67 is
  complete except the dead HOSPITAL_ADMIN branch in
  `ControllerAuthUtils.resolveHospitalScope` (identical to the fallthrough).
- [x] 68. **Dead tokens and phantom roles.** ✅ DONE 2026-09-12 (two PRs, below). Strip the 111 permission tokens
  from `@PreAuthorize` (wiring `PermissionCatalog` into authorities would widen
  235 guards at once — not this item); seed or remove `ROLE_STAFF` (18
  endpoints), `ROLE_IT_STAFF` (12 + webhooks route), `ROLE_NURSE_PRACTITIONER`,
  `ROLE_DENTIST`, `ROLE_ADMINISTRATIVE_STAFF`, `ROLE_CASHIER`; retire the nine
  seeded-but-unused roles; sidebar visibility decided on the same role lists
  as the API.
  **(b) portal shipped 2026-09-12** — sidebar visibility is decided on the route
  guards' role lists: `shell.spec.ts` gained a behavioural parity suite (for
  every role the routes name, the sidebar rendered with every permission
  granted contains no route whose `RoleGuard` refuses that role; conditional
  gates included). It found, and the same PR fixed: `/nurse-station` and
  `/hospitals` were permission-gated only (a hospital admin holds 'Access
  Nurse Station' and landed on 403); the pharmacy group gate showed the
  catalog, registry, dispensing and stock-routing entries to INVENTORY_CLERK
  and STORE_MANAGER, whose guards refuse them; the `/medication-catalog` route
  now admits STORE_MANAGER (on every `MedicationCatalogController` read all
  along); the `/pharmacy-registry` route drops HOSPITAL_ADMIN (the API dropped
  it in #67); ROLE_IT_STAFF and ROLE_CASHIER, never seeded, are off the
  webhooks and checkout route + nav. Residual for the route-vs-API layer:
  `/prescriptions` route admits PHARMACY_VERIFIER, which the API admits only
  on POST verify. **(a) backend shipped 2026-09-12 (V159)** — the 106
  permission tokens are out of 102 guards in ten controllers (authorities are
  roles only, so none was load-bearing); the same defect in another coat,
  bare role names inside `hasAnyAuthority` on `PatientPrimaryCareController`
  (six) and `StaffAvailabilityController` (one), is gone with the effective
  lists unchanged; every reference to IT_STAFF, NURSE_PRACTITIONER, DENTIST,
  ADMINISTRATIVE_STAFF (→ STAFF), CASHIER, SPECIALIST and SUPPORT_STAFF is
  removed; V159 seeds ROLE_STAFF and retires the seven V2 roles nothing
  admits (USER, MODERATOR, TECHNICIAN, CLEANER, SECURITY, SUPPORT, MANAGER)
  where nobody holds them; `RoleRegistryTest` reads every guard against the
  migration SQL. Open decisions, not changes: `PatientPrimaryCareController`
  named RECEPTIONIST (assign) and DOCTOR/NURSE (current, history) but never
  admitted them — admit via `hasAnyRole` if wanted; `StaffRepository`'s
  provider query lost a dead `ROLE_SPECIALIST` literal and may have meant
  PHYSICIAN/SURGEON.
- [x] 69. **Patient-safety gaps in the matrix.** ✅ DONE 2026-09-12 — allergies GET admits RADIOLOGIST/ANESTHESIOLOGIST/PHYSIOTHERAPIST (`ALLERGY_READ_ROLES`); PHARMACIST reads diagnoses, vitals (annotation + matcher), lab results (get/list/patient path + matcher) and the chart itself (`PATIENT_READ_ROLES`, portal /patients); MIDWIFE gains every NURSE-admitted medication and consultation guard (prescription create/update/dispatch-sms + `canCreatePrescription`, patient medications, medication history ×3, dispenses by patient, MTM reads, catalog and registry reads, overdue consultations); pinned by `ClinicalMatrixGapsTest` + `SecurityConfigPharmacistReadMatcherTest`. Allergies readable by every
  clinical role (today DOCTOR/NURSE/MIDWIFE/HOSPITAL_ADMIN/PHARMACIST only —
  anaesthesiologists and radiologists cannot read them); PHARMACIST reads
  diagnoses, vitals and lab results (verification gate V139 without renal
  function today); MIDWIFE parity with NURSE on medications and consultations.

## Standing platform debt — owed, not parity

- **Platform fixes after QA round 115 (fix/r115-platform), noted, not fixed there.** The cost estimate
  counts five audit events (`ChargebackReportService.BILLABLE`); that PR makes a discharge made on screen
  write `ADMISSION_DISCHARGED` and guards it (`ChargebackEventWritersGuardTest`). The comparison of the
  other four events with where they are written found these, all outside that PR's area:
  (1) `LAB_RESULT_RELEASED`: releasing an already released result again answers 200 and is described as a
  release a second time (`LabResultController.releaseLabResult`), so one release can be counted twice; a
  result released by auto-verification (typed entry, the REST HL7 adapter) writes no release event, and the
  MLLP auto-release row carries no hospital, so the estimate's hospital join drops it, and it is written
  before the ingest commits (all three behind `hms.lab.auto-verification.enabled`, off by default; fix the
  hospital and the after-commit together, or a rolled-back ingest becomes a counted row).
  (2) `PAYMENT_POSTED`: a pharmacy counter sale (`PharmacySaleServiceImpl.createSale`) writes no payment
  event; a pharmacy dispense payment writes its row before the commit (`PharmacyServiceSupport.logAudit`).
  (3) Decisions owed, not defects: whether an ultrasound order counts as an imaging order (separate entity,
  never `IMAGING_ORDER_CREATED`), whether insurer remittances and paid pharmacy claims count as payments,
  whether a death closing a stay counts as a discharge (it is `DECEASED`, not counted today), and whether
  a nurse's unauthorised imaging request or a booking created as cancelled should count.
  (4) Support sessions: a super admin who goes idle inside a support session is refused at once, but the
  session's end is written to the audit trail only when they next refresh or sign in (no request arrives
  to write it); the registry of active support sessions is per process (`ImpersonationSessionTracker`),
  so with several instances a sign-out or a refresh on another instance does not see it.
  The start-up refresh of a reloaded tab (`X-Session-Restore: 1`) still ends whichever support session
  is tracked for the user, since a reloaded tab holds no support token to name it by (older than that PR);
  the dropped-session refresh is bound to the session's own token. An ADT^A03 for a stay already closed
  writes no second discharge row but still restamps the status and the discharge time (older too).
  (5) Plan usage: the platform now reads every organisation's seats and out-of-plan modules on the plans
  page (`GET /super-admin/subscriptions/usage`); the organisation and hospital lists do not show it yet.
  `platform.out_of_plan_usage` keeps one row per out-of-plan request and is never trimmed; the read
  aggregates it whole. The patient portal counts any visit, reads included, as a use (by design, noted).
- **Portal Lows 2026-12-16 residuals (fix/portal-lows-2026-12-16, #1686), noted, not fixed there.**
  (1) Rex round 3: « Mes rendez-vous » and the dashboard's upcoming visits now re-judge at the hospital's
  midnight (`HospitalDayService`), but `isUpcomingAppointment` returns the server's `upcoming` flag
  (`PatientPortalServiceImpl` sets it at fetch time) before reading the clock, so a visit fetched as
  upcoming stays upcoming the next day until the list is re-read. Fix: re-read the appointments when
  the hospital's day moves (or drop the cached flag once its day has passed), with a rollover test on a
  row carrying `upcoming: true`. Before #1686 these lists never re-judged at all.
  (2) In-basket acknowledge refusal shown in English: not reproduced (every caller shows the server's
  localised reason; every key on the path has French); needs the screen and the message.
  (3) Patient views still sending withheld keys as null, pinned in `NULL_KEYS_PENDING`
  (`PatientReachableStaffFieldGuardTest`): imaging order/report, procedure, ultrasound order/report,
  referral, consultation, consent.
  (4) `maternity.ts:350` filters a patient name raw through a method call (person-search guard blind spot);
  `organization-list.html:102` contact e-mail on phones not checked; /billing and the /prescriptions
  drawer at 1024 px hide « Statut » (red on develop too in the agent container); the `aria-controls`
  allowlist entries (waitlist-panel, appointment-form, medication-catalog); `HospitalScopeResponses.java:96`
  English literal; `dashboard.ts` `acknowledgeAlert` hides the server's reason.
- **SMS session 2026-12-12 residuals (fix/sms-session-2026-12-12), noted, not fixed there.**
  (1) D-SMS-5 sibling: the two native patient apps (`patient-android-app` `AccountRepository.fromLink`,
  and its iOS twin) accept a pasted reset or activation link and take whatever follows `token=` as the
  token; the portal now drops sentence punctuation trailing a link token (`link-token.ts`) and the reset
  SMS ends with its link, but the apps should drop it too (CI is the only Swift compiler; own PR).
  (2) D-SMS-1: records whose phone was corrected at the desk BEFORE this fix still have an account that
  carries the old number. The desk cannot align them (the account follows the record only when it
  carried the record's previous number): an administrator edits the account's phone. No bulk
  repair was written: which of the two numbers is right is a call to make record by record. Also open:
  a record that follows its account's phone (administrator edit) gets no "Patient demographics updated"
  audit row of its own, only the account's; and the notice to the previous number is sent on the request
  thread and is not counted against a per-staff cap.
  (3) D-SMS-5: a username reminder by SMS (`sms.username.reminder`) carries the username as chosen, which
  may hold `.`, `_` or `-`; it is not a link and nothing parses it, so it was left as is.
- **C14 instrument outbox concurrency follow-up (PR #1125; inspected `8adc229e`, `hospital-core/src/main/java/com/example/hms/repository/InstrumentOutboxRepository.java:56`, `service/integration/InstrumentOutboxDispatchService.java:54`, `service/scheduled/InstrumentOutboxDispatchScheduler.java:30` under the same package).** `InstrumentOutboxRepository.findDispatchable` has no row claim/lock; `InstrumentOutboxDispatchService.dispatchPending` sends before persisting ACK. The scheduled caller has ShedLock (`InstrumentOutboxDispatchScheduler.dispatch`), so duplicate sends are not established for ordinary overlapping scheduler ticks. Determine the reachable concurrency/lock-expiry cases and verify durable claim/ACK behavior before closing C8's full-flow gap. No runtime correction is made by the documentation audit.
- **C14 integration replay follow-up (PR #1125; inspected `8adc229e`, `hospital-core/src/main/java/com/example/hms/service/impl/SuperAdminIntegrationMessageServiceImpl.java:87`).** `SuperAdminIntegrationMessageServiceImpl.replay` deliberately records a symbolic REPLAYED history row for a FAILED original; it neither resends through a connector nor transitions the original to prevent repeated requests. Define and test connector resend and original-request idempotence before treating C9 as real delivery evidence. Existing behavior is recorded as a capability gap, not a newly introduced regression.

- **QA round 19 residuals (fix/r19-scheduling-frontdesk-billing).**
  (1) D1093: the two native patient apps (`patient-android-app`, `patient-ios-app`) book and reschedule
  through the same endpoints with a free time; the server now refuses any time that is not a published,
  free slot (`portal.booking.notAPublishedSlot`), so the apps must offer the slots of
  `GET /me/patient/booking/hospitals/{h}/departments/{d}/slots?date=` and
  `GET /me/patient/appointments/{id}/reschedule-slots?date=` instead of a time picker (CI is the only
  Swift compiler; own PR). (2) A hospital with no session templates offers no online booking at all now
  (the desk books as before); the clinics must generate slots before patients can self-book.
- **QA round 18 residuals (fix/r18-billing-pharmacy), noted, not fixed there.**
  (1) *(Fixed by fix/r19-scheduling-frontdesk-billing, QA D1069 round 19: the reason is mandatory on the
  dispense cancel, kept on the dispense and the voided payment, asked for in the dispensing panel.)* D1069 sibling: cancelling a completed dispense (`POST /pharmacy/dispense/{id}/cancel`) voids its payment
  (refund due) and puts the stock back with no reason asked; the ledger and the payment store the English
  literals "Dispense cancelled ..." (read through the register's reason labels). Needs a reason field in the
  dispensing cancel panel and on `DispenseCancelRequestDTO`, stored on the payment void and the ledger row.
  (2) D1084 sibling: at the round-18 merge (#976) `PdfInvoiceService` was confirmed to print dates only
  (`PaymentTransaction.paymentDate` is a `LocalDate`), so no billing time reaches `PdfLabels`. Still owed:
  `PdfLabels.fmt(LocalDateTime)` serves the clinical PDFs (`PatientRecordPdfService` "generated at"
  `LocalDateTime.now(ZoneOffset.UTC)` and chart rows, `WristbandPdfService` specimen collection time) in the
  server's zone; give them the hospital's zone, then delete the `PdfLabels` pin in `ServerComposedTimeGuardTest`.
  (3) D972: an ultrasound order has no encounter link, so it cannot reach the visit invoice; it needs a charge
  at completion (as `DeliveryChargeService` does for a birth) or an encounter column.
  (4) D972 decision recorded: an in-house specialist consultation and an immunization are not separate visit
  lines (`BillableOrderRegistryGuardTest.NOT_BILLABLE`); a hospital that charges for them records the service
  on the visit. Revisit if the user wants them billed by default.

- **QA round 16 residuals (PR #972 review round 8), noted, not fixed there.**
  (1) The slot inventory and the overlap rule disagree on RESCHEDULED: the
  status action releases the inventory slot, while `holdsSlot()` keeps the
  row's time held, so the picker can offer a time the booking then refuses
  (pre-existing; decide which one is the truth). (2) The desk reschedule
  modal sends SCHEDULED, which NO_SHOW cannot reach (its only exit is
  RESCHEDULED), so a missed visit can be moved only through the API
  (`PUT /appointments/{id}` with status RESCHEDULED). (3) A demographics PATCH
  or PUT that renames the patient leaves the linked login account's
  `User.firstName/lastName` unchanged. (4) The portal profile's phone
  uniqueness (D113, `existsByPhoneNumberPrimaryAndIdNot`) compares the stored
  string exactly, so a legacy national-format holder is not seen; the rule
  itself is in question now that the desk records shared family numbers.
  (5) Fixed in #972 round 10 (a short number lists every holder). (6) The phone match is a
  sequential scan; a stored digits column with an index needs a migration.
  (7) Fixed on qa/r16-combined with (13) below.
  (8) The D919 "scoped onlyDeleted is an empty page" rule lives in both
  `UserController` and `UserServiceImpl`; keep it in the service only.
  (9) Blob downloads revoke the object URL right after `click()` (billing,
  governance, the check-in receipt); a shared download helper that defers the
  revoke would cover every caller.
  (10) Round 13: a phone the facility rule cannot normalise is stored as
  typed (as on develop); refusing it at the desk is a product decision.
  (11) A missed visit moved back into a slot-holding status does not re-link
  the recall the no-show reopened. (12) `PatientMatchKeys.samePhone` (full
  match) and `PhoneNumbers.isSameSubscriber` (last 8 digits) define "same
  subscriber" differently; one definition should serve both.
  Remaining after round 18 (#972, bounded by the coordinator):
  (13) ✅ FIXED on qa/r16-combined (2026-10-28): the audit's PATIENT
  resource name (phone, email, full name, MRN) resolves by the request's
  patient id, else only among patients actively registered at the event's
  hospital, and only when exactly one matches; no hospital or two holders
  leaves it unresolved. Same class fixed in the patient's own booking by
  email (first match → the caller's own record) and the identifier lookup's
  email branch (first holder → every holder, then the hospital filter);
  guarded codebase-wide by `PatientFirstMatchGuardTest`. (14) Recall auto-linking (no recallId) takes any
  open recall of the same department or clinician from 30 days before its
  due date, so an unrelated visit there can close it on completion; decide
  the targeting rule with the clinic. (15) PATCH identity fields (name, DOB,
  sex) are open to every role the endpoint admits and change the shared row
  for every hospital; gender is free text up to 10 characters (as the PUT).
  (16) `appDialogFocus` closes the whole dialog on an Escape meant for a
  suggestion list inside it (walk-in, recall). (17) The duplicate check's two
  Page searches each run an unused COUNT; a Slice/List variant would drop
  them. (18) The check-in copay receipt hard-codes the French "recu-" file
  prefix.

- **QA D899 residual (round 15): the stock check counts expired lots.**
  Stock routing now resolves a free-text order to the shelf by the dispense
  DRUG rule (`fix/qa-r15-clinical-pharmacy`), but its on-hand figure is still
  the inventory item's `quantityOnHand`, which includes lots that have passed
  their expiry date and that the dispense refuses. Owed: count only in-date
  lots with stock (the FEFO query), and decide what a lot-less inventory item
  reports. Not changed here because the same figure feeds the inventory
  dashboard and reorder alerts, and the QA case (300 in-date units reported
  as 0) did not involve an expired lot.
- **QA D901 residual (round 15): the portal cannot record a transfusion
  reaction.** The API now refuses a reaction dated before the administration
  started (`fix/qa-r15-clinical-pharmacy`), but the portal has no
  administration panel: the transfusion page can start an administration and
  nothing more. No list of a patient's administrations, no complete or stop
  action, and the existing reaction modal (`openReaction`) is reached only
  from its spec. Owed: an administrations panel (list per patient via
  `GET /transfusions/administrations/patient/{id}`, complete, stop, and a
  report-reaction action that opens the existing modal), with the onset picker
  bounded by `min` = the administration's start. Not changed here because it
  is a new screen, not a fix: there is no administration list to put a button
  on. Until it ships, the D901 refusal protects API clients only.
- **QA D912 residual (round 15): a reopened encounter, lab order or prescription
  has no MRN on its chip.** Every hand-written patient picker now names the
  patient by this hospital's MRN through the shared `patientSubline`
  (`fix/qa-r15-clinical-pharmacy`), and a reopened admission, discharge, imaging
  or ultrasound order carries the row's `patientMrn`. `EncounterResponseDTO`,
  `LabOrderResponseDTO` and `PrescriptionResponseDTO` carry no MRN, so their edit
  forms fall back down the same rule: a reopened encounter shows the row's
  email, else its phone; a reopened prescription its email; a reopened lab
  order the name alone (QA D527 keeps the email off lab orders). A reopened
  birth plan or obstetric history also shows the name alone; their rows carry
  no MRN either.
  Owed: a hospital-scoped `patientMrn` on those DTOs, resolved the way
  `AdmissionMapper.resolvePatientMrn` does, and passed into the chip as
  discharge does. Not changed here because each mapper serves list endpoints and
  reading the patient's hospital registrations there needs a fetch plan, not a
  one-line mapping.
- **QA D911 (round 15): the remaining English success messages.**
  `DELETE /users/{id}`, the profile image upload and delete, and the MFA
  enrolment check now answer in the reader's language from the backend
  bundles (`fix/qa-r15-admin-security`). Owed, same shape and cheap each but
  outside the account area: `AuthController` ("Logged out successfully.",
  "Email verified successfully."), `OrganizationController` ("Default security
  policies applied successfully"), `LabTestDefinitionController` and
  `LabTestValidationStudyController` ("Deleted successfully."),
  `PatientController` ("Diagnosis removed successfully."). The portal shows its
  own toasts for these, so nothing reads them on screen today.
- **QA D907 (round 15): the user directory's role column after a deactivation.**
  Deactivating a staff record now switches off the person's roles at that
  hospital and leaves the account on (`fix/qa-r15-admin-security`), so /users
  rightly still reads "Actif". Owed: its role column comes from the legacy
  `user_roles` links (`UserMapper.toSummaryDTO`), which a deactivation - of a
  staff record or of an assignment - never removes, so a nurse with no active
  role anywhere still reads "Infirmier(ère)" there. Reading the role from the
  active assignments is a query change on the paged directory (one join per
  page), not part of the deactivation.

- **QA D907 (#968 review): staff records and their assignments drift apart the other way.**
  A staff deactivation now switches the roles off and an assignment coming
  back on brings its staff record back; /staff shows a record inactive while
  its role is off (`fix/qa-r15-admin-security`). Owed: switching an assignment
  off directly (PATCH `/deactivate`, `DELETE /assignments/user/{id}`, the
  provider staff page) leaves `staff.active = true` in the database, so the
  `...ActiveTrue` staff queries behind `/staff/hospital/{id}/active` and the
  staff validators still return that person. Either retire the linked staff
  record on every assignment switch-off, or filter those queries on the
  assignment. Also owed: `POST`/`PUT /staff` check the caller's read scope
  (any role at the hospital), not that they administer it; only the
  switch-off path now requires an administrator of that hospital.

- **QA D868 (round 14): a permission catalogue the roles page can edit.**
  The roles page now titles a system role in the reader's language and says
  "built-in access" instead of "0 permissions"; the permissions dialog
  explains that there is no catalogue and offers no save
  (`fix/qa-r14-access-admin`). Owed: `/api/permissions` is empty because
  access is decided by role codes in `@PreAuthorize` and `SecurityConfig`,
  and `security.permissions` rows hang off one assignment each. A catalogue
  that an administrator edits per role (and that the guards then read) is a
  new authorization model, not a fix to this page.
- **QA D851 (round 14): the partner connectors have no row in the integration console.**
  History, re-sync and test connection now know every integration the console
  lists, and each row says which of the two actions it has, so the console
  shows only buttons that work (`fix/qa-r14-platform-integrations`). Owed: the
  four partner connector stubs (`partner.nhis`, `partner.nhia`,
  `partner.cnamgs`, `partner.mutuelle`) register a probe and a re-sync but no
  inventory row, so those actions are reachable by URL only. Listing them is a
  new console section (names, provider, per-organization status for a payer
  that is not configured yet), not the defect, which was about the four rows
  already listed.
- **QA D855 (round 14): the scheduled-report e-mail itself is in English.**
  A malformed recipient is now refused at creation and before a run, in the
  admin's language, on the recipients field (`fix/qa-r14-platform-integrations`).
  Owed: the subject and body of the e-mail the run sends are still built in
  English in `ScheduledReportService`; translating them needs a language per
  report definition (the recipients are not users with a stored locale), which
  is a new column and a choice on the form.
- **QA D819 (round 13): the reverse of the patient-only-account rule.**
  Every path that writes `Patient.user` now refuses a staff account or one
  already linked to another record (`PatientAccountLinkGuard`, 409 on
  `userId`; `fix/qa-r13-patients-encounters`), and
  `ops/d819_staff_linked_patients_report.sql` lists the existing staff-linked
  records for the operator (relink or delete is a decision per row). Owed:
  `POST /assignments` can still grant a staff role to an account that is
  already a patient's login, which reaches the same state from the other
  side. Refusing it is a product decision (an employee registered as a
  patient with their own e-mail must then get a second account, and staff
  onboarding by licence may land on that account), so it is a new rule for
  the assignment flow, not a fix to the patient paths this defect named.
- **QA D810 (round 13): a record-a-prenatal-visit flow.**
  The prenatal calendar now books each unplanned recommended visit (a
  "Planifier" link to the appointment form, prefilled with the patient, the
  day and an antenatal reason the scheduler counts), and says how a booked
  visit is recorded (check-in on the appointment opens the consultation)
  (`fix/qa-r13-maternity`). Owed: there is no antenatal-visit record (fundal
  height, fetal heart, presentation, oedema, BP and weight trend per visit,
  linked to the pregnancy) and no screen for it; the backend has no entity or
  endpoint for one, so it is a new module, not a bug fix.

- **QA D813 (round 13): the native apps do not read why a refill is blocked.**
  The portal now names a controlled medicine's refusal as controlled, on the
  row (`refillBlockedReason` on `GET /me/patient/medications`) and in the
  refill refusal (`patient.refill.controlled`), in the same words
  (`fix/qa-r13-portal-admin`). The Android and iOS apps decode neither
  `refillable` nor `refillBlockedReason`: they still offer the refill on a
  controlled medicine and show the server's refusal, which now names the right
  reason. Owed: decode the field and say it on the row. Deferred because it
  is a change to both store apps and their release, not to the portal.
- **QA D793/D799 (round 12): an administration-time allergy acknowledgement.**
  The beta-lactam cross-reactivity advisory now shows at prescribing, on
  every edit, at the signature, on the eMAR row (queue chip, a card before
  the scan steps), in the bedside verify answer (`cdsAdvisories`, allPassed
  unchanged) and in the nurse station's Give prompt
  (`fix/qa-r12-discharge-safety`). Owed: an order the prescriber signed over
  a DIRECT allergy match (the block, overridden with a reason) still reaches
  the eMAR with no banner, and no screen records that the nurse read an
  advisory. A recorded acknowledgement (screen step, API field, audit event)
  is a new eMAR feature, not a bug fix.

- **QA D800 (round 12): the one-open-stay rule is a check, not a constraint.**
  The re-test's "second ACTIVE admission" was another patient's stay:
  `GET /admissions` ignored `patientId` (now honoured, with the
  `startDate`/`endDate` window it also ignored), and every stay-opening path
  checks `existsOpenAdmissionForPatient` (`AdmissionCreationGuardTest`).
  Owed: the HL7 A01 auto-create runs in a REQUIRES_NEW transaction under the
  demographic upsert, so it cannot take the patient row lock the in-app
  admission takes (it would wait on its own outer transaction); an A01 and
  an in-app admit for the same patient in the same instant can both pass.
  The fix is a partial unique index on open stays (a migration, after
  closing any existing duplicates) or a shared advisory lock, not a patch
  of this round.

- **QA D711 (round 10): one stored note row per daily progress entry.** The
  encounter note is one row per encounter (`uk_encounter_note_encounter`,
  `@OneToOne`), and signing, co-signing and addenda are keyed by encounter.
  Fixed in `fix/qa-r10-inpatient-meds`: on a stay, each `POST /notes` is a new
  entry (no section of yesterday's entry carries over, the history row is
  `NOTE_CREATED`, every earlier entry kept whole in the note history). Owed:
  a progress-note model with one row per entry, listed and signed per entry,
  which is a schema change and a new notes screen, not a bug fix. Until then
  a signed entry still closes the stay's note (next entries go in addenda).

- **Claude PR review script (#924), round-5 findings, capped by the user 2026-10-23.**
  None is a logic or security bug in the product; all are about the CI
  helper itself: (1) a failure note can push most of a previous review past
  the comment size limit; (2) truncation can cut off the "not reviewed"
  notes; (3) `fit()` can still return a selection over the token budget when
  counting is approximate (the API then 400s and a failure note is posted);
  (4) the head SHA is read live instead of from the event payload, so a
  push during a run can be labelled with the newer head; (5) a PR with only
  generated files still calls the model; (6) tests for those cases.

- **QA D972 — clinic-to-billing hand-off at checkout (round 16, branch B
  prepared the producer; the consumer is owed).** A checked-out visit creates
  no charge: only the copay invoice exists, and only maternity delivery posts
  lines automatically. `EncounterServiceImpl.checkOut` now publishes
  `com.example.hms.event.EncounterCheckedOutEvent` (ids and scalars only:
  encounter, code, patient, hospital, department, provider staff, encounter
  type, checkout time, the visit's non-withdrawn prescription ids, its lab
  order ids and procedure order ids). Owed: a billing listener
  (`@TransactionalEventListener(phase = AFTER_COMMIT)` + `REQUIRES_NEW`, the
  `DeliveryChargeService` idiom) that turns it into draft charges on the
  visit's invoice from the hospital's price list, idempotent per encounter
  (a unique key on the encounter id so a replayed event never bills twice),
  and a test that a failed charge never rolls the checkout back.
- **Round 16 branch B follow-ups that live in other branches' files.**
  (1) The nursing-notes panel (`encounters/nursing-notes-panel`, D927) is in
  the encounter detail only; the patient chart (`patients/patient-detail`)
  should embed `<app-nursing-notes-panel [patientId]>` too. (2) The ward
  vitals dialog in `nurse-station.html` has no pain field (D989 note), and
  the chart's vitals list shows the localised `notes` text, not a structured
  pain score (a `pain_score` column like `postpartum_observations` would let
  every screen format it). (3) The treatment-plans page still offers Edit on
  a colleague's plan; the server now refuses it (D930 class), so the button
  should be hidden for non-authors. (4) Author checks still missing on
  documents owned by other branches, found in the D930 audit: an unsigned
  prescription draft can be rewritten or deleted by any prescriber
  (`PrescriptionServiceImpl.update/deletePrescription`), a lab order can be
  hard-deleted by anyone at the ordering hospital
  (`LabOrderServiceImpl.deleteLabOrder`), an imaging report draft can be
  edited, signed or voided by any clinician (`ImagingReportServiceImpl`), an
  imaging order can be cancelled through `updateOrderStatus` by anyone in
  scope, and an ultrasound order update has no author check. Admissions,
  problems, allergies and family/social history are left team-owned on
  purpose (the ward team acts on them). Procedure orders: DECIDED by the user
  2026-10-28 ("as it works in real hospitals"), applied on
  fix/r17-review-976: an order belongs to the clinician who placed it.
  Cancelling it (POST /cancel, or CANCELLED through the update) is the
  ordering clinician's, a physician's of that hospital for a nurse's or
  midwife's order, or a super-admin's in global view (translated 403
  `procedureOrder.cancelForbidden` otherwise); the care team still records
  execution (schedule, pre-op steps, start, complete, postpone, consent,
  site marking); a cancelled order stays locked with its first stamp. The
  order has no clinical-content edit and no signature step today, so there
  is nothing else to gate; the portal's cancel button is role-level only
  (the response carries the ordering staff id, not a user id, so an exact
  author gate needs a server-computed flag). (5) D1003: the CVX code
  stays a required typed field because the DHIS2 ADX export counts doses by
  it; the PEV vaccine list offers names only. A vetted PEV-vaccine to CVX
  table (supplied by the user, never invented) would let the form fill the
  code. (6) D930: a draft discharge summary is editable by the visit's
  treating doctor, but finalize still requires the discharging provider
  (QA D503), who is the visit's clinician of record and may be the nurse
  who opened it; the Résumés tab shows the buttons to the discharging
  provider only. Checkout should name the treating doctor as discharging
  provider. (7) D961: the certificate's examination date is the visit's
  date on the server clock (UTC); right for UTC+0 hospitals, a day early
  for a past-day visit at a UTC+1 hospital until hospitals carry a zone.
  (8) Review round 7 of #971, deferred (not logic or security breaks):
  the certificate button is offered to every doctor on a seen visit while
  the server lets only the treating clinician sign (the refusal is readable
  in the dialog; an exact gate needs a server-computed flag on the
  encounter); a sick-leave start date has no upper bound (the maximum
  offset after the visit is a clinical policy for the user to set); the
  checkout diagnosis prefill takes problems reviewed on or after the visit
  day with no upper bound (problems carry no encounter link; the prefill is
  editable); efficiency: `DischargeSummaryServiceImpl.toDto` runs the
  author rule per list row (role lookups and an exists query per draft),
  `publishCheckedOut` runs three id queries with no listener yet, and
  `BpaRuleEngine.buildContext` loads the due date for every non-male
  patient even when no BP reading is hypertensive; "who is a physician"
  is computed in `EncounterServiceImpl.isPhysicianAt`,
  `DischargeSummaryServiceImpl.isPhysician` and the token-based
  `callerIsDoctor`, which should share one helper.
  (9) Review round 9 of #971, deferred: `issuing_hospital_id` (V240) has
  no foreign key or index, so a removed hospital would leave a dangling id
  and a 500 on the document read; V240 may already have run on dev from an
  integration branch, so the FK needs its own migration (next free number)
  rather than an edit; the certificate endpoint admits ROLE_DOCTOR only,
  while checkout ownership counts physicians and surgeons as doctors
  (DECIDED by the user 2026-10-28, applied on fix/r17-review-976: any
  licensed physician at the visit's hospital signs - doctor, physician,
  surgeon, anaesthesiologist, radiologist, `RoleValidator.
  LICENSED_PHYSICIAN_ROLE_CODES`; never a nurse, midwife, receptionist or
  admin; the endpoint, the service and the portal button share the list);
  the maternity screens show a gestational age up to 44 weeks while the
  pregnancy-hypertension card stops at the due date + 14 days (42 weeks);
  the nursing-notes panel on a closed visit reads the 50 newest notes and
  keeps the visit's days, so a visit followed by more than 50 later notes
  shows none of its own until `GET /nurse/notes` takes a date range.
  qSOFA scores the worst reading in its window for mentation, as it
  already did for RR and sBP (a rule-wide design, not changed here).
  (10) Review round 10 of #971, deferred: the EMERGENCY "dated today"
  test and the certificate's examination day compare the server's date
  (UTC) with a form date sent as local midnight, so at a UTC+1 hospital a
  visit for today reads as yesterday (Burkina Faso is UTC+0; the fix is a
  zone per hospital, as in (7)); a discharge-summary draft keeps its
  provider when the visit's clinician of record is reassigned and the visit
  is completed again (before #971 checkout re-homed it every time; who owns
  a draft after a reassignment is a rule to decide, not re-homing that
  would undo a covering doctor's ownership).
  (11) Review round 11 of #971: a treatment plan's author still cannot hand
  it to a colleague (the D503 rule on develop already refused naming
  someone else as author; #971 only stopped a colleague from taking a plan
  over), so the plan form's author picker can only fail: hide it, or decide
  a hand-over rule.
  (12) Review round 12 of #971, deferred: checkout still writes the visit's
  closing fields (diagnoses, follow-up, summaries) into an existing draft
  held by another doctor, as it did before #971 (it no longer changes the
  draft's owner); whether checkout should leave another doctor's draft
  alone, or append, is a workflow decision, and refusing it would break
  checkout. A transcribed vaccine dose (D1003) records no staff member,
  since `administered_by` was its only actor column; a `recorded_by`
  column (new migration) would keep who entered it, beyond the write-audit
  row. The certificate dialog's default start date is the browser's day of
  the arrival, the server checks its own (the zone item in (10)).

### Execution plan (2026-09-26)

The roadmap above is done except #46 (deferred by the user). What remains is
this section. It is worked down in **batches of five or six PRs**, each off
develop in its own worktree, never stacked, each a draft until the
coordinator has reviewed it at its current head. A batch lands (and is synced
to prod when the user says "sync") before the next one starts. Batches are
chosen so no two PRs in one batch touch the same files. **Fix PRs in a batch
do not edit this file**; the coordinator records what each one closed in one
tasklist PR per batch, after they merge, so no two PRs append to the same
bullet (a local merge has silently dropped appended text before).

**Batch 1 — done (#771-#776, merged 2026-09-26).** #776 closed the `/users`
account takeover and, found in its own review, the admin-register escalation
(any doctor, nurse or midwife could mint a SUPER_ADMIN); #774 the FHIR
`Patient` 500 and the per-hospital MRN disclosure the fix would otherwise
have switched on; #773 EMPI's unverified global view and its pre-commit
Kafka events; #775 lab results loaded across every hospital; #772 the
skill's coordinator mode; #771 this plan. Each source bullet below says what
it left.

**Batch 2 — done (#778-#787, merged 2026-09-27).** #778 the one-resolver
design (`docs/security/tenant-resolution.md`, no code); #783 the
patient-ownership sweep (13 reads by patient id, plus released-only imaging
and ultrasound reports for patients and a staff scope on the ultrasound by-id
reads); #780 the Keycloak converter (realm roles only, then `RoleExpansion`); #779
the prescription staff-owner read and its null-scope pass; #781 the
`/users` directory scoped to the caller's hospitals and a self email change
refused; #782 the inbound A40 merge, which had never worked end to end (every
A40 that passed the gate failed, since #527). Four follow-ups those PRs found
landed the same day: #784 the verified self-service email change (V166),
split out of #781; #785 the unguarded `/patients-v2` surface removed and #786
CDS Hooks held to clinicians and a readable chart, both from #783's
out-of-scope list; #787 the imaging-order writes held to the acting hospital,
from #778's D13. Each source bullet below says what it left.
- **~~TOTP codes have no replay protection within the ±30 s window.~~ Done (#853,
  round 4, V183 `last_totp_step`).** A code is accepted once, by a conditional
  update that claims its time-step, at login and at every step-up. One deliberate
  exception: the code that confirms an enrolment is not claimed, so the sign-in
  the portal sends the user to next accepts it once.
- **~~Patient-admitting reads by patient id with no ownership check.~~
  Closed by #783** (2026-09-27): on the 13 reads its sweep found, a
  patient-only caller reads only their own rows and another patient's id
  answers exactly like an unknown one; `PatientSubjectReadCoverageTest` makes
  every new PATIENT-admitting GET with a path variable register with the guard
  or give a reason. What it left (the staff-owner fallback on those reads,
  the existence oracles on birth plans, high-risk plans, insurance, booking
  and the portal row-id endpoints, and insurance on Keycloak) was closed by
  #788 (2026-09-29); the CDS Hooks and `/patients-v2` holes its sweep found, by
  #786 and #785. What it was:
  `GET /consultations/patient/{patientId}` admits `PATIENT` and passes the id
  straight to `getConsultationsForPatient`, so a patient holding a
  hospital-scoped `ROLE_PATIENT` assignment reads other patients'
  consultations at that hospital. #770's review reported the same shape for
  imaging, procedure and ultrasound orders by patient; not yet verified one by
  one. Sweep every endpoint whose `@PreAuthorize` admits `PATIENT` and takes a
  patient id. First in this batch.
- ~~`updateUser` has no username uniqueness check~~ — closed by #776
  (`requireIdentifiersFree`, case-insensitive, deleted accounts included, on
  both the admin and self paths). Existing case-variant rows are not
  repaired.
Moved to batch 3 (behind the design): the resolver unification itself, stale
JWT hospital claims, the authority-derived `ctx.isSuperAdmin()` and
`CrossTenantReadAudit`, and the dead `hasAuthority` clauses with their ratchet.
- ~~One tenant resolver~~ — closed by #789 (2026-09-29; see "Two tenant
  resolvers disagree" below). As planned: `RoleValidator.requireActiveHospitalId()` and
  `ControllerAuthUtils.resolveHospitalScope` agree on super-admin semantics;
  step 4's authorities-only global view goes; the raw-context readers
  (seven in `fhir/**` alone) delegate. Design first, then one PR.
- ~~Hospital claims in the JWT go stale, and there is no deterministic primary
  hospital.~~ Closed by #789: both filters build the context from the live
  assignment table on every request, and several hospitals with none named is
  a 400, never "the first row" (the `primaryHospitalId` claim is still issued,
  as a UI hint only).
- ~~`ctx.isSuperAdmin()` is authority-derived, and `CrossTenantReadAudit` skips
  the two cases most worth tracing.~~ Closed by #789 (see the two bullets at
  the end of this file).
- ~~`KeycloakJwtAuthenticationConverter` flattens every realm client's roles and
  skips `RoleExpansion`~~ — closed by #780 (realm roles only, expanded as on
  the password path; an HMS-named client role is dropped with one WARN); #789
  then strips a `ROLE_SUPER_ADMIN` that no live assignment backs, in both
  filters. Role equivalence between layers is still a product decision (the
  two role-equivalence bullets below).
- ~~235 dead `hasAuthority(...)` clauses, and a ratchet pairing every
  `@PreAuthorize` with its `SecurityConfig` matcher.~~ Both closed by #789
  (see the two source bullets).
- ~~Staff who are also patients: the prescription twin of #754.~~ Closed by
  #779 (see the source bullet).

**Batch 3 — the resolver, then pharmacy and lab, finished — done** by #789
(the resolver, 2026-09-29), #788 (the per-endpoint access fixes, 2026-09-29)
and #790 (pharmacy, lab, HL7 and the migrations, 2026-10-03); the A40 item by #782
in batch 2. The two queued migrations are V167 (no-show) and V168 (HL7
casing), not V165/V166: V166 went to #784, and V165 and V174 were never used.
As planned: The security
items moved from batch 2 above come first, led by the one-resolver PR that
follows the design document. **Pulled forward into batch 2** because it may be
a prod outage (`fix/hl7-a40-merge-scope`): **inbound HL7 A40 merges may
fail on prod today, before any tenant logic.** `MllpInboundMergeServiceImpl
.processMerge` calls `empiService.mergePatients` with no `HospitalContext`
and no authentication, and `requirePatientInTenant` calls
`requireActiveHospitalId()`, which throws `HOSPITAL_CONTEXT_REQUIRED` on a
thread with neither (`requirePatientInTenant` landed 2026-08-20, six days
before inbound A40 shipped), and since #773 even a null scope is refused
without a verified super-admin, so `processMerge` answers REJECTED_INVALID
(AE) to every A40. The #527 entry's "every EMPI tenant guard is a no-op on
an MLLP thread" predates `requirePatientInTenant` and is no longer true.
Found reviewing #773; unverified end to end —
prove it with a test through the real dispatcher and EMPI, then decide how
the MLLP thread supplies the receiving hospital. Then the items under "The pharmacy and
laboratory flows: what wave 2 left underneath it" that remain unowned; the
reference range a patient is shown; the HL7 residuals (#753's deferred list,
the A40 rollback-only trap, unbounded demographics and OBX-5); and the two
migrations queued during the wave — the partner no-show column and the HL7
casing backfill. The no-show reason exists in TWO encodings: rows written
before #740 carry the English literal `"Partner no-show: "`, rows since carry
the `[PARTNER_NO_SHOW]` marker written by `PartnerNoShowReason`. The
migration must convert both, and #740 explains why matching the literal
alone is ambiguous against free text. Pre-allocate: **V165** and **V166**.

**Batch 4 — patient apps — done by #791 (2026-10-03)**, parity phases 3 and 4
included, on both apps; push is dormant (no device-token migration, no
credentials, see the new bullets). As planned: SSO chat cannot resolve the user id; sign-out does
not revoke the session; no `Accept-Language` and English error text in the
French build; raw enums on the health-records screens; chat attachments,
mark-read and the raw timestamp; the pre-brand blue theme. Then parity
phase 3 (account flows) and phase 4 (push, chat attachments, Spanish).

**Batch 5 — translations and portal quality — done by #791 (2026-10-03)**,
except what its source bullets say it left (234 traced raw-enum sites, 121
components still Eager, HAPI and iText). As planned: 237 enum fields without
`| enumLabel`; 219 `ResourceNotFoundException` prose keys; 46 bundle values
with destroyed accents (restore from a verified source, never guess);
`BusinessException` resolving no keys; the non-reactive `role-context` stub;
the Angular 22 / Spring Boot 4.1 pins.

**Batch 6 — data integrity and operations — done by #790 (2026-10-03)** and #791
(the mobile release runbook); the dev orphans and the Play privacy-policy
URL wait on the user. As planned (V169's scan counts 36, not 37): 37 tables with `patient_id` and
no foreign key, and the orphans already on dev; encounters outliving their
attending's assignment; outbound mail on the request thread;
`LoginAttemptService` per-JVM lockout; the Play Store privacy-policy URL; the
mobile release runbook.

**Needs a decision from the user before it can be scheduled:** French
"publier" vs "valider" for lab release; whether a clinician sees a
preliminary value before release; `patient_diagnoses` has no `hospital_id`
(add the column, drop the read, or accept); whether any external system uses
FHIR on prod (lab and reception roles are now refused); a hospital switcher
for users who are not super-admins; #46 kiosk check-in. The two clinical
questions below need a clinician, not an engineer. (2026-10-04: #790 took the
first `patient_diagnoses` option, V171; the others are still open, and the
batches added more, each recorded on its bullet. 2026-10-07: the user's
2026-10-04 decisions D1-D5 are recorded below the batches.)

**Outside the plan, merged meanwhile.** #795 (2026-10-03) made develop compile
and pass again after #788 and #789, each green alone, merged into a
combination that did not build, and fixed the defect the combination exposed:
since #789, every patient was refused their own insurance (403). #806
(2026-10-03) restored `@angular/cdk` and `@angular/material` 22.2.0 in
`package.json`, which GitHub's "Update branch" on #802 had left at 22.1.7
while the lockfile moved, so `npm ci` failed on develop. #807 (2026-10-04)
fixed the Platform Management page's defects D1-D13 and made every
platform-registry write SUPER_ADMIN only (a hospital admin could link,
disable or delete another tenant's integration). Dependabot #796, #798, #800, #801,
#802 and #803 (2026-10-03); the Angular group bump left two deprecated
packages (new bullet).

**Pharmacy and lab residuals — done (#811-#823, merged 2026-10-06 and
2026-10-07).** Not a planned batch: the residuals #790 and the user's
2026-10-04 decisions left on the pharmacy/lab initiative, each off develop.
#811 records a lab order only under an assignment the ordering clinician
holds, active, at the order's hospital, in a lab-ordering role (derived when
the portal sends the wrong one of the clinician's own, refused with
`assignment.notfound` when it names someone else's). #812 tells the
prescriber a partner's SMS accept, refusal and dispense and the 4-hour
timeout; an SMS refusal or a timeout clears the pharmacy, as the staff
refusal does; and a withdrawn prescription (CANCELLED or DISCONTINUED) is
final: its PENDING partner offers close, every partner holding an offer is
told by SMS, no late reply, sweep or staff partner endpoint moves it, and
`PUT /prescriptions/{id}` refuses any status but the other withdrawn one
(`prescription.withdrawn.final`), so it cannot be reopened. #813 the
education unique key (V176). #814 message-content retention on
`integration_message_event` (V177). #816 the dead PATCH matcher on lab paths
(audit B17), with a test pairing that matcher with the lab controllers. #817
the HTTP HL7 ingest's order-existence oracle. #818 a refused prescription SMS
is committed and retryable (`TRANSMISSION_FAILED`), and
`REQUIRES_EXTERNAL_FILL` is gone from the backend, the portal and both apps.
#819 a result in no configured unit is not graded, alerted on or
auto-released, and the HL7 parser stores OBX-6's identifier, decoded. #823
HL7 escaping both ways, which #819's decoded units needed on the way out: text
is text (stored values are plain text, the wire carries the escapes,
`decode(encode(x)) == x`, and no stored value can put a CR, an LF or an
unescaped delimiter on the wire). #820 closed Dependabot alerts #268 and #269
(`qs` 6.16.0, through the `overrides` pin) and took `proxy-addr` 2.0.8 and
`source-map-js` 1.2.2 (`npm audit --omit=dev` reports 0). #821 removed the
170 committed JWTs (all expired) from 28 `.http` files and the Swagger text,
for secret-scanning alert #53. Dependabot security bumps #809 and #810 merged
straight to main on 2026-10-05 (new bullet: security updates ignore
`target-branch`); #815, the first back-merge, was closed and superseded by
#822, which merged main into develop. Each source bullet below says what its
PR left; what had no bullet is new at the end of the items.

**User decisions of 2026-10-04.** Recorded here and on their bullets.
- **D1:** a lab result whose unit matches no configured range is not graded,
  is never auto-released, and is labelled ("Not graded: units differ"). A
  range's effective unit is its own unit, else the test definition's; a
  result with no unit is in the test's unit (#819, refined in its review).
- **D2:** `TRANSMISSION_FAILED` is used (a refused prescription SMS);
  `REQUIRES_EXTERNAL_FILL` is removed (#818).
- **D3:** message content is kept 180 days, a failed message's for at most
  365; a replay starts its own 180 days; a purged dead letter leaves the
  dead-letter badge (#814).
- **D4:** V176 stops the deploy on duplicate education progress rows; there
  is no automatic merge (#813, confirmed 2026-10-05; prod had 0 rows).
- **D5:** pharmacy as a platform tenant is DEFERRED, deliberately. SMS stays
  the channel between organisations.

Two rules the same PRs settled: a withdrawn prescription is final and cannot
be reopened (#812); in HL7, text is text (#823).

**Next (2026-10-07).** No batch is in flight. main was synced twice since the
last recording: 147332e39 (2026-10-04, develop at #808: batches 2 to 6,
V166-V175) and ce3265e8f (2026-10-07, #809-#822: V176 and V177). Prod is at
ce3265e8f (V177). #823 is on develop only, awaiting the next sync. Next free
migration: **V178**. G15 (a "ready for collection" state) is in progress on
`feat/pharmacy-ready-for-collection`. What remains here is decisions for the
user, data steps, and the residuals each PR recorded (the bullets dated
2026-10-04 and 2026-10-07 at the end of the items).

### The items

- **Chronology rows of another hospital for the visit categories (QA round 16 (D959)).**
  The doctor's chronology now lists diagnoses, lab orders still waiting,
  imaging orders, signed notes with their plan and referrals
  (`VisitTimelineRows`), but only the acting hospital's own rows. Reading
  another hospital's rows in these categories needs the same treatment-
  relationship and sensitive-category accounting the shared categories have
  (E8 #49/#51, decision D3, RECORD_SHARE per source): a problem carries its
  own sensitivity category, a note and a lab order ride on their encounter,
  a referral and an imaging order have neither. Until then they are not read
  across hospitals at all.

- **Invoice adjustments after this round (QA round 16 (D974)).** Discounts,
  waivers and credit notes (V242, `POST /billing-invoices/{id}/adjustments`)
  lower an issued invoice with a mandatory reason, an audit row and the line
  on the PDF; a credit note reverses a line. Still owed: a refund when a credit
  note would leave the invoice below what was already paid (today the payment
  is reversed first), a report of adjustments per period for the
  accountant, and a status of its own for an invoice settled by a waiver
  (today it ends PAID with amountPaid 0: nothing is owed and revenue sums
  amountPaid, but the paid tab and paid counts include it; a WAIVED status
  needs a product decision and a migration of the status column users).

- **~~Device-only history notes are filed under a different identity per login path
  (#709 iOS, #710 Android).~~ Closed by #791** (2026-10-03): both apps resolve
  one HMS user id at sign-in, for every login path, and key the notes on it.
  What it was: the personal notes on My Medical History live only
  on the phone and are keyed by the Keycloak `sub` for an SSO session and by the
  HMS user id for a password login — two different UUIDs — so a patient who
  signs in one day with each button sees the notes vanish and reappear. Chosen
  over a shared bucket, which leaked notes between patients on one phone. The
  fix is one identity for both paths (the HMS user id resolved from `/me` once
  per session, or the `sub` mapped server side), applied to both apps at once.

- **~~Duplicate education progress rows make the client and the server pick
  different rows (#708).~~ Closed by #813** (2026-10-06, V176): the unique key
  on (patient, resource) exists, and, by the user's decision (D4), V176 stops
  the deploy on duplicates instead of merging them (prod and dev had 0 rows).
  Two racing first writes leave one row: the loser rolls back to a savepoint
  and updates the winner's row. Before that: *Partly addressed by #790
  (2026-10-03):* the list,
  the portal write and the staff progress write now pick the same row per
  (patient, resource) (`EducationProgressRows`: most recently accessed, then
  newest, then id), so a rating can no longer land on an invisible row. Still
  open: collapsing the existing duplicates and a unique key. #791 planned that
  as V177 and could not create the migration (refused by the permission
  classifier); merging the rows is a data decision for the user. As first
  written: the list keeps the most recently accessed progress
  row per resource while `PUT /me/patient/education/{id}/progress` writes the
  newest-created one (`findTopBy…OrderByCreatedAtDesc`), so with duplicates a
  rating on a completed item can flip it back to "to read" on the web and both
  apps. Dedupe on the server (unique constraint on patient + resource, merge the
  survivors) rather than in three clients.

- **~~The patient apps send no `Accept-Language`, so every server `message` they
  surface is English (#711, #712 and every earlier screen).~~ Closed by #791**
  (2026-10-03): both apps send the app language on every request. What it was: The apps localise
  their own headline and append the server sentence for HTTP refusals; on a
  French phone that sentence is English. One interceptor per app that sends the
  app language, then the backend's `parseLocale` does the rest.

- **~~Three upload size limits disagree (#713, #714).~~ Closed by #791**
  (2026-10-03): one limit, 10 MB (`FileUploadService.MAX_UPLOAD_BYTES`; the
  413 text and the OpenAPI text name it; the request limit is 11MB), a note
  over the column is a 400 before anything is stored, and the portal refuses a
  file over 10 MB before sending it. `UploadLimitConsistencyTest` holds the
  numbers together; chat attachments keep their own smaller limits. What it
  was: The controller's OpenAPI
  text and `FileUploadService.MAX_PATIENT_DOCUMENT_SIZE` say 20 MB,
  `spring.servlet.multipart.max-file-size` / `max-request-size` are 10MB and
  reject first, and `GlobalExceptionHandler.handleMaxUploadSize` tells the
  patient "5MB". Both apps enforce 10 MiB minus a 64 KiB envelope margin and
  word the refusal as "under 10 MB"; the web enforces nothing client side. Pick
  one number, raise `max-request-size` above `max-file-size`, and fix the
  handler text. Also `PatientDocumentRequestDTO` is built without `@Valid` and
  `notes` has no `@Size`, so only the 2048 column bounds it (a longer note is a
  500, not a 400).

- **~~Mobile sign-out does not revoke the session server side.~~ Closed by
  #791** (2026-10-03): `POST /auth/logout` also revokes the refresh token
  (cookie, else body, only when it belongs to the bearer's user), is public
  and CSRF-exempt so an idle or native sign-out reaches it, and both apps and
  the web portal call it. What it was: `/auth/logout`
  is `.authenticated()`, but the iOS app sends it with `requiresAuth: false`
  so that a 401 on the way out cannot re-enter `refreshTokens()` and loop.
  The request therefore carries no bearer and the server session lives until
  it expires. It was equally unrevoked before (the keychain was cleared
  before the request ran); the loop is fixed, the revocation is not. The fix
  is a way to send one request with an explicit token —
  `APIClient.post(..., bearer:)` — rather than reading the keychain at
  request time. Android has the same shape.

- **~~An SSO session cannot resolve the patient's user id on mobile, so chat
  is unusable under SSO.~~ Closed by #791** (2026-10-03): both apps resolve
  the HMS user id for every sign-in path. Still open: SSO stays off in the iOS
  `Dev.xcconfig` until a TestFlight check confirms a Keycloak token reaches
  chat, and Android's SSO sign-out needs its post-logout redirect allowed on
  the `hms-patient-android` Keycloak client. What it was: `AuthManager.completeSsoSession()` only flips
  `isAuthenticated`; nothing sets `currentUser` or the persisted user id,
  which `/chat/conversations/{userId}` and `/chat/history/{u1}/{u2}` both
  require. Android has the same gap (`tokenStorage.userId` is only written in
  `AuthRepository` on a password login). #690 responded by setting
  `MEDIHUB_KEYCLOAK_SSO_ENABLED = 0` in `Config/Dev.xcconfig` rather than ship
  a TestFlight build whose Messages tab reports "not signed in" to a
  signed-in tester. **This blocks the Phase 3 Keycloak cutover for chat**: it
  needs the HMS `users.id` resolved from the OIDC session (a `/me`-style
  lookup, since the token `sub` is the Keycloak id, not the HMS one).

- **~~The mobile inbox shows a raw backend timestamp.~~ Closed by #791**
  (2026-10-03, localised times on both apps). What it was:
  `ChatConversationSummaryDTO.lastMessageTimestamp` is a Jackson
  `LocalDateTime` ("2026-09-19T10:30:00") and `ThreadRowView` prints it
  verbatim, so every row shows a machine string instead of a localized or
  relative time. Harmless until #690 because the endpoint 404'd and the list
  was always empty. `APIClient` already carries a date decoder that could
  parse it.

- **~~Patient chat attachments are invisible on both mobile apps.~~ Closed by
  #791** (2026-10-03): both apps show photo and voice attachments. What it
  was:
  `ChatMessageResponseDTO` carries `attachments: List<ChatAttachmentDTO>` and
  `ChatMessageServiceImpl.sendMessage` explicitly allows an attachment-only
  message (content may be null), but neither app's `ChatMessageDTO` decodes
  the field. A clinician's wound photo or voice note renders as an empty
  bubble with no way to reach `GET /chat/attachments/{id}/download`. Found in
  the #690 self-review; out of scope there because it is a new capability,
  not a repair. Needs the DTO field, a bubble treatment, and a download path
  on both platforms.

- **~~Opening a chat thread never marks it read on mobile.~~ Closed by #791**
  (2026-10-03, both apps mark a thread read on open). What it was: The backend has
  `PUT /chat/mark-read/{senderId}/{recipientId}` and computes
  `ChatConversationSummaryDTO.unreadCount` from it, but neither app calls it,
  so the unread badge never clears and `chat/unread-count` — which also feeds
  the portal topbar badge — stays permanently inflated for that patient. The
  Messages tab was dead on iOS until #690, so this surfaces for the first
  time in the next release. Note `APIClient` has no request helper for a 204
  No Content response, which is why #690 did not simply add the call.

- **~~Mobile error text is English inside a French UI.~~ Closed by #791**
  (2026-10-03, localised failure text and enum labels on both apps). What it
  was: The new error states
  in the patient apps render `error.localizedDescription`, which resolves to
  `APIError`'s hard-coded English literals ("Server error (404)", "Session
  expired. Please log in again."). A francophone patient sees a French
  heading over an English body. Same layered-French problem the portal
  tracks; the apps need the equivalent of the locale bundles.

- **~~`api.dev.e-keneya.com` is still documented as the dev API host.~~
  Closed by #791** (2026-10-03): the overviews, runbooks, k6 baseline, the
  scripts' usage text, `.env.example` and the App Review note give
  `https://dev.e-keneya.com/api`. Left on purpose: the iOS privacy-policy HTML
  still names the old host (legal text the owner supplies). What it was: The
  name has no DNS record (verified 2026-09-19); the dev API is served
  same-origin at `https://dev.e-keneya.com/api`, which is what
  `environment.dev.ts` already uses via `apiUrl: '/api'`. #690 corrected the
  two mobile apps but left the docs: `docs/hms-stakeholder-overview.md` and
  its French twin, `docs/observability/performance-baseline.md` (the k6
  BASE_URL), and the two Keycloak runbooks
  (`keycloak-realm-sync.md`, `keycloak-env-sync-remediation.md`) all still
  hand out the dead name, so anyone following them gets a DNS failure with no
  hint at the right origin.

- **~~The enum gate cannot see an `enumLabel:` inside a component's inline
  `template:`.~~ Closed by #791** (2026-10-03): both enum gates read inline
  templates through the TypeScript compiler API (`lib/inline-templates.mjs`),
  which surfaced seven sites nobody had seen. What it was: `check-i18n-enum-coverage.mjs` walks `.html` only. Widening
  it to `.ts` was tried twice in #660 and withdrawn twice: raw, it recorded
  the pipe's own TSDoc examples as call sites, so any future doc example
  would break the build; blanking comments first also blanked the
  single-quoted domain argument the regex needs, so it matched nothing at
  all while shipping a comment claiming coverage. The honest fix is a real
  TS-aware scan (template literals, regex literals and `//` inside a
  backtick string all matter — one apostrophe in `Aujourd'hui` defeats the
  naive blanker), which is a parser, not a one-line glob. No component in
  `src/app` carries such a call today, so the blind spot is real and empty;
  it becomes urgent the first time someone writes one.
- **One label, three keys: the bundle has no shared vocabulary block.**
  *Partly addressed by #791 (2026-10-03):* a `COMMON.LABEL` block holds the
  twins identical in all three locales (Prescriptions, Users). Still open: the
  drifted spellings, a copy decision #791 listed in its hand-back rather than
  rewording them. As first written: The
  house convention is per-feature blocks (`angular-portal-component` SKILL.md:
  "find the nearest feature block, extend it"), so the same words are keyed
  once per screen that shows them — "Active Staff" exists under DASHBOARD,
  DEPARTMENTS and now ADMIN.STAT; "Today's Appointments" under DASHBOARD,
  RECEPTION and ADMIN.STAT; "Lab Orders" under DASHBOARD, PATIENTS and
  ANALYTICS.CARD. Of the 22 keys #661 added, 12 have an exact-text twin
  somewhere else, and none of those twins is in the same block — reusing one
  would mean a copy change on the dashboard silently rewording the admin
  screen, which is why the convention exists. The EN spellings have already
  drifted apart under it ("On Shift Today" vs "On-Shift Today", "Lab Orders"
  vs "Lab orders", "Today's Appointments" vs "Today's appointments"), each
  needing its own FR and ES entry. The fix is a COMMON.LABEL block plus a
  dedup pass across all three locales, which is a cross-cutting i18n refactor
  and a copy decision, not something to bury in a translation PR.
- **`analytics.ts` and `admin.ts` had no spec before #661** — the rest closed
  by #791 (2026-10-03), which added DOM-asserting specs for the MFA pair, the
  maternity tabs and the thin patient pages. As first written: neither did
  the MFA pair, the maternity tabs, or most of `patient-portal/`. The two
  specs #661 adds assert through the DOM because the fix has two halves (a key
  on the model, a pipe in the template) and a class-level assertion covers
  only the first — an earlier draft of the analytics spec stayed green with
  `| translate` deleted. Worth copying that shape to the screens still
  untested rather than writing class-level card assertions for them.
- **~~The portal lint and format gates stop at `src/`, so the scripts that
  enforce every other gate are themselves unchecked.~~ Closed by #791**
  (2026-10-03, lint and Prettier cover `scripts/`). What it was: `lint` globs
  `src/**/*.{ts,html}` and `format:check` globs `src/**/*.{ts,html,scss,md,json}`,
  which leaves all of `hospital-portal/scripts/` — five gate scripts now run
  by CI — outside both. The correct fix is `{src,scripts}/**` on both globs,
  but Prettier then rewrites four sibling gates this PR does not otherwise
  touch (~330 lines, `check-i18n-coverage.mjs` and `check-i18n-untranslated.mjs`
  among them, both shipped within the last week), so it belongs in its own
  mechanical commit rather than buried in a translation PR. #659's own new
  scripts were run through Prettier by hand; `i18n-enum-domains.json` was
  deliberately left in its compact one-entry-per-line table form, which
  Prettier would triple in length.
- **~~Six round-3 findings on the raw-enum gate and the new enum groups, deferred
  from #663 by the user.~~ Closed by #791** (2026-10-03): all six; item 5 with
  the `orderSourceType` merge, which gave every declared domain a tier-2 group
  (`enum-labels-net.test.mjs` fails when one has none). What they were: None is reachable by a user today; all are hardening
  of the gate or of a fallback path, and each was confirmed against the tree.
  1. `rawEnumRenders` reports the line of the attribute NAME for a hit inside
     an attribute value, so a `[title]`/`[matTooltip]` expression Prettier
     wrapped points the build error at the wrong line. The line-number test
     covers only the element-text path.
  2. `TEXT_IF_INTERPOLATED` makes `<option value="{{ o.status }}">` a finding
     even when the option's own label is piped — the same class-vs-label
     confusion the gate exists to remove, in the other direction. No site has
     the interpolated form today.
  3. Five of the ten entries in `TEXT_ATTRS`/`TEXT_IF_INTERPOLATED`
     (`mattooltip`, `matbadge`, `aria-valuetext`, `label`, `value`) match
     nothing in the repo — there is no Angular Material here. The list reads
     as general HTML semantics but is really four live entries plus config a
     future reader has to re-verify.
  4. `PORTAL.ENUM.STATUS.RESULTED` was reworded in FRENCH ONLY
     ("Résultats rendus") to break a collision with the newly-pooled
     `RESULTS_AVAILABLE`, so one wire value now has two French renderings —
     `LAB_ORDER_STATUS.RESULTED` still reads "Résultats disponibles".
     `scripts/i18n-enum-collisions.json` is the tool for that and already pins
     two such pairs; decide whether these two are genuine synonyms and pin
     them, or give RESULTED a distinct wording in BOTH groups.
  5. None of the five domains #663 added (`immunizationStatus`, `marTaskStatus`,
     `platformServiceStatus`, `platformReleaseStatus`, `procedureOrderStatus`)
     has a group in `EnumLabelPipe.LABELS`, so they lack the tier-2 net every
     pre-existing domain carries: with a key unported the pipe falls to the
     tier-3 prettifier and renders "Pre Op Clearance Pending" rather than the
     curated "Pre-Op Clearance Pending".
  6. One negative assertion in the chart-review timeline spec excludes a string
     the pipe cannot produce, and its comment mis-states the fallback order —
     tier 2's cross-group LABELS scan runs before the prettifier, so an unkeyed
     `READY_FOR_DISCHARGE` returns "Ready for Discharge", not "Ready For
     Discharge". The positive assertion still catches the regression; the
     exclusion is dead weight.
- **~~Six of the nine round-3 findings on #664 are still open.~~ Closed by
  #791** (2026-10-03: 3, 4, 5, 6, 8 and 9). What they were: 1, 2 and 7
  shipped with the `.role` tranche and are struck below; the rest are still
  one edit each and none is reachable by a user today.
  1. ~~`EnumLabelPipe` is injected as a component PROVIDER in
     `organization-list.ts` so the filter can call `transform()` from
     TypeScript. It is the only such construction in the portal, and it gives
     that instance its own `ChangeDetectorRef`, its own `onLangChange`
     subscription and a `memo` separate from the template's. Extract the
     three-tier lookup into an injectable `EnumLabelService` the pipe
     delegates to.~~ Done with the `.role` tranche: `core/enum-label.service.ts`
     holds the vocabulary and the lookup, the pipe is 68 lines of delegation,
     and the component injects the service.
  2. ~~The organization filter matches a locale-dependent label but only
     re-runs on keystroke, so the list goes stale when the language
     changes.~~ Done: it re-runs on `onLangChange`, with a spec that switches
     both ways and fails without the subscription.
  3. `snapshotItemType` {VITALS, LAB} and `orderTaskType` {LAB, IMAGING,
     PROCEDURE} both key LAB for a lab-order badge — 5 tokens over 2 groups ×
     3 locales with the shared one duplicated. One `orderSourceType` covering
     all four would carry the same information with one rationale.
  4. `PatientSnapshotServiceImpl` still stamps the literal `"Lab Test"` in the
     `latestLabs` builder — the direct sibling of the `"Lab Order"` this
     tranche replaced with null, one collapsible section above it in the same
     drawer. No gate can see it: the field is not enum-named, so it is not
     even pinned.
  5. `NurseTaskServiceImpl.TYPE_ROUTINE` and `PRIORITY_ROUTINE` now both hold
     `"ROUTINE"` — a vitals-round type and an order priority, indistinguishable
     at the call site. They differed before the tranche tokenized the first.
  6. The two null branches the tranche introduced —
     `o.description || ('SNAPSHOT.ORDER' | translate)` and `n.author || '—'` —
     have no spec, though both are reachable (a lab order whose test
     definition was deleted; a note whose staff row is gone).
  7. ~~`organization-list.spec.ts`'s `RoleContextService` stub omits
     `isSuperAdmin`, which the component reads at construction.~~ Done: it
     uses the shared `roleContextStub`, and the spec renders now, which is
     what would have hit it.
  8. `SNAPSHOT.ORDER` is a new root namespace holding one key, while the other
     16 keys in that template are `DASHBOARD.*`. Its French, « Prescription »,
     also reads as a medication order under a badge that already says
     « Laboratoire » — `DASHBOARD.LAB_ORDER` / « Demande de laboratoire » fixes
     both.
  9. `my-notifications.component.ts` imports both `CommonModule` and
     `DatePipe`; the former re-exports the latter.
- **237 enum-shaped fields are still rendered without `| enumLabel`.**
  *Worked down by #791 (2026-10-03):* the scan reads inline templates, pipe
  scope, ternary conditions and signal reads (24 sites nobody could see), the
  `.roleName`, `.jobTitle` and `.type` tranches are done, and the baseline is
  234 sites, every one traced (#791: the old 237 came from a blinder scan).
  Still open: those 234, and the blind spots below that no scan closes. The
  `department-detail` staff tab named below as dead was fixed by #791. As
  first written: A value
  written as `{{ order.status }}` rather than
  `{{ order.status | enumLabel: 'labOrderStatus' }}` puts the wire token on
  screen in every language while every other gate stays green: the key exists,
  it is translated, it is simply never asked for. The count here has been wrong
  three times — 71 when the scanner matched only a field NAMED `.status`/`.type`
  (so it never saw `enc.encounterType`), then 187 when it matched only
  `{{ x.status }}` and `{{ x.status || 'y' }}` (so a `??`, a ternary, a
  `[title]` binding and a two-step optional chain were all invisible), then 278
  when it counted interpolations inside an ATTRIBUTE — `class="badge {{
  getStatusClass(o.status) }}"` is a CSS class name nobody reads, and 38 of
  those pins sat on templates whose label beside them was already piped. The
  scan in `scripts/lib/raw-enum-scan.mjs` now counts an interpolation only in
  element text or a text-bearing attribute, and has its own tests, because a
  scan that silently stops matching reports zero findings and reads as a win.
  It still cannot see two shapes: an expression whose variable is not
  enum-named (`{{ formatStatus(s) }}` over a status list, `{{ st }}` over a
  status array — two live English renders in `billing.html` were found by hand,
  the identical shape in `platform.html`, its status filter and its
  status-change buttons, was missed on that pass and caught only by review,
  and `organization-list.html` had it a third time in the type dropdown; its
  CELL was gate-visible and pinned, so of the three cited instances two were
  invisible and one was not),
  and a method
  call whose return value it cannot know (`{{ statusLabel(culture.status) }}`
  translates, `{{ taskActionIcon(task.status) }}` is a Material icon name).
  A THIRD thing the gate cannot see, found by the `.type` tranche: a field
  rendered raw because the BACKEND sent a word rather than a token.
  `PatientSnapshotServiceImpl` stamped the literals "Vitals", "Lab" and
  "Encounter", and `NurseTaskServiceImpl` "Full Set" / "Routine", so four of
  the seven sites in that tranche were not a missing pipe at all — no portal
  change could have fixed them, and the gate reports them identically to a
  missing pipe. When a traced field turns out to be a display string, the fix
  is a token on the server plus a key, not a pipe.
  `role` joined ENUM_WORDS in the `.type` tranche and surfaced five sites the
  gate had never seen. The `.role` tranche took them and found that the five
  render THREE different things, not one vocabulary: the snapshot drawer's care
  team carries `JobTitle.name()` (31 constants); my-appointments and my-sharing
  carry `security.roles.name`, which is a DB registry and not a Java enum at
  all; and two of the five are unreachable (next bullet). Two consequences
  worth keeping:
  - Roles are rows, so the enum gate learned a fourth declaration kind,
    `roles`, which derives the vocabulary from the migrations the way
    `RoleRegistryTest` does — 33 names today, and a migration that adds one
    fails the i18n gate until it is keyed. `lib/role-registry.mjs` deliberately
    does NOT subtract the V159 DELETEs: they are conditional on nobody holding
    the role, and `audit_event_logs.role_name` keeps the string forever
    regardless, so a patient's access log can show a retired role for years.
  - One column holds two spellings of one role. `WriteAuditInterceptor` strips
    the `ROLE_` prefix on purpose and `AuditEventLogServiceImpl` does not, so
    both forms are in `role_name` on every environment and old rows keep
    theirs. Normalising at the portal boundary (`bareRole`) is not a
    workaround — there is no single backend write to fix — and it is also
    where the `Unknown Role` sentence becomes null. Fixing the two writers to
    agree would still leave every row written before the fix.
  `scripts/i18n-raw-enums-baseline.json` pins every site as it stands; a site
  that is not pinned fails the build and is named, and a pin whose site is
  gone is reported stale. Work it down in tranches: trace each field to the
  DTO the API fills — `taskPriority` covers two vocabularies, `alertSeverity`
  is a String the service composes, `.type` is either encounterType or
  vitalType depending on the screen — and leave the free text a clinician
  typed (`appt.reason`, `med.frequency`, `lab.result`) pinned where it is.
  The status tranche is done: 47 status/state sites went to 9, and those 9 were
  each traced and are NOT debt — `getApptStatusLabel` (dashboard, x2) and
  `statusLabel` (micro, x2) already resolve through translate.instant;
  `taskActionLabel`/`taskActionIcon` (platform), `countFor` (integration-health)
  and the super-admin ternary return an icon name or a number, not a label; and
  `h.state`/`p.state` are postal address lines, not enums. The baseline has no
  field to record that, and `--write-baseline` rewrites its `$comment`, so it is
  written here instead — do not re-trace them.
  A FOURTH thing the gate cannot see, found by the `.role` tranche: a site that
  renders raw because it never renders at all. Two of that tranche's five sites
  are fed by a field the API does not send, so no pipe could have been verified
  on them; they stay pinned, with the trace in the next bullet. A pin is a
  claim that someone looked — it is not a claim that the site is live.
  The count went UP in that tranche, 218 → 237, and that is the gate getting
  less blind rather than the tree getting worse. ENUM_WORDS matches a field
  that ENDS with one of its entries, so `role` never saw `roleName` and nothing
  saw `jobTitle` at all. A "not a lowercase letter" boundary would have covered
  every camelCase suffix at once, but the FIELD regex carries the `i` flag,
  which case-folds a lookahead's character class too — `(?![a-z])` rejects `N`
  as well — so each suffix needs its own entry. `jobTitle`, `roleName` and
  `roleCode` surfaced 22 sites nothing had ever scanned, and **they are the
  next tranche**, in that order:
  - 14 `.roleName` / `.roleCode` renders across 12 templates — /users,
    audit-logs, profile, staff-detail, admin-assignments (×2), the super-admin
    emergency picker and audit search, chat, lab-staff-list, scheduling (×2),
    consultations, and the five onboarding role-welcome screens — all showing
    `ROLE_DOCTOR` verbatim. **The vocabulary for these already shipped**: it is
    the same `PORTAL.ENUM.ROLE` the sharing page and the booking picker now
    use, so each is a `bareRole` + one pipe.
  - 8 `.jobTitle` renders, whose 31-value bundle also already ships. Not only
    missing pipes: `staff-detail` and `staff-list` call a hand-rolled
    `formatJobTitle()` that is tier 3 of EnumLabelService reimplemented
    (`replaceAll('_', ' ')` + Title Case), the dashboard uses `| titlecase`,
    and `staff-list` has a filter chip doing `.replaceAll('_', ' ')` — four
    ways of spelling "render it in English", none of which any gate could see.
  `title` was tried as the ENUM_WORDS entry first and withdrawn: it pinned 16
  free-text headings (notification, in-basket, education, questionnaire) as
  enum debt and would have taxed every future one for no signal. A `.title` is
  prose someone typed; a `.jobTitle` is `JobTitle.name()`, every time.
  A FIFTH thing it cannot see, and this one has no fix: a role rendered through
  a field called `name`. ENUM_WORDS matches enum-SHAPED field names, and the
  role pickers bind `role.name`, `role.code` and `r.name` — `name` can never be
  an entry, because half the DTOs in the portal have one. A French admin
  registering a user saw the raw registry, twenty-six `ROLE_*` rows, while the
  gate reported every pinned site accounted for (#678, reported from prod). The
  previous four blind spots each earned a new ENUM_WORDS entry; this one is
  structural, so the only defence is tracing a screen by hand. The role
  pickers, the shell, the login cards, the lock screen and the profile badges
  are done; assume other `.name` renders of enum-ish data exist.
  Next clusters after that: `.reason` (14),
  `.frequency` (12), `.type` (11), `.category` (10); most of `.reason` is free
  text that should stay pinned.
- **~~`bareRole` normalises the role token per portal call site, not at the one
  place the server could.~~ Closed by #791** (2026-10-03): `RoleNames` sends
  role names bare or null on every read path, legacy rows included, and the
  portal's two maps are gone. What it was: The portal maps it in two `.map()`s
  (`getMyDisclosures` and `getSchedulingProviders`) because both
  spellings and the `Unknown Role` sentence are already in
  `audit_event_logs.role_name` and no backend WRITE can fix rows written years
  ago. The READ path, though, does have single choke points:
  `DisclosureAccountingServiceImpl.toEntry()` line 118 feeds both audit
  surfaces, and `PatientPortalServiceImpl.getProvidersForDepartment` line 595
  feeds the picker — stripping there would cover legacy rows too AND every
  future client, and would let the portal drop all three maps. Deferred from
  #665 because it changes two backend services and their tests for no
  user-visible difference in this client; worth doing with the
  `AuditEventLogMapper` twin above, in one pass.
- **~~`OrganizationListComponent` unsubscribes its language subscription and
  nothing else.~~ Closed by #791** (2026-10-03: `takeUntilDestroyed`, and the
  filter is a `computed()`). What it was: #665 gave it an `ngOnDestroy` for `langSub`; the two HTTP
  subscriptions `ngOnInit` opens (`orgService.list`, `orgService.getTypes`) are
  still unmanaged, so a response landing after the user navigates away runs
  `applyFilter()` and `loading.set(false)` on a destroyed component, and an
  error toasts for a page nobody is on. Routing all three through
  `takeUntilDestroyed` would remove the field and the hook together. Pre-dates
  #665; that PR is just the first to give the class a destroy hook.
- **The patient's care team is permanently empty, in two places.**
  *Rendered by #791 (2026-10-03):* the portal shows what
  `GET /me/patient/care-team` returns (the current primary-care provider and
  the history, with hospital) on the page and the dashboard card. Still open,
  both product decisions: confirm that "care team" means the primary-care
  history rather than the treating staff, and decide who creates care-team
  links. Only an admin endpoint nothing calls creates them, so the list is
  empty in practice, and both apps' and the portal's new-conversation pickers
  (#788, #791) draw on it. As first written:
  `GET /me/patient/care-team` returns `CareTeamDTO { primaryCare,
  primaryCareHistory }`; the portal's interface for the same endpoint declares
  `{ members: CareTeamMember[] }`. Nothing reconciles them, so
  `my-care-team.component` sets `team.members ?? []` and always renders its
  empty state, and the dashboard's "My care team" card is behind
  `@if (myCareTeam()?.members?.length)` and never appears. The backend has the
  data — a current PCP and the full history, with hospital and dates — and the
  page that would show it has been dead since it was written. Found while
  tracing the `.role` tranche: those two components hold two of its five sites,
  and their `.role` renders stay pinned because a pipe on a template nobody
  reaches cannot be verified. The fix is a product decision first: "care team"
  as the PCP history the endpoint returns, or as the treating staff the
  snapshot drawer already derives from encounters. It is not an i18n change.
- **~~`AuditEventLogMapper` stamps "Unknown Role" too.~~ Closed by #791**
  (2026-10-03): the mapper and the dashboard configuration return the bare
  token or null through `RoleNames`, and `unknown-role.test.mjs` holds the
  portal's sentinel to the Java literal. What it was: The write path is the
  one the patient's sharing page reads, and the portal now maps that sentence
  to null; the READ mapper has its own copy of the same literal, feeding the
  admin audit surface, and `DashboardConfigurationServiceImpl` has a third.
  Three constants, one string, no shared definition. #665 fixed the twin
  literal (`"Staff"`) at its root one file over and then patched this one only
  on the patient path, so `audit-logs.html:107` and
  `super-admin/audit-search:233` still render the English sentence to a French
  clinician. Returning null at the mapper fixes every client at once, which is
  what the `"Staff"` fix did.
- **~~Six one-edit follow-ups from #665's round 3, for the `.roleName` tranche.~~
  Closed by #791** (2026-10-03: 2-5 in the role registry and its sentinel, 6
  with `OrganizationListComponent` on `computed()`). What they were:
  Each was verified against the tree and deferred because it widens a PR that
  had already grown a gate change; all six land naturally in the tranche that
  translates the 14 `roleName` sites.
  1. ~~`bareRole` lives in `patient-portal.service.ts`, but the tranche's sites
     are staff screens served by other services.~~ Done in #678: it is
     `core/role-token.ts`, and the new `RoleLabelPipe` wraps it so a template
     never has to know about the `ROLE_` prefix.
  2. `UNKNOWN_ROLE = 'Unknown Role'` couples the portal to an exact Java
     literal that three backend files stamp independently. Reword any of them
     and the sentinel silently stops matching; a guard asserting the Java
     literal equals the TS constant (the shape `MigrationRegistrationTest`
     uses) holds it.
  3. The `roles` declaration validates a path's extension but nothing counts
     what each path CONTRIBUTES, so a declared folder holding no `.sql`/`.java`
     yields zero in silence — `UNPARSEABLE ROLE REGISTRY` only fires on a grand
     total of zero, which 160 migrations prevent. Per-source accounting (each
     declared path must yield ≥ 1) closes it; `role-registry.test.mjs` already
     does this for `.java`, the gate does not.
  4. `role-registry.test.mjs`'s `declaredSources()` re-implements the gate's
     existsSync / statSync / walk gathering rather than sharing it, and its own
     comment records that the two had already drifted once. Both use the
     exported `READABLE` now, so the extension list is no longer duplicated,
     but the eight lines around it still are: `roleSourcesFrom(paths)` in the
     lib, called by both, is the fix.
  5. `sqlViews` builds both character-array views for every source — including
     `.java`, which never reads `scanned`, and all ~165 migrations, of which 5
     contain a role INSERT. An `INSERT INTO` pre-filter and skipping the second
     view for Java removes nearly all of it. It is also exported and imported
     nowhere: test it directly or make it module-private.
  6. `OrganizationListComponent.filtered` is manual derivable state recomputed
     at three call sites, and #665's `onLangChange` subscription is the third
     patch on that shape. A `computed()` over `organizations()`, a `searchTerm`
     signal and a `lang` signal derives it once and makes the subscription and
     the manual calls unnecessary — the next writer of `organizations` that
     forgets `applyFilter()` leaves the list stale exactly as the language
     switch did.
- **A staff revoke of a sharing opt-out is not written to the audit row with the
  actor's role or hospital.** `RecordSharingOptOutServiceImpl.revoke` records
  userId + patientId under a description that reads as the patient's own act
  ("opt-out revoked") whichever admin did it. Since #656 the service is
  tenant-scoped, so the actor is at least a hospital the patient is registered
  at — but a patient disputing a re-opened record still has to join users and
  assignments by hand to learn who. The `details` map is already there; add
  the authorities and the active hospital, and make the description say
  self-revoke vs staff-revoke. No schema change.
- **~~Nothing pairs a controller's `@PreAuthorize` with the SecurityConfig
  matcher that covers its path.~~ Closed by #789** (2026-09-29):
  `PreAuthorizeMatcherPairingTest`. It found 12 (verb, path, role) entries,
  over 7 handlers, where the matcher is narrower than the annotation, and
  froze them (new bullet below). What it was: The record-sharing opt-out shipped admitting
  ROLE_PATIENT at the annotation, with `requireSelfIfPatient` written and
  tested, while the `/patients/**` matchers refused a patient on GET and
  DELETE and let POST fall through — so the feature was half-reachable for
  months and every test agreed it worked. Neither layer is wrong on its own;
  nobody compares them. `@WebMvcTest` slices never run the chain, and the
  full-context patient ITs all set `addFilters = false`. A guard could read the
  annotation's role set per handler, resolve the first matching
  `requestMatchers` entry for that path and verb, and fail when the matcher is
  the narrower of the two. `SecurityConfigChartMatcherTest` and its two
  siblings are the shape of what exists today: source scans that assert
  ordering, not reachability.
- **~~Lab results were fetched cross-tenant and filtered in memory.~~ Closed
  by #775**: the timeline and the doctor record query
  `findPatientResultsReadableAt` with no acting hospital (ordered-at-readable
  rows only, so nothing unreadable is loaded); the two global-view reads use
  `findAllPatientResults`; a fifth caller, `getLabResultsByPatientId`, had no
  caller and was deleted; paging is tie-broken by id. The question that
  follows was closed by #788 (2026-09-29): the timeline, the doctor record,
  chart review's scoped branch, `PatientLabResultServiceImpl`'s staff branch
  and the snapshot drawer's latest labs now show what the hospital's own lab
  performed (#751's rule), accounted once under the performing-laboratory
  reason. It read: a product
  question: **every** staff lab surface is ordered-only — the timeline, the
  doctor record, chart review's scoped branch and
  `PatientLabResultServiceImpl`'s staff branch — so a result a hospital's own
  lab performed for another hospital is shown on none of them. The query's
  performed-here clause (#751's rule) is kept, unused, for that decision.
  What it was:
  `collectLabResultEntries` calls `findByLabOrder_Patient_Id(patientId)` with no
  hospital predicate, then discards unreadable rows in the stream — so every row
  from a hospital the caller may NOT read is still hydrated with all eight
  fetch-joins first. The `multi-tenancy-scoping` skill names this entity
  explicitly ("`LabResult` → `LabOrder.hospital_id` ... the call must scope
  through the parent"). The finder to add is
  `findByLabOrder_Patient_IdAndLabOrder_Hospital_IdIn`; the sibling
  `findByLabOrder_Hospital_IdIn` already exists with the same graph. Same call
  again in the chart-review aggregator, so the fix pays twice.
- **~~`messages_en.properties` silently drops the id on three keys.~~ Closed by
  #791** (2026-10-03): every locale renders the id, ~50 sites now pass it, and
  `MessageBundleParityTest` checks placeholders against the base. What it
  was:
  `patient.notfound`, `staff.notfound` and `hospital.notfound` carry no `{0}`
  there, while the base, FR and ES bundles all do — and `messages_en` shadows
  the base for the default locale. So ~25 sites that pass an id render it in
  French and Spanish and swallow it in English. Not covered by
  `NotFoundMessageKeyTest.CONVERTED_KEYS`, which lists only the camelCase twins.
- **~~46 bundle values carry permanent mojibake~~ — closed by #791**
  (2026-10-03): no bundle value carries one, and the test now asserts zero.
  Of the 27 Spanish ones, 12 were restored word by word, each in a word that
  admits one accented spelling, and 15 (Spanish-only keys no code reads) were
  deleted; the French values were already clean when #791 ran. One U+FFFD is
  left in a comment of `messages_fr.properties` (line 45, the `# Rôles`
  header), which a value check cannot see. What it was:
  19 in `messages_fr`, 27 in
  `messages_es`, accents already destroyed on disk (U+FFFD), so no runtime
  charset setting recovers them. Now ratcheted by
  `NotFoundMessageKeyTest.bundleMojibakeDoesNotSpread` so the count cannot grow;
  repairing them needs a native speaker per string, not a find-and-replace.
- **~~`BusinessException` does not resolve message keys at all~~ — closed by
  #791** (2026-10-03): it resolves keys like a 404 (request locale, args, free
  text untouched), and the 21 keys no bundle carried were added (one was a
  live 500). What it was: ~12 tests
  pin raw dotted keys as user-visible text — several of which
  (`empi.alias.orphaned`, `empi.lookup.invalidEmpi`,
  `prescription.patient.required`) exist in no bundle. Those reach the API
  client as the error body. It should route through the same resolver as
  `ResourceNotFoundException`.
- **~~`hasAuthority(...)` is dead across the whole codebase — 235 clauses, 25
  distinct permission names, all permanently false.~~ Closed by #789**
  (2026-09-29): E9 #68 had removed all but one, hidden in
  `TransfusionController.PRESCRIBER`; it is gone, and `RoleRegistryTest` fails
  on any guard naming an authority no role can hold. Not addressed: the
  catalogue still drives what the dashboard shows
  (`DashboardConfigurationServiceImpl` still reads `PermissionCatalog`). What
  it was:
  `CustomUserDetailsService` builds authorities from role codes only
  (`Role::getCode` → `SimpleGrantedAuthority`); permissions never become
  authorities. So every `hasAuthority('X') or hasAnyRole(...)` guard silently
  collapses to its role list, and `VIEW_CONSULTATIONS` is not even in
  `PermissionCatalog` — a guard on a permission that does not exist. Worse,
  `PermissionCatalog` IS used, by `DashboardConfigurationServiceImpl`, to
  decide what the **dashboard shows** — so the catalogue drives the UI while
  roles drive the API, and the portal offers what the backend refuses. ⚠ **Not
  a cleanup:** wiring the catalogue into authorities would widen access across
  235 guards at once, and stripping the dead clauses discards the intent. Needs
  a decision and its own security review, not a tidy-up PR.
- **Nurse/midwife read drift beyond what `fix/nurse-role-drift` closed.**
  (2026-10-04: still decisions. #789's `GuardDriftRatchetTest` now freezes the
  109 DOCTOR-without-NURSE handlers with a reason per controller, so the drift
  cannot grow unnoticed.)
  That PR granted NURSE `GET /consultations/overdue` and the imaging version
  history — one consultation read, not three. (This bullet said three until
  2026-09-09: the first cut widened three, its own review narrowed it to the
  one endpoint that genuinely refused nurses, and the bullet was not updated.)
  Left open, deliberately, each needing a clinical decision:
  (a) `MeController /critical-alerts` admits DOCTOR, PHYSICIAN, SURGEON and
  MIDWIFE but **not NURSE**, though nurses are usually first to a critical
  value; (b) `/consultations/hospital/{id}` and `/hospital/{id}/pending`
  exclude **both** NURSE and MIDWIFE while `/stats` and the plain list admit
  them — identical drift, not fixed because midwife scope was not authorised; (c) a **maternity cluster**
  (`UltrasoundController`, `MaternalHistoryController`, `BirthPlanController`,
  `ObgynReferralController`) admits MIDWIFE but not NURSE across ~10 reads,
  which may be a real credential boundary rather than drift. Decide (c) before
  touching it.
- **~~219 `ResourceNotFoundException` sites still pass prose as the message key.~~
  Closed by #791** (2026-10-03): every not-found passes a key and its id (a
  multi-line scan found 254 literals, plus ~150 prose constants, ~120
  pre-resolved sentences and 22 three-argument calls), the residue is empty,
  and en, fr and es carry exactly the base key set: `MessageBundleParityTest`
  is the backend's bundle-parity gate. What it was:
  `fix/resource-not-found-message-keys` converted 100 where an existing key
  matched; the remainder pass **no argument**, so each needs an identifier
  resolved in its own scope rather than a rewrite rule. Ratcheted by
  `NotFoundMessageKeyTest` so the surface cannot grow. Related: `messages_fr`
  is missing 77 of the 179 base keys and `messages_es` 73 — those fall back to
  English rather than showing the missing-translation marker, so they are
  invisible in testing. The backend has **no bundle-parity gate** at all,
  unlike the portal's strict `i18n:parity`.
- **The 404 disclosure policy contradicts itself.** `/fhir-record` (#577) says
  "is not registered at your active hospital — switch your hospital scope",
  while `PatientChartAccess` deliberately says the opposite in its javadoc:
  "a caller ... learns nothing, not 'exists elsewhere'". One discloses that the
  patient exists somewhere; the other refuses to. Both shipped. E8 moved the
  product toward legitimate cross-hospital reads, which argues for the helpful
  message — but it is an existence disclosure to any authenticated staff at any
  hospital, so it needs a decision, not a default.

- **Allergies, imaging and surgical history cannot cross hospitals, and the
  reason is structural.** They attach to patient + hospital with no encounter
  link (`NursingNote`, `PatientVitalSign`, `PatientAllergy`,
  `ImagingOrder`/`UltrasoundOrder`, `PatientSurgicalHistory`), so #51's
  sensitivity category cannot be resolved for them: a row whose category nobody
  can determine must not travel. **Foreign allergies are the painful one** —
  they are exactly what a clinician wants in an emergency, and they are the one
  category of outside data whose absence can hurt a patient directly. Fixing it
  means either an encounter link on those tables or their own sensitivity
  column (V158 already added one to nursing notes and problems for this reason).
  Decide per table; do not widen them until then.
- **26 of the 29 single-hospital patient finders are still unwidened.** Pass 1
  of #49 routed the doctor timeline only. `CrossHospitalReadFilterCoverageTest`
  freezes the count so a new one cannot appear unnoticed, but it proves nothing
  about the 26 — each is a per-query decision still to be made. The chart tabs,
  the FHIR `$everything` export and the record-sharing surface are the next
  three worth doing.
- **The keyword sensitivity heuristic is still live and cannot be retired yet.**
  The product owner decided (2026-09-08) it goes in #49, but `SENSITIVE_KEYWORDS`
  still drives the intra-hospital doctor-chart toggle and **nothing is tagged**:
  0 departments carry a default and 0 encounters are tagged on dev. Retiring it
  now would make every row read as non-sensitive on a screen clinicians use
  today. Retire it once the departments are classified — that is a clinical data
  task, not a code change.

- **~~37 more tables carry `patient_id` with no foreign key to
  `clinical.patients`.~~ Closed by #790** (V169, 2026-10-03). V169's own
  catalog scan of the migrated schema (2026-09-26) found 36 such tables, not
  37, and it constrains 31 of them: the patient FK, NO ACTION, NOT VALID,
  orphans counted per table and listed by
  `docs/runbooks/patient-fk-orphans.sql` (read only). The other five are
  excluded by recorded decision: `audit_event_logs` (V141), `roi_requests`
  (V151), `empi.master_identities` and the two `*_v2` tables
  (`patient_insurances_v2`, `patient_medical_histories_v2`). What it was: V156 constrained the ten core clinical ones
  (consultations, admissions, encounters, prescriptions, vital signs,
  allergies, problems, imaging orders, appointments, lab orders) after a hard
  `deleteById` orphaned three consultations and an admission on dev
  (2026-09-07). Of the 82 tables declaring `patient_id`, 35 had a key before
  V156 and 10 gained one; the rest are still unconstrained — among them
  `clinical.patient_uploaded_documents`, `clinical.discharge_summaries`,
  `clinical.nursing_notes`, `clinical.encounter_notes`,
  `clinical.medication_administration_records`, `clinical.roi_requests` and
  `billing.billing_invoices`. Each needs its own judgement rather than a
  blanket sweep: the `*_v2` tables belong to the legacy `patients_v2` orphan
  stack and should not be constrained at all, and `empi.master_identities`
  spans identities across tenants by design. The app-level refusal in
  `deletePatient` covers all of them today, but only for callers that go
  through the service.
- **The orphans already on dev are not healed by V156** (nor by V169 or V175,
  which leave theirs in place too and count them in the deploy log). NOT VALID leaves
  them in place; the deploy log names them. Decide per row whether to
  reconcile to a patient or delete, then
  `ALTER TABLE … VALIDATE CONSTRAINT …` to close the table for good.

- **Nothing enforces "every encounter write is scoped".** All ten mutating
  paths on `EncounterServiceImpl` now go through `requireEncounterInScope`
  (`deleteEncounter` is `ROLE_SUPER_ADMIN`-only and global by design), but the
  guard's javadoc is the only thing carrying the invariant — a new write added
  tomorrow with a bare `findById` reintroduces the hole silently. A marker plus
  a coverage test is what stops that, and it is the E8 #49 problem in
  miniature: there is no annotation meaning "this query is tenant-scoped" to
  scan for.
- **~~`getAfterVisitSummary` read unscoped.~~ Closed by #746** (with
  ownership for a patient caller; #754 added the staff-owner fallback). What
  it was: it resolved by bare `findById`
  with no hospital check, on an endpoint that also admits `ROLE_PATIENT` — so
  staff at one hospital could read the AVS written by another's checkout. It was filed for E8 #49's classification pass rather than the
  write-scoping fix.
- **~~`getEncounterById` kept the null-hospital bypass on the read side.~~
  Closed by #746:** it now goes through `requireEncounterReadable`, which
  refuses a null-hospital encounter unless the caller is a verified
  super-admin in global view. What it was: its
  check read `activeHospitalId != null && e.getHospital() != null && !equals`,
  so an encounter with a null hospital passed for any caller — the same shape
  removed from the three write siblings in #575, left in place there because it
  was a read.

- **~~Outbound mail is sent on the request thread~~ — closed by #790**
  (V173, 2026-10-03): `sendHtml` queues into `platform.mail_outbox` and a
  locked sweep sends with no transaction open (claim, lease, back-off, then
  FAILED); SMTP timeouts are bounded. Left: delivery reports say QUEUED, so an
  SMTP failure shows only as a FAILED outbox row; queued mail needs
  `APP_ENCRYPTION_KEY`; `InvoiceEmailService` and `ScheduledReportService`
  still send synchronously (their records depend on the send, and the outbox
  stores no attachments). What it was: inside or just after the
  transaction. `TransactionCallbacks.afterCommit` fires before
  `cleanupAfterCompletion` releases the JDBC connection, so a stalled SMTP host
  pins a Hikari connection for the full send timeout — on registration, on
  account restore, and on the assignment notifications. Deferring to after
  commit (#573) made it strictly better than sending inside the transaction,
  but the send still owns a connection and a request thread it does not need.
  The instrument outbox is the pattern to copy: persist the message, dispatch
  it from a sweep. Surfaced by the #573 review.

- ~~A **rename voids a live login lockout**~~ — closed by #790 (2026-10-03):
  the lockout is keyed on the account id (`user:<id>`; an unknown name under a
  hash of it, after the same lookup, so it is no existence oracle), and V172
  adds the case-insensitive unique username index wherever no case-variant
  usernames exist (otherwise it reports the groups by id and merges nothing;
  new bullet). What it was: a rename voided a live login lockout, and
  carrying the throttle across a
  rename is not the fix. `LoginAttemptService` keys on `username.toLowerCase()`
  while `uq_user_username` (V1_1) indexes the username verbatim, so `Victim` and
  `victim` are two accounts sharing one throttle key: any move of state under a
  rename lets one account clear or inherit another's lockout, which is worse
  than the leak it closes. Tried and reverted in #573. **Both prerequisites
  below are now met by #776** (a caller check on `PUT /users/{id}`, and
  `requireIdentifiersFree`, a case-insensitive uniqueness check on username
  and email), so what remains is only the last one: a case-insensitive unique
  index on `username`, or a throttle keyed on the user id. As first written:
  two things have to change
  first — an `@PreAuthorize` on `PUT /users/{id}` **and a uniqueness check on
  `dto.getUsername()`, which `updateUser` did not have at all** (unlike
  `changeOwnUsername`, whose `findByUsername` is already case-insensitive:
  `where lower(u.username) = lower(:username)`), and either a case-insensitive
  unique index on `username` or a throttle keyed on the user id rather than the
  name. The missing uniqueness check is the more serious half on its own: a
  rename to a case variant leaves two rows that the case-insensitive
  `findByUsername` cannot resolve, which breaks login for both accounts.
  The stranded-lockout leak stands until the index or the id-keyed throttle
  lands; only administrators can rename another account now.

- **~~An account takeover, live on prod.~~ Closed by #776**, which also
  closed the admin-register escalation its review found: any registrar role
  could create an account with ANY role, SUPER_ADMIN included, with a
  password of its choosing. Now a super-admin grants anything; a hospital
  admin grants non-admin roles at hospitals it administers; every other
  registrar creates PATIENT accounts at its own hospitals. Edits, deletes and
  restores of another account need a super-admin or the admin of every
  hospital the account touches (assignments AND patient registrations), never
  a peer admin; refusals answer like a miss and leave a FAILURE audit row.
  What it left: the global directory and self email change without the
  current password (batch 2, in flight); self-identification for a Keycloak
  token without `appUserId` fails closed (batch 3, with the resolver);
  `admin-register` can reuse an existing account matched by username, email
  or phone, restore it if soft-deleted and set `forcePasswordChange` on it
  (needs an identity-matching design); ROLE_ADMIN opens the user-list page
  but administers nothing; a self-registered account can be discarded by a
  registrar in its first 30 minutes before its first sign-in; **patients on
  the web portal can no longer start a new chat** (the directory is closed to
  them) — a product decision is pending: build the picker from the care team,
  as the apps do, or add an endpoint of messageable staff. **Since then:** #781
  scoped the directory and #784 made a self email change need the current
  password and a code sent to the new address (2026-09-27); #788 built the
  patient's picker from the care team and appointment clinicians; with #789 a
  Keycloak principal is identified only by the `appUserId` link the filter
  verifies, and still fails closed without it (hence #789's backfill). What it
  was:
  `UserServiceImpl.updateUser`
  applied the password, username, email and `active` from the body with no
  caller check, so the gap below was not a missing annotation but any
  authenticated principal setting any account's password.
  Before #776, `/users` had no role check on five of its seven endpoints: only
  `POST /users/admin-register` and
  `PATCH /users/{id}/restore` carried `@PreAuthorize`; `GET /users`,
  `GET /users/{id}`, `GET /users/search`, `PUT /users/{id}` and
  `DELETE /users/{id}` had none, and `SecurityConfig` matched only the
  register path, so they fell through to `anyRequest().authenticated()`. Any
  authenticated user could therefore list every account and edit any one of
  them — `PUT` accepted `password` and `active`. `restoreUser` applied no
  tenant check to its target. Gating this is not a one-liner: the
  reads are consumed by chat and staff-list for ordinary staff, and
  `patient-form` calls `DELETE` as a receptionist to compensate a failed
  patient create, so each verb needs its own role set. Surfaced by the #572
  review.

- ~~`LoginAttemptService` keeps its counter in a per-JVM `ConcurrentHashMap`~~ —
  closed by #790 (2026-10-03): the state is in Redis when
  `app.redis.token-blacklist.enabled`, with a local fallback and a throttled
  WARN on an outage; otherwise per instance, and the startup log says so. What
  it was: the counter lived in a per-JVM `ConcurrentHashMap`, so
  the login lockout and every `resetAttempts` that clears it are instance-local.
  On more than one replica a user can be locked on instance A and activate
  through instance B, and the lock survives — non-deterministically. The
  activation paths all clear the counter now (#571), which makes this correct
  on a single instance; making it correct on several needs shared state
  (the Redis token-blacklist store is already there for the taking). Same class
  of gap as the `app.redis.token-blacklist.enabled` note in the startup log.

- An **empty** activation delivery report warns nobody. `deliveryWarningKeys`
  returns `[]` for `[]` by contract ("nothing was attempted"), but on the
  creation paths that is indistinguishable from "every send failed before it
  could record an outcome" — `AssignmentCreatedEventListener` swallows a
  `sendNotifications` failure, and patient registration, creating a user that
  already exists, and `admin-assignments.submitRegen` produce no other row. All
  three then show a green success toast over an account nothing ever reached.
  The fix belongs at the call sites (a creation flow should treat an empty
  report as "nothing reached them"), not in the shared helper, whose other
  callers legitimately have nothing to send. Found by the #570 review.

- ~~The email-activation **link** has no landing page.~~ Closed 2026-09-13:
  `/verify` is a public route (`VerifyEmailComponent`) that calls
  `GET /auth/verify-email` with the link's `email` and `token`, shows the
  outcome, and on a refused or incomplete link offers a resend from the same
  address; the login screen gained a third link, "Resend activation e-mail",
  driving `POST /auth/resend-verification` behind a dialog that answers the
  same way whether or not the address exists; the auth interceptor treats
  both endpoints as public so a stale token cannot kill the request. No
  backend change. Self-registration stays 410, so the resend endpoint is
  still the only live producer of the link.

- ~~Hospital scope is applied page by page.~~ Closed by the route-level gate
  (`HospitalScopeGateService`, 2026-09-13): a route carrying
  `data: { requiresHospitalScope: true }` renders only once a hospital is in
  scope; a super-admin in global view sees the chip and the hint in place of
  the page, staff are never gated, a `?hospitalId=` in the URL pins the scope
  on navigation and a pick is kept across gated pages; the shell keys the
  router outlet on the effective hospital so a scope change rebuilds the page.
  `AuthService.getHospitalId()` now delegates to
  `roleContext.effectiveHospitalIdForRequest()`, so the 26 callers (params,
  path variables, bodies, STOMP topics) follow the chip and can no longer name
  the primary hospital while the header is omitted. Flagged: the eleven pages
  that used to error or go blank in global view (appointments calendar, lab
  staff / instruments / inventory, discharge, maternity, patient tracker,
  registrations, procedure orders, order sets, DHIS2) plus the five whose
  backend silently fell back to the raw context hospital (lab ops, reports,
  reception, nurse station, eMAR); `shell.spec.ts` pins the list. Still owed:
  the eleven pages that gate themselves (`scopeReady` + own chip + hint) keep
  their per-page block until they move to the flag, which means deleting the
  block and the chip, not adding the flag beside them (two chips); the pages
  that are global on open but scoped on one tab (imaging results, medication
  history, stock routing by prescription, pharmacy checkout, bed-management
  writes) now follow the chip through `getHospitalId()` but have no gate on
  the tab; and the chart still has no scope chip (the "no deterministic
  primary hospital" entry below). #791 (2026-10-03) moved ten of the
  self-gating pages onto the flag (bed-board, microbiology, on-call, panels,
  pharmacy/mtm, registries, roi, slot-admin, transfusions, webhooks);
  break-glass-review and stock-routing keep only a hint.
- Hospital search index: V90 indexes `LOWER(name)` with the default opclass, so
  on a non-C collation `LIKE 'x%'` is not a range scan and a one-letter prefix
  late in the alphabet walks most of the index; a `text_pattern_ops` (or partial
  `WHERE active`) index in V156 makes the typeahead's prefix a bounded scan at
  the 10k-tenant scale the design doc plans for. From the #566 self-review.
- ~~Scope-gate boilerplate~~ — closed by #791 (2026-10-03): the pages moved
  onto the route flag and the block went with them. What it was: six pages carry the same `scopeReady` alias +
  `scopeChanged$` + `takeUntil` + `applyUrlScopeSync` block (registries and
  webhooks use `load$` + `switchMap` instead); one injectable
  (`ready`, `untilScopeChange()`, `sync(route)`) would make it a one-liner per
  page; the route-level gate above now exists, so the shorter route is to
  move each of those pages onto the flag and delete the block. From the
  #566 self-review.
- ~~`@DataJpaTest` preamble~~ — closed by #791 (2026-10-03,
  `@TenantScopedDataJpaTest` on nine classes, plus `HospitalFixtures`). What it
  was: `@DataJpaTest` slices repeat the same `@ActiveProfiles("test")` +
  `@Import({TenantContextAccessor, EncryptionKeyHolder})` preamble in six
  classes; a `@TenantScopedDataJpaTest` meta-annotation and a
  `HospitalFixtures` helper would make the next required bean a one-line
  change. From the #566 self-review.
- ~~UI palette migration `--primary: #2563eb` → Keneya green.~~ Closed by
  #562 (2026-09-05): the tokens in `styles.scss` (`--primary: #0e7c6b`, dark
  `#0a5f52`, light `#23b79c` for fills only), axe 6/6.
- `java:S8700` project-wide decision: 21 findings across 18 files, all
  `Duration.between(LocalDateTime, LocalDateTime)`. This is one call about
  whether clinical timestamps move to `Instant`/`OffsetDateTime` on
  `BaseEntity`, not 21 edits. It resurfaces in every Sonar run until decided.
- ~~ShedLock / `@Version` on the remaining check-then-act races.~~ V155 +
  `@SchedulerLock` on all 20 DB-touching sweeps (`SchedulerLockCoverageTest`
  keeps the per-instance evictors an explicit list); the reminder stamp is a
  conditional UPDATE committed in its own transaction before sending
  (`ReminderClaimService`); the lab/imaging escalations lock the shared service
  method so the manual triggers contend for the same lock. Slot hold/book
  had `@Version` since V128. Still owed (#563 self-review): the escalation
  sweeps run one transaction per sweep with the SMS sent inside it, so a late
  row can roll back stamps whose SMS already went out — per-row transactions
  with the send after commit, the `ReminderClaimService` shape; and
  `GeneralReferralController`'s manual trigger does not share
  `ReferralExpiryScheduler`'s lock (per-row `@Version` prevents a double
  transition, so contention, not corruption).
- ~~Audit events on the write surfaces added since #431.~~ Closed by
  `WriteAuditInterceptor`: every successful POST/PUT/PATCH/DELETE by an
  authenticated user is recorded (DATA_CREATE/UPDATE/DELETE, entity from the
  route, patient from `{patientId}`, and the actor's assignment/hospital when
  the request is hospital-scoped) unless the handler opts out with
  `@WriteAudited(skip = true, reason = …)` because its service already emits a
  specific event. #564 restored the hospital-scoped rows, dropped until then
  by a lazy-hospital read outside the session. Still owed (#564 self-review):
  `findFirstByUser_IdAndHospital_IdAndActiveTrue` has no `ORDER BY`, so an
  actor with two active roles at one hospital is anchored to either, on audit
  rows and in authorisation alike (eight callers);
  `AuditEventLogServiceImpl.logEvent` reloads the user and the assignment
  with wide graphs and runs a guaranteed-miss `patientRepository.findById` on
  sub-resource ids for every audited write; four `BaseIT` controller classes
  each hand-roll the same FK-ordered `deleteAll()` list.
- **Angular 22 left three things pinned rather than fixed (2026-09-13).**
  *#791 (2026-10-03):* (b) closed, every marker unwrapped after checking its
  site; (c) closed, both diagnostics back on as errors and the 24 sites they
  found fixed; (a) 17 components moved to OnPush, 121 still Eager, each with
  its reason, and the lint rule stays off until none is pinned. As first
  written:
  (a) Angular 22 makes OnPush the default; the migration pinned all 141
  existing components to `ChangeDetectionStrategy.Eager` and angular-eslint 22
  flags every pin, so `prefer-on-push-component-change-detection` is off in
  `eslint.config.js`. Moving components to OnPush is a per-component audit of
  what mutates state outside signals, not a lint fix. (b) 15 template
  expressions are wrapped in `$safeNavigationMigration(...)`, the compiler's
  marker for `?.` now yielding `undefined` where it yielded `null`; each is a
  translate-param or display site to check and unwrap. (c) The migration
  suppressed the `nullishCoalescingNotNullable` and `optionalChainNotNullable`
  extended diagnostics in both tsconfigs; the warnings they hid are dead `??`
  and `?.` on non-nullable types. Also: local development now needs Node
  24.15+ (Angular 22's engines range); CI and the frontend image are on 24.
- **Spring Boot 4.1 left three follow-ups (2026-09-13).** *#791
  (2026-10-03) closed (a), Testcontainers on Boot's managed 2.0.5 with
  docker-java 3.7.1, and (b), the per-technology test starters; (c) is still
  open.* As first written: (a) Testcontainers
  stays pinned at 1.21.4 (`ext['testcontainers.version']` + the BOM) because
  Boot 4's managed 2.0.5 renames modules; moving is its own change, and the
  pin must not drop below 1.21 (docker-java 3.4.0 is refused by Docker Engine
  29). (b) Tests use `spring-boot-starter-test-classic`, the pre-4.0 bundle;
  Boot 4's per-technology test starters (`webmvc-test`, `data-jpa-test`,
  `security-test`, …) are the supported shape. (c) HAPI FHIR 7.4.5 and iText
  8.0.2 were not bumped with the platform; HAPI 8.x is out. Also worth
  knowing: Boot 4 runs Liquibase only via `spring-boot-starter-liquibase` and
  `RestTemplateBuilder` only via `spring-boot-restclient`, both added; the
  `java:S8700` decision above (Instant vs LocalDateTime) is unchanged by the
  move to Hibernate 7.
- WHO LMS growth-reference import — needs a verified source + clinical
  sign-off. Never from model memory (V120 precedent).
- Drug-interaction KB seed still needs a pharmacist's sign-off.
- `R__prod_role_grants.sql` — a Flyway `R__` name in a Liquibase repo; it is
  run by hand on prod as `postgres`, never by Liquibase (registering it would
  `GRANT` on every deploy and fail where the roles don't exist). Its schema
  arrays had drifted — `scheduling` and `integration` were missing, so
  waitlist/recall/DHIS2 were unreachable by `hms_app` on prod until the
  grants were run by hand 2026-09-05 (#556 fixed the file and added a guard
  test). Still owed: re-run the full script on prod so the two schemas also
  get default privileges for future tables.
- Two-factor transport for controlled substances; `app.empi.probabilistic.enabled`
  still defaults false.

- **~~Encounters outlive their attending's assignment, and nothing says so.~~
  Closed by #790** (V175, 2026-10-03): removing a user deactivates their
  assignments instead of deleting them, a retired assignment's invitation code
  dies with it, the deprecated hard delete refuses an assignment an encounter
  was recorded under, and V175 adds `fk_encounter_assignment` and
  `fk_staff_assignment` NOT VALID, counting dangling rows and rewriting none.
  A restored user's assignments come back inactive. What it was:
  `clinical.encounters.assignment_id` (and `hospital.staff.assignment_id`)
  have no foreign key on Postgres — no migration ever created the
  `fk_encounter_assignment` / `fk_staff_assignment` the entities declare, and
  H2 tests build them from the entities so nothing notices — while user
  removal and `DELETE /assignments/..` hard-delete the assignment row. Dev
  2026-09-13: four Hospital B encounters pointed at a deleted assignment and
  could not be edited by anyone (fixed on the update path: an unchanged
  attending is no longer re-credentialed and `Encounter.validate()` no longer
  loads an uninitialized assignment proxy). The decision still owed: soft-delete
  assignments (as #564 argued for audit rows), or add the two keys as
  `NOT VALID` after a backfill that decides what a dangling row should point
  at. Either way the schema and the model should stop disagreeing.

- **~~A green mobile release run still does not prove the build was delivered.~~
  Closed by #791** (2026-10-03): `play-track-readback.sh` reads the internal
  track back after the upload and fails the job unless the new version code is
  there. Still open: what the readback reports for an unsent draft is to be
  confirmed on the first real `stage_on_internal` run. What it was:
  On `release_action=stage_on_internal`, `mobile-android.yml` commits the Play
  edit without sending it for review, so the job can succeed while the release
  sits in the console unreleased — which is exactly how the first dispatch
  failed (the bundle uploaded, the edit never committed, and only a
  hand-written Play API call showed the track still held version code 13).
  The step now writes a `::notice::` saying what is owed, but an annotation
  on a green run is not a gate. The
  fix is a post-publish readback: call `edits.tracks.get` for `internal` with
  the same service account and fail the job unless the new version code is
  there. Deferred because it needs a decision about how CI authenticates for
  a read — the action deletes the credentials file it writes, and adding
  PyJWT to a release job is its own risk.

- **~~The two mobile workflows implement the same concerns twice each.~~
  Closed by #791** (2026-10-03): composite actions `require-secrets` and
  `validate-dispatch`, and the logic in tested scripts under `scripts/mobile/`;
  the two build-number schemes still differ, by necessity, and
  `build-number.sh` says why. What it was:
  Build number (`mobile-ios.yml` uses `yyyymmddHHMM`, Android uses seconds
  since 2026-01-01 because Play caps a version code at 2100000000), required-
  secret preflight (iOS fails on the first missing one, Android accumulates
  and reports them together — the better message, which iOS does not get) and
  credential teardown (`if: always()`, now in two files), and since #694 a
  fourth: the `release_action` guard step, copy-pasted between the two files
  with a different vocabulary in each. Every fix has to be made twice and
  reasoned about twice. A composite action for "check these secrets are set"
  and one for "validate this dispatch" would leave one place to change.

- **~~The iOS plist gates check presence, not values, and are written
  twice.~~ Closed by #791** (2026-10-03): one `check-info-plist.sh`, on PR and
  archive, with the key list derived from `project.yml`, values asserted and
  never printed. What it was: #695 added two: one after `xcodegen generate` on every PR, one
  on the archive before upload. What they do not do, left as debt rather
  than designed further in that PR: assert the VALUES, which is the
  documented `CFBundleVersion` failure — a literal outranks
  `CURRENT_PROJECT_VERSION`, so every upload after the first is rejected as
  a duplicate, and a key that is merely present passes; check more than one
  key in the archive, so `MEDIHUB_API_BASE_URL` (resolved from
  `Config/*.xcconfig` only at archive time) and `CFBundleURLTypes` are never
  verified in the bundle Apple receives; derive the key list from
  `project.yml` instead of restating it in the workflow, where
  `project.yml`'s own comment already claims every key in the block is
  asserted; and stop interpolating unvalidated values into `::error::`
  lines, which the same file argues against for the dispatch guard fifty
  lines earlier. The two gates are also near-duplicates in one file — a
  `scripts/check-info-plist.sh` called from both would be one place to fix,
  and the round that rewrote one of them and not the other is what this
  bullet is for.

- **~~Patient invoice payments persist the amount only.~~ Closed by #791**
  (2026-10-03): the payment row carries method, reference, notes and payer;
  `PaymentMethod` gains CARD and MOBILE_MONEY; staff payments write their row
  too; the Android hint is gone. What it was: `PatientPortalController.payMyInvoice` forwards `dto.getAmount()` and drops `paymentMethod`, `transactionReference` and `notes`, while the web, iOS and (since #698) Android forms all collect them. A mobile-money reference a patient types is never stored, so the cashier cannot reconcile the payment against the provider's statement. Fix = pass the whole DTO into `recordMyPayment` and store method/reference/notes on the payment row; then drop the "only the amount is stored" hint from the three clients.

- **Patient parity across web, Android and iOS (audit 2026-09-20).** The web portal is the reference. Missing on BOTH apps: the booking wizard (hospital → department → provider; both apps only offer doctors from past appointments, so a new patient cannot book), pre-check-in questionnaires, PRO self-screenings, patient education, medical/surgical/family/social history, the disclosures view + record-sharing opt-out (apps use the older access log), document upload/delete, forgot-password / activation / MFA challenge / change-password (both apps ship a dead Forgot-password button). Phase 1 (defects + app-to-app parity) = the `fix/*-patient-parity-phase1` PRs; phase 2 = the seven web features; phase 3 = the account flows; phase 4 = push notifications, chat attachments, Spanish. Phase 2 progress (all seven features have a PR on both platforms, 2026-09-22): booking = #700 Android + #701 iOS (merged); pre-check-in = #703 Android + #704 iOS (merged); PRO self-screenings = #705 Android + #706 iOS (merged); patient education = #707 Android (merged) + #708 iOS; history = #710 Android + #709 iOS; disclosures + opt-out = #712 Android + #711 iOS; document upload/delete = #714 Android + #713 iOS. Residuals recorded under Standing platform debt: history notes keyed per login path, duplicate education progress rows, no `Accept-Language` from the apps, the three disagreeing upload size limits. Backend gap found by #703: `updatePatientDemographics` never reads the three insurance fields of `PreCheckInRequestDTO`, so the insurer, member ID and plan a patient enters at pre-check-in (web and Android) are accepted and dropped. Backend gap found on the way: `PatientPortalServiceImpl.scheduleMyAppointment` stores `notes` and drops `reason`, so the reason a patient types on the web or Android is lost (one-line fix, own PR off develop). Cross-cutting: most screens on both apps still swallow errors as empty states and carry hard-coded English. **2026-10-04: #791 shipped phases 3 and 4 on both apps** (forgot password, activation, MFA challenge and change password; chat attachments; Spanish; localised errors), with push code that stays dormant (new bullet). The two backend gaps above, the pre-check-in insurance fields and the appointment `reason`, are not recorded as fixed.

- **~~The mobile apps' in-app theme is still the pre-brand blue.~~ Closed by #791** (2026-10-03, both apps paint the e-Keneya teal; Android carries a contrast test). Not recorded: the screenshot pass. What it was: The store icons, launcher icons and screenshots now carry the e-Keneya mark and teal (scripts/mobile-store-assets/generate.mjs), but `patient-android-app` still paints `brand_blue` #1E40AF (theme, status bar, Compose colours) and the iOS app the matching blue. A tester sees a teal listing and installs a blue app. The retheme is one palette swap per app plus a re-check of contrast on the tinted surfaces; the screenshots then also want a pass to match what the apps really draw, since today they are mocks in the target identity, not captures.

- **~~The iOS app's system prompts are French while the app defaults to
  English.~~ Closed by #791** (2026-10-03): the base is English and en, fr and
  es each ship an `InfoPlist.strings`. What it was: `LocalizationManager` falls back to `"en"`, and `en.lproj` is
  English, but `NSFaceIDUsageDescription` in `project.yml` is a hard-coded
  French sentence and there is no `InfoPlist.strings` in either `en.lproj`
  or `fr.lproj`. iOS localises a purpose string only through that file, so
  an English-locale user tapping "Log in with Face ID" gets the French
  modal — and App Review has rejected purpose strings that are not in the
  app's primary language. Either ship `InfoPlist.strings` for both, or
  settle whether the app's primary language is French and set
  `CFBundleDevelopmentRegion` to match.

- **~~The committed `Info.plist` is a fossil that `xcodegen` overwrites.~~
  Closed by #791** (2026-10-03): it is untracked and ignored, and the README
  documents the XcodeGen path only. What it was:
  `patient-ios-app/MediHubPatient/Resources/Info.plist` is tracked, and of
  the things `xcodegen` generates only the `.xcodeproj` is ignored (the
  40-line `.gitignore` covers plenty else), so every `xcodegen generate`
  rewrites it and leaves a dirty tree; meanwhile the tracked copy is missing
  `NSFaceIDUsageDescription`, `ITSAppUsesNonExemptEncryption` and —
  the interesting one — `MEDIHUB_API_BASE_URL`, so an app built down that
  path has no API base URL key at all. The four `MEDIHUB_KEYCLOAK_*` keys
  are present, which is what makes the gap easy to miss. `patient-ios-app/README.md` still
  documents a hand-built Xcode project that never runs `xcodegen`, and a
  build down that path reaches Face ID with no purpose string — which iOS
  terminates the app for. Either ignore the generated plist and delete the
  hand-build instructions, or stop generating it.

- **~~A regulatory declaration rests on a floating dependency.~~ Closed by
  #791** (2026-10-03, AppAuth pinned exactly at 1.7.6). What it was: `project.yml`
  pins AppAuth `from: "1.7.5"` and no `Package.resolved` is committed, so
  every CI checkout re-resolves to whatever 1.x is newest. The
  `ITSAppUsesNonExemptEncryption: false` declaration was audited against
  what AppAuth contains today; a future release that adds its own cipher
  would make that statement untrue with no commit, no diff and no review.
  Pin exactly or commit `Package.resolved` so the audited premise is
  versioned alongside the claim.
- **~~The mobile release workflows validate one dispatch input and trust the
  rest.~~ Closed by #791** (2026-10-03): every dispatch input is validated
  before a secret-holding job, `stage_and_submit` is refused until the
  repository variable `PLAY_APP_PUBLISHED` is `true`, `CheckKeystore.java`
  proves the four secrets open the keystore, the release gate is one step,
  build numbers are step outputs and `ASC_KEY_ID` is validated and quoted.
  What it was: #694's guard covers `release_action` only. `api_environment`
  (Android) falls through to dev on anything that is not exactly `prod`,
  while `releaseName` interpolates the raw value — so `-f
  api_environment=production` ships a dev-pointing bundle the Play console
  labels "production". `configuration` (iOS) is unchecked until xcodebuild
  rejects it, after a macOS job holding the App Store Connect key has
  started. Four smaller items from the same review, none of them urgent:
  the signing preflight only proves the four secrets are non-empty, where a
  `keytool -list` after the decode would prove they actually open the
  keystore; `stage_and_submit` is offered in the dropdown although Play
  refuses it until the app's first publish, and is warned about rather than
  gated, so choosing it today burns a version code; the two-branch release
  gate is written out twice and can drift; and `VERSION_CODE`/`SHORT_SHA`
  go through `$GITHUB_ENV`, which scopes them to the whole job including
  the third-party upload action, where step outputs would scope them to
  their two consumers. iOS also still splices an unquoted `${ASC_KEY_ID}`
  into three path arguments.

- **~~No mobile release runbook, and the mobile release now has a manual step.~~
  Closed by #791** (2026-10-03, `docs/runbooks/mobile-release.md`; its
  push-credentials section is a placeholder for the owner). What it was:
  `docs/runbooks/` covers Railway, Keycloak, the soak protocol and a dozen
  other operational paths; nothing there mentions the two mobile workflows.
  A `workflow_dispatch` with `release_action=stage_on_internal` stages a Play
  release that a human has to send for review in the console, and the Play
  service account is deliberately scoped to *Release to testing tracks* so it
  cannot do it itself. That procedure, the TestFlight dispatch, the eight
  `mobile-release` secrets and the move to `release_action=stage_and_submit`
  after the app's first publish exist only in PR descriptions today.

- **~~The Play upload action still passes the deprecated `track` input.~~
  Closed by #791** (2026-10-03: `tracks`, checked against the pinned action's
  source). What it was:
  `r0adkll/upload-google-play` warns on every release run that `track` is
  deprecated in favour of `tracks`. The action is SHA-pinned, so nothing can
  remove `track` under us and there is no urgency; the migration belongs to
  whichever PR moves the pin, where the new version's parsing of `tracks`
  can actually be checked instead of guessed.

- **Pharmacy and laboratory end-to-end flows (audit 2026-09-22).** Two
  read-only audits found neither flow works end to end. Lab: nothing advanced
  `LabOrderStatus` so the doctor's review queue was permanently empty; the
  patient received unreleased values; both mobile apps deserialise field names
  the API never sends; there was no concept of a performing laboratory, so a
  lab in another organisation could neither see nor result an order. Pharmacy:
  sending to a community pharmacy was one-way with no reply path and left the
  prescription dispensable in-house; refused and back-ordered prescriptions
  vanished from every screen; the prescriber was never notified of anything the
  pharmacy did; and no DTO carried which pharmacy a prescription went to.
  Wave 1 (backend) = #715, #716, #717 (V162), #718, #719 (V161), plus the
  follow-ups #720-#723 (V163, V164), all merged and live. Still owed:
  wave 2, the portal (lab tab on the patient chart, a lab category in the
  clinical inbox, the pending-release worklist screen, the pharmacist
  clarification UI, prescriber visibility of dispense and routing history, the
  PHARMACY_VERIFIER nav entry, post-pharmacy status tabs); wave 3, the two
  patient apps (the lab wire-contract mismatch, and pharmacy status labels
  rendering raw enum names); and the open design question of whether a pharmacy
  should be a platform tenant with its own work queue, since today the only
  channel that crosses organisations is SMS. **Decided 2026-10-04 (D5):
  DEFERRED, deliberately; SMS stays the inter-organisation channel.**

- **The HTTP HL7 ingest door had no tenant boundary of its own.** Closed by
  this PR, recorded because it was never written down: `POST
  /lab/hl7/adapter/inbound` took the lab order id from a request header the
  caller chooses, and its `@PreAuthorize` says only that the caller may ingest
  results somewhere - so an authorised lab user of one hospital could attach a
  result to another hospital's order. #721 narrowed the waiver that made this
  reachable and put it behind a property defaulting to off, which left the
  endpoint safe but unusable by the interface accounts it exists for. The
  boundary is now the MLLP allowlist, as on the MLLP transport: the message's
  own sending pair must resolve to an active entry and the order must belong to
  that entry's hospital, so the property is gone rather than flipped. The
  operational consequence is that an analyzer posting over HTTP now needs an
  allowlist row, exactly as one posting over MLLP always has. #817
  (2026-10-06) then closed the order-existence oracle left on that door: a
  caller with no scope of its own is judged at the sender's hospital before
  the order is read, every refusal is the same 404 `laborder.notfound`, and
  `X-Assignment-Id` must be the caller's own active assignment (a contract
  change for integrators; prod had no allowlist entries).

- **The pharmacy and laboratory flows: what wave 2 left underneath it.** The
  portal and both apps now carry the two flows end to end (#724-#729) and the
  HTTP HL7 ingest door has a tenant boundary (#730). These are the items the
  review rounds turned up while doing it. Each names the stream picking it up,
  so an unassigned one is genuinely unowned.

  **#790 (2026-10-03) closed every sub-item below that the
  #735/#737/#739/#740/#742 streams did not own:** the medication and vitals
  reads are split into staff and portal paths (staff refuse a null scope with
  the uniform 404; vitals go through `PatientChartAccess` and record the
  reach; `getLatestSnapshot` stays ungated, documented); the patient's own
  lab, medication and vitals reads go through
  `PatientChartAccess.requireOwnRecord`; `buildLabOrder` binds the order to
  the caller's own staff row at the order's hospital; `LabResultResponseDTO`
  carries the control id and the result status (the release worklist shows
  instrument vs manual and P/F/C); `DispenseMapper` sends the dispenser's
  name; stock routing pages with a stable sort; `hasAnyActiveRole` expands the
  roles a user holds (lab result entry and signing stay exact, because the
  backend checks DOCTOR there) and `lab-results.ts` reads its gates live; a
  403 shows its sentence only where the thrower opts in
  (`ClientSafeAccessDeniedException`); the no-show reason is a column (V167),
  not English prose. G15 is half done: refill approval no longer tells the
  patient the medication is ready to collect; a real "ready for collection"
  state is a product decision (in progress since 2026-10-07 on
  `feat/pharmacy-ready-for-collection`). Still open: ~~`REQUIRES_EXTERNAL_FILL`
  and `TRANSMISSION_FAILED` (nothing writes them)~~ (closed by #818,
  2026-10-06, D2), ~~`LabOrderRequestDTO.assignmentId` is not validated against
  the ordering staff or hospital~~ (closed by #811, 2026-10-06: the order is
  recorded only under an active lab-ordering assignment the ordering clinician
  holds at the order's hospital; the portal edit form it left is a bullet at
  the end), and the portal's
  other ROLE_DOCTOR gates, which the expansion now opens to physicians and
  surgeons, were not audited one by one. Sub-items that name a branch were
  owned by that wave's streams and are not re-checked here.

  *Wrong or unsafe, backend.*
  - `PatientLabResultServiceImpl.fetchRows` takes a fallback branch when the
    hospital is null that runs `findByLabOrder_Patient_Id` — every tenant's
    rows for that patient, past `RecordAccessPolicy.readableHospitalIds` — and
    `getLabResults` then skips `recordReach`, which is guarded on a non-null
    hospital. Legitimate on the patient-portal path (it is the patient's own
    data); a cross-tenant unaudited read on the staff path. #731 stopped the
    the chart from calling it that way, so the portal is no longer a caller, but
    the endpoint is unchanged. The exposure is a STAFF token with no resolvable
    hospital context — not the patient apps, which hold ROLE_PATIENT and go
    through `/me/patient/lab-results`, a path that endpoint's `@PreAuthorize`
    excludes. Owned by `fix/patient-lab-read-requires-scope`.
  - Several reads dereference `requireActiveHospitalId()`, which is null for a
    super-admin in global view, so they answer 500 rather than an answer:
    `DispenseServiceImpl.listByPrescription`,
    `StockOutRoutingServiceImpl.listByPrescription`,
    `StockOutRoutingServiceImpl.listByPatient` via
    `enforceDecisionHospitalScope` (behind
    `GET /pharmacy/routing/decisions/patient/{patientId}`, which permits
    SUPER_ADMIN), and `StockOutRoutingServiceImpl.checkStock`. Every WRITE path
    in that class shares the same `!hospitalId.equals(...)` dereference, so the
    count is "everything that calls it", not three — grep the call sites rather
    than working from this list.
    A 500 is not a policy, and the answer is already settled elsewhere in the
    same class: `DispenseServiceImpl.enforceHospitalScope` treats a null
    hospital as an unscoped read for `listByPatient` and `listByPharmacy`. So
    this is three call sites out of step with a decision this codebase has
    already taken, not an open question. Owned by
    `fix/pharmacy-queue-cue-and-null-scope`.
  - `GET /prescriptions` and `GET /prescriptions/{id}` omit
    ROLE_PHARMACY_VERIFIER, so the role wave 2 gave the ability to RAISE a
    clarification cannot read the prescriber's answer, and has no prescriptions
    nav entry because one would land it on a page that 403s. Owned by
    `feat/prescription-read-surface`.

  - **The same unscoped-fallback shape exists in three more services, and two
    of them are worse.** Found while fixing the lab-result read; all three are
    `hospitalId != null ? scoped : unscoped` with the disclosure recording
    guarded on the same null.
    - `LabOrderServiceImpl.searchLabOrders`, and `getLabOrdersByPatientId` and
      `getLabOrdersByStaffId` in the same class — `LabOrderCustomRepositoryImpl
      .buildPredicates` simply omits the hospital predicate when the id is
      null, so a staff caller with no resolvable scope gets every tenant's lab
      ORDERS, and `recordPerformedHereReach(page, null)` accounts nothing. All
      three carry it; fixing only the search closes one of three. This is the other half of the chart's Labs tab: with
      only `fix/patient-lab-read-requires-scope` merged, the tab refuses the
      results and still serves the orders. Owned by
      `fix/lab-order-search-requires-scope`.
    - `PatientMedicationServiceImpl.getMedicationsForPatient` — byte-for-byte
      the same fallback, but ONE method serves both the staff controller and
      the portal, so there is no flag to branch on. Fixing it means splitting
      the service interface and touching the portal service and its tests. Not
      the same fix, and bigger than it looks. Unowned.
    - `PatientVitalSignServiceImpl.getRecentVitals` and `getLatestSnapshot` —
      same shape, also shared between staff and portal, and with **no
      `PatientChartAccess` gate and no reach recording at all**. The worst of
      the three and the least like the others. Unowned.

  - **Two more live cross-tenant reads of the same rows, behind different
    doors.** Found while closing the lab-order one, and the first is worse than
    anything above it.
    - `PatientSnapshotServiceImpl:93` — `readable = hospitalId == null ? null
      : ...` and every section then takes the null branch, including
      `labOrderRepository.findByPatient_Id` at :318, while `account()` no-ops
      on a null acting hospital so nothing is disclosed either. Live at
      `GET /me/patients/{id}/snapshot`. Two things make it worse than the reads
      already guarded: the controller uses `resolveHospitalId(auth)
      .orElse(null)`, so an ORDINARY CLINICIAN whose scope fails lands there,
      not only a super-admin; and it serves the same rows the lab guards now
      refuse, so a caller turned away at `/lab-orders?patientId=X` can open the
      snapshot drawer and get them. Owned by
      `fix/snapshot-and-review-queue-scope`.
    - `ResultReviewServiceImpl:106` — `findByOrderingStaff_Id(staffId)` with no
      hospital scope at all, live at `GET /me/results/review-queue`. Owned by
      the same branch.

  - **`buildLabOrder` never binds the ordering staff to the order's hospital.**
    It takes the hospital from the encounter or the requested id, looks Staff
    up independently, and authorizes `canOrderLabTests` on the USER — who holds
    assignments at several hospitals. So one staff id owns orders at several
    hospitals and `findByOrderingStaff_Id` unions them. This is the root cause
    under the staff-filtered leak above, and it is a WRITE-path change with its
    own blast radius rather than a guard on each reader that inherits it.
    Note for whoever takes it: deriving a read's scope from the staff row is
    wrong twice over — it manufactures an acting hospital the caller never
    scoped to, so the disclosure row would name a hospital they are not acting
    at, and it would drop exactly the orders placed elsewhere, which are the
    rows that make it cross-tenant. Scope is the caller's property, never the
    subject's. Unowned.

  - **`PatientChartAccess.require(patientId, null)` throws for any principal
    the context does not mark a super-admin — which is every patient.** So a
    portal patient with no `hospitalId` and no active registration already
    gets a 404 from `getMyLabResults`, and the health summary swallows it into
    a silently empty list via `safeLabResults`. The patient-portal branch of
    the lab read is therefore dead code today, which is worth knowing before
    anyone "simplifies" it away. `PatientChartAccess` is shared by fourteen
    services, so this is its own job and not a side fix. Unowned.

  *Finished screens that cannot say what they should, because the DTO has no
  field for it.*
  - `LabResultResponseDTO` carries neither `sourceMessageControlId` nor
    `observationResultStatus` (both are on the entity), so the release worklist
    cannot distinguish an instrument result from a hand-entered one, or a
    preliminary from a final. `released == false` is no substitute: every row
    on that queue is unreleased, so the column would be constant. Unowned.
  - `WorkQueuePrescriptionDTO` has no `clarificationResolvedAt`, and
    `attentionReason()` reports one reason by precedence while
    `resolveClarification` restores the PREVIOUS status — so a question raised
    on a PENDING_STOCK or PARTNER_REJECTED order comes back flagged with that
    status and the pharmacist finds the answer only by opening the dialog on
    speculation. Owned by `fix/pharmacy-queue-cue-and-null-scope`.
  - `PrescriptionResponseDTO` has no `quantity`, `quantityUnit` or
    `refillsUsed`, so the prescriber's outstanding-quantity figure falls back
    to a routing-decision snapshot and renders a bare number with no unit.
    `WorkQueuePrescriptionDTO` already carries them for the pharmacist. Owned
    by `feat/prescription-read-surface`.
  - `GET /prescriptions` has no status filter, so the clinical inbox can say
    "N orders await clarification" while the page shows a slice containing
    none of them. #727 made the page deterministic and large enough to count
    from; that is a mitigation, not the fix. Owned by
    `feat/prescription-read-surface`.

  *Still open from the original audit.*
  - G15 — there is no "ready for collection" state, so the message telling a
    patient their prescription is ready still goes out after they have
    collected it. In progress (2026-10-07) on
    `feat/pharmacy-ready-for-collection`.
  - ~~`REQUIRES_EXTERNAL_FILL` and `TRANSMISSION_FAILED` are states nothing
    writes.~~ **Closed by #818** (2026-10-06, D2): a refused SMS commits a
    FAILED transmission, cancels the new offer and moves the order to
    `TRANSMISSION_FAILED` (unless another pharmacy still holds an open offer),
    audited, with the prescriber told; that state is routable, dispensable
    in-house, clarifiable and re-sendable. The provider's text, which can
    quote the number, is no longer stored or returned.
    `REQUIRES_EXTERNAL_FILL` is removed from the backend, the portal and both
    apps (0 rows on prod and dev, no CHECK constraint, no migration). What it
    was: #727 surfaces them under Needs attention so a legacy row carrying
    one is not stuck, but whether they should exist at all is undecided.
    Unowned.
  - `StockOutRoutingServiceImpl.appendNoShowReason` composes the English
    literal `"Partner no-show: "` into the reason it PERSISTS, which reaches
    French and Spanish prescribers verbatim — stored prose cannot be
    translated at render time. Owned by
    `fix/pharmacy-queue-cue-and-null-scope`.
  - The portal's `RoleContextService.hasAnyActiveRole` applies no role
    expansion, while `RoleGuard` and the shell nav go through
    `role-equivalence.ts`. Every in-component role gate is therefore narrower
    than the route hosting it: a physician or surgeon is refused controls the
    backend would serve them. #724 and #725 each hit this and fixed their own
    control. Unowned, and it is a portal-wide change.
  - `canSeeCritical`, `canAcknowledge` and `canReadBack` in `lab-results.ts`
    still take a role snapshot at construction, the shape #722 and #724 fixed
    for the release and sign controls. Unowned.
  - ~~`dashboard.ts`'s `acknowledgeResult` deletes rows from the local array
    and persists nothing, so a physician can click critical results away into a
    green "All results reviewed" card.~~ **DONE in #731** (merged 2026-09-25):
    `dashboard.ts:2595` now calls `labService.acknowledgeResult`, which posts
    to `POST /lab-results/{id}/acknowledge`. Kept here only to record that two
    earlier drafts of this bullet were wrong — the first said no endpoint
    existed (it did, `LabResultController:155`), and the second filed work that
    had already shipped.
  - The portal's `DispenseResponse` declares six fields `DispenseMapper` never
    sends (`patientName`, `pharmacyName`, `dispensedById`, `dispensedByName`,
    `verifiedById`, `verifiedByName`); the wire carries `dispensedBy` and
    `verifiedBy` as bare UUIDs. Nothing renders them today, so no dispenser
    name is shown anywhere. Unowned.
  - `GlobalExceptionHandler.handleAccessDenied` discards the message on every
    `AccessDeniedException` and returns the literal "Access denied", although
    several services compose a useful sentence there that no client can show.
    Unowned.
  - `hospital-portal/src/app/pharmacy/stock-routing.ts` pages properly
    (`decisionsPage`, `decisionsTotalPages`) but passes no `sort`, so the
    derived query's order is arbitrary and "page 2" is not a stable
    continuation of page 1 — half of the defect #727 fixed on the prescriptions
    list, not all of it. Unowned.

- **~~The reference range a patient is shown is not always the range their
  result was graded against, and can be labelled with a unit it was never
  expressed in.~~ Closed by #790** (2026-10-03): the patient read formats the
  range the grading used, labelled only with its own unit; when no range is in
  the result's unit, none is displayed. The grading half was closed by #819
  (2026-10-06, decision D1): a result whose unit matches no range (a range's
  effective unit is its own, else the test's) is not graded (`UNSPECIFIED`
  plus `unitMismatch`), raises no range-derived alert, is never auto-released,
  even with an explicit OBX-8 `N`, and reads "Not graded: units differ" on
  staff and patient screens; the analyser's own OBX-8 flag is still honoured.
  The parser now stores OBX-6's identifier, decoded, and #823 escapes it on
  the way out. As it stood before #819, a clinical decision:
  `findMatchingRange` still falls back to the first range in another explicit
  unit, so the severity flag (and critical alerting) can be computed against
  limits in the wrong unit and disagree with the now-blank displayed range.
  What it was: `PatientLabResultServiceImpl.formatReferenceRange` always
  formats `ranges.get(0)`, while `LabResultMapper.determineSeverityFlag` grades
  against `findMatchingRange(resultUnit, ...)`. On a test configured with two
  unit-specific ranges those are different rows, so a value graded NORMAL in
  mmol/L can be displayed beside the mg/dL limits. Worse, when `ranges[0]`
  carries no unit of its own, `formatReferenceRange` stamps the RESULT's unit
  onto its numbers as a fallback — so the patient reads limits that were never
  expressed in that unit, and the mismatch becomes undetectable from the client
  because the displayed string now always contains the row's unit.

  Both patient apps mitigate what they can in #732 and #733, which are still
  open: they withhold the green tick and the word "Normal" unless the displayed
  range is in the row's own unit. That heuristic cannot see the fallback case, by construction. The
  durable fix is server-side — format the range that was actually graded
  against, and never label a range with a unit that did not come with it — and
  it is not a cosmetic one: a patient reading 5.4 mmol/L against limits of
  70-110 mg/dL draws a conclusion, and self-interpretation is the whole point
  of showing a range. Unowned.

- **Access-control gaps found by chasing other access-control gaps.** Each was
  found while fixing something adjacent, which is the argument for finishing a
  family rather than the one instance that was reported.
  - **~~`GET /encounters/{encounterId}/avs` had no access control at all.~~
    Closed by #746 (merged).** Not a missing ownership check - no hospital
    scope either.
    `EncounterServiceImpl.getAfterVisitSummary` does a bare `findById`,
    confirms `checkoutTimestamp` is non-null, and maps; the controller does not
    even take the authentication object, while the `checkOut` handler twenty
    lines above resolves username, super-admin and hospital scope properly. Any
    authenticated caller in the role set — which includes ROLE_PATIENT and
    ROLE_RECEPTIONIST — reads ANY after-visit summary on the platform, across
    every tenant, given an encounter id. An AVS carries diagnoses, medications
    and discharge instructions. It was closed by #746 together with
    `GET /encounters/{encounterId}/notes/history`, which had only an
    `existsById` and was found by sweeping the controller.
  - ~~`GET /encounters/{id}` had hospital scope and no ownership.~~ Closed by
    #746 as well.
  - `GET /prescriptions/{id}` had the same ownership gap, bounded to the
    patient's own hospital because a patient principal always resolves one.
    Closed by `fix/prescription-read-patient-ownership`.

- **Two traps that made a security fix break the thing it protected**, both hit
  during the above and both worth knowing before writing the next one.
  - `authService.getCurrentUserId()` returns an id only for a
    `CustomUserDetails` principal and THROWS on a `JwtAuthenticationToken`, so
    a guard built on it answers 401 to a patient reading their own record once
    OIDC is on. Use `ControllerAuthUtils.resolveUserId`, and test against a
    real `JwtAuthenticationToken` with an `appUserId` claim rather than a
    password-path double.
  - `RoleExpansion` runs on the password path but **not** on the Keycloak path,
    so a role set that leans on `ROLE_DOCTOR` expansion silently excludes
    physicians and surgeons in a Keycloak deployment. Name them explicitly -
    **but only in a set that GRANTS access.** In a set that decides who is
    *not* a patient, naming them is backwards: see the bullet below on role
    sets that remove subject status, where doing exactly this opened an
    ownership bypass over Keycloak that had to be backed out.

- **~~`clinical.patient_diagnoses` has no `hospital_id` column at all~~ —
  closed by #790** (V171, 2026-10-03, the first of the three options): a
  nullable FK and an index, no backfill and never derived from
  `diagnosed_by`; the snapshot drawer's read is scoped to the readable set and
  accounted; a pre-V171 row (NULL) reaches a staff reader only when they are a
  verified super-admin, and the patient on the portal; a new row without a
  hospital is refused at insert. What it was: (V14), so
  the patient-snapshot drawer reads it patient-wide — unfiltered, not tested by
  `maySurface`, unaccounted — and it cannot be scoped without a migration.
  Deriving the scope from `diagnosedBy.getHospital()` is the subject-derived
  approach rejected twice elsewhere in this list. `fix/snapshot-and-review-
  queue-scope` swaps in the shared chart-access gate, which ENLARGES who
  reaches this read, so it is a live trade-off rather than inherited debt.
  **Three options and it is a product call: add the column by migration, drop
  the legacy read, or accept and record it.** Unowned, awaiting that decision.

- **Residuals from the access-control work, none blocking.**
  - `ResultReviewServiceImpl.getInboxItems` (called from `MeController`)
    keeps six more
    staff-id-filtered reads (consults, signatures, encounters, clarification
    counts, pharmacy notifications, refills). Not the same read as the review
    queue — those are items addressed TO the clinician rather than their own
    order history — so scoping them is a product question. Unowned.
  - **Closed by #790** (2026-10-03, `LinkedPatientLookup`: the own-record
    reads answer a duplicate like an unlinked account and log the account id
    and row count; the create paths keep the throwing form). Was:
    `patientRepository.findByUserId` is a derived `Optional` query and
    `V113__patients_user_id_integrity.sql` creates `uq_patient_user_id` only
    when no duplicates exist, so a tenant carrying duplicates gets a 500
    instead of the uniform 404. Pre-existing and shared by every
    `/me/patient/*` read. Unowned.
  - ~~`getPrescriptionAfterWrite` was guarded only by a javadoc.~~ Closed:
    `PrescriptionAfterWriteCallerGuardTest` (#744) pins its callers - two, the
    write handlers, since `resolve-clarification` moved back to the guarded
    read.
  - **Closed by #788** (2026-09-29, the route and nav no longer offer it).
    Was: `ROLE_ADMIN` sits on the `/prescriptions` route guard and nav item and on
    neither backend read, and `RoleExpansion` grants it nothing, so an admin
    opening the page gets "failed to load". Unowned.
  - `reachRecorder.recordReach` now derives reach from the status-filtered
    page, so a narrowed read records a narrower treatment-relationship trail.
    No caller combines `patientId` with `status` today; the API permits it.
    Needs a decision from whoever owns E8/E9 reach. Unowned.
  - **Addressed by #790** (2026-10-03): `hasAnyActiveRole` now expands the
    roles a user holds, so a physician or surgeon passes this gate. Was: the
    prescriptions page's `HISTORY_ROLES` gate uses `hasAnyActiveRole`
    against `ROLE_DOCTOR` - the portal half of the equivalence split, on a page
    where it was fixed for another gate. (`VERIFIER_ROLES` is pharmacist,
    pharmacy verifier and super-admin, with no `ROLE_DOCTOR`, so it does not
    share the gap; do not add doctor equivalence there, or prescribers are
    offered the verify button.) Unowned.
  - **Closed by #790** (2026-10-03): the payload is an
    `EncryptedStringConverter` column, and `PhiTextEncryptionBackfill`
    encrypts legacy rows after readiness. Retention was decided on
    2026-10-04 (D3) and shipped by #814 (2026-10-06, V177): the rows stay,
    the content is erased after 180 days (a failed message's after at most
    365), and a purged row cannot be replayed (409). Was:
    `integration_message_event.payload` is plain TEXT with no
    `EncryptedStringConverter`, and the dispatcher's parse-failure rows put raw
    HL7 in it. The body is the only diagnostic for an unparseable message, so
    the answer is encryption or retention, not deletion. Unowned.
  - **Closed by #782 and #790** (an EMPI refusal leaves a dead letter, and so
    do the three refusals before the gate). Was: the two `REJECTED_INVALID`
    exits on the A40 path record no dead letter at
    all, so a malformed merge leaves no evidence. Unowned.

- **~~Both patient apps still print raw wire enums on the health-records
  screens~~ — closed by #791** (2026-10-03: Android labels the treatment-plan
  and referral enums and decodes their real DTOs; iOS reads wire enums as
  words in the app's language). What it was: treatment plans (`REVISIONS_REQUIRED`) and referrals
  (`ACKNOWLEDGED`), in English inside the French build. The lab and pharmacy
  families were fixed in #728/#729; this family was not, and #732's body
  briefly claimed otherwise before being corrected. Unowned.

- **~~iOS `MedicalHistoryView` has no entry point.~~ Closed by #791**
  (2026-10-03, wired). What it was: Nothing in the app
  constructs it, so its 31 strings were latent rather than in front of
  patients. `fix/ios-missing-localized-keys` defines them anyway; whether the
  screen should be reachable is a separate product decision. Unowned.

- **The iOS `disclosures_role_*` fallback is English.** `roleLabel` humanises
  an unknown token, which is correct behaviour, but the humanised form is
  English — so a French patient reads "Lab Technician" on the screen that tells
  them who opened their record. Addressed in
  `fix/ios-missing-localized-keys`; recorded because the fallback pattern
  exists elsewhere.

- **~~`resolveHospitalId` silently scopes a super-admin to an incidental clinical
  assignment, and the 404 then lies to them.~~ Closed by #789** (2026-09-29):
  a super-admin is global until they name a hospital, and a per-patient read
  in global view answers 403 `GLOBAL_VIEW` "select a hospital" instead of a
  false 404. What it was: The resolver falls through
  `pinnedHospitalId()` to the caller's **newest** active assignment
  (`findAllDetailedByUserId` is `ORDER BY a.createdAt DESC`) and does so for a
  super-admin as well. So a platform administrator who happens to hold any
  clinical assignment is pinned to it without being told, and never reaches the
  global-view guards that several endpoints document. The sharp case: that
  administrator opens the patient-snapshot drawer on a patient registered only
  at hospital B and receives a 404 that is *by design* indistinguishable from
  "no such patient" — because scope silently resolved to A, their own
  incidental assignment. The refusal is working exactly as specified and
  telling them something false.

  This is a shared resolver, so it reaches well beyond the two endpoints where
  it was found; `fix/snapshot-and-review-queue-scope` corrected the Swagger and
  javadoc claims there, but the behaviour is untouched and is the real item.
  Deciding it means deciding what a platform administrator's default scope
  should be, which is a product question. Unowned.

- **The patient-snapshot drawer applies the cross-hospital sensitivity test to
  four of its sections and not the rest.** `SensitivityClassifier` has
  `effectiveCategory` overloads for `Encounter`, `Admission`, `Consultation`,
  `PatientProblem` and `NursingNote` only, so medications, vitals, lab results
  and pending orders are scoped but never tested by
  `CrossHospitalRows.maySurface`. A foreign **sensitive** prescription or lab
  result therefore surfaces on the same drawer where a foreign sensitive
  encounter is withheld — the filter is doing half its job and the shape of the
  half is invisible to the reader. Pre-existing; the javadoc on
  `PatientSnapshotServiceImpl` now states which sections are tested and which
  are not rather than reading as a guarantee. Unowned.

- **There is no runtime hospital switcher for anyone who is not a super-admin,
  and that becomes a clinical problem the moment the review queue is scoped.**
  (2026-10-04: still a decision. #789 made `?hospitalId=` work for any held
  hospital and answers a multi-hospital caller who names none with 400 rather
  than picking one.)
  `hospital-scope-chip.component.html` is wrapped in `@if (isSuperAdmin())`,
  and a staff member's `activeHospitalId` is written once by
  `SessionScopeService` at bootstrap. So a clinician credentialed at two
  hospitals has no way to change scope at all.

  With `fix/snapshot-and-review-queue-scope` live, that means **a multi-hospital
  clinician cannot reach their other hospital's lab review queue** — the picker
  every new scope hint points at does not exist for them. Their other
  hospital's released CRITICAL result is then reachable only through the
  escalation sweep, which chases it as unacknowledged while the person who
  would acknowledge it cannot see it. Scoping the queue is right; this is the
  half that makes it usable.

  The pieces exist: `RoleContextService.permittedHospitalIds` is already
  populated by `SessionScopeService` from the live assignment table (E9 #55b).
  What is missing is a staff-facing switcher driven by it. **This is a feature
  and needs the user's decision**, and it is the largest open item left by
  wave 3. Unowned.

- **~~`/in-basket`'s sibling panel does not follow the picker either.~~ Closed
  by #789** (2026-09-29, the panel reloads on the effective hospital). What it
  was:
  `<app-in-basket-panel />` loads once in its own `ngOnInit` against
  hospital-scoped endpoints, and the route is not `requiresHospitalScope`, so
  `outletKey` never advances. After a scope switch the lab category shows one
  hospital while the in-basket items and the unread badge still show the other.
  Unowned.

- **~~`RoleValidator.requireActiveHospitalId()` step 4 is authorities-based.~~
  Closed by #789** (2026-09-29: step 4 is deleted and `RoleValidatorTest` pins
  it). What it was: It
  returns null on `isSuperAdminFromAuth()` when `HospitalContext` is
  unpopulated, so an inflated authorities set can still resolve to an unbounded
  read — on every caller of that method, not only the ones audited in wave 3.
  Wants hardening centrally rather than guard by guard. Unowned.

- **`ControllerAuthUtils` is being imported into services.** (2026-10-04:
  root cause closed by #789, `authService.getCurrentUserId()` resolves a
  Keycloak principal through `PrincipalUserIds`, the link the filter verified,
  instead of throwing. Still open: the nine service imports; moving them is
  mechanical.) Both
  `fix/prescription-read-patient-ownership` and
  `fix/encounter-read-access-control` do it, for the same reason:
  `authService.getCurrentUserId()` throws `UnauthorizedException` for any
  principal that is not `CustomUserDetails`, including a
  `JwtAuthenticationToken` - it never returns null, so a null check around it
  on the OIDC path never fires, so the service layer has nowhere else to resolve a
  principal's user id. `resolveUserId` belongs in `security`/`utility`, or on
  `RoleValidator` beside `getCurrentUserId()`, with that gap closed. A shared
  refactor for after both land. Unowned.

- **A role set that REMOVES subject status must not name expanded roles.**
  Adding `ROLE_PHYSICIAN`/`ROLE_SURGEON` to a set is right when the set grants
  access and backwards when it decides who is *not* a patient: no annotation on
  these endpoints admits a surgeon, so over Keycloak — where `RoleExpansion`
  does not run — a `ROLE_SURGEON` + `ROLE_PATIENT` principal enters through the
  patient door and is then reclassified as a clinician, skipping the ownership
  guard. Caught and backed out on `fix/encounter-read-access-control`; the
  invariant now written there is **each set = its endpoint's `@PreAuthorize`
  minus `ROLE_PATIENT`, nothing added**. Note the opposite for
  `ROLE_SUPER_ADMIN`: `SUPER_ADMIN_INHERITS` contains `ROLE_PATIENT`, so a
  super-admin must stay named or they are treated as a patient and refused
  every record they do not own.

- **Cross-hospital reads do not reach the three encounter by-id endpoints, and
  on two of them that is a regression.** A clinician at hospital A who sees a
  lawfully surfaced hospital-B encounter in the visit history and clicks
  through to `/encounters/{id}/avs` or `/{id}/notes/history` now gets a 404;
  before `fix/encounter-read-access-control` it worked, because nothing bounded
  those reads at all. Wiring `readableHospitalIds`, `maySurface`, break-glass
  and `recordReach` into three by-id reads is a design change and the
  alternative was leaving cross-tenant PHI open. Unowned.

- **~~The `pr-review-response` skill told every agent to ready its own PR.~~
  Closed by #772** (coordinator mode: only the session working with the user
  readies; whoever pushes to a ready PR undoes ready first). What it was:
  that is how PRs with open findings kept reaching a merge-ready state. Step 6
  ends with `gh pr ready <PR#>`. With several agents running at once, each one
  that finished a review round did exactly what the skill said and readied its
  own PR - including over findings the coordinator had sent minutes earlier.
  Six PRs flipped to ready this way in one session; #750 was readied on the
  exact commit that had three unaddressed must-fix findings against it, one a
  super-admin regression, and #738 was merged in that state. Since this user
  merges whatever GitHub shows as ready, a self-readied PR ships its open
  findings. The skill needs a coordinator mode in which the agent pushes, hands
  back and leaves the PR a draft. **This is the most important process fix from
  the wave.**

- **~~The FHIR read API was open to every authenticated user, across every
  tenant.~~ Closed by #752 (who may reach `/fhir/**`: the chart-reader roles,
  checked in `SecurityConfig`) and #755 (`FhirTenantBoundaryInterceptor`: every
  request bound to a hospital the principal holds, the role checked AT that
  hospital, named ids gated before the provider, search bundles filtered).**
  What the two left, all hardening now that #774 closed the MRN
  disclosure:
  - **~~FHIR `Patient` read and search returned 500 for every caller.~~
    Closed by #774** (read-only transaction on the provider, writes mapped
    inside theirs, `@BatchSize` on the registrations). What it was: on prod
    too, before and after these PRs. `PatientFhirMapper` loads
    `hospitalRegistrations` lazily with no session open. The same shape makes
    a conditional create, or a PUT that changes nothing, answer 500 after the
    write has committed. A mapper/transaction fix. Unowned.
  - `X-Hospital-Id` for a principal with no hospital: platform-wide, not a
    FHIR residual, and closed by #770 (see the bullet after this one).
  - **No lab or reception role passes either layer**, so `Slot`,
    `Appointment`, `ServiceRequest`, `DiagnosticReport` and `Observation` are
    refused to their natural consumers. Nothing in the portal or the apps
    calls `/api/fhir`; whether any external integration does on prod is a
    question for the product owner. Per-resource matchers if it does.
  - **~~`KeycloakJwtAuthenticationConverter` flattens every realm client's
    roles~~ — closed by #780** (2026-09-27, realm roles only). Was: it
    flattened them (`resource_access.<client>.roles`, the loop at line 78) into
    `ROLE_*`, so a role an unrelated Keycloak client defines - `doctor`,
    `super_admin` - becomes a platform authority. That is why
    `ROLE_FHIR_CLIENT` cannot be granted safely and #752 admits no machine
    role. Read one client's roles, not all. Unowned. (That the same converter
    skips `RoleExpansion` is the role-equivalence bullets below.)
  - **Closed by #789** (2026-09-29: the local account comes from the
    `appUserId` claim plus a name match, the scope and roles from the live
    table). Was: a Keycloak token is bound through `hospital_id` but its role
    is read only from `role_assignments`, so a user provisioned without that attribute is
    refused. Fails closed; would lock such users out.
  - **Closed by #789** (every raw `getActiveHospitalId()` reader in main
    delegates to the resolver, except three lab readers it froze in
    `ActingScopeCoverageTest` for a later PR, which did not move them; new
    bullet at the end of the items). Was: the FHIR services that still read the raw context agree with
    the bound hospital only because the interceptor runs first: see "Two tenant
    resolvers disagree", whose list is short: grep `fhir/**` for
    `getContextOrEmpty().getActiveHospitalId()` - seven hits, including
    `FhirTenancy.requireHospitalScope` and `ObservationFhirResourceProvider`.
    The fix there is to delegate to `FhirTenantBoundary.boundHospital`.
  - `/fhir-bulk-status` (status, cancel, download) is outside the HAPI
    servlet, so the boundary does not cover it: it checks the union of the
    caller's roles, not the role held at the hospital. Its hospital comes
    through the header override, which is validated except in the empty
    permitted-set case above. Behind the export flag, off by default.
  - The boundary's `PATIENTS` and `UPLOADED_DOCUMENTS` queries count ANY
    registration, active or not, while `Patient.isRegisteredInHospital` and
    #750's PUT gate count only active ones. So a hospital a patient has left
    still reads their `Patient`, `$everything` and uploads over FHIR. Maybe
    right (the former hospital holds that history), maybe not; the two rules
    should agree either way. Unowned.
  - ~~`PatientFhirMapper` emits one MRN per registered hospital~~ on Patient
    read, search and write — closed by #774, which emits only the bound
    hospital's MRN (fixing the 500 would otherwise have switched this
    disclosure on). `$everything` and bulk export, which still carried every
    hospital's MRN, were narrowed to the bound hospital's by #788
    (2026-09-29). What it was: a read revealed the patient's other
    hospitals. (FHIR
    conditional create, which used to look an
    MRN up at whatever hospital the identifier names, is fixed: #750 searches
    only the caller's own hospital and audits ids only.)
  - The four previously unscoped providers cap their queries before the
    boundary filters (MedicationRequest at 200) and load foreign rows first.
    `Bundle.total` is reduced by every withheld entry, `_include` ones too -
    latent until a provider supports `_include`.
  - Access control now runs before the flag-off contract, so a caller without
    the role gets 403/404 where the documented answer was 405 (write off) or
    501 (`$export` off). Deliberate; the `fhir-r4-api` skill's "405 before any
    validation" wording needs updating to match.
  - `POST Patient/{id}/$everything` and `HEAD` fall to the writer matcher, so
    a consulting clinician is refused the POST form of a read they may GET.
  - SMART discovery still advertises `patient/*.read`, which the gate refuses.
  - The FHIR reader set exists three times (`SecurityConfig.FHIR_READER_AUTHORITIES`,
    `FhirTenantBoundary.READ_ROLE_CODES`, `EncounterController.ENCOUNTER_LIST_ROLES`)
    and the writer set twice (`SecurityConfig.FHIR_WRITER_AUTHORITIES`,
    `FhirTenantBoundary.WRITE_ROLE_CODES`); if the writer pair drifts, the
    path gate and the boundary admit different writers. `holdsRoleAt` also
    re-parses roles beside `RoleValidator.expandCodes`. One constant per set,
    one parser.
  - Sonar on #752/#755, all minor: the `"/fhir/**"` and `"Patient"` literals,
    two swapped `assertEquals` arguments, `PatientFhirResourceProvider.search`
    one point over the complexity limit, a hidden field in
    `FhirTenantBoundaryIT`, two S5778 lambdas. (Its S6809 on
    `FhirTenantBoundary.isVisible` is a false positive: the caller is itself
    `@Transactional`.)

- **~~`X-Hospital-Id` was honoured for ANY hospital when the principal held
  none.~~ Closed by #770**, which removed the empty-permitted-set clause from
  `HospitalContextRequestOverrides`: a patient (global `ROLE_PATIENT`
  assignment), a Keycloak token without hospital claims, or a user whose
  assignments were revoked can no longer act at a hospital by naming it. The
  one portal caller that sent the header with an empty set was a revoked
  staff member being pinned back into their hospital, i.e. the hole itself;
  the patient apps never send the header. #770 also stopped
  `PharmacyDirectoryController` trusting a raw `hospitalId` parameter and
  header, and stopped logging the raw malformed header value (log forging).
  What it left, all bounded by token lifetime or legacy data. **#789
  (2026-09-29) closed the first, second and fourth** (demotion is seen on the
  next request, scope and SUPER_ADMIN authority alike; both paths read the
  live assignment table; an out-of-set header is refused with 403
  `NOT_PERMITTED` and audited, the four scope-establishing calls excepted);
  the third is unchanged, and now also covers legacy `user_roles`-only
  super-admins (a data step before the prod sync):
  - A super-admin demoted after sign-in keeps the override until the token
    expires (`superAdminFlag` comes from the token).
  - On the Keycloak path the permitted set comes from the token's
    `role_assignments` / `hospital_id` claims, so a user revoked at a hospital
    keeps it until the token expires (the legacy path reads it live).
  - Staff whose role exists only in `user_roles`, with no assignment row, have
    no hospital at all; the portal already sent them no header, so only a raw
    API client lost the override.
  - A header the filter rejects is ignored, not refused, platform-wide: the
    request runs at the caller's own active hospital. Endpoints that take a
    requested hospital (encounters, insurance) still refuse it themselves.
    Whether a rejected header should be a 4xx everywhere is a platform
    decision, not recorded as a defect.

- **~~Cross-tenant defects on the FHIR write and EMPI paths.~~ Closed by
  #750:** `PUT /Patient/{id}` counts only an ACTIVE registration at the
  caller's hospital, and another tenant's lab result or identity answers
  exactly like a missing one. Still open:
  - ~~EMPI treated a missing scope as global view without the verified
    super-admin check (in `isVisibleTo` and `requirePatientInTenant`)~~ and
    ~~sent its Kafka events before commit~~ — both closed by #773 (one
    `CallerScope` per merge; `publishEvent` registers the send after commit,
    for every caller).
  - `/merge-by-patient` counting a discharged registration is **decided, not a
    defect**: the commonest duplicate is a discharged patient who comes back,
    and the hospital that discharged them must be able to merge the two
    records (#773 tried active-only and reverted it for that reason). #750's
    active-only rule stays on FHIR PUT, where a former hospital must not
    overwrite a record.
  - Only the identity's home hospital can finish a merge (`ensureIdentityForPatient`
    stamps `Patient.hospitalId`; `mergeIdentities` admits only the caller's
    stamp), although every registered hospital can start one. Which hospital
    owns an identity is the open design question below.
  - ~~`MllpInboundMergeService`'s interface javadoc and
    `MllpInboundMergeServiceImplTest`'s class javadoc still say EMPI's guards
    "pass unconditionally" and name the removed `isVisibleToCaller`.~~
    Corrected by #782.
  - ~~A verified super-admin in global view may write `Patient` unscoped, which
    contradicts `FhirTenancy`'s must-pin rule.~~ Closed by #789 (every FHIR
    Patient write needs one hospital).
  - `mergePatients` answers a misleading not-found for a legitimate merge
    whose identity is stamped with the patient's first hospital - which
    hospital owns an identity is an open design question. Unowned. (On the
    A40 path #782 answers it honestly, `REJECTED_NOT_OWNER` -> AR; the REST
    answer and the ownership question are unchanged.)
  - Left by #788 on purpose: `mergeVisibleIdentities` saves the survivor
    instance loaded before the lock (a concurrent merge changes only its
    `updatedBy`/`updated_at`, harmless today), and the opposite-direction race
    IT runs on H2, not Postgres.

- **~~Lab trend history was readable across every tenant.~~ Closed by
  #751.** `GET /lab-results/patient/{patientId}/test/{testDefinitionId}/compare-sequential`
  had no scope check at all and returned the patient's name with twelve
  results, and the same unscoped query fed the trend on `GET /lab-results/{id}`
  and `/{id}/compare`. The trend now reads only rows the caller's hospital
  ordered, performed or may see on a treatment relationship
  (`findTrendReadableAt`, tested against the database), and a null hospital
  pin is unscoped only for a verified super-admin. Found in that
  work: fourteen existing tests had been passing **only because of** the null
  defect - the suite never set a hospital scope, so the checks were skipped.
  Still open: `compare-sequential` has no restricted-chart (E8 #54) refusal,
  because `PatientChartAccess.require` would refuse the performing laboratory;
  `determineTrendDirection` throws an unhandled `NullPointerException` on a
  missing value; and `getAllLabResults`, `getLabResultsByLabOrderId` and
  `getLabResultsByPatientId` are unscoped but have no REST caller today.

- **~~Two tenant resolvers disagree, and that is the root cause of a whole class
  of defects found in this wave.~~ Closed by #789** (2026-09-29), after the
  design in #778: `ActingScope` (`Pinned`, `Global` for a live-verified
  super-admin only, `Refused`, and `PatientOwned` for a patient-only caller)
  from one `ActingScopeResolver`; `requireActiveHospitalId` and
  `resolveHospitalScope` are adapters; a `hospitalId` path variable or
  parameter narrows the scope before every handler
  (`HospitalIdNarrowingInterceptor`); an organisation is no longer a read
  scope (D13); the lifecycle gate runs on the Keycloak path too (D14). Ratchets:
  `ActingScopeCoverageTest`, `HospitalIdParameterCoverageTest`. What it
  was: `RoleValidator.requireActiveHospitalId()` and
  `ControllerAuthUtils.resolveHospitalScope` have different super-admin
  semantics - the second ignores `X-Hospital-Id` and honours only
  `?hospitalId` - and the raw `HospitalContext` value for an unpinned
  super-admin differs by auth path: from the JWT's `hospital_id` on Keycloak,
  from live assignments on the password path, so null for one with no
  assignment. Services that read the raw context instead of a resolver
  (`EncounterFhirWriteService`, `ObservationFhirWriteService`,
  `PatientEverythingService`, `FhirBulkExportService`) behave differently for a
  super-admin depending on how they logged in. Several fixes this wave had to
  choose a resolver locally; unifying them is the real fix. Unowned.
  Related, and currently latent rather than exploitable:
  `KeycloakHospitalContextResolver` derives `HospitalContext.superAdmin` from
  the authorities collection. That is safe today because those authorities come
  from Keycloak's signed token and no class under `security/oidc/` touches
  impersonation - but `isSuperAdminFromJwtClaim()`, which several fixes now
  rely on, stops being trustworthy the moment anything writes a
  `ROLE_SUPER_ADMIN` authority that did not come from the token.

- **HL7 residuals after bounding identifiers at parse time.** **All but the
  skill audit closed (2026-09-27 to 2026-10-03):** the rollback-only trap by
  #782 (`processMerge` marks its own transaction rollback-only, so the sender
  gets the intended AE); by #790 the bounded demographics and OBX-5 (AE and a
  dead letter, HTTP 400 naming the field), encrypted `EmpiMergeEvent.notes`,
  and every item of #753's deferred list (`Hl7SenderText.quote` for every
  sender value in persisted text, dead letters for the three A40 refusals,
  MSH-10 on a refused MSH-3/MSH-4 row, the A02 slot always quoted, a dead
  letter for an over-width PV1-19, the replay key stripping surrounding spaces
  only). Left by #790: a pre-deploy message whose MSH-10 starts or ends with a
  control character, retried after the deploy, is stored twice; the sender
  pair is still logged raw; the ADT visit projection reconciles on the sender
  in raw case; lab audit rows use `entityType("LabResult")`. As first written:
  - `processMerge` and `EmpiServiceImpl.mergePatients` are both `REQUIRED`, so
    a refusal from `mergePatients` marks the shared transaction rollback-only:
    the `REJECTED_INVALID` never reaches the sender, who gets a generic
    "Server-side handler error" from an `UnexpectedRollbackException`. The
    unit mocks hide it. Unowned.
  - Demographic fields (PID-5, 7, 8, 11) and OBX-5 are not bounded. An
    over-width value fails at flush as a generic "Server-side handler error"
    **with no dead-letter row**, so the sender retries indefinitely; on the ORU
    path it can also leave a RECEIVED row. Needs a refuse-or-truncate decision
    per field. Unowned.
  - `EmpiMergeEvent.notes` stores both MRNs and the raw sender pair as
    unconverted plain TEXT, the one place they survive the log scrub. Unowned.
  - Deferred by #753 (sender fields bounded at parse, refuse never truncate):
    - MSH-10 is quoted (`quotedControlId`) only in the ADT/A40 dead-letter
      reasons and the log lines #753 touched. It is formatted raw in the A02,
      A03 and auto-create audit descriptions, the ORU `LAB_RESULT_UPDATED`
      and `LAB_RESULT_RELEASED` audit descriptions
      (`MllpInboundLabServiceImpl`, `msgCtrlId=`), the persisted
      `EmpiMergeEvent.notes` (`MllpInboundMergeServiceImpl.buildNotes`) and
      the older log lines, so a sender can put ANSI escapes or line
      separators in persisted text. Changing them changes stored text; its
      own PR, and it should grep for every `controlId` concatenation rather
      than work from this list.
    - Three A40 refusals (same identifier, missing PID-3/MRG-1, no hospital)
      write no `integration_message_event` row and log no MSH-10.
    - A refused MSH-3/MSH-4 row records no MSH-10, although the AR now echoes it.
    - The ORU replay key and the projection's control id use `trim()`, so
      `ABC` and `ABC` plus a control character collapse into one idempotency
      key. Changes idempotency; needs its own decision.
    - The A02 over-width marker sits in the unquoted `destination=` slot, so a
      sender can write the marker text itself.
    - An over-width PV1-19 is dropped with AA and no dead letter (invisible
      before #753 as well).
    - HTTP HL7 ingest answers 404 `laborder.notfound` for an over-width field
      where a 400 naming the field would be honest.
    - There is no general quoting helper for sender text: `quoted()` is
      private and the public helpers are MSH-10-specific.
  - The skill audit: several skills still contradict the code and each other
    on raw-context reads, resolver choice and the MLLP correlation key. Worth
    one pass over all the skills against the code, rather than piecemeal inside
    PRs whose job is something else. Unowned. Note: #758 deliberately cut the
    multi-tenancy skill's "Resolving the tenant" section to four invariants,
    because prose kept contradicting itself describing two resolvers that
    disagree; the detail goes back only after the resolvers are unified.

- **~~Staff who are also patients, and the prescription twin.~~ Closed by
  #779** (2026-09-27): a staff member reads her own prescription at another
  hospital, as the patient copy, only while she holds `ROLE_PATIENT` and owns
  it, and a null scope is no longer a pass. #788 (2026-09-29) extended the
  rule to consultations, imaging, procedure and ultrasound through one
  ownership check (`PatientSubjectReadGuard.ownsAsItsPatient`), removing the
  `callerOwns` copies; #779 tests an expanded super-admin and the OIDC staff
  path. Still open from the list below: reach recording for the staff-owner
  read, the timing difference between the two refusals, and the remaining
  cleanups. #779 also left: the by-id read does not honour the
  treatment-relationship rows the list shows, so a prescription the list shows
  can answer 404 by id; the `hospitalId == null && !isSuperAdminFromJwtClaim()`
  guard exists in 8+ copies and belongs on `RoleValidator`;
  `getPrescriptionAfterWrite` keeps its null-scope pass by contract. What it
  was: The encounter
  follow-up (#754) lets a staff member read her own after-visit summary from
  another hospital. `/prescriptions/{id}` has the same refusal for a staff
  member reading her own prescription, and the step-4 null-scope fail-open that
  #746 closed for encounters. Unowned. Filed by #754 against its own fallback:
  - `ReaderRolePredicates.holdsPatientRole` is true for EVERY super-admin on
    the password path, because `RoleExpansion.SUPER_ADMIN_INHERITS` includes
    `ROLE_PATIENT`. Accepted for the encounter fallback (documented there);
    any new caller must weigh it. The suite never exercises an expanded
    super-admin: `authenticateAs("ROLE_SUPER_ADMIN")` bypasses `RoleExpansion`.
  - Not covered: a staff member with no resolvable hospital, cross-hospital
    reach recording for the staff-owner read, an OIDC test on the staff path,
    and the timing difference between the two refusals.
  - Cleanup: `callerOwns` duplicated, `isPatientOnly` could take
    `ReadEndpoint`, `ownerFallback` set on scopes that never use it, and the
    refusal tests call `x.getId()` inside `captureNotFound`'s lambda (Sonar
    S5778).

- **~~`PatientRepositoryRegistrationScopeTest` failed non-deterministically in
  CI; the cause was heap exhaustion, not the test.~~** (Closed by #757; the
  known risk below stays open.) It failed on three PRs
  in one night, each touching nothing near it, and every failure ends in
  `Failed to load ApplicationContext ... OutOfMemoryError: Java heap space`.
  Spring caches up to 32 test contexts and closes none before the JVM exits,
  each full context holding roughly 80-130 MB; with `forkEvery=250` the second
  fork builds about twenty contexts before this test, live heap climbs to
  about 1.9 GB of the 2 GB limit, and whichever context is built next dies.
  It passes on a rerun because whether it fits depends on how much
  soft-referenced cache a full GC can still free. The test itself is innocent.
  An earlier version of this bullet blamed H2 failing to drop the `platform`
  schema because ShedLock depends on it; that was wrong. Those DDL errors are
  logged and ignored once per context start, in passing runs as well as
  failing ones. Found alongside it: every `@SpringBootTest` on the test profile
  shared one H2 database name, so each context start dropped and rebuilt the
  schema under the others. **Closed by #757**: the context cache is capped
  at 8 in `src/test/resources/spring.properties` (so the IDE runner gets it
  too) and every context has its own H2 database. **Known risk it carries:**
  one database per context removes the implicit wipe every context start
  used to do, so a class reusing a cached context sees rows earlier classes
  left. The current order passes. A failure that appears only in the full
  suite, on rows the test did not insert (a duplicate key, an unexpected
  count), is this and not a flake; the fix is for that class to clean up
  after itself, not to share a database again.

- **Two layers of this codebase disagree about role equivalence.**
  `RoleExpansion` grants a physician or surgeon ROLE_DOCTOR while the
  authorities are built, so both clear a `hasAnyRole('DOCTOR')` annotation.
  `RoleValidator`'s per-hospital checks then match the stored ASSIGNMENT ROLE
  CODE against `{DOCTOR, ROLE_DOCTOR}` and know no such equivalence, so a
  surgeon passes the door and is refused by the service behind it — which is
  why #724 had to withhold the Sign control while #725 had to grant the
  resolve control, on endpoints that look identically annotated. Whether the
  equivalence should exist one layer down is a product decision, and it
  decides who may sign lab results, prescribe and co-sign. Until it is taken,
  the rule for anyone adding a control is: read what the SERVICE does, not
  only the annotation.

- **~~The cross-tenant oracle is still open on the ADT and merge inbound
  paths.~~ Closed by `fix/adt-merge-cross-tenant-oracle`.** Both services
  answered AR for a patient belonging to another hospital while an unknown one
  answered AE, so an allowlisted sender could learn that an MRN exists in a
  hospital it cannot read. The constant that carried the distinction is
  removed from the enum entirely, so no handler can reopen it, and the reason
  now lives in the integration message row rather than the ACK.

  Two things that branch found which were not in this bullet. The A40 merge
  path had a **second** oracle wearing an accept: the already-merged no-op
  answered AA *before* the tenant gate, so a sender could learn that two
  identifiers it does not own resolve to one patient elsewhere. And the two
  answers were still separable by **timing** — a short-circuited `||` made one
  case cost one query and its sibling two — which is now equalised. Partial
  ownership of an A40's two patients answers like owning neither, and the cost
  of that is stated on the PR: a legitimate merge where one side was only ever
  registered elsewhere now gets an unhelpful not-found.

- **Role equivalence stops at the annotation, and two layers disagree about
  it.** `RoleExpansion` maps PHYSICIAN and SURGEON onto ROLE_DOCTOR while the
  authorities are built, so both clear a `hasAnyRole('DOCTOR')` annotation.
  `RoleValidator`'s per-hospital checks (`isDoctor` and its siblings) then match
  the stored ASSIGNMENT ROLE CODE against `{DOCTOR, ROLE_DOCTOR}` and know no
  such equivalence, so a surgeon passes the door and is refused by the service
  behind it. #724 handled the one control it touched by not offering it; the
  general question — whether a surgeon or physician should count as a doctor for
  per-hospital authority, everywhere, or whether the annotation expansion is the
  thing that is wrong — is a product decision, and it decides who may sign lab
  results, prescribe, and co-sign. Related and separate: the portal's
  `RoleContextService.hasAnyActiveRole` applies no expansion at all, while
  `RoleGuard` and the shell nav go through `role-equivalence.ts`, so every
  in-component role gate is narrower than the route that hosts it. (That half
  closed by #790, 2026-10-03; #789 left the per-hospital equivalence as the
  product decision it is.)

- **~~The co-sign path picks a doctor's oldest staff profile.~~ This bullet was
  wrong, and the real defect was worse.** A doctor cannot have two staff
  profiles: `Staff.user` is `@OneToOne(unique = true)`, the entity carries
  `uq_staff_user` on `user_id`, and V8 created `uq_staff_user_id` and never
  dropped it. **One staff row per user, globally.** Multi-hospital membership
  is `UserRoleHospitalAssignment`, which `resolveAssignmentForStaff` in the
  same file already relies on. So there was never an "older profile" to be
  matched to.

  What was actually true on the co-sign path: its own javadoc said the
  co-signer "must hold a prescribing role at the prescription's hospital", and
  **nothing checked it**. `findFirstByUserIdOrderByCreatedAtAsc` accepted a
  staff row anywhere, so ROLE_DOCTOR somewhere plus a staff row somewhere was
  the entire gate. That is an authorization gap, not an over-refusal — the
  opposite failure from the one recorded here. Closed by
  `fix/cosign-staff-profile-by-hospital`, which anchors on the prescription's
  hospital and requires an active DOCTOR/PHYSICIAN/SURGEON assignment there.

  Recorded this way rather than deleted because the wrong version of this
  bullet nearly produced a wrong fix: the first round of that PR copied #717's
  shape and would have REFUSED the legitimate cross-hospital co-signer.

- **#717's `resolveDoctorAtHospital` over-refuses today, and it was copied as
  a model.** `PrescriptionClarificationService` looks the co-signer up with
  `findByUserIdAndHospitalId(userId, rxHospitalId)`. Since a doctor has exactly
  one staff row, a doctor whose row is filed at hospital A is refused a
  clarification at hospital B even holding an active doctor assignment there.
  `EncounterServiceImpl:620` (`cosignEncounterNote`) has the identical shape.
  Both are merged and live. The right credential is an active assignment at the
  anchoring hospital, with the staff row used only as the FK to record — which
  is what the co-sign fix now does, so the two paths are currently divergent
  and should not stay that way. Unowned.

- **`PrescriptionServiceImpl.resolveStaffContext` (prescription CREATE) shares
  the first-profile query**, and `determineHospitalId` then derives the order's
  hospital from `staff.getHospital()`, so an order can be filed at the wrong
  hospital or die on `prescription.encounter.staff.hospital.mismatch`. A
  different anchor question from co-signature — there is no prescription
  hospital yet and the active scope can be null — so not the same fix. Unowned.

- **`resolveAssignmentForStaff` blunts half of the role widening** that the
  co-sign PR applied: it looks up `DOCTOR`/`ROLE_DOCTOR` only, so a surgeon
  still cannot WRITE an order at a hospital other than their staff row's, now
  failing with a confusing 400 rather than a clear refusal. Pre-existing, and
  true for nurse and midwife too. Belongs with the role-equivalence decision
  below. Unowned.

- **Platform Management: three things #807 left (2026-10-04).** (a)
  Release-window times are `LocalDateTime`, stored without a zone and compared
  with the server's `now()`, while the portal form sends the browser's local
  time, so a window is right only when both share a zone (pre-existing). (b)
  The organization pickers on the Platform page load the first 50
  organizations only (the existing page size). (c) Department platform links
  have no UI and no enable/disable endpoint, only create and delete.

- **~~Angular 22.2 deprecates `@angular/animations` and
  `@angular/platform-browser-dynamic` (2026-10-04).~~ Done (#854,
  2026-10-10): both removed.** Dependabot's group bump skipped both, twice:
  on #801 they were brought to 22.2.0 by hand, and on #846 they stayed at
  22.2.0 while `@angular/core` went to 22.2.1, so `npm ci` failed with
  ERESOLVE. Nothing referenced either one (no import in `src/`, nothing in
  `angular.json` or the tsconfigs; `platform-browser`'s peer on animations
  is optional), so the replacement turned out to be a removal.

- **No check that the pinned Angular framework packages agree (2026-10-10).**
  Twice (#801, #846) a Dependabot group PR left one framework `@angular/*`
  a patch behind `@angular/core`, and it only surfaced as an ERESOLVE in
  `npm ci`. A small script in the portal gate that fails when the
  exact-pinned framework entries in `package.json` differ would flag it on
  the Dependabot PR itself (the CLI line - build, cli, ssr - is a caret
  range on its own version, see `.github/dependabot.yml`).

- **The portal overrides Vite to 7.3.5 under an Angular 22 builder that
  wants Vite 8 (2026-10-11).** `overrides.vite` was set to 7.3.5 by
  f4f70b844 (a security pin, Angular 20 era) and never revisited; on
  develop `@angular/build` 22.2.x pins vite 8.x, yet the tree holds one
  vite at 7.3.5. `ng build` and Karma barely touch Vite, so CI stays green;
  `ng serve` and HMR run the builder on the wrong major (a local `ng serve`
  failure was seen in the #855 worktree, unconfirmed as this cause). Drop
  the override or move it to a patched 8.x, then run `npm start`.

- **Push notifications have app code and no backend (2026-10-04).** #791
  shipped dormant push registration on both apps (FCM initialised only when
  four BuildConfig values exist; APNs registration on iOS), but V176, the
  device-token table, was not created (refused by the permission classifier),
  so there is no device-token endpoint and no send path. Also owed, not
  faked: the Android FCM values (`FCM_APPLICATION_ID`, `FCM_API_KEY`,
  `FCM_PROJECT_ID`, `FCM_SENDER_ID`) and their CI secrets; on iOS, Push on the
  App ID, the `aps-environment` entitlement, and an APNs .p8 key and Key ID for
  the backend. The runbook's push section is a placeholder.

- **Twelve (verb, path, role) entries, over seven handlers, where the URL
  matcher is narrower than the annotation, frozen by #789 (2026-09-29).**
  `PreAuthorizeMatcherPairingTest` accepts them as today's behaviour, each
  with a reason. Chart writes: DELETE `/patients/{id}/allergies/{allergyId}`
  for DOCTOR, NURSE and PHARMACIST; DELETE
  `/patients/{id}/diagnoses/{diagnosisId}` for DOCTOR; DELETE
  `/patients/{patientId}/photo` for DOCTOR, MIDWIFE, NURSE and RECEPTIONIST;
  PUT `/patients/{id}/allergies/{allergyId}` for PHARMACIST. These, and PUT
  `/staff/{id}/lab-role` for LAB_DIRECTOR, are decisions about which layer
  is right. The other two, GET `/lab-qc-events/summary` for ADMIN and GET
  `/lab-specimens/{specimenId}/label.pdf` for HOSPITAL_ADMIN, are marked in
  the test as owned by the batch's lab PR (#790), which left them in place.

- **What #790's migrations leave for the user to decide (2026-10-04).** Each
  is fail-safe and counts or names what it would not touch: V167 leaves the
  pre-#740 "Partner no-show: " rows that no audit row corroborates as prose;
  V168 leaves lab rows whose upper-cased replay key collides; V169 and V175
  leave orphans and dangling assignments in place (NOT VALID); V170 keeps a
  `*_v2` table that holds rows; V172 skips the case-insensitive username index
  while case-variant groups exist, so the stranded-lockout leak is closed by
  the id-keyed throttle alone on such a database. Reconciling, dropping or
  merging any of them is a decision; the deploy log names them.
  `integration_message_event` retention, undecided then, was decided (D3) and
  shipped by #814 (V177).

- **Redundant PHYSICIAN / SURGEON compensations after #780 (2026-10-04).** The
  Keycloak path expands roles now, so `SecurityConfig.FHIR_READER_AUTHORITIES`
  / `FHIR_WRITER_AUTHORITIES` and 14 `@PreAuthorize` lists in `MeController`
  still name PHYSICIAN and SURGEON for nothing; #780 kept them and left the
  removal to a later PR. Pinned, not changed: the Keycloak path upper-cases a
  non-canonical role name and the HMS path only prefixes it
  (`nonCanonicalRoleNamesDifferBetweenThePaths`). If `seed-keycloak.ps1`'s
  `hms-backend` capability roles are ever wired, read exactly
  `resource_access.hms-backend.roles`.

- **Account residuals from #781 (2026-10-04).** `POST /auth/me/change-password`
  counts no failures and answers a wrong password with 401, which the portal's
  interceptor retries after a refresh. Hospital staff can no longer find a
  super-admin in the chat picker (platform accounts hold global assignments);
  whether staff should see platform operators is a product call, and opening
  it exposes the accounts most worth targeting.

- **Copy decisions #791 left (2026-10-04).** The drifted spellings across
  labels that read the same (listed in #791's hand-back, not reworded), and
  the Spanish wording of the new shift, leave and employment-type groups,
  marked NEEDS COPY REVIEW in its commit (Spanish had no wording to mirror).

- **`ActingScopeCoverageTest` still carries the allowances #789 left for the
  other PRs of its batch (2026-10-04).** Every allowance tagged for a sibling
  PR, as the test reads on develop:
  - Tagged for "the pharmacy/lab/HL7 PR" (#790):
    - raw `getActiveHospitalId()` reads in `LabResultServiceImpl`,
      `LabTestDefinitionServiceImpl` and `LabTestDefinitionController`, each
      a one-line move to `ActingScopeResolver.pinnedHospitalIdOrNull()`;
    - the deprecated `isSuperAdminFromAuth()` in `LabOrderServiceImpl` and
      `LabResultServiceImpl`;
    - a reconciled-authority check in `PharmacyRegistryController`;
    - local `ctx.isSuperAdmin()` reads in `LabInstrumentServiceImpl`,
      `LabInventoryServiceImpl` and `LabResultServiceImpl`.
  - Tagged for "another PR of this batch":
    - the own-pin read in `UltrasoundServiceImpl`;
    - the reconciled-authority checks in `CdsAcknowledgementServiceImpl` and
      `PrescriptionSmsDispatchServiceImpl`;
    - a local `ctx.isSuperAdmin()` read in `ConsultationServiceImpl`.

  #788 merged three minutes before #789, and #790 did not move them, so the
  allowances stand on develop. The test's other allowances (the resolver
  itself, the lifecycle gate, the deprecated adapters, the verified-signal
  reads, the own-pin reads) carry permanent reasons and are not debt.
  Moving each tagged call and deleting its allowance is the whole job.

- **~~G13: a pharmacist cannot claim a work-queue prescription (2026-10-07).~~
  Closed by #830** (2026-10-07, V179): advisory claim / release / take-over
  on the dispensing queue, ended by every exit write, audited after commit.

- **G13 residual: the claim is not shown on `/pharmacy/stock-routing/:id` nor in the shared clarification dialog (2026-10-07, left by #830).** The server still records the implicit take-over. Open.
- **G13 residual: the previous holder is not told their row was taken over, in-app or by push (2026-10-07, left by #830).** Open.
- **G13 residual: no claim on the lab, imaging or any other work queue (2026-10-07, left by #830).** Open.
- **G13 residual: no purge of claim rows left by paths that do not release them (2026-10-07, left by #830).** They are invisible once the order leaves the queue and harmless; only a prescription delete removes them. Open.
- **G13 residual: claim updates reach other pharmacists by 60 s polling, not server push (SSE/WebSocket) (2026-10-07, left by #830).** Open.
- **Pharmacy work queue: releasing your only claim on the last page of the Mine filter can reload an empty page (pre-existing paging, made likelier by G13 #830).** Open.
- **Assignments: an admin can attach another hospital's existing account and then see it.** Needs its own design: holder-only acceptance for existing accounts (not the registrar's code), likely an accepted-by-holder date + backfill so old/retired rows stay visible. Open (from #829/#831 review).
- **~~Assignments: create accepts `dto.registeredByUserId` from the caller, so an admin can name any user as registrar.~~ Closed by #831**: the registrar is always the caller, resolved by id; request fields are ignored on create and update.
- **Users: `POST /users/admin-register` reuses an existing identity matched by email/username/licence, which may attach a row to another hospital's user and expose the account.** Check as part of the attach-and-see item above. Open.

- **The patient SMS in `PartnerExchangeService.applyReply` is sent before
  commit (2026-10-07, left by #812).** `channel.notifyPatientAccepted`
  (`PartnerExchangeService.java:316`) and `notifyPatientDispensed` (:335) send
  inside `handleInboundReply`'s transaction. A send failure cannot fail the
  webhook: the only channel, `SmsPartnerNotificationChannel`, sends through
  `trySend` (`SmsPartnerNotificationChannel.java:132`), which catches and logs
  every failure (:140). The gap is the order: if the transaction then rolls
  back (an optimistic-lock failure, for example), the patient has already
  been told the partner accepted or dispensed. Fix: send after commit, as
  `PrescriberPharmacyNotifier` already does for the prescriber. Open.

- **Partner-channel residuals of #812 (2026-10-07).** (a) A partner SMS that
  fails to send is only logged (`WithdrawnOrderPartnerHandler.java:151`, as
  everywhere in the partner channel), never audited. (b)
  `withdrawPartnerOffers` skips every decision that is not PARTNER
  (`WithdrawnOrderPartnerHandler.java:71`), so a BACKORDER decision on a
  withdrawn order stays PENDING, and (c) nobody is told that back-order was
  cancelled. Open.

- **The portal's lab-order edit form re-attributes the order to the editor
  (2026-10-07, left by #811).** `openEdit` in
  `hospital-portal/src/app/lab/lab.ts:336` sends the editor's own
  `orderingStaffId`, and :338 the editor's first active assignment
  (`activeAssignmentId`, set at :158). Since #811 the server keeps the order's
  assignment when its clinician is kept and refuses another person's, but an
  edit by a colleague still makes the colleague the ordering clinician. The
  form should send the order's own values. Open.

- **Outbound HL7 puts the patient name in PID-6 (2026-10-07, found by
  #823).** `Hl7v2MessageBuilder.pid` (`Hl7v2MessageBuilder.java:463`) writes
  `PID|1||id|||name`, which is PID-6 (mother's maiden name), not PID-5
  (patient name), so a receiver reading PID-5 gets no name. Pre-existing.
  Open.

- **A coded OBX-5 goes out as escaped `ST` text (2026-10-07, left by #823).**
  The inbound parser stores a coded value (`CE`, `CWE`, `CNE`, …) as received
  and stores no OBX-2 value type, so the outbound ORU
  (`Hl7v2MessageBuilder.java:118`; `valueType` at :127 picks only `ST` or
  `FT`) sends it as text with its component separators escaped. Fixing it
  needs a column for the value type (a migration, V178 if it is next). Open.

- **Dependabot security updates ignore `target-branch` (2026-10-07).**
  `.github/dependabot.yml` sets `target-branch: develop` for every ecosystem
  (its header explains why main must not take bumps directly), but security
  updates always target the default branch: #809 and #810 merged straight to
  main (prod) on 2026-10-05 and had to be merged back by #822 (#815 closed).
  Either turn off Dependabot security updates for main in the repository
  settings, or back-merge each one. A repository-settings decision for the
  user. Open.

- **External providers (P4): Partner stock on e-Keneya.** Out of v1 by the
  user's decision of 2026-10-07. A provider pharmacy's stock held in e-Keneya,
  so a `Dispense` row can exist at a provider
  (`DispenseServiceImpl.requireDispensary` widened). Q15. Needs its own plan
  before work starts (`docs/plan/external-provider-organisations-plan.md`,
  §10.1). Open.

- **External providers (P4): Partial fills and generic substitution at a
  partner pharmacy.** Out of v1 by the user's decision of 2026-10-07. With the
  prescriber's approval; in v1 the pharmacy refuses or asks for a
  clarification. Q14. Needs its own plan before work starts
  (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Billing and claims between parties.** Out of v1
  by the user's decision of 2026-10-07. Provider invoicing and insurance
  claims by providers; in v1 the patient pays the provider directly, outside
  e-Keneya. Q16. Needs its own plan before work starts
  (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): FHIR `MedicationDispense`.** Out of v1 by the
  user's decision of 2026-10-07. Mapper and resource provider for partner
  dispenses (`MedicationRequest` exists; a provider bean auto-advertises).
  Q17. Needs its own plan before work starts
  (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Walk-in patients at a provider.** Out of v1 by
  the user's decision of 2026-10-07. A patient going straight to a private lab
  or pharmacy without a hospital order; needs a new fence design, since v1
  forbids registration at providers. Q18. Needs its own plan before work
  starts (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Multi-branch provider chains.** Out of v1 by the
  user's decision of 2026-10-07. An `Organization` of type PHARMACY or
  LABORATORY grouping its facility rows; v1 is one site per facility row, and
  the RCCM/IFU uniqueness among verified facilities must be relaxed. Q19.
  Needs its own plan before work starts
  (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Provider-owned lab catalogs.** Out of v1 by the
  user's decision of 2026-10-07. A private lab's own test definitions and
  reference ranges; v1 uses the order's definition, and a unit mismatch shows
  "Not graded: units differ" (#819). Q24. Needs its own plan before work
  starts (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Provider self-registration with a review queue.**
  Out of v1 by the user's decision of 2026-10-07. In v1, onboarding is super-admin
  only (Q1). Needs its own plan before work starts
  (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Document upload for provider verification.** Out
  of v1 by the user's decision of 2026-10-07. The RCCM, IFU, CNSS and licence
  documents are checked offline in v1 (Q2). Needs its own plan before work
  starts (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers (P4): Patient self-routing in the app.** Out of v1 by
  the user's decision of 2026-10-07. The patient picks the pharmacy or lab in
  the app; in v1 the patient chooses and staff record it (Q5). Needs its own
  plan before work starts
  (`docs/plan/external-provider-organisations-plan.md`, §10.1). Open.

- **External providers: `ProviderCallerResolver` derives the live context a second time** (the STOMP interceptor and the confinement filter's fallback), beside `ActingScopeResolver.liveContext` and `KeycloakHospitalContextResolver`; fold it into the one resolver (found in #835's round-7 review). Open.

- **External providers: a confined request looks its handler up twice** (`ProviderConfinementPolicy.allows`, then the DispatcherServlet); carry the first lookup's result instead (found in #835's round-7 review). Open.

- **External providers: `RecordAccessPolicyImpl.readableHospitalIds` re-reads the acting hospital** (`findById` in `actsAtProvider`, `evaluate` and the per-registration loop) within one request; read it once (found in #835's round-7 review). Open.

- **External providers: `ActingScopeResolver.liveContext` walks the assignments three times** (the collect loop, `providerFacilityTypes`, `staffHospitalIds`); fold them into the one loop (found in #835's round-8 review). Open.

- **External providers: `NotificationServiceImpl.isUnconfinedStaff` recomputes the live context** for a broadcast mark even when the request's holder already carries the caller's own; reuse a matching holder context (found in #835's round-9 review). Open.

- **External providers: the confinement filter's fallback discards a non-confined context it computed**, and `ActingScopeResolver.ensureContext` computes it again later in the request; keep it for the request (found in #835's round-9 review). Open.

- **External providers: `Pharmacy.create` and the catalog's `resolveCreateHospital` are clinical-only**, but P2-PH's provider sale path needs a dispensary and a catalog at the PHARMACY facility; revisit them in P2-PH (found in #835's round-10 review). Open.

- **External providers: open STOMP subscriptions (the tracker, the broadcasts) are not re-evaluated after a revocation or a move to a provider facility** until the client reconnects; needs an outbound-channel check or a forced disconnect on assignment change. Acceptable before any provider is verified; fix before P2 (found in #835's round-10 review). Open.

- **External providers: the clinical-only rule lives at ~70 `findClinicalById` call sites**; a repository-level filter (a Hibernate `@Filter`, or a clinical `findById` default with an explicit any-type finder) would hold it in one place (found in #835's round-11 review). Open.

- **External providers: the session bootstrap builds a whole live context for one boolean** (`providerUser`); compute the provider types from the assignments it already holds (found in #835's round-11 review). Open.

- **External providers: before verifying the first provider on prod** (from #835's
  round-13 review; none can occur while no provider is verified). Open:
  - The portal's emergency-broadcast client ignores the server's
    `access-denied` / `unavailable` verdict and resets its reconnect counter on
    every connect, so a provider user it connects anyway (bootstrap failed, so
    `providerUser` defaulted to false) reconnects every 5 s.
  - The shell's broadcast gate runs once: a later bootstrap that reports
    `providerUser=true` (impersonating a lab or pharmacy user, a re-bootstrap)
    does not close an open socket.
  - During a DB outage the STOMP broadcast fallback lets the ws-ticket's roles
    vouch with no CONNECT-time window, so a user who became a provider after
    the handshake keeps the broadcast topics until the DB is back.
- **External providers: one place for "resolve the caller, DB failure = retryable"**:
  the classification is hand-written in `NotificationServiceImpl`,
  `ProviderFacilityConfinementFilter.fallbackContext` and
  `WebSocketSubscriptionInterceptor.resolve`; move it into `ProviderCallerResolver`
  (from #835's round-13 review). Open.
- **External providers: clinical list queries load whole entities** where ids or an
  active filter would do (`findAllHospitals` in the appointment super-admin view and
  platform analytics); add an id projection and an active clinical finder (from
  #835's round-13 review). Open.
- **External providers: `RecordAccessDenialReason.PROVIDER_FACILITY` says it is evaluated
  first**, but an inactive pharmacy/lab answers `HOSPITAL_UNKNOWN`; fix the doc or the
  order (from #835's round-13 review). Open.
- **External providers: the provider admin profile has no opening hours and no
  accepting-orders switch** (plan §3.1 lists both). They need columns on
  `hospital.hospitals`, so a migration, and P1 takes none: slice 3 (P1-T5)
  changes the operational phone, email and website only. Deferred to P2-PH,
  in its V181 (user decision on #840). Open.
- **External providers: `/provider/**` still tells an authenticated hospital user
  that the path exists through MVC's own answers** (a wrong method 405 with its
  `Allow` header, a wrong media type 415, a malformed JSON body 400), which come
  before any handler. The handlers answer everything else exactly as an unmapped
  path (slice 3). Closing it needs the confinement filter's treatment for every
  caller on that prefix. Low value: the paths are public in the portal. Open.
- **External providers: AC-15's disclosure accounting is not built yet.** No
  provider read surfaces patient data in P1, so slice 3 adds no helper: P2-PH
  and P2-LAB add the `RECORD_SHARE` accounting (acting = the provider, source =
  the ordering hospital, a description of its own) with their first real
  caller, and its per-day dedupe keyed on the offer or the order (a key without
  it under-reports, see `CrossHospitalReachRecorder.recordBatchedReach`). Open.
- **External providers: the provider admin pages read the caller's assignments
  several times per request, by their own rule** (`ProviderSeatResolver`, then
  `UserAccountAccess.providerAdministeredFacilities` and `providerStaffScope`,
  then the member's rows twice), instead of reusing the request's
  `HospitalContext` (`staffHospitalIds`, `hospitalFacilityTypes`), so the seat
  can also drift from the confinement's view of the same caller. Derive the seat
  from the context and carry one caller read through the request (found in
  #840's rounds 2 and 3, again in round 4). Open.
- **External providers: the provider profile runs two verification queries**
  (latest, then latest VERIFIED) where one does: a VERIFIED row, when there is
  one, is the latest (V180's partial unique index) (found in #840's round-3
  review, again in round 4: `toProfile`). Open.
- **External providers: `PROVIDER_DIRECTORY_AUTHORITIES` holds no laboratory
  role**, so lab staff who send work to an external laboratory cannot read the
  provider directory. Decide with P2-LAB's lab routing (found in #840's round-3
  review). Open.
- **External providers: the provider admin pages need ROLE_PROVIDER_ADMIN in the
  token** as well as the live assignment (the assignment service's scope reads
  both), so on Keycloak they answer as unmapped until P1-T11 adds the realm role.
  Same as `POST /users/admin-register` today. Open until P1-T11.
- **External providers: the facility audit trail scopes through a live assignment
  join**, so rows whose assignment was hard-deleted vanish from it; it needs a
  `hospital_id` snapshot on `audit_event_logs` (a migration: V183 is #853's MFA
  hotfix, V184 #852's admin-disable marker, V185 the users phone E.164 backfill, the Sage export plan now uses V186, so
  take the next free number when this is scheduled) (found in #852's round-1
  review). Open.
- **Provider audit page: its 400 answers are English text.** A bad `page`/`size` on
  `GET /provider/audit` answers "The page size must be at least 1." and similar as
  literal English (IllegalArgumentException), not message-bundle keys: the
  backend-composed-text layer of French completeness (found in #852's round-9
  review). Open.
- **Provider pages: fold leave/retry/stale-answer/404-invalidate into followFacility.**
  The four provider pages (home, profile, staff, audit) each repeat the same
  clear-on-leave, retry, drop-a-stale-answer and invalidate-on-404 code around
  `followFacility` (found in #852's round-4 review). Open.
- **~~External providers: an account has no "disabled by an administrator" flag~~ Done
  (#852 round 6, V184 `security.users.deactivated_by_admin_at`).** An administrator's
  disable (a real active -> inactive change, or a soft delete) is recorded; while it is
  set neither a provider re-invite, an invitation code nor an activation link switches
  the account back on. Limit, on purpose: no backfill, because a disable made before
  V184 cannot be told from a revoked invitation (both clear the code). Before the prod
  sync, list inactive provider-staff accounts that never signed in and check none was
  disabled by an administrator.
- **Provider staff list: one `userRoles` load per member.** `toMember`'s `manageable()`
  check walks each member's global roles, which the batch staff queries do not fetch:
  N+1 on every staff-page load. Fetch `user.userRoles.role` in the batch, or pass the
  resolved roles in (found in #852's round-8 review). Open.
- **The "disabled by an administrator" rule lives in its callers, not on `User`.**
  V184's marker is set or read by hand in three writers (user update, soft delete,
  restore) and four readers (two verify-email paths, assignment confirmation, the
  provider re-invite). Any other path that calls `setActive` (an import, a Keycloak
  sync) skips it. Move it onto the entity (`disableByAdmin()`, `enableByAdmin()`,
  `activateFromInvitation()`) and make `setActive` private to it (found in #852's
  round-7 review). Open.
- **Provider audit trail query scans platform-wide `USER_ROLE_ASSIGNMENT` rows.** The
  facility trail filters every role-assignment row of the platform through correlated
  seat subqueries, twice per page (content and count). Anchor it on the facility's
  assignments (`idx_audit_assignment`) UNION the target-assignment branch, and return a
  `Slice` for "has more" instead of a counted `Page` (found in #852's round-6 review). Open.
- **The appointment calendar keeps the hospital it opened with.** The hospital id is
  read once in `ngOnInit` and captured by the events source, so a global-scope user who
  switches the scope chip while on `/appointments/calendar` keeps seeing (and fetching)
  the first hospital under the new chip. Pre-existing; read the scope at fetch time, as
  the other scope-aware pages do (found in #855's final review). Open.
- **Onboarding e-mail residuals (#865, dev test defects D10-D14).** (a) D14: the app adds
  no unsubscribe link and no `List-Unsubscribe` header; the one seen on dev is injected
  by the SMTP provider: disable subscription tracking for the transactional sender (dev
  and prod). (b) D10: a new staff account with SEVERAL roles still gets the welcome mail
  plus one assignment mail per code; one mail needs a multi-code activation screen.
  (c) D11: partner pharmacy SMS templates (`sms.partner.*`) still start "HMS Rx"; rename
  with the partner owners (replies parse the prefix). (d) D12: staff mails render in
  French because `User` has no language; add a preferred-language field. Open.
- **The patient apps and the refresh 409 (#853): fix before their next release.** A
  refresh token is now spent atomically: of concurrent refreshes with one token, one
  wins and the rest get 409 "superseded". The portal retries (the shared cookie has
  rotated); the apps do not. iOS fires concurrent refreshes and surfaces the 409 as a
  request error; Android refreshes under a mutex but clears the tokens (signs out) on
  any non-2xx, so a 409 would sign the patient out. Both: single-flight the refresh,
  and on 409 retry the original request with the token the winner stored. Both apps
  are with testers only today (found in #853's round-8 review). Open.
- **One refresh parses the same JWT 6-7 times.** `isRefreshToken`, `getIssuedAt`,
  `getJtiFromToken`, `getUsernameFromJWT`, `getExpiration` each verify the signature
  again; the MFA verify does the same. Parse once and read the claims (found in #853's
  round-8 review). Open.
- **Per-user MFA lockouts can be used to lock the real user out (#853, accepted).** The
  login code budget and the step-up budget are per user (5 wrong codes, 15 minutes), so
  someone holding only the password can lock the user's MFA sign-in, and someone holding
  a stolen session can lock their step-ups (the emergency controls included). That is
  the price of brute-force resistance. Mitigations to weigh: key the budget per user AND
  source, a super-admin unlock, a backup code bypassing the lock (found in #853's
  round-9 review). Open.
- **MFA login: a code read before an authenticator swap can still be claimed after it.**
  `verifyMfa` reads the current secret, then claims the step by (user, method, step); a
  replacement confirmed in between resets the step, so an old-authenticator code can
  sign in once in that window. Narrow (password + an old code + a concurrent confirm);
  close it by claiming against the secret version (found in #853's round-9 review). Open.
- **Concurrent first MFA enrolments: the loser gets a generic error.** V183's unique
  index refuses the second insert (no corruption any more); answer it as 409 "already
  started" instead (found in #853's round-9 review). Open.
- **MFA: BCrypt work inside a transaction.** `enrollTotp` holds the user's MFA row lock
  while it hashes 10 backup codes and renders the QR (about a second, blocking that user's
  sign-in claim), and a backup-code check BCrypt-scans up to 10 hashes inside a
  transaction (a pooled connection held for the scan). Hash and render before locking;
  load the hashes, then match outside the transaction (found in #853's round-10
  review). Open.
- **The portal's 409 refresh retries draw on the per-IP refresh rate limit.** Up to 4
  retries per losing tab, against 30 refreshes per minute per IP: staff behind one NAT
  can exhaust it, and a 429 there ends in sign-out. Exempt a superseded retry, or key
  the refresh bucket per user (found in #853's round-10 review). Open.
- **Legacy refresh tokens are recognised by claim shape with no end date.** Bound
  `TokenUse.isLegacyRefreshShape` by an `iat` before the #853 deploy, or remove it one
  refresh lifetime after, so a future minimal token type can never pass as a refresh
  token (found in #853's round-10 review). Open.
- **MFA step-up holds a second pooled connection.** `requireStepUp` runs in its own
  transaction (REQUIRES_NEW, so a caller's long transaction never locks the actor's MFA
  row), but its callers (lifecycle, emergency controls, the super-admin MFA endpoint)
  already hold a connection and often a row lock: each concurrent request needs two, three
  on a refused code (the audit). On a small Hikari pool, enough concurrent step-ups block
  until the connection timeout. Check the prod pool size against the concurrency of these
  super-admin endpoints, or run the step-up before the caller opens its transaction
  (found in #853's round-7 review). Open.
- **MFA step-up: the non-strict bypass audit belongs inside `MfaService.requireStepUp`.**
  Its five callers (emergency controls, hospital and organization lifecycle, support
  impersonation, the super-admin MFA endpoint) each carry their own copy of the
  "audit the bypass as SECURITY_ALERT_TRIGGERED" block, with slightly different fields;
  a new caller that forgets it lets an unenrolled actor through with no forensic row.
  Move it next to the refusal audit and return the outcome (found in #853's round-5
  review). Open.
- **External providers: the staff list's `providerAdmin` flag counts only PROVIDER_ADMIN rows at the facility**, while deactivate/activate refuse a member holding any admin role anywhere, so the portal can offer Deactivate/Activate on a member the action then answers 404; derive the flag from the same rule as the actions (found in #840's round-4 review). Open.
- **External providers: `ProviderAdminService.updateProfile` returns the email as sent**, while storage lower-cases it at flush; return the stored value (found in #840's round-4 review). Open.
- **External providers: `provider.type.invalid` and the provider-type set are declared three times** (`ProviderDirectoryServiceImpl`, `HospitalServiceImpl`, `ProviderOnboardingServiceImpl`); one constant each (found in #840's round-4 review). Open.
- **External providers: `ProviderSeatResolver` reads `HospitalContextHolder` directly** instead of `ActingScopeResolver.ensureContext()`, so a request both context filters skipped sees no seat where every other reader computes the context (found in #840's round-4 review). Open.
- **External providers: `UserAccountAccess.ADMIN_ROLES` was made public with no production caller outside the class**; only `ProviderRegistrarTest`, in the same package, reads it, so package-private does (found in #840's round-4 review). Open.
- **External providers: the portal does not act on `mfaEnrollmentRequired` yet**
  (D5 slice 4 added it to `/auth/session/bootstrap` and the 403
  `mfa.enrollment.required`). P1-T13's shell must send a legacy user to MFA
  enrolment or the challenge and a Keycloak user back through login with
  `prompt=login` (or `max_age=0`): a silent SSO re-login answers from the
  Keycloak cookie with the same `amr` and loops (and where OTP is first
  configured, `amr` holds `pwd` only until the next login; a user with no OTP
  goes through `kc_action=CONFIGURE_TOTP` first). Before the first provider is
  verified on prod. Open.
- **External providers: `ProviderMfaGate` re-parses the legacy bearer on every
  confined request** (`JwtTokenProvider.secondFactorAt`, a signature check)
  although `JwtAuthenticationFilter` already parsed it; carry the proof from
  the filter's parse (found in #851's round-1 review). Open.
- **External providers: `/auth/login` reads the caller's assignments once more
  for the provider challenge** (`ProviderMfaGate.isProviderUser`) after the
  authentication already loaded them; reuse that read (found in #851's round-1
  review). Open.
- **Auth: the MFA challenge token authenticates as its user, and a password
  alone can replace a hospital user's authenticator.** `JwtAuthenticationFilter`
  does not read the `purpose` claim, so the 5-minute `mfaToken` `/auth/login`
  returns before the TOTP step is a role-less, password-only session on every
  endpoint that asks only `authenticated()` (the legacy MFA enrolment relies on
  it). With it, `POST /auth/mfa/enroll` resets a verified authenticator and
  `PUT /auth/credentials/mfa` rewrites or deletes the MFA records, so whoever
  holds the password can enrol their own device and pass the challenge. D5
  slice 4 (#851) holds provider users to sign-in and enrolment without the
  factor; the hotfix #853 (`fix/mfa-challenge-token-scope`) closes the root
  for every user: the challenge token limited to the MFA step, and replacing
  a verified authenticator needing a full session and a step-up code (found
  while building D5 slice 4). Closed: #853 merged 2026-10-11.
- **Provider MFA on the Keycloak path: two gaps to close before the Keycloak cutover (#851).**
  (a) The realm forces OTP only for `ROLE_PROVIDER_ADMIN`, but the backend gate refuses
  every confined provider user without `otp` in `amr`: a pharmacist or lab user created
  on Keycloak without the CONFIGURE_TOTP required action is locked out. Require OTP for
  every provider role in the realm flow. (b) On that path the gate accepts any `otp` in
  `amr` with no age check, so the 48 h rule rests on hand-applied realm settings; check
  `auth_time` against `app.mfa.second-factor-max-age-seconds` in the gate (found in #851's
  review). (c) A provider user signed in with a password only (the login where OTP is
  first configured) gets 403 `mfa.enrollment.required` on the shell's start-up reads
  (`/feature-flags`, `/me/assignments`, `/me/dashboard-config`) before the portal reads
  the bootstrap flag; exempt them or have the portal read the bootstrap first. (d) The
  MFA-enrolment exemptions apply to Keycloak sessions too, so a password-only Keycloak
  provider following the 403 ("set it up first") enrols a legacy TOTP that never reaches
  its `amr`: a dead end with orphan rows. Exempt enrolment on the legacy path only, or
  word the Keycloak refusal as "sign in again with your code". Open. Not
  live: prod runs the legacy path, where a provider user never holds a password-only
  session.
- **Provider MFA gate plumbing.** `ProviderMfaGate.refuse()` copies
  `ProviderConfinementPolicy.refuse()` (resolver lookup, fallback sendError), and
  `MfaEnrollmentRequiredException` re-creates `ClientSafeAccessDeniedException`; and for an
  exempt path the confinement filter resolves the handler twice. Share one helper and
  check the exempt rules on the pattern `allows()` already resolved (found in #851's
  review). Also from #851's final review: "is this a provider user" is computed three
  times (`ProviderMfaGate.isProviderUser`, `AuthBootstrapServiceImpl`'s `providerUser`
  flag, and the confinement filter's context), so the login challenge and the bootstrap
  flags can drift if the rule changes; and every refresh without a second factor runs a
  second assignment query (`isProviderUser`) after `findByUser` already loaded the rows.
  One rule, computed once per request from the rows in hand. Also: the sign-in exemptions
  for the MFA enrolment endpoints are listed twice (`SECOND_FACTOR_EXEMPT_RULES` and
  `MfaChallengeScope.ENROLMENT_PATHS`) with no test tying them; and an open `/ws-chat`
  STOMP session is never re-checked once the second factor lapses (true of token expiry
  in general, not only of MFA). Open.
- **Support sessions: account details outside `/auth/me/**` (#851 review).** The
  impersonation path rule covers the sign-in and recovery endpoints, but a user's own
  phone is changed through `PUT /users/{id}` (self-edit), and that phone receives
  username-reminder SMS. Refuse the phone (and any other contact field) in the self-edit
  branch under impersonation. Also: a session bootstrap under a super-admin impersonation
  that was not stepped up reports `mfaEnrollmentRequired` for a provider target, pointing
  the portal at an enrolment the same session is refused; it should say the factor is
  missing because of impersonation. And `/auth/mfa/verify` returns no hospital context
  (primaryHospitalId, hospitalIds), unlike the password-only sign-in. Likewise a patient's
  own email and phone through `PUT /me/patient/profile` stay open to a support session.
  Open.
- **The role picked at login is lost at the first refresh (#851 review).** The refresh
  rebuilds roles from every active assignment, so a multi-role user's single-role session
  (password-only, and now through the MFA challenge too) widens after one access-token
  lifetime. Carry the pick in the refresh token, as `amr`/`otp_at` are. Also from that
  round: `ProviderMfaGate.refuses()` re-checks the confinement `decide()` has just checked
  (fold into the gate plumbing bullet). Later rounds: the access-token cap at the proof's
  end applies to every TOTP user, so a hospital MFA user's tokens shrink in the last 15
  minutes before 48 h (a few extra refreshes, harmless; cap only provider users if it
  matters); `/auth/mfa/verify` refuses a revoked pick before reserving an attempt, so a
  replayed challenge writes one audit row per call (throttle or audit once per jti); and
  one verify parses the challenge token about five times (parse once); and the pick
  check reloads the user's details (several queries) right after the user was loaded.
  Open.
- **CDS acknowledgement with an unknown hospital id now answers 404** (was: saved as a
  global acknowledgement). Intended since #835; confirm no client relies on the old
  behaviour. Open.
- **Appointment form ignores the calendar's date/time query params (pre-fill
  never implemented).** A click on an empty calendar slot opens
  `/appointments/new?date=…&time=…` (date only from an all-day month cell),
  but `AppointmentFormComponent` reads neither param, so the form opens blank
  (found in #855's review; the form side was kept out of that PR). Open.
- **Account-flow residuals from the D17-D22 fix (fix/account-activation-flows).**
  Pre-existing, outside that PR's diff: the `ACCOUNT_LOCKED` audit row still stores the
  typed username (use the account id, as `LOGIN_FAILURE` now does); the legacy
  `/auth/me/change-password` and `/auth/me/change-username` answer English sentences
  (the setup screen no longer calls them; the profile page does); `changeOwnUsername`
  checks uniqueness case-sensitively (the new `complete-setup` path and the admin rename
  use `existsUsernameOnOtherAccount`). Restore edge: a never-activated account with no
  assignment at all (a self-registered patient who never verified) comes back inactive
  with nothing to re-send; the patient e-mail verification resend is the way in. Open.
- **Decision (2026-10-17, QA D58, `fix/qa-lab-results`): a laboratory result may be
  released by the person who entered it — explicitly, audited and visibly; there is no
  mandatory four-eyes rule.** Many laboratories here are one technician, so a second
  reviewer cannot be required. What changed instead of a block: the release endpoint
  answers 409 to the author unless the call says `selfRelease=true` (the portal asks in a
  dialog that names it a self-release); a confirmed self-release writes its own
  `LAB_RESULT_RELEASED` audit row ("Self-release: …", after commit, ids only); and every
  read of the result carries `selfReleased`, shown as a badge on the results list and in
  the detail. A hospital that wants four eyes later needs a per-hospital setting, a
  product decision, not a code default. Decided.
- **The portal shows the API's zone-less times as browser-local everywhere.** The API
  stores `LocalDateTime` on the server's UTC clock and sends it without a zone; the
  portal's `date` pipe reads it as local time. In Burkina Faso (UTC+0) that is
  invisible; a workstation in another zone sees every time shifted. D49 converted only
  the lab result entry form (`toServerDateTime` / `toLocalInputValue` in
  `lab-results.ts`) and added a server-side refusal of a result timed before its order
  or in the future. The general fix (send instants with an offset, or one portal-wide
  conversion) touches every date the portal renders, so it is its own PR. The QA
  rounds' D182 and D236 (zone-less `datetime-local` inputs) are this item; deferred
  with it, not fixed piecemeal (fix/qa-r4-clinical-safety). Round 9's D622 (the
  admission form) is converted like the lab result form, through the shared
  `toServerDateTime` / `toLocalInputValue` in `shared/date-utils.ts`
  (fix/qa-r9-tenancy-admissions), and its two displays (admissions list, nurse
  station pending admissions) read it as UTC through `fromServerDateTime`; the
  general fix is still open. Open.
- **Break-the-glass reach = the caller's patient search scope (QA D624, user decision).**
  `BreakGlassServiceImpl.declare` answers 403 `breakGlass.patient.outOfScope` (same body
  for an unknown id and an out-of-scope one) unless
  `PatientRepository.isFindableByPatientSearch` holds, which uses the same tenant clause as
  `searchPatientsExtended`. D409 is kept inside that scope. Closed.
- **A one-person laboratory cannot activate its own test definitions.** Since D48 only
  an ACTIVE definition is orderable, and `ACTIVATE` needs LAB_DIRECTOR, LAB_MANAGER or
  SUPER_ADMIN at the definition's hospital (`APPROVE` needs LAB_DIRECTOR). V191 recorded
  every switched-on DRAFT/APPROVED row as ACTIVE so no existing catalog stopped being
  orderable, but a new definition at a hospital without those roles waits on a
  super-admin. Whether a small laboratory gets a shortened workflow (like D58's
  explicit self-release) is a product decision. Open.
- **The doctor results queue and the chart drawer read an acknowledged, unflagged result
  as NORMAL** (`ResultReviewServiceImpl.toQueueItem`, `PatientSnapshotServiceImpl.labResultFlag`).
  Same family as D31, but it is the three-value contract those screens bucket on and the
  doctor's acknowledgement is what turns it NORMAL; changing the label is a decision for
  the clinicians. Note: since D31 a blank or unknown analyzer OBX-8 is stored with no
  flag, so those rows now sit in the queue's ABNORMAL bucket until acknowledged (they
  read NORMAL before). Open.
- **Lab test definition uniqueness is global in the entity, per hospital in practice.**
  `LabTestDefinition` declares `uq_lab_testdef_name_global` / `uq_lab_testdef_code_global`
  on `name` / `test_code`. No migration under `db/migration` names them, so Postgres is likely not
  affected, but the H2 test schema (built from the entities) refuses two hospitals with
  the same test code — which D30 makes the normal case. Drop the entity constraints or
  make them `(hospital_id, test_code)`. Open.

- **QA run 2026-10-17, ux-i18n residuals (`fix/qa-ux-i18n`).** D53, D54 and D60–D66
  are fixed there; this is what that PR left, each a separate decision rather than a
  missed sibling. (1) The BPA protocol cards' title and summary come from the seeded
  `bpa_protocol` rows, in English; translating them is clinical content and needs a
  verified French/Spanish source (same rule as the EPDS text), so the card wording that
  lives in code is localised (`CdsCardText`, `cds.*` keys) and the seeded text is not.
  (2) The printed pharmacy receipt (`pharmacy-checkout.html`, T-44) stays French by
  design; only the working screens follow the UI language. (3) Other backend sentences
  still composed in English outside the paths the QA run hit (for example
  `IllegalStateException` business messages echoed by `GlobalExceptionHandler`, and the
  bootstrap/refresh/logout replies in `AuthController`) want the same `MessageUtil`
  treatment; the `/auth/me/change-password` and `/auth/me/change-username` replies noted
  in the bullet above are now translated. Open.
- **QA run 2026-10-18 round 2, lab/pharmacy residuals (`fix/qa-r2-lab-pharmacy`).** D73,
  D81, D82, D95, D106, D107, D108 and D124 are fixed there; this is what that PR left. (1)
  D82 witness for controlled substances: nothing in the catalogue says which inventory
  item is a controlled substance (only a prescription carries `controlled_substance`), so
  a second-person witness on a stock movement needs a new catalogue classification, a
  witness column on `stock_transactions` and a witness step in the stock screen - a new
  feature. The PR closes the hole around it: manual DISPENSE is refused, every non-receipt
  movement needs a reason, a lot-tracked item moves through its own lot, lot count
  corrections move the item total and are recorded, and the performer is always the
  signed-in user. (2) D73: a definition authored with no owning assignment while the hook
  was nulling the hospital cannot be attributed and V192 leaves it global; a lab director
  retires and re-authors any such row. (3) D107: critical limits are per reference range
  and optional; a range without them keeps alerting on HIGH as before (fail-safe), so a
  laboratory that wants HIGH labelled and not paged sets its limits. (4) D106: midwives
  are kept out of lab ordering (RoleValidator says nothing has established that they
  order); if the clinical lead decides they do, add MIDWIFE in RoleValidator, the
  controller and `lab.ts` together. Open.

- **QA run 2026-10-18 round 2, patients/pickers residuals (`fix/qa-r2-patients-pickers`).**
  D74, D75, D79, D80, D93, D99, D118 and D122 are fixed there, and D123's missing
  default prescriber. Left, each a feature rather than a missed bug: (1) D123's raw
  UUID inputs (encounter id on the lab and prescription forms, report id on the
  signature form, dispense id on the pharmacy checkout) want real encounter / report /
  dispense pickers — new search endpoints and components, not a fix. (2) D74's stray
  inactive ROLE_PATIENT rows on the three QA staff accounts are now inert (role
  resolution, assignment lookup and the profile all ignore inactive rows), but they
  still exist; deleting them is a dev-data cleanup for a super-admin, and the
  edit-user modal still has no way to list or remove an inactive assignment. Open.
- **Billing has no tariff / price-list screen (QA D72, round 2, 2026-10-18).**
  An invoice line is typed by hand (description, category, quantity, unit
  price); nothing offers a hospital's priced services to pick from, although
  `InvoiceItem.relatedService` and `Treatment.price` exist. Deferred as a new
  feature (a whole catalog module: per-hospital tariffs, effective dates,
  insurer schedules), not a bug: `fix/qa-r2-billing` made invoices work end to
  end with typed lines (server-computed totals, payments only through payment
  records, server numbering, idempotent create).
- **Pharmacy checkout finds a dispense by its UUID only (QA D102, round 2).**
  The cashier types or pastes a dispense id; there is no worklist of dispenses
  awaiting payment to pick from. Deferred as a new screen; `fix/qa-r2-billing`
  fixed the bugs around it (BILLING_SPECIALIST's 403 on `GET
  /pharmacy/dispense/{id}`, raw patient/pharmacy/payment UUIDs on the screen
  and the receipt). The receipt's French text is still hard-coded in the
  template (pre-existing).
- **A stay or visit does not charge itself (QA D148, round 3).** An invoice can
  now be linked to its encounter (the edit form sends and keeps the encounter
  code; a code of another hospital is refused), and the check-in copay becomes a
  paid invoice on the visit's encounter (D149). Charging a whole stay
  automatically (bed-days, administered drugs, lab orders posted as lines) is
  deferred as a new feature: it needs the priced-service catalog above and a
  charge-capture rule per order type. `fix/qa-r3-billing` fixed the bugs around
  it (the link was write-only in the UI). Patient online payment also has no
  payment provider: a patient's payment is a PENDING declaration until a cashier
  confirms it (D140); a provider callback (mobile money / card) is a new
  integration.

- **Controlled-substance witness co-signature (QA D157/D82, PR #891 review).** #891 makes a controlled-substance write-off/adjustment name a second, active, undeleted colleague holding a stock role in the owning hospital, never the performer. The witness still does not authenticate: the performer picks a user id, so one pharmacist can record a witness who never confirmed. A real fix is a new flow (the witness confirms with their own credential or PIN, or a pending movement the witness approves from their own session, with throttling and lockout so the endpoint cannot be used to guess a colleague's password). Deferred as a new feature; D157 is only PARTLY fixed until it ships.

- **English exception text outside the round-4 areas (QA D226).** `fix/qa-r4-i18n-a11y` routed every client-facing exception message in billing, maternity, user management, patient documents, nurse handoff/MAR, lab and stock through `messages*.properties` (EN/FR/ES), made `UnauthorizedAccessException` a 403 instead of a 500, and added `ExceptionProseRatchetTest`: the per-file count of English sentences thrown to the client may only go down (baseline `src/test/resources/i18n/exception-prose-baseline.properties`, ~900 sites in ~200 other files). Converting the rest is mechanical but needs a real French and Spanish sentence for each, so it is worked down by area. The scan also counts package-qualified exceptions and String constants passed as the message. Alert and notification bodies in the seven areas were audited in the same PR: labor, newborn and postpartum alerts, the lab critical-value, escalation and performing-lab notifications and the lab result comparison text are keyed (EN/FR/ES). What is left there is guidance text, not alerts: the prenatal schedule recommendations and visit notes (`PrenatalSchedulingServiceImpl.buildRecommendationText`/`buildNotesForVisit`) and the stock ledger `reason` strings written by dispensing and stock-out routing, which are stored with the movement and would need a stored code to translate on read. `Hl7InboundController` keeps its three English refusals in the baseline: they answer an instrument or interface engine, not a person.

- **Feature-flag catalog (QA D310, `fix/qa-r6-pharmacy-admin`).** The super-admin flag list is empty on dev and every "new flag" is refused, because no flag is declared in `app.feature-flags.*` or in a subscription plan, and D245 (rightly) refuses overrides of undeclared keys. Nothing in the code reads a flag yet, so declaring a catalog is a product decision, not a bug fix. The PR makes the refusal say why (translated server reason in the toast). Owed: decide which features are flag-gated, declare them in configuration, and read them where they gate.
- **De-identified "beds spoken for" feed for the admin bed board (QA D318 / D290 / D229).** Decision D5 is kept: `GET /transfers/pending` refuses HOSPITAL_ADMIN because the worklist names patients and the reason for each move (`HospitalAdminOffChartTest`). An admin view of which beds a pending transfer holds needs a new endpoint without patient data.
- **Multi-role welcome mail content not verifiable on dev (QA D311).** The code path renders one block per role with its code AND its confirmation link (`EmailServiceImpl.welcomeRoleBlock`, covered by `OnboardingEmailRenderingTest`); dev has no mail transport and the outbox is encrypted, so the reporter could not read the mail and saw only the SMS. Owed: a QA read of a delivered multi-role mail once a transport is configured on dev.

- **Newborn registration as its own patient (QA D516 / D420 / D163, rounds 1-8).** `fix/qa-r8-maternity-lab-admin` now posts a delivery charge: recording a birth opens a DRAFT invoice for the mother with one SERVICE line priced from the hospital's own priced service for the delivery mode (vaginal or caesarean, when exactly one active catalog service names it), or at zero for the billing clerk to price. What stays deferred is registering the newborn as a patient of its own (a new flow: identity, MRN, mother link, consent); until then newborn assessments sit on the mother's chart and now require her recorded delivery (D517). A birth outside the facility (home birth) also cannot be recorded yet, so postpartum care for such a mother is refused until a delivery record exists; recording an out-of-facility birth is part of the same feature. Round 9 (D608, `fix/qa-r9-maternity-clinical`): the delivery charge was in fact posted on dev (a DRAFT at 0 for a hospital with no priced delivery service) but carried no notes, so billing could not tell it was the birth; the draft now names the delivery and its date. Newborn registration stays deferred for the reason above (a whole new registration flow).
- **Payment reference in the native patient apps (QA D433, `fix/qa-r7-tenancy-security`).** The API now refuses a card, transfer or mobile-money declaration with no transaction reference (localized 400 on `referenceGivenForNonCashPayment`), and the web portal checks it before sending. The Android and iOS apps still let the field be empty and only show the server's refusal; a client-side check there needs a store release, so it waits for the next app release train.

- **Note signing at outpatient checkout (QA D513, round 8, `fix/qa-r8-clinical-inpatient`).** The checkout no longer lets the visit note be rewritten (400 refusal `encounter.note.closedLocked`, corrections go through an attributed addendum) and the edit response now carries the flushed `updatedAt`. Requiring the note to be signed before checkout, or signing it as part of checkout, changes the outpatient flow for every clinician and is a product decision (who signs a nurse-documented visit, what happens to a visit closed by the discharge path); an unsigned closed note is still shown as unsigned. Owed: decide and build the checkout-time signature step.
- **Patient returns tied to a dispense in the stock form (QA D604/D653/D654, round 9, `fix/qa-r9-pharmacy-billing`).** A RETURN that names its dispense (`referenceId`) is capped at what that fill delivered minus earlier returns, under the dispense row lock, and a cancel puts back only the part not yet returned. A RETURN with no reference on a lot with fills still out is now booked against the most recent fill that can take all of it (so that fill's cancel puts nothing back twice), and a return larger than every open fill is refused (`stockTransaction.return.referenceRequired`). Remaining: the attribution picks the newest fill, not necessarily the one the patient brought back (a dispense picker in the return form would let the pharmacist name it), and a lot's transferred-out stock coming back while a fill is still out is booked against that fill. Controlled stock is now witnessed on dispense, prepare-ready, dispense cancel and lot receipt; a `cancel-ready` of a prepared controlled fill (and the system voids on a prescription edit) still returns stock unwitnessed. The prescription response now shows the catalog's controlled flag (D654, decided); enforcing it in the signing gate waits on the prescriber two-factor step (next bullet).

- **Prescriber two-factor step for controlled substances (D654, #926; round 17: decision D654 SUPERSEDED by the user on 2026-10-28, QA D922: a catalogue-controlled drug is always controlled. `fix/r17-lab-pharmacy-billing` applied it to every safeguard that exists, guarded by `ControlledFlagGuardTest`; this two-factor clause is the one remaining exception, because enforcing a step nobody can perform would make every morphine order unsignable - flagged to the user for a decision.)** The prescription response now shows the catalog's controlled flag (morphine reports controlled = true), but the two-factor signing and dispense block (`ControlledSubstanceGuard`) still keys on the prescriber's own tick, because no prescriber two-factor step exists yet. Owed: build that step, then enforce the catalog flag in the guard. Stock witness rules already read the catalog. **Round 18 (`fix/r18-clinical-reference`): the step is built.** `signPrescription` re-authenticates the prescriber (TOTP/backup code when enrolled, else the HMS password; one call, one signature; audited `PRESCRIPTION_SIGN_REAUTHENTICATION`) for every controlled order, tick OR catalogue (`PrescriptionControlledResolver`), and writes `twoFactorVerifiedAt`; `ControlledSigningReauthenticationGuardTest` keeps every SIGNED write behind it. ~~Still owed: the dispense side (`requireDispensable`) keys on the tick.~~ **Done at the round-18 merge (#976):** `ControlledSubstanceGuard` keys both the status clause and `requireDispensable` on `PrescriptionControlledResolver`, so a catalogue-controlled order without the prescriber's proof (signed before round 18) is refused at the dispense, preparation and hand-over; `ControlledFlagGuardTest#everyTwoFactorSafeguardAsksTheCatalogue` fails on a proof check keyed on the tick. No trainee co-sign: the product has no intern/resident role (only `EmploymentType.INTERN`, not a role).
- **Round 18 clinical reference defaults (`fix/r18-clinical-reference`).** (1) An ACTIVE lab test definition's reference ranges are locked (D617/D705) and `test_code` is globally unique, so a live test's ranges cannot be revised except by retiring it and creating a new version under a new code: a range-revision workflow (new version of the same test) is owed. (2) Neonatal glucose has only a critical low (< 0.40 g/L / 2.2 mmol/L): no neonatal normal interval was supplied, so a non-critical neonatal low reads "normal" until the lab director adds one. (3) Adult critical limits for Hb, WBC and platelets were not supplied; the seed keeps the existing configured values, marked unverified. (4) Children's glucose (1 month-17 years) and potassium: no paediatric interval supplied; they fall back to the adult range as before. (5) An order whose typed name matches several uncontrolled catalogue items stays unlinked and is checked against ONE of them (the lowest absolute daily cap, else the lowest mg/kg ceiling): the other items' limits are not applied; picking the exact item in the form avoids it, and a per-limit "strictest of each" check is owed. (6) The dev defaults are loaded by `C:/dev/hms-qa/scripts/r18/seed/` (dry run by default) and stay "default, pending local approval" until the lab director / pharmacy lead approves them.
- **Witness at administration of a controlled substance (QA D922, round 16, `fix/r16-orders-meds-lab`).** Round 16 made the catalogue's controlled flag reach the order whatever the client sends (name resolution in `PrescriptionServiceImpl.applyCatalogPick`), so a controlled order now needs a pharmacist's verification before the MAR lets it be given, the MAR and eMAR rows say "Stupéfiant", and the patient cannot request its renewal. Still owed from the QA expectation: a second nurse or doctor witnessing the GIVEN record of a controlled dose (a `witness` on `MedicationAdministrationRecord`, a picker on the eMAR and the nurse-station Give, refused without one), which needs a column (next free migration) and is a new safeguard rather than a fix of an offered workflow. The prescriber two-factor step (previous bullet) is unchanged.
- **Prescription read/write cost after round 16 (#975 review, efficiency, deferred with the user's rule).** (1) `PrescriptionServiceImpl.catalogItemsNamed` loads the hospital's active catalogue and accent-folds it in memory on every create/update that carries neither a catalogue id nor a code (the prescribing form now sends the id, so this is the API/order-set path); the accent-insensitive prefix rule needs an `unaccent`-backed bounded query before it can be pushed to the database. (2) `PrescriptionMapper.awaitsPhysicianSignature` asks RoleValidator up to three times per unsigned DRAFT/PENDING_SIGNATURE row (`isDoctor` short-circuits for doctors, so one query in the common case); a per-mapping memo keyed on (userId, hospitalId) or a batched role read would answer it once per list. Both are correct today; owed when a list page measures slow.
- **National (LNME) catalogue entries in prescription resolution (#975 review round 6, scope widening, deferred).** The D922 resolution (`PrescriptionServiceImpl.applyCatalogPick` / `catalogItemsNamed`, `findByHospitalIdAndCode`, `PrescriptionControlledResolver`) reads only the hospital's own catalogue rows, while the catalogue list also serves national entries (`hospital_id IS NULL`, V95). A controlled drug that exists only as a national entry stays unflagged when typed or coded. Owed: resolve hospital rows first, then national ones, under the same ambiguity rule, with a test that a national-only controlled drug is flagged.

- **Report picker in the sign modal (QA D627 / D123, round 9, `fix/qa-r9-i18n-admin-portal`).** The modal now offers only the types the server can sign (`SIGNABLE_TYPES` = `SignableReportLocator.SIGNABLE`, mirrored by `SignableTypesMirrorTest`), the server refuses an unsignable type with a translated 400, and a non-UUID id is refused before the call. Choosing the record by name instead of pasting its UUID needs a per-type search (discharge summaries, lab results, imaging reports, consultations, notes, prescriptions, procedures) in the acting hospital — a new picker feature, not a fix. Signing from each record's own page already passes the id.
- **Two priority pickers echo the wire value (QA D620 sibling, round 9).** `lab.html` and `ultrasound-tab.html` render `<option>{{ p }}</option>` for ROUTINE/URGENT/STAT; no lab-order or ultrasound priority domain is keyed yet, so they are pinned in `i18n-raw-enums-baseline.json` (the gate now sees an option that echoes its value). Key the two domains and pipe them. **Round 20 (`fix/r20-portal-forms`, QA D1117): the ultrasound picker, list and view now read through `imagingOrderPriority` (the same ROUTINE/URGENT/STAT set) and its two pins are gone; the lab picker is still owed.**
- **QA D660 follow-up (#929): only SIGNED** prescriptions are locked to withdraw-with-reason on edit (`PrescriptionServiceImpl.withdrawSignedPrescription`). Other post-signature states (TRANSMITTED, TRANSMISSION_FAILED, PENDING_STOCK, PARTNER_*, PENDING_CLARIFICATION) still go through the general edit path and can rewrite the signed drug/dose under the original signature digest; PENDING_CLARIFICATION needs its G5 "doctor edits first" path kept, so widening the lock needs a design decision. The withdrawal reason is stored (V223, encrypted) and returned on the response DTO but not yet shown on the prescription detail/list.
- **Imaging order status moves by any doctor in scope (#976 review, QA D930 class, predates #976).** `ImagingOrderServiceImpl.updateOrderStatus` now restricts the move into CANCELLED and the move back out of it to the ordering provider, a radiologist of the hospital or a super-admin in global view, and stamps the cancellation on the transition only. Every other transition is still open to any caller the controller admits: a doctor can move a colleague's order to COMPLETED or RESULTS_AVAILABLE (and rewrite its schedule, location and workflow notes) without being its author or of the imaging department. This predates #976 and was left out of it on purpose. Owed: decide who may record each imaging workflow state (likely the imaging department for SCHEDULED/IN_PROGRESS/COMPLETED/RESULTS_AVAILABLE, the author for the rest), enforce it at the same choke point, and extend `ClinicalDocumentAuthorGuardTest`.
- **Silent disabled controls, what round 20 left (QA D1124, `fix/r20-portal-forms`).** (1) ~~Four files pinned in `scripts/lib/silent-disabled-submit.test.mjs`~~ — done at the round-20 merge into qa/r16-combined: admissions (bed assign, admit, discharge), appointment-detail (complete / no-show before the start time), bed-board (precaution, transfer) and the nursing intake (submit; the reconciled row now says "Ajouté" in words) use `[appSubmitGuard]`; PINS is empty. (2) Some admin screens (DHIS2 forms, hospital purge, organisation actions, ROI, provider verification, webhooks, LOINC check) answer a refused click with the general sentence "Complete the required fields (marked *)" because their inputs carry no id or no `required`; naming the field there needs ids on those inputs. (3) Other paged pharmacy reads (claims, payments, sales, stock lots/transactions, routing decisions, MTM) still have no declared order; `DispenseListOrderGuardTest` covers dispenses only.
- **r97 wave follow-ups (PR #1631, self-review round 1; Low unless said).** (1) R97-28 (Medium, own PR): the eMAR witness of a controlled dose is only picked, with no confirmation by the witness as at the pharmacy, and the wasted remainder of an ampoule is recorded nowhere (needs a bedside confirmation endpoint, both dose dialogs, a waste quantity that reaches the controlled-drug register). (2) `InventoryServiceImpl.recordConversion` writes a CONVERSION row only for lots with stock left, so a lot emptied before the conversion keeps the pack unit on that day's reconciliation. (3) The hand-over's « create the claim » button follows `canAct` (it includes the pharmacy verifier, whom `POST /pharmacy/claims` refuses) and is offered on a fill paid in full; the self-pay buttons of the reception drawer are shown to a super-admin the endpoints refuse. (4) Fills handed over before #1631 under a plan that excludes medicines now read an insurer share of 0 (`InvoiceCoverageService.quoteForRecordedPrescription`): right by the plan's rule, but a change on past rows. (5) A prolonged second stage of labour has no alert of its own (the partograph line stops at 10 cm by design).
- **r97 wave open findings (PR #1631; none blocks the merge).** (1) Fixed in the PR: the share a fill leaves on is recorded on the fill at hand-over (V651) and its insurer claim is drafted then, so the annual ceiling and a closed day's reconciliation read stored figures. (2) Low, no change (decision 2026-12-12): a per-act ceiling on the plan's other-services rule caps a whole fill as one act (the quote passes quantity 1); this matches the per-prescription ceilings insurers commonly apply here. Revisit only if a contracted plan sets its ceiling per unit. (3) Clinical follow-up, pre-existing (not introduced by #1631): `LaborAlertArgs.lagHours` assumes the active phase was anchored at 4 cm; a woman first examined at 5 cm or more is judged up to her entry dilation minus 4 hours late. Needs the clinical owner's convention for the partograph's starting point, then its own PR. (4) Low: the stock history's type filter reads the stored type, so conversions recorded before #1631 are found under « Ajustement »; a unit name containing `=` or `|` cannot be read back as a conversion; a visit closed with no checkout bounds its vital signs by `updatedAt`, which a later write moves.

## Open clinical questions — kept open on purpose, not forgotten

These are questions only a clinician can settle. None of them blocks anything:
the software already does what the last sign-off said. They are listed here so
they stay visible instead of living in a javadoc.

- **Are group O platelets to a group B recipient intended?** The 2026-08-25
  haematologist sign-off excludes O platelets for A and AB recipients and not
  for B. That asymmetry is implemented exactly as written and the pairing is
  PERMITTED. Whether it is protocol or a transcription slip has never been
  confirmed. **Product-owner decision 2026-08-26: keep the question open and
  make it known** — so it is surfaced three ways rather than one: an advisory
  chip on the crossmatch row where the pairing actually occurs (blood-bank
  scientist sees it, transfusion is not blocked or delayed), an INFO log line
  each time it happens (so the next review knows how often it arises, which a
  javadoc cannot tell anyone), and `AboGroup.isPlateletPairingPendingConfirmation`
  as the single greppable owner. Delete that method the day it is answered — it
  carries no rule and has no reason to outlive the answer.
- **Should the system prompt for anti-D prophylaxis?** Decided as far as
  engineering can take it: it RECORDS the decision, it does not make it. The
  software surfaces that the recipient is Rh-negative and the unit Rh-positive
  and asks the clinician to record what was decided; it asserts nothing about
  dose, timing or eligibility. Making it advise needs its own sign-off with the
  protocol written out.

## Operational, open right now

- ⚠ **USER ACTION — Keycloak prod bootstrap (D9).** After the opt-in
  entrypoint fix (`fix/keycloak-bootstrap-opt-in`) is synced to main: first
  SAVE the current `kc-admin` password (`KC_BOOTSTRAP_ADMIN_PASSWORD` on
  `hms-keycloak-prod`) in the password manager, then make sure
  `KC_BOOTSTRAP_ADMIN` is NOT set and remove `KC_BOOTSTRAP_ADMIN_USERNAME` /
  `KC_BOOTSTRAP_ADMIN_PASSWORD` from `hms-keycloak-prod`. The per-boot
  `kc.sh bootstrap-admin` was SIGKILLed (rc=137) and aborted the 2026-10-13
  prod deploy on every retry (and twice on 2026-10-09).

- ~~Deploy prod~~ ✅ prod is on `7ff43fba` (2026-08-26), both Railway services
  SUCCESS, `/api/actuator/health` UP. `ddl-auto: validate` means that healthy
  boot proves V140 applied and matches the deployed JAR.
- ⚠ **The licence-expiry sweep is new, defaults ON, fires 06:00 UTC.** Its
  first prod run notifies on every licence inside the 90-day horizon at once
  (`license_alert_stage` starts NULL and any grade beats nothing). One-off
  backlog, not recurring. Disable with
  `hms.credentialing.expiry.enabled=false` to defer it.
- ~~`api.dev.e-keneya.com` → DNS-only (grey cloud) in Cloudflare~~ ✅ done
  2026-09-13. Universal SSL covers `*.e-keneya.com` but not second-level
  `*.dev.e-keneya.com`, which is why it could not stay proxied.
- ~~Keycloak `hms-portal` partial-import on the dev + prod realms~~ ✅ done
  2026-09-13, ahead of any SSO flip. The flip itself is still not scheduled.
- ~~Remove the old `*.bitnesttechs.com` custom domains from all Railway
  services.~~ ✅ done 2026-09-13.
- ~~Revoke the chat-exposed SonarCloud token.~~ ✅ done 2026-09-13. The CI
  secret is the only copy that should exist now.
- Play Store privacy-policy URL. (2026-10-04, #791: `/privacy-policy` already
  exists; the user supplies or reviews the policy text and sets the URL in
  the Play Console. The iOS privacy-policy HTML still names the old dev host.)
- **~~Before the next develop -> main sync, #789's data steps~~ Done
  2026-10-04**, read-only on prod by the coordinator before the 147332e39
  sync: (1) the Keycloak `app_user_id` backfill was not needed, because the
  Keycloak path is OFF on prod (no `OIDC_ISSUER_URI` on hms-backend-core), so
  no Keycloak user could lose their scope; (2) one legacy `user_roles`-only
  super-admin was found (s_donald), and the user accepted the loss of
  SUPER_ADMIN; (3) the organisation-only impact query found 0 pairs and 0
  staff. What it was (its PR body,
  design section 4.0): (1) the Keycloak `app_user_id` backfill wherever the
  Keycloak path is live (`npm run backfill:app-user-id -- --check`, then the
  run; target missing = unknown = mismatched = 0), or every Keycloak user gets
  no hospital scope; (2) the legacy super-admins, SUPER_ADMIN only in
  `user_roles` with no active assignment, who are no longer super-admins:
  create the assignment or confirm the loss; (3) the organisation-scope impact
  query, the (staff, patient) pairs readable today only through the
  organisation OR that #789 dropped. Not recorded whether they were run on dev.
- After the sync, watch the deploy log for V167-V175's NOTICE and WARNING lines
  (orphans, sender collisions, kept `*_v2` tables, case-variant username
  groups, dangling assignments) — #790's unchecked test-plan item — and
  expect the first boot to encrypt every `empi.merge_events.notes` and
  `integration_message_event.payload` row in the background. Queued mail needs
  `APP_ENCRYPTION_KEY`.
- **Close secret-scanning alert #53 as revoked** (user action, 2026-10-07).
  #821 removed that token and the other 169; every one had expired (the
  newest on 2026-02-16) and the signing keys were never exposed, so nothing
  needs rotating. The tokens stay in git history.
- Since ce3265e8f (2026-10-07) the nightly 03:30 retention sweep (#814) runs on
  prod; its first runs erase real content for good (up to 100k rows a night).
  Turn it off with `HMS_INTEGRATION_RETENTION_ENABLED=false`.
- Set the repository variable `PLAY_APP_PUBLISHED` to `true` after the first
  Play publish (#791); until then `stage_and_submit` is refused.
- **Hosting memory limits (2026-10-09).** The hosting bill had doubled in two
  months, almost all of it RAM: services ran with the plan's per-service
  maximum as their memory limit, so the JVMs (Keycloak especially) grew
  unchecked. Owner-approved changes, applied one service at a time with each
  redeploy checked healthy; the settings are recorded in
  `docs/runbooks/railway-env-matrix.md` §3a.
  - Done: `hms-backend-core` (prod) and `hms-backend-dev` at 2 GB with
    `JAVA_TOOL_OPTIONS=-XX:MaxRAMPercentage=70` (about 1.4 GB heap). No
    `ExitOnOutOfMemoryError`, by decision: a request-scoped OOM should fail
    that request, not kill the process. #839 makes the image's entrypoint set the heap
    (`JVM_HEAP_PERCENT`, default 70, of the service's limit); once it is
    deployed, remove both hand-set `JAVA_TOOL_OPTIONS` variables (same value).
  - Done: `hms-keycloak-dev` and `hms-keycloak-prod` at 2 GB (1.5 GB failed to
    boot; 2 GB redeployed healthy). `hms-keycloak-prod` is also set to sleep
    when idle (unused: portal
    `oidc.enabled=false`, no `OIDC_*` on `hms-backend-core`).
  - Open: confirm `hms-keycloak-prod` actually sleeps (DB traffic can keep it
    awake); it is capped at 2 GB either way.
  - Open: verify the effective heap on both backends (`jvm.memory.max`, area
    heap, about 1.4 GB) and re-measure memory in 24-48 h. A limit too small for
    the whole process ends as exit 137, then CRASHED; `hms-backend-core` also runs
    the OpenTelemetry agent when `OTEL_EXPORTER_OTLP_ENDPOINT` is set; if it is
    killed for non-heap memory, lower `JVM_HEAP_PERCENT` (after #839) rather
    than raising the limit, since the heap grows with the limit.
  - Open: a usage alert rather than a hard usage limit; a hard limit takes
    every service offline when reached, prod included.
  - Open, later: one shared dev Keycloak with a realm per project.
- **App email sender (2026-10-09).** #836 adds optional `MAIL_FROM`,
  `MAIL_FROM_NAME`, `MAIL_REPLY_TO` (unset = unchanged). Inbound mail for
  support@/contact@/noreply@ is routed by the MX records; SPF lists Google
  for outbound, DMARC is `p=none`. `MAIL_FROM` was removed from prod on
  2026-10-09: through the consumer @gmail.com login it only worked because
  Gmail rewrites an unverified alias, and verifying the alias would send an
  @e-keneya.com From that neither SPF nor DKIM aligns with (spam-foldered).
  `MAIL_REPLY_TO=support@` stays: once #836 is synced, replies to app mail go
  to support@ (forwarded to the owner's inbox). `MAIL_FROM_NAME` only applies
  together with `MAIL_FROM`, so the sender name stays the Gmail account's until
  the provider switch. Keep DMARC at `p=none` until outbound mail moves to a sender
  aligned with e-keneya.com. Open, owner decision: move outbound mail to a dedicated sender
  (recommended: a transactional provider such as Brevo or Resend with
  e-keneya.com verified); that switch needs the provider in SPF and its DKIM
  record, then `MAIL_FROM`, then DMARC can be tightened. Keep
  `MAIL_HEALTH_ENABLED` false: true makes the platform healthcheck depend on
  the SMTP provider.

## Deliberate non-goals — recorded so they stop resurfacing

Revenue cycle beyond receivables (the roadmap's own entry: partner with a
billing vendor). **All** of perioperative/OpTime — OR scheduling, anesthesia
record, WHO surgical safety checklist, PACU — verified zero-file and out of
scope for a facility without an OR programme. US exchange rails: C-CDA,
IHE XDS/PIX/PDQ, IIS VXU, Carequality/TEFCA/Direct. SNOMED CT (licensing).
Surescripts/NCPDP and EPCS. Video visits (bandwidth — audio memos and
diagnostic photos are the deliberate substitute). Specialty modules beyond OB
(oncology, cardiology, dialysis, ophthalmology, dental). Device integration
with no devices: dispensing cabinets, smart pumps, bedside monitors. Sterile
processing, patient transport, dietary/food service, research & clinical
trials, genomics/PGx, home health & hospice.

**Just outside the line:** anatomic pathology is not a non-goal — it needs a
histopathology service to exist at the facility first. Warehouse/ETL is not a
non-goal either — materialized views and read-replica routing already cover
what the reporting tier asks of it today.

## Recommended order

E0 first and alone (#26 → #27): a clinical loop that cannot close outranks
every breadth item on this page, and #26 is the same defect class the
2026-08-21 reassessment named as the recurring one. Then E1 (#28, #29) —
the emergencies belonging to the specialty this product is deepest in. Then
E2 as one batch (#30–#32, all three touch the same board). E3 is now closed —
the #33 decision was made (scoped to controlled + co-sign-required, not
universal) and both #33 and #34 shipped. **E4–E7 are the remaining Tier 2
work, all pick-by-demand: E4 (#35–#37), E5 (#38 demographics depth, #39b ROI
request workflow — #39 and #40 shipped), E6 (#42–#45), E7 (#46, #47); #41
shipped.**

**E9 (#55–#69) is the live access-model work as of 2026-09-11** and supersedes
E8 where they disagree (#49 gating, #50 announced-pull, #52 posture toggle,
#54). Order: Phase 0 (#55 → #56 → #57) is the same work under any decision
and starts now; Phase 1 (#58 → #59 a–e → #60 → #61) is the widening and goes
to prod only in a deliberate sync; Phase 2 (#62–#64) before Phase 3
(#65–#66) so no read loses its unlock path; Phase 4 (#67–#69) is independent
and can interleave.

**E8 (#48–#54) sits outside that ordering.** It is not parity breadth — it is
the cross-hospital access model, adopted by decision on 2026-09-07, and it
changes the default reach of every patient read in the product. Take #48
first and alone; #49 is blocked on three things at once (the triage-scoping
entry in Standing platform debt, plus #51 and #52 which are numbered after
it); and the legal question gates the epic, not a follow-up to it — if
treatment-purpose access without patient authorisation is not lawful here,
#52 is what makes that a per-hospital setting instead of a rewrite.

One pattern is now consistent enough across #33, #40, #41 and #39 to plan
around: **the entry describing an item as absent has been wrong every time,
and the code that existed was reachable and broken rather than missing.**
#40's alert had been graded on a dashboard since V1 with no delivery; #41's
merge guards were no-ops on the thread that would call them; #39's report was
live in the patient portal and omitted the one category it existed for.
Budget the first pass of any remaining item for *finding out what already
ships*, not for building — and check the shipped surface before trusting a
"verified zero code" note.

- **~~`ctx.isSuperAdmin()` is authority-derived, not JWT-claim-only.~~ Closed
  by #789** (2026-09-29): it is a live `SUPER_ADMIN` assignment, and an
  unbacked `ROLE_SUPER_ADMIN` authority is stripped in both filters. What it
  was:
  `JwtTokenProvider` builds it as `claim || authorities.anyMatch(ROLE_SUPER_ADMIN)`
  and the OIDC resolver has no claim to read at all, so every cross-tenant
  carve-out keyed on it is reachable by an inflated authority list. Comments in
  `ConsultationServiceImpl` asserted the opposite for months; they are corrected,
  but the property itself is not. Making the signal genuinely claim-only would
  revoke global view from real super-admins on the OIDC path, so it needs its
  own security review rather than a quiet tightening.
- **~~`CrossTenantReadAudit` misses the two cases most worth tracing.~~ Closed
  by #789** (2026-09-29): refusals are recorded (`NOT_PERMITTED` vs
  `NO_LONGER_PERMITTED`, one row per actor, hospital and reason per hour), the
  step-4 path is gone, and every global-view request that read the scope
  writes one row. What it was:
  It returns early unless `ctx.isSuperAdmin()`, so (a) a REFUSED cross-tenant
  request from an ordinary caller records nothing — someone enumerating tenant
  UUIDs against a `?hospitalId=` param is exactly the permission-creep probe the
  audit exists to surface; and (b) worse, `RoleValidator.requireActiveHospitalId`
  step 4 grants an unscoped read to a principal whose AUTHORITIES say super-admin
  while `ctx.isSuperAdmin()` is false, and that is precisely the branch the audit
  skips. The least-trusted path to a cross-tenant read is the one that leaves no
  trace. Needs a second entry point, not a widening of this one.
  Related: `RoleValidator`'s step-1 comment claims the check is "per JWT claim,
  not authorities" — same false statement corrected in `ConsultationServiceImpl`,
  still standing there.
- **~~The guard drift this keeps re-finding needs a ratchet, not another hand-audit.~~
  Closed by #789** (2026-09-29, `GuardDriftRatchetTest` freezes 109
  DOCTOR-without-NURSE handlers with a reason per controller). What it was:
  Roughly 280 guards list DOCTOR+NURSE and ~68 list DOCTOR without NURSE, with
  18 controllers carrying both shapes. `WriteAuditCoverageTest`,
  `SchedulerLockCoverageTest` and `CrossHospitalReadFilterCoverageTest` are the
  house precedents: scan every `@RestController`, freeze today's exemptions with
  reasons, and fail an un-reasoned addition. `NurseReadAccessTest` pins four
  endpoints by hand and cannot see the rest.
- **~~`role-context.stub.ts` is not reactive.~~ Closed by #791** (2026-10-03:
  real signals and computeds, a picked role for a multi-role user, input
  read-only). What it was: Its getters return plain values
  where the real service returns signals, so any `computed()` over it caches its
  first read forever. Specs pass today only because they never call
  `detectChanges()`; adding one to any of the 9 consuming specs would break tests
  with no production bug present. It also derives `activeRole` from
  `roles.length === 1`, so a multi-role user pinned to one role — the exact case
  `hasAnyActiveRole` exists for — is unrepresentable. Backing it with real
  signals touches every consumer, so it is its own change.
- **~~`NurseReadAccessTest.guardFor` reads the raw JDK annotation.~~ Closed by
  #791** (2026-10-03: merged mappings, and the admitted roles parsed, negations
  skipped). What it was:
  `Method.getAnnotation(GetMapping.class)` does not resolve Spring's `@AliasFor`,
  so rewriting `@GetMapping("/x")` as `@GetMapping(path = "/x")` — a no-op for
  Spring — makes the test fail with "endpoint missing". It also matches guards by
  substring, so `hasAnyRole('NURSE')` and a hypothetical `!hasRole('NURSE')` are
  indistinguishable to it. Use `AnnotatedElementUtils.findMergedAnnotation`.
- **`LocalDateTime.now()` vs Sonar S8688 — convert per aggregate, never per line.**
  *#791 (2026-10-03) converted eleven more aggregates* (break-glass, password
  reset, phone OTP, recovery codes, slot holds, recalls, PRO escalation,
  instrument-outbox back-off, on-call, rota guards, tenant purge), writers and
  readers together, with fixed-clock boundary tests: 542 clock-less sites to
  482. Still open: those 482. #791's body says they are listed per aggregate
  with a reason; that list is not in the repository. As first written:
  The consultation SLA aggregate is DONE (`ConsultationServiceImpl` +
  `HospitalAdminDashboardServiceImpl` now take the injected `Clock` from
  `TimeConfig`, writers and readers together). ~400 sites remain elsewhere.
  The rule that makes this safe: `calculateSlaDueBy` WRITES `slaDueBy` and the
  overdue queries READ it, so converting only one side would skew every
  comparison by the offset between the two time sources. Convert both ends of
  a comparison in the same change, or leave both alone. `TimeConfig` supplies
  `Clock.systemDefaultZone()`, identical to what `LocalDateTime.now()` used, so
  a correctly-scoped conversion is behaviour-preserving and makes the aggregate
  fixable in a test.

- **~~Hospital claims in the JWT go stale, and nothing re-issues them.~~
  Closed by #789** (2026-09-29): both filters build the context from the live
  assignment table on every request; token hospital claims are no longer
  inputs. What it was:
  `JwtAuthenticationFilter` builds `HospitalContext` from the token's claims,
  which are baked at login: `CLAIM_PERMITTED_HOSPITAL_IDS` and
  `CLAIM_PRIMARY_HOSPITAL_ID` come from the assignments that existed *then*.
  Assign a clinician to a hospital and their session keeps the old scope until
  they happen to log in again. Observed on dev 2026-09-10: a nurse assigned only
  to Hospital B read a Hospital B patient fine on every endpoint that resolves
  scope from the live assignment table, and got "not registered at your active
  hospital" from every endpoint that reads the context — same user, same patient,
  same page. Fix is to re-issue claims when an assignment changes, or to resolve
  hospital context from live data rather than from claims. Not done here: it
  changes how every request establishes scope and needs its own security review.
- **~~`ControllerAuthUtils.extractHospitalIdFromJwt` is dead on the primary login path.~~
  Closed with the resolver by #789** (no fallback to an unordered first
  assignment; #778 had already found the method gone). What it was:
  It reads the hospital claim only when `auth instanceof JwtAuthenticationToken`
  — the OIDC resource-server shape. The username/password login builds a
  `UsernamePasswordAuthenticationToken` (`JwtAuthenticationFilter:139`), so for
  those callers the method always returns null and `resolveHospitalScope`
  silently falls through to `fallbackHospitalFromAssignments`, i.e. the first row
  of a query with no `ORDER BY`. The method reads as "the caller's hospital" and
  is not that, which is how the token-reading and DB-reading paths drifted apart
  without anyone noticing.
- **~~There is no deterministic "primary hospital".~~ Closed as an
  authorization input by #789** (2026-09-29): several hospitals and none named
  is `AMBIGUOUS` (400), never the first row; the `primaryHospitalId` claim
  remains a UI hint. Not recorded as fixed: the chart's missing
  `<app-hospital-scope-hint>`. What it was:
  `CLAIM_PRIMARY_HOSPITAL_ID` is `hospitalIds.iterator().next()` over a
  LinkedHashSet built from an unordered assignment query, and
  `UserRoleHospitalAssignment` carries no `primary` flag. For a multi-hospital
  clinician, "your hospital" is whichever row came back first, and two different
  queries can answer differently. The patient chart also has no
  `<app-hospital-scope-hint>` picker (#566 covered 7 other pages), so a clinician
  cannot correct the guess there.
- **Insurance WRITES still resolve the patient tenant-scoped; reads no longer do.**
  (2026-10-04: still a decision; #789 left it as one. #788 meanwhile made the
  self checks recognise a Keycloak patient and stopped a patient re-pointing
  another patient's record, and #795 fixed the patient's own read, refused
  with 403 since #789.)
  `PatientInsuranceServiceImpl` reads now authorize through `PatientChartAccess`
  (unscoped lookup + registration check) while `addInsuranceToPatient`,
  `updatePatientInsurance`, `linkPatientInsurance` and both `upsertAndLink*`
  keep `getPatientOrThrow`, which filters on `Patient.hospitalId`. So a
  clinician at a patient's SECOND hospital can now read coverage but still
  cannot create or relink it. That asymmetry is deliberate — putting writes on
  the registration rule is an authorization change, not the display fix — but
  it is a split a reader will trip over, and it should be resolved one way or
  the other with a decision behind it.
- **Generated credentials for an e-mail-less patient travel in the HTTP
  response when no real SMS transport is configured** (fix/registration-defects,
  2026-10-16). `POST /users/admin-register` now generates the username and a
  one-time password; with no e-mail and `SmsService.deliversRealSms()` false the
  registration response carries `temporaryUsername`/`temporaryPassword` once
  and the staff UI shows them in a one-time dialog. Remove that fallback (or
  replace it with a set-password link the desk prints) once IKODDI SMS is live
  on every environment. Also: phones are now stored E.164 (`+226…`) on every
  write path (registration, profile update, bootstrap), and registration also
  matches the two legacy shapes exactly (`22670202020`, `70202020`;
  `UserServiceImpl.findByPhoneInAnyForm`). Older rows written with spaces,
  dashes or a trunk zero are now rewritten to E.164 by V185 (fix/onboarding-residuals,
  done); rows whose E.164 form another account already holds were left unchanged
  and counted in the deploy NOTICE: resolve those by hand, then drop the
  legacy-form lookup (open). The admin welcome mail still shows
  "—" for the password when an API caller supplied one (never the typed value).
- **403 role hint only knows roles the password-login picker listed.**
  (fix/portal-ui-defects, D7.) The JWT carries only the role picked at sign-in,
  so the portal keeps the picker's `availableRoles` in sessionStorage
  (`RoleContextService.heldRoles`) to say "sign in again choosing Y". An SSO
  (Keycloak) sign-in never shows that picker, so no hint appears there, and a
  server-side 403 names no required role, so the page can only suggest
  ROLE_SUPER_ADMIN for those. A complete fix is backend-side: return the held
  roles in the session bootstrap, and a required-role hint in 403 bodies.
- **QA D601 follow-up (r9-lab-integrity):** lab test definitions and orders with results can no longer be hard-deleted, but dev already holds rows orphaned before the fix (definition 570c6b4d gone, its orders and released results left behind). They need a one-off data repair (restore the definition row as RETIRED from a backup, or re-point the orders) that the user must run; it is data, not code, so it is not in the PR. A DB-level FK `lab_orders.lab_test_definition_id` (the entity declares `fk_laborder_testdef`, the dev schema evidently lacks it) should be added in a migration once the orphans are repaired, since the migration would fail on them today.
- **Round 18 branch 2 (fix/r18-clinical-record, #983) residuals (efficiency, not logic).**
  `ProcedureOrderServiceImpl#authorIsPhysician` asks `RoleValidator.draftsForPhysicianSignature`
  for every row of a procedure list (up to two role queries per row): resolve it once per distinct
  (author, hospital) in the list methods. `MaternalHistoryServiceImpl#toDto` looks up the delivery
  (D1067 `deliveredAt`) once per row on the paged hospital lists: batch it per page.
  `PediatricDoseRule` card decimals: done at the round-18 merge (#976): `CdsCardText.decimal`, the
  `CdsCardLocaleFormatGuardTest` allowance deleted, `PediatricDoseRuleRound18Test` asserts FR/ES commas.

## Standing debt — round 20 (fix/r20-portal-overlays-display, PR #998)
- [ ] `POST /assignments/public/activate-by-phone`: an unknown number answers slightly faster than a wrong code (no assignment query); bounded by the per-IP rate limit and the per-number lockout. Equalise if it matters.
- [ ] The per-number wrong-code lockout is in memory, per instance; move it to a shared store for a multi-instance deploy.
- [x] D1140 / D1138 siblings in fix/r20-portal-forms files (`waitlist-panel.component.html`, `birth-plan-tab.html`): fixed by #996, pins removed from `iso-date-display.test.mjs` and `glued-colon-baseline.json` at the round-20 merge.

## Standing debt — round 21 (fix/r21-core-clinical-rules)
- [ ] D1157 class: `PUT /refills/{id}/reject` takes optional `providerNotes`; require a reason once the portal refill screen asks for one (`CancelVoidReasonGuardTest` KNOWN GAP).
- [ ] D1157 class: `PUT /roi-requests/{id}/cancel` takes an optional note (deny requires it); require it with the ROI worklist dialog (KNOWN GAP).
- [ ] D1151 / D1148 class: edits of a recorded imaging report, micro culture, maternal history and high-risk plan are not checked for emptying the record (`EmptyClinicalWriteGuardTest` KNOWN_GAPS); the creates are.
- [ ] D1148: the check-in desk's consent (`ReceptionServiceImpl`, source CHECK_IN) is recorded best effort and may still carry no signer; the desk dialog should require the name (portal) before the server can refuse it without losing the consent silently.
- [ ] D1161 / D660: the author can still edit the content (drug, dose) of a sent, partly filled or partner-held order (G13/G15 design: the edit voids the prepared fill and ends the queue claim). Whether a post-signature content edit should be refused like SIGNED (withdraw and re-prescribe) is a product decision; only the withdrawal is under the signed rule now.
- [ ] D1149: sulfonamide class membership is by drug-name stem, co-trimoxazole (the interaction base's trimethoprim/sulfamethoxazole) and catalogue ATC J01EB-J01EE. A brand name with no ATC code on its catalogue item, and non-antibacterial sulfonamides (furosemide, thiazides, sulfonylureas), are not matched: no class data for them exists in the repo.
- [ ] D1163: unit families (solid dose / container / measured) are a vocabulary table in `DispenseUnitForms`; a unit it does not know is never refused. A coded dose-form on the catalogue item and the prescription would replace it.

## Standing debt — round 21 (fix/r21-portal-shell-a11y-typography)
- [ ] D1179 class: 17 e-mail fields send the address to the server unchecked (allowlisted in `hospital-portal/scripts/lib/email-field-check.test.mjs`): departments, hospitals, login (bootstrap, resend activation), organizations, patients (coverage guarantor, demographics edit, registration), pharmacy registry, platform (2), profile, provider (profile, staff register, provider form), users, verify-email. Each calls `isEmailAddress` and `refuseFields` on its field, then its entry is deleted.
- [ ] D1166 sibling in `profile/profile.html` (security score "NN%"): `| measure: '%' : 0`, then delete its pin in `scripts/lib/lab-locale-format.test.mjs` (owned by fix/r21-portal-clinical-forms in round 21).
- [ ] D1145 class beyond billing: 32 `error: () => this.x.set([])` handlers portal-wide show a failed read as an empty list (billing's main list and totals fixed in round 21). A guard plus an error state per list.

### Round-21 merge residuals (qa/r16-combined)
- [ ] Billing invoice line editor: move the hand-written Escape/focus handlers (billing.ts `startEditLine` / `onLineEditEscape`) onto `appInlineSubForm` + `appFocusOnRender`, then delete the `billing.html::subform::lines-table` pin and the billing entry in `inline-editor-focus.test.mjs` (QA D1155 / D1175 class).

## Standing debt — round 22 (fix/r22-reception-portal-backend)
- [ ] D1184 (ops, user only): make the dev volume mount path match `APP_UPLOAD_DIR` exactly (they differ by whitespace; details with the coordinator). Check prod sets no `APP_UPLOAD_DIR` other than its volume path and no patient-photo dir outside it.
- [ ] D1184 sibling: `hms.tenant-archive.output-dir` defaults to `java.io.tmpdir` (container disk): a purge archive written there does not survive a deploy. Decide where archives live before the first real purge.
- [ ] D1184 sibling: generated-export blob downloads (PDF/CSV: record, invoices, claims, registers) still show a generic toast on a 4xx; extend `blobRefusalReason` and `stored-file-download-refusal.test.mjs` to them. A chat attachment whose file is gone stays a silent broken link.
- [ ] D1196: appointments written before the fix keep "Patient rescheduled: …" / "Patient cancelled: …" in their notes (no migration in this branch); a backfill moving the text into `status_reason` needs a migration number.
- [ ] D1187 class: 144 files still carry English refusals under the per-file ratchet (`exception-prose-baseline.properties`, 467 sentences); grow `ZERO_PROSE_SCOPES` area by area (next: PatientController 32, ImagingReportServiceImpl 23).
- [ ] D1186 class: `ProgramEnrollmentService.updateStatus` lets one closed outcome be re-classified to another (LTFU → DECEASED), overwriting `closureReason` (audited as PROGRAM_STATUS_CHANGED). Kept as a deliberate reclassification; a history table would keep both reasons.
- [ ] Resend sibling: `POST /assignments/{id}/regenerate-code` on a verified assignment resets `confirmationVerifiedAt` and re-sends (explicit admin re-issue, kept); confirm with the user whether it should refuse a verified row too.
- [ ] D1184 sibling: the FHIR bulk-export directory (`app.fhir.operations.bulk-export.storage-dir`, relative default) is on the container disk; temporary by design, but a job's files vanish at a deploy mid-download. Decide whether it joins `UploadStoragePersistenceCheck`.
- [ ] D1196 sibling (mobile): the Android app sends the English literal "Patient cancelled" as the cancel reason (`AppointmentsScreen.kt`), which now lands in `statusReason`; send the patient's text or nothing.
- [ ] D1185 edge: `offerWaitlistSlot` counts the offer window in elapsed minutes (`ElapsedTime`) while `hold()` adds wall-clock minutes; across a DST change in a non-UTC zone `holdIsThisOffer` would not recognise the offer's own hold. Deployments are UTC today.
- [ ] Test assertions `hasMessageContaining("<message.key>")` (61 sites) depend on test order (MessageUtil's static source): move them to `extracting("messageKey")` and lower `MessageKeyAssertionGuardTest.BASELINE` (round-22 merge).

- **Blackbox liveness/readiness probes (PR #1007 follow-up):** two of the five
  blackbox jobs target `/api/actuator/health/liveness` and `/readiness`.
  `management.endpoint.health.probes.enabled` is never set — only
  `add-additional-paths=true` — and `.claude/skills/synthetic-monitoring/SKILL.md`
  records that Boot mounts those health groups automatically only under
  Kubernetes. Against the **dev** Railway service both paths measurably return
  200 (checked 2026-11-01), so the gap, if real, is profile-specific and would
  affect the **local** profile the compose probes actually target — which could
  not be verified without booting the local stack. If those two probes report
  `probe_success=0` locally, set `management.endpoint.health.probes.enabled=true`
  rather than repointing the targets again. Flagged in PR #1007 round 10; not
  fixed there because the fix would have been a guess against a measurement that
  contradicted it.

## Standing debt — round 23 (fix/r23-portal-patient-desk-billing)
- [x] (done by #1011 at the r23 merge) D1213 contract (backend, fix/r23-backend): `GET /api/me/patient/lab-results` and `/proxy-access/{patientId}/lab-results` must accept `offset` (skip that many CURRENT rows, superseded rows already removed) next to `limit` (at most `limit` rows, newest first). The portal sends `limit = 21` to show 20 and stops when a page adds no new id, so a server that ignores `offset` does not duplicate rows, but it shows nothing past the first page. MAX_LIMIT 100 also covers the look-ahead row.
- [ ] D1212 sibling class: 17 patient-portal read handlers show a failed read as an EMPTY list (`error: () => this.loading.set(false)`: appointments, billing list, education, medical history, medications ×3, pharmacy invoices ×2, records ×5, summaries, visits, vitals). A patient reads "nothing yet", not "could not load". Give each an error state with `refusalReason`, then widen `portal-failure-reason.test.mjs` to silent handlers.
- [ ] D1213 edge: the my-records "Résultats récents" preview reads `limit=50`, so its "+ N de plus" count stops at 46. It links to the paged page; show "plus de 46" or read `hasMore`.
- [x] (done by #1011 at the r23 merge) D1214 (backend half, fix/r23-backend): `/health-summary` and `/proxy-access/{id}/records` must fill `activeDiagnoses` from ACTIVE `clinical.patient_problems`. The portal merges it with `chronicConditions` and accepts strings or `{display|name, code}`. `/my-medical-history` is a separate endpoint and is also empty.
- [ ] D1215 siblings outside the front desk: the 14 range-end inputs now bound in the picker (discharge, medication history, mortality, on-call, controlled register, platform release, bulk scheduling, slot generate/search, cost panel, audit logs, audit search ×2, integration messages) do not check a typed reversed range on submit. Only the controlled register already did. Add `endsBeforeStart` to the write forms (platform release, bulk scheduling, slot generate).

### Round-23 merge residuals (qa/r16-combined)
- [ ] 6 hand-written patient pickers (found by #1010's D1216 sweep) should move onto `<app-patient-picker>`, so search, dedupe and focus behave the same everywhere.
- [ ] The appointment cancel reason is typed inline in the edit form (#1009); move it to the shared reason dialog used by the other terminal actions.
- [x] (fix/r23-portal-siblings residuals, done in fix/r24-clinical-text-and-attribution) An allergy acknowledgement given at SIGNATURE is audited as "Allergy override recorded on edit": emit a distinct "recorded at signature" description (`PrescriptionServiceImpl`, the sign path) plus its alternative in `audit-description-patterns.ts` and AUDIT.DESC keys in EN/FR/ES.
- [ ] D1209 guard gap: `scripts/lib/nested-dialog-scan.mjs` ignores a dialog opened inside a `.subscribe` callback (a reason dialog opened on a server refusal while its parent stays open, e.g. the nurse-station early-dose dialog over the Give prompt). Widen the scan and add a click-through DOM spec for that pair.
- [ ] D1211: a server `validation.phone.invalid` 400 is shown through the generic refusal message, not mapped onto the phone field it names.

## Standing debt — round 24 (fix/r24-portal-proxy-and-ui)
- [ ] D1212 class (SwallowedNestedTransactionGuardTest allowlist, 66 entries): best-effort reads that join the caller's transaction — `PatientSnapshotServiceImpl` (9 card reads), `DoctorWorklistServiceImpl` (4), `ResultReviewServiceImpl` (7), `ClinicalDashboardServiceImpl` (3), `DischargeSummaryServiceImpl:784`, `EncounterServiceImpl:3043`, `LabResultServiceImpl:1328`, `InventoryServiceImpl:456`, `MicroCultureServiceImpl:367`, `PatientDocumentServiceImpl:301`, `SuperAdminLabOrderServiceImpl:280`, the lifecycle sweeps — should read through `IsolatedReads.attempt(...)`; each fails only on a database error today, which already aborts the PostgreSQL transaction.
- [ ] D1212 class, writes: `UserGovernanceService` bulk import (`createUserWithRolesAndHospital` per row: one failing row rolls the whole import back with a 500 — needs one transaction per row) and force reset (`requestReset` / `invalidateAllForUser` per user); the "best effort" consent capture at check-in (`ReceptionServiceImpl:1186`) and pre-check-in (`PatientPortalServiceImpl` `treatmentConsentService.record`): a failing `record()` still rolls the check-in back (needs a savepoint or an after-commit capture, since the consent references rows of the same transaction).
- [ ] D1225 class, reasons stored and never read (StoredReasonExposureGuardTest allowlist): `InvoiceAdjustment.reason`/`reversalReason`, `PaymentTransaction.reversalReason`, `Organization.suspensionReason`/`archiveReason`/`purgeReason`, `PatientProblemHistory.reason`, `PatientRecordSharingOptOut.reason`, `PostpartumCarePlan.escalationReason`, `PrescriptionTransmission.statusReason`, `StaffLeaveRequest.reason`, `StaffShift.cancellationReason`, `AppointmentSlot.blockedReason`.
- [ ] D1225 class, portal half (on the wire, shown on no screen): `ImagingReport.lockReason` (ImagingReportResponseDTO), `PatientProblem.statusChangeReason` (PatientProblemResponseDTO — the D1224 branch owns the diagnosis screens), `AppointmentWaitlist.closeReason` (WaitlistEntryResponseDTO), `MedicationReconciliationEntry.reasonForChange` (MedicationReconciliationDTO), `PatientRecall.closeReason` (RecallResponseDTO).

### fix/r24-clinical-text-and-attribution residuals
- [ ] D1235 follow-up: the medication catalogue has no Spanish name, so a Spanish reader reads the catalogue's French display name (consistent with the lot and the prescription, never the English INN). A `name_es` column (migration + catalogue form + `DrugDisplayNames`) would name it in Spanish; Spanish INNs must come from a verified source, never invented.
- [ ] D1232 class, rest of the tree: `ExceptionProseRatchetTest`'s baseline still allows ~380 English sentences in ~135 non-clinical files (admin, platform, integration, PRO instruments, EMPI, support impersonation, the patient controller). The clinical record's services are at zero and pinned; convert the rest area by area, lowering the baseline.
- [ ] D1234 class, outside sentences: e-mails print the time as 24-hour `HH:mm` for every locale (the date is localized), and the delivery-charge invoice note stores the birth date as ISO `yyyy-MM-dd`. Neither is ambiguous; move both onto `DisplayDates` when those texts are next touched.

## Standing debt — round 25 (fix/r25-clinical-records-api)
- [ ] D1241 class, DELETEs of a patient's record still taken without a reason (CancelVoidReasonGuardTest `DELETE_HANDLERS`, KNOWN GAP): admission cancel (`DELETE /admissions/{id}`), appointment hard delete (`DELETE /appointments/{id}`), discharge summary, encounter / maternal history / prescription (SUPER_ADMIN), lab order and lab result hard deletes, social / family history and immunization soft deletes (a repeat is now refused), outside pharmacy fill, patient insurance, primary-care link, deregistration, billing invoice delete. Each needs a reason field in its UI first, or the endpoint retired in favour of the reasoned path.
- [ ] D1241 portal half: the birth-plan delete now requires `?reason=`; the portal's delete button must ask for it (owner: fix/r25-portal-forms or the next portal branch).
- [ ] D1225 class: `PatientAllergy.deactivationReason`, `PatientGuarantor.deactivationReason` and `BirthPlan.withdrawalReason` are on the wire (response DTOs); no screen shows them yet.
- [x] D1245 class, labels: a default-message constraint now reads "{label} : {message}", with `field.label.<name>` when the bundle has one and the raw property name otherwise; most request fields have no label yet. (Round 26, D1268: every default-message field labelled in EN/FR/ES, `FieldLabelCoverageTest`; parsed scalars remain, see round 26.)

## Standing debt — round 25 (fix/r25-mar-cds-pharmacy-billing)
- [ ] D1237 portal half: the eMAR and nurse-station MAR rows carry `frequencyUnread: true` for an order whose frequency cannot be read as a schedule (course kept open, each later dose asks for a reason on `earlyDoseReason`). The portal should show that flag on the row (fix/r25-portal-forms owns hospital-portal).
- [ ] D1237 prevention: the prescriber is not told at signature that a frequency will not schedule on the MAR (`MarDoseSchedule.read(...) == UNREAD`, e.g. "après les repas", "toutes les 30 minutes"). A non-blocking card at sign time would let the prescriber restate it before the nurse meets it.
- [ ] Pre-existing, not changed: an as-needed (PRN, "si besoin") order ends on the MAR after its first recorded outcome, as a one-off does. A PRN order should stay available with its own minimum interval; needs a decision on the PRN interval source (the order's "q4h PRN" part, else a catalogue value - never an invented one).

## Standing debt — round 26 (fix/r26-portal-forms)
- [x] D1272 class, listed-but-undeclared fields (`required-form-submit.test.mjs` `LISTED_UNDECLARED_ALLOWED`, 28 pins): fields a guard refuses blank without `required` or a star — bed-board precaution / transfer / override fields, admission bed, checkout diagnoses and instructions, encounter addendum, lab rejection reason, lab read-back value, lock-screen password, profile e-mail / password / verification fields, patient-form OTP, the pre-check-in, dispensing and check-in attestation boxes, and 8 nurse-station / eMAR fields (owner fix/r26-mar-schedule: handoff Patient / Sens, task patient / category, MAR reason, care note, intake notes, eMAR hold reason). Each needs `required` + a star and a test of the action that shows it. (Round 27, fix/r27-portal-markers-focus, D1280 / D1281: all declared and starred; 9 pins left, each required only in part by design — one of several parts, one action, a secondary code step.)
- [x] D1271: the eMAR queue meta (`nurse-station/emar/emar.component.html:52`) is glued to the text before it; pinned in `badge-spacing.test.mjs` for the MAR branch. (Round 27: spaced, pin deleted.)

## Standing debt — round 27 (fix/r27-portal-markers-focus)
- [ ] D1288 class beyond lifecycle notes: label / value span pairs (`field-label` + `field-value`, `detail-label` + value) are glued in text content across many detail panes; `gluedLifecycleNotes` reads only reasons and close times. Widen the rule to every label/value pair and space them.
- [ ] `patients/patient-form.ts` `PHONE_TOO_SHORT` refusal marks no field (pinned in `required-refusal-baseline.json` when round 27 widened the rule to TOO_SHORT keys; owner fix/r27-portal-search-forms, D1289).

## Standing debt — round 26 (fix/r26-backend-validation)
- [ ] **D1264 (acetaminophen / acetaminofén / Efferalgan on the Paracétamol item).** Not fixed by decision: the tree's terminology data (ATC N02BE01, the RxNorm bindings in V60/V93, the cited brand table in `DrugClassAllergy`) carries no "acetaminophen" name; the only occurrence is a test comment. The user's rule is "never add reference data by hand": a cited source (WHO INN list or RxNorm export) must be supplied before the synonym and the brand go into `OrderedDrugIdentity` / `DrugClassAllergy`. The refusal is in the safe direction.
- [ ] **StaffController create/update bind `StaffRequestDTO` without `@Valid`** (`RequiredRequestIdGuardTest` allowlist): the DTO puts `@NotBlank`/`@Size` on enum fields, which bean validation cannot apply (UnexpectedTypeException, a 500). Fix the DTO constraints first, then add `@Valid` and delete the allowlist lines.
- [ ] **Field labels for parsed scalars** (UUID / enum / date / number fields whose constraints all carry their own message, ~375 names): an unreadable value still reads "La valeur saisie pour « xxxId » n'est pas valide." Extend `FieldLabelCoverageTest` to parsed types once those labels exist.
- [ ] **In-Basket items stored before D1269** keep their staff-locale text (no backfill: the escalation's arguments are not recoverable from the stored title).

## Standing debt — round 27 (fix/r27-backend)

- [ ] `AuthController#resendActivationByPhone` finds only the account that logs in with the number, and the notifier sends no SMS to an account without a login phone, so "resend the code" delivers nothing to a patient registered on a family phone (D1275 sibling). Needs the user's decision on sending the code to the contact number.
- [ ] `PharmacySaleResponseDTO` names the patient by id only (`PatientQueueDisplayNameGuardTest` allowlist): add the patient name before any screen lists sales.

- **`severity: page` alerts without a runbook (PR #1013 round 3):** the convention
  in `docs/runbooks/grafana-observability.md` ("Adding a new runbook entry") makes
  `annotations.runbook_url` plus a matching section mandatory for every alert.
  Five pre-existing page alerts in `grafana/rules/alerts.yml` — `HmsTargetDown`,
  `HmsDbPoolSaturated`, `HmsDbPoolPendingHigh`, `PostgresDown` and
  `HmsRecentlyRestartedRepeatedly` — **do** have runbook sections but no
  `runbook_url` linking to them, so the link an engineer clicks from the alert is
  missing even though the prose exists. Several non-page alerts have the same gap.
  Found while adding `HmsChatTransportErrors`, which does comply in both alert
  files — though it shipped one round without the explicit `<a id="...">` tag the
  other 13 sections carry, which is the part no checklist mentioned and the review
  caught; the checklist now names it. Not fixed in #1013 for the five pre-existing
  alerts because it is an unrelated docs pass; worth doing with a guard asserting
  the whole convention (url + section + anchor tag), so it stops drifting.
- **No signal for a silent or unroutable chat transport (PR #1013):** `/ws-chat` is
  excluded from the burn-rate SLO and the aggregate latency rules (its held-open
  SockJS connections otherwise destroy every percentile), and the compensating
  `HmsChatTransportErrors` can only see 5xx on requests that reached a handler.
  Three failure modes therefore have no automatic signal: a fleet-wide ticket
  expiry (401s are written inside `JwtAuthenticationFilter` and carry
  `uri="UNKNOWN"`), a mapping that stopped routing (`uri="NOT_FOUND"`), and a
  silent transport under the alert's rate floor. A blackbox probe cannot close
  this — `SecurityConfig` ends in `anyRequest().authenticated()`, so a deleted
  SockJS mapping answers 401 exactly like a healthy one (a 200-or-401 probe was
  written and then removed in #1013 for precisely that reason). A real fix needs
  either a probe that can mint a ws ticket, or a client-side heartbeat the portal
  reports. Documented under `HmsChatTransportErrors` in
  `docs/runbooks/grafana-observability.md` so the on-call does not read the
  alert's silence as health.
- **Seven recording rules nobody reads (PR #1013):** `grafana/rules/recording.yml`
  records `app:http_5xx:rate1m`, `app:http_5xx:ratio5m`, `app:http_requests:rate1m`,
  `app:http_request_duration_seconds:p95_5m`, `app_uri:http_requests:rate5m`,
  `app_uri:http_5xx:rate5m` and `app_uri:http_request_duration_seconds:p99_15m`,
  and none is referenced by either alert file or by any dashboard (checked by grep
  over `grafana/`). Each is evaluated every 30s and billed against the same
  10,000-series free-tier budget the Grafana work keeps running into. Found while
  removing `app:ws_transport_requests:rate5m`, which #1013 itself had orphaned.
  Not removed there because these predate it and may be queried ad hoc in Explore —
  worth confirming with whoever uses the SLO dashboards, then deleting or wiring
  them into a panel.
- **Four auth-rejection lines are invisible on dev (PR #1013):** `JwtAuthenticationFilter`'s
  blacklisted-jti and MFA-challenge rejections, and `WsTicketService`'s unknown- and
  expired-ticket refusals, are all `log.debug`, and #1013 demotes those loggers to
  INFO on dev — so a revoked token or a fleet-wide ws-ticket expiry 401s with no
  line at any enabled level. Promoting them to WARN was tried in #1013 and reverted:
  `redeem()` is reached from the filter **before authentication** for any request to
  `/api/ws-chat` with a `?ticket=`, so a blanket WARN hands any unauthenticated
  caller a log-volume lever, fires once per request rather than once per incident
  (a stale polling tab is thousands of lines a day), and the expiry line carries a
  username that prod — which already runs at INFO — has never logged. The right fix
  is warn-once-per-subject with suppression, which the same class already does for a
  missing principal (`isKnownMissingPrincipal` + "suppressing future warnings"):
  apply that shape to these four, then they can be WARN safely.

## Standing debt — round 28 (fix/r28-backend)
- [ ] D1300 KNOWN GAPS (`RequiredRequestIdGuardTest#everyServiceRequiredFieldIsAlsoABeanConstraint`): 15 fields the service refuses absent but the body cannot constrain yet, because the same DTO serves a path where the field is optional or the controller fills it after binding: `AppointmentRequestDTO` patientId / staffId / hospitalId / appointmentDate, `BirthPlanRequestDTO` patientId / hospitalId, `DepartmentRequestDTO.hospitalId`, `HospitalRequestDTO` state / zipCode, `ImagingReportUpsertRequestDTO.imagingOrderId`, `InvoiceAdjustmentRequestDTO.invoiceItemId`, `LinkPatientInsuranceRequestDTO` payerCode / policyNumber, `CheckInRequestDTO.appointmentId`. Split the DTOs (or add a group per path) so an empty body names them with the rest.
- [ ] D1301 (409 conflicts): `patient.r16.emailTaken`, `lab.definition.duplicateCode`, `provider.licence.duplicate`, `provider.business.duplicate` answer 409 with no `fieldErrors`; a `ConflictException` that names its field would let the forms mark them without changing the status.
- [ ] D1301 / D1299 (auth controller): `AuthController#changeOwnUsername` and `#completeAccountSetup` wrap service refusals in their own `MessageResponse`, so `users.username.taken` and every `badSetup(...)` reason carry no field.
- [ ] D1310: the invoice search strips `_` and `%` from the term (QA D203) instead of escaping them, so an e-mail with an underscore is found only by the part before it.

## Standing debt — round 29 (fix/r29-backend)
- [ ] Round 29 sweep: `FileUploadController` (multipart, outside the JSON sweep) answers refusals as `badRequest().body(new MessageResponse(...))` with no field (11 sites, some English); `AuthController#completeAccountSetup` / `badSetup` likewise. The sweep reads JSON bodies only.
- [x] (round 30, fix/r30-service-field-errors: ~250 converted, guard `RequiredRequestIdGuardTest#everyRefusalOfAGivenRequestValueNamesItsField`; 8 `PrescriptionServiceImpl` sites remain, see round 30) Round 29 sweep: about 30 value refusals of a typed field are still plain `BusinessException` (`billing.invoice.cancelReasonTooLong`, `lab.order.invalidIcd10` on additional codes, `dispense.handOver.notesTooLong`, `pharmacy.fefo.reasonTooLong`, `nurse.handoff.recipient.invalid`, `nurse.mar.witness.invalid`, ...): each reached only on a found record, so the behavioural sweep cannot see them; the R29 guard covers the "required" shape only.
- [ ] D1157 class: `PUT /roi-requests/{id}/cancel` note still optional (listed in the sweep's `NO_REQUIRED_FIELD` as KNOWN GAP).
- [ ] D1301: `POST /security-policies` duplicate answers the generic integrity sentence with no field; `provider.licence.duplicate` / `provider.business.duplicate` 409s carry no `field:` prefix.
- [ ] Map-bodied endpoints (`/pharmacy/claims/*`, `/assignments/public/*`, `/auth/resend-verification`, `/reception/encounters/{id}/status`) name their keys by hand; a typed DTO would let bean validation and the sweep read them.

## Standing debt — round 30 (fix/r30-portal-forms)

- [ ] D1347 sibling (hospital-core, no branch owned it): `GET /slots/search` answers a bare list capped at 200 (`SlotInventoryServiceImpl.MAX_SEARCH_RESULTS`) with no total; slot-admin and the waitlist offer picker cannot reach the rest. Needs a paged endpoint with a total. Pinned in `scripts/list-caps-baseline.json`.
- [ ] D1347 siblings in prescription files (fix/r30-prn-interval owned them this round): `PrescriptionService.list` keeps the first page (the attention list), and the prescription pharmacy history reads 20 dispenses / 20 routing decisions. Pinned.
- [ ] D1347 follow-up: the lists that now read every page (encounters, lab orders/results, notifications, webhook deliveries) should move to server-side paging and search with a total as they grow; until then they load whole.
- [ ] D1347 follow-up: endpoints read page by page whose server query has no total order (pharmacy lists, notifications, refills) rely on the id de-duplication; a server ORDER BY with an id tie-break would make every page read exact (UnsortedPageGuardTest covers `PageRequest.of`, not controller `Pageable`s).
- [ ] D1352 portal half: nurse-station.html `#ho-recipient` needs `data-server-field="recipientUserId"` (MAR branch owned the template this round).
- [ ] Dead i18n keys after D1357/D1358 (no reader left): DIRECTIVES.REQUIRED_FIELDS, PATIENTS.EDIT_REQUIRED_MISSING and the 25 fixed `…REQUIRED_FIELDS` sentences listed in the PR; remove in an i18n cleanup PR.

## Standing debt — round 30 (fix/r30-service-field-errors)
- [ ] D1354 class: 8 plain `BusinessException` refusals of a request value in `PrescriptionServiceImpl` (`prescription.status.notAssertable`, `controlled.flagLocked`, `cosign.flagLocked`, `signed.onlyWithdrawal`, `encounter.stayClosed`, `encounter.closed`, `catalog.nameMismatch`, `withdrawn.final`) - the file belonged to fix/r30-prn-interval this round; listed in `RequiredRequestIdGuardTest.REFUSAL_OF_THE_RECORD` as KNOWN GAP D1354.
- [ ] D1355 class: `TreatmentConsentServiceImpl#record` refuses the capture method, then the signer, one per press; `EmptyClinicalWriteGuardTest` reads the signer check as `ClinicalContent.requirePresent`, so teach it a `RequiredFields` chain first (`ONE_AT_A_TIME_KNOWN`).
- [ ] D1354 guard limit: a refusal two or more calls away from the request value (`StockTransactionServiceImpl#putOnWithinReceived`, fixed by hand this round) is not read by the scan; the behavioural sweep reaches only refusals of an empty body.
- [x] Unfiled observation in the round-30 report: `GET /slots/search` seems capped at about 200 rows (same class as D1346 / D1347), not checked by this branch. Closed by round 32 D1390 (fix/r32-list-caps): the search is cut after its booked-over filter, and `GET /slots/search/page` pages it with a total for the slot admin list and the waitlist offer picker.

## Standing debt — round 31 (fix/r31-prn-mar)
- [ ] D1371 class: 15 endpoints whose filled-body value refusal still comes one request after the edge's (`WriteEndpointRequiredFieldSweepIT.VALUE_REFUSED_AFTER_THE_EDGE`): `POST /admin/adt-intake-configs` (admittingProviderId), `POST /auth/me/change-email` (currentPassword), `POST /billing-invoices` (invoiceDate vs dueDate), `POST|PUT /drug-interactions` (drug2Code vs drug1Code), `POST /lab-qc-events` (qcLevel), `POST /me/patient/appointments` (startTime), `POST /mortality/deaths` (diedAt), `POST /on-call` and `POST /session-templates` and `POST /staff/scheduling/shifts/bulk` (endTime vs start), `POST /reports` (recipients), `POST /super-admin/platform/release-windows` (endsAt), `POST /transfusions/administrations/{id}/reaction` (onsetAt), `POST /webhook-endpoints` (events). Each moves to a constraint on its request (a class-level one for a cross-field rule).
- [ ] D1366 guard limit: a refusal of a record picked by id two calls away (controller -> service -> choke point) is not read by `everyRefusalOfAGivenRequestValueNamesItsField`; the bed choke points have a per-file guard only.
- [ ] Phase 7 of the sweep cannot reach an endpoint that looks up a sampled id first (the discharge decision answered 404 before its reason check): those are covered by unit tests only.

## Standing debt — round 31 (fix/r31-refusals)
- [ ] D1369 class: `DischargeSummaryRequestDTO` medication / pending-test / follow-up rows are not cascaded with `@Valid` - the discharge form adds blank rows (`discharge.ts addMedication / addPendingTest / addFollowUp`) and saves them today, so cascading would refuse a working save. Make the form drop or mark blank rows, then cascade and delete the three `UNCASCADED_ALLOWED` entries in `RequiredRequestIdGuardTest` (KNOWN GAP D1369).
- [ ] D1373 sibling outside the request bodies: an inbound HL7 ADT stores PID-8 as sent (`M`, `F`, `O`, `U`, `A`, `N`; `MllpInboundAdtServiceImpl#applyDemographics`). Every reader accepts `M`/`F`, so nothing is misread today; mapping table 0001 onto `PatientGender` belongs in an HL7 PR (it changes what an ADT update writes).
- [ ] D1371 merge note: when fix/r31-prn-mar makes `NurseHandoffCreateRequestDTO.direction` an enum or edge-checks it, delete its `CHECKED_IN_CODE` entry in `FreeTextStatusRequestFieldGuardTest` (the stale-entry assertion fails until then).

## Standing debt — round 32 (fix/r32-list-caps)
- [ ] D1379 class, found by the new `default-limit` list-caps rule and pinned in `scripts/list-caps-baseline.json` as open siblings (a capped bare list with no total): `/announcements` (50), chat conversations (20) and a chat thread (50 newest, no older-message control), the chat recipient picker (200), the labor tab's episodes (10), the encounter nursing-notes panel (20 / 50), the postpartum observations, newborn assessments and screening history (20 each), and the proxy viewer's medication history after the active courses (50). Each needs a paged endpoint with a total or an every-page read.
- [ ] Native apps: `patient-android-app` sends `size=20` to `GET /me/patient/vitals`, which reads only `limit` (default 10), so the app shows 10 readings; the apps should read `GET /me/patient/vitals/history` (page + total) like the web portal.
- [ ] `NursingNoteServiceImpl#getRecentNotes` reads `findTop50…` and then the caller's limit: a recent-notes read, but the nursing-notes panel shows no total (same class as the pins above).
- [ ] `POST /patients/{id}/doctor-record` caps each section at `maxItems` (≤ 200) with no total; no portal screen reads it today (API only).

## Standing debt — round 33 (fix/r33-mar-stay)
- [ ] D1402 observation, not changed: `GET /nurse/vitals/due` reads its routine interval from the same value as its lookahead (`observationInterval(news, window)`, both 2 h), so every admitted patient measured before this instant is listed, and the tile, now the list's row count, reads about the number of admitted patients. Tightening it means deciding a routine round interval (the old tile's 4 h is the only value in the code), which changes the overdue flags nurses act on; it needs a clinical decision, not a count fix.
- [ ] D1393 sibling, not changed: pending nursing tasks and handoffs are closed by a discharge (D234, D294) but not by a cancelled admission, because the closing rule reads every pending row of the patient at the hospital and a cancel must not close a task of another visit. The nurse can still complete them; a filter on the stay's dates would close them.
- [ ] D1393 sibling, not changed: lab, imaging and procedure orders still open on a cancelled stay stay as they are; a discharge does not end them either, and the laboratory may hold a specimen. Their encounter is now CANCELLED, so they read as orders of a closed visit.
- [ ] D1393 limit: the visit that led to the admission (D712 closes it at the admission) is not reopened by the cancel.

## Standing debt — round 33 (fix/r33-prn-ordersets)

- **Validation before authorization, the class.** Spring validates a `@Valid` body before a method's `@PreAuthorize`, so any role refused by the annotation alone reads a 400 about the body instead of a 403, on every controller. `POST /prescriptions` and `PUT /prescriptions/*` now answer at the edge (`SecurityConfig`, `PrescriptionWriteAuthorizationIT`). The others leak nothing but the rule's wording and the role still cannot write, so they wait for a choke-point decision: a matcher per write, or an interceptor reading `@PreAuthorize` before argument resolution.
- **A dose written as a range reads as its low end.** `CdsRuleEngine.parseDoseMg` reads the first number, so "2-4 mg" (typed, or an order-set item's `doseRangeMin`/`doseRangeMax` since D1396) is judged at 2 mg by the paediatric limits. Reading the high end changes every typed range's verdict, so it is its own decision.
- **MAR on the forms the reader leaves open.** The wording rule accepts forms `MarDoseSchedule.read` leaves UNREAD (`TPI-SP`, `1 fois par mois`, `le matin`, `à la naissance`): the MAR keeps showing them `frequencyUnread`, as it always did (brief: the MAR reads old orders as it does now). Reading them on the MAR as a one-off or a long cadence is a change of the MAR's behaviour and was not made here.
- **Dropped by the rule, reported to the user:** `SP 3 cp`, `AS 3 cp` and `selon le poids` were in the QA fixed-schedule scripts but state a dose or a basis, no schedule; `selon prescription médicale` likewise. Refused as unreadable by decision, not by accident. A limit or a range (`max 4/j`, `1 à 3 fois par jour`) is refused too (coordinator decision).

## Standing debt — round 33 (fix/r33-lab-patient-meds)
- [ ] D1394 native apps: both patient apps read only `status` (`UNKNOWN` shows "Statut indisponible": not a claim of normal, and a value no bound settled now always answers UNKNOWN). They do not read `gradeUnknown` / `unitMismatch`, so a unit-mismatch row an analyser flagged N still reads Normal there, as before this round. Needs a store build: the portal is fixed, CI is the only Swift compiler.
- [ ] D1398 native apps: the medication rows now carry `asNeeded` and `prnMinIntervalHours`; neither app draws them yet.
- [ ] D1394 sibling, not a comparator: a reflex rule with `{"severityFlag": ...}` reads only the stored analyser flag (`LabResultServiceImpl#evaluateReflexCondition`), so a hand-entered critical never fires a CRITICAL rule, plain number or not. Not changed: it would create child orders that do not exist today, and needs a decision.
- [ ] D1394 note: `G/L` and `g/L` compare equal at step 1 of `LabResultMapper#gradingOf` (a range in the result's unit, case aside), as they always did. A test configured in one and a result typed in the other is graded, though a conversion would refuse them. Not changed: no catalogue test mixes them, and the brief keeps unit matching case-insensitive.

## Standing debt — round 33 (fix/r33-reception-billing)
- [ ] Flow board: the "Sans rendez-vous" column is filled only by a walk-in whose encounter is SCHEDULED; a walk-in on the queue sits in its status column. Not changed: moving walk-ins between columns changes the board's drag rules (D1400 sibling).
- [ ] `ReceptionServiceImpl#getQueue` applies `departmentId` / `providerId` to booked visits only, not to walk-ins. The portal sends neither today (API only).
- [ ] `WriteAuditInterceptor.READ_ONLY_POST_TAILS` is a second, name-based list beside `@ReadsOnly`: `/eligibility/check` and `/maternal-history/{id}/calculate-risk` write and are not write-audited; `/cds-services/{id}`, `/prenatal/schedule`, `/signatures/verify` and the rule simulation read and are recorded as DATA_CREATE. The interceptor should read `@ReadsOnly` (D1404 sibling, other branch's file).
- [ ] `/api/auth/` stays wholly open in read-only mode, as decided for D1404, and that prefix holds real writes: register, bootstrap-signup, change-password, change-username, change-email, complete-setup, MFA enrolment, recovery contacts, password reset. A login must work in downtime; these need not.
- [ ] The entity's `@Past` refuses a birth date of today, so a newborn cannot be registered on its birthday (kept: the rule is existing behaviour; D1403 only localised it).
- [ ] `ReceptionistResponseShaping` reads the caller's authorities: an account that is a doctor at hospital A and a receptionist at hospital B, on a token that holds both, keeps the doctor's view while acting at B (RCPT-CLIN; a token minted after the role picker holds one role).
- [ ] `ReceptionServiceImpl#getInsuranceIssues` goes through `getQueue` (insurance and balance per row) and reads the insurance again per flagged row: several hundred queries per cockpit load at 166 flagged rows. Efficiency only: `getQueue` could carry the issue type.
- [x] (Closed by fix/r33-followup: coordinator decision, the role is off `POST /encounters/{id}/checkout`, and the guard refuses it.) RCPT-CLIN: a receptionist has no working check-out in the portal. The tracker's dialog opens on `GET /encounters/{id}`, which refuses the role (button now hidden, it did nothing), and the flow board's "completed" drop sends an empty body, which `AfterVisitSummaryContent.require` refuses. `POST /encounters/{id}/checkout` still admits the role by API, and `storeDischargeData` then overwrites the clinician's diagnoses and instructions with what the caller typed, values the desk can no longer read. Either take the role off that endpoint, or have a non-clinician's check-out keep the clinician's stored content.
- [ ] `DigitalSignatureServiceImpl#verifySignature` saves the verification attempt inside `@Transactional(readOnly = true)`, so the counter may never be written. Found while declaring it `@ReadsOnly`; not changed here.

## Standing debt — round 33 (fix/r33-platform-admin)
- [x] (Closed by fix/r33-followup: every row is answered; the pins are gone.) CX-003 class, found by the new `server-stream-limit` list-caps rule and pinned in `scripts/list-caps-baseline.json` as open siblings (a fixed server cut with no total, in files of other rounds): the patient storyboard banner (`loadAllergies` 8, `loadProblems` 8, `loadCodeStatus` 5), the patient snapshot (`buildActiveMedications` 10, `buildPendingOrders` 10, `buildCareTeam` 10), the pharmacy return form's fill picker (`listReturnableDispenses` 50, QA D932). Each should answer its total ("and N more") or list everything; the allergies first, since a cut allergy list is a clinical risk.
- [ ] CX-005 note: `platform.hospitalLink.exists` and `platform.departmentLink.exists` stay fieldless 409s: both ids come from the URL, so no request field exists to mark (`PlatformAnalyticsHonestNumbersGuardTest#NOT_A_TYPED_VALUE`). `provider.licence.duplicate`, `provider.business.duplicate` and `users.username.taken` remain as listed in `RequiredRequestIdGuardTest#NOT_A_TYPED_VALUE` (D1301).
- [ ] CX-010 limit of the guard: `guard:destructive-confirm` treats a button inside an opened dialog as confirmed, so a row action inside a list dialog would pass, and it follows `this.x()` within one class only: a destructive call behind a shared store or a child component's own service call is judged in that component, not its parent.
- [ ] `patient-education.ts#submitDelete` has no template binding: the delete it serves is unreachable from the screen (found by the CX-010 enumeration; dead code or a lost button, not a one-click delete).

## Standing debt — round 33 (fix/r33-bloodbank-micro)
- [ ] CX-011, clinical confirmation wanted: an issue is now refused once the screen behind the crossmatch has lapsed, or when a newer screen is positive and the crossmatch predates it. Both use rules the repo already holds (`screenIsCurrent`, the crossmatch expiry), and emergency O negative release still goes out, but a haematologist has not signed off this rule.
- [ ] Clinical confirmation wanted: emergency release is now refused for an O negative plasma or platelet unit to a typed patient the `AboGroup` table excludes, and the portal offers emergency release for red cells only. To an untyped patient the API path still issues those products, as it did before; a haematologist should say whether that is meant.
- [ ] An incompatible result on an issued bag, like `cancelRequest`, marks it RETURNED while it may still be on the ward, so it becomes assignable stock the lab does not hold until it comes back. A received-back step is a new workflow, not a fix.
- [ ] `TransfusionServiceImpl.recordReaction` still writes the English `Transfusion reaction: <type>` into `stop_reason` and `discard_reason`. The portal shows the reaction itself, in the reader's language, instead of that text; the Units tab does not display it. Stored text, not rewritten here.
- [ ] CX-009: `MicroCultureCorrection` is a report-level history. A correction that edits an isolate records the state before it, but the chart's read-only micro tab (`patients/micro/micro-tab.component`) does not show the history yet; the workbench does.

## Standing debt — round 33 (fix/r33-followup)
- [x] Dose text read LOW (`1/2 cp` as a whole tablet, `1 000 mg` as 1 mg): fixed in `DoseRange.highEnd` on the round 33 merge, coordinator decision: read them. `DoseRangeTest#aSpacedThousandIsOneNumber`, `#aFractionOfATabletIsThatFraction`.
- [ ] The flow board's drop of a seen visit on "completed" stays refused for everyone, with "enter a discharge diagnosis or instructions" (`AfterVisitSummaryContent.require`): the board sends no body. It overwrites nothing, so it is no RCPT-CLIN hole, but the desk cannot act on that sentence and the column still offers the drop. Either remove the drop for a seen visit, or say "the clinician checks the patient out".
- [ ] The patient tracker's check-out button shows for ROLE_HOSPITAL_ADMIN and ROLE_ADMIN (`!frontDeskOnly`), who reach the page but not `POST /encounters/{id}/checkout`: found on the check-out hunt, pre-existing, not changed here.
- [ ] D1347 siblings found by the new `server-query-top` list-caps rule, pinned: the newest 50 nursing notes of a patient (`NursingNoteServiceImpl`), permission-matrix audit events (`PermissionMatrixServiceImpl`, twice) and report runs (`ReportController`), each with no total.
- [ ] The snapshot's `recentVitals` (5) and `recentLabResults` (10) read a fixed page with `PageRequest.of(0, n)`, which no list-caps rule sees. Both are titled recent and the chart holds the full list, so they are previews, but neither links to it from the drawer. A rule for `PageRequest.of(0, <literal>)` in a service would show how many more there are.
- [ ] The return form lists every fill of a lot in one `<select>`. Reachable and in one query, but a lot with thousands of fills needs a date or patient filter; none exists yet.
- [ ] A CDS hook evaluation (`POST /cds-services/{id}`) leaves no audit row now that it is a declared read. Its old `DATA_CREATE` named no patient, so it was never an access trail; a real one would need the patient id from the hook context.
- [ ] A crossmatch result on a bag already finished or stopped is still refused (`transfusion.unit.noLongerUsable`, and `transfusion.request.closed` once the request completes). An emergency bag can run out before its crossmatch comes back: an incompatible result then has nowhere to go and nobody is told. Out of the round-34 brief (issued or being transfused); needs the blood bank lead's view of what that result should do.
- [ ] A request raised by a caller with no staff record has no `requestedBy`: an incompatible result then tells only the running nurse, and nobody when the bag is not hanging (logged by id). Hospital-level escalation is a decision for the blood bank lead.

## Standing debt — round 34 (fix/r34-prenatal-risk)

- [ ] The prenatal planner decides "this pregnancy" by date, because neither record names a pregnancy: a history score counts when it was made on or after the LMP the caller sends (`risk_assessed_at`, V267; rows from before V267 take their `updated_at`), a care plan when it was created on or after it. So an LMP sent later than the true one hides a recorded HIGH, an old plan that clinicians keep using in a new pregnancy does not count until a new one is opened, and a HIGH scored in an earlier pregnancy does not carry over to the next, although the chart banner still shows it on an unedited version. A pregnancy id on both records would settle it (`PrenatalSchedulingServiceImpl#historySaysHighRisk`, `#activePlanSaysHighRisk`).
- [ ] The planner reads only the requested hospital's records, so a HIGH recorded at another hospital does not reach the cadence here, even with the treatment relationship that lets a clinician read it (`RecordAccessPolicy.readableHospitalIds`).
- [ ] `MaternalHistoryServiceImpl#updateMaternalHistory` writes a new version with no score, so the chart shows no risk category after any edit while the planner, which looks through to the newest scored version, still counts the HIGH. The chart should say the same. A score pressed on an older version from the list rows also does not replace a newer version's score in the planner, which goes by version number.
- [ ] `MaternalHistoryServiceImpl#calculateRiskScore` computes the score but never writes the numeric `calculatedRiskScore` (it stores the category and its date), and `getMaternalHistoryById`, `getMaternalHistoryByPatientIdAndVersion` and `getMaternalHistoryByDateRange` read by id or patient with no hospital check, unlike its writes. Not changed here: they feed nothing in the planner.

## Standing debt — round 34 (fix/r34-emergency-release)

- **Local choices, not AABB requirements.** The documented O positive decision for every female or unknown-sex patient at any age, and a doctor or laboratory director who is not the issuer authorising a serologically incompatible release, are local implementation choices informed by the user-supplied guidance (2026-11-06, citing AABB Bulletin 19-02 and Canadian Blood Services). They are not requirements prescribed by AABB. Named clinician sign-off before prod remains open.
- **Known female typed Rh positive:** the brief applies the O-negative-first path to every female; the guidance speaks of unknown or negative RhD. Implemented as the brief says, the stricter reading. One condition in `EmergencyReleasePolicy.oPositiveStep` if the clinician relaxes it.
- **O negative on a positive screen:** the warning shows, the documented decision is mandatory for O positive only, as the rule is written under "O positive emergency release". An O negative release stays no extra step. To confirm with the clinician.
- **Special requirements** (irradiated, CMV-negative, chronic transfusion, transplant): the repo records none, so none can trigger the review. A coded field is a new feature for the clinician to specify.
- **Antibody identity** is free text (`antibody_detail`): not parsed. A positive screen, current or earlier, stands for known anti-D; the text is shown in the warning.
- **A later correction to a result on a hung bag has no path:** an incompatible result on a hung or knowingly released bag cannot be replaced, a clerical error included. A correction with history is a feature to specify.
- **O negative first is never an absolute block (user rule):** the system's stock can be wrong (an incompatible result marks an issued bag RETURNED while it may still be on the ward). While it shows O negative of this product (AVAILABLE or RETURNED, in date, not found incompatible for this patient, never hung), the O positive form lists those bags and requires a statement that O negative cannot be obtained in time, recorded on the release row and in the audit with the units shown. To confirm with the clinician: this statement is local, not in the guidance. A compatible O negative bag CROSSMATCHED on this same request does not count as stock: to confirm too.
- **O positive decider list:** doctor, physician, surgeon, midwife and laboratory roles, and may be the issuer. The guidance names a person and no role. To confirm with the clinician.
- **A positive screen stands in for known anti-D:** identity is free text and not parsed. To confirm with the clinician.
- **A result found on another request:** a bag found incompatible for a patient stays refused for that patient's other requests until a compatible crossmatch on the new request, or that result recorded there and the serologically incompatible release. Rows are not time-ordered across requests. Kept the stricter reading; "latest result wins" would be a clinical decision.
- **A group corrected after an O positive decision** is honoured at the bedside, as the rule says; O negative first is not re-checked there.
- **`Patient.bloodType`** (desk free text) is not read by these rules: only the lab's type and screen. A chart-only "O-" on an adult male takes no extra step.
- **Low, deferred (independent review, round 3):** `moveOpenRequestsOnto` saves from a second list query, so a request created and acted on within milliseconds between its two queries could be written without its lock. Iterating the locked rows changes the seam the CX-011 tests stand on; the window is milliseconds on a brand-new request. **Low:** `listAssignableUnits` still lists a RETURNED bag ever hung (legacy rows only; issue refuses it).

## Standing debt — round 34 (fix/r34-frequency-dose)

- Adult paracetamol: `2 000 mg` 3 fois par jour (6 g/day) raises no card, because no adult daily maximum exists in the catalogue rule or in `reference-values-general-2026-10-30.md` / `reference-values-user-2026-10-29.md` (their 4 g is the paediatric table's cap). Needs the user's value; nothing was changed. D1264 is unrelated.
- A dose in words with no number ("demi comprimé", "un demi cp") is still unknown to the limit check (null, so no card): it reads below nothing rather than below what was written, so D1420 does not cover it.
- Jackson's float-to-int coercion is on globally: D1433 closed the one `Integer` of `PrescriptionRequestDTO`. Other request DTOs' `Integer` fields still truncate a JSON fraction; switching `ACCEPT_FLOAT_AS_INT` off globally needs its own PR and its own sweep.
- Asked though regular (safe, a nuisance, second review of round 34): `q8hrs`, `q 12 hours`, `1 tab b.i.d.`, `q2wks`, `tous les 6 heures`, `toutes 8h`, `20h et 8h`, `3x1 cp`, `500-0-500`, `4cp/j`, `1+1+1`, `7j/7`, `alternate days`, `les lundis`, `mondays`. Read them only with a fixture line each.
- Dose readings left (low): `2.400.000 UI` and `1.000.000 UI` read as 2.4 and 1 instead of unknown; `10,000 mg` reads 10 (the rule covers one digit before the separator); `500 à 1 g` and `1,000 à 2 g` over-read (false alarm only).
- The condition list stays a list: a symptom not listed and with no opener ("q6h zzz") reads as its cadence, by the coordinator's rule that an unknown word is never a condition. With `pour`, `para`, `for`, `selon` before it, it is asked.

## Standing debt — round 34 (fix/r34-stay-orders)

Siblings of D1428 (a closed record edited) left open, each on `ClosedRecordWriteGuardTest` or named here. None is the reported stay.

- [ ] `ImmunizationServiceImpl#updateImmunization`: an entered-in-error dose can be edited back. `fix/r34-maternity-records` owns the file this round; the guard's allowlist names it.
- [ ] `PostpartumCareServiceImpl#recordObservation`: a closed care plan named by id still takes an observation. Same owner.
- [ ] `HighRiskPregnancyCarePlanServiceImpl#updatePlan` and its BP, medication, note and milestone writes on an inactive plan. The `active` flag on the same body is how a plan closes and reopens, so it needs a product rule first.
- [ ] `LabResultServiceImpl#signLabResult`: a second signature overwrites the first signer. It is also the clinician's acknowledgment, so a refusal needs the acknowledgment path checked. An amend before release withdraws the signature and nobody is told; the signer should be.
- [ ] `ObservationFhirWriteService#updateLabResult`: appends notes to a released result. Off by default (`FHIR_WRITE_ENABLED=false`).
- [ ] `ConsultationServiceImpl#reassign` from DECLINED and `ObgynReferralServiceImpl#addMessage` on COMPLETED: possibly intended (re-routing, a thread message); kept as they are until a coordinator decides.
- [ ] `DischargeSummaryServiceImpl#enrichSparseExistingSummaries` no longer writes a finalized summary, so one finalized before D744 keeps its gaps on the patient's page.
- [ ] A partly filled order's content stays editable (G13/G15): the drug can be renamed over the part already handed over. The rule has its own test; changing it is a pharmacy decision.
- [ ] D1432 data: the two QA orders cancelled after dispensing (14cd0c42, 52794b1a) stay CANCELLED on dev. No migration repairs them.
- [ ] D1435: a nursing task or handoff names no stay, so "of this stay" is read from the creation time. A real `admission_id` on both would end the inference.
- [ ] D1436: an order set saved before this round with a bare number and no unit previews normally and refuses its apply until an admin edits it. The editor leaves the unit optional; the server is the only check.
- [ ] D1435: a stay cancelled long after it opened closes outpatient work on the patient written in that window. `admitPatient` opens stays ACTIVE and same-day, so it needs a backdated or ADT-created stay; an `admission_id` on the rows ends it.
- [ ] `TreatmentPlanServiceImpl#update`: an ARCHIVED plan stays editable, because that form is the only way back from a mistaken archive. A real restore action would let it close.

## Standing debt — round 34 (fix/r34-reception-billing)
- [ ] D1429: the two booking writes that choose a minute without the desk keep today's behaviour and ask no overbooking reason: the check-out follow-up on a day with no published slot (first free half-hour from 08:00) and a referral's appointment (the referring clinician's time). No form can ask there, and a refusal would drop the follow-up. Decide whether either should stamp a system reason.
- [ ] D1429: a desk booking on a published free slot still does not mark the slot BOOKED (as today): the slot's own row stays OPEN and the overlap rule protects the time. Only `/slots/{id}/book` and the patient paths take the row.
- [ ] Announcements: a platform-wide one (no hospital) is readable by id from any hospital, but `GET /announcements` at a hospital lists only that hospital's, so nobody pinned to a hospital sees it in the list. Not changed: nothing leaks, and showing them is a product decision.
- [ ] D1445: the server's `FlowBoardDTO.walkIn` still lists a walk-in whose encounter is SCHEDULED; the portal draws those cards with the arrived ones. The field stays for API callers.
- [ ] D1300 known gap added by D1430: `PatientHospitalRegistrationRequestDTO.patientId` and `.hospitalName` are in `RequiredRequestIdGuardTest.CONDITIONALLY_REQUIRED`: the DTO now has a constraint, so bean validation runs before `validateRequest` names them. Create-only fields, and the same body edits: moving them needs an `OnCreate` group on that controller.

## Standing debt — round 34 (fix/r34-adult-paracetamol)

The "adult paracetamol" line under fix/r34-frequency-dose is answered: the user supplied the values on 2026-11-07, and `AdultParacetamolRule` carries them. Sources:
- US FDA guidance on acetaminophen, under "Acetaminophen Is in Many Products": 4,000 mg in 24 hours is the adult maximum, counting paracetamol/acetaminophen from all medicines combined.
- EFFERALGANSTIX 1000 mg, RCP sections 4.2 and 4.3 (Base de données publique des médicaments, France): 3 g/day usual dose from 50 kg; up to 4 g/day only on medical advice, without additional hepatotoxicity risk factors; 1 g per administration; at least 4 hours apart. Under 50 kg, chronic malnutrition or dehydration: 60 mg/kg/day or 3,000 mg/day, whichever is lower (45 kg gives 2,700 mg/day). Mild to moderate hepatocellular insufficiency, Gilbert syndrome or chronic alcoholism: 2,000 mg/day; chronic alcoholism at least 8 hours between doses. Severe hepatocellular insufficiency: contraindicated. When several apply, the lowest ceiling.

For the clinician list (proposed alert logic, pending sign-off):
- [ ] The severe-hepatocellular contraindication is `critical`: the order saves only with a recorded, audited reason (the existing override), not a hard stop. Every other card is an alert (`warning`, or `info` from 3 g to 4 g), and the order saves. Should the daily or single-dose card become a soft stop too? One constant, `AdultParacetamolRule.ALERT`.
- [ ] The ICD-10 mapping needs clinical validation, and a code may not establish current severity. The problem codes behind each group (`ParacetamolRisk`): malnutrition E40-E46 (ICD-10 does not say chronic, so any coded malnutrition counts); dehydration E86 without E86.1; Gilbert E80.4; chronic alcoholism F10.2; hepatocellular insufficiency K72, K70.4, K71.1, with its degree from the row's severity (SEVERE, LIFE_THREATENING contraindicate; none recorded takes 2,000 mg/day and says so).
- [ ] "Other liver risk factors" have no number: no rule, no card beyond the groups named in the text.
- [ ] Combination products (paracetamol + codeine, tramadol): not counted. The catalogue's strength ("500/30") has no label per ingredient, so their paracetamol content cannot be read. Needs a structured content field to count them.
- [ ] Brands: `DrugClassAllergy.BRAND_GENERICS` holds no paracetamol brand, so a free-text Efferalgan or Doliprane counts only when the catalogue item names it. Adding them changes the allergy resolution, so it was not done here; D1264 stays debt.
- [ ] Not detected, named in the text for the prescriber to judge: a condition typed only as free text (no code), coded in ICD-11 (no mapping supplied), recorded only in the social history (alcohol use is not a diagnosis), or at another hospital (problems and orders are read at the order's hospital, as every CDS rule does).
- [ ] CDS hooks send no frequency to the engine (`MedicationDraftExtractor` reads the dose only), so there the daily total counts one dose of the draft plus the other active orders. The paediatric rule has the same limit. The prescribing form, its edit and order sets send it. A hook also sends no edited-order id, so re-checking a saved order through a hook counts that order too. The portal's prescribing does not use these hooks.
- [ ] What counts as an active order, since nothing on an order says it is over: not stopped; not past the duration it states (English, French, Spanish); not ended with its stay; a one-off only for 24 hours; an order with no readable duration only for 7 days (the duplicate-order check's window), or while it is filed on an open stay. Past the window it is not counted and is named on the card as "may still be in use, not counted". The total counts prescribed orders, not actual use: a duration does not show the patient is still taking it, the window can undercount ongoing outpatient use, and an open stay does not prove a dose was given. Confirm or change the window.
- [ ] A bare number (`2`, `2000`) is read as neither mg nor tablets: no dose card. The form does not require a unit, so `2000` 3 fois par jour raises nothing here. Should the form require a unit?
- [ ] A combination is recognised by a separator or by naming a partner ingredient (`ParacetamolIdentity`: codeine, tramadol, caffeine, ibuprofen and the like). A brand of a combination is known only if the catalogue's generic name says so.
- [ ] A patient with no date of birth gets an information card saying no limit was judged, and the paediatric rule stays silent for them.
- [ ] `MedicationCourseStatus` reads durations only in English, so a course written "5 jours" never ends in the patient's medication list or the staff snapshot. `ParacetamolFactsReader` reads French and Spanish itself for now.
- [ ] `PharmacyRefillReminderScheduler.parseDurationDays` returns null for any text containing "an", such as "pendant 5 jours", so that course gets no refill reminder.
- [ ] A bare dosage number with no unit (`2000`) raises no paracetamol card, because the form does not require a unit.
- [ ] Orders and problems are read at the acting hospital only, so the paracetamol total is not "all active orders": the cards say "at this hospital; check other facilities". A patient's orders at another facility are not counted.
- [ ] Pre-existing: `PrescriptionServiceImpl.recordCdsOverride` does not store a CDS override reason when an allergy override already holds `overrideReason`, so a critical card's reason given beside an allergy override at creation is audited but not stored. The signature appends instead, so a contraindication's own reason is kept.
- [ ] The contraindication asks for a reason at the signature even when the order was created with one: nothing on the order says which card a stored reason answered. A column would allow asking once; clinician to confirm the double ask is acceptable.
- [ ] A child with a coded severe hepatocellular insufficiency gets the contraindication card beside the paediatric rule's cards. No adult limit applies to a child, and no paediatric limit changes. For clinician sign-off: RCP 4.3 is not age-limited, but the RCP cited is an adult product's.
- [ ] A typed combination that the catalogue resolves to a paracetamol-alone item (`Paracétamol + codéine` with one item naming it) is judged as paracetamol alone, because the link wins over reading the name.

## Standing debt — round 34 (fix/r34-maternity-records)

- [x] D1424 newborn values, supplied by the user: Royal Children's Hospital, "Acceptable ranges for physiological variables", Term row (last updated July 2023); NICE NG195 table 2; Canadian Paediatric Society statement (posted Nov 20, 2019, updated Mar 28, 2025). They live in `NewbornAlertRules`. Warnings and escalation only; the newborn form refuses a negative number, SpO2 above 100 %, a glucose value with no unit and a reversed pressure pair.
- [ ] D1424, for a clinician: the NICE NG195 table 2 numbers are only partly verified and wait for a check against the original. No preterm ranges are sourced: a preterm baby gets the term notice, which says it is a term range. SpO2 in the first minutes after birth needs a separate pathway and the source gives no window: the alert still fires and its wording says it does not apply to normal transition.
- [ ] D1447 legacy rows: a stored scheduled time that is free text shows blank in the `type="time"` input on edit and is re-sent unchanged; the list still shows it. Typing a real time replaces it. The past-date check compares with the server's day, as the imaging order's does, with no grace for a browser west of the server.
- [ ] D1427 siblings kept as records, not translated: billing line descriptions (`BedDaysChargeSource`, `ConsultationChargeSource`, `TransfusionChargeSource`, `EncounterCheckoutChargeListener`) and the labour notes that join a system sentence with typed text (`maternity.labor.unbookedPregnancyNote`, `labor.episode.recentDeliveryOverrideNote`) stay in the staff language for a reader in EN or ES. Each is a written record; `StoredAlertReaderLanguageGuardTest` lists them.
- [ ] D1425 legacy rows: a vaccination saved before this rule with an impossible value stays as it is until someone edits that value. No data correction was run.

## Standing debt — round 35 (fix/r35-clinical-lab)

- [ ] D1462, for the user: Dafalgan, Panadol and Paralgan are not in `DrugClassAllergy.BRAND_GENERICS`: nothing in the repository or the user's sources names them. Needed: a cited source for each (an RCP, or the catalogue item of the hospital). Until then the card says "could not be checked as paracetamol", and a catalogue item naming the brand already matches. Tylenol is in on the strength of the order-set form's own example (`order-set.service.ts`, `SYNONYMS_PLACEHOLDER`): remove it if that is not source enough.
- [ ] D1264: the Efferalgan half closes with D1462 (it now agrees with the Paracétamol item). Acetaminophen / acetaminofén on the Paracétamol item is still refused as a name mismatch, in the safe direction, waiting for the cited source.
- [ ] D1465, for the user: gravidity has no ceiling: no source in the repository gives one, so G99 P1 still saves. Needed: a sourced number, or a decision that none is wanted.
- [ ] D1465, for a clinician: living children above parity is refused unless the form states a previous multiple birth, because a twin birth counts once in P. The statement is a check of the request and is not stored; a stored field would need a migration and a product decision.
- [ ] D1477: a visit ended with a consultation or cancelled stays open to nursing writes (real late documentation, nurse visits, a booking mistake). Care notes are not gated at all, by design. A patient who left unseen and has an appointment but no check-in yet is refused until the check-in opens the visit.
- [ ] D1465, for a clinician: only a due date on or before the LMP is refused. How far it may stand from the LMP needs a sourced number; the ultrasound date is not compared at all.
- [ ] D1465: the labour admission's carried term, preterm and caesarean counts are not compared with a typed parity, so a woman in labour is never refused over old counts; the next edit of that record asks for them to be corrected.
- [ ] D1462, for the user: the "not on file" card informs on every free-text order no catalogue item or cited brand names, an INN such as amlodipine included, and such orders are named beside a paracetamol total. Narrowing it needs a list of INNs the repository does not hold.
- [ ] D1451 guard: `@HostListener` and `host: {}` bindings are not scanned; a hand hunt found none returning false.
- [ ] For the user: `MortalityComponent` has no route and no nav link in the portal, and never had one (`c4dd0f3c4`): the death register and its record dialog cannot be opened by anyone, though the API works. Found during D1451. Its boxes are fixed and proved in Karma; the route and who sees the link were left for a decision.

## Standing debt — round 35 (fix/r35-desk-billing-portal)

- D1466 sibling, apps: `refundDue` is on the web billing page, the patient's web billing page and the PDF; `patient-android-app` and `patient-ios-app` show the balance (0) and not the refund. They do not misbehave; the patient is not told there. App release needed.
- D1466: a real refund flow does not exist; the excess is stated as owed. Reversing the whole payment is the only ledger action today.
- D1476 sibling, decision needed: `AdmissionServiceImpl` opens a stay on a deactivated registration (an emergency admission must not be refused at the desk, so it needs a product decision like the walk-in's EMERGENCY exemption). `ConsultationServiceImpl:113` and `GeneralReferralServiceImpl:94` use the same registration check and were not judged to open a desk visit; re-check them with that decision.

- [ ] Round 35 frequency grammar, for a clinician: `SMC <n>` is asked once, not read as a single dose (coordinator accepted, PR 1065), since SMC is understood to be a 3-day course. If a clinician says each cycle row is one dose, it is one line in `FrequencyCadence.GRAMMAR`, the mirror and the fixture.
- [ ] Round 35 frequency grammar: meals (`avant les repas`), minutes (`toutes les 30 min`), `once`, `une fois`, and any duration after a schedule (`3 fois par jour pendant 5 jours`) are asked once. If the extra tick costs prescribers too much, each is a line to add, with its fixture and a clinician's reading.
- [ ] Round 35 frequency grammar, for a clinician (independent review): `bolus` reads as a single dose and ends the course after it, though it states a route. Bare `continu` / `en continu` reads as an infusion, with no next dose and no overdue. Each is one line to remove.
- [ ] Round 35 frequency grammar: clock lists read by their count, as built in round 34: `8 h et 12 h` and `8h, 14h, 20h` read every 12 h and every 8 h, so a dose at the second time asks a reason, and a limit on the interval judges that interval, not the real gap. Bare `4/4` still reads every 4 h and `12/12` could be a date: confirm with a clinician.

## Standing debt — round 36 (fix/r36-clinical-registration)

- **NOT clinically approved:** `DeathClassificationRules.PERINATAL_PERIOD_COMPLETED_DAYS` (WHO, seven completed days) awaits the obstetric/neonatal lead and the responsible coding authority. QA passing is not approval.
- D1490: `LATE_NEONATAL` keeps the enum's 7-28 days, or the type could not be used, yet it still counts in `perinatalDeaths`, which the WHO period does not include. It has no lower bound either. For the same sign-off.
- D1490: a stillbirth with no chart of its own has no way into the mortality register: the delivery record holds it (`LaborOutcome.STILLBIRTH`), and the register counts only `death_records`.
- D1488: inbound ADT (`MllpInboundAdtVisitProjectionServiceImpl`) can still create a stay or visit on a deceased patient: classified as a fact another system reports. Needs a product decision.
- D1488: the cascade cancels appointments after the day of death, at the recording hospital, so a later same-day visit and another hospital's visits stay live. Their new-care writes are refused, but they stay on the desk's list.
- D1488: the chart still offers actions the server now refuses for a deceased patient; the refusal is clean and localized.
- D1489: `appointment-detail.html:59` still offers check-in on a deactivated registration or a deceased patient (branch 3's file); the refusal is clean.
- D1489 class: the consent `try/catch` inside the check-in and pre-check-in transactions stays: both now refuse first, but any other failure of `TreatmentConsentService.record` would still mark the transaction rollback-only and answer 500.
- Dispute: an in-basket item filed by the sweep, with no tenant context, keeps the patient's name and loses its patient link (`InBasketServiceImpl.fileItem`). Reminder and recall sweeps still skip a deceased patient under dispute (`AppointmentRepository`, `PatientRecallRepository`). Entered in error's audit does not name the disputes it ended; their rows do.
- D1495: the refusal is on `hospitalId`, as booking's is, and that field is not on the reschedule form: it reads as a banner.

## Standing debt — round 36 (fix/r36-memory)

- **D1314, `UserProfileFetchGuardTest.NOT_YET`:** the repositories whose fetch of a User still costs one SELECT per row: lab results (`LabResultRepositoryEntityGraphTest` pins the exact graph, so change both), appointments, invoices, break-glass, treatment plans, treatments, staff lists, assignments, shifts and the like. Same one-line fix as the graphs of `PrescriptionRepository`, one file at a time; the guard's count falls with each.
- **D1314, the root cause stays:** `User.patientProfile` and `User.staffProfile` are forced EAGER by `@NotFound`. Making them truly lazy (a `@OneToMany` read as first-or-null, or bytecode enhancement) would end the class at once, but 13 main-code readers run outside a guaranteed session and a `LazyInitializationException` at login is the wrong trade for this wave.
- **D1314, `GET /patients?assignedTo=me` (`getPatientsForNurse`, the full read):** still one vitals read and one sharing read per registered patient, as measured in `WardLoadPostgresIT#nursePatients`. The ward's lists no longer use it. Batch it, or make the endpoint serve only the bed list.
- **D1314, an unsigned order's prescriber:** `awaitingPhysicianSignature` is two role queries per distinct prescriber on a page: bounded by the page, not by the table.
- **D1314, `HospitalAdminDashboardServiceImpl.buildStaffingMetrics`:** `staffAvailabilityRepository.findAll()` then a filter in memory, on every hospital's rows. Not measured.
- **D1314, `allRows` readers:** `PrescriptionService.list` still reads every page where a caller needs the whole of one visit, and for a status this build has no name for (the attention tab only). Both are bounded by what they read; neither is a search any more.

## Round 36 Lows left for later

From docs/qa/dev-qa-run-2026-11-07-round36.md (steps and likely code there). They do not block: D1493, D1496, D1497, D1498, D1499, D1500, D1501, D1502, D1503, D1504, D1506, D1509, D1510, D1511, D1513.

## Standing debt — clinical rules (fix/cr-perinatal)

CR-07 and CR-08 close the D1490 line above about `LATE_NEONATAL`: it left the perinatal figure and has a lower bound.

- **NOT clinically approved:** seven and 28 completed days, the 22-week start, and the 1-45 week range accepted on this record await the obstetric/neonatal lead and the responsible coding authority. The code comments name them.
- For the same approvers: a row with a fact missing stays in `perinatalDeaths` and is counted in `perinatalEligibilityUnknown`. Only a late neonatal death or a known gestation under 22 weeks leaves the figure. Rows from before V280 therefore stay counted, unconfirmed.
- A date-only record on a boundary (day 7 or day 28) keeps the clinician's selection and counts on it, as `DATE_ONLY_BOUNDARY`.
- An amendment can replace a stated gestation or birth time, but not clear it back to unknown: a blank field means "keep". The portal's amend form does not offer these fields at all.
- The date-only age compares a wall-clock date of birth with `diedAt` on the server's clock. They agree at UTC+0, where the hospitals are today. Further east, a death just after midnight reads a day younger.
- The record form still preselects `STILLBIRTH` when the box is ticked. The status and date checks now catch a wrong one only if a fact contradicts it.
- A delivery's `live_birth` defaults to true when its form leaves it out, and this record reads it as the birth status when the recorder states none. A single-infant delivery only.
- `delivery_records.birth_time_stated` is false for every delivery written before V280, so those births count from dates only, even where a time was typed.
- With no classification selected, a birth fact that cannot be true is not kept and nothing tells the caller. The portal never sends one, since it drops the facts when the box is unticked. A malformed value (text for a number, an unknown status) is still a 400 from JSON parsing, which the portal cannot send either.

## Standing debt — round 36 (fix/r36-order-review-hold)

- **Clinical approval, before prod:** the hold policy and the handling of treatment in progress are NOT clinically approved. Nor is the partner SMS wording `sms.partner.heldForReview`, or holding a finished order because a refill is left on it.
- **Lock order, Low:** a decision takes the hold row and then the order; a snapshot takes the order and then the hold row when it binds one. A decision racing a dispute can deadlock: PostgreSQL aborts one side, so it is safe but an error.
- **Row flags:** fixed, one question per screen by hospital (`findStandingAtHospital`). The earlier line here, which called them bounded by the page, was wrong: the MAR is unpaged across patients, and `WardLoadPostgresIT` measured 1,843 statements against its limit of 15. A single request's detail still asks once for itself.
- **Off shift:** the fallback for a held order's notice and the running-treatment item covers a clinician who is null or inactive. Off shift is not detected: `StaffShift` exists but nothing here reads it.
- **Partner recall on a legacy row:** the recall runs after commit in its own transaction, so a row failing `Prescription.validateContextIntegrity` cannot abort the death, but that partner is not told: logged, and the hold still refuses an accept.
- **Partner, after a reconfirmation:** a partner told not to dispense an accepted order is not told when a prescriber continues it. The order stays PARTNER_ACCEPTED until a no-show puts it back in the queue. A partner holding the paper can still hand it over: that is recorded and raised, not prevented. A printed prescription cannot be recalled at all.
- **Pathway on real persistence:** sign, dispense, MAR and transfusion are walked with mocked persistence; the real database covers the snapshot, the guard, reconfirmation, a stale version, the races and the outcomes. The cascade followed by the stay-ended filter is pinned by a mock order only. Round 37 walks it on a running system.
- **Guard reach:** `OrderReviewHoldGuardTest` checks the helper named in its table contains the call, not that the endpoint reaches that helper.
- **`DeathDispute.reason`, fix before prod:** stored in the clear, as the decision reason on a hold no longer is. Not a small change: the same text is in two audit descriptions (`DEATH_DISPUTED`, `DEATH_UPHELD`, with their portal patterns and AUDIT.DESC keys) and in the review item's body, so encrypting the column alone would leave it in the clear there. It needs the column to TEXT with the converter, the audit to a digest, and a decision on the item's body.
- **F12, a re-hold mid-issue:** `currentScreen` can re-hold a CONTINUED request during the issue or start that asked the guard before it. That one call proceeds, on the compatibility checks of the new screen; the next is refused. The ordinary path moves requests when the screen is recorded (`moveOpenRequestsOnto`), so this needs a screen the move missed.
- **F13, hard delete:** a super-admin's hard delete of an order leaves its HELD row with no order behind it: the list shows it with no label, and the row cannot be decided.
- **F10, recording a death can wait on the SMS provider:** `PrescriptionSmsDispatchServiceImpl#dispatch` holds the order's lock across `smsService.send`, and the snapshot waits on that lock. Not changed: sending after the lock needs the dispatch split in two transactions (decision saved and committed, send outside, then success or failure recorded in a second one), a compensation for a crash between them, and the one-live-offer rule re-proved without the lock. No bounded wait was added: in PostgreSQL a lock timeout aborts the transaction, so it would abort the death. The wait is bounded by the provider client's own timeouts (`app.ikoddi.connect-timeout-ms` 5 s, `read-timeout-ms` 15 s by default), once per order being dispatched.
- **"Expired":** the prescription model has no expired status. Lot and blood-unit expiry checks stay in place at use.

## Standing debt: clinical rules wave (fix/cr-paracetamol)

- **CR-02 class, reported and not changed:** other dose-limit findings still pass the signature. Paediatric warnings with no hold: stale weight, frequency unread, dose unread in mg, weight band unread, no limit on file. Adult warnings with no hold: a frequency that could not be read, another order counted at one dose or at its stated count. Awaiting a clinical decision.
- **CR-02, paths that reach SIGNED with no signature:** `RefillApprovalServiceImpl` (a refill of a signed order) and `StockOutRoutingServiceImpl` (partner no-show) return an order to SIGNED, and the rules are not run again. Neither starts from a draft, so neither skips the exception, but a refill does not see the doses given since.
- **CR-03, before the dose on the nurse-station table:** the eMAR shows the documented exposure at the bedside verification, before the dose. The Give prompt of the nurse-station table reads the ward list, which does not carry it (one read per paracetamol row of a ward): that nurse reads it in the answer, after the dose.
- **Paediatric limits:** the catalogue records no version and no age band for a limit, only the manual-review age, the source text and the status. A limit's route is its item's `route`. A separate limit per route would need a schema change and a pharmacy screen.
- **CR-02, the contraindication past its signature:** an edit of an order past its signature is refused only for a keyed dose finding. A contraindication on such an edit still passes with the create-time override and a reason, with no fresh signature. Not changed: the contraindication mechanism was to stay as it is.
- **Oral orders the check cannot read:** a dose or a frequency that cannot be read on an oral adult order is said on a card and does not hold the signature; CR-02 names only findings outside the limits. Awaiting a clinical decision.
- **Paediatric, other drugs with no limit on file:** keep the "verify weight-based dosing" warning and no review; only paracetamol goes to review. Awaiting a clinical decision.
- **Lone doctor, paediatric reviews with no urgent exception:** the review by age (under three months, or the item's own age, 12 months for morphine) and a child outside every weight band still need a pharmacist or a second physician, with no path for a doctor alone at night. Kept as they were; awaiting the neonatal/paediatric lead and the pharmacist. An order edited past its signature needs its review again before it is dispensed, even if it was signed as urgent.
- **A dose above a limit not approved or with no route:** keeps the critical stop at creation, as it was, and its cannot-assess review; it raises no decision at signing by itself. Whether the creation stop should stay under an unapproved limit is a clinical decision.
- **`GuardDriftRatchetTest`, `MortalityController.disputeDeath`:** failed on this branch in the targeted run; this PR does not change that controller. It was not run on a clean base. The coordinator reports it as one of the failures `fix/r36-order-review-hold` fixes.
- **Urgent dose exception, the item:** a reviewer who joins the hospital after the signature is not told; the order still shows the review as due. The in-basket item does not link to the order. An order discontinued by discharge or a death leaves its open items until someone acknowledges them: only a recorded review, a withdrawal and an edit of what is ordered close them.
- **CDS hooks:** a hook still sends no frequency (standing since round 34), so its daily total counts one dose.

## Standing debt — round 37 (fix/r37-clock-times)

- **D1514, parts of the day:** "matin midi soir", "matin et soir", "au coucher", "QHS", "every morning", "tous les soirs" and the like name no hour. They are still read as a count spread evenly from the first dose (every 8, 12 or 24 h), as round 34 decided after D1426 (nurses needed a reason for nearly every dose when they were asked). Giving them hours needs each hospital's administration times (none in the repo, never invented here); asking would bring D1426 back. Awaiting a clinical and coordinator decision. The posology "1-0-1" (D1291) is the same question.
- **D1514, the first dose of a times-of-day order:** it is due at the first stated time at or after the signature, never at the signature: "a 9 h" signed at 09:01 is first given the next morning, and the slot rule refuses it before 08:00 that day. An order that must start now needs a STAT dose beside it. Whether a first dose may be given at signing is a clinical decision.
- **D1514, the minimum gap after an off-time dose:** `MarDoseInterval` measures the gap from the stated time at or before the last dose plus the early window, not from that dose's own slot (it is not passed the rows). A dose given more than an hour early, or very late, is matched to a neighbouring stated time: the gap is still one of the stated gaps (each at least 4 h), and the MAR screen and the administer call agree. Passing the slot needs a signature change of `requireIntervalOrReason`.

## Standing debt — round 37 (fix/r37-exposure-and-stays)

- **D1516, deaths voided before this deploy:** their stays stay DECEASED (the brief forbids touching dev data; the coordinator owns the round-37 test patient). The chart banner already lists them, read off the DECEASED mark, while the patient has no live death. A one-off backfill (status CLOSED_IN_ERROR, discharge time = the record's creation) is the coordinator's call.
- **D1516, an HL7 A03 on a CLOSED_IN_ERROR stay** sets it DISCHARGED, as it did for DECEASED. A sender's discharge is its own fact; not changed.
- **D1516, orders of a CLOSED_IN_ERROR stay** end with it (`InpatientOrderEnd`) but are not withdrawn like a discharge's (`StayOrderDiscontinuation`); the death's holds stand (#1068).
- **D1516, the in-basket item has no click-through** for reference type `DEATH_ENTERED_IN_ERROR_CLOSURES`; it names the patient, and the chart shows the closures.
- **D1515 sibling, under-inclusion:** `CdsCheckServiceImpl` (dispense interaction check) and `MtmReviewServiceImpl` (polypharmacy) keep their own "active" lists (SIGNED, TRANSMITTED, PARTIALLY_FILLED, DISPENSED). They already exclude drafts, so D1515 is not there, but they miss other signed statuses (PENDING_STOCK, the partner ones, PENDING_CLARIFICATION, TRANSMISSION_FAILED, PRINTED_FOR_PATIENT). Moving them to `isInForce()` widens a pharmacy check: left for its own change.
- **D1516, a real death's stay** still has no discharge time (only the voided one gets it); setting it would change which orders end with the stay before `snapshotAtDeath`. Clinical decision.
- **#1096 leftovers (D1536 class):** about 60 refusals still hand `MessageUtil.resolve(…)`/`resolveOrRaw(…)` to a keyed exception (Inventory, StockTransaction, PatientPortal, UserService, `ClientSafeAccessDeniedException` sites; resolved twice, never a 500); `UserRoleHospitalAssignmentServiceImpl` builds English `DEFAULT_INVALID_UUID/BOOLEAN/DATE_MESSAGE + raw` into a `BusinessException`; Sonar S8786 regex smells in the test-only `MessageKeyScanner`.
- **#1096 review, referral field refusals:** `GeneralReferralServiceImpl.requireReferrerMayRefer` and `requirePhysicianAt` refuse request-selected providers with field-less `generalReferral.referringProvider.prescriber.required` and `generalReferral.receivingProvider.physician.required`. The R29 guard entries are known debt, not legitimate non-field state: attach the referring/receiving provider id fields and prove the referral form marks them, without changing clinical eligibility.


## Standing debt — D1525 (fix/d1525-review-followups)

- **D1525, legacy gestational age (Low):** V282 sets a legacy report's gestational age to NULL only while the whole template signature holds (12 or 20 weeks, no days, every text blank, no biometry, no heart rate, the flags at their defaults). A legacy row whose template age was kept while other fields were typed keeps that age; the stored data cannot tell it from a typed 12 or 20.
- **D1525, legacy category NORMAL (Low):** V282 keeps `finding_category` NORMAL on a legacy report (NOT NULL column, usually a deliberate choice), although the old form preselected NORMAL. Clinicians reading old reports should know it may be the old preselection.
- **D1525, reviewed legacy reports (Low):** V282 leaves reports already reviewed and signed (`report_reviewed_by_provider`) untouched, so a signed legacy report may still carry a default "present" (cardiac activity, movement, tone), "no anomalies" or "1 fetus". Their marker stays FALSE for the legacy display; the values stay as signed.
- **D1525, no fetus seen with NORMAL (clinical decision):** a count of 0 does NOT contradict NORMAL (a very early scan with a sac and no fetal pole can be normal). Only the logical contradictions are refused (0 with a heart rate, biometry, an estimated weight, cardiac activity or movement present).
- **D1525, per-report marker (Low):** `observations_stated` is per report, not per field. When one observation changes on a legacy report, the report becomes stated and its other cleared observations read "Not assessed" instead of "No answer (recorded before this was asked)" from then on.
- **D1525, signed legacy values equal to a default (Low):** on a reviewed legacy report, a value equal to an old default (flag TRUE, anomalies FALSE, one fetus) reads "No answer" even if the clinician typed it before signing. The original value stays in the database.
- **D1525, other readers of signed legacy defaults (Low):** only the ultrasound tab reads a signed legacy report's old defaults (flag TRUE, anomalies FALSE, one fetus) as "No answer". The timeline, the doctor record, exports and the apps show the stored signed values as they are. Reviewed legacy rows only: V282 cleared the unreviewed ones.
- **D1525, drop the V282 backup table (follow-up migration):** `clinical.ultrasound_report_legacy_backup` keeps the original values V282 cleared. Once the prod data has been checked after the sync, drop it in a later migration.
- **D1525, rows written during the rolling deploy (Low):** a row an older instance writes during the rolling deploy holds the old defaults with `observations_stated` FALSE. A summary-only edit through the new portal, which loads those defaults as not assessed, marks it stated and clears them. Confined to the seconds of the rolling deploy.
- **D1525, re-stating a default on such a row (Low):** on a row written during the rolling deploy, re-stating a value equal to the stored default is not recorded as stated (nothing differs). Confined to the seconds of the rolling deploy.
- **D1525, signed legacy reports notified (provisional, clinical decision):** a legacy report already reviewed before V282 is grandfathered: its patient can be notified even if it holds only old defaults (it is signed and can no longer be edited or re-reviewed). The empty-report check applies to review, and to notifying an unreviewed report. Coordinator decision, for a clinician to confirm.
- **D1525, nasal bone (clinical decision):** an absent nasal bone does NOT contradict NORMAL (an isolated absent or hypoplastic nasal bone occurs in euploid fetuses, more often in African-descent populations). Whether to warn, never block, is for a clinician.

## Standing debt — round 40 (fix/d1537-d1538-orders)

- **`SourceScan.methodBody` copies:** the shared helper landed with #1095 and the two new guards use it. These keep a private copy of the same "body of the method named X" scan and could move to it: `architecture/ClinicalDocumentAuthorGuardTest`, `ClosedRecordWriteGuardTest`, `DeceasedPatientCareGuardTest`, `EmptyClinicalWriteGuardTest`, `LabResultChartRound19GuardTest`, `MicroCultureOutcomeGuardTest`, `OrderReviewHoldGuardTest`, `R23BackendClassGuardsTest`, `controller/PrescriptionEditAndWithdrawalIT`, `controller/ReportControllerRecipientsQaTest`, `service/pharmacy/PharmacyPrintActionsGuardTest` (some take a signature or return the header too: check each before swapping).
- **D1538, labour, postpartum and newborn in an emergency:** their requests carry no emergency marker, so they keep the D46/D413 refusal of a man or a child. Whether they must never refuse (a woman in labour recorded as male by mistake) is a clinical decision.
- **D1537, drafts discarded before 2026-08-22:** V283 backfills `withdrawn_before_signing` only for withdrawn orders created after V118 reached production, with no signature, dispatch, dispense, fill, routing, transmission, administration or refill. A draft discarded before that date is not inferred from audit rows or anything else (decision of the review): it stays FALSE and can still show to the patient as a stopped medicine. Untested on real data; a clinician or the coordinator decides whether to clear them by hand.
- **D1538, ultrasound type OTHER:** "not covered by standard categories", so it need not be prenatal: the obstetric rule does not judge it. Whether some OTHER scans must be (a pelvic scan in pregnancy) is a clinical decision.
- **D1538, the emergency exemption:** an URGENT/STAT ultrasound order or an URGENT referral for a patient recorded male or a child is accepted, flagged (`obstetric_rule_skipped`) and audited (`OBSTETRIC_RULE_SKIPPED_EMERGENCY`). No screen lists the flagged orders yet; whether the exemption stays is a clinical decision.
- **D1537, one clinician-visible prescriptions helper:** six readers wrap `PrescriptionIssuance.withoutDiscardedProposals(NeverSentRule.prescriptionsReadableHere(...))` by hand (PatientServiceImpl x2, ChartReviewServiceImpl, MedicationHistoryServiceImpl, PatientMedicationServiceImpl, and the issued-only variants). One shared helper (rows, acting hospital) would make the pairing impossible to forget; `NeverSignedOrderReadersGuardTest` holds each today.
- **D1537, one closedStaysOf:** the portal list (`PatientMedicationServiceImpl.closedStaysOf`), the snapshot (`PatientSnapshotServiceImpl`) and FHIR (`MedicationRequestFhirMapper.closedStaysOf`, lean `AdmissionRepository.findClosedStayRows`) each read the patient's discharged stays; the first two still load every admission through its entity graph. One shared reader on the lean rows (their unit tests stub the old query, so it is its own change).
- **D1537, PARTNER_REJECTED in FHIR:** exported as on-hold, since it means "held for review" after a partner's refusal or a recall. Whether it should be stopped or cancelled instead is open; on-hold for now, with a comment in `MedicationRequestFhirMapper.statusOf`.
- **D1537, bulk export stays cache:** `FhirBulkExportRunner` caches the discharged stays in an `AtomicReference` with fully qualified names; a plain local (read before paging, only when the first page holds an order) with imports would read better.
- **D1537, FHIR statusOf on a null status:** `PrescriptionIssuance.wasIssued` reads a row with no status (before the workflow) as issued, while `MedicationRequestFhirMapper.statusOf` switches on the status and would throw on null; map it explicitly (unknown) and test it.
- **D1538, the clearing audit's wording:** `ObstetricRuleSkipRecorder.recordCleared` always says "ultrasound order"; word it by record kind (referral) when a referral edit path that clears the flag exists, with its portal text in EN/FR/ES.
- **D1538, general referrals to OBSTETRICS_GYNECOLOGY:** not judged (gynaecology can concern a girl). Clinical decision.
- **Policy 2, midwife labour admission, escalation:** no hook exists to notify the obstetric doctor or on-call when a midwife admits a woman in labour (`LaborServiceImpl` alerts the on-call team only for URGENT partograph alerts); add one under the hospital's obstetric protocol. The model also has no maternity department type (only `WardType.MATERNITY`, which an `Admission` does not reference), so the maternity scope is the LABOR_DELIVERY type plus obstetric eligibility. Register row (docs/qa/approvals-register.md is untracked, not in this PR): "Admission d'une femme en travail par une sage-femme | Responsable d'obstétrique | En attente d'approbation clinique (politique provisoire du 2026-11-09)".
- D1573 follow-up: /prescriptions switches to the by-patient read only when the search names the patient (name match, or one patient answering the term); an MRN or phone search with local rows is not switched.
- **D1554, salt words in a catalogue generic:** a cited brand now names an item only when the item's generic reads as exactly the brand's ingredients (`OrderedDrugIdentity.ingredientsOf`), so a generic written with a salt ("Amoxicilline trihydratée") contradicts Clamoxyl; teach `ingredientsOf` the salt words (trihydrate, potassium, sodium) if a hospital's catalogue uses them. Also: an item whose own brand name is a combination brand but whose generic lacks an ingredient is a catalogue error `namesCatalogItem` still trusts.
- **D1564, newborn vitals escalation chain:** an URGENT newborn finding on a nurse-station, triage or API vital set notifies the recorder and the responsible/visit physicians (`VitalSignJudgement`), but does not enter the on-call reminder chain the newborn assessment uses: `obstetric_alert_escalations.source_type` has a CHECK (V222) that needs a migration for a vitals source, plus an `ObstetricAlertCurrency` rule; a persistent heart rate is not read across earlier vital sets either, and a parent's home reading gets no patient-worded warning.
- **D1563/D1555, the partner after routing:** the re-check gates our routing (the routing screen and the SMS dispatch) but not the partner's own steps: an SMS ACCEPT / CONFIRM_DISPENSE reply (`PartnerExchangeService`) and the pharmacist's `partnerRespond` / `confirmPartnerDispense` record what the outside pharmacy did, so they are not refused. An allergy recorded after the routing is then never told to the partner; add a notice (prescriber and partner) when an allergy is recorded on a patient with an order SENT_TO_PARTNER / PARTNER_ACCEPTED.
- **D1555, the offline dispense queue:** a queued fill the server holds for an allergy stays failed in the replay; the replay should show the allergy hold (awaiting prescriber review, Policy 4) for it instead.
- **Policy 4, allergy conflict at the eMAR and the pharmacy, emergency path:** no approved emergency protocol exists, so an allergy conflict held for the prescriber's review has NO emergency bypass (a generic reason field never creates that authority); an emergency path needs an approved protocol (named approver) before it is built. Register row (docs/qa/approvals-register.md is untracked, not in this PR): "Conflit allergique à l'administration et à la délivrance : revue obligatoire par un prescripteur habilité (remplace le motif infirmier ou pharmacien provisoire de la PR #1108) | Responsable clinique et pharmacien | En attente d'approbation clinique (recommandation du 2026-11-10)".

## Standing debt — mortality disputes 403 (fix/mortality-disputes-403)

- **Signature revoke, pinned super-admin:** `DigitalSignatureServiceImpl` revoke admits `CallerIdentity.isGlobalSuperAdmin()` or a hospital admin of the signature's hospital, so a super-admin with that hospital selected is refused though `POST /signatures/{id}/revoke` admits SUPER_ADMIN. Not an admin review (it voids a clinician's signature), so left as it is; switch it to `CallerIdentity.isSuperAdminFor(signature hospital)` only if the user wants super-admins to revoke at a selected hospital.
- **Review list in global view:** `GET /mortality/disputes` still answers 400 `mortality.hospitalRequired` for a super-admin in global view (no hospital to read). The portal now asks only once a hospital is selected; a cross-hospital review list for global view would be a new feature.

## Standing debt — r44 labour cross-hospital, audit role (fix/r44-labour-crosshospital-audit-role)

- **D1632 sibling, record attribution (not audit):** `EncounterServiceImpl` (triage vitals recorder), `InvoiceItemServiceImpl.resolveAssignment`, `PatientInsuranceServiceImpl.resolveStaffAssignment`, `ChatMessageServiceImpl`, `DeliveryChargeService`, `EncounterCheckoutChargeListener`, `DepartmentServiceImpl` and `LabResultServiceImpl.resolveActorDisplay` still take `findFirstByUser_IdAndHospital_IdAndActiveTrue`: a multi-role user's record may name the other role's assignment. Move them to `ActingAssignments.resolve` where the role matters.
- **D1632, Keycloak sessions:** a Keycloak token carries every realm role of a multi-role user, so the acting role is the first in token order, not the one picked; the legacy JWT path carries the picked role only.
- **D1631 decision (clinical owners):** decided by the user on 2026-11-12 (provisional, pending clinical approval): A may take over B's labour by transfer; built in feat/labour-transfer (see below).
## Standing debt — r44 front desk and discharge (fix/r44-frontdesk-discharge)

- **D1590, patient profile:** `PatientProfileDTO` in `patient-portal.service.ts` declares `insuranceProvider`, `insuranceMemberId` and `insurancePlan`, which the backend profile never fills; the patient never sees the coverage recorded for them.
- **D1590, a patient with no assignment at the hospital:** the coverage is still recorded (patient-level, `GET /patient-insurances/patient/{id}`) but untagged, so the desk misses it; QA to confirm every portal patient holds a ROLE_PATIENT assignment where they book.
- **D1591, flow board and insurance-issues panel:** the pre-check-in chip is on the cockpit queue and in the check-in dialog only; the flow-board cards do not show it.
- **D1596, an admission discharged without a separate summary:** the stay summary is written at discharge when the stay has its INPATIENT encounter with a lead (`AdmissionStayEncounterService.recordStayDischargeSummary`); the QA case where the patient saw no text at all was not reproduced from the code, re-test on dev and check the stay had an encounter.

## Standing debt — r44 billing and panels (fix/r44-billing-panels)

- **D1611, insurance billing is a feature to plan:** no till creates a claim to the payer, so every till now refuses INSURANCE (`billing.payment.insuranceNotAPayment`). Real insurance billing needs: a claim created from the checkout or the invoice (payer, coverage, insurer share vs patient copay), a visit-invoice claim API (none exists), a create action on `/pharmacy/claims` (claims exist only through `POST /pharmacy/claims`), and the patient copay split at the till (a pharmacy payment must equal the whole charge today).
- **D1613, the patient's share after a claim:** the checkout now refuses a payment above the charge less the live claims (Rex on #1130), but it still takes only the whole charge, so a dispense with a claim cannot take the patient's copay at all. Belongs with the copay split above.
- **D1613, V288 skipped on an existing duplicate:** if an environment already holds two live claims for one dispense, V288 logs a warning and does not create `uq_pc_dispense_live`; reject the duplicates by hand, then create the index (a follow-up migration).
- **D1612, panel prose in English:** `PanelService` still stores the end reason "Superseded by reassignment" and throws raw English refusals ("Another empanelment change…", "The empanelment is already ended.", "An active hospital context is required."); move them to bundle keys.
- **D1612, admin and the panels page:** the admin keeps the overview and drilldown but cannot assign or end (E9 #67 decision D5); if hospitals want the admin to reassign a departed provider's patients, that is a change to D5 (`HospitalAdminOffOrdersTest`).

## Standing debt — announcement scope (fix/d1610-announcement-scope)

- **Recipient-less notification broadcast:** `NotificationWebSocketController.sendNotification` still pushes a notification with a blank recipient to `/topic/notifications`, which every hospital's clients receive; no caller sends one today (guarded by `NotificationFanOutScopeGuardTest`), so decide whether to drop the fallback or refuse a blank recipient.
- **Platform-wide announcement:** a super-admin in global view (no hospital) still posts an announcement that notifies the staff of every hospital; there is no organisation audience on `Announcement`, so a per-organisation announcement would need a column (D1617 audience gap).
- **Emergency broadcast:** `/topic/emergency-broadcast` (super-admin emergency banner) stays system-wide by design; confirm it should not be per hospital.

## Standing debt — insurance read scope and dialog text limits (fix/d1651-d1652)

- **D1651, shared-patient coverage:** a hospital now sees only its own insurance rows and legacy untagged ones; whether a treating hospital (RecordAccessPolicy treatment relationship) should also see another hospital's coverage, read-only, is a policy decision for the user.
- **D1651, eligibility history:** an eligibility check already recorded against another hospital's insurance row (before this fix) still shows that row on the check; no migration rewrites them.
- **D1670/D1671, checkout follow-up text (still open):** the typed instructions now fit (3000), but `CheckOutMapper.followUpWithSignedNote` still cuts the typed text plus the signed note's instructions and plan to 3000 on the discharge summary without a word.
- **D1670, checkout follow-up date:** an unparseable `followUpAppointment.preferredDate` silently becomes "two weeks out" (`checkoutFollowUpDueDate`); the dialog's date picker cannot send one, an API caller can.
- **D1672 sweep, emptied field kept:** clearing a field in an edit dialog is dropped behind a success where the portal omits blanks or the server skips nulls: problem-list onset date (`patient-chart.component.ts:818` / `PatientServiceImpl:1959`), hospital "no organization" (`hospital-list.ts:211` / `HospitalServiceImpl:244`), user phone (`user-list.ts:546` / `UserServiceImpl:1773`), MTM review follow-up date (`MtmReviewServiceImpl:162`), education resource duration (`EducationResourceMapper.updateEntityFromDTO`), ultrasound gestational age / scheduled date (`UltrasoundMapper.updateOrderFromRequest`).
- **D1672 sweep, problem-list edit:** a status or chronic change is refused because the dialog never sends the `changeReason` the server requires (a loud 400, not a silent drop).
- **D1672 sweep, opposite class (edit wipes data):** an edit dialog that does not send a field the server writes as null clears it: treatment plans (goals and the medication, lifestyle and referral plans, `TreatmentPlanMapper.applyRequest`), imaging orders (contrast, sedation, scheduling, `ImagingOrderMapper:82-102`), staff `endDate` (`StaffMapper:147`), organization description (`OrganizationMapper.updateEntity`).
- **D1672, @RejectsUnknownFields rollout:** only `AdmissionUpdateRequestDTO` refuses unknown properties by name; other update DTOs still skip them silently (Jackson default). Extending it needs each client's update body checked first.
- **D1672, admission update audit:** a corrected chief complaint (now saved) is not audited as a change, like the notes, acuity and room edits before it.

## Standing debt — labour transfer between hospitals (feat/labour-transfer)

- **Approvals register row** (docs/qa/approvals-register.md is untracked, not in this PR): "Transfert d'un travail en cours entre hôpitaux (avec ou sans transmission) | Responsable d'obstétrique | En attente d'approbation clinique (décision du 2026-11-12)".
- **Transfer requested by A, confirmed by B:** not built; only B (the episode's hospital) transfers with a handover, and A records an arrival without one.
- **Destination registration:** B may transfer only to a hospital where she is already registered (B cannot register her at A); otherwise A records the arrival without handover once she is registered there.
- **Handover read (user decision, 2026-11-12):** a transfer with a handover is B's handover of care, so A reads the transferred episode and its partograph read only even when the sharing rule does not let A read B (only that episode, each read recorded as a cross-hospital reach); an arrival without handover still follows the sharing rule.
- **B's partograph alerts after the transfer:** `ObstetricAlertCurrency` treats a non-active episode as resolved, so B's unacknowledged URGENT partograph alerts stop re-notifying once B's episode closes; A's team gets the transfer notice. Clinical owners to confirm.
- **Partograph entry racing a transfer:** `addEntry` now takes the patient lock, refreshes the episode and re-reads its status, so an entry racing a transfer is refused once the transfer commits; the race itself is proven by the service tests only, not yet by a PostgreSQL concurrency test.
- **V290 skipped on duplicates:** if an environment already holds two active labour episodes for one patient, V290 logs a warning and does not create `uq_labor_episode_patient_active`; close the duplicates, then create the index (a follow-up migration).
## Standing debt — lab trend units and free-text wrapping (fix/lab-trend-units-i18n)

- **Lab trend deltas across units:** the observations table still shows a delta only between two values recorded in the same unit; a delta between converted values (g/L after mg/dL) shows "—".
- **Molar-mass table:** only glucose (180.16 g/mol) is listed; any other analyte (creatinine, urea, cholesterol, bilirubin…) needs a sourced molar mass and a clinician's sign-off before mmol/L ↔ mg/dL is merged.
- **Free-text wrap guard:** `.free-text` is the class to add to any new free-text display; no gate yet finds a note interpolation outside a wrapping class.

## Standing debt — visit summary content (feat/visit-summary-content)

- **Per-value vital flags:** the summary marks the whole vital-sign set as flagged (VitalSignJudgement's clinicallySignificant); no per-value flag is stored, and marking single values needs a sourced range per value.
- **Staff visit-summary print:** the staff dialog has no print action (the patient portal's card prints through window.print); add one with a print stylesheet if the desk needs paper copies.
- **Cross-hospital sections:** medicines, history and vitals are read at the visit's hospital only (allergies follow the patient); showing a shared patient's other-hospital medicines needs the #1103 disclosure audit on this read.
- **Social history scope:** only tobacco, alcohol and occupation are shown; any other field needs a decision (sexual health, abuse and safety stay on the chart).
## Standing debt — unsigned-note workflow (feat/unsigned-note-workflow)

- **Provisional platform rule, not a clinical sign-off:** a visit closes without waiting for the doctor; at close each unsigned note goes to its author's in-basket ("Note à signer"), the visit summary (staff "Résumé de visite" and patient portal) reads "Non finalisé — en attente de signature du praticien" until every note is signed, the item becomes a reminder after 24 h, and the hospital admin sees notes unsigned for more than 72 h (`/unsigned-notes`). The 24 h and 72 h delays and the wording need a named clinical approver before prod.
- **Unsigned notes, mobile apps:** the native patient apps do not read `pendingSignature` yet, so they show the summary without the "not finalised" banner.
- **Unsigned notes, nursing notes:** only encounter notes (SOAP and the other templates) are followed; nursing notes carry their own signing and are not in the workflow.
- **Unsigned notes, a super-admin author:** a note written by a super-admin is filed in their in-basket, but the sign endpoint does not admit SUPER_ADMIN; decide whether such notes are signable or excluded.

## Standing debt — newborn registration from a delivery (feat/d1592-newborn-registration)

- **D1592, desk registration of a baby born today:** the reception form still refuses a birth date of today (`PatientIdentityRules.birthDateProblem`, "must be in the past"); only the delivery path accepts today. Decide whether the desk should too.
- **D1592, multiple births:** the delivery record carries one sex, weight and Apgar (the first baby's); twins after the first are registered with sex unknown. Per-infant birth facts need their own fields.
- **D1592, live birth of a multiple birth with a stillborn twin:** the record has one `liveBirth` flag for the whole delivery, so it cannot say "one live, one stillborn"; today every infant counted is registered.
- **D1592, delivery edit:** there is no edit path for a delivery record; when one is added, it must call `NewbornRegistrationService.registerLiveBorn` (the guard enforces it) so a lowered count is flagged for review, never deleted.
- **D1592, earlier births:** deliveries recorded before this change registered no baby; there is no backfill.

- **D1740 sweep (r47), raw lab grade outside the lab pages.** `PatientSnapshotServiceImpl.labResultFlag` (the chart's patient-snapshot drawer) copies the row's recorded `abnormalFlag` (and `abnormalDirection`), so a value graded HIGH only by the test definition's ranges reads "to review"/normal there; it should read `LabResultMapper.severityFlagOf` as `ChartReviewServiceImpl.gradedFlag` does.
- **D1740 sweep (r47), FHIR Observation.** `ObservationFhirMapper` sends a lab value with no `interpretation` and no `referenceRange`; a FHIR client (or a future patient app) gets an abnormal value unmarked. Map them from `LabResultMapper` / `PatientLabResultGrade`.

## Standing debt — r46 lows (fix/r46-lows)
- **D1714, stillbirths in the mortality register (decided 2026-11-13, feat/d1714-fetal-death-events):** one outcome per baby, a fetal-death event per stillborn baby (V293), the register's own stillbirth section with the WHO 28-week indicator, the perinatal figure and the ICD 22-week level, thresholds provisional in `StillbirthClassification`. Approvals register row (docs/qa/approvals-register.md is untracked, not in this PR): "Comptage des mortinaissances (événement de décès fœtal, seuils OMS 28 SA / périnatal / CIM 22 SA) | Responsable d'obstétrique et autorité de codage | En attente d'approbation".
- **D1714 follow-up, portal correction of a baby's outcome:** the API corrects one baby (`PUT /patients/{id}/labor/episodes/{id}/delivery/baby-outcome` with the birth order, outcome and reason; the event is superseded or created, audited); the delivery summary has no button for it yet.
- **D1714 follow-up, one threshold place:** the death record's own perinatal eligibility still reads `PerinatalDeathType.WHO_PERINATAL_MIN_GESTATION_WEEKS` (22, the same value as the ICD level); fold it into `StillbirthClassification` with the early-neonatal gestation rule once the approvers confirm it.
- **D1714 follow-up, declaring an event from the death form:** a stillbirth death record links to its fetal-death event automatically for a registered baby, or by `fetalDeathEventId` in the API; the portal's death form offers no event picker.
- **D1710 sibling, appointment e-mail times:** the confirmation, reschedule and status e-mails now write the day the patient's way, but the time is still `LocalTime.toString()` ("09:00 - 09:30"), 24-hour in English too.
- **#1136 sibling, a newborn's own patient SMS:** a baby's record carries the mother's phone, so any later patient SMS about the baby (a dispense, a reminder) goes to her number. Intended as the carer's channel, but never decided.
- **D1712 provisional rule:** an entry or birth before her arrival on a continued (transferred) episode is refused outright; the clinical owners may prefer "accept with a reason".
- **Born before arrival (QA r46 follow-up to D1712), needs clinical sign-off:** on an episode continued from another hospital, a birth earlier than the episode's start is accepted only when the delivery is marked "born before arrival" with a reason (stored, audited as LABOR_DELIVERY_BORN_BEFORE_ARRIVAL), never before the previous episode's start or last partograph entry. Provisional; the clinical owners must confirm the rule and its bounds.
- **Born before arrival after a FORMAL handover (Rex on #1140):** no arrival time is recorded on either transfer path, so after a handover (episode start = handover, before the journey) the declaration is offered, not required; requiring it would block every birth there. Recording a physical arrival time on the receiving episode would let the server require it; decide with the clinical owners.

## Standing debt — r48 (fix/r48)
- **Department edit API asymmetry (r48 observation):** `GET /departments/{id}` returns `translations` as plain names while `PUT` expects `{languageCode, name}` objects, so a GET-then-PUT round trip fails validation. Since r48 an omitted `translations` keeps them; the read shape should still match the write shape.
- **Department edit form, head of department:** the response carries the head's name, not an e-mail, so the portal form cannot show (or clear) the current head; since r48 an edit without a head keeps it. Show the current head in the select and let the admin clear it (send a blank e-mail).
- **Visit summary cards show the day only (D1760 sibling):** "Mes résumés" and the staff lists now come newest first, but a card shows "NOV. 13" with no time, so two same-day visits still look alike.
- **D1762 sweep, CHECK constraints on enum-like columns:** every single-column allowed-values CHECK on an enum column now allows every constant (EntitySchemaValidationIT.everyEnumColumnCheckAllowsEveryConstant, on Postgres); no other drift found. `obstetric_alert_escalations.source_type` is the only such CHECK on a String column, guarded by ObstetricAlertEscalationSourceTypeGuardTest. Multi-column or negated CHECKs are not read by the guard.

## Standing debt — lab result drawer (fix/lab-result-drawer)
- **Reference range approval status is not stored:** a range is a JSON value on its test definition with no approval field; "(default, pending local approval)" exists only inside the free-text `source`, which the drawer never parses. Add a per-range status (or a definition-version status the drawer can show) if the "En attente d'approbation locale" badge is wanted.
- **Analytical method is not recorded:** neither `LabTestDefinition` nor `LabResult` stores a method; the drawer shows the performing laboratory (outsourced orders) only. The analyser's HL7 sending application (`LabResult.sourceSendingApplication`) is stored but not in the DTO.
- **Self-release separation is not configurable (I7 question):** entering is open to LAB_SCIENTIST, LAB_TECHNICIAN, LAB_MANAGER, LAB_DIRECTOR, QUALITY_MANAGER, SUPER_ADMIN (and DOCTOR/NURSE/MIDWIFE on point-of-care tests); releasing to LAB_SCIENTIST, LAB_MANAGER, LAB_DIRECTOR, SUPER_ADMIN (`LabResultAuthority`). The author may release their own result after a confirmation, audited as LAB_RESULT_SELF_RELEASED; no setting forbids it. Pending the user's decision.

## Standing debt and proposals — imaging screens (fix/imaging-ui)
- **Proposal, image viewer link (DICOMweb):** open the study from the report through a DICOMweb/OHIF viewer (the report already carries `studyInstanceUid` and `pacsViewerUrl`, but no viewer is configured).
- **Proposal, comparison with prior studies:** list the patient's earlier studies of the same region and modality next to the report, so the reader can compare.
- **Proposal, technique, contrast and dose fields:** show and capture technique, contrast agent and radiation dose (`radiationDoseMgy`) as structured fields on the report drawer.
- **Proposal, acknowledgement by the ordering clinician:** let the ordering clinician mark a signed result as read (today only a critical finding is acknowledged).
- **Proposal, role separation:** separate who may order, interpret and sign an imaging study, so the reader and the signer are distinct roles where the hospital wants it.
- **Laterality "not recorded" (decision):** an order with no laterality cannot be told apart from one where laterality does not apply (thorax); the drawer now hides NOT_APPLICABLE and reads "Non renseignée" for a blank. Making the order form default a midline region to NOT_APPLICABLE needs a body-region vocabulary.
- **Numeric short dates elsewhere (D1575 class):** about 115 `date: 'short'` sites remain outside the imaging screens; the imaging guard (`scripts/lib/imaging-screens.test.mjs`) covers imaging only.
## Standing debt — lab requests UI (fix/lab-requests-ui)
- **Several tests in one order or a panel (D1618, no lab panels):** each lab order holds one test, so a CBC plus a glucose ordered together read as two unrelated rows; grouping them under one request (or a panel definition) is not built.
- **Specimen barcode printing:** the specimen label PDF (`GET /lab-specimens/{id}/label.pdf`) prints only a QR of `barcodeValue`; a linear barcode for analyser and reception scanners, and a scan-in that reads it back, are not built.
- **Duplicate lab orders are not flagged at ordering (LAB-000023 to 025):** the only check (`LabOrderServiceImpl`, `existsByPatient_IdAndLabTestDefinition_IdAndOrderDatetime`) refuses an exact same-timestamp repeat, and the portal sends no `orderDatetime` (the server stamps now), so it never fires; there is no CDS order-select rule for lab tests either. Add a non-blocking warning for the same patient and test still open (or ordered in the last N minutes), with the window set by the clinical owners.
- **Fasting status for "à jeun" tests:** no entity records whether a test needs fasting or whether the patient fasted (not on the test definition, the order or the specimen), so the drawer cannot show it. Needs a field on the definition (requires fasting) and on the specimen (fasted yes/no) first.
- **Diagnosis labels:** the drawer labels an order's diagnosis code only from the patient's own diagnosis recorded under that code at the ordering hospital; there is no ICD-10 catalogue to label any other code.
- **Lab orders list N+1:** the list now reads each row's ordering staff, its user and the patient's hospital registrations lazily; fetch-join them in `findHandledBy` if the list grows slow.
## Standing debt — AVS polish (feat/avs-polish)
- **Checkout preview has no print button:** the staff dialog and "Mes résumés" print the shared summary document (print-only.ts); the checkout dialog's preview shows the same document but cannot print it yet.
- **Follow-up booking found by day on a later read:** a checkout passes the booked appointment's id; a later read of the summary finds the patient's live appointment at the visit's hospital on the follow-up day booked after the checkout, since the appointment keeps no link to the visit. A source-encounter column would make it exact.

## Questions for the obstetric lead (r50, #1144 follow-ups)
- **D1802, stillborn to live correction vs a stillbirth death certificate:** should a correction of a baby from stillborn to live be refused, or only warned, while a death record still declares that baby's stillbirth, and which record wins in the register (decision needed; no code changed)?
- **Neonatal alerts on stillborn babies:** should the Apgar-critical "neonatal resuscitation" and preterm "neonatal team" URGENT alerts still fire, and escalate to the nurse, when every baby of the delivery is stillborn (decision needed; no code changed)?

## Standing debt — stillbirth certificate conflicts and neonatal alerts (feat/stillbirth-conflict-and-alerts)
- **D1802 and the neonatal alerts on stillborn babies:** decided 2026-11-14, provisional; see approvals register. "Sign of life" for the conflict check = an Apgar above 0, a heart rate or a respiratory rate recorded for that baby (provisional, for clinical sign-off).
- **A stillbirth certificate recorded AFTER the delivery says born alive:** the register marks it unresolved, but no reconciliation task is filed (only the correction path files one).
- **Portal has no outcome-correction screen:** the API returns `contradictedDeathCertificates` after a correction to born alive; no portal surface shows it yet.
- **Reminders of a neonatal alert that applies again after a correction are not resent** (no stale replay): the alert is back on the delivery record only; if the clinical lead wants a fresh notice for a baby re-recorded as born alive, that is a rule change.
## Standing debt — lab-order duplicate warning (fix/lab-order-duplicate-warning)
- **Provisional product default, not a clinical rule:** a new lab order warns when the same patient has an ACTIVE order (ORDERED, PENDING, COLLECTED, RECEIVED, IN_PROGRESS) of the same test (definition id or test code) at the same hospital placed in the last 24 h (`LabOrderDuplicateCheck.WINDOW`, `ACTIVE`). It warns, never blocks. Confirm the window and the status set with the lab and clinical owners; the portal text says "24 hours" too.
- **Acknowledgement lives on the audit trail, not a column:** "Order anyway" is recorded as `LAB_ORDER_DUPLICATE_PLACED` (acknowledged or not) on the order's audit trail; the order row has no flag, so a later GET does not show it was a duplicate. A `duplicate_acknowledged` / `duplicate_reference_order_id` pair on `lab.lab_orders` (a migration) would put it on the order itself, as imaging has.
- **Duplicate warning, other entry points:** an order set (`OrderSetItemDispatcher`) and a reflex order are checked and recorded server-side, but the order-set apply screen shows no warning before applying; an edit that changes the test is not re-checked.
- **Panels (D1618):** a panel and its member tests do not match each other; revisit when panels exist.
## Standing debt — imaging study workflow (fix/imaging-workflow-r51)
- ~~**RADIOLOGIST cannot list orders:**~~ fixed by QA D1841 (fix/radiologist-worklist-r53): `GET /imaging/orders` admits RADIOLOGIST (still scoped to the active hospital); `ImagingReadRoleGuardTest` keeps every imaging read open to the role. Who signs an order or a report is unchanged and stays with I7.
- **Status endpoint is wider than the portal:** `PUT /imaging/orders/{id}/status` lets any DOCTOR in scope start or complete any order, and allows DRAFT or PENDING_AUTHORIZATION → IN_PROGRESS and ORDERED → COMPLETED (skipping the start). The portal offers start on ORDERED/SCHEDULED and complete on IN_PROGRESS only; a server-side transition table is a follow-up.
- **Status write cannot clear a schedule field:** after D1822 an absent (null) scheduling field keeps its value, so the status endpoint cannot blank a schedule, location, note or pre-authorisation number; no client does today.
- **Order edit and report revision use the same preservation contract:** null or omitted non-form fields keep their stored values. This includes order safety/preparation flags, schedule, workflow notes and encounter, and report acquisition/source metadata (DICOM UIDs, PACS URL, times, dose and external identifiers). Explicit non-null values, including `false`, still apply; form-owned text fields still clear when blank. Clearing a non-form value needs a separately designed explicit API operation; no current portal input requests it. The report form owns accession number, comparison studies and contrast details and pre-fills them on revision.

## Standing debt — minor labour safeguarding (feat/minor-labour-safeguarding-r53, provisional rule 2026-11-14)
- **No hospital-level page for open safeguarding reviews:** `GET /safeguarding/reviews` lists a hospital's open reviews for the treating team and the hospital administrator, but the portal shows a review only on the patient's chart banner (and the in-basket tasks). A worklist page is a follow-up.
- **A recorded review is not shown on the chart:** the banner shows open reviews only; the recorded note, author and time are returned by the API but not displayed.
- **No escalation of a review left open:** the two URGENT tasks are filed once; reminders, an escalation recipient and any legal or external reporting await the obstetric and child-protection leads' approval.
- **HL7 ADT admissions carry no actor:** an interface configured to admit as LABOR_DELIVERY opens the review with no `raised_by_user_id`.

## Standing debt — r53 radiologist / notifications (fix/radiologist-worklist-r53)
- **I7 (user decision pending):** order signature (`POST /imaging/orders/{id}/signature`) stays SUPER_ADMIN/DOCTOR; D1841 widened reads only.
- **Imaging access, user decision 2026-11-14 (done in #1163):** SUPER_ADMIN / HOSPITAL_ADMIN / ADMIN read Imagerie (orders + released reports, own hospitals; super-admin all hospitals with a filter), never write; every imaging write is `ClinicalActor.holdsOwnRole` (a super-admin acts only through a clinical role they hold). Supersedes D5 for imaging reads.
- **Outside that matrix, to confirm with the user:** `POST /imaging/results/critical-escalation/run` still admits SUPER_ADMIN/HOSPITAL_ADMIN (operator trigger of the sweep); `GET /imaging/dicom/{uid}/instances` (pixel data) unchanged — SUPER_ADMIN only via its own entry, admins not added.
- **Super-admin « Tous les hôpitaux » results** are gathered per hospital (one GET per hospital); a combined report-list endpoint would replace the fan-out if hospitals grow.
- **Assignment DTOs still carry `GLOBAL` as `hospitalName`** (`resolveHospitalName`, used by the assignment list/detail DTOs): screens that show it should word a platform-wide assignment; mail and SMS no longer use it (D1840, `NotificationScopeCodeGuardTest`).
- **Patient activation SMS with no hospital** reads "at our hospital network" (bundle fallback); a patient assignment always has a hospital today.
- **Other SMS outcome callers (D1842):** only the activation SMS reports RECIPIENT_NOT_ALLOWED; prescription SMS dispatch and OTP sends still surface the allowlist refusal through their own paths.
## Standing debt — care team across hospitals (fix/care-team-multi-hospital-r53)
- **A patient's `X-Hospital-Id` for a hospital where they hold no PATIENT assignment answers 403 at the filter (D1850, B header):** registration at a second hospital does not give the account a PATIENT assignment there, so `ActingScopeResolver.withHeader` refuses it before any endpoint. `/me/patient/care-team` now ignores the header (it reads every registered hospital), so the header-less native apps and the portal see both doctors; widening the filter for patients is a tenancy decision, not done here.
- **iOS app shows one current doctor:** `CareTeamDTO.allMembers` (ClinicalModels.swift) takes `primaryCare` plus the non-current history, so a second hospital's current doctor is not listed; read the new `primaryCares` field. Android lists `primaryCareHistory` (which carries every current link) and is unaffected. The dashboard card (portal) also shows only `primaryCare`, the newest.
- **Entity unique constraint `(patient_id, hospital_id, is_current)` on `PatientPrimaryCare`:** it also allows only one ENDED link per patient and hospital; the database never got it (V1 has no such constraint), but H2 tests build it from the entity, and any migration that adds it would break a third reassignment. Should be a partial unique index `WHERE is_current`.
- **Imaging duplicate look-back cap (D1920, provisional product default):** the duplicate preview and the create/edit duplicate check now read at most 90 days (default 30 kept). Not a clinical rule; revisit with the radiology approvers if a longer window is wanted.
- **CDS hooks other chart reads (D1920 class, not changed):** the patient-view summary and the allergy check read allergies and problems patient-wide (`findByPatient_Id`), across hospitals, by design today; confirm that policy with the shared-patient rules.
## Standing debt — imaging r53 wave (fix/imaging-r53-wave)
- **"Order anyway" is not recorded on an imaging order (D1921):** the lab stores the acknowledged duplicates on the order (#1150); imaging has no column for it, so the portal only skips the after-save toast. Needs a migration (V297) if the acknowledgement must be audited.
- **An imaging order edit cannot clear its exam date (D1922):** `ImagingOrderMapper.updateEntityFromRequest` keeps the stored date when the request sends none; clearing a date needs an explicit "clear" signal on the API.
- **Pre-authorisation start rule has no STAT exemption (D1925):** a study whose pre-authorisation is required starts only once its number is recorded (on the order or in the start request); confirm with the radiology approvers whether an emergency (STAT) start may proceed without it.
- **Imaging status writes from integrations:** the transition table (`ImagingOrderTransitions`) guards `PUT /imaging/orders/{id}/status` only; a future HL7/DICOM status feed should go through it too.
- **Notes with addenda in the chart review (D1924 class, not changed):** encounter and nursing notes show the original note's preview; their addenda are separate and not counted on the card. Not the D1924 bug (the original is never hidden), but the card could say "n addenda".

## Standing debt — postpartum severe hypertension (feat/postpartum-severe-bp-alert-r53, D1890)
- **Vitals alert DTO name:** `NewbornVitalAlertDTO` now also carries the postpartum warning (`postpartumAlerts`); rename it to a neutral `VitalAlertDTO` (backend + portal `NewbornVitalAlert`) in a style-only PR.
- **Vitals-path warning has no reminder escalation:** the nurse-station/triage/API warning notifies the recorder and physicians once; only the postpartum observation path raises the obstetric escalation with reminders. Decide with the obstetric lead whether a vitals-path reading should escalate too.
- **Patient vitals API caller does not show the warning:** `PatientVitalSignResponseDTO.postpartumAlerts` is returned but no portal screen reads it yet (same as `newbornAlerts`).
## Standing debt — unsigned content in patient reads (fix/patient-portal-unsigned-note-r53)
- ~~**Immunizations entered in error reach the patient**~~ — fixed in fix/patient-facing-lows-r54 (removed and ENTERED_IN_ERROR doses filtered; guarded by PatientFacingUnfinishedContentGuardTest `VOIDED_RECORDS`).
- **Patient apps do not say "not finalised":** the server no longer sends an unsigned note to the apps; they show no assessment and do not read the new `notePendingSignature` flag yet (Android/iOS parity).
- **Treatment plans, ARCHIVED:** the patient now reads APPROVED plans only; an archived plan that had been approved is hidden too, because nothing on the row says it was approved (`signOffAt` is never written). Record the approval to show it again.
- **Voided lab result, clinician notifications:** the void withdraws the PATIENT's LAB_RESULT notifications only; the ordering clinician's correction or critical-value notifications about the voided result stay.
## Standing debt — imaging provisional rules 1 and 2, D1930 (feat/imaging-stat-preauth-override-reason)
- **Billing cannot record the pre-authorisation number itself:** the billing task tells them to obtain it; a doctor or radiologist records it in the Imagerie drawer (`PUT /imaging/orders/{id}/authorization`). A billing-side entry (from the in-basket task) needs a decision on billing's access to imaging orders.
- **No billing staff, no task:** a hospital with no `ROLE_BILLING_SPECIALIST` gets no follow-up task (the order flag stays visible); decide on a fallback recipient with the radiology lead (hospital admins are excluded by E9 #67).
- **Urgent start without pre-authorisation is not its own audit event:** the flag and the task are the trail; add an audit event if the CNAMU rule needs one.
- ~~**Patient read of imaging orders carries staff-only fields**~~ — fixed as D1960 in fix/patient-imaging-staff-notes (`PatientSafeView`, guarded by `PatientReachableStaffFieldGuardTest`).
- **Report status select offers kind changes the server refuses (D1930):** editing an addendum still lists PRELIMINARY/DRAFT; restrict the options to the report's kind in the portal.
## Standing debt — patient-facing lows r54 (fix/patient-facing-lows-r54)
- **D1912 backfill:** the r53/r54 "Nouveau résultat" notifications for orders voided before this fix stay; a one-off withdraw for LAB_RESULT notifications whose subject is a result of an ENTERED_IN_ERROR order would clear them (no migration taken).
- **Allergy summary of existing patients:** `patients.allergies` is recomputed on the next allergy write only; a patient whose summary already holds an allergy marked ENTERED_IN_ERROR keeps it until then (no data repair).
- **Staff immunization lists show removed doses:** `getImmunizationsByPatientId` / `ByVaccineCode` list `active=false` rows with no marker; show them as removed or filter them.
- **D1870, body-picked patients:** a create whose patient is picked in the body (lab order, nursing note, handoff, nurse task, recall, slot booking, high-risk plan, prenatal schedule) still answers a distinct "not registered here" 400; allowlisted in PatientNotHereIsNotFoundGuardTest. Decide whether these answer 404 too.
- **D1870, now-unused message keys:** `guarantor.patient.notRegistered`, `patient.photo.notRegistered`, `consent.patientNotRegistered`, `chartUpdate.patientNotRegistered`, `nurse.patient.notRegisteredHere` (the path-keyed uses) can be removed where no caller is left.

## Standing debt — severe blood pressure (feat/severe-bp-adult-and-pregnancy-r54)
- **Pregnancy card on the BPA panel is hospital-scoped:** `PregnancyHypertensionProtocolRule` reads the due date of this hospital's maternal history only; a woman known pregnant only through another hospital's history or an active labour gets the URGENT warning at vitals entry but no pregnancy card (the adult card stays silent for her, so the panel shows nothing). Read the scope from `SevereHypertension.scopeOf`.
- **Ticked organ-damage signs are not shown back:** they are stored on the vital set (V299) and drive the warning and the BPA card, but no read DTO or chart view shows which signs were ticked.
- **Organ-damage checklist on the patient apps:** the vitals API accepts `organDamageSymptoms`, but only the nurse station and triage offer the checklist; the Android/iOS apps and the patient's home readings do not (a home reading is judged, so it can warn, never URGENT).
- **Adult warning is not escalated on the postpartum observation:** after day 42 the observation carries a CAUTION recheck alert; it has no organ-damage checklist, so it never becomes URGENT there.
## Standing debt — D1960 patient-safe views (fix/patient-imaging-staff-notes)
- **Imaging report a patient reads is the latest version, not the conclusion with its addenda:** `GET /imaging/results/order/{id}` answers 404 to the patient when the newest version is unsigned even if an earlier one is released, and returns an addendum alone when it is the newest; serve the released conclusion and its addenda (`ImagingReportConclusion`) to the patient.
- **Imaging/procedure patient copy leaves out preparation fields:** `requiresNpo`, `specialInstructions`, `contrastRequired` (imaging) and `preProcedureInstructions` (procedure) are off the patient's copy by default; decide with a clinician which preparation fields the patient should see.
- **Billing free text to the patient:** `BillingInvoiceResponseDTO.notes`/`cancelReason`, `InvoiceAdjustmentResponseDTO.reason`/`reversalReason`, `PaymentTransactionResponseDTO.notes`/`reversalReason`, `PharmacyClaimResponseDTO.notes`, `PharmacyPaymentResponseDTO.notes`/`voidReason` reach `/me/patient/**`; decide which are staff-only (listed as open in `PatientReachableStaffFieldGuardTest`).
- **High-risk pregnancy care plan to the patient:** `coordinationNotes`, `riskNotes`, `overallNotes`, `escalationPlan` and the care-team member notes reach a PATIENT on `/high-risk-care-plans/**` (and a patient may add a care-team note); decide which are staff-only.
- **Prescription `notes` and `withdrawalReason` on the patient's copy:** kept on purpose (directions; D660 reason told to the patient); confirm with a pharmacist.
## Standing debt — death-family narratives encrypted (fix/encrypt-death-dispute-reason)
- **`PatientFamilyHistory.causeOfDeath` (and the entity's other free text) is plaintext at rest:** a relative's cause of death in the patient's family history is PHI narrative but outside the death-record family this PR covered; encrypt with `EncryptedStringConverter` + TEXT widening + a `PhiTextEncryptionBackfill` target after checking its repository queries.
- **ICD codes of a death (`immediate_cause_code`, `underlying_cause_code`) stay plaintext:** structured codes, not narrative, and the register/DHIS2 indicators may need to read them; revisit if the PHI inventory classes coded diagnoses as encrypt-at-rest.
- **A codebase-wide narrative-encryption guard:** `DeathNarrativeEncryptionGuardTest` scans the death family only; the same name-based scan over every `@Entity` would list the remaining plaintext narratives (expect many; needs an allowlist of queried columns first).

## Standing debt — recovery phone code (fix/recovery-phone-code-sms, D2000)
- **Prescription SMS dispatch over the mock:** `PrescriptionSmsDispatchServiceImpl.sendAndPersist` records a SENT transmission and the prescriber is told the pharmacy was reached when only `MockSmsServiceImpl` is configured. Refuse (or record NOT_SENT) when `deliversRealSms()` is false; allowlisted in `SmsRealTransportGuardTest`.
- **Pharmacy patient notices over the mock:** `PharmacyServiceSupport` (dispensed, ready, out of stock, refill and ready reminders) hands its text to the mock; `PharmacyRefillReminderScheduler` and `ReadyForCollectionReminderScheduler` then count those reminders as sent. Skip and count "not sent" without a real transport; allowlisted in `SmsRealTransportGuardTest`.
- **Partner pharmacy notices over the mock:** `SmsPartnerNotificationChannel.trySend` sends to the mock with no not-sent trace; allowlisted in `SmsRealTransportGuardTest`.
- **Send-code response literal:** `POST /auth/credentials/recovery/{id}/send-code` still answers the English literal "Verification code sent" (the portal shows its own translated toast); localize or drop the field.
- **Password reset by SMS has no email fallback when the provider refuses:** `PasswordResetServiceImpl.issueBySms` sends after commit; a refused send (Orange 401 on prod 2026-11-15) is now logged as NOT sent, but an account that also has an email gets nothing. The fallback needs a second token and mail inside the after-commit callback (not a one-line change); the caller's answer must stay identical (no account oracle).

## Standing debt — emergency O positive release authority (fix/emergency-o-positive-authority, V380)
- **Sign-off (médecin-chef + CNTS/CRTS biologist), six points the research report leaves open:** the age cut-off (50 default; 51 and 55 are used elsewhere), whether the requesting physician alone may authorise the high-risk row, boys in row 1 or row 2, the review deadlines and the antibody-screen timing (3 to 6 months here), whether the dépôt stocks O negative at all, and what Arrêté 2014-589/MS says. The rule set EMERGENCY_O_POSITIVE_AUTHORITY stays « provisoire » until then.
- **No hospital has a protocol after V380:** every O positive release is handled as high-risk until the laboratory director turns the protocol on (Banque de sang → « O positif en urgence »). Put it on the onboarding checklist, and tell the QA hospitals before the next round.
- **A patient the laboratory typed RhD positive keeps the tier of their sex and age** (a named physician for a woman of 30), as before this rule; only the exposure flag and the follow-up are skipped. Decide with a clinician whether a confirmed RhD positive group should leave by the plain issue.
- **A low-risk patient typed RhD negative gets no exposure flag** (the table flags the high-risk and antibody rows only); he will still form anti-D. Decide whether the flag should follow every RhD negative recipient.
- **The exposure flag on the patient apps and the printed transfusion record:** shown on the portal (chart blood-group line, blood bank, request detail), not on Android/iOS nor on a PDF.
- **Follow-up reminders:** the antibody screen window (3 to 6 months) is shown and closes when a screen is recorded inside it; nothing reminds the clinician when the window opens or passes. An overdue REVIEW is not escalated either (only the countersignature is).
- **An incompatible O positive bag has no « no physician reachable » path:** a serologically incompatible release keeps the rule of 2026-11-06 (a named doctor or laboratory director who is not the issuer), whatever the O positive tier. « Never blocks » therefore covers the plain issue and the O positive decision, not this path. Owner and clinician to decide whether an override is wanted; none was added.
- **Covering countersignature:** any physician of the hospital who did not issue the bag may countersign, not only the one named (who may be off shift); it is recorded and shown as a covering signature. Confirm with the médecin-chef, or restrict it to the named physician.
- **Laboratory director alone in the high-risk row:** accepted as the report says (« the biologist or laboratory director if reachable ») and recorded as the director's authority, not as a physician's order. Confirm with the clinician.
- **A screen recorded after the six-month window** closes the follow-up like one inside it; the dates are kept, late completion is not marked. The follow-up task leaves the in-basket once the decision and the information of the patient are recorded; the screen stays on the queue only.
- **Spanish server texts of this rule are the English ones** (refusals, in-basket items, the rule description): Spanish is not a launch language (go-live split 2026-11-26). The portal labels are in Spanish.
- **Per-row action eligibility:** the queue offers each action by role and the server refuses the rest with its reason (the issuer countersigning, a director on a known-antibody row); the server does not yet send who may act on each row.
- **The O positive queue reads every release of the hospital** before keeping what is still owed (review of #1346, P2): filter the open obligations in the repository, read the state of the bags in bulk, and page the « Toutes » view with its total (the list-caps guard refuses a fixed cap).
- **The audit of a protocol change, and of a release decision, is written after the commit and only logged when it fails**, as for the other hospital settings (imaging reporting, critical-result escalation): the row is the record, the audit line can be missing. A retryable audit obligation would close it for the whole class (review of #1346, P2).
- **The audit details of an O positive decision carry its tier code** (`riskTier`, `tierReason`, known antibody included) beside the ids: the audit contract says ids only. Move the classification to the protected decision row alone, or decide that the code is acceptable in the details (review of #1346).
- **`exposureShownAt` with no acting hospital** (an unscoped staff read through `PatientBloodGroupStatusService.withAntibodies`) still reads the flag at every hospital and skips the reach accounting: require an acting hospital for a staff read (review of #1346).
- **A review with no biologist at the hospital stays owed and is logged at ERROR at each sweep;** the clinicians get a copy. No in-basket path exists to the hospital administrators or the platform (E9 #67 keeps them out of clinical items): decide the channel for that escalation.
- **`docs/qa/regles-cliniques-provisoires.md` and `docs/qa/approvals-register.md`** (local, untracked) do not list the new rule set yet.
