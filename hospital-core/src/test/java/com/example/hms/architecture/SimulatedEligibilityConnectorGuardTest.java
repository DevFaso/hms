package com.example.hms.architecture;

import com.example.hms.service.integration.eligibility.EligibilityProvider;
import com.example.hms.service.integration.eligibility.StubEligibilityProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The insurance eligibility connector has no insurer behind it. Its only
 * provider is a simulation that answers "eligible" and makes up approval
 * numbers, and for a time it answered every check in every environment, its
 * answers stored and shown as an insurer's.
 *
 * <p>Class: a simulated connector that runs by default. This pins the three
 * things that keep it from coming back unnoticed:
 * <ul>
 *   <li>the simulation is a bean only on its explicit server property, which no
 *       shipped configuration sets;</li>
 *   <li>it stays the only provider until the check table records which provider
 *       answered, because until then every stored result is returned as not
 *       verified with the insurer;</li>
 *   <li>the portal offers the action only when the server says a check can be
 *       run, and labels every result that is not an insurer's.</li>
 * </ul>
 */
@DisplayName("The simulated eligibility connector is off unless a server property turns it on")
class SimulatedEligibilityConnectorGuardTest {

    private static final Path MAIN_JAVA = Paths.get("src/main/java");
    private static final Path MAIN_RESOURCES = Paths.get("src/main/resources");
    private static final Path PORTAL_APP = Paths.get("../hospital-portal/src/app");
    private static final Pattern IMPLEMENTS_PROVIDER =
        Pattern.compile("\\bimplements\\b[^{]*\\bEligibilityProvider\\b");

    @Test
    @DisplayName("the simulation is conditional on its property being exactly true, and is absent by default")
    void theSimulationIsOptIn() {
        ConditionalOnProperty condition = StubEligibilityProvider.class.getAnnotation(ConditionalOnProperty.class);
        assertThat(condition)
            .as("StubEligibilityProvider must stay @ConditionalOnProperty: unconditional, it answers every check")
            .isNotNull();
        assertThat(condition.name()).containsExactly(StubEligibilityProvider.ENABLED_PROPERTY);
        assertThat(condition.havingValue()).isEqualTo("true");
        assertThat(condition.matchIfMissing()).isFalse();
        assertThat(new StubEligibilityProvider().isSimulated()).isTrue();

        ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(StubEligibilityProvider.class);
        runner.run(context -> assertThat(context).doesNotHaveBean(EligibilityProvider.class));
        runner.withPropertyValues(StubEligibilityProvider.ENABLED_PROPERTY + "=false")
            .run(context -> assertThat(context).doesNotHaveBean(EligibilityProvider.class));
        runner.withPropertyValues(StubEligibilityProvider.ENABLED_PROPERTY + "=true")
            .run(context -> assertThat(context).hasSingleBean(EligibilityProvider.class));
    }

    @Test
    @DisplayName("no shipped configuration mentions the property: no environment turns the simulation on")
    void noShippedConfigurationEnablesIt() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN_RESOURCES, 1)) {
            for (Path file : (Iterable<Path>) files.filter(Files::isRegularFile)::iterator) {
                String name = file.getFileName().toString();
                if (!name.startsWith("application")) {
                    continue;
                }
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("simulated-provider") || text.contains("ELIGIBILITY_SIMULATED")) {
                    offenders.add(name);
                }
            }
        }
        assertThat(offenders)
            .as("the simulated eligibility provider is set per server by its operator, never in a shipped file")
            .isEmpty();
    }

    @Test
    @DisplayName("the simulation is the only provider until a check records which provider answered it")
    void theSimulationIsTheOnlyProvider() throws IOException {
        List<String> implementations = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
            for (Path file : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                if (IMPLEMENTS_PROVIDER.matcher(Files.readString(file, StandardCharsets.UTF_8)).find()) {
                    implementations.add(file.getFileName().toString());
                }
            }
        }
        assertThat(implementations)
            .as("A second EligibilityProvider is being added. Every stored check is returned as NOT verified with "
                + "the insurer (EligibilityServiceImpl.VERIFIED_WITH_INSURER) because the table does not record "
                + "which provider answered. Before a real connector ships: store the provenance on each check "
                + "(new column, no backfill to 'verified'), derive verifiedWithInsurer from it, and only then "
                + "extend this list.")
            .containsExactly("StubEligibilityProvider.java");
    }

    @Test
    @DisplayName("the portal offers the check only when the server can answer it, and labels unverified results")
    void thePortalHidesTheActionAndLabelsResults() throws IOException {
        String visit = Files.readString(PORTAL_APP.resolve("encounters/encounters.html"), StandardCharsets.UTF_8);
        assertThat(count(visit, "openEligibilityDialog()")).isEqualTo(1);
        assertThat(visit)
            .as("the eligibility button sits inside the availability gate")
            .containsPattern("@if \\([^{]*eligibilityAvailability\\(\\)\\.available\\s*\\) \\{\\s*<button[^>]*"
                + "\\(click\\)=\"openEligibilityDialog\\(\\)\"");
        assertThat(visit)
            .as("the dialog (and the saved results it shows) exists only while open, inside the availability gate")
            .containsPattern("@if \\(eligibilityAvailability\\(\\)\\.available && showEligibilityDialog\\(\\)\\) \\{"
                + "\\s*<app-eligibility-check-dialog\\b");
        assertThat(count(visit, "<app-eligibility-check-dialog")).isEqualTo(1);

        String dialog = Files.readString(
            PORTAL_APP.resolve("encounters/eligibility-check-dialog/eligibility-check-dialog.component.html"),
            StandardCharsets.UTF_8);
        assertThat(dialog).contains("@if (!isVerified(r))").contains("ENCOUNTERS.ELIGIBILITY.NOT_VERIFIED");

        // One dialog, one screen: a new caller of the check must be gated the same way and added here.
        List<String> callers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(PORTAL_APP)) {
            for (Path file : (Iterable<Path>) files.filter(f -> {
                String n = f.toString();
                return (n.endsWith(".ts") && !n.endsWith(".spec.ts")) || n.endsWith(".html");
            })::iterator) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("<app-eligibility-check-dialog") || text.contains(".checkCoverage(")
                        || text.contains(".requestPriorAuth(")) {
                    callers.add(file.getFileName().toString());
                }
            }
        }
        assertThat(callers).containsExactlyInAnyOrder(
            "encounters.html", "eligibility-check-dialog.component.ts");
    }

    private static int count(String text, String needle) {
        int found = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            found++;
        }
        return found;
    }
}
