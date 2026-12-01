package com.example.hms.security.audit;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4808 (D4027 class): an audit row's entity type is also the resource name
 * it shows when the writer names none, so a class name written there
 * ("TransfusionBedsideVerifier") reached the audit search as the resource. A
 * service names its entity as an UPPER_SNAKE token, which the portal labels in
 * every language. The class-named types below predate this guard and are read
 * back by other code (disclosure accounting, migrations); no new one is added.
 */
class AuditEntityTokenGuardTest {

    private static final Path MAIN_JAVA = Path.of("src", "main", "java");

    private static final Pattern LITERAL = Pattern.compile("\\.entityType\\(\"([^\"]+)\"\\)");
    private static final Pattern CONSTANT = Pattern.compile(
        "static\\s+final\\s+String\\s+(?:AUDIT_ENTITY(?:_TYPE)?|ENTITY_TYPE|REQUEST_ENTITY_TYPE)\\s*=\\s*\"([^\"]+)\"");
    private static final Pattern TOKEN = Pattern.compile("[A-Z][A-Z0-9_]*");

    /** Read back elsewhere under these exact spellings: kept, and never added to. */
    private static final Set<String> EXISTING_CLASS_NAMED = Set.of(
        "LabResult", "Prescription", "PatientHospitalRegistration", "ProgramEnrollment", "PhoneOtpChallenge",
        "PatientRecall", "LabTestDefinition", "EmpiMasterIdentity", "EligibilityCheck", "CashSession",
        "BillingInvoice", "ControlledStockWitness", "FamilyAccess");

    @Test
    @DisplayName("a service names its audit entity as an UPPER_SNAKE token, never a class name")
    void auditEntitiesAreTokens() throws IOException {
        Set<String> offenders = new TreeSet<>();
        int seen = 0;
        try (Stream<Path> files = Files.walk(MAIN_JAVA)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String src = Files.readString(file, StandardCharsets.UTF_8);
                for (Pattern pattern : List.of(LITERAL, CONSTANT)) {
                    Matcher m = pattern.matcher(src);
                    while (m.find()) {
                        seen++;
                        String type = m.group(1);
                        if (!TOKEN.matcher(type).matches() && !EXISTING_CLASS_NAMED.contains(type)) {
                            offenders.add(type + " (" + file.getFileName() + ")");
                        }
                    }
                }
            }
        }
        assertThat(seen).as("audit entity names found").isGreaterThan(50);
        assertThat(offenders).as("use an UPPER_SNAKE token with a PORTAL.ENUM.AUDIT_ENTITY_TYPE label").isEmpty();
    }
}
