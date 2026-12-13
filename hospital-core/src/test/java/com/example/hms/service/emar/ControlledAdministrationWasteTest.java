package com.example.hms.service.emar;

import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.MedicationAdministrationStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.MedicationAdministrationRecord;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.pharmacy.PrescriptionControlledResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA R97-28: what was drawn and discarded for a controlled dose, and its line on the register. */
class ControlledAdministrationWasteTest {

    private final PrescriptionControlledResolver resolver = mock(PrescriptionControlledResolver.class);
    private final DispenseRepository dispenses = mock(DispenseRepository.class);
    private final StockTransactionRepository ledger = mock(StockTransactionRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final ControlledAdministrationWaste waste =
        new ControlledAdministrationWaste(resolver, dispenses, ledger, users);

    private final UUID nurseId = UUID.randomUUID();
    private final User nurse = new User();
    private final User witness = new User();
    private final Hospital hospital = new Hospital();
    private final Prescription morphine = new Prescription();
    private final MedicationAdministrationRecord dose = new MedicationAdministrationRecord();

    @BeforeEach
    void setUp() {
        hospital.setId(UUID.randomUUID());
        morphine.setId(UUID.randomUUID());
        morphine.setHospital(hospital);
        morphine.setMedicationName("Morphine");
        nurse.setId(nurseId);
        witness.setId(UUID.randomUUID());
        dose.setId(UUID.randomUUID());
        when(resolver.isControlled(morphine)).thenReturn(true);
        when(users.findById(nurseId)).thenReturn(Optional.of(nurse));
    }

    private static final BigDecimal ZERO = new BigDecimal("0");
    private static final BigDecimal HALF = new BigDecimal("0.5");
    private static final BigDecimal ONE = new BigDecimal("1");
    private static final BigDecimal TWO = new BigDecimal("2");
    private static final BigDecimal MINUS_ONE = new BigDecimal("-1");
    private static final ControlledAdministrationWaste.Stated ONE_AND_A_HALF_NONE_DISCARDED =
        new ControlledAdministrationWaste.Stated(new BigDecimal("1.5"), ZERO);
    private static final ControlledAdministrationWaste.Stated ONE_AND_A_HALF_HALF_DISCARDED =
        new ControlledAdministrationWaste.Stated(new BigDecimal("1.5"), HALF);

    private static BigDecimal q(String value) {
        return new BigDecimal(value);
    }

    private StockLot fillAt(Hospital at, DispenseStatus status) {
        Pharmacy pharmacy = new Pharmacy();
        pharmacy.setHospital(at);
        InventoryItem item = new InventoryItem();
        item.setPharmacy(pharmacy);
        StockLot lot = new StockLot();
        lot.setInventoryItem(item);
        Dispense fill = new Dispense();
        fill.setStatus(status);
        fill.setStockLot(lot);
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of(fill)));
        return lot;
    }

    @Test
    void givenPlusDiscardedIsWhatWasDrawn() {
        ControlledAdministrationWaste.Stated stated =
            waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), q("0.5"), witness);

        assertThat(stated.given().add(stated.wasted())).isEqualByComparingTo(stated.drawn());
        assertThat(stated.given()).isEqualByComparingTo("0.5");
    }

    @Test
    void aDiscardedQuantityNeedsTheConfirmedWitness() {
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, ONE, HALF, null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("field", "witnessUserId");
    }

    @Test
    void aDiscardedQuantityNeedsAQuantityDrawnAndLeavesADose() {
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, null, HALF, witness))
            .hasFieldOrPropertyWithValue("field", "quantityDrawn");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, ONE, ONE, witness))
            .hasFieldOrPropertyWithValue("field", "wasteQuantity");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, ONE, TWO, witness))
            .hasFieldOrPropertyWithValue("field", "wasteQuantity");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, ONE, MINUS_ONE, witness))
            .hasFieldOrPropertyWithValue("field", "wasteQuantity");
    }

    @Test
    void nothingIsKeptForAnOrdinaryDrugOrADoseNotGiven() {
        assertThat(waste.resolve(morphine, MedicationAdministrationStatus.HELD, q("1"), q("0.5"), null)).isNull();
        assertThat(waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, null, null, witness)).isNull();
        when(resolver.isControlled(morphine)).thenReturn(false);
        assertThat(waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), q("0.5"), null)).isNull();
    }

    @Test
    void theDiscardedPartIsARegisterRowOnTheFillsLotWithNurseAndWitness() {
        StockLot lot = fillAt(hospital, DispenseStatus.COMPLETED);

        waste.keep(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0.5")), nurseId, witness);

        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("1");
        assertThat(dose.getWasteQuantity()).isEqualByComparingTo("0.5");
        ArgumentCaptor<StockTransaction> row = ArgumentCaptor.forClass(StockTransaction.class);
        verify(ledger).save(row.capture());
        assertThat(row.getValue().getTransactionType()).isEqualTo(StockTransactionType.ADMINISTRATION_WASTE);
        assertThat(row.getValue().getQuantity()).isEqualByComparingTo("0.5");
        assertThat(row.getValue().getStockLot()).isSameAs(lot);
        assertThat(row.getValue().getReferenceId()).isEqualTo(dose.getId());
        assertThat(row.getValue().getPerformedByUser()).isSameAs(nurse);
        assertThat(row.getValue().getWitnessedByUser()).isSameAs(witness);
        // The register reads the quantities back: given + discarded = drawn.
        ControlledAdministrationWaste.Terms terms =
            ControlledAdministrationWaste.termsOf(row.getValue().getReason()).orElseThrow();
        assertThat(terms.given().add(row.getValue().getQuantity())).isEqualByComparingTo(terms.drawn());
    }

    @Test
    void nothingDiscardedWritesNoRowButKeepsTheQuantities() {
        fillAt(hospital, DispenseStatus.COMPLETED);

        waste.keep(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0")), nurseId, witness);

        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("1");
        verify(ledger, never()).save(any());
    }

    /** Review of #1638: a fraction of a counted unit is refused before anything is kept, discarded or not. */
    @Test
    void aFractionDrawnOfACountedUnitIsRefusedBeforeAnythingIsKept() {
        fillAt(hospital, DispenseStatus.COMPLETED).getInventoryItem().setUnit("ampoule");
        assertThatThrownBy(() -> waste.keep(dose, morphine, ONE_AND_A_HALF_NONE_DISCARDED, nurseId, witness))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.waste.drawnWholeUnits");
        assertThat(dose.getQuantityDrawn()).isNull();

        // No fill at this hospital: the unit the prescription names decides.
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of()));
        morphine.setQuantityUnit("ampoule");
        assertThatThrownBy(() -> waste.keep(dose, morphine, ONE_AND_A_HALF_HALF_DISCARDED, nurseId, witness))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.waste.drawnWholeUnits");
        assertThat(dose.getQuantityDrawn()).isNull();
        verify(ledger, never()).save(any());
    }

    @Test
    void aFractionOfAMeasuredOrUnknownUnitIsKept() {
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of()));
        waste.keep(dose, morphine, new ControlledAdministrationWaste.Stated(q("1.5"), q("0")), nurseId, witness);
        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("1.5");

        morphine.setQuantityUnit("ml");
        waste.keep(dose, morphine, new ControlledAdministrationWaste.Stated(q("2.5"), q("0.5")), nurseId, witness);
        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("2.5");
    }

    @Test
    void aFillOfAnotherHospitalOrACancelledFillTakesNoRow() {
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        fillAt(elsewhere, DispenseStatus.COMPLETED);
        waste.keep(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0.5")), nurseId, witness);

        fillAt(hospital, DispenseStatus.CANCELLED);
        waste.keep(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0.5")), nurseId, witness);

        verify(ledger, never()).save(any());
        assertThat(dose.getWasteQuantity()).isEqualByComparingTo("0.5");
    }

    @Test
    void aRowNeedsALiveFillWithALotAndTheNurseOnRecord() {
        ControlledAdministrationWaste.Stated half = new ControlledAdministrationWaste.Stated(q("1"), q("0.5"));
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of()));
        waste.keep(dose, morphine, null, nurseId, witness);
        waste.keep(null, morphine, half, nurseId, witness);
        waste.keep(dose, null, half, nurseId, witness);
        waste.keep(dose, morphine, half, nurseId, null);

        fillAt(hospital, DispenseStatus.PENDING);
        waste.keep(dose, morphine, half, nurseId, witness);
        Dispense noLot = new Dispense();
        noLot.setStatus(DispenseStatus.COMPLETED);
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of(noLot)));
        waste.keep(dose, morphine, half, nurseId, witness);

        fillAt(hospital, DispenseStatus.COMPLETED);
        waste.keep(dose, morphine, half, null, witness);
        when(users.findById(nurseId)).thenReturn(Optional.empty());
        waste.keep(dose, morphine, half, nurseId, witness);

        morphine.setHospital(null);
        waste.keep(dose, morphine, half, nurseId, witness);

        verify(ledger, never()).save(any());
    }

    @Test
    void onlyAReasonThisClassWroteCarriesItsQuantities() {
        assertThat(ControlledAdministrationWaste.termsOf(null)).isEmpty();
        assertThat(ControlledAdministrationWaste.termsOf("Broken ampoule")).isEmpty();
        assertThat(ControlledAdministrationWaste.termsOf(
            "Administration waste for prescription " + morphine.getId() + ": drawn 1.2.3, given 1")).isEmpty();
        assertThat(ControlledAdministrationWaste.termsOf(
            "Administration waste for prescription " + morphine.getId() + ": drawn 1, given 0.5"))
            .hasValueSatisfying(terms -> assertThat(terms.drawn().subtract(terms.given())).isEqualByComparingTo("0.5"));
    }

    @Test
    void aControlledDoseWithNoNameIsStillRefusedWithoutItsWitness() {
        morphine.setMedicationName(null);
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, ONE, null, null))
            .hasFieldOrPropertyWithValue("field", "witnessUserId");
        assertThat(waste.resolve(null, MedicationAdministrationStatus.GIVEN, q("1"), null, witness)).isNull();
        assertThat(waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), null, witness).wasted())
            .isEqualByComparingTo("0");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, ZERO, null, witness))
            .hasFieldOrPropertyWithValue("field", "quantityDrawn");
    }
}
