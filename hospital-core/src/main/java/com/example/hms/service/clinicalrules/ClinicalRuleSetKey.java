package com.example.hms.service.clinicalrules;

/**
 * The provisional rule sets, one constant per entry of {@link ClinicalRuleRegistry}. The name is stored in
 * {@code hospital.hospital_rule_signoffs.rule_key} (V356): never rename a constant, add a new one.
 */
public enum ClinicalRuleSetKey {
    BLOOD_EMERGENCY_RELEASE(ClinicalRuleArea.LAB),
    NEWBORN_VITALS(ClinicalRuleArea.MATERNITY),
    PARACETAMOL_LIMITS(ClinicalRuleArea.PRESCRIBING),
    PAEDIATRIC_DOSE_LIMITS(ClinicalRuleArea.PRESCRIBING),
    AL_WHO_WEIGHT_BANDS(ClinicalRuleArea.PRESCRIBING),
    PERINATAL_CLASSIFICATION(ClinicalRuleArea.DEATH),
    STILLBIRTH_COUNTING(ClinicalRuleArea.DEATH),
    STILLBIRTH_CORRECTION(ClinicalRuleArea.DEATH),
    STILLBORN_NEONATAL_ALERTS(ClinicalRuleArea.DEATH),
    DEATH_RECORD_DISPUTE(ClinicalRuleArea.DEATH),
    ORDER_REVIEW_HOLD(ClinicalRuleArea.PRESCRIBING),
    MIDWIFE_LABOUR_ADMISSION(ClinicalRuleArea.MATERNITY),
    ALLERGY_OVERRIDE_REASON(ClinicalRuleArea.PRESCRIBING),
    CLINICAL_OVERRIDE_REASON_MINIMUM(ClinicalRuleArea.PRESCRIBING),
    ALLERGY_CONFLICT_REVIEW(ClinicalRuleArea.PRESCRIBING),
    LABOUR_TRANSFER(ClinicalRuleArea.MATERNITY),
    UNSIGNED_NOTE_WORKFLOW(ClinicalRuleArea.RECORDS),
    SEVERE_HYPERTENSION_OBSTETRIC(ClinicalRuleArea.MATERNITY),
    SEVERE_HYPERTENSION_ADULT(ClinicalRuleArea.VITALS),
    MINOR_LABOUR_SAFEGUARDING(ClinicalRuleArea.MATERNITY),
    IMAGING_URGENT_PREAUTHORISATION(ClinicalRuleArea.IMAGING),
    IMAGING_DUPLICATE_OVERRIDE(ClinicalRuleArea.IMAGING),
    SENSITIVE_CATEGORIES(ClinicalRuleArea.RECORDS),
    MINOR_HIV_RESULT_RELEASE(ClinicalRuleArea.RECORDS),
    ADOLESCENT_CONFIDENTIALITY_AGE(ClinicalRuleArea.RECORDS),
    RECOMMENDED_SENSITIVE_LAB_TESTS(ClinicalRuleArea.RECORDS),
    MIDWIFE_NEWBORN_CARE(ClinicalRuleArea.MATERNITY),
    IMAGING_TECHNICIAN_SCOPE(ClinicalRuleArea.IMAGING),
    NON_PHYSICIAN_ULTRASOUND(ClinicalRuleArea.IMAGING),
    PRESCRIPTION_RENEWAL(ClinicalRuleArea.PRESCRIBING),
    DEFERRED_BILLING(ClinicalRuleArea.BILLING),
    CONSULTATION_FEE(ClinicalRuleArea.BILLING),
    EMERGENCY_EPISODE_CONSULTATION(ClinicalRuleArea.BILLING),
    BED_DAYS_BY_BED_HELD(ClinicalRuleArea.BILLING),
    MATERNAL_EARLY_WARNING(ClinicalRuleArea.MATERNITY),
    MATERNAL_EWS_ESCALATION(ClinicalRuleArea.MATERNITY),
    CRADLE_SHOCK_INDEX(ClinicalRuleArea.MATERNITY),
    LABOUR_ALERT_VALUES(ClinicalRuleArea.MATERNITY),
    MEWS_PAGE_COOL_DOWN(ClinicalRuleArea.MATERNITY),
    TAKE_HOME_ORDER_WINDOW(ClinicalRuleArea.PRESCRIBING),
    PREGNANCY_REVEALING_IMAGING(ClinicalRuleArea.RECORDS),
    LAB_DUPLICATE_WINDOW(ClinicalRuleArea.LAB),
    OBSTETRIC_ELIGIBILITY(ClinicalRuleArea.MATERNITY),
    CLOCK_TIME_FREQUENCIES(ClinicalRuleArea.PRESCRIBING),
    LEGACY_ULTRASOUND_REPORTS(ClinicalRuleArea.IMAGING),
    SAME_DAY_PRICE_CORRECTION(ClinicalRuleArea.BILLING),
    TRANSFUSION_POSITIVE_ANTIBODY_SCREEN(ClinicalRuleArea.LAB),
    CRITICAL_RESULT_ESCALATION(ClinicalRuleArea.LAB),
    /** QA D4147 (r81): a control the Westgard rules reject (1-3s, 2-2s, R-4s, 4-1s) is never accepted by the operator. */
    LAB_QC_REJECTION(ClinicalRuleArea.LAB),
    /** QA D3940 (r77): the product dispensed is the prescribed one, or a substitute of the same ingredient and strength. */
    DISPENSED_PRODUCT_SUBSTITUTION(ClinicalRuleArea.PRESCRIBING),
    /** Owner decision 2026-11-25 (V380): who decides an emergency O RhD positive release, by patient tier. */
    EMERGENCY_O_POSITIVE_AUTHORITY(ClinicalRuleArea.LAB),
    /** Owner decision 2026-11-26 (V381): who authorises a release despite an incompatible crossmatch, and the fallback. */
    INCOMPATIBLE_RELEASE_AUTHORITY(ClinicalRuleArea.LAB),
    /** QA D3862 (r77): who acknowledges an adult HIGH NEWS2, and who the reminders reach. */
    NEWS2_ESCALATION(ClinicalRuleArea.VITALS),
    /** Go-live D2 (V385): who approves a formulary entry and a dose limit, and that nobody approves their own. */
    CATALOGUE_CHANGE_APPROVAL(ClinicalRuleArea.PRESCRIBING),
    /** Scorecard K4 (V386): the one escalation ladder of every urgent clinical alert that is not a laboratory value. */
    URGENT_ALERT_ESCALATION(ClinicalRuleArea.VITALS),
    /** QA D4269 (r81), owner decision 2026-11-27: what a minor may do alone on their own portal account, by age. */
    MINOR_PORTAL_RIGHTS(ClinicalRuleArea.RECORDS),
    /** QA D4087 (r82): which diagnoses the surveillance page counts as one disease, and which are reported at once. */
    SURVEILLANCE_DISEASES(ClinicalRuleArea.RECORDS),
    /** QA D4140 (r81, V465): an imaging request placed by a nurse or a midwife waits for a physician's authorisation. */
    IMAGING_ORDER_PHYSICIAN_AUTHORISATION(ClinicalRuleArea.IMAGING),
    /** Review of #1380 (QA r81 D4181): an unpriced fill leaves only on an urgency override or an open stay. */
    UNPRICED_FILL_RELEASE(ClinicalRuleArea.BILLING),
    /** Go-live C1: a recorded fever with no malaria work-up shows an advisory (WHO threshold, 37.5 °C). */
    MALARIA_FEVER_WORKUP(ClinicalRuleArea.VITALS),
    /** Go-live C1: the adult NEWS2 score and the advisory it raises at 5 or more, or 3 on one parameter. */
    NEWS2_SCORE(ClinicalRuleArea.VITALS),
    /** Go-live C1: with an active postpartum problem on the list, tachycardia or low systolic pressure in the last 6 h shows the haemorrhage advisory. */
    POSTPARTUM_HAEMORRHAGE_ALERT(ClinicalRuleArea.MATERNITY),
    /** Go-live C1: the adult qSOFA advisory, read with the early-warning score (never the screening tool on its own). */
    SEPSIS_QSOFA_ADVISORY(ClinicalRuleArea.VITALS),
    /** Go-live C1: hypertension in pregnancy (140/90); the severe range is SEVERE_HYPERTENSION_OBSTETRIC. */
    PREGNANCY_HYPERTENSION(ClinicalRuleArea.MATERNITY),
    /** Go-live C1: the drug-drug interaction pairs of the catalogue (V63, V120) and their severity. */
    DRUG_INTERACTIONS(ClinicalRuleArea.PRESCRIBING),
    /** Go-live C1: the same medicine ordered again within 7 days warns (the window is a platform convention). */
    DUPLICATE_MEDICATION_ORDER(ClinicalRuleArea.PRESCRIBING),
    /** Go-live C1: the name and the code of an ordered medicine must be the same medicine. */
    ORDERED_DRUG_IDENTITY(ClinicalRuleArea.PRESCRIBING),
    /** Owner decision 2026-12-24: the strength in an order's name and its catalogue item's must agree; a contradiction is never signed. */
    ORDERED_STRENGTH_AGREEMENT(ClinicalRuleArea.PRESCRIBING),
    /** QA R101-02: the ordered route must fit the product's form (an injectable is not ordered by mouth without a reason). */
    ROUTE_FORM_CONSISTENCY(ClinicalRuleArea.PRESCRIBING),
    /** Go-live C1: the nurse station’s per-vital limits (a platform convention, not a published scale). */
    VITAL_SIGN_LIMITS(ClinicalRuleArea.VITALS),
    /** Owner decision 2026-11-06: routine vitals of a stable inpatient are due every 2 hours. */
    ROUTINE_VITALS_INTERVAL(ClinicalRuleArea.VITALS),
    /** Owner decision 2026-11-02: the minimum gap between two doses; an as-needed order uses the prescriber’s interval. */
    DOSE_MINIMUM_INTERVAL(ClinicalRuleArea.PRESCRIBING),
    /** Go-live C1: which measures apply to which patient (fundal height, head circumference). */
    PATIENT_MEASURE_PLAUSIBILITY(ClinicalRuleArea.VITALS),
    /** Go-live C1: how a laboratory value is graded low, high or critical against its test’s ranges. */
    LAB_RESULT_GRADING(ClinicalRuleArea.LAB),
    /** Owner decision 2026-10-28: a controlled medicine needs two-factor verification and its co-signature. */
    CONTROLLED_SUBSTANCE_SAFEGUARDS(ClinicalRuleArea.PRESCRIBING),
    /** Go-live C1: first expired, first out; taking a later-dated lot needs a reason. */
    FEFO_LOT_SELECTION(ClinicalRuleArea.PRESCRIBING),
    /** QA D6501 (2026-12-06): clinicians enter results only for bedside (point-of-care) tests; the rest is the laboratory's. */
    LAB_RESULT_ENTRY_POINT_OF_CARE(ClinicalRuleArea.LAB),
    /** QA r115 (2026-12-23): sedation, regional or general anaesthesia, or surgery starts with a consent or a reason. */
    PROCEDURE_CONSENT_TO_START(ClinicalRuleArea.RECORDS),
    /** QA r117 (2026-12-24): a prescription-only medicine is sold at the counter against a recorded paper prescription. */
    COUNTER_SALE_PAPER_PRESCRIPTION(ClinicalRuleArea.PRESCRIBING);

    private final ClinicalRuleArea area;

    ClinicalRuleSetKey(ClinicalRuleArea area) {
        this.area = area;
    }

    /** The part of the product a reader knows this rule set by (the screen shows it instead of class names). */
    public ClinicalRuleArea area() {
        return area;
    }
}
