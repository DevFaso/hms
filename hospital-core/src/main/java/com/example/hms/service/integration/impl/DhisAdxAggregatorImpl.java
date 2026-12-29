package com.example.hms.service.integration.impl;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.integration.Dhis2DataElementMapping;
import com.example.hms.model.integration.Dhis2PeriodType;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.DiagnosisSlice;
import com.example.hms.repository.DeliveryRecordRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.ImmunizationRepository;
import com.example.hms.repository.integration.Dhis2DataElementMappingRepository;
import com.example.hms.service.MortalityService;
import com.example.hms.service.analytics.MorbidityAnalyticsService;
import com.example.hms.service.analytics.SurveillanceDiseases;
import com.example.hms.service.analytics.VisitVolumeAnalyticsService;
import com.example.hms.service.integration.AggregatedDataValue;
import com.example.hms.service.integration.Dhis2Indicators;
import com.example.hms.service.integration.DhisAdxAggregator;
import com.example.hms.terminology.TerminologyCodes;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Counts completed, active immunizations per CVX code for a hospital
 * within a date range, then resolves each CVX code to its DHIS2
 * dataElement UID via {@code dhis2_dataelement_mapping}; and computes the
 * indicators of {@link Dhis2Indicators} the dataset maps.
 *
 * <p>Vaccine codes without a mapping are skipped (logged + counted) — the
 * orchestrator records the skipped count on {@code dhis2_export_run}
 * so operators can see whether their mapping table is up-to-date. An
 * indicator without a mapping is simply not sent: it is opted into, one
 * mapping at a time.
 *
 * <p>No figure is counted here: each indicator is read from the service
 * behind the screen that shows it (visits chart, mortality register,
 * top diagnoses), so an exported total equals the one on screen.
 */
@Service
@Transactional(readOnly = true)
public class DhisAdxAggregatorImpl implements DhisAdxAggregator {

    private static final Logger log = LoggerFactory.getLogger(DhisAdxAggregatorImpl.class);

    private final ImmunizationRepository immunizationRepository;
    private final Dhis2DataElementMappingRepository mappingRepository;
    private final HospitalRepository hospitalRepository;
    private final VisitVolumeAnalyticsService visitVolume;
    private final MortalityService mortality;
    private final MorbidityAnalyticsService morbidity;
    private final DeliveryRecordRepository deliveryRecordRepository;

    public DhisAdxAggregatorImpl(ImmunizationRepository immunizationRepository,
                                 Dhis2DataElementMappingRepository mappingRepository,
                                 HospitalRepository hospitalRepository,
                                 VisitVolumeAnalyticsService visitVolume,
                                 MortalityService mortality,
                                 MorbidityAnalyticsService morbidity,
                                 DeliveryRecordRepository deliveryRecordRepository) {
        this.immunizationRepository = immunizationRepository;
        this.mappingRepository = mappingRepository;
        this.hospitalRepository = hospitalRepository;
        this.visitVolume = visitVolume;
        this.mortality = mortality;
        this.morbidity = morbidity;
        this.deliveryRecordRepository = deliveryRecordRepository;
    }

    /** The hospital's DHIS2 organisation unit; without one nothing can be addressed to DHIS2. */
    private String requireOrgUnit(UUID hospitalId) {
        final Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
        final String orgUnitUid = hospital.getDhis2OrgUnitUid();
        if (orgUnitUid == null || orgUnitUid.isBlank()) {
            // Said to the administrator, who can now enter it in the configuration tab.
            throw new BusinessException("dhis2.orgUnit.missing");
        }
        // DHIS2 keeps one value per element, unit and period: sent for a unit a second hospital
        // also holds, these totals would replace that hospital's. The form refuses a new duplicate
        // and V813 indexes the column, but two hospitals bound by hand before either existed stay
        // bound, so every export (manual or scheduled: both come through here) checks again.
        if (hospitalRepository.existsByDhis2OrgUnitUidAndIdNot(orgUnitUid, hospitalId)) {
            throw new BusinessException("dhis2.orgUnit.shared");
        }
        return orgUnitUid;
    }

    @Override
    public AggregationResult aggregate(UUID hospitalId,
                                       String datasetUid,
                                       Dhis2PeriodType periodType,
                                       LocalDate periodStart,
                                       LocalDate periodEnd) {
        final AggregationResult vaccines =
            aggregateImmunizations(hospitalId, datasetUid, periodType, periodStart, periodEnd);
        final AggregationResult indicators =
            aggregateIndicators(hospitalId, datasetUid, periodType, periodStart, periodEnd);

        // One value per (dataElement, categoryOptionCombo): DHIS2 holds a single value there, and
        // the outbox refuses two. Mappings that share one are summed, in first-seen order.
        final Map<String, AggregatedDataValue> merged = new LinkedHashMap<>();
        final List<AggregatedDataValue> all = new ArrayList<>(vaccines.values());
        all.addAll(indicators.values());
        for (AggregatedDataValue value : all) {
            final String key = value.dataElementUid() + '|'
                + (value.categoryOptionComboUid() == null ? "" : value.categoryOptionComboUid());
            merged.merge(key, value, (a, b) -> new AggregatedDataValue(
                a.orgUnitUid(), a.dataElementUid(), a.categoryOptionComboUid(),
                Long.toString(Long.parseLong(a.value()) + Long.parseLong(b.value()))));
        }
        return new AggregationResult(List.copyOf(merged.values()),
            vaccines.skippedCount() + indicators.skippedCount(), vaccines.orgUnitUid());
    }

    @Override
    public AggregationResult aggregateIndicators(UUID hospitalId,
                                                 String datasetUid,
                                                 Dhis2PeriodType periodType,
                                                 LocalDate periodStart,
                                                 LocalDate periodEnd) {
        final String orgUnitUid = requireOrgUnit(hospitalId);
        final List<Dhis2DataElementMapping> mappings = mappingRepository
            .findByHospital_IdAndDatasetUidAndActiveTrue(hospitalId, datasetUid).stream()
            .filter(m -> m.getPeriodType() == periodType)
            .filter(m -> INDICATOR_SYSTEMS.contains(m.getHmsConceptSystem()))
            .toList();
        if (mappings.isEmpty()) {
            return new AggregationResult(List.of(), 0, orgUnitUid);
        }

        // The screens count on [from, to): the period's first instant to the day after its last.
        final LocalDateTime from = periodStart.atStartOfDay();
        final LocalDateTime to = periodEnd.plusDays(1).atStartOfDay();
        final IndicatorSource source = new IndicatorSource(hospitalId, from, to);

        final List<AggregatedDataValue> values = new ArrayList<>();
        // One figure reaches one DHIS2 element once. Rows saved before codes were stored under one
        // spelling ("E119" beside "E11.9") name the same cases: summed, they would double the count.
        final Set<String> sent = new HashSet<>();
        int skipped = 0;
        for (Dhis2DataElementMapping mapping : mappings) {
            if (!sent.add(sourceKey(mapping) + '>' + mapping.getDhis2DataElementUid() + '|'
                + (mapping.getDhis2CategoryOptionComboUid() == null ? "" : mapping.getDhis2CategoryOptionComboUid()))) {
                log.info("DHIS2 ADX aggregator: mapping {} repeats a figure already sent to its element (hospital={} dataset={})",
                    mapping.getId(), hospitalId, datasetUid);
                skipped++;
                continue;
            }
            final OptionalLong count = source.countFor(mapping);
            if (count.isEmpty()) {
                log.info("DHIS2 ADX aggregator: mapping {} names nothing e-Keneya counts (hospital={} dataset={})",
                    mapping.getId(), hospitalId, datasetUid);
                skipped++;
                continue;
            }
            values.add(new AggregatedDataValue(
                orgUnitUid,
                mapping.getDhis2DataElementUid(),
                mapping.getDhis2CategoryOptionComboUid(),
                Long.toString(count.getAsLong())));
        }
        return new AggregationResult(values, skipped, orgUnitUid);
    }

    /** What a mapping counts, whatever spelling its code was stored with. */
    private static String sourceKey(Dhis2DataElementMapping mapping) {
        final String system = mapping.getHmsConceptSystem();
        final String code = mapping.getHmsConceptCode() == null ? "" : mapping.getHmsConceptCode().strip();
        return system + '#' + (Dhis2Indicators.SYSTEM_DIAGNOSIS.equals(system)
            ? SurveillanceDiseases.normalise(code) : code);
    }

    private static final Set<String> INDICATOR_SYSTEMS = Set.of(
        Dhis2Indicators.SYSTEM_INDICATOR, Dhis2Indicators.SYSTEM_DISEASE, Dhis2Indicators.SYSTEM_DIAGNOSIS);

    /**
     * The figures of one hospital and window, each read at most once from the service that owns its
     * definition, and only when a mapping asks for it.
     */
    private final class IndicatorSource {
        private final UUID hospitalId;
        private final LocalDateTime from;
        private final LocalDateTime to;
        private MortalityService.PeriodDeaths deaths;
        private List<DiagnosisSlice> diagnoses;

        IndicatorSource(UUID hospitalId, LocalDateTime from, LocalDateTime to) {
            this.hospitalId = hospitalId;
            this.from = from;
            this.to = to;
        }

        /** The total a mapping asks for; empty when it names nothing that is counted. */
        OptionalLong countFor(Dhis2DataElementMapping mapping) {
            final String system = mapping.getHmsConceptSystem();
            final String code = mapping.getHmsConceptCode();
            if (Dhis2Indicators.SYSTEM_INDICATOR.equals(system)) {
                return Dhis2Indicators.Fixed.of(code)
                    .map(fixed -> OptionalLong.of(fixed(fixed)))
                    .orElseGet(OptionalLong::empty);
            }
            if (Dhis2Indicators.SYSTEM_DISEASE.equals(system)) {
                final String key = code == null ? "" : code.strip();
                if (SurveillanceDiseases.ALL.stream().noneMatch(d -> d.key().equals(key))) {
                    return OptionalLong.empty();
                }
                return OptionalLong.of(diagnoses().stream()
                    .filter(slice -> key.equals(slice.diseaseKey()))
                    .mapToLong(DiagnosisSlice::count).sum());
            }
            // An ICD-10 code. One that belongs to a listed disease has no row of its own on the
            // surveillance page (it is counted under the disease), so it has no figure to send.
            final String wanted = SurveillanceDiseases.normalise(code);
            // A row saved before codes were checked ("J1S.9", "pneumonia") matches no diagnosis: it
            // would send 0 for ever and look reported. Same check as on save; left out, skipped.
            if (wanted.isEmpty() || !TerminologyCodes.isValidIcd10(Dhis2Indicators.canonicalIcd10(code))
                || SurveillanceDiseases.of(code).isPresent()) {
                return OptionalLong.empty();
            }
            return OptionalLong.of(diagnoses().stream()
                .filter(slice -> slice.diseaseKey() == null && slice.code() != null)
                .filter(slice -> wanted.equals(SurveillanceDiseases.normalise(slice.code())))
                .mapToLong(DiagnosisSlice::count).sum());
        }

        private long fixed(Dhis2Indicators.Fixed indicator) {
            return switch (indicator) {
                case CONSULTATIONS -> visitVolume.receivedVisitsAt(hospitalId, from, to);
                case DEATHS -> deaths().deathsAfterLiveBirth();
                case STILLBIRTHS -> deaths().stillbirths();
                case DELIVERIES -> deliveryRecordRepository
                    .countByHospital_IdAndBirthDateTimeGreaterThanEqualAndBirthDateTimeLessThan(
                        hospitalId, from, to);
            };
        }

        private MortalityService.PeriodDeaths deaths() {
            if (deaths == null) {
                deaths = mortality.deathTotalsAt(hospitalId, from, to);
            }
            return deaths;
        }

        private List<DiagnosisSlice> diagnoses() {
            if (diagnoses == null) {
                diagnoses = morbidity.diagnosisTotalsAt(hospitalId, from, to);
            }
            return diagnoses;
        }
    }

    @Override
    public AggregationResult aggregateImmunizations(UUID hospitalId,
                                                    String datasetUid,
                                                    Dhis2PeriodType periodType,
                                                    LocalDate periodStart,
                                                    LocalDate periodEnd) {
        final String orgUnitUid = requireOrgUnit(hospitalId);

        // QA D1003: a dose without a CVX code cannot be mapped; it is counted
        // as one skipped group (and logged) rather than vanishing silently.
        final long uncoded = immunizationRepository
            .countUncodedForHospitalInRange(hospitalId, periodStart, periodEnd);
        final int uncodedSkipped = uncoded > 0 ? 1 : 0;
        if (uncoded > 0) {
            log.info("DHIS2 ADX aggregator: skipping {} dose(s) without a CVX code for hospital={} period={}..{}",
                uncoded, hospitalId, periodStart, periodEnd);
        }

        // [hospitalId, range] -> list of [vaccineCode, count]
        final List<Object[]> rawCounts = immunizationRepository
            .countByVaccineCodeForHospitalInRange(hospitalId, periodStart, periodEnd);
        if (rawCounts.isEmpty()) {
            log.info("DHIS2 ADX aggregator: no coded immunizations for hospital={} period={}..{}",
                hospitalId, periodStart, periodEnd);
            return new AggregationResult(List.of(), uncodedSkipped, orgUnitUid);
        }

        // Batch resolve CVX -> DHIS2 dataElement UID in one query.
        final Set<String> cvxCodes = rawCounts.stream()
            .map(row -> (String) row[0])
            .collect(Collectors.toSet());

        final List<Dhis2DataElementMapping> mappings = mappingRepository
            .findByHospital_IdAndDatasetUidAndHmsConceptSystemAndHmsConceptCodeInAndActiveTrue(
                hospitalId, datasetUid, TerminologyCodes.SYSTEM_CVX, cvxCodes);

        // Filter by periodType so a mapping authored for a different
        // granularity (e.g. weekly mapping when this run is monthly) is
        // not silently used. Mappings are period-type-scoped per the
        // service contract and the V68 column.
        final Map<String, Dhis2DataElementMapping> mappingByCvx = new HashMap<>();
        for (Dhis2DataElementMapping m : mappings) {
            if (m.getPeriodType() == periodType) {
                mappingByCvx.put(m.getHmsConceptCode(), m);
            }
        }

        final List<AggregatedDataValue> values = new ArrayList<>();
        int skipped = uncodedSkipped;
        for (Object[] row : rawCounts) {
            final String cvx = (String) row[0];
            final Long count = (Long) row[1];
            final Dhis2DataElementMapping mapping = mappingByCvx.get(cvx);
            if (mapping == null) {
                log.info("DHIS2 ADX aggregator: skipping CVX={} (no {} mapping for dataset {})",
                    cvx, periodType, datasetUid);
                skipped++;
                continue;
            }
            values.add(new AggregatedDataValue(
                orgUnitUid,
                mapping.getDhis2DataElementUid(),
                mapping.getDhis2CategoryOptionComboUid(),
                Long.toString(count)));
        }

        return new AggregationResult(values, skipped, orgUnitUid);
    }
}
