# DHIS2 ADX export (P1 #11)

HMS can push aggregate figures to a DHIS2 instance using the IHE / HL7
ADX 1.0 XML payload posted at `/api/dataValueSets`: **vaccination
counts, consultations, deaths, stillbirths, deliveries and diagnoses**.
Per-hospital configuration; no global mapping. Totals only, never a
patient row.

## Scope

- What one export sends is **what its dataset maps**, nothing else: each
  active dataElement mapping of the dataset, for the export's period
  type, selects one figure. A figure without a mapping is not computed
  and not sent, and the Exports tab names it as not sent before the
  export is started.
- Vaccinations: CVX-coded counts from `clinical.patient_immunization`
  where `status='COMPLETED'` and `active=true`.
- Indicators: see [Indicators](#indicators) below.
- Trigger: manual via `/admin/integrations/dhis2`. The cron scheduler
  (`DhisAdxScheduler`) is **off by default**. Set
  `dhis2.export.scheduler.enabled=true` and a cron expression to
  enable the monthly auto-push.
- Authoritative wire format: lower-case DHIS2 period tokens (e.g.
  `202604` for monthly, `2026W17` for weekly, `2026` for yearly).

## Indicators

A mapping names what it sends with a (system, code) pair. The Mappings
tab offers them as a list ("What is sent"); the pairs stored are:

| What is sent | `hms_concept_system` | `hms_concept_code` |
|---|---|---|
| Vaccinations | `http://hl7.org/fhir/sid/cvx` | the CVX code |
| Consultations | `urn:e-keneya:dhis2:indicator` | `CONSULTATIONS` |
| Deaths | `urn:e-keneya:dhis2:indicator` | `DEATHS` |
| Stillbirths | `urn:e-keneya:dhis2:indicator` | `STILLBIRTHS` |
| Deliveries | `urn:e-keneya:dhis2:indicator` | `DELIVERIES` |
| Disease under surveillance | `urn:e-keneya:dhis2:surveillance-disease` | the disease key (`MALARIA`, `CHOLERA`, ...) |
| Diagnosis | `http://hl7.org/fhir/sid/icd-10` | the ICD-10 code |

### What each figure counts

No figure is counted by the export itself: each is read from the code
behind the screen that shows it, so an exported total equals the one on
screen for the same hospital and period. The period is the DHIS2 period
of the export (month, ISO week or year), from its first instant to the
first instant after it.

| Figure | Counts | Same figure as |
|---|---|---|
| Consultations | Encounters dated (`encounterDate`) in the period, except a prescription's anchor encounter, `SCHEDULED` (not arrived), `CANCELLED` and `LEFT_WITHOUT_BEING_SEEN`. A visit still open counts. | "Visits per hospital" chart (surveillance page) — `VisitVolumeAnalyticsService.receivedVisitsAt` |
| Deaths | Death records of the period, by date of death, that are not stillbirths. A record entered in error is not counted; a disputed death stays counted until its outcome. | "Deaths" card of the mortality register and the monthly deaths chart — `MortalityService.deathTotalsAt` |
| Stillbirths | Fetal-death events of the period plus stillbirth death records no live event holds, each counted once, whatever the gestation. | "Stillbirths recorded" card of the mortality register and the monthly chart — same call |
| Deliveries | Delivery records whose time of birth is in the period: one per birth episode, so twins count once; a stillbirth delivery and a birth before arrival recorded by the hospital are included. | (no screen figure yet; defined here) — `DeliveryRecordRepository` |
| Disease under surveillance | Diagnoses recorded (`createdAt`) in the period with any ICD-10 code of the listed disease, entered-in-error rows left out. | The disease's row on the surveillance page — `MorbidityAnalyticsService.diagnosisTotalsAt` |
| Diagnosis | Diagnoses recorded in the period with exactly that ICD-10 code (case and the dot are ignored: `J18.9` = `j189`). Not a category: `J18` does not count `J18.9`. | The code's row on the surveillance page — same call |

Rules that follow from this:

- **A code of a listed disease cannot be mapped on its own.** `B50.9` is
  counted under `MALARIA` on the surveillance page and has no row of its
  own, so the mapping is refused with that reason; map the disease.
- **A free-text diagnosis (no code) is never sent**: nothing can name it.
- **A mapped figure with nothing recorded is sent as `0`**, so a figure
  corrected down to nothing is corrected in DHIS2 too. A DHIS2 data
  element that does not store zeros may report the value as ignored
  (the run is then `PARTIAL`). Vaccination codes keep their earlier
  behaviour: a code with no dose in the period is not sent.
- **Mappings that share a dataElement (and categoryOptionCombo) are
  summed into one value**: several ICD-10 codes can feed one DHIS2
  "diagnosis group" element.
- **A diagnosis code must be an ICD-10 code and is stored in one
  spelling** (upper case, dot after the third character): `e119` is
  saved as `E11.9`. Anything that is not shaped like an ICD-10 code is
  refused when saved.
- **A figure is mapped once per dataset.** A second mapping of the same
  figure in the same dataset is refused, whatever its spelling, so
  `E11.9` and `E119` cannot both feed an export. Should two equivalent
  rows exist anyway (written before this rule), the export counts the
  figure once per dataElement and counts the extra row in
  `skipped_count`. A stored diagnosis row whose code is not ICD-10
  (saved before the check) is likewise left out and counted as skipped,
  never sent as `0`.
- A mapping that names nothing e-Keneya counts (an unknown indicator or
  disease name) is refused when saved; one that exists anyway is left
  out of the export and counted in `skipped_count`.
- Unmapped indicators do **not** count in `skipped_count`: they are
  opted into one mapping at a time. `skipped_count` still counts
  vaccine codes that had doses but no mapping.

## Data model

| Table | Purpose |
|---|---|
| `integration.dhis2_facility_config` | Per-hospital DHIS2 endpoint + auth pointer |
| `integration.dhis2_dataelement_mapping` | HMS code (CVX/LOINC/...) → DHIS2 dataElement UID |
| `integration.dhis2_export_run` | One row per triggered export |
| `integration.dhis2_export_outbox` | One row per data value sent (idempotency by UNIQUE(run, period, orgUnit, dataElement, COC)) |
| `hospital.hospitals.dhis2_org_unit_uid` | DHIS2 org-unit UID bound to the HMS facility |

## Auth secrets — environment variables only

The DHIS2 password / personal access token is **never persisted**.
`integration.dhis2_facility_config.auth_secret_env_var` stores the
*name* of the environment variable, and `DhisHttpClient` resolves it at
call time via `System.getenv(...)`.

Convention for env-var names:

```
DHIS2_FACILITY_<HOSPITAL_CODE>_TOKEN     (PAT mode)
DHIS2_FACILITY_<HOSPITAL_CODE>_BASIC     (BASIC mode, value = user:pass)
```

CHECK constraint on the column rejects anything that isn't
`^[A-Z][A-Z0-9_]*$` so a misconfigured operator can't paste a raw
secret into the database.

## Railway operator runbook

1. Configure the DHIS2 endpoint in the admin UI:
   `https://dev.e-keneya.com/admin/integrations/dhis2` (prod: `https://e-keneya.com/admin/integrations/dhis2`) →
   **Facility config** tab. Fill `baseUrl`, `authMode`, `authSecretEnvVar`,
   `defaultPeriodType`, `defaultDatasetUid`. Save.
2. On Railway, set the env var named in `authSecretEnvVar` on
   `hms-backend-<env>`. Trigger a redeploy so the secret is in the
   process environment.
3. Bind the hospital to its DHIS2 organisation-unit UID, on the same
   **Facility config** form (field "DHIS2 organisation unit UID"). It is
   stored on `hospital.hospitals.dhis2_org_unit_uid` and saved with the
   form; nothing else in the portal sets it. Without it an export is
   refused with that reason, and the Exports tab says so beforehand.
   - Saving the form with the field empty **keeps** the hospital's
     organisation unit (also when a client leaves `dhis2OrgUnitUid` out
     of the request). Removing it is an explicit action: the portal asks
     for confirmation when a shown UID is emptied, and the request then
     carries `clearDhis2OrgUnit: true`. That flag together with a UID is
     refused.
   - One organisation unit belongs to one hospital: a UID another
     hospital already holds is refused on the field. Migration V813 adds
     the matching unique index (non-null values only). If two hospitals
     already share a UID when it runs, it does not fail the deploy: it
     leaves the index out and logs a notice; fix the duplicate, then
     create `uq_hospitals_dhis2_org_unit_uid` by hand. The save-time
     check applies either way.
   - While two hospitals hold the same UID, **every export of either is
     refused** (manual: the reason is shown; scheduled: logged, no run
     sent), because each would replace the other's totals in DHIS2.
4. Author dataElement mappings on the **Mappings** tab: choose what is
   sent (vaccinations, consultations, deaths, stillbirths, deliveries, a
   disease under surveillance, a diagnosis) and the DHIS2 dataElement
   that receives it. Repeat per dataset.
5. Verify with a manual trigger (**Exports** tab → Trigger). Before the
   trigger, the tab lists what the chosen dataset sends and what it does
   not send for want of a mapping. The status pill shows `SUCCESS`,
   `PARTIAL`, or `FAILED`; the result column says in words what is
   known (a run with no reply from DHIS2 is "delivery not confirmed",
   never "not sent"). Failures land in the row's `errorMessage` and in
   the per-value `dhis2_export_outbox.last_error`.
6. (Optional) flip the scheduler on:
   ```
   dhis2.export.scheduler.enabled=true
   dhis2.export.scheduler.cron=0 0 2 1 * *   # 02:00 UTC, day 1 of each month
   dhis2.export.scheduler.zone=UTC
   ```

## Privacy / PHI contract

ADX export is **aggregate-only**. Hard rules:

- `AggregatedDataValue` carries exactly four fields: `orgUnitUid`,
  `dataElementUid`, `categoryOptionComboUid`, `value`. No patient UUID,
  no MRN, no name.
- A regression test (`DhisAdxXmlWriterTest#noPatientIdentifierLeaksThroughXmlWriter`)
  asserts the rendered XML contains no UUID-shaped substring.
- The indicators are counts per hospital and period with no
  disaggregation (no age band, no sex): a value is a DHIS2 identifier
  triple and a number. `DhisAdxIndicatorAggregationTest` checks it.
- A diagnosis total is sent only for a code the hospital's administrator
  chose to map. No small-number suppression is applied: a mapped code
  with one case is sent as `1`, as it is shown on the surveillance page
  to the same administrator. Before mapping a sensitive diagnosis
  (mental health, HIV status, substance use, genetics) for a small
  facility, weigh the re-identification risk: k-anonymity thresholds
  are not designed yet.
- Hospital scope and roles are unchanged: `ROLE_HOSPITAL_ADMIN` and
  `ROLE_SUPER_ADMIN`, each call checked against the hospital it names;
  every figure is read for the export's hospital only.

## Idempotency

Every outbox row is keyed on
`(run_id, period_iso, org_unit_uid, dataelement_uid, COALESCE(category_option_combo_uid,'__DEFAULT_COC__'))`
via the `uq_dhis2_outbox_value` UNIQUE INDEX (V68). The COALESCE is
required because Postgres treats NULLs as distinct in plain UNIQUE
constraints, which would otherwise let two outbox rows for the same
"default-COC" data value coexist inside one run.
A retry for the same period+orgUnit+dataElement+COC will fail this
UNIQUE INDEX inside the same run, so replays are safe at the SQL
boundary. DHIS2 itself accepts repeated POSTs — the import summary
will show high `imported` counts on first call and high `ignored`
counts on subsequent calls (the orchestrator persists this on
`dhis2_export_run` as `PARTIAL`).

## Observability

- `dhis2_export_run.http_status` and `error_message` capture the last
  outcome.
- `dhis2_export_run.skipped_count` reflects vaccine codes that had
  doses but no mapping in the dataset, plus mappings that name nothing
  e-Keneya counts; surface this in operator dashboards to drive
  mapping-table maintenance.
- All push attempts log at INFO with the hospital id, period, and run
  id; per-attempt outcomes log at INFO; non-retryable rejections log
  at WARN.

## Mapping seed example (Burkina Faso EPI)

```sql
INSERT INTO integration.dhis2_dataelement_mapping
  (id, hospital_id, hms_concept_system, hms_concept_code,
   dhis2_dataelement_uid, period_type, dataset_uid, is_active,
   created_at, updated_at)
VALUES
  (gen_random_uuid(), :hid, 'http://hl7.org/fhir/sid/cvx', '49',
   'BCG00000001', 'MONTHLY', 'EPI00DSDEF1', TRUE, NOW(), NOW()),
  (gen_random_uuid(), :hid, 'http://hl7.org/fhir/sid/cvx', '03',
   'OPV00000001', 'MONTHLY', 'EPI00DSDEF1', TRUE, NOW(), NOW());
```

(Use real DHIS2 UIDs from the destination instance — these are
illustrative.)

## Mapping seed example (indicators)

```sql
INSERT INTO integration.dhis2_dataelement_mapping
  (id, hospital_id, hms_concept_system, hms_concept_code,
   dhis2_dataelement_uid, period_type, dataset_uid, is_active,
   created_at, updated_at)
VALUES
  (gen_random_uuid(), :hid, 'urn:e-keneya:dhis2:indicator', 'CONSULTATIONS',
   'CONS0000001', 'MONTHLY', 'SNIS00DSDEF', TRUE, NOW(), NOW()),
  (gen_random_uuid(), :hid, 'urn:e-keneya:dhis2:indicator', 'DEATHS',
   'DTHS0000001', 'MONTHLY', 'SNIS00DSDEF', TRUE, NOW(), NOW()),
  (gen_random_uuid(), :hid, 'urn:e-keneya:dhis2:surveillance-disease', 'MALARIA',
   'PALU0000001', 'MONTHLY', 'SNIS00DSDEF', TRUE, NOW(), NOW()),
  (gen_random_uuid(), :hid, 'http://hl7.org/fhir/sid/icd-10', 'J18.9',
   'PNEU0000001', 'MONTHLY', 'SNIS00DSDEF', TRUE, NOW(), NOW());
```

(Illustrative UIDs again. The Mappings tab does the same without SQL.)
