package com.example.hms.service.clinicalrules;

import com.example.hms.config.SecurityConstants;
import com.example.hms.security.RoleExpansion;

import java.util.Set;

/**
 * Finding CRU1 (owner's policy of 2026-12-10): who may be named, by their own account, as the approver
 * of each rule set. The bundles say it in words ({@link ClinicalRuleSet#approverKey()}: « Responsable de la
 * transfusion », « Pharmacien responsable »); this says it in roles, so the sign-off of a transfusion rule cannot
 * name an account that holds no clinical role at the hospital.
 *
 * <p>The roles are read from the approver's wording, with the roles the platform has: it has no « head of
 * department » role, so « Responsable clinique » is a physician of the hospital and the title written on the
 * sign-off says which one. Where the wording names two people (« … et pharmacien »), either may be the one
 * approver a sign-off records; a second signer is not modelled. Where it names somebody outside the hospital (a
 * lawyer, the blood service, the ministry), the roles are those of the clinician who adopts the rule for the
 * hospital, and the outside opinion is written on the sign-off.
 *
 * <p>An administrative role is never an approver role: the hospital administrator records the sign-off, the
 * approver is a clinician, a pharmacist, a laboratory director or, for a billing rule, the accountant. The switch
 * has no default: a new rule set does not compile until its approver roles are chosen
 * ({@code ClinicalRuleApproverRolesGuardTest} holds the rest).
 */
public final class ClinicalRuleApproverRoles {

    /** A physician who leads a service: a doctor or a surgeon (the obstetrician, the paediatrician). */
    static final Set<String> PHYSICIAN = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON);

    /** « Responsable clinique », « médecin-chef », « directeur médical »: any physician of the hospital. */
    static final Set<String> CLINICAL_LEAD = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_ANESTHESIOLOGIST);

    /** « Obstétricien ou sage-femme désigné ». */
    static final Set<String> OBSTETRICIAN_OR_MIDWIFE = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_MIDWIFE);

    /** « Responsable de pédiatrie et pharmacien »: the physician or the pharmacist. */
    static final Set<String> PHYSICIAN_OR_PHARMACIST = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_PHARMACIST);

    /** « Responsable clinique et pharmacien », « pharmacien responsable et médecin-chef ». */
    static final Set<String> CLINICAL_LEAD_OR_PHARMACIST = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_ANESTHESIOLOGIST, SecurityConstants.ROLE_PHARMACIST);

    /** « Responsable clinique et cadre infirmier », « médecin-chef et infirmier responsable ». */
    static final Set<String> CLINICAL_LEAD_OR_NURSE = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_ANESTHESIOLOGIST, SecurityConstants.ROLE_NURSE);

    /** « Médecin chef de service et responsable qualité ». */
    static final Set<String> CLINICAL_LEAD_OR_QUALITY = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_ANESTHESIOLOGIST, SecurityConstants.ROLE_QUALITY_MANAGER);

    /** « Pharmacien responsable ». */
    static final Set<String> PHARMACIST = Set.of(SecurityConstants.ROLE_PHARMACIST);

    /** « Responsable de radiologie ». */
    static final Set<String> RADIOLOGIST = Set.of(SecurityConstants.ROLE_RADIOLOGIST);

    /** « Radiologue ou directeur médical ». */
    static final Set<String> RADIOLOGIST_OR_CLINICAL_LEAD = Set.of(
        SecurityConstants.ROLE_RADIOLOGIST, SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN,
        SecurityConstants.ROLE_SURGEON, SecurityConstants.ROLE_ANESTHESIOLOGIST);

    /** « Directeur de laboratoire »: the biologist, as the transfusion rules name them. */
    static final Set<String> LAB_DIRECTOR = Set.of(SecurityConstants.ROLE_LAB_DIRECTOR);

    /**
     * « Responsable de la transfusion », « médecin-chef et biologiste responsable », « directeur de laboratoire ou
     * directeur médical »: a physician or the laboratory director.
     */
    static final Set<String> CLINICAL_LEAD_OR_LAB_DIRECTOR = Set.of(
        SecurityConstants.ROLE_DOCTOR, RoleExpansion.ROLE_PHYSICIAN, SecurityConstants.ROLE_SURGEON,
        SecurityConstants.ROLE_ANESTHESIOLOGIST, SecurityConstants.ROLE_LAB_DIRECTOR);

    /** « Directeur de la clinique et responsable financier »: by account, the accountant. */
    static final Set<String> FINANCE_LEAD = Set.of(SecurityConstants.ROLE_ACCOUNTANT);

    private ClinicalRuleApproverRoles() {
    }

    /** The role codes ({@code ROLE_…}) one of which the approver named by account holds at the hospital. */
    public static Set<String> of(ClinicalRuleSetKey key) {
        return switch (key) {
            case BLOOD_EMERGENCY_RELEASE, EMERGENCY_O_POSITIVE_AUTHORITY, INCOMPATIBLE_RELEASE_AUTHORITY,
                 TRANSFUSION_POSITIVE_ANTIBODY_SCREEN, CRITICAL_RESULT_ESCALATION, URGENT_ALERT_ESCALATION,
                 RECOMMENDED_SENSITIVE_LAB_TESTS -> CLINICAL_LEAD_OR_LAB_DIRECTOR;
            case LAB_DUPLICATE_WINDOW, LAB_QC_REJECTION, LAB_RESULT_GRADING, LAB_RESULT_ENTRY_POINT_OF_CARE ->
                LAB_DIRECTOR;
            case NEWBORN_VITALS, PARACETAMOL_LIMITS, PAEDIATRIC_DOSE_LIMITS, AL_WHO_WEIGHT_BANDS ->
                PHYSICIAN_OR_PHARMACIST;
            case PERINATAL_CLASSIFICATION, STILLBIRTH_COUNTING, STILLBIRTH_CORRECTION, STILLBORN_NEONATAL_ALERTS,
                 MIDWIFE_LABOUR_ADMISSION, LABOUR_TRANSFER, SEVERE_HYPERTENSION_OBSTETRIC,
                 MINOR_LABOUR_SAFEGUARDING, OBSTETRIC_ELIGIBILITY, POSTPARTUM_HAEMORRHAGE_ALERT,
                 PREGNANCY_HYPERTENSION -> PHYSICIAN;
            case MIDWIFE_NEWBORN_CARE, MATERNAL_EARLY_WARNING, MATERNAL_EWS_ESCALATION, CRADLE_SHOCK_INDEX,
                 LABOUR_ALERT_VALUES, MEWS_PAGE_COOL_DOWN -> OBSTETRICIAN_OR_MIDWIFE;
            case DEATH_RECORD_DISPUTE, ORDER_REVIEW_HOLD, UNSIGNED_NOTE_WORKFLOW, SEVERE_HYPERTENSION_ADULT,
                 CLINICAL_OVERRIDE_REASON_MINIMUM, MALARIA_FEVER_WORKUP, SEPSIS_QSOFA_ADVISORY,
                 PATIENT_MEASURE_PLAUSIBILITY, SURVEILLANCE_DISEASES, PROCEDURE_CONSENT_TO_START,
                 // A lawyer confirms these outside the platform; the clinician adopts them for the hospital.
                 SENSITIVE_CATEGORIES, MINOR_HIV_RESULT_RELEASE, ADOLESCENT_CONFIDENTIALITY_AGE,
                 MINOR_PORTAL_RIGHTS -> CLINICAL_LEAD;
            case ALLERGY_OVERRIDE_REASON, ALLERGY_CONFLICT_REVIEW, DRUG_INTERACTIONS, DUPLICATE_MEDICATION_ORDER,
                 ORDERED_DRUG_IDENTITY, ORDERED_STRENGTH_AGREEMENT, ROUTE_FORM_CONSISTENCY, DOSE_MINIMUM_INTERVAL, CATALOGUE_CHANGE_APPROVAL ->
                CLINICAL_LEAD_OR_PHARMACIST;
            case CLOCK_TIME_FREQUENCIES, NEWS2_SCORE, NEWS2_ESCALATION, VITAL_SIGN_LIMITS,
                 ROUTINE_VITALS_INTERVAL -> CLINICAL_LEAD_OR_NURSE;
            case TAKE_HOME_ORDER_WINDOW -> CLINICAL_LEAD_OR_QUALITY;
            // The pharmacists' order and the clinic's director are not accounts: the responsible pharmacist is.
            case DISPENSED_PRODUCT_SUBSTITUTION, CONTROLLED_SUBSTANCE_SAFEGUARDS, FEFO_LOT_SELECTION,
                 PRESCRIPTION_RENEWAL, UNPRICED_FILL_RELEASE, COUNTER_SALE_PAPER_PRESCRIPTION -> PHARMACIST;
            case IMAGING_URGENT_PREAUTHORISATION, IMAGING_DUPLICATE_OVERRIDE -> RADIOLOGIST;
            case IMAGING_TECHNICIAN_SCOPE, NON_PHYSICIAN_ULTRASOUND, LEGACY_ULTRASOUND_REPORTS,
                 PREGNANCY_REVEALING_IMAGING, IMAGING_ORDER_PHYSICIAN_AUTHORISATION ->
                RADIOLOGIST_OR_CLINICAL_LEAD;
            case DEFERRED_BILLING, CONSULTATION_FEE, EMERGENCY_EPISODE_CONSULTATION, SAME_DAY_PRICE_CORRECTION,
                 BED_DAYS_BY_BED_HELD ->
                FINANCE_LEAD;
        };
    }
}
