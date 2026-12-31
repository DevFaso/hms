package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r127 A-02: a midwife's obstetric referral could not be sent as priority or urgent (the server asked for an
 * attachment no screen can attach) and, sent as routine, told no doctor. The general referral and the urgent
 * consultation request did tell their receiver; the obstetric path had been left out.
 *
 * <p>The class, held here for every request one clinician sends another (general referral, obstetric referral,
 * consultation request):
 * <ul>
 *   <li>the method that sends the request hands it to its notice service;</li>
 *   <li>no request is refused for want of an attachment, whatever its urgency;</li>
 *   <li>the notice names no patient: it is written with no argument.</li>
 * </ul>
 * A new request path is added to {@link #SENDERS} with its notice.
 */
@DisplayName("QA r127 A-02: a referral or consultation request reaches its receiver and is never blocked on an attachment")
class ReferralRequestReachGuardTest {

    private static final Path SERVICE = Path.of("src/main/java/com/example/hms/service");
    private static final Path BUNDLES = Path.of("src/main/resources/i18n");

    /** The file and method that send a request -> the notice call the method must make. */
    private static final Map<String, String> SENDERS = Map.of(
        "impl/GeneralReferralServiceImpl.java#submitReferral", "workNotices.submitted(",
        "impl/ObgynReferralServiceImpl.java#createReferral", "notices.obstetricSubmitted(",
        "impl/ConsultationServiceImpl.java#createConsultation", "workNotices.requested(");

    private static final List<String> NOTICE_SERVICES = List.of(
        "notification/ReferralNotices.java", "notification/ConsultationNotices.java");

    /** A rule that asks for an attachment: its validator, its refusal key. */
    private static final Pattern ATTACHMENT_RULE = Pattern.compile(
        "(?i)validateAttachment\\w*|attachments?\\.required\\w*|attachments?Required\\w*|required\\w*Attachments?"
            + "|ATTACHMENTS?_REQUIRED\\w*");

    @Test
    @DisplayName("every method that sends a request hands it to its notice service")
    void everySenderNotifies() throws IOException {
        List<String> silent = new ArrayList<>();
        for (Map.Entry<String, String> sender : SENDERS.entrySet()) {
            String[] where = sender.getKey().split("#");
            String body = SourceScan.methodBody(read(where[0]), where[1]);
            assertThat(body).as("the scan must find %s, or it scans nothing", sender.getKey()).isNotNull();
            if (!body.contains(sender.getValue())) {
                silent.add(sender.getKey() + " no longer calls " + sender.getValue());
            }
        }
        assertThat(silent)
            .as("a request sent to another clinician must tell its receiver (QA r127 A-02)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("no request path asks for an attachment before it can be sent")
    void noRequestIsBlockedOnAnAttachment() throws IOException {
        List<String> rules = new ArrayList<>();
        for (String sender : SENDERS.keySet()) {
            String file = sender.split("#")[0];
            Matcher rule = ATTACHMENT_RULE.matcher(read(file));
            while (rule.find()) {
                rules.add(file + ": " + rule.group());
            }
        }
        try (Stream<Path> bundles = Files.list(BUNDLES)) {
            for (Path bundle : bundles.filter(p -> p.getFileName().toString().endsWith(".properties")).toList()) {
                for (String line : Files.readAllLines(bundle, StandardCharsets.UTF_8)) {
                    String key = line.contains("=") ? line.substring(0, line.indexOf('=')) : "";
                    if (key.matches("(?i).*(referral|consultation).*") && ATTACHMENT_RULE.matcher(key).find()) {
                        rules.add(bundle.getFileName() + ": " + key);
                    }
                }
            }
        }
        assertThat(rules)
            .as("an urgent referral must always be sendable: no screen can attach a file to it, so a required "
                + "attachment blocks the urgency itself (QA r127 A-02)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("a request's notice names no patient: it is written with no argument")
    void theNoticeCarriesNoArgument() throws IOException {
        List<String> withArguments = new ArrayList<>();
        int calls = 0;
        for (String file : NOTICE_SERVICES) {
            String src = read(file);
            int at = src.indexOf("createNotification(");
            while (at >= 0) {
                calls++;
                int open = src.indexOf('(', at);
                String arguments = src.substring(open, SourceScan.closingParen(src, open));
                if (!arguments.contains("new Object[0]")) {
                    withArguments.add(file + ": createNotification" + arguments + ")");
                }
                at = src.indexOf("createNotification(", at + 1);
            }
        }
        assertThat(calls).as("the scan must see the notices, or it scans nothing").isGreaterThanOrEqualTo(2);
        assertThat(withArguments)
            .as("a referral or consultation notice carries no patient name: pass new Object[0] (QA r127 A-02)"
                + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("the scan sees the rule that blocked the urgent obstetric referral")
    void theScanSeesTheDefect() {
        assertThat(ATTACHMENT_RULE.matcher("validateAttachmentsForUrgency(request);").find()).isTrue();
        assertThat(ATTACHMENT_RULE.matcher("obgynReferral.attachment.requiredForHighUrgency").find()).isTrue();
        assertThat(ATTACHMENT_RULE.matcher("applyAttachments(referral, request.getAttachments(), midwife);").find()).isFalse();
    }

    private static String read(String file) throws IOException {
        return SourceScan.stripComments(Files.readString(SERVICE.resolve(file), StandardCharsets.UTF_8));
    }
}
