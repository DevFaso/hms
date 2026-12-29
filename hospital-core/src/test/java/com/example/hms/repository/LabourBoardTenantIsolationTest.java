package com.example.hms.repository;

import com.example.hms.enums.LaborAlertSeverity;
import com.example.hms.enums.LaborAlertType;
import com.example.hms.enums.LaborStatus;
import com.example.hms.mapper.LaborMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.labor.LaborEpisode;
import com.example.hms.model.labor.LaborPartographEntry;
import com.example.hms.payload.dto.clinical.labor.LabourBoardResponse;
import com.example.hms.payload.dto.clinical.labor.LabourBoardRowResponse;
import com.example.hms.security.chart.RestrictedChartGate;
import com.example.hms.service.maternity.LabourBoardService;
import com.example.hms.service.safeguarding.MinorLabourSafeguarding;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * The labour board is ONE hospital's: through the real queries, a hospital reads its own women in labour, with
 * their own partograph values and alerts, and nothing of the hospital next door; a labour that ended is not on it.
 */
@TenantScopedDataJpaTest
class LabourBoardTenantIsolationTest {

    @Autowired LaborEpisodeRepository episodes;
    @Autowired LaborPartographEntryRepository entries;
    @Autowired TestEntityManager entities;

    private final LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
    private final String tag = UUID.randomUUID().toString().substring(0, 8);
    private LabourBoardService service;
    private Hospital here;
    private Hospital nextDoor;

    @BeforeEach
    void twoHospitals() {
        @SuppressWarnings("unchecked")
        ObjectProvider<RestrictedChartGate> noGate = mock(ObjectProvider.class);
        service = new LabourBoardService(episodes, entries, new LaborMapper(), mock(MinorLabourSafeguarding.class),
            noGate);
        here = hospital("H");
        nextDoor = hospital("N");
    }

    @Test
    @DisplayName("each hospital's board shows its own women, values and alerts, and none of the other's")
    void oneHospitalNeverReadsTheOther() {
        LaborEpisode ours = episode(here, "Ours", LaborStatus.ACTIVE);
        LaborPartographEntry slow = entry(ours, 20);
        slow.setFetalHeartRateBpm(92);
        slow.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-bradycardia",
            "ours", "fetalHeartRateBpm");
        LaborEpisode theirs = episode(nextDoor, "Theirs", LaborStatus.ACTIVE);
        LaborPartographEntry fast = entry(theirs, 10);
        fast.setFetalHeartRateBpm(171);
        fast.addAlert(LaborAlertType.FETAL_HEART_RATE, LaborAlertSeverity.URGENT, "labor-fetal-tachycardia",
            "theirs", "fetalHeartRateBpm");
        entities.flush();
        entities.clear();

        LabourBoardResponse boardHere = service.boardAt(here.getId());
        LabourBoardResponse boardNextDoor = service.boardAt(nextDoor.getId());

        assertThat(boardHere.getRows()).singleElement().satisfies(row -> {
            assertThat(row.getEpisodeId()).isEqualTo(ours.getId());
            assertThat(row.getHospitalId()).isEqualTo(here.getId());
            assertThat(row.getPatientName()).isEqualTo("Synthetic Ours");
            assertThat(row.getFetalHeartRateBpm()).isEqualTo(92);
            assertThat(row.getEntryCount()).isEqualTo(1);
            assertThat(row.getAlerts()).singleElement()
                .satisfies(alert -> assertThat(alert.getCode()).isEqualTo("labor-fetal-bradycardia"));
        });
        assertThat(boardNextDoor.getRows()).singleElement().satisfies(row -> {
            assertThat(row.getEpisodeId()).isEqualTo(theirs.getId());
            assertThat(row.getFetalHeartRateBpm()).isEqualTo(171);
            assertThat(row.getAlerts()).singleElement()
                .satisfies(alert -> assertThat(alert.getCode()).isEqualTo("labor-fetal-tachycardia"));
        });
        assertThat(service.boardAt(hospital("X").getId()).getRows()).as("a third hospital").isEmpty();
    }

    @Test
    @DisplayName("a labour that ended or left for another hospital is no longer on the board it was on")
    void onlyActiveLaboursAreShown() {
        episode(here, "Active", LaborStatus.ACTIVE);
        for (LaborStatus over : new LaborStatus[] {LaborStatus.DELIVERED, LaborStatus.CLOSED,
            LaborStatus.TRANSFERRED_OUT, LaborStatus.LEFT_WITHOUT_HANDOVER}) {
            LaborEpisode ended = episode(here, over.name(), over);
            entry(ended, 30).setFetalHeartRateBpm(140);
        }
        entities.flush();
        entities.clear();

        assertThat(service.boardAt(here.getId()).getRows()).extracting(LabourBoardRowResponse::getPatientName)
            .containsExactly("Synthetic Active");
    }

    @Test
    @DisplayName("the entries come back oldest first with their alerts, whatever order they were written in")
    void theWardIsReadInOneOrderedQuery() {
        LaborEpisode ours = episode(here, "Ordered", LaborStatus.ACTIVE);
        entry(ours, 10).setCervicalDilationCm(7);
        entry(ours, 90).setCervicalDilationCm(5);
        entities.flush();
        entities.clear();

        LabourBoardRowResponse row = service.boardAt(here.getId()).getRows().get(0);

        assertThat(row.getCervicalDilationCm()).isEqualTo(7);
        assertThat(row.getCervicalDilationAt()).isEqualTo(now.minusMinutes(10));
        assertThat(row.getLatestObservationAt()).isEqualTo(now.minusMinutes(10));
        assertThat(row.getEntryCount()).isEqualTo(2);
    }

    private Hospital hospital(String name) {
        return entities.persist(Hospital.builder().name("Synthetic " + name).code(name + "-" + tag).build());
    }

    private LaborEpisode episode(Hospital hospital, String name, LaborStatus status) {
        String unique = name + "-" + hospital.getCode();
        User user = entities.persist(User.builder().username(unique).passwordHash("synthetic-no-login")
            .email(unique + "@example.invalid").firstName("Synthetic").lastName(name).build());
        Patient patient = entities.persist(Patient.builder().firstName("Synthetic").lastName(name)
            .dateOfBirth(LocalDate.of(1995, 1, 1)).phoneNumberPrimary("board-" + unique).user(user)
            .hospitalId(hospital.getId()).active(true).build());
        return entities.persist(LaborEpisode.builder().patient(patient).hospital(hospital)
            .admittedAt(now.minusHours(3)).status(status).build());
    }

    private LaborPartographEntry entry(LaborEpisode episode, int minutesAgo) {
        return entities.persist(LaborPartographEntry.builder().episode(episode).patient(episode.getPatient())
            .hospital(episode.getHospital()).observationTime(now.minusMinutes(minutesAgo))
            .documentedAt(now.minusMinutes(minutesAgo)).build());
    }
}
