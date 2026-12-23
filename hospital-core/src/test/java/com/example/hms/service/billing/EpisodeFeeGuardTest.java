package com.example.hms.service.billing;

import com.example.hms.enums.EncounterStatus;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.PriceListCategory;
import com.example.hms.exception.BusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Review of #1775: the refusal says why, and names a way out the cashier really has. */
@DisplayName("Cancelling an invoice another visit's fee relies on: the refusal fits the case")
class EpisodeFeeGuardTest {

    private final EncounterRepository encounters = mock(EncounterRepository.class);
    private final BillingInvoiceRepository invoices = mock(BillingInvoiceRepository.class);
    private final EpisodeFeeGuard guard = new EpisodeFeeGuard(encounters, invoices,
        new ConsultationFeeDecision(null, encounters, invoices, null, null, null));
    private final Hospital hospital = new Hospital();
    private final Encounter visit = visit("ENC-1");
    private final Encounter relying = visit("ENC-2");

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        hospital.setId(UUID.randomUUID());
        when(encounters.findByConsultationFeeVisitIdAndHospital_Id(visit.getId(), hospital.getId()))
            .thenReturn(List.of(relying));
    }

    private static Encounter visit(String code) {
        Encounter visit = new Encounter();
        visit.setId(UUID.randomUUID());
        visit.setCode(code);
        visit.setStatus(EncounterStatus.COMPLETED);
        return visit;
    }

    private BillingInvoice bill(Encounter of, PriceListCategory category) {
        BillingInvoice invoice = new BillingInvoice();
        invoice.setId(UUID.randomUUID());
        invoice.setEncounter(of);
        invoice.setHospital(hospital);
        invoice.setStatus(InvoiceStatus.DRAFT);
        InvoiceItem line = new InvoiceItem();
        line.setId(UUID.randomUUID());
        line.setBillingInvoice(invoice);
        line.setCoverageCategory(category);
        invoice.setInvoiceItems(new LinkedHashSet<>(List.of(line)));
        when(invoices.findByEncounter_Id(of.getId())).thenReturn(List.of(invoice));
        when(invoices.findByEncounter_IdAndStatusNot(of.getId(), InvoiceStatus.CANCELLED)).thenReturn(List.of(invoice));
        return invoice;
    }

    @ParameterizedTest(name = "{0}, other visit invoiced: {1} -> {2}")
    @CsvSource({
        "CONSULTATION, true, billing.invoice.episodeFeeReliedOn, Ajoutez d’abord la consultation sur la facture d’ENC-2",
        "CONSULTATION, false, billing.invoice.episodeFeeReliedOnNoInvoice, Créez d’abord une facture pour ENC-2",
        "PROCEDURE, true, billing.invoice.emergencyVisitReliedOn, passage aux urgences est facturé",
        "PROCEDURE, false, billing.invoice.emergencyVisitReliedOnNoInvoice, Créez d’abord une facture pour ENC-2"})
    void theRefusalFitsTheCase(PriceListCategory billed, boolean otherInvoiced, String key, String says) {
        BillingInvoice invoice = bill(visit, billed);
        if (otherInvoiced) {
            bill(relying, PriceListCategory.LAB_TEST);
        }

        assertThatThrownBy(() -> guard.requireInvoiceNotReliedOn(invoice)).isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo(key);
        assertThat(MessageUtil.resolve(Locale.FRENCH, key, "ENC-2")).contains(says);
    }

    @Test
    @DisplayName("the way out works: once the other visit has an invoice with a consultation, this one can go")
    void theWayOutWorks() {
        BillingInvoice invoice = bill(visit, PriceListCategory.CONSULTATION);
        bill(relying, PriceListCategory.CONSULTATION);

        assertThatCode(() -> guard.requireInvoiceNotReliedOn(invoice)).doesNotThrowAnyException();
    }
}
