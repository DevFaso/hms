package com.example.hms.service.billing;

import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r127: the note of a further draft named every earlier invoice of the visit, joined into one string, and was
 * written into a column of 2 048 characters. It now names the latest ten and counts the others.
 */
class CheckoutDraftNoteTest {

    /** {@code billing.billing_invoices.notes}. */
    private static final int NOTES_COLUMN = 2048;

    @BeforeEach
    void bundles() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
    }

    private static List<BillingInvoice> invoices(int count) {
        List<BillingInvoice> invoices = new ArrayList<>();
        for (int i = 1; i <= count; i++) {
            BillingInvoice invoice = BillingInvoice.builder()
                .invoiceNumber(String.format("TNM-2026-%06d", i)).build();
            invoice.setCreatedAt(LocalDateTime.of(2026, 12, 1, 8, 0).plusMinutes(i));
            invoices.add(invoice);
        }
        // Handed over in no particular order.
        java.util.Collections.reverse(invoices);
        return invoices;
    }

    @Test
    void aVisitWithNothingInvoicedKeepsThePlainNote() {
        BillingText note = EncounterCheckoutChargeListener.draftNote("ENC-1", List.of());

        assertThat(note.code()).isEqualTo(EncounterCheckoutChargeListener.DRAFT_NOTE_CODE);
        assertThat(note.args()).hasSize(1);
    }

    @Test
    void upToTenEarlierInvoicesAreAllNamedOldestFirst() {
        BillingText note = EncounterCheckoutChargeListener.draftNote("ENC-1", invoices(10));

        assertThat(note.code()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_CODE);
        assertThat(note.args().get(1).value()).startsWith("TNM-2026-000001, TNM-2026-000002")
            .endsWith("TNM-2026-000010");
    }

    @Test
    void pastTenTheLatestAreNamedAndTheOthersCounted() {
        BillingText note = EncounterCheckoutChargeListener.draftNote("ENC-1", invoices(14));

        assertThat(note.code()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_MORE_CODE);
        assertThat(note.args().get(1).value()).startsWith("TNM-2026-000005, ").endsWith("TNM-2026-000014")
            .doesNotContain("TNM-2026-000004");
        assertThat(note.args().get(2).value()).isEqualTo("4");
        assertThat(note.french()).contains("TNM-2026-000014 et 4 autre(s) facture(s)");
    }

    /** The guard: whatever the number of earlier invoices, the note fits its column in every language. */
    @Test
    void theNoteFitsItsColumnWhateverTheNumberOfEarlierInvoices() {
        for (int count : new int[] {1, 10, 11, 150, 5000}) {
            BillingText note = EncounterCheckoutChargeListener.draftNote("ENC-20261231-ABCDEF", invoices(count));

            assertThat(note.french().length()).as("%d invoices, the stored French copy", count)
                .isLessThan(NOTES_COLUMN / 4);
            for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
                String shown = BillingTextRenderer.render(locale, note.code(), note.argsJson(), note.french());
                assertThat(shown).as("%d invoices, %s", count, locale).doesNotContain("{")
                    .contains("ENC-20261231-ABCDEF").hasSizeLessThan(NOTES_COLUMN / 4);
            }
        }
    }

    /** An invoice with no number yet is not named; with none to name, the note still says care was invoiced. */
    @Test
    void earlierInvoicesWithoutANumberAreNotNamed() {
        BillingText note = EncounterCheckoutChargeListener.draftNote("ENC-1",
            List.of(BillingInvoice.builder().build()));

        assertThat(note.code()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_CODE);
        assertThat(note.args().get(1).value()).isEqualTo("—");
    }

    /**
     * QA r128: a checkout that added its lines to a draft the visit already had left the draft's note alone, so an
     * invoice counted beside the visit was named on a new draft and not on an existing one.
     */
    @Test
    void anExistingDraftIsNotedAsANewOneWouldBe() {
        List<BillingInvoice> earlier = invoices(2);
        BillingInvoice draft = BillingInvoice.builder().invoiceNumber("TNM-2026-000900").build();
        draft.setId(java.util.UUID.randomUUID());
        BillingText plain = EncounterCheckoutChargeListener.draftNote("ENC-1", List.of());
        draft.setNotes(plain.french());
        draft.setNotesCode(plain.code());
        draft.setNotesArgs(plain.argsJson());
        List<BillingInvoice> withItself = new ArrayList<>(earlier);
        withItself.add(draft);

        EncounterCheckoutChargeListener.renoteExistingDraft(draft, "ENC-1", withItself);

        BillingText asNew = EncounterCheckoutChargeListener.draftNote("ENC-1", earlier);
        assertThat(draft.getNotesCode()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_CODE);
        assertThat(draft.getNotes()).isEqualTo(asNew.french()).contains("TNM-2026-000001", "TNM-2026-000002")
            .as("a draft does not name itself").doesNotContain("TNM-2026-000900");
        assertThat(draft.getNotesArgs()).isEqualTo(asNew.argsJson());
    }

    @Test
    void aDraftWithNoNoteGetsOneAndATypedOrForeignNoteIsKept() {
        BillingInvoice blank = BillingInvoice.builder().build();
        EncounterCheckoutChargeListener.renoteExistingDraft(blank, "ENC-1", invoices(1));
        assertThat(blank.getNotesCode()).isEqualTo(EncounterCheckoutChargeListener.FURTHER_DRAFT_NOTE_CODE);

        BillingInvoice typed = BillingInvoice.builder().notes("Typed at the till").build();
        EncounterCheckoutChargeListener.renoteExistingDraft(typed, "ENC-1", invoices(1));
        assertThat(typed.getNotes()).isEqualTo("Typed at the till");
        assertThat(typed.getNotesCode()).isNull();

        BillingInvoice birth = BillingInvoice.builder().notes("x").notesCode("billing.delivery.draftNote").build();
        EncounterCheckoutChargeListener.renoteExistingDraft(birth, "ENC-1", invoices(1));
        assertThat(birth.getNotesCode()).isEqualTo("billing.delivery.draftNote");
    }

    /** QA r128: the note of a draft opened for care an invoice no longer covers reads in the three languages. */
    @Test
    void theNoteOfCareNoLongerCoveredNamesTheInvoiceInEveryLanguage() {
        BillingText note = EncounterCheckoutChargeListener.noLongerCoveredNote("ENC-1", invoices(1));

        assertThat(note.code()).isEqualTo(EncounterCheckoutChargeListener.NO_LONGER_COVERED_NOTE_CODE);
        assertThat(note.french()).contains("ENC-1", "TNM-2026-000001", "ne couvre plus");
        for (Locale locale : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.forLanguageTag("es"))) {
            assertThat(BillingTextRenderer.render(locale, note.code(), note.argsJson(), note.french()))
                .as(locale.toString()).contains("ENC-1", "TNM-2026-000001").doesNotContain("billing.checkout");
        }
        assertThat(EncounterCheckoutChargeListener.noLongerCoveredNote("ENC-1", invoices(5000)).french().length())
            .isLessThan(NOTES_COLUMN / 4);
    }
}
