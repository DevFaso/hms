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
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r111 P3-01 (review of #1732): a practitioner becomes unable to take new work in more ways than the staff
 * page's « Désactiver ». Deleting or disabling their account, or retiring their hospital assignment, left their
 * free slots on sale, their weekly templates generating slots and their future visits off reception's
 * « à réaffecter » list.
 *
 * <p>The class: a write that switches off a staff record, its user account or its assignment without handing the
 * staff member's future work over. Every method that does one of these must reach {@code StaffDeactivationEffects}
 * (directly, or through the service's own hand-over helper), or be listed below with why it switches off nobody
 * who could hold work.
 */
@DisplayName("Every way of switching a practitioner off hands their future work over")
class StaffDeactivationHandOverGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** Switching off a staff record, a user account, or retiring an assignment. */
    private static final Pattern SWITCH_OFF = Pattern.compile(
        "\\b(?:\\w*[sS]taff\\w*|user|u|target|assignment)\\.setActive\\(\\s*false\\s*\\)"
            + "|\\bapplyActive\\(\\s*user\\s*,"
            + "|UserRoleHospitalAssignmentServiceImpl::retire\\b"
            + "|(?<![\\w.])retire\\(\\s*assignment\\s*\\)"
            + "|\\brestartInvitation\\(\\s*target\\b");
    private static final Pattern HANDS_OVER = Pattern.compile(
        "DeactivationEffects|deactivationEffects|handOverStaffWork|applyDeactivationEffects");
    private static final Pattern METHOD_START = Pattern.compile(
        "(?m)^    (?=\\S)(?:(?:public|private|protected|static|final|synchronized|default)[ \\t]+)*"
            + "(?:<[^>\\n]+>[ \\t]+)?[\\w<>\\[\\],?.]+(?:[ \\t]*,[ \\t]*[\\w<>\\[\\]?.]+)*[ \\t]+(\\w+)[ \\t]*\\(");

    /** {@code File#method}: switches off nobody who could hold work, and why. */
    private static final Map<String, String> NO_WORK_TO_HAND_OVER = Map.of(
        "UserServiceImpl#createUser", "a new account, created switched off: it holds no staff work yet",
        "UserServiceImpl#createNewUser",
            "a new admin-registered account, inactive until its code is entered: it holds no staff work yet",
        "UserServiceImpl#reclaimDiscardedRegistration",
            "reuses a never-activated registration for a new signup: it never held staff work",
        "UserRoleHospitalAssignmentServiceImpl#retire",
            "the shared helper itself; every caller is scanned for the call and must hand over",
        "UserRoleHospitalAssignmentServiceImpl#restartInvitation",
            "the shared helper itself; its caller updateAssignment is scanned for the call and hands over");

    @Test
    @DisplayName("each switch-off of a staff record, account or assignment reaches StaffDeactivationEffects")
    void everySwitchOffHandsOverTheWork() throws IOException {
        List<String> missing = new ArrayList<>();
        Set<String> seen = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String name = file.getFileName().toString().replace(".java", "");
                if (name.equals("StaffDeactivationEffects")) {
                    continue;
                }
                String text = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher hit = SWITCH_OFF.matcher(text);
                while (hit.find()) {
                    String method = enclosingMethod(text, hit.start());
                    if (method == null) {
                        continue;
                    }
                    String key = name + "#" + method;
                    seen.add(key);
                    if (NO_WORK_TO_HAND_OVER.containsKey(key)) {
                        continue;
                    }
                    String body = bodyOf(text, hit.start());
                    if (body == null || !HANDS_OVER.matcher(body).find()) {
                        missing.add(key + " (" + hit.group().trim() + ")");
                    }
                }
            }
        }
        assertThat(seen).as("the scan must find the known switch-offs, or it scans nothing")
            .contains("StaffServiceImpl#deleteStaff", "UserServiceImpl#deleteUser",
                "UserRoleHospitalAssignmentServiceImpl#deactivateAssignment");
        assertThat(missing.stream().distinct().toList())
            .as("switches a practitioner off but leaves their slots, templates and future visits as they were: call "
                + "StaffDeactivationEffects.applyToNoLongerActive for the staff rows it affects, or list it in "
                + "NO_WORK_TO_HAND_OVER with why (QA r111 P3-01)" + SourceScan.MANDATE)
            .isEmpty();
        assertThat(NO_WORK_TO_HAND_OVER.keySet().stream().filter(k -> !seen.contains(k)).toList())
            .as("allowlisted, but no longer switches anything off: delete its line").isEmpty();
    }

    /** The name of the method whose body holds {@code offset}, or null outside any method. */
    private static String enclosingMethod(String text, int offset) {
        Matcher start = METHOD_START.matcher(text);
        String name = null;
        while (start.find() && start.start() < offset) {
            name = start.group(1);
        }
        return name;
    }

    /** The body of the method holding {@code offset}, by brace matching from its signature. */
    private static String bodyOf(String text, int offset) {
        Matcher start = METHOD_START.matcher(text);
        int from = -1;
        while (start.find() && start.start() < offset) {
            from = start.start();
        }
        if (from < 0) {
            return null;
        }
        int open = text.indexOf('{', from);
        if (open < 0) {
            return null;
        }
        int depth = 0;
        for (int i = open; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return text.substring(from, i + 1);
            }
        }
        return null;
    }
}
