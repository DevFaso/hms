package com.example.hms.payload.dto.analytics;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

/**
 * Top diagnoses recorded in one calendar month or ISO week — the morbidity picture
 * behind the surveillance dashboard.
 *
 * <p><strong>Aggregate-only.</strong> Counts per ICD code, never patient
 * rows: the same stance as the scheduled reports, because this surface
 * is read by administrators who have no clinical relationship with the
 * patients being counted.
 *
 * <p>{@code byHospital} is populated for SUPER_ADMIN only. A hospital
 * admin gets their own facility's ranking in {@code overall} and an
 * EMPTY breakdown — never a partial one — so the response shape cannot
 * leak the existence of other tenants' data.
 */
@Schema(description = "Top diagnoses for one month, optionally split by hospital")
public record MorbidityDashboardDTO(

    @Schema(description = "The month these counts cover, as yyyy-MM; null for a week", example = "2026-08")
    String month,

    @Schema(description = "QA D4087: the period counted, yyyy-MM for a month or an ISO week as yyyy-Www",
        example = "2026-W47")
    String period,

    @Schema(description = "QA D4087: MONTH or WEEK (ISO week, Monday to Sunday)", example = "WEEK")
    PeriodType periodType,

    @Schema(description = "NETWORK when the counts span every hospital (SUPER_ADMIN), "
        + "HOSPITAL when they are one facility's own",
        example = "HOSPITAL")
    Scope scope,

    @Schema(description = "Name of the single hospital in scope; null for NETWORK")
    String hospitalName,

    @Schema(description = "Ranked diagnoses for the scope above, highest count first")
    List<DiagnosisSlice> overall,

    @Schema(description = "Per-hospital top diagnoses. Empty unless the caller is SUPER_ADMIN.")
    List<HospitalBreakdown> byHospital,

    @Schema(description = "QA D4087: the hospitals the caller may narrow this page to (their own only); "
        + "empty when there is no choice to make")
    List<HospitalOption> hospitalOptions
) {

    /** QA D4087: the kind of period counted. */
    public enum PeriodType { MONTH, WEEK }

    /** QA D4087: a hospital the caller may choose. */
    public record HospitalOption(UUID hospitalId, String hospitalName) { }

    /** Whether the counts are one facility's or the whole network's. */
    public enum Scope { HOSPITAL, NETWORK }

    /**
     * One ranked diagnosis and how many times it was recorded. QA D4087: the codes of one listed
     * disease are counted together ({@code diseaseKey}, every code in {@code codes}), and any other
     * code once whatever display it was typed with.
     */
    @Schema(description = "One diagnosis (or one listed disease) and its count")
    public record DiagnosisSlice(
        @Schema(description = "ICD code as recorded (the most frequent one of a disease); null when free-text",
            example = "B54")
        String code,
        @Schema(description = "Human-readable diagnosis (the most frequent spelling)", example = "Malaria, unspecified")
        String display,
        @Schema(description = "Times recorded in the period", example = "412")
        long count,
        @Schema(description = "QA D4087: the listed disease these codes count as; null for any other diagnosis",
            example = "MALARIA")
        String diseaseKey,
        @Schema(description = "QA D4087: every code counted in this row", example = "[\"B54\", \"B50.9\"]")
        List<String> codes,
        @Schema(description = "QA D4087: a disease reported immediately (rule set SURVEILLANCE_DISEASES)")
        boolean immediatelyNotifiable
    ) { }

    /** One hospital's own ranking within the network view. */
    @Schema(description = "One hospital's top diagnoses")
    public record HospitalBreakdown(
        UUID hospitalId,
        String hospitalName,
        @Schema(description = "This hospital's ranked diagnoses, highest first")
        List<DiagnosisSlice> top,
        @Schema(description = "All diagnoses recorded at this hospital in the month, "
            + "including those below the per-hospital cut-off", example = "310")
        long totalRecorded
    ) { }
}
