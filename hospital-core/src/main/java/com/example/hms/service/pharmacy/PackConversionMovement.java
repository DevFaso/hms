package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.model.pharmacy.StockTransaction;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA R97-35: a pack conversion (100 blister packs become 1 000 tablets) moves no stock; it restates the same stock
 * in another unit. It was written as an ADJUSTMENT of +900, so the stock history showed an adjustment nobody made
 * and the day's reconciliation read « received 100, adjusted 900 » in tablets. It is now its own movement type
 * ({@link StockTransactionType#CONVERSION}), and this class is the one place that says what a conversion row is and
 * what it converted, for the rows written before the type existed too: those stay as they are in the ledger
 * (movements are never rewritten) and are recognised by the reason the conversion has always stamped on them.
 */
public final class PackConversionMovement {

    private static final String PREFIX = "Conversion: 1 ";
    private static final String SEPARATOR = " | ";
    /** {@code Conversion: 1 <pack unit> = <units per pack> <unit> | <reason>}; the units hold no {@code =} or {@code |}. */
    private static final Pattern REASON = Pattern.compile(
        "^Conversion: 1 ([^=|]{1,60}) = (\\d{1,5}) ([^=|]{1,60}) \\| ");

    private PackConversionMovement() {
    }

    /** What a conversion converted: {@code perPack} of {@code unit} in each {@code packUnit}. */
    public record Terms(String packUnit, int perPack, String unit) {
        public BigDecimal factor() {
            return BigDecimal.valueOf(perPack);
        }
    }

    /** The reason stamped on a conversion's ledger rows: its terms, then the reason the person gave. */
    public static String reasonOf(String packUnit, int perPack, String unit, String reason) {
        return PREFIX + packUnit + " = " + perPack + " " + unit + SEPARATOR + reason;
    }

    /**
     * The terms of the conversion this row records; empty for any other movement. A row of the new type, or an
     * ADJUSTMENT written by the conversion before the type existed: a positive quantity, no witness, no reference,
     * and the conversion's own reason (a typed adjustment's reason is one of the form's choices, never this text).
     */
    public static Optional<Terms> termsOf(StockTransaction row) {
        if (row == null || row.getTransactionType() == null || row.getReason() == null) {
            return Optional.empty();
        }
        boolean converted = row.getTransactionType() == StockTransactionType.CONVERSION;
        boolean legacy = row.getTransactionType() == StockTransactionType.ADJUSTMENT
            && row.getWitnessedByUser() == null && row.getReferenceId() == null
            && row.getQuantity() != null && row.getQuantity().signum() > 0;
        if (!converted && !legacy) {
            return Optional.empty();
        }
        Matcher terms = REASON.matcher(row.getReason());
        if (!terms.find()) {
            return Optional.empty();
        }
        int perPack = Integer.parseInt(terms.group(2));
        if (perPack < 2) {
            return Optional.empty();
        }
        return Optional.of(new Terms(terms.group(1).trim(), perPack, terms.group(3).trim()));
    }

    /** True when a reason is written the way a pack conversion writes its own: no hand-typed movement may carry it. */
    public static boolean claimsConversion(String reason) {
        return reason != null && REASON.matcher(reason.stripLeading()).find();
    }

    public static boolean isConversion(StockTransaction row) {
        return termsOf(row).isPresent();
    }

    /** The reason the person gave, without the terms the conversion put in front of it. */
    public static String statedReason(StockTransaction row) {
        String reason = row.getReason();
        int at = reason == null ? -1 : reason.indexOf(SEPARATOR);
        return isConversion(row) && at >= 0 ? reason.substring(at + SEPARATOR.length()) : reason;
    }

    /**
     * How many packs the row converted. The row carries what the conversion added to the count
     * ({@code packs x (perPack - 1)}), so the ledger's running balance stays the stock.
     */
    public static BigDecimal packsOf(StockTransaction row, Terms terms) {
        return row.getQuantity().divide(BigDecimal.valueOf(terms.perPack() - 1L), 2, RoundingMode.HALF_UP)
            .stripTrailingZeros();
    }
}
