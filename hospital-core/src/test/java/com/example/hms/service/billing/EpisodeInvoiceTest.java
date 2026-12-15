package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Patient;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Owner decision 2026-12-15: the episode's draft an automatic charge may add lines to, and only that one. */
class EpisodeInvoiceTest {

    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final EpisodeInvoice episodeInvoice = new EpisodeInvoice(invoices, encounters);

    private Encounter visit;

    @BeforeEach
    void setUp() {
        Patient mother = new Patient();
        mother.setId(UUID.randomUUID());
        visit = new Encounter();
        visit.setId(UUID.randomUUID());
        visit.setPatient(mother);
    }

    private BillingInvoice draftOn(Encounter on) {
        BillingInvoice draft = BillingInvoice.builder().patient(visit.getPatient()).encounter(on)
            .status(InvoiceStatus.DRAFT).amountPaid(BigDecimal.ZERO).totalAmount(BigDecimal.ZERO).build();
        draft.setId(UUID.randomUUID());
        return draft;
    }

    private void found(BillingInvoice listed, BillingInvoice locked) {
        when(invoices.findByEncounter_IdAndStatusNot(visit.getId(), InvoiceStatus.CANCELLED)).thenReturn(List.of(listed));
        when(invoices.findLockedById(listed.getId())).thenReturn(Optional.of(locked));
    }

    @Test
    void aDraftWhoseTotalIsItsLinesIsTaken() {
        BillingInvoice draft = draftOn(visit);
        InvoiceItem line = InvoiceItem.builder().itemDescription("Hospitalisation").quantity(2)
            .unitPrice(new BigDecimal("5000")).totalPrice(new BigDecimal("10000")).build();
        line.setId(UUID.randomUUID());
        draft.addItem(line);
        found(draft, draft);

        assertThat(episodeInvoice.openDraftOf(visit)).containsSame(draft);
    }

    /**
     * Rex review of #1678 (P1): a cashier's draft of 10 000 F typed with no line. Adding the 25 000 F birth line would
     * recompute the total from the lines (25 000 F) and lose the 10 000 F; such a draft is never taken.
     */
    @Test
    void aDraftWhoseTotalIsNotItsLinesIsNeverTaken() {
        BillingInvoice typed = draftOn(visit);
        typed.setTotalAmount(new BigDecimal("10000"));
        found(typed, typed);

        assertThat(episodeInvoice.openDraftOf(visit)).isEmpty();
    }

    /** Rex review of #1678 (P2): after the lock and the re-read, a draft no longer on this visit is not taken. */
    @Test
    void aDraftMovedToAnotherVisitUnderTheLockIsNotTaken() {
        BillingInvoice listed = draftOn(visit);
        Encounter other = new Encounter();
        other.setId(UUID.randomUUID());
        BillingInvoice reRead = draftOn(other);
        reRead.setId(listed.getId());
        found(listed, reRead);

        assertThat(episodeInvoice.openDraftOf(visit)).isEmpty();
    }

    @Test
    void lockingTheEpisodeLocksTheVisitRow() {
        episodeInvoice.lockEpisode(visit);
        verify(encounters).lockById(visit.getId());
    }
}
