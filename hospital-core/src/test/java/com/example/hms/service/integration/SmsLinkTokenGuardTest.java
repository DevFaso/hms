package com.example.hms.service.integration;

import com.example.hms.utility.ActivationLinks;
import com.example.hms.utility.ActivationTokens;
import com.example.hms.utility.AssignmentCodes;
import com.example.hms.utility.LinkTokens;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * D-SMS-5 (2026-12-12): password-reset links sent by SMS were refused on real phones while the stored tokens
 * were valid and the same links by e-mail worked. The exact hop that altered them is not proven; the class is
 * "a link or a token inside an SMS that is not made of letters and digits, or that the text around it can run
 * into". For every text message that carries a link:
 *
 * <ul>
 *   <li>the token (or reference) in the link is {@code [A-Za-z0-9]} only;</li>
 *   <li>the link leaves {@code SmsTextNormalizer.normalize} and {@code IkoddiGatewayImpl.smsSafe} (what both
 *       gateways send) exactly as it entered;</li>
 *   <li>the link is the last thing in the text, in every language: no full stop or bracket after it for a
 *       phone to take into the link.</li>
 * </ul>
 *
 * A new sender of a link is caught by {@link #everyBuilderOfALinkIsKnown}.
 */
@DisplayName("D-SMS-5: a link sent by SMS carries letters and digits only, and nothing after it")
class SmsLinkTokenGuardTest {

    private static final Pattern ALPHANUMERIC = Pattern.compile("^[A-Za-z0-9]+$");
    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path BUNDLES = Path.of("src/main/resources/i18n");
    private static final String BASE = "https://dev.e-keneya.com";
    private static final String ASSIGNMENT_TEMPLATE = BASE + "/onboarding/role-welcome?assignment=%s";

    /** Every text message that carries a link, and the argument that is the link. */
    private static final Map<String, Integer> LINK_ARGUMENT = Map.of(
        "sms.passwordReset.link", 0,
        "sms.activation.patient", 2,
        "sms.activation.staff", 3,
        "sms.activation.staff.platform", 2);

    /** The classes that build an account link or hand one to a message, with what they send it by. */
    private static final Map<String, String> LINK_BUILDERS = Map.of(
        "PasswordResetServiceImpl.java", "e-mail and SMS: sms.passwordReset.link",
        "UserRoleHospitalAssignmentServiceImpl.java", "e-mail and SMS: sms.activation.*",
        "AuthController.java", "e-mail only (activation link of a self-registration)",
        "UserServiceImpl.java", "e-mail only (activation link)",
        "AssignmentLinkService.java", "builds the assignment links",
        "ActivationLinks.java", "builds the token links");

    @Test
    void generatedTokensAreLettersAndDigitsOnly() {
        for (int i = 0; i < 2_000; i++) {
            String reset = LinkTokens.random();
            assertThat(reset).matches(ALPHANUMERIC).hasSize(LinkTokens.TOKEN_LENGTH);
            assertThat(ActivationTokens.issue().raw()).matches(ALPHANUMERIC).hasSize(LinkTokens.TOKEN_LENGTH);
        }
        // The extremes of the 256 bits: never shorter, never another character.
        assertThat(LinkTokens.encode(new byte[LinkTokens.TOKEN_BYTES])).isEqualTo("0".repeat(LinkTokens.TOKEN_LENGTH));
        byte[] ones = new byte[LinkTokens.TOKEN_BYTES];
        java.util.Arrays.fill(ones, (byte) 0xFF);
        assertThat(LinkTokens.encode(ones)).matches(ALPHANUMERIC).hasSize(LinkTokens.TOKEN_LENGTH);
    }

    @Test
    void tokensKeepTheir256Bits() {
        // Distinct inputs give distinct tokens (base 62 on 43 characters holds 2^256), high bytes included.
        Set<String> seen = new TreeSet<>();
        for (int i = 0; i < 256; i++) {
            byte[] bytes = new byte[LinkTokens.TOKEN_BYTES];
            bytes[0] = (byte) i;
            seen.add(LinkTokens.encode(bytes));
            bytes[0] = 0;
            bytes[LinkTokens.TOKEN_BYTES - 1] = (byte) i;
            seen.add(LinkTokens.encode(bytes));
        }
        assertThat(seen).hasSize(511);
    }

    @Test
    void assignmentReferencesAreLettersAndDigitsWhateverTheNamesAndTheHospitalCode() {
        LocalDateTime now = LocalDateTime.of(2026, 12, 12, 9, 30);
        List<String[]> holders = List.of(
            new String[] {"BFQ-MIL_001", "Élodie", "Ñandú"},
            new String[] {"h.c/1", "’Aïcha", "d'Almeida"},
            new String[] {null, null, ""},
            new String[] {"  ", "张", "伟"});
        for (String[] holder : holders) {
            String code = AssignmentCodes.generate(holder[0], "GLOBAL", holder[1], holder[2], now, "a1b2");
            assertThat(code).matches(ALPHANUMERIC).hasSizeLessThanOrEqualTo(50).endsWith("202612120930A1B2");
            // Nothing for the link to percent-encode.
            assertThat(URLEncoder.encode(code, StandardCharsets.UTF_8)).isEqualTo(code);
        }
        assertThat(AssignmentCodes.generate("BFQ-MIL_001", "GLOBAL", "Élodie", "Ñandú", now, "a1b2"))
            .isEqualTo("BFQMIL001EN202612120930A1B2");
        assertThat(AssignmentCodes.generate(null, "GLOBAL", null, "", now, "a1b2"))
            .isEqualTo("GLOBALXX202612120930A1B2");
    }

    @Test
    void everyLinkSurvivesTheSmsPipelineAndEndsTheText() throws IOException {
        String assignment = AssignmentCodes.generate("BFQ-MIL_001", "GLOBAL", "Élodie", "Ñandú",
            LocalDateTime.of(2026, 12, 12, 9, 30), "a1b2");
        Map<String, String> links = new LinkedHashMap<>();
        links.put("sms.passwordReset.link", ActivationLinks.passwordReset(BASE, LinkTokens.random()));
        links.put("sms.activation.patient", ASSIGNMENT_TEMPLATE.formatted(assignment));
        links.put("sms.activation.staff", ASSIGNMENT_TEMPLATE.formatted(assignment));
        links.put("sms.activation.staff.platform", ASSIGNMENT_TEMPLATE.formatted(assignment));
        assertThat(links.keySet()).isEqualTo(LINK_ARGUMENT.keySet());

        for (String language : List.of("", "_en", "_fr", "_es")) {
            Properties bundle = bundle("messages-notification" + language + ".properties");
            for (Map.Entry<String, String> entry : links.entrySet()) {
                String key = entry.getKey();
                String link = entry.getValue();
                Object[] arguments = {"Centre Médical Test", "Infirmier", "Centre Médical Test", "482913"};
                // The other arguments as the senders give them; the link in its own place.
                if (key.equals("sms.activation.patient")) {
                    arguments = new Object[] {"Centre Médical Test", "482913", link};
                } else if (key.equals("sms.activation.staff")) {
                    arguments = new Object[] {"Infirmier", "Centre Médical Test", "482913", link};
                } else if (key.equals("sms.activation.staff.platform")) {
                    arguments = new Object[] {"Infirmier", "482913", link};
                } else {
                    arguments[0] = link;
                }
                assertThat(arguments[LINK_ARGUMENT.get(key)]).isEqualTo(link);
                String text = new MessageFormat(bundle.getProperty(key)).format(arguments);
                String sent = IkoddiGatewayImpl.smsSafe(SmsTextNormalizer.normalize(text));

                assertThat(IkoddiGatewayImpl.smsSafe(SmsTextNormalizer.normalize(link)))
                    .as("%s%s: the link alone", key, language).isEqualTo(link);
                assertThat(sent).as("%s%s: the link is the end of the text", key, language).endsWith(" " + link);
                String tokenPart = link.substring(Math.max(link.lastIndexOf('='), link.lastIndexOf('#')) + 1);
                assertThat(tokenPart).as("%s%s: what the link carries", key, language).matches(ALPHANUMERIC);
            }
        }
    }

    @Test
    void everyBuilderOfALinkIsKnown() throws IOException {
        Pattern buildsLink = Pattern.compile(
            "ActivationLinks\\.(?:activation|passwordReset)\\(|buildProfileCompletionUrl\\(|buildAssignerConfirmationUrl\\(");
        Set<String> found = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file);
                if (buildsLink.matcher(source).find()) {
                    found.add(file.getFileName().toString());
                }
                // No link or SMS class goes back to an alphabet with punctuation.
                if (LINK_BUILDERS.containsKey(file.getFileName().toString())
                        || file.getFileName().toString().equals("ActivationTokens.java")
                        || file.getFileName().toString().equals("LinkTokens.java")) {
                    assertThat(source).as(file.getFileName().toString()).doesNotContain("Base64.getUrlEncoder");
                }
            }
        }
        assertThat(found)
            .as("a new sender of a link: if it goes by SMS, add its message to LINK_ARGUMENT and its token to this test")
            .isSubsetOf(LINK_BUILDERS.keySet());
        assertThat(found).contains("PasswordResetServiceImpl.java", "UserRoleHospitalAssignmentServiceImpl.java");
    }

    private static Properties bundle(String name) throws IOException {
        Properties bundle = new Properties();
        try (Reader reader = Files.newBufferedReader(BUNDLES.resolve(name), StandardCharsets.UTF_8)) {
            bundle.load(reader);
        }
        return bundle;
    }
}
