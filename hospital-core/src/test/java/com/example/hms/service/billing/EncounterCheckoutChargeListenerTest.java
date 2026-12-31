package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.event.EncounterCheckedOutEvent;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.EncounterTreatment;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Patient;
import com.example.hms.model.Treatment;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.EncounterTreatmentRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InvoiceNumberAllocator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D972 (rounds 16, 17 and 18): a checked-out visit reached billing as
 * nothing but its copay. The checkout event now opens one DRAFT visit invoice
 * with a line for every billable item of the visit, from the registry's charge
 * sources: services or consultation, lab, imaging, procedure, transfusion and
 * bed days.
 */
class EncounterCheckoutChargeListenerTest {

    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final EncounterTreatmentRepository given = mock(EncounterTreatmentRepository.class);
    private final LabOrderRepository labOrders = mock(LabOrderRepository.class);
    private final ProcedureOrderRepository procedures = mock(ProcedureOrderRepository.class);
    private final TreatmentRepository treatments = mock(TreatmentRepository.class);
    private final UserRoleHospitalAssignmentRepository assignments = mock(UserRoleHospitalAssignmentRepository.class);
    private final InvoiceNumberAllocator numbers = mock(InvoiceNumberAllocator.class);
    private final com.example.hms.repository.ImagingOrderRepository imaging =
        mock(com.example.hms.repository.ImagingOrderRepository.class);
    private final com.example.hms.repository.TransfusionRequestRepository transfusions =
        mock(com.example.hms.repository.TransfusionRequestRepository.class);
    private final com.example.hms.repository.BloodUnitRepository units =
        mock(com.example.hms.repository.BloodUnitRepository.class);
    private final com.example.hms.repository.AdmissionRepository admissions =
        mock(com.example.hms.repository.AdmissionRepository.class);
    private final EncounterCheckoutChargeListener listener = new EncounterCheckoutChargeListener(
        encounters, invoices, treatments, assignments, numbers, mock(TariffResolver.class), List.of(
            new ConsultationChargeSource(given, new ConsultationFeeDecision(null, null, null, null, null, null)), new LabOrderChargeSource(labOrders, null),
            new ImagingOrderChargeSource(imaging), new ProcedureOrderChargeSource(procedures),
            new TransfusionChargeSource(transfusions, units,
                org.mockito.Mockito.mock(com.example.hms.repository.TransfusionAdministrationRepository.class)), new BedDaysChargeSource(admissions, com.example.hms.service.billing.BedStayFixtures.inBedTheWholeStay())));

    private final UUID hospitalId = UUID.randomUUID();
    private Encounter encounter;
    private UUID labOrderId;

    @BeforeEach
    void setUp() {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        encounter = new Encounter();
        encounter.setId(UUID.randomUUID());
        encounter.setHospital(hospital);
        encounter.setPatient(patient);
        when(encounters.findByIdAndHospital_Id(encounter.getId(), hospitalId)).thenReturn(Optional.of(encounter));
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED)).thenReturn(List.of());
        when(assignments.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(eq(hospitalId), anyList()))
            .thenReturn(Optional.of(new UserRoleHospitalAssignment()));
        when(numbers.next(any(), any())).thenReturn("CHW-2026-000020");
        // As the cascade does on save: each saved line gets its id.
        when(invoices.save(any(BillingInvoice.class))).thenAnswer(inv -> {
            BillingInvoice saved = inv.getArgument(0);
            saved.getInvoiceItems().stream().filter(i -> i.getId() == null).forEach(i -> i.setId(UUID.randomUUID()));
            return saved;
        });

        LabTestDefinition tdr = new LabTestDefinition();
        tdr.setName("TDR paludisme");
        LabOrder order = new LabOrder();
        labOrderId = UUID.randomUUID();
        order.setId(labOrderId);
        order.setLabTestDefinition(tdr);
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()), any())).thenReturn(List.of(labOrderId));
        when(labOrders.findAllById(List.of(labOrderId))).thenReturn(List.of(order));
        when(given.findByEncounter_Id(encounter.getId())).thenReturn(List.of());
    }

    private EncounterCheckedOutEvent event() {
        return new EncounterCheckedOutEvent(encounter.getId(), "ENC-20261029-9F86F7", encounter.getPatient().getId(),
            hospitalId, null, null, "OUTPATIENT", LocalDateTime.now());
    }

    private static Treatment priced(String name, String price) {
        Treatment t = new Treatment();
        t.setId(UUID.randomUUID());
        t.setName(name);
        t.setPrice(new BigDecimal(price));
        t.setActive(true);
        return t;
    }

    private static List<InvoiceItem> lines(BillingInvoice invoice) {
        return invoice.getInvoiceItems().stream().sorted(Comparator.comparing(InvoiceItem::getItemDescription)).toList();
    }

    @Test
    void aCheckedOutVisitOpensADraftWithItsConsultationAndLabOrders_D972() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(
            priced("Consultation générale", "2000"), priced("TDR Paludisme", "1500")));

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(draft.getStatus()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(draft.getEncounter()).isSameAs(encounter);
        assertThat(draft.isCheckInCopay()).isFalse();
        assertThat(lines(draft)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getItemCategory, InvoiceItem::getUnitPrice)
            .containsExactly(
                org.assertj.core.groups.Tuple.tuple("Consultation générale", ItemCategory.SERVICE, new BigDecimal("2000.00")),
                org.assertj.core.groups.Tuple.tuple("TDR paludisme", ItemCategory.LAB_TEST, new BigDecimal("1500.00")));
    }

    @Test
    void anUnpricedItemIsPostedAtZeroForTheCashierNeverGuessed_D972() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).extracting(InvoiceItem::getUnitPrice)
            .containsOnly(new BigDecimal("0.00"));
        assertThat(lines(draft)).hasSize(2);
    }

    @Test
    void recordedServicesAreBilledAtTheirPriceAndReplaceTheConsultationLine_D972() {
        EncounterTreatment dressing = new EncounterTreatment();
        dressing.setTreatment(priced("Pansement", "750"));
        when(given.findByEncounter_Id(encounter.getId())).thenReturn(List.of(dressing));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(priced("Consultation", "2000")));

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).extracting(InvoiceItem::getItemDescription).containsExactly("Pansement", "TDR paludisme");
    }

    @Test
    void medicinesAreNotOnTheVisitInvoiceTheyArePaidAtThePharmacy_D972() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).extracting(InvoiceItem::getItemCategory).doesNotContain(ItemCategory.MEDICATION);
    }

    @Test
    void theCopayDoesNotCountAndARedeliveredCheckoutAddsNothing_D972() {
        BillingInvoice copay = new BillingInvoice();
        copay.setCheckInCopay(true);
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED)).thenReturn(List.of(copay));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());
        BillingInvoice visit = listener.chargeVisit(event()).orElseThrow();
        assertThat(visit.getNotesCode()).isEqualTo(EncounterCheckoutChargeListener.DRAFT_NOTE_CODE);

        // The event delivered again: every line is on the visit invoice already.
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(copay, visit));
        int before = visit.getInvoiceItems().size();
        assertThat(listener.chargeVisit(event())).isEmpty();
        assertThat(visit.getInvoiceItems()).hasSize(before);
        verify(numbers, times(1)).next(any(), any());
    }

    /** An invoice of the visit that is issued (never reopened), with these lines. */
    private BillingInvoice issued(String number, InvoiceItem... itsLines) {
        BillingInvoice invoice = BillingInvoice.builder().patient(encounter.getPatient())
            .hospital(encounter.getHospital()).encounter(encounter).invoiceNumber(number)
            .status(InvoiceStatus.SENT).amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
        invoice.setId(UUID.randomUUID());
        for (InvoiceItem line : itsLines) {
            line.setId(UUID.randomUUID());
            invoice.addItem(line);
        }
        invoice.setStatus(InvoiceStatus.SENT);
        when(invoices.findLockedById(invoice.getId())).thenReturn(Optional.of(invoice));
        return invoice;
    }

    private static InvoiceItem typedLine(String words, int quantity, String unitPrice) {
        return InvoiceItem.builder().itemDescription(words).itemCategory(ItemCategory.SERVICE).quantity(quantity)
            .unitPrice(new BigDecimal(unitPrice))
            .totalPrice(new BigDecimal(unitPrice).multiply(BigDecimal.valueOf(quantity))).build();
    }

    /**
     * QA r126 A-01: the consultation was paid before the doctor saw the patient, so the visit had an issued invoice
     * when it was closed. The test ordered afterwards was never billed and nobody was told. It now goes on a further
     * draft that names the visit and the invoice already issued; that invoice is not touched, the consultation is
     * not billed a second time, and the event delivered again adds nothing.
     */
    @Test
    void careDoneAfterAPrepaidConsultationIsBilledOnAFurtherDraft_r126_A01() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(
            priced("Consultation générale", "2200"), priced("TDR Paludisme", "1650")));
        BillingInvoice prepaid = issued("CHW-2026-000019", typedLine("Consultation générale", 1, "2200"));
        BigDecimal prepaidTotal = prepaid.getTotalAmount();
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(prepaid));

        BillingInvoice further = listener.chargeVisit(event()).orElseThrow();

        assertThat(further).isNotSameAs(prepaid);
        assertThat(further.getStatus()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(further.getEncounter()).isSameAs(encounter);
        assertThat(lines(further)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getSourceOrderId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("TDR paludisme", labOrderId));
        assertThat(further.getTotalAmount()).isEqualByComparingTo("1650");
        assertThat(further.getNotesCode()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_CODE);
        assertThat(further.getNotesArgs()).contains("ENC-20261029-9F86F7").contains("CHW-2026-000019");
        assertThat(prepaid.getInvoiceItems()).as("an issued invoice is never modified").hasSize(1);
        assertThat(prepaid.getStatus()).isEqualTo(InvoiceStatus.SENT);
        assertThat(prepaid.getTotalAmount()).isEqualByComparingTo(prepaidTotal);

        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(prepaid, further));
        assertThat(listener.chargeVisit(event())).isEmpty();
        assertThat(further.getInvoiceItems()).hasSize(1);
    }

    /** An issued invoice that is an amount typed with no line: what it pays for is not known, so it covers nothing. */
    @Test
    void anIssuedInvoiceWithNoLineCoversNothing_r126_A01() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());
        BillingInvoice amountOnly = issued("CHW-2026-000018");
        amountOnly.setTotalAmount(new BigDecimal("2200"));
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(amountOnly));

        BillingInvoice further = listener.chargeVisit(event()).orElseThrow();

        // What a typed amount pays for is not known: the lines are shown to the cashier, beside that invoice.
        assertThat(lines(further)).extracting(InvoiceItem::getItemDescription)
            .containsExactly("Consultation", "TDR paludisme");
        assertThat(further.getNotesCode()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_CODE);
        assertThat(amountOnly.getTotalAmount()).isEqualByComparingTo("2200");
    }

    /** A test already on a live line that names its order, and the consultation already billed: nothing is left. */
    @Test
    void anOrderAlreadyOnALiveLineIsNeverBilledTwice_r126_A01() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());
        InvoiceItem test = typedLine("Goutte épaisse", 1, "1500");
        test.setSourceOrderType("LAB_ORDER");
        test.setSourceOrderId(labOrderId);
        BillingInvoice billed = issued("CHW-2026-000017", typedLine("Consultation de médecine générale", 1, "2000"),
            test);
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(billed));

        assertThat(listener.chargeVisit(event())).isEmpty();
        verify(numbers, never()).next(any(), any());
        assertThat(billed.getInvoiceItems()).hasSize(2);
    }

    /** The visit's own draft that can still take a line takes the rest: no second invoice, no second number. */
    @Test
    void theRestGoesOnTheVisitsDraftThatCanStillTakeALine_r126_A01() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());
        BillingInvoice draft = issued("CHW-2026-000016", typedLine("Consultation", 1, "2000"));
        draft.setStatus(InvoiceStatus.DRAFT);
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(draft));

        BillingInvoice invoice = listener.chargeVisit(event()).orElseThrow();

        assertThat(invoice).isSameAs(draft);
        assertThat(lines(invoice)).extracting(InvoiceItem::getItemDescription)
            .containsExactly("Consultation", "TDR paludisme");
        verify(numbers, never()).next(any(), any());
    }

    /** Units: two nights of a stay, one already issued, leave one to bill; the consultation paid is not repeated. */
    @Test
    void onlyTheUnitsNotYetBilledAreCharged_r126_A01() {
        UUID admissionId = UUID.randomUUID();
        encounter.setAdmissionId(admissionId);
        com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
        stay.setId(admissionId);
        stay.setHospital(encounter.getHospital());
        stay.setAdmissionDateTime(LocalDateTime.of(2026, 12, 10, 22, 0));
        stay.setActualDischargeDateTime(LocalDateTime.of(2026, 12, 12, 9, 0));
        when(admissions.findById(admissionId)).thenReturn(Optional.of(stay));
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()), any())).thenReturn(List.of());
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(priced("Hospitalisation salle commune", "5000")));
        InvoiceItem firstNight = typedLine("Hospitalisation salle commune", 1, "5000");
        firstNight.setSourceOrderType("BED_DAYS");
        firstNight.setSourceOrderId(admissionId);
        BillingInvoice deposit = issued("CHW-2026-000015", typedLine("Consultation", 1, "2000"), firstNight);
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(deposit));

        BillingInvoice further = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(further)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getQuantity,
                InvoiceItem::getSourceOrderId)
            .containsExactly(org.assertj.core.groups.Tuple.tuple("Hospitalisation salle commune", 1, admissionId));
        assertThat(further.getTotalAmount()).isEqualByComparingTo("5000");
    }

    /** One line covers one unit: a single consultation line never hides two recorded services. */
    @Test
    void aLineAlreadyBilledCoversItsUnitsOnce_r126_A01() {
        Treatment dressing = priced("Pansement simple", "1000");
        EncounterTreatment first = new EncounterTreatment();
        first.setTreatment(dressing);
        EncounterTreatment second = new EncounterTreatment();
        second.setTreatment(dressing);
        when(given.findByEncounter_Id(encounter.getId())).thenReturn(List.of(first, second));
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()), any())).thenReturn(List.of());
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(dressing));
        BillingInvoice prepaid = issued("CHW-2026-000014", typedLine("pansement  SIMPLE", 1, "1000"));
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(prepaid));

        BillingInvoice further = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(further)).extracting(InvoiceItem::getItemDescription).containsExactly("Pansement simple");
    }

    /**
     * QA R97-38: a birth charge already ISSUED sits on the stay's visit beside the visit invoice, which checkout still
     * opens (an issued invoice is never reopened, owner decision 2026-12-15).
     */
    @Test
    void anIssuedBirthChargeOnTheVisitDoesNotStopTheVisitInvoice_R97_38() {
        BillingInvoice birthCharge = new BillingInvoice();
        birthCharge.setId(UUID.randomUUID());
        birthCharge.setPatient(encounter.getPatient());
        birthCharge.setStatus(InvoiceStatus.SENT);
        birthCharge.setDeliveryCharge(Boolean.TRUE);
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(birthCharge));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        assertThat(listener.chargeVisit(event())).isPresent();
    }

    /**
     * Owner decision 2026-12-15: ONE patient invoice per delivery episode. The stay of a birth whose charge is still a
     * draft is billed on that draft: the birth line and the stay's lines on one invoice, each line named apart, no
     * second number. A re-delivered checkout then finds every line billed and adds nothing.
     */
    @Test
    void theStayIsBilledOnTheBirthsDraft_oneInvoicePerEpisode() {
        UUID admissionId = UUID.randomUUID();
        encounter.setAdmissionId(admissionId);
        com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
        stay.setId(admissionId);
        stay.setHospital(encounter.getHospital());
        stay.setAdmissionDateTime(LocalDateTime.of(2026, 12, 10, 22, 0));
        stay.setActualDischargeDateTime(LocalDateTime.of(2026, 12, 12, 9, 0));
        when(admissions.findById(admissionId)).thenReturn(Optional.of(stay));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(priced("Hospitalisation salle commune", "5000")));
        UUID deliveryId = UUID.randomUUID();
        BillingInvoice birthDraft = BillingInvoice.builder().patient(encounter.getPatient())
            .hospital(encounter.getHospital()).encounter(encounter).invoiceNumber("CHW-2026-000007")
            .status(InvoiceStatus.DRAFT).amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO)
            .deliveryCharge(Boolean.TRUE).build();
        birthDraft.setId(UUID.randomUUID());
        InvoiceItem birth = InvoiceItem.builder().itemDescription("Accouchement (voie basse)").quantity(1)
            .unitPrice(new BigDecimal("25000")).totalPrice(new BigDecimal("25000"))
            .sourceOrderType("DELIVERY").sourceOrderId(deliveryId).build();
        birth.setId(UUID.randomUUID());
        birthDraft.addItem(birth);
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(birthDraft));
        when(invoices.findLockedById(birthDraft.getId())).thenReturn(Optional.of(birthDraft));

        BillingInvoice invoice = listener.chargeVisit(event()).orElseThrow();

        assertThat(invoice).isSameAs(birthDraft);
        assertThat(invoice.getInvoiceNumber()).isEqualTo("CHW-2026-000007");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(invoice.isBesideTheVisitInvoice()).as("it is now the visit invoice").isFalse();
        assertThat(invoice.getDeliveryCharge()).as("and still says the birth opened it").isFalse();
        assertThat(lines(invoice)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getSourceOrderType,
                InvoiceItem::getSourceOrderId)
            .contains(org.assertj.core.groups.Tuple.tuple("Accouchement (voie basse)", "DELIVERY", deliveryId),
                org.assertj.core.groups.Tuple.tuple("Hospitalisation salle commune", "BED_DAYS", admissionId));
        verify(numbers, never()).next(any(), any());

        // A re-delivered checkout: the visit is billed now, nothing is added and no invoice is opened.
        int before = invoice.getInvoiceItems().size();
        assertThat(listener.chargeVisit(event())).isEmpty();
        assertThat(invoice.getInvoiceItems()).hasSize(before);
    }

    /**
     * Rex review of #1678 (P2): the visit row is locked BEFORE its invoices are read, so a birth charge posted at the
     * same moment waits and cannot open a second invoice for the episode.
     */
    @Test
    void theVisitIsLockedBeforeItsInvoicesAreRead_oneInvoicePerEpisode() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        listener.chargeVisit(event());

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(encounters, invoices);
        order.verify(encounters).lockById(encounter.getId());
        order.verify(invoices, org.mockito.Mockito.atLeastOnce())
            .findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED);
    }

    /**
     * Rex review of #1678 (P1): a birth draft whose total is not the sum of its lines is never taken over (adding the
     * stay's lines would recompute the total and lose the amount); checkout opens the visit invoice beside it.
     */
    @Test
    void aBirthDraftWhoseTotalIsNotItsLinesIsNotTakenOver_oneInvoicePerEpisode() {
        BillingInvoice birthDraft = BillingInvoice.builder().patient(encounter.getPatient()).encounter(encounter)
            .status(InvoiceStatus.DRAFT).amountPaid(BigDecimal.ZERO).totalAmount(new BigDecimal("10000"))
            .deliveryCharge(Boolean.TRUE).build();
        birthDraft.setId(UUID.randomUUID());
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(birthDraft));
        when(invoices.findLockedById(birthDraft.getId())).thenReturn(Optional.of(birthDraft));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        BillingInvoice invoice = listener.chargeVisit(event()).orElseThrow();

        assertThat(invoice).isNotSameAs(birthDraft);
        assertThat(birthDraft.getTotalAmount()).isEqualByComparingTo("10000");
        assertThat(birthDraft.getDeliveryCharge()).isTrue();
    }

    /** A birth draft of ANOTHER patient on the visit (never expected) is not taken: checkout opens its own. */
    @Test
    void aDraftOfAnotherPatientIsNeverTakenOver_oneInvoicePerEpisode() {
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        BillingInvoice foreign = BillingInvoice.builder().patient(other).status(InvoiceStatus.DRAFT)
            .amountPaid(BigDecimal.ZERO).deliveryCharge(Boolean.TRUE).build();
        foreign.setId(UUID.randomUUID());
        when(invoices.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(List.of(foreign));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        BillingInvoice invoice = listener.chargeVisit(event()).orElseThrow();

        assertThat(invoice).isNotSameAs(foreign);
        assertThat(foreign.getDeliveryCharge()).isTrue();
    }

    @Test
    void aFailedChargeNeverEscapesTheListener_D972() {
        when(treatments.findByHospital_Id(hospitalId)).thenThrow(new IllegalStateException("db down"));
        assertThatCode(() -> listener.onCheckedOut(event())).doesNotThrowAnyException();
        verify(invoices, never()).save(any());
    }

    @Test
    void anImagingOrderIsOnTheDraftAndADraftOrCancelledOneIsNot_D972() {
        com.example.hms.model.ImagingOrder chest = new com.example.hms.model.ImagingOrder();
        chest.setStudyType("Radiographie thoracique");
        when(imaging.findByEncounterIdAndStatusNotIn(eq(encounter.getId()),
                org.mockito.ArgumentMatchers.argThat(excluded -> excluded.contains(com.example.hms.enums.ImagingOrderStatus.CANCELLED)
                    && excluded.contains(com.example.hms.enums.ImagingOrderStatus.DRAFT))))
            .thenReturn(List.of(chest));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(priced("Radiographie Thoracique", "7500")));

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getUnitPrice)
            .contains(org.assertj.core.groups.Tuple.tuple("Radiographie thoracique", new BigDecimal("7500.00")));
    }

    @Test
    void issuedBloodIsChargedByTheUnitsIssuedAndAWaitingRequestIsNot_D972() {
        com.example.hms.model.TransfusionRequest request = new com.example.hms.model.TransfusionRequest();
        request.setId(UUID.randomUUID());
        request.setProductType(com.example.hms.enums.BloodProductType.PACKED_RED_CELLS);
        request.setUnitsRequested(3);
        when(transfusions.findByEncounter_IdAndStatusIn(eq(encounter.getId()),
                org.mockito.ArgumentMatchers.argThat(statuses -> statuses.contains(com.example.hms.enums.TransfusionRequestStatus.ISSUED)
                    && !statuses.contains(com.example.hms.enums.TransfusionRequestStatus.REQUESTED)
                    && !statuses.contains(com.example.hms.enums.TransfusionRequestStatus.CANCELLED))))
            .thenReturn(List.of(request));
        com.example.hms.model.BloodUnit given1 = new com.example.hms.model.BloodUnit();
        given1.setStatus(com.example.hms.enums.BloodUnitStatus.TRANSFUSED);
        com.example.hms.model.BloodUnit given2 = new com.example.hms.model.BloodUnit();
        given2.setStatus(com.example.hms.enums.BloodUnitStatus.ISSUED);
        com.example.hms.model.BloodUnit returned = new com.example.hms.model.BloodUnit();
        returned.setStatus(com.example.hms.enums.BloodUnitStatus.RETURNED);
        when(units.findByRequest_IdOrderByUnitNumberAsc(request.getId())).thenReturn(List.of(given1, given2, returned));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).filteredOn(i -> i.getQuantity() == 2).hasSize(1);
    }

    @Test
    void aStayIsChargedByTheNightsSpent_D972() {
        UUID admissionId = UUID.randomUUID();
        encounter.setAdmissionId(admissionId);
        com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
        stay.setHospital(encounter.getHospital());
        stay.setAdmissionDateTime(LocalDateTime.of(2026, 10, 25, 22, 0));
        stay.setActualDischargeDateTime(LocalDateTime.of(2026, 10, 29, 9, 0));
        when(admissions.findById(admissionId)).thenReturn(Optional.of(stay));
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(priced("Hospitalisation salle commune", "5000")));

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getQuantity, InvoiceItem::getTotalPrice)
            .contains(org.assertj.core.groups.Tuple.tuple("Hospitalisation salle commune", 4, new BigDecimal("20000.00")));
    }

    /**
     * QA R102-03: a visit that bills nothing (a newborn who shared the mother's bed has no bed days, no
     * orders) opens no invoice and takes no invoice number: the cashier is not left an empty 0 F draft.
     */
    @Test
    void aVisitWithNothingToBillOpensNoInvoiceAndTakesNoNumber_R102_03() {
        when(labOrders.findIdsByEncounterIdAndStatusNotIn(eq(encounter.getId()), any())).thenReturn(List.of());
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

        // The visit owes no consultation (as a stay already billed on its episode), has no orders, and no
        // bed days (a cot-less newborn): every source returns nothing.
        ConsultationFeeDecision noFee = mock(ConsultationFeeDecision.class);
        when(noFee.defaultConsultationDue(any())).thenReturn(false);
        EncounterCheckoutChargeListener nothingDue = new EncounterCheckoutChargeListener(
            encounters, invoices, treatments, assignments, numbers, mock(TariffResolver.class), List.of(
                new ConsultationChargeSource(given, noFee), new LabOrderChargeSource(labOrders, null),
                new ImagingOrderChargeSource(imaging), new ProcedureOrderChargeSource(procedures),
                new TransfusionChargeSource(transfusions, units,
                org.mockito.Mockito.mock(com.example.hms.repository.TransfusionAdministrationRepository.class)),
                new BedDaysChargeSource(admissions, com.example.hms.service.billing.BedStayFixtures.inBedTheWholeStay())));

        assertThat(nothingDue.chargeVisit(event())).isEmpty();

        verify(invoices, never()).save(any(BillingInvoice.class));
        verify(numbers, never()).next(any(), any());
    }

    @Test
    void anOutpatientVisitHasNoBedDays_D972() {
        when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of(priced("Hospitalisation", "5000")));

        BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

        assertThat(lines(draft)).extracting(InvoiceItem::getItemDescription).doesNotContain("Hospitalisation");
        verify(admissions, never()).findById(any());
    }

    /**
     * QA D1901: the draft's note and the lines the server words are stored as
     * codes (French copy beside them) whatever the session's language, and
     * each reader sees them in their own; a test's name is shown as written.
     */
    @Test
    void theServerWordedTextIsStoredAsCodesAndShownPerReader_D1901() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        try {
            UUID admissionId = UUID.randomUUID();
            encounter.setAdmissionId(admissionId);
            com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
            stay.setHospital(encounter.getHospital());
            stay.setAdmissionDateTime(LocalDateTime.of(2026, 10, 25, 22, 0));
            stay.setActualDischargeDateTime(LocalDateTime.of(2026, 10, 27, 9, 0));
            when(admissions.findById(admissionId)).thenReturn(Optional.of(stay));
            com.example.hms.model.TransfusionRequest request = new com.example.hms.model.TransfusionRequest();
            request.setId(UUID.randomUUID());
            request.setProductType(com.example.hms.enums.BloodProductType.PLATELETS);
            request.setUnitsRequested(1);
            when(transfusions.findByEncounter_IdAndStatusIn(eq(encounter.getId()), any())).thenReturn(List.of(request));
            when(units.findByRequest_IdOrderByUnitNumberAsc(request.getId())).thenReturn(List.of());
            when(treatments.findByHospital_Id(hospitalId)).thenReturn(List.of());

            BillingInvoice draft = listener.chargeVisit(event()).orElseThrow();

            assertThat(draft.getNotes())
                .isEqualTo("Visite ENC-20261029-9F86F7 clôturée : brouillon à vérifier, tarifer et émettre par la caisse.");
            assertThat(draft.getNotesCode()).isEqualTo("billing.checkout.draftNote");
            assertThat(draft.getNotesArgs()).isEqualTo("[{\"value\":\"ENC-20261029-9F86F7\"}]");
            assertThat(lines(draft)).extracting(InvoiceItem::getItemDescription, InvoiceItem::getTextCode)
                .containsExactlyInAnyOrder(
                    org.assertj.core.groups.Tuple.tuple("Consultation", "billing.checkout.consultation"),
                    org.assertj.core.groups.Tuple.tuple("Hospitalisation (journées)", "billing.checkout.bedDays"),
                    org.assertj.core.groups.Tuple.tuple("Transfusion : plaquettes", "billing.checkout.transfusion"),
                    org.assertj.core.groups.Tuple.tuple("TDR paludisme", null));

            com.example.hms.mapper.InvoiceItemMapper mapper = new com.example.hms.mapper.InvoiceItemMapper();
            assertThat(lines(draft)).extracting(line -> mapper.toInvoiceItemResponseDTO(line).getItemDescription())
                .containsExactlyInAnyOrder("Consultation", "Hospital stay (days)", "Transfusion: platelets",
                    "TDR paludisme");
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag("es"));
            assertThat(lines(draft)).extracting(line -> mapper.toInvoiceItemResponseDTO(line).getItemDescription())
                .containsExactlyInAnyOrder("Consulta", "Hospitalización (días)", "Transfusión: plaquetas",
                    "TDR paludisme");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    /**
     * Review of #1947: a line naming no visit that this checkout recorded as the visit's, and that the final sharing
     * does not count, is given back; one the sharing does count, and one with no id, are left alone.
     */
    @Test
    void aLineRecordedForTheVisitThatTheFinalSharingDoesNotCountIsReleased() {
        com.example.hms.repository.InvoiceItemRepository lines =
            mock(com.example.hms.repository.InvoiceItemRepository.class);
        listener.setItemRepository(lines);
        InvoiceItem kept = new InvoiceItem();
        kept.setId(UUID.randomUUID());
        InvoiceItem dropped = new InvoiceItem();
        dropped.setId(UUID.randomUUID());
        InvoiceItem unsaved = new InvoiceItem();

        listener.releaseNoLongerCounted(List.of(kept, dropped, unsaved), List.of(kept), hospitalId,
            encounter.getId());

        org.mockito.Mockito.verify(lines).releaseFromEncounter(dropped.getId(), hospitalId, encounter.getId());
        org.mockito.Mockito.verify(lines, org.mockito.Mockito.never())
            .releaseFromEncounter(eq(kept.getId()), any(), any());
        org.mockito.Mockito.verifyNoMoreInteractions(lines);
    }
}
