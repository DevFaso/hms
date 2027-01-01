package com.example.hms.i18n;

import com.example.hms.payload.dto.clinical.DashboardKPI;
import com.example.hms.repository.StaffRepository;
import com.example.hms.service.ClinicalDashboardServiceImpl;
import com.example.hms.utility.MessageUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ComputedDisplayLocaleTest {
    private MessageSource previous;
    private LocaleContext previousLocale;

    @BeforeEach void messages() {
        previous = (MessageSource) ReflectionTestUtils.getField(MessageUtil.class, "messageSource");
        previousLocale = LocaleContextHolder.getLocaleContext();
        MessageUtil.setMessageSource(TestMessageSources.bundles());
    }

    @AfterEach void restore() {
        MessageUtil.setMessageSource(previous);
        LocaleContextHolder.setLocaleContext(previousLocale);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "fr|Rendez-vous du jour;Résultats en attente;Patients en consultation;Demandes de renouvellement|planifiés;résultats;patients;demandes",
        "en|Appointments Today;Pending Results;Active Patients;Refill Requests|scheduled;results;patients;requests",
        "es|Citas de hoy;Resultados pendientes;Pacientes en consulta;Solicitudes de renovación|programadas;resultados;pacientes;solicitudes"
    })
    void everyKpiLabelAndUnitUsesTheReaderLocaleWithStableCodesAndValues(String language, String labels, String units) {
        LocaleContextHolder.setLocale(Locale.forLanguageTag(language));
        var service = mock(ClinicalDashboardServiceImpl.class, CALLS_REAL_METHODS);
        ReflectionTestUtils.setField(service, "staffRepository", mock(StaffRepository.class));
        List<DashboardKPI> rows = ReflectionTestUtils.invokeMethod(service, "generateKPIs", UUID.randomUUID());
        assertThat(rows).extracting(DashboardKPI::getLabel).containsExactly(labels.split(";"));
        assertThat(rows).extracting(DashboardKPI::getUnit).containsExactly(units.split(";"));
        assertThat(rows).extracting(DashboardKPI::getKey).containsExactly("appointments", "pending_results", "patients_today", "tasks");
        assertThat(rows).extracting(DashboardKPI::getValue).containsOnly(0);
        assertThat(rows).extracting(DashboardKPI::getTrend).containsOnly("stable");
    }
}
