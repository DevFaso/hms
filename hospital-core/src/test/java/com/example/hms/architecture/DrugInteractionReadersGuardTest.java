package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-D-01: three checks read the interaction list, and each matched drugs by a code of its own (the RxNorm, the
 * raw order code, the timeline's code). A medicine registered on the catalogue screen has none, so all three were
 * silent. {@code InteractingDrug} is the one place that says which ordered medicine a row is about: a new reader uses
 * it, and the repository offers no lookup by a pair of codes to a check.
 */
@DisplayName("R117-D-01: every check that reads the interaction list matches drugs through InteractingDrug")
class DrugInteractionReadersGuardTest {

    private static final Path ROOT = Path.of("src/main/java/com/example/hms");
    private static final String REPOSITORY = "repository/DrugInteractionRepository.java";

    /** Keeps the list itself (the pharmacy's screen): it judges no order. */
    private static final Set<String> KEEPS_THE_LIST = Set.of("service/impl/DrugInteractionAdminServiceImpl.java");

    @Test
    void everyReaderUsesTheSharedIdentity() throws IOException {
        Set<String> readers = new TreeSet<>();
        Set<String> own = new TreeSet<>();
        try (Stream<Path> files = Files.walk(ROOT)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = ROOT.relativize(file).toString().replace('\\', '/');
                String source = Files.readString(file, StandardCharsets.UTF_8);
                if (!source.contains("DrugInteractionRepository") || REPOSITORY.equals(name) || KEEPS_THE_LIST.contains(name)) {
                    continue;
                }
                readers.add(name);
                if (!source.contains("InteractingDrug.") || !source.contains(".findByActiveTrue()")) {
                    own.add(name);
                }
            }
        }
        assertThat(readers).contains("cdshooks/rules/DrugDrugInteractionRule.java",
            "service/pharmacy/CdsCheckServiceImpl.java", "service/impl/MedicationHistoryServiceImpl.java");
        assertThat(own).as("readers of the interaction list that match drugs in a way of their own").isEmpty();
    }

    @Test
    void theRepositoryOffersNoActiveLookupByAPairOfCodes() throws IOException {
        String source = Files.readString(ROOT.resolve(REPOSITORY), StandardCharsets.UTF_8);

        assertThat(source).doesNotContain("findInteractionBetween(").doesNotContain("findInteractionsAmongDrugs(");
    }
}
