package com.example.hms.payload.dto.analytics;

import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.PeriodType;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.Scope;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

/**
 * Visits per hospital in one calendar month or ISO week: the comparison behind
 * "which facility received the most visits".
 *
 * <p><strong>Aggregate-only.</strong> One total per hospital, never a visit or a
 * patient row, for the reason {@link MorbidityDashboardDTO} gives.
 *
 * <p>A visit here is an encounter dated in the period that is not a
 * prescription's bookkeeping anchor and is not {@code SCHEDULED} (the patient has
 * not arrived), {@code CANCELLED} or {@code LEFT_WITHOUT_BEING_SEEN} (closed
 * without a consultation).
 *
 * <p>{@code hospitals} holds every hospital with at least one visit for a
 * super-admin in global view, and exactly one row, the caller's own hospital,
 * for anyone else: never a partial list of other tenants.
 */
@Schema(description = "Visits per hospital for one month or ISO week, totals only")
public record HospitalVisitsDTO(

    @Schema(description = "The period counted, yyyy-MM for a month or an ISO week as yyyy-Www", example = "2026-11")
    String period,

    @Schema(description = "MONTH or WEEK (ISO week, Monday to Sunday)", example = "MONTH")
    PeriodType periodType,

    @Schema(description = "NETWORK when the rows span every hospital (SUPER_ADMIN in global view), "
        + "HOSPITAL when they are one facility's own", example = "HOSPITAL")
    Scope scope,

    @Schema(description = "The sum of the rows below", example = "1284")
    long totalVisits,

    @Schema(description = "One row per hospital, most visits first")
    List<HospitalVisits> hospitals
) {

    /** One hospital and the visits it received in the period. */
    @Schema(description = "One hospital's visit total")
    public record HospitalVisits(
        UUID hospitalId,
        String hospitalName,
        String hospitalCode,
        @Schema(description = "Visits in the period", example = "412")
        long visits
    ) { }
}
