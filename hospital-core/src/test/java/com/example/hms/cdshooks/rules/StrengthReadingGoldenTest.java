package com.example.hms.cdshooks.rules;

import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.service.pharmacy.ProductStrength;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * What the base branch read from an order's name and from a dose, kept as a table, and compared row by row with
 * what this code reads. A row may differ only when {@code intended-changes.tsv} lists it, with what it now reads
 * and why; any other difference fails, and so does a listed row that no longer differs.
 *
 * <p>The table {@code develop.tsv} is written by this same class run on the base branch with the environment
 * variable {@code STRENGTH_GOLDEN_DUMP} set to a directory: it is the base's own answer, never typed by hand.
 * A name or a dose is added to {@code names.txt} or {@code doses.txt}, then the table is written again.</p>
 */
@DisplayName("The reading of names and doses, row by row against the base branch")
class StrengthReadingGoldenTest {

    private static final String FOLDER = "/golden/strength-reading/";
    private static final List<String> COUNTS = List.of("1 cp", "2 cp", "3 cp");

    private static MedicationCatalogItem item(String name, String strength, String unit, String form) {
        MedicationCatalogItem item = new MedicationCatalogItem();
        item.setId(UUID.nameUUIDFromBytes(name.concat(strength).getBytes(StandardCharsets.UTF_8)));
        item.setNameFr(name);
        item.setGenericName(name);
        item.setForm(form);
        item.setStrength(strength);
        item.setStrengthUnit(unit);
        return item;
    }

    private final MedicationCatalogItem tablet500 = item("Paracétamol", "500", "mg", "TABLET");
    private final MedicationCatalogItem tablet1g = item("Paracétamol", "1", "g", "TABLET");
    private final MedicationCatalogItem combination =
        item("Amoxicilline/acide clavulanique", "500/125", "mg", "TABLET");
    private final MedicationCatalogItem syrup = item("Paracétamol sirop", "120", "mg/5 mL", "SYRUP");

    private static String written(Object value) {
        if (value instanceof Optional<?> optional) {
            return optional.map(StrengthReadingGoldenTest::written).orElse("-");
        }
        if (value instanceof BigDecimal number) {
            return number.stripTrailingZeros().toPlainString();
        }
        return value == null ? "-" : String.valueOf(value);
    }

    private String conflict(String name, MedicationCatalogItem item) {
        return ProductStrength.disagreement(name, item, Locale.ROOT)
            .map(found -> found.named() + " against " + found.ofItem()).orElse("-");
    }

    private String counted(String name, MedicationCatalogItem item) {
        List<String> doses = new ArrayList<>();
        for (String count : COUNTS) {
            doses.add(written(CdsRuleEngine.parseDoseMg(count, 60d, item, name)));
        }
        return String.join(",", doses);
    }

    /** All that is read from one name: its milligrams, the three counts on each item, the conflict with each. */
    private String ofName(String name) {
        return "mg=" + written(ProductStrength.milligramsInName(name))
            + "; cp on 500 mg=" + counted(name, tablet500)
            + "; cp on 1 g=" + counted(name, tablet1g)
            + "; cp on no item=" + counted(name, null)
            + "; conflict 500 mg=" + conflict(name, tablet500)
            + "; conflict 1 g=" + conflict(name, tablet1g)
            + "; conflict 500/125 mg=" + conflict(name, combination)
            + "; conflict 120 mg/5 mL=" + conflict(name, syrup)
            + "; conflict no item=" + conflict(name, null)
            + "; mg per mL on syrup=" + written(ProductStrength.milligramsPerMillilitre(syrup, name))
            + "; 5 ml on syrup=" + written(CdsRuleEngine.parseDoseMg("5 ml", 20d, syrup, name))
            + "; 5 ml on no item=" + written(CdsRuleEngine.parseDoseMg("5 ml", 20d, null, name))
            + "; mg per mL on 500 mg=" + written(ProductStrength.milligramsPerMillilitre(tablet500, name))
            + "; 5 ml on 500 mg=" + written(CdsRuleEngine.parseDoseMg("5 ml", 20d, tablet500, name));
    }

    /** All that is read from one dose: on a tablet, on a syrup, on no item, for a child and for an adult. */
    private String ofDose(String dose) {
        return "tablet 20 kg=" + written(CdsRuleEngine.parseDoseMg(dose, 20d, tablet500, "Paracétamol 500 mg"))
            + "; tablet 70 kg=" + written(CdsRuleEngine.parseDoseMg(dose, 70d, tablet500, "Paracétamol 500 mg"))
            + "; syrup 20 kg="
            + written(CdsRuleEngine.parseDoseMg(dose, 20d, syrup, "Paracétamol sirop 120 mg/5 mL"))
            + "; no item 20 kg=" + written(CdsRuleEngine.parseDoseMg(dose, 20d, null, "Paracétamol"))
            + "; no weight=" + written(CdsRuleEngine.parseDoseMg(dose, null, tablet500, "Paracétamol 500 mg"));
    }

    /**
     * One order on one item whose names and strength fields are given: the conflict, and the item's strength as
     * read. For the items that name their ingredients in two orders, or state their strength in a name only.
     */
    private String ofItemAndOrder(String line) {
        String[] cells = line.split(" \\| ", -1);
        assertThat(cells).as(line).hasSize(6);
        MedicationCatalogItem item = new MedicationCatalogItem();
        item.setId(UUID.nameUUIDFromBytes(line.getBytes(StandardCharsets.UTF_8)));
        item.setGenericName(field(cells[0]));
        item.setNameFr(field(cells[1]));
        item.setStrength(field(cells[2]));
        item.setStrengthUnit(field(cells[3]));
        item.setBrandName(field(cells[4]));
        item.setForm("TABLET");
        return "item reads=" + written(ProductStrength.labelOf(item, Locale.ROOT))
            + "; conflict=" + conflict(cells[5], item);
    }

    private static String field(String cell) {
        return "-".equals(cell.trim()) ? null : cell.trim();
    }

    private static List<String> lines(String file) throws IOException {
        try (InputStream in = StrengthReadingGoldenTest.class.getResourceAsStream(FOLDER + file)) {
            assertThat(in).as(file).isNotNull();
            List<String> lines = new ArrayList<>();
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            for (String line = reader.readLine(); line != null; line = reader.readLine()) {
                if (!line.isEmpty() && !line.startsWith("#")) {
                    lines.add(line);
                }
            }
            return lines;
        }
    }

    /** Every row as this code reads it, keyed « N » and the name, « D » and the dose, « I » and the item and order. */
    private Map<String, String> read() throws IOException {
        Map<String, String> rows = new LinkedHashMap<>();
        for (String name : lines("names.txt")) {
            rows.put("N\t" + name, ofName(name));
        }
        for (String dose : lines("doses.txt")) {
            rows.put("D\t" + dose, ofDose(dose));
        }
        for (String itemAndOrder : lines("items.txt")) {
            rows.put("I\t" + itemAndOrder, ofItemAndOrder(itemAndOrder));
        }
        return rows;
    }

    private static Map<String, String[]> table(String file, int columns) throws IOException {
        Map<String, String[]> rows = new LinkedHashMap<>();
        for (String line : lines(file)) {
            String[] cells = line.split("\t", -1);
            assertThat(cells).as(line).hasSize(columns);
            assertThat(rows.put(cells[0] + "\t" + cells[1], cells)).as("written twice: " + line).isNull();
        }
        return rows;
    }

    @Test
    void everyRowReadsAsOnTheBaseBranchButTheListedOnes() throws IOException {
        Map<String, String> now = read();
        String dump = System.getenv("STRENGTH_GOLDEN_DUMP");
        if (dump != null && !dump.isBlank()) {
            List<String> out = new ArrayList<>();
            now.forEach((key, row) -> out.add(key + "\t" + row));
            Files.write(Path.of(dump, "develop.tsv"), out, StandardCharsets.UTF_8);
            return;
        }
        Map<String, String[]> base = table("develop.tsv", 3);
        Map<String, String[]> intended = table("intended-changes.tsv", 4);

        assertThat(now.keySet()).as("the table of the base branch has every row, and no other")
            .containsExactlyElementsOf(base.keySet());
        assertThat(lines("names.txt")).as("names").hasSizeGreaterThanOrEqualTo(120);
        assertThat(base.keySet()).as("a listed change is a row of the table").containsAll(intended.keySet());

        List<String> wrong = new ArrayList<>();
        now.forEach((key, row) -> {
            String before = base.get(key)[2];
            String[] change = intended.get(key);
            if (change == null && !row.equals(before)) {
                wrong.add("differs from the base branch, and is not listed: " + key + "\n   base: " + before
                    + "\n   now:  " + row);
            } else if (change != null && row.equals(before)) {
                wrong.add("listed as a change, and reads as on the base branch: " + key);
            } else if (change != null && !row.equals(change[2])) {
                wrong.add("listed as a change, and reads neither as listed nor as the base: " + key
                    + "\n   listed: " + change[2] + "\n   now:    " + row);
            } else if (change != null) {
                assertThat(change[3]).as("the reason of " + key).isNotBlank();
            }
        });
        assertThat(wrong).as(String.join("\n", wrong)).isEmpty();
    }
}
