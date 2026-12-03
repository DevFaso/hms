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
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5002 guard (r82): a physician and a surgeon ARE doctors. {@code RoleExpansion} adds
 * {@code ROLE_DOCTOR} to their authorities, so every {@code hasAuthority('ROLE_DOCTOR')} endpoint
 * admits them, but a service check that asks the database for the stored DOCTOR assignment alone
 * then refused them (the nursing notes answered 400 to a physician while a doctor read them).
 *
 * <ol>
 *   <li>Every {@code isDoctor(…)} call outside {@code RoleValidator} sits in a statement that also
 *       asks {@code isPhysician(…)} and {@code isSurgeon(…)}; the one-query form is
 *       {@code isSigningPhysician(…)}.</li>
 *   <li>No assignment lookup names the DOCTOR code alone
 *       ({@code …Role_CodeIgnoreCaseAndActiveTrue(…, "ROLE_DOCTOR")}).</li>
 * </ol>
 */
@DisplayName("A doctor check also admits a physician and a surgeon")
class DoctorEquivalenceGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Pattern IS_DOCTOR = Pattern.compile("\\bisDoctor\\s*\\(");
    private static final Pattern DOCTOR_ONLY_LOOKUP = Pattern.compile(
        "Role_CodeIgnoreCaseAndActiveTrue\\s*\\([^;]*?\"(?:ROLE_)?DOCTOR\"\\s*\\)");

    @Test
    @DisplayName("isDoctor is never asked without isPhysician and isSurgeon, and no lookup names DOCTOR alone")
    void doctorChecksAdmitTheEquivalentRoles() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = MAIN.relativize(file).toString().replace('\\', '/');
                if (name.equals("utility/RoleValidator.java")) {
                    continue;
                }
                String source = stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher call = IS_DOCTOR.matcher(source);
                while (call.find()) {
                    String statement = enclosingStatement(source, call.start());
                    if (!statement.contains("isPhysician(") || !statement.contains("isSurgeon(")) {
                        offenders.add(name + " line " + lineOf(source, call.start())
                            + ": isDoctor without isPhysician/isSurgeon (use isSigningPhysician)");
                    }
                }
                Matcher lookup = DOCTOR_ONLY_LOOKUP.matcher(source);
                while (lookup.find()) {
                    offenders.add(name + " line " + lineOf(source, lookup.start())
                        + ": an assignment lookup that names the DOCTOR code alone");
                }
            }
        }
        assertThat(offenders)
            .as("a physician and a surgeon must pass every doctor check (QA D5002)")
            .isEmpty();
    }

    @Test
    @DisplayName("the guard sees a doctor-only check")
    void theGuardSeesADoctorOnlyCheck() {
        String bare = "boolean ok = roleValidator.isNurse(u, h)\n || roleValidator.isDoctor(u, h);";
        String full = "boolean ok = roleValidator.isDoctor(u, h) || roleValidator.isPhysician(u, h)\n"
            + " || roleValidator.isSurgeon(u, h);";
        assertThat(enclosingStatement(bare, bare.indexOf("isDoctor"))).doesNotContain("isPhysician(");
        assertThat(enclosingStatement(full, full.indexOf("isDoctor"))).contains("isPhysician(").contains("isSurgeon(");
        assertThat(DOCTOR_ONLY_LOOKUP.matcher(
            "repo.findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(u, h, \"ROLE_DOCTOR\")").find()).isTrue();
    }

    /** From the previous statement boundary to the next {@code ;} or block opener. */
    private static String enclosingStatement(String source, int at) {
        int start = at;
        while (start > 0 && ";{}".indexOf(source.charAt(start - 1)) < 0) {
            start--;
        }
        int end = at;
        while (end < source.length() && ";{".indexOf(source.charAt(end)) < 0) {
            end++;
        }
        return source.substring(start, end);
    }

    private static int lineOf(String source, int at) {
        int line = 1;
        for (int i = 0; i < at; i++) {
            if (source.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    /** Line and block comments blanked, line breaks kept so line numbers stay true. */
    private static String stripComments(String source) {
        StringBuilder out = new StringBuilder(source.length());
        int i = 0;
        while (i < source.length()) {
            if (source.startsWith("//", i)) {
                while (i < source.length() && source.charAt(i) != '\n') {
                    i++;
                }
            } else if (source.startsWith("/*", i)) {
                int close = source.indexOf("*/", i + 2);
                int stop = close < 0 ? source.length() : close + 2;
                for (int j = i; j < stop; j++) {
                    out.append(source.charAt(j) == '\n' ? '\n' : ' ');
                }
                i = stop;
            } else {
                out.append(source.charAt(i));
                i++;
            }
        }
        return out.toString();
    }
}
