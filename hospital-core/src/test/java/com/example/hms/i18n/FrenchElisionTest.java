package com.example.hms.i18n;

import com.example.hms.config.LocaleConfig;
import com.example.hms.config.MessageBundles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.MessageFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.Properties;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

class FrenchElisionTest {
    @TempDir Path temporary;

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "Issa|de|d’Issa", "Aminata|de|d’Aminata", "Élodie|de|d’Élodie", "Boureima|de|de Boureima",
        "Laetitia|de|de Laetitia", "Legrand|de|de Legrand", "Hassan|de|de Hassan",
        "Yacouba|de|de Yacouba", "Yves|de|d’Yves",
        "Centre Test B|à|au Centre Test B", "Centre Test B|de|du Centre Test B",
        "Centre Test B|auprès de|auprès du Centre Test B", "Hôpital Test|à|à l’Hôpital Test",
        "Clinique Test|de|de la Clinique Test", "Le Centre Test|de|du Centre Test",
        "Les Oliviers|à|aux Oliviers", "L’Unité Test|de|de l’Unité Test", "Unité Test|de|de l’Unité Test"
    })
    void namesAndPlaces(String name, String preposition, String expected) {
        assertThat(FrenchPhrase.format(name, preposition)).isEqualTo(expected);
    }

    private FrenchMessageSource source() throws Exception {
        Files.writeString(temporary.resolve("grammar_fr.properties"), """
            names=Dossier de {0} à {1} : {0}
            mixed=Moins de {0} ans, le {1,date,dd/MM/yyyy} : {2,choice,0#aucun|1#un|1<{2,number,integer}} ; de {3}
            quotes=L''avis de {0} et '{'0'}'
            simple=de {0}
            """, StandardCharsets.UTF_8);
        Files.writeString(temporary.resolve("grammar_en.properties"), "simple=de {0}\n", StandardCharsets.UTF_8);
        Files.writeString(temporary.resolve("grammar_es.properties"), "simple=de {0}\n", StandardCharsets.UTF_8);
        FrenchMessageSource source = new FrenchMessageSource();
        source.setBasename(temporary.resolve("grammar").toUri().toString());
        source.setDefaultEncoding("UTF-8");
        source.setAlwaysUseMessageFormat(true);
        source.setFallbackToSystemLocale(false);
        return source;
    }

    @Test
    void interpolatesRepeatedNamesWithoutReinterpretingTheirContent() throws Exception {
        var source = source();
        assertThat(source.getMessage("names", new Object[]{"Issa", "Centre Test B"}, Locale.FRENCH))
            .isEqualTo("Dossier d’Issa au Centre Test B : Issa");
        assertThat(source.getMessage("simple", new Object[]{"{1}"}, Locale.FRENCH)).isEqualTo("de {1}");
        assertThat(source.getMessage("quotes", new Object[]{"Issa"}, Locale.FRENCH)).isEqualTo("L'avis d’Issa et {0}");
    }

    @Test
    void preservesNullMissingTypedAndOtherLanguageArguments() throws Exception {
        var source = source();
        assertThat(source.getMessage("simple", new Object[]{null}, Locale.FRENCH)).isEqualTo("de null");
        assertThat(source.getMessage("simple", new Object[0], Locale.FRENCH)).isEqualTo("de {0}");
        assertThat(source.getMessage("simple", null, Locale.FRENCH)).isEqualTo("de {0}");
        String template = "Moins de {0} ans, le {1,date,dd/MM/yyyy} : {2,choice,0#aucun|1#un|1<{2,number,integer}} ; de {3}";
        Object[] args = {1300, new Date(0), 2, "Boureima"};
        assertThat(source.getMessage("mixed", args, Locale.FRENCH))
            .isEqualTo(new MessageFormat(template, Locale.FRENCH).format(args));
        for (Locale locale : new Locale[]{Locale.ENGLISH, Locale.of("es")}) {
            assertThat(source.getMessage("simple", new Object[]{"Issa"}, locale)).isEqualTo("de Issa");
        }
    }

    @Test
    void concurrentReadsDoNotShareNameFormatsOrRetainArguments() throws Exception {
        var source = source();
        IntStream.range(0, 100).parallel().forEach(index -> {
            Locale locale = index % 2 == 0 ? Locale.FRENCH : Locale.ENGLISH;
            assertThat(source.getMessage("simple", new Object[]{"Issa"}, locale))
                .isEqualTo(locale.equals(Locale.FRENCH) ? "d’Issa" : "de Issa");
            assertThat(source.getMessage("simple", null, Locale.FRENCH)).isEqualTo("de {0}");
        });
    }

    @Test
    void everyFrenchResourcePatternUsesTheSharedMessageSource() throws Exception {
        assertThat(new LocaleConfig().messageSource()).isInstanceOf(FrenchMessageSource.class);
        var messages = TestMessageSources.bundles();
        Pattern interpolation = Pattern.compile("(?<![\\p{L}\\p{N}_])(?:de |à )\\{[0-9]+");
        Pattern typed = Pattern.compile("\\{([0-9]+),(number|date|time|choice)");
        int guarded = 0;
        for (String area : MessageBundles.AREAS) {
            Properties properties = new Properties();
            try (Reader reader = Files.newBufferedReader(Path.of("src/main/resources",
                MessageBundles.resource(area, "_fr")), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            for (String key : properties.stringPropertyNames()) {
                String pattern = properties.getProperty(key);
                if (!interpolation.matcher(pattern).find()) continue;
                guarded++;
                Object[] args = new Object[20];
                Arrays.fill(args, "Issa");
                var formats = typed.matcher(pattern);
                while (formats.find()) args[Integer.parseInt(formats.group(1))] =
                    formats.group(2).matches("date|time") ? new Date(0) : 2;
                assertThat(messages.getMessage(key, args, Locale.FRENCH)).as(key)
                    .doesNotContainPattern("(?<![\\p{L}\\p{N}_])de Issa");
                for (int index = 0; index < args.length; index++) {
                    if (args[index] instanceof String) args[index] = "Centre Test B";
                }
                assertThat(messages.getMessage(key, args, Locale.FRENCH)).as(key)
                    .doesNotContainPattern("(?<![\\p{L}\\p{N}_])(?:de|à) Centre Test B");
            }
        }
        assertThat(guarded).isGreaterThan(100);
    }
}
