package com.example.hms.service.pharmacy;

import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.payload.dto.pharmacy.PharmacyReceiptDetailsDTO;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * QA D2310: receipt CHWF2396-PH-2026-000003 showed a medication, a patient name, a method and « 375 F CFA ».
 * Nothing said 15 units at 25 F, whose record it was, which pharmacy sold it or who took the money.
 */
@DisplayName("QA D2310: the lines of a pharmacy receipt")
class PharmacyReceiptDetailsTest {

    private final InventoryItemRepository inventory = mock(InventoryItemRepository.class);
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID otherHospitalId = UUID.randomUUID();
    private final UUID pharmacyId = UUID.randomUUID();
    private final UUID catalogItemId = UUID.randomUUID();
    private PharmacyPayment payment;
    private Dispense dispense;

    private static Hospital hospital(UUID id) {
        Hospital hospital = new Hospital();
        hospital.setId(id);
        return hospital;
    }

    private static PatientHospitalRegistration registration(Hospital hospital, String mrn) {
        PatientHospitalRegistration registration = new PatientHospitalRegistration();
        // An id each: two unsaved registrations are otherwise one and the same in the patient's set.
        registration.setId(UUID.randomUUID());
        registration.setHospital(hospital);
        registration.setMrn(mrn);
        return registration;
    }

    @BeforeEach
    void aPaidFill() {
        Hospital hospital = hospital(hospitalId);
        Pharmacy pharmacy = new Pharmacy();
        pharmacy.setId(pharmacyId);
        pharmacy.setName("Pharmacie du CHU");
        pharmacy.setAddressLine1("Avenue Kwame Nkrumah");
        pharmacy.setCity("Ouagadougou");
        pharmacy.setPhoneNumber("+22625300000");
        MedicationCatalogItem catalogItem = new MedicationCatalogItem();
        catalogItem.setId(catalogItemId);
        dispense = new Dispense();
        dispense.setPharmacy(pharmacy);
        dispense.setMedicationCatalogItem(catalogItem);
        dispense.setMedicationName("Paracétamol 500 mg");
        dispense.setQuantityDispensed(new BigDecimal("15"));
        dispense.setUnit("comprimé");
        Patient patient = new Patient();
        patient.getHospitalRegistrations().add(registration(hospital(otherHospitalId), "OTHER-000009"));
        patient.getHospitalRegistrations().add(registration(hospital, "CHW-000123"));
        User cashier = new User();
        cashier.setFirstName("Awa");
        cashier.setLastName("Traoré");
        payment = new PharmacyPayment();
        payment.setDispense(dispense);
        payment.setPatient(patient);
        payment.setHospital(hospital);
        payment.setReceivedByUser(cashier);
        payment.setAmount(new BigDecimal("375"));
        InventoryItem priced = new InventoryItem();
        priced.setUnitPrice(new BigDecimal("25"));
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItemId))
            .thenReturn(Optional.of(priced));
    }

    @Test
    @DisplayName("the checkout's answer carries quantity, unit price, record number, cashier and pharmacy")
    void everyLineOfTheReceipt() {
        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true);

        assertThat(receipt.getMedicationName()).isEqualTo("Paracétamol 500 mg");
        assertThat(receipt.getQuantity()).isEqualByComparingTo("15");
        assertThat(receipt.getUnit()).isEqualTo("comprimé");
        assertThat(receipt.getUnitPrice()).isEqualByComparingTo("25");
        assertThat(receipt.getLineTotal()).isEqualByComparingTo("375");
        assertThat(receipt.getInsurerShare()).as("the patient paid the whole line").isNull();
        assertThat(receipt.getCashierName()).isEqualTo("Awa Traoré");
        assertThat(receipt.getPharmacyName()).isEqualTo("Pharmacie du CHU");
        assertThat(receipt.getPharmacyAddress()).isEqualTo("Avenue Kwame Nkrumah, Ouagadougou");
        assertThat(receipt.getPharmacyPhone()).isEqualTo("+22625300000");
    }

    @Test
    @DisplayName("the record number is the one of the hospital that took the payment, never another hospital's")
    void recordNumberOfThePayingHospital() {
        assertThat(PharmacyReceiptDetails.of(payment, inventory, true).getPatientMrn()).isEqualTo("CHW-000123");
    }

    @Test
    @DisplayName("what the insurer bears is the line less what the patient paid")
    void insurerShare() {
        payment.setAmount(new BigDecimal("75"));

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true);

        assertThat(receipt.getLineTotal()).isEqualByComparingTo("375");
        assertThat(receipt.getInsurerShare()).isEqualByComparingTo("300");
    }

    @Test
    @DisplayName("QA D5040: a top-up after a rejected claim prints the earlier payment as already paid, no insurer share")
    void topUpAfterARejectedClaim() {
        // 260 F fill: the patient paid her 65 F share, the claim was rejected, she pays the 195 F top-up.
        payment.setChargedUnitPrice(new BigDecimal("26"));
        payment.setChargedLineTotal(new BigDecimal("260"));
        payment.setAmount(new BigDecimal("195"));
        payment.setInsurerShare(BigDecimal.ZERO);
        payment.setPreviouslyPaid(new BigDecimal("65"));

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, false, false,
                payment.getPreviouslyPaid());

        assertThat(receipt.getLineTotal()).isEqualByComparingTo("260");
        assertThat(receipt.getInsurerShare()).as("the insurer pays nothing of it now").isNull();
        assertThat(receipt.getPreviouslyPaid()).isEqualByComparingTo("65");
    }

    @Test
    @DisplayName("QA D5040: a top-up taken before V491 kept the figures still reads its earlier payment as the patient's")
    void legacyTopUpReadsTheEarlierPayment() {
        payment.setChargedUnitPrice(new BigDecimal("26"));
        payment.setChargedLineTotal(new BigDecimal("260"));
        payment.setAmount(new BigDecimal("195"));

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, false, true,
                new BigDecimal("65"));

        assertThat(receipt.getInsurerShare()).isNull();
        assertThat(receipt.getPreviouslyPaid()).isEqualByComparingTo("65");
    }

    @Test
    @DisplayName("QA D5040: an insured first payment prints the insurer share recorded, and nothing already paid")
    void insuredFirstPaymentPrintsTheRecordedShare() {
        payment.setAmount(new BigDecimal("75"));
        payment.setInsurerShare(new BigDecimal("300"));
        payment.setPreviouslyPaid(BigDecimal.ZERO);

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true, false,
                BigDecimal.ZERO);

        assertThat(receipt.getInsurerShare()).isEqualByComparingTo("300");
        assertThat(receipt.getPreviouslyPaid()).isNull();
    }

    @Test
    @DisplayName("a later read prints no price: today's list price is not what was charged then")
    void aLaterReadHasNoPriceLine() {
        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, false);

        assertThat(receipt.getUnitPrice()).isNull();
        assertThat(receipt.getLineTotal()).isNull();
        assertThat(receipt.getInsurerShare()).isNull();
        assertThat(receipt.getQuantity()).isEqualByComparingTo("15");
        assertThat(receipt.getCashierName()).isEqualTo("Awa Traoré");
        assertThat(receipt.getPatientMrn()).isEqualTo("CHW-000123");
        verifyNoInteractions(inventory);
    }

    @Test
    @DisplayName("QA D4186: a receipt reopened later prints the prices kept on the payment, marked as a duplicate, whatever the list price is today")
    void aReprintShowsThePricesFirstCharged() {
        payment.setChargedUnitPrice(new BigDecimal("25"));
        payment.setChargedLineTotal(new BigDecimal("375"));
        // The list price has changed since: it must not reach the reprint.
        InventoryItem repriced = new InventoryItem();
        repriced.setUnitPrice(new BigDecimal("40"));
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItemId))
            .thenReturn(Optional.of(repriced));

        PharmacyReceiptDetailsDTO reprint = PharmacyReceiptDetails.of(payment, inventory, false, true);

        assertThat(reprint.isDuplicate()).isTrue();
        assertThat(reprint.getUnitPrice()).isEqualByComparingTo("25");
        assertThat(reprint.getLineTotal()).isEqualByComparingTo("375");
        assertThat(reprint.getPatientMrn()).isEqualTo("CHW-000123");
        assertThat(PharmacyReceiptDetails.of(payment, inventory, true).isDuplicate())
            .as("the answer to the payment being recorded is the original").isFalse();
        assertThat(PharmacyReceiptDetails.of(payment, inventory, true).getUnitPrice())
            .as("the kept price wins over the list price even while recording").isEqualByComparingTo("25");
    }

    @Test
    @DisplayName("QA D4186: what a payment being recorded charges is the list price read now, to be kept on it")
    void thePriceToKeepIsReadWhenThePaymentIsTaken() {
        PharmacyReceiptDetails.Charged charged = PharmacyReceiptDetails.chargedOf(payment, inventory, true);

        assertThat(charged.unitPrice()).isEqualByComparingTo("25");
        assertThat(charged.lineTotal()).isEqualByComparingTo("375");
        assertThat(PharmacyReceiptDetails.chargedOf(payment, inventory, false))
            .as("a payment taken before prices were kept has none to print").isNull();
    }

    /** A fill of 1 box of 12 recorded before the item's stock was converted to capsules at 141.67 F each. */
    private InventoryItem aBoxHandedOverBeforeItsStockCountsCapsules() {
        java.time.LocalDateTime converted = java.time.LocalDateTime.of(2026, 12, 23, 10, 0);
        InventoryItem capsules = new InventoryItem();
        capsules.setUnit("gélule");
        capsules.setUnitPrice(new BigDecimal("141.67"));
        capsules.setUnitsPerPack(12);
        capsules.setPackSizeSetAt(converted);
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItemId))
            .thenReturn(Optional.of(capsules));
        dispense.setQuantityDispensed(BigDecimal.ONE);
        dispense.setUnit("boîte de 12");
        dispense.setCreatedAt(converted.minusDays(1));
        payment.setAmount(new BigDecimal("1700"));
        return capsules;
    }

    @Test
    @DisplayName("RT-B-02: a box handed over before its stock was converted prints the price of the box, and is charged 12 capsules")
    void aFillInPacksPrintsThePriceOfOnePack() {
        aBoxHandedOverBeforeItsStockCountsCapsules();

        PharmacyReceiptDetails.Charged toKeep = PharmacyReceiptDetails.chargedOf(payment, inventory, true);
        assertThat(toKeep.lineTotal()).as("12 capsules at 141.67 F, in whole francs").isEqualByComparingTo("1700");

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true);
        assertThat(receipt.getQuantity()).isEqualByComparingTo("1");
        assertThat(receipt.getUnit()).isEqualTo("boîte de 12");
        assertThat(receipt.getUnitPrice()).as("the price of what is printed: one box").isEqualByComparingTo("1700");
        assertThat(receipt.getLineTotal()).isEqualByComparingTo("1700");
        assertThat(receipt.getQuantity().multiply(receipt.getUnitPrice()))
            .isEqualByComparingTo(receipt.getLineTotal());
    }

    @Test
    @DisplayName("RT-B-02: the duplicate of such a receipt, whatever was kept on its payment, prints the same box price and line")
    void theDuplicateOfAFillInPacksIsConsistent() {
        InventoryItem capsules = aBoxHandedOverBeforeItsStockCountsCapsules();
        // Paid after the conversion: the price kept is one capsule's, and the line kept was 1 × that price.
        payment.setChargedUnitPrice(new BigDecimal("141.67"));
        payment.setChargedLineTotal(new BigDecimal("142"));
        payment.setCreatedAt(capsules.getPackSizeSetAt().plusDays(1));

        PharmacyReceiptDetailsDTO duplicate = PharmacyReceiptDetails.of(payment, inventory, false, true);
        assertThat(duplicate.getUnitPrice()).isEqualByComparingTo("1700");
        assertThat(duplicate.getLineTotal()).isEqualByComparingTo("1700");

        // Review of #1798: a box really charged as one capsule (142 F taken, 142 F kept) reprints what was paid.
        BigDecimal paid = payment.getAmount();
        payment.setAmount(new BigDecimal("142"));
        PharmacyReceiptDetailsDTO asCharged = PharmacyReceiptDetails.of(payment, inventory, false, true);
        assertThat(asCharged.getLineTotal()).as("never 1 700 on a receipt of 142").isEqualByComparingTo("142");
        assertThat(asCharged.getUnitPrice()).as("one box at what it was charged").isEqualByComparingTo("142");
        assertThat(asCharged.getQuantity().multiply(asCharged.getUnitPrice()))
            .isEqualByComparingTo(asCharged.getLineTotal());
        payment.setAmount(paid);

        // The line kept right (as it is from now on) reads the same.
        payment.setChargedLineTotal(new BigDecimal("1700"));
        assertThat(PharmacyReceiptDetails.of(payment, inventory, false, true).getUnitPrice())
            .isEqualByComparingTo("1700");

        // Paid BEFORE the conversion: the price kept was the box's, and stays.
        payment.setChargedUnitPrice(new BigDecimal("1700"));
        payment.setCreatedAt(capsules.getPackSizeSetAt().minusHours(1));
        PharmacyReceiptDetailsDTO paidAsABox = PharmacyReceiptDetails.of(payment, inventory, false, true);
        assertThat(paidAsABox.getUnitPrice()).isEqualByComparingTo("1700");
        assertThat(paidAsABox.getLineTotal()).isEqualByComparingTo("1700");
    }

    @Test
    @DisplayName("RT-B-02: a fill recorded in today's unit prints the price charged, as before")
    void aFillInUnitsPrintsThePriceCharged() {
        InventoryItem capsules = aBoxHandedOverBeforeItsStockCountsCapsules();
        dispense.setQuantityDispensed(new BigDecimal("12"));
        dispense.setUnit("gélule");
        dispense.setCreatedAt(capsules.getPackSizeSetAt().plusDays(1));

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true);
        assertThat(receipt.getUnitPrice()).isEqualByComparingTo("141.67");
        assertThat(receipt.getLineTotal()).isEqualByComparingTo("1700");
    }

    @Test
    @DisplayName("R117-D-12: the receipt of a substituted fill names the product handed over and the one it replaces")
    void aSubstitutedFillNamesBothProducts() {
        com.example.hms.model.Prescription order = new com.example.hms.model.Prescription();
        order.setMedicationName("Amoxicilline 500 mg gélule");
        dispense.setPrescription(order);
        dispense.setMedicationName("Amoxicilline 500 mg comprimé");
        assertThat(PharmacyReceiptDetails.of(payment, inventory, true).getSubstitutedFor())
            .as("not a substitution: nothing is replaced").isNull();

        dispense.setSubstitution(true);
        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true);
        assertThat(receipt.getMedicationName()).isEqualTo("Amoxicilline 500 mg comprimé");
        assertThat(receipt.getSubstitutedFor()).isEqualTo("Amoxicilline 500 mg gélule");
    }

    @Test
    @DisplayName("an unpriced medication leaves the price lines out, not at zero")
    void unpricedHasNoPriceLine() {
        when(inventory.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, catalogItemId))
            .thenReturn(Optional.empty());

        PharmacyReceiptDetailsDTO receipt = PharmacyReceiptDetails.of(payment, inventory, true);

        assertThat(receipt.getUnitPrice()).isNull();
        assertThat(receipt.getLineTotal()).isNull();
    }
}
