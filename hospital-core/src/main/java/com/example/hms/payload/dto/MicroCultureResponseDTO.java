package com.example.hms.payload.dto;

import com.example.hms.enums.MicroCultureStatus;
import com.example.hms.enums.MicroGrowthResult;
import com.example.hms.enums.MicroSusceptibilityInterpretation;
import com.example.hms.enums.MicroSusceptibilityMethod;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Full culture report: culture -> isolates -> susceptibilities (P3 #19).
 * Field names are the wire contract the portal mirrors field-for-field.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MicroCultureResponseDTO {

    private UUID id;
    private UUID labOrderId;
    private String labOrderCode;
    private String labTestName;
    private UUID patientId;
    private String patientName;
    private UUID hospitalId;
    private String hospitalName;
    private UUID specimenId;
    private String specimenAccessionNumber;
    private String specimenSource;
    private LocalDateTime collectedAt;
    /** Why the sample was collected before its order was entered; null when it was not. */
    private String collectedBeforeOrderReason;
    private MicroCultureStatus status;
    private MicroGrowthResult growthResult;
    private String gramStain;
    private LocalDateTime finalizedAt;
    private String finalizedByName;
    private LocalDateTime correctedAt;
    private String correctionReason;
    /** QA D3902: who made the latest correction of a final report (the laboratory). */
    private String correctedByName;
    private String reportedByName;
    private String notes;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
    private List<Isolate> isolates;
    /** What the report said before each correction, newest first (QA CX-009). */
    private List<Correction> corrections;

    /**
     * QA r81 D4175: the other reports of the same order at this hospital, newest
     * first, so a second report is never read without the first.
     */
    private List<OtherReport> otherReportsOnOrder;

    /** QA r81 D4175: true when no later report exists for the same order. */
    private Boolean latestOnOrder;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class OtherReport {
        private UUID id;
        private MicroCultureStatus status;
        private MicroGrowthResult growthResult;
        private String specimenAccessionNumber;
        private LocalDateTime createdAt;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Correction {
        private UUID id;
        private LocalDateTime correctedAt;
        private String correctedByName;
        private String reason;
        private MicroCultureStatus statusBefore;
        private MicroGrowthResult growthBefore;
        private String gramStainBefore;
        private String notesBefore;
        private String isolatesBefore;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Isolate {
        private UUID id;
        private Integer isolateNumber;
        private String organismName;
        private String organismCode;
        private String growthQuantity;
        private String notes;
        private List<Susceptibility> susceptibilities;
    }

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class Susceptibility {
        private UUID id;
        private String antibioticName;
        private String antibioticCode;
        private MicroSusceptibilityMethod method;
        private String micValue;
        private MicroSusceptibilityInterpretation interpretation;
        private String notes;
    }
}
