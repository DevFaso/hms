package com.example.hms.architecture;

import java.util.Map;

/**
 * The types an answer about one patient ({@code /patients/{id}/**}, {@code /patient/{id}/**}) carries to a
 * hospital's staff as they are, each with the reason another organisation's staff may read it unshaped. Read by
 * {@link ForeignOrganisationDemographicsGuardTest}: a type such an answer carries that is neither shaped by
 * {@code ForeignOrganisationDemographics} nor listed here fails the build, and so does an entry no answer carries.
 */
final class ForeignOrganisationKeptTypes {

    static final String SHARED_CLINICAL = "clinical data, read across hospitals only under the record-access rules "
        + "(RecordAccessPolicy: the patient's sharing opt-out, each hospital's posture, the sensitivity tags); it names "
        + "no way to reach the patient, and a record number on it is the one of the hospital the row belongs to, "
        + "shown with that hospital's name";
    static final String HOLDER = "a holder or a count: what it carries is classified on its own";
    static final String THIS_HOSPITAL = "this hospital's own administrative record (its desk, its till, its "
        + "coverage and payer checks, the requests it received, its care-team assignment), read at the acting "
        + "hospital only";
    static final String MASKED = "a delivery or verification status: the recipient is masked before it is built";
    static final String SHARING = "the patient's sharing and notification choices and this hospital's access "
        + "decision, which every hospital holding the patient applies";
    static final String GUARDIANS = "the minor's guardians and their grants: the names and relationships a hospital "
        + "treating the minor checks in person before it gives access or releases a result; the phones are masked "
        + "and an identity document shows its last characters only";
    static final String DISCLOSURES = "the disclosure ledger, for the hospital admin and quality manager of a "
        + "hospital where the patient is registered; a release to the family is listed only to the hospital that "
        + "made it (PatientDisclosureController)";
    static final String PUBLIC_CONTACTS = "a hospital's or a pharmacy's public contact details, not the patient's";
    static final String PORTAL_CODE = "the activation code of the patient's portal assignment at this hospital, "
        + "which this hospital's desk hands over in person";
    static final String PORTAL_STATE = "the state of the patient's portal invitation at this hospital and the "
        + "actions this desk may take on it, answered only where the patient is registered (a patient registered "
        + "elsewhere is not found); its SMS status masks the recipient";
    static final String DOCUMENTS = "the documents the patient uploaded, listed for the acting hospital only "
        + "(PatientDocumentStaffController) and audited";
    static final String OTHER_HOSPITAL_POLICY = "owner decision 2026-11-22: the patient's policies at the other "
        + "hospitals the record-access rules let this one read, identity only, each accounted in the disclosure ledger";
    static final String STAFF = "a clinician of the referral, not the patient";

    static final Map<String, String> TYPES = Map.ofEntries(
        Map.entry("AccessLogEntryDTO", DISCLOSURES),
        Map.entry("AdmissionOrderSetResponseDTO", SHARED_CLINICAL),
        Map.entry("AdmissionResponseDTO", SHARED_CLINICAL),
        Map.entry("AdvanceDirectiveResponseDTO", SHARED_CLINICAL),
        Map.entry("AntibodyStatusResponseDTO", SHARED_CLINICAL),
        Map.entry("AntibodyStatusResponseDTO.Workup", SHARED_CLINICAL),
        Map.entry("ApiResponseWrapper", HOLDER),
        Map.entry("AssignmentActivationCodeDTO", PORTAL_CODE),
        Map.entry("BirthPlanResponseDTO", SHARED_CLINICAL),
        Map.entry("BirthPlanResponseDTO.DeliveryPreferencesDTO", SHARED_CLINICAL),
        Map.entry("BirthPlanResponseDTO.DeliveryRoomEnvironmentDTO", SHARED_CLINICAL),
        Map.entry("BirthPlanResponseDTO.IntroductionDTO", SHARED_CLINICAL),
        Map.entry("BirthPlanResponseDTO.PainManagementDTO", SHARED_CLINICAL),
        Map.entry("BirthPlanResponseDTO.PostpartumPreferencesDTO", SHARED_CLINICAL),
        Map.entry("BloodGroupStatusDTO", SHARED_CLINICAL),
        Map.entry("BloodUnitResponseDTO", SHARED_CLINICAL),
        Map.entry("CdsHookDtos.CdsCard", SHARED_CLINICAL),
        Map.entry("CdsHookDtos.CdsLink", SHARED_CLINICAL),
        Map.entry("CdsHookDtos.CdsSuggestion", SHARED_CLINICAL),
        Map.entry("CdsHookDtos.CdsSuggestionAction", SHARED_CLINICAL),
        Map.entry("CdsHookDtos.Source", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.EncounterEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.ImagingEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.ImagingReportEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.MedicationEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.NoteAddendumEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.NoteEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.ProcedureEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.ResultEntryDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.TimelineEventDTO", SHARED_CLINICAL),
        Map.entry("ChartReviewDTO.TimelineRefs", HOLDER),
        Map.entry("ChartReviewDTO.Totals", HOLDER),
        Map.entry("ConsultationResponseDTO", SHARED_CLINICAL),
        Map.entry("CrossmatchResponseDTO", SHARED_CLINICAL),
        Map.entry("DeathDisputeResponseDTO", SHARED_CLINICAL),
        Map.entry("DeathRecordResponseDTO", SHARED_CLINICAL),
        Map.entry("DeliveryBabyDTO", SHARED_CLINICAL),
        Map.entry("DeliveryNewbornDTO", SHARED_CLINICAL),
        Map.entry("DeliveryRecordResponseDTO", SHARED_CLINICAL),
        Map.entry("DischargeApprovalResponseDTO", SHARED_CLINICAL),
        Map.entry("DischargeSummaryResponseDTO", SHARED_CLINICAL),
        Map.entry("DisclosureAccountingDTO", DISCLOSURES),
        Map.entry("DispensePatientStripDTO", SHARED_CLINICAL),
        Map.entry("DispensePatientStripDTO.Allergy", SHARED_CLINICAL),
        Map.entry("DispenseResponseDTO", SHARED_CLINICAL),
        Map.entry("DoctorPatientRecordDTO", HOLDER),
        Map.entry("DrugInteractionDTO", SHARED_CLINICAL),
        Map.entry("EligibilityResponseDTO", THIS_HOSPITAL),
        Map.entry("EmergencyBloodReleaseResponseDTO", SHARED_CLINICAL),
        Map.entry("FamilyHistoryResponseDTO", SHARED_CLINICAL),
        Map.entry("FetalDeathEventDTO", SHARED_CLINICAL),
        Map.entry("FollowUpAppointmentDTO", SHARED_CLINICAL),
        Map.entry("FrontDeskPatientSnapshotDTO.AlertFlags", THIS_HOSPITAL),
        Map.entry("FrontDeskPatientSnapshotDTO.BillingSummary", THIS_HOSPITAL),
        Map.entry("FrontDeskPatientSnapshotDTO.InsuranceSummary", THIS_HOSPITAL),
        Map.entry("FrontDeskVisitDTO", THIS_HOSPITAL),
        Map.entry("FrontDeskVisitPageDTO", HOLDER),
        Map.entry("GeneralReferralResponseDTO", SHARED_CLINICAL),
        // A blood group typed by another hospital, with that hospital's name and the date: no contact detail.
        Map.entry("GroupKnownElsewhereDTO", SHARED_CLINICAL),
        Map.entry("GrowthChartDTO", SHARED_CLINICAL),
        Map.entry("GrowthChartDTO.GrowthPoint", SHARED_CLINICAL),
        Map.entry("GuardianAccessOverviewDTO", GUARDIANS),
        Map.entry("GuardianAccessOverviewDTO.GrantResponse", GUARDIANS),
        Map.entry("GuardianAccessWithdrawalDTO", GUARDIANS),
        Map.entry("GuardianHolderCodeResponseDTO", GUARDIANS),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.BloodPressureLogDTO", SHARED_CLINICAL),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.CareTeamMemberDTO", SHARED_CLINICAL),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.CareTeamNoteDTO", SHARED_CLINICAL),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.EducationTopicDTO", SHARED_CLINICAL),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.MedicationLogDTO", SHARED_CLINICAL),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.MilestoneDTO", SHARED_CLINICAL),
        Map.entry("HighRiskPregnancyCarePlanResponseDTO.SupportResourceDTO", SHARED_CLINICAL),
        Map.entry("HospitalResponseDTO", PUBLIC_CONTACTS),
        Map.entry("ImagingOrderDuplicateMatchDTO", SHARED_CLINICAL),
        Map.entry("ImagingOrderResponseDTO", SHARED_CLINICAL),
        Map.entry("ImmunizationResponseDTO", SHARED_CLINICAL),
        Map.entry("IncompatibleReleaseDecisionDTO", SHARED_CLINICAL),
        Map.entry("IntakeOutputSummaryDTO", SHARED_CLINICAL),
        Map.entry("IntakeOutputSummaryDTO.Entry", SHARED_CLINICAL),
        Map.entry("InvoicePayerShareDTO", THIS_HOSPITAL),
        Map.entry("IsolationPrecautionResponseDTO", SHARED_CLINICAL),
        Map.entry("LabResultComparisonDTO", SHARED_CLINICAL),
        Map.entry("LabResultComparisonDTO.ComparisonMetadata", HOLDER),
        Map.entry("LabResultComponentResponseDTO", SHARED_CLINICAL),
        Map.entry("LabResultReferenceRangeDTO", SHARED_CLINICAL),
        Map.entry("LabResultResponseDTO.LabQcHoldDTO", SHARED_CLINICAL),
        Map.entry("LabResultTrendPointDTO", SHARED_CLINICAL),
        Map.entry("LaborAlertDTO", SHARED_CLINICAL),
        Map.entry("LaborEpisodeResponseDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.ComplicationsHistoryDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.FamilyHistoryDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.LifestyleFactorsDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.MedicalHistoryDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.MedicationsImmunizationsDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.MenstrualHistoryDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.ObstetricHistoryDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryRequestDTO.PsychosocialFactorsDTO", SHARED_CLINICAL),
        Map.entry("MaternalHistoryResponseDTO", SHARED_CLINICAL),
        Map.entry("MedicationReconciliationDTO", SHARED_CLINICAL),
        Map.entry("MedicationTimelineEntryDTO", SHARED_CLINICAL),
        Map.entry("MedicationTimelineResponseDTO", HOLDER),
        Map.entry("MessageResponse", HOLDER),
        Map.entry("MicroCultureResponseDTO", SHARED_CLINICAL),
        Map.entry("MicroCultureResponseDTO.Correction", SHARED_CLINICAL),
        Map.entry("MicroCultureResponseDTO.Isolate", SHARED_CLINICAL),
        Map.entry("MicroCultureResponseDTO.OtherReport", SHARED_CLINICAL),
        Map.entry("MicroCultureResponseDTO.Susceptibility", SHARED_CLINICAL),
        Map.entry("MinorReleaseOverviewDTO", GUARDIANS),
        Map.entry("MinorReleaseOverviewDTO.Guardian", GUARDIANS),
        Map.entry("MinorReleaseOverviewDTO.HiddenResult", GUARDIANS),
        Map.entry("NewbornAssessmentAlertDTO", SHARED_CLINICAL),
        Map.entry("NewbornAssessmentResponseDTO", SHARED_CLINICAL),
        Map.entry("NewbornVitalAlertDTO", SHARED_CLINICAL),
        Map.entry("NotificationDeliveryStatusDTO", MASKED),
        Map.entry("NotificationPreferenceDTO", SHARING),
        Map.entry("NurseCareNoteResponseDTO", SHARED_CLINICAL),
        Map.entry("NurseVitalCaptureResponseDTO", SHARED_CLINICAL),
        Map.entry("NursingNoteAddendumResponseDTO", SHARED_CLINICAL),
        Map.entry("NursingNoteEducationDTO", SHARED_CLINICAL),
        Map.entry("NursingNoteInterventionDTO", SHARED_CLINICAL),
        Map.entry("NursingNoteResponseDTO", SHARED_CLINICAL),
        Map.entry("OPositiveReleaseDecisionDTO", SHARED_CLINICAL),
        Map.entry("ObgynReferralMessageDTO", SHARED_CLINICAL),
        Map.entry("ObgynReferralMessageDTO.MessageAttachmentDTO", SHARED_CLINICAL),
        Map.entry("ObgynReferralResponseDTO", SHARED_CLINICAL),
        Map.entry("OrderReviewRowDTO", SHARED_CLINICAL),
        Map.entry("OrderReviewRowDTO.Candidate", SHARED_CLINICAL),
        Map.entry("OrderReviewRowDTO.PriorDose", SHARED_CLINICAL),
        Map.entry("OtherHospitalInsuranceDTO", OTHER_HOSPITAL_POLICY),
        Map.entry("PanelAssignmentResponseDTO", THIS_HOSPITAL),
        Map.entry("PartographEntryResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientAllergyResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientBloodGroupResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientChartAttachmentResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientChartSectionEntryResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientChartUpdateResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientConsentResponseDTO", HOLDER),
        Map.entry("PatientDocumentResponseDTO", DOCUMENTS),
        Map.entry("PatientEducationProgressResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientEducationQuestionResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientInsuranceResponseDTO", THIS_HOSPITAL),
        Map.entry("PatientInsuranceSummaryDTO", THIS_HOSPITAL),
        Map.entry("PatientLabResultResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientMedicationResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientPortalActivationStateDTO", PORTAL_STATE),
        Map.entry("PatientPrimaryCareResponseDTO", THIS_HOSPITAL),
        Map.entry("PatientProblemResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientRecipientChallengeService.View", MASKED),
        Map.entry("PatientResponseDTO.VitalSnapshot", SHARED_CLINICAL),
        Map.entry("PatientStoryboardDTO", HOLDER),
        Map.entry("PatientStoryboardDTO.ActiveEncounterDTO", SHARED_CLINICAL),
        Map.entry("PatientStoryboardDTO.AllergySummaryDTO", SHARED_CLINICAL),
        Map.entry("PatientStoryboardDTO.CodeStatusDTO", SHARED_CLINICAL),
        Map.entry("PatientStoryboardDTO.DirectiveSummaryDTO", SHARED_CLINICAL),
        Map.entry("PatientStoryboardDTO.ProblemSummaryDTO", SHARED_CLINICAL),
        Map.entry("PatientSurgicalHistoryResponseDTO", SHARED_CLINICAL),
        Map.entry("PatientTimelineEntryDTO", SHARED_CLINICAL),
        Map.entry("PatientTimelineResponseDTO", HOLDER),
        Map.entry("PatientVitalSignResponseDTO", SHARED_CLINICAL),
        Map.entry("PendingTestResultDTO", SHARED_CLINICAL),
        Map.entry("PharmacyClaimAdjustmentDTO", THIS_HOSPITAL),
        Map.entry("PharmacyClaimResponseDTO", THIS_HOSPITAL),
        Map.entry("PharmacyFillResponseDTO", SHARED_CLINICAL),
        Map.entry("PharmacyLocationResponseDTO", PUBLIC_CONTACTS),
        Map.entry("PharmacyPaymentResponseDTO", THIS_HOSPITAL),
        Map.entry("PharmacyReceiptDetailsDTO", THIS_HOSPITAL),
        Map.entry("PortalActivationSmsStatusDTO", MASKED),
        Map.entry("PostpartumAlertDTO", SHARED_CLINICAL),
        Map.entry("PostpartumObservationResponseDTO", SHARED_CLINICAL),
        Map.entry("PostpartumScheduleDTO", SHARED_CLINICAL),
        // A reaction's type, severity and time, and for a severe one of another hospital, that hospital's name.
        Map.entry("PreviousReactionDTO", SHARED_CLINICAL),
        Map.entry("ProResponseDTO", SHARED_CLINICAL),
        Map.entry("ProScreeningSummaryDTO", SHARED_CLINICAL),
        Map.entry("ProcedureOrderResponseDTO", SHARED_CLINICAL),
        Map.entry("ProxySensitiveReleaseDTO", GUARDIANS),
        Map.entry("ReceptionOpenVisitDTO", THIS_HOSPITAL),
        Map.entry("RecordAccessDecisionDTO", SHARING),
        Map.entry("RecordSharingOptOutDTO", SHARING),
        Map.entry("ReferralAttachmentDTO", SHARED_CLINICAL),
        Map.entry("ReferralAttachmentResponseDTO", SHARED_CLINICAL),
        Map.entry("ReferralClinicianSummaryDTO", STAFF),
        Map.entry("ReferralHospitalSummaryDTO", PUBLIC_CONTACTS),
        Map.entry("ReferralPatientSummaryDTO", SHARED_CLINICAL),
        Map.entry("RestrictedRowsDTO", HOLDER),
        Map.entry("RoiRequestResponseDTO", THIS_HOSPITAL),
        Map.entry("RoutingDecisionResponseDTO", PUBLIC_CONTACTS),
        Map.entry("SafeguardingReviewDTO", SHARED_CLINICAL),
        Map.entry("SensitivityTagResponseDTO", SHARING),
        Map.entry("SocialHistoryResponseDTO", SHARED_CLINICAL),
        Map.entry("TransfusionAdministrationResponseDTO", SHARED_CLINICAL),
        Map.entry("TransfusionReactionResponseDTO", SHARED_CLINICAL),
        Map.entry("TransfusionRequestResponseDTO", SHARED_CLINICAL),
        Map.entry("TreatmentConsentResponseDTO", SHARED_CLINICAL),
        Map.entry("UltrasoundOrderResponseDTO", SHARED_CLINICAL),
        Map.entry("UltrasoundReportResponseDTO", SHARED_CLINICAL),
        Map.entry("VisitEducationDocumentationResponseDTO", SHARED_CLINICAL),
        Map.entry("VoidedDeathClosuresDTO", SHARED_CLINICAL),
        Map.entry("VoidedDeathClosuresDTO.Booking", SHARED_CLINICAL),
        Map.entry("VoidedDeathClosuresDTO.Stay", SHARED_CLINICAL),
        Map.entry("VoidedDeathClosuresDTO.Visit", SHARED_CLINICAL));

    private ForeignOrganisationKeptTypes() {
    }
}
