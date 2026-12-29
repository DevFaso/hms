package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R125-D-01: an urgent or STAT laboratory order and an urgent imaging order were stored with their priority
 * and told to nobody. Whoever works an order learns that it is urgent from {@code UrgentOrderNotices}, and an
 * order becomes urgent work in more than one place: placed, edited, authorised, moved by a status write.
 *
 * <p>Every service method that saves a laboratory or an imaging order is listed here. It tells the laboratory
 * or the imaging team ({@link #TELLS}), or it says why its write cannot make an order urgent work
 * ({@link #CANNOT_MAKE_URGENT_WORK}). A new method that saves an order fails until somebody decides.
 */
@DisplayName("Every write of a laboratory or imaging order tells who works it when it becomes urgent")
class UrgentOrderNoticeGuardTest {

    private static final Path SERVICES = Path.of("src/main/java/com/example/hms/service");
    private static final Pattern REPOSITORY_FIELD =
        Pattern.compile("\\b(?:LabOrderRepository|ImagingOrderRepository|UltrasoundOrderRepository|ProcedureOrderRepository)\\s++(\\w++)\\s*+;");
    private static final Pattern METHOD =
        Pattern.compile("\\n    (?:public|private|protected|static)\\s[^;{=(]*?\\b(\\w++)\\s*+\\(");

    /** {@code file#method}: the call that tells the people who work the order. */
    private static final Map<String, String> TELLS = Map.of(
        "impl/ProcedureOrderServiceImpl.java#createProcedureOrder", "procedureSaved(",
        "impl/UltrasoundServiceImpl.java#createOrder", "ultrasoundSaved(",
        "impl/UltrasoundServiceImpl.java#updateOrder", "ultrasoundSaved(",

        "LabResultServiceImpl.java#createReflexChildOrder", "labOrderSaved(",

        "LabOrderServiceImpl.java#createLabOrder", "tellLaboratoryIfUrgent(",
        "LabOrderServiceImpl.java#updateLabOrder", "tellLaboratoryIfUrgent(",
        "impl/ImagingOrderServiceImpl.java#createOrder", "tellImagingIfUrgent(",
        "impl/ImagingOrderServiceImpl.java#updateOrder", "tellImagingIfUrgent(",
        "impl/ImagingOrderServiceImpl.java#updateOrderStatus", "tellImagingIfUrgent(",
        "impl/ImagingOrderServiceImpl.java#captureProviderSignature", "tellImagingIfUrgent(");

    /** {@code file#method}: why the write neither raises a priority nor brings an order into force. */
    private static final Map<String, String> CANNOT_MAKE_URGENT_WORK = Map.ofEntries(
        Map.entry("impl/UltrasoundServiceImpl.java#markReportReviewed", "completes a reviewed order"),
        Map.entry("impl/UltrasoundServiceImpl.java#cancelOrder", "cancellation"),
        Map.entry("impl/UltrasoundServiceImpl.java#createOrUpdateReport", "reporting"),
        Map.entry("impl/ProcedureOrderServiceImpl.java#updateProcedureOrder", "urgency is fixed at creation"),
        Map.entry("impl/ProcedureOrderServiceImpl.java#cancelProcedureOrder", "cancellation"),
        Map.entry("LabOrderServiceImpl.java#voidLabOrder", "ends the order: entered in error"),
        Map.entry("LabOrderServiceImpl.java#transitionLabOrderStatus",
            "moves an order the laboratory already works along its steps, or cancels it; the priority is not written"),
        Map.entry("LabOrderServiceImpl.java#cancelReflexOrderNoLongerIndicated", "cancels the order"),
        Map.entry("impl/ImagingOrderServiceImpl.java#withdrawPendingRequest", "withdraws a request that waits"),
        Map.entry("impl/ImagingOrderServiceImpl.java#applyAuthorization",
            "records the insurer's number; an urgent order was in force, and told, before it"),
        Map.entry("impl/ImagingOrderServiceImpl.java#checkInPatient", "the patient is at the imaging desk"),
        Map.entry("impl/ImagingOrderServiceImpl.java#recordExam", "the exam is being done"),
        Map.entry("impl/ImagingReportServiceImpl.java#promoteOrderToResultsAvailable", "the study is reported"));

    @Test
    void everyMethodThatSavesAnOrderTellsOrSaysWhyNot() throws IOException {
        Map<String, String> saving = methodsThatSaveAnOrder();

        assertThat(saving).as("the scan must find the order writes, or it guards nothing").hasSizeGreaterThan(10);
        assertThat(saving.keySet().stream()
            .filter(site -> !TELLS.containsKey(site) && !CANNOT_MAKE_URGENT_WORK.containsKey(site)).toList())
            .as("a service method that saves a laboratory or imaging order and was never decided about: can its write "
                + "make the order urgent work (placed, raised to urgent or STAT, brought into force)? Then call "
                + "UrgentOrderNotices and list it in TELLS; otherwise list it in CANNOT_MAKE_URGENT_WORK with why "
                + "(QA R125-D-01)" + SourceScan.MANDATE)
            .isEmpty();
        TELLS.forEach((site, call) -> assertThat(saving.get(site))
            .as("%s must tell who works the order: %s", site, call).isNotNull().contains(call));
        CANNOT_MAKE_URGENT_WORK.forEach((site, why) -> {
            assertThat(why).as(site).isNotBlank();
            assertThat(saving).as("listed, but it no longer saves an order (or no longer exists): delete its line")
                .containsKey(site);
        });
    }

    @Test
    void theNoticesReadTheirRecipientsByCurrentRoleAtTheHospitalThatPerforms() throws IOException {
        String notices = SourceScan.stripComments(Files.readString(
            SERVICES.resolve("notification/UrgentOrderNotices.java"), StandardCharsets.UTF_8));
        // The one recipient read: an active staff record at that hospital whose role there is current (#1923).
        assertThat(notices).contains("staffRepository.findActiveUsernamesByHospitalAndRole(hospitalId, role)");
        assertThat(count(notices, "staffRepository.")).as("recipient reads").isEqualTo(1);
        assertThat(notices).doesNotContain("SmsService", "EmailService", "getFullName", "getPatient()");
        // « Does this request wait for a physician » has one answer (ImagingOrderAuthorisation.awaitsPhysician),
        // which also knows an unsigned nurse's or midwife's request with no explicit flag; the notice is handed it.
        assertThat(notices).doesNotContain("getPhysicianAuthorisationRequired", "getProviderSignedAt");
        String imaging = SourceScan.stripComments(Files.readString(
            SERVICES.resolve("impl/ImagingOrderServiceImpl.java"), StandardCharsets.UTF_8));
        assertThat(imaging).contains("imagingOrderSaved(saved, authorisation().awaitsPhysician(saved), before)");
        assertThat(count(imaging, "ImagingBefore.of(order,")).isEqualTo(count(imaging, "ImagingBefore.of("));
        assertThat(count(imaging, "authorisation().awaitsPhysician(order));")).isGreaterThanOrEqualTo(3);
        String repository = Files.readString(
            Path.of("src/main/java/com/example/hms/repository/StaffRepository.java"), StandardCharsets.UTF_8);
        int query = repository.lastIndexOf("@Query", repository.indexOf("findActiveUsernamesByHospitalAndRole("));
        assertThat(repository.substring(query, repository.indexOf("findActiveUsernamesByHospitalAndRole(")))
            .contains("s.hospital.id = :hospitalId", "s.active = true", "HOLDS_ROLE_NOW_JPQL");
    }

    /** {@code file#method} to the method's body, for each service method that saves through an order repository. */
    private static Map<String, String> methodsThatSaveAnOrder() throws IOException {
        Map<String, String> found = new TreeMap<>();
        List<Path> files;
        try (Stream<Path> walk = Files.walk(SERVICES)) {
            files = walk.filter(path -> path.toString().endsWith(".java")).toList();
        }
        for (Path file : files) {
            String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
            Matcher field = REPOSITORY_FIELD.matcher(code);
            while (field.find()) {
                Pattern save = Pattern.compile("\\b" + field.group(1) + "\\.save(?:All|AndFlush)?\\(");
                Matcher method = METHOD.matcher(code);
                while (method.find()) {
                    int close = SourceScan.closingParen(code, code.indexOf('(', method.start(1)));
                    int brace = SourceScan.indexOfOutsideLiterals(code, '{', close);
                    int semicolon = SourceScan.indexOfOutsideLiterals(code, ';', close);
                    if (brace < 0 || (semicolon >= 0 && semicolon < brace)) {
                        continue;
                    }
                    String body = code.substring(brace, SourceScan.closingBrace(code, brace) + 1);
                    if (save.matcher(body).find()) {
                        found.put(SERVICES.relativize(file).toString().replace('\\', '/') + "#" + method.group(1), body);
                    }
                }
            }
        }
        return found;
    }

    private static int count(String text, String needle) {
        int n = 0;
        for (int at = text.indexOf(needle); at >= 0; at = text.indexOf(needle, at + needle.length())) {
            n++;
        }
        return n;
    }
}
