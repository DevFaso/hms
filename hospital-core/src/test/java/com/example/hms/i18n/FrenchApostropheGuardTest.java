package com.example.hms.i18n;

import com.example.hms.config.MessageBundles;
import com.example.hms.service.pharmacy.PharmacyPdfWriter;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

class FrenchApostropheGuardTest {
    @Test
    void frenchMessageAndPdfLabelsUseTypographicApostrophes() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String area : MessageBundles.AREAS) {
            Properties values = new Properties();
            try (Reader reader = Files.newBufferedReader(
                Path.of("src/main/resources", MessageBundles.resource(area, "_fr")), StandardCharsets.UTF_8)) {
                values.load(reader);
            }
            for (String key : values.stringPropertyNames()) {
                if (!SmsTemplateKeys.isOutbound(key) && hasStraightApostrophe(values.getProperty(key))) {
                    problems.add(area + ": " + key);
                }
            }
        }
        assertThat(problems).as("French displayed prose uses U+2019, including escaped literal apostrophes").isEmpty();
    }

    @Test
    void formatSyntaxIsAllowedButEscapedProseApostrophesAreStillDetected() {
        assertThat(hasStraightApostrophe("L''hôpital {0}")).isTrue();
        assertThat(hasStraightApostrophe("L’hôpital {0}")).isFalse();
        assertThat(hasStraightApostrophe("Le {0,date,d MMM yyyy 'à' HH:mm}")).isFalse();
        assertThat(hasStraightApostrophe("{0,choice,0#Pas d''avis|1#Un avis}")).isTrue();
    }

    @Test
    void typographicApostrophesPreserveParametersAndChoiceRendering() {
        var messages = TestMessageSources.bundles();
        String duplicate = messages.getMessage("department.duplicate", new Object[]{"Maternité", "Centre"}, Locale.FRENCH);
        assertThat(duplicate).contains("’Maternité’", "l’hôpital Centre").doesNotContain("{0}", "{1}");
        String choice = messages.getMessage("hospital.deactivate.activeStaff", new Object[]{2}, Locale.FRENCH);
        assertThat(choice).contains("2 affectations actives", "d’abord", "l’hôpital").doesNotContain("{0}");
    }

    @Test
    void thePdfWriterRetainsTheTypographicGlyph() throws IOException {
        byte[] bytes;
        try (PharmacyPdfWriter writer = new PharmacyPdfWriter(false)) {
            writer.paragraph(PharmacyPdfWriter.REGULAR, 10f, "L’hôpital remet l’ordonnance.");
            bytes = writer.finish();
        }
        try (var document = PDDocument.load(bytes)) {
            assertThat(new PDFTextStripper().getText(document)).contains("L’hôpital remet l’ordonnance.");
        }
    }

    private static boolean hasStraightApostrophe(String text) {
        // SimpleDateFormat's quoted literals are syntax, not displayed apostrophes.
        return text.replaceAll("\\{[0-9]+,(?:date|time),[^{}]*}", "").indexOf('\'') >= 0;
    }
}
