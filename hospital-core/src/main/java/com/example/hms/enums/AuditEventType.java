package com.example.hms.enums;

public enum AuditEventType {
    // Authentication & session
    LOGIN,
    LOGOUT,
    LOGIN_FAILURE,
    PASSWORD_RESET_REQUEST,
    SMS_DISPATCH_UNCONFIRMED,
    SMS_DISPATCH_FAILED,
    PASSWORD_RESET_COMPLETE,
    PASSWORD_CHANGED,
    MFA_CHALLENGE,
    MFA_FAILURE,
    MFA_ENROLLED,
    MFA_VERIFIED,
    MFA_BACKUP_USED,
    ACCOUNT_LOCKED,
    ACCOUNT_UNLOCKED,
    SESSION_TERMINATED,
    TOKEN_REFRESH,
    TOKEN_REVOKED,
    PASSWORD_HISTORY_VIOLATION,

    // User & access administration
    USER_CREATE,
    USER_UPDATE,
    USER_DELETE,
    USER_DISABLE,
    USER_ENABLE,
    /** A soft-deleted account put back (QA D51): its own event, not a generic DATA_UPDATE. */
    USER_RESTORE,
    USER_BOOTSTRAP,
    ROLE_ASSIGNED,
    ROLE_REVOKED,
    PERMISSION_GRANTED,
    PERMISSION_REVOKED,
    ASSIGNMENT_CONFIRMED,

    // Patient identity & consent
    PATIENT_CREATE,
    PATIENT_UPDATE,
    PATIENT_DELETE,
    PATIENT_ACCESS,
    PATIENT_EXPORT,
    PATIENT_MERGE,
    BREAK_GLASS_ACCESS,
    CONSENT_GRANTED,
    CONSENT_REVOKED,
    CONSENT_UPDATE,
    RECORD_SHARE,

    // Care delivery workflow
    APPOINTMENT_CREATED,
    APPOINTMENT_UPDATED,
    APPOINTMENT_CANCELLED,
    ADMISSION_AUTOCREATED,
    ADMISSION_DISCHARGED,
    ADMISSION_TRANSFERRED,
    /** QA D1100: an inpatient's bed freed by hand ("Retirer le lit"), with its reason. */
    ADMISSION_BED_RELEASED,
    ENCOUNTER_AUTOCREATED,
    ENCOUNTER_UPDATE,
    CONSULTATION_FEE_NOT_REPEATED,
    PRESCRIPTION_CREATED,
    PRESCRIPTION_UPDATED,
    PRESCRIPTION_DISCONTINUED,
    LAB_ORDER_CREATED,
    /** QA D429: a lab order edited or moved through its lifecycle. */
    LAB_ORDER_UPDATED,
    /** QA D673: a lab order cancelled, with its stated reason on the order. */
    LAB_ORDER_CANCELLED,
    /** QA D820: a lab order voided as entered in error, with its stated reason on the order. */
    LAB_ORDER_ENTERED_IN_ERROR,
    /** A lab order placed while an active order of the same test was open (warned, never blocked). */
    LAB_ORDER_DUPLICATE_PLACED,
    /** QA D429: a specimen collected or received. */
    LAB_SPECIMEN_UPDATED,
    LAB_SPECIMEN_COLLECTED,
    LAB_SPECIMEN_RECOLLECTED,
    LAB_SPECIMEN_RECEIVED,
    LAB_SPECIMEN_REJECTED,
    LAB_RESULT_RETURNED,
    LAB_RETURN_REASON,
    LAB_RESULT_CORRECTED,
    LAB_RESULT_RESUBMITTED,
    LAB_RESULT_SIGNED,
    LAB_RESULT_DELETED,
    LAB_AMENDMENT_SUBMITTED,
    LAB_AMENDMENT_APPLIED,
    LAB_CRITICAL_READ_BACK,
    LAB_ESCALATION_RUN,
    LAB_QC_RECORDED,
    LAB_QC_TARGET_SAVED,
    LAB_ORDER_DELETED,
    LAB_ORDER_TRANSITIONED,
    LAB_INSTRUMENT_REACTIVATED,
    LAB_INSTRUMENT_CREATED,
    LAB_INSTRUMENT_UPDATED,
    LAB_INSTRUMENT_DEACTIVATED,
    LAB_ITEM_CREATED,
    LAB_ITEM_UPDATED,
    LAB_ITEM_DEACTIVATED,
    LAB_LOT_RECEIVED,
    LAB_LOT_UPDATED,
    LAB_LOT_REMOVED,
    LAB_RULE_CREATED,
    LAB_RULE_UPDATED,
    LAB_TESTS_IMPORTED,
    LAB_TEST_CREATED,
    LAB_TEST_UPDATED,
    LAB_TEST_DELETED,
    LAB_RANGES_UPDATED,
    LAB_STUDY_CREATED,
    LAB_STUDY_UPDATED,
    LAB_STUDY_DELETED,
    LAB_POC_CHANGED,
    LAB_SENSITIVITY_CHANGED,
    LAB_APPROVAL_STEP,
    LAB_NOTE_APPENDED,
    LAB_RESULT_INGESTED,
    LAB_OUTBOX_RETRIED,
    LAB_OUTBOX_VIEWED,
    LAB_MESSAGE_PARSED,
    LAB_CULTURE_CREATED,
    LAB_CULTURE_UPDATED,
    LAB_CULTURE_FINALIZED,
    LAB_ISOLATE_ADDED,
    LAB_ISOLATE_UPDATED,
    LAB_ISOLATE_REMOVED,
    LAB_SUSCEPTIBILITY_ADDED,
    LAB_SUSCEPTIBILITY_REMOVED,
    /** QA D429: a lab result entered. */
    LAB_RESULT_CREATED,
    /** QA D429: a lab result acknowledged or its critical value read back. */
    LAB_RESULT_ACKNOWLEDGED,
    LAB_RESULT_UPDATED,
    LAB_RESULT_RELEASED,
    /** QA D638: a result released by the person who entered it, without a second reviewer. */
    LAB_RESULT_SELF_RELEASED,
    IMAGING_ORDER_CREATED,
    /** An imaging order placed while a recent order of the same study exists (warned, never blocked; provisional rule 2026-11-15). */
    IMAGING_ORDER_DUPLICATE_PLACED,
    IMAGING_RESULT_UPDATED,
    /** V316: a key image (or exported PDF) attached to an imaging study or report. */
    IMAGING_IMAGE_UPLOADED,
    /** V316: a key image removed from an imaging study before its report was signed. */
    IMAGING_IMAGE_DELETED,
    // Disease-programme registries (Tier 2 item 35). Care-management
    // writes, not disclosures: none is whitelisted in DisclosureCategory,
    // so keying them by patient serves the internal audit views without
    // publishing them to the patient-facing disclosure log.
    PROGRAM_ENROLLED,
    PROGRAM_STATUS_CHANGED,
    PROGRAM_VISIT_RECORDED,
    /** The care-gap sweep created a tracing recall - a system write, no human actor. */
    PROGRAM_DEFAULTER_TRACED,

    // Data operations
    ACCESS,
    DATA_ACCESS,
    DATA_CREATE,
    DATA_UPDATE,
    DATA_EXPORT,
    DATA_DELETE,
    DATA_IMPORT,
    UPDATE,

    // Billing & finance
    INVOICE_CREATED,
    INVOICE_UPDATED,
    PAYMENT_POSTED,
    PAYMENT_REJECTED,
    /** Billing-money plan PR 8: money handed back to a patient on a refund (paid out), ids only. */
    REFUND_ISSUED,
    /** Billing-money plan PR 8: a refund asked for, approved, rejected or withdrawn (ids only). */
    REFUND_REQUESTED,
    REFUND_APPROVED,
    REFUND_REJECTED,
    REFUND_CANCELLED,
    /**
     * Billing-money plan PR 8: a received payment reversed (entered in error) or a pharmacy payment voided. It was
     * written as REFUND_ISSUED, so the audit log claimed refunds that were never made.
     */
    PAYMENT_REVERSED,
    CLAIM_SUBMITTED,
    /** QA D5041 (review of #1482): a patient return took part of a pharmacy claim off, as an adjustment. */
    PHARMACY_CLAIM_ADJUSTED,
    /** QA D5041 (review of #1482): a money desk recorded what returns took off a PAID claim as settled with the payer. */
    PHARMACY_CLAIM_CREDIT_CLEARED,
    /** Billing-money plan PR 2: a price-list item created, edited or deactivated (ids only). */
    PRICE_LIST_ITEM_CREATED,
    PRICE_LIST_ITEM_UPDATED,
    PRICE_LIST_ITEM_DEACTIVATED,
    /** Billing-money plan PR 2: a new price version of an item (item id, version id, effective date). */
    PRICE_VERSION_ADDED,
    /** Billing-money plan PR 6: a payer created, edited or deactivated (ids only). */
    PAYER_CHANGED,
    /** Billing-money plan PR 6: a payer plan created or edited, or one of its rules added or ended (ids only). */
    PAYER_PLAN_CHANGED,
    /** Billing-money plan PR 6: a patient's coverage linked to a payer plan, or unlinked (ids only). */
    PATIENT_COVERAGE_PLAN_LINKED,
    /** Billing-money plan PR 7: a payer's share applied to an invoice at issue or after a credit note (ids only). */
    PAYER_SHARE_APPLIED,
    /** Billing-money plan PR 7: a payer share marked claimed, paid or rejected (ids only, never the reason). */
    PAYER_SHARE_DECIDED,
    /** Billing-money plan PR 7: a payer share cancelled with its invoice, or replaced after a credit note (ids only). */
    PAYER_SHARE_CANCELLED,
    /** Insurer claims plan PR 2 (V455): a draft bordereau built, changed or deleted (ids only). */
    INSURER_CLAIM_BATCH_DRAFTED,
    /** Insurer claims plan PR 2: a bordereau sent to the payer, or the payer's receipt of it recorded (ids only). */
    INSURER_CLAIM_BATCH_SUBMITTED,
    /** Insurer claims plan PR 2: a submitted bordereau cancelled (ids only, never the reason). */
    INSURER_CLAIM_BATCH_CANCELLED,
    /** QA D4850 (r82): finance corrected the day a sent bordereau was sent, with a reason. */
    INSURER_CLAIM_BATCH_SEND_DATE_CORRECTED,
    /** Insurer claims plan PR 2: a bordereau exported as PDF or CSV: patient data leaves for the payer (ids only). */
    INSURER_CLAIM_BATCH_EXPORTED,
    /** Insurer claims plan PR 3 (V456): a payer's remittance recorded or allocated to lines (ids only). */
    INSURER_PAYMENT_RECORDED,
    /** Insurer claims plan PR 3: a payer's remittance reversed by another person (ids only, never the reason). */
    INSURER_PAYMENT_REVERSED,
    /** Insurer claims plan PR 3 (V458): a payer's refusal of a bordereau line recorded (ids only). */
    INSURER_CLAIM_LINE_REFUSED,
    /** Insurer claims plan PR 3: a refused amount re-billed to the patient by an approver (ids only). */
    INSURER_CLAIM_LINE_REBILLED,
    /** Insurer claims plan PR 4 (V458): a write-off asked for, approved, refused or cancelled (ids only). */
    INSURER_CLAIM_WRITE_OFF_REQUESTED,
    INSURER_CLAIM_WRITE_OFF_APPROVED,
    INSURER_CLAIM_WRITE_OFF_REFUSED,
    INSURER_CLAIM_WRITE_OFF_CANCELLED,
    /**
     * Insurer claims plan PR 1 (V383, QA D3984): an insurer's pre-authorisation number recorded on an invoice line or
     * an imaging order, or copied from the order onto its lines (ids and counts only, never the number).
     */
    PRE_AUTHORISATION_RECORDED,
    /** Billing-money plan PR 4: a price-list CSV file applied (import id and row counts only). */
    PRICE_LIST_IMPORTED,
    /** Billing-money plan PR 3 (D-2): a tariff price overridden on a draft line, with a reason (ids only). */
    INVOICE_LINE_PRICE_OVERRIDDEN,
    /** Review #1197: an overridden draft line set back to its price-list price (ids only). */
    INVOICE_LINE_PRICE_RESTORED,
    /** Review #1197 M2: a draft line deleted (ids only; the reason, required for a price-list line, in details). */
    INVOICE_LINE_DELETED,
    /**
     * QA R116-P2-01: a line of an issued invoice whose order was cancelled afterwards, flagged for a credit note
     * (ids only; the line's amount is unchanged).
     */
    INVOICE_LINE_ORDER_CANCELLED,

    // Pharmacy & inventory
    STOCK_RECEIPT,
    STOCK_ADJUSTMENT,
    STOCK_TRANSFER,
    STOCK_RETURN,
    STOCK_REORDER_ALERT,
    DISPENSE_CREATED,
    DISPENSE_CANCELLED,
    DISPENSE_SUBSTITUTED,
    /** G15: a fill was prepared and the patient told it is ready for collection. */
    DISPENSE_READY,
    /** G15: a prepared fill was handed over to the patient. */
    DISPENSE_HANDED_OVER,
    /** G15: a prepared fill was cancelled, or voided by the prescriber's withdrawal or edit. */
    DISPENSE_READY_CANCELLED,
    /** G13: a pharmacist claimed a prescription on the work queue. */
    PRESCRIPTION_QUEUE_CLAIMED,
    /** G13: a work-queue claim ended (released, or the work on the order ended). */
    PRESCRIPTION_QUEUE_CLAIM_RELEASED,
    /** G13: another pharmacy-queue user took a claim over, explicitly or by acting on the order. */
    PRESCRIPTION_QUEUE_CLAIM_TAKEN_OVER,
    /** G13: a lapsed claim was found and removed by a later write. */
    PRESCRIPTION_QUEUE_CLAIM_EXPIRED,
    MEDICATION_DEACTIVATED,
    /** Round 18 (QA D935): the pharmacy set or approved an item's paediatric dose limits. */
    MEDICATION_DOSE_LIMITS_UPDATED,
    /** Round 18 (QA D935): a prescriber overrode a critical dose-check (CDS) alert, with a reason. */
    PRESCRIPTION_CDS_OVERRIDDEN,
    /** Round 18: the prescriber's re-authentication when signing a controlled-drug order (success or failure). */
    PRESCRIPTION_SIGN_REAUTHENTICATION,
    /** Round 19 (QA D1096): a pharmacist or physician recorded the paediatric dose review an order needed. */
    PRESCRIPTION_PEDIATRIC_DOSE_REVIEWED,
    /**
     * Owner decision 2026-12-24: the name of an order and its catalogue item stated two strengths, and the
     * prescriber reconciled them: which of the three ways, and both strengths.
     */
    PRESCRIPTION_STRENGTH_CONFLICT_RESOLVED,
    /**
     * Owner decision 2026-12-24: a nurse gave a dose of an order whose name and catalogue item state two
     * strengths, on a documented reason: the order, the item, both strengths, the strength given and whether the
     * medicine is controlled. The reason itself stays on the dose.
     */
    MEDICATION_ADMINISTERED_DESPITE_STRENGTH_CONFLICT,
    PHARMACY_DEACTIVATED,
    MTM_REVIEW_STARTED,
    MTM_INTERVENTION_RECORDED,
    PRESCRIPTION_ROUTED_EXTERNAL,
    PRESCRIPTION_SENT_TO_PARTNER,
    PRESCRIPTION_PRINTED,
    PRESCRIPTION_BACKORDER,
    /** A pharmacist sent a SIGNED order back to its prescriber with a question (G5). */
    PRESCRIPTION_CLARIFICATION_REQUESTED,
    /** The prescriber answered and the order returned to SIGNED (G5). */
    PRESCRIPTION_CLARIFICATION_RESOLVED,
    /** D83: a prescriber overrode (or an edit cleared) an allergy hard stop. */
    PRESCRIPTION_ALLERGY_OVERRIDDEN,
    /** QA D1563: a GIVEN dose passed an allergy conflict (since Policy 4, only under a prescriber's review). */
    MAR_ALLERGY_ACKNOWLEDGED,
    /** QA D1555: a verification, fill or routing passed an allergy conflict (since Policy 4, only under a prescriber's review). */
    DISPENSE_ALLERGY_ACKNOWLEDGED,
    /** Policy 4: an authorized prescriber reviewed an allergy conflict on a signed order (CONTINUE or STOP). */
    PRESCRIPTION_ALLERGY_REVIEWED,

    // Security & platform configuration
    SECURITY_POLICY_UPDATED,
    SECURITY_ALERT_TRIGGERED,
    CONFIGURATION_CHANGED,
    API_KEY_CREATED,
    API_KEY_REVOKED,
    INTEGRATION_CONFIGURED,
    PLATFORM_REGISTRY_UPDATED,

    // Tenant lifecycle (MVP-2)
    TENANT_SUSPENDED,
    TENANT_RESTORED,
    TENANT_ARCHIVED,
    TENANT_PURGE_SCHEDULED,
    TENANT_PURGE_CANCELLED,
    TENANT_PURGED,

    // Support impersonation (MVP-4 — gap #4 in docs/super-admin-gaps.md)
    IMPERSONATION_STARTED,
    IMPERSONATION_ENDED,

    // Data residency (MVP-9 — gap #9 in docs/super-admin-gaps.md)
    ORGANIZATION_REGION_UPDATED,

    // Hospital-level lifecycle (MVP-c batch — Hospital lifecycle item)
    HOSPITAL_SUSPENDED,
    HOSPITAL_RESTORED,
    HOSPITAL_ARCHIVED,
    HOSPITAL_PURGE_SCHEDULED,
    HOSPITAL_PURGE_CANCELLED,
    HOSPITAL_PURGED,

    // Plan-tier feature gating (MVP-c batch — MVP-6c plan-tier audit emission)
    PLAN_FEATURE_GATE_BLOCKED,

    // Per-region policy updates (MVP-c batch — MVP-9c)
    REGION_POLICY_UPDATED,

    // Tenant data export packaging (MVP-c batch — MVP-2c follow-up)
    TENANT_PURGE_PACKAGED,
    TENANT_PURGE_PACKAGING_FAILED,

    // Schema-per-tenant cache control (roadmap row 33 follow-on)
    TENANT_SCHEMA_CACHE_INVALIDATED,
    // Schema-per-tenant provisioning (roadmap row 33 follow-on,
    // provisioning script wiring). Past-tense — see naming-convention
    // lesson in the pr-review-response skill.
    TENANT_SCHEMA_PROVISIONED,

    // Panel management / empanelment (Tier 2 item 37). Past-tense per the
    // naming convention above.
    PANEL_ASSIGNED,
    PANEL_ENDED,

    // Release-of-information workflow (Tier 2 item 39b). Past-tense per
    // the naming convention above. Fulfilment ALSO emits PATIENT_EXPORT -
    // that is the row the disclosure accounting shows the patient.
    ROI_REQUESTED,
    ROI_FULFILLED,
    ROI_DENIED,
    ROI_CANCELLED,

    // Third-party access (Tier 2 item 45). Past-tense per the naming
    // convention above. API_KEY_CREATED / API_KEY_REVOKED already existed
    // in the security block (declared with no emitter until now); item 45
    // gives them their first writers and adds the rest. Credential
    // lifecycle events are the trail a key-compromise investigation
    // starts from - every issuance, rotation and revocation gets a row.
    API_KEY_ROTATED,
    WEBHOOK_ENDPOINT_REGISTERED,
    WEBHOOK_ENDPOINT_UPDATED,
    WEBHOOK_ENDPOINT_DISABLED,

    // Standardized PROs (Tier 2 item 47)
    PRO_INSTRUMENT_IMPORTED,
    PRO_RESPONSE_RECORDED,
    PRO_ALERT_ACKNOWLEDGED,

    // External provider facilities (D5, provider plan §6.3). Past tense per
    // the naming convention above. Rows carry the facility id, its type and
    // the verification status only: never a business number or a name.
    PROVIDER_CREATED,
    PROVIDER_EVIDENCE_RESUBMITTED,
    PROVIDER_SUSPENDED,
    PROVIDER_RESTORED,
    PLAN_CREATED,
    PLAN_UPDATED,
    PLAN_DEACTIVATED,
    PLAN_REACTIVATED,
    PLAN_ASSIGNED,
    SUBSCRIPTION_UPDATED,
    SUBSCRIPTION_ENDED,
    HL7_SENDER_ADDED,
    HL7_SENDER_UPDATED,
    HL7_SENDER_DEACTIVATED,
    PROVIDER_VERIFIED,
    PROVIDER_REJECTED,
    PROVIDER_VERIFICATION_REVOKED,

    // Blood bank. Past tense per the naming convention above. The row carries
    // who released it, the unit id and the request id only.
    EMERGENCY_BLOOD_RELEASED,
    // QA D3906: a bag issued beyond the units requested, on the « ajouter une unité » step. Ids only.
    BLOOD_UNIT_ADDED_BEYOND_REQUEST,

    // Emergency O RhD positive release authority (V380). Past tense; each row carries ids only.
    O_POSITIVE_RELEASE_DECIDED,
    O_POSITIVE_RELEASE_COUNTERSIGNED,
    O_POSITIVE_RELEASE_REVIEWED,
    O_POSITIVE_FOLLOW_UP_RECORDED,
    O_POSITIVE_COUNTERSIGN_OVERDUE,

    // Release despite an incompatible crossmatch (V381). Past tense; each row carries ids and codes only.
    INCOMPATIBLE_RELEASE_DECIDED,
    INCOMPATIBLE_RELEASE_COUNTERSIGNED,
    INCOMPATIBLE_RELEASE_MONITORING_RECORDED,
    INCOMPATIBLE_COUNTERSIGN_OVERDUE,

    // QA D1538 (round 40): an obstetric order or referral placed as an emergency for a patient the
    // obstetric rule would refuse (recorded male, or a child). The row carries the rule, the priority,
    // the recorded sex and age at the time; the order itself is flagged for review.
    OBSTETRIC_RULE_SKIPPED_EMERGENCY,
    /** QA D1631: a labour episode refused because one is already active at another hospital. */
    LABOR_EPISODE_START_REFUSED,
    /** Labour transfer (provisional rule, 2026-11-12): the episode's hospital handed an active labour to another. */
    LABOR_EPISODE_TRANSFERRED_OUT,
    /** Labour transfer: the receiving hospital's new episode, with or without a handover. */
    LABOR_EPISODE_TRANSFERRED_IN,
    /** Labour transfer: she arrived at another hospital without a handover, which closed this episode. */
    LABOR_EPISODE_LEFT_WITHOUT_HANDOVER,
    /** QA r46 (provisional): a birth recorded as before her arrival, earlier than the receiving episode's start. */
    LABOR_DELIVERY_BORN_BEFORE_ARRIVAL,
    /** QA D1714: a fetal-death event created for a stillborn baby of a delivery (no patient account). */
    FETAL_DEATH_EVENT_RECORDED,
    /** QA D1714: a fetal-death event superseded by a correction of the baby's outcome (never deleted). */
    FETAL_DEATH_EVENT_SUPERSEDED,
    /** QA D1714: a baby's recorded outcome corrected (live to stillborn or back), with the reason. */
    DELIVERY_BABY_OUTCOME_CORRECTED,
    /** QA D1802 (provisional): a baby corrected to born alive while a death certificate declares its stillbirth. */
    STILLBIRTH_CERTIFICATE_CONFLICT,
    /** QA D1802 (provisional): that contradiction ended (certificate amended or voided, or outcome corrected back). */
    STILLBIRTH_CERTIFICATE_CONFLICT_RECONCILED,
    /** QA r64 (lost phone): a user's two-step verification reset by an administrator, or removed by the user. */
    MFA_RESET,
    /** QA D2203: a patient's SMS / e-mail choices recorded by the desk. */
    PATIENT_CHANNEL_PREFERENCES_UPDATED,
    /** QA D2464 (r64, V313): a key image withdrawn after signing, with a reason; the file is kept. */
    IMAGING_IMAGE_WITHDRAWN,
    /** QA D2466 (r64): a key image's caption corrected after upload. */
    IMAGING_IMAGE_CAPTION_UPDATED,
    /** QA D2702 (V309): a payment reversal asked for, with a reason; it waits for another person's approval (ids only). */
    PAYMENT_REVERSAL_REQUESTED,
    /** Billing-money plan PR 10 (V309): a cash session counted and closed, reopened with a reason, or reviewed. */
    CASH_SESSION_CLOSED,
    CASH_SESSION_REOPENED,
    CASH_SESSION_REVIEWED,
    /** QA D2703: a draft line with no price-list price priced by hand, or set to 0, with a reason (ids only). */
    INVOICE_LINE_PRICED_MANUALLY,
    /** Scorecard M6 (V520): a hospital's tax attachment (DGE, DME, RSI, CME, UNKNOWN) changed; the new value is in the description. */
    HOSPITAL_TAX_ATTACHMENT_CHANGED,
    /** QA D2675 (r65, V311): a fill handed over unpaid, marked « à facturer » with a reason. */
    DISPENSE_BILLING_DEFERRED,
    /** QA D2676 (r65, V311): a pharmacy refund of a patient return asked for. */
    PHARMACY_REFUND_REQUESTED,
    /** QA D2676: a pharmacy refund approved by another hospital admin or accountant. */
    PHARMACY_REFUND_APPROVED,
    /** QA D2676: a pharmacy refund rejected, with the reason. */
    PHARMACY_REFUND_REJECTED,
    /** QA D2676: a pharmacy refund paid out to the patient (money out). */
    PHARMACY_REFUND_PAID,
    /** QA D2676: a pharmacy refund withdrawn before payment, with the reason. */
    PHARMACY_REFUND_CANCELLED,
    /** Review of #1239 (V311): a pharmacy's selling price set or changed, with the reason (price history). */
    PHARMACY_PRICE_CHANGED,
    /** QA r117 (V779): a counter sale recorded against a paper prescription (ids and counts, no name). */
    PHARMACY_SALE_PAPER_PRESCRIPTION,
    /** Policy 2026-11-20 (V347): a clinician released a minor's sensitive result to a verified parent or guardian (ids and category only). */
    SENSITIVE_RESULT_RELEASED_TO_PROXY,
    /** Policy 2026-11-20 (V347): staff verified that the holder of a family-access grant is the patient's parent or guardian. */
    PROXY_RELATIONSHIP_VERIFIED,
    /** Policy 2026-11-20: the lab director applied recommended sensitive categories to the catalogue (one row per test). */
    LAB_SENSITIVITY_RECOMMENDATION_APPLIED,
    /** Policy rule 6 (V345): a fill asked to leave « à facturer » (third-party cover or credit); decides nothing. */
    DISPENSE_BILLING_DEFERRAL_REQUESTED,
    /** Policy rule 6: a requested deferral approved by another person (billing, finance or a hospital admin). */
    DISPENSE_BILLING_DEFERRAL_APPROVED,
    /** Policy rule 6: a requested deferral rejected, with the reason. */
    DISPENSE_BILLING_DEFERRAL_REJECTED,
    /** Policy rule 6: a deferral withdrawn before any hand-over, with the reason. */
    DISPENSE_BILLING_DEFERRAL_CANCELLED,
    /** Policy rule 6: a fill handed over unpaid on a logged urgency override; finance reviews it. */
    DISPENSE_BILLING_URGENCY_OVERRIDE,
    /** Review of #1380: a fill of an item with no selling price left on an urgency override or an open stay. */
    DISPENSE_RELEASED_UNPRICED,
    /** Policy rule 6: an urgency override reviewed by finance afterwards. */
    DISPENSE_BILLING_OVERRIDE_REVIEWED,
    /** Policy rule 6: an inpatient fill charged to the account of the open stay. */
    DISPENSE_POSTED_TO_ADMISSION_ACCOUNT,
    /** V356: a hospital admin recorded the approver's sign-off of a provisional rule set (ids, key and version only). */
    CLINICAL_RULE_SIGNED_OFF,
    /** V356: a rule set's sign-off revoked at a hospital; it reads « provisoire » again (ids, key and version only). */
    CLINICAL_RULE_SIGNOFF_REVOKED,
    /**
     * V382: audit rows past the retention period removed by {@code support.purge_expired_audit_rows}, the only
     * delete the audit tables accept. Written by the database function itself (counts and cutoff only).
     */
    AUDIT_RETENTION_PURGED,
    /** QA D4269 (r81): an action on a minor's own portal account refused by the age rule (ids, action, age band). */
    MINOR_PORTAL_ACTION_REFUSED,
    /**
     * QA D4803 (r82, V483): staff gave a parent or the legal guardian family access to a minor's record after an
     * in-person check (ids, relationship and document type; never the document reference).
     */
    GUARDIAN_ACCESS_GRANTED,
    /** QA D4803 (r82): staff withdrew a family access to a minor's record at the desk (ids and relationship). */
    GUARDIAN_ACCESS_REVOKED,
    /** QA D4803 (r82): staff refused to give a parent or guardian access after the in-person check (ids, reason code). */
    GUARDIAN_ACCESS_REFUSED,
    /**
     * QA D4806 (r82): a new patient record linked to an existing account that holds staff roles at another
     * hospital, after the person was identified at the desk (ids, document type).
     */
    EXISTING_ACCOUNT_LINKED_TO_PATIENT,
    /**
     * V755: a hospital admin asked to invite a staff member of another hospital. Written for every request, matched
     * or not, with the invitation id, role and department only: never whether an account matched, nor whom.
     */
    STAFF_INVITATION_SENT,
    /** V755: the invited person accepted; the assignment at the inviting hospital exists (ids only). */
    STAFF_INVITATION_ACCEPTED,
    /** V755: the invited person declined; nothing was granted (ids only). */
    STAFF_INVITATION_DECLINED,
    /** V755: an invitation passed its date unanswered; nothing was granted (ids only). */
    STAFF_INVITATION_EXPIRED,
    /** V755: an admin of the inviting hospital took an invitation back before an acceptance (ids only). */
    STAFF_INVITATION_WITHDRAWN,
    /**
     * QA R115: each imaging write is named for what was done, as the laboratory's are; before, the journal read
     * every one of them « created: imaging order ». Ids only, never a study's name, a finding or a patient's name.
     */
    IMAGING_ORDER_UPDATED,
    /** QA R115: an imaging exam given its date. */
    IMAGING_ORDER_SCHEDULED,
    /** QA R115: an imaging order called off, or an exam in progress discontinued. */
    IMAGING_ORDER_CANCELLED,
    /** QA R115: an imaging order's status written to a step that has no name of its own. */
    IMAGING_ORDER_STATUS_UPDATED,
    /** QA R115: an imaging request withdrawn by who placed it, before a physician authorised it. */
    IMAGING_ORDER_WITHDRAWN,
    /** QA R115: an imaging order signed by its ordering physician. */
    IMAGING_ORDER_SIGNED,
    /** QA R115: the pre-authorisation number of an imaging order recorded. */
    IMAGING_AUTHORIZATION_RECORDED,
    /** QA R115: the patient checked in for an imaging exam. */
    IMAGING_PATIENT_CHECKED_IN,
    /** QA R115: an imaging exam started. */
    IMAGING_EXAM_STARTED,
    /** QA R115: an imaging exam completed. */
    IMAGING_EXAM_COMPLETED,
    /** QA R115: how an imaging exam went (the note, the contrast flag, the dose) recorded; what changed, never the texts. */
    IMAGING_EXAM_RECORD_UPDATED,
    /** QA R115: an imaging report written. */
    IMAGING_REPORT_CREATED,
    /** QA R115: an unsigned imaging report revised. */
    IMAGING_REPORT_UPDATED,
    /** QA R115: an imaging report signed. */
    IMAGING_REPORT_SIGNED,
    /** QA R115: an unsigned imaging report cancelled or marked in error, with a reason. */
    IMAGING_REPORT_VOIDED,
    /** QA R115: a critical imaging finding acknowledged by a clinician (and whether by its own author). */
    IMAGING_CRITICAL_ACKNOWLEDGED,
    /** QA R115: the critical imaging escalation check run by an operator. */
    IMAGING_CRITICAL_ESCALATION_RUN,

    OTHER
}


