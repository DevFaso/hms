package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.model.Admission;
import com.example.hms.model.AdmissionBedStay;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.Treatment;
import com.example.hms.repository.AdmissionBedStayRepository;
import com.example.hms.repository.AdmissionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.example.hms.service.billing.BedStayFixtures.period;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * QA R101-04 (r101, provisional rule): a newborn is billed bed days only for the days in a cot of
 * their own; a healthy newborn rooming in with the mother, with no cot, was billed two hospital days
 * (10 000 F). Every other admission is billed the nights of its stay as before.
 */
class BedDaysChargeSourceTest {

    /** Admitted on the 12th at 10:00, discharged on the 14th at 09:00: two nights. */
    private static final LocalDateTime ADMITTED = LocalDateTime.of(2026, 12, 12, 10, 0);
    private static final LocalDateTime DISCHARGED = LocalDateTime.of(2026, 12, 14, 9, 0);

    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final AdmissionBedStayRepository bedStays = mock(AdmissionBedStayRepository.class);
    private final BedDaysChargeSource source = new BedDaysChargeSource(admissions, bedStays);

    private Hospital hospital;
    private Admission stay;
    private VisitChargeSource.Visit visit;

    @BeforeEach
    void aTwoNightStay() {
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setHospital(hospital);
        stay.setAdmissionType(AdmissionType.NEWBORN);
        stay.setAdmissionDateTime(ADMITTED);
        stay.setActualDischargeDateTime(DISCHARGED);
        when(admissions.findById(stay.getId())).thenReturn(Optional.of(stay));
        Encounter encounter = new Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        encounter.setAdmissionId(stay.getId());
        Treatment day = new Treatment();
        day.setId(UUID.randomUUID());
        day.setName("Hospitalisation");
        day.setPrice(new BigDecimal("5000"));
        day.setActive(true);
        visit = new VisitChargeSource.Visit(encounter, DISCHARGED, new VisitPriceList(List.of(day)), null);
    }

    private void periods(AdmissionBedStay... periods) {
        when(bedStays.findByAdmissionIdAndHospitalIdOrderByStartedAtAsc(stay.getId(), hospital.getId()))
            .thenReturn(List.of(periods));
    }

    private List<Integer> billedDays() {
        return source.charges(visit).stream().map(VisitChargeSource.VisitCharge::quantity).toList();
    }

    @Test
    @DisplayName("R101-04: a newborn rooming in with the mother, with no bed, has no bed-day line")
    void aRoomingInNewbornWithoutABedIsChargedNoBedDays() {
        periods();

        assertThat(source.charges(visit)).isEmpty();
    }

    @Test
    @DisplayName("R101-04: a newborn given a cot on day 2 is charged from day 2 (one night of two)")
    void aNewbornGivenACotOnDayTwoIsChargedFromDayTwo() {
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 13, 8, 0), null));

        assertThat(billedDays()).containsExactly(1);
        assertThat(source.charges(visit).get(0).unitPrice()).isEqualByComparingTo("5000");
    }

    @Test
    @DisplayName("R101-04: the mother, in her bed the whole stay, is charged the nights of the stay as before")
    void theMotherIsChargedAsBefore() {
        stay.setAdmissionType(AdmissionType.LABOR_DELIVERY);
        periods(period(UUID.randomUUID(), ADMITTED.plusMinutes(20), DISCHARGED));

        assertThat(billedDays()).containsExactly(2);
    }

    @Test
    @DisplayName("QA r117 M-02: an observation under a day billed the ward day, for want of a linked price, says so")
    void anObservationBilledAsAWardDaySaysSo() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        TariffResolver.Tariffs tariffs = org.mockito.Mockito.mock(TariffResolver.Tariffs.class);
        when(tariffs.find(any(), any())).thenReturn(Optional.empty());
        when(tariffs.find(com.example.hms.enums.PriceListLinkType.SYSTEM, "BED_DAY")).thenReturn(Optional.of(
            new TariffResolver.Tariff(UUID.randomUUID(), UUID.randomUUID(), "Journée d’hospitalisation", new BigDecimal("5000"))));
        visit = new VisitChargeSource.Visit(visit.encounter(), DISCHARGED, new VisitPriceList(List.of()), tariffs);
        stay.setAdmissionType(AdmissionType.OBSERVATION);
        stay.setActualDischargeDateTime(ADMITTED.plusMinutes(8));

        assertThat(source.charges(visit)).singleElement().satisfies(line -> {
            assertThat(line.tariff().label()).isEqualTo("Journée d’hospitalisation (tarif par défaut appliqué)");
            assertThat(line.unitPrice()).isEqualByComparingTo("5000");
            assertThat(line.quantity()).isEqualTo(1);
        });

        when(tariffs.find(com.example.hms.enums.PriceListLinkType.SYSTEM, "BED_DAY_OBSERVATION")).thenReturn(Optional.of(
            new TariffResolver.Tariff(UUID.randomUUID(), UUID.randomUUID(), "Mise en observation", new BigDecimal("3000"))));
        assertThat(source.charges(visit)).singleElement().satisfies(line -> {
            assertThat(line.tariff().label()).isEqualTo("Mise en observation");
            assertThat(line.unitPrice()).isEqualByComparingTo("3000");
        });

        when(tariffs.find(com.example.hms.enums.PriceListLinkType.SYSTEM, "BED_DAY_OBSERVATION")).thenReturn(Optional.empty());
        // Neither price linked: the hospital's own service named for a stay, said the same way.
        Treatment service = new Treatment();
        service.setName("Hospitalisation");
        service.setPrice(new BigDecimal("5000"));
        service.setActive(true);
        VisitChargeSource.Visit unlinked = new VisitChargeSource.Visit(visit.encounter(), DISCHARGED,
            new VisitPriceList(List.of(service)), org.mockito.Mockito.mock(TariffResolver.Tariffs.class));
        when(unlinked.tariffs().find(any(), any())).thenReturn(Optional.empty());
        assertThat(source.charges(unlinked)).singleElement().extracting(VisitChargeSource.VisitCharge::description)
            .isEqualTo("Hospitalisation (tarif par défaut appliqué)");

        stay.setAdmissionType(AdmissionType.EMERGENCY);
        assertThat(source.charges(unlinked)).singleElement().extracting(VisitChargeSource.VisitCharge::description)
            .isEqualTo("Hospitalisation");
        assertThat(source.charges(visit).get(0).tariff().label()).as("an ordinary stay takes its own price")
            .isEqualTo("Journée d’hospitalisation");
    }

    @Test
    @DisplayName("R101-04: a room typed on a newborn's stay is the mother's, not a cot of their own")
    void aTypedRoomIsNotANewbornsOwnBed() {
        periods(period(null, ADMITTED, null));

        assertThat(source.charges(visit)).isEmpty();
    }

    @Test
    @DisplayName("R101-04: an adult with no bed and no typed room is billed the nights of the stay, as before")
    void anAdultWithoutABedIsBilledTheWholeStay() {
        periods();
        for (AdmissionType type : AdmissionType.values()) {
            if (type == AdmissionType.NEWBORN) {
                continue;
            }
            stay.setAdmissionType(type);

            assertThat(billedDays()).as("%s with no bed", type).containsExactly(2);
        }
    }

    @Test
    @DisplayName("R101-04: a stay received over HL7 (no bed, no room, an external visit number) is billed the whole stay")
    void aStayReceivedOverHl7IsBilledTheWholeStay() {
        stay.setAdmissionType(AdmissionType.EMERGENCY);
        stay.setExternalVisitNumber("V-0001");
        stay.setExternalSendingApplication("ADT");
        periods();

        assertThat(billedDays()).containsExactly(2);
    }

    @Test
    @DisplayName("R101-04: an adult whose bed is recorded on day 2 is still billed from the admission")
    void anAdultWithABedFromDayTwoIsBilledTheWholeStay() {
        stay.setAdmissionType(AdmissionType.URGENT);
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 13, 8, 0), null));

        assertThat(billedDays()).containsExactly(2);
    }

    @Test
    @DisplayName("R101-04: an adult's typed room changes nothing: the whole stay")
    void anAdultsTypedRoomIsBilledTheWholeStay() {
        stay.setAdmissionType(AdmissionType.URGENT);
        periods(period(null, ADMITTED, null));

        assertThat(billedDays()).containsExactly(2);
    }

    @Test
    @DisplayName("R101-04: a move between two beds on one day is one night, and a cot left on day 2 stops the days")
    void nightsAreCountedOnceAndOnlyWhileInABed() {
        // Cot A from the 12th 12:00 to the 13th 09:00, cot B from the 13th 09:00 to 18:00, then back with the mother.
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 12, 12, 0), LocalDateTime.of(2026, 12, 13, 9, 0)),
            period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 13, 9, 0), LocalDateTime.of(2026, 12, 13, 18, 0)));

        assertThat(billedDays()).containsExactly(1);
    }

    @Test
    @DisplayName("#1672 F3: a cot recorded after the discharge, the same day, is no day in a cot")
    void aCotRecordedAfterTheDischargeIsNotCharged() {
        // Discharged on the 14th at 09:00 (a late ADT message); the first cot is recorded at 11:00 that day.
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 14, 11, 0), null));

        assertThat(source.charges(visit)).isEmpty();
    }

    @Test
    @DisplayName("#1672 F2: nights are the hospital's midnights, not the server's")
    void nightsAreCountedOnTheHospitalsCalendar() {
        // The hospital's clock is one hour ahead of the server's. At the hospital the baby lies in a cot from
        // the 13th at 00:30 to the 14th at 01:30: one night. On the server's clock that is the 12th at 23:30 to
        // the 14th at 00:30: two of its midnights.
        java.time.ZoneOffset server = java.time.ZoneId.systemDefault().getRules().getOffset(ADMITTED);
        java.time.ZoneId hospitalZone = java.time.ZoneOffset.ofTotalSeconds(server.getTotalSeconds() + 3600);
        hospital.setTimeZone(hospitalZone.getId());
        LocalDateTime from = com.example.hms.utility.HospitalTime.toServer(LocalDateTime.of(2026, 12, 13, 0, 30), hospitalZone);
        LocalDateTime to = com.example.hms.utility.HospitalTime.toServer(LocalDateTime.of(2026, 12, 14, 1, 30), hospitalZone);
        assertThat(from.toLocalDate()).as("the server's date differs").isEqualTo(java.time.LocalDate.of(2026, 12, 12));
        periods(period(UUID.randomUUID(), from, to));

        assertThat(billedDays()).containsExactly(1);
    }

    @Test
    @DisplayName("#1672 round 2: a cot used on Monday afternoon and again on Wednesday afternoon is two days")
    void separateDaytimeCotUsesAreSeparateDays() {
        // The stay runs from the 12th to the 14th here; two afternoons in a cot, with the mother in between.
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 12, 14, 0), LocalDateTime.of(2026, 12, 12, 17, 0)),
            period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 14, 7, 0), LocalDateTime.of(2026, 12, 14, 8, 30)));

        assertThat(billedDays()).containsExactly(2);
    }

    @Test
    @DisplayName("#1672 round 2: a night in a cot and an afternoon in one the same date are one day")
    void aNightAndADayUseOnTheSameDateAreCountedOnce() {
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 12, 11, 0), LocalDateTime.of(2026, 12, 12, 12, 0)),
            period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 12, 20, 0), LocalDateTime.of(2026, 12, 13, 8, 0)));

        assertThat(billedDays()).containsExactly(1);
    }

    @Test
    @DisplayName("#1672 round 3: a cot recorded from the rollout and held two more nights is two days")
    void aCotRecordedFromTheRolloutBillsItsLaterNights() {
        // Admitted long before; the period opens at the rollout (the 12th at 10:30) and is still open at the
        // discharge on the 14th: two nights, none of the nights before the rollout.
        stay.setAdmissionDateTime(LocalDateTime.of(2026, 12, 8, 10, 0));
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 12, 10, 30), null));

        assertThat(billedDays()).containsExactly(2);
    }

    @Test
    @DisplayName("R101-04: a bed held for some hours without a night is one day")
    void aBedHeldWithoutANightIsOneDay() {
        periods(period(UUID.randomUUID(), LocalDateTime.of(2026, 12, 13, 9, 0), LocalDateTime.of(2026, 12, 13, 15, 0)));

        assertThat(billedDays()).containsExactly(1);
    }
}
