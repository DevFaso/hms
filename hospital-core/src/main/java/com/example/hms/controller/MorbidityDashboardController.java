package com.example.hms.controller;

import com.example.hms.payload.dto.analytics.HospitalVisitsDTO;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO;
import com.example.hms.service.analytics.MorbidityAnalyticsService;
import com.example.hms.service.analytics.SurveillancePeriod;
import com.example.hms.service.analytics.VisitVolumeAnalyticsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.UUID;

/**
 * Morbidity surveillance — which diagnoses were recorded most in a month.
 *
 * <p>Aggregate-only: counts per ICD code, never patient rows, so the read
 * needs no {@code PATIENT_ACCESS} audit emission (the same reasoning as
 * {@link KpiDashboardController}).
 *
 * <p>Scope is decided by the SERVICE from the caller's own authorities. A
 * SUPER_ADMIN sees every hospital and the per-hospital split; a hospital
 * admin sees their own active hospital. QA D4087: the optional
 * {@code hospitalId} only narrows to a hospital the caller administers (or,
 * for a super-admin in global view, any hospital); the service refuses any
 * other as unknown, so it cannot widen the scope.
 */
@RestController
@RequestMapping(value = "/morbidity", produces = MediaType.APPLICATION_JSON_VALUE)
@Tag(name = "Morbidity dashboard", description = "Top diagnoses per month, aggregate-only")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class MorbidityDashboardController {

    /** Ranked rows returned per scope. Enough for a readable chart, not a data dump. */
    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 25;

    /**
     * How far back a month may be requested. Generous enough for
     * year-on-year comparison, bounded so the query cannot be aimed at an
     * arbitrary point in history.
     */
    private static final int MAX_MONTHS_BACK = 36;

    private final MorbidityAnalyticsService morbidityAnalyticsService;
    private final VisitVolumeAnalyticsService visitVolumeAnalyticsService;

    @GetMapping("/top-diagnoses")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'HOSPITAL_ADMIN')")
    @Operation(summary = "Top diagnoses recorded in one month or ISO week",
        description = "Ranked counts for the caller's own hospital, or network-wide with a "
            + "per-hospital breakdown for SUPER_ADMIN. Defaults to the current month. QA D4087: "
            + "`week` (yyyy-Www) instead of `month`; `hospitalId` narrows to one of the caller's own "
            + "hospitals (any other answers 404). Listed diseases are grouped and flagged.")
    public ResponseEntity<MorbidityDashboardDTO> topDiagnoses(
        @RequestParam(value = "month", required = false) String month,
        @RequestParam(value = "week", required = false) String week,
        @RequestParam(value = "hospitalId", required = false) UUID hospitalId,
        @RequestParam(value = "limit", required = false, defaultValue = "" + DEFAULT_LIMIT)
        int limit
    ) {
        boolean hasMonth = month != null && !month.isBlank();
        boolean hasWeek = week != null && !week.isBlank();
        if (hasMonth && hasWeek) {
            throw new com.example.hms.exception.FieldBusinessException("week", "query.period.oneOnly");
        }
        SurveillancePeriod period = hasWeek ? weekPeriod(week) : SurveillancePeriod.ofMonth(monthOf(month));
        int capped = Math.clamp(limit, 1, MAX_LIMIT);
        return ResponseEntity.ok(morbidityAnalyticsService.topDiagnoses(period, capped, hospitalId));
    }

    @GetMapping("/visits-by-hospital")
    @PreAuthorize("hasAnyRole('SUPER_ADMIN', 'HOSPITAL_ADMIN')")
    @Operation(summary = "Visits per hospital in one month or ISO week, totals only",
        description = "One total per hospital: every hospital for SUPER_ADMIN in global view, the caller's own "
            + "hospital for anyone else. Same period and `hospitalId` rules as the top diagnoses (any other "
            + "hospital answers 404). A visit is an encounter dated in the period, without prescription anchors "
            + "and without the SCHEDULED, CANCELLED and LEFT_WITHOUT_BEING_SEEN statuses.")
    public ResponseEntity<HospitalVisitsDTO> visitsByHospital(
        @RequestParam(value = "month", required = false) String month,
        @RequestParam(value = "week", required = false) String week,
        @RequestParam(value = "hospitalId", required = false) UUID hospitalId
    ) {
        boolean hasMonth = month != null && !month.isBlank();
        boolean hasWeek = week != null && !week.isBlank();
        if (hasMonth && hasWeek) {
            throw new com.example.hms.exception.FieldBusinessException("week", "query.period.oneOnly");
        }
        SurveillancePeriod period = hasWeek ? weekPeriod(week) : SurveillancePeriod.ofMonth(monthOf(month));
        return ResponseEntity.ok(visitVolumeAnalyticsService.visitsByHospital(period, hospitalId));
    }

    private static YearMonth monthOf(String month) {
        YearMonth target;
        try {
            target = month == null || month.isBlank() ? YearMonth.now() : YearMonth.parse(month.strip());
        } catch (DateTimeParseException ex) {
            // A malformed month is a refusal, not a silent fallback to "now" —
            // a chart quietly showing a different period than the one asked
            // for is worse than an error. QA round 29 sweep: named (it was an empty 400).
            throw new com.example.hms.exception.FieldBusinessException("month", "query.month.invalid", MAX_MONTHS_BACK);
        }
        if (target.isAfter(YearMonth.now())
            || target.isBefore(YearMonth.now().minusMonths(MAX_MONTHS_BACK))) {
            throw new com.example.hms.exception.FieldBusinessException("month", "query.month.invalid", MAX_MONTHS_BACK);
        }
        return target;
    }

    /** QA D4087: an ISO week, no later than the current one and within the same reach as a month. */
    private static SurveillancePeriod weekPeriod(String week) {
        SurveillancePeriod period;
        try {
            period = SurveillancePeriod.parseWeek(week);
        } catch (DateTimeParseException ex) {
            throw new com.example.hms.exception.FieldBusinessException("week", "query.week.invalid", MAX_MONTHS_BACK);
        }
        LocalDate today = LocalDate.now();
        if (period.from().toLocalDate().isAfter(today)
            || period.to().toLocalDate().isBefore(today.minusMonths(MAX_MONTHS_BACK))) {
            throw new com.example.hms.exception.FieldBusinessException("week", "query.week.invalid", MAX_MONTHS_BACK);
        }
        return period;
    }
}
