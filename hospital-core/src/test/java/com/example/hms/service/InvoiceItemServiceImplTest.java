package com.example.hms.service;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.InvoiceItemMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.InvoiceItemRequestDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.math.BigDecimal;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D72: lines could not be added, and the line endpoints read the invoice
 * by id with no hospital check (create, update and delete), trusting a
 * caller-supplied assignment.
 */
class InvoiceItemServiceImplTest {

    private static final UUID HOSPITAL_ID = UUID.randomUUID();

    private final InvoiceItemRepository itemRepository = mock(InvoiceItemRepository.class);
    private final BillingInvoiceRepository invoiceRepository = mock(BillingInvoiceRepository.class);
    private final UserRoleHospitalAssignmentRepository assignmentRepository =
        mock(UserRoleHospitalAssignmentRepository.class);
    private final TreatmentRepository treatmentRepository = mock(TreatmentRepository.class);
    private final BillingInvoiceService billingInvoiceService = mock(BillingInvoiceService.class);
    private final RoleValidator roleValidator = mock(RoleValidator.class);
    private final ActingScopeResolver actingScopeResolver = mock(ActingScopeResolver.class);

    private final com.example.hms.service.AuditEventLogService audit =
        mock(com.example.hms.service.AuditEventLogService.class);
    private final InvoiceItemServiceImpl service = new InvoiceItemServiceImpl(itemRepository, invoiceRepository,
        assignmentRepository, treatmentRepository, new InvoiceItemMapper(), billingInvoiceService,
        mock(MessageSource.class), roleValidator, actingScopeResolver, audit);

    private BillingInvoice invoice;
    private UserRoleHospitalAssignment callerAssignment;
    private final UUID callerId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        invoice = BillingInvoice.builder().hospital(hospital).status(InvoiceStatus.DRAFT)
            .totalAmount(BigDecimal.ZERO).amountPaid(BigDecimal.ZERO).build();
        invoice.setId(UUID.randomUUID());
        callerAssignment = new UserRoleHospitalAssignment();
        callerAssignment.setId(UUID.randomUUID());
        callerAssignment.setHospital(hospital);
        when(invoiceRepository.findById(invoice.getId())).thenReturn(Optional.of(invoice));
        // As the queries do: at the invoice's own hospital, and the line's invoice by its id.
        org.mockito.Mockito.lenient().when(invoiceRepository.findLockedAtHospital(any(), any())).thenAnswer(call ->
            invoiceRepository.findById(call.getArgument(0)).filter(found -> found.getHospital().getId()
                .equals(call.getArgument(1))));
        org.mockito.Mockito.lenient().when(itemRepository.findInvoiceIdOf(any())).thenAnswer(call ->
            itemRepository.findById(call.getArgument(0)).map(line -> line.getBillingInvoice().getId()));
        when(actingScopeResolver.requirePinned()).thenReturn(HOSPITAL_ID);
        when(roleValidator.getCurrentUserId()).thenReturn(callerId);
        when(assignmentRepository.findAllByUser_IdAndHospital_IdAndActiveTrue(callerId, HOSPITAL_ID))
            .thenReturn(java.util.List.of(callerAssignment));
        when(itemRepository.save(any(InvoiceItem.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private InvoiceItemRequestDTO line() {
        return InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId()).itemDescription("Consultation")
            .quantity(2).unitPrice(new BigDecimal("2500")).itemCategory(ItemCategory.GENERAL).build();
    }

    @Test
    void aLineWithoutAnAssignmentIsAttributedToTheCallerAndRecomputesTheTotal() {
        var saved = service.createInvoiceItem(line(), Locale.ENGLISH);

        assertThat(saved.getAssignmentId()).isEqualTo(callerAssignment.getId());
        verify(billingInvoiceService).recomputeAndPersistTotals(invoice.getId());
    }

    /** QA D633: a line whose total overflows numeric(12,2) answered in English ("numeric value out of bounds"). */
    @Test
    void aLineTotalOutOfRangeIsRefusedInTheCallersLanguage_D633() {
        InvoiceItemRequestDTO huge = line();
        huge.setUnitPrice(new BigDecimal("9999999999"));
        huge.setQuantity(5);
        assertThatThrownBy(() -> service.createInvoiceItem(huge, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.totalOutOfRange");
        org.mockito.Mockito.verifyNoInteractions(billingInvoiceService);

        UUID id = UUID.randomUUID();
        assertThatThrownBy(() -> service.updateInvoiceItem(id, huge, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.totalOutOfRange");
    }

    @Test
    void theLargestLineTotalStillFits_D633() {
        InvoiceItemRequestDTO max = line();
        max.setUnitPrice(new BigDecimal("4999999999"));
        max.setQuantity(2);
        service.createInvoiceItem(max, Locale.ENGLISH);
        verify(billingInvoiceService).recomputeAndPersistTotals(invoice.getId());
    }

    @Test
    void aDecimalXofPriceIsRefusedButZeroCentsAreWhole_D307() {
        InvoiceItemRequestDTO decimal = line();
        decimal.setUnitPrice(new BigDecimal("1500.50"));
        assertThatThrownBy(() -> service.createInvoiceItem(decimal, Locale.ENGLISH))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.payment.wholeAmountOnly");
        verify(itemRepository, never()).save(any(InvoiceItem.class));

        InvoiceItemRequestDTO zeroCents = line();
        zeroCents.setUnitPrice(new BigDecimal("1500.00"));
        assertThat(service.createInvoiceItem(zeroCents, Locale.ENGLISH)).isNotNull();
    }

    @Test
    void aLineOnAnotherHospitalsInvoiceIsNotFound() {
        when(actingScopeResolver.requirePinned()).thenReturn(UUID.randomUUID());

        var request = line();
        assertThatThrownBy(() -> service.createInvoiceItem(request, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(itemRepository, never()).save(any());
    }

    @Test
    void aCancelledInvoiceTakesNoLines() {
        invoice.setStatus(InvoiceStatus.CANCELLED);

        var request = line();
        assertThatThrownBy(() -> service.createInvoiceItem(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
    }

    /** QA D656: POST /invoice-items on SENT invoice ae8e18f2 returned 201 and the total became 2000. */
    @Test
    void anIssuedInvoiceTakesNoNewLines_D656() {
        invoice.setStatus(InvoiceStatus.SENT);

        var request = line();
        assertThatThrownBy(() -> service.createInvoiceItem(request, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("billing.invoice.issuedLinesLocked");
        verify(itemRepository, never()).save(any());
        org.mockito.Mockito.verifyNoInteractions(billingInvoiceService);
    }

    @Test
    void aPaidInvoiceTakesNoNewLines_D147() {
        invoice.setStatus(InvoiceStatus.PAID);

        var request = line();
        assertThatThrownBy(() -> service.createInvoiceItem(request, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("billing.invoice.paidLinesLocked");
        verify(itemRepository, never()).save(any());
    }

    @Test
    void aLineOfAPaidInvoiceCannotBeDeleted_D147() {
        invoice.setStatus(InvoiceStatus.PAID);
        InvoiceItem item = InvoiceItem.builder().billingInvoice(invoice).build();
        item.setId(UUID.randomUUID());
        when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));

        UUID itemId = item.getId();
        assertThatThrownBy(() -> service.deleteInvoiceItem(itemId, Locale.ENGLISH))
            .isInstanceOf(BusinessException.class);
        verify(itemRepository, never()).delete(any());
    }

    /** Review of #1775: the consultation another visit relied on is not taken off the draft, nor rewritten as something else. */
    @Test
    void theConsultationAnEpisodeReliesOnStaysOnItsInvoice() {
        com.example.hms.service.billing.EpisodeFeeGuard episodeFee =
            org.mockito.Mockito.mock(com.example.hms.service.billing.EpisodeFeeGuard.class);
        service.setEpisodeFee(episodeFee);
        InvoiceItem item = InvoiceItem.builder().billingInvoice(invoice).itemDescription("Consultation").quantity(1)
            .unitPrice(new BigDecimal("2500")).totalPrice(new BigDecimal("2500")).itemCategory(ItemCategory.SERVICE)
            .coverageCategory(com.example.hms.enums.PriceListCategory.CONSULTATION).build();
        item.setId(UUID.randomUUID());
        when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(episodeFee.isConsultation(item, invoice)).thenAnswer(call ->
            item.getCoverageCategory() == com.example.hms.enums.PriceListCategory.CONSULTATION);
        org.mockito.Mockito.doThrow(new BusinessException("billing.invoice.episodeFeeReliedOn", "ENC-1"))
            .when(episodeFee).requireLineNotReliedOn(item, invoice);
        UUID id = item.getId();

        assertThatThrownBy(() -> service.deleteInvoiceItem(id, "Erreur", null, Locale.FRENCH))
            .isInstanceOf(BusinessException.class).extracting("messageKey")
            .isEqualTo("billing.invoice.episodeFeeReliedOn");
        verify(itemRepository, never()).delete(any());

        InvoiceItemRequestDTO rewritten = line();
        rewritten.setItemDescription("Pansement");
        rewritten.setQuantity(1);
        rewritten.setItemCategory(ItemCategory.SERVICE);
        assertThatThrownBy(() -> service.updateInvoiceItem(id, rewritten, Locale.FRENCH))
            .isInstanceOf(BusinessException.class).extracting("messageKey")
            .isEqualTo("billing.invoice.episodeFeeReliedOn");
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(episodeFee);
        order.verify(episodeFee).lockVisitOf(invoice.getId(), HOSPITAL_ID);
        order.verify(episodeFee).requireLineNotReliedOn(item, invoice);
    }

    /** Review of #1775: when nobody relies on it, the consultation is rewritten and removed; another line asks nothing. */
    @Test
    void aConsultationNobodyReliesOnMayGo() {
        com.example.hms.service.billing.EpisodeFeeGuard episodeFee =
            org.mockito.Mockito.mock(com.example.hms.service.billing.EpisodeFeeGuard.class);
        service.setEpisodeFee(episodeFee);
        InvoiceItem item = InvoiceItem.builder().billingInvoice(invoice).itemDescription("Consultation").quantity(1)
            .unitPrice(new BigDecimal("2500")).totalPrice(new BigDecimal("2500")).itemCategory(ItemCategory.SERVICE)
            .coverageCategory(com.example.hms.enums.PriceListCategory.CONSULTATION).build();
        item.setId(UUID.randomUUID());
        invoice.setInvoiceItems(new java.util.HashSet<>(java.util.List.of(item)));
        when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(episodeFee.isConsultation(item, invoice)).thenAnswer(call ->
            item.getCoverageCategory() == com.example.hms.enums.PriceListCategory.CONSULTATION);
        InvoiceItemRequestDTO rewritten = line();
        rewritten.setItemDescription("Pansement");
        rewritten.setQuantity(1);
        rewritten.setItemCategory(ItemCategory.SERVICE);

        service.updateInvoiceItem(item.getId(), rewritten, Locale.FRENCH);
        verify(episodeFee).requireLineNotReliedOn(item, invoice);
        assertThat(item.getItemDescription()).isEqualTo("Pansement");

        // No consultation any more: edited again and removed without asking.
        service.updateInvoiceItem(item.getId(), rewritten, Locale.FRENCH);
        service.deleteInvoiceItem(item.getId(), "Erreur", null, Locale.FRENCH);
        verify(episodeFee).requireLineNotReliedOn(item, invoice);

        item.setCoverageCategory(com.example.hms.enums.PriceListCategory.CONSULTATION);
        service.deleteInvoiceItem(item.getId(), "Erreur", null, Locale.FRENCH);
        verify(episodeFee, org.mockito.Mockito.times(2)).requireLineNotReliedOn(item, invoice);
        verify(itemRepository, org.mockito.Mockito.times(2)).delete(item);
    }

    /** Review of #1775: the last consultation of an episode is flagged on a draft, still removable, and marked in the audit. */
    @Test
    void theLastConsultationOfAnEpisodeIsFlaggedAndItsRemovalMarked() {
        com.example.hms.service.billing.EpisodeFeeGuard episodeFee =
            org.mockito.Mockito.mock(com.example.hms.service.billing.EpisodeFeeGuard.class);
        service.setEpisodeFee(episodeFee);
        InvoiceItem item = InvoiceItem.builder().billingInvoice(invoice).itemDescription("Consultation").quantity(1)
            .unitPrice(new BigDecimal("2500")).totalPrice(new BigDecimal("2500")).itemCategory(ItemCategory.SERVICE)
            .build();
        item.setId(UUID.randomUUID());
        invoice.setInvoiceItems(new java.util.HashSet<>(java.util.List.of(item)));
        when(roleValidator.requireActiveHospitalId()).thenReturn(HOSPITAL_ID);
        when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(itemRepository.findByBillingInvoice_Id(invoice.getId())).thenReturn(java.util.List.of(item));
        when(episodeFee.isConsultation(item, invoice)).thenReturn(true);
        when(episodeFee.isLastOfTheEpisode(item, invoice)).thenReturn(true);

        assertThat(service.getItemsByInvoiceId(invoice.getId(), Locale.FRENCH).get(0).isLastConsultationOfEpisode())
            .isTrue();
        invoice.setStatus(InvoiceStatus.SENT);
        assertThat(service.getItemsByInvoiceId(invoice.getId(), Locale.FRENCH).get(0).isLastConsultationOfEpisode())
            .as("an issued invoice's lines are not removed").isFalse();

        invoice.setStatus(InvoiceStatus.DRAFT);
        service.deleteInvoiceItem(item.getId(), "Facturé par erreur", null, Locale.FRENCH);
        verify(itemRepository).delete(item);
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getDetails()).isEqualTo(java.util.Map.of("reason", "Facturé par erreur",
            "lastConsultationOfEpisode", "true"));
    }

    /**
     * Review of #1779, with the real guard: the line is changed before the question is asked, and an ordinary desk
     * visit got the emergency visit's message.
     */
    @Test
    void rewritingTheEpisodesConsultationIsRefusedAsAConsultation() {
        com.example.hms.repository.EncounterRepository encounters =
            mock(com.example.hms.repository.EncounterRepository.class);
        service.setEpisodeFee(new com.example.hms.service.billing.EpisodeFeeGuard(
            mock(com.example.hms.repository.AdmissionRepository.class), encounters, invoiceRepository,
            new com.example.hms.service.billing.ConsultationFeeDecision(null, encounters, invoiceRepository, null, null,
                null)));
        com.example.hms.model.Encounter desk = new com.example.hms.model.Encounter();
        desk.setId(UUID.randomUUID());
        com.example.hms.model.Encounter stay = new com.example.hms.model.Encounter();
        stay.setId(UUID.randomUUID());
        stay.setCode("ENC-2");
        invoice.setEncounter(desk);
        when(invoiceRepository.findEncounterIdOf(invoice.getId(), HOSPITAL_ID)).thenReturn(Optional.of(desk.getId()));
        InvoiceItem item = InvoiceItem.builder().billingInvoice(invoice).itemDescription("Consultation").quantity(1)
            .unitPrice(new BigDecimal("2500")).totalPrice(new BigDecimal("2500")).itemCategory(ItemCategory.SERVICE)
            .coverageCategory(com.example.hms.enums.PriceListCategory.CONSULTATION).build();
        item.setId(UUID.randomUUID());
        invoice.setInvoiceItems(new java.util.HashSet<>(java.util.List.of(item)));
        when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(invoiceRepository.findByEncounter_IdAndStatusNot(desk.getId(), InvoiceStatus.CANCELLED))
            .thenReturn(java.util.List.of(invoice));
        when(encounters.findByConsultationFeeVisitIdAndHospital_Id(desk.getId(), HOSPITAL_ID))
            .thenReturn(java.util.List.of(stay));
        InvoiceItemRequestDTO rewritten = line();
        rewritten.setItemDescription("Pansement");
        rewritten.setQuantity(1);
        rewritten.setItemCategory(ItemCategory.SERVICE);
        UUID id = item.getId();

        assertThatThrownBy(() -> service.updateInvoiceItem(id, rewritten, Locale.FRENCH))
            .isInstanceOf(BusinessException.class).extracting("messageKey")
            .isEqualTo("billing.invoice.episodeFeeReliedOnNoInvoice");
        verify(itemRepository, never()).save(any());
    }

    @Test
    void deletingALineOfAnotherHospitalIsNotFound() {
        InvoiceItem item = InvoiceItem.builder().billingInvoice(invoice).build();
        item.setId(UUID.randomUUID());
        when(itemRepository.findById(item.getId())).thenReturn(Optional.of(item));
        when(actingScopeResolver.requirePinned()).thenReturn(UUID.randomUUID());

        UUID itemId = item.getId();
        assertThatThrownBy(() -> service.deleteInvoiceItem(itemId, Locale.ENGLISH))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(itemRepository, never()).delete(any());
    }

    /** QA D1088: a checkout line posted at zero is priced in place and keeps its owner and its service. */
    @Test
    void aZeroLinePricedInPlaceKeepsItsOwnerAndService_D1088() {
        UserRoleHospitalAssignment clinician = new UserRoleHospitalAssignment();
        clinician.setId(UUID.randomUUID());
        clinician.setHospital(invoice.getHospital());
        com.example.hms.model.Treatment chest = new com.example.hms.model.Treatment();
        chest.setId(UUID.randomUUID());
        InvoiceItem zero = InvoiceItem.builder().itemDescription("Radiographie thoracique").quantity(1)
            .unitPrice(BigDecimal.ZERO).totalPrice(BigDecimal.ZERO).itemCategory(ItemCategory.SERVICE)
            .assignment(clinician).relatedService(chest).build();
        zero.setId(UUID.randomUUID());
        zero.setBillingInvoice(invoice);
        when(itemRepository.findById(zero.getId())).thenReturn(Optional.of(zero));
        InvoiceItemRequestDTO priced = InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId())
            .itemDescription("Radiographie thoracique").quantity(1).unitPrice(new BigDecimal("7500")).overrideReason("Radio du jour")
            .itemCategory(ItemCategory.SERVICE).build();

        var saved = service.updateInvoiceItem(zero.getId(), priced, Locale.FRENCH);

        assertThat(saved.getId()).isEqualTo(zero.getId());
        assertThat(zero.getUnitPrice()).isEqualByComparingTo("7500");
        assertThat(zero.getAssignment()).isSameAs(clinician);
        assertThat(zero.getRelatedService()).isSameAs(chest);
        verify(billingInvoiceService).recomputeAndPersistTotals(invoice.getId());
    }

    /**
     * QA D1901: pricing a checkout line in an English session echoes its
     * English words; the line keeps its code and French copy. A description
     * the cashier retyped is theirs, shown as typed, with no code.
     */
    @Test
    void pricingAServerWordedLineKeepsItsCodeAndRetypingItDropsIt_D1901() {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        org.springframework.context.i18n.LocaleContextHolder.setLocale(Locale.ENGLISH);
        try {
            InvoiceItem stay = InvoiceItem.builder().itemDescription("Hospitalisation (journées)")
                .textCode("billing.checkout.bedDays").quantity(2)
                .unitPrice(BigDecimal.ZERO).totalPrice(BigDecimal.ZERO).itemCategory(ItemCategory.SERVICE)
                .assignment(callerAssignment).build();
            stay.setId(UUID.randomUUID());
            stay.setBillingInvoice(invoice);
            when(itemRepository.findById(stay.getId())).thenReturn(Optional.of(stay));

            service.updateInvoiceItem(stay.getId(), InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId())
                .itemDescription("Hospital stay (days)").quantity(2).unitPrice(new BigDecimal("5000")).overrideReason("Tarif du service")
                .itemCategory(ItemCategory.SERVICE).build(), Locale.ENGLISH);
            assertThat(stay.getTextCode()).isEqualTo("billing.checkout.bedDays");
            assertThat(stay.getItemDescription()).isEqualTo("Hospitalisation (journées)");

            service.updateInvoiceItem(stay.getId(), InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId())
                .itemDescription("Chambre individuelle").quantity(2).unitPrice(new BigDecimal("5000")).overrideReason("Tarif du service")
                .itemCategory(ItemCategory.SERVICE).build(), Locale.ENGLISH);
            assertThat(stay.getTextCode()).isNull();
            assertThat(stay.getItemDescription()).isEqualTo("Chambre individuelle");
        } finally {
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }
    }
    /**
     * QA D3603 / review of #1301 (L2): the category a plan rule sees survives pricing the line at the till (its
     * label and category echoed), and is dropped when the line is rewritten as something else - another label, or
     * another item category.
     */
    @Test
    void thePostedCoverageCategoryFollowsAPriceEditButNotARewrite_D3603() {
        InvoiceItem xray = InvoiceItem.builder().itemDescription("Radiographie du poignet gauche").quantity(1)
            .unitPrice(BigDecimal.ZERO).totalPrice(BigDecimal.ZERO).itemCategory(ItemCategory.SERVICE)
            .coverageCategory(com.example.hms.enums.PriceListCategory.IMAGING).assignment(callerAssignment).build();
        xray.setId(UUID.randomUUID());
        xray.setBillingInvoice(invoice);
        when(itemRepository.findById(xray.getId())).thenReturn(Optional.of(xray));

        service.updateInvoiceItem(xray.getId(), InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId())
            .itemDescription("Radiographie du poignet gauche").quantity(1).unitPrice(new BigDecimal("7500"))
            .overrideReason("Tarif du service").itemCategory(ItemCategory.SERVICE).build(), Locale.FRENCH);
        assertThat(xray.getCoverageCategory()).isEqualTo(com.example.hms.enums.PriceListCategory.IMAGING);

        service.updateInvoiceItem(xray.getId(), InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId())
            .itemDescription("Pansement simple").quantity(1).unitPrice(new BigDecimal("7500"))
            .itemCategory(ItemCategory.SERVICE).build(), Locale.FRENCH);
        assertThat(xray.getCoverageCategory()).isNull();

        InvoiceItem lab = InvoiceItem.builder().itemDescription("Glycémie").quantity(1)
            .unitPrice(new BigDecimal("1500")).totalPrice(new BigDecimal("1500")).itemCategory(ItemCategory.LAB_TEST)
            .coverageCategory(com.example.hms.enums.PriceListCategory.LAB_TEST).assignment(callerAssignment).build();
        lab.setId(UUID.randomUUID());
        lab.setBillingInvoice(invoice);
        when(itemRepository.findById(lab.getId())).thenReturn(Optional.of(lab));
        service.updateInvoiceItem(lab.getId(), InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId())
            .itemDescription("Glycémie").quantity(1).unitPrice(new BigDecimal("1500"))
            .itemCategory(ItemCategory.SERVICE).build(), Locale.FRENCH);
        assertThat(lab.getCoverageCategory()).isNull();
    }

    /* ── QA D3980 (r77): a line typed at the till bills the act picked from the price list ── */

    private com.example.hms.model.PriceListItem widal() {
        com.example.hms.model.PriceListItem item = com.example.hms.model.PriceListItem.builder()
            .hospitalId(HOSPITAL_ID).code("LAB-WIDAL").label("Sérodiagnostic de Widal")
            .category(com.example.hms.enums.PriceListCategory.LAB_TEST).build();
        item.setId(UUID.randomUUID());
        return item;
    }

    private final com.example.hms.repository.PriceListItemRepository priceItems =
        mock(com.example.hms.repository.PriceListItemRepository.class);
    private final com.example.hms.service.billing.TariffResolver tariffs =
        mock(com.example.hms.service.billing.TariffResolver.class);

    private InvoiceItemRequestDTO typed(UUID itemId, String price) {
        com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        service.setPriceList(priceItems, tariffs);
        invoice.setInvoiceDate(java.time.LocalDate.of(2026, 11, 25));
        return InvoiceItemRequestDTO.builder().billingInvoiceId(invoice.getId()).itemDescription("widal")
            .quantity(1).unitPrice(new BigDecimal(price)).itemCategory(ItemCategory.GENERAL)
            .priceListItemId(itemId).build();
    }

    @Test
    void anUnpricedLineGivenItsGridItemAtTheGridPriceIsATariffLineWithNoReason_D4857() {
        var dressing = widal();
        UUID priceId = UUID.randomUUID();
        when(priceItems.findActiveByIdForCharge(dressing.getId(), HOSPITAL_ID)).thenReturn(Optional.of(dressing));
        when(tariffs.resolveItem(HOSPITAL_ID, dressing.getId(), java.time.LocalDate.of(2026, 11, 25))).thenReturn(
            Optional.of(new com.example.hms.service.billing.TariffResolver.Tariff(dressing.getId(), priceId,
                dressing.getLabel(), new BigDecimal("3500"))));
        InvoiceItem unpriced = InvoiceItem.builder().itemDescription("Acte à tarifer").quantity(1)
            .unitPrice(BigDecimal.ZERO).totalPrice(BigDecimal.ZERO).itemCategory(ItemCategory.SERVICE).build();
        unpriced.setId(UUID.randomUUID());
        unpriced.setBillingInvoice(invoice);
        when(itemRepository.findById(unpriced.getId())).thenReturn(Optional.of(unpriced));
        InvoiceItemRequestDTO atGrid = typed(dressing.getId(), "3500");
        atGrid.setItemDescription("Acte à tarifer");

        service.updateInvoiceItem(unpriced.getId(), atGrid, Locale.FRENCH);

        assertThat(unpriced.getPriceListItemId()).isEqualTo(dressing.getId());
        assertThat(unpriced.getPriceListPriceId()).isEqualTo(priceId);
        assertThat(unpriced.getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.TARIFF);
        assertThat(unpriced.getOverrideReason()).isNull();
        assertThat(unpriced.getItemDescription()).isEqualTo("Sérodiagnostic de Widal");
        assertThat(unpriced.getCoverageCategory()).isEqualTo(com.example.hms.enums.PriceListCategory.LAB_TEST);
        assertThat(unpriced.getUnitPrice()).isEqualByComparingTo("3500");
    }

    private InvoiceItem unpricedLine(String price) {
        InvoiceItem line = InvoiceItem.builder().itemDescription("Acte à tarifer").quantity(1)
            .unitPrice(new BigDecimal(price)).totalPrice(new BigDecimal(price)).itemCategory(ItemCategory.SERVICE)
            .priceSource(com.example.hms.enums.InvoiceLinePriceSource.MANUAL).build();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        when(itemRepository.findById(line.getId())).thenReturn(Optional.of(line));
        return line;
    }

    @Test
    void anItemWithNoPriceThatDayPricesTheLineByHand_review1421F1() {
        var dressing = widal();
        when(priceItems.findActiveByIdForCharge(dressing.getId(), HOSPITAL_ID)).thenReturn(Optional.of(dressing));
        when(tariffs.resolveItem(org.mockito.ArgumentMatchers.eq(HOSPITAL_ID),
            org.mockito.ArgumentMatchers.eq(dressing.getId()), any())).thenReturn(Optional.empty());

        // From 0 F with no reason: refused, as any line priced by hand from 0 F (QA D2703).
        InvoiceItem unpriced = unpricedLine("0");
        InvoiceItemRequestDTO noReason = typed(dressing.getId(), "3500");
        UUID unpricedId = unpriced.getId();
        assertThatThrownBy(() -> service.updateInvoiceItem(unpricedId, noReason, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);

        // With the reason (a fresh line: the refused call above rolls back in a real transaction): priced by hand,
        // the reason kept and the audit row written.
        unpriced = unpricedLine("0");
        InvoiceItemRequestDTO withReason = typed(dressing.getId(), "3500");
        withReason.setOverrideReason("Tarif convenu avec le patient");
        service.updateInvoiceItem(unpriced.getId(), withReason, Locale.FRENCH);
        assertThat(unpriced.getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
        assertThat(unpriced.getOverrideReason()).isEqualTo("Tarif convenu avec le patient");
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.INVOICE_LINE_PRICED_MANUALLY);

        // Set to 0 F on the same item: refused without a reason too.
        InvoiceItem priced = unpricedLine("2000");
        InvoiceItemRequestDTO toZero = typed(dressing.getId(), "0");
        UUID pricedId = priced.getId();
        assertThatThrownBy(() -> service.updateInvoiceItem(pricedId, toZero, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
    }

    @Test
    void aTypedLineWithAPickedActIsATariffLineOfThatAct_D3980() {
        var widal = widal();
        UUID priceId = UUID.randomUUID();
        when(priceItems.findActiveByIdForCharge(widal.getId(), HOSPITAL_ID)).thenReturn(Optional.of(widal));
        when(tariffs.resolveItem(HOSPITAL_ID, widal.getId(), java.time.LocalDate.of(2026, 11, 25))).thenReturn(
            Optional.of(new com.example.hms.service.billing.TariffResolver.Tariff(widal.getId(), priceId,
                widal.getLabel(), new BigDecimal("3500"))));
        org.mockito.ArgumentCaptor<InvoiceItem> saved = org.mockito.ArgumentCaptor.forClass(InvoiceItem.class);

        service.createInvoiceItem(typed(widal.getId(), "3500"), Locale.FRENCH);

        verify(itemRepository).save(saved.capture());
        InvoiceItem line = saved.getValue();
        assertThat(line.getPriceListItemId()).isEqualTo(widal.getId());
        assertThat(line.getPriceListPriceId()).isEqualTo(priceId);
        assertThat(line.getCoverageCategory()).isEqualTo(com.example.hms.enums.PriceListCategory.LAB_TEST);
        assertThat(line.getItemCategory()).isEqualTo(ItemCategory.LAB_TEST);
        assertThat(line.getItemDescription()).isEqualTo("Sérodiagnostic de Widal");
        assertThat(line.getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.TARIFF);
        assertThat(line.getOverrideReason()).isNull();
    }

    /** Review of #1801: it is why the cashier added the line, not why a price was overridden. */
    @Test
    void aLineAddedAtTheGridPriceKeepsItsReasonWhenItsQuantityChanges() {
        InvoiceItem added = InvoiceItem.builder().itemDescription("Consultation générale").quantity(1)
            .unitPrice(new BigDecimal("2000")).totalPrice(new BigDecimal("2000")).itemCategory(ItemCategory.SERVICE)
            .priceListItemId(UUID.randomUUID()).priceListPriceId(UUID.randomUUID())
            .priceSource(com.example.hms.enums.InvoiceLinePriceSource.TARIFF)
            .overrideReason("Seconde consultation").addedByHand(true).build();
        added.setId(UUID.randomUUID());
        added.setBillingInvoice(invoice);
        when(itemRepository.findById(added.getId())).thenReturn(Optional.of(added));
        InvoiceItemRequestDTO two = typed(null, "2000");
        two.setItemDescription("Consultation générale");
        two.setQuantity(2);

        service.updateInvoiceItem(added.getId(), two, Locale.FRENCH);

        assertThat(added.getQuantity()).isEqualTo(2);
        assertThat(added.getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.TARIFF);
        assertThat(added.getOverrideReason()).isEqualTo("Seconde consultation");
    }

    /** Review of #1801: the price-link check leaves out what the cashier typed, whatever its price went through. */
    @Test
    void aTypedLineStaysTypedThroughAnOverrideAndBack_aPostedOneIsNever() {
        var widal = widal();
        when(priceItems.findActiveByIdForCharge(widal.getId(), HOSPITAL_ID)).thenReturn(Optional.of(widal));
        when(tariffs.resolveItem(any(), any(), any())).thenReturn(Optional.of(
            new com.example.hms.service.billing.TariffResolver.Tariff(widal.getId(), UUID.randomUUID(),
                widal.getLabel(), new BigDecimal("3500"))));
        when(roleValidator.canOverrideTariff(callerId, HOSPITAL_ID)).thenReturn(true);
        org.mockito.ArgumentCaptor<InvoiceItem> saved = org.mockito.ArgumentCaptor.forClass(InvoiceItem.class);
        service.createInvoiceItem(typed(widal.getId(), "3500"), Locale.FRENCH);
        verify(itemRepository).save(saved.capture());
        InvoiceItem line = saved.getValue();
        assertThat(line.isAddedByHand()).isTrue();
        line.setId(UUID.randomUUID());
        when(itemRepository.findById(line.getId())).thenReturn(Optional.of(line));

        for (String price : java.util.List.of("3000", "3500")) {
            InvoiceItemRequestDTO edit = typed(null, price);
            edit.setItemDescription(line.getItemDescription());
            edit.setItemCategory(line.getItemCategory());
            edit.setOverrideReason("Tarif convenu");
            service.updateInvoiceItem(line.getId(), edit, Locale.FRENCH);
        }
        assertThat(line.getOverrideReason()).as("restored to the price list").isNull();
        assertThat(line.isAddedByHand()).isTrue();

        InvoiceItem posted = unpricedLine("0");
        InvoiceItemRequestDTO priced = typed(null, "2000");
        priced.setItemDescription(posted.getItemDescription());
        priced.setOverrideReason("Tarif convenu");
        service.updateInvoiceItem(posted.getId(), priced, Locale.FRENCH);
        assertThat(posted.getOverrideReason()).isEqualTo("Tarif convenu");
        assertThat(posted.isAddedByHand()).isFalse();
    }

    @Test
    void aPickedActAtAnotherPriceIsAnOverride_D3980() {
        var widal = widal();
        when(priceItems.findActiveByIdForCharge(widal.getId(), HOSPITAL_ID)).thenReturn(Optional.of(widal));
        when(tariffs.resolveItem(any(), any(), any())).thenReturn(Optional.of(
            new com.example.hms.service.billing.TariffResolver.Tariff(widal.getId(), UUID.randomUUID(),
                widal.getLabel(), new BigDecimal("3500"))));

        InvoiceItemRequestDTO noReason = typed(widal.getId(), "3000");
        assertThatThrownBy(() -> service.createInvoiceItem(noReason, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.overrideReasonRequired");

        InvoiceItemRequestDTO withReason = typed(widal.getId(), "3000");
        withReason.setOverrideReason("Tarif convenu");
        when(roleValidator.canOverrideTariff(callerId, HOSPITAL_ID)).thenReturn(false);
        assertThatThrownBy(() -> service.createInvoiceItem(withReason, Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(itemRepository, never()).save(any(InvoiceItem.class));

        when(roleValidator.canOverrideTariff(callerId, HOSPITAL_ID)).thenReturn(true);
        org.mockito.ArgumentCaptor<InvoiceItem> saved = org.mockito.ArgumentCaptor.forClass(InvoiceItem.class);
        service.createInvoiceItem(withReason, Locale.FRENCH);
        verify(itemRepository).save(saved.capture());
        assertThat(saved.getValue().getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
        assertThat(saved.getValue().getTariffUnitPrice()).isEqualByComparingTo("3500");
        assertThat(saved.getValue().getOverrideReason()).isEqualTo("Tarif convenu");
        assertThat(saved.getValue().getPriceListItemId()).isEqualTo(widal.getId());
    }

    @Test
    void anActOfAnotherHospitalOrWithdrawnIsRefused_D3980() {
        UUID elsewhere = UUID.randomUUID();
        when(priceItems.findActiveByIdForCharge(elsewhere, HOSPITAL_ID)).thenReturn(Optional.empty());

        InvoiceItemRequestDTO request = typed(elsewhere, "3500");
        assertThatThrownBy(() -> service.createInvoiceItem(request, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.priceListItemUnknown");
        verify(itemRepository, never()).save(any(InvoiceItem.class));
    }

    @Test
    void aTypedLineWithNoActBillsNoCategory_D3980() {
        org.mockito.ArgumentCaptor<InvoiceItem> saved = org.mockito.ArgumentCaptor.forClass(InvoiceItem.class);
        InvoiceItemRequestDTO typedLab = line();
        typedLab.setItemCategory(ItemCategory.LAB_TEST);

        service.createInvoiceItem(typedLab, Locale.FRENCH);

        verify(itemRepository).save(saved.capture());
        assertThat(saved.getValue().getPriceListItemId()).isNull();
        assertThat(saved.getValue().getCoverageCategory()).as("never claimed from the insurer").isNull();
        assertThat(saved.getValue().getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
    }

    /**
     * Review of #1338: on a draft dated before a tariff change, the grid price is the one in force on the invoice's
     * date (3 000 until 19/11, 3 500 from 20/11): the picker reads it, and the create checks against it.
     */
    @Test
    void aBackdatedDraftTakesTheGridPriceOfItsOwnDate_D3980() {
        var widal = widal();
        java.time.LocalDate invoiceDay = java.time.LocalDate.of(2026, 11, 10);
        java.time.LocalDate today = java.time.LocalDate.of(2026, 11, 25);
        UUID oldVersion = UUID.randomUUID();
        var before = new com.example.hms.service.billing.TariffResolver.Tariff(widal.getId(), oldVersion,
            widal.getLabel(), new BigDecimal("3000"));
        var after = new com.example.hms.service.billing.TariffResolver.Tariff(widal.getId(), UUID.randomUUID(),
            widal.getLabel(), new BigDecimal("3500"));
        when(priceItems.findActiveByIdForCharge(widal.getId(), HOSPITAL_ID)).thenReturn(Optional.of(widal));
        when(priceItems.findByIdAndHospitalId(widal.getId(), HOSPITAL_ID)).thenReturn(Optional.of(widal));
        when(tariffs.resolveItem(HOSPITAL_ID, widal.getId(), invoiceDay)).thenReturn(Optional.of(before));
        when(tariffs.resolveItem(HOSPITAL_ID, widal.getId(), today)).thenReturn(Optional.of(after));
        when(tariffs.peekItem(HOSPITAL_ID, widal.getId(), invoiceDay)).thenReturn(Optional.of(before));
        when(tariffs.peekItem(HOSPITAL_ID, widal.getId(), today)).thenReturn(Optional.of(after));
        when(tariffs.today()).thenReturn(today);

        InvoiceItemRequestDTO atTodaysPrice = typed(widal.getId(), "3500");
        invoice.setInvoiceDate(invoiceDay);
        // The picker reads the price of the invoice's own date, not today's.
        var grid = service.gridPrice(invoice.getId(), widal.getId());
        assertThat(grid.serviceDate()).isEqualTo(invoiceDay);
        assertThat(grid.unitPrice()).isEqualByComparingTo("3000");

        // Today's price on that draft is an override (a reason is asked); the date's price is the grid's.
        assertThatThrownBy(() -> service.createInvoiceItem(atTodaysPrice, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.overrideReasonRequired");
        InvoiceItemRequestDTO atItsDatesPrice = typed(widal.getId(), "3000");
        invoice.setInvoiceDate(invoiceDay);
        org.mockito.ArgumentCaptor<InvoiceItem> saved = org.mockito.ArgumentCaptor.forClass(InvoiceItem.class);
        service.createInvoiceItem(atItsDatesPrice, Locale.FRENCH);
        verify(itemRepository).save(saved.capture());
        assertThat(saved.getValue().getPriceSource()).isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.TARIFF);
        assertThat(saved.getValue().getPriceListPriceId()).isEqualTo(oldVersion);
    }

    @Test
    void theGridPriceOfAnotherHospitalsActIsRefused_D3980() {
        UUID elsewhere = UUID.randomUUID();
        service.setPriceList(priceItems, tariffs);
        when(priceItems.findByIdAndHospitalId(elsewhere, HOSPITAL_ID)).thenReturn(Optional.empty());
        UUID invoiceId = invoice.getId();
        assertThatThrownBy(() -> service.gridPrice(invoiceId, elsewhere))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.priceListItemUnknown");
    }

    /** A line the server posted from an act, or one typed before V744 that nothing marks: neither says who added it. */
    private InvoiceItem unmarkedLine() {
        InvoiceItem posted = InvoiceItem.builder().itemDescription("Consultation générale").quantity(1)
            .unitPrice(new BigDecimal("2000")).totalPrice(new BigDecimal("2000")).itemCategory(ItemCategory.SERVICE)
            .priceListItemId(UUID.randomUUID()).priceListPriceId(UUID.randomUUID())
            .priceSource(com.example.hms.enums.InvoiceLinePriceSource.TARIFF).build();
        posted.setId(UUID.randomUUID());
        posted.setBillingInvoice(invoice);
        when(itemRepository.findById(posted.getId())).thenReturn(Optional.of(posted));
        return posted;
    }

    private InvoiceItemRequestDTO quantityOf(int quantity, String reason) {
        InvoiceItemRequestDTO edit = typed(null, "2000");
        edit.setItemDescription("Consultation générale");
        edit.setItemCategory(ItemCategory.SERVICE);
        edit.setQuantity(quantity);
        edit.setOverrideReason(reason);
        return edit;
    }

    /** RT-H: the quantity of a line an act generated is what was done; like its price, it changes with a reason. */
    @Test
    void theQuantityOfALineNobodyTypedChangesWithAReason() {
        InvoiceItem posted = unmarkedLine();
        UUID id = posted.getId();
        InvoiceItemRequestDTO silent = quantityOf(2, " ");
        assertThatThrownBy(() -> service.updateInvoiceItem(id, silent, Locale.FRENCH))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "billing.item.quantityReasonRequired");
        assertThat(posted.getQuantity()).isEqualTo(1);
        verify(itemRepository, never()).save(any(InvoiceItem.class));

        service.updateInvoiceItem(id, quantityOf(2, "Fait deux fois"), Locale.FRENCH);

        assertThat(posted.getQuantity()).isEqualTo(2);
        assertThat(posted.getQuantityReason()).isEqualTo("Fait deux fois");
        assertThat(posted.getOverrideReason()).as("its price has no reason to give").isNull();
        assertThat(posted.getPriceSource()).as("its price is still the grid's")
            .isEqualTo(com.example.hms.enums.InvoiceLinePriceSource.TARIFF);
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> written =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit).logEvent(written.capture());
        assertThat(written.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.INVOICE_LINE_PRICED_MANUALLY);
        assertThat(String.valueOf(written.getValue().getDetails())).contains("quantityBefore", "quantityAfter",
            "Fait deux fois");
    }

    @Test
    void aLineKeepsItsOwnReasonBesideTheLatestOfItsQuantity() {
        InvoiceItem posted = unmarkedLine();
        posted.setOverrideReason("Oublié à la sortie");
        service.updateInvoiceItem(posted.getId(), quantityOf(2, "Fait deux fois"), Locale.FRENCH);
        service.updateInvoiceItem(posted.getId(), quantityOf(3, "Et une troisième"), Locale.FRENCH);
        assertThat(posted.getOverrideReason()).isEqualTo("Oublié à la sortie");
        assertThat(posted.getQuantityReason()).isEqualTo("Et une troisième");
        com.example.hms.payload.dto.InvoiceItemResponseDTO shown = new com.example.hms.mapper.InvoiceItemMapper()
            .toInvoiceItemResponseDTO(posted);
        assertThat(shown.getQuantityReason()).isEqualTo("Et une troisième");
        assertThat(com.example.hms.mapper.InvoiceItemMapper.forPatient(shown).getQuantityReason())
            .as("the cashier's words are not the patient's to read").isNull();
    }

    /** Review of #1815: the day report reads the line's reason as why its PRICE is what it is. */
    @Test
    void aQuantityReasonNeverReplacesOrPosesAsAPriceReason() {
        InvoiceItem overridden = unmarkedLine();
        overridden.setPriceSource(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
        overridden.setTariffUnitPrice(new BigDecimal("3000"));
        overridden.setOverrideReason("Tarif social");
        service.updateInvoiceItem(overridden.getId(), quantityOf(2, "Fait deux fois"), Locale.FRENCH);
        assertThat(overridden.getQuantity()).isEqualTo(2);
        assertThat(overridden.getOverrideReason()).isEqualTo("Tarif social");

        InvoiceItem noGridPrice = unmarkedLine();
        noGridPrice.setPriceSource(com.example.hms.enums.InvoiceLinePriceSource.MANUAL);
        noGridPrice.setPriceListItemId(null);
        noGridPrice.setPriceListPriceId(null);
        service.updateInvoiceItem(noGridPrice.getId(), quantityOf(2, "Fait deux fois"), Locale.FRENCH);
        assertThat(noGridPrice.getOverrideReason()).as("not on the day report as priced by hand").isNull();

        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> written =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(audit, org.mockito.Mockito.times(2)).logEvent(written.capture());
        assertThat(written.getAllValues()).allSatisfy(row -> {
            assertThat(row.getEventDescription()).endsWith("quantity changed by hand");
            assertThat(String.valueOf(row.getDetails())).contains("Fait deux fois", "quantityBefore");
        });
    }

    @Test
    void theSameQuantityAsksNoReason() {
        InvoiceItem posted = unmarkedLine();
        service.updateInvoiceItem(posted.getId(), quantityOf(1, null), Locale.FRENCH);
        assertThat(posted.getOverrideReason()).isNull();
    }

    /** RT-H: a line changed since this screen read it is neither edited nor removed; the invoice's own state guards an addition. */
    @Test
    void aWriteFromAnOlderScreenIsRefused() {
        InvoiceItem posted = unmarkedLine();
        UUID id = posted.getId();
        String shown = com.example.hms.service.billing.InvoiceState.of(posted);
        String invoiceShown = com.example.hms.service.billing.InvoiceState.ofDraft(invoice, null);
        posted.setQuantity(3);
        invoice.setTotalAmount(new BigDecimal("6000"));
        InvoiceItemRequestDTO edit = quantityOf(3, null);
        edit.setSeenState(shown);
        InvoiceItemRequestDTO addition = line();
        addition.setSeenState(invoiceShown);
        for (org.assertj.core.api.ThrowableAssert.ThrowingCallable write : java.util.List
                .<org.assertj.core.api.ThrowableAssert.ThrowingCallable>of(
                    () -> service.updateInvoiceItem(id, edit, Locale.FRENCH),
                    () -> service.deleteInvoiceItem(id, "Erreur", shown, Locale.FRENCH),
                    () -> service.createInvoiceItem(addition, Locale.FRENCH))) {
            assertThatThrownBy(write).isInstanceOf(com.example.hms.exception.ConflictException.class);
        }
        verify(itemRepository, never()).save(any(InvoiceItem.class));
        verify(itemRepository, never()).delete(any(InvoiceItem.class));

        edit.setSeenState(com.example.hms.service.billing.InvoiceState.of(posted));
        service.updateInvoiceItem(id, edit, Locale.FRENCH);
        verify(itemRepository).save(posted);
    }
}
