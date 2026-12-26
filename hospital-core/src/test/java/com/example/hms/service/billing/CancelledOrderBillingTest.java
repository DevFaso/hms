package com.example.hms.service.billing;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.InvoiceItemMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Hospital;
import com.example.hms.model.ImagingOrder;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.InvoiceLineRemoval;
import com.example.hms.model.ProcedureOrder;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.InvoiceLineRemovalRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.TransfusionRequestRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA R116-P2-01: a cancelled order leaves its draft invoice (the removal kept, naming the order, and the total
 * computed again) and is flagged, never rewritten, on an issued one; issuing a draft that still bills a withdrawn
 * order is refused. Every withdrawable kind of order behaves the same.
 */
class CancelledOrderBillingTest {

    private final InvoiceItemRepository items = mock(InvoiceItemRepository.class);
    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final InvoiceLineRemovalRepository removals = mock(InvoiceLineRemovalRepository.class);
    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final RoleValidator roleValidator = mock(RoleValidator.class);
    private final LabOrderRepository labOrders = mock(LabOrderRepository.class);
    private final ImagingOrderRepository imagingOrders = mock(ImagingOrderRepository.class);
    private final ProcedureOrderRepository procedureOrders = mock(ProcedureOrderRepository.class);
    private final TransfusionRequestRepository transfusions = mock(TransfusionRequestRepository.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-22T10:00:00Z"), ZoneId.of("UTC"));

    private final CancelledOrderBilling billing = new CancelledOrderBilling(items, invoices, removals, audit,
        new InvoiceItemMapper(), roleValidator, clock, labOrders, imagingOrders, procedureOrders, transfusions);

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        hospital = new Hospital();
        hospital.setId(hospitalId);
        User actor = new User();
        actor.setId(actorId);
        SecurityContextHolder.getContext().setAuthentication(
            new UsernamePasswordAuthenticationToken(actor, null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private BillingInvoice invoice(InvoiceStatus status, String paid) {
        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setHospital(hospital);
        invoice.setStatus(status);
        invoice.setInvoiceNumber("TNM-2026-000038");
        invoice.setTotalAmount(new BigDecimal("3850.00"));
        invoice.setAmountPaid(new BigDecimal(paid));
        invoice.setInvoiceItems(new HashSet<>());
        return invoice;
    }

    private InvoiceItem line(BillingInvoice invoice, BillableOrderType type) {
        InvoiceItem line = InvoiceItem.builder()
            .billingInvoice(invoice)
            .itemDescription("Glycémie à jeun")
            .quantity(1)
            .unitPrice(new BigDecimal("3850.00"))
            .totalPrice(new BigDecimal("3850.00"))
            .sourceOrderType(type.name())
            .sourceOrderId(orderId)
            .build();
        line.setId(UUID.randomUUID());
        invoice.getInvoiceItems().add(line);
        when(items.findLiveLineIdsOfOrder(type.name(), orderId, hospitalId)).thenReturn(List.of(line.getId()));
        when(items.findById(line.getId())).thenReturn(Optional.of(line));
        when(items.findInvoiceIdOf(line.getId())).thenReturn(Optional.of(invoice.getId()));
        // As the query does: another hospital's invoice is not found.
        when(invoices.findLockedAtHospital(invoice.getId(), hospitalId)).thenAnswer(asked -> Optional.of(invoice)
            .filter(found -> found.getHospital() != null && hospitalId.equals(found.getHospital().getId())));
        return line;
    }

    /** Review of #1829: PostgreSQL's order, which puts the ids from 8 to f last; UUID.compareTo puts them first. */
    @org.junit.jupiter.api.Test
    void theInvoicesAreLockedInTheDatabasesOrder() {
        BillingInvoice last = invoice(InvoiceStatus.DRAFT, "0");
        last.setId(UUID.fromString("90000000-0000-0000-0000-000000000000"));
        BillingInvoice first = invoice(InvoiceStatus.DRAFT, "0");
        first.setId(UUID.fromString("00000000-0000-0000-0000-000000000001"));
        UUID onLast = line(last, BillableOrderType.LAB_ORDER).getId();
        UUID onFirst = line(first, BillableOrderType.LAB_ORDER).getId();
        when(items.findLiveLineIdsOfOrder(BillableOrderType.LAB_ORDER.name(), orderId, hospitalId))
            .thenReturn(List.of(onLast, onFirst));
        when(invoices.sumItemsByInvoiceId(any())).thenReturn(BigDecimal.ZERO);

        billing.orderWithdrawn(BillableOrderType.LAB_ORDER, orderId, hospitalId);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(invoices);
        order.verify(invoices).findLockedAtHospital(first.getId(), hospitalId);
        order.verify(invoices).findLockedAtHospital(last.getId(), hospitalId);
    }

    @ParameterizedTest
    @EnumSource(value = BillableOrderType.class, names = {"LAB_ORDER", "IMAGING_ORDER", "PROCEDURE_ORDER", "TRANSFUSION"})
    void aDraftLineOfACancelledOrderIsTakenOffKeptAndTheTotalComputedAgain(BillableOrderType type) {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        InvoiceItem line = line(draft, type);
        when(invoices.sumItemsByInvoiceId(draft.getId())).thenReturn(BigDecimal.ZERO);

        int touched = billing.orderWithdrawn(type, orderId, hospitalId);

        assertThat(touched).isEqualTo(1);
        verify(items).delete(line);
        assertThat(draft.getInvoiceItems()).doesNotContain(line);
        assertThat(draft.getTotalAmount()).isEqualByComparingTo("0");
        verify(invoices).save(draft);
        ArgumentCaptor<InvoiceLineRemoval> kept = ArgumentCaptor.forClass(InvoiceLineRemoval.class);
        verify(removals).save(kept.capture());
        assertThat(kept.getValue().getSourceOrderType()).isEqualTo(type.name());
        assertThat(kept.getValue().getSourceOrderId()).isEqualTo(orderId);
        assertThat(kept.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(kept.getValue().getInvoiceId()).isEqualTo(draft.getId());
        assertThat(kept.getValue().getRemovedBy()).isEqualTo(actorId);
        assertThat(kept.getValue().getUnitPrice()).isEqualByComparingTo("3850");
        assertThat(kept.getValue().getReason()).isEqualTo(CancelledOrderBilling.removalReason()).isNotBlank();
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(AuditEventType.INVOICE_LINE_DELETED);
        assertThat(row.getValue().getUserId()).isEqualTo(actorId);
        assertThat(line.getSourceOrderCancelledAt()).isNull();
    }

    @ParameterizedTest
    @EnumSource(value = InvoiceStatus.class, names = {"SENT", "PARTIALLY_PAID", "PAID"})
    void anIssuedLineIsFlaggedNeverRewritten(InvoiceStatus status) {
        BillingInvoice issued = invoice(status, status == InvoiceStatus.SENT ? "0" : "1000");
        InvoiceItem line = line(issued, BillableOrderType.LAB_ORDER);

        billing.orderWithdrawn(BillableOrderType.LAB_ORDER, orderId, hospitalId);

        verify(items, never()).delete(any());
        verify(removals, never()).save(any());
        verify(invoices, never()).save(any());
        assertThat(issued.getInvoiceItems()).contains(line);
        assertThat(issued.getTotalAmount()).isEqualByComparingTo("3850");
        assertThat(line.getUnitPrice()).isEqualByComparingTo("3850");
        assertThat(line.getSourceOrderCancelledAt()).isEqualTo(java.time.LocalDateTime.now(clock));
        verify(items).save(line);
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(AuditEventType.INVOICE_LINE_ORDER_CANCELLED);
    }

    @Test
    void aDraftAlreadyHoldingMoneyIsFlaggedNotRewritten() {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "500");
        InvoiceItem line = line(draft, BillableOrderType.IMAGING_ORDER);

        billing.orderWithdrawn(BillableOrderType.IMAGING_ORDER, orderId, hospitalId);

        verify(items, never()).delete(any());
        assertThat(line.getSourceOrderCancelledAt()).isNotNull();
    }

    @Test
    void aCancellationWithNoPersonBehindItFlagsTheDraftLine() {
        SecurityContextHolder.clearContext();
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        InvoiceItem line = line(draft, BillableOrderType.TRANSFUSION);

        billing.orderWithdrawn(BillableOrderType.TRANSFUSION, orderId, hospitalId);

        verify(items, never()).delete(any());
        assertThat(line.getSourceOrderCancelledAt()).isNotNull();
    }

    @Test
    void aLineOfAnotherHospitalIsNeverTouched() {
        BillingInvoice elsewhere = invoice(InvoiceStatus.DRAFT, "0");
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        elsewhere.setHospital(other);
        InvoiceItem line = line(elsewhere, BillableOrderType.LAB_ORDER);

        assertThat(billing.orderWithdrawn(BillableOrderType.LAB_ORDER, orderId, hospitalId)).isZero();

        verify(items, never()).delete(any());
        verify(items, never()).save(any());
        assertThat(line.getSourceOrderCancelledAt()).isNull();
    }

    @Test
    void anOrderNotBilledYetTouchesNothing() {
        when(items.findLiveLineIdsOfOrder("LAB_ORDER", orderId, hospitalId)).thenReturn(List.of());

        assertThat(billing.orderWithdrawn(BillableOrderType.LAB_ORDER, orderId, hospitalId)).isZero();

        verify(items, never()).findById(any());
    }

    // ---------------------------------------------------------------- issuing a draft

    @ParameterizedTest
    @EnumSource(value = BillableOrderType.class, names = {"LAB_ORDER", "IMAGING_ORDER", "PROCEDURE_ORDER", "TRANSFUSION"})
    void issuingADraftThatStillBillsAWithdrawnOrderIsRefused(BillableOrderType type) {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        InvoiceItem line = line(draft, type);
        when(items.findByBillingInvoiceId(draft.getId())).thenReturn(List.of(line));
        orderIs(type, true);

        assertThatThrownBy(() -> billing.requireNoWithdrawnOrderLines(draft))
            .isInstanceOf(FieldBusinessException.class)
            .extracting(ex -> ((FieldBusinessException) ex).getMessageKey())
            .isEqualTo(CancelledOrderBilling.ISSUE_REFUSED_KEY);
    }

    @ParameterizedTest
    @EnumSource(value = BillableOrderType.class, names = {"LAB_ORDER", "IMAGING_ORDER", "PROCEDURE_ORDER", "TRANSFUSION"})
    void aDraftWhoseOrdersStandIsIssued(BillableOrderType type) {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        InvoiceItem line = line(draft, type);
        when(items.findByBillingInvoiceId(draft.getId())).thenReturn(List.of(line));
        orderIs(type, false);

        assertThatCode(() -> billing.requireNoWithdrawnOrderLines(draft)).doesNotThrowAnyException();
    }

    @Test
    void aFlaggedDraftLineIsNeverIssued() {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        InvoiceItem line = line(draft, BillableOrderType.DELIVERY);
        line.setSourceOrderCancelledAt(java.time.LocalDateTime.now(clock));
        when(items.findByBillingInvoiceId(draft.getId())).thenReturn(List.of(line));

        assertThatThrownBy(() -> billing.requireNoWithdrawnOrderLines(draft))
            .isInstanceOf(FieldBusinessException.class);
    }

    private void orderIs(BillableOrderType type, boolean withdrawn) {
        switch (type) {
            case LAB_ORDER -> when(labOrders.findStatusById(orderId))
                .thenReturn(withdrawn ? LabOrderStatus.CANCELLED : LabOrderStatus.PENDING);
            case IMAGING_ORDER -> {
                ImagingOrder order = new ImagingOrder();
                order.setStatus(withdrawn ? ImagingOrderStatus.CANCELLED : ImagingOrderStatus.SCHEDULED);
                when(imagingOrders.findById(orderId)).thenReturn(Optional.of(order));
            }
            case PROCEDURE_ORDER -> {
                ProcedureOrder order = new ProcedureOrder();
                order.setStatus(withdrawn ? ProcedureOrderStatus.CANCELLED : ProcedureOrderStatus.ORDERED);
                when(procedureOrders.findById(orderId)).thenReturn(Optional.of(order));
            }
            case TRANSFUSION -> {
                TransfusionRequest request = new TransfusionRequest();
                request.setStatus(withdrawn ? TransfusionRequestStatus.CANCELLED : TransfusionRequestStatus.ISSUED);
                when(transfusions.findById(orderId)).thenReturn(Optional.of(request));
            }
            default -> throw new IllegalArgumentException(type.name());
        }
    }

    @Test
    void aVoidedLabOrderIsWithdrawnToo() {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        InvoiceItem line = line(draft, BillableOrderType.LAB_ORDER);
        when(items.findByBillingInvoiceId(draft.getId())).thenReturn(List.of(line));
        when(labOrders.findStatusById(orderId)).thenReturn(LabOrderStatus.ENTERED_IN_ERROR);

        assertThatThrownBy(() -> billing.requireNoWithdrawnOrderLines(draft))
            .isInstanceOf(FieldBusinessException.class);
    }

    // ---------------------------------------------------------------- reads

    @Test
    void anotherHospitalsInvoiceRemovalsAnswerAsNotFound() {
        BillingInvoice elsewhere = invoice(InvoiceStatus.DRAFT, "0");
        when(invoices.findById(elsewhere.getId())).thenReturn(Optional.of(elsewhere));
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> billing.removalsOf(elsewhere.getId())).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void theRemovalsNameTheCancelledOrderKind() {
        BillingInvoice draft = invoice(InvoiceStatus.DRAFT, "0");
        when(invoices.findById(draft.getId())).thenReturn(Optional.of(draft));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(removals.findByInvoiceIdAndHospitalIdAndSourceOrderIdIsNotNullOrderByRemovedAtAsc(draft.getId(), hospitalId))
            .thenReturn(List.of(InvoiceLineRemoval.builder().itemDescription("Glycémie à jeun").quantity(1)
                .unitPrice(new BigDecimal("3850")).reason("x")
                .sourceOrderType("LAB_ORDER").sourceOrderId(orderId).build()));

        assertThat(billing.removalsOf(draft.getId())).singleElement()
            .satisfies(row -> {
                assertThat(row.getCancelledOrderType()).isEqualTo("LAB_ORDER");
                assertThat(row.getLine()).isEqualTo("Glycémie à jeun");
            });
    }

    @Test
    void theCreditListIsReadAtTheCallersHospitalOnly() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
        assertThat(billing.linesToCredit()).isEmpty();
        verify(items, never()).findCancelledOrderLinesToCredit(any());
    }
}
