package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Debt of #1802: the inbound HL7 services (ADT demographics, the visit projection, merges, lab results) name
 * a message in their log by the sender's control id, the visit number and the hospital. Several lines also
 * carried a patient id: none does now, in any {@code MllpInbound*} class.
 */
class MllpInboundLogGuardTest {

    private static final Path PACKAGE = Path.of("src/main/java/com/example/hms/service/integration/impl");
    /** A log call, up to the semicolon that ends it. */
    private static final Pattern LOG_CALL = Pattern.compile("\\blog\\.(?:trace|debug|info|warn|error)\\((.*?)\\);",
        Pattern.DOTALL);
    /** A patient id handed to the call, or a place made for one in its text. */
    private static final Pattern PATIENT_ID = Pattern.compile(
        "(?i)patient\\s*\\.\\s*getId\\(\\)|\\w*patientId\\b|patients?(?:Id)?\\s*=?\\s*\\{}");

    static List<String> logCallsNamingAPatient(String source) {
        List<String> found = new ArrayList<>();
        Matcher call = LOG_CALL.matcher(source);
        while (call.find()) {
            if (PATIENT_ID.matcher(call.group(1)).find()) {
                found.add(call.group().replaceAll("\\s+", " "));
            }
        }
        return found;
    }

    @Test
    @DisplayName("No log line of an inbound HL7 service carries a patient id")
    void noLogLineCarriesAPatientId() throws IOException {
        List<Path> services;
        try (Stream<Path> files = Files.list(PACKAGE)) {
            services = files.filter(file -> file.getFileName().toString().matches("MllpInbound\\w*\\.java")).toList();
        }
        // The scan reads the classes it means to: ADT, the visit projection, merges and lab results.
        assertThat(services).hasSizeGreaterThanOrEqualTo(4);
        List<String> found = new ArrayList<>();
        long calls = 0;
        for (Path service : services) {
            String source = Files.readString(service, StandardCharsets.UTF_8);
            calls += LOG_CALL.matcher(source).results().count();
            for (String call : logCallsNamingAPatient(source)) {
                found.add(service.getFileName() + ": " + call);
            }
        }
        assertThat(calls).isGreaterThan(25);
        assertThat(found).isEmpty();
    }

    @Test
    @DisplayName("The scan sees a patient id passed to a log call, in the text or in the arguments")
    void theScanSeesAPatientId() {
        assertThat(logCallsNamingAPatient(
            "log.warn(\"skipped (hospital={})\",\n    ctx.patient.getId());")).hasSize(1);
        assertThat(logCallsNamingAPatient("log.info(\"done patient={}\", id);")).hasSize(1);
        assertThat(logCallsNamingAPatient("log.info(\"merged patients {} <- {}\", a, b);")).hasSize(1);
        assertThat(logCallsNamingAPatient("log.warn(\"reject surviving={}\", survivingPatientId);")).hasSize(1);
        assertThat(logCallsNamingAPatient("log.info(\"done visit={}\", ctx.visitNumber);")).isEmpty();
        assertThat(logCallsNamingAPatient(
            "log.warn(\"the patient is not registered at hospital {}\", hospitalId);")).isEmpty();
    }
}
