package com.example.hms.service;

import com.example.hms.enums.DeliveryMode;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Patient;
import com.example.hms.model.Treatment;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA D516: a recorded delivery posts a draft charge for the mother. */
@ExtendWith(MockitoExtension.class)
class DeliveryChargeServiceTest {

    @Mock private BillingInvoiceRepository invoiceRepository;
    @Mock private TreatmentRepository treatmentRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private InvoiceNumberAllocator invoiceNumberAllocator;
    @Mock private com.example.hms.service.billing.TariffResolver tariffResolver;
    @Mock private com.example.hms.service.maternity.LabourStayLink labourStayLink;
    @Mock private com.example.hms.service.billing.EpisodeInvoice episodeInvoice;
    @Mock private com.example.hms.repository.InvoiceItemRepository itemRepository;
    @InjectMocks private DeliveryChargeService service;

    private final UUID recorderId = UUID.randomUUID();
    private Hospital hospital;
    private DeliveryRecord delivery;
    private UserRoleHospitalAssignment assignment;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        Patient mother = new Patient();
        mother.setId(UUID.randomUUID());
        delivery = DeliveryRecord.builder().hospital(hospital).patient(mother)
            .deliveryMode(DeliveryMode.SPONTANEOUS_VAGINAL).build();
        assignment = new UserRoleHospitalAssignment();
        assignment.setHospital(hospital);
    }

    private Treatment service(String name, String price) {
        Treatment t = new Treatment();
        t.setName(name);
        t.setPrice(new BigDecimal(price));
        t.setHospital(hospital);
        t.setActive(true);
        return t;
    }

    private void recorderWorksHere() {
        when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(recorderId, hospital.getId()))
            .thenReturn(Optional.of(assignment));
        when(invoiceNumberAllocator.next(any(), any())).thenReturn("GH-2026-000009");
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void vaginalDelivery_isChargedAtTheHospitalsDeliveryPrice() {
        recorderWorksHere();
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of(
            service("Accouchement voie basse", "25000"), service("Césarienne", "150000"), service("Consultation", "2000")));

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(invoice.getPatient()).isSameAs(delivery.getPatient());
        assertThat(invoice.getHospital()).isSameAs(hospital);
        assertThat(invoice.getCreatedBy()).isEqualTo(recorderId);
        assertThat(invoice.getInvoiceItems()).hasSize(1);
        InvoiceItem line = invoice.getInvoiceItems().iterator().next();
        assertThat(line.getItemCategory()).isEqualTo(ItemCategory.SERVICE);
        assertThat(line.getUnitPrice()).isEqualByComparingTo("25000");
        assertThat(invoice.getTotalAmount()).isEqualByComparingTo("25000");
    }

    /** QA R103-03: "to be priced" is never written on an invoice whose delivery line has a price. */
    @Test
    void pricedLine_doesNotCarryTheToBePricedNote_R103_03() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try {
            recorderWorksHere();
            when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of(
                service("Accouchement voie basse", "25000")));

            BillingInvoice priced = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

            assertThat(priced.getNotesCode()).isEqualTo("maternity.delivery.charge.notePriced");
            assertThat(priced.getNotes()).startsWith("Frais de naissance").doesNotContain("tarifer");

            when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());
            BillingInvoice unpriced = service.chargeDelivery(delivery, recorderId, null).orElseThrow();
            assertThat(unpriced.getNotesCode()).isEqualTo("maternity.delivery.charge.note");
            assertThat(unpriced.getNotes()).contains("tarifer");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    @Test
    void caesarean_isChargedAtTheCaesareanPrice() {
        recorderWorksHere();
        delivery.setDeliveryMode(DeliveryMode.CAESAREAN_EMERGENCY);
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of(
            service("Accouchement voie basse", "25000"), service("Césarienne", "150000")));

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

        assertThat(invoice.getTotalAmount()).isEqualByComparingTo("150000");
    }

    @Test
    void noPricedService_stillPostsTheChargeForBillingToPrice() {
        recorderWorksHere();
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(invoice.getInvoiceItems()).hasSize(1);
        assertThat(invoice.getTotalAmount()).isEqualByComparingTo("0");
    }

    /**
     * QA D608: the exact round-9 case — a vaginal birth at a hospital with no
     * priced delivery service. The draft existed but said nothing (total 0, no
     * notes), so billing reported "no delivery charge". It now names the birth.
     */
    @Test
    void unpricedDraft_namesTheBirthSoBillingCanFindIt() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
        try {
            recorderWorksHere();
            delivery.setBirthDateTime(java.time.LocalDateTime.of(2026, 10, 23, 11, 40));
            when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());

            BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

            assertThat(invoice.getNotes()).contains("Accouchement (voie basse)").contains("23 oct. 2026")
                .as("QA D1710 class: the day written the French way, never ISO").doesNotContain("2026-10-23")
                .doesNotContain("Missing translation");
            assertThat(invoice.getInvoiceItems().iterator().next().getItemDescription())
                .isEqualTo("Accouchement (voie basse)");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    /**
     * QA D1901: an English-speaking recorder wrote the birth's note and line in
     * English for everyone. They are stored as codes (mode, ISO day) with the
     * French copy, and each reader sees them in their own language.
     */
    @Test
    void theNoteAndLineAreStoredAsCodesWhateverTheRecordersLanguage_D1901() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.ENGLISH);
        try {
            recorderWorksHere();
            delivery.setBirthDateTime(java.time.LocalDateTime.of(2026, 10, 23, 11, 40));
            when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());

            BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

            assertThat(invoice.getNotes()).startsWith("Frais de naissance : Accouchement (voie basse), né(e) le 23 oct. 2026.");
            assertThat(invoice.getNotesCode()).isEqualTo("maternity.delivery.charge.note");
            assertThat(invoice.getNotesArgs())
                .isEqualTo("[{\"code\":\"maternity.delivery.charge.vaginal\"},{\"date\":\"2026-10-23\"}]");
            var line = invoice.getInvoiceItems().iterator().next();
            assertThat(line.getItemDescription()).isEqualTo("Accouchement (voie basse)");
            assertThat(line.getTextCode()).isEqualTo("maternity.delivery.charge.vaginal");

            assertThat(new com.example.hms.mapper.BillingInvoiceMapper().toBillingInvoiceResponseDTO(invoice).getNotes())
                .startsWith("Birth charge: Delivery (vaginal birth), born Oct 23, 2026.");
            assertThat(new com.example.hms.mapper.InvoiceItemMapper().toInvoiceItemResponseDTO(line).getItemDescription())
                .isEqualTo("Delivery (vaginal birth)");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }

    /** QA D516: a cross-hospital or super-admin recorder still bills the birth, under the billing desk. */
    @Test
    void recorderWithoutAnAssignmentThere_filesTheLineUnderTheBillingDesk() {
        UserRoleHospitalAssignment billingDesk = new UserRoleHospitalAssignment();
        billingDesk.setHospital(hospital);
        when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(recorderId, hospital.getId()))
            .thenReturn(Optional.empty());
        when(assignmentRepository.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(
            hospital.getId(), List.of("ROLE_BILLING_SPECIALIST", "ROLE_HOSPITAL_ADMIN")))
            .thenReturn(Optional.of(billingDesk));
        when(invoiceNumberAllocator.next(any(), any())).thenReturn("GH-2026-000010");
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

        assertThat(invoice.getCreatedBy()).isEqualTo(recorderId);
        assertThat(invoice.getInvoiceItems().iterator().next().getAssignment()).isSameAs(billingDesk);
    }

    @Test
    void nobodyAtTheHospitalCanOwnTheLine_postsNothing() {
        when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(recorderId, hospital.getId()))
            .thenReturn(Optional.empty());
        when(assignmentRepository.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(
            any(), any())).thenReturn(Optional.empty());

        assertThat(service.chargeDelivery(delivery, recorderId, null)).isEmpty();
        verify(invoiceRepository, never()).save(any());
    }

    /** Billing-money plan PR 3: the delivery tariff in force on the birth day prices the line, before any service. */
    @Test
    void theDeliveryTariffOfTheBirthDayPricesTheLine() {
        recorderWorksHere();
        delivery.setDeliveryMode(DeliveryMode.CAESAREAN_EMERGENCY);
        delivery.setBirthDateTime(java.time.LocalDateTime.of(2026, 11, 14, 23, 40));
        UUID itemId = UUID.randomUUID();
        UUID priceId = UUID.randomUUID();
        when(tariffResolver.resolve(hospital.getId(), com.example.hms.enums.PriceListLinkType.SYSTEM,
                "DELIVERY_CAESAREAN", java.time.LocalDate.of(2026, 11, 14)))
            .thenReturn(Optional.of(new com.example.hms.service.billing.TariffResolver.Tariff(itemId, priceId,
                "Césarienne (grille)", new BigDecimal("120000"))));

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

        InvoiceItem line = invoice.getInvoiceItems().iterator().next();
        assertThat(line.getUnitPrice()).isEqualByComparingTo("120000");
        assertThat(line.getItemDescription()).isEqualTo("Césarienne (grille)");
        assertThat(line.getTextCode()).isNull();
        assertThat(line.getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.TARIFF);
        assertThat(line.getPriceListItemId()).isEqualTo(itemId);
        assertThat(line.getPriceListPriceId()).isEqualTo(priceId);
        assertThat(line.getRelatedService()).isNull();
        verify(treatmentRepository, never()).findByHospital_Id(any());
    }

    @Test
    void withoutATariffTheServiceNamePricesItAndSaysSo() {
        recorderWorksHere();
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of(
            service("Accouchement voie basse", "25000")));

        InvoiceItem line = service.chargeDelivery(delivery, recorderId, null).orElseThrow().getInvoiceItems().iterator().next();

        assertThat(line.getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.SERVICE_NAME);
        assertThat(line.getPriceListPriceId()).isNull();
        // QA D3603 (r71): a delivery to a plan's category rule, with no price-list item to say so.
        assertThat(line.getCoverageCategory()).isEqualTo(com.example.hms.enums.PriceListCategory.DELIVERY);
    }

    /** QA R97-38: the charge of a delivery whose episode names its labour stay is raised on that stay's visit. */
    @Test
    void theChargeIsRaisedOnTheVisitOfTheLinkedLabourStay() {
        recorderWorksHere();
        UUID stayAdmissionId = UUID.randomUUID();
        com.example.hms.model.Encounter stayVisit = new com.example.hms.model.Encounter();
        stayVisit.setId(UUID.randomUUID());
        when(labourStayLink.stayEncounterOf(delivery, stayAdmissionId)).thenReturn(Optional.of(stayVisit));

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, stayAdmissionId).orElseThrow();

        assertThat(invoice.getEncounter()).isSameAs(stayVisit);
        // Its own invoice beside the stay's visit invoice, which checkout still opens.
        assertThat(invoice.isBesideTheVisitInvoice()).isTrue();
    }

    /** QA R97-38: an episode with no link (an older record) leaves the charge without a visit; none is looked up. */
    @Test
    void aDeliveryWithNoLinkedStayIsChargedWithoutAVisit() {
        recorderWorksHere();

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, null).orElseThrow();

        assertThat(invoice.getEncounter()).isNull();
        verify(labourStayLink).stayEncounterOf(delivery, null);
        org.mockito.Mockito.verifyNoMoreInteractions(labourStayLink);
    }

    // ── Owner decision 2026-12-15: ONE patient invoice per delivery episode ──

    private com.example.hms.model.Encounter linkedStayVisit(UUID stayAdmissionId) {
        com.example.hms.model.Encounter stayVisit = new com.example.hms.model.Encounter();
        stayVisit.setId(UUID.randomUUID());
        stayVisit.setPatient(delivery.getPatient());
        when(labourStayLink.stayEncounterOf(delivery, stayAdmissionId)).thenReturn(Optional.of(stayVisit));
        return stayVisit;
    }

    /** The stay's visit already has a draft: the birth line joins it, labelled and traced, and no number is taken. */
    @Test
    void theBirthJoinsTheEpisodesDraft_oneInvoicePerEpisode() {
        when(assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(recorderId, hospital.getId()))
            .thenReturn(Optional.of(assignment));
        when(invoiceRepository.save(any(BillingInvoice.class))).thenAnswer(inv -> inv.getArgument(0));
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of(
            service("Accouchement voie basse", "25000")));
        delivery.setId(UUID.randomUUID());
        UUID stayAdmissionId = UUID.randomUUID();
        com.example.hms.model.Encounter stayVisit = linkedStayVisit(stayAdmissionId);
        BillingInvoice visitDraft = BillingInvoice.builder().patient(delivery.getPatient()).hospital(hospital)
            .encounter(stayVisit).invoiceNumber("GH-2026-000001").status(InvoiceStatus.DRAFT)
            .amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
        InvoiceItem bedDays = InvoiceItem.builder().itemDescription("Hospitalisation").quantity(2)
            .unitPrice(new BigDecimal("5000")).totalPrice(new BigDecimal("10000"))
            .sourceOrderType("BED_DAYS").sourceOrderId(stayAdmissionId).build();
        bedDays.setId(UUID.randomUUID());
        visitDraft.addItem(bedDays);
        when(episodeInvoice.openDraftOf(stayVisit)).thenReturn(Optional.of(visitDraft));

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, stayAdmissionId).orElseThrow();

        assertThat(invoice).isSameAs(visitDraft);
        assertThat(invoice.getInvoiceNumber()).isEqualTo("GH-2026-000001");
        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.DRAFT);
        assertThat(invoice.getInvoiceItems()).hasSize(2);
        assertThat(invoice.getInvoiceItems()).extracting(InvoiceItem::getSourceOrderType, InvoiceItem::getSourceOrderId)
            .containsExactlyInAnyOrder(org.assertj.core.groups.Tuple.tuple("BED_DAYS", stayAdmissionId),
                org.assertj.core.groups.Tuple.tuple("DELIVERY", delivery.getId()));
        assertThat(invoice.getTotalAmount()).isEqualByComparingTo("35000");
        verify(invoiceNumberAllocator, never()).next(any(), any());
    }

    /** No draft on the stay's visit yet (or only an issued one): the birth opens its own draft, as before. */
    @Test
    void withNoEpisodeDraftTheBirthOpensItsOwnDraft_oneInvoicePerEpisode() {
        recorderWorksHere();
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());
        delivery.setId(UUID.randomUUID());
        UUID stayAdmissionId = UUID.randomUUID();
        com.example.hms.model.Encounter stayVisit = linkedStayVisit(stayAdmissionId);
        when(episodeInvoice.openDraftOf(stayVisit)).thenReturn(Optional.empty());

        BillingInvoice invoice = service.chargeDelivery(delivery, recorderId, stayAdmissionId).orElseThrow();

        assertThat(invoice.getEncounter()).isSameAs(stayVisit);
        assertThat(invoice.getDeliveryCharge()).isTrue();
        assertThat(invoice.getInvoiceItems()).singleElement()
            .extracting(InvoiceItem::getSourceOrderType, InvoiceItem::getSourceOrderId)
            .containsExactly("DELIVERY", delivery.getId());
    }

    /**
     * Rex review of #1678 (P2): the stay's visit is locked BEFORE any invoice is looked for (the idempotency check and
     * the episode's draft), so a checkout posted at the same moment cannot open a second invoice for the episode.
     */
    @Test
    void theStayVisitIsLockedBeforeAnyInvoiceIsLookedFor_oneInvoicePerEpisode() {
        recorderWorksHere();
        when(treatmentRepository.findByHospital_Id(hospital.getId())).thenReturn(List.of());
        delivery.setId(UUID.randomUUID());
        UUID stayAdmissionId = UUID.randomUUID();
        com.example.hms.model.Encounter stayVisit = linkedStayVisit(stayAdmissionId);

        service.chargeDelivery(delivery, recorderId, stayAdmissionId);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(episodeInvoice, itemRepository);
        order.verify(episodeInvoice).lockEpisode(stayVisit);
        order.verify(itemRepository).findLiveLineIdsOfOrder("DELIVERY", delivery.getId(), hospital.getId());
        order.verify(episodeInvoice).openDraftOf(stayVisit);
    }

    /** Posting the same delivery again (a retried call) never adds a second birth line. */
    @Test
    void theSameDeliveryIsNeverChargedTwice_oneInvoicePerEpisode() {
        delivery.setId(UUID.randomUUID());
        when(itemRepository.findLiveLineIdsOfOrder("DELIVERY", delivery.getId(), hospital.getId()))
            .thenReturn(List.of(UUID.randomUUID()));

        assertThat(service.chargeDelivery(delivery, recorderId, UUID.randomUUID())).isEmpty();

        verify(invoiceRepository, never()).save(any());
        verify(invoiceNumberAllocator, never()).next(any(), any());
    }
}
