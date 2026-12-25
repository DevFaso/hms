package com.example.hms.architecture;

import com.example.hms.service.notification.SensitiveWording;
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
import java.util.Properties;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Scorecard K4: messages, attachments and links disclose the minimum. An SMS is read on a shared
 * phone and kept on a lock screen; an e-mail is forwarded and previewed. So:
 * <ul>
 *   <li>every outgoing message template (SMS, e-mail, verification code) of every bundle and locale
 *       is listed in {@code docs/security/message-disclosure-inventory.md} with its fields and
 *       verdict: a new template fails here until it is reviewed and listed;</li>
 *   <li>no template's own words reveal a protected category ({@link SensitiveWording}: HIV, STI,
 *       pregnancy, mental health, substance use, sexual violence), in any locale;</li>
 *   <li>every SMS takes at most the arguments it was reviewed with ({@link #SMS_ARGUMENTS}): a new
 *       {@code {n}}, the way a medicine or a test name gets in, fails until reviewed;</li>
 *   <li>the code that writes an SMS reads no clinical value and no full name;</li>
 *   <li>the invoice mailed to a patient is the minimum-disclosure copy;</li>
 *   <li>an activation code goes to the person it activates and to nobody else: the registrar's and the
 *       hospital's copies say where it was sent, masked;</li>
 *   <li>an invoice is mailed to addresses on file (the patient's own, a guarantor's) or to another with a recorded
 *       reason, to a small number of them, each traced masked;</li>
 *   <li>the in-app notification, which can name a patient, a test and a value, is encrypted at rest.</li>
 * </ul>
 */
@DisplayName("Messages, attachments and links disclose the minimum (K4)")
class MessageDisclosureGuardTest {

    private static final Path BUNDLES = Path.of("src/main/resources/i18n");
    private static final Path INVENTORY = Path.of("../docs/security/message-disclosure-inventory.md");
    private static final Path SERVICES = Path.of("src/main/java/com/example/hms/service");

    /** The keys that are the text of a message leaving the system (SMS, e-mail, verification code). */
    private static final Pattern OUTGOING = Pattern.compile(
        "^(?:sms\\.|email\\.|recipientVerification\\.|encounter\\.visitSummary\\.email\\.|refill\\.request\\.email\\.)");

    /** An inventory entry: a key or a key prefix ending in {@code .*}, in backticks. */
    private static final Pattern INVENTORY_ENTRY = Pattern.compile("`((?:sms|email|recipientVerification|encounter"
        + "\\.visitSummary\\.email|refill\\.request\\.email)\\.[A-Za-z0-9_.]*(?:\\*)?)`");

    /**
     * The highest {@code {n}} each SMS was reviewed with (-1: none), in any locale. Only a reviewer adds a key or
     * raises a number, after checking what the new argument carries: a first name, a date, a time, a hospital or
     * pharmacy, a code, a link to the signed-in portal, initials. Never a medicine, a test, a value, a diagnosis
     * or a full name (the partner pharmacy's offer names the medicine to the pharmacy that must dispense it).
     */
    private static final Map<String, Integer> SMS_ARGUMENTS = new TreeMap<>(Map.ofEntries(
        Map.entry("sms.activation.hospital", 2),
        Map.entry("sms.activation.hospital.byEmail", 2),
        Map.entry("sms.activation.hospital.notSent", 2),
        Map.entry("sms.activation.hospital.unconfirmed", 2),
        Map.entry("sms.activation.patient", 2),
        Map.entry("sms.activation.registrar", 3),
        Map.entry("sms.activation.registrar.byEmail", 3),
        Map.entry("sms.activation.registrar.notSent", 3),
        Map.entry("sms.activation.registrar.platform", 2),
        Map.entry("sms.activation.registrar.platform.byEmail", 2),
        Map.entry("sms.activation.registrar.platform.notSent", 2),
        Map.entry("sms.activation.registrar.platform.unconfirmed", 2),
        Map.entry("sms.activation.registrar.unconfirmed", 3),
        Map.entry("sms.activation.staff", 3),
        Map.entry("sms.activation.staff.platform", 2),
        Map.entry("sms.appointment.confirmation", 2),
        Map.entry("sms.appointment.reminder", 2),
        Map.entry("sms.message.required", -1),
        Map.entry("sms.partner.autoRejected", 0),
        Map.entry("sms.staffInvitation", 1),
        Map.entry("sms.partner.heldForReview", 0),
        Map.entry("sms.partner.medicationFallback", -1),
        // K4-M3 rule (c): the reference and the line (medicine, strength, form, quantity), nothing about the
        // patient; ThirdPartySmsMinimisationGuardTest holds what the line may carry.
        Map.entry("sms.partner.offer", 1),
        Map.entry("sms.partner.offer.partial", 2),
        Map.entry("sms.partner.quantity", 0),
        Map.entry("sms.partner.patientAccepted", 0),
        Map.entry("sms.partner.patientDispensed", 0),
        Map.entry("sms.partner.pharmacyFallback", -1),
        Map.entry("sms.partner.reminder", 0),
        Map.entry("sms.partner.superseded", 0),
        Map.entry("sms.partner.withdrawn", 0),
        Map.entry("sms.passwordReset.changed", -1),
        Map.entry("sms.passwordReset.link", 0),
        Map.entry("sms.pharmacy.dispensed", 1),
        Map.entry("sms.pharmacy.outOfStock", 1),
        Map.entry("sms.pharmacy.outOfStock.backorder", -1),
        Map.entry("sms.pharmacy.outOfStock.backorder.dated", 0),
        Map.entry("sms.pharmacy.outOfStock.partner", 0),
        Map.entry("sms.pharmacy.outOfStock.print", -1),
        Map.entry("sms.pharmacy.readyCancelled", 1),
        Map.entry("sms.pharmacy.readyForCollection", 1),
        Map.entry("sms.pharmacy.readyReminder", 1),
        Map.entry("sms.pharmacy.refillReminder", 1),
        Map.entry("sms.phoneVerification.code", 1),
        Map.entry("sms.provider.authFailed", -1),
        Map.entry("sms.provider.invalidSender", -1),
        Map.entry("sms.provider.rejected", -1),
        Map.entry("sms.provider.unknownOutcome", -1),
        Map.entry("sms.provider.unreachable", -1),
        Map.entry("sms.recall.due", 0),
        Map.entry("sms.recipient.notAllowlisted", -1),
        Map.entry("sms.recipient.notSupported", -1),
        Map.entry("sms.result.available", 0),
        Map.entry("sms.staff.criticalImaging", 0),
        Map.entry("sms.staff.criticalImaging.escalation", 0),
        Map.entry("sms.staff.criticalLab", 0),
        Map.entry("sms.staff.criticalLab.escalation", 0),
        Map.entry("sms.staff.questionnaire", 0),
        Map.entry("sms.staff.questionnaire.escalation", 0),
        Map.entry("sms.staff.urgentAlert", 0),
        Map.entry("sms.username.reminder", 0),
        Map.entry("sms.waitlist.offer", 3),
        Map.entry("recipientVerification.code", 0)));

    /**
     * A staff member's own role, named in their account e-mails (« Sage-femme »): not patient information, so the
     * only outgoing text the sensitive-word scan does not read.
     */
    private static final String STAFF_ROLE_LABELS = "email.role.label.";

    /** What an SMS-writing method must not read: a clinical value or the full name. */
    private static final Pattern CLINICAL_READ = Pattern.compile("\\.(?:getFullName|getMedicationName|"
        + "getLabTestDefinition|getResultValue|getStudyType|getReportTitle|getInstrument|getImpression|getDiagnosis)"
        + "\\s*+\\(");

    /** The methods that compose a clinician's critical SMS ({file, method}). */
    private static final List<String[]> STAFF_SMS_WRITERS = List.of(
        new String[] {"CriticalValueNotificationService.java", "smsText"},
        new String[] {"ImagingCriticalNotificationService.java", "sendSmsBestEffort"},
        new String[] {"ImagingCriticalNotificationService.java", "smsInitials"},
        new String[] {"pro/ProScreeningEscalationService.java", "smsText"},
        new String[] {"escalation/UrgentEscalationSupport.java", "smsAfterCommit"});

    @Test
    @DisplayName("every outgoing message template is in the disclosure inventory, and every entry still exists")
    void everyTemplateIsInventoried() throws IOException {
        Set<String> entries = inventoryEntries();
        Set<String> keys = new TreeSet<>();
        for (Path bundle : bundles()) {
            for (String key : load(bundle).stringPropertyNames()) {
                if (OUTGOING.matcher(key).find()) {
                    keys.add(key);
                }
            }
        }
        assertThat(keys).as("outgoing message keys found").hasSizeGreaterThan(150);
        List<String> missing = keys.stream().filter(key -> entries.stream().noneMatch(e -> covers(e, key))).toList();
        assertThat(missing).as("an outgoing message template that is not in docs/security/message-disclosure-"
            + "inventory.md: review what it discloses (the K4 rule there) and list it with its fields and verdict")
            .isEmpty();
        List<String> broad = entries.stream().filter(e -> e.endsWith(".*") && !familyWildcard(e)).toList();
        assertThat(broad).as("a wildcard entry must name one message family under its root (`email.invoice.*`), "
            + "never a whole namespace (`email.*`, `encounter.visitSummary.email.*`): list those keys one by one")
            .isEmpty();
        List<String> stale = entries.stream().filter(e -> keys.stream().noneMatch(key -> covers(e, key))).toList();
        assertThat(stale).as("an inventory entry that names no template any more: remove it").isEmpty();
    }

    @Test
    @DisplayName("no outgoing template's own words reveal a protected category, in any locale")
    void noTemplateNamesASensitiveCategory() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (Path bundle : bundles()) {
            Properties properties = load(bundle);
            for (String key : properties.stringPropertyNames()) {
                if (!OUTGOING.matcher(key).find() || key.startsWith(STAFF_ROLE_LABELS)) {
                    continue;
                }
                String hit = SensitiveWording.firstMatch(properties.getProperty(key));
                if (hit != null) {
                    offenders.add(bundle.getFileName() + " " + key + " (« " + hit + " »)");
                }
            }
        }
        assertThat(offenders).as("a message template names a protected category (HIV, STI, pregnancy, mental "
            + "health, substance use, sexual violence): a message says that something is available and where, "
            + "never what").isEmpty();
    }

    @Test
    @DisplayName("every SMS takes only the arguments it was reviewed with")
    void smsArgumentsAreFrozen() throws IOException {
        Pattern placeholder = Pattern.compile("\\{(\\d+)");
        List<String> offenders = new ArrayList<>();
        for (Path bundle : bundles()) {
            Properties properties = load(bundle);
            for (String key : properties.stringPropertyNames()) {
                if (!key.startsWith("sms.") && !key.equals("recipientVerification.code")) {
                    continue;
                }
                Integer reviewed = SMS_ARGUMENTS.get(key);
                if (reviewed == null) {
                    offenders.add(bundle.getFileName() + " " + key + " is a new SMS");
                    continue;
                }
                Matcher m = placeholder.matcher(properties.getProperty(key));
                while (m.find()) {
                    if (Integer.parseInt(m.group(1)) > reviewed) {
                        offenders.add(bundle.getFileName() + " " + key + " takes {" + m.group(1) + "}");
                    }
                }
            }
        }
        assertThat(offenders).as("an SMS with an argument nobody reviewed: a medicine, a test, a value or a full "
            + "name must never reach a text message. Check what the argument carries, then record it in "
            + "SMS_ARGUMENTS and in the inventory").isEmpty();
    }

    @Test
    @DisplayName("the code that writes a patient's or a clinician's SMS reads no clinical value and no full name")
    void smsWritersReadNoClinicalValue() throws IOException {
        List<String> offenders = new ArrayList<>();
        for (String[] writer : STAFF_SMS_WRITERS) {
            String source = SourceScan.stripComments(Files.readString(SERVICES.resolve(writer[0]),
                StandardCharsets.UTF_8));
            String body = SourceScan.methodBody(source, writer[1]);
            if (body == null) {
                offenders.add(writer[0] + "#" + writer[1] + " is gone (update STAFF_SMS_WRITERS)");
            } else if (CLINICAL_READ.matcher(body).find()) {
                offenders.add(writer[0] + "#" + writer[1]);
            }
        }
        // The pharmacy SMS: the first name and the pharmacy, never the medicine.
        String pharmacy = SourceScan.stripComments(Files.readString(
            SERVICES.resolve("pharmacy/PharmacyServiceSupport.java"), StandardCharsets.UTF_8));
        if (CLINICAL_READ.matcher(pharmacy).find() || pharmacy.contains("medicationName")) {
            offenders.add("pharmacy/PharmacyServiceSupport.java (the patient's pharmacy SMS)");
        }
        // The patient's ledger notices take the hospital, a date and a time (PatientNotificationRoutingGuardTest).
        String renderer = SourceScan.stripComments(Files.readString(
            SERVICES.resolve("notification/PatientNotificationRenderer.java"), StandardCharsets.UTF_8));
        if (CLINICAL_READ.matcher(renderer).find()) {
            offenders.add("notification/PatientNotificationRenderer.java");
        }
        assertThat(offenders).as("an SMS writer reads a clinical value or the full name: an SMS carries the "
            + "patient's initials or first name and a neutral event, the rest stays behind the sign-in").isEmpty();
    }

    @Test
    @DisplayName("the invoice mailed to a patient is the minimum-disclosure copy")
    void theMailedInvoiceIsTheMinimumCopy() throws IOException {
        String source = SourceScan.stripComments(Files.readString(SERVICES.resolve("InvoiceEmailService.java"),
            StandardCharsets.UTF_8));
        assertThat(source).as("InvoiceEmailService attaches generateMailedInvoicePdf (no test or medicine "
                + "names), never the desk copy")
            .contains("generateMailedInvoicePdf(").doesNotContain("generateInvoicePdf(");
    }

    /** The copies of an activation message that go to somebody other than the person activated. */
    private static final List<String> STAFF_COPY_KEYS = List.of("sms.activation.registrar",
        "sms.activation.registrar.platform", "sms.activation.hospital");

    /**
     * QA r117: the same copies when the person's message did NOT go out, or when the provider never said.
     * The service picks one by the real outcome of the send, so no copy claims a delivery that did not happen.
     */
    private static final List<String> STAFF_COPY_OUTCOMES = List.of(".notSent", ".unconfirmed", ".byEmail");

    @Test
    @DisplayName("the registrar's and the hospital's copies of an activation never carry the code")
    void staffCopiesOfAnActivationCarryNoCode() throws IOException {
        String source = SourceScan.stripComments(Files.readString(
            SERVICES.resolve("UserRoleHospitalAssignmentServiceImpl.java"), StandardCharsets.UTF_8));
        for (String writer : List.of("notifyRegistrarBySms", "notifyHospitalBySms")) {
            String body = SourceScan.methodBody(source, writer);
            assertThat(body).as(writer + " is gone (update this guard)").isNotNull();
            assertThat(body).as(writer + " reads the activation code: the copy says where the code was sent "
                + "(masked), never the code").doesNotContainIgnoringCase("confirmationCode");
        }
        // Wherever a copy is written, in any service: no code among its arguments.
        Pattern copyWithCode = Pattern.compile(
            "\"sms\\.activation\\.(?:registrar|hospital)[^;]*?(?i:confirmationCode|getConfirmationCode|\\bcode\\b)");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(SERVICES)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (copyWithCode.matcher(code).find()) {
                    offenders.add(SERVICES.relativize(file).toString());
                }
            }
        }
        assertThat(offenders).as("a staff copy of an activation message is composed with the code").isEmpty();
        // The templates: the copy states that a code was sent, in every locale, and takes no new argument
        // (SMS_ARGUMENTS); the person's own message is the only one that says « Code : ».
        for (Path bundle : bundles()) {
            Properties properties = load(bundle);
            for (String key : STAFF_COPY_KEYS) {
                String text = properties.getProperty(key);
                if (text != null) {
                    assertThat(text).as(bundle.getFileName() + " " + key)
                        .containsPattern("(?i)sent to|envoy[ée] à|enviado a");
                }
            }
        }
    }

    @Test
    @DisplayName("QA r117: a copy says « sent » only when the message went out; the other outcomes have their own words")
    void staffCopiesStateTheRealOutcome() throws IOException {
        Pattern sent = Pattern.compile("(?i)\\bcode sent to|\\bCode d'activation envoy[ée] à|activacion enviado a");
        Pattern notSent = Pattern.compile("NOT sent|NON envoy[ée]|NO enviado");
        Pattern unconfirmed = Pattern.compile("(?i)not confirmed|non confirm[ée]|no confirmado");
        for (Path bundle : bundles()) {
            Properties properties = load(bundle);
            if (properties.getProperty(STAFF_COPY_KEYS.get(0)) == null) {
                continue;
            }
            for (String key : STAFF_COPY_KEYS) {
                String refused = properties.getProperty(key + ".notSent");
                String unknown = properties.getProperty(key + ".unconfirmed");
                assertThat(refused).as(bundle.getFileName() + " " + key + ".notSent").isNotNull()
                    .containsPattern(notSent).doesNotContainPattern(sent).doesNotContainPattern("\\d{4,}");
                assertThat(properties.getProperty(key + ".byEmail")).as(bundle.getFileName() + " " + key + ".byEmail")
                    .isNotNull().containsPattern("(?i)e-?mail|correo").doesNotContainPattern(sent)
                    .doesNotContainPattern("\\d{4,}");
                assertThat(unknown).as(bundle.getFileName() + " " + key + ".unconfirmed").isNotNull()
                    .containsPattern(unconfirmed).doesNotContainPattern(sent).doesNotContainPattern("\\d{4,}");
            }
        }
        // The service: the outcome of the person's own message picks the copy, and every writer takes it.
        String source = SourceScan.stripComments(Files.readString(
            SERVICES.resolve("UserRoleHospitalAssignmentServiceImpl.java"), StandardCharsets.UTF_8));
        for (String writer : List.of("notifyRegistrarBySms", "notifyHospitalBySms")) {
            String body = SourceScan.methodBody(source, writer);
            assertThat(body).as(writer + " is gone (update this guard)").isNotNull();
            assertThat(body).as(writer + " words its copy without the outcome of the person's message: the copy "
                + "would say « sent » whatever the gateway answered").containsPattern(
                    "\"sms\\.activation\\.(?:registrar|hospital)(?:\\.platform)?\"\\s*\\+\\s*outcome");
        }
        for (String suffix : STAFF_COPY_OUTCOMES) {
            assertThat(source).as("the copy outcome " + suffix + " is no longer chosen by the service")
                .contains("\"" + suffix + "\"");
        }
        // Wherever else a copy is composed, it is not composed as a bare « sent » either.
        Pattern bareCopy = Pattern.compile("\"sms\\.activation\\.(?:registrar|hospital)(?:\\.platform)?\"(?!\\s*\\+)");
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java/com/example/hms"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")
                    && !f.endsWith("FrenchMessageSource.java")).sorted().toList()) {
                if (bareCopy.matcher(SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8))).find()) {
                    offenders.add(file.getFileName().toString());
                }
            }
        }
        assertThat(offenders).as("an activation copy composed without the outcome of the send").isEmpty();
    }

    @Test
    @DisplayName("an invoice is mailed to addresses on file or with a recorded reason, a few at most, each traced")
    void invoiceRecipientsAreCheckedAndTraced() throws IOException {
        String source = SourceScan.stripComments(Files.readString(SERVICES.resolve("InvoiceEmailService.java"),
            StandardCharsets.UTF_8));
        int checked = source.indexOf("recipientPolicy.classify(");
        int sent = source.indexOf(".emailWithAttachment(");
        int traced = source.indexOf("auditRecipients(invoice, recipients");
        assertThat(checked).as("InvoiceEmailService settles the recipients (InvoiceMailRecipients)").isPositive();
        assertThat(sent).as("the recipients are settled before the mail is sent").isGreaterThan(checked);
        assertThat(traced).as("each recipient is traced once the mail is sent").isGreaterThan(sent);
        assertThat(SourceScan.methodBody(source, "auditRecipients")).as("the trace holds the masked address")
            .contains("recipient.masked()").doesNotContain("recipient.address()", "req.to()", "req.message()");
        assertThat(com.example.hms.payload.dto.EmailInvoiceRequest.MAX_RECIPIENTS)
            .as("one invoice e-mail reaches a small number of addresses").isLessThanOrEqualTo(3);
        // The mail with an attachment to addresses staff chose has this one caller.
        List<String> callers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (code.contains(".emailWithAttachment(")) {
                    callers.add(file.getFileName().toString());
                }
            }
        }
        assertThat(callers).as("a new sender of a mail with an attachment to staff-chosen addresses: settle "
            + "and trace its recipients as InvoiceEmailService does, then list it here")
            .containsExactly("InvoiceEmailService.java");
    }

    @Test
    @DisplayName("the in-app notification body and its arguments are encrypted at rest, and never searched in SQL")
    void theInAppNotificationIsEncryptedAtRest() throws IOException {
        String entity = SourceScan.stripComments(Files.readString(
            Path.of("src/main/java/com/example/hms/model/Notification.java"), StandardCharsets.UTF_8));
        assertThat(entity).containsPattern(
            "@Convert\\(converter = EncryptedStringConverter\\.class\\)\\s+@Column\\([^)]*\\)\\s+private String message;");
        assertThat(entity).containsPattern("@Convert\\(converter = SealedJsonListConverter\\.class\\)[^;]*"
            + "private List<Object> messageArgs;");
        String repository = SourceScan.stripComments(Files.readString(
            Path.of("src/main/java/com/example/hms/repository/NotificationRepository.java"), StandardCharsets.UTF_8));
        assertThat(repository).as("a query on the notification body: the column is ciphertext, match it in "
            + "memory as NotificationServiceImpl#searched does").doesNotContainPattern("(?:By|And|Or)Message(?!Key|Args)")
            .doesNotContain("n.message ");
    }

    @Test
    @DisplayName("the sensitive lexicon matches whole abbreviations and stems, ignoring case and accents")
    void lexiconBehaves() {
        assertThat(SensitiveWording.reveals("Sérologie VIH")).isTrue();
        assertThat(SensitiveWording.reveals("Test de GROSSESSE")).isTrue();
        assertThat(SensitiveWording.reveals("Échographie obstétricale")).isTrue();
        assertThat(SensitiveWording.reveals("Consultation psychiatrique")).isTrue();
        assertThat(SensitiveWording.reveals("Dépistage IST")).isTrue();
        assertThat(SensitiveWording.reveals("Consultation sage-femme")).isTrue();
        assertThat(SensitiveWording.reveals("Caryotype")).isTrue();
        assertThat(SensitiveWording.reveals("Test de paternité")).isTrue();
        assertThat(SensitiveWording.reveals("Électrophorèse de l'hémoglobine")).isTrue();
        assertThat(SensitiveWording.reveals("Drépanocytose")).isTrue();
        assertThat(SensitiveWording.reveals("GeneXpert")).isTrue();
        assertThat(SensitiveWording.reveals("Recherche de BK")).isTrue();
        assertThat(SensitiveWording.reveals("Planning familial")).isTrue();
        assertThat(SensitiveWording.reveals("Gynécologie")).isTrue();
        assertThat(SensitiveWording.reveals("Échographie pelvienne")).isTrue();
        assertThat(SensitiveWording.reveals("Soins néonatals")).isTrue();
        assertThat(SensitiveWording.reveals("Liste des rendez-vous")).isFalse();
        assertThat(SensitiveWording.reveals("Pansement violet")).isFalse();
        assertThat(SensitiveWording.reveals("Consultation")).isFalse();
        assertThat(SensitiveWording.reveals(null)).isFalse();
    }

    /** A wildcard that names a family under one of the {@link #OUTGOING} roots, not the root itself. */
    private static boolean familyWildcard(String entry) {
        String prefix = entry.substring(0, entry.length() - 1); // keeps the trailing dot
        Matcher root = OUTGOING.matcher(prefix);
        return root.find() && prefix.length() > root.end() + 1;
    }

    private static boolean covers(String entry, String key) {
        return entry.endsWith(".*") ? key.startsWith(entry.substring(0, entry.length() - 1)) : entry.equals(key);
    }

    private static Set<String> inventoryEntries() throws IOException {
        assertThat(INVENTORY).as("docs/security/message-disclosure-inventory.md").exists();
        Set<String> entries = new TreeSet<>();
        Matcher m = INVENTORY_ENTRY.matcher(Files.readString(INVENTORY, StandardCharsets.UTF_8));
        while (m.find()) {
            entries.add(m.group(1));
        }
        return entries;
    }

    private static List<Path> bundles() throws IOException {
        try (Stream<Path> files = Files.list(BUNDLES)) {
            return files.filter(f -> f.getFileName().toString().endsWith(".properties")).sorted().toList();
        }
    }

    private static Properties load(Path bundle) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(bundle, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
