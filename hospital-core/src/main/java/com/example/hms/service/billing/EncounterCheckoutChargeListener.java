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
 * <p>QA r127: care billed and paid on an invoice that names no visit (a cashier's invoice made beside the visit)
 * was billed again on the visit's draft. Such lines are now counted too, under narrow rules, and each line counted is
 * recorded as this visit's so that it is never counted for another ({@link #linesNamingNoVisit},
 * {@link #countForVisit}); the draft's note then names that invoice. The note names at most
 * {@link #INVOICES_NAMED} invoices and counts the others: the list of every earlier invoice of a long stay used to
 * be written whole into a column of 2 048 characters.
 *
 * <p>QA r128: a line so counted can stop counting AFTER the checkout: its invoice is cancelled, or a credit note
 * takes acts off it. The care it covered was then on no invoice and on no list. Whoever cancels or credits asks
 * {@link CountedCare}, which calls {@link #chargeNoLongerCounted} once that write commits: the visit is shared out
 * again as it stands now and as it stood before the line stopped counting, and only the difference is billed, on
 * the visit's draft or on a further one whose note names the invoice that no longer covers it. And a checkout
 * that adds to a draft the visit already has now writes that draft's note as it would a new one's
 * ({@link #renoteExistingDraft}).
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
    /** QA r127: the same, naming the latest {@link #INVOICES_NAMED} invoices and counting the others. */
    static final String FURTHER_DRAFT_NOTE_MORE_CODE = "billing.checkout.furtherDraftNoteMore";
    /** QA r128: a draft opened for care an invoice naming no visit no longer covers; names the visit and that invoice. */
    static final String NO_LONGER_COVERED_NOTE_CODE = "billing.checkout.noLongerCoveredDraftNote";
    /** The visit's existing draft, which also took care an invoice naming no visit no longer covers; names both. */
    static final String ALSO_NO_LONGER_COVERED_NOTE_CODE = "billing.checkout.draftAlsoNoLongerCoveredNote";
    /** Why a line left the visit's draft: an invoice naming no visit, issued since, bills that care (its number). */
    static final String REMOVED_BILLED_ELSEWHERE_KEY = "billing.line.removedBilledElsewhere";
    /** The notes a checkout writes: the only ones it rewrites on a draft it adds lines to. */
    static final java.util.Set<String> CHECKOUT_NOTE_CODES = java.util.Set.of(DRAFT_NOTE_CODE,
        FURTHER_DRAFT_NOTE_CODE, FURTHER_DRAFT_NOTE_MORE_CODE, NO_LONGER_COVERED_NOTE_CODE,
        ALSO_NO_LONGER_COVERED_NOTE_CODE);
    /** How many earlier invoices a further draft's note names before it counts the rest. */
    static final int INVOICES_NAMED = 10;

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

    /** QA r127: what credit notes took off the lines naming no visit; null in a hand-built unit test. */
    private com.example.hms.repository.InvoiceAdjustmentRepository adjustmentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setAdjustmentRepository(com.example.hms.repository.InvoiceAdjustmentRepository adjustmentRepository) {
        this.adjustmentRepository = adjustmentRepository;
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
        java.time.LocalDateTime checkedOutAt = event.checkedOutAt() != null
            ? event.checkedOutAt() : encounter.getCheckoutTimestamp();
        String visitCode = event.encounterCode() != null ? event.encounterCode() : encounter.getCode();
        return charge(encounter, checkedOutAt, visitCode, null);
    }

    /**
     * QA r128: lines of invoices naming no visit that a checkout had counted as this visit's have stopped counting
     * (their invoice was cancelled, or a credit note took acts off them). Bills the care they no longer cover, and
     * nothing else: what the visit has left to bill now, less what it would have had left with those lines as they
     * stood. Care the visit's other invoices stopped billing for another reason (a cashier who cancelled the
     * visit's own invoice) is not brought back here.
     *
     * <p>Runs after the cancellation or the credit note commits, in its own transaction, with the locks of a
     * checkout in a checkout's order. Never twice: said again for the same lines, the visit's draft already bills
     * the care and nothing is left.
     *
     * @param actsBefore the acts each such line billed before it stopped counting, by line id
     * @return the draft that took the care, or empty when nothing was left to bill
     */
    public Optional<BillingInvoice> chargeNoLongerCounted(UUID encounterId, UUID hospitalId,
                                                          java.util.Map<UUID, Integer> actsBefore) {
        if (encounterId == null || hospitalId == null || actsBefore == null || actsBefore.isEmpty()
                || itemRepository == null) {
            return Optional.empty();
        }
        Encounter encounter = encounterRepository.findByIdAndHospital_Id(encounterId, hospitalId).orElse(null);
        if (encounter == null || encounter.getPatient() == null || encounter.getHospital() == null) {
            return Optional.empty();
        }
        // A visit still open bills what is left at its own checkout, which reads the lines as they then stand.
        if (encounter.getStatus() == null || !encounter.getStatus().isClosed()) {
            return Optional.empty();
        }
        return charge(encounter, encounter.getCheckoutTimestamp(), encounter.getCode(), actsBefore);
    }

    /** Running-app check of #1949: the removal kept when a line leaves the visit's draft; null in a hand-built unit test. */
    private com.example.hms.repository.InvoiceLineRemovalRepository removalRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setRemovalRepository(com.example.hms.repository.InvoiceLineRemovalRepository removalRepository) {
        this.removalRepository = removalRepository;
    }

    /**
     * Running-app check of #1949: an invoice naming no visit was cancelled after the checkout, the care went on the
     * visit's draft, and the cashier then issued a corrected invoice, still naming no visit (what the invoice
     * screen says to do): the corrected invoice and the draft both billed the care.
     *
     * <p>Called once such an invoice is issued for a patient whose visit was charged that way ({@link CountedCare}),
     * with the locks of a checkout in a checkout's order. The lines naming no visit are shared out as at a
     * checkout; what they now cover, and the draft still bills, leaves the draft: a line that names its order, on
     * the visit's draft that can still take changes, and only as far as the lines naming no visit account for it
     * (what the draft bills for another reason is the cashier's). Each removal is kept with its reason, the
     * invoice that bills the care; the draft's note names that invoice. An issued invoice is never rewritten.
     *
     * @return the units taken off the draft
     */
    public int takeOffDraftWhatIsBilledElsewhere(UUID encounterId, UUID hospitalId) {
        if (encounterId == null || hospitalId == null || itemRepository == null) {
            return 0;
        }
        Encounter encounter = encounterRepository.findByIdAndHospital_Id(encounterId, hospitalId).orElse(null);
        if (encounter == null || encounter.getPatient() == null || encounter.getHospital() == null
                || encounter.getStatus() == null || !encounter.getStatus().isClosed()) {
            return 0;
        }
        episodeInvoice.lockEpisode(encounter);
        BillingInvoice draft = episodeInvoice.openDraftOf(encounter).orElse(null);
        if (draft == null || draft.getId() == null || draft.getInvoiceItems() == null) {
            return 0;
        }
        List<BillingInvoice> others = invoiceRepository
            .findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED).stream()
            .filter(invoice -> !draft.getId().equals(invoice.getId())).toList();
        List<InvoiceItem> namingNoVisit = new java.util.ArrayList<>(linesNamingNoVisit(encounter, hospitalId, true));
        if (namingNoVisit.isEmpty()) {
            return 0;
        }
        java.time.LocalDateTime checkedOutAt = encounter.getCheckoutTimestamp() != null
            ? encounter.getCheckoutTimestamp() : java.time.LocalDateTime.now(ZoneId.systemDefault());
        List<VisitAlreadyBilled.Pending> checkout = checkoutOf(encounter, checkedOutAt, hospitalId);
        // What the visit bills apart from this draft: the units of an order on live lines, less the draft's own.
        java.util.function.ToLongBiFunction<String, UUID> elsewhere = (type, orderId) -> Math.max(
            itemRepository.sumLiveQuantityOfOrder(type, orderId, hospitalId) - unitsOnDraft(draft, type, orderId), 0);
        int[] without = new VisitAlreadyBilled(others, elsewhere, itemCategoryAt(hospitalId)).unitsLeft(checkout);
        List<InvoiceItem> counted = new java.util.ArrayList<>();
        int[] with = leftWithNamingNoVisit(others, elsewhere, namingNoVisit, checkout, encounter, counted);
        List<BillingInvoice> countedOn = counted.stream().map(InvoiceItem::getBillingInvoice)
            .filter(java.util.Objects::nonNull).distinct().toList();
        String billedOn = countedOn.stream().map(BillingInvoice::getInvoiceNumber)
            .filter(java.util.Objects::nonNull).sorted().collect(java.util.stream.Collectors.joining(", "));
        int takenOff = 0;
        for (int i = 0; i < checkout.size(); i++) {
            UUID orderId = checkout.get(i).charge().sourceOrderId();
            if (orderId == null) {
                continue;
            }
            String type = checkout.get(i).type().name();
            // No more than the lines naming no visit account for: what the draft would bill without them, less
            // what it bills with them.
            long excess = Math.min(unitsOnDraft(draft, type, orderId), without[i]) - with[i];
            takenOff += takeOff(draft, type, orderId, excess, billedOn, encounter);
        }
        if (takenOff == 0) {
            return 0;
        }
        draft.setTotalAmount(draft.getInvoiceItems().stream()
            .map(line -> line.getTotalPrice() != null ? line.getTotalPrice() : BigDecimal.ZERO)
            .reduce(BigDecimal.ZERO, BigDecimal::add));
        draft.setStatus(InvoiceStatus.DRAFT);
        renoteExistingDraft(draft, encounter.getCode(), java.util.stream.Stream
            .concat(others.stream().filter(existing -> !existing.isBesideTheVisitInvoice()), countedOn.stream())
            .toList());
        invoiceRepository.save(draft);
        log.info("Visit {}: {} unit(s) taken off its draft invoice {}: {} invoice(s) naming no visit bill them",
            encounter.getId(), takenOff, draft.getId(), countedOn.size());
        return takenOff;
    }

    /**
     * The units left to bill once the lines naming no visit are shared out as at a checkout: each line counted is
     * recorded as this visit's (one another visit took meanwhile is dropped and the sharing done again), and added
     * to {@code counted}.
     */
    private int[] leftWithNamingNoVisit(List<BillingInvoice> others,
                                        java.util.function.ToLongBiFunction<String, UUID> elsewhere,
                                        List<InvoiceItem> namingNoVisit, List<VisitAlreadyBilled.Pending> checkout,
                                        Encounter encounter, List<InvoiceItem> counted) {
        UUID hospitalId = encounter.getHospital().getId();
        java.util.Set<InvoiceItem> recordedNow = new java.util.LinkedHashSet<>();
        List<InvoiceItem> taken;
        int[] left;
        do {
            VisitAlreadyBilled alreadyBilled = new VisitAlreadyBilled(others, elsewhere, itemCategoryAt(hospitalId))
                .alsoCountNamingNoVisit(namingNoVisit, creditedOf(namingNoVisit));
            left = alreadyBilled.unitsLeft(checkout);
            counted.clear();
            counted.addAll(alreadyBilled.usedNamingNoVisit());
            List<InvoiceItem> notRecorded = countForVisit(counted, hospitalId, encounter.getId());
            counted.stream()
                .filter(line -> !notRecorded.contains(line) && line.getCountedForEncounterId() == null)
                .forEach(recordedNow::add);
            namingNoVisit.removeAll(notRecorded);
            taken = notRecorded;
        } while (!taken.isEmpty());
        releaseNoLongerCounted(recordedNow, counted, hospitalId, encounter.getId());
        return left;
    }

    /** Takes up to {@code excess} units of one order off the draft, whole lines first; each removal is kept. */
    private int takeOff(BillingInvoice draft, String type, UUID orderId, long excess, String billedOn,
                        Encounter encounter) {
        int takenOff = 0;
        List<InvoiceItem> ofTheOrder = draft.getInvoiceItems().stream()
            .filter(line -> type.equals(line.getSourceOrderType()) && orderId.equals(line.getSourceOrderId()))
            .toList();
        for (InvoiceItem line : ofTheOrder) {
            long left = excess - takenOff;
            if (left <= 0) {
                break;
            }
            int units = line.getQuantity() != null ? line.getQuantity() : 1;
            int off = (int) Math.min(units, left);
            keepRemoval(draft, line, off, billedOn, encounter, encounter.getHospital().getId());
            if (off == units) {
                draft.removeItem(line);
            } else {
                int kept = units - off;
                line.setQuantity(kept);
                line.setTotalPrice((line.getUnitPrice() != null ? line.getUnitPrice() : BigDecimal.ZERO)
                    .multiply(BigDecimal.valueOf((long) kept)));
            }
            takenOff += off;
        }
        return takenOff;
    }

    private static long unitsOnDraft(BillingInvoice draft, String type, UUID orderId) {
        return draft.getInvoiceItems().stream()
            .filter(line -> type.equals(line.getSourceOrderType()) && orderId.equals(line.getSourceOrderId()))
            .mapToLong(line -> line.getQuantity() != null ? line.getQuantity() : 1).sum();
    }

    /** The removal's reason as kept (the day report shows a reason as written): the French copy, with the invoice. */
    static String removedBilledElsewhereReason(String billedOn) {
        return com.example.hms.utility.MessageUtil.resolve(java.util.Locale.FRENCH, REMOVED_BILLED_ELSEWHERE_KEY,
            billedOn == null || billedOn.isEmpty() ? "—" : billedOn);
    }

    /** The removal as the day report reads it: the line, its price, who, when and why (the invoice billing the care). */
    private void keepRemoval(BillingInvoice draft, InvoiceItem line, int units, String billedOn, Encounter encounter,
                             UUID hospitalId) {
        if (removalRepository == null) {
            return;
        }
        UUID actor = com.example.hms.security.CallerIdentity.currentUserId();
        if (actor == null) {
            actor = ownerOf(encounter, hospitalId).map(UserRoleHospitalAssignment::getUser)
                .map(com.example.hms.model.User::getId).orElseThrow(IllegalStateException::new);
        }
        removalRepository.save(com.example.hms.model.InvoiceLineRemoval.builder()
            .hospitalId(hospitalId)
            .invoiceId(draft.getId())
            .invoiceNumber(draft.getInvoiceNumber())
            .itemDescription(line.getItemDescription())
            .textCode(line.getTextCode())
            .textArgs(line.getTextArgs())
            .quantity(units)
            .unitPrice(line.getUnitPrice() != null ? line.getUnitPrice() : BigDecimal.ZERO)
            .tariffUnitPrice(com.example.hms.mapper.InvoiceItemMapper.tariffUnitPriceOf(line))
            .reason(removedBilledElsewhereReason(billedOn))
            .removedBy(actor)
            .removedAt(java.time.LocalDateTime.now(ZoneId.systemDefault()))
            .build());
    }

    /** What the visit's sources say it bills, as at its checkout: every line of every type billed on the visit invoice. */
    private List<VisitAlreadyBilled.Pending> checkoutOf(Encounter encounter, java.time.LocalDateTime checkedOutAt,
                                                        UUID hospitalId) {
        VisitPriceList prices = new VisitPriceList(treatmentRepository.findByHospital_Id(hospitalId));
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
        return checkout;
    }

    /**
     * The charge of a visit: at its checkout ({@code actsBefore} null), or when lines counted for it stopped
     * counting ({@code actsBefore}: what each billed before).
     */
    private Optional<BillingInvoice> charge(Encounter encounter, java.time.LocalDateTime checkedOutAt,
                                            String visitCode, java.util.Map<UUID, Integer> actsBefore) {
        // Owner decision 2026-12-15: the visit is locked before its invoices are read, and held until this charge
        // commits, so a birth charge posted at the same moment cannot open a second invoice beside this one.
        episodeInvoice.lockEpisode(encounter);
        UUID hospitalId = encounter.getHospital().getId();
        // QA r126 A-01: what the visit's live invoices already bill is read first, and only the rest is charged. The
        // visit used to be left alone as soon as it had an invoice other than its copay.
        List<BillingInvoice> live = invoiceRepository
            .findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED);
        // QA r127: what the patient was billed in the visit's window on issued invoices that name no visit.
        // QA r128: said again after the checkout, the lines already counted for the visit are read whenever written.
        // Running-app check of #1949: and the window closes now, as at the checkout, not where the checkout closed
        // it: an invoice issued since to replace the one cancelled or credited (what the invoice screen tells the
        // cashier to do) is counted, and its care is not billed on the visit's draft as well.
        List<InvoiceItem> namingNoVisit = new java.util.ArrayList<>(
            linesNamingNoVisit(encounter, hospitalId, actsBefore != null));
        List<InvoiceItem> candidates = List.copyOf(namingNoVisit);
        Optional<UserRoleHospitalAssignment> owner = ownerOf(encounter, hospitalId);
        if (owner.isEmpty()) {
            log.warn("Visit {} at hospital {} was not billed: no active assignment can own the lines",
                encounter.getId(), hospitalId);
            if (actsBefore != null) {
                // Review of #1949: the charge is owed (CountedCare keeps it and makes it again); "nothing to bill"
                // would close it with the care billed nowhere.
                throw new IllegalStateException();
            }
            return Optional.empty();
        }
        List<VisitAlreadyBilled.Pending> checkout = checkoutOf(encounter, checkedOutAt, hospitalId);
        // QA r127: a line naming no visit counts only once it is recorded as this visit's. One that another visit's
        // checkout took at the same moment is dropped and the sharing is done again without it, so the care it
        // would have covered is billed here rather than left out.
        int[] unitsLeft;
        List<InvoiceItem> counted;
        // Review of #1947: the lines this checkout itself recorded (not those an earlier delivery of the event
        // already had), so that one the final sharing no longer counts is given back.
        java.util.Set<InvoiceItem> recordedNow = new java.util.LinkedHashSet<>();
        while (true) {
            VisitAlreadyBilled alreadyBilled = new VisitAlreadyBilled(live,
                itemRepository == null ? null
                    : (type, orderId) -> itemRepository.sumLiveQuantityOfOrder(type, orderId, hospitalId),
                itemCategoryAt(hospitalId))
                .alsoCountNamingNoVisit(namingNoVisit, creditedOf(namingNoVisit));
            unitsLeft = alreadyBilled.unitsLeft(checkout);
            counted = alreadyBilled.usedNamingNoVisit();
            List<InvoiceItem> taken = countForVisit(counted, hospitalId, encounter.getId());
            counted.stream()
                .filter(line -> !taken.contains(line) && line.getCountedForEncounterId() == null)
                .forEach(recordedNow::add);
            if (taken.isEmpty()) {
                break;
            }
            namingNoVisit.removeAll(taken);
        }
        releaseNoLongerCounted(recordedNow, counted, hospitalId, encounter.getId());
        // QA r128: only the care the lines stopped covering. What was left before they stopped is not this call's.
        List<BillingInvoice> stoppedOn = List.of();
        if (actsBefore != null) {
            java.util.Map<InvoiceItem, Integer> before = asTheyStood(candidates, actsBefore, hospitalId,
                encounter.getId());
            stoppedOn = before.keySet().stream().filter(line -> actsBefore.containsKey(line.getId()))
                .map(InvoiceItem::getBillingInvoice).filter(java.util.Objects::nonNull).distinct().toList();
            int[] leftBefore = new VisitAlreadyBilled(live,
                (type, orderId) -> itemRepository.sumLiveQuantityOfOrder(type, orderId, hospitalId),
                itemCategoryAt(hospitalId))
                .alsoCountNamingNoVisitBilling(before).unitsLeft(checkout);
            for (int i = 0; i < unitsLeft.length; i++) {
                unitsLeft[i] = Math.max(unitsLeft[i] - leftBefore[i], 0);
            }
        }
        List<BillingInvoice> countedOn = counted.stream().map(InvoiceItem::getBillingInvoice)
            .filter(java.util.Objects::nonNull).distinct().toList();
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
            log.info("Visit {}: nothing left to bill; no invoice opened ({} invoice(s) naming no visit counted)",
                encounter.getId(), countedOn.size());
            return Optional.empty();
        }
        // QA r126 A-01: beside what is already invoiced, the draft says so and names those invoices.
        // QA r127: and the invoices naming no visit whose lines were counted as the visit's.
        List<BillingInvoice> earlier = java.util.stream.Stream
            .concat(live.stream().filter(existing -> !existing.isBesideTheVisitInvoice()), countedOn.stream())
            .toList();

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
            renoteExistingDraft(invoice, visitCode, earlier, stoppedOn);
            BillingInvoice saved = invoiceRepository.save(invoice);
            log.info("Visit {}: {} line(s) added to its draft invoice {}", encounter.getId(),
                lines.size(), saved.getId());
            return Optional.of(saved);
        }

        LocalDate today = LocalDate.now(ZoneId.systemDefault());
        // QA D1901: the note is kept as its code and the visit's code, shown
        // in each reader's language; notes holds the French copy.
        // QA r128: care a line stopped covering names the invoice that no longer covers it.
        BillingText note = stoppedOn.isEmpty() ? draftNote(visitCode, earlier)
            : noLongerCoveredNote(visitCode, stoppedOn);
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
        log.info("Visit {}: draft invoice {} with {} line(s)", encounter.getId(), saved.getId(),
            saved.getInvoiceItems() != null ? saved.getInvoiceItems().size() : 0);
        return Optional.of(saved);
    }

    /**
     * The note of the draft a checkout opens. With nothing invoiced earlier, the plain note; else the note naming
     * the earlier invoices, oldest first. QA r127: at most {@link #INVOICES_NAMED} numbers are written, the latest
     * ones, and the others are counted, so the note has a bounded length whatever the number of earlier invoices
     * (the column holds 2 048 characters).
     */
    static BillingText draftNote(String visitCode, List<BillingInvoice> earlier) {
        if (earlier.isEmpty()) {
            return BillingText.of(DRAFT_NOTE_CODE, BillingText.value(visitCode));
        }
        List<String> numbers = earlier.stream()
            .sorted(java.util.Comparator.comparing(BillingInvoice::getCreatedAt,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
            .map(BillingInvoice::getInvoiceNumber).filter(java.util.Objects::nonNull).toList();
        if (numbers.isEmpty()) {
            return BillingText.of(FURTHER_DRAFT_NOTE_CODE, BillingText.value(visitCode), BillingText.value("—"));
        }
        int omitted = Math.max(numbers.size() - INVOICES_NAMED, 0);
        String named = String.join(", ", numbers.subList(omitted, numbers.size()));
        return omitted == 0
            ? BillingText.of(FURTHER_DRAFT_NOTE_CODE, BillingText.value(visitCode), BillingText.value(named))
            : BillingText.of(FURTHER_DRAFT_NOTE_MORE_CODE, BillingText.value(visitCode), BillingText.value(named),
                BillingText.value(String.valueOf(omitted)));
    }

    /**
     * QA r128: a checkout that adds its lines to a draft the visit already has left that draft's note as it was,
     * so the invoice naming no visit whose lines were counted was named on a new draft and not on an existing one.
     * The note is written again as a new draft's would be, from what stands now. Only a note a checkout wrote (or
     * none) is replaced: a note a person typed, and the birth charge's, are theirs.
     */
    static void renoteExistingDraft(BillingInvoice draft, String visitCode, List<BillingInvoice> earlier) {
        renoteExistingDraft(draft, visitCode, earlier, List.of());
    }

    /**
     * Running-app check of #1949: the same, for a draft that takes care invoices naming no visit stopped covering
     * ({@code stoppedOn}): the note names them, as a draft opened for that care does. It used to go back to the
     * plain note, and nothing on the draft said where the new line came from.
     */
    static void renoteExistingDraft(BillingInvoice draft, String visitCode, List<BillingInvoice> earlier,
                                    List<BillingInvoice> stoppedOn) {
        boolean blank = draft.getNotes() == null || draft.getNotes().isBlank();
        boolean ours = draft.getNotesCode() != null && CHECKOUT_NOTE_CODES.contains(draft.getNotesCode());
        if (!ours && !(blank && draft.getNotesCode() == null)) {
            return;
        }
        BillingText note = stoppedOn != null && !stoppedOn.isEmpty() ? alsoNoLongerCoveredNote(visitCode, stoppedOn)
            : draftNote(visitCode, earlier.stream()
                .filter(invoice -> invoice != draft
                    && (invoice.getId() == null || !invoice.getId().equals(draft.getId()))).toList());
        draft.setNotes(note.french());
        draft.setNotesCode(note.code());
        draft.setNotesArgs(note.argsJson());
    }

    /**
     * QA r128: the note of a draft opened for care these invoices, naming no visit, no longer cover. Every one is
     * named: a cancellation or a credit note concerns one invoice ({@link CountedCare}), so there is one.
     */
    static BillingText noLongerCoveredNote(String visitCode, List<BillingInvoice> stoppedOn) {
        List<String> numbers = stoppedOn.stream().map(BillingInvoice::getInvoiceNumber)
            .filter(java.util.Objects::nonNull).sorted().toList();
        return BillingText.of(NO_LONGER_COVERED_NOTE_CODE, BillingText.value(visitCode),
            BillingText.value(numbers.isEmpty() ? "—" : String.join(", ", numbers)));
    }

    /** The note of a draft the visit already had, which now also holds care these invoices no longer cover. */
    static BillingText alsoNoLongerCoveredNote(String visitCode, List<BillingInvoice> stoppedOn) {
        return BillingText.of(ALSO_NO_LONGER_COVERED_NOTE_CODE, BillingText.value(visitCode),
            noLongerCoveredNote(visitCode, stoppedOn).args().get(1));
    }

    /**
     * QA r128: the lines naming no visit as they stood before some stopped counting: every candidate of today
     * with the acts it bills today, and each line that stopped (still this visit's, at this hospital, on an
     * invoice naming no visit) with the acts it billed before.
     */
    private java.util.Map<InvoiceItem, Integer> asTheyStood(List<InvoiceItem> candidates,
                                                             java.util.Map<UUID, Integer> actsBefore,
                                                             UUID hospitalId, UUID encounterId) {
        java.util.Map<UUID, InvoiceItem> lines = new java.util.LinkedHashMap<>();
        candidates.forEach(line -> lines.put(line.getId(), line));
        java.util.Set<UUID> stopped = new java.util.HashSet<>();
        for (InvoiceItem line : itemRepository.findAllById(actsBefore.keySet())) {
            BillingInvoice on = line.getBillingInvoice();
            if (encounterId.equals(line.getCountedForEncounterId()) && on != null && on.getEncounter() == null
                    && on.getHospital() != null && hospitalId.equals(on.getHospital().getId())) {
                lines.put(line.getId(), line);
                stopped.add(line.getId());
            }
        }
        java.util.Map<UUID, BigDecimal> credited = creditedOf(List.copyOf(lines.values()));
        java.util.Map<InvoiceItem, Integer> stood = new java.util.LinkedHashMap<>();
        lines.forEach((id, line) -> {
            Integer today = LineAfterCredits.of(line, credited.get(id)).acts();
            Integer was = stopped.contains(id) ? actsBefore.get(id) : null;
            // Never fewer than it bills today: a line said to have stopped that did not brings nothing back.
            stood.put(line, was != null && (today == null || was > today) ? was : today);
        });
        return stood;
    }

    /**
     * QA r127: the lines the patient was billed at this hospital, in the visit's window, on issued invoices that
     * name no visit. The window opens with the day the visit began (care paid at the till before the patient was
     * registered at the desk) and closes now. Empty in a hand-built unit test.
     */
    private List<InvoiceItem> linesNamingNoVisit(Encounter encounter, UUID hospitalId, boolean alsoAlreadyCounted) {
        if (itemRepository == null || encounter.getId() == null || encounter.getPatient().getId() == null) {
            return List.of();
        }
        java.time.LocalDateTime began = encounter.getArrivalTimestamp();
        if (began == null || (encounter.getEncounterDate() != null && encounter.getEncounterDate().isBefore(began))) {
            began = encounter.getEncounterDate();
        }
        if (began == null) {
            return List.of();
        }
        UUID patientId = encounter.getPatient().getId();
        java.time.LocalDateTime from = began.toLocalDate().atStartOfDay();
        java.time.LocalDateTime until = java.time.LocalDateTime.now(ZoneId.systemDefault());
        // Review of #1947: the invoices are locked, in the order of their ids, BEFORE their lines are read, with
        // the lock a cancellation or a credit note takes, and held until this charge commits. An invoice cancelled
        // or credited while the checkout was reading was otherwise still counted, and the care never billed. The
        // lines are read only once locked, and only those of the invoices locked are kept.
        java.util.TreeSet<UUID> invoiceIds = new java.util.TreeSet<>();
        addAll(invoiceIds, itemRepository.findInvoiceIdsOfIssuedLinesNamingNoVisit(patientId, hospitalId,
            encounter.getId(), from, until));
        if (alsoAlreadyCounted) {
            addAll(invoiceIds, itemRepository.findInvoiceIdsOfIssuedLinesCountedFor(hospitalId, encounter.getId()));
        }
        if (invoiceIds.isEmpty()) {
            return List.of();
        }
        java.util.Set<UUID> locked = new java.util.HashSet<>();
        for (UUID invoiceId : invoiceIds) {
            invoiceRepository.findLockedAtHospital(invoiceId, hospitalId).ifPresent(invoice -> locked.add(invoiceId));
        }
        java.util.Map<UUID, InvoiceItem> found = new java.util.LinkedHashMap<>();
        List<InvoiceItem> inWindow = itemRepository.findIssuedLinesNamingNoVisit(patientId, hospitalId,
            encounter.getId(), from, until);
        List<InvoiceItem> counted = alsoAlreadyCounted
            ? itemRepository.findIssuedLinesCountedFor(hospitalId, encounter.getId()) : null;
        for (List<InvoiceItem> read : java.util.Arrays.asList(inWindow, counted)) {
            for (InvoiceItem line : read == null ? List.<InvoiceItem>of() : read) {
                if (line.getBillingInvoice() != null && locked.contains(line.getBillingInvoice().getId())) {
                    found.putIfAbsent(line.getId(), line);
                }
            }
        }
        return List.copyOf(found.values());
    }

    private static void addAll(java.util.Set<UUID> into, List<UUID> ids) {
        if (ids != null) {
            into.addAll(ids);
        }
    }

    /** What the credit notes in force took off each of these lines; empty when none can be read. */
    private java.util.Map<UUID, BigDecimal> creditedOf(List<InvoiceItem> lines) {
        if (adjustmentRepository == null || lines.isEmpty()) {
            return java.util.Map.of();
        }
        java.util.Map<UUID, BigDecimal> credited = adjustmentRepository.creditNotesByInvoiceItem(
            lines.stream().map(InvoiceItem::getId).filter(java.util.Objects::nonNull).toList());
        return credited != null ? credited : java.util.Map.of();
    }

    /**
     * QA r127: records each of {@code counted} as counted for this visit. Returns the lines that could NOT be
     * recorded (another visit's checkout took them first): the caller must not count those.
     */
    private List<InvoiceItem> countForVisit(List<InvoiceItem> counted, UUID hospitalId, UUID encounterId) {
        List<InvoiceItem> taken = new java.util.ArrayList<>();
        for (InvoiceItem line : counted) {
            if (itemRepository == null || line.getId() == null
                    || itemRepository.countForEncounter(line.getId(), hospitalId, encounterId) != 1) {
                taken.add(line);
            }
        }
        return taken;
    }

    /**
     * Review of #1947: a line recorded for this visit while the sharing was being settled, which the final sharing
     * does not count, is released: left recorded, it could never be counted for the visit it does belong to.
     */
    void releaseNoLongerCounted(java.util.Collection<InvoiceItem> recordedNow, List<InvoiceItem> counted,
                                UUID hospitalId, UUID encounterId) {
        for (InvoiceItem line : recordedNow) {
            if (itemRepository != null && line.getId() != null && !counted.contains(line)) {
                itemRepository.releaseFromEncounter(line.getId(), hospitalId, encounterId);
            }
        }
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
