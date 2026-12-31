package com.example.hms.service.billing;

import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.InvoiceAdjustmentRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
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
 * could not take without waiting on a checkout that waits on it. A charge that fails is logged as an error with
 * the ids; the cancellation or the credit note stands.
 *
 * <p>{@code CountedCareGuardTest} fails when an invoice is cancelled, or a credit note written, without asking.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class CountedCare {

    private final InvoiceItemRepository itemRepository;
    private final InvoiceAdjustmentRepository adjustmentRepository;
    private final EncounterCheckoutChargeListener checkoutCharge;

    /**
     * The invoice is being cancelled (its lock is held): every line of it counted for a visit stops counting. The
     * check-in copay and an invoice of a visit carry no such line.
     */
    public void afterCancelled(BillingInvoice invoice) {
        if (invoice == null || invoice.getId() == null || invoice.getHospital() == null) {
            return;
        }
        List<InvoiceItem> counted = itemRepository.findCountedLinesOfInvoice(invoice.getId());
        if (counted == null || counted.isEmpty()) {
            return;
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
    public void afterCredited(BillingInvoice invoice, InvoiceItem line, Integer actsBefore) {
        if (actsBefore == null || invoice == null || invoice.getHospital() == null || line == null) {
            return;
        }
        Integer now = actsCounted(line);
        if (now == null || now >= actsBefore) {
            return;
        }
        chargeOnceCommitted(invoice.getHospital().getId(),
            Map.of(line.getCountedForEncounterId(), Map.of(line.getId(), actsBefore)));
    }

    private void chargeOnceCommitted(UUID hospitalId, Map<UUID, Map<UUID, Integer>> byVisit) {
        byVisit.forEach((visitId, actsBefore) -> {
            log.info("Visit {}: {} line(s) counted for it stopped counting; the care is charged once this commits",
                visitId, actsBefore.size());
            TransactionCallbacks.afterCommit(
                () -> checkoutCharge.chargeNoLongerCountedAfterCommit(visitId, hospitalId, actsBefore));
        });
    }

    private static int actsOf(InvoiceItem line, BigDecimal credited) {
        Integer acts = LineAfterCredits.of(line, credited).acts();
        return acts != null ? Math.max(acts, 0) : 1;
    }
}
