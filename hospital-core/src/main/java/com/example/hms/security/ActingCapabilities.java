package com.example.hms.security;

import org.springframework.security.core.Authentication;

/**
 * Lane K-W12: what the caller may write at the hospital the request acts at, group by group, so the portal
 * offers an action only where the server would accept it. Each answer is {@link ClinicalActor#holdsOwnRoleQuietly}
 * over the roles the write gates of that group name ({@code T(...ClinicalActor).holdsOwnRole(...)} for a clinical
 * act, {@code actsWithOwnRole(...)} for the others): a platform administrator holding none of them where they act
 * reads, and every flag is false; so it is during a support session.
 *
 * <p>A flag says "some write of the group is open to this caller", not which one: the portal keeps its per-role
 * rule for the single action and hides the whole group when the flag is false. The server gate decides.
 * {@code SuperAdminOwnRoleWriteGuardTest} fails when a gate of a group admits a role its flag does not.
 *
 * @param clinicalWrite        clinical record, orders, results, nursing and maternity acts
 * @param moneyWrite           invoices, payments, adjustments, refunds, tills, payer claims, pharmacy checkout
 * @param dispensingWrite      dispensing and its verification: a pharmacy role, never an administrative one alone
 * @param stockWrite           pharmacy stock: items, receipts, movements, counts, quarantine
 * @param recordReleaseDecide  deciding a release-of-information request and producing the approved copy
 * @param appointmentWrite     booking, rescheduling, status, check-in, waitlist, recalls
 * @param patientRecordWrite   registration, demographics, photo, insurance and coverage checks, guarantors,
 *                             chart restriction
 * @param labQualityWrite      r96: quality-control runs and the analyser register
 */
public record ActingCapabilities(boolean clinicalWrite, boolean moneyWrite, boolean dispensingWrite,
                                 boolean stockWrite, boolean recordReleaseDecide, boolean appointmentWrite,
                                 boolean patientRecordWrite, boolean labQualityWrite) {

    private static final String HOSPITAL_ADMIN = "HOSPITAL_ADMIN";
    private static final String RECEPTIONIST = "RECEPTIONIST";
    private static final String DOCTOR = "DOCTOR";
    private static final String NURSE = "NURSE";
    private static final String MIDWIFE = "MIDWIFE";
    private static final String PHARMACIST = "PHARMACIST";

    static final String[] CLINICAL = {DOCTOR, NURSE, MIDWIFE, "SURGEON", "RADIOLOGIST", "ANESTHESIOLOGIST",
        "PHYSIOTHERAPIST", "IMAGING_TECHNICIAN", "LAB_SCIENTIST", "LAB_TECHNICIAN", "LAB_MANAGER", "LAB_DIRECTOR",
        PHARMACIST, "PHARMACY_VERIFIER"};
    static final String[] MONEY = {HOSPITAL_ADMIN, "BILLING_SPECIALIST", "ACCOUNTANT", "CLAIMS_REVIEWER", RECEPTIONIST,
        PHARMACIST};
    static final String[] DISPENSING = {PHARMACIST, "PHARMACY_VERIFIER"};
    static final String[] STOCK = {PHARMACIST, "PHARMACY_VERIFIER", "INVENTORY_CLERK", "STORE_MANAGER", HOSPITAL_ADMIN};
    static final String[] RECORD_RELEASE = {DOCTOR, HOSPITAL_ADMIN};
    static final String[] APPOINTMENT = {HOSPITAL_ADMIN, "STAFF", RECEPTIONIST, DOCTOR, NURSE, MIDWIFE};
    static final String[] PATIENT_RECORD = {HOSPITAL_ADMIN, RECEPTIONIST, DOCTOR, NURSE, MIDWIFE, "BILLING_SPECIALIST"};
    static final String[] LAB_QUALITY = {"LAB_TECHNICIAN", "LAB_SCIENTIST", "LAB_MANAGER", "LAB_DIRECTOR",
        "QUALITY_MANAGER", HOSPITAL_ADMIN};

    /** The capabilities of this caller where the current request acts. */
    public static ActingCapabilities of(Authentication authentication) {
        return new ActingCapabilities(
            ClinicalActor.holdsOwnRoleQuietly(authentication, CLINICAL),
            ClinicalActor.holdsOwnRoleQuietly(authentication, MONEY),
            ClinicalActor.holdsOwnRoleQuietly(authentication, DISPENSING),
            ClinicalActor.holdsOwnRoleQuietly(authentication, STOCK),
            ClinicalActor.holdsOwnRoleQuietly(authentication, RECORD_RELEASE),
            ClinicalActor.holdsOwnRoleQuietly(authentication, APPOINTMENT),
            ClinicalActor.holdsOwnRoleQuietly(authentication, PATIENT_RECORD),
            ClinicalActor.holdsOwnRoleQuietly(authentication, LAB_QUALITY));
    }
}
