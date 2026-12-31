package com.example.hms.service.billing;

import com.example.hms.enums.CountedCareRechargeReason;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.CountedCareRecharge;
import com.example.hms.model.InvoiceAdjustment;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.CountedCareRechargeRepository;
import com.example.hms.repository.InvoiceAdjustmentRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.utility.TransactionCallbacks;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * QA r128 (left open by #1947): care a checkout counted as already billed on an invoice that names no visit went
 * unbilled, with no warning and on no list, when that invoice stopped billing it AFTER the checkout. Cancelled
 * before the checkout, the care was billed; cancelled after, nothing looked at the visit again.
 *
 * <p>A line counted for a visit ({@code InvoiceItem.countedForEncounterId}) stops counting in two ways, and only
 * these two: an issued invoice takes no other change (its lines, its visit, its patient and its hospital are
 * locked once it is issued; it never returns to a draft and is never deleted; a discount or a waiver takes no act
 * off a line, and a refund leaves the invoice issued):
 * <ol>
 *   <li>its invoice is cancelled ({@link #afterCancelled});</li>
 *   <li>a credit note takes acts off it, all of them or some ({@link #actsCounted} before the credit note is
 *       written, {@link #afterCredited} once it is).</li>
 * </ol>
 * Whoever does either asks here, under the invoice's lock. Once that write commits, the visit is charged for the
 * care the line no longer covers ({@link EncounterCheckoutChargeListener#chargeNoLongerCounted}): on the visit's
 * draft, or on a further draft whose note names the invoice. Never twice: only what the visit has left to bill
 * now, less what it had left before, and the charge is shared out against every live invoice as a checkout's is.
 *
 * <p>After the commit and in its own transaction, as the checkout's own charge is: the charge takes the visit's
 * lock and then the invoices', the order of a checkout, which the cancelling transaction (it holds the invoice)
 * could not take without waiting on a checkout that waits on it.
 *
 * <p>Review of #1949: the charge owed is WRITTEN with the cancellation or the credit note
 * ({@link CountedCareRecharge}, V830), and stamped in the transaction that charges the visit. A charge that fails,
 * or a server that stops between the two commits, leaves the row owed: {@link #chargeOwed} makes the charge again
 * ({@code CountedCareRechargeScheduler}), until it holds. It used to be a log line, and the care was billed
 * nowhere. Never twice here either: whoever charges locks the visit's owed rows first, so a second charge waits,
 * reads none and bills nothing; and the charge itself bills only what the visit has left.
 *
 * <p>A line that stopped counting does not start again. A cancelled invoice is never reissued; a credit note that
 * took acts off a counted line is not reversed ({@link #requireReversalBillsNothingTwice}): the visit was charged
 * for that care, or is owed the charge, and the line billing it again would bill it twice.
 *
 * <p>{@code CountedCareGuardTest} fails when an invoice is cancelled, a credit note written or an adjustment
 * reversed without asking.
 */
@Slf4j
@Component
public class CountedCare {

    /** A credit note that took care off a counted line is not reversed: the visit bills that care now. */
    public static final String REVERSAL_REFUSED = "billing.adjustment.reversalCareRebilled";
    /** The charge that follows the commit has had its time before the sweep makes it. */
    static final Duration SETTLED_AFTER = Duration.ofMinutes(2);
    /** A charge that failed is not tried again sooner. */
    static final Duration RETRY_AFTER = Duration.ofMinutes(15);

    private final InvoiceItemRepository itemRepository;
    private final InvoiceAdjustmentRepository adjustmentRepository;
    private final EncounterCheckoutChargeListener checkoutCharge;
    private final CountedCareRechargeRepository recharges;
    /** The charge's own transaction, as a checkout's is. */
    private final TransactionTemplate chargeTx;

    public CountedCare(InvoiceItemRepository itemRepository, InvoiceAdjustmentRepository adjustmentRepository,
                       EncounterCheckoutChargeListener checkoutCharge, CountedCareRechargeRepository recharges,
                       PlatformTransactionManager transactionManager) {
        this.itemRepository = itemRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.checkoutCharge = checkoutCharge;
        this.recharges = recharges;
        this.chargeTx = new TransactionTemplate(transactionManager);
        this.chargeTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /**
     * The invoice is being cancelled (its lock is held): every line of it counted for a visit stops counting. The
     * check-in copay and an invoice of a visit carry no such line.
     */
    public List<UUID> afterCancelled(BillingInvoice invoice) {
        if (invoice == null || invoice.getId() == null || invoice.getHospital() == null) {
            return List.of();
        }
        List<InvoiceItem> counted = itemRepository.findCountedLinesOfInvoice(invoice.getId());
        if (counted == null || counted.isEmpty()) {
            return List.of();
        }
        Map<UUID, BigDecimal> credited = adjustmentRepository.creditNotesByInvoiceItem(
            counted.stream().map(InvoiceItem::getId).toList());
        Map<UUID, Map<UUID, Integer>> byVisit = new LinkedHashMap<>();
        for (InvoiceItem line : counted) {
            int acts = actsOf(line, credited == null ? null : credited.get(line.getId()));
            if (acts > 0) {
                byVisit.computeIfAbsent(line.getCountedForEncounterId(), visit -> new LinkedHashMap<>())
                    .put(line.getId(), acts);
            }
        }
        chargeOnceCommitted(invoice.getHospital().getId(), byVisit);
        return List.copyOf(byVisit.keySet());
    }

    /**
     * The acts a line counted for a visit bills now, asked BEFORE a credit note is written on it; null for a line
     * no visit counted (nothing to ask afterwards).
     */
    public Integer actsCounted(InvoiceItem line) {
        if (line == null || line.getId() == null || line.getCountedForEncounterId() == null) {
            return null;
        }
        Map<UUID, BigDecimal> credited = adjustmentRepository.creditNotesByInvoiceItem(List.of(line.getId()));
        return actsOf(line, credited == null ? null : credited.get(line.getId()));
    }

    /**
     * The credit note is written (and flushed): when the line bills fewer acts than {@code actsBefore}
     * ({@link #actsCounted}), the visit it was counted for is charged for the difference.
     */
    public List<UUID> afterCredited(BillingInvoice invoice, InvoiceItem line, Integer actsBefore) {
        if (actsBefore == null || invoice == null || invoice.getHospital() == null || line == null) {
            return List.of();
        }
        Integer now = actsCounted(line);
        if (now == null || now >= actsBefore) {
            return List.of();
        }
        chargeOnceCommitted(invoice.getHospital().getId(),
            Map.of(line.getCountedForEncounterId(), Map.of(line.getId(), actsBefore)));
        return List.of(line.getCountedForEncounterId());
    }

    /**
     * Running-app check of #1949: an invoice naming no visit has just been issued (its lock is held). When the
     * patient has a visit that was charged for care a counted line stopped billing, this invoice may be the
     * corrected one the cashier issues after the cancellation: what it bills must not stay billable on the
     * visit's draft too. The work is written here, with the issue, and done once it commits
     * ({@link EncounterCheckoutChargeListener#takeOffDraftWhatIsBilledElsewhere}); like a charge owed, it is done
     * again until it holds. Issued BEFORE the cancellation, the corrected invoice is counted by the charge itself.
     */
    public void afterIssued(BillingInvoice invoice) {
        if (invoice == null || invoice.getId() == null || invoice.getHospital() == null
                || invoice.getPatient() == null || invoice.getEncounter() != null || invoice.isCheckInCopay()
                || Boolean.TRUE.equals(invoice.getDeliveryCharge()) || invoice.getInvoiceItems() == null) {
            return;
        }
        UUID line = invoice.getInvoiceItems().stream()
            .filter(item -> item.getId() != null && item.getSourceOrderId() == null)
            .map(InvoiceItem::getId).sorted().findFirst().orElse(null);
        if (line == null) {
            return;
        }
        UUID hospitalId = invoice.getHospital().getId();
        for (UUID visitId : recharges.findVisitsChargedOfPatient(hospitalId, invoice.getPatient().getId())) {
            recharges.save(CountedCareRecharge.builder().hospitalId(hospitalId).encounterId(visitId)
                .invoiceItemId(line).actsBefore(0).reason(CountedCareRechargeReason.BILLED_ELSEWHERE).build());
            recharges.flush();
            TransactionCallbacks.afterCommit(() -> chargeOwed(hospitalId, visitId));
        }
    }

    /**
     * Review of #1949: a credit note is about to be reversed (its invoice's lock is held). Refused when the reversal
     * would give a line counted for a visit acts back: when the credit note took them off, the visit was charged for
     * that care (or is owed the charge), so the line and the visit's invoice would both bill it. The cashier
     * leaves the credit note and bills on a new invoice what is really owed.
     *
     * <p>A credit note that took no act off (part of an act's price) is reversed as before, and so is one on a line
     * no visit counted.
     */
    public void requireReversalBillsNothingTwice(InvoiceAdjustment creditNote) {
        InvoiceItem line = creditNote == null ? null : creditNote.getInvoiceItem();
        if (line == null || line.getId() == null || line.getCountedForEncounterId() == null) {
            return;
        }
        Map<UUID, BigDecimal> byLine = adjustmentRepository.creditNotesByInvoiceItem(List.of(line.getId()));
        BigDecimal credited = byLine == null || byLine.get(line.getId()) == null
            ? BigDecimal.ZERO : byLine.get(line.getId());
        BigDecimal givenBack = creditNote.getAmount() == null ? BigDecimal.ZERO : creditNote.getAmount();
        int now = actsOf(line, credited);
        int reversed = actsOf(line, credited.subtract(givenBack).max(BigDecimal.ZERO));
        if (reversed > now) {
            log.info("Credit note {} not reversed: line {} was counted for visit {}, which bills that care now",
                creditNote.getId(), line.getId(), line.getCountedForEncounterId());
            throw new BusinessException(REVERSAL_REFUSED);
        }
    }

    /**
     * The charge each visit is owed, written in this transaction (the cancellation's, the credit note's), then made
     * once it commits.
     */
    private void chargeOnceCommitted(UUID hospitalId, Map<UUID, Map<UUID, Integer>> byVisit) {
        byVisit.forEach((visitId, actsBefore) -> {
            actsBefore.forEach((lineId, acts) -> recharges.save(CountedCareRecharge.builder()
                .hospitalId(hospitalId).encounterId(visitId).invoiceItemId(lineId).actsBefore(acts).build()));
            recharges.flush();
            log.info("Visit {}: {} line(s) counted for it stopped counting; the care is charged once this commits",
                visitId, actsBefore.size());
            TransactionCallbacks.afterCommit(() -> chargeOwed(hospitalId, visitId));
        });
    }

    /**
     * Charges one visit for what it is owed, in the charge's own transaction, and stamps the rows in that same
     * transaction: both hold, or neither. Never thrown: a failure is logged (ids only) and counted on the rows,
     * which stay owed.
     *
     * @return false when the charge failed
     */
    public boolean chargeOwed(UUID hospitalId, UUID visitId) {
        try {
            chargeTx.executeWithoutResult(status -> {
                // The owed rows first, locked: a second charge of the visit waits here and then reads none.
                List<CountedCareRecharge> owed = recharges.lockOwed(hospitalId, visitId);
                if (owed.isEmpty()) {
                    return;
                }
                // A line owed twice (two credit notes) is read as it stood before the first.
                Map<UUID, Integer> actsBefore = new LinkedHashMap<>();
                owed.stream().filter(row -> row.getReason() == CountedCareRechargeReason.STOPPED)
                    .forEach(row -> actsBefore.merge(row.getInvoiceItemId(), row.getActsBefore(), Math::max));
                if (!actsBefore.isEmpty()) {
                    checkoutCharge.chargeNoLongerCounted(visitId, hospitalId, actsBefore);
                }
                // An invoice naming no visit issued since: what it bills leaves the visit's draft.
                if (owed.stream().anyMatch(row -> row.getReason() == CountedCareRechargeReason.BILLED_ELSEWHERE)) {
                    checkoutCharge.takeOffDraftWhatIsBilledElsewhere(visitId, hospitalId);
                }
                LocalDateTime at = LocalDateTime.now(ZoneId.systemDefault());
                owed.forEach(row -> row.setChargedAt(at));
                recharges.saveAll(owed);
            });
            return true;
        } catch (RuntimeException ex) {
            log.error("Visit {} at hospital {}: care an invoice naming no visit stopped covering was NOT billed "
                + "again; it stays owed and is charged again: {}", visitId, hospitalId, ex.getClass().getSimpleName());
            try {
                chargeTx.executeWithoutResult(status ->
                    recharges.noteFailedAttempt(hospitalId, visitId, LocalDateTime.now(ZoneId.systemDefault())));
            } catch (RuntimeException again) {
                log.error("Visit {} at hospital {}: the failed charge could not be counted: {}", visitId, hospitalId,
                    again.getClass().getSimpleName());
            }
            return false;
        }
    }

    /**
     * The sweep: every visit still owed a charge its own after-commit run did not make (it failed, or the server
     * stopped before it ran) is charged, each on its own.
     *
     * @return how many visits were charged
     */
    public int chargeAllOwed(LocalDateTime now) {
        int charged = 0;
        for (Object[] visit : recharges.findVisitsOwed(now.minus(SETTLED_AFTER), now.minus(RETRY_AFTER))) {
            if (chargeOwed((UUID) visit[0], (UUID) visit[1])) {
                charged++;
            }
        }
        return charged;
    }

    private static int actsOf(InvoiceItem line, BigDecimal credited) {
        Integer acts = LineAfterCredits.of(line, credited).acts();
        return acts != null ? Math.max(acts, 0) : 1;
    }
}
