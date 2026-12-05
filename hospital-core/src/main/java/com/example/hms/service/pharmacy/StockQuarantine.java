package com.example.hms.service.pharmacy;

import com.example.hms.enums.ReturnedStockCondition;
import com.example.hms.enums.ReturnedStockOrigin;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * QA D3403 / D3415 (r70): the one rule for medicine that comes back to the pharmacy. A cancelled preparation went
 * back on sale whatever the reason (damaged stock included), and a morphine ampoule a patient returned went straight
 * back into the saleable lot.
 *
 * <ul>
 *   <li>Medicine that was handed to a patient or a customer is never put back on sale, whatever its state (owner
 *       decision 2026-12-05). The one exception is an inpatient dose that never left the establishment, with the
 *       pharmacist's sign-off.</li>
 *   <li>Stock that is not intact (damaged, expired, contaminated) is never put back on sale.</li>
 *   <li>A controlled drug that comes back from a patient is never put back on sale, whatever its state: it left the
 *       pharmacy's custody.</li>
 * </ul>
 *
 * <p>Such units are written as the RETURN that brought them back followed by a QUARANTINE of the same quantity, and
 * the lot does not move: the ledger still adds up to the lot, the register shows both rows, and the quarantined units
 * wait for a witnessed destruction ({@link QuarantineDestructionService}).
 */
@Component
@RequiredArgsConstructor
public class StockQuarantine {

    /** The QUARANTINE row's reason, followed by the condition's name. */
    public static final String REASON_PREFIX = "Quarantined: ";
    /** Review of #1285: the ADJUSTMENT reason of units recorded as lost (a cancelled fill whose stock is missing). */
    public static final String LOSS_REASON = "Missing from a cancelled fill";

    /**
     * What follows the reason of a RETURN that went back on the shelf under the closed-circuit exception: the
     * movement's performer is the pharmacist who signed it off.
     */
    public static final String CLOSED_CIRCUIT_SIGN_OFF =
            "Closed circuit: never left the establishment, pharmacist sign-off";
    private static final String SIGN_OFF_SEPARATOR = " | ";
    private static final int REASON_MAX = 500;

    private final StockTransactionRepository stockTransactionRepository;

    /** {@code reason} followed by the closed-circuit sign-off, within the column's length. */
    public static String withClosedCircuitSignOff(String reason) {
        String text = reason == null ? "" : reason.trim();
        if (text.isEmpty()) {
            return CLOSED_CIRCUIT_SIGN_OFF;
        }
        String suffix = SIGN_OFF_SEPARATOR + CLOSED_CIRCUIT_SIGN_OFF;
        int room = REASON_MAX - suffix.length();
        return (text.length() > room ? text.substring(0, room) : text) + suffix;
    }

    /**
     * True when units coming back in this state, from this origin, go to quarantine instead of back on sale.
     *
     * <p>Owner decision 2026-12-05: units that were handed to a patient or a customer
     * ({@link ReturnedStockOrigin#PATIENT}) are never put back on sale, whatever their state. No caller may put
     * them on a lot.
     */
    public static boolean quarantines(InventoryItem item, ReturnedStockCondition condition,
                                      ReturnedStockOrigin origin) {
        if (condition != null && condition.isLoss()) {
            return false;
        }
        // An origin nobody named is read as the strictest one.
        ReturnedStockOrigin from = origin != null ? origin : ReturnedStockOrigin.PATIENT;
        if (from.isNeverBackOnSale()) {
            return true;
        }
        if (from.hasLeftThePharmacy() && ControlledStockWitness.isControlled(item)) {
            return true;
        }
        return condition != null && !condition.isFitForSale();
    }

    /**
     * Review of #1285: units that never came back are a recorded loss: the RETURN that closed the fill is followed by
     * an ADJUSTMENT of the same quantity out, the lot unchanged, so the ledger still adds up to the lot.
     */
    public StockTransaction recordLoss(InventoryItem item, StockLot lot, BigDecimal quantity, UUID referenceId,
                                       User performer, User witness) {
        return stockTransactionRepository.save(StockTransaction.builder()
                .inventoryItem(item)
                .stockLot(lot)
                .transactionType(StockTransactionType.ADJUSTMENT)
                .referenceId(referenceId)
                .quantity(quantity.negate())
                .reason(LOSS_REASON)
                .performedByUser(performer)
                .witnessedByUser(witness)
                .build());
    }

    /**
     * Sets {@code quantity} units aside: the QUARANTINE row after the RETURN that brought them back. The caller has
     * NOT put them on the lot.
     */
    public StockTransaction quarantine(InventoryItem item, StockLot lot, BigDecimal quantity, UUID referenceId,
                                       ReturnedStockCondition condition, User performer, User witness) {
        // The units came back as they left: whole units of an item counted in units.
        WholeUnitQuantity.require(item, quantity);
        ReturnedStockCondition state = condition != null ? condition : ReturnedStockCondition.INTACT;
        return stockTransactionRepository.save(StockTransaction.builder()
                .inventoryItem(item)
                .stockLot(lot)
                .transactionType(StockTransactionType.QUARANTINE)
                .referenceId(referenceId)
                .quantity(quantity)
                .reason(REASON_PREFIX + state.name())
                .performedByUser(performer)
                .witnessedByUser(witness)
                .build());
    }
}
