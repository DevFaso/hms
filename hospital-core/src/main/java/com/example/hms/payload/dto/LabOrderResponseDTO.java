package com.example.hms.payload.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LabOrderResponseDTO {

    private String id;
    private String labOrderCode;
    private String patientId;
    private String patientFullName;
    private String patientEmail;
    /** Lab requests drawer: the patient's MRN at the order's hospital (null when unregistered there). */
    private String patientMrn;
    /** Lab requests drawer: the patient's date of birth, from which the drawer shows the age. */
    private java.time.LocalDate patientDateOfBirth;
    /** Lab requests list and drawer: the clinician who placed the order. */
    private String orderingStaffName;
    /**
     * QA D4148 (r81): the account of the clinician who placed the order, so the portal offers « annuler » to
     * the prescriber of an order nothing was collected for. The service decides; this only shows the button.
     */
    private String orderingStaffUserId;
    private String hospitalId;
    private String hospitalName;
    /** Null when the ordering hospital performs the test itself. */
    private String performingHospitalId;
    private String performingHospitalName;
    private String labTestName;

    /** QA D648: the order's test definition no longer exists; labTestName is the "deleted test" label. */
    private boolean labTestDefinitionMissing;
    /** Optional configured qualitative choices from this order's definition. */
    private String labTestQualitativeChoices;
    private String labTestCode;
    /**
     * QA D4176 (r81): the test is resulted through the culture and antibiogram workflow. The culture form
     * offers only such orders; the others were listed there and refused on saving.
     */
    private boolean labTestCulture;
    /**
     * QA D6501: a doctor, nurse or midwife may enter this test's result (it is marked point-of-care and is not
     * a culture, a grouping or a compatibility test). The result form offers bedside roles only such orders.
     */
    private boolean labTestPointOfCare;
    /** QA D1095: the test definition's unit, which a result is entered in. */
    private String labTestUnit;
    /** r63 D2312: the test's reference ranges (critical limits included), for the warning at entry. */
    @lombok.Builder.Default
    private List<LabResultReferenceRangeDTO> labTestReferenceRanges = new ArrayList<>();
    /** r63 (NFS panels): the test's components; empty for a single-value test. */
    @lombok.Builder.Default
    private List<LabTestComponentDTO> labTestComponents = new ArrayList<>();
    private LocalDateTime orderDatetime;
    private String status;
    private String priority;
    private String clinicalIndication;
    /**
     * R116-P2-02: true when a reflex rule added the order (on the validated result of another order). The
     * portal labels it « Ajout automatique (règle réflexe) » beside the responsible prescriber.
     */
    private boolean reflexOrder;
    /** The order whose validated result fired the rule, and its readable number (LAB-000037); null otherwise. */
    private String reflexParentOrderId;
    private String reflexParentOrderCode;
    private String reflexRuleId;
    /**
     * QA R116 RT2-L1: true when the reflex order followed a VALIDATED result of its parent (every one added
     * since R116-P2-02); false for one from before, which the portal names without « validé ».
     */
    private boolean reflexAfterValidatedResult;
    private String medicalNecessityNote;
    private String notes;

    /** QA D673: why the order was cancelled (null unless CANCELLED). */
    private String cancellationReason;
    private String primaryDiagnosisCode;
    /**
     * Lab requests drawer: the label the patient's own diagnosis record gives
     * {@link #primaryDiagnosisCode} at the order's hospital ("Polyurie" for R35).
     * Resolved on the single-order read only; null when no record names the code.
     */
    private String primaryDiagnosisLabel;
    @Builder.Default
    private List<String> additionalDiagnosisCodes = new ArrayList<>();
    private String orderChannel;
    private String orderChannelOther;
    private boolean documentationSharedWithLab;
    private String documentationReference;
    private String orderingProviderNpi;
    private String providerSignatureDigest;
    private LocalDateTime signedAt;
    private String signedByUserId;
    private boolean standingOrder;
    private LocalDateTime standingOrderExpiresAt;
    private LocalDateTime standingOrderLastReviewedAt;
    private LocalDateTime standingOrderReviewDueAt;
    private Integer standingOrderReviewIntervalDays;
    private String standingOrderReviewNotes;
    /**
     * The duplicate-order warning (shape of the imaging order's): set on the
     * create response when the same patient already had an active order of
     * the same test at this hospital within {@code LabOrderDuplicateCheck.WINDOW}.
     * The order is placed either way; a warning never blocks.
     */
    private Boolean duplicateOfRecentOrder;
    private java.util.UUID duplicateReferenceOrderId;
    @Builder.Default
    private List<LabOrderDuplicateMatchDTO> duplicateMatches = new ArrayList<>();
    /** Whether the orderer acknowledged the warning ("Order anyway") before placing it. */
    private Boolean duplicateAcknowledged;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

