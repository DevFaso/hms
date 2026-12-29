package com.example.hms.service.maternity;

import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.enums.LaborStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.mapper.LaborMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.labor.LaborEpisode;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.payload.dto.clinical.labor.LabourBoardResponse;
import com.example.hms.payload.dto.clinical.labor.LabourBoardRowResponse;
import com.example.hms.repository.LaborEpisodeRepository;
import com.example.hms.repository.LaborPartographEntryRepository;
import com.example.hms.security.chart.RestrictedChartGate;
import com.example.hms.service.safeguarding.MinorLabourSafeguarding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LabourBoardServiceTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final LocalDateTime NOW = LocalDateTime.now().withNano(0);

    private final LaborEpisodeRepository episodes = mock(LaborEpisodeRepository.class);
    private final LaborPartographEntryRepository entries = mock(LaborPartographEntryRepository.class);
    private final MinorLabourSafeguarding safeguarding = mock(MinorLabourSafeguarding.class);
    private final RestrictedChartGate gate = mock(RestrictedChartGate.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<RestrictedChartGate> gateProvider = mock(ObjectProvider.class);
    private final List<LaborEpisode> ward = new ArrayList<>();
    private final List<LaborPartographEntry> charted = new ArrayList<>();
    private LabourBoardService service;

    @BeforeEach
    void setUp() {
        when(gateProvider.getIfAvailable()).thenReturn(gate);
        when(episodes.findByHospital_IdAndStatusOrderByAdmittedAtDesc(HOSPITAL, LaborStatus.ACTIVE)).thenReturn(ward);
        when(entries.findBoardEntries(anyCollection())).thenReturn(charted);
        service = new LabourBoardService(episodes, entries, new LaborMapper(), safeguarding, gateProvider);
    }

    private LaborEpisode woman(String name, int admittedHoursAgo) {
        Patient patient = Patient.builder().firstName("Synthetic").lastName(name).build();
        patient.setId(UUID.randomUUID());
        Hospital hospital = Hospital.builder().name("Synthetic").build();
        hospital.setId(HOSPITAL);
        LaborEpisode episode = LaborEpisode.builder().patient(patient).hospital(hospital)
            .admittedAt(NOW.minusHours(admittedHoursAgo)).status(LaborStatus.ACTIVE).build();
        episode.setId(UUID.randomUUID());
        ward.add(episode);
        return episode;
    }

    private LaborPartographEntry entry(LaborEpisode episode, int minutesAgo) {
        LaborPartographEntry entry = LaborPartographEntry.builder().episode(episode)
            .observationTime(NOW.minusMinutes(minutesAgo)).build();
        entry.setId(UUID.randomUUID());
        // Oldest first, as the query answers.
        charted.add(entry);
        charted.sort(java.util.Comparator.comparing(LaborPartographEntry::getObservationTime));
        return entry;
    }

    private static List<String> names(LabourBoardResponse board) {
        return board.getRows().stream().map(LabourBoardRowResponse::getPatientName).toList();
    }

    @Test
    @DisplayName("an urgent alert first, then a caution, then the woman nobody has observed for the longest time")
    void mostUrgentFirst() {
        LaborEpisode quietRecent = woman("QuietRecent", 2);
        entry(quietRecent, 10).setFetalHeartRateBpm(140);
        woman("NeverObserved", 5);
        LaborEpisode quietOld = woman("QuietOld", 9);
        entry(quietOld, 200).setFetalHeartRateBpm(138);
        LaborEpisode caution = woman("Caution", 1);
        LaborPartographEntry fever = entry(caution, 5);
        fever.setTemperatureCelsius(38.5);
        fever.addAlert(LaborAlertType.MATERNAL_VITALS, LaborAlertSeverity.CAUTION, "labor-maternal-fever", "fever", "t");
        LaborEpisode urgent = woman("Urgent", 3);
        LaborPartographEntry slow = entry(urgent, 2);
        slow.setFetalHeartRateBpm(90);
        slow.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia", "slow", "f");

        LabourBoardResponse board = service.boardAt(HOSPITAL);

        assertThat(names(board)).containsExactly("Synthetic Urgent", "Synthetic Caution", "Synthetic NeverObserved",
            "Synthetic QuietOld", "Synthetic QuietRecent");
        assertThat(board.getGeneratedAt()).isNotNull();
        assertThat(board.getRows().get(0).getHighestSeverity()).isEqualTo("URGENT");
        assertThat(board.getRows().get(0).getAlerts()).singleElement().satisfies(alert -> {
            assertThat(alert.getCode()).isEqualTo("labor-fetal-bradycardia");
            assertThat(alert.getMessage()).isEqualTo("slow");
            assertThat(alert.getObservedAt()).isEqualTo(NOW.minusMinutes(2));
        });
        assertThat(board.getRows().get(2).getHighestSeverity()).isNull();
    }

    @Test
    @DisplayName("each measure shows its newest charted value with the time it was observed")
    void latestValueOfEachMeasure() {
        LaborEpisode episode = woman("Values", 6);
        LaborPartographEntry first = entry(episode, 120);
        first.setFetalHeartRateBpm(132);
        first.setCervicalDilationCm(5);
        first.setSystolicBpMmHg(118);
        first.setDiastolicBpMmHg(76);
        first.setPulseBpm(84);
        first.setTemperatureCelsius(37.1);
        first.setContractionsPerTenMinutes(3);
        LaborPartographEntry second = entry(episode, 30);
        second.setFetalHeartRateBpm(144);
        second.setSystolicBpMmHg(122);

        LabourBoardRowResponse row = service.boardAt(HOSPITAL).getRows().get(0);

        assertThat(row.getEntryCount()).isEqualTo(2);
        assertThat(row.getLatestObservationAt()).isEqualTo(NOW.minusMinutes(30));
        assertThat(row.getFetalHeartRateBpm()).isEqualTo(144);
        assertThat(row.getFetalHeartRateAt()).isEqualTo(NOW.minusMinutes(30));
        assertThat(row.getCervicalDilationCm()).isEqualTo(5);
        assertThat(row.getCervicalDilationAt()).isEqualTo(NOW.minusMinutes(120));
        // The pair is one entry's: the newer entry measured the systolic only.
        assertThat(row.getSystolicBpMmHg()).isEqualTo(122);
        assertThat(row.getDiastolicBpMmHg()).isNull();
        assertThat(row.getBloodPressureAt()).isEqualTo(NOW.minusMinutes(30));
        assertThat(row.getPulseBpm()).isEqualTo(84);
        assertThat(row.getTemperatureCelsius()).isEqualTo(37.1);
        assertThat(row.getContractionsPerTenMinutes()).isEqualTo(3);
        assertThat(row.getAlerts()).isEmpty();
        assertThat(row.isChartRestricted()).isFalse();
    }

    @Test
    @DisplayName("a woman nothing was charted for has a row with no value, never a zero")
    void nothingCharted() {
        woman("Admitted", 1);

        LabourBoardRowResponse row = service.boardAt(HOSPITAL).getRows().get(0);

        assertThat(row.getEntryCount()).isZero();
        assertThat(row.getLatestObservationAt()).isNull();
        assertThat(row.getFetalHeartRateBpm()).isNull();
        assertThat(row.getCervicalDilationCm()).isNull();
        assertThat(row.getAlerts()).isEmpty();
    }

    @Test
    @DisplayName("a restricted chart keeps its row with who and since when only, and its partograph is not read")
    void aRestrictedChartIsShownWithoutClinicalData() {
        LaborEpisode restricted = woman("Restricted", 4);
        LaborEpisode open = woman("Open", 2);
        LaborPartographEntry slow = entry(open, 5);
        slow.setFetalHeartRateBpm(90);
        when(gate.isSubject()).thenReturn(true);
        when(gate.anyRestricted()).thenReturn(true);
        when(gate.blockedAmong(any())).thenReturn(Set.of(restricted.getPatient().getId()));
        when(safeguarding.coveredThresholdYears(any(), any())).thenReturn(13);

        LabourBoardResponse board = service.boardAt(HOSPITAL);

        LabourBoardRowResponse row = board.getRows().stream().filter(LabourBoardRowResponse::isChartRestricted).findFirst()
            .orElseThrow();
        assertThat(row.getPatientId()).isEqualTo(restricted.getPatient().getId());
        assertThat(row.getPatientName()).isEqualTo("Synthetic Restricted");
        assertThat(row.getAdmittedAt()).isEqualTo(restricted.getAdmittedAt());
        assertThat(row.getMinorSafeguardingUnderYears()).isNull();
        assertThat(row.getGestationalAgeWeeks()).isNull();
        assertThat(row.getLatestObservationAt()).isNull();
        assertThat(row.getFetalHeartRateBpm()).isNull();
        assertThat(row.getAlerts()).isEmpty();
        assertThat(row.getHighestSeverity()).isNull();
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Collection<UUID>> read = ArgumentCaptor.forClass(Collection.class);
        verify(entries).findBoardEntries(read.capture());
        assertThat(read.getValue()).containsExactly(open.getId());
    }

    @Test
    @DisplayName("an empty ward is an empty board, with its time")
    void anEmptyWard() {
        LabourBoardResponse board = service.boardAt(HOSPITAL);

        assertThat(board.getRows()).isEmpty();
        assertThat(board.getGeneratedAt()).isNotNull();
        verify(entries, never()).findBoardEntries(any());
    }

    @Test
    @DisplayName("there is no board without a hospital")
    void aHospitalIsRequired() {
        assertThatThrownBy(() -> service.boardAt(null)).isInstanceOf(BusinessException.class);
        verifyNoInteractions(episodes, entries);
    }
}
