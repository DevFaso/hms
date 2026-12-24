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

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Debt of #1802: the ADT visit projection names a message in its log by the sender's control id, the visit
 * number and the hospital. A patient id was added to one of its lines, as five older lines had it: none of
 * them carries one now.
 */
class MllpVisitProjectionLogGuardTest {

    private static final Path SOURCE = Path.of(
        "src/main/java/com/example/hms/service/integration/impl/MllpInboundAdtVisitProjectionServiceImpl.java");
    /** A log call, up to the semicolon that ends it. */
    private static final Pattern LOG_CALL = Pattern.compile("\\blog\\.(?:trace|debug|info|warn|error)\\((.*?)\\);",
        Pattern.DOTALL);
    private static final Pattern PATIENT_ID = Pattern.compile("patient\\s*\\.\\s*getId\\(\\)|patientId|patient=\\{}|patient \\{}");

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
    @DisplayName("No log line of the ADT visit projection carries a patient id")
    void noLogLineCarriesAPatientId() throws IOException {
        String source = Files.readString(SOURCE, StandardCharsets.UTF_8);
        // The scan reads the file it means to: the projection logs, many times.
        assertThat(LOG_CALL.matcher(source).results().count()).isGreaterThan(10);
        assertThat(logCallsNamingAPatient(source)).isEmpty();
    }

    @Test
    @DisplayName("The scan sees a patient id passed to a log call, in the text or in the arguments")
    void theScanSeesAPatientId() {
        assertThat(logCallsNamingAPatient(
            "log.warn(\"skipped (hospital={})\",\n    ctx.patient.getId());")).hasSize(1);
        assertThat(logCallsNamingAPatient("log.info(\"done patient={}\", id);")).hasSize(1);
        assertThat(logCallsNamingAPatient("log.info(\"done visit={}\", ctx.visitNumber);")).isEmpty();
    }
}
