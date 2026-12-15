package com.example.hms.cdshooks.rules;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R101-02: the portal offers the routes of the picked product's form and warns before the save; the
 * server raises the alert. Both read a form the same way: the words and the routes of
 * {@link OrderedRoute.FormFamily} equal those of {@code medication-form-routes.ts}.
 */
class RouteFormPortalMirrorTest {

    private static final Path PORTAL = Paths.get("../hospital-portal/src/app/shared/medication-form-routes.ts");

    @Test
    void thePortalReadsAFormAsTheServerDoes() throws IOException {
        String source = Files.readString(PORTAL, StandardCharsets.UTF_8);
        String words = block(source, "FORM_FAMILY_WORDS");
        String routes = block(source, "FORM_FAMILY_ROUTES");
        for (OrderedRoute.FormFamily family : OrderedRoute.FormFamily.values()) {
            assertThat(listOf(words, family.name())).as(family + " words")
                .containsExactlyInAnyOrderElementsOf(family.words());
            assertThat(listOf(routes, family.name())).as(family + " routes")
                .containsExactlyInAnyOrderElementsOf(family.routes());
            assertThat(listOf(block(source, "FORM_FAMILY_QUALIFIERS"), family.name())).as(family + " qualifiers")
                .containsExactlyInAnyOrderElementsOf(family.qualifiers());
        }
        String other = source.substring(source.indexOf("export const OTHER_ROUTE_QUALIFIERS"));
        other = other.substring(other.indexOf("= [") + 1, other.indexOf("];"));
        List<String> otherWords = new ArrayList<>();
        Matcher word = Pattern.compile("'([^']+)'").matcher(other);
        while (word.find()) {
            otherWords.add(word.group(1));
        }
        assertThat(otherWords).as("words of a route no family covers")
            .containsExactlyInAnyOrderElementsOf(OrderedRoute.OTHER_ROUTE_QUALIFIERS);
    }

    /** Both sides read the same forms the same way: the cases of the portal spec, on the server. */
    @Test
    void theServerReadsTheFormsOfThePortalSpec() {
        assertThat(OrderedRoute.FormFamily.of("Capsule for inhalation")).isNull();
        assertThat(OrderedRoute.FormFamily.of("Comprimé vaginal")).isNull();
        assertThat(OrderedRoute.FormFamily.of("Ampoule buvable")).isEqualTo(OrderedRoute.FormFamily.SWALLOWED);
        assertThat(OrderedRoute.FormFamily.of("Comprimé pour solution injectable"))
            .isEqualTo(OrderedRoute.FormFamily.INJECTED);
        assertThat(OrderedRoute.FormFamily.of("Capsule rectale")).isEqualTo(OrderedRoute.FormFamily.RECTAL);
        // Review of #1671: a stated injection wins over « cutan » (skin) and « derm ».
        assertThat(OrderedRoute.FormFamily.of("Solution injectable sous-cutanée"))
            .isEqualTo(OrderedRoute.FormFamily.INJECTED);
        assertThat(OrderedRoute.FormFamily.of("Stylo prérempli sous-cutané")).isEqualTo(OrderedRoute.FormFamily.INJECTED);
        assertThat(OrderedRoute.FormFamily.of("Subcutaneous injection")).isEqualTo(OrderedRoute.FormFamily.INJECTED);
        assertThat(OrderedRoute.FormFamily.of("Crème cutanée")).isNull();
        assertThat(OrderedRoute.FormFamily.of("Patch transdermique")).isNull();
        // Round 4: a form naming another route as well stays unjudged.
        assertThat(OrderedRoute.FormFamily.of("Solution for injection or inhalation")).isNull();
        assertThat(OrderedRoute.FormFamily.of("Solution injectable intradermique")).isNull();
        assertThat(OrderedRoute.FormFamily.of("CAPSULE")).isEqualTo(OrderedRoute.FormFamily.SWALLOWED);
    }

    private static String block(String source, String constant) {
        int from = source.indexOf("export const " + constant);
        assertThat(from).as(constant + " in the portal file").isNotNegative();
        return source.substring(from, source.indexOf("};", from));
    }

    private static List<String> listOf(String block, String family) {
        Matcher entry = Pattern.compile(family + ":\\s*\\[([^\\]]*)]").matcher(block);
        assertThat(entry.find()).as(family + " in the portal file").isTrue();
        List<String> values = new ArrayList<>();
        Matcher value = Pattern.compile("'([^']+)'").matcher(entry.group(1));
        while (value.find()) {
            values.add(value.group(1));
        }
        return values;
    }
}
