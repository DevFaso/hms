package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.AdmissionType;
import com.example.hms.model.Encounter;
import com.example.hms.repository.AdmissionEpisodeRow;
import com.example.hms.repository.AdmissionRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Review of #1775: which visits belong to another admission's episode. */
@DisplayName("A visit of another admission's episode")
class EpisodeOriginTest {

    private static final LocalDateTime ADMITTED = LocalDateTime.of(2026, 12, 23, 15, 0);

    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final AdmissionEpisodeRow stay = stay(UUID.randomUUID(), ADMITTED);

    private static AdmissionEpisodeRow stay(UUID id, LocalDateTime admitted) {
        return new AdmissionEpisodeRow(id, UUID.randomUUID(), UUID.randomUUID(), AdmissionType.EMERGENCY, admitted,
            admitted, null);
    }

    private static Encounter visit(UUID ledTo, LocalDateTime began) {
        Encounter visit = new Encounter();
        visit.setLedToAdmissionId(ledTo);
        visit.setEncounterDate(began);
        return visit;
    }

    private void lastDischarge(LocalDateTime at) {
        when(admissions.findLastDischargeBefore(stay.patientId(), stay.hospitalId(), stay.id(), ADMITTED,
            EpisodeOrigin.NOT_AN_EPISODE)).thenReturn(at);
    }

    @Test
    void theOneThisAdmissionEndedIsItsOwnWhateverCameBefore() {
        lastDischarge(ADMITTED.minusHours(1));
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit(stay.id(), ADMITTED.minusHours(3)), stay, admissions)).isFalse();
    }

    @Test
    void theOneAnotherAdmissionEndedIsNotUnlessThatOneWasCancelled() {
        UUID other = UUID.randomUUID();
        Encounter visit = visit(other, ADMITTED.minusHours(3));
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit, stay, admissions)).isTrue();
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit, stay, null)).as("nothing to ask").isTrue();
        when(admissions.existsByIdAndStatus(other, AdmissionStatus.CANCELLED)).thenReturn(true);
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit, stay, admissions)).isFalse();
    }

    @Test
    void theOneBegunBeforeAnEarlierStayEndedIsThatStays() {
        lastDischarge(ADMITTED.minusHours(2));
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit(null, ADMITTED.minusHours(3)), stay, admissions)).isTrue();
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit(null, ADMITTED.minusHours(1)), stay, admissions)).isFalse();
        lastDischarge(null);
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit(null, ADMITTED.minusHours(3)), stay, admissions))
            .as("no earlier stay").isFalse();
    }

    @Test
    void anUnknownTimeExcludesNothing() {
        lastDischarge(ADMITTED.minusHours(2));
        Encounter visit = visit(null, ADMITTED.minusHours(3));
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit, stay, null)).isFalse();
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit, stay(null, ADMITTED), admissions)).isFalse();
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit, stay(stay.id(), null), admissions)).isFalse();
        assertThat(EpisodeOrigin.ofAnotherAdmission(visit(null, null), stay, admissions)).isFalse();
    }
}
