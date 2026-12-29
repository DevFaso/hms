package com.example.hms.service.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.hms.model.Hospital;
import com.example.hms.model.integration.Dhis2DataElementMapping;
import com.example.hms.model.integration.Dhis2PeriodType;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.DiagnosisSlice;
import com.example.hms.repository.DeliveryRecordRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.ImmunizationRepository;
import com.example.hms.repository.integration.Dhis2DataElementMappingRepository;
import com.example.hms.service.MortalityService;
import com.example.hms.service.MortalityService.PeriodDeaths;
import com.example.hms.service.analytics.MorbidityAnalyticsService;
import com.example.hms.service.analytics.VisitVolumeAnalyticsService;
import com.example.hms.service.integration.impl.DhisAdxAggregatorImpl;
import com.example.hms.terminology.TerminologyCodes;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

/**
 * The indicators one export sends: only what the dataset maps, each read from the service behind the
 * screen that shows it, for the hospital of the export and no other.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("DHIS2 export indicators: mapped ones only, the screens' figures, one hospital")
class DhisAdxIndicatorAggregationTest {

    private static final String DATASET = "DS00000DEFK";
    private static final LocalDate START = LocalDate.of(2026, 11, 1);
    private static final LocalDate END = LocalDate.of(2026, 11, 30);
    /** The screens' window: the month's first instant, and the first instant after it. */
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Mock private ImmunizationRepository immunizationRepository;
    @Mock private Dhis2DataElementMappingRepository mappingRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private VisitVolumeAnalyticsService visitVolume;
    @Mock private MortalityService mortality;
    @Mock private MorbidityAnalyticsService morbidity;
    @Mock private DeliveryRecordRepository deliveryRecordRepository;

    private DhisAdxAggregatorImpl aggregator;
    private UUID hospitalId;
    private UUID otherHospitalId;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        aggregator = new DhisAdxAggregatorImpl(immunizationRepository, mappingRepository, hospitalRepository,
            visitVolume, mortality, morbidity, deliveryRecordRepository);
        hospitalId = UUID.randomUUID();
        otherHospitalId = UUID.randomUUID();
        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setDhis2OrgUnitUid("OU000000001");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(immunizationRepository.countByVaccineCodeForHospitalInRange(any(), any(), any()))
            .thenReturn(List.of());
    }

    private void mapped(Dhis2DataElementMapping... mappings) {
        when(mappingRepository.findByHospital_IdAndDatasetUidAndActiveTrue(hospitalId, DATASET))
            .thenReturn(List.of(mappings));
    }

    private Dhis2DataElementMapping mapping(String system, String code, String dataElement) {
        return Dhis2DataElementMapping.builder()
            .hospital(hospital).hmsConceptSystem(system).hmsConceptCode(code)
            .dhis2DataElementUid(dataElement).periodType(Dhis2PeriodType.MONTHLY)
            .datasetUid(DATASET).active(true).build();
    }

    private Dhis2DataElementMapping indicator(Dhis2Indicators.Fixed fixed, String dataElement) {
        return mapping(Dhis2Indicators.SYSTEM_INDICATOR, fixed.name(), dataElement);
    }

    private static DiagnosisSlice code(String code, long count) {
        return new DiagnosisSlice(code, "label", count, null, List.of(code), false);
    }

    private static DiagnosisSlice disease(String key, long count) {
        return new DiagnosisSlice("B54", "Paludisme", count, key, List.of("B54", "B50.9"), false);
    }

    private DhisAdxAggregator.AggregationResult run() {
        return aggregator.aggregate(hospitalId, DATASET, Dhis2PeriodType.MONTHLY, START, END);
    }

    private static String valueOf(DhisAdxAggregator.AggregationResult result, String dataElement) {
        return result.values().stream().filter(v -> v.dataElementUid().equals(dataElement))
            .map(AggregatedDataValue::value).findFirst().orElse(null);
    }

    @Test
    @DisplayName("each mapped indicator carries the figure of its screen, on the screens' window")
    void mappedIndicatorsCarryTheScreensFigures() {
        mapped(indicator(Dhis2Indicators.Fixed.CONSULTATIONS, "DEconsult01"),
            indicator(Dhis2Indicators.Fixed.DEATHS, "DEdeaths001"),
            indicator(Dhis2Indicators.Fixed.STILLBIRTHS, "DEstillb001"),
            indicator(Dhis2Indicators.Fixed.DELIVERIES, "DEdeliver01"));
        when(visitVolume.receivedVisitsAt(hospitalId, FROM, TO)).thenReturn(412L);
        when(mortality.deathTotalsAt(hospitalId, FROM, TO)).thenReturn(new PeriodDeaths(7, 2));
        when(deliveryRecordRepository
            .countByHospital_IdAndBirthDateTimeGreaterThanEqualAndBirthDateTimeLessThan(hospitalId, FROM, TO))
            .thenReturn(31L);

        var result = run();

        assertThat(valueOf(result, "DEconsult01")).isEqualTo("412");
        assertThat(valueOf(result, "DEdeaths001")).isEqualTo("7");
        assertThat(valueOf(result, "DEstillb001")).isEqualTo("2");
        assertThat(valueOf(result, "DEdeliver01")).isEqualTo("31");
        assertThat(result.values()).hasSize(4).allSatisfy(v -> assertThat(v.orgUnitUid()).isEqualTo("OU000000001"));
        assertThat(result.skippedCount()).isZero();
        // Deaths and stillbirths are the register's two figures of one read.
        verify(mortality, times(1)).deathTotalsAt(any(), any(), any());
    }

    @Test
    @DisplayName("an indicator without a mapping is neither counted nor sent")
    void unmappedIndicatorsAreNotSent() {
        mapped(indicator(Dhis2Indicators.Fixed.CONSULTATIONS, "DEconsult01"));
        when(visitVolume.receivedVisitsAt(hospitalId, FROM, TO)).thenReturn(5L);

        var result = run();

        assertThat(result.values()).singleElement()
            .satisfies(v -> assertThat(v.dataElementUid()).isEqualTo("DEconsult01"));
        verifyNoInteractions(mortality, morbidity, deliveryRecordRepository);
    }

    @Test
    @DisplayName("with no indicator mapped, nothing but vaccines is read")
    void noIndicatorMappingReadsNothing() {
        mapped(mapping(TerminologyCodes.SYSTEM_CVX, "49", "DE000000049"));

        var result = run();

        assertThat(result.values()).isEmpty();
        verifyNoInteractions(visitVolume, mortality, morbidity, deliveryRecordRepository);
    }

    @Test
    @DisplayName("a mapped indicator with nothing recorded is reported as zero")
    void zeroIsReported() {
        mapped(indicator(Dhis2Indicators.Fixed.DEATHS, "DEdeaths001"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "J18.9", "DEpneumon01"));
        when(mortality.deathTotalsAt(hospitalId, FROM, TO)).thenReturn(new PeriodDeaths(0, 0));
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of());

        var result = run();

        assertThat(valueOf(result, "DEdeaths001")).isEqualTo("0");
        assertThat(valueOf(result, "DEpneumon01")).isEqualTo("0");
    }

    @Test
    @DisplayName("diagnoses: a listed disease by its key, any other by its code whatever its spelling")
    void diagnosesFollowTheSurveillancePage() {
        mapped(mapping(Dhis2Indicators.SYSTEM_DISEASE, "MALARIA", "DEmalaria01"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "j189", "DEpneumon01"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "A09", "DEdiarrh001"));
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of(
            disease("MALARIA", 120), code("J18.9", 14), code("K29.7", 3),
            // A free-text diagnosis has no code: it is nobody's figure.
            new DiagnosisSlice(null, "fièvre", 9, null, List.of(), false)));

        var result = run();

        assertThat(valueOf(result, "DEmalaria01")).isEqualTo("120");
        assertThat(valueOf(result, "DEpneumon01")).isEqualTo("14");
        assertThat(valueOf(result, "DEdiarrh001")).isEqualTo("0");
        assertThat(result.values()).hasSize(3);
        verify(morbidity, times(1)).diagnosisTotalsAt(any(), any(), any());
    }

    @Test
    @DisplayName("a mapping that names nothing counted is left out and counted as skipped")
    void uncountableMappingsAreSkipped() {
        mapped(mapping(Dhis2Indicators.SYSTEM_INDICATOR, "ADMISSIONS", "DEunknown01"),
            mapping(Dhis2Indicators.SYSTEM_DISEASE, "FLU", "DEunknown02"),
            // Counted under MALARIA on the page: it has no figure of its own.
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "B50.9", "DEunknown03"));
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of(disease("MALARIA", 120)));

        var result = run();

        assertThat(result.values()).isEmpty();
        assertThat(result.skippedCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("Rex P2: a stored diagnosis code that is not ICD-10 is skipped, never sent as zero")
    void invalidLegacyDiagnosisCodeIsSkipped() {
        mapped(mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "J1S.9", "DElegacy001"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "pneumonia", "DElegacy002"),
            // A valid code stored without its dot is still counted.
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "J189", "DEpneumon01"));
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of(code("J18.9", 6)));

        var result = run();

        assertThat(result.values()).hasSize(1);
        assertThat(valueOf(result, "DEpneumon01")).isEqualTo("6");
        assertThat(result.skippedCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("Rex P1: an organisation unit a second hospital also holds is refused, nothing is counted")
    void sharedOrganisationUnitIsRefused() {
        when(hospitalRepository.existsByDhis2OrgUnitUidAndIdNot("OU000000001", hospitalId)).thenReturn(true);

        org.assertj.core.api.Assertions.assertThatThrownBy(this::run)
            .isInstanceOfSatisfying(com.example.hms.exception.BusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("dhis2.orgUnit.shared"));
        verifyNoInteractions(visitVolume, mortality, morbidity, deliveryRecordRepository);
    }

    @Test
    @DisplayName("a mapping of another period type is not used")
    void otherPeriodTypeIsNotUsed() {
        Dhis2DataElementMapping weekly = indicator(Dhis2Indicators.Fixed.CONSULTATIONS, "DEconsult01");
        weekly.setPeriodType(Dhis2PeriodType.WEEKLY);
        mapped(weekly);

        assertThat(run().values()).isEmpty();
        verifyNoInteractions(visitVolume);
    }

    @Test
    @DisplayName("mappings that share a DHIS2 element are summed into one value")
    void sharedElementIsSummed() {
        mapped(mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "A09", "DEdiarrh001"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "A08.4", "DEdiarrh001"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "J18.9", "DEpneumon01"));
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of(
            code("A09", 10), code("A08.4", 4), code("J18.9", 6)));

        var result = run();

        assertThat(result.values()).hasSize(2);
        assertThat(valueOf(result, "DEdiarrh001")).isEqualTo("14");
        assertThat(valueOf(result, "DEpneumon01")).isEqualTo("6");
    }

    @Test
    @DisplayName("Rex P1: two spellings of one code on one element are the same cases, counted once")
    void equivalentSpellingsAreCountedOnce() {
        // Rows that predate the canonical spelling: E11.9 and E119 name the same diagnoses.
        mapped(mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "E11.9", "DEdiabete01"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "E119", "DEdiabete01"),
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "e11.9", "DEdiabete01"),
            // The same code on ANOTHER element is a second destination, not a duplicate.
            mapping(Dhis2Indicators.SYSTEM_DIAGNOSIS, "E119", "DEchronic01"));
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of(code("E11.9", 20)));

        var result = run();

        assertThat(valueOf(result, "DEdiabete01")).isEqualTo("20");
        assertThat(valueOf(result, "DEchronic01")).isEqualTo("20");
        assertThat(result.values()).hasSize(2);
        assertThat(result.skippedCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("tenant isolation: every read names the export's hospital, never another")
    void everyReadIsForTheExportsHospital() {
        mapped(indicator(Dhis2Indicators.Fixed.CONSULTATIONS, "DEconsult01"),
            indicator(Dhis2Indicators.Fixed.DEATHS, "DEdeaths001"),
            indicator(Dhis2Indicators.Fixed.DELIVERIES, "DEdeliver01"),
            mapping(Dhis2Indicators.SYSTEM_DISEASE, "MALARIA", "DEmalaria01"));
        // Another hospital holds figures and mappings of its own.
        when(visitVolume.receivedVisitsAt(eq(otherHospitalId), any(), any())).thenReturn(9_999L);
        when(mortality.deathTotalsAt(eq(otherHospitalId), any(), any())).thenReturn(new PeriodDeaths(99, 99));
        when(mortality.deathTotalsAt(eq(hospitalId), any(), any())).thenReturn(new PeriodDeaths(1, 0));
        when(morbidity.diagnosisTotalsAt(eq(otherHospitalId), any(), any()))
            .thenReturn(List.of(disease("MALARIA", 9_999)));

        var result = run();

        assertThat(result.values()).extracting(AggregatedDataValue::value).containsExactly("0", "1", "0", "0");
        verify(mappingRepository, never()).findByHospital_IdAndDatasetUidAndActiveTrue(eq(otherHospitalId), any());
        verify(visitVolume, never()).receivedVisitsAt(eq(otherHospitalId), any(), any());
        verify(mortality, never()).deathTotalsAt(eq(otherHospitalId), any(), any());
        verify(morbidity, never()).diagnosisTotalsAt(eq(otherHospitalId), any(), any());
        verify(deliveryRecordRepository, never())
            .countByHospital_IdAndBirthDateTimeGreaterThanEqualAndBirthDateTimeLessThan(
                eq(otherHospitalId), any(), any());
    }

    @Test
    @DisplayName("only totals leave: a value holds DHIS2 identifiers and a number, nothing of a patient")
    void valuesAreTotalsOnly() {
        mapped(indicator(Dhis2Indicators.Fixed.CONSULTATIONS, "DEconsult01"),
            mapping(Dhis2Indicators.SYSTEM_DISEASE, "MALARIA", "DEmalaria01"));
        when(visitVolume.receivedVisitsAt(hospitalId, FROM, TO)).thenReturn(412L);
        when(morbidity.diagnosisTotalsAt(hospitalId, FROM, TO)).thenReturn(List.of(disease("MALARIA", 120)));

        assertThat(run().values()).allSatisfy(v -> {
            assertThat(v.value()).matches("\\d+");
            assertThat(v.dataElementUid()).matches("^[A-Za-z][A-Za-z0-9]{10}$");
            assertThat(v.categoryOptionComboUid()).isNull();
        });
    }
}
