package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Who owns a patient's record (its home hospital and organisation) decides what other organisations read of it, so
 * the home is written where a record is created and, for a record that has none, in {@code PatientHome} alone. No
 * demographics update, link or bulk statement moves it.
 */
@DisplayName("A patient's home hospital and organisation are written at creation, or claimed once by PatientHome")
class PatientHomeWriterGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static final Pattern PATIENT_VARIABLE = Pattern.compile("\\bPatient\\s+(\\w+)\\s*[=;,)]");
    private static final Pattern HOME_WRITE = Pattern.compile("\\b(\\w+)\\.set(HospitalId|OrganizationId)\\s*\\(");
    private static final Pattern METHOD = Pattern.compile(
        "(?m)^\\s*(?:(?:public|protected|private|static|final|synchronized)\\s+)+[\\w<>\\[\\],.?\\s]+?\\s(\\w+)\\s*\\(");
    private static final Pattern BULK_JPQL = Pattern.compile(
        "(?is)update\\s+patient\\s+\\w+\\s+set\\b[^\"]*?\\b(hospitalId|organizationId)\\b");
    private static final Pattern BULK_SQL = Pattern.compile(
        "(?is)update\\s+(?:\\w+\\.)?patients\\s+(?:\\w+\\s+)?set\\b[^\"]*?\\b(hospital_id|organization_id)\\b");

    /** file#method → why it may write the home. */
    private static final Map<String, String> WRITERS = Map.of(
        "PatientMapper.java#toPatient", "a record being created takes the hospital it is created at",
        "PatientHome.java#claimIfNone", "a record for which no home resolves takes the registering hospital, once",
        "PatientServiceImpl.java#ensurePatientRegistration",
        "the record's own home hospital stamps its organisation when the record has none");

    @Test
    void noUpdatePathWritesTheHomeOfARecord() throws IOException {
        Map<String, String> offenders = new TreeMap<>();
        Set<String> seen = new HashSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString();
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Set<String> patients = new HashSet<>();
                Matcher declared = PATIENT_VARIABLE.matcher(code);
                while (declared.find()) {
                    patients.add(declared.group(1));
                }
                Matcher write = HOME_WRITE.matcher(code);
                while (write.find()) {
                    if (!patients.contains(write.group(1))) {
                        continue;
                    }
                    String site = name + "#" + enclosingMethod(code, write.start());
                    seen.add(site);
                    if (!WRITERS.containsKey(site)) {
                        offenders.put(site, write.group());
                    }
                }
                if (BULK_JPQL.matcher(code).find() || BULK_SQL.matcher(code).find()) {
                    offenders.put(name, "a bulk update of a patient's home");
                }
            }
        }
        assertThat(offenders)
            .as("write a patient's home only where the record is created, or through PatientHome.claimIfNone")
            .isEmpty();
        assertThat(seen).as("an allowed writer that no longer writes: delete its entry")
            .containsExactlyInAnyOrderElementsOf(WRITERS.keySet());
    }

    @Test
    void theScanSeesAWriteInAnUpdate() {
        String code = "class X {\n    public void update(Patient patient, Dto dto) {\n"
            + "        patient.setHospitalId(dto.getHospitalId());\n    }\n}\n";
        Matcher write = HOME_WRITE.matcher(code);
        assertThat(write.find()).isTrue();
        assertThat(enclosingMethod(code, write.start())).isEqualTo("update");
        assertThat(BULK_SQL.matcher("\"UPDATE patients SET hospital_id = :h WHERE id = :id\"").find()).isTrue();
        assertThat(BULK_JPQL.matcher("\"UPDATE Patient p SET p.organizationId = :o\"").find()).isTrue();
    }

    private static String enclosingMethod(String code, int index) {
        Matcher method = METHOD.matcher(code);
        String name = "?";
        while (method.find() && method.start() < index) {
            name = method.group(1);
        }
        return name;
    }
}
