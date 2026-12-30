package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

/**
 * Owner decision 2026-12-15: ONE patient invoice per delivery episode. A delivering mother got two drafts for the
 * same stay: the birth fee (opened when the delivery is recorded, {@code DeliveryChargeService}) and the stay's
 * lines (opened at discharge, {@link EncounterCheckoutChargeListener}). Both automatic charges now ask this class
 * for the episode's invoice that can still take a line, and add their lines to it.
 *
 * <p><b>The episode</b> is the stay's own visit: the inpatient encounter of the admission, the one the birth charge
 * is raised on (QA R97-38, {@code LabourStayLink}) and the one {@link ConsultationFeeDecision} reads the stay from
 * ({@code Encounter.admissionId}). An episode with no linked stay has no visit, so its charges keep their own
 * invoice, as before.
 *
 * <p><b>Can still take a line</b>: a DRAFT of the same patient with nothing paid on it, never the check-in copay
 * (folded into the visit invoice when that is issued). An issued, part-paid, paid or cancelled invoice is never
 * reopened: a charge that comes after the episode's invoice was issued follows the existing rule for it (the birth
 * charge then opens its own invoice beside the visit invoice, QA R97-38; checkout bills what no live invoice
 * bills yet on a further draft, QA r126 A-01). The visit invoice is preferred to a birth charge's own draft, and the oldest draft first.
 *
 * <p>A draft whose total is not the sum of its lines (a cashier's amount typed with no line) is never taken: adding
 * a line recomputes the total from the lines, which would lose that amount. Such a visit gets its own invoice.
 *
 * <p><b>Locking.</b> A caller first locks the visit ({@link #lockEpisode}) and holds it, in its own transaction,
 * through the look-up and the creation of an invoice: the birth charge and the checkout both run after their commit,
 * and without it each could find no invoice and open one. The draft found is then locked and re-read, so a cashier
 * issuing it at the same moment is seen, and is checked again (same visit, status, copay, payment, patient, total).
 */
@Component
public class EpisodeInvoice {

    private final BillingInvoiceRepository invoiceRepository;
    private final EncounterRepository encounterRepository;

    /** Null only in a hand-built unit test (the lock is then taken without the re-read). */
    private jakarta.persistence.EntityManager entityManager;

    public EpisodeInvoice(BillingInvoiceRepository invoiceRepository, EncounterRepository encounterRepository) {
        this.invoiceRepository = invoiceRepository;
        this.encounterRepository = encounterRepository;
    }

    /**
     * Locks the episode's visit row until the caller's transaction ends. Called before any look-up of the visit's
     * invoices; a null visit (an episode with no linked stay) has nothing to lock.
     */
    public void lockEpisode(Encounter visit) {
        if (visit != null && visit.getId() != null) {
            // Owner decision 2026-12-12 (one consultation fee per episode): the admission the visit belongs to (its
            // stay) or led to (V690) is locked first, so every charge of the admission's episode runs one at a time,
            // whether or not it reaches the consultation decision. Admission before visit: the order a discharge
            // writes them in, so the two never wait on each other.
            java.util.UUID episodeId = visit.getAdmissionId() != null ? visit.getAdmissionId()
                : visit.getLedToAdmissionId();
            if (episodeId != null && admissionRepository != null) {
                admissionRepository.lockById(episodeId);
            }
            encounterRepository.lockById(visit.getId());
        }
    }

    /** The episode lock's admission row; setter-injected, null in a hand-built unit test. */
    private com.example.hms.repository.AdmissionRepository admissionRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAdmissionRepository(com.example.hms.repository.AdmissionRepository admissionRepository) {
        this.admissionRepository = admissionRepository;
    }

    @jakarta.persistence.PersistenceContext
    void setEntityManager(jakarta.persistence.EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    /** The episode's draft that can still take a line, locked; empty when there is none. */
    public Optional<BillingInvoice> openDraftOf(Encounter visit) {
        if (visit == null || visit.getId() == null || visit.getPatient() == null) {
            return Optional.empty();
        }
        Optional<BillingInvoice> candidate = invoiceRepository
            .findByEncounter_IdAndStatusNot(visit.getId(), InvoiceStatus.CANCELLED).stream()
            .filter(invoice -> takesLines(invoice, visit))
            // The visit invoice first (false sorts first), then the oldest draft.
            .min(Comparator.comparing(BillingInvoice::isBesideTheVisitInvoice)
                .thenComparing(BillingInvoice::getCreatedAt, Comparator.nullsLast(Comparator.naturalOrder())));
        if (candidate.isEmpty() || candidate.get().getId() == null) {
            return candidate;
        }
        BillingInvoice locked = invoiceRepository.findLockedById(candidate.get().getId()).orElse(null);
        if (locked != null && entityManager != null) {
            // The list read above put the draft in the session; the locking query hands that instance back as it
            // was before the wait, so it is re-read under the lock.
            entityManager.refresh(locked);
        }
        return locked != null && takesLines(locked, visit) ? Optional.of(locked) : Optional.empty();
    }

    /**
     * A draft of this visit and its patient, with nothing paid, that is not the check-in copay, and whose total is the
     * sum of its lines.
     */
    static boolean takesLines(BillingInvoice invoice, Encounter visit) {
        return invoice.getEncounter() != null && Objects.equals(invoice.getEncounter().getId(), visit.getId())
            && invoice.getStatus() == InvoiceStatus.DRAFT
            && !invoice.isCheckInCopay()
            && (invoice.getAmountPaid() == null || invoice.getAmountPaid().signum() == 0)
            && invoice.getPatient() != null
            && Objects.equals(invoice.getPatient().getId(), visit.getPatient().getId())
            && totalIsItsLines(invoice);
    }

    /** Whether the invoice's total is the sum of its lines, so adding a line (which recomputes it) loses nothing. */
    static boolean totalIsItsLines(BillingInvoice invoice) {
        BigDecimal lines = BigDecimal.ZERO;
        if (invoice.getInvoiceItems() != null) {
            for (com.example.hms.model.InvoiceItem item : invoice.getInvoiceItems()) {
                BigDecimal line = item.getTotalPrice();
                if (line == null && item.getUnitPrice() != null && item.getQuantity() != null) {
                    line = item.getUnitPrice().multiply(BigDecimal.valueOf(item.getQuantity()));
                }
                lines = lines.add(line != null ? line : BigDecimal.ZERO);
            }
        }
        BigDecimal total = invoice.getTotalAmount() != null ? invoice.getTotalAmount() : BigDecimal.ZERO;
        return total.compareTo(lines) == 0;
    }
}
