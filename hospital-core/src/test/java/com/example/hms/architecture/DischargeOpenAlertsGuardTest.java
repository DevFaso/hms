package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117: a mother and a newborn left with urgent alerts nobody had acknowledged, and nothing said so. Every way a
 * clinician closes a stay first asks {@code DischargeOpenAlerts.requireConfirmed}, and reports in the audit row how
 * many alerts were left open. A new way to discharge fails here until it does.
 */
class DischargeOpenAlertsGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms/service");
    private static final Pattern CLOSES_A_STAY =
        Pattern.compile("\\.discharge\\(|setStatus\\((?:\\w+\\.)*AdmissionStatus\\.DISCHARGED\\)");

    /** Closes a stay with nobody at a screen to ask. */
    private static final Map<String, String> NOBODY_TO_ASK = Map.of("MllpInboundAdtVisitProjectionServiceImpl.java",
        "a discharge received from another system as an HL7 message: it already happened there");

    @Test
    void everyDischargeAsksToConfirmTheOpenAlertsFirst() throws IOException {
        Set<String> closers = new TreeSet<>();
        Set<String> silent = new TreeSet<>();
        List<Path> sources;
        try (Stream<Path> files = Files.walk(MAIN)) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        for (Path file : sources) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            Matcher closes = CLOSES_A_STAY.matcher(code);
            if (!closes.find()) {
                continue;
            }
            String name = file.getFileName().toString();
            closers.add(name);
            int asks = code.indexOf(".requireConfirmed(");
            // What was shown is named, never a bare "yes": an alert raised after the list was read is asked again.
            boolean first = asks >= 0 && asks < closes.start() && code.substring(asks,
                SourceScan.closingParen(code, code.indexOf('(', asks))).contains(".getConfirmedOpenAlerts()");
            boolean audited = code.contains("CommittedActivityAudit.discharged(")
                && !Pattern.compile("CommittedActivityAudit\\.discharged\\([^,()]+,[^,()]+\\)").matcher(code).find();
            if (!NOBODY_TO_ASK.containsKey(name) && !(first && audited)) {
                silent.add(name);
            }
        }
        assertThat(closers).contains("AdmissionServiceImpl.java", "DischargeApprovalServiceImpl.java")
            .containsAll(NOBODY_TO_ASK.keySet());
        assertThat(silent).as("closes a stay without DischargeOpenAlerts.requireConfirmed before it, or without its "
            + "number of open alerts in the audit row (QA R117)" + SourceScan.MANDATE).isEmpty();
    }
}
