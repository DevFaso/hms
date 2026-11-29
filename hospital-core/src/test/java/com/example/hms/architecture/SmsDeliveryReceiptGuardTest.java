package com.example.hms.architecture;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4712 class: "an SMS reported as delivered when the provider only
 * accepted it". An activation SMS reported SENT to the desk must be tracked,
 * so the provider's delivery receipts can tell the desk whether the phone got
 * it; and the receipt path, a public callback, must never read or log the
 * recipient's number or a raw body.
 */
@DisplayName("Activation SMS are tracked, and receipts never carry a number into the logs")
class SmsDeliveryReceiptGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    private static final Pattern REPORTS_SMS_ACTIVATION_SENT = Pattern.compile(
        "CHANNEL_SMS[\\s\\S]{0,200}PURPOSE_ACTIVATION[\\s\\S]{0,200}OUTCOME_SENT");
    private static final Pattern SENDS_TRACKED = Pattern.compile("\\.sendTracked\\(");
    private static final Pattern RECORDS_ACCEPTED = Pattern.compile("\\.recordAccepted\\(");

    /** The receipt path: the public callback and what it calls. */
    private static final List<String> RECEIPT_PATH = List.of(
        "controller/OrangeSmsDeliveryReceiptController.java",
        "service/sms/SmsDeliveryReceiptService.java",
        "service/sms/DeliveryReceiptToken.java");
    /** The receipt's recipient field, which holds the full number. */
    private static final Pattern READS_ADDRESS = Pattern.compile("\"address\"");
    /** A log call that passes the raw body, the path token or the provided token. */
    private static final Pattern LOGS_RAW = Pattern.compile(
        "log\\.(?:trace|debug|info|warn|error)\\([^;]*\\b(?:body|provided|token|request\\.getRequestURI)\\b");

    static boolean untrackedActivationSms(String source) {
        return REPORTS_SMS_ACTIVATION_SENT.matcher(source).find()
            && !(SENDS_TRACKED.matcher(source).find() && RECORDS_ACCEPTED.matcher(source).find());
    }

    static boolean leaksFromReceipt(String source) {
        return READS_ADDRESS.matcher(source).find() || LOGS_RAW.matcher(source).find();
    }

    @Test
    @DisplayName("the scans catch the D4712 shapes and accept the fix")
    void catchesTheShape() {
        String before = """
            smsService.send(phone, message);
            recordDelivery(NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.PURPOSE_ACTIVATION,
                NotificationDeliveryStatusDTO.OUTCOME_SENT, masked, null);
            """;
        String after = """
            SmsSendReceipt accepted = smsService.sendTracked(phone, message);
            recordDelivery(NotificationDeliveryStatusDTO.CHANNEL_SMS,
                NotificationDeliveryStatusDTO.PURPOSE_ACTIVATION,
                NotificationDeliveryStatusDTO.OUTCOME_SENT, masked, null);
            receipts.recordAccepted(accepted.provider(), accepted.messageId(), PURPOSE, h, a, masked);
            """;
        assertThat(untrackedActivationSms(before)).isTrue();
        assertThat(untrackedActivationSms(after)).isFalse();

        assertThat(leaksFromReceipt("String to = node.get(\"address\").asString();")).isTrue();
        assertThat(leaksFromReceipt("log.warn(\"receipt {}\", body);")).isTrue();
        assertThat(leaksFromReceipt("log.info(\"bad token {}\", provided);")).isTrue();
        assertThat(leaksFromReceipt("log.info(\"receipt {} outcome={}\", messageId, outcome);")).isFalse();
    }

    @Test
    @DisplayName("every activation SMS reported sent is tracked for its delivery receipts")
    void activationSmsAreTracked() throws IOException {
        TreeSet<String> offenders = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                if (untrackedActivationSms(Files.readString(file, StandardCharsets.UTF_8))) {
                    offenders.add(MAIN.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        assertThat(offenders).as("report SENT for an activation SMS without tracking it").isEmpty();
    }

    @Test
    @DisplayName("the receipt path never reads the recipient's number and never logs a body or a token")
    void receiptPathKeepsNumbersOut() throws IOException {
        TreeSet<String> offenders = new TreeSet<>();
        for (String relative : RECEIPT_PATH) {
            Path file = MAIN.resolve(relative);
            assertThat(file).as(relative).exists();
            if (leaksFromReceipt(Files.readString(file, StandardCharsets.UTF_8))) {
                offenders.add(relative);
            }
        }
        assertThat(offenders).isEmpty();
    }

    /** A request's raw path, the only place the receipt token appears. */
    private static final Pattern RAW_PATH = Pattern.compile("getRequestURI\\(\\)|getDescription\\(false\\)");
    /** The statement logs it or writes it into a response body. */
    private static final Pattern LOGS_OR_ECHOES = Pattern.compile(
        "\\b(?:log|LOG|SEC_LOG)\\.(?:trace|debug|info|warn|error)\\(|\"path|FIELD_PATH");
    private static final Pattern REDACTED = Pattern.compile("SensitivePaths\\.redact\\(");

    /** Statements (split on ';') that log, echo or return a raw request path without masking it. */
    static List<String> unmaskedPaths(String source) {
        List<String> found = new java.util.ArrayList<>();
        for (String statement : source.split(";")) {
            if (RAW_PATH.matcher(statement).find() && LOGS_OR_ECHOES.matcher(statement).find()
                && !REDACTED.matcher(statement).find()) {
                found.add(statement.strip().replaceAll("\\s+", " "));
            }
        }
        return found;
    }

    /** Raw paths read for routing decisions only, never logged or echoed (each one checked by hand). */
    private static final java.util.Set<String> ROUTING_ONLY = java.util.Set.of(
        "fhir/smart/SmartConfigurationInterceptor.java",
        "security/provider/ProviderConfinementPolicy.java",
        "security/tenant/ActingScopeResolver.java");

    @Test
    @DisplayName("the path scan catches an unmasked log line and accepts a masked one")
    void pathScanCatchesTheShape() {
        assertThat(unmaskedPaths("log.error(\"failed at {}\", request.getRequestURI());")).hasSize(1);
        assertThat(unmaskedPaths("log.warn(\"at {}\", request.getDescription(false));")).hasSize(1);
        assertThat(unmaskedPaths("body.put(FIELD_PATH, request.getDescription(false).replace(\"uri=\", \"\"));"))
            .hasSize(1);
        assertThat(unmaskedPaths("log.error(\"failed at {}\", SensitivePaths.redact(request.getRequestURI()));"))
            .isEmpty();
        assertThat(unmaskedPaths("if (path.startsWith(request.getRequestURI())) { x(); }")).isEmpty();
    }

    @Test
    @DisplayName("no request path is logged or echoed without its secret segment masked (QA D4712 review)")
    void everyLoggedPathIsMasked() throws IOException {
        TreeSet<String> offenders = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (ROUTING_ONLY.contains(relative)) {
                    continue;
                }
                for (String statement : unmaskedPaths(Files.readString(file, StandardCharsets.UTF_8))) {
                    offenders.add(relative + ": " + statement);
                }
            }
        }
        assertThat(offenders).as("pass the path through SensitivePaths.redact").isEmpty();
    }
}
