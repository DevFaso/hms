package com.example.hms.utility;

import com.example.hms.exception.BusinessException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4159 (r81, r82): « Hospital context required. Please select an active hospital or include X-Hospital-Id
 * header. » was the one English line of the French lab outbox: the refusal was an English sentence, not a key, and
 * every service that throws it (outbox, QC targets, results, prescriptions, …) answered in English.
 */
class HospitalContextRequiredMessageTest {

    @AfterEach
    void resetLocale() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void theNoHospitalRefusalAnswersInTheCallersLanguage() {
        MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        assertThat(new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED).getMessage())
            .startsWith("Un hôpital est requis");
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        assertThat(new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED).getMessage())
            .startsWith("Hospital context required");
    }
}
