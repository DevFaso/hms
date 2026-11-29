package com.example.hms.i18n;

import com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyRefundRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockBalanceReconciliationRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.validation.beanvalidation.LocalValidatorFactoryBean;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4196 (r81, r82): the refund, the balance correction and the pack size answered the shared wording
 * (« motif : veuillez renseigner ce champ », « confirmation de l'ajustement : valeur non valide »,
 * « unité : veuillez renseigner ce champ »), which does not say what to give. Each now names it, in the three
 * languages.
 */
class PharmacyRequestWordingTest {

    @AfterEach
    void reset() {
        LocaleContextHolder.resetLocaleContext();
    }

    @ParameterizedTest
    @ValueSource(strings = {"fr", "en", "es"})
    void thePharmacyRefusalsNameWhatToGive(String language) {
        Locale locale = Locale.forLanguageTag(language);
        MessageSource bundles = TestMessageSources.bundles();
        try (LocalValidatorFactoryBean validator = new LocalValidatorFactoryBean()) {
            validator.setValidationMessageSource(bundles);
            validator.afterPropertiesSet();
            LocaleContextHolder.setLocale(locale);

            assertThat(only(validator, new PharmacyRefundRequestDTO(), "reason"))
                .isEqualTo(bundles.getMessage("pharmacy.refund.reasonRequired", null, locale));

            PackSizeRequestDTO packSize = new PackSizeRequestDTO();
            assertThat(only(validator, packSize, "unit"))
                .isEqualTo(bundles.getMessage("pharmacy.packSize.unitRequired", null, locale));
            assertThat(only(validator, packSize, "reason"))
                .isEqualTo(bundles.getMessage("pharmacy.packSize.reasonRequired", null, locale));

            StockBalanceReconciliationRequest unconfirmed = new StockBalanceReconciliationRequest(BigDecimal.ONE,
                BigDecimal.ONE, 1L, false, " ", null, List.of());
            String confirm = bundles.getMessage("stock.reconcile.confirmRequired", null, locale);
            assertThat(validator.validate(unconfirmed)).extracting(v -> v.getMessage())
                .contains(confirm, bundles.getMessage("stock.reconcile.reasonRequired", null, locale))
                .allSatisfy(message -> assertThat(message)
                    .doesNotContain("{", "valeur non valide", "veuillez renseigner", "invalid value"));
        }
    }

    private static String only(LocalValidatorFactoryBean validator, Object body, String property) {
        var violations = validator.validateProperty(body, property);
        assertThat(violations).as(property).isNotEmpty();
        String message = violations.iterator().next().getMessage();
        assertThat(message).as(property).doesNotContain("{", "veuillez renseigner", "must not", "ne doit pas");
        return message;
    }
}
