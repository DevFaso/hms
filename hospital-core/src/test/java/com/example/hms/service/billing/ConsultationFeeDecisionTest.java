package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Admission;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.EncounterTreatmentRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;

import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.when;

/**
 * QA R97-31 (owner decision 2026-12-12): one consultation fee per episode. A patient seen at the desk (a walk-in or
 * an outpatient consultation) and admitted while that visit is still open pays the consultation of that visit only.
 */
@DisplayName("One consultation fee per episode: the stay does not repeat the fee of the visit it came from")
class ConsultationFeeDecisionTest {
    private static final String TARIFF_LABEL = "Visite du médecin";

    private static final LocalDateTime ADMITTED = LocalDateTime.of(2026, 12, 12, 16, 11);

    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final EncounterTreatmentRepository treatments = mock(EncounterTreatmentRepository.class);
    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final com.example.hms.repository.PriceListItemRepository priceListItems =
        mock(com.example.hms.repository.PriceListItemRepository.class);
    private final ConsultationFeeDecision decision = new ConsultationFeeDecision(admissions, encounters, invoices,
        null, new EmergencyEpisodeConsultation(encounters, invoices), audit);

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID patientId = UUID.randomUUID();
    private Hospital hospital;
    private Patient patient;

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        hospital = new Hospital();
        hospital.setId(hospitalId);
        patient = new Patient();
        patient.setId(patientId);
        when(encounters.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(List.of());
    }

    /** The walk-in at the stay's hospital, ended by the admission (COMPLETED at the admission time). */
    private Encounter walkIn() {
        Encounter visit = new Encounter();
        visit.setId(UUID.randomUUID());
        visit.setEncounterType(EncounterType.CONSULTATION);
        visit.setStatus(EncounterStatus.COMPLETED);
        visit.setEncounterDate(ADMITTED.minusHours(1));
        visit.setCheckoutTimestamp(ADMITTED);
        visit.setPatient(patient);
        visit.setHospital(hospital);
        when(encounters.findByIdAndHospital_Id(visit.getId(), hospitalId)).thenReturn(Optional.of(visit));
        return visit;
    }

    private static BillingInvoice invoiceWith(PriceListCategory... lineCategories) {
        BillingInvoice invoice = new BillingInvoice();
        invoice.setStatus(InvoiceStatus.DRAFT);
        LinkedHashSet<InvoiceItem> lines = new LinkedHashSet<>();
        for (PriceListCategory category : lineCategories) {
            InvoiceItem line = new InvoiceItem();
            line.setId(UUID.randomUUID());
            line.setCoverageCategory(category);
            lines.add(line);
        }
        invoice.setInvoiceItems(lines);
        return invoice;
    }

    private void billed(Encounter visit, BillingInvoice... visitInvoices) {
        when(invoices.findByEncounter_IdAndStatusNot(visit.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(visitInvoices));
    }

    private Admission stay(AdmissionType type, Encounter origin) {
        Admission stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setAdmissionType(type);
        stay.setPatient(patient);
        stay.setHospital(hospital);
        stay.setAdmissionDateTime(ADMITTED);
        stay.setOriginatingEncounterId(origin == null ? null : origin.getId());
        return stay;
    }

    private Encounter stayVisit(Admission stay) {
        Encounter stayVisit = new Encounter();
        stayVisit.setId(UUID.randomUUID());
        stayVisit.setHospital(hospital);
        stayVisit.setPatient(patient);
        stayVisit.setAdmissionId(stay.getId());
        when(admissions.findById(stay.getId())).thenReturn(Optional.of(stay));
        when(treatments.findByEncounter_Id(stayVisit.getId())).thenReturn(List.of());
        return stayVisit;
    }

    /** The stay's own visit, billed at discharge with nothing recorded on it, through the one charge source. */
    private List<VisitChargeSource.VisitCharge> stayLines(Admission stay) {
        return new ConsultationChargeSource(treatments, decision).charges(new VisitChargeSource.Visit(
            stayVisit(stay), LocalDateTime.now(), new VisitPriceList(List.of()), null));
    }

    @ParameterizedTest
    @EnumSource(value = AdmissionType.class, names = {"EMERGENCY", "URGENT", "OBSERVATION", "PSYCHIATRIC"})
    @DisplayName("a consultation still open when the patient is admitted the same day: one fee, on the first visit")
    void sameDayConsultationThenAdmission(AdmissionType type) {
        Encounter walkIn = walkIn();
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION, PriceListCategory.LAB_TEST));

        assertThat(stayLines(stay(type, walkIn))).isEmpty();
    }

    @Test
    @DisplayName("the omitted fee names the visit by code, without internal identifiers")
    void theSkipIsAuditedWithVisitCode() {
        Encounter walkIn = walkIn();
        walkIn.setCode("ENC-20261216-ABC123");
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION));
        Admission stay = stay(AdmissionType.EMERGENCY, walkIn);
        Encounter stayVisit = stayVisit(stay);

        assertThat(decision.defaultConsultationDue(stayVisit)).isFalse();

        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.CONSULTATION_FEE_NOT_REPEATED);
        assertThat(row.getValue().getEventDescription())
            .isEqualTo("Consultation fee not repeated: already billed on visit ENC-20261216-ABC123");
        assertThat(row.getValue().getResourceId()).isEqualTo(stayVisit.getId().toString());
        assertThat(row.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(row.getValue().getPatientId()).isEqualTo(patientId);
        assertThat(row.getValue().getDetails()).isNull();
        assertThat(row.getValue().getUserName()).isNull();
        assertThat(row.getValue().getResourceName()).isNull();
    }

    /** The desk visits of the days around the admission, as the database reads them (never linked, V690). */
    private void seenAtTheDesk(Encounter... visits) {
        when(encounters.findDeskVisitsClosedBetween(org.mockito.ArgumentMatchers.eq(patientId),
            org.mockito.ArgumentMatchers.eq(hospitalId), any(), any()))
            .thenReturn(List.of(visits));
    }

    @ParameterizedTest
    @EnumSource(value = AdmissionType.class, names = {"EMERGENCY", "URGENT", "OBSERVATION", "PSYCHIATRIC"})
    @DisplayName("R116-P1-01: a visit billed and closed, then an admission the same day: one fee, on the visit")
    void aVisitClosedTheSameDayCarriesTheFee(AdmissionType type) {
        Encounter closed = walkIn();
        closed.setCheckoutTimestamp(ADMITTED.minusMinutes(30));
        closed.setCode("ENC-20261212-CLOSED");
        billed(closed, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(closed);

        assertThat(stayLines(stay(type, null))).isEmpty();
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventDescription()).endsWith("already billed on visit ENC-20261212-CLOSED");
    }

    @Test
    @DisplayName("R116-P1-01: a visit closed the day before, or entered after the admission, leaves the stay its fee")
    void aVisitOfAnotherDayBillsNormally() {
        Encounter dayBefore = walkIn();
        dayBefore.setEncounterDate(ADMITTED.minusHours(20));
        dayBefore.setCheckoutTimestamp(ADMITTED.minusHours(19));
        billed(dayBefore, invoiceWith(PriceListCategory.CONSULTATION));
        Encounter enteredLater = walkIn();
        enteredLater.setCreatedAt(ADMITTED.plusHours(5));
        billed(enteredLater, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(dayBefore, enteredLater);
        Admission stay = stay(AdmissionType.EMERGENCY, null);
        stay.setCreatedAt(ADMITTED);

        assertThat(stayLines(stay)).hasSize(1);
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("R116-P1-01: the closed visit's fee cancelled, removed, never billed, or the visit unseen: the stay bills")
    void aClosedVisitWithNoLiveFeeBillsNormally() {
        decision.setEncounterTreatmentRepository(treatments);
        Encounter closed = walkIn();
        seenAtTheDesk(closed);
        Admission stay = stay(AdmissionType.EMERGENCY, null);

        BillingInvoice cancelled = invoiceWith(PriceListCategory.CONSULTATION);
        cancelled.setStatus(InvoiceStatus.CANCELLED);
        billed(closed, cancelled);
        assertThat(stayLines(stay)).as("invoice cancelled").hasSize(1);

        billed(closed, invoiceWith(PriceListCategory.LAB_TEST));
        assertThat(stayLines(stay)).as("consultation line removed").hasSize(1);

        billed(closed);
        recordConsultation(closed);
        assertThat(stayLines(stay)).as("a consultation recorded and never billed is no fee").hasSize(1);

        billed(closed, invoiceWith(PriceListCategory.CONSULTATION));
        closed.setStatus(EncounterStatus.LEFT_WITHOUT_BEING_SEEN);
        assertThat(stayLines(stay)).as("nobody saw the patient").hasSize(1);
    }

    @Test
    @DisplayName("R116-P1-01: a second desk visit still open at the admission, after one closed with the fee that day: "
        + "neither it nor the stay repeats the fee")
    void aSecondOpenVisitOfTheDayDoesNotRepeatTheFee() {
        Encounter closed = walkIn();
        closed.setEncounterDate(ADMITTED.minusHours(4));
        billed(closed, invoiceWith(PriceListCategory.CONSULTATION));
        Encounter open = walkIn();
        Admission stay = stay(AdmissionType.EMERGENCY, open);
        endedBy(stay, open);
        when(admissions.findEpisodeRow(stay.getId())).thenReturn(Optional.of(
            com.example.hms.repository.AdmissionEpisodeRow.of(stay)));
        seenAtTheDesk(closed, open);

        assertThat(decision.defaultConsultationDue(open)).as("the second visit").isFalse();
        assertThat(stayLines(stay)).as("the stay").isEmpty();
        assertThat(decision.defaultConsultationDue(closed)).as("a visit of no admission is billed as before").isTrue();
    }

    @Test
    @DisplayName("review of #1775: a consultation the cashier typed by hand, with no price-list act, is the episode's fee; "
        + "another typed line is not")
    void aConsultationTypedByHandCarriesTheFee() {
        Encounter visit = walkIn();
        seenAtTheDesk(visit);
        Admission stay = stay(AdmissionType.EMERGENCY, null);
        BillingInvoice typed = invoiceWith((PriceListCategory) null);
        InvoiceItem line = typed.getInvoiceItems().iterator().next();
        billed(visit, typed);

        line.setItemDescription("Pansement");
        assertThat(stayLines(stay)).hasSize(1);
        line.setItemDescription("Consultation générale");
        assertThat(stayLines(stay)).isEmpty();
        // Priced from an act that is not one, its act says what it bills, not its words.
        line.setCoverageCategory(PriceListCategory.OTHER_SERVICE);
        assertThat(stayLines(stay)).hasSize(1);
    }

    @Test
    @DisplayName("review of #1775: a visit begun after the admission, or with no date, leaves the stay its fee; one still "
        + "open is of the day it began; an admission dated before its recording counts both days")
    void theDayOfAVisit() {
        Encounter visit = walkIn();
        billed(visit, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(visit);
        Admission stay = stay(AdmissionType.EMERGENCY, null);

        visit.setEncounterDate(ADMITTED.plusMinutes(5));
        assertThat(stayLines(stay)).as("begun after").hasSize(1);
        visit.setEncounterDate(null);
        assertThat(stayLines(stay)).as("no date").hasSize(1);
        visit.setEncounterDate(ADMITTED.minusHours(2));
        visit.setCheckoutTimestamp(null);
        assertThat(stayLines(stay)).as("still open").isEmpty();

        stay.setCreatedAt(ADMITTED.plusDays(1));
        visit.setEncounterDate(ADMITTED.plusDays(1).minusHours(1));
        assertThat(stayLines(stay)).as("the day it was recorded").isEmpty();
        stay.setAdmissionDateTime(null);
        assertThat(stayLines(stay)).as("no admission time").hasSize(1);
    }

    @Test
    @DisplayName("review of #1775: begun at 23:30, closed at 00:20, admitted at 01:00: one fee")
    void aVisitClosedAfterMidnightCarriesTheFee() {
        LocalDateTime admitted = ADMITTED.toLocalDate().atTime(1, 0);
        Encounter visit = walkIn();
        visit.setEncounterDate(admitted.toLocalDate().minusDays(1).atTime(23, 30));
        visit.setCheckoutTimestamp(admitted.toLocalDate().atTime(0, 20));
        billed(visit, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(visit);
        Admission stay = stay(AdmissionType.URGENT, null);
        stay.setAdmissionDateTime(admitted);

        assertThat(stayLines(stay)).isEmpty();
    }

    @Test
    @DisplayName("review of #1775: a second admission the same day is another episode: the visit before the first stay "
        + "does not take its fee away, one after that discharge does")
    void aSecondAdmissionTheSameDayIsAnotherEpisode() {
        Encounter beforeTheFirstStay = walkIn();
        beforeTheFirstStay.setEncounterDate(ADMITTED.minusHours(8));
        beforeTheFirstStay.setCheckoutTimestamp(ADMITTED.minusHours(7));
        billed(beforeTheFirstStay, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(beforeTheFirstStay);
        Admission second = stay(AdmissionType.EMERGENCY, null);
        assertThat(stayLines(second)).as("the first stay").isEmpty();

        when(admissions.findLastDischargeBefore(patientId, hospitalId, second.getId(), ADMITTED,
            EpisodeOrigin.NOT_AN_EPISODE))
            .thenReturn(ADMITTED.minusHours(4));
        assertThat(stayLines(second)).as("the second stay").hasSize(1);

        beforeTheFirstStay.setEncounterDate(ADMITTED.minusHours(3));
        assertThat(stayLines(second)).as("seen again after the discharge").isEmpty();
    }

    @Test
    @DisplayName("review of #1775: a visit another admission ended is that admission's, unless it was cancelled")
    void aVisitOfAnotherAdmissionBillsNormally() {
        Encounter visit = walkIn();
        UUID other = UUID.randomUUID();
        visit.setLedToAdmissionId(other);
        billed(visit, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(visit);
        Admission stay = stay(AdmissionType.EMERGENCY, null);

        assertThat(stayLines(stay)).hasSize(1);
        when(admissions.existsByIdAndStatus(other, com.example.hms.enums.AdmissionStatus.CANCELLED)).thenReturn(true);
        assertThat(stayLines(stay)).as("admitted by mistake, then again").isEmpty();
    }

    @Test
    @DisplayName("review of #1775: the visit relied on is locked before its invoices are read, then recorded")
    void theVisitReliedOnIsLockedAndRecorded() {
        Encounter visit = walkIn();
        billed(visit, invoiceWith(PriceListCategory.CONSULTATION));
        seenAtTheDesk(visit);
        Encounter stayVisit = stayVisit(stay(AdmissionType.EMERGENCY, null));

        assertThat(decision.defaultConsultationDue(stayVisit)).isFalse();

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(encounters, invoices);
        order.verify(encounters).lockById(visit.getId());
        order.verify(invoices).findByEncounter_IdAndStatusNot(visit.getId(), InvoiceStatus.CANCELLED);
        order.verify(encounters).recordConsultationFeeVisit(stayVisit.getId(), visit.getId());
    }

    @Test
    @DisplayName("R116-P1-01: the same day is the hospital's, not the server's")
    void theDayIsTheHospitals() {
        hospital.setTimeZone("Pacific/Kiritimati");
        java.time.ZoneId there = java.time.ZoneId.of("Pacific/Kiritimati");
        java.util.function.Function<LocalDateTime, LocalDateTime> server = at -> at.atZone(there)
            .withZoneSameInstant(java.time.ZoneId.systemDefault()).toLocalDateTime();
        LocalDateTime admittedThere = LocalDateTime.of(2026, 12, 12, 15, 0);
        Admission stay = stay(AdmissionType.EMERGENCY, null);
        stay.setAdmissionDateTime(server.apply(admittedThere));
        Encounter visit = walkIn();
        billed(visit, invoiceWith(PriceListCategory.CONSULTATION));
        when(encounters.findDeskVisitsClosedBetween(any(), any(), any(), any())).thenReturn(List.of(visit));

        visit.setEncounterDate(server.apply(admittedThere.minusDays(1).withHour(23)));
        visit.setCheckoutTimestamp(server.apply(admittedThere.withHour(1)));
        assertThat(stayLines(stay)).as("begun at 23:00 the day before, closed at 01:00 there: the same day").isEmpty();
        visit.setCheckoutTimestamp(server.apply(admittedThere.minusDays(1).withHour(23)));
        assertThat(stayLines(stay)).as("closed at 23:00 there, the day before").hasSize(1);
    }

    @Test
    @DisplayName("a visit at another hospital never takes the stay's consultation away")
    void anotherHospitalBillsNormally() {
        Encounter elsewhere = walkIn();
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        elsewhere.setHospital(other);
        billed(elsewhere, invoiceWith(PriceListCategory.CONSULTATION));
        // Read inside the stay's own hospital: the visit of the other hospital is not found there.
        when(encounters.findByIdAndHospital_Id(elsewhere.getId(), hospitalId)).thenReturn(Optional.empty());
        when(encounters.findByIdAndHospital_Id(elsewhere.getId(), other.getId())).thenReturn(Optional.of(elsewhere));

        assertThat(stayLines(stay(AdmissionType.EMERGENCY, elsewhere))).hasSize(1);
        verify(encounters, never()).findById(any());
    }

    @Test
    @DisplayName("a stay of another hospital decides nothing for this hospital's visit")
    void aStayOfAnotherHospitalDecidesNothing() {
        Encounter walkIn = walkIn();
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION));
        Admission stay = stay(AdmissionType.ELECTIVE, walkIn);
        Encounter stayVisit = stayVisit(stay);
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        stayVisit.setHospital(other);

        assertThat(decision.defaultConsultationDue(stayVisit)).isTrue();
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("a stay of another patient decides nothing for this patient's visit")
    void aStayOfAnotherPatientDecidesNothing() {
        Encounter walkIn = walkIn();
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION));
        Admission stay = stay(AdmissionType.EMERGENCY, walkIn);
        Encounter stayVisit = stayVisit(stay);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        stayVisit.setPatient(other);

        assertThat(decision.defaultConsultationDue(stayVisit)).isTrue();
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("a visit of another patient never takes the stay's consultation away")
    void anotherPatientBillsNormally() {
        Encounter someoneElse = walkIn();
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        someoneElse.setPatient(other);
        billed(someoneElse, invoiceWith(PriceListCategory.CONSULTATION));

        assertThat(stayLines(stay(AdmissionType.EMERGENCY, someoneElse))).hasSize(1);
    }

    @Test
    @DisplayName("a first fee that was cancelled or removed is no fee: the stay bills its consultation")
    void aCancelledFirstFeeBillsNormally() {
        Encounter walkIn = walkIn();
        Admission stay = stay(AdmissionType.EMERGENCY, walkIn);

        // The visit invoice was cancelled: the repository leaves cancelled invoices out.
        billed(walkIn);
        assertThat(stayLines(stay)).as("invoice cancelled").hasSize(1);

        BillingInvoice cancelled = invoiceWith(PriceListCategory.CONSULTATION);
        cancelled.setStatus(InvoiceStatus.CANCELLED);
        billed(walkIn, cancelled);
        assertThat(stayLines(stay)).as("a cancelled invoice is never read as a fee").hasSize(1);

        // The cashier removed the consultation line: the invoice lives on without it.
        billed(walkIn, invoiceWith(PriceListCategory.LAB_TEST));
        assertThat(stayLines(stay)).as("consultation line removed").hasSize(1);

        BillingInvoice copay = invoiceWith(PriceListCategory.CONSULTATION);
        copay.setCheckInCopay(true);
        billed(walkIn, copay);
        assertThat(stayLines(stay)).as("the check-in copay alone is not the consultation").hasSize(1);

        verify(audit, never()).logEvent(any());
    }

    @ParameterizedTest
    @EnumSource(value = EncounterStatus.class, names = {"CANCELLED", "LEFT_WITHOUT_BEING_SEEN"})
    @DisplayName("a first visit cancelled or left unseen led to no consultation")
    void aVisitNobodySawBillsNormally(EncounterStatus status) {
        Encounter walkIn = walkIn();
        walkIn.setStatus(status);
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION));

        assertThat(stayLines(stay(AdmissionType.EMERGENCY, walkIn))).hasSize(1);
    }

    @Test
    @DisplayName("a visit that is not a stay keeps its one consultation, and a planned stay still gets none")
    void theOtherRulesAreUnchanged() {
        Encounter outpatient = new Encounter();
        outpatient.setId(UUID.randomUUID());
        outpatient.setHospital(hospital);
        assertThat(decision.defaultConsultationDue(outpatient)).isTrue();

        assertThat(stayLines(stay(AdmissionType.ELECTIVE, null))).isEmpty();
        assertThat(decision.defaultConsultationDue(null)).isFalse();
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("an audit failure never loses the decision")
    void anAuditFailureDoesNotBillTwice() {
        Encounter walkIn = walkIn();
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION));
        when(audit.logEvent(any())).thenThrow(new IllegalStateException("audit down"));

        assertThat(stayLines(stay(AdmissionType.EMERGENCY, walkIn))).isEmpty();
    }

    /** Owner decision 2026-12-12 (V690): every visit the admission ended records it. */
    private void endedBy(Admission stay, Encounter... visits) {
        for (Encounter visit : visits) {
            visit.setLedToAdmissionId(stay.getId());
        }
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(visits));
    }

    @Test
    @DisplayName("two visits ended by one admission, the fee on the earlier one: no second fee at the stay's checkout")
    void theFeeOnAnEarlierVisitOfTheEpisodeIsSeen() {
        Encounter earlier = walkIn();
        earlier.setEncounterDate(ADMITTED.minusHours(3));
        earlier.setCode("ENC-20261216-ABC789");
        Encounter later = walkIn();
        later.setEncounterDate(ADMITTED.minusHours(1));
        billed(earlier, invoiceWith(PriceListCategory.CONSULTATION));
        billed(later, invoiceWith(PriceListCategory.LAB_TEST));
        // The admission keeps the latest begun as its own link (V675); the fee sits on the other one.
        Admission stay = stay(AdmissionType.EMERGENCY, later);
        endedBy(stay, earlier, later);
        Encounter stayVisit = stayVisit(stay);

        assertThat(decision.defaultConsultationDue(stayVisit)).isFalse();
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventDescription()).endsWith("already billed on visit " + earlier.getCode());
    }

    @Test
    @DisplayName("a visit entered after the admission was recorded never takes the stay's consultation away")
    void aBackDatedVisitEnteredDuringTheStayHasNoFeeEffect() {
        Admission stay = stay(AdmissionType.EMERGENCY, null);
        stay.setCreatedAt(ADMITTED);
        Encounter backDated = walkIn();
        backDated.setEncounterDate(ADMITTED.minusHours(2));
        backDated.setCreatedAt(ADMITTED.plusDays(1));
        billed(backDated, invoiceWith(PriceListCategory.CONSULTATION));
        // Even a link made before the rule (V675 written by the discharge pass) is read through it.
        stay.setOriginatingEncounterId(backDated.getId());
        endedBy(stay, backDated);

        assertThat(stayLines(stay)).hasSize(1);
        verify(audit, never()).logEvent(any());
    }

    @Test
    @DisplayName("one visit ended by the admission, linked both ways: still one fee, read once")
    void theSingleVisitPathIsUnchanged() {
        Encounter walkIn = walkIn();
        walkIn.setCreatedAt(ADMITTED.minusHours(1));
        billed(walkIn, invoiceWith(PriceListCategory.CONSULTATION));
        Admission stay = stay(AdmissionType.EMERGENCY, walkIn);
        stay.setCreatedAt(ADMITTED);
        endedBy(stay, walkIn);

        assertThat(stayLines(stay)).isEmpty();
        verify(invoices).findByEncounter_IdAndStatusNot(walkIn.getId(), InvoiceStatus.CANCELLED);
    }

    @Test
    @DisplayName("an emergency visit entered after the admission, back-dated and checked out that day: the real "
        + "emergency fallback leaves the stay's consultation on")
    void aBackDatedEmergencyVisitDoesNotSuppressTheFeeThroughTheEmergencyFallback() {
        // A direct emergency admission: it ended no visit, so the decision falls back to the emergency episode rule
        // (the real EmergencyEpisodeConsultation this decision is built with, not a mock).
        Admission stay = stay(AdmissionType.EMERGENCY, null);
        stay.setCreatedAt(ADMITTED);
        Encounter emergency = walkIn();
        emergency.setEncounterType(EncounterType.EMERGENCY);
        emergency.setEncounterDate(ADMITTED.minusHours(2));
        emergency.setCheckoutTimestamp(ADMITTED.plusHours(1));
        emergency.setCreatedAt(ADMITTED.plusHours(6));
        billed(emergency, invoiceWith(PriceListCategory.CONSULTATION));
        when(encounters.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(List.of(emergency));

        assertThat(stayLines(stay)).as("entered after the admission").hasSize(1);
        verify(audit, never()).logEvent(any());

        // The same visit entered before the admission was recorded is the episode's: no second fee.
        emergency.setCreatedAt(ADMITTED.minusHours(2));
        assertThat(stayLines(stay)).as("entered before the admission").isEmpty();
    }

    // ---- Rex round 2 on #1683: the visits one admission ended share ONE consultation fee ----

    /** An open visit the admission ended (V690), with its invoices held in {@code store} as checkouts write them. */
    private Encounter episodeVisit(Admission stay, java.util.Map<UUID, List<BillingInvoice>> store) {
        Encounter visit = walkIn();
        visit.setLedToAdmissionId(stay.getId());
        visit.setCreatedAt(ADMITTED.minusHours(2));
        stored(visit.getId(), store);
        when(treatments.findByEncounter_Id(visit.getId())).thenReturn(List.of());
        return visit;
    }

    /** A visit's invoices as the checkouts write them: the live ones, and (cancelled included) every one. */
    private void stored(UUID visitId, java.util.Map<UUID, List<BillingInvoice>> store) {
        store.put(visitId, new java.util.ArrayList<>());
        when(invoices.findByEncounter_IdAndStatusNot(visitId, InvoiceStatus.CANCELLED))
            .thenAnswer(call -> store.get(visitId).stream()
                .filter(invoice -> invoice.getStatus() != InvoiceStatus.CANCELLED).toList());
        when(invoices.findByEncounter_Id(visitId)).thenAnswer(call -> List.copyOf(store.get(visitId)));
    }

    private Admission episode() {
        Admission stay = stay(AdmissionType.EMERGENCY, null);
        stay.setCreatedAt(ADMITTED);
        when(admissions.findById(stay.getId())).thenReturn(Optional.of(stay));
        when(admissions.findEpisodeRow(stay.getId()))
            .thenAnswer(call -> Optional.of(com.example.hms.repository.AdmissionEpisodeRow.of(stay)));
        return stay;
    }

    /**
     * EMERGENCY_FALLBACK member: a same-day emergency visit checked out by hand before the admission, its fee billed.
     * No V675/V690 link: the emergency-episode rule finds it ({@link EmergencyEpisodeConsultation}).
     */
    private Encounter emergencyVisitCheckedOutByHand(java.util.Map<UUID, List<BillingInvoice>> store) {
        Encounter er = new Encounter();
        er.setId(UUID.randomUUID());
        er.setEncounterType(EncounterType.EMERGENCY);
        er.setStatus(EncounterStatus.COMPLETED);
        er.setEncounterDate(ADMITTED.minusHours(3));
        er.setCheckoutTimestamp(ADMITTED.minusHours(1));
        er.setCreatedAt(ADMITTED.minusHours(3));
        er.setPatient(patient);
        er.setHospital(hospital);
        stored(er.getId(), store);
        store.get(er.getId()).add(invoiceWith(PriceListCategory.CONSULTATION));
        when(encounters.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(List.of(er));
        return er;
    }

    /** One checkout: the visit's lines, then its draft invoice as the listener saves it. */
    private List<VisitChargeSource.VisitCharge> checkOut(Encounter visit, java.util.Map<UUID, List<BillingInvoice>> store) {
        List<VisitChargeSource.VisitCharge> lines = new ConsultationChargeSource(treatments, decision).charges(
            new VisitChargeSource.Visit(visit, LocalDateTime.now(), new VisitPriceList(List.of()), null));
        if (!lines.isEmpty()) {
            store.get(visit.getId()).add(invoiceWith(lines.stream()
                .map(VisitChargeSource.VisitCharge::coverageCategory).toArray(PriceListCategory[]::new)));
        }
        return lines;
    }

    private static long consultations(List<VisitChargeSource.VisitCharge> lines) {
        return lines.stream().filter(line -> line.coverageCategory() == PriceListCategory.CONSULTATION).count();
    }

    @Test
    @DisplayName("two empty visits ended by one admission, checked out one after the other: one consultation fee")
    void twoEmptyVisitsOfTheEpisodeBillOneFee() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter first = episodeVisit(stay, store);
        Encounter second = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
            .thenReturn(List.of(first, second));

        first.setCode("ENC-20261216-DEF123");
        long fees = consultations(checkOut(first, store)) + consultations(checkOut(second, store));

        assertThat(fees).isEqualTo(1);
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getResourceId()).isEqualTo(second.getId().toString());
        assertThat(row.getValue().getEventDescription()).endsWith("already billed on visit " + first.getCode());
        // The stay then bills none either: the episode has its one fee.
        assertThat(stayLines(stay)).isEmpty();
    }

    @Test
    @DisplayName("concurrent checkouts: the episode lock is taken before any visit's invoices are read")
    void theEpisodeLockComesBeforeTheRead() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter first = episodeVisit(stay, store);
        Encounter second = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
            .thenReturn(List.of(first, second));

        checkOut(second, store);

        // Each checkout holds its visit's lock (EpisodeInvoice) and then the admission's until it commits, so the
        // second checkout reads the first one's invoice only after it is committed.
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(admissions, encounters, invoices);
        order.verify(admissions).lockById(stay.getId());
        order.verify(encounters).findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId);
        order.verify(invoices, org.mockito.Mockito.atLeastOnce())
            .findByEncounter_IdAndStatusNot(first.getId(), InvoiceStatus.CANCELLED);
    }

    @Test
    @DisplayName("a visit with a consultation service recorded and an empty visit of the same episode: only the "
        + "recorded one, whichever is checked out first")
    void aRecordedConsultationIsTheEpisodesFee() {
        decision.setEncounterTreatmentRepository(treatments);
        for (boolean emptyFirst : new boolean[] {true, false}) {
            java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
            Admission stay = episode();
            Encounter recorded = episodeVisit(stay, store);
            Encounter empty = episodeVisit(stay, store);
            com.example.hms.model.Treatment service = new com.example.hms.model.Treatment();
            service.setId(UUID.randomUUID());
            service.setName("Consultation générale");
            service.setPrice(java.math.BigDecimal.valueOf(2000));
            com.example.hms.model.EncounterTreatment given = new com.example.hms.model.EncounterTreatment();
            given.setTreatment(service);
            when(treatments.findByEncounter_Id(recorded.getId())).thenReturn(List.of(given));
            when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
                .thenReturn(List.of(recorded, empty));

            long fees = emptyFirst
                ? consultations(checkOut(empty, store)) + consultations(checkOut(recorded, store))
                : consultations(checkOut(recorded, store)) + consultations(checkOut(empty, store));

            assertThat(fees).as(emptyFirst ? "empty visit first" : "recorded visit first").isEqualTo(1);
            assertThat(store.get(empty.getId())).as("the empty visit bills nothing").isEmpty();
        }
    }

    @Test
    @DisplayName("a visit no admission ended keeps its one consultation, and takes no episode lock")
    void aVisitOfNoEpisodeIsUnchanged() {
        decision.setEncounterTreatmentRepository(treatments);
        Encounter alone = walkIn();

        assertThat(decision.defaultConsultationDue(alone)).isTrue();
        verify(admissions, never()).lockById(any());
    }

    // ---- Rex round 4 on #1683: a tariffed consultation is a consultation, however the line was posted ----

    private final UUID consultationItemId = UUID.randomUUID();

    /** A recorded service priced from the hospital's price list, posted exactly as the checkout posts it. */
    private BillingInvoice tariffedServiceInvoice(UUID itemId, String label) {
        InvoiceItem line = EncounterCheckoutChargeListener.line(VisitChargeSource.VisitCharge.tariffed(
                new TariffResolver.Tariff(itemId, UUID.randomUUID(), label, java.math.BigDecimal.valueOf(3000)),
                com.example.hms.enums.ItemCategory.SERVICE, 1),
            BillableOrderType.CONSULTATION, null);
        line.setId(UUID.randomUUID());
        BillingInvoice invoice = new BillingInvoice();
        invoice.setStatus(InvoiceStatus.DRAFT);
        invoice.setInvoiceItems(new LinkedHashSet<>(List.of(line)));
        return invoice;
    }

    private void priceListItem(UUID itemId, PriceListCategory category, UUID itemHospitalId) {
        com.example.hms.model.PriceListItem item = new com.example.hms.model.PriceListItem();
        item.setId(itemId);
        item.setHospitalId(itemHospitalId);
        item.setCategory(category);
        when(priceListItems.findById(itemId)).thenReturn(Optional.of(item));
    }

    @Test
    @DisplayName("a tariffed consultation on one visit of the episode and an empty visit: exactly one fee")
    void aTariffedConsultationOnAnEpisodeVisitIsTheFee() {
        decision.setEncounterTreatmentRepository(treatments);
        decision.setPriceListItemRepository(priceListItems);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter tariffed = episodeVisit(stay, store);
        Encounter empty = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
            .thenReturn(List.of(tariffed, empty));
        // Visit A was checked out first: its recorded service is the hospital's « Visite du médecin », priced from
        // a CONSULTATION item of the price list (the line itself names no category, as the checkout posts it).
        priceListItem(consultationItemId, PriceListCategory.CONSULTATION, hospitalId);
        store.get(tariffed.getId()).add(tariffedServiceInvoice(consultationItemId, TARIFF_LABEL));

        assertThat(consultations(checkOut(empty, store))).as("the empty visit").isZero();
        // Nor does the stay add one.
        assertThat(stayLines(stay)).isEmpty();
    }

    @Test
    @DisplayName("a tariffed service that is not a consultation, or an item of another hospital, is not the fee")
    void aTariffedOtherServiceIsNotTheFee() {
        decision.setEncounterTreatmentRepository(treatments);
        decision.setPriceListItemRepository(priceListItems);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter other = episodeVisit(stay, store);
        Encounter empty = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
            .thenReturn(List.of(other, empty));
        UUID dressing = UUID.randomUUID();
        priceListItem(dressing, PriceListCategory.OTHER_SERVICE, hospitalId);
        UUID elsewhere = UUID.randomUUID();
        priceListItem(elsewhere, PriceListCategory.CONSULTATION, UUID.randomUUID());
        store.get(other.getId()).add(tariffedServiceInvoice(dressing, "Pansement"));
        store.get(other.getId()).add(tariffedServiceInvoice(elsewhere, "Visite"));

        assertThat(consultations(checkOut(empty, store))).isEqualTo(1);
    }

    @Test
    @DisplayName("a tariffed consultation recorded but not billed yet, named with no consultation word: the empty "
        + "visit checked out first still bills none")
    void aTariffedConsultationNotBilledYetIsTheFee() {
        TariffResolver tariffs = mock(TariffResolver.class);
        decision.setEncounterTreatmentRepository(treatments);
        decision.setPriceListItemRepository(priceListItems);
        decision.setTariffResolver(tariffs);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter recorded = episodeVisit(stay, store);
        Encounter empty = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
            .thenReturn(List.of(recorded, empty));
        com.example.hms.model.Treatment service = new com.example.hms.model.Treatment();
        service.setId(UUID.randomUUID());
        service.setName(TARIFF_LABEL);
        com.example.hms.model.EncounterTreatment given = new com.example.hms.model.EncounterTreatment();
        given.setTreatment(service);
        when(treatments.findByEncounter_Id(recorded.getId())).thenReturn(List.of(given));
        priceListItem(consultationItemId, PriceListCategory.CONSULTATION, hospitalId);
        when(tariffs.peek(org.mockito.ArgumentMatchers.eq(hospitalId),
                org.mockito.ArgumentMatchers.eq(com.example.hms.enums.PriceListLinkType.TREATMENT),
                org.mockito.ArgumentMatchers.eq(service.getId().toString()), any()))
            .thenReturn(Optional.of(new TariffResolver.Tariff(consultationItemId, UUID.randomUUID(),
                TARIFF_LABEL, java.math.BigDecimal.valueOf(3000))));

        assertThat(consultations(checkOut(empty, store))).as("the empty visit, checked out first").isZero();
    }

    // ---- Rex round 5 on #1683: one fee per admission episode, whichever is checked out first ----

    /**
     * Both discharge paths (POST /admissions/{id}/discharge, AdmissionServiceImplTest; the approved discharge
     * request, DischargeApprovalServiceImplTest) complete the stay's own visit first, then a visit the admission had
     * missed: the stay's checkout is published, and runs, before that visit's.
     */
    @Test
    @DisplayName("stay first: the stay bills its consultation at discharge, then a missed visit of the episode is "
        + "closed: no second fee")
    void theStayCheckedOutFirstCarriesTheEpisodesFee() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter missed = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(missed));
        // The stay's checkout runs first, while the missed visit is still unbilled: the stay bills the fee.
        Encounter stayVisit = stayVisit(stay);
        stored(stayVisit.getId(), store);
        when(encounters.findByAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(stayVisit));
        long stayFees = consultations(checkOut(stayVisit, store));

        long visitFees = consultations(checkOut(missed, store));

        assertThat(stayFees).as("the stay").isEqualTo(1);
        assertThat(visitFees).as("the missed visit, closed after the stay").isZero();
    }

    @Test
    @DisplayName("a stay's invoice whose consultation was removed or cancelled is no fee: the visit bills its own")
    void aStayWithNoLiveConsultationLeavesTheVisitItsFee() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter missed = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(missed));
        Encounter stayVisit = stayVisit(stay);
        // The stay's invoice carries bed days only (its consultation line was removed at the till).
        when(invoices.findByEncounter_IdAndStatusNot(stayVisit.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(invoiceWith(PriceListCategory.BED_DAY)));
        when(encounters.findByAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(stayVisit));

        assertThat(consultations(checkOut(missed, store))).isEqualTo(1);
    }

    @Test
    @DisplayName("concurrent checkouts of one episode (the stay, a visit it ended): each locks the admission, then its "
        + "visit, before anything is read; a visit of no admission takes no admission lock")
    void everyChargeOfTheEpisodeLocksTheAdmissionFirst() {
        EpisodeInvoice episodeInvoice = new EpisodeInvoice(invoices, encounters);
        episodeInvoice.setAdmissionRepository(admissions);
        UUID admissionId = UUID.randomUUID();
        Encounter stayVisit = walkIn();
        stayVisit.setAdmissionId(admissionId);
        Encounter ended = walkIn();
        ended.setLedToAdmissionId(admissionId);
        Encounter alone = walkIn();

        episodeInvoice.lockEpisode(stayVisit);
        episodeInvoice.lockEpisode(ended);
        episodeInvoice.lockEpisode(alone);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(admissions, encounters);
        order.verify(admissions).lockById(admissionId);
        order.verify(encounters).lockById(stayVisit.getId());
        order.verify(admissions).lockById(admissionId);
        order.verify(encounters).lockById(ended.getId());
        order.verify(encounters).lockById(alone.getId());
        verify(admissions, times(2)).lockById(any());
    }

    // ---- Rex round 6 on #1683: ONE episode-wide question, every member, every order ----

    /**
     * CANCELLED: a consultation was recorded and billed, and the cashier cancelled that invoice; the service stays
     * on the visit. Its checkout already happened: it is not pending, and carries no fee.
     */
    enum Member { EMPTY, RECORDED_UNBILLED, BILLED, CANCELLED }

    /**
     * stay x visit the admission ended x which unbilled member is checked out first. Both discharge paths check the
     * stay out first (AdmissionServiceImplTest, DischargeApprovalServiceImplTest pin it); STAY_FIRST is their order,
     * ORIGIN_FIRST the admission's own (the visit is checked out when the stay begins). Both BILLED is never reached
     * under the rule (the second member would have been refused its default), so it is not a cell; both CANCELLED
     * bills nothing (the cashier cancelled both, no checkout is left).
     */
    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> episodeMatrix() {
        java.util.List<org.junit.jupiter.params.provider.Arguments> cells = new java.util.ArrayList<>();
        for (Member stay : Member.values()) {
            for (Member origin : Member.values()) {
                if (stay == Member.BILLED && origin == Member.BILLED) {
                    continue;
                }
                for (boolean fallback : new boolean[] {false, true}) {
                    if (fallback && (stay == Member.BILLED || origin == Member.BILLED)) {
                        continue;
                    }
                    for (boolean stayFirst : new boolean[] {true, false}) {
                        cells.add(org.junit.jupiter.params.provider.Arguments.of(stay, origin, fallback, stayFirst));
                    }
                }
            }
        }
        return cells.stream();
    }

    @ParameterizedTest(name = "stay {0}, visit it ended {1}, emergency visit billed by hand: {2}, stay first: {3}")
    @org.junit.jupiter.params.provider.MethodSource("episodeMatrix")
    @DisplayName("one consultation fee per admission episode, whatever each member holds and whichever is checked "
        + "out first; a recorded consultation always bills, and a repeat is audited")
    void oneFeePerEpisode(Member stayState, Member originState, boolean fallback, boolean stayFirst) {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter origin = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(origin));
        Encounter stayVisit = new Encounter();
        stayVisit.setId(UUID.randomUUID());
        stayVisit.setHospital(hospital);
        stayVisit.setPatient(patient);
        stayVisit.setAdmissionId(stay.getId());
        stored(stayVisit.getId(), store);
        when(treatments.findByEncounter_Id(stayVisit.getId())).thenReturn(List.of());
        when(encounters.findByAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(stayVisit));
        prepare(stayVisit, stayState, store);
        prepare(origin, originState, store);
        if (fallback) {
            emergencyVisitCheckedOutByHand(store);
        }

        List<Encounter> toCheckOut = new java.util.ArrayList<>();
        for (Encounter member : stayFirst ? List.of(stayVisit, origin) : List.of(origin, stayVisit)) {
            Member state = member == stayVisit ? stayState : originState;
            if (state != Member.BILLED && state != Member.CANCELLED) {
                toCheckOut.add(member);
            }
        }
        for (Encounter member : toCheckOut) {
            checkOut(member, store);
        }

        long fees = store.values().stream().flatMap(List::stream)
            .filter(invoice -> invoice.getStatus() != InvoiceStatus.CANCELLED)
            .flatMap(invoice -> invoice.getInvoiceItems().stream())
            .filter(line -> line.getCoverageCategory() == PriceListCategory.CONSULTATION).count();
        long recorded = java.util.stream.Stream.of(stayState, originState).filter(m -> m == Member.RECORDED_UNBILLED)
            .count();
        long billed = java.util.stream.Stream.of(stayState, originState).filter(m -> m == Member.BILLED).count()
            + (fallback ? 1 : 0);
        // One fee per episode. The only cells above one are those where a member's own recorded consultation meets
        // a fee already in the episode: a documented service is never dropped; its repeat is audited instead.
        boolean anyLive = fallback || stayState != Member.CANCELLED || originState != Member.CANCELLED;
        long expected = anyLive ? Math.max(1, recorded + billed) : 0;
        assertThat(fees).isEqualTo(expected);
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, org.mockito.Mockito.atLeast(0)).logEvent(rows.capture());
        long repeatsAudited = rows.getAllValues().stream()
            .filter(row -> row.getEventDescription().startsWith("Recorded consultation billed")).count();
        assertThat(repeatsAudited).as("each recorded repeat is audited").isEqualTo(Math.max(0, expected - 1));
    }

    private void recordConsultation(Encounter member) {
        com.example.hms.model.Treatment service = new com.example.hms.model.Treatment();
        service.setId(UUID.randomUUID());
        service.setName("Consultation générale");
        service.setPrice(java.math.BigDecimal.valueOf(2000));
        com.example.hms.model.EncounterTreatment given = new com.example.hms.model.EncounterTreatment();
        given.setTreatment(service);
        when(treatments.findByEncounter_Id(member.getId())).thenReturn(List.of(given));
    }

    @Test
    @DisplayName("a visit whose recorded consultation was billed and the invoice cancelled is not pending: the stay "
        + "bills its own consultation")
    void aCancelledRecordedConsultationIsNotPending() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter origin = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(origin));
        // The cashier cancelled the visit's invoice; the treatment stays recorded on the encounter.
        prepare(origin, Member.CANCELLED, store);

        assertThat(stayLines(stay)).as("the stay's consultation").hasSize(1);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {true, false})
    void consultationEvidenceWinsInEitherEmergencyVisitOrder(boolean dressingFirst) {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter visit = episodeVisit(stay, store);
        Encounter dressing = emergencyVisitCheckedOutByHand(store);
        store.get(dressing.getId()).set(0, invoiceWith(PriceListCategory.OTHER_SERVICE));
        Encounter billed = emergencyVisitCheckedOutByHand(store);
        billed.setCode("ENC-20261217-ABC123");
        when(encounters.findByPatient_IdAndHospital_Id(patientId, hospitalId))
            .thenReturn(dressingFirst ? List.of(dressing, billed) : List.of(billed, dressing));

        assertThat(decision.defaultConsultationDue(visit)).isFalse();

        Encounter pending = emergencyVisitCheckedOutByHand(store);
        pending.setCode("ENC-20261217-ABC456");
        store.get(pending.getId()).clear();
        recordConsultation(pending);
        when(encounters.findByPatient_IdAndHospital_Id(patientId, hospitalId))
            .thenReturn(List.of(pending, dressing, billed))
            .thenReturn(dressingFirst ? List.of(dressing, pending) : List.of(pending, dressing));
        assertThat(decision.defaultConsultationDue(visit)).isFalse();
        assertThat(decision.defaultConsultationDue(visit)).isFalse();

        var rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(3)).logEvent(rows.capture());
        assertThat(rows.getAllValues()).extracting(AuditEventRequestDTO::getEventType)
            .containsOnly(com.example.hms.enums.AuditEventType.CONSULTATION_FEE_NOT_REPEATED);
        String live = "Consultation fee not repeated: already billed on visit " + billed.getCode();
        assertThat(rows.getAllValues()).extracting(AuditEventRequestDTO::getEventDescription)
            .containsExactly(live, live, "Consultation fee not repeated: billing pending on visit " + pending.getCode());
    }

    @Test
    void emergencyDressingSuppressesTheDefaultWithoutClaimingAConsultationWasBilled() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter emergency = emergencyVisitCheckedOutByHand(store);
        var dressing = invoiceWith(PriceListCategory.OTHER_SERVICE);
        dressing.getInvoiceItems().iterator().next().setItemDescription("Dressing");
        store.get(emergency.getId()).set(0, dressing);
        Encounter visit = episodeVisit(stay, store);

        assertThat(decision.defaultConsultationDue(visit)).isFalse();
        recordConsultation(visit);
        decision.recordedConsultationBilled(visit);
        verify(audit, never()).logEvent(any());

        store.get(emergency.getId()).add(invoiceWith(PriceListCategory.CONSULTATION));
        decision.recordedConsultationBilled(visit);
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventDescription()).contains("Recorded consultation billed",
            emergency.getId().toString());
    }

    @Test
    void pendingConsultationIsNotAuditedAsAlreadyBilled() {
        decision.setEncounterTreatmentRepository(treatments);
        java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
        Admission stay = episode();
        Encounter origin = episodeVisit(stay, store);
        Encounter sibling = episodeVisit(stay, store);
        when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
            .thenReturn(List.of(origin, sibling));
        origin.setCode("ENC-20261216-ABC456");
        prepare(origin, Member.RECORDED_UNBILLED, store);

        assertThat(stayLines(stay)).isEmpty();
        assertThat(decision.defaultConsultationDue(sibling)).isFalse();
        ArgumentCaptor<AuditEventRequestDTO> rows = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit, times(2)).logEvent(rows.capture());
        assertThat(rows.getAllValues()).extracting(AuditEventRequestDTO::getEventDescription)
            .containsOnly("Consultation fee not repeated: billing pending on visit ENC-20261216-ABC456");
        assertThat(rows.getAllValues()).extracting(AuditEventRequestDTO::getEventType)
            .containsOnly(com.example.hms.enums.AuditEventType.CONSULTATION_FEE_NOT_REPEATED);
    }

    private void prepare(Encounter member, Member state, java.util.Map<UUID, List<BillingInvoice>> store) {
        switch (state) {
            case BILLED -> store.get(member.getId()).add(invoiceWith(PriceListCategory.CONSULTATION));
            case RECORDED_UNBILLED -> recordConsultation(member);
            case CANCELLED -> {
                recordConsultation(member);
                BillingInvoice cancelled = invoiceWith(PriceListCategory.CONSULTATION);
                cancelled.setStatus(InvoiceStatus.CANCELLED);
                store.get(member.getId()).add(cancelled);
            }
            case EMPTY -> {
                // No invoice or recorded service to seed.
            }
        }
    }

    @Test
    @DisplayName("an emergency visit checked out by hand with its fee, an empty visit the admission ended, and the "
        + "stay: one fee, whichever is checked out first")
    void anEmergencyVisitFoundByTheFallbackIsAMemberForEveryone() {
        decision.setEncounterTreatmentRepository(treatments);
        for (boolean stayFirst : new boolean[] {true, false}) {
            java.util.Map<UUID, List<BillingInvoice>> store = new java.util.HashMap<>();
            Admission stay = episode();
            Encounter er = emergencyVisitCheckedOutByHand(store);
            Encounter outpatient = episodeVisit(stay, store);
            when(encounters.findByLedToAdmissionIdAndHospital_Id(stay.getId(), hospitalId))
                .thenReturn(List.of(outpatient));
            Encounter stayVisit = new Encounter();
            stayVisit.setId(UUID.randomUUID());
            stayVisit.setHospital(hospital);
            stayVisit.setPatient(patient);
            stayVisit.setAdmissionId(stay.getId());
            stored(stayVisit.getId(), store);
            when(treatments.findByEncounter_Id(stayVisit.getId())).thenReturn(List.of());
            when(encounters.findByAdmissionIdAndHospital_Id(stay.getId(), hospitalId)).thenReturn(List.of(stayVisit));

            for (Encounter member : stayFirst ? List.of(stayVisit, outpatient) : List.of(outpatient, stayVisit)) {
                checkOut(member, store);
            }

            long fees = store.values().stream().flatMap(List::stream)
                .flatMap(invoice -> invoice.getInvoiceItems().stream())
                .filter(line -> line.getCoverageCategory() == PriceListCategory.CONSULTATION).count();
            assertThat(fees).as(stayFirst ? "stay first" : "visit first").isEqualTo(1);
            assertThat(store.get(er.getId())).hasSize(1);
        }
    }
}
