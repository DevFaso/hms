package com.example.hms.service.billing;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.ProcedureOrderStatus;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.InvoiceItemMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.InvoiceLineRemoval;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.InvoiceItemResponseDTO;
import com.example.hms.payload.dto.billing.CancelledOrderRemovalDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.ImagingOrderRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.InvoiceLineRemovalRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.ProcedureOrderRepository;
import com.example.hms.repository.TransfusionRequestRepository;
import com.example.hms.security.CallerIdentity;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.InvoiceBalance;
import com.example.hms.utility.RoleValidator;
import com.example.hms.utility.TransactionCallbacks;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * QA R116-P2-01: an order cancelled after checkout stayed on its invoice. A reflex lab order was billed on the visit's
 * draft invoice at checkout; the doctor then cancelled it before any sample was taken, and the line stayed on the
 * draft with nothing to tell the cashier: issuing it would have charged the patient for a test never done.
 *
 * <p>Every kind of order whose lines carry their order ({@link InvoiceItem#getSourceOrderId()}) is handled the same
 * way when it is cancelled or voided, in the transaction of the cancellation ({@link #orderWithdrawn}):
 * <ul>
 *   <li>on a DRAFT invoice holding no money, the line is taken off, the total is computed again, and the removal is
 *       kept ({@code invoice_line_removals}, naming the order) and audited: the cashier sees on the invoice which line
 *       left and why;</li>
 *   <li>on an invoice already issued (or a draft that already holds money, or a cancellation with no person behind
 *       it), nothing is rewritten: the line is stamped {@code sourceOrderCancelledAt}, audited, and listed for billing
 *       until a credit note names it, under the existing refund rules.</li>
 * </ul>
 * Issuing a draft is refused while it holds a line of a withdrawn order ({@link #requireNoWithdrawnOrderLines}): it
 * covers an order cancelled while its visit was being billed, and any cancellation path this class never heard of.
 *
 * <p>{@link #WITHDRAWN} says, for each {@link BillableOrderType} that can be withdrawn, when its order is; every other
 * type is in {@link #NEVER_WITHDRAWN} with the reason ({@code CancelledOrderBillingGuardTest}).
 */
@Slf4j
@Component
public class CancelledOrderBilling {

    /**
     * The removal's reason, kept in French (the day report shows a reason as written); the invoice shows its own label
     * from the order type.
     */
    static final String REMOVAL_REASON_KEY = "billing.line.removedOrderCancelled";
    static final String FIELD_STATUS = "status";
    static final String ISSUE_REFUSED_KEY = "billing.invoice.cancelledOrderLines";
    private static final String AUDIT_ENTITY = "INVOICE_ITEM";

    /** The statuses that withdraw an order of each kind: what the checkout's charge sources leave out. */
    static final Set<LabOrderStatus> LAB_WITHDRAWN = EnumSet.of(LabOrderStatus.CANCELLED, LabOrderStatus.ENTERED_IN_ERROR);
    static final Set<ImagingOrderStatus> IMAGING_WITHDRAWN = EnumSet.of(ImagingOrderStatus.CANCELLED);
    static final Set<ProcedureOrderStatus> PROCEDURE_WITHDRAWN = EnumSet.of(ProcedureOrderStatus.CANCELLED);
    static final Set<TransfusionRequestStatus> TRANSFUSION_WITHDRAWN = EnumSet.of(TransfusionRequestStatus.CANCELLED);

    /** Types whose lines never name a withdrawable order (by {@link BillableOrderType} name), each with why. */
    static final Map<String, String> NEVER_WITHDRAWN = Map.of(
        "CONSULTATION", "the services recorded on the visit; a line carries no order",
        "BED_DAYS", "the days of a stay; a line carries no order",
        "DELIVERY", "a recorded birth is never cancelled",
        "PHARMACY_DISPENSE", "paid at the pharmacy checkout, never an invoice line");

    private final InvoiceItemRepository itemRepository;
    private final BillingInvoiceRepository invoiceRepository;
    private final InvoiceLineRemovalRepository removalRepository;
    private final AuditEventLogService auditEventLogService;
    private final InvoiceItemMapper itemMapper;
    private final RoleValidator roleValidator;
    private final Clock clock;
    /** Whether an order of this kind is withdrawn now (read from the database, scalar or by id). */
    private final Map<BillableOrderType, Predicate<UUID>> withdrawn;

    @SuppressWarnings("java:S107") // one repository per kind of order, plus the billing collaborators
    public CancelledOrderBilling(InvoiceItemRepository itemRepository,
                                 BillingInvoiceRepository invoiceRepository,
                                 InvoiceLineRemovalRepository removalRepository,
                                 AuditEventLogService auditEventLogService,
                                 InvoiceItemMapper itemMapper,
                                 RoleValidator roleValidator,
                                 Clock clock,
                                 LabOrderRepository labOrderRepository,
                                 ImagingOrderRepository imagingOrderRepository,
                                 ProcedureOrderRepository procedureOrderRepository,
                                 TransfusionRequestRepository transfusionRequestRepository) {
        this.itemRepository = itemRepository;
        this.invoiceRepository = invoiceRepository;
        this.removalRepository = removalRepository;
        this.auditEventLogService = auditEventLogService;
        this.itemMapper = itemMapper;
        this.roleValidator = roleValidator;
        this.clock = clock;
        Map<BillableOrderType, Predicate<UUID>> probes = new EnumMap<>(BillableOrderType.class);
        probes.put(BillableOrderType.LAB_ORDER, id -> LAB_WITHDRAWN.contains(labOrderRepository.findStatusById(id)));
        probes.put(BillableOrderType.IMAGING_ORDER, id -> imagingOrderRepository.findById(id)
            .map(order -> IMAGING_WITHDRAWN.contains(order.getStatus())).orElse(false));
        probes.put(BillableOrderType.PROCEDURE_ORDER, id -> procedureOrderRepository.findById(id)
            .map(order -> PROCEDURE_WITHDRAWN.contains(order.getStatus())).orElse(false));
        probes.put(BillableOrderType.TRANSFUSION, id -> transfusionRequestRepository.findById(id)
            .map(request -> TRANSFUSION_WITHDRAWN.contains(request.getStatus())).orElse(false));
        this.withdrawn = probes;
    }

    /** The types this class knows how to probe (the guard checks they and {@link #NEVER_WITHDRAWN} cover the registry). */
    public Set<BillableOrderType> withdrawableTypes() {
        return EnumSet.copyOf(withdrawn.keySet());
    }

    /**
     * The order {@code orderId} of kind {@code type}, ordered at {@code hospitalId}, was just cancelled or voided: its
     * lines on that hospital's invoices not cancelled are taken off a draft or stamped on an issued invoice. Runs in
     * the caller's transaction, so the cancellation and the invoice change commit together. Returns how many lines
     * were touched (0 when the order was not billed yet: the checkout then leaves it out).
     */
    public int orderWithdrawn(BillableOrderType type, UUID orderId, UUID hospitalId) {
        if (type == null || orderId == null || hospitalId == null) {
            return 0;
        }
        List<UUID> lineIds = itemRepository.findLiveLineIdsOfOrder(type.name(), orderId, hospitalId);
        if (lineIds == null || lineIds.isEmpty()) {
            return 0;
        }
        UUID actorId = CallerIdentity.currentUserId();
        LocalDateTime now = LocalDateTime.now(clock);
        Map<UUID, BillingInvoice> locked = lockInvoicesOf(lineIds, hospitalId);
        Map<UUID, BillingInvoice> recompute = new LinkedHashMap<>();
        int touched = 0;
        for (UUID lineId : lineIds) {
            // Read once its invoice is locked: a cashier may have taken it off meanwhile.
            InvoiceItem line = itemRepository.findById(lineId).orElse(null);
            BillingInvoice invoice = line == null || line.getBillingInvoice() == null ? null
                : locked.get(line.getBillingInvoice().getId());
            if (invoice == null || invoice.getStatus() == InvoiceStatus.CANCELLED) {
                continue;
            }
            if (removable(invoice) && actorId != null) {
                removeFromDraft(line, invoice, type, orderId, actorId, now);
                recompute.put(invoice.getId(), invoice);
            } else if (line.getSourceOrderCancelledAt() == null) {
                line.setSourceOrderCancelledAt(now);
                itemRepository.save(line);
                audit(AuditEventType.INVOICE_LINE_ORDER_CANCELLED, actorId, hospitalId, line.getId(),
                    "Line " + line.getId() + " of invoice " + invoice.getId() + " flagged: its order was cancelled",
                    type, orderId);
            }
            touched++;
        }
        for (BillingInvoice invoice : recompute.values()) {
            BigDecimal sum = invoiceRepository.sumItemsByInvoiceId(invoice.getId());
            invoice.setTotalAmount(sum != null ? sum : BigDecimal.ZERO);
            invoiceRepository.save(invoice);
        }
        log.info("{} {} withdrawn at hospital {}: {} invoice line(s) settled", type, orderId, hospitalId, touched);
        return touched;
    }

    /**
     * Review of #1815: the invoices of these lines at this hospital, locked before anything on them is read, each once
     * and in id order. Written from what was read before, a draft issued at the same moment went back to DRAFT, with no
     * insurer share and the total of the line taken off.
     */
    private Map<UUID, BillingInvoice> lockInvoicesOf(List<UUID> lineIds, UUID hospitalId) {
        Map<UUID, BillingInvoice> locked = new LinkedHashMap<>();
        lineIds.stream().map(itemRepository::findInvoiceIdOf).flatMap(java.util.Optional::stream).distinct()
            .sorted(java.util.Comparator.comparing(UUID::toString))
            .forEach(id -> invoiceRepository.findLockedAtHospital(id, hospitalId).ifPresent(invoice -> {
                if (entityManager != null) {
                    // The caller may have read it before the wait: the locking query hands that instance back as it was.
                    entityManager.refresh(invoice);
                }
                locked.put(id, invoice);
            }));
        return locked;
    }

    /** Null only in a hand-built unit test. */
    private jakarta.persistence.EntityManager entityManager;

    @jakarta.persistence.PersistenceContext
    void setEntityManager(jakarta.persistence.EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    /** The removal's reason as kept: the French copy of {@link #REMOVAL_REASON_KEY}. */
    static String removalReason() {
        return com.example.hms.utility.MessageUtil.resolve(java.util.Locale.FRENCH, REMOVAL_REASON_KEY);
    }

    /** A draft that holds no money: its line can simply go. One holding money is flagged, never rewritten here. */
    private static boolean removable(BillingInvoice invoice) {
        return invoice.getStatus() == InvoiceStatus.DRAFT && InvoiceBalance.keptOf(invoice).signum() == 0;
    }

    private void removeFromDraft(InvoiceItem line, BillingInvoice invoice, BillableOrderType type, UUID orderId,
                                 UUID actorId, LocalDateTime now) {
        removalRepository.save(InvoiceLineRemoval.builder()
            .hospitalId(invoice.getHospital().getId())
            .invoiceId(invoice.getId())
            .invoiceNumber(invoice.getInvoiceNumber())
            .itemDescription(line.getItemDescription())
            .textCode(line.getTextCode())
            .textArgs(line.getTextArgs())
            .quantity(line.getQuantity())
            .unitPrice(line.getUnitPrice() != null ? line.getUnitPrice() : BigDecimal.ZERO)
            .tariffUnitPrice(InvoiceItemMapper.tariffUnitPriceOf(line))
            .reason(removalReason())
            .removedBy(actorId)
            .removedAt(now)
            .sourceOrderType(type.name())
            .sourceOrderId(orderId)
            .build());
        UUID lineId = line.getId();
        if (invoice.getInvoiceItems() != null) {
            invoice.getInvoiceItems().remove(line);
        }
        itemRepository.delete(line);
        audit(AuditEventType.INVOICE_LINE_DELETED, actorId, invoice.getHospital().getId(), lineId,
            "Draft line " + lineId + " of invoice " + invoice.getId() + " deleted", type, orderId);
    }

    /**
     * Issuing a draft that still bills a withdrawn order is refused, naming the lines: the cashier takes them off
     * (with the reason) before issuing. The order is read again, so a cancellation that landed while the visit was
     * being billed is seen too.
     */
    public void requireNoWithdrawnOrderLines(BillingInvoice invoice) {
        if (invoice == null || invoice.getId() == null) {
            return;
        }
        List<InvoiceItem> lines = itemRepository.findByBillingInvoiceId(invoice.getId());
        if (lines == null || lines.isEmpty()) {
            return;
        }
        List<String> names = new ArrayList<>();
        for (InvoiceItem line : lines) {
            if (billsWithdrawnOrder(line)) {
                names.add(BillingTextRenderer.render(line.getTextCode(), line.getTextArgs(), line.getItemDescription()));
            }
        }
        if (!names.isEmpty()) {
            throw new FieldBusinessException(FIELD_STATUS, ISSUE_REFUSED_KEY, String.join(", ", names));
        }
    }

    private boolean billsWithdrawnOrder(InvoiceItem line) {
        if (line.getSourceOrderCancelledAt() != null) {
            return true;
        }
        if (line.getSourceOrderType() == null || line.getSourceOrderId() == null) {
            return false;
        }
        BillableOrderType type;
        try {
            type = BillableOrderType.valueOf(line.getSourceOrderType());
        } catch (IllegalArgumentException ex) {
            return false;
        }
        Predicate<UUID> probe = withdrawn.get(type);
        return probe != null && probe.test(line.getSourceOrderId());
    }

    /** The lines one invoice of the caller's hospital lost because their order was cancelled. */
    @Transactional(readOnly = true)
    public List<CancelledOrderRemovalDTO> removalsOf(UUID invoiceId) {
        BillingInvoice invoice = invoiceInScope(invoiceId);
        List<CancelledOrderRemovalDTO> rows = new ArrayList<>();
        for (InvoiceLineRemoval row : removalRepository
                .findByInvoiceIdAndHospitalIdAndSourceOrderIdIsNotNullOrderByRemovedAtAsc(invoice.getId(),
                    invoice.getHospital().getId())) {
            rows.add(CancelledOrderRemovalDTO.builder()
                .id(row.getId())
                .line(BillingTextRenderer.render(row.getTextCode(), row.getTextArgs(), row.getItemDescription()))
                .quantity(row.getQuantity() != null ? row.getQuantity() : 1)
                .unitPrice(row.getUnitPrice())
                .removedAt(row.getRemovedAt())
                .cancelledOrderType(row.getSourceOrderType())
                .build());
        }
        return rows;
    }

    /** The caller's hospital's issued lines of cancelled orders still waiting for a credit note. */
    @Transactional(readOnly = true)
    public List<InvoiceItemResponseDTO> linesToCredit() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            return List.of();
        }
        return itemRepository.findCancelledOrderLinesToCredit(hospitalId).stream()
            .map(itemMapper::toInvoiceItemResponseDTO)
            .toList();
    }

    private BillingInvoice invoiceInScope(UUID invoiceId) {
        BillingInvoice invoice = invoiceRepository.findById(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException("billinginvoice.notfound", invoiceId));
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (invoice.getHospital() == null
                || (activeHospitalId != null && !activeHospitalId.equals(invoice.getHospital().getId()))) {
            throw new ResourceNotFoundException("billinginvoice.notfound", invoiceId);
        }
        return invoice;
    }

    /** One audit row after commit; ids only in the description, the order in the details. */
    private void audit(AuditEventType type, UUID actorId, UUID hospitalId, UUID lineId, String description,
                       BillableOrderType orderType, UUID orderId) {
        String resource = Objects.toString(lineId, null);
        Map<String, String> details = Map.of("reasonCode", REMOVAL_REASON_KEY, "orderType", orderType.name(),
            "orderId", String.valueOf(orderId));
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .eventType(type)
                    .status(AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(hospitalId)
                    .eventDescription(description)
                    .entityType(AUDIT_ENTITY)
                    .resourceId(resource)
                    .details(details)
                    .build());
            } catch (RuntimeException ex) {
                log.warn("Cancelled-order line audit {} not written for line {}: {}", type, resource,
                    ex.getClass().getSimpleName());
            }
        });
    }
}
