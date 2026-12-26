package com.example.hms.i18n;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117: a notice to staff is composed from keys and rendered elsewhere ({@code StaffNoticeDelivery}), where the
 * key scan cannot follow them. Every key a composing class holds is in every bundle.
 */
@DisplayName("Every key of a notice to staff is in every bundle")
class StaffNoticeKeysTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Path BUNDLES = Path.of("src/main/resources/i18n");
    private static final Pattern NOTICE = Pattern.compile("\\bnew\\s+(?:[\\w.]+\\.)?Notice\\(");
    private static final Pattern KEY_CONSTANT = Pattern.compile("\\b\\w+_(?:TITLE|BODY)_KEY\\s*=\\s*\"([^\"]+)\"");

    @Test
    void everyNoticeKeyIsInEveryBundle() throws IOException {
        TreeSet<String> keys = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (code.contains("StaffNoticeDelivery") && NOTICE.matcher(code).find()) {
                    Matcher constant = KEY_CONSTANT.matcher(code);
                    while (constant.find()) {
                        keys.add(constant.group(1));
                    }
                }
            }
        }
        assertThat(keys).as("the scan sees the composing classes").contains("nurse.handoff.notice.inBasketTitle",
            "transfusion.emergencyRequest.inBasketBody", "imaging.critical.inBasketTitle");
        List<String> missing = new ArrayList<>();
        for (String suffix : List.of("", "_en", "_fr", "_es")) {
            Properties bundle = new Properties();
            try (Stream<Path> files = Files.list(BUNDLES)) {
                for (Path file : files.filter(f -> f.getFileName().toString().matches("messages-[a-z]+" + suffix + "\\.properties"))
                        .toList()) {
                    bundle.load(new StringReader(Files.readString(file, StandardCharsets.UTF_8)));
                }
            }
            keys.stream().filter(key -> !bundle.containsKey(key)).forEach(key -> missing.add(suffix + ": " + key));
        }
        assertThat(missing).isEmpty();
    }
}
