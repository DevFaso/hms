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
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), q("0.5"), null))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("field", "witnessUserId");
    }

    @Test
    void aDiscardedQuantityNeedsAQuantityDrawnAndLeavesADose() {
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, null, q("0.5"), witness))
            .hasFieldOrPropertyWithValue("field", "quantityDrawn");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), q("1"), witness))
            .hasFieldOrPropertyWithValue("field", "wasteQuantity");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), q("2"), witness))
            .hasFieldOrPropertyWithValue("field", "wasteQuantity");
        assertThatThrownBy(() -> waste.resolve(morphine, MedicationAdministrationStatus.GIVEN, q("1"), q("-1"), witness))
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

        waste.record(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0.5")), nurseId, witness);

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

        waste.record(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0")), nurseId, witness);

        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("1");
        verify(ledger, never()).save(any());
    }

    /** Review of #1638: a fraction of a counted unit is refused before anything is kept, discarded or not. */
    @Test
    void aFractionDrawnOfACountedUnitIsRefusedBeforeAnythingIsKept() {
        fillAt(hospital, DispenseStatus.COMPLETED).getInventoryItem().setUnit("ampoule");
        assertThatThrownBy(() -> waste.record(dose, morphine,
                new ControlledAdministrationWaste.Stated(q("1.5"), q("0")), nurseId, witness))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.waste.drawnWholeUnits");
        assertThat(dose.getQuantityDrawn()).isNull();

        // No fill at this hospital: the unit the prescription names decides.
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of()));
        morphine.setQuantityUnit("ampoule");
        assertThatThrownBy(() -> waste.record(dose, morphine,
                new ControlledAdministrationWaste.Stated(q("1.5"), q("0.5")), nurseId, witness))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "nurse.mar.waste.drawnWholeUnits");
        assertThat(dose.getQuantityDrawn()).isNull();
        verify(ledger, never()).save(any());
    }

    @Test
    void aFractionOfAMeasuredOrUnknownUnitIsKept() {
        when(dispenses.findByPrescriptionId(eq(morphine.getId()), any())).thenReturn(new PageImpl<>(List.of()));
        waste.record(dose, morphine, new ControlledAdministrationWaste.Stated(q("1.5"), q("0")), nurseId, witness);
        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("1.5");

        morphine.setQuantityUnit("ml");
        waste.record(dose, morphine, new ControlledAdministrationWaste.Stated(q("2.5"), q("0.5")), nurseId, witness);
        assertThat(dose.getQuantityDrawn()).isEqualByComparingTo("2.5");
    }

    @Test
    void aFillOfAnotherHospitalOrACancelledFillTakesNoRow() {
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        fillAt(elsewhere, DispenseStatus.COMPLETED);
        waste.record(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0.5")), nurseId, witness);

        fillAt(hospital, DispenseStatus.CANCELLED);
        waste.record(dose, morphine, new ControlledAdministrationWaste.Stated(q("1"), q("0.5")), nurseId, witness);

        verify(ledger, never()).save(any());
        assertThat(dose.getWasteQuantity()).isEqualByComparingTo("0.5");
    }
}
