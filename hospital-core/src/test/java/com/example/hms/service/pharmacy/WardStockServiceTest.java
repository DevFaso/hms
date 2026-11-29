package com.example.hms.service.pharmacy;

import com.example.hms.enums.PharmacyFulfillmentMode;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.WardStockDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageImpl;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D2681 (r65 to r82): a nurse of the hospital reads its ward store and records what the ward takes off it, shortest
 * dated lots first; nobody else, and never another hospital's store or a controlled medicine.
 */
@ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
class WardStockServiceTest {

    private final PharmacyRepository pharmacies = mock(PharmacyRepository.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final StockLotRepository lots = mock(StockLotRepository.class);
    private final StockTransactionRepository movements = mock(StockTransactionRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final WardStockService service = new WardStockService(pharmacies, items, lots, movements, users, roles,
            mock(AuditEventLogService.class), mock(FefoLotPolicy.class));

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID nurseId = UUID.randomUUID();
    private Pharmacy ward;
    private Pharmacy mainPharmacy;
    private InventoryItem zinc;

    @BeforeEach
    void setUp() {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        ward = store("Réserve du service de médecine", PharmacyFulfillmentMode.INPATIENT_DISPENSARY, hospital);
        mainPharmacy = store("Pharmacie principale", PharmacyFulfillmentMode.OUTPATIENT_HOSPITAL, hospital);
        MedicationCatalogItem medicine = MedicationCatalogItem.builder().build();
        medicine.setId(UUID.randomUUID());
        medicine.setNameFr("Zinc 20 mg");
        zinc = InventoryItem.builder().pharmacy(ward).medicationCatalogItem(medicine).unit("comprimé")
                .quantityOnHand(new BigDecimal("30")).build();
        zinc.setId(UUID.randomUUID());
        lenient().when(roles.requireActiveHospitalId()).thenReturn(hospitalId);
        lenient().when(roles.getCurrentUserId()).thenReturn(nurseId);
        lenient().when(roles.isNurse(nurseId, hospitalId)).thenReturn(true);
        lenient().when(pharmacies.findByHospitalIdAndPharmacyTypeAndActiveTrue(hospitalId,
                PharmacyType.HOSPITAL_DISPENSARY)).thenReturn(List.of(mainPharmacy, ward));
        lenient().when(pharmacies.findByIdAndHospital_Id(ward.getId(), hospitalId)).thenReturn(Optional.of(ward));
        lenient().when(pharmacies.findByIdAndHospital_Id(mainPharmacy.getId(), hospitalId))
                .thenReturn(Optional.of(mainPharmacy));
        lenient().when(items.findById(zinc.getId())).thenReturn(Optional.of(zinc));
        lenient().when(items.findByPharmacyIdAndActiveTrue(eq(ward.getId()), any()))
                .thenReturn(new PageImpl<>(List.of(zinc)));
        User nurse = new User();
        nurse.setId(nurseId);
        lenient().when(users.findById(nurseId)).thenReturn(Optional.of(nurse));
        lenient().when(items.decrementOnHand(eq(zinc.getId()), any(), any())).thenReturn(1);
        lenient().when(lots.decrementRemaining(any(), any(), any())).thenReturn(1);
    }

    private static Pharmacy store(String name, PharmacyFulfillmentMode mode, Hospital hospital) {
        Pharmacy store = Pharmacy.builder().name(name).hospital(hospital).fulfillmentMode(mode)
                .pharmacyType(PharmacyType.HOSPITAL_DISPENSARY).build();
        store.setId(UUID.randomUUID());
        return store;
    }

    private StockLot lot(String number, LocalDate expiry, String remaining) {
        StockLot lot = StockLot.builder().inventoryItem(zinc).lotNumber(number).expiryDate(expiry)
                .remainingQuantity(new BigDecimal(remaining)).build();
        lot.setId(UUID.randomUUID());
        return lot;
    }

    @Test
    @DisplayName("a nurse lists the ward stores of her hospital (not the main pharmacy) and reads the shelf")
    void aNurseReadsTheWardStore() {
        assertThat(service.stores()).extracting(WardStockDTO.WardStore::name)
                .containsExactly("Réserve du service de médecine");
        assertThat(service.items(ward.getId())).singleElement().satisfies(item -> {
            assertThat(item.medicationName()).contains("Zinc");
            assertThat(item.quantityOnHand()).isEqualByComparingTo("30");
        });
        assertThatThrownBy(() -> service.items(mainPharmacy.getId())).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.items(UUID.randomUUID())).as("another hospital's store")
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("somebody who is not a nurse at this hospital is refused")
    void onlyANurseOfTheHospital() {
        when(roles.isNurse(nurseId, hospitalId)).thenReturn(false);
        assertThatThrownBy(service::stores).isInstanceOf(ClientSafeAccessDeniedException.class);
        WardStockDTO.WardDrawRequest draw = new WardStockDTO.WardDrawRequest(zinc.getId(), BigDecimal.ONE, "tour du matin");
        assertThatThrownBy(() -> service.draw(ward.getId(), draw)).isInstanceOf(ClientSafeAccessDeniedException.class);
        verify(movements, never()).save(any());
    }

    @Test
    @DisplayName("a draw of 12 takes the 10 of the shortest-dated lot, then 2 of the next, as stock that left for care")
    void aDrawLeavesShortestDatedFirst() {
        StockLot soon = lot("Z-SOON", LocalDate.now().plusMonths(2), "10");
        StockLot later = lot("Z-LATER", LocalDate.now().plusMonths(9), "20");
        when(lots.existsByInventoryItemId(zinc.getId())).thenReturn(true);
        when(lots.findAvailableLotsByFEFO(zinc.getId())).thenReturn(List.of(soon, later));

        WardStockDTO.WardDrawResult result = service.draw(ward.getId(),
                new WardStockDTO.WardDrawRequest(zinc.getId(), new BigDecimal("12"), " tour du matin, lit 4 "));

        assertThat(result.lots()).extracting(WardStockDTO.WardDrawnLot::lotNumber).containsExactly("Z-SOON", "Z-LATER");
        assertThat(result.lots()).extracting(WardStockDTO.WardDrawnLot::quantity)
                .usingElementComparator(BigDecimal::compareTo).containsExactly(BigDecimal.TEN, new BigDecimal("2"));
        ArgumentCaptor<StockTransaction> saved = ArgumentCaptor.forClass(StockTransaction.class);
        verify(movements, times(2)).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(tx -> {
            assertThat(tx.getTransactionType()).isEqualTo(StockTransactionType.WARD_DRAW);
            assertThat(tx.getReason()).isEqualTo("Ward draw: tour du matin, lit 4");
            assertThat(tx.getPerformedByUser().getId()).isEqualTo(nurseId);
        });
        verify(items).decrementOnHand(eq(zinc.getId()), eq(new BigDecimal("12")), any());
    }

    @Test
    @DisplayName("more than the usable lots hold, a controlled medicine, or an item of another store is refused")
    void refusals() {
        when(lots.existsByInventoryItemId(zinc.getId())).thenReturn(true);
        when(lots.findAvailableLotsByFEFO(zinc.getId()))
                .thenReturn(List.of(lot("Z-SOON", LocalDate.now().plusMonths(2), "5")));
        WardStockDTO.WardDrawRequest tooMany = new WardStockDTO.WardDrawRequest(zinc.getId(), BigDecimal.TEN, "tour");
        assertThatThrownBy(() -> service.draw(ward.getId(), tooMany))
                .extracting("messageKey").isEqualTo("wardStock.draw.notEnough");

        zinc.getMedicationCatalogItem().setControlled(true);
        WardStockDTO.WardDrawRequest controlled = new WardStockDTO.WardDrawRequest(zinc.getId(), BigDecimal.ONE, "tour");
        assertThatThrownBy(() -> service.draw(ward.getId(), controlled))
                .extracting("messageKey").isEqualTo("wardStock.draw.controlled");

        WardStockDTO.WardDrawRequest elsewhere = new WardStockDTO.WardDrawRequest(zinc.getId(), BigDecimal.ONE, "tour");
        assertThatThrownBy(() -> service.draw(mainPharmacy.getId(), elsewhere))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
