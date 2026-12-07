package com.example.hms.architecture;

import com.example.hms.enums.ProxyRelationship;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D6503 / D6404 (r94): a parent's access opened at the desk was listed on the patient portal with nothing saying
 * whether the desk had verified the parent, nor who gave it. A 15-year-old saw « Révoquer » on what read as their
 * verified parent's access, while the page said such an access is withdrawn at the desk.
 *
 * <p>The class: every response that lists a family-access grant (a payload class with a {@link ProxyRelationship}
 * field) carries the two markers the reader needs: whether staff verified the parent or guardian (a field whose
 * name holds {@code verified}) and whether the desk gave the access (a field whose name holds {@code desk}). A new
 * list of grants fails here until it carries both, or is listed below with why it needs neither.
 */
@DisplayName("QA D6503: every list of family-access grants says whether the parent was verified and who gave it")
class FamilyAccessMarkerGuardTest {

    private static final Path PAYLOAD = Path.of("src/main/java/com/example/hms/payload");

    /** Payload classes that name a relationship without listing grants to a reader, each with why. */
    private static final Map<String, String> EXEMPT = Map.of(
        "com.example.hms.payload.dto.portal.ProxyGrantRequestDTO",
        "a request: the patient names the relationship of a grant they give",
        "com.example.hms.payload.dto.recordaccess.GuardianAccessWithdrawalDTO",
        "the desk's own record of an access it withdrew, read under the grants list that carries the markers",
        "com.example.hms.payload.dto.recordaccess.MinorReleaseOverviewDTO$Guardian",
        "a clinician's release screen: a result goes to a verified parent only (verified is shown); who gave the "
            + "access does not decide a release");

    @Test
    void everyListOfGrantsCarriesTheVerifiedAndDeskMarkers() throws IOException {
        List<String> missing = new ArrayList<>();
        TreeSet<String> exemptSeen = new TreeSet<>();
        for (Class<?> type : payloadClasses()) {
            // A Lombok builder holds its class's fields: the class itself is judged.
            if (!namesARelationship(type) || type.getSimpleName().endsWith("Builder")) {
                continue;
            }
            if (EXEMPT.containsKey(type.getName())) {
                exemptSeen.add(type.getName());
                continue;
            }
            boolean verified = hasField(type, "verified");
            boolean desk = hasField(type, "desk");
            if (!verified || !desk) {
                missing.add(type.getName() + (verified ? "" : " (no verified marker)") + (desk ? "" : " (no desk marker)"));
            }
        }
        assertThat(missing)
            .as("A list of family-access grants must say whether staff verified the parent and whether the desk "
                + "gave the access (or be exempted with a reason)." + SourceScan.MANDATE)
            .isEmpty();
        assertThat(exemptSeen)
            .as("An exemption names a class that no longer lists a relationship: remove it.")
            .containsExactlyInAnyOrderElementsOf(EXEMPT.keySet());
    }

    private static boolean namesARelationship(Class<?> type) {
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers()) && field.getType() == ProxyRelationship.class) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasField(Class<?> type, String part) {
        for (Field field : type.getDeclaredFields()) {
            if (!Modifier.isStatic(field.getModifiers())
                && field.getName().toLowerCase(Locale.ROOT).contains(part)) {
                return true;
            }
        }
        return false;
    }

    private static List<Class<?>> payloadClasses() throws IOException {
        List<Class<?>> classes = new ArrayList<>();
        try (Stream<Path> files = Files.walk(PAYLOAD)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String name = "com.example.hms.payload." + PAYLOAD.relativize(file).toString()
                    .replace('\\', '.').replace('/', '.').replaceAll("\\.java$", "");
                try {
                    collect(Class.forName(name, false, FamilyAccessMarkerGuardTest.class.getClassLoader()), classes);
                } catch (ClassNotFoundException notAClass) {
                    // package-info and the like
                }
            }
        }
        return classes;
    }

    private static void collect(Class<?> type, List<Class<?>> into) {
        into.add(type);
        for (Class<?> nested : type.getDeclaredClasses()) {
            collect(nested, into);
        }
    }
}
