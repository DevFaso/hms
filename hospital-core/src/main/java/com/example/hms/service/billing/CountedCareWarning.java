package com.example.hms.service.billing;

import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.InvoiceAdjustmentRepository;
import com.example.hms.repository.InvoiceItemRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * QA r128 (left open by #1947): care a checkout counted as already billed on an invoice that names no visit
 * ({@code InvoiceItem.countedForEncounterId}) may be billed nowhere once that invoice is cancelled, or a credit
 * note takes acts off its line, AFTER the checkout. Nothing said so.
 *
 * <p>This only WARNS the cashier who cancels or credits: the answer names the closed visits the invoice's lines
 * were counted for, and the screen says to check that their care is still billed. It does not decide whether
 * another invoice bills the care: it reads the counted lines of this invoice and the visits' codes, nothing
 * else. Nothing is written, nothing is locked, no invoice is opened or changed, and the care is on no list of
 * care to bill.
 *
 * <p>The reads run in a read-only transaction of their own, and whatever they throw is logged and answered
 * with no warning: a warning that cannot be read never fails the cancellation or the credit note, nor marks
 * their transaction for rollback. They read committed rows, so the credit note being written (not committed
 * yet) is given by the caller.
 */
@Slf4j
@Component
public class CountedCareWarning {

    private final InvoiceItemRepository itemRepository;
    private final InvoiceAdjustmentRepository adjustmentRepository;
    private final EncounterRepository encounterRepository;
    private final TransactionTemplate readAlone;

    public CountedCareWarning(InvoiceItemRepository itemRepository, InvoiceAdjustmentRepository adjustmentRepository,
                              EncounterRepository encounterRepository,
                              PlatformTransactionManager transactionManager) {
        this.itemRepository = itemRepository;
        this.adjustmentRepository = adjustmentRepository;
        this.encounterRepository = encounterRepository;
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        template.setReadOnly(true);
        this.readAlone = template;
    }

    /**
     * The invoice has just been cancelled: the codes, sorted, of the closed visits its lines were counted for,
     * for each line that still billed an act. Empty for an invoice with no such line (a visit's own invoice, a
     * check-in copay).
     */
    public List<String> afterCancelled(BillingInvoice invoice) {
        if (invoice == null || invoice.getId() == null || invoice.getHospital() == null) {
            return List.of();
        }
        UUID invoiceId = invoice.getId();
        UUID hospitalId = invoice.getHospital().getId();
        return orNone(() -> {
            List<InvoiceItem> counted = itemRepository.findCountedLinesOfInvoice(invoiceId);
            if (counted == null || counted.isEmpty()) {
                return List.<String>of();
            }
            Map<UUID, BigDecimal> credited = adjustmentRepository.creditNotesByInvoiceItem(
                counted.stream().map(InvoiceItem::getId).toList());
            Set<UUID> visits = new LinkedHashSet<>();
            for (InvoiceItem line : counted) {
                if (actsOf(line, credited != null ? credited.get(line.getId()) : null) > 0) {
                    visits.add(line.getCountedForEncounterId());
                }
            }
            return codesOfClosed(visits, hospitalId);
        });
    }

    /**
     * The acts a line counted for a visit bills, asked BEFORE a credit note is written on it; null for a line no
     * visit counted, or when it cannot be read (nothing to ask afterwards).
     */
    public Integer actsCounted(InvoiceItem line) {
        if (line == null || line.getId() == null || line.getCountedForEncounterId() == null) {
            return null;
        }
        try {
            return readAlone.execute(status -> actsOf(line, creditedBefore(line.getId())));
        } catch (RuntimeException failure) {
            log.warn("counted-care warning not read for line {}", line.getId(), failure);
            return null;
        }
    }

    /**
     * A credit note of {@code amount} is being written on the line: when it leaves the line billing fewer acts
     * than {@code actsBefore} ({@link #actsCounted}), the code of the visit the line was counted for, if closed.
     */
    public List<String> afterCredited(BillingInvoice invoice, InvoiceItem line, Integer actsBefore,
                                      BigDecimal amount) {
        if (actsBefore == null || amount == null || invoice == null || invoice.getHospital() == null
                || line == null || line.getId() == null || line.getCountedForEncounterId() == null) {
            return List.of();
        }
        UUID hospitalId = invoice.getHospital().getId();
        UUID visitId = line.getCountedForEncounterId();
        return orNone(() -> {
            BigDecimal before = creditedBefore(line.getId());
            int now = actsOf(line, (before != null ? before : BigDecimal.ZERO).add(amount));
            return now < actsBefore ? codesOfClosed(List.of(visitId), hospitalId) : List.<String>of();
        });
    }

    /** What the committed credit notes took off the line; the one being written is not among them. */
    private BigDecimal creditedBefore(UUID lineId) {
        Map<UUID, BigDecimal> credited = adjustmentRepository.creditNotesByInvoiceItem(List.of(lineId));
        return credited != null ? credited.get(lineId) : null;
    }

    /** A visit still open is not named: its own checkout reads the lines as they then stand. */
    private List<String> codesOfClosed(Collection<UUID> visitIds, UUID hospitalId) {
        TreeSet<String> codes = new TreeSet<>();
        for (UUID visitId : visitIds) {
            Encounter visit = encounterRepository.findByIdAndHospital_Id(visitId, hospitalId).orElse(null);
            if (visit != null && visit.getCode() != null && visit.getStatus() != null
                    && visit.getStatus().isClosed()) {
                codes.add(visit.getCode());
            }
        }
        return List.copyOf(codes);
    }

    private List<String> orNone(Supplier<List<String>> read) {
        try {
            List<String> codes = readAlone.execute(status -> read.get());
            return codes != null ? codes : List.of();
        } catch (RuntimeException failure) {
            log.warn("counted-care warning not read", failure);
            return List.of();
        }
    }

    private static int actsOf(InvoiceItem line, BigDecimal credited) {
        Integer acts = LineAfterCredits.of(line, credited).acts();
        return acts != null ? Math.max(acts, 0) : 1;
    }
}
