package com.example.hms.controller;

import com.example.hms.config.PreAuthorizeMatcherPairingTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The guard drift a hand-audit kept re-finding, as a ratchet (tasklist
 * "Standing platform debt": the guard drift this keeps re-finding needs a
 * ratchet, not another hand-audit): roughly 280 guards list DOCTOR and NURSE
 * together and a minority list DOCTOR without NURSE, with controllers carrying
 * both shapes. {@code NurseReadAccessTest} pins four endpoints by hand and
 * cannot see the rest.
 *
 * <p>Every handler whose effective {@code @PreAuthorize} (method, else class)
 * admits DOCTOR but not NURSE is listed below with its controller's reason.
 * A new such handler fails this test until it is listed — the decision "a
 * nurse may not" is made on purpose, not by copying a neighbour's guard — and
 * a listed handler that no longer has the shape must be removed.
 */
class GuardDriftRatchetTest {

    private static final String ROLE_DOCTOR = "ROLE_DOCTOR";
    private static final String ROLE_NURSE = "ROLE_NURSE";

    /** "Controller.method" → why DOCTOR without NURSE. */
    private static final Map<String, String> DOCTOR_WITHOUT_NURSE = doctorWithoutNurse();

    @Test
    @DisplayName("a guard admitting DOCTOR but not NURSE is a listed decision, never a copied neighbour")
    void doctorWithoutNurseIsADecision() {
        Set<String> found = new TreeSet<>();
        for (Class<?> controller : controllers()) {
            PreAuthorize classGuard = AnnotatedElementUtils.findMergedAnnotation(controller, PreAuthorize.class);
            for (Method method : controller.getDeclaredMethods()) {
                if (AnnotatedElementUtils.findMergedAnnotation(method, RequestMapping.class) == null) {
                    continue;
                }
                PreAuthorize guard = AnnotatedElementUtils.findMergedAnnotation(method, PreAuthorize.class);
                if (guard == null) {
                    guard = classGuard;
                }
                if (guard == null) {
                    continue;
                }
                Set<String> roles = PreAuthorizeMatcherPairingTest.rolesAdmittedBy(guard.value());
                if (roles.contains(ROLE_DOCTOR) && !roles.contains(ROLE_NURSE)) {
                    found.add(controller.getSimpleName() + "." + method.getName());
                }
            }
        }
        assertThat(found).as("the scan reached the guards").isNotEmpty();

        Set<String> unlisted = new TreeSet<>(found);
        unlisted.removeAll(DOCTOR_WITHOUT_NURSE.keySet());
        Set<String> stale = new TreeSet<>(DOCTOR_WITHOUT_NURSE.keySet());
        stale.removeAll(found);
        assertThat(unlisted)
            .as("guards admitting DOCTOR but not NURSE, not listed: add NURSE, or list the handler with its reason")
            .isEmpty();
        assertThat(stale).as("listed handlers that no longer have the shape: remove them").isEmpty();
        DOCTOR_WITHOUT_NURSE.forEach((handler, reason) -> assertThat(reason).as(handler).isNotBlank());
    }

    private static final String MEDICATION_CATALOG_DECISION_REASON =
        "The catalogue's approval circuit: a pharmacist or the médecin-chef decides (MedicationCatalogApprovalPolicy);"
            + " the queue and history are read by those who propose and decide, never by nursing";
    private static final String ADMISSIONCONTROLLER_REASON =
        "Admission, discharge and order-set orders are an ordering physician act";
    private static final String ADMISSIONORDERSETCONTROLLER_REASON =
        "Applying an admission order set is an ordering physician act";
    private static final String APPOINTMENTCONTROLLER_REASON =
        "The doctor's own schedule (the path is the doctor role's)";
    private static final String BILLINGINVOICECONTROLLER_REASON =
        "Billing read, not a nursing surface; as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String BIRTHPLANCONTROLLER_REASON =
        "Provider review and deletion of a birth plan; maternity cluster (c) as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String CONSULTATIONCONTROLLER_REASON =
        "Consultations are addressed to and worked by the consulting physician; (b) as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String DIGITALSIGNATURECONTROLLER_REASON =
        "Revoking a signature and its audit trail belong to the signer";
    private static final String DISCHARGEAPPROVALCONTROLLER_REASON =
        "Discharge approval is a physician act";
    private static final String DISCHARGESUMMARYCONTROLLER_REASON =
        "Authoring and finalising the discharge summary is a physician act";
    private static final String DISPENSECONTROLLER_REASON =
        "Prescriber-facing pharmacy read; the pharmacy files are owned by another PR of this batch";
    private static final String ENCOUNTERCONTROLLER_REASON =
        "Starting an encounter as the attending and co-signing a note are physician acts";
    private static final String GENERALREFERRALCONTROLLER_REASON =
        "Referrals are addressed to and worked by the receiving provider";
    private static final String IMAGINGORDERCONTROLLER_REASON =
        "The ordering provider's signature and status transitions";
    private static final String IMAGINGEXAM_REASON =
        "Policy rule 3: whoever runs the exam (imaging technician, radiologist, doctor) checks the patient in and"
            + " records how it went; a nurse reads the order";
    private static final String IMAGINGSTUDYIMAGECONTROLLER_REASON =
        "V316: a study's key images are added or removed by those who author its report (radiologist, doctor); a nurse reads them";
    private static final String IMAGINGRESULTCONTROLLER_REASON =
        "Report authoring, signing and critical-result acknowledgement by the reading or ordering physician";
    private static final String LABRESULTCONTROLLER_REASON =
        "Result sign-off by the ordering physician (#724)";
    private static final String MATERNALHISTORYCONTROLLER_REASON =
        "Risk scoring and review sign-off; maternity cluster (c) as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String MECONTROLLER_REASON =
        "The physician's own dashboard panels; /critical-alerts is question (a) as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String MEDICATIONHISTORYCONTROLLER_REASON =
        "Pharmacy fills; the pharmacy files are owned by another PR of this batch";
    private static final String ORDER_REVIEW_REASON =
        "A held order is decided on current prescribing authority, by the user's ruling; a nurse's role is not that";
    private static final String MORTALITYCONTROLLER_REASON =
        "Certifying and amending a death record is a physician act";
    private static final String OBGYNREFERRALCONTROLLER_REASON =
        "The OB/GYN referral workflow of the referring and receiving physicians; maternity cluster (c) as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String PATIENTCONTROLLER_REASON =
        "Diagnoses are made by physicians; the doctor record and timeline are the physician's own views";
    private static final String PRESCRIPTIONCONTROLLER_REASON =
        "Signing, co-signing and resolving a clarification are prescribing acts";
    private static final String ROIWORKLISTCONTROLLER_REASON =
        "Release-of-information decisions; as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";
    private static final String STOCKOUTROUTINGCONTROLLER_REASON =
        "Prescriber-facing pharmacy read; the pharmacy files are owned by another PR of this batch";
    private static final String TRANSFUSIONCONTROLLER_REASON =
        "Ordering blood is a prescriber act (TransfusionController.PRESCRIBER)";
    private static final String TREATMENTCONTROLLER_REASON =
        "Treatment authoring is a physician act";
    private static final String TREATMENTPLANCONTROLLER_REASON =
        "Physician review of a treatment plan";
    private static final String SAFEGUARDINGREVIEWCONTROLLER_REASON =
        "Recording the documented safeguarding review is the responsible clinician's act (doctor or surgeon); nurses and midwives read it. Provisional rule 2026-11-14 (r53), pending the obstetric and child-protection leads' approval";
    private static final String ULTRASOUNDCONTROLLER_REASON =
        "Ultrasound ordering and reporting; maternity cluster (c) as found 2026-09-26, pending the clinical decision in tasklist \"Nurse/midwife read drift\"";

    private static final String MINOR_RELEASE_REASON =
        "Policy 2026-11-20 (provisional, Loi 030-2008 art. 17-18): a minor's sensitive result is disclosed to a"
            + " parent after counselling by the clinician who has care of the patient, a doctor or a midwife;"
            + " a nurse does not make that disclosure";

    private static Map<String, String> doctorWithoutNurse() {
        Map<String, String> listed = new TreeMap<>();
        listed.put("AdmissionController.admitPatient",
            "Doctor and midwife only (policy 2: a midwife admits a woman in labour, the service refuses her any other type); nurses never admit, QA D84");
        listed.put("AdmissionController.cancelAdmission", ADMISSIONCONTROLLER_REASON);
        // QA R117: the open alerts the discharge asks to confirm, for whoever may discharge.
        listed.put("AdmissionController.getOpenAlerts", ADMISSIONCONTROLLER_REASON);
        listed.put("DischargeApprovalController.getOpenAlerts", DISCHARGEAPPROVALCONTROLLER_REASON);
        // QA D4102 (r81): the register of unresolved urgent alerts is the hospital administrator's and the
        // médecin-chef's (the service keeps that one doctor); a nurse reads her own alerts on /urgent-alerts/mine.
        listed.put("UrgentAlertController.incidents",
            "The incident register: the hospital administrator and the médecin-chef only; nurses read their own alerts");
        // QA D6007 (r94): whether that register opens for the caller, asked before the menu offers it; same readers.
        listed.put("UrgentAlertController.incidentsAccess",
            "Whether the incident register opens for the caller: the same readers as the register itself");
        // Go-live D2 (V385): the médecin-chef approves dose limits (and formulary entries where the hospital
        // has no pharmacist); the policy narrows the doctors to that one. Nurses neither propose nor decide.
        listed.put("MedicationCatalogController.approve", MEDICATION_CATALOG_DECISION_REASON);
        listed.put("MedicationCatalogController.reject", MEDICATION_CATALOG_DECISION_REASON);
        listed.put("MedicationCatalogController.listVersions", MEDICATION_CATALOG_DECISION_REASON);
        listed.put("MedicationCatalogController.history", MEDICATION_CATALOG_DECISION_REASON);
        listed.put("MinorResultReleaseController.overview", MINOR_RELEASE_REASON);
        listed.put("MinorResultReleaseController.markGuardianVerified", MINOR_RELEASE_REASON);
        listed.put("MinorResultReleaseController.release", MINOR_RELEASE_REASON);
        listed.put("LaborController.transferEpisode",
            "Labour transfer (provisional rule, 2026-11-12): only those who may admit a labour (doctor, midwife under policy 2) hand one to another hospital; nurses never admit");
        listed.put("LaborController.recordArrivalWithoutHandover",
            "Labour transfer (provisional rule, 2026-11-12): recording an arrival without handover opens a labour episode, which only those who may admit a labour (doctor, midwife under policy 2) do");
        listed.put("AdmissionController.createOrderSet", ADMISSIONCONTROLLER_REASON);
        listed.put("AdmissionController.deactivateOrderSet", ADMISSIONCONTROLLER_REASON);
        listed.put("AdmissionController.dischargePatient", ADMISSIONCONTROLLER_REASON);
        listed.put("AdmissionOrderSetController.apply", ADMISSIONORDERSETCONTROLLER_REASON);
        listed.put("AppointmentController.getAppointmentsByDoctorIdForDoctorRole", APPOINTMENTCONTROLLER_REASON);
        listed.put("BillingInvoiceController.getInvoicesByPatientId", BILLINGINVOICECONTROLLER_REASON);
        listed.put("BirthPlanController.deleteBirthPlan", BIRTHPLANCONTROLLER_REASON);
        listed.put("BirthPlanController.getPendingReviews", BIRTHPLANCONTROLLER_REASON);
        listed.put("BirthPlanController.providerReview", BIRTHPLANCONTROLLER_REASON);
        listed.put("ConsultationController.acknowledgeConsultation", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.completeConsultation", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.declineConsultation", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.getConsultationsAssignedTo", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.getConsultationsForHospital", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.getMyConsultations", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.getPendingConsultations", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.scheduleConsultation", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.startConsultation", CONSULTATIONCONTROLLER_REASON);
        listed.put("ConsultationController.updateConsultation", CONSULTATIONCONTROLLER_REASON);
        listed.put("DigitalSignatureController.getSignatureAuditTrail", DIGITALSIGNATURECONTROLLER_REASON);
        listed.put("DigitalSignatureController.revokeSignature", DIGITALSIGNATURECONTROLLER_REASON);
        listed.put("DischargeApprovalController.approve", DISCHARGEAPPROVALCONTROLLER_REASON);
        listed.put("DischargeApprovalController.getPendingForHospital", DISCHARGEAPPROVALCONTROLLER_REASON);
        listed.put("DischargeApprovalController.reject", DISCHARGEAPPROVALCONTROLLER_REASON);
        listed.put("DischargeSummaryController.createDischargeSummary", DISCHARGESUMMARYCONTROLLER_REASON);
        listed.put("DischargeSummaryController.deleteDischargeSummary", DISCHARGESUMMARYCONTROLLER_REASON);
        listed.put("DischargeSummaryController.finalizeDischargeSummary", DISCHARGESUMMARYCONTROLLER_REASON);
        listed.put("DischargeSummaryController.getDischargeSummariesByProvider", DISCHARGESUMMARYCONTROLLER_REASON);
        listed.put("DischargeSummaryController.getUnfinalizedDischargeSummaries", DISCHARGESUMMARYCONTROLLER_REASON);
        listed.put("DischargeSummaryController.updateDischargeSummary", DISCHARGESUMMARYCONTROLLER_REASON);
        listed.put("DispenseController.listByPrescription", DISPENSECONTROLLER_REASON);
        listed.put("EncounterController.cosignEncounterNote", ENCOUNTERCONTROLLER_REASON);
        listed.put("EncounterController.issueMedicalCertificate",
            "QA D961: a medical certificate or sick-leave note is signed by the licensed physician who examined the patient");
        listed.put("EncounterController.startEncounter", ENCOUNTERCONTROLLER_REASON);
        listed.put("GeneralReferralController.acknowledgeReferral", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.completeReferral", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.getOverdueReferrals", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.getReferralsByHospital", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.getReferralsByReceivingProvider", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.rejectReferral", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.scheduleReferral", GENERALREFERRALCONTROLLER_REASON);
        listed.put("GeneralReferralController.startReferral", GENERALREFERRALCONTROLLER_REASON);
        listed.put("ImagingOrderController.captureSignature", IMAGINGORDERCONTROLLER_REASON);
        // Provisional rule 1: the status endpoint's roles record the pre-authorisation number of a study they may start.
        listed.put("ImagingOrderController.recordAuthorization", IMAGINGORDERCONTROLLER_REASON);
        listed.put("ImagingOrderController.updateStatus", IMAGINGORDERCONTROLLER_REASON);
        listed.put("ImagingOrderController.checkIn", IMAGINGEXAM_REASON);
        listed.put("ImagingOrderController.recordExam", IMAGINGEXAM_REASON);
        listed.put("ImagingResultController.acknowledgeCriticalResult", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingResultController.createReport", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingResultController.getReportsByHospital", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingResultController.getReportsToSign", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingResultController.signReport", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingResultController.updateReport", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingResultController.updateReportStatus", IMAGINGRESULTCONTROLLER_REASON);
        listed.put("ImagingStudyImageController.delete", IMAGINGSTUDYIMAGECONTROLLER_REASON);
        listed.put("ImagingStudyImageController.upload", IMAGINGSTUDYIMAGECONTROLLER_REASON);
        listed.put("ImagingStudyImageController.updateCaption", IMAGINGSTUDYIMAGECONTROLLER_REASON);
        listed.put("ImagingStudyImageController.withdraw", IMAGINGSTUDYIMAGECONTROLLER_REASON);
        listed.put("LabResultController.signLabResult", LABRESULTCONTROLLER_REASON);
        listed.put("MaternalHistoryController.calculateRiskScore", MATERNALHISTORYCONTROLLER_REASON);
        listed.put("MaternalHistoryController.getPendingReview", MATERNALHISTORYCONTROLLER_REASON);
        listed.put("MaternalHistoryController.getRequiringSpecialistReferral", MATERNALHISTORYCONTROLLER_REASON);
        listed.put("MaternalHistoryController.markAsReviewed", MATERNALHISTORYCONTROLLER_REASON);
        listed.put("MeController.getCriticalAlerts", MECONTROLLER_REASON);
        listed.put("MeController.getCriticalStrip", MECONTROLLER_REASON);
        listed.put("MeController.getInbox", MECONTROLLER_REASON);
        listed.put("MeController.getInboxCounts", MECONTROLLER_REASON);
        listed.put("MeController.getOnCallStatus", MECONTROLLER_REASON);
        listed.put("MeController.getPatientFlow", MECONTROLLER_REASON);
        listed.put("MeController.getRecentPatients", MECONTROLLER_REASON);
        listed.put("MeController.getResultReviewQueue", MECONTROLLER_REASON);
        listed.put("MeController.getRoomedPatients", MECONTROLLER_REASON);
        listed.put("MeController.getWorklist", MECONTROLLER_REASON);
        listed.put("MedicationHistoryController.createPharmacyFill", MEDICATIONHISTORYCONTROLLER_REASON);
        listed.put("MedicationHistoryController.updatePharmacyFill", MEDICATIONHISTORYCONTROLLER_REASON);
        listed.put("MortalityController.amendDeathRecord", MORTALITYCONTROLLER_REASON);
        listed.put("OrderReviewHoldController.continueOrder", ORDER_REVIEW_REASON);
        listed.put("OrderReviewHoldController.replaceOrder", ORDER_REVIEW_REASON);
        listed.put("OrderReviewHoldController.stopOrder", ORDER_REVIEW_REASON);
        listed.put("MortalityController.disputeDeath", "The user's ruling: only a doctor at that hospital disputes a recorded death");
        listed.put("MortalityController.recordDeath", MORTALITYCONTROLLER_REASON);
        listed.put("MortalityController.markEnteredInError",
            "Finding MO3: withdrawing a recorded death is the act of a physician of the hospital or of the clinician who certified it");
        listed.put("SafeguardingReviewController.record", SAFEGUARDINGREVIEWCONTROLLER_REASON);
        listed.put("ObgynReferralController.acknowledgeReferral", OBGYNREFERRALCONTROLLER_REASON);
        listed.put("ObgynReferralController.addMessage", OBGYNREFERRALCONTROLLER_REASON);
        // QA D1026: the cancel admits exactly the create's roles (midwife, doctor), so its author may withdraw it.
        listed.put("ObgynReferralController.cancelReferral", OBGYNREFERRALCONTROLLER_REASON);
        listed.put("ObgynReferralController.completeReferral", OBGYNREFERRALCONTROLLER_REASON);
        listed.put("ObgynReferralController.createReferral", OBGYNREFERRALCONTROLLER_REASON);
        listed.put("ObgynReferralController.getReferralsForObgyn", OBGYNREFERRALCONTROLLER_REASON);
        // QA r127 A-02: the queue of referrals no doctor has taken yet is the doctors' worklist (and the referring
        // midwife's view of it); a nurse reads a referral by patient, as before.
        listed.put("ObgynReferralController.getReferralsAwaitingObgyn", OBGYNREFERRALCONTROLLER_REASON);
        listed.put("ObgynReferralController.startReferral", OBGYNREFERRALCONTROLLER_REASON);
        listed.put("PatientController.createPatientDiagnosis", PATIENTCONTROLLER_REASON);
        listed.put("PatientController.getDoctorRecord", PATIENTCONTROLLER_REASON);
        listed.put("PatientController.getDoctorTimeline", PATIENTCONTROLLER_REASON);
        listed.put("PatientController.updatePatientDiagnosis", PATIENTCONTROLLER_REASON);
        // Policy 4: a nurse never releases an allergy conflict by role alone; prescribing authority, as /sign.
        listed.put("PrescriptionController.allergyConflict", PRESCRIPTIONCONTROLLER_REASON);
        listed.put("PrescriptionController.allergyReview", PRESCRIPTIONCONTROLLER_REASON);
        listed.put("PrescriptionController.cosign", PRESCRIPTIONCONTROLLER_REASON);
        listed.put("PrescriptionController.markSmsSensitive",
            "Only the recorded prescriber or signer may restrict sharing of a signed order");
        listed.put("PrescriptionController.pediatricDoseReview",
            "QA D1096: the paediatric dose review the decision support asks of 'a pharmacist or physician'; a nurse does not judge a dose");
        listed.put("PrescriptionController.ordonnance",
            "QA D3054: the ordonnance handed to the patient carries the signing prescriber's signature line");
        listed.put("PrescriptionController.resolveClarification", PRESCRIPTIONCONTROLLER_REASON);
        listed.put("PrescriptionController.sign", PRESCRIPTIONCONTROLLER_REASON);
        listed.put("RoiWorklistController.deny", ROIWORKLISTCONTROLLER_REASON);
        listed.put("RoiWorklistController.fulfil", ROIWORKLISTCONTROLLER_REASON);
        listed.put("StockOutRoutingController.listByPrescription", STOCKOUTROUTINGCONTROLLER_REASON);
        listed.put("TransfusionController.cancelRequest", TRANSFUSIONCONTROLLER_REASON);
        listed.put("TransfusionController.createRequest", TRANSFUSIONCONTROLLER_REASON);
        // V380: a physician countersigns the O positive order and decides on anti-D or exchange; never a nurse.
        listed.put("TransfusionController.countersignPositiveRelease",
            "The countersignature of an emergency O positive release is a physician's (or the laboratory director's)");
        // V381: the countersignature of an incompatible release takes the decision a physician would have taken.
        listed.put("TransfusionController.countersignIncompatibleRelease",
            "The countersignature of an incompatible release is a physician's (or the laboratory director's)");
        listed.put("TransfusionController.recordPositiveFollowUp",
            "The anti-D or exchange decision after an RhD positive exposure is a physician act");
        listed.put("TreatmentController.createTreatment", TREATMENTCONTROLLER_REASON);
        listed.put("TreatmentController.updateTreatment", TREATMENTCONTROLLER_REASON);
        listed.put("TreatmentPlanController.addReview", TREATMENTPLANCONTROLLER_REASON);
        listed.put("UltrasoundController.cancelOrder", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.createOrUpdateReport", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.createOrder", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.getHighRiskOrders", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.getOrdersByHospitalId", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.getPendingOrders", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.getReportsRequiringFollowUp", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.getReportsWithAnomalies", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.markPatientNotified", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.markReportReviewed", ULTRASOUNDCONTROLLER_REASON);
        listed.put("UltrasoundController.updateOrder", ULTRASOUNDCONTROLLER_REASON);
        return listed;
    }

    private static List<Class<?>> controllers() {
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        CachingMetadataReaderFactory factory = new CachingMetadataReaderFactory(resolver);
        List<Class<?>> found = new ArrayList<>();
        try {
            for (Resource resource : resolver.getResources("classpath*:com/example/hms/**/*.class")) {
                MetadataReader reader = factory.getMetadataReader(resource);
                String className = reader.getClassMetadata().getClassName();
                if (className.endsWith("Test") || className.endsWith("IT") || className.contains("$")) {
                    continue;
                }
                if (reader.getAnnotationMetadata().hasAnnotation(RestController.class.getName())) {
                    found.add(Class.forName(className));
                }
            }
        } catch (IOException | ClassNotFoundException e) {
            throw new IllegalStateException(e);
        }
        return found;
    }
}
