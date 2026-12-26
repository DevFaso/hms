package com.example.hms.service.i18n;

import com.example.hms.i18n.TestMessageSources;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R116 RT2-L3: the prescriber's notice read « Motif : Annulation automatique : … la règle réflexe.. »:
 * the reason carries its own full stop and the template closes the sentence with another. Across the
 * class: every template that puts a full stop right after an argument renders one full stop when the
 * argument already ends a sentence.
 */
@DisplayName("A notice never doubles the full stop of an argument that ends a sentence")
class NotificationSentenceEndTest {

    private static final Path BUNDLES = Paths.get("src/main/resources/i18n");
    /** A plain argument followed by the template's own full stop. */
    private static final Pattern ARG_THEN_STOP = Pattern.compile("\\{(\\d+)}\\.");
    /** Any argument; templates with formatted ones ({0,number}) are left out of the sweep. */
    private static final Pattern ANY_ARG = Pattern.compile("\\{(\\d+)(,[^}]*)?}");

    /** An argument's own full stop followed by the template's. */
    private static final Pattern DOUBLED = Pattern.compile("saisi\\d+\\.\\.");

    private final NotificationLocalizer localizer = new NotificationLocalizer(TestMessageSources.bundles());

    @Test
    @DisplayName("the reflex cancellation notice ends « …la règle réflexe. », once")
    void theReflexCancellationNoticeHasOneFullStop() {
        String reason = "Annulation automatique : le résultat validé de la demande LAB-000044 ne remplit plus la règle réflexe.";
        String rendered = localizer.render("lab.order.cancelled.notification",
            List.of("NFS", "Aminata Test", reason), Locale.FRENCH);

        assertThat(rendered).endsWith("la règle réflexe.").doesNotContain("..");
        // A reason without its own full stop still gets the template's.
        assertThat(localizer.render("lab.order.cancelled.notification",
            List.of("NFS", "Aminata Test", "Erreur de saisie"), Locale.FRENCH))
            .endsWith("Motif : Erreur de saisie.");
    }

    @Test
    @DisplayName("every template closing a sentence on an argument renders one full stop, in EN, FR and ES")
    void noTemplateDoublesAFullStop() throws IOException {
        List<String> doubled = new ArrayList<>();
        int swept = 0;
        try (Stream<Path> files = Files.list(BUNDLES)) {
            for (Path file : files.filter(p -> p.getFileName().toString().matches("messages-\\w+_(en|fr|es)\\.properties")).toList()) {
                String name = file.getFileName().toString();
                Locale locale = Locale.forLanguageTag(name.substring(name.lastIndexOf('_') + 1, name.indexOf('.')));
                Properties bundle = new Properties();
                try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                    bundle.load(reader);
                }
                for (String key : bundle.stringPropertyNames()) {
                    String template = bundle.getProperty(key);
                    if (!ARG_THEN_STOP.matcher(template).find()) {
                        continue;
                    }
                    int arity = 0;
                    boolean formatted = false;
                    Matcher arg = ANY_ARG.matcher(template);
                    while (arg.find()) {
                        arity = Math.max(arity, Integer.parseInt(arg.group(1)) + 1);
                        formatted |= arg.group(2) != null;
                    }
                    if (formatted) {
                        continue;
                    }
                    List<Object> args = new ArrayList<>();
                    for (int i = 0; i < arity; i++) {
                        args.add("Texte saisi" + i + ".");
                    }
                    String rendered = localizer.render(key, args, locale);
                    swept++;
                    if (DOUBLED.matcher(rendered).find()) {
                        doubled.add(name + " " + key + " → " + rendered);
                    }
                }
            }
        }
        assertThat(swept).as("the sweep still finds templates closing on an argument").isGreaterThan(20);
        assertThat(doubled).isEmpty();
    }
}
