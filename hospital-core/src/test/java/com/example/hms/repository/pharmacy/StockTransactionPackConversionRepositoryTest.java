package com.example.hms.repository.pharmacy;

import com.example.hms.enums.OrganizationType;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * S1777-1, on H2 (tables built from the entities): the sums a return is capped with count every movement in the
 * unit its item is counted in today. A movement written before the item's pack size was set counts packs.
 */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("Stock movement sums across a pack conversion (S1777-1)")
class StockTransactionPackConversionRepositoryTest {

    private static final Set<StockTransactionType> ISSUED = EnumSet.of(StockTransactionType.DISPENSE,
            StockTransactionType.TRANSFER, StockTransactionType.SALE);
    private static final Set<StockTransactionType> RETURNED = EnumSet.of(StockTransactionType.RETURN);

    @Autowired private StockTransactionRepository repository;
    @Autowired private TestEntityManager em;

    private Hospital hospital;
    private User pharmacist;
    private Pharmacy dispensary;
    private InventoryItem converted;
    private StockLot convertedLot;
    private InventoryItem neverConverted;
    private StockLot otherLot;
    private final UUID fillBefore = UUID.randomUUID();
    private final UUID fillAfter = UUID.randomUUID();
    private UUID transferId;

    @BeforeEach
    void setUp() {
        Organization organization = em.persist(Organization.builder()
                .name("Pack Network").code("ORG-PK").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        hospital = em.persist(Hospital.builder()
                .name("Pack Hospital").code("HPK1").city("Ouagadougou").country("Burkina Faso").address("1 Main St")
                .phoneNumber("+22655500001").email("hpk1@hospital.test").organization(organization).build());
        pharmacist = em.persist(User.builder()
                .username("pharmacist-pk").passwordHash("hashed-password").email("pharmacist@pack.test")
                .firstName("Pharma").lastName("Cist").phoneNumber("+22677000001").isActive(true).build());
        dispensary = em.persist(Pharmacy.builder()
                .hospital(hospital).name("Dispensary").pharmacyType(PharmacyType.HOSPITAL_DISPENSARY).build());
        converted = item("Paracétamol 500 mg");
        convertedLot = lot(converted, "LOT-PK-1");
        neverConverted = item("Amoxicilline 500 mg");
        otherLot = lot(neverConverted, "LOT-PK-2");

        // Before the conversion, in blisters: a fill of 3 and 1 given back; a sale of 2.
        StockTransaction fill = movement(converted, convertedLot, StockTransactionType.DISPENSE, "3", fillBefore);
        StockTransaction back = movement(converted, convertedLot, StockTransactionType.RETURN, "1", fillBefore);
        StockTransaction sale = movement(converted, convertedLot, StockTransactionType.SALE, "2", null);
        // The same movements on an item never converted.
        StockTransaction otherFill = movement(neverConverted, otherLot, StockTransactionType.DISPENSE, "3", null);
        // And 2 blisters moved to the ward store, which keeps the same product.
        Pharmacy wardStore = em.persist(Pharmacy.builder()
                .hospital(hospital).name("Ward store").pharmacyType(PharmacyType.HOSPITAL_DISPENSARY).build());
        InventoryItem atTheWard = em.persist(InventoryItem.builder().pharmacy(wardStore)
                .medicationCatalogItem(converted.getMedicationCatalogItem()).quantityOnHand(new BigDecimal("100"))
                .unit("comprimé").unitsPerPack(10).build());
        StockTransaction transfer = movement(converted, convertedLot, StockTransactionType.TRANSFER, "2",
                wardStore.getId());
        em.flush();
        transferId = transfer.getId();
        StockTransaction receipt = StockTransaction.builder().inventoryItem(atTheWard)
                .transactionType(StockTransactionType.RECEIPT).quantity(new BigDecimal("2")).reason("test")
                .performedByUser(pharmacist).build();
        receipt.setTransferOriginId(transferId);
        em.persist(receipt);
        em.flush();
        LocalDateTime setAt = LocalDateTime.now().minusDays(1);
        for (StockTransaction old : List.of(fill, back, sale, otherFill, transfer)) {
            em.getEntityManager().createQuery("UPDATE StockTransaction t SET t.createdAt = :at WHERE t.id = :id")
                    .setParameter("at", setAt.minusDays(2)).setParameter("id", old.getId()).executeUpdate();
        }
        converted.setUnitsPerPack(10);
        converted.setPackUnit("plaquette");
        converted.setUnit("comprimé");
        converted.setPackSizeSetAt(setAt);
        // Since the conversion, in tablets: 4 more of the first fill come back, and a fill of 5.
        movement(converted, convertedLot, StockTransactionType.RETURN, "4", fillBefore);
        movement(converted, convertedLot, StockTransactionType.DISPENSE, "5", fillAfter);
        // ... and 5 tablets come back from the ward.
        movement(converted, convertedLot, StockTransactionType.RETURN, "5", transferId);
        em.flush();
        em.clear();
    }

    @Test
    @DisplayName("a lot's issues and returns are summed in tablets: 3, 2 and 2 blisters of 10, then 5 tablets")
    void theSumsOfALotAreInTodaysUnit() {
        assertThat(repository.sumQuantityForLot(convertedLot.getId(), ISSUED)).isEqualByComparingTo("75");
        assertThat(repository.sumQuantityForLot(convertedLot.getId(), RETURNED)).isEqualByComparingTo("19");
        assertThat(repository.sumQuantityForItem(converted.getId(), ISSUED)).isEqualByComparingTo("75");
        assertThat(repository.sumQuantityForItem(converted.getId(), RETURNED)).isEqualByComparingTo("19");
    }

    @Test
    @DisplayName("a transfer of 2 blisters, 5 tablets of it returned, still has 15 tablets out")
    void whatATransferStillHasOutIsInTodaysUnit() {
        assertThat(repository.sumQuantityForReference(transferId, RETURNED)).isEqualByComparingTo("5");
        List<StockTransactionRepository.ReturnableTransferRow> rows =
                repository.findReturnablePairedTransfers(converted.getId(), false, null);
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getOutstandingQuantity()).isEqualByComparingTo("15");
    }

    @Test
    @DisplayName("the returns of one fill are summed in tablets: 1 blister of 10 and 4 tablets are 14")
    void theReturnsOfAFillAreInTodaysUnit() {
        assertThat(repository.sumQuantityForReference(fillBefore, RETURNED)).isEqualByComparingTo("14");
        assertThat(repository.sumQuantityForReferenceAndLot(fillBefore, convertedLot.getId(), RETURNED))
                .isEqualByComparingTo("14");
        assertThat(repository.sumQuantityForReferenceAndItem(fillBefore, converted.getId(), RETURNED))
                .isEqualByComparingTo("14");
        List<Object[]> rows = repository.sumQuantityByReferences(List.of(fillBefore, fillAfter), RETURNED);
        assertThat(rows).hasSize(1);
        assertThat((BigDecimal) rows.get(0)[1]).isEqualByComparingTo("14");
    }

    @Test
    @DisplayName("an item never converted is summed as recorded, however old the movement")
    void anItemNeverConvertedIsSummedAsRecorded() {
        assertThat(repository.sumQuantityForLot(otherLot.getId(), ISSUED)).isEqualByComparingTo("3");
        assertThat(repository.sumQuantityForItem(neverConverted.getId(), ISSUED)).isEqualByComparingTo("3");
        assertThat(repository.sumUnreferencedQuantityForLot(otherLot.getId(), ISSUED)).isEqualByComparingTo("3");
        assertThat(repository.sumUnreferencedQuantityForItem(neverConverted.getId(), ISSUED))
                .isEqualByComparingTo("3");
    }

    @Test
    @DisplayName("the unreferenced movements of a converted lot are in tablets too: a sale of 2 blisters is 20")
    void theUnreferencedSumsAreInTodaysUnit() {
        assertThat(repository.sumUnreferencedQuantityForLot(convertedLot.getId(), ISSUED)).isEqualByComparingTo("20");
        assertThat(repository.sumUnreferencedQuantityForItem(converted.getId(), ISSUED)).isEqualByComparingTo("20");
    }

    private InventoryItem item(String name) {
        MedicationCatalogItem product = em.persist(MedicationCatalogItem.builder()
                .nameFr(name).genericName(name).build());
        return em.persist(InventoryItem.builder().pharmacy(dispensary).medicationCatalogItem(product)
                .quantityOnHand(new BigDecimal("100")).unit("plaquette").build());
    }

    private StockLot lot(InventoryItem item, String number) {
        return em.persist(StockLot.builder().inventoryItem(item).lotNumber(number)
                .expiryDate(LocalDate.now().plusYears(1)).initialQuantity(new BigDecimal("100"))
                .remainingQuantity(new BigDecimal("100")).receivedDate(LocalDate.now().minusDays(10)).build());
    }

    private StockTransaction movement(InventoryItem item, StockLot lot, StockTransactionType type, String quantity,
                                      UUID reference) {
        return em.persist(StockTransaction.builder().inventoryItem(item).stockLot(lot).transactionType(type)
                .quantity(new BigDecimal(quantity)).referenceId(reference).reason("test")
                .performedByUser(pharmacist).build());
    }
}
