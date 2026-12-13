package com.example.hms.payload.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class LabTestDefinitionResponseDTO {

    private UUID id;

    /**
     * QA r82 D5152: the hospital the definition belongs to (null for one shared by the platform), so that a
     * super-admin's global view names the hospital of every row.
     */
    private UUID hospitalId;

    private String testCode;

    @JsonProperty("testName")
    private String name;

    private String description;
    private String category;

    private boolean culture;
    private boolean bloodGrouping;
    /** QA D6501: bedside roles may enter this test's result. */
    private boolean pointOfCare;
    private String unit;
    private String loincCode;
    private String loincDisplay;
    private String sampleType;
    private String preparationInstructions;
    /** QA D834: the expected answer of a qualitative test. */
    private String expectedResult;
    private String qualitativeChoices;
    /** QA D2730: the sensitive category every result of this test carries, or null. */
    private com.example.hms.enums.SensitivityCategory sensitivityCategory;
    private Integer turnaroundTime;

    @JsonProperty("isActive")
    private boolean active;

    private String approvalStatus;
    private UUID approvedById;
    private LocalDateTime approvedAt;
    /** QA D534: who submitted it, so the queue does not offer the QA pass to them. */
    private UUID submittedById;

    private UUID reviewedById;

    /**
     * QA D722: set only for the caller who did the QA review of a definition
     * pending approval - true when the server will accept their approval too
     * (the sole-director exception). Null otherwise.
     */
    private Boolean reviewerMayApprove;
    private LocalDateTime reviewedAt;
    private String rejectionReason;
    /** QA D1120: the ACTIVE definition this version replaces on activation (null for a first version). */
    private UUID supersedesDefinitionId;
    /** QA D1120: the version number (1 for a first definition). */
    private Integer versionNumber;

    @Default
    private List<LabTestReferenceRangeDTO> referenceRanges = Collections.emptyList();

    /** r63 (NFS panels): the panel's analytes; empty for a single-value test. */
    @Default
    private List<LabTestComponentDTO> components = Collections.emptyList();
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}

