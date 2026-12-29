package com.example.hms.service.analytics;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.payload.dto.analytics.HospitalVisitsDTO;
import com.example.hms.payload.dto.analytics.MorbidityDashboardDTO.Scope;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.EncounterRepository.HospitalVisitCount;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Tenant isolation of the visits-per-hospital chart: the scope comes from
 * {@link RoleValidator#requireActiveHospitalId()} ("null means global"), and a scoped caller never
 * reaches the cross-hospital query nor another hospital's count.
 */
@ExtendWith(MockitoExtension.class)
class VisitVolumeAnalyticsServiceImplTest {

    private static final SurveillancePeriod NOVEMBER = SurveillancePeriod.ofMonth(YearMonth.of(2026, 11));
    private static final LocalDateTime FROM = LocalDateTime.of(2026, 11, 1, 0, 0);
    private static final LocalDateTime TO = LocalDateTime.of(2026, 12, 1, 0, 0);

    @Mock private EncounterRepository encounterRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private RoleValidator roleValidator;

    private VisitVolumeAnalyticsServiceImpl service;
    private final UUID hospitalA = UUID.randomUUID();
    private final UUID hospitalB = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new VisitVolumeAnalyticsServiceImpl(encounterRepository, hospitalRepository, roleValidator);
    }

    @Test
    @DisplayName("a visit is not a planned, cancelled or left-unseen encounter; an open one counts")
    void whatIsNotAVisit() {
        assertThat(VisitVolumeAnalyticsServiceImpl.NOT_A_VISIT).containsExactlyInAnyOrder(
            EncounterStatus.SCHEDULED, EncounterStatus.CANCELLED, EncounterStatus.LEFT_WITHOUT_BEING_SEEN);
    }

    @Test
    @DisplayName("a super-admin in global view reads every hospital, most visits first, and their sum")
    void globalCallerReadsEveryHospital() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(encounterRepository.countReceivedVisitsByHospital(FROM, TO, VisitVolumeAnalyticsServiceImpl.NOT_A_VISIT))
            .thenReturn(List.of(row(hospitalA, "Hospital A", 412), row(hospitalB, "Hospital B", 121)));

        HospitalVisitsDTO result = service.visitsByHospital(NOVEMBER, null);

        assertThat(result.scope()).isEqualTo(Scope.NETWORK);
        assertThat(result.period()).isEqualTo("2026-11");
        assertThat(result.totalVisits()).isEqualTo(533);
        assertThat(result.hospitals()).allMatch(row -> "A1".equals(row.hospitalCode()));
        assertThat(result.hospitals()).extracting(HospitalVisitsDTO.HospitalVisits::hospitalName)
            .containsExactly("Hospital A", "Hospital B");
        assertThat(result.hospitals()).extracting(HospitalVisitsDTO.HospitalVisits::visits).containsExactly(412L, 121L);
    }

    @Test
    @DisplayName("a hospital admin reads their own hospital only and never runs the cross-hospital query")
    void scopedCallerReadsOwnHospitalOnly() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalA);
        when(hospitalRepository.findClinicalById(hospitalA)).thenReturn(Optional.of(hospital(hospitalA, "Hospital A")));
        when(encounterRepository.countReceivedVisitsAtHospital(hospitalA, FROM, TO,
            VisitVolumeAnalyticsServiceImpl.NOT_A_VISIT)).thenReturn(88L);

        HospitalVisitsDTO result = service.visitsByHospital(NOVEMBER, null);

        assertThat(result.scope()).isEqualTo(Scope.HOSPITAL);
        assertThat(result.totalVisits()).isEqualTo(88);
        assertThat(result.hospitals()).singleElement().satisfies(only -> {
            assertThat(only.hospitalId()).isEqualTo(hospitalA);
            assertThat(only.visits()).isEqualTo(88);
        });
        verify(encounterRepository, never()).countReceivedVisitsByHospital(any(), any(), any());
        verify(encounterRepository, never()).countReceivedVisitsAtHospital(
            org.mockito.ArgumentMatchers.eq(hospitalB), any(), any(), any());
    }

    @Test
    @DisplayName("the count shared with the DHIS2 export is the chart's, for the hospital it is given and no other")
    void sharedCountIsTheChartsDefinition() {
        when(encounterRepository.countReceivedVisitsAtHospital(hospitalA, FROM, TO,
            VisitVolumeAnalyticsServiceImpl.NOT_A_VISIT)).thenReturn(88L);

        assertThat(service.receivedVisitsAt(hospitalA, FROM, TO)).isEqualTo(88);

        verify(encounterRepository, never()).countReceivedVisitsByHospital(any(), any(), any());
        verify(encounterRepository, never()).countReceivedVisitsAtHospital(
            org.mockito.ArgumentMatchers.eq(hospitalB), any(), any(), any());
    }

    @Test
    @DisplayName("hospital A's admin naming hospital B is answered as unknown, and nothing is counted")
    void scopedCallerNamingAnotherHospitalIsNotFound() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalA);

        assertThatThrownBy(() -> service.visitsByHospital(NOVEMBER, hospitalB))
            .isInstanceOf(ResourceNotFoundException.class);

        verifyNoInteractions(encounterRepository, hospitalRepository);
    }

    @Test
    @DisplayName("a hospital admin naming their own hospital gets the same page")
    void scopedCallerNamingOwnHospital() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalA);
        when(hospitalRepository.findClinicalById(hospitalA)).thenReturn(Optional.of(hospital(hospitalA, "Hospital A")));
        when(encounterRepository.countReceivedVisitsAtHospital(any(), any(), any(), any())).thenReturn(0L);

        HospitalVisitsDTO result = service.visitsByHospital(NOVEMBER, hospitalA);

        assertThat(result.scope()).isEqualTo(Scope.HOSPITAL);
        assertThat(result.hospitals()).singleElement()
            .satisfies(only -> assertThat(only.visits()).isZero());
    }

    @Test
    @DisplayName("a super-admin in global view narrows to one hospital; an unknown id is not found, uncounted")
    void globalCallerNarrows() {
        UUID unknown = UUID.randomUUID();
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        when(hospitalRepository.findClinicalById(hospitalB)).thenReturn(Optional.of(hospital(hospitalB, "Hospital B")));
        when(hospitalRepository.findClinicalById(unknown)).thenReturn(Optional.empty());
        when(encounterRepository.countReceivedVisitsAtHospital(hospitalB, FROM, TO,
            VisitVolumeAnalyticsServiceImpl.NOT_A_VISIT)).thenReturn(121L);

        HospitalVisitsDTO result = service.visitsByHospital(NOVEMBER, hospitalB);

        assertThat(result.scope()).isEqualTo(Scope.HOSPITAL);
        assertThat(result.hospitals()).singleElement()
            .satisfies(only -> assertThat(only.hospitalName()).isEqualTo("Hospital B"));
        assertThatThrownBy(() -> service.visitsByHospital(NOVEMBER, unknown))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(encounterRepository, never()).countReceivedVisitsAtHospital(
            org.mockito.ArgumentMatchers.eq(unknown), any(), any(), any());
    }

    private static Hospital hospital(UUID id, String name) {
        Hospital hospital = new Hospital();
        hospital.setId(id);
        hospital.setName(name);
        return hospital;
    }

    private static HospitalVisitCount row(UUID id, String name, long total) {
        return new HospitalVisitCount() {
            @Override public UUID getHospitalId() { return id; }
            @Override public String getHospitalCode() { return "A1"; }
            @Override public String getHospitalName() { return name; }
            @Override public long getTotal() { return total; }
        };
    }
}
