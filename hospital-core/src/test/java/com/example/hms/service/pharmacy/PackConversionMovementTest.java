package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.mapper.pharmacy.StockTransactionMapper;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.StockTransactionResponseDTO;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** QA R97-35: what a pack conversion's ledger row is, for the rows written before the CONVERSION type too. */
class PackConversionMovementTest {

    private static final String REASON = PackConversionMovement.reasonOf("plaquette de 10", 10, "comprimé",
        "Stock reçu en plaquettes");

    private static StockTransaction row(StockTransactionType type, String quantity, String reason) {
        return StockTransaction.builder().inventoryItem(InventoryItem.builder().unit("plaquette de 10").build())
            .transactionType(type).quantity(new BigDecimal(quantity)).reason(reason).build();
    }

    @Test
    @DisplayName("a CONVERSION row and the ADJUSTMENT the conversion used to write name the same terms")
    void bothWaysOfWritingAConversionAreRead() {
        PackConversionMovement.Terms terms = new PackConversionMovement.Terms("plaquette de 10", 10, "comprimé");

        assertThat(PackConversionMovement.termsOf(row(StockTransactionType.CONVERSION, "900", REASON))).contains(terms);
        assertThat(PackConversionMovement.termsOf(row(StockTransactionType.ADJUSTMENT, "900", REASON))).contains(terms);
        assertThat(PackConversionMovement.packsOf(row(StockTransactionType.ADJUSTMENT, "900", REASON), terms))
            .isEqualByComparingTo("100");
        assertThat(PackConversionMovement.statedReason(row(StockTransactionType.ADJUSTMENT, "900", REASON)))
            .isEqualTo("Stock reçu en plaquettes");
    }

    @Test
    @DisplayName("an adjustment somebody typed, witnessed, written off or tied to a document is never a conversion")
    void otherMovementsAreNotConversions() {
        assertThat(PackConversionMovement.isConversion(row(StockTransactionType.ADJUSTMENT, "900", "COUNT_CORRECTION")))
            .isFalse();
        assertThat(PackConversionMovement.isConversion(row(StockTransactionType.ADJUSTMENT, "-900", REASON))).isFalse();
        assertThat(PackConversionMovement.isConversion(row(StockTransactionType.RECEIPT, "900", REASON))).isFalse();
        assertThat(PackConversionMovement.isConversion(row(StockTransactionType.ADJUSTMENT, "900", null))).isFalse();
        StockTransaction witnessed = row(StockTransactionType.ADJUSTMENT, "900", REASON);
        witnessed.setWitnessedByUser(new User());
        assertThat(PackConversionMovement.isConversion(witnessed)).isFalse();
        StockTransaction referenced = row(StockTransactionType.ADJUSTMENT, "900", REASON);
        referenced.setReferenceId(UUID.randomUUID());
        assertThat(PackConversionMovement.isConversion(referenced)).isFalse();
        assertThat(PackConversionMovement.isConversion(null)).isFalse();
        assertThat(PackConversionMovement.statedReason(row(StockTransactionType.ADJUSTMENT, "5", "COUNT_CORRECTION")))
            .isEqualTo("COUNT_CORRECTION");
    }

    @Test
    @DisplayName("the stock history shows a conversion as one: 100 packs to 1 000 units, never « adjustment +900 packs »")
    void theHistoryShowsAConversion() {
        StockTransactionMapper mapper = new StockTransactionMapper();
        // The row as r97 left it: an ADJUSTMENT stamped with the pack unit.
        StockTransaction legacy = row(StockTransactionType.ADJUSTMENT, "900", REASON);
        legacy.setUnitSnapshot("plaquette de 10");

        StockTransactionResponseDTO shown = mapper.toResponseDTO(legacy);

        assertThat(shown.getTransactionType()).isEqualTo("CONVERSION");
        assertThat(shown.getUnit()).isEqualTo("comprimé");
        assertThat(shown.getConversionPacks()).isEqualByComparingTo("100");
        assertThat(shown.getConversionPackUnit()).isEqualTo("plaquette de 10");
        assertThat(shown.getConversionPerPack()).isEqualTo(10);
        assertThat(shown.getConversionUnit()).isEqualTo("comprimé");
        assertThat(shown.getQuantity()).isEqualByComparingTo("900");
        assertThat(shown.getReason()).isEqualTo("Stock reçu en plaquettes");

        StockTransactionResponseDTO typed = mapper.toResponseDTO(row(StockTransactionType.ADJUSTMENT, "900",
            "COUNT_CORRECTION"));
        assertThat(typed.getTransactionType()).isEqualTo("ADJUSTMENT");
        assertThat(typed.getConversionPacks()).isNull();
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("a hand-typed reason written like a conversion is recognised, so the server can refuse it")
    void aHandTypedConversionReasonIsRecognised() {
        org.assertj.core.api.Assertions.assertThat(PackConversionMovement.claimsConversion(
            PackConversionMovement.reasonOf("plaquette", 10, "comprimé", "x"))).isTrue();
        org.assertj.core.api.Assertions.assertThat(PackConversionMovement.claimsConversion(
            "  Conversion: 1 boîte = 10 comprimé | x")).isTrue();
        org.assertj.core.api.Assertions.assertThat(PackConversionMovement.claimsConversion("Inventaire annuel")).isFalse();
        org.assertj.core.api.Assertions.assertThat(PackConversionMovement.claimsConversion(null)).isFalse();
    }
}
