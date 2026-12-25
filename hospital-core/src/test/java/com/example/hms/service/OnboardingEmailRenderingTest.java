package com.example.hms.service;

import com.example.hms.config.LocaleConfig;
import com.example.hms.service.mail.MailOutboxService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.MessageSource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The onboarding mails rendered through the REAL bundles (D10–D12, D14):
 * e-Keneya branding, the role in the mail's language, and no unsubscribe
 * link on a mandatory account mail.
 */
@DisplayName("Onboarding e-mails rendered with the real bundles")
class OnboardingEmailRenderingTest {

    private final MessageSource messages = new LocaleConfig().messageSource();
    private MailOutboxService outbox;
    private EmailServiceImpl service;

    @BeforeEach
    void setUp() {
        outbox = mock(MailOutboxService.class);
        when(outbox.enqueue(any(), any(), any(), anyString(), anyString())).thenReturn(UUID.randomUUID());
        service = new EmailServiceImpl(mock(JavaMailSender.class), messages, outbox);
        ReflectionTestUtils.setField(service, "frontendBaseUrl", "https://dev.e-keneya.com");
        ReflectionTestUtils.setField(service, "configuredMailHost", "smtp.example.test");
        ReflectionTestUtils.setField(service, "configuredMailUsername", "noreply@example.test");
        ReflectionTestUtils.setField(service, "configuredMailPassword", "secret");
        ReflectionTestUtils.setField(service, "smtpAuthProperty", "true");
    }

    private String[] captured() {
        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(outbox, times(1)).enqueue(any(), any(), any(), subject.capture(), body.capture());
        return new String[] {subject.getValue(), body.getValue()};
    }

    @Test
    @DisplayName("new staff welcome: one French mail, e-Keneya, Médecin, the code, no unsubscribe")
    void welcomeIsBrandedTranslatedAndSelfContained() {
        service.sendAdminWelcomeEmail("doc@hospital.test", "Awa Traore", "atraore",
            "ROLE_DOCTOR", "CHU Test",
            "https://dev.e-keneya.com/onboarding/role-welcome?assignment=A-1", "482913");

        String[] mail = captured();
        assertThat(mail[0]).isEqualTo("Bienvenue sur e-Keneya — Activez votre compte");
        assertThat(mail[1])
            .contains("Médecin")
            .contains("482913")
            .contains("48 heures")
            .contains("onboarding/role-welcome?assignment=A-1")
            .contains("e-Keneya")
            // No password in the mail: the row says where it is shown.
            .contains("Affiché une seule fois sur la page de confirmation")
            .contains("Cet e-mail ne contient aucun mot de passe")
            .doesNotContain("ROLE_DOCTOR")
            .doesNotContain(">Doctor<")
            .doesNotContain("HMS")
            .doesNotContain("confirmez votre affectation")
            .doesNotContainIgnoringCase("unsubscribe")
            .doesNotContainIgnoringCase("désabonner")
            .doesNotContainIgnoringCase("désinscri");
    }

    @Test
    @DisplayName("new staff with two roles: ONE French mail listing each role with its own code and link")
    void multiRoleWelcomeListsEveryRole() {
        service.sendAdminWelcomeEmail("rec@hospital.test", "Awa Traore", "atraore", java.util.List.of(
            new EmailService.WelcomeRole("ROLE_NURSE", "CHU Test", "111111",
                "https://dev.e-keneya.com/onboarding/role-welcome?assignment=A-1"),
            new EmailService.WelcomeRole("ROLE_DOCTOR", "CHU Test", "222222",
                "https://dev.e-keneya.com/onboarding/role-welcome?assignment=A-2")));

        String[] mail = captured();
        assertThat(mail[0]).isEqualTo("Bienvenue sur e-Keneya — Activez votre compte");
        assertThat(mail[1])
            .contains("Infirmier(ère) à CHU Test")
            .contains("Médecin à CHU Test")
            .contains("111111")
            .contains("222222")
            .contains("onboarding/role-welcome?assignment=A-1")
            .contains("onboarding/role-welcome?assignment=A-2")
            .contains("Les rôles ci-dessous sont prêts à être confirmés")
            .contains("Confirmer ce rôle")
            .contains("atraore")
            .doesNotContain("ROLE_NURSE")
            .doesNotContain("ROLE_DOCTOR")
            .doesNotContain("message séparé");
        assertThat(mail[1].indexOf("111111")).isLessThan(mail[1].indexOf("assignment=A-1"));
        assertThat(mail[1].indexOf("assignment=A-1")).isLessThan(mail[1].indexOf("222222"));
    }

    @Test
    @DisplayName("additional assignment for an existing user: role label in French, never the raw code")
    void assignmentMailTranslatesTheRole() {
        service.sendRoleAssignmentConfirmationEmail("doc@hospital.test", "Awa Traore", "ROLE_NURSE",
            "CHU Test", "123456", "A-2", "https://dev.e-keneya.com/onboarding/role-welcome?assignment=A-2",
            false);

        String[] mail = captured();
        assertThat(mail[0]).doesNotContain("HMS");
        assertThat(mail[1])
            .contains("Infirmier(ère)")
            .doesNotContain("ROLE_NURSE")
            .doesNotContainIgnoringCase("unsubscribe");
    }

    @Test
    @DisplayName("QA D1840: a platform-wide assignment mail names the platform, never a hospital or GLOBAL")
    void platformWideAssignmentMailNamesThePlatform() {
        service.sendRoleAssignmentConfirmationEmail("root@e-keneya.test", "Awa Traore", "ROLE_SUPER_ADMIN",
            null, "123456", "A-3", "https://dev.e-keneya.com/onboarding/role-welcome?assignment=A-3",
            false);

        String[] mail = captured();
        assertThat(mail[0]).isEqualTo("Action requise : confirmez votre affectation de rôle sur la plateforme")
            .doesNotContain("hôpital");
        assertThat(mail[1])
            .contains("vous a été attribué sur toute la plateforme")
            .doesNotContain("GLOBAL")
            .doesNotContain("attribué à");
    }

    @Test
    @DisplayName("QA D1840: the platform-wide mail and SMS sentences exist in EN/FR/ES and name the platform")
    void platformWideSentencesInEveryLanguage() {
        java.util.Map<Locale, String> platform = java.util.Map.of(
            Locale.ENGLISH, "whole platform", Locale.FRENCH, "toute la plateforme", Locale.of("es"), "toda la plataforma");
        for (var entry : platform.entrySet()) {
            Locale l = entry.getKey();
            assertThat(messages.getMessage("email.role.assignment.body.assigned.platform", new Object[] {"X"}, l))
                .contains(entry.getValue());
            assertThat(messages.getMessage("sms.activation.staff.platform", new Object[] {"X", "1", "u"}, l))
                .contains(entry.getValue()).contains("1");
            assertThat(messages.getMessage("sms.activation.registrar.platform", new Object[] {"A", "X", "1"}, l))
                .contains(entry.getValue()).contains("1");
            assertThat(messages.getMessage("email.role.assignment.subject.platform", null, l))
                .isNotBlank();
        }
        assertThat(messages.getMessage("sms.activation.registrar.platform", new Object[] {"A", "X", "1"},
            Locale.FRENCH)).contains("Code d'activation");
    }

    @Test
    @DisplayName("K4: the copies in every language state that a code was sent and where, and hold no code")
    void k4_theCopiesInEveryLanguage() {
        for (Locale l : java.util.List.of(Locale.ENGLISH, Locale.FRENCH, Locale.of("es"))) {
            String registrarCopy = messages.getMessage("sms.activation.registrar",
                new Object[] {"Awa T.", "Patient(e)", "CHU Test", "+226*****56"}, l);
            String hospitalCopy = messages.getMessage("sms.activation.hospital",
                new Object[] {"Awa T.", "Patient(e)", "+226*****56"}, l);
            assertThat(registrarCopy).contains("Awa T.", "CHU Test", "+226*****56").doesNotContainPattern("\\d{6}");
            assertThat(hospitalCopy).contains("Awa T.", "+226*****56").doesNotContainPattern("\\d{6}");
        }
    }

    @Test
    @DisplayName("QA r117: the copies for a message that did not go out render in every language, with no code")
    void r117_theOutcomeCopiesInEveryLanguage() {
        for (Locale l : java.util.List.of(Locale.ENGLISH, Locale.FRENCH, Locale.of("es"))) {
            for (String outcome : java.util.List.of(".notSent", ".unconfirmed", ".byEmail")) {
                String registrarCopy = messages.getMessage("sms.activation.registrar" + outcome,
                    new Object[] {"Awa T.", "Médecin", "CHU Test", "+226*****56"}, l);
                String platformCopy = messages.getMessage("sms.activation.registrar.platform" + outcome,
                    new Object[] {"Awa T.", "Médecin", "+226*****56"}, l);
                String hospitalCopy = messages.getMessage("sms.activation.hospital" + outcome,
                    new Object[] {"Awa T.", "Médecin", "+226*****56"}, l);
                assertThat(registrarCopy).contains("Awa T.", "CHU Test", "+226*****56").doesNotContainPattern("\\d{6}");
                assertThat(platformCopy).contains("Awa T.", "+226*****56").doesNotContain("{");
                assertThat(hospitalCopy).contains("Awa T.", "+226*****56").doesNotContain("{");
            }
        }
        assertThat(messages.getMessage("sms.activation.registrar.notSent",
            new Object[] {"Awa T.", "Médecin", "CHU Test", "+226*****56"}, Locale.FRENCH))
            .contains("NON envoyé à +226*****56", "à remettre en personne", "à CHU Test")
            .doesNotContain("Code d'activation envoyé");
    }

    /** The GSM 03.38 basic alphabet (one septet each): an SMS written in it holds 160 characters. */
    private static final String GSM7 = "@£$¥èéùìòÇ\nØø\rÅåΔ_ΦΓΛΩΠΨΣΘΞÆæßÉ !\"#¤%&'()*+,-./0123456789:;<=>?"
        + "¡ABCDEFGHIJKLMNOPQRSTUVWXYZÄÖÑÜ§¿abcdefghijklmnopqrstuvwxyzäöñüà";

    @Test
    @DisplayName("QA r117: each outcome copy fits ONE SMS (160 GSM-7 characters) with typical long values")
    void r117_theOutcomeCopiesFitOneSms() {
        String person = "Aminata Ouedraogo";
        String roleName = "Infirmier(ère)";
        String place = "Centre Medical Sainte Camille";
        for (Locale l : java.util.List.of(Locale.ENGLISH, Locale.FRENCH, Locale.of("es"))) {
            for (String outcome : java.util.List.of(".notSent", ".unconfirmed", ".byEmail")) {
                String contact = ".byEmail".equals(outcome) ? "a***@exemple.org" : "+226*****02";
                java.util.Map<String, String> copies = new java.util.LinkedHashMap<>();
                copies.put("sms.activation.registrar" + outcome, messages.getMessage(
                    "sms.activation.registrar" + outcome, new Object[] {person, roleName, place, contact}, l));
                copies.put("sms.activation.registrar.platform" + outcome, messages.getMessage(
                    "sms.activation.registrar.platform" + outcome, new Object[] {person, roleName, contact}, l));
                copies.put("sms.activation.hospital" + outcome, messages.getMessage(
                    "sms.activation.hospital" + outcome, new Object[] {person, roleName, contact}, l));
                copies.forEach((key, text) -> {
                    assertThat(text.length()).as(l + " " + key + " is " + text.length() + " characters: " + text)
                        .isLessThanOrEqualTo(160);
                    assertThat(text.chars().filter(c -> GSM7.indexOf(c) < 0)
                        .mapToObj(c -> String.valueOf((char) c)).toList())
                        .as(l + " " + key + " leaves the GSM-7 alphabet (the SMS would hold 70 characters): " + text)
                        .isEmpty();
                });
            }
        }
    }

    @Test
    @DisplayName("role labels resolve in EN/FR/ES and an unknown role is humanised")
    void roleLabelsInEveryLanguage() {
        assertThat(service.roleLabel(Locale.FRENCH, "ROLE_DOCTOR")).isEqualTo("Médecin");
        assertThat(service.roleLabel(Locale.ENGLISH, "ROLE_DOCTOR")).isEqualTo("Doctor");
        assertThat(service.roleLabel(Locale.of("es"), "ROLE_DOCTOR")).isEqualTo("Médico(a)");
        assertThat(service.roleLabel(Locale.FRENCH, "Hospital Admin")).isEqualTo("Administrateur(trice) d’hôpital");
        assertThat(service.roleLabel(Locale.FRENCH, "ROLE_SOMETHING_NEW")).isEqualTo("Something New");
    }

    @Test
    @DisplayName("no user-visible e-mail string says HMS in any language")
    void noHmsInEmailStrings() {
        for (Locale l : new Locale[] {Locale.ROOT, Locale.ENGLISH, Locale.FRENCH, Locale.of("es")}) {
            for (String key : new String[] {"email.admin.welcome.subject", "email.admin.welcome.heading",
                "email.password.changed.subject", "email.account.restored.subject",
                "email.change.notice.subject", "email.common.footer.copyright", "email.common.brand"}) {
                assertThat(messages.getMessage(key, new Object[] {"2026"}, l)).doesNotContain("HMS");
            }
        }
    }
}
