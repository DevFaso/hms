package com.example.hms.service.transfusion;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The blood bank's alerts, guarded as a class across the codebase.
 * <ul>
 *   <li>The stock thresholds are read in one place ({@link BloodStockThresholds}), so the blood bank screen and the
 *       hourly stock alert can never say « low » for different groups.</li>
 *   <li>Every in-basket item the blood bank files has a link to the blood bank in the portal: a reference type
 *       filed under a name the in-basket does not link leaves the reader with an alert and nowhere to act on it.</li>
 * </ul>
 */
class BloodBankAlertGuardTest {

    private static final Path MAIN = Path.of("src/main/java");
    private static final Path IN_BASKET = Path.of("../hospital-portal/src/app/dashboard/in-basket-panel/in-basket-panel.ts");
    private static final Pattern THRESHOLD_PROPERTY =
        Pattern.compile("hms\\.transfusion\\.stock\\.(minimum-units|expiry-warning-days)");
    /** A reference type constant: {@code ..._REFERENCE_TYPE = "X"} or {@code REFERENCE_TYPE = "X"}. */
    private static final Pattern REFERENCE_TYPE =
        Pattern.compile("REFERENCE_TYPE\\s*=\\s*\"([A-Z0-9_]+)\"");

    @Test
    void theStockThresholdsAreReadOnlyByTheirOwnComponent() throws IOException {
        List<String> readers = new ArrayList<>();
        for (Path file : javaFiles()) {
            if (THRESHOLD_PROPERTY.matcher(Files.readString(file)).find()) {
                readers.add(MAIN.relativize(file).toString().replace('\\', '/'));
            }
        }
        assertThat(readers).containsExactly("com/example/hms/service/transfusion/BloodStockThresholds.java");
    }

    @Test
    void everyBloodBankInBasketItemLinksToTheBloodBank() throws IOException {
        TreeSet<String> filed = new TreeSet<>();
        for (Path file : javaFiles()) {
            String path = file.toString().replace('\\', '/');
            boolean bloodBank = path.contains("/service/transfusion/") || path.endsWith("/TransfusionServiceImpl.java")
                || path.contains("/service/scheduled/BloodStock");
            if (!bloodBank) {
                continue;
            }
            var found = REFERENCE_TYPE.matcher(Files.readString(file));
            while (found.find()) {
                filed.add(found.group(1));
            }
        }
        assertThat(filed).as("the scan sees the blood bank's items").contains("BLOOD_STOCK_ALERT",
            "BLOOD_UNIT_TO_RECOVER", "TRANSFUSION_INCOMPATIBLE_MONITORING");

        String panel = Files.readString(IN_BASKET);
        var prefixes = Pattern.compile("BLOOD_BANK_REFERENCE_PREFIXES\\s*=\\s*\\[([^\\]]*)]").matcher(panel);
        assertThat(prefixes.find()).as("the in-basket's blood bank prefixes").isTrue();
        List<String> linked = Pattern.compile("'([A-Z_]+)'").matcher(prefixes.group(1)).results()
            .map(match -> match.group(1)).toList();
        List<String> unlinked = filed.stream()
            .filter(type -> linked.stream().noneMatch(type::startsWith))
            .filter(type -> !panel.contains("type === '" + type + "'"))
            .toList();
        assertThat(unlinked).as("blood bank items the in-basket does not link to the blood bank").isEmpty();
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(file -> file.toString().endsWith(".java")).toList();
        }
    }
}
