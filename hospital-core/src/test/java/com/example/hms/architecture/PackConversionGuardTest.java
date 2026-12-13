package com.example.hms.architecture;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.service.pharmacy.ControlledDrugRegisterServiceSigning;
import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R97-35, the class: a restatement of stock in another unit written as a stock ADJUSTMENT, so the history and the
 * day's reconciliation showed an adjustment nobody made and a receipt short of what was received.
 * <ul>
 *   <li>the pack conversion writes CONVERSION rows and no ADJUSTMENT;</li>
 *   <li>the conversion's ledger reason is built and read in one class ({@code PackConversionMovement}), which the
 *       reconciliation and the movement history both ask, so a row written before the type existed reads the same;</li>
 *   <li>a CONVERSION keeps the ledger's balance (it counts like what it added) and is never typed by hand.</li>
 * </ul>
 */
@DisplayName("QA R97-35: a pack conversion is its own movement, never an adjustment")
class PackConversionGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static String code(String relative) throws IOException {
        return SourceScan.stripComments(Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("the conversion writes CONVERSION rows, after the item counts units")
    void theConversionWritesItsOwnType() throws IOException {
        String inventory = code("service/pharmacy/InventoryServiceImpl.java");
        String record = SourceScan.methodBody(inventory, "recordConversion");
        assertThat(record).isNotNull().contains("StockTransactionType.CONVERSION")
            .doesNotContain("StockTransactionType.ADJUSTMENT");
        String setPackSize = SourceScan.methodBody(inventory, "setPackSize");
        assertThat(setPackSize).isNotNull().contains("PackConversionMovement.reasonOf(");
        assertThat(setPackSize.indexOf("item.setUnit(unit)")).as("the unit is set before the row is written")
            .isNotNegative().isLessThan(setPackSize.indexOf("recordConversion("));
    }

    @Test
    @DisplayName("one class builds and reads a conversion's reason; the reconciliation and the history ask it")
    void oneClassKnowsWhatAConversionRowIs() throws IOException {
        List<String> literal = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).sorted().toList()) {
                if (code(MAIN.relativize(file).toString()).contains("\"Conversion: ")) {
                    literal.add(file.getFileName().toString());
                }
            }
        }
        assertThat(literal).containsExactly("PackConversionMovement.java");
        assertThat(SourceScan.methodBody(code("service/pharmacy/PharmacyReconciliationService.java"), "moved"))
            .contains("PackConversionMovement.termsOf(");
        assertThat(SourceScan.methodBody(code("mapper/pharmacy/StockTransactionMapper.java"), "toResponseDTO"))
            .contains("PackConversionMovement.termsOf(");
    }

    @Test
    @DisplayName("a movement typed by hand never carries a conversion's reason, or it would read as one")
    void aHandTypedMovementNeverCarriesAConversionReason() throws IOException {
        assertThat(SourceScan.methodBody(code("service/pharmacy/StockTransactionServiceImpl.java"),
                "requireMovementIsAccountable"))
            .isNotNull().contains("PackConversionMovement.claimsConversion(dto.getReason())");
    }

    @Test
    @DisplayName("a CONVERSION keeps the ledger's balance and is refused on the manual movement form")
    void aConversionKeepsTheBalanceAndIsNeverTyped() throws IOException {
        assertThat(ControlledDrugRegisterServiceSigning.signed(StockTransactionType.CONVERSION, new BigDecimal("900")))
            .isEqualByComparingTo("900");
        assertThat(SourceScan.methodBody(code("service/pharmacy/StockTransactionServiceImpl.java"),
            "refuseWorkflowMovements")).contains("StockTransactionType.CONVERSION");
    }
}
