package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceLinePriceSource;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.event.EncounterCheckedOutEvent;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.TreatmentRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.service.InvoiceNumberAllocator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * QA D972 (rounds 16, 17 and 18): a checked-out visit reached billing as
 * nothing but its 0-line check-in copay. The clinic publishes
 * {@link EncounterCheckedOutEvent} when a visit is completed (checkout, a
 * completed PUT, a discharge, the admission that ends an emergency visit, a
 * death); this is the consumer: after the visit closes, it opens one DRAFT
 * invoice for it with a line for each billable item, for the cashier to check,
 * price where needed and issue.
 *
 * <p>The lines come from the registry of billable order types
 * ({@link BillableOrderType}): every type charged on the visit invoice has one
 * {@link VisitChargeSource} (consultation or recorded services, lab, imaging,
 * procedure, transfusion, bed days), and the listener asks every source.
 * Round 17 listed the order types here by hand and left imaging out; a type
 * with no source now fails {@code BillableOrderRegistryGuardTest}.
 *
 * <p>Medicines are NOT put on the visit invoice: a dispensed medicine is paid
 * at the pharmacy checkout (its own payment, QA D264), so charging it here
 * would bill it twice. A zero-priced line is never a guessed price: it keeps
 * the charge from being lost while the cashier prices it, the rule
 * {@code DeliveryChargeService} set (QA D516).
 *
 * <p>When issued, the visit invoice takes the copay paid at check-in (QA D210),
 * so the patient is not billed twice for it.
 *
 * <p>QA r126 A-01: never twice, and never left out. A visit that already had a
 * live invoice other than its copay (a consultation paid before the doctor saw
 * the patient, a cashier who billed part of it) was left alone, so everything
 * ordered or done afterwards reached no invoice and no list. Every line is now
 * reduced by what a live invoice already bills ({@link VisitAlreadyBilled}),
 * and only the rest is charged: a re-delivered event, or a visit billed in
 * full, still adds nothing. An issued invoice is never modified: the rest goes
 * on the visit's draft that can still take a line ({@link EpisodeInvoice}),
 * else on a further draft whose note names the visit and what is already
 * invoiced, for the cashier to check before issuing.
 *
 * <p>Owner decision 2026-12-15: ONE patient invoice per delivery episode. A stay whose birth charge is still a
 * draft ({@link EpisodeInvoice}) gets its lines on that draft, which then becomes the visit invoice
 * ({@code deliveryCharge} FALSE: opened by the birth, taken over at checkout), instead of a second invoice. A birth
 * charge already issued is never reopened: the stay then opens its own visit invoice, as before (QA R97-38).
 *
 * <p>Runs after the checkout commits, in its own transaction, re-reading by id
 * what it prices: a failed charge never rolls the checkout back, and is logged
 * (ids only).
 */
@Slf4j
@Service
public class EncounterCheckoutChargeListener {

    static final String DRAFT_NOTE_CODE = "billing.checkout.draftNote";
    /** QA r126 A-01: a draft opened beside what the visit already has invoiced; names the visit and those invoices. */
    static final String FURTHER_DRAFT_NOTE_CODE = "billing.checkout.furtherDraftNote";

    private static final List<String> FALLBACK_OWNER_ROLES = List.of("ROLE_BILLING_SPECIALIST", "ROLE_HOSPITAL_ADMIN");

    private final EncounterRepository encounterRepository;
    private final BillingInvoiceRepository invoiceRepository;
    private final TreatmentRepository treatmentRepository;
    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final InvoiceNumberAllocator invoiceNumberAllocator;
    private final TariffResolver tariffResolver;
    /** One per visit-invoice type of the registry, in the registry's order. */
    private final List<VisitChargeSource> sources;

    public EncounterCheckoutChargeListener(EncounterRepository encounterRepository,
                                           BillingInvoiceRepository invoiceRepository,
                                           TreatmentRepository treatmentRepository,
                                           UserRoleHospitalAssignmentRepository assignmentRepository,
                                           InvoiceNumberAllocator invoiceNumberAllocator,
                                           TariffResolver tariffResolver,
                                           List<VisitChargeSource> sources) {
        this.encounterRepository = encounterRepository;
        this.invoiceRepository = invoiceRepository;
        this.treatmentRepository = treatmentRepository;
        this.assignmentRepository = assignmentRepository;
        this.invoiceNumberAllocator = invoiceNumberAllocator;
        this.tariffResolver = tariffResolver;
        this.episodeInvoice = new EpisodeInvoice(invoiceRepository, encounterRepository);
        this.sources = sources.stream()
            .sorted(java.util.Comparator.comparing(VisitChargeSource::type))
            .toList();
        java.util.Set<BillableOrderType> covered = java.util.EnumSet.noneOf(BillableOrderType.class);
        this.sources.forEach(source -> covered.add(source.type()));
        for (BillableOrderType type : BillableOrderType.values()) {
            if (type.onVisitInvoice() && !covered.contains(type)) {
                log.error("Billable order type {} has no charge source: its items are not billed at checkout", type);
            }
        }
    }

    /** Owner decision 2026-12-15: the episode's draft; the application's bean replaces this hand-built one. */
    private EpisodeInvoice episodeInvoice;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEpisodeInvoice(EpisodeInvoice episodeInvoice) {
        this.episodeInvoice = episodeInvoice;
    }

    /** The charge's own transaction; null in a hand-built unit test (the charge then runs as called). */
    private org.springframework.transaction.support.TransactionTemplate chargeTx;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setTransactionManager(org.springframework.transaction.PlatformTransactionManager transactionManager) {
        this.chargeTx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.chargeTx.setPropagationBehavior(org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** QA r126 A-01: the units of an order on live lines at the hospital; null in a hand-built unit test. */
    private com.example.hms.repository.InvoiceItemRepository itemRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setItemRepository(com.example.hms.repository.InvoiceItemRepository itemRepository) {
        this.itemRepository = itemRepository;
    }

    /** QA r126 A-01: the category of a line priced from the price list; null in a hand-built unit test. */
    private com.example.hms.repository.PriceListItemRepository priceListItemRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setPriceListItemRepository(com.example.hms.repository.PriceListItemRepository priceListItemRepository) {
        this.priceListItemRepository = priceListItemRepository;
    }

    /**
     * Not transactional itself: the charge runs in its own REQUIRES_NEW
     * transaction ({@code chargeTx}), so a failure at commit (a constraint, a
     * rollback-only mark) is caught here too and logged with ids only, never
     * with row values.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCheckedOut(EncounterCheckedOutEvent event) {
        try {
            if (chargeTx == null) {
                chargeVisit(event);
            } else {
                chargeTx.executeWithoutResult(status -> chargeVisit(event));
            }
        } catch (RuntimeException ex) {
            log.warn("Visit {} was not billed at checkout: {}", event != null ? event.encounterId() : null,
                ex.getClass().getSimpleName());
        }
    }

    /** The visit's draft invoice, or empty when there is nothing to do (logged). */
    public Optional<BillingInvoice> chargeVisit(EncounterCheckedOutEvent event) {
        if (event == null || event.encounterId() == null || event.hospitalId() == null) {
            return Optional.empty();
        }
        Encounter encounter = encounterRepository.findByIdAndHospital_Id(event.encounterId(), event.hospitalId())
            .orElse(null);
        if (encounter == null || encounter.getPatient() == null || encounter.getHospital() == null) {
            return Optional.empty();
        }
        // Owner decision 2026-12-15: the visit is locked before its invoices are read, and held until this charge
        // commits, so a birth charge posted at the same moment cannot open a second invoice beside this one.
        episodeInvoice.lockEpisode(encounter);
        UUID hospitalId = encounter.getHospital().getId();
        // QA r126 A-01: what the visit's live invoices already bill is read first, and only the rest is charged. The
        // visit used to be left alone as soon as it had an invoice other than its copay.
        List<BillingInvoice> live = invoiceRepository
            .findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED);
        VisitAlreadyBilled alreadyBilled = new VisitAlreadyBilled(live,
            itemRepository == null ? null
                : (type, orderId) -> itemRepository.sumLiveQuantityOfOrder(type, orderId, hospitalId),
            itemCategoryAt(hospitalId));
        Optional<UserRoleHospitalAssignment> owner = ownerOf(encounter, hospitalId);
        if (owner.isEmpty()) {
            log.warn("Visit {} at hospital {} was not billed: no active assignment can own the lines",
                encounter.getId(), hospitalId);
            return Optional.empty();
        }
        VisitPriceList prices = new VisitPriceList(treatmentRepository.findByHospital_Id(hospitalId));
        java.time.LocalDateTime checkedOutAt = event.checkedOutAt() != null
            ? event.checkedOutAt() : encounter.getCheckoutTimestamp();
        // Billing-money plan PR 3 (D-4): the price list of the visit's own hospital, as it stood on the checkout
        // day (Africa/Ouagadougou); a price that starts tomorrow never prices today's visit.
        TariffResolver.Tariffs tariffs = new TariffResolver.Tariffs(tariffResolver, hospitalId,
            tariffResolver.businessDayOf(checkedOutAt));
        VisitChargeSource.Visit visit = new VisitChargeSource.Visit(encounter, checkedOutAt, prices, tariffs);

        // QA R102-03: the lines are asked for BEFORE the invoice is built, so a visit that bills nothing
        // (a newborn who shared the mother's bed has no bed days) opens no invoice, and takes no number.
        // Review of #1943: the whole checkout is matched to the live lines at once (the surest matches first), so
        // what is left does not depend on the order of the sources or of the lines.
        List<VisitAlreadyBilled.Pending> checkout = new java.util.ArrayList<>();
        for (VisitChargeSource source : sources) {
            if (!source.type().onVisitInvoice()) {
                continue;
            }
            for (VisitChargeSource.VisitCharge charge : source.charges(visit)) {
                checkout.add(new VisitAlreadyBilled.Pending(charge, source.type()));
            }
        }
        int[] unitsLeft = alreadyBilled.unitsLeft(checkout);
        List<InvoiceItem> lines = new java.util.ArrayList<>();
        for (int i = 0; i < unitsLeft.length; i++) {
            VisitChargeSource.VisitCharge charge = checkout.get(i).charge();
            int left = unitsLeft[i];
            if (left > 0) {
                lines.add(line(left == charge.quantity() ? charge : charge.withQuantity(left),
                    checkout.get(i).type(), owner.get()));
            }
        }
        if (lines.isEmpty()) {
            log.info("Visit {} checked out with nothing left to bill; no invoice opened", encounter.getId());
            return Optional.empty();
        }

        // Owner decision 2026-12-15: the stay of a birth whose charge is still a draft is billed on that draft.
        // QA r126 A-01: so is what is left of a visit on its own draft that can still take a line; an issued,
        // part-paid or paid invoice is never one (EpisodeInvoice).
        Optional<BillingInvoice> openDraft = episodeInvoice.openDraftOf(encounter);
        if (openDraft.isPresent()) {
            BillingInvoice invoice = openDraft.get();
            if (Boolean.TRUE.equals(invoice.getDeliveryCharge())) {
                // From now on it is the visit invoice: the copay folds into it. FALSE (not null) keeps that the
                // birth opened it.
                invoice.setDeliveryCharge(Boolean.FALSE);
            }
            for (InvoiceItem line : lines) {
                invoice = addLine(invoice, line);
            }
            invoice.setStatus(InvoiceStatus.DRAFT);
            BillingInvoice saved = invoiceRepository.save(invoice);
            log.info("Visit {} checked out: {} line(s) added to its draft invoice {}", encounter.getId(),
                lines.size(), saved.getId());
            return Optional.of(saved);
        }

        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        // QA D1901: the note is kept as its code and the visit's code, shown
        // in each reader's language; notes holds the French copy.
        String visitCode = event.encounterCode() != null ? event.encounterCode() : encounter.getCode();
        // QA r126 A-01: beside what is already invoiced, the draft says so and names those invoices.
        String invoicedOn = live.stream().filter(existing -> !existing.isBesideTheVisitInvoice())
            .sorted(java.util.Comparator.comparing(BillingInvoice::getCreatedAt,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
            .map(BillingInvoice::getInvoiceNumber).filter(java.util.Objects::nonNull)
            .collect(java.util.stream.Collectors.joining(", "));
        boolean further = live.stream().anyMatch(existing -> !existing.isBesideTheVisitInvoice());
        String alreadyInvoiced = invoicedOn.isEmpty() ? "—" : invoicedOn;
        BillingText note = further
            ? BillingText.of(FURTHER_DRAFT_NOTE_CODE, BillingText.value(visitCode), BillingText.value(alreadyInvoiced))
            : BillingText.of(DRAFT_NOTE_CODE, BillingText.value(visitCode));
        BillingInvoice invoice = BillingInvoice.builder()
            .patient(encounter.getPatient())
            .hospital(encounter.getHospital())
            .encounter(encounter)
            .invoiceNumber(invoiceNumberAllocator.next(encounter.getHospital(), today))
            .invoiceDate(today)
            .dueDate(today.plusDays(30))
            .totalAmount(BigDecimal.ZERO)
            .amountPaid(BigDecimal.ZERO)
            .status(InvoiceStatus.DRAFT)
            .notes(note.french()).notesCode(note.code()).notesArgs(note.argsJson())
            .build();
        for (InvoiceItem line : lines) {
            invoice = addLine(invoice, line);
        }
        // addItem keeps a priced draft a DRAFT; the cashier issues it.
        invoice.setStatus(InvoiceStatus.DRAFT);
        BillingInvoice saved = invoiceRepository.save(invoice);
        log.info("Visit {} checked out: draft invoice {} with {} line(s)", encounter.getId(), saved.getId(),
            saved.getInvoiceItems() != null ? saved.getInvoiceItems().size() : 0);
        return Optional.of(saved);
    }

    /** The category of a price-list item of this hospital; null for an unknown item or another hospital's. */
    private java.util.function.Function<UUID, com.example.hms.enums.PriceListCategory> itemCategoryAt(UUID hospitalId) {
        if (priceListItemRepository == null) {
            return id -> null;
        }
        return id -> priceListItemRepository.findById(id)
            .filter(item -> hospitalId.equals(item.getHospitalId()))
            .map(com.example.hms.model.PriceListItem::getCategory)
            .orElse(null);
    }

    /**
     * The invoice keeps its lines in a hash set and a new line has no id yet,
     * so two unsaved lines are one to the set. The invoice is saved after each
     * line (the cascade gives the line its id) before the next one is added.
     */
    private BillingInvoice addLine(BillingInvoice invoice, InvoiceItem line) {
        invoice.addItem(line);
        return invoiceRepository.save(invoice);
    }

    static InvoiceItem line(VisitChargeSource.VisitCharge charge, BillableOrderType type,
                            UserRoleHospitalAssignment owner) {
        BigDecimal unit = (charge.unitPrice() != null ? charge.unitPrice() : BigDecimal.ZERO)
            .setScale(2, RoundingMode.HALF_UP);
        String description = charge.description();
        String text = description.length() > 255 ? description.substring(0, 255) : description;
        BillingText worded = charge.text();
        TariffResolver.Tariff tariff = charge.tariff();
        return InvoiceItem.builder()
            .itemDescription(text)
            // QA D1901: a line the server worded keeps its code (shown in each
            // reader's language); a service or order name has none.
            .textCode(worded != null ? worded.code() : null)
            .textArgs(worded != null ? worded.argsJson() : null)
            .quantity(charge.quantity())
            .itemCategory(charge.category())
            .unitPrice(unit)
            .totalPrice(unit.multiply(BigDecimal.valueOf(charge.quantity())))
            .assignment(owner)
            .relatedService(charge.service())
            // PR 3: where the price came from; a tariff line names the version it copied (D-4).
            .priceSource(priceSourceOf(charge))
            .priceListItemId(tariff != null ? tariff.itemId() : null)
            .priceListPriceId(tariff != null ? tariff.priceId() : null)
            // QA D3603 (r71): the category a plan rule sees, whatever the price source turns out to be.
            .coverageCategory(charge.coverageCategory() != null ? charge.coverageCategory() : type.coverageCategory())
            // Insurer claims plan PR 1 (V383, QA D3984): the order the line bills, and the insurer's
            // pre-authorisation number already recorded on it (a copy: no one typed it on the line).
            .sourceOrderType(charge.sourceOrderId() != null ? type.name() : null)
            .sourceOrderId(charge.sourceOrderId())
            .preAuthorisationNumber(charge.preAuthorisationNumber())
            .preAuthorisationRecordedAt(charge.preAuthorisationNumber() != null
                ? java.time.LocalDateTime.now(ZoneId.systemDefault()) : null)
            .build();
    }

    /** The price list first, then a service of the same name, else nothing: the cashier prices it. */
    static InvoiceLinePriceSource priceSourceOf(VisitChargeSource.VisitCharge charge) {
        if (charge.tariff() != null) {
            return InvoiceLinePriceSource.TARIFF;
        }
        return charge.service() != null && charge.unitPrice() != null
            ? InvoiceLinePriceSource.SERVICE_NAME : InvoiceLinePriceSource.UNPRICED;
    }

    /** The treating clinician's assignment here, else the hospital's billing desk or administrator. */
    private Optional<UserRoleHospitalAssignment> ownerOf(Encounter encounter, UUID hospitalId) {
        UUID clinicianUserId = encounter.getStaff() != null && encounter.getStaff().getUser() != null
            ? encounter.getStaff().getUser().getId() : null;
        Optional<UserRoleHospitalAssignment> owner = clinicianUserId == null ? Optional.empty()
            : assignmentRepository.findFirstByUser_IdAndHospital_IdAndActiveTrue(clinicianUserId, hospitalId);
        if (owner.isEmpty()) {
            owner = assignmentRepository.findFirstByHospital_IdAndRole_CodeInAndActiveTrueOrderByCreatedAtAsc(
                hospitalId, FALLBACK_OWNER_ROLES);
        }
        return owner;
    }
}
