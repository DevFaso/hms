package com.example.hms.architecture;

import com.example.hms.controller.GuardianAccessController;
import com.example.hms.service.recordaccess.MinorPortalRights;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;

import java.io.IOException;
import java.io.Reader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D4803 (r82): the minors' refusals told a child, a teenager and their parent « un parent ou le tuteur légal
 * effectue cette démarche à l'accueil » / « auprès de l'administration de l'établissement », and no staff screen or
 * endpoint could do it. The class: a refusal that names a place, where that place has no path.
 *
 * <ul>
 *   <li>every refusal {@link MinorPortalRights} can give that sends the reader to a parent names the reception desk
 *       in the three backend languages, and so do the portal's notices on « Accès famille » and « Partage »;</li>
 *   <li>the desk has the path: {@link GuardianAccessController} gives a parent access, withdraws one and re-opens
 *       sharing, each admitting the receptionist and the hospital admin;</li>
 *   <li>D4806 (r82): the one exception to "a patient record logs in with a patient-only account" is reached from
 *       one service only, the one that sends the code and checks the identity at the desk.</li>
 * </ul>
 */
@DisplayName("D4803 / D4806: the desk path the minors' refusals name exists, and the existing-account link has one door")
class MinorDeskPathGuardTest {

    private static final Path I18N = Path.of("src", "main", "resources", "i18n");
    private static final Path PORTAL_I18N = Path.of("..", "hospital-portal", "src", "assets", "i18n");
    private static final Path MAIN = Path.of("src", "main", "java", "com", "example", "hms");
    /** What « the reception desk » is called, per language. */
    private static final Map<String, String> DESK = Map.of("", "reception desk", "_en", "reception desk",
        "_fr", "accueil", "_es", "recepción");
    private static final Map<String, String> PORTAL_DESK = Map.of("en", "reception desk", "fr", "accueil",
        "es", "recepción");
    /** The portal notices of the two pages, the 15–17 ones the r82 report found wrong. */
    private static final List<String> PORTAL_NOTICES = List.of("UNDER_13", "AGE_13_14", "FAMILY_15_17",
        "SHARING_15_17");

    @Test
    @DisplayName("every refusal that sends the reader to a parent names the reception desk, in EN, FR and ES")
    void everyRefusalNamesTheDesk() throws IOException {
        Set<String> keys = new TreeSet<>();
        for (MinorPortalRights.Band band : MinorPortalRights.Band.values()) {
            for (MinorPortalRights.Action action : EnumSet.allOf(MinorPortalRights.Action.class)) {
                String key = MinorPortalRights.refusalKey(band, action);
                if (key != null && !"portal.minor.noAccountUnder13".equals(key)) {
                    keys.add(key);
                }
            }
        }
        assertThat(keys).as("the refusals the rule gives").hasSizeGreaterThanOrEqualTo(5);
        List<String> wrong = new ArrayList<>();
        for (Map.Entry<String, String> language : DESK.entrySet()) {
            Properties bundle = load(I18N.resolve("messages-patient" + language.getKey() + ".properties"));
            for (String key : keys) {
                String text = bundle.getProperty(key);
                if (text == null || !text.toLowerCase().contains(language.getValue())) {
                    wrong.add("messages-patient" + language.getKey() + ": " + key + " = " + text);
                }
            }
        }
        assertThat(wrong).as("a refusal that does not say the reception desk does it").isEmpty();
    }

    @Test
    @DisplayName("the portal's minors' notices name the reception desk, in EN, FR and ES")
    void thePortalNoticesNameTheDesk() throws IOException {
        List<String> wrong = new ArrayList<>();
        for (Map.Entry<String, String> language : PORTAL_DESK.entrySet()) {
            String json = Files.readString(PORTAL_I18N.resolve(language.getKey() + ".json"), StandardCharsets.UTF_8);
            int block = json.indexOf("\"MINOR_RIGHTS\": {");
            assertThat(block).as("MINOR_RIGHTS in %s.json", language.getKey()).isPositive();
            String rights = json.substring(block, json.indexOf('}', block));
            for (String notice : PORTAL_NOTICES) {
                Matcher m = Pattern.compile("\"" + notice + "\": \"([^\"]*)\"").matcher(rights);
                if (!m.find() || !m.group(1).toLowerCase().contains(language.getValue())) {
                    wrong.add(language.getKey() + ".json MINOR_RIGHTS." + notice);
                }
            }
        }
        assertThat(wrong).as("a notice that does not say the reception desk does it").isEmpty();
    }

    @Test
    @DisplayName("the desk path exists: code, give, refuse, withdraw and re-open, each for the receptionist and the admin")
    void theDeskPathExists() {
        RequestMapping base = GuardianAccessController.class.getAnnotation(RequestMapping.class);
        assertThat(base.value()).containsExactly("/patients/{patientId}/guardian-access");
        Map<String, String> needed = Map.of("/holder-code", "send the code to the parent's account",
            "/grants", "give access", "/refusals", "record a refusal",
            "/grants/{grantId}/revoke", "withdraw an access", "/sharing/reopen", "re-open sharing");
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> path : needed.entrySet()) {
            Method handler = Arrays.stream(GuardianAccessController.class.getDeclaredMethods())
                .filter(m -> m.isAnnotationPresent(PostMapping.class))
                .filter(m -> Arrays.asList(m.getAnnotation(PostMapping.class).value()).contains(path.getKey()))
                .findFirst().orElse(null);
            if (handler == null || !admitsTheDesk(handler)) {
                missing.add(path.getValue() + " (POST " + path.getKey() + ")");
            }
        }
        Method overview = Arrays.stream(GuardianAccessController.class.getDeclaredMethods())
            .filter(m -> m.isAnnotationPresent(GetMapping.class)).findFirst().orElse(null);
        if (overview == null || !admitsTheDesk(overview)) {
            missing.add("read the access state (GET)");
        }
        assertThat(missing).as("what the refusals promise the desk does").isEmpty();
    }

    @Test
    @DisplayName("D4806: the existing-staff-account link is reached only from the desk's confirmed registration")
    void theExistingAccountLinkHasOneDoor() throws IOException {
        assertThat(callersOf("createPatientOnConfirmedStaffAccount", "service/PatientService.java",
            "service/PatientServiceImpl.java"))
            .containsExactly("service/ExistingAccountPatientRegistrationService.java");
        assertThat(callersOf("requireLinkableExistingStaffAccount", "service/PatientAccountLinkGuard.java", null))
            .containsExactlyInAnyOrder("service/ExistingAccountPatientRegistrationService.java",
                "service/PatientServiceImpl.java");
        String service = Files.readString(MAIN.resolve("service/ExistingAccountPatientRegistrationService.java"),
            StandardCharsets.UTF_8);
        int consumed = service.indexOf("phoneVerificationService.consumeBoundChallenge(");
        int created = service.indexOf("patientService.createPatientOnConfirmedStaffAccount(");
        assertThat(consumed).as("the code bound to this step is consumed").isPositive();
        assertThat(created).as("...before the record is created on the account").isGreaterThan(consumed);
        assertThat(service).as("QA D4806 review: the step never claims an unbound registration code")
            .doesNotContain("consumeVerifiedChallenge(").contains("PhoneOtpPurpose.EXISTING_ACCOUNT_LINK");
    }

    @Test
    @DisplayName("D4803 review: a desk grant is written only after the code to the holder's own phone is claimed")
    void aDeskGrantNeedsTheHoldersCode() throws IOException {
        String service = Files.readString(MAIN.resolve("service/recordaccess/GuardianAccessService.java"),
            StandardCharsets.UTF_8);
        int grant = service.indexOf("public GuardianAccessOverviewDTO grant(");
        int body = service.indexOf("public void refuse(", grant);
        String grantBody = service.substring(grant, body);
        int consumed = grantBody.indexOf("phoneVerificationService.consumeBoundChallenge(");
        int written = grantBody.indexOf("patientProxyRepository.save(grant)");
        assertThat(consumed).as("the holder's code is claimed").isPositive();
        assertThat(written).as("...before the grant is written").isGreaterThan(consumed);
        assertThat(grantBody).contains("found.getPhoneNumber()", "PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT",
            "findEligibleHolder(", "patient.getId()))");
        assertThat(service).as("the desk reads no holder's name or username")
            .doesNotContain("getFirstName()", "getLastName()", "getUsername()");
    }

    private static boolean admitsTheDesk(Method handler) {
        PreAuthorize gate = handler.getAnnotation(PreAuthorize.class);
        // r96: a desk write names the roles bare, inside ClinicalActor.actsWithOwnRole (held where the request acts).
        return gate != null && gate.value().matches(".*'(ROLE_)?RECEPTIONIST'.*")
            && gate.value().matches(".*'(ROLE_)?HOSPITAL_ADMIN'.*");
    }

    /** The main source files that call {@code method}, the declaring (and implementing) files aside. */
    private static Set<String> callersOf(String method, String declaredIn, String implementedIn) throws IOException {
        Pattern call = Pattern.compile("\\." + Pattern.quote(method) + "\\s*\\(");
        Set<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path source : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = MAIN.relativize(source).toString().replace('\\', '/');
                if (name.equals(declaredIn) || name.equals(implementedIn)) {
                    continue;
                }
                if (call.matcher(Files.readString(source, StandardCharsets.UTF_8)).find()) {
                    found.add(name);
                }
            }
        }
        return found;
    }

    private static Properties load(Path path) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
