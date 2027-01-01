package com.example.hms.architecture;

import com.example.hms.enums.AboGroup;
import com.example.hms.enums.RhFactor;
import com.example.hms.model.PatientBloodGroup;
import com.example.hms.payload.dto.transfusion.AntibodyStatusResponseDTO;
import com.example.hms.payload.dto.transfusion.GroupKnownElsewhereDTO;
import com.example.hms.payload.dto.transfusion.OPositiveReleaseDecisionDTO;
import com.example.hms.payload.dto.transfusion.TransfusionRequestResponseDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r125 I-01: a patient typed at another hospital read « not typed » on every screen of the blood bank, although
 * the chart said the group. The blood bank now shows it, and two things must stay true:
 * <ol>
 *   <li>it is SHOWN: the answers behind the request panel, the emergency release, the bedside check, the new
 *       request form and the exposure follow-up carry it, and the portal screens that say « not typed » show it;</li>
 *   <li>it DECIDES nothing: the value is text and a flag, is produced by one method under the chart's sharing
 *       rules, and no rule of the blood bank reads it. A group typed elsewhere never stands for a grouping here.</li>
 * </ol>
 */
@DisplayName("QA r125 I-01: a group typed elsewhere is shown by the blood bank and decides nothing")
class GroupKnownElsewhereGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");
    private static final Path STATUS_SERVICE = MAIN.resolve("service/transfusion/PatientBloodGroupStatusService.java");
    private static final Path BLOOD_BANK = MAIN.resolve("service/impl/TransfusionServiceImpl.java");
    private static final Path PORTAL_TRANSFUSION = Paths.get("../hospital-portal/src/app/transfusion");
    private static final Path PORTAL_I18N = Paths.get("../hospital-portal/src/assets/i18n");
    /** The portal's words for « this hospital has not typed the patient ». */
    private static final Pattern SAYS_NOT_TYPED = Pattern.compile(
        "TRANSFUSION\\.(UNTYPED|NO_GROUP_ON_FILE|EMERGENCY_UNTYPED|BEDSIDE\\.GROUP_UNKNOWN)'");
    private static final String SHOWS_IT = "<app-group-known-elsewhere";

    private static String read(Path file) throws IOException {
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static Set<String> mainFilesContaining(String needle) throws IOException {
        Set<String> hits = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                if (read(file).contains(needle)) {
                    hits.add(MAIN.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        return hits;
    }

    @Test
    @DisplayName("the value is text and a flag: nothing a compatibility rule can take")
    void theValueCannotStandForAGrouping() {
        List<String> types = Arrays.stream(GroupKnownElsewhereDTO.class.getRecordComponents())
            .map(RecordComponent::getType).map(Class::getName).toList();

        assertThat(types).doesNotContain(AboGroup.class.getName(), RhFactor.class.getName(),
            PatientBloodGroup.class.getName());
        assertThat(types).isSubsetOf(String.class.getName(), boolean.class.getName(),
            java.time.LocalDateTime.class.getName());
    }

    @Test
    @DisplayName("one method produces it, under the chart's sharing rules, and only display code calls it")
    void oneSourceAndOnlyDisplayReadsIt() throws IOException {
        assertThat(mainFilesContaining("new GroupKnownElsewhereDTO("))
            .containsExactly("service/transfusion/PatientBloodGroupStatusService.java");
        String status = read(STATUS_SERVICE);
        assertThat(status).contains("sharedGrouping(patientId, hospitalId)");
        assertThat(status).as("the read never joins the transaction of the write it is shown with")
            .contains("PROPAGATION_REQUIRES_NEW").contains("ownTransaction.setReadOnly(true)");
        assertThat(status).as("the chart and the blood bank ask the sharing rules in one place")
            .containsOnlyOnce("policy.readableHospitalIds(");
        // Another hospital's grouping is read as an entity by the status service only (and the patient's own record).
        assertThat(mainFilesContaining("findCurrentAtEveryHospital("))
            .containsExactlyInAnyOrder("repository/PatientBloodGroupRepository.java",
                "service/transfusion/PatientBloodGroupStatusService.java");

        assertThat(mainFilesContaining(".knownElsewhere("))
            .containsExactly("service/impl/TransfusionServiceImpl.java");
        String bloodBank = read(BLOOD_BANK);
        assertThat(bloodBank).as("one private helper asks the status service").containsOnlyOnce(".knownElsewhere(");
        // Every call of that helper hands the value straight to a response (or to the list's per-patient cache):
        // no condition, no rule, and nobody on the server reads the value back.
        Matcher calls = Pattern.compile("[^\\n]*[ (]groupKnownElsewhere\\([^\\n]*").matcher(bloodBank);
        int found = 0;
        while (calls.find()) {
            String line = calls.group().strip();
            if (line.startsWith("private ")) {
                continue;
            }
            found++;
            assertThat(line).as("the group typed elsewhere goes to a response only: " + line)
                .containsPattern("^(status|detail)\\.setGroupKnownElsewhere\\(|^known\\.put\\(");
        }
        assertThat(found).as("the request detail, the antibody status and the exposure follow-up").isEqualTo(3);
        assertThat(mainFilesContaining("getGroupKnownElsewhere(")).isEmpty();
    }

    @Test
    @DisplayName("the answers the blood bank's screens read carry it")
    void theAnswersCarryIt() {
        for (Class<?> answer : List.of(TransfusionRequestResponseDTO.class, AntibodyStatusResponseDTO.class,
                OPositiveReleaseDecisionDTO.class)) {
            assertThat(Arrays.stream(answer.getDeclaredFields()).map(java.lang.reflect.Field::getType))
                .as(answer.getSimpleName()).contains(GroupKnownElsewhereDTO.class);
        }
    }

    @Test
    @DisplayName("every blood bank screen that says « not typed » for one patient shows the group typed elsewhere")
    void everyScreenThatSaysNotTypedShowsIt() throws IOException {
        Set<String> screens = new TreeSet<>();
        try (Stream<Path> files = Files.walk(PORTAL_TRANSFUSION)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".html")).toList()) {
                String template = read(file);
                if (SAYS_NOT_TYPED.matcher(template).find()) {
                    screens.add(file.getFileName().toString());
                    assertThat(template).as(file.getFileName() + " says « not typed » and never shows what "
                        + "another hospital typed").contains(SHOWS_IT);
                }
            }
        }
        assertThat(screens).contains("transfusion.html");
        String page = read(PORTAL_TRANSFUSION.resolve("transfusion.html"));
        // The panel, the new request, the emergency release and the bedside check.
        assertThat(page.split(Pattern.quote(SHOWS_IT), -1).length - 1).isGreaterThanOrEqualTo(4);
        assertThat(read(PORTAL_TRANSFUSION.resolve("o-positive-releases/o-positive-releases.component.html")))
            .as("the exposure follow-up").contains(SHOWS_IT);
    }

    @Test
    @DisplayName("the words exist in English, French and Spanish")
    void theWordsExistInThreeLanguages() throws IOException {
        for (String language : List.of("en", "fr", "es")) {
            String bundle = read(PORTAL_I18N.resolve(language + ".json"));
            for (String key : List.of("KNOWN_ELSEWHERE_TITLE", "KNOWN_ELSEWHERE", "KNOWN_ELSEWHERE_UNDATED",
                    "KNOWN_ELSEWHERE_RHD_NEGATIVE", "KNOWN_ELSEWHERE_UNIT_RHD_POSITIVE")) {
                assertThat(bundle).as(language + ".json " + key).contains("\"" + key + "\": \"");
            }
        }
    }
}
