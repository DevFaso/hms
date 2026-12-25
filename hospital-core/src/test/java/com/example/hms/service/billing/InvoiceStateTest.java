package com.example.hms.service.billing;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.exception.ConflictException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.InvoiceItem;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** RT-H: what makes the state a tab was shown with an older one, and what does not. */
class InvoiceStateTest {

    private final InvoiceItem dressing = line("Pansement", 2, "1000.00");
    private final InvoiceItem suture = line("Suture", 1, "3000.00");
    private final List<com.example.hms.model.InvoiceAdjustment> standing = new java.util.ArrayList<>();
    private final BillingInvoice invoice = BillingInvoice.builder().status(InvoiceStatus.DRAFT)
        .invoiceDate(LocalDate.of(2026, 12, 1)).dueDate(LocalDate.of(2026, 12, 31))
        .totalAmount(new BigDecimal("5000.00")).amountPaid(BigDecimal.ZERO)
        .invoiceItems(new LinkedHashSet<>(List.of(dressing, suture))).build();

    @BeforeEach
    void messages() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        invoice.setId(UUID.randomUUID());
    }

    private String stateNow() {
        return InvoiceState.of(invoice, null, standing);
    }

    private static InvoiceItem line(String what, int quantity, String price) {
        InvoiceItem line = InvoiceItem.builder().itemDescription(what).quantity(quantity)
            .unitPrice(new BigDecimal(price)).itemCategory(ItemCategory.SERVICE).build();
        line.setId(UUID.randomUUID());
        return line;
    }

    @Test
    @DisplayName("anything the cashier reads on a line changes its state and the invoice's")
    void aLineChanged() {
        Map<String, Consumer<InvoiceItem>> changes = new LinkedHashMap<>();
        changes.put("quantity", line -> line.setQuantity(3));
        changes.put("price", line -> line.setUnitPrice(new BigDecimal("1200")));
        changes.put("description", line -> line.setItemDescription("Pansement simple"));
        changes.put("category", line -> line.setItemCategory(ItemCategory.GENERAL));
        changes.put("reason", line -> line.setOverrideReason("Tarif convenu"));
        changes.put("grid link", line -> line.setPriceListItemId(UUID.randomUUID()));
        changes.forEach((what, change) -> {
            String line = InvoiceState.of(dressing);
            String whole = stateNow();
            String other = InvoiceState.of(suture);
            change.accept(dressing);
            assertThat(InvoiceState.of(dressing)).as(what).isNotEqualTo(line);
            assertThat(stateNow()).as(what + ", on the invoice").isNotEqualTo(whole);
            assertThat(InvoiceState.of(suture)).as(what + ", on the other line").isEqualTo(other);
        });
    }

    @Test
    @DisplayName("the invoice's own dates, total and status count; the scale of an amount and the order of the lines do not")
    void theInvoiceChanged() {
        String shown = stateNow();
        dressing.setUnitPrice(new BigDecimal("1000"));
        invoice.setTotalAmount(new BigDecimal("5000"));
        invoice.setInvoiceItems(new LinkedHashSet<>(List.of(suture, dressing)));
        assertThat(stateNow()).isEqualTo(shown);

        invoice.setDueDate(LocalDate.of(2027, 1, 15));
        assertThat(stateNow()).isNotEqualTo(shown);
        invoice.setDueDate(LocalDate.of(2026, 12, 31));
        invoice.setStatus(InvoiceStatus.SENT);
        assertThat(stateNow()).isNotEqualTo(shown);
        // Review of #1815: a refused insurer share, or a refund, changes what the patient owes and no total.
        String issued = stateNow();
        invoice.setPayerShareTotal(new BigDecimal("4000"));
        String shared = stateNow();
        assertThat(shared).isNotEqualTo(issued);
        invoice.setAmountRefunded(new BigDecimal("100"));
        assertThat(stateNow()).isNotEqualTo(shared);
    }

    @Test
    @DisplayName("two neighbouring values never read as one, and « nothing » is not an empty text")
    void valuesDoNotRunTogether() {
        InvoiceItem one = line("ab", 1, "1");
        InvoiceItem two = line("a", 1, "1");
        two.setId(one.getId());
        two.setTextCode("b");
        assertThat(InvoiceState.of(one)).isNotEqualTo(InvoiceState.of(two));
        String none = InvoiceState.of(one);
        one.setOverrideReason("");
        assertThat(InvoiceState.of(one)).isNotEqualTo(none);
    }

    @Test
    @DisplayName("an older state is refused; the endpoint also refuses a missing one")
    void olderIsRefused() {
        InvoiceState.requireSeen(InvoiceState.of(dressing), dressing);
        InvoiceState.requireSeen(stateNow(), this::stateNow);
        InvoiceState.requireSent(InvoiceState.of(dressing));
        assertThatThrownBy(() -> InvoiceState.requireSeen("older", dressing)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> InvoiceState.requireSeen("older", this::stateNow)).isInstanceOf(ConflictException.class);
        for (String missing : new String[] {null, "", " "}) {
            assertThatThrownBy(() -> InvoiceState.requireSent(missing)).isInstanceOf(ConflictException.class)
                .hasMessageNotContaining("billing.invoice");
        }
    }

    private static com.example.hms.model.InvoiceAdjustment credit(InvoiceItem on) {
        com.example.hms.model.InvoiceAdjustment credit = com.example.hms.model.InvoiceAdjustment.builder()
            .type(com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE).amount(new BigDecimal("1000")).invoiceItem(on)
            .build();
        credit.setId(UUID.randomUUID());
        return credit;
    }

    @Test
    @DisplayName("review of #1815: the same amount credited on another line is another state, with the same total")
    void aCreditMovedToAnotherLine() {
        standing.add(credit(dressing));
        String onTheDressing = stateNow();
        standing.set(0, credit(suture));
        assertThat(stateNow()).isNotEqualTo(onTheDressing);
        standing.clear();
        assertThat(stateNow()).isNotEqualTo(onTheDressing);
    }

    @Test
    @DisplayName("review of #1815: a line of a draft given another patient, or another visit, is another line")
    void theDraftGivenToSomebodyElse() {
        com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
        patient.setId(UUID.randomUUID());
        invoice.setPatient(patient);
        dressing.setBillingInvoice(invoice);
        String shown = InvoiceState.of(dressing);
        com.example.hms.model.Patient other = new com.example.hms.model.Patient();
        other.setId(UUID.randomUUID());
        invoice.setPatient(other);
        String moved = InvoiceState.of(dressing);
        assertThat(moved).isNotEqualTo(shown);
        String billed = InvoiceState.billedTo(invoice);
        com.example.hms.model.Encounter visit = new com.example.hms.model.Encounter();
        visit.setId(UUID.randomUUID());
        invoice.setEncounter(visit);
        assertThat(InvoiceState.billedTo(invoice)).as("another visit").isNotEqualTo(billed);
        assertThat(InvoiceState.of(dressing)).isNotEqualTo(moved);
    }
}
