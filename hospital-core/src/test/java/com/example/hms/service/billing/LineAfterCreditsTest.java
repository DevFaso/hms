package com.example.hms.service.billing;

import com.example.hms.mapper.InvoiceItemMapper;
import com.example.hms.model.InvoiceItem;
import com.example.hms.payload.dto.InvoiceItemResponseDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

/** QA r125 (M-02, RT-B-03): a line read once its live credit notes are taken off. */
class LineAfterCreditsTest {

    private static InvoiceItem ultrasounds() {
        return InvoiceItem.builder().itemDescription("Echographie").quantity(2).unitPrice(new BigDecimal("12500"))
            .totalPrice(new BigDecimal("25000")).build();
    }

    @Test
    @DisplayName("one of two acts credited: one act of 12 500 is billed, and the patient pays what the payer does not")
    void oneOfTwoActsCredited() {
        LineAfterCredits now = LineAfterCredits.of(ultrasounds(), new BigDecimal("12500"));

        assertThat(now.acts()).isEqualTo(1);
        assertThat(now.billed()).isEqualByComparingTo("12500");
        assertThat(now.credited()).isEqualByComparingTo("12500");
        // QA r125: the statement printed "patient 13 750" (25 000 - 11 250); the patient's part is 2 500.
        assertThat(now.patientPart(new BigDecimal("10000"))).isEqualByComparingTo("2500");
    }

    @Test
    @DisplayName("no credit note: the line as billed; a credit above the line never bills below zero")
    void theEdges() {
        LineAfterCredits untouched = LineAfterCredits.of(ultrasounds(), null);
        assertThat(untouched.acts()).isEqualTo(2);
        assertThat(untouched.billed()).isEqualByComparingTo("25000");
        assertThat(untouched.credited()).isEqualByComparingTo("0");
        assertThat(untouched.patientPart(new BigDecimal("20000"))).isEqualByComparingTo("5000");

        LineAfterCredits gone = LineAfterCredits.of(ultrasounds(), new BigDecimal("30000"));
        assertThat(gone.acts()).isZero();
        assertThat(gone.billed()).isEqualByComparingTo("0");
        assertThat(gone.patientPart(BigDecimal.ZERO)).isEqualByComparingTo("0");

        InvoiceItem noQuantity = InvoiceItem.builder().totalPrice(new BigDecimal("900")).build();
        noQuantity.setQuantity(null);
        assertThat(LineAfterCredits.of(noQuantity, new BigDecimal("400")).acts()).isNull();
        assertThat(LineAfterCredits.of(noQuantity, new BigDecimal("400")).billed()).isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("QA RT-B-03: the invoice line's patient part is counted after its credit notes")
    void theInvoiceLineSplit() {
        InvoiceItemResponseDTO line = new InvoiceItemResponseDTO();
        line.setTotalPrice(new BigDecimal("25000"));
        line.setCreditedAmount(new BigDecimal("12500"));
        InvoiceItemMapper.withShares(line, new BigDecimal("10000"), false);
        assertThat(line.getPayerShareAmount()).isEqualByComparingTo("10000");
        assertThat(line.getPatientShareAmount()).isEqualByComparingTo("2500");

        // A line credited in full is owed by nobody.
        line.setCreditedAmount(new BigDecimal("25000"));
        InvoiceItemMapper.withShares(line, BigDecimal.ZERO, false);
        assertThat(line.getPatientShareAmount()).isEqualByComparingTo("0");

        // No credit note: the line total less the payer's part, as before.
        line.setCreditedAmount(null);
        InvoiceItemMapper.withShares(line, new BigDecimal("20000"), false);
        assertThat(line.getPatientShareAmount()).isEqualByComparingTo("5000");
    }
}
