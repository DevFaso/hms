package com.example.hms.service.billing;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.OrderChargeSetAsideReason;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.OrderChargeSetAside;
import com.example.hms.model.Patient;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.UnbilledOrderDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.OrderChargeSetAsideRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InvoiceNumberAllocator;
import com.example.hms.utility.MessageUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * QA r115: bills an order no checkout bills. An act or a transfusion was charged by its visit only; one placed without
 * a visit, or after its visit was closed, was carried out and never reached an invoice.
 *
 * <p>An order of an open visit, and one its visit's checkout already covered, are left to the visit invoice. Any other
 * order carried out gets one line on a DRAFT invoice for the cashier to check, price where needed and issue: the
 * visit's own draft when that can still take a line ({@link EpisodeInvoice}), else the patient's draft of the day for
 * orders without a visit, so an afternoon of acts is one invoice.
 *
 * <p>Never twice: the patient's registration is locked first, the units already on a live line naming the order are
 * subtracted, and an order the cashier set aside is left alone. What cannot be billed on its own (nobody at the
 * hospital can own the line, an order with no charge event) stays on the cashier's list ({@link #unbilled}).
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OrderChargeService {

    static final String DRAFT_NOTE_CODE = "billing.orderCharge.draftNote";
    private static final String NOT_FOUND = "billing.orderCharge.notFound";
    private static final List<String> FALLBACK_OWNER_ROLES = List.of("ROLE_BILLING_SPECIALIST", "ROLE_HOSPITAL_ADMIN");

    private final List<OrderChargeSource> sources;
    private final BillingInvoiceRepository invoiceRepository;
    private final InvoiceItemRepository itemRepository;
    private final OrderChargeSetAsideRepository setAsideRepository;
    private final EncounterRepository encounterRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final TreatmentRepository treatmentRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final InvoiceNumberAllocator invoiceNumberAllocator;
    private final TariffResolver tariffResolver;
    private final EpisodeInvoice episodeInvoice;

    /** How many of the hospital's orders carried out no invoice names, by kind; a kind with none is left out. */
    @Transactional(readOnly = true)
    public Map<BillableOrderType, Long> unbilledCounts(UUID hospitalId) {
        Map<BillableOrderType, Long> counts = new EnumMap<>(BillableOrderType.class);
        for (OrderChargeSource source : sources) {
            long count = source.unbilled(hospitalId, PageRequest.of(0, 1)).getTotalElements();
            if (count > 0) {
                counts.put(source.type(), count);
            }
        }
        return counts;
    }

    /** One kind of these orders, a page at a time, the latest first, in the reader's language. */
    @Transactional(readOnly = true)
    public Page<UnbilledOrderDTO> unbilled(BillableOrderType type, UUID hospitalId, Pageable page) {
        return sourceOf(type).map(source -> source.unbilled(hospitalId, page)).orElseGet(() -> Page.empty(page))
            .map(order -> new UnbilledOrderDTO(type, order.orderId(), order.patientId(), order.patientName(),
                labelOf(order), order.servedAt()));
    }

    /** The cashier bills an order of the list. Refused with the reason when there is nothing to bill. */
    @Transactional
    public BillingInvoice billFromTheList(BillableOrderType type, UUID orderId, UUID hospitalId) {
        OrderChargeSource.ServedOrder order = require(type, orderId, hospitalId);
        if (ownerOf(order, hospitalId).isEmpty()) {
            throw new BusinessException("billing.orderCharge.noOwner");
        }
        return charge(type, orderId, hospitalId)
            .orElseThrow(() -> new BusinessException("billing.orderCharge.nothingToBill"));
    }

    /** The cashier takes an order off the list: already billed by hand, or not charged. Said twice, kept once. */
    @Transactional
    public void setAside(BillableOrderType type, UUID orderId, UUID hospitalId, OrderChargeSetAsideReason reason,
                         UUID decidedBy) {
        OrderChargeSource.ServedOrder order = require(type, orderId, hospitalId);
        registrationRepository.lockForBilling(order.patientId(), hospitalId);
        if (setAsideRepository.existsByHospitalIdAndOrderTypeAndOrderId(hospitalId, type.name(), orderId)) {
            return;
        }
        setAsideRepository.save(OrderChargeSetAside.builder()
            .hospitalId(hospitalId).orderType(type.name()).orderId(orderId)
            .reason(reason).decidedBy(decidedBy).decidedAt(LocalDateTime.now(ZoneId.systemDefault()))
            .build());
    }

    /**
     * One line for what is left to bill of an order carried out; empty when its visit bills it, when it is already
     * billed or set aside, or when nobody at the hospital can own the line (logged, and it stays on the list).
     */
    @Transactional
    public Optional<BillingInvoice> charge(BillableOrderType type, UUID orderId, UUID hospitalId) {
        OrderChargeSource source = sourceOf(type).orElse(null);
        OrderChargeSource.ServedOrder order = source == null ? null
            : source.servedOrder(orderId, hospitalId).orElse(null);
        if (order == null) {
            return Optional.empty();
        }
        registrationRepository.lockForBilling(order.patientId(), hospitalId);
        Encounter visit = order.visitId() == null ? null
            : encounterRepository.findByIdAndHospital_Id(order.visitId(), hospitalId).orElse(null);
        if (billedByItsVisit(visit, order)
                || setAsideRepository.existsByHospitalIdAndOrderTypeAndOrderId(hospitalId, type.name(), orderId)) {
            return Optional.empty();
        }
        VisitPriceList prices = new VisitPriceList(treatmentRepository.findByHospital_Id(hospitalId));
        TariffResolver.Tariffs tariffs = new TariffResolver.Tariffs(tariffResolver, hospitalId,
            tariffResolver.businessDayOf(order.servedAt()));
        VisitChargeSource.VisitCharge charge = source
            .chargeOf(orderId, hospitalId, new VisitChargeSource.Visit(null, order.servedAt(), prices, tariffs)).orElse(null);
        long left = charge == null ? 0
            : charge.quantity() - itemRepository.sumLiveQuantityOfOrder(type.name(), orderId, hospitalId);
        if (left <= 0) {
            return Optional.empty();
        }
        Optional<UserRoleHospitalAssignment> owner = ownerOf(order, hospitalId);
        if (owner.isEmpty()) {
            log.warn("{} {} at hospital {} was not billed: no active assignment can own the line", type, orderId,
                hospitalId);
            return Optional.empty();
        }
        InvoiceItem line = EncounterCheckoutChargeListener.line(charge.withQuantity((int) left), type, owner.get());
        BillingInvoice invoice = openDraft(visit, order.patientId(), hospitalId)
            .map(draft -> {
                draft.addItem(line);
                return draft;
            })
            .orElseGet(() -> newDraft(order.patientId(), hospitalId, line));
        // addItem keeps a priced draft a DRAFT; the cashier issues it.
        invoice.setStatus(InvoiceStatus.DRAFT);
        BillingInvoice saved = invoiceRepository.save(invoice);
        log.info("{} {} billed on draft invoice {}", type, orderId, saved.getId());
        return Optional.of(saved);
    }

    /** An open visit bills it at checkout; a visit checked out after the order was placed already did. */
    private static boolean billedByItsVisit(Encounter visit, OrderChargeSource.ServedOrder order) {
        if (visit == null || visit.getStatus() == null || EncounterStatus.ENDED_UNSEEN.contains(visit.getStatus())) {
            return false;
        }
        return !visit.getStatus().isClosed() || visit.getCheckoutTimestamp() == null || order.orderedAt() == null
            || !order.orderedAt().isAfter(visit.getCheckoutTimestamp());
    }

    /** The closed visit's draft that can still take a line, else the patient's draft of the day for such orders. */
    private Optional<BillingInvoice> openDraft(Encounter visit, UUID patientId, UUID hospitalId) {
        if (visit != null) {
            episodeInvoice.lockEpisode(visit);
            Optional<BillingInvoice> visitDraft = episodeInvoice.openDraftOf(visit);
            if (visitDraft.isPresent()) {
                return visitDraft;
            }
        }
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        for (UUID draftId : invoiceRepository.findOrderDraftIds(patientId, hospitalId, DRAFT_NOTE_CODE, today)) {
            // Read under its lock: a cashier issuing or paying it at the same moment is seen.
            Optional<BillingInvoice> draft = invoiceRepository.findLockedAtHospital(draftId, hospitalId)
                .filter(found -> takesOrdersOf(found, patientId, today));
            if (draft.isPresent()) {
                return draft;
            }
        }
        return Optional.empty();
    }

    /**
     * Every condition the draft was picked by, asked again under its lock: a cashier may have given it another patient,
     * a visit or another day since, and this order would be charged to whoever it bills now.
     */
    private static boolean takesOrdersOf(BillingInvoice draft, UUID patientId, LocalDate today) {
        return draft.getStatus() == InvoiceStatus.DRAFT
            && (draft.getAmountPaid() == null || draft.getAmountPaid().signum() == 0)
            && draft.getPatient() != null && patientId.equals(draft.getPatient().getId())
            && draft.getEncounter() == null
            && DRAFT_NOTE_CODE.equals(draft.getNotesCode())
            && today.equals(draft.getInvoiceDate())
            && EpisodeInvoice.totalIsItsLines(draft);
    }

    /** Its own draft, opened with its line. */
    private BillingInvoice newDraft(UUID patientId, UUID hospitalId, InvoiceItem line) {
        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        Patient patient = patientRepository.getReferenceById(patientId);
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFound", hospitalId));
        BillingText note = BillingText.of(DRAFT_NOTE_CODE);
        BillingInvoice invoice = BillingInvoice.builder()
            .patient(patient)
            .hospital(hospital)
            .invoiceNumber(invoiceNumberAllocator.next(hospital, today))
            .invoiceDate(today)
            .dueDate(today.plusDays(30))
            .totalAmount(BigDecimal.ZERO)
            .amountPaid(BigDecimal.ZERO)
            .status(InvoiceStatus.DRAFT)
            .notes(note.french()).notesCode(note.code()).notesArgs(note.argsJson())
            .build();
        invoice.addItem(line);
        return invoice;
    }

    /** Who ordered it, at this hospital, else the hospital's billing desk or administrator. */
    private Optional<UserRoleHospitalAssignment> ownerOf(OrderChargeSource.ServedOrder order, UUID hospitalId) {
        Optional<UserRoleHospitalAssignment> owner = order.clinicianUserId() == null ? Optional.empty()
            : assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(order.clinicianUserId(), hospitalId);
        return owner.isPresent() ? owner
            : assignmentRepository.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(
                hospitalId, FALLBACK_OWNER_ROLES);
    }

    private Optional<OrderChargeSource> sourceOf(BillableOrderType type) {
        return sources.stream().filter(source -> source.type() == type).findFirst();
    }

    /** Another hospital's order, one not carried out and an unknown one answer alike. */
    private OrderChargeSource.ServedOrder require(BillableOrderType type, UUID orderId, UUID hospitalId) {
        return sourceOf(type).flatMap(source -> source.servedOrder(orderId, hospitalId))
            .orElseThrow(() -> new ResourceNotFoundException(NOT_FOUND));
    }

    private static String labelOf(OrderChargeSource.ServedOrder order) {
        if (order.labelCode() == null) {
            return order.label();
        }
        // R116-P1-03: worded for the middle of a sentence (« Transfusion : plasma … »); alone, it starts one.
        String words = MessageUtil.resolveOrRaw(order.labelCode());
        return words == null || words.isEmpty() ? words : words.substring(0, 1).toUpperCase(java.util.Locale.ROOT)
            + words.substring(1);
    }
}
