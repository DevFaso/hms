package com.example.hms.service.support;

import com.example.hms.service.PatientDose;
import com.example.hms.payload.dto.GeneralReferralResponseDTO;
import com.example.hms.payload.dto.PatientConsentResponseDTO;
import com.example.hms.payload.dto.consultation.ConsultationResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingReportResponseDTO;
import com.example.hms.payload.dto.lab.PatientLabResultResponseDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyClaimResponseDTO;
import com.example.hms.payload.dto.procedure.ProcedureOrderResponseDTO;
import com.example.hms.payload.dto.ultrasound.UltrasoundOrderResponseDTO;
import com.example.hms.payload.dto.ultrasound.UltrasoundReportResponseDTO;

/**
 * QA D1960: what a patient, or a proxy reading for one, receives of an order-type record. The staff
 * DTOs carry the care team's working text (workflow and scheduling notes, the pre-authorisation, why
 * a duplicate warning was overridden, contrast-allergy details, why an order was cancelled or a
 * consult declined, review notes), and a patient read used to send them whole.
 *
 * <p>The orders a patient attends (imaging, procedure, ultrasound) are rebuilt from a list of the
 * fields the patient needs: the study, the body part, the status, when and where to come, who
 * ordered it. A field added to the staff DTO later stays off the patient's copy until someone adds
 * it here. The records the patient portal already shows field by field (referrals, consultations,
 * consents) lose their staff-only fields instead, so the portal keeps what it reads.
 *
 * <p>{@code PatientReachableStaffFieldGuardTest} fills every field of every view's input and fails
 * when a staff-only field comes out, and fails when a patient-reachable endpoint returns a type with a
 * staff-only field that is neither projected here nor listed as the patient's by design.
 */
public final class PatientSafeView {

    private PatientSafeView() {
    }

    /** An imaging order as its patient reads it: the study and the appointment, no working notes. */
    public static ImagingOrderResponseDTO imagingOrder(ImagingOrderResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        return ImagingOrderResponseDTO.builder()
            .id(staff.getId())
            .patientId(staff.getPatientId())
            .patientDisplayName(staff.getPatientDisplayName())
            .patientMrn(staff.getPatientMrn())
            .hospitalId(staff.getHospitalId())
            .hospitalName(staff.getHospitalName())
            .modality(staff.getModality())
            .studyType(staff.getStudyType())
            .bodyRegion(staff.getBodyRegion())
            .laterality(staff.getLaterality())
            .status(staff.getStatus())
            .scheduledDate(staff.getScheduledDate())
            .scheduledTime(staff.getScheduledTime())
            .appointmentLocation(staff.getAppointmentLocation())
            .orderedAt(staff.getOrderedAt())
            .orderingProviderName(staff.getOrderingProviderName())
            .encounterId(staff.getEncounterId())
            .cancelledAt(staff.getCancelledAt())
            .completedAt(staff.getCompletedAt())
            .updatedAt(staff.getUpdatedAt())
            .build();
    }

    /**
     * A released imaging report as its patient reads it: the read itself (technique, findings,
     * impression, recommendations) and who signed it, without the status trail, the lock, the
     * signature value, the critical-result escalation or the measurement and attachment working set.
     */
    public static ImagingReportResponseDTO imagingReport(ImagingReportResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        return ImagingReportResponseDTO.builder()
            .id(staff.getId())
            .imagingOrderId(staff.getImagingOrderId())
            .patientId(staff.getPatientId())
            .patientDisplayName(staff.getPatientDisplayName())
            .patientMrn(staff.getPatientMrn())
            .hospitalId(staff.getHospitalId())
            .reportNumber(staff.getReportNumber())
            .reportStatus(staff.getReportStatus())
            .reportVersion(staff.getReportVersion())
            .latestVersion(staff.getLatestVersion())
            .modality(staff.getModality())
            .bodyRegion(staff.getBodyRegion())
            .reportTitle(staff.getReportTitle())
            .interpretingProviderName(staff.getInterpretingProviderName())
            .signedByName(staff.getSignedByName())
            .performedAt(staff.getPerformedAt())
            .completedAt(staff.getCompletedAt())
            .signedAt(staff.getSignedAt())
            .technique(staff.getTechnique())
            .findings(staff.getFindings())
            .impression(staff.getImpression())
            .recommendations(staff.getRecommendations())
            .comparisonStudies(staff.getComparisonStudies())
            .contrastAdministered(staff.getContrastAdministered())
            .signed(staff.getSigned())
            .updatedAt(staff.getUpdatedAt())
            // QA D2643 (r65): the printed sheet names the hospital, the patient and the prescriber.
            .hospitalName(staff.getHospitalName())
            .hospitalAddress(staff.getHospitalAddress())
            .patientDateOfBirth(staff.getPatientDateOfBirth())
            .orderingProviderName(staff.getOrderingProviderName())
            .orderedAt(staff.getOrderedAt())
            .build();
    }

    /** A procedure order as its patient reads it: the procedure and the appointment, no clinical notes. */
    public static ProcedureOrderResponseDTO procedureOrder(ProcedureOrderResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        // Through the patient type: the staff type's primitive flags would go out as a wrong "false".
        return com.example.hms.payload.dto.portal.PatientProcedureOrderDTO.of(ProcedureOrderResponseDTO.builder()
            .id(staff.getId())
            .patientId(staff.getPatientId())
            .patientName(staff.getPatientName())
            .patientMrn(staff.getPatientMrn())
            .hospitalId(staff.getHospitalId())
            .hospitalName(staff.getHospitalName())
            .encounterId(staff.getEncounterId())
            .procedureCode(staff.getProcedureCode())
            .procedureName(staff.getProcedureName())
            .procedureCategory(staff.getProcedureCategory())
            .laterality(staff.getLaterality())
            .scheduledDatetime(staff.getScheduledDatetime())
            .estimatedDurationMinutes(staff.getEstimatedDurationMinutes())
            .status(staff.getStatus())
            .orderedAt(staff.getOrderedAt())
            .orderingProviderName(staff.getOrderingProviderName())
            .cancelledAt(staff.getCancelledAt())
            .completedAt(staff.getCompletedAt())
            .createdAt(staff.getCreatedAt())
            .updatedAt(staff.getUpdatedAt())
            .build());
    }

    /**
     * An ultrasound order as its patient reads it: the scan and the appointment, and its report
     * through {@link #ultrasoundReport} (the caller has already left out a report not released).
     */
    public static UltrasoundOrderResponseDTO ultrasoundOrder(UltrasoundOrderResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        // Through the patient type: the staff type's primitive flags would go out as a wrong "false".
        return com.example.hms.payload.dto.portal.PatientUltrasoundOrderDTO.of(UltrasoundOrderResponseDTO.builder()
            .id(staff.getId())
            .patientId(staff.getPatientId())
            .patientDisplayName(staff.getPatientDisplayName())
            .patientMrn(staff.getPatientMrn())
            .hospitalId(staff.getHospitalId())
            .hospitalName(staff.getHospitalName())
            .scanType(staff.getScanType())
            .status(staff.getStatus())
            .orderedDate(staff.getOrderedDate())
            .orderedBy(staff.getOrderedBy())
            .scheduledDate(staff.getScheduledDate())
            .scheduledTime(staff.getScheduledTime())
            .appointmentLocation(staff.getAppointmentLocation())
            .report(ultrasoundReport(staff.getReport()))
            .cancelledAt(staff.getCancelledAt())
            .createdAt(staff.getCreatedAt())
            .updatedAt(staff.getUpdatedAt())
            .build());
    }

    /** A released ultrasound report as its patient reads it: the provider's review notes come off. */
    public static UltrasoundReportResponseDTO ultrasoundReport(UltrasoundReportResponseDTO staff) {
        if (staff != null) {
            staff.setProviderReviewNotes(null);
        }
        return staff;
    }

    /**
     * A referral as its patient reads it: the receiving clinician's acknowledgement note, why it was
     * cancelled, the insurer's authorisation number, the triage score and the integration metadata
     * come off. The reason for the referral and the follow-up advice are the patient's.
     */
    public static GeneralReferralResponseDTO referral(GeneralReferralResponseDTO staff) {
        if (staff != null) {
            staff.setAcknowledgementNotes(null);
            staff.setCancellationReason(null);
            staff.setInsuranceAuthNumber(null);
            staff.setPriorityScore(null);
            staff.setMetadata(null);
        }
        return staff;
    }

    /**
     * A consultation as its patient reads it: why the consultant declined it or why it was cancelled
     * is between the clinicians. The consultant's text before completion is withheld separately
     * ({@code ConsultationServiceImpl.asReadByPatient}, D1910).
     */
    public static ConsultationResponseDTO consultation(ConsultationResponseDTO staff) {
        if (staff != null) {
            staff.setDeclineReason(null);
            staff.setCancellationReason(null);
            // The requester is named; the account id behind the name is the hospital's key.
            staff.setAuthorUserId(null);
        }
        return staff;
    }

    /**
     * QA D5041 / D1960: a pharmacy claim as its patient reads it. The claim's net amount and what returns took off it
     * stay; the adjustment trail (each change with its reason and the claim status it was recorded at) is the pharmacy
     * and payer desks' working record and stays on the staff read. Whether the claim's own free text is staff-only is
     * the open billing question (D1960 follow-up) and is left as it was.
     */
    public static PharmacyClaimResponseDTO pharmacyClaim(PharmacyClaimResponseDTO staff) {
        if (staff != null) {
            staff.setAdjustments(null);
            // What the hospital owes the payer back is between them.
            staff.setCreditDue(null);
            staff.setCreditClearedAt(null);
            // Which staff account submitted the claim is the pharmacy's record.
            staff.setSubmittedBy(null);
        }
        return staff;
    }

    /**
     * A laboratory result as its patient, or a proxy reading for one, reads it: the test, the value,
     * the reference range, the grade, who ordered it and which hospital resulted it. The laboratory's
     * own comment on the result and the name of the technologist who performed it are the laboratory's
     * working record and stay on the staff read (data minimisation; the web portal shows neither).
     */
    public static PatientLabResultResponseDTO labResult(PatientLabResultResponseDTO staff) {
        if (staff != null) {
            staff.setNotes(null);
            staff.setPerformedBy(null);
        }
        return staff;
    }

    /**
     * A visit as its patient reads it (data minimisation): what the visit was, when and where, who saw
     * the patient, why, its status, the discharge text written for the patient and the signed note.
     * Rebuilt from that list, so a field added to the staff DTO later stays off the patient's copy:
     * the visit's working notes, the booking's desk notes, the desk's complaint, the triage score and
     * room, the flow timestamps, the clinician's ids and contact details, the patient's own contact
     * fields and the audit fields stay on the staff read. The caller has already reduced the note
     * to the signed entry; {@link #encounterNote} (idempotent) takes its ceremony off here too.
     */
    public static com.example.hms.payload.dto.EncounterResponseDTO encounter(
            com.example.hms.payload.dto.EncounterResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        return com.example.hms.payload.dto.EncounterResponseDTO.builder()
            .id(staff.getId())
            .code(staff.getCode())
            .patientId(staff.getPatientId())
            .patientName(staff.getPatientName())
            .staffName(staff.getStaffName())
            .departmentId(staff.getDepartmentId())
            .departmentName(staff.getDepartmentName())
            .hospitalId(staff.getHospitalId())
            .hospitalName(staff.getHospitalName())
            .hospitalAddress(staff.getHospitalAddress())
            .hospitalEmail(staff.getHospitalEmail())
            .hospitalPhoneNumber(staff.getHospitalPhoneNumber())
            .appointmentId(staff.getAppointmentId())
            .admissionId(staff.getAdmissionId())
            .appointmentReason(staff.getAppointmentReason())
            .appointmentStatus(staff.getAppointmentStatus())
            .appointmentType(staff.getAppointmentType())
            .appointmentDate(staff.getAppointmentDate())
            .encounterType(staff.getEncounterType())
            .status(staff.getStatus())
            .encounterDate(staff.getEncounterDate())
            .arrivalTimestamp(staff.getArrivalTimestamp())
            .chiefComplaint(staff.getChiefComplaint())
            .checkoutTimestamp(staff.getCheckoutTimestamp())
            .followUpInstructions(staff.getFollowUpInstructions())
            .dischargeDiagnoses(staff.getDischargeDiagnoses())
            .createdAt(staff.getCreatedAt())
            .updatedAt(staff.getUpdatedAt())
            .note(encounterNote(staff.getNote()))
            .notePendingSignature(staff.getNotePendingSignature())
            .build();
    }

    /**
     * A published visit or discharge summary as its patient reads it (data minimisation): the
     * diagnoses, the course of the stay, the condition and disposition, every instruction written
     * for the patient (activity, diet, wound care, follow-up, warning signs, education, additional
     * notes), the medicines to take, the follow-up visits, the tests still awaited and the
     * equipment to take home. Rebuilt from that list, so a field added to the staff DTO later stays
     * off the patient's copy: the clinician's and the approval's ids, the signature values, the
     * prescriber's notes and reason for a change, who orders and follows up a pending test and how
     * the team is to be notified, the edit flag and the row version stay on the staff read.
     */
    public static com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO dischargeSummary(
            com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        return com.example.hms.payload.dto.discharge.DischargeSummaryResponseDTO.builder()
            .id(staff.getId())
            .patientId(staff.getPatientId())
            .patientName(staff.getPatientName())
            .patientMrn(staff.getPatientMrn())
            .encounterId(staff.getEncounterId())
            .pendingSignature(staff.isPendingSignature())
            .encounterType(staff.getEncounterType())
            .hospitalId(staff.getHospitalId())
            .hospitalName(staff.getHospitalName())
            .dischargingProviderName(staff.getDischargingProviderName())
            .dischargeDate(staff.getDischargeDate())
            .dischargeTime(staff.getDischargeTime())
            // QA r127 A-18: the day the visit began, when it is not the day it was closed.
            .visitStartDate(staff.getVisitStartDate())
            .disposition(staff.getDisposition())
            .dischargeDiagnosis(staff.getDischargeDiagnosis())
            .hospitalCourse(staff.getHospitalCourse())
            .dischargeCondition(staff.getDischargeCondition())
            .activityRestrictions(staff.getActivityRestrictions())
            .dietInstructions(staff.getDietInstructions())
            .woundCareInstructions(staff.getWoundCareInstructions())
            .followUpInstructions(staff.getFollowUpInstructions())
            .warningSigns(staff.getWarningSigns())
            .patientEducationProvided(staff.getPatientEducationProvided())
            .medicationReconciliation(staff.getMedicationReconciliation() == null ? null
                : staff.getMedicationReconciliation().stream().map(PatientSafeView::dischargeMedication).toList())
            .pendingTestResults(staff.getPendingTestResults() == null ? null
                : staff.getPendingTestResults().stream().map(PatientSafeView::awaitedTest).toList())
            .followUpAppointments(staff.getFollowUpAppointments() == null ? null
                : staff.getFollowUpAppointments().stream().map(PatientSafeView::followUpVisit).toList())
            .equipmentAndSupplies(staff.getEquipmentAndSupplies())
            .isFinalized(staff.getIsFinalized())
            .finalizedAt(staff.getFinalizedAt())
            .providerSignatureDateTime(staff.getProviderSignatureDateTime())
            .additionalNotes(staff.getAdditionalNotes())
            .createdAt(staff.getCreatedAt())
            .updatedAt(staff.getUpdatedAt())
            .build();
    }

    private static com.example.hms.payload.dto.discharge.MedicationReconciliationDTO dischargeMedication(
            com.example.hms.payload.dto.discharge.MedicationReconciliationDTO staff) {
        return staff == null ? null : com.example.hms.payload.dto.discharge.MedicationReconciliationDTO.builder()
            .medicationName(staff.getMedicationName())
            .dosage(PatientDose.display(staff.getMedicationName(), staff.getDosage()))
            .route(staff.getRoute())
            .frequency(staff.getFrequency())
            .reconciliationAction(staff.getReconciliationAction())
            .continueAtDischarge(staff.getContinueAtDischarge())
            .patientInstructions(staff.getPatientInstructions())
            .build();
    }

    private static com.example.hms.payload.dto.discharge.PendingTestResultDTO awaitedTest(
            com.example.hms.payload.dto.discharge.PendingTestResultDTO staff) {
        return staff == null ? null : com.example.hms.payload.dto.discharge.PendingTestResultDTO.builder()
            .testType(staff.getTestType())
            .testName(staff.getTestName())
            .orderDate(staff.getOrderDate())
            .expectedResultDate(staff.getExpectedResultDate())
            .build();
    }

    private static com.example.hms.payload.dto.discharge.FollowUpAppointmentDTO followUpVisit(
            com.example.hms.payload.dto.discharge.FollowUpAppointmentDTO staff) {
        return staff == null ? null : com.example.hms.payload.dto.discharge.FollowUpAppointmentDTO.builder()
            .appointmentType(staff.getAppointmentType())
            .providerName(staff.getProviderName())
            .specialty(staff.getSpecialty())
            .appointmentDate(staff.getAppointmentDate())
            .appointmentTime(staff.getAppointmentTime())
            .location(staff.getLocation())
            .phoneNumber(staff.getPhoneNumber())
            .purpose(staff.getPurpose())
            .isConfirmed(staff.getIsConfirmed())
            .confirmationNumber(staff.getConfirmationNumber())
            .specialInstructions(staff.getSpecialInstructions())
            .build();
    }

    /**
     * QA 2026-12-16 Lows: a vital-sign set as its patient (or their proxy) reads it. Who took it is named
     * ({@code recordedByName}) and the nurse's note is the patient's; the recorder's staff id and the
     * role assignment it was taken under are the hospital's internal keys and come off. The DTO omits a
     * null id from its JSON, so the patient's copy has no such key at all.
     */
    public static com.example.hms.payload.dto.PatientVitalSignResponseDTO vitalSign(
            com.example.hms.payload.dto.PatientVitalSignResponseDTO staff) {
        if (staff != null) {
            staff.setRecordedByStaffId(null);
            staff.setRecordedByAssignmentId(null);
        }
        return staff;
    }

    /** QA 2026-12-16 Lows: a family-history entry as its patient reads it: the recorder is named, not keyed. */
    public static com.example.hms.payload.dto.medicalhistory.FamilyHistoryResponseDTO familyHistory(
            com.example.hms.payload.dto.medicalhistory.FamilyHistoryResponseDTO staff) {
        if (staff != null) {
            staff.setRecordedByStaffId(null);
        }
        return staff;
    }

    /** QA 2026-12-16 Lows: the social history as its patient reads it: the recorder is named, not keyed. */
    public static com.example.hms.payload.dto.medicalhistory.SocialHistoryResponseDTO socialHistory(
            com.example.hms.payload.dto.medicalhistory.SocialHistoryResponseDTO staff) {
        if (staff != null) {
            staff.setRecordedByStaffId(null);
        }
        return staff;
    }

    /** A consent as its patient reads it: the embedded chart loses the care team's notes and why it is restricted. */
    public static PatientConsentResponseDTO consent(PatientConsentResponseDTO staff) {
        if (staff != null && staff.getPatient() != null) {
            staff.getPatient().setCareTeamNotes(null);
            staff.getPatient().setChartRestrictionReason(null);
        }
        return staff;
    }

    /**
     * QA D2550 (r65): a signed visit note as its patient (or their proxy) reads it. The staff DTO sent
     * every addendum, the unattested one included, and the browser only hid it. An addendum saved
     * without its author's attestation has no {@code signedAt} and stays with the care team: the same
     * rule as {@code NoteAddenda.signedOnly} on the after-visit summary (#1228). The signature ceremony
     * (algorithm, value, signer and author ids) is the care team's evidence, not the patient's copy.
     */
    public static com.example.hms.payload.dto.EncounterNoteResponseDTO encounterNote(
            com.example.hms.payload.dto.EncounterNoteResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        if (staff.getAddenda() != null) {
            staff.setAddenda(staff.getAddenda().stream()
                .filter(a -> a != null && a.getSignedAt() != null)
                .toList());
        }
        staff.setAuthorUserId(null);
        staff.setSignedByUserId(null);
        staff.setSignatureAlgorithm(null);
        staff.setSignatureValue(null);
        return staff;
    }

    /** A pharmacy payment as its patient reads it: the staff account that took it is the pharmacy's record. */
    public static com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO pharmacyPayment(
            com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO staff) {
        if (staff != null) {
            staff.setReceivedBy(null);
        }
        return staff;
    }

    /** A dose as its patient (or their proxy) reads it: who gave it is named, not keyed. */
    public static com.example.hms.payload.dto.medicalhistory.ImmunizationResponseDTO immunization(
            com.example.hms.payload.dto.medicalhistory.ImmunizationResponseDTO staff) {
        if (staff != null) {
            staff.setAdministeredByStaffId(null);
        }
        return staff;
    }

    /**
     * An approved treatment plan as its patient reads it: the plan itself and who wrote it, by name.
     * The clinicians' review exchange about the plan, the staff record ids and the edit version stay
     * on the staff read.
     */
    public static com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO treatmentPlan(
            com.example.hms.payload.dto.clinical.treatment.TreatmentPlanResponseDTO staff) {
        if (staff != null) {
            staff.setAssignmentId(null);
            staff.setAuthorStaffId(null);
            staff.setAuthorUserId(null);
            staff.setSupervisingStaffId(null);
            staff.setSignOffStaffId(null);
            staff.setVersion(null);
            staff.setReviews(null);
            if (staff.getFollowUps() != null) {
                staff.getFollowUps().forEach(task -> task.setAssignedStaffId(null));
            }
        }
        return staff;
    }

    /**
     * An appointment as its patient (or their proxy) reads it: rebuilt from the fields the patient
     * screens show. The booking's notes, why a status changed, who booked it, contact details and staff
     * record ids stay on the staff read; a field added to the staff DTO later stays off the patient's
     * copy until it is added to {@code PortalAppointmentDTO}.
     */
    public static com.example.hms.payload.dto.portal.PortalAppointmentDTO appointment(
            com.example.hms.payload.dto.AppointmentResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        return com.example.hms.payload.dto.portal.PortalAppointmentDTO.builder()
            .id(staff.getId())
            .patientId(staff.getPatientId())
            .patientName(staff.getPatientName())
            .staffUserId(staff.getStaffUserId())
            .staffName(staff.getStaffName())
            .hospitalId(staff.getHospitalId())
            .hospitalName(staff.getHospitalName())
            .hospitalAddress(staff.getHospitalAddress())
            .departmentId(staff.getDepartmentId())
            .departmentName(staff.getDepartmentName())
            .treatmentName(staff.getTreatmentName())
            .treatmentDescription(staff.getTreatmentDescription())
            .reason(staff.getReason())
            .appointmentDate(staff.getAppointmentDate())
            .startTime(staff.getStartTime())
            .endTime(staff.getEndTime())
            .status(staff.getStatus())
            .upcoming(staff.getUpcoming())
            .preCheckedIn(staff.getPreCheckedIn())
            .preCheckinTimestamp(staff.getPreCheckinTimestamp())
            .createdAt(staff.getCreatedAt())
            .build();
    }

    /**
     * A prescription as its patient reads it: the medicine, how to take it, who prescribed it, where
     * it stands and where to collect it. Rebuilt from the fields the patient screens show, after the
     * clarification exchange has come off ({@code withoutClarificationExchange}); the prescriber's and
     * pharmacist's verification workflow, staff record ids, the decision-support advisories and the
     * patient's contact details stay on the staff read: their keys are absent from the patient's JSON.
     */
    public static com.example.hms.payload.dto.PrescriptionResponseDTO prescription(
            com.example.hms.payload.dto.PrescriptionResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        com.example.hms.payload.dto.PrescriptionResponseDTO source = staff.withoutClarificationExchange();
        // The values the patient gets. The staff type's other flags are primitives, which would go out as a
        // wrong "false": PatientPrescriptionDTO writes only the patient's keys to the JSON.
        return com.example.hms.payload.dto.portal.PatientPrescriptionDTO.of(
            com.example.hms.payload.dto.PrescriptionResponseDTO.builder()
            .id(source.getId())
            .patientId(source.getPatientId())
            .patientFullName(source.getPatientFullName())
            .staffFullName(source.getStaffFullName())
            .encounterId(source.getEncounterId())
            .hospitalId(source.getHospitalId())
            .hospitalName(source.getHospitalName())
            .medicationName(source.getMedicationName())
            .medicationDisplayName(source.getMedicationDisplayName())
            .dosage(source.getDosage())
            .frequency(source.getFrequency())
            .prnMinIntervalHours(source.getPrnMinIntervalHours())
            .asNeeded(source.isAsNeeded())
            .duration(source.getDuration())
            .route(source.getRoute())
            .medicationForm(source.getMedicationForm())
            .instructions(source.getInstructions())
            .notes(source.getNotes())
            .quantity(source.getQuantity())
            .quantityUnit(source.getQuantityUnit())
            .refillsAllowed(source.getRefillsAllowed())
            .refillsRemaining(source.getRefillsRemaining())
            .refillsUsed(source.getRefillsUsed())
            .status(source.getStatus())
            .stoppedAfterAllergyReview(source.isStoppedAfterAllergyReview())
            // A fact about the medicine, not about the workflow: left out, it would read as "not controlled" (D1080).
            .controlledSubstance(source.isControlledSubstance())
            // Whether the medicine goes home with the patient: theirs to know, and never a default "false".
            .takeHome(source.isTakeHome())
            .signatureValue(source.getSignatureValue())
            .signatureAlgorithm(source.getSignatureAlgorithm())
            .signedAt(source.getSignedAt())
            .pharmacyId(source.getPharmacyId())
            .pharmacyName(source.getPharmacyName())
            .pharmacyContact(source.getPharmacyContact())
            .readyForCollectionAt(source.getReadyForCollectionAt())
            .readyForCollectionPharmacyName(source.getReadyForCollectionPharmacyName())
            .dispatchChannel(source.getDispatchChannel())
            .dispatchStatus(source.getDispatchStatus())
            .dispatchedAt(source.getDispatchedAt())
            .lastPharmacyEvent(source.getLastPharmacyEvent())
            .lastPharmacyEventAt(source.getLastPharmacyEventAt())
            .withdrawalReason(source.getWithdrawalReason())
            .createdAt(source.getCreatedAt())
            .updatedAt(source.getUpdatedAt())
            .build());
    }

    /**
     * An invoice header as its patient (or their proxy) reads it: what is billed, by which hospital,
     * for which visit, what is paid and what is left, and the payer's part. The desk's free text (the
     * invoice notes, why it was cancelled), who raised it, the visit's internal code and state, and the
     * patient's contact details stay on the staff read.
     */
    public static com.example.hms.payload.dto.BillingInvoiceResponseDTO invoice(
            com.example.hms.payload.dto.BillingInvoiceResponseDTO staff) {
        if (staff == null) {
            return null;
        }
        return com.example.hms.payload.dto.BillingInvoiceResponseDTO.builder()
            .id(staff.getId())
            .taxAttachment(staff.getTaxAttachment())
            .patientId(staff.getPatientId())
            .patientFullName(staff.getPatientFullName())
            .patientName(staff.getPatientName())
            .hospitalName(staff.getHospitalName())
            .hospitalCode(staff.getHospitalCode())
            .hospitalAddress(staff.getHospitalAddress())
            .encounterType(staff.getEncounterType())
            .encounterDate(staff.getEncounterDate())
            .encounterTime(staff.getEncounterTime())
            .creditedToInvoiceNumber(staff.getCreditedToInvoiceNumber())
            .checkInCopay(staff.isCheckInCopay())
            .pendingDeclaredAmount(staff.getPendingDeclaredAmount())
            .invoiceNumber(staff.getInvoiceNumber())
            .invoiceDate(staff.getInvoiceDate())
            .dueDate(staff.getDueDate())
            .totalAmount(staff.getTotalAmount())
            .amountPaid(staff.getAmountPaid())
            .balanceDue(staff.getBalanceDue())
            .refundDue(staff.getRefundDue())
            .amountRefunded(staff.getAmountRefunded())
            .insuranceCoverageAmount(staff.getInsuranceCoverageAmount())
            .patientResponsibilityAmount(staff.getPatientResponsibilityAmount())
            .estimatedInsuranceCoverageAmount(staff.getEstimatedInsuranceCoverageAmount())
            .payerShares(staff.getPayerShares())
            .createdAt(staff.getCreatedAt())
            .updatedAt(staff.getUpdatedAt())
            .status(staff.getStatus())
            .fullyCredited(staff.isFullyCredited())
            .cancelledAt(staff.getCancelledAt())
            .build();
    }
}
