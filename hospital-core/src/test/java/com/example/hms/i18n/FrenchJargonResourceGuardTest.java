package com.example.hms.i18n;

import com.example.hms.config.MessageBundles;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class FrenchJargonResourceGuardTest {
    private static final Pattern JARGON = Pattern.compile(
        "\\b(UUID|JWT|FeatureFlag|feature|Stub|staging|dataElement|WHOLE_BLOOD|PACKED_RED_CELLS|"
            + "FRESH_FROZEN_PLASMA|PLATELETS|CRYOPRECIPITATE|REAGENT|837|835)\\b|\\(UI\\)|total serveur|min-iat",
        Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    @Test
    void frenchServerMessagesDoNotExposeDeveloperPhrasesOrTheReportedRawStockCodes() throws IOException {
        List<String> problems = new ArrayList<>();
        for (String area : MessageBundles.AREAS) {
            Properties values = new Properties();
            try (var reader = Files.newBufferedReader(
                Path.of("src/main/resources", MessageBundles.resource(area, "_fr")), StandardCharsets.UTF_8)) {
                values.load(reader);
            }
            for (String key : values.stringPropertyNames()) {
                if (JARGON.matcher(values.getProperty(key)).find()) problems.add(area + ": " + key);
            }
        }
        assertThat(problems).as("Translate displayed prose; retain protocol names and payload identifiers separately").isEmpty();
    }

    @Test
    void theGuardRejectsTheReportedClassAndAllowsClinicalStandards() {
        for (String raw : List.of("WHOLE_BLOOD", "REAGENT", "UUID non valide", "JWT actif", "Lots 837", "dataElement")) {
            assertThat(JARGON.matcher(raw).find()).as(raw).isTrue();
        }
        assertThat(JARGON.matcher("Score APGAR, résultat FHIR, image DICOM, stock de sang total").find()).isFalse();
    }
}
