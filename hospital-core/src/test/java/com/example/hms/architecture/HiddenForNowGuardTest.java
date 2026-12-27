package com.example.hms.architecture;

import com.example.hms.i18n.TestMessageSources;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.MessageSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-12-26: three things that did nothing are hidden until they do something, and this guard
 * keeps them from coming back unnoticed.
 *
 * <ul>
 *   <li><b>Purge scheduling</b> (hospital and organisation) is refused: a scheduled purge deletes nothing yet.
 *       One switch, {@code hms.purge-scheduling.enabled}, off by default and set nowhere.</li>
 *   <li><b>A patient's education question</b> is refused: a saved question reaches nobody, urgent or not. One
 *       switch, {@code hms.patient-education.questions-enabled}, off by default and set nowhere.</li>
 *   <li><b>No platform service is registered when an organisation is created</b>: nothing connects through the
 *       services register yet.</li>
 * </ul>
 *
 * <p>The refusals themselves are covered by {@code HospitalLifecycleServiceImplTest},
 * {@code OrganizationLifecycleServiceImplTest} and {@code PatientPortalServiceImplEducationTest}; this guard
 * covers the switches, the configuration and the wording.
 */
@DisplayName("What is hidden for now stays hidden until its switch is turned on in the code")
class HiddenForNowGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final Path IMPL = MAIN.resolve("service/impl");

    private static final String PURGE_SWITCH = "hms.purge-scheduling.enabled";
    private static final String QUESTION_SWITCH = "hms.patient-education.questions-enabled";

    private static final List<Locale> LOCALES = List.of(Locale.ENGLISH, Locale.FRENCH, Locale.forLanguageTag("es"));

    @Test
    @DisplayName("each switch is off by default in every class that reads it")
    void theSwitchesAreOffByDefault() throws IOException {
        Map<String, List<String>> readers = Map.of(
            PURGE_SWITCH, List.of("HospitalLifecycleServiceImpl.java", "OrganizationLifecycleServiceImpl.java"),
            QUESTION_SWITCH, List.of("PatientPortalServiceImpl.java"));

        for (Map.Entry<String, List<String>> entry : readers.entrySet()) {
            String property = entry.getKey();
            for (String file : entry.getValue()) {
                assertThat(read(IMPL.resolve(file)))
                    .as("%s reads %s with the default false", file, property)
                    .contains("\"${" + property + ":false}\"");
            }
            // Read nowhere else with another default: every use of the name is the off-by-default one.
            Map<String, String> otherDefaults = new TreeMap<>();
            for (Path source : javaSources()) {
                String code = SourceScan.stripComments(read(source));
                int at = code.indexOf("${" + property);
                while (at >= 0) {
                    if (!code.startsWith("${" + property + ":false}", at)) {
                        otherDefaults.put(source.toString(), property);
                    }
                    at = code.indexOf("${" + property, at + 1);
                }
            }
            assertThat(otherDefaults).as("%s is read with a default other than false", property).isEmpty();
        }
    }

    @Test
    @DisplayName("no shipped configuration turns a switch on")
    void noConfigurationTurnsASwitchOn() throws IOException {
        Map<String, String> mentions = new TreeMap<>();
        try (Stream<Path> files = Files.walk(RESOURCES)) {
            for (Path file : files.filter(Files::isRegularFile)
                    .filter(f -> f.toString().matches(".*\\.(yml|yaml|properties)$"))
                    .filter(f -> !f.toString().replace('\\', '/').contains("/i18n/"))
                    .toList()) {
                String text = read(file);
                for (String property : List.of(PURGE_SWITCH, QUESTION_SWITCH, "purge-scheduling", "patient-education")) {
                    if (text.contains(property)) {
                        mentions.put(file.toString(), property);
                    }
                }
            }
        }
        assertThat(mentions)
            .as("a configuration file sets a hidden-for-now switch; the default (off) is the only shipped value")
            .isEmpty();
    }

    @Test
    @DisplayName("creating an organisation registers no platform service")
    void organisationCreationRegistersNoPlatformService() throws IOException {
        Map<String, Integer> callers = new TreeMap<>();
        for (Path source : javaSources()) {
            if (source.getFileName().toString().equals("OrganizationPlatformBootstrapService.java")) {
                continue;
            }
            String code = SourceScan.stripComments(read(source));
            if (code.contains("bootstrapDefaultIntegrations(") || code.contains("OrganizationPlatformBootstrapService")) {
                callers.put(source.toString(), 1);
            }
        }
        assertThat(callers)
            .as("nothing connects through the services register yet: no code registers default services")
            .isEmpty();
    }

    @Test
    @DisplayName("each refusal reads in English, French and Spanish")
    void theRefusalsAreTranslated() {
        MessageSource bundles = TestMessageSources.bundles();
        for (String key : List.of(
                "hospital.lifecycle.purgeSchedulingUnavailable",
                "organization.lifecycle.purgeSchedulingUnavailable",
                "patient.education.questionsUnavailable",
                "patient.education.questionsUnavailableUrgent")) {
            String english = bundles.getMessage(key, null, Locale.ENGLISH);
            for (Locale locale : LOCALES) {
                String text = bundles.getMessage(key, null, locale);
                assertThat(text).as("%s in %s", key, locale).isNotBlank().isNotEqualTo(key);
                if (!locale.equals(Locale.ENGLISH)) {
                    assertThat(text).as("%s in %s is not the English text", key, locale).isNotEqualTo(english);
                }
            }
        }
    }

    @Test
    @DisplayName("a refused question sends the patient to the clinic, and an urgent one to emergency care, with no number")
    void aRefusedQuestionTellsThePatientWhatToDo() {
        MessageSource bundles = TestMessageSources.bundles();
        Map<Locale, String> clinic = Map.of(
            Locale.ENGLISH, "clinic", Locale.FRENCH, "établissement", Locale.forLanguageTag("es"), "centro");
        Map<Locale, String> emergency = Map.of(
            Locale.ENGLISH, "emergency", Locale.FRENCH, "urgence", Locale.forLanguageTag("es"), "emergencia");

        for (Locale locale : LOCALES) {
            for (String key : List.of("patient.education.questionsUnavailable",
                    "patient.education.questionsUnavailableUrgent")) {
                String text = bundles.getMessage(key, null, locale);
                assertThat(text).as("%s in %s names the clinic", key, locale).contains(clinic.get(locale));
                assertThat(text).as("%s in %s names emergency care", key, locale).contains(emergency.get(locale));
                // The product serves any country: no emergency number is written into the text.
                assertThat(text).as("%s in %s carries no phone number", key, locale).doesNotContainPattern("\\d");
            }
        }
    }

    @Test
    @DisplayName("the purge refusal states no lifecycle state: it is made before the facility is read")
    void thePurgeRefusalAssertsNoState() {
        MessageSource bundles = TestMessageSources.bundles();
        for (String key : List.of("hospital.lifecycle.purgeSchedulingUnavailable",
                "organization.lifecycle.purgeSchedulingUnavailable")) {
            for (Locale locale : LOCALES) {
                // Another administrator may have restored the facility meanwhile: the text says only that
                // scheduling is unavailable and that nothing changed.
                assertThat(bundles.getMessage(key, null, locale).toLowerCase(locale))
                    .as("%s in %s", key, locale)
                    .doesNotContain("archiv", "restor", "restaur");
            }
        }
    }

    private static List<Path> javaSources() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(f -> f.toString().endsWith(".java")).toList();
        }
    }

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8);
    }
}
