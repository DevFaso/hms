package com.example.hms.architecture;

import com.example.hms.payload.dto.staff.StaffEligibleUserDTO;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r111 P3-05 (privacy): the staff form's account picker was filled from the whole user directory, so a hospital
 * admin saw patient accounts (a newborn's included) and every account's e-mail address in a drop-down.
 *
 * <p>The class: a picker built on the user directory, or one that prints contact details. This guard holds:
 * <ul>
 *   <li>the server's staff picker answers a name and a username, nothing else;</li>
 *   <li>its query keeps to one hospital and leaves patient accounts out, and the hospital must be the caller's;</li>
 *   <li>no portal drop-down option prints or carries an e-mail address (one allowlisted, with its defect id);</li>
 *   <li>no portal screen but the directory's own fills a picker from the user directory.</li>
 * </ul>
 */
@DisplayName("Account pickers show no patient account and no e-mail address")
class StaffPickerPrivacyGuardTest {

    private static final Path PORTAL = Path.of("../hospital-portal/src/app");
    private static final Path STAFF_SERVICE = Path.of("src/main/java/com/example/hms/service/StaffServiceImpl.java");
    private static final Path ASSIGNMENTS = Path.of(
        "src/main/java/com/example/hms/repository/UserRoleHospitalAssignmentRepository.java");

    private static final Pattern OPTION = Pattern.compile("<option\\b([^>]*+)>(.*?)</option>", Pattern.DOTALL);
    private static final Pattern DIRECTORY_CALL = Pattern.compile("userService\\.(?:list|search)\\(");

    /** Options whose value (never their text) is still an e-mail, each with why and its follow-up. */
    private static final Map<String, String> EMAIL_VALUE_ALLOWED = Map.of(
        "departments/department-list.html",
        "R111-P3-05 follow-up: the head-of-department picker lists this hospital's staff by name; the save endpoint "
            + "still takes the head's e-mail, so the value carries it. Not displayed, never a patient.");

    /** Screens that may read the user directory: the directory itself, and super-admin tools showing names only. */
    private static final Map<String, String> DIRECTORY_READERS = Map.of(
        "users/user-list.ts", "the user directory page itself",
        "super-admin/emergency/emergency.ts", "super-admin emergency access: names and usernames, never e-mails",
        "super-admin/audit-search/audit-search.ts", "super-admin audit: super-admin accounts by name or username");

    @Test
    @DisplayName("the staff picker answers a name and a username, never a contact detail")
    void pickerCarriesNoContactDetail() {
        List<String> components = Arrays.stream(StaffEligibleUserDTO.class.getRecordComponents())
            .map(RecordComponent::getName).toList();
        assertThat(components).containsExactly("id", "name", "username");
        assertThat(components.stream().map(c -> c.toLowerCase(Locale.ROOT)))
            .noneMatch(c -> c.contains("mail") || c.contains("phone") || c.contains("address"));
    }

    @Test
    @DisplayName("the picker's query keeps to one of the caller's hospitals and leaves patient accounts out")
    void pickerQueryIsScopedAndExcludesPatients() throws IOException {
        String repository = Files.readString(ASSIGNMENTS, StandardCharsets.UTF_8);
        int at = repository.indexOf("findStaffEligibleUsers");
        assertThat(at).isPositive();
        String query = repository.substring(repository.lastIndexOf("@Query", at), at);
        assertThat(query).contains("a.hospital.id = :hospitalId").contains("NOT IN ('ROLE_PATIENT', 'PATIENT')")
            .contains("a.active = true").contains("isDeleted = false");

        String service = SourceScan.stripComments(Files.readString(STAFF_SERVICE, StandardCharsets.UTF_8));
        assertThat(SourceScan.methodBody(service, "staffEligibleUsers"))
            .as("the hospital asked for must be one of the caller's (QA r111 P3-05)")
            .contains("requireHospitalScope(hospitalId")
            .as("and one the caller administers, not merely works at (review of #1732)")
            .contains("administersStaffAt(hospitalId)");
    }

    @Test
    @DisplayName("no drop-down option in the portal prints or carries an e-mail address")
    void noOptionShowsAnEmail() throws IOException {
        List<String> leaks = new ArrayList<>();
        for (Path file : portalFiles(".html")) {
            String rel = PORTAL.relativize(file).toString().replace('\\', '/');
            String html = Files.readString(file, StandardCharsets.UTF_8);
            Matcher option = OPTION.matcher(html);
            while (option.find()) {
                boolean inText = option.group(2).contains(".email");
                boolean inValue = option.group(1).contains(".email");
                if (inText || (inValue && !EMAIL_VALUE_ALLOWED.containsKey(rel))) {
                    leaks.add(rel + ":" + SourceScan.lineOf(html, option.start()));
                }
            }
        }
        assertThat(leaks).as("a picker shows e-mail addresses: list people by name (and username) only "
            + "(QA r111 P3-05)" + SourceScan.MANDATE).isEmpty();
    }

    @Test
    @DisplayName("only the directory page fills a list from the user directory")
    void noPickerIsBuiltOnTheUserDirectory() throws IOException {
        List<String> readers = new ArrayList<>();
        for (Path file : portalFiles(".ts")) {
            String rel = PORTAL.relativize(file).toString().replace('\\', '/');
            if (rel.endsWith(".spec.ts") || DIRECTORY_READERS.containsKey(rel)) {
                continue;
            }
            if (DIRECTORY_CALL.matcher(Files.readString(file, StandardCharsets.UTF_8)).find()) {
                readers.add(rel);
            }
        }
        assertThat(readers).as("the user directory holds patient accounts and e-mail addresses: a picker asks a "
            + "purpose-built endpoint (GET /staff/eligible-users for the staff form) (QA r111 P3-05)"
            + SourceScan.MANDATE).isEmpty();
        for (String allowed : DIRECTORY_READERS.keySet()) {
            assertThat(PORTAL.resolve(allowed)).as("allowlisted, but gone: delete its line").exists();
        }
    }

    private static List<Path> portalFiles(String suffix) throws IOException {
        try (Stream<Path> files = Files.walk(PORTAL)) {
            return files.filter(f -> f.toString().endsWith(suffix)).toList();
        }
    }
}
