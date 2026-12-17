package com.example.hms.service.emar;

import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.MedicationAdministrationRecord;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.pharmacy.PrescriptionControlledResolver;
import com.example.hms.service.pharmacy.WholeUnitQuantity;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * QA R97-28: what was drawn for a controlled dose and what of it was discarded. A nurse gave half an
 * ampoule of morphine and the other half was recorded nowhere: the register showed the ampoules handed
 * over, the MAR the dose, and nothing for the remainder.
 *
 * <p>The nurse now states, in the unit the pharmacy handed over (ampoules, tablets), the quantity drawn
 * for the dose and the quantity discarded. The two are kept on the administration (V652) and the dose is
 * their difference, so <b>given + discarded = drawn</b> always holds. A discarded quantity is also written
 * to the stock ledger as an {@link StockTransactionType#ADMINISTRATION_WASTE} row on the item and lot of
 * the prescription's fill, with the nurse and the confirmed witness, so the controlled-drug register (a
 * read view of that ledger) shows it. When that lot is not known (no fill at the hospital, or fills from
 * several lots) no row is written and no lot is guessed: the register lists the administration itself, as
 * discarded and not attributed, for reconciliation. The row moves no stock: the units left the pharmacy when they were
 * handed over.
 *
 * <p>Only a GIVEN dose of a controlled drug carries the two quantities (anything sent otherwise is not
 * recorded, like the witness), and never without the confirmed witness
 * ({@link ControlledAdministrationWitness#resolve}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ControlledAdministrationWaste {

    static final String FIELD_QUANTITY_DRAWN = "quantityDrawn";
    static final String FIELD_WASTE_QUANTITY = "wasteQuantity";
    /** The ledger reason the system writes; the register reads the prescription and the quantities back. */
    static final String DRAWN_WHOLE_UNITS = "nurse.mar.waste.drawnWholeUnits";
    static final String REASON_PREFIX = "Administration waste for prescription ";
    private static final Pattern REASON = Pattern.compile(
        "^Administration waste for prescription [0-9a-fA-F-]{36}: drawn ([0-9.]+), given ([0-9.]+)$");

    private final PrescriptionControlledResolver controlledResolver;
    private final DispenseRepository dispenseRepository;
    private final StockTransactionRepository stockTransactionRepository;
    private final UserRepository userRepository;

    /** What the nurse stated: the quantity drawn and the quantity discarded, in the unit handed over. */
    public record Stated(BigDecimal drawn, BigDecimal wasted) {

        /** The dose itself: what was drawn less what was discarded. */
        public BigDecimal given() {
            return drawn.subtract(wasted);
        }
    }

    /** The quantities a waste row's reason carries, for the register. */
    public record Terms(BigDecimal drawn, BigDecimal given) {
    }

    /**
     * The stated quantities of this administration: {@code null} when none apply (not a GIVEN dose, not a
     * controlled drug, or nothing stated), otherwise validated. Refuses a discarded quantity with no
     * quantity drawn, a quantity that is not positive, a discarded quantity that leaves no dose, and any
     * of it without the confirmed witness.
     */
    public Stated resolve(Prescription prescription, MedicationAdministrationStatus status,
                          BigDecimal quantityDrawn, BigDecimal wasteQuantity, User confirmedWitness) {
        if (status != MedicationAdministrationStatus.GIVEN || prescription == null
                || (quantityDrawn == null && wasteQuantity == null)
                || !controlledResolver.isControlled(prescription)) {
            return null;
        }
        if (confirmedWitness == null) {
            throw new FieldBusinessException("witnessUserId", "nurse.mar.witness.required",
                prescription.getMedicationName() != null ? prescription.getMedicationName() : "-");
        }
        if (quantityDrawn == null || quantityDrawn.signum() <= 0) {
            throw new FieldBusinessException(FIELD_QUANTITY_DRAWN, "nurse.mar.waste.drawnRequired");
        }
        BigDecimal wasted = wasteQuantity == null ? BigDecimal.ZERO : wasteQuantity;
        if (wasted.signum() < 0) {
            throw new FieldBusinessException(FIELD_WASTE_QUANTITY, "nurse.mar.waste.negative");
        }
        if (wasted.compareTo(quantityDrawn) >= 0) {
            throw new FieldBusinessException(FIELD_WASTE_QUANTITY, "nurse.mar.waste.exceedsDrawn");
        }
        return new Stated(quantityDrawn, wasted);
    }

    /**
     * Keeps the stated quantities on the administration and, when something was discarded, writes the
     * ledger row. Called in the dose's transaction, after the administration is saved.
     */
    public void keep(MedicationAdministrationRecord administration, Prescription prescription, Stated stated,
                       UUID administeringUserId, User confirmedWitness) {
        if (stated == null || administration == null) {
            return;
        }
        Optional<StockLot> lot = prescription == null ? Optional.empty() : lotOfFill(prescription, administration.getAdministeredAt());
        // Before anything is kept: what is drawn is whole ampoules or tablets (a measured unit, ml or mg,
        // may be a fraction); only the discarded part of a counted unit is a fraction. The unit is the
        // fill's item's, else the one the prescription names; with neither it is unknown and nothing is refused.
        if (lot.isPresent()) {
            WholeUnitQuantity.require(lot.get().getInventoryItem(), stated.drawn(), DRAWN_WHOLE_UNITS);
        } else {
            WholeUnitQuantity.requireForUnit(namedUnitOf(prescription), stated.drawn(), DRAWN_WHOLE_UNITS);
        }
        administration.setQuantityDrawn(stated.drawn());
        administration.setWasteQuantity(stated.wasted());
        if (stated.wasted().signum() <= 0 || prescription == null || confirmedWitness == null) {
            return;
        }
        Optional<User> performer = administeringUserId == null
            ? Optional.empty() : userRepository.findById(administeringUserId);
        if (lot.isEmpty() || performer.isEmpty()) {
            // Ward stock, a fill of another hospital, fills from several lots, or a performer not on record:
            // no lot is invented. The quantities stay on the administration, and the controlled-drug register
            // lists every such administration for reconciliation (ControlledDrugRegisterService).
            log.info("[MAR-WASTE] No ledger row for administration {}: no single lot of prescription {} at its "
                + "hospital, or no performer on record; listed on the register as not attributed",
                administration.getId(), prescription.getId());
            return;
        }
        stockTransactionRepository.save(StockTransaction.builder()
            .inventoryItem(lot.get().getInventoryItem())
            .stockLot(lot.get())
            .transactionType(StockTransactionType.ADMINISTRATION_WASTE)
            .quantity(stated.wasted())
            .reason(REASON_PREFIX + prescription.getId() + ": drawn " + stated.drawn().toPlainString()
                + ", given " + stated.given().toPlainString())
            .referenceId(administration.getId())
            .performedByUser(performer.get())
            .witnessedByUser(confirmedWitness)
            .build());
    }

    /** The unit the prescription names for its quantity; {@code null} (unknown) when it names none. */
    private static String namedUnitOf(Prescription prescription) {
        String unit = prescription == null ? null : prescription.getQuantityUnit();
        return unit == null || unit.isBlank() ? null : unit;
    }

    /** The quantities in a reason this class wrote; empty for any other reason. */
    public static Optional<Terms> termsOf(String reason) {
        if (reason == null) {
            return Optional.empty();
        }
        Matcher m = REASON.matcher(reason.trim());
        if (!m.matches()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Terms(new BigDecimal(m.group(1)), new BigDecimal(m.group(2))));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /**
     * The one lot this prescription was handed over from at its own hospital. Empty when there is no such
     * fill (ward stock, a fill of another hospital) or when its fills drew on several lots: which one this
     * dose came from is then not known, and none is guessed. The administration keeps no link to a fill or a
     * lot of its own, so the prescription's fills are the only source.
     */
    private Optional<StockLot> lotOfFill(Prescription prescription, java.time.LocalDateTime administeredAt) {
        if (administeredAt == null) return Optional.empty();
        UUID hospitalId = prescription.getHospital() != null ? prescription.getHospital().getId() : null;
        if (hospitalId == null || prescription.getId() == null) {
            return Optional.empty();
        }
        List<StockLot> lots = dispenseRepository.findHandedOverLots(
            prescription.getId(), hospitalId, administeredAt, PageRequest.of(0, 2));
        if (lots == null || lots.size() != 1 || lots.get(0) == null || lots.get(0).getInventoryItem() == null) {
            return Optional.empty();
        }
        return Optional.of(lots.get(0));
    }
}
