---
name: phi-encryption-audit
description: Use when adding new String columns that could carry PHI (names, addresses, phones, emails, MRNs, national IDs, clinical narratives), when wiring write actions that need audit emission, or when extending AuditEventType. Triggers on changes touching EncryptedStringConverter, AuditEventLog, AuditEventType, or Splunk HEC config.
---

# PHI encryption + audit emission

These two concerns travel together: a clinical write either lands PHI
(encrypt) or is observable (audit). Both must be wired correctly or the
HIPAA-equivalent posture (roadmap row 38) regresses.

## Field-level PHI encryption

`EncryptedStringConverter` is an AES-256-GCM JPA `AttributeConverter`
with per-row random IVs, under a versioned key ring. Wire formats:
`gcm2:<keyId>:<Base64(iv || ciphertext+tag)>` (encrypted with the ring key
of that id) and `gcm1:<Base64(iv || ciphertext+tag)>` (from before key
ids; read with the `legacy` key, and still written while that key is the
active one). Writes use the active key; reads pick the key by id.

### When to apply

Apply `@Convert(converter = EncryptedStringConverter.class)` to any new
`String` column carrying a §164.514(b)(2)(i) identifier or a clinical
narrative. **Today's coverage is narrow**:

- `Patient.address`, `address_line1`, `address_line2`,
  `emergency_contact_name`, `emergency_contact_phone`,
  `emergency_contact_relationship`, `allergies`,
  `medical_history_summary`, `care_team_notes`, `chronic_conditions`
- `Prescription` narrative columns (sig / notes / instructions)
- `Dispense` narrative column
- `EmpiMergeEvent.notes` (HL7 A40 provenance carries both MRNs)
- `IntegrationMessageEvent.payload` (raw HL7 of unparseable messages)

**Adding the converter to a column that already has rows encrypts future
writes only**: the converter returns non-`gcm1:` values verbatim, so legacy
rows stay plaintext until rewritten. Add the column to
`PhiTextEncryptionBackfill` (paged, idempotent, conditional UPDATE, runs at
startup) in the same change, and first check that nothing compares the column
in SQL/JPQL (`=`, `LIKE`, a CHECK) - ciphertext matches nothing.

Plaintext today and on the P0 remediation backlog (row 38):
**Patient names, DOB, phone, email, city/state/zip, MRN aliases,
insurance policy/group numbers, national IDs**. When you touch one of
these columns, prefer to fix the encryption gap in the same PR (or open
a follow-on referencing the gap doc).

### Rules

- **Never** `@Converter(autoApply = true)` — that would silently
  encrypt every `String` column.
- The converter is `String → String`. It **cannot** apply to
  `LocalDate` / `LocalDateTime` / `UUID` / `Integer` columns. For
  dates, the threat-model decision is row-level + RBAC, not at-rest
  encryption.
- `null` ↔ `null`, blank ↔ blank — never encrypted. Empty PHI columns
  stay readable in DB tooling.
- On read, values **without** a `gcm1:` or `gcm2:` prefix pass through verbatim.
  This is the rolling-migration path — legacy plaintext rows coexist
  with freshly-encrypted writes.

### Key management

`app.encryption.key` is Base64-encoded 32 bytes, env-driven via
`APP_ENCRYPTION_KEY`. **No default in production** — the app fails
fast at startup if the env var is missing. Local dev runs with an
empty key (converter loaded but inactive).

`APP_ENCRYPTION_KEYS` (`id:base64,…`) and `APP_ENCRYPTION_ACTIVE_KEY_ID`
add further keys and choose the active one; unset, the key above is the
only key. Rotation procedure: `docs/runbooks/key-rotation.md` (the BAA
§4.4 12-month cycle). The crypto-shred procedure is still pending.

Rules that keep rotation working:

- Encrypt and decrypt only through `EncryptedStringConverter` (or the
  `TotpSecretEncryptor` for TOTP). Never build a `Cipher` from a
  configured key, never call `EncryptionKeyHolder.getKey()` to encrypt,
  never test for ciphertext with a prefix literal of your own.
  `EncryptionCallSiteGuardTest` enforces this.
- An entity field with the converter is picked up by the re-encryption
  job on its own (`EncryptedColumnRegistry` reads the mappings). A column
  written by SQL only, with no entity, must be added to
  `EncryptedColumnRegistry.SQL_ONLY`.
- A backfill that selects plaintext by prefix must exclude both
  `gcm1:%` and `gcm2:%`.

### MFA TOTP secret

Separate encryption: `UserMfaEnrollment.totp_secret` uses
`TotpSecretEncryptor` (not `EncryptedStringConverter`). Different
key ring (`TOTP_ENCRYPTION_KEY`, `TOTP_ENCRYPTION_KEYS`,
`TOTP_ENCRYPTION_ACTIVE_KEY_ID`; formats `ENC:` and `ENC2:<keyId>:`),
different converter. Don't mix them.

## Audit event emission

Every write that changes PHI or auth state MUST emit an audit event via
`AuditEventLogService.logEvent(AuditEventRequestDTO)`.

### Pattern

```java
try {
    AuditEventRequestDTO request = AuditEventRequestDTO.builder()
        .eventType(AuditEventType.LAB_RESULT_UPDATED)
        .status(AuditStatus.SUCCESS)
        .eventDescription("...")
        .entityType("LabResult")
        .resourceId(saved.getId().toString())
        .build();
    auditEventLogService.logEvent(request);
} catch (RuntimeException ex) {
    // Audit MUST NEVER roll back the clinical write — log + swallow.
    log.warn("audit emission failed for ...", ex);
}
```

### `entityType` MUST be the canonical UPPER_SNAKE literal

`AuditEventLogServiceImpl` special-cases `entityType` matching the
literal `"PATIENT"` (case-insensitive against that literal) — when it
matches, the service runs an extra resolution step that fills in
`resourceName` + the hospital-scoped audit query path. Passing
`"Patient"` (Pascal case from the FHIR resource type) silently
disables that resolution; the audit row goes in but the
human-readable columns stay null.

Rule: the `entityType` field on every `AuditEventRequestDTO` MUST
use the **same literal** the rest of the codebase uses for that
domain — `"PATIENT"`, `"LAB_RESULT"`, `"PRESCRIPTION"`, etc. Mirror
the prefix of the matching `AuditEventType` enum value. The FHIR
write path (PR #343) used `"Patient"` and Copilot caught it; do not
repeat.

### Event types

The full enum is `AuditEventType` (80+ values). Pick the most specific
existing value before adding a new one. Categories:

- Authentication & session (LOGIN, MFA_*, TOKEN_REFRESH, SESSION_TERMINATED, ...)
- User & access admin (USER_CREATE, ROLE_ASSIGNED, PERMISSION_GRANTED, ...)
- Patient identity & consent (PATIENT_ACCESS, PATIENT_EXPORT, BREAK_GLASS_ACCESS, CONSENT_*, RECORD_SHARE)
- Care delivery (APPOINTMENT_*, PRESCRIPTION_*, LAB_RESULT_*, IMAGING_RESULT_*)
- Data ops (DATA_ACCESS, DATA_EXPORT, DATA_DELETE, DATA_IMPORT)
- Pharmacy (DISPENSE_*, STOCK_*, MTM_*)
- Security & platform (SECURITY_*, INTEGRATION_CONFIGURED, IMPERSONATION_*)
- Tenant + hospital lifecycle (TENANT_*, HOSPITAL_*)

When adding a new event type, group it with the matching category in
the enum file.

### Naming convention: past-tense `_UPDATED`, not `_UPDATE`

The "Care delivery workflow" group uses past-tense for mutation
events:

- `APPOINTMENT_UPDATED` (not `APPOINTMENT_UPDATE`)
- `PRESCRIPTION_UPDATED`
- `LAB_RESULT_UPDATED`
- `IMAGING_RESULT_UPDATED`

New mutation event types must follow this convention. PR #350
shipped `ENCOUNTER_UPDATE` (present tense) — it's the open
follow-on rename in this group. Renaming a constant AFTER it has
been persisted to audit history is a multi-step migration
(historical rows still carry the old enum-name string in Splunk
exports, search filters, and any downstream warehouses), so land
the rename in a focused PR before the new constant ships in
production traffic.

### USER-actor audits must carry the user / assignment context

For any endpoint representing **authenticated clinical access**
(FHIR read / write, DICOM proxy, KPI dashboard, chart-review),
the `AuditEventRequestDTO` builder MUST include the principal's
`assignmentId` (or at minimum `userId` / `userName`). Without those
fields, `AuditEventLogServiceImpl` resolves the actor as
`SYSTEM` — which silently mis-attributes clinician access to
"the system" instead of the actual user, undermining the audit
trail the endpoint is meant to provide.

Pattern (works because the controller's `@PreAuthorize`
guarantees an authenticated principal):

```java
var principal = (HmsPrincipal) SecurityContextHolder.getContext()
    .getAuthentication().getPrincipal();
AuditEventRequestDTO request = AuditEventRequestDTO.builder()
    .eventType(AuditEventType.IMAGING_RESULT_UPDATED)
    .status(AuditStatus.SUCCESS)
    .entityType("IMAGING_STUDY")
    .resourceId(studyUid)
    .userId(principal.getUserId())
    .userName(principal.getUsername())
    .assignmentId(principal.getActiveAssignmentId())
    .eventDescription("DICOM QIDO-RS lookup for study " + studyUid)
    .build();
```

Ids only: `AuditEventLogServiceImpl.logEvent` is `REQUIRES_NEW` and reloads
the assignment under its own session, deriving the hospital and role names
itself. Never hand it an entity, and never read the assignment's lazy
hospital outside a session — that lost every hospital-scoped write audit
until #564 (2026-09-05).

SYSTEM-actor writes (MLLP, scheduler, Kafka consumer) stay as-is —
no principal is available — and supply a hospital snapshot
explicitly instead.

Caught on `DicomProxyService.emitAudit` in PR #349 (High
severity).

### Hospital scope on the audit row

`AuditEventLogService` derives `hospitalName` from `assignment.hospital`
or an explicit hospital snapshot field. For SYSTEM-actor writes (HL7,
schedulers) there's no assignment — supply a hospital snapshot on the
request DTO so the audit row is hospital-scoped and surfaces in the
hospital-scoped audit query.

### Splunk HEC export

Audit rows export to Splunk HEC (when `SPLUNK_HEC_ENABLED=true`) via
the appender in `config/observability/SplunkLoggingProperties`. The
retention target is **≥ 6 years** (HIPAA §164.316(b)(2)(i)). Splunk
index retention is a P0 remediation item — verify the index config
when activating a new event type that will see high volume.

## Reference files

- `hospital-core/src/main/java/com/example/hms/security/EncryptedStringConverter.java`
- `hospital-core/src/main/java/com/example/hms/security/EncryptionKeyHolder.java`
- `hospital-core/src/main/java/com/example/hms/security/crypto/TotpSecretEncryptor.java`
- `hospital-core/src/main/java/com/example/hms/security/crypto/KeyRingCipher.java` + `EncryptionKeyRing.java`
- `hospital-core/src/main/java/com/example/hms/security/rotation/` — registry, usage scan, re-encryption job
- `docs/runbooks/key-rotation.md`
- `hospital-core/src/main/java/com/example/hms/model/AuditEventLog.java`
- `hospital-core/src/main/java/com/example/hms/enums/AuditEventType.java`
- `hospital-core/src/main/java/com/example/hms/enums/AuditStatus.java`
- `hospital-core/src/main/java/com/example/hms/enums/AuditSource.java`
- `hospital-core/src/main/java/com/example/hms/service/AuditEventLogService.java`
- `hospital-core/src/main/java/com/example/hms/payload/dto/AuditEventRequestDTO.java`
- `hospital-core/src/main/java/com/example/hms/security/audit/CrossTenantReadAudit.java`
- `hospital-core/src/main/java/com/example/hms/config/observability/SplunkLoggingProperties.java`
- `docs/compliance/phi-inventory.md` — what's encrypted vs plaintext today
- `docs/compliance/hipaa-gap.md` — §164.312(a)(2)(iv) Encryption + Decryption control rating
