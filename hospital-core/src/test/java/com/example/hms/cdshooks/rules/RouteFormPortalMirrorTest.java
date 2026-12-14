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
        }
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
