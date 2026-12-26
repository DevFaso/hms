package com.example.hms.service.billing;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.exception.BusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.AdmissionEpisodeRow;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Review of #1775: when the invoice an episode's fee is on may go, and when it may not. That each path of the invoice
 * services asks is in their own tests and in {@code EpisodeFeeGuardCoverageTest}.
 */
@DisplayName("The invoice another visit's consultation fee relies on")
class EpisodeFeeGuardTest {

    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final EpisodeFeeGuard guard = new EpisodeFeeGuard(admissions, encounters, invoices,
        new ConsultationFeeDecision(admissions, encounters, invoices, null, null, null));
    private final Hospital hospital = new Hospital();
    private final Encounter visit = visit("ENC-1");
    private final Encounter relying = visit("ENC-2");
    private BillingInvoice invoice;

    @BeforeEach
    void setUp() {
        hospital.setId(UUID.randomUUID());
        when(encounters.findByConsultationFeeVisitIdAndHospital_Id(visit.getId(), hospital.getId()))
            .thenReturn(List.of(relying));
        invoice = bill(visit, line(PriceListCategory.CONSULTATION, null));
    }

    private static Encounter visit(String code) {
        Encounter visit = new Encounter();
        visit.setId(UUID.randomUUID());
        visit.setCode(code);
        visit.setStatus(EncounterStatus.COMPLETED);
        return visit;
    }

    private static InvoiceItem line(PriceListCategory category, String words) {
        InvoiceItem line = new InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setCoverageCategory(category);
        line.setItemDescription(words);
        return line;
    }

    /** One more invoice of the visit. */
    private BillingInvoice bill(Encounter of, InvoiceItem... lines) {
        BillingInvoice bill = new BillingInvoice();
        bill.setId(UUID.randomUUID());
        bill.setEncounter(of);
        bill.setHospital(hospital);
        bill.setStatus(InvoiceStatus.DRAFT);
        for (InvoiceItem line : lines) {
            line.setBillingInvoice(bill);
        }
        bill.setInvoiceItems(new LinkedHashSet<>(List.of(lines)));
        List<BillingInvoice> all = new ArrayList<>(invoices.findByEncounter_Id(of.getId()));
        all.add(bill);
        when(invoices.findByEncounter_Id(of.getId())).thenReturn(all);
        when(invoices.findByEncounter_IdAndStatusNot(of.getId(), InvoiceStatus.CANCELLED)).thenReturn(all);
        return bill;
    }

    private void refused(String key) {
        assertThatThrownBy(() -> guard.requireInvoiceNotReliedOn(invoice)).isInstanceOf(BusinessException.class)
            .satisfies(refusal -> {
                assertThat(((BusinessException) refusal).getMessageKey()).isEqualTo(key);
                assertThat(((BusinessException) refusal).getArgs()).containsExactly("ENC-2");
            });
    }

    private void allowed() {
        assertThatCode(() -> guard.requireInvoiceNotReliedOn(invoice)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("stays while the other visit bills no consultation: no invoice at all, or one without it")
    void refusedWhileNobodyElseBillsIt() {
        refused(EpisodeFeeGuard.RELIED_ON_NO_INVOICE_KEY);
        bill(relying, line(PriceListCategory.LAB_TEST, "Consultation du laboratoire"));
        refused(EpisodeFeeGuard.RELIED_ON_KEY);
    }

    @ParameterizedTest(name = "{0}, other visit invoiced: {1} -> {2}")
    @CsvSource({
        "CONSULTATION, true, billing.invoice.episodeFeeReliedOn, Ajoutez d’abord la consultation sur la facture d’ENC-2",
        "CONSULTATION, false, billing.invoice.episodeFeeReliedOnNoInvoice, Créez d’abord une facture pour ENC-2",
        "PROCEDURE, true, billing.invoice.emergencyVisitReliedOn, passage aux urgences est facturé",
        "PROCEDURE, false, billing.invoice.emergencyVisitReliedOnNoInvoice, Créez d’abord une facture pour ENC-2"})
    @DisplayName("the refusal says why, and names a way out the cashier has")
    void theRefusalFitsTheCase(PriceListCategory billed, boolean otherInvoiced, String key, String says) {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        invoice.getInvoiceItems().iterator().next().setCoverageCategory(billed);
        if (otherInvoiced) {
            bill(relying, line(PriceListCategory.LAB_TEST, null));
        }

        refused(key);
        assertThat(MessageUtil.resolve(Locale.FRENCH, key, "ENC-2")).contains(says);
    }

    @Test
    @DisplayName("goes once the other visit bills a consultation, from the price list or typed by hand")
    void releasedOnceTheOtherVisitBillsOne() {
        bill(relying, line(PriceListCategory.CONSULTATION, null));
        allowed();
    }

    @Test
    void releasedByAConsultationTypedByHand() {
        bill(relying, line(null, null), line(null, "Pansement"));
        refused(EpisodeFeeGuard.RELIED_ON_KEY);
        bill(relying, line(null, "Consultation générale"));
        allowed();
    }

    @ParameterizedTest
    @EnumSource(value = EncounterStatus.class, names = {"CANCELLED", "LEFT_WITHOUT_BEING_SEEN"})
    @DisplayName("goes when the other visit owes nothing: cancelled or unseen")
    void releasedWhenTheOtherVisitNeverHappened(EncounterStatus status) {
        relying.setStatus(status);
        allowed();
    }

    @Test
    @DisplayName("stays when every invoice of the other visit was cancelled (a bill is corrected, the care was given); its "
        + "check-in copay alone does not count")
    void refusedWhenTheOtherVisitsInvoicesWereAllCancelled() {
        bill(relying, line(PriceListCategory.LAB_TEST, null)).setCheckInCopay(true);
        refused(EpisodeFeeGuard.RELIED_ON_NO_INVOICE_KEY);
        bill(relying, line(PriceListCategory.LAB_TEST, null)).setStatus(InvoiceStatus.CANCELLED);
        refused(EpisodeFeeGuard.RELIED_ON_NO_INVOICE_KEY);
    }

    @Test
    @DisplayName("an emergency visit with no consultation billed: its last live invoice stays, one of two may go")
    void oneInvoiceOfTheEmergencyVisitIsEnough() {
        invoice.getInvoiceItems().iterator().next().setCoverageCategory(PriceListCategory.PROCEDURE);
        refused(EpisodeFeeGuard.EMERGENCY_RELIED_ON_NO_INVOICE_KEY);
        bill(visit, line(PriceListCategory.LAB_TEST, null)).setCheckInCopay(true);
        refused(EpisodeFeeGuard.EMERGENCY_RELIED_ON_NO_INVOICE_KEY);
        bill(visit, line(PriceListCategory.LAB_TEST, null));
        allowed();
    }

    @Test
    @DisplayName("goes when nobody relied on it, when it bills no visit, and when it is only the check-in copay")
    void nothingToProtect() {
        invoice.setCheckInCopay(true);
        allowed();
        invoice.setCheckInCopay(false);
        invoice.setHospital(null);
        allowed();
        invoice.setHospital(hospital);
        invoice.setEncounter(new Encounter());
        allowed();
        invoice.setEncounter(null);
        allowed();
        invoice.setEncounter(visit);
        when(encounters.findByConsultationFeeVisitIdAndHospital_Id(visit.getId(), hospital.getId())).thenReturn(List.of());
        allowed();
    }

    @Test
    @DisplayName("goes when another live invoice of the same visit still carries a consultation")
    void anotherInvoiceOfTheVisitCarriesIt() {
        bill(visit, line(PriceListCategory.CONSULTATION, null));
        allowed();
    }

    @ParameterizedTest
    @EnumSource(value = InvoiceStatus.class, names = {"SENT", "PARTIALLY_PAID", "PAID"})
    @DisplayName("an issued invoice takes no line: the cashier is told to create a further one, not to add to it")
    void anIssuedInvoiceIsNoWayOut(InvoiceStatus issued) {
        BillingInvoice stay = bill(relying, line(PriceListCategory.LAB_TEST, null));
        stay.setStatus(issued);
        refused(EpisodeFeeGuard.RELIED_ON_ISSUED_KEY);
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        assertThat(MessageUtil.resolve(Locale.FRENCH, EpisodeFeeGuard.RELIED_ON_ISSUED_KEY, "ENC-2"))
            .contains("déjà émise").contains("Créez d’abord une autre facture pour ENC-2");
        bill(relying, line(PriceListCategory.LAB_TEST, null));
        refused(EpisodeFeeGuard.RELIED_ON_KEY);

        // The same for an emergency visit's invoice with no consultation on it.
        invoice.getInvoiceItems().iterator().next().setCoverageCategory(PriceListCategory.PROCEDURE);
        when(invoices.findByEncounter_Id(relying.getId())).thenReturn(List.of(stay));
        when(invoices.findByEncounter_IdAndStatusNot(relying.getId(), InvoiceStatus.CANCELLED)).thenReturn(List.of(stay));
        refused(EpisodeFeeGuard.EMERGENCY_RELIED_ON_ISSUED_KEY);
    }

    @Test
    @DisplayName("a consultation line being rewritten as something else is refused as the consultation it was")
    void aRewrittenLineIsRefusedAsAConsultation() {
        InvoiceItem rewritten = invoice.getInvoiceItems().iterator().next();
        rewritten.setCoverageCategory(null);
        rewritten.setItemDescription("Pansement");
        assertThatThrownBy(() -> guard.requireLineNotReliedOn(rewritten, invoice)).isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo(EpisodeFeeGuard.RELIED_ON_NO_INVOICE_KEY);
    }

    @Test
    @DisplayName("the consultation line stays; a second one on the invoice may go")
    void theLastConsultationLineStays() {
        InvoiceItem only = invoice.getInvoiceItems().iterator().next();
        assertThatThrownBy(() -> guard.requireLineNotReliedOn(only, invoice)).isInstanceOf(BusinessException.class);

        InvoiceItem second = line(PriceListCategory.CONSULTATION, null);
        invoice.setInvoiceItems(new LinkedHashSet<>(List.of(only, second)));
        assertThatCode(() -> guard.requireLineNotReliedOn(only, invoice)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("the last consultation of an episode: the replacement, once the first one is gone")
    void theLastConsultationOfTheEpisode() {
        InvoiceItem replacement = line(PriceListCategory.CONSULTATION, null);
        InvoiceItem dressing = line(null, "Pansement");
        BillingInvoice stay = bill(relying, replacement, dressing);
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).as("a visit that replaced nobody's fee").isFalse();

        relying.setConsultationFeeVisitId(visit.getId());
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).as("the first one is still billed").isFalse();

        invoice.setInvoiceItems(new LinkedHashSet<>());
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).isTrue();
        assertThat(guard.isLastOfTheEpisode(dressing, stay)).as("not a consultation").isFalse();

        bill(relying, line(PriceListCategory.CONSULTATION, null));
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).as("another one here").isFalse();
        stay.setEncounter(null);
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).as("no visit").isFalse();
    }

    @Test
    @DisplayName("what a consultation line is: its act's category, else, typed by hand, its words")
    void whatAConsultationLineIs() {
        assertThat(guard.isConsultation(line(PriceListCategory.CONSULTATION, null), invoice)).isTrue();
        assertThat(guard.isConsultation(line(null, "CONSULTATION de contrôle"), invoice)).isTrue();
        assertThat(guard.isConsultation(line(null, "Consulta externa"), invoice)).isTrue();
        for (String other : List.of("Pansement", "Bilan pré-consultation", "Radio demandée en consultation",
                "Consultation-dossier", "Consultatif")) {
            assertThat(guard.isConsultation(line(null, other), invoice)).as(other).isFalse();
        }
        for (com.example.hms.enums.ItemCategory kind : com.example.hms.enums.ItemCategory.values()) {
            InvoiceItem typed = line(null, "Consultation");
            typed.setItemCategory(kind);
            assertThat(guard.isConsultation(typed, invoice)).as(kind.name()).isEqualTo(
                kind == com.example.hms.enums.ItemCategory.SERVICE || kind == com.example.hms.enums.ItemCategory.GENERAL);
        }
        assertThat(guard.isConsultation(line(null, null), invoice)).isFalse();
        assertThat(guard.isConsultation(line(PriceListCategory.OTHER_SERVICE, "Consultation"), invoice)).isFalse();
        assertThat(guard.isConsultation(null, invoice)).as("no line").isFalse();
        InvoiceItem act = line(null, "Consultation");
        act.setPriceListItemId(UUID.randomUUID());
        assertThat(guard.isConsultation(act, invoice)).as("an act that cannot be read is not judged by its words").isFalse();
        invoice.setHospital(null);
        assertThat(guard.isConsultation(line(PriceListCategory.CONSULTATION, null), invoice)).isFalse();
    }

    @Test
    @DisplayName("the lock is on the visit the invoice bills; an invoice with no visit locks none")
    void theVisitIsLocked() {
        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.empty());
        guard.lockVisitOf(invoice.getId(), hospital.getId());
        verify(encounters, never()).lockById(any());

        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.of(visit.getId()));
        guard.lockVisitOf(invoice.getId(), UUID.randomUUID());
        verify(encounters, never()).lockById(any());
        guard.lockVisitOf(invoice.getId(), hospital.getId());
        verify(encounters).lockById(visit.getId());

        when(invoices.findEncounterIdOf(invoice.getId())).thenReturn(Optional.of(visit.getId()));
        guard.lockVisitOf(invoice.getId(), null);
        verify(encounters, org.mockito.Mockito.times(2)).lockById(visit.getId());
    }

    @Test
    @DisplayName("the visit judged is locked before its invoices are read, also when another invoice of it stands")
    void theVisitJudgedIsLockedFirst() {
        invoice.getInvoiceItems().iterator().next().setCoverageCategory(PriceListCategory.PROCEDURE);
        bill(visit, line(PriceListCategory.PROCEDURE, null));
        org.mockito.Mockito.clearInvocations(encounters, invoices);

        allowed();

        var order = inOrder(encounters, invoices);
        order.verify(encounters).lockById(visit.getId());
        order.verify(invoices, org.mockito.Mockito.atLeastOnce())
            .findByEncounter_IdAndStatusNot(visit.getId(), InvoiceStatus.CANCELLED);
    }

    @Test
    @DisplayName("the locks are a checkout's, in its order: the admission, the visit, the visit whose fee it relied on")
    void theLocksAreTakenInTheCheckoutsOrder() {
        UUID admission = UUID.randomUUID();
        BillingInvoice stay = bill(relying);
        when(invoices.findEncounterIdOf(stay.getId(), hospital.getId())).thenReturn(Optional.of(relying.getId()));
        when(encounters.findEpisodeAdmissionIdOf(relying.getId())).thenReturn(Optional.of(admission));
        when(encounters.findConsultationFeeVisitIdOf(relying.getId())).thenReturn(Optional.of(visit.getId()));

        guard.lockVisitOf(stay.getId(), hospital.getId());

        var order = inOrder(admissions, encounters);
        order.verify(admissions).lockById(admission);
        order.verify(encounters).lockById(relying.getId());
        order.verify(encounters).lockById(visit.getId());
    }

    @Test
    @DisplayName("an invoice moved to another visit while the lock was awaited is a conflict")
    void anInvoiceMovedMeanwhileIsAConflict() {
        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId()))
            .thenReturn(Optional.of(visit.getId()), Optional.of(relying.getId()));
        UUID id = invoice.getId();
        UUID here = hospital.getId();

        assertThatThrownBy(() -> guard.lockVisitOf(id, here))
            .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
    }

    @Test
    @DisplayName("an invoice that billed no visit and was given one while its lock was awaited is a conflict; the same visit is not")
    void anInvoiceGivenAVisitMeanwhileIsAConflict() {
        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.empty());
        Optional<UUID> none = guard.lockVisitOf(invoice.getId(), hospital.getId());
        assertThat(none).isEmpty();

        assertThatThrownBy(() -> guard.requireSameVisit(none, invoice))
            .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);

        guard.requireSameVisit(Optional.of(visit.getId()), invoice);
        invoice.setEncounter(null);
        guard.requireSameVisit(none, invoice);
    }

    @Test
    @DisplayName("a visit that joined another stay while the lock was awaited is a conflict")
    void aVisitThatJoinedAnotherStayIsAConflict() {
        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.of(visit.getId()));
        when(encounters.findEpisodeAdmissionIdOf(visit.getId()))
            .thenReturn(Optional.empty(), Optional.of(UUID.randomUUID()));
        UUID id = invoice.getId();
        UUID here = hospital.getId();

        assertThatThrownBy(() -> guard.lockVisitOf(id, here))
            .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);
    }

    @Test
    @DisplayName("not the last consultation while another visit of the stay bills one")
    void anotherVisitOfTheStayBillsOne() {
        InvoiceItem replacement = line(PriceListCategory.CONSULTATION, null);
        BillingInvoice stay = bill(relying, replacement);
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        UUID admission = UUID.randomUUID();
        Encounter third = visit("ENC-3");
        for (Encounter ofTheStay : List.of(relying, third)) {
            ofTheStay.setAdmissionId(admission);
            ofTheStay.setPatient(patient);
            ofTheStay.setHospital(hospital);
        }
        relying.setConsultationFeeVisitId(visit.getId());
        invoice.setInvoiceItems(new LinkedHashSet<>());
        when(admissions.findEpisodeRow(admission)).thenReturn(Optional.of(new AdmissionEpisodeRow(admission,
            hospital.getId(), patient.getId(), null, null, null, null)));
        when(encounters.findByAdmissionIdAndHospital_Id(admission, hospital.getId()))
            .thenReturn(List.of(relying, third));
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).as("the third visit bills nothing").isTrue();

        bill(third, line(PriceListCategory.CONSULTATION, null));
        assertThat(guard.isLastOfTheEpisode(replacement, stay)).isFalse();
    }

    @Test
    @DisplayName("an emergency visit invoiced without a consultation does not hide the warning")
    void anEmergencyInvoiceIsNoConsultation() {
        InvoiceItem replacement = line(PriceListCategory.CONSULTATION, null);
        BillingInvoice stay = bill(relying, replacement);
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        UUID admission = UUID.randomUUID();
        java.time.LocalDateTime admittedAt = java.time.LocalDateTime.of(2026, 12, 10, 11, 0);
        for (Encounter ofThePatient : List.of(relying, visit)) {
            ofThePatient.setPatient(patient);
            ofThePatient.setHospital(hospital);
        }
        relying.setAdmissionId(admission);
        relying.setConsultationFeeVisitId(visit.getId());
        visit.setEncounterType(com.example.hms.enums.EncounterType.EMERGENCY);
        visit.setEncounterDate(admittedAt.minusHours(2));
        visit.setCheckoutTimestamp(admittedAt.minusMinutes(10));
        invoice.setInvoiceItems(new LinkedHashSet<>(List.of(line(PriceListCategory.LAB_TEST, null))));
        AdmissionEpisodeRow episode = new AdmissionEpisodeRow(admission, hospital.getId(), patient.getId(),
            com.example.hms.enums.AdmissionType.EMERGENCY, admittedAt, null, null);
        when(admissions.findEpisodeRow(admission)).thenReturn(Optional.of(episode));
        when(encounters.findByAdmissionIdAndHospital_Id(admission, hospital.getId())).thenReturn(List.of(relying));
        when(encounters.findByPatient_IdAndHospital_Id(patient.getId(), hospital.getId()))
            .thenReturn(List.of(relying, visit));
        EmergencyEpisodeConsultation emergency = new EmergencyEpisodeConsultation(encounters, invoices);
        ConsultationFeeDecision decision = new ConsultationFeeDecision(admissions, encounters, invoices, null, emergency,
            null);
        assertThat(decision.episodeMembers(episode)).as("the emergency visit is of the episode")
            .extracting(member -> member.visit().getId()).contains(visit.getId());
        assertThat(emergency.billed(visit)).as("and it is invoiced").isTrue();

        assertThat(new EpisodeFeeGuard(admissions, encounters, invoices, decision)
            .isLastOfTheEpisode(replacement, stay)).isTrue();
    }

    @Test
    @DisplayName("a move locks the visit it leaves and the one it joins in one order, whichever way it goes")
    void aMoveLocksBothVisitsInOneOrder() {
        UUID one = UUID.randomUUID();
        UUID two = UUID.randomUUID();
        UUID first = one.compareTo(two) < 0 ? one : two;
        UUID second = first.equals(one) ? two : one;
        for (UUID from : List.of(first, second)) {
            UUID to = from.equals(first) ? second : first;
            org.mockito.Mockito.clearInvocations(encounters);
            when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.of(from));

            assertThat(guard.lockVisitOf(invoice.getId(), hospital.getId(), to)).contains(from);

            var order = inOrder(encounters);
            order.verify(encounters).lockById(first);
            order.verify(encounters).lockById(second);
        }
    }

    @Test
    @DisplayName("an invoice of no visit given one locks that one; moved to its own visit, it is locked once")
    void aMoveFromNoVisit() {
        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.empty());
        assertThat(guard.lockVisitOf(invoice.getId(), hospital.getId(), visit.getId())).isEmpty();
        verify(encounters).lockById(visit.getId());

        org.mockito.Mockito.clearInvocations(encounters);
        when(invoices.findEncounterIdOf(invoice.getId(), hospital.getId())).thenReturn(Optional.of(visit.getId()));
        guard.lockVisitOf(invoice.getId(), hospital.getId(), visit.getId());
        verify(encounters).lockById(visit.getId());
    }
}
