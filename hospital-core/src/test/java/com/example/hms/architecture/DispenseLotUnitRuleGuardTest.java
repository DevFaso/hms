package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D3949 (r77): the dispensing panel compared the order's unit with each lot's unit itself and refused
 * « plaquette » against « plaquette de 10 comprimés », a lot the fill accepts. One rule decides it,
 * {@code DispenseUnitForms#fits}: the fill applies it, the dispensable-lots read sends its answer for each lot
 * ({@code unitFits}), and no pharmacy screen re-implements a unit comparison.
 */
class DispenseLotUnitRuleGuardTest {

    private static final Path SERVICE = Path.of("src/main/java/com/example/hms/service/pharmacy/DispenseServiceImpl.java");
    private static final Path RULE = Path.of("src/main/java/com/example/hms/service/pharmacy/DispenseUnitForms.java");
    private static final Path PHARMACY_PORTAL = Path.of("..", "hospital-portal/src/app/pharmacy");
    private static final Path DISPENSING = PHARMACY_PORTAL.resolve("dispensing.ts");

    /** A unit normaliser or a direct comparison of two `unit` fields: the client re-deciding the server's rule. */
    private static final Pattern CLIENT_UNIT_RULE = Pattern.compile(
        "function\\s+\\w*(?:[sS]ame\\w*Unit|[uU]nitKey|[uU]nitsMatch|[cC]ompatibleUnit)\\w*\\s*\\("
            + "|\\.(?:unit|quantityUnit)\\)*\\s*(?:===|!==|==|!=)\\s*[\\w?.(]*\\.(?:unit|quantityUnit)\\b"
            + "|\\.(?:unit|quantityUnit)\\b[^;\\n]{0,40}\\.normalize\\(");

    @Test
    void theFillAndTheDispensableLotsReadUseTheSameRule() throws IOException {
        String rule = SourceScan.stripComments(Files.readString(RULE));
        int requireAt = rule.indexOf("public static void requireCompatible(String fillUnit, String lotUnit)");
        assertThat(requireAt).isGreaterThanOrEqualTo(0);
        String require = rule.substring(requireAt, SourceScan.closingBrace(rule, rule.indexOf('{', requireAt)));
        assertThat(require).as("the fill's check is fits()").contains("if (!fits(fillUnit, lotUnit))");

        String service = SourceScan.stripComments(Files.readString(SERVICE));
        int readAt = service.indexOf("listDispensableLots(\n");
        if (readAt < 0) {
            readAt = service.indexOf("listDispensableLots(\r\n");
        }
        assertThat(readAt).as("the dispensable-lots read").isGreaterThanOrEqualTo(0);
        String read = service.substring(readAt, SourceScan.closingBrace(service, service.indexOf('{', readAt)));
        assertThat(read).as("each lot is decided by the fill's rule for the order's unit")
            .contains("e.getKey().getInventoryItem(), e.getValue(), prescription,");
        assertThat(service).contains("dto.setUnitFits(DispenseUnitForms.fits(orderUnit, stock.getUnit())")
            .contains("|| (strengthShown && DispenseUnitForms.substitutes(orderUnit, stock)));")
            // R116-P5-03: the fill reads the order's unit, as the picker does, not only the unit typed on it.
            .containsPattern("DispenseUnitForms\\.requireLotFor\\(prescription\\.getQuantityUnit\\(\\), dto\\.getUnit\\(\\),"
                + "\\s+stockLot\\.getInventoryItem\\(\\), isRecordedSubstitution\\(dto\\)\\);");
        // Review F2: an item's units per pack says nothing of what one unit holds; the comparison never reads it.
        int comparesAt = rule.indexOf("static boolean compatible(String fillUnit, String lotUnit)");
        assertThat(comparesAt).isGreaterThanOrEqualTo(0);
        assertThat(rule.substring(comparesAt)).doesNotContain("unitsPerPack", "UnitsPerPack");
    }

    /**
     * R116-P5-03: an order written in packs is filled in units, so an order's total never adds the units: 30 tablets
     * would close an order of 3 blisters ten times over. The list and the fill read the same conversion.
     */
    @Test
    void anOrdersTotalCountsWhatTheFillGivesOfTheOrder() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file));
                if (code.contains("SUM(d.quantityDispensed") || code.contains("SUM(d.quantity_dispensed")) {
                    found.add(file.getFileName().toString());
                }
            }
        }
        assertThat(found).as("SUM(COALESCE(d.orderQuantity, d.quantityDispensed))").isEmpty();
        String service = SourceScan.stripComments(Files.readString(SERVICE));
        assertThat(service).contains("DispenseUnitForms.unitsPerOrderedPack(prescription, stockLot.getInventoryItem())")
            .contains("DispenseUnitForms.unitsPerOrderedPack(order, stock)");
        assertThat(service.split("fill\\.stampOrderedPacks\\(dispense\\);", -1)).as("every fill written keeps its packs")
            .hasSameSizeAs(service.split("dispenseMapper\\.toEntity\\(", -1));
    }

    /** R116-P5-03: no other fill path checks the typed unit alone. */
    @Test
    void onlyTheRuleItselfComparesOneUnitWithTheLots() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java") && !p.endsWith("DispenseUnitForms.java"))
                .toList()) {
                if (SourceScan.stripComments(Files.readString(file)).contains("DispenseUnitForms.requireCompatible(")) {
                    found.add(file.toString());
                }
            }
        }
        assertThat(found).as("use DispenseUnitForms.requireLotFor, which reads the order's unit too").isEmpty();
    }

    @Test
    void thePanelFollowsTheServersAnswer() throws IOException {
        String dispensing = Files.readString(DISPENSING);
        assertThat(dispensing).contains("return lot.unitFits !== false;")
            .contains(".filter((lot) => lotFitsOrderUnit(lot))")
            .contains("!lotFitsOrderUnit(lot)");
    }

    /** R116-P5-03: a lot the list leaves out because of its unit always comes with what to do about it. */
    @Test
    void thePanelOffersTheStepThatOpensAPack() throws IOException {
        String dispensing = Files.readString(DISPENSING);
        String template = Files.readString(PHARMACY_PORTAL.resolve("dispensing.html"));
        assertThat(dispensing).contains("!lotFitsOrderUnit(lot) && !lot.packStanding")
            .contains("!!lot.packStanding");
        assertThat(template).contains("<app-pack-size-step").contains("(converted)=\"onPackSizeSet()\"");
    }

    @Test
    void noPharmacyScreenComparesUnitsItself() throws IOException {
        List<String> found = new ArrayList<>();
        try (Stream<Path> files = Files.walk(PHARMACY_PORTAL)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".ts") && !p.toString().endsWith(".spec.ts"))
                .toList()) {
                String source = SourceScan.stripComments(Files.readString(file));
                var matcher = CLIENT_UNIT_RULE.matcher(source);
                while (matcher.find()) {
                    String where = PHARMACY_PORTAL.relativize(file).toString().replace('\\', '/');
                    // Two reads of the same server row, compared exactly to see that its unit changed in between
                    // (the count's own expectedUnit check is exact too): not a fill-unit rule.
                    if (where.equals("stock-count.ts") && matcher.group().startsWith(".unit === fresh.unit")) {
                        continue;
                    }
                    found.add(where + ": " + matcher.group());
                }
            }
        }
        assertThat(found).as("a pharmacy screen deciding unit compatibility itself (use the server's unitFits)")
            .isEmpty();
    }

    @Test
    void theScanSeesTheOldPanelRule() {
        String old = """
            function unitKey(unit: string | null | undefined): string {
              return (unit ?? '').normalize('NFD');
            }
            export function sameDispenseUnit(lotUnit: string, orderUnit: string): boolean { return true; }
            const same = lot.unit === order.unit;
            const keyed = key(lot.unit) !== key(this.order?.quantityUnit);
            const fine = item.unit && item.unit !== 'UNIT' ? item.unit : '';
            const other = lot.unit.normalize('NFD');
            """;
        var matcher = CLIENT_UNIT_RULE.matcher(old);
        int hits = 0;
        while (matcher.find()) {
            hits++;
        }
        assertThat(hits).isEqualTo(5);
    }
}
