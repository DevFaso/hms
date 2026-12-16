package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R97-28 guard: a controlled dose (or its discarded remainder) recorded with a witness who was only
 * picked in a list.
 *
 * <p>The witness of a controlled dose was a name chosen by the nurse; the witness did nothing. The witness
 * now confirms themselves ({@code ControlledWitnessConfirmation}), and
 * {@code ControlledAdministrationWitness#resolve} refuses one who has not. {@code MarWitnessGuardTest} keeps
 * every recorded dose outcome going through the witness rule; this guard keeps the rule, and what hangs on
 * it, from being walked around:
 * <ul>
 *   <li>every witness rule of a controlled drug (a {@code Controlled…Witness} class with a {@code resolve}
 *       method) asks for the witness's own confirmation before it answers;</li>
 *   <li>a witness is stamped on an administration only in a class that takes it from
 *       {@code controlledAdministrationWitness.resolve(…)};</li>
 *   <li>the discarded remainder is validated and recorded only through the witness rule
 *       ({@code ControlledAdministrationWaste} is held by {@code ControlledAdministrationWitness} alone), and
 *       its ledger row is written by that one class.</li>
 * </ul>
 */
@DisplayName("A controlled dose is recorded only with a witness who confirmed")
class ControlledDoseConfirmedWitnessGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Pattern WITNESS_RULE_CLASS = Pattern.compile("\\bclass (Controlled\\w*Witness)\\b");
    private static final Pattern RESOLVE = Pattern.compile("\\n    public User resolve\\([^{;]*\\)\\s*\\{");
    private static final Pattern CONFIRMED = Pattern.compile("\\bconfirmation\\.(?:isConfirmed|consumeAdministration)\\(");
    /** A witness written onto a medication-administration record. */
    private static final Pattern MAR_WITNESS_STAMP = Pattern.compile(
        "\\bmar\\w*\\.setWitnessUser\\(|MedicationAdministrationRecord\\.builder\\(\\)[^;]*?\\.witnessUser\\(");
    private static final Pattern RULE_CALL = Pattern.compile("\\bcontrolledAdministrationWitness\\.resolve\\(");
    private static final Pattern WASTE_HOLDER = Pattern.compile("\\bControlledAdministrationWaste\\s+\\w+\\s*[;=,)]");
    private static final Pattern WASTE_ROW = Pattern.compile(
        "\\.transactionType\\(\\s*StockTransactionType\\.ADMINISTRATION_WASTE\\s*\\)");

    private record Source(String name, String text) {
    }

    private static List<Source> mainSources() throws IOException {
        List<Source> out = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                out.add(new Source(file.getFileName().toString().replace(".java", ""),
                    SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))));
            }
        }
        return out;
    }

    /** Witness rules whose {@code resolve} answers without asking for the confirmation. */
    static List<String> unconfirmedRules(String name, String source) {
        Matcher type = WITNESS_RULE_CLASS.matcher(source);
        if (!type.find() || !type.group(1).equals(name)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        Matcher m = RESOLVE.matcher(source);
        while (m.find()) {
            int open = m.end() - 1;
            String body = source.substring(open, Math.min(SourceScan.closingBrace(source, open) + 1, source.length()));
            if (!CONFIRMED.matcher(body).find()) {
                out.add(name + "#resolve");
            }
        }
        return out;
    }

    @Test
    @DisplayName("every controlled-drug witness rule asks for the witness's own confirmation")
    void everyWitnessRuleConfirms() throws IOException {
        List<String> offenders = new ArrayList<>();
        int rules = 0;
        for (Source s : mainSources()) {
            Matcher type = WITNESS_RULE_CLASS.matcher(s.text());
            if (type.find() && type.group(1).equals(s.name()) && RESOLVE.matcher(s.text()).find()) {
                rules++;
            }
            offenders.addAll(unconfirmedRules(s.name(), s.text()));
        }
        assertThat(rules).as("the witness rules of the dose and of the stock (not vacuous)").isGreaterThanOrEqualTo(2);
        assertThat(offenders)
            .as("a controlled-drug witness is accepted without their own confirmation (QA R97-28)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("a witness is stamped on a dose only where the rule is called")
    void aWitnessComesFromTheRule() throws IOException {
        List<String> offenders = new ArrayList<>();
        int stamping = 0;
        for (Source s : mainSources()) {
            if (MAR_WITNESS_STAMP.matcher(s.text()).find()) {
                stamping++;
                if (!RULE_CALL.matcher(s.text()).find()) {
                    offenders.add(s.name());
                }
            }
        }
        assertThat(stamping).as("classes that stamp a witness on a dose (not vacuous)").isPositive();
        assertThat(offenders)
            .as("a witness is written on a dose by a class that never calls ControlledAdministrationWitness (QA R97-28)"
                + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("the discarded remainder goes through the witness rule and is written by one class")
    void theWasteGoesThroughTheRule() throws IOException {
        List<String> holders = new ArrayList<>();
        List<String> writers = new ArrayList<>();
        for (Source s : mainSources()) {
            if (WASTE_HOLDER.matcher(s.text()).find()) {
                holders.add(s.name());
            }
            if (WASTE_ROW.matcher(s.text()).find()) {
                writers.add(s.name());
            }
        }
        assertThat(holders)
            .as("ControlledAdministrationWaste is reached only through ControlledAdministrationWitness (QA R97-28)"
                + SourceScan.MANDATE)
            .containsExactly("ControlledAdministrationWitness");
        assertThat(writers)
            .as("an ADMINISTRATION_WASTE ledger row is written only by ControlledAdministrationWaste (QA R97-28)"
                + SourceScan.MANDATE)
            .containsExactly("ControlledAdministrationWaste");
    }

    @Test
    @DisplayName("the scan catches the R97-28 shape")
    void catchesTheOldShape() {
        String before = """
            public class ControlledAdministrationWitness {
                public User resolve(Prescription prescription, MedicationAdministrationStatus status,
                                    UUID witnessUserId, UUID administeringUserId) {
                    return userRepository.findById(witnessUserId).orElseThrow();
                }
            }
            """;
        assertThat(unconfirmedRules("ControlledAdministrationWitness", before))
            .containsExactly("ControlledAdministrationWitness#resolve");
        String after = before.replace("return userRepository",
            "if (!confirmation.isConfirmed(witnessUserId, administeringUserId, hospitalId)) { throw refused(); }\n"
                + "        return userRepository");
        assertThat(unconfirmedRules("ControlledAdministrationWitness", after)).isEmpty();
    }
}
