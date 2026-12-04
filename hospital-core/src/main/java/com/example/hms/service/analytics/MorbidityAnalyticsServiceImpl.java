package com.example.hms.service.analytics;

import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.DiagnosisSlice;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.HospitalBreakdown;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.HospitalOption;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.PeriodType;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.Scope;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.repository.PatientProblemRepository.DiagnosisCount;
import com.example.hms.repository.PatientProblemRepository.HospitalDiagnosisCount;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Top diagnoses per month, scoped to whoever is asking.
 *
 * <p><strong>Scope is derived, never requested.</strong> There is no
 * {@code hospitalId} parameter anywhere in this path, so a caller has no
 * way to name a tenant they are not in. The decision comes from
 * {@link RoleValidator#requireActiveHospitalId()}, which is the house's
 * audited resolver and already encodes the rules this dashboard needs:
 *
 * <ul>
 *   <li>a real super-admin — per the JWT claim, NOT authorities, which
 *       can be inflated by impersonation — with no explicit
 *       {@code X-Hospital-Id} gets {@code null}, meaning global, so this
 *       dashboard shows the network view;</li>
 *   <li>a super-admin who DID scope with {@code X-Hospital-Id} gets that
 *       hospital, so the chip-scoped view narrows the chart to match
 *       rather than silently ignoring the chip;</li>
 *   <li>everyone else gets their own hospital, or a refusal.</li>
 * </ul>
 *
 * <p>A scoped caller receives an EMPTY breakdown list rather than a
 * partial one: a partial list would confirm that other hospitals exist
 * and hold data.
 *
 * <p>Counts come from {@code clinical.patient_problems} windowed on
 * {@code createdAt} — when THIS hospital recorded the diagnosis — for the
 * same reason the {@code TOP_DIAGNOSES} report uses it: {@code onsetDate}
 * is patient-reported, nullable, and can predate the month by years.
 *
 * <p>QA D4087 (r82): the period is a month or an ISO week; the codes of one listed disease
 * ({@link SurveillanceDiseases}, rule set SURVEILLANCE_DISEASES) are counted as that disease and flagged when it is
 * reported immediately, any other code once whatever spelling it was typed with; and a caller who
 * administers several hospitals may narrow the page to one of THEIR hospitals (a hospital they do
 * not administer answers as unknown, 404). Still counts only, never a patient row.
 */
@Service
@RequiredArgsConstructor
public class MorbidityAnalyticsServiceImpl implements MorbidityAnalyticsService {

    private final PatientProblemRepository problemRepository;
    private final HospitalRepository hospitalRepository;
    private final RoleValidator roleValidator;

    @Override
    @Transactional(readOnly = true)
    public MorbidityDashboardDTO topDiagnoses(YearMonth month, int limit) {
        return topDiagnoses(SurveillancePeriod.ofMonth(month), limit, null);
    }

    @Override
    @Transactional(readOnly = true)
    public MorbidityDashboardDTO topDiagnoses(SurveillancePeriod period, int limit, UUID hospitalFilter) {
        // null == "global", the resolver's contract for an unscoped super-admin.
        UUID acting = roleValidator.requireActiveHospitalId();
        if (hospitalFilter == null) {
            return acting == null
                ? networkView(period, limit)
                : hospitalView(acting, period, limit, optionsFor());
        }
        if (acting == null) {
            // A verified super-admin in global view reaches every hospital; an unknown id is not found.
            if (hospitalRepository.findClinicalById(hospitalFilter).isEmpty()) {
                throw new ResourceNotFoundException("morbidity.hospital.notFound");
            }
            return hospitalView(hospitalFilter, period, limit, List.of());
        }
        List<HospitalOption> options = optionsFor();
        boolean mine = hospitalFilter.equals(acting)
            || options.stream().anyMatch(o -> o.hospitalId().equals(hospitalFilter));
        if (!mine) {
            // Another hospital answers exactly as one that does not exist.
            throw new ResourceNotFoundException("morbidity.hospital.notFound");
        }
        return hospitalView(hospitalFilter, period, limit, options);
    }

    /**
     * The hospitals a scoped caller may choose: those they administer, offered only when there are
     * at least two (one hospital is no choice).
     */
    private List<HospitalOption> optionsFor() {
        UUID callerId = roleValidator.getCurrentUserId();
        Map<UUID, HospitalOption> byId = new LinkedHashMap<>();
        for (var held : roleValidator.hospitalsAdministeredBy(callerId)) {
            byId.putIfAbsent(held.getHospitalId(), new HospitalOption(held.getHospitalId(), held.getHospitalName()));
        }
        if (byId.size() < 2) {
            return List.of();
        }
        return byId.values().stream().sorted(Comparator.comparing(MorbidityAnalyticsServiceImpl::nameOf)).toList();
    }

    private static String nameOf(HospitalOption option) {
        return option.hospitalName() == null ? "" : option.hospitalName();
    }

    /* ── Global: every hospital, plus the per-hospital split ────────── */

    private MorbidityDashboardDTO networkView(SurveillancePeriod period, int limit) {
        List<DiagnosisSlice> overall = grouped(
            problemRepository.countDiagnosesAcrossHospitals(period.from(), period.to()).stream()
                .map(r -> new Row(r.getCode(), r.getDisplay(), r.getTotal())).toList(), limit);

        // One flat query grouped in memory — a query per hospital would be
        // N+1 against a table that grows with every recorded problem.
        Map<UUID, List<HospitalDiagnosisCount>> byHospitalRows = new LinkedHashMap<>();
        for (HospitalDiagnosisCount row : problemRepository.countDiagnosesByHospital(period.from(), period.to())) {
            byHospitalRows.computeIfAbsent(row.getHospitalId(), id -> new ArrayList<>()).add(row);
        }

        List<HospitalBreakdown> byHospital = new ArrayList<>(byHospitalRows.size());
        List<HospitalOption> options = new ArrayList<>(byHospitalRows.size());
        for (List<HospitalDiagnosisCount> rows : byHospitalRows.values()) {
            // The total sums the whole list so it is honest about the tail the chart cuts off.
            long totalRecorded = rows.stream().mapToLong(HospitalDiagnosisCount::getTotal).sum();
            List<DiagnosisSlice> top = grouped(
                rows.stream().map(r -> new Row(r.getCode(), r.getDisplay(), r.getTotal())).toList(), limit);
            byHospital.add(new HospitalBreakdown(
                rows.get(0).getHospitalId(), rows.get(0).getHospitalName(), top, totalRecorded));
            options.add(new HospitalOption(rows.get(0).getHospitalId(), rows.get(0).getHospitalName()));
        }
        options.sort(Comparator.comparing(MorbidityAnalyticsServiceImpl::nameOf));

        return new MorbidityDashboardDTO(monthLabel(period), period.label(), period.type(), Scope.NETWORK, null,
            overall, byHospital, options);
    }

    /* ── Scoped: one hospital, empty split ─────────────────────────── */

    private MorbidityDashboardDTO hospitalView(UUID hospitalId, SurveillancePeriod period, int limit,
                                               List<HospitalOption> options) {
        List<DiagnosisSlice> overall = grouped(
            problemRepository.countDiagnosesRecordedInWindow(hospitalId, period.from(), period.to()).stream()
                .map(r -> new Row(r.getCode(), r.getDisplay(), r.getTotal())).toList(), limit);
        String hospitalName = hospitalRepository.findById(hospitalId)
            .map(Hospital::getName)
            .orElse(null);

        return new MorbidityDashboardDTO(monthLabel(period), period.label(), period.type(), Scope.HOSPITAL,
            hospitalName, overall, List.of(), options);
    }

    /* ── grouping ───────────────────────────────────────────────────── */

    private static String monthLabel(SurveillancePeriod period) {
        return period.type() == PeriodType.MONTH ? period.label() : null;
    }

    /** One (code, display, count) row as the repository answers it. */
    private record Row(String code, String display, long total) { }

    /** A row being summed: a listed disease, one code, or one free-text spelling. */
    private static final class Bucket {
        private final String diseaseKey;
        private final boolean immediatelyNotifiable;
        /** Each code once, as first spelled, keyed by its compared form ("b50.9" and "B50.9" are one). */
        private final Map<String, String> codes = new LinkedHashMap<>();
        private String code;
        private String display;
        private long bestRowTotal = -1;
        private long count;

        Bucket(String diseaseKey, boolean immediatelyNotifiable) {
            this.diseaseKey = diseaseKey;
            this.immediatelyNotifiable = immediatelyNotifiable;
        }

        void add(Row row) {
            count += row.total();
            if (row.code() != null && !row.code().isBlank()) {
                codes.putIfAbsent(SurveillanceDiseases.normalise(row.code()), row.code().strip());
            }
            // The most frequent row names the bucket (the repository's order breaks ties).
            if (row.total() > bestRowTotal) {
                bestRowTotal = row.total();
                code = row.code() == null || row.code().isBlank() ? null : row.code().strip();
                display = row.display();
            }
        }

        DiagnosisSlice slice() {
            return new DiagnosisSlice(code, display, count, diseaseKey, List.copyOf(codes.values()), immediatelyNotifiable);
        }
    }

    /**
     * QA D4087: the rows of one scope summed by disease (a listed one), by code (any other), or by
     * spelling (a free-text diagnosis), then ranked and cut to {@code limit}.
     */
    private static List<DiagnosisSlice> grouped(List<Row> rows, int limit) {
        Map<String, Bucket> buckets = new LinkedHashMap<>();
        for (Row row : rows) {
            var disease = SurveillanceDiseases.of(row.code());
            String key;
            Bucket fresh;
            if (disease.isPresent()) {
                key = "disease:" + disease.get().key();
                fresh = new Bucket(disease.get().key(), disease.get().immediatelyNotifiable());
            } else if (row.code() != null && !row.code().isBlank()) {
                key = "code:" + SurveillanceDiseases.normalise(row.code());
                fresh = new Bucket(null, false);
            } else {
                key = "text:" + (row.display() == null ? "" : row.display().strip().toLowerCase(Locale.ROOT));
                fresh = new Bucket(null, false);
            }
            buckets.computeIfAbsent(key, k -> fresh).add(row);
        }
        return buckets.values().stream()
            .map(Bucket::slice)
            .sorted(Comparator.comparingLong(DiagnosisSlice::count).reversed()
                .thenComparing(s -> s.display() == null ? "" : s.display()))
            .limit(limit)
            .toList();
    }
}
