package com.example.hms.service.billing;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Review of #1775: one consultation fee per episode, and never none. A stay (or a later visit) billed without its
 * consultation relies on the invoice of the visit that has it (V742, {@link ConsultationFeeDecision}). That invoice is
 * not cancelled, deleted or moved to another visit, and its consultation line is not removed or rewritten, until the
 * one that relied on it bills a consultation itself: else nobody pays the fee.
 *
 * <p><b>Locking.</b> {@link #lockVisitOf} takes the row lock of the visit the fee is on, the one the decision takes
 * before it reads that visit's invoices. It comes before the invoice's own lock, the order a checkout uses. Whichever
 * runs second sees what the first one wrote.
 *
 * <p>{@code EpisodeFeeGuardCoverageTest} fails when an invoice is cancelled, or a line taken off, without asking here.
 */
@Component
@RequiredArgsConstructor
public class EpisodeFeeGuard {

    /** The consultation is the episode's fee; the visit billed without it has a draft to add one to. */
    static final String RELIED_ON_KEY = "billing.invoice.episodeFeeReliedOn";
    /** The same, but its invoices are issued and take no line: a further invoice is confirmed at its creation. */
    static final String RELIED_ON_ISSUED_KEY = "billing.invoice.episodeFeeReliedOnIssued";
    /** The same, but that visit has no live invoice: it had nothing else to bill, or its bill was cancelled. */
    static final String RELIED_ON_NO_INVOICE_KEY = "billing.invoice.episodeFeeReliedOnNoInvoice";
    /** An emergency visit's invoice with no consultation on it: it is why the other visit was billed none (rule 6). */
    static final String EMERGENCY_RELIED_ON_KEY = "billing.invoice.emergencyVisitReliedOn";
    static final String EMERGENCY_RELIED_ON_ISSUED_KEY = "billing.invoice.emergencyVisitReliedOnIssued";
    static final String EMERGENCY_RELIED_ON_NO_INVOICE_KEY = "billing.invoice.emergencyVisitReliedOnNoInvoice";

    private final EncounterRepository encounterRepository;
    private final BillingInvoiceRepository invoiceRepository;
    private final ConsultationFeeDecision consultationFee;

    /**
     * Locks the visit this invoice bills, until the caller's transaction ends. Called before the invoice is read, so
     * with the caller's hospital ({@code null} only for a super-admin in global view): the invoice of another hospital
     * locks nothing.
     */
    public void lockVisitOf(UUID invoiceId, UUID actingHospitalId) {
        (actingHospitalId == null ? invoiceRepository.findEncounterIdOf(invoiceId)
            : invoiceRepository.findEncounterIdOf(invoiceId, actingHospitalId)).ifPresent(encounterRepository::lockById);
    }

    /** The invoice is about to be cancelled, deleted, or moved off its visit. */
    public void requireInvoiceNotReliedOn(BillingInvoice invoice) {
        if (!isConsultationOn(invoice) && anotherInvoiceStands(invoice)) {
            // An emergency visit is the reason by being invoiced (rule 6): one live invoice of it is enough.
            return;
        }
        requireNotReliedOn(invoice, isConsultationOn(invoice), line -> line.getBillingInvoice() != null && line.getBillingInvoice().getId() != null
            && line.getBillingInvoice().getId().equals(invoice.getId()));
    }

    /** Whether the visit of this invoice has a consultation billed, on this invoice or another. */
    private boolean isConsultationOn(BillingInvoice invoice) {
        return invoice.getEncounter() != null && invoice.getEncounter().getId() != null
            && consultationFee.carriesALine(invoice.getEncounter().getId(), line -> isConsultation(line, invoice));
    }

    private boolean anotherInvoiceStands(BillingInvoice invoice) {
        return invoice.getEncounter() != null && invoice.getEncounter().getId() != null
            && invoiceRepository.findByEncounter_IdAndStatusNot(invoice.getEncounter().getId(), InvoiceStatus.CANCELLED)
                .stream().anyMatch(other -> !other.isBesideTheVisitInvoice()
                    && !java.util.Objects.equals(other.getId(), invoice.getId()));
    }

    /** Whether the line bills a consultation now: asked before and after an edit of the line. */
    public boolean isConsultation(InvoiceItem line, BillingInvoice invoice) {
        return invoice.getHospital() != null
            && BillingLineCategory.isConsultation(line, consultationFee.itemCategoryAt(invoice.getHospital().getId()));
    }

    /** The consultation line is about to be removed, or no longer bills a consultation. */
    public void requireLineNotReliedOn(InvoiceItem removed, BillingInvoice invoice) {
        // A line being rewritten no longer reads as one: the caller says it was.
        requireNotReliedOn(invoice, true, line -> line.getId() != null && line.getId().equals(removed.getId()));
    }

    /**
     * Whether removing the line leaves the episode with no consultation billed at all: this visit replaced the fee of
     * another one (V742), whose invoice no longer has it, and no other line here is one. Allowed, with a warning to the
     * cashier and a mark in the audit (review of #1775): refusing it would leave a wrong invoice with no way out.
     */
    public boolean isLastOfTheEpisode(InvoiceItem line, BillingInvoice invoice) {
        Encounter visit = invoice.getEncounter();
        return visit != null && visit.getConsultationFeeVisitId() != null && isConsultation(line, invoice)
            && !consultationFee.carriesALine(visit.getConsultationFeeVisitId(), other -> isConsultation(other, invoice))
            && !consultationFee.carriesALine(visit.getId(), other -> !java.util.Objects.equals(other.getId(), line.getId())
                && isConsultation(other, invoice));
    }

    private void requireNotReliedOn(BillingInvoice invoice, boolean consultation, Predicate<InvoiceItem> goes) {
        Encounter visit = invoice.getEncounter();
        if (visit == null || visit.getId() == null || invoice.getHospital() == null || invoice.isCheckInCopay()) {
            return;
        }
        // Taken already by lockVisitOf, unless the invoice was moved to this visit while that call waited.
        encounterRepository.lockById(visit.getId());
        UUID hospitalId = invoice.getHospital().getId();
        List<Encounter> waiting = encounterRepository
            .findByConsultationFeeVisitIdAndHospital_Id(visit.getId(), hospitalId).stream()
            .filter(relying -> billsNoConsultation(relying, hospitalId))
            .toList();
        if (waiting.isEmpty() || consultationFee.carriesALine(visit.getId(),
                line -> !goes.test(line) && isConsultation(line, invoice))) {
            return;
        }
        Encounter relying = waiting.get(0);
        List<InvoiceStatus> live = invoiceRepository.findByEncounter_Id(relying.getId()).stream()
            .filter(bill -> !bill.isCheckInCopay()).map(BillingInvoice::getStatus)
            .filter(status -> status != InvoiceStatus.CANCELLED).toList();
        throw new BusinessException(refusalKey(consultation, live), relying.getCode());
    }

    /** Why it is refused, and the way out the cashier has: add to the other visit's draft, else create an invoice. */
    private static String refusalKey(boolean consultation, List<InvoiceStatus> live) {
        if (live.contains(InvoiceStatus.DRAFT)) {
            return consultation ? RELIED_ON_KEY : EMERGENCY_RELIED_ON_KEY;
        }
        if (live.isEmpty()) {
            return consultation ? RELIED_ON_NO_INVOICE_KEY : EMERGENCY_RELIED_ON_NO_INVOICE_KEY;
        }
        return consultation ? RELIED_ON_ISSUED_KEY : EMERGENCY_RELIED_ON_ISSUED_KEY;
    }

    /**
     * Whether the visit that left its fee off still bills none. One that ended unseen or was cancelled owes none. One
     * whose invoices were all cancelled still does: a bill is cancelled to be corrected, the care was given.
     */
    private boolean billsNoConsultation(Encounter relying, UUID hospitalId) {
        if (EncounterStatus.ENDED_UNSEEN.contains(relying.getStatus())) {
            return false;
        }
        var itemCategory = consultationFee.itemCategoryAt(hospitalId);
        return !consultationFee.carriesALine(relying.getId(), line ->
            BillingLineCategory.isConsultation(line, itemCategory));
    }
}
