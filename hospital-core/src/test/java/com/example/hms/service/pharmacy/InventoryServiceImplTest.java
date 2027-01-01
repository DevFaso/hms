package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.InventoryItemMapper;
import com.example.hms.mapper.pharmacy.StockLotMapper;
import com.example.hms.mapper.pharmacy.StockTransactionMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.pharmacy.InventoryItemRequestDTO;
import com.example.hms.payload.dto.pharmacy.InventoryItemResponseDTO;
import com.example.hms.payload.dto.pharmacy.StockLotRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockLotResponseDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.example.hms.testsupport.RandomIds.withoutRandomIds;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import org.mockito.Spy;
import org.springframework.context.MessageSource;
import com.example.hms.i18n.TestMessageSources;

@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
class InventoryServiceImplTest {

    @Mock private InventoryItemRepository inventoryItemRepository;
    @Mock private StockLotRepository stockLotRepository;
    @Mock private StockTransactionRepository stockTransactionRepository;
    /** Review of #1777: whether a preparation taken from the item still waits. */
    @Mock private com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;
    @Mock private PharmacyRepository pharmacyRepository;
    @Mock private MedicationCatalogItemRepository medicationCatalogItemRepository;
    @Mock private UserRepository userRepository;
    @Mock private InventoryItemMapper inventoryItemMapper;
    @Mock private StockLotMapper stockLotMapper;
    @Mock private StockTransactionMapper stockTransactionMapper;
    @Mock private RoleValidator roleValidator;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private LowStockAlertDelivery lowStockAlertDelivery;
    @Spy private MessageSource messageSource = TestMessageSources.bundles();

    /** QA D655: the controlled-stock witness rule. */
    @Mock private ControlledStockWitness controlledStockWitness;
    /** Review of #1239: the price history every price change is kept in. */
    @Mock private PharmacyPriceHistory priceHistory;
    /** The server's clock; real time unless a test pins it. */
    @Mock private java.time.Clock clock;

    @InjectMocks
    private InventoryServiceImpl service;

    private final UUID pharmacyId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID medicationId = UUID.randomUUID();
    private final UUID inventoryItemId = UUID.randomUUID();
    private final UUID stockLotId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private Hospital hospital;
    private Pharmacy pharmacy;
    private MedicationCatalogItem medication;
    private InventoryItem inventoryItem;
    private User user;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().when(stockLotRepository.sumRemainingForItem(any(UUID.class)))
            .thenAnswer(call -> inventoryItem.getQuantityOnHand());
        org.mockito.Mockito.lenient().when(pharmacyRepository.findLockedByIdAndHospitalId(any(), any()))
            .thenAnswer(call -> Optional.of(pharmacy));
        org.mockito.Mockito.lenient().when(clock.instant()).thenAnswer(i -> java.time.Instant.now());
        org.mockito.Mockito.lenient().when(clock.getZone()).thenReturn(java.time.ZoneOffset.UTC);
        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");

        pharmacy = Pharmacy.builder()
                .pharmacyType(com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY)
                .hospital(hospital)
                .name("Main Pharmacy")
                .build();
        pharmacy.setId(pharmacyId);

        medication = new MedicationCatalogItem();
        medication.setId(medicationId);
        medication.setNameFr("Paracétamol");

        inventoryItem = InventoryItem.builder()
                .pharmacy(pharmacy)
                .medicationCatalogItem(medication)
                .quantityOnHand(new BigDecimal("100.00"))
                .reorderThreshold(new BigDecimal("10.00"))
                .reorderQuantity(new BigDecimal("50.00"))
                .unit("tablets")
                .active(true)
                .build();
        inventoryItem.setId(inventoryItemId);

        user = new User();
        user.setId(userId);
        user.setUsername("pharmacist1");
    }

    private InventoryItemRequestDTO buildItemRequest() {
        return InventoryItemRequestDTO.builder()
                .pharmacyId(pharmacyId)
                .medicationCatalogItemId(medicationId)
                .quantityOnHand(new BigDecimal("100.00"))
                .reorderThreshold(new BigDecimal("10.00"))
                .reorderQuantity(new BigDecimal("50.00"))
                .unit("tablets")
                .build();
    }

    private InventoryItemResponseDTO buildItemResponse() {
        return InventoryItemResponseDTO.builder()
                .id(inventoryItemId)
                .pharmacyId(pharmacyId)
                .medicationCatalogItemId(medicationId)
                .medicationName("Paracétamol")
                .quantityOnHand(new BigDecimal("100.00"))
                .reorderThreshold(new BigDecimal("10.00"))
                .reorderQuantity(new BigDecimal("50.00"))
                .unit("tablets")
                .active(true)
                .build();
    }

    private void stubHospitalScope() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
    }

    private void stubHospitalScopeNull() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);
    }

    // ── createInventoryItem ──────────────────────────────────────────────

    @Nested
    @DisplayName("createInventoryItem")
    class CreateInventoryItem {

        @Test
        @DisplayName("creates item successfully")
        void success() {
            InventoryItemRequestDTO dto = buildItemRequest();
            dto.setQuantityOnHand(null);
            InventoryItemResponseDTO responseDTO = buildItemResponse();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.of(medication));
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, medicationId))
                    .thenReturn(Optional.empty());
            when(inventoryItemRepository.findByPharmacyIdAndActiveTrue(eq(pharmacyId), any()))
                    .thenReturn(org.springframework.data.domain.Page.empty());
            when(inventoryItemMapper.toEntity(dto, pharmacy, medication)).thenReturn(inventoryItem);
            when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            InventoryItemResponseDTO result = service.createInventoryItem(dto);

            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(inventoryItemId);
            assertThat(result.getPharmacyId()).isEqualTo(pharmacyId);
            verify(inventoryItemRepository).save(inventoryItem);
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(BigDecimal.ZERO);
        }

        @Test
        @DisplayName("QA D208: an opening quantity is refused; stock enters through a goods receipt")
        void openingQuantityRefused() {
            InventoryItemRequestDTO dto = buildItemRequest();
            dto.setQuantityOnHand(new BigDecimal("999"));

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.of(medication));
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, medicationId))
                    .thenReturn(Optional.empty());
            when(inventoryItemRepository.findByPharmacyIdAndActiveTrue(eq(pharmacyId), any()))
                    .thenReturn(org.springframework.data.domain.Page.empty());

            assertThatThrownBy(() -> service.createInventoryItem(dto)).isInstanceOf(BusinessException.class);
            verify(inventoryItemRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D208: a catalogue row that names no molecule has no twin to look for")
        void unnamedMoleculeSkipsTwinScan() {
            InventoryItemRequestDTO dto = buildItemRequest();
            dto.setQuantityOnHand(null);
            medication.setNameFr(" ");
            medication.setGenericName(null);

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.of(medication));
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, medicationId))
                    .thenReturn(Optional.empty());
            when(inventoryItemMapper.toEntity(dto, pharmacy, medication)).thenReturn(inventoryItem);
            when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(buildItemResponse());

            service.createInventoryItem(dto);

            verify(inventoryItemRepository, never()).findByPharmacyIdAndActiveTrue(any(), any());
            verify(inventoryItemRepository).save(inventoryItem);
        }

        @Test
        @DisplayName("QA D208: the same drug under another catalogue row is a duplicate")
        void sameDrugUnderAnotherCatalogueRowRefused() {
            InventoryItemRequestDTO dto = buildItemRequest();
            dto.setQuantityOnHand(null);
            MedicationCatalogItem twin = new MedicationCatalogItem();
            twin.setId(UUID.randomUUID());
            twin.setNameFr("PARACETAMOL ");
            dto.setMedicationCatalogItemId(twin.getId());

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(medicationCatalogItemRepository.findById(twin.getId())).thenReturn(Optional.of(twin));
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, twin.getId()))
                    .thenReturn(Optional.empty());
            when(inventoryItemRepository.findByPharmacyIdAndActiveTrue(eq(pharmacyId), any()))
                    .thenReturn(new org.springframework.data.domain.PageImpl<>(List.of(inventoryItem)));

            assertThatThrownBy(() -> service.createInventoryItem(dto))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("already exists");
            verify(inventoryItemRepository, never()).save(any());
        }

        @Test
        @DisplayName("throws BusinessException when duplicate exists")
        void duplicateThrows() {
            InventoryItemRequestDTO dto = buildItemRequest();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.of(medication));
            when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, medicationId))
                    .thenReturn(Optional.of(inventoryItem));

            assertThatThrownBy(() -> service.createInventoryItem(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("already exists");
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when pharmacy not found")
        void pharmacyNotFound() {
            InventoryItemRequestDTO dto = buildItemRequest();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createInventoryItem(dto))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.notFound");
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when medication not found")
        void medicationNotFound() {
            InventoryItemRequestDTO dto = buildItemRequest();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.createInventoryItem(dto))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "medicationCatalogItem.notFound");
        }
    }

    // ── getInventoryItem ─────────────────────────────────────────────────

    @Nested
    @DisplayName("getInventoryItem")
    class GetInventoryItem {

        @Test
        @DisplayName("returns item when found")
        void success() {
            InventoryItemResponseDTO responseDTO = buildItemResponse();

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            InventoryItemResponseDTO result = service.getInventoryItem(inventoryItemId);

            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(inventoryItemId);
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when not found")
        void notFound() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getInventoryItem(inventoryItemId))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "inventoryItem.notFound");
        }
    }

    // ── listByPharmacy ───────────────────────────────────────────────────

    @Nested
    @DisplayName("listByPharmacy")
    class ListByPharmacy {

        @Test
        void cursorReadsTheFirstRemainingItemsAtTheSamePharmacyInIdOrder() {
            UUID afterId = UUID.randomUUID();
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            var firstRemaining = PageRequest.of(0, 200, org.springframework.data.domain.Sort.by("id"));
            when(inventoryItemRepository.findByPharmacyIdAndActiveTrueAndIdGreaterThan(pharmacyId, afterId, firstRemaining))
                    .thenReturn(new PageImpl<>(List.of(inventoryItem)));
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(buildItemResponse());

            var expired = org.mockito.Mockito.mock(StockLotRepository.UnavailableQuantity.class);
            when(expired.getItemId()).thenReturn(inventoryItemId);
            when(expired.getQuantity()).thenReturn(java.math.BigDecimal.ONE);
            when(stockLotRepository.expiredForItems(List.of(inventoryItemId))).thenReturn(List.of(expired));
            var page = service.listByPharmacy(pharmacyId, PageRequest.of(1, 200), afterId);
            var row = page.getContent().getFirst();
            assertThat(row.getSellableQuantity()).isEqualByComparingTo(row.getQuantityOnHand().subtract(java.math.BigDecimal.ONE));

            assertThat(page.getContent()).extracting(InventoryItemResponseDTO::getId).containsExactly(inventoryItemId);
        }

        @Test
        @DisplayName("returns page of items")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            InventoryItemResponseDTO responseDTO = buildItemResponse();
            Page<InventoryItem> entityPage = new PageImpl<>(List.of(inventoryItem));

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(inventoryItemRepository.findByPharmacyIdAndActiveTrue(pharmacyId, pageable))
                    .thenReturn(entityPage);
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            Page<InventoryItemResponseDTO> result = service.listByPharmacy(pharmacyId, pageable, null);

            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).getId()).isEqualTo(inventoryItemId);
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when pharmacy not found")
        void pharmacyNotFound() {
            Pageable pageable = PageRequest.of(0, 20);

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.listByPharmacy(pharmacyId, pageable, null))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.notFound");
        }
    }

    // ── listByHospital ───────────────────────────────────────────────────

    @Nested
    @DisplayName("listByHospital")
    class ListByHospital {

        @Test
        @DisplayName("returns items filtered by hospital when hospitalId present")
        void withHospitalId() {
            Pageable pageable = PageRequest.of(0, 20);
            InventoryItemResponseDTO responseDTO = buildItemResponse();
            Page<InventoryItem> entityPage = new PageImpl<>(List.of(inventoryItem));

            stubHospitalScope();
            when(inventoryItemRepository.findByPharmacyHospitalIdAndPharmacyPharmacyTypeAndActiveTrue(hospitalId, com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY, pageable))
                    .thenReturn(entityPage);
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            Page<InventoryItemResponseDTO> result = service.listByHospital(pageable);

            assertThat(result.getContent()).hasSize(1);
            verify(inventoryItemRepository).findByPharmacyHospitalIdAndPharmacyPharmacyTypeAndActiveTrue(hospitalId, com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY, pageable);
            verify(inventoryItemRepository, never()).findAll(pageable);
        }

        @Test
        @DisplayName("returns all items when hospitalId is null")
        void withoutHospitalId() {
            Pageable pageable = PageRequest.of(0, 20);
            InventoryItemResponseDTO responseDTO = buildItemResponse();
            Page<InventoryItem> entityPage = new PageImpl<>(List.of(inventoryItem));

            stubHospitalScopeNull();
            when(inventoryItemRepository.findAll(pageable)).thenReturn(entityPage);
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            Page<InventoryItemResponseDTO> result = service.listByHospital(pageable);

            assertThat(result.getContent()).hasSize(1);
            verify(inventoryItemRepository).findAll(pageable);
            verify(inventoryItemRepository, never()).findByPharmacyHospitalIdAndPharmacyPharmacyTypeAndActiveTrue(any(), any(), any());
        }
    }

    // ── updateInventoryItem ──────────────────────────────────────────────

    @Nested
    @DisplayName("updateInventoryItem")
    class UpdateInventoryItem {

        @Test
        @DisplayName("updates item successfully")
        void success() {
            InventoryItemRequestDTO dto = buildItemRequest();
            InventoryItemResponseDTO responseDTO = buildItemResponse();

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            InventoryItemResponseDTO result = service.updateInventoryItem(inventoryItemId, dto);

            assertThat(result).isNotNull();
            verify(inventoryItemMapper).updateEntity(inventoryItem, dto);
            verify(inventoryItemRepository).save(inventoryItem);
        }

        @Test
        @DisplayName("QA D208: an edit cannot move the quantity on hand; that is a ledgered stock transaction")
        void quantityChangeIsRefused() {
            InventoryItemRequestDTO dto = buildItemRequest();
            dto.setQuantityOnHand(new BigDecimal("42.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, dto))
                    .isInstanceOf(BusinessException.class);
            verify(inventoryItemRepository, never()).save(any());
            verify(inventoryItemRepository, never()).setOnHand(any(), any(), any());

            when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
            dto.setQuantityOnHand(null);
            service.updateInventoryItem(inventoryItemId, dto);
            verify(inventoryItemRepository).save(inventoryItem);
        }
    }

    // ── deactivateInventoryItem ──────────────────────────────────────────

    @Nested
    @DisplayName("deactivateInventoryItem")
    class DeactivateInventoryItem {

        @Test
        @DisplayName("sets active=false and saves")
        void success() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);

            inventoryItem.setQuantityOnHand(BigDecimal.ZERO);

            service.deactivateInventoryItem(inventoryItemId, null);

            assertThat(inventoryItem.isActive()).isFalse();
            verify(inventoryItemRepository).save(inventoryItem);
        }

        @Test
        @DisplayName("QA D4197: an item that still holds stock is refused without a reason, on the field « reason »")
        void withStockAndNoReasonIsRefused() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            inventoryItem.setQuantityOnHand(new BigDecimal("40"));

            assertThatThrownBy(() -> service.deactivateInventoryItem(inventoryItemId, "  "))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("field", "reason")
                .hasFieldOrPropertyWithValue("messageKey", "inventoryItem.deactivate.reasonRequired");
            assertThat(inventoryItem.isActive()).isTrue();
            verify(inventoryItemRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D4197: with its reason, the item is deactivated and the audit trail keeps the reason")
        void withStockAndAReasonIsDeactivatedAndAudited() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
            inventoryItem.setQuantityOnHand(new BigDecimal("40"));

            service.deactivateInventoryItem(inventoryItemId, "Article retiré de la vente");

            assertThat(inventoryItem.isActive()).isFalse();
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(row.capture());
            assertThat(row.getValue().getEventDescription()).contains("40", "Article retiré de la vente");
        }
    }

    // ── receiveStock ─────────────────────────────────────────────────────

    @Nested
    @DisplayName("receiveStock")
    class ReceiveStock {

        private StockLotRequestDTO buildLotRequest() {
            return StockLotRequestDTO.builder()
                    .inventoryItemId(inventoryItemId)
                    .lotNumber("LOT-001")
                    .expiryDate(LocalDate.now().plusYears(1))
                    .initialQuantity(new BigDecimal("50.00"))
                    .remainingQuantity(new BigDecimal("50.00"))
                    .supplier("PharmaCo")
                    .unitCost(new BigDecimal("2.50"))
                    .receivedDate(LocalDate.now())
                    .receivedBy(userId)
                    .notes("First lot")
                    .build();
        }

        private StockLot buildStockLot() {
            StockLot lot = StockLot.builder()
                    .inventoryItem(inventoryItem)
                    .lotNumber("LOT-001")
                    .expiryDate(LocalDate.now().plusYears(1))
                    .initialQuantity(new BigDecimal("50.00"))
                    .remainingQuantity(new BigDecimal("50.00"))
                    .supplier("PharmaCo")
                    .unitCost(new BigDecimal("2.50"))
                    .receivedDate(LocalDate.now())
                    .receivedByUser(user)
                    .notes("First lot")
                    .build();
            lot.setId(stockLotId);
            return lot;
        }

        private void makeItemControlled() {
            com.example.hms.model.medication.MedicationCatalogItem morphine =
                    new com.example.hms.model.medication.MedicationCatalogItem();
            morphine.setId(UUID.randomUUID());
            morphine.setControlled(true);
            inventoryItem.setMedicationCatalogItem(morphine);
        }

        /**
         * QA D655, the exact replay: POST /pharmacy/inventory/lots for
         * morphine, 10 units, as PHARMACIST_A with no witness: 201 and
         * witnessed_by NULL. Nothing is written now.
         */
        @Test
        @DisplayName("D655: a controlled lot is not received without a witness")
        void d655_controlledReceiptNeedsAWitness() {
            makeItemControlled();
            StockLotRequestDTO dto = buildLotRequest();
            dto.setInitialQuantity(new BigDecimal("10"));
            dto.setRemainingQuantity(null);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(controlledStockWitness.resolve(null, inventoryItem, user))
                    .thenThrow(new BusinessException("stockTransaction.witness.required"));

            assertThatThrownBy(() -> service.receiveStock(dto)).isInstanceOf(BusinessException.class);

            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D655: a witnessed controlled receipt records its witness on the RECEIPT movement")
        void d655_witnessedControlledReceiptIsRecorded() {
            makeItemControlled();
            UUID witnessId = UUID.randomUUID();
            User witness = new User();
            witness.setId(witnessId);
            StockLotRequestDTO dto = buildLotRequest();
            dto.setWitnessedBy(witnessId);
            StockLot lot = buildStockLot();
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(controlledStockWitness.resolve(witnessId, inventoryItem, user)).thenReturn(witness);
            when(stockLotMapper.toEntity(dto, inventoryItem, user)).thenReturn(lot);
            when(stockLotRepository.saveAndFlush(lot)).thenReturn(lot);

            service.receiveStock(dto);

            org.mockito.ArgumentCaptor<StockTransaction> tx = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);
            verify(stockTransactionRepository).save(tx.capture());
            assertThat(tx.getValue().getWitnessedByUser()).isSameAs(witness);
        }

        @Test
        @DisplayName("saves lot, updates quantity on hand, records transaction, logs audit")
        void success() {
            StockLotRequestDTO dto = buildLotRequest();
            StockLot lot = buildStockLot();
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder()
                    .id(stockLotId)
                    .inventoryItemId(inventoryItemId)
                    .lotNumber("LOT-001")
                    .remainingQuantity(new BigDecimal("50.00"))
                    .build();

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotMapper.toEntity(dto, inventoryItem, user)).thenReturn(lot);
            when(stockLotRepository.saveAndFlush(lot)).thenReturn(lot);
            when(inventoryItemRepository.incrementOnHand(eq(inventoryItemId), any(), any()))
                    .thenAnswer(inv -> {
                        inventoryItem.setQuantityOnHand(inventoryItem.getQuantityOnHand().add(inv.getArgument(1)));
                        return 1;
                    });
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockTransactionRepository.save(any(StockTransaction.class)))
                    .thenAnswer(inv -> {
                        StockTransaction tx = inv.getArgument(0);
                        tx.setId(UUID.randomUUID());
                        return tx;
                    });
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            StockLotResponseDTO result = service.receiveStock(dto);

            // 1. Lot is saved
            verify(stockLotRepository).saveAndFlush(lot);

            // 2. Item quantity on hand is increased by lot's remaining quantity
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("150.00"));

            // 3. ...atomically (#825 round 5), never by saving a stale copy
            verify(inventoryItemRepository).incrementOnHand(eq(inventoryItemId),
                    eq(new BigDecimal("50.00")), any());
            verify(inventoryItemRepository, never()).save(inventoryItem);

            // 4. RECEIPT stock transaction is recorded
            ArgumentCaptor<StockTransaction> txCaptor = ArgumentCaptor.forClass(StockTransaction.class);
            verify(stockTransactionRepository).save(txCaptor.capture());
            StockTransaction savedTx = txCaptor.getValue();
            assertThat(savedTx.getTransactionType()).isEqualTo(StockTransactionType.RECEIPT);
            assertThat(savedTx.getQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            assertThat(savedTx.getInventoryItem()).isEqualTo(inventoryItem);
            assertThat(savedTx.getStockLot()).isEqualTo(lot);

            // 5. Audit event is logged
            verify(auditEventLogService).logEvent(any(AuditEventRequestDTO.class));

            // Response is correct
            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(stockLotId);
        }

        @Test
        @DisplayName("resolves current user when receivedBy is null")
        void resolvesCurrentUser() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setReceivedBy(null);
            StockLot lot = buildStockLot();
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder()
                    .id(stockLotId)
                    .build();

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotMapper.toEntity(dto, inventoryItem, user)).thenReturn(lot);
            when(stockLotRepository.saveAndFlush(lot)).thenReturn(lot);
            when(stockTransactionRepository.save(any(StockTransaction.class)))
                    .thenAnswer(inv -> {
                        StockTransaction tx = inv.getArgument(0);
                        tx.setId(UUID.randomUUID());
                        return tx;
                    });
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            StockLotResponseDTO result = service.receiveStock(dto);

            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("D108: an expired lot is refused at goods receipt and nothing is counted")
        void expiredLotIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setExpiryDate(LocalDate.now().minusDays(1));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("QA D733: a receipt of 1e9 units is refused")
        void hugeReceiptIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setInitialQuantity(new BigDecimal("1000000000"));
            dto.setRemainingQuantity(null);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        void anExternalReceiptCannotStrandExistingLotlessStock() {
            StockLotRequestDTO dto = buildLotRequest();
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            inventoryItem.setQuantityOnHand(new BigDecimal("20"));
            when(stockLotRepository.sumRemainingForItem(inventoryItemId)).thenReturn(BigDecimal.ZERO);
            assertThatThrownBy(() -> service.receiveStock(dto))
                .extracting("field", "messageKey").containsExactly("stockLotId", "pharmacy.inventory.lot.balanceUnreconciled");
            verify(inventoryItemRepository).lockById(inventoryItemId);
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("QA D733: the same lot received twice adds to the one row")
        void sameLotTwiceAddsToTheRow() {
            StockLotRequestDTO dto = buildLotRequest();
            StockLot existing = buildStockLot();
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            when(stockLotRepository.findSameLot(inventoryItemId, dto.getLotNumber().trim(), dto.getExpiryDate())).thenReturn(List.of(existing));
            when(stockLotRepository.addReceipt(eq(existing.getId()), eq(dto.getInitialQuantity()), any())).thenReturn(1);
            dto.setSupplier("Second supplier");
            dto.setNotes("Second delivery evidence");
            service.receiveStock(dto);
            var receipt = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);
            verify(stockTransactionRepository).save(receipt.capture());
            assertThat(receipt.getValue().getSupplier()).isEqualTo("Second supplier");
            assertThat(receipt.getValue().getUnitCost()).isEqualByComparingTo("2.50");
            assertThat(receipt.getValue().getReceiptDate()).isEqualTo(dto.getReceivedDate());
            assertThat(receipt.getValue().getReceiptNotes()).isEqualTo("Second delivery evidence");
            assertThat(existing.getSupplier()).isEqualTo("PharmaCo");
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(stockLotRepository).addReceipt(eq(existing.getId()), eq(dto.getInitialQuantity()), any());
            verify(inventoryItemRepository).lockById(inventoryItemId);
            verify(inventoryItemRepository).incrementOnHand(eq(inventoryItemId), eq(dto.getInitialQuantity()), any());
        }

        @Test
        void existingLotWithDifferentCostIsRefusedBeforeAnyWrite() {
            StockLotRequestDTO dto = buildLotRequest(); dto.setUnitCost(new BigDecimal("4.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findSameLot(inventoryItemId, dto.getLotNumber(), dto.getExpiryDate())).thenReturn(List.of(buildStockLot()));
            assertThatThrownBy(() -> service.receiveStock(dto)).hasFieldOrPropertyWithValue("messageKey", "pharmacy.inventory.lot.costMismatch");
            verify(stockLotRepository, never()).addReceipt(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verifyNoInteractions(stockTransactionRepository);
        }

        @Test
        void partialRemainingQuantityOnTopUpIsNeverSilentlyIgnored() {
            StockLotRequestDTO dto = buildLotRequest(); dto.setRemainingQuantity(new BigDecimal("20"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findSameLot(inventoryItemId, dto.getLotNumber(), dto.getExpiryDate())).thenReturn(List.of(buildStockLot()));
            assertThatThrownBy(() -> service.receiveStock(dto)).hasFieldOrPropertyWithValue("messageKey", "pharmacy.inventory.lot.partialTopUp");
            verify(stockLotRepository, never()).addReceipt(any(), any(), any());
            verifyNoInteractions(stockTransactionRepository);
        }

        @Test
        void ambiguousSameLotIsRefusedWithoutAddingStock() {
            StockLotRequestDTO dto = buildLotRequest();
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findSameLot(inventoryItemId, dto.getLotNumber().trim(), dto.getExpiryDate()))
                .thenReturn(List.of(buildStockLot(), buildStockLot()));
            assertThatThrownBy(() -> service.receiveStock(dto))
                .extracting("field", "messageKey").containsExactly("lotNumber", "pharmacy.inventory.lot.duplicate");
            verify(stockLotRepository, never()).addReceipt(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("QA D710: a lot expiring today is refused at goods receipt")
        void lotExpiringTodayIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setExpiryDate(LocalDate.now());
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("QA D341: a negative received quantity is refused with a readable message")
        void negativeQuantityIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setInitialQuantity(new BigDecimal("-5"));
            dto.setRemainingQuantity(null);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("QA D334: a reception date in the future is refused")
        void futureReceptionDateIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setReceivedDate(LocalDate.now().plusDays(3));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("#948 review: at 23:30Z, the reader's today east of UTC (tomorrow on the server) passes the date check")
        void readersTodayEastOfUtcPassesTheDateCheck() {
            com.example.hms.utility.MessageUtil.setMessageSource(
                    com.example.hms.i18n.TestMessageSources.bundles());
            when(clock.instant()).thenReturn(java.time.Instant.parse("2026-10-24T23:30:00Z"));
            StockLotRequestDTO dto = buildLotRequest();
            // 00:30 on the 25th in a UTC+1 hospital: the portal's default.
            dto.setReceivedDate(LocalDate.of(2026, 10, 25));
            // The next check fails on purpose, so reaching it proves the date passed.
            dto.setRemainingQuantity(new BigDecimal("9999.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessage(com.example.hms.utility.MessageUtil.resolve("stockLot.quantity.aboveReceived"));
        }

        @Test
        @DisplayName("#948 review: at 23:30Z, a day after the reader's today is still refused")
        void dayAfterTheGraceIsRefused() {
            com.example.hms.utility.MessageUtil.setMessageSource(
                    com.example.hms.i18n.TestMessageSources.bundles());
            when(clock.instant()).thenReturn(java.time.Instant.parse("2026-10-24T23:30:00Z"));
            StockLotRequestDTO dto = buildLotRequest();
            dto.setReceivedDate(LocalDate.of(2026, 10, 26));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessage(com.example.hms.utility.MessageUtil.resolve("stockLot.receivedDate.future"));
            verify(stockLotRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("QA D405: a lot received holding more than its received quantity is refused")
        void remainingAboveReceivedIsRefused() {
            com.example.hms.utility.MessageUtil.setMessageSource(
                    com.example.hms.i18n.TestMessageSources.bundles());
            StockLotRequestDTO dto = buildLotRequest();
            dto.setRemainingQuantity(new BigDecimal("9999.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .hasMessage(com.example.hms.utility.MessageUtil.resolve("stockLot.quantity.aboveReceived"))
                    // QA D1354 (round 30): on the quantity the lot cannot hold.
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "remainingQuantity");
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("QA D315: the same lot number with another expiry date is refused")
        void sameLotOtherExpiryIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.existsOtherExpiryForLot(inventoryItemId, "LOT-001", dto.getExpiryDate()))
                    .thenReturn(true);

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("D82: a receipt booked in a colleague's name is refused")
        void receiverMustBeTheCaller() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setReceivedBy(UUID.randomUUID());
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).saveAndFlush(any());
        }

        /** QA D779, the exact replay: POST /pharmacy/inventory/lots, qty 2.5 of a tablet item: 201 before. */
        @Test
        @DisplayName("D779: a tablet lot of 2.5 is refused, nothing written")
        void d779_fractionalTabletsAreRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setInitialQuantity(new BigDecimal("2.5"));
            dto.setRemainingQuantity(null);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "stock.quantity.wholeUnitsOnly".equals(((BusinessException) e).getMessageKey()));
            verify(stockLotRepository, never()).saveAndFlush(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("D779: a measured item (ml) may still be received by a fraction")
        void d779_measuredItemKeepsFractions() {
            inventoryItem.setUnit("ml");
            StockLotRequestDTO dto = buildLotRequest();
            dto.setInitialQuantity(new BigDecimal("2.5"));
            dto.setRemainingQuantity(null);
            dto.setUnitCost(new BigDecimal("-10"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            // Gets past the whole-units rule and stops at the cost rule.
            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "stockTransaction.unitCost.min".equals(((BusinessException) e).getMessageKey()));
        }

        /** QA D778, the exact replay: a lot with unitCost -10: 201 before. */
        @Test
        @DisplayName("D778: a negative unit cost is refused, nothing written")
        void d778_negativeUnitCostIsRefused() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setUnitCost(new BigDecimal("-10"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.receiveStock(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> "stockTransaction.unitCost.min".equals(((BusinessException) e).getMessageKey()));
            verify(stockLotRepository, never()).saveAndFlush(any());
        }

        @Test
        @DisplayName("D778: the request DTO itself rejects a negative unit cost (bean validation, 400)")
        void d778_dtoConstraint() {
            StockLotRequestDTO dto = buildLotRequest();
            dto.setUnitCost(new BigDecimal("-10"));
            try (jakarta.validation.ValidatorFactory f = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
                org.assertj.core.api.Assertions.assertThat(f.getValidator().validate(dto))
                        .anyMatch(v -> "unitCost".equals(v.getPropertyPath().toString()));
            }
        }
    }

    // ── getStockLot ──────────────────────────────────────────────────────

    @Nested
    @DisplayName("getStockLot")
    class GetStockLot {

        @Test
        @DisplayName("returns lot when found")
        void success() {
            StockLot lot = StockLot.builder()
                    .inventoryItem(inventoryItem)
                    .lotNumber("LOT-001")
                    .build();
            lot.setId(stockLotId);
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder()
                    .id(stockLotId)
                    .lotNumber("LOT-001")
                    .build();

            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(lot));
            stubHospitalScope();
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            StockLotResponseDTO result = service.getStockLot(stockLotId);

            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(stockLotId);
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when not found")
        void notFound() {
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getStockLot(stockLotId))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockLot.notFound");
        }
    }

    // ── listLotsByInventoryItem ──────────────────────────────────────────

    @Nested
    @DisplayName("listLotsByInventoryItem")
    class ListLotsByInventoryItem {

        @Test
        @DisplayName("returns page of lots")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            StockLot lot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-001").build();
            lot.setId(stockLotId);
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder().id(stockLotId).build();
            Page<StockLot> entityPage = new PageImpl<>(List.of(lot));

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findByInventoryItemId(inventoryItemId, pageable)).thenReturn(entityPage);
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            Page<StockLotResponseDTO> result = service.listLotsByInventoryItem(inventoryItemId, pageable);

            assertThat(result.getContent()).hasSize(1);
        }
    }

    // ── listLotsByPharmacy ───────────────────────────────────────────────

    @Nested
    @DisplayName("listLotsByPharmacy")
    class ListLotsByPharmacy {

        @Test
        @DisplayName("returns page of lots for pharmacy")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            StockLot lot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-001").build();
            lot.setId(stockLotId);
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder().id(stockLotId).build();
            Page<StockLot> entityPage = new PageImpl<>(List.of(lot));

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(stockLotRepository.findByInventoryItemPharmacyId(pharmacyId, pageable)).thenReturn(entityPage);
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            Page<StockLotResponseDTO> result = service.listLotsByPharmacy(pharmacyId, pageable);

            assertThat(result.getContent()).hasSize(1);
        }
    }

    // ── getExpiringSoon ──────────────────────────────────────────────────

    @Nested
    @DisplayName("getExpiringSoon")
    class GetExpiringSoon {

        @Test
        @DisplayName("returns lots expiring within specified days")
        void returnsList() {
            StockLot lot = StockLot.builder()
                    .inventoryItem(inventoryItem)
                    .lotNumber("LOT-EXPIRE")
                    .expiryDate(LocalDate.now().plusDays(15))
                    .build();
            lot.setId(stockLotId);
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder()
                    .id(stockLotId)
                    .lotNumber("LOT-EXPIRE")
                    .build();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(stockLotRepository.findExpiringSoon(eq(pharmacyId), any(LocalDate.class)))
                    .thenReturn(List.of(lot));
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            List<StockLotResponseDTO> result = service.getExpiringSoon(pharmacyId, 30);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getLotNumber()).isEqualTo("LOT-EXPIRE");
        }
    }

    // ── updateStockLot ───────────────────────────────────────────────────

    @Nested
    @DisplayName("updateStockLot")
    class UpdateStockLot {

        @Test
        @DisplayName("updates lot successfully")
        void success() {
            StockLot lot = StockLot.builder()
                    .inventoryItem(inventoryItem)
                    .lotNumber("LOT-001")
                    .build();
            lot.setId(stockLotId);
            StockLotRequestDTO dto = StockLotRequestDTO.builder()
                    .inventoryItemId(inventoryItemId)
                    .lotNumber("LOT-001")
                    .supplier("New supplier")
                    .initialQuantity(new BigDecimal("100.00"))
                    .receivedDate(LocalDate.now())
                    .build();
            StockLotResponseDTO responseDTO = StockLotResponseDTO.builder()
                    .id(stockLotId)
                    .lotNumber("LOT-001")
                    .build();

            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(lot));
            stubHospitalScope();
            when(stockLotRepository.save(lot)).thenReturn(lot);
            when(stockLotMapper.toResponseDTO(lot)).thenReturn(responseDTO);

            StockLotResponseDTO result = service.updateStockLot(stockLotId, dto);

            assertThat(result).isNotNull();
            assertThat(result.getLotNumber()).isEqualTo("LOT-001");
            verify(stockLotMapper).updateEntity(lot, dto);
            verify(stockLotRepository).save(lot);
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D334: the expiry date cannot be changed after receipt")
        void expiryIsImmutable() {
            StockLot lot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-001")
                    .expiryDate(LocalDate.now().plusYears(1)).remainingQuantity(new BigDecimal("50.00")).build();
            lot.setId(stockLotId);
            StockLotRequestDTO dto = StockLotRequestDTO.builder()
                    .inventoryItemId(inventoryItemId).lotNumber("LOT-001")
                    .expiryDate(LocalDate.of(2024, 1, 1)).build();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(lot));
            stubHospitalScope();

            assertThatThrownBy(() -> service.updateStockLot(stockLotId, dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotMapper, never()).updateEntity(any(), any());
            verify(stockLotRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D341: a negative count correction is refused before the database")
        void negativeRemainingIsRefused() {
            StockLot lot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-001")
                    .remainingQuantity(new BigDecimal("50.00")).build();
            lot.setId(stockLotId);
            StockLotRequestDTO dto = StockLotRequestDTO.builder()
                    .inventoryItemId(inventoryItemId).remainingQuantity(new BigDecimal("-3")).build();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(lot));
            stubHospitalScope();

            assertThatThrownBy(() -> service.updateStockLot(stockLotId, dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class);
            verify(stockLotRepository, never()).save(any());
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"9999", "5", "45.00"})
        @DisplayName("QA D405: the lot edit changes no count (9999 above 50 received, morphine down to 5): adjust instead")
        void anyCountChangeIsRefused(String typed) {
            StockLot lot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-001")
                    .initialQuantity(new BigDecimal("50.00")).remainingQuantity(new BigDecimal("19.00")).build();
            lot.setId(stockLotId);
            StockLotRequestDTO dto = StockLotRequestDTO.builder()
                    .inventoryItemId(inventoryItemId).lotNumber("LOT-001")
                    .remainingQuantity(new BigDecimal(typed)).build();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(lot));
            stubHospitalScope();

            assertThatThrownBy(() -> service.updateStockLot(stockLotId, dto))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .matches(e -> e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("adjustment"));
            verify(stockLotRepository, never()).save(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
            assertThat(lot.getRemainingQuantity()).isEqualByComparingTo("19");
        }

        @Test
        @DisplayName("QA D405: a form that echoes the current count back still saves its other fields")
        void theSameCountIsAccepted() {
            StockLot lot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-001")
                    .initialQuantity(new BigDecimal("50.00")).remainingQuantity(new BigDecimal("19.00")).build();
            lot.setId(stockLotId);
            StockLotRequestDTO dto = StockLotRequestDTO.builder()
                    .inventoryItemId(inventoryItemId).lotNumber("LOT-001").supplier("New supplier")
                    .remainingQuantity(new BigDecimal("19")).build();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(lot));
            stubHospitalScope();
            when(stockLotRepository.save(lot)).thenReturn(lot);

            service.updateStockLot(stockLotId, dto);

            verify(stockLotMapper).updateEntity(lot, dto);
            verify(stockTransactionRepository, never()).save(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }
    }

    // ── getItemsBelowReorderThreshold ────────────────────────────────────

    @Nested
    @DisplayName("getItemsBelowReorderThreshold")
    class GetItemsBelowReorderThreshold {

        @Test
        @DisplayName("returns low-stock items for pharmacy")
        void returnsList() {
            InventoryItemResponseDTO responseDTO = buildItemResponse();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(inventoryItemRepository.findBelowReorderThreshold(pharmacyId))
                    .thenReturn(List.of(inventoryItem));
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            List<InventoryItemResponseDTO> result = service.getItemsBelowReorderThreshold(pharmacyId);

            assertThat(result).hasSize(1);
        }
    }

    // ── getItemsBelowReorderThresholdByHospital ──────────────────────────

    @Nested
    @DisplayName("getItemsBelowReorderThresholdByHospital")
    class GetItemsBelowReorderThresholdByHospital {

        @Test
        @DisplayName("returns low-stock items when hospitalId present")
        void withHospitalId() {
            InventoryItemResponseDTO responseDTO = buildItemResponse();

            stubHospitalScope();
            when(inventoryItemRepository.findBelowReorderThresholdByHospital(hospitalId))
                    .thenReturn(List.of(inventoryItem));
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            List<InventoryItemResponseDTO> result = service.getItemsBelowReorderThresholdByHospital();

            assertThat(result).hasSize(1);
        }

        @Test
        @DisplayName("returns empty list when hospitalId is null")
        void withoutHospitalId() {
            stubHospitalScopeNull();

            List<InventoryItemResponseDTO> result = service.getItemsBelowReorderThresholdByHospital();

            assertThat(result).isEmpty();
            verify(inventoryItemRepository, never()).findBelowReorderThresholdByHospital(any());
        }
    }

    // ── triggerReorderAlerts ─────────────────────────────────────────────

    @Nested
    @DisplayName("triggerReorderAlerts")
    class TriggerReorderAlerts {

        @Test
        @DisplayName("sends notifications for low-stock items")
        void sendsNotifications() {
            stubHospitalScope();
            when(inventoryItemRepository.findBelowReorderThresholdByHospital(hospitalId))
                    .thenReturn(List.of(inventoryItem));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            service.triggerReorderAlerts();

            verify(lowStockAlertDelivery).deliver(eq(inventoryItem.getId()));
            verify(auditEventLogService).logEvent(any(AuditEventRequestDTO.class));
        }

        @Test
        @DisplayName("QA D894: a French caller still writes the audit row in English, the shape the portal reads")
        void d894_auditTextIsEnglishWhateverTheCallerLanguage() {
            stubHospitalScope();
            when(inventoryItemRepository.findBelowReorderThresholdByHospital(hospitalId))
                    .thenReturn(List.of(inventoryItem));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            try {
                service.triggerReorderAlerts();
            } finally {
                org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
            }

            org.mockito.ArgumentCaptor<AuditEventRequestDTO> audit =
                    org.mockito.ArgumentCaptor.forClass(AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(audit.capture());
            assertThat(audit.getValue().getEventDescription())
                    .startsWith("Low stock alert: ")
                    .contains(" on hand, reorder threshold ")
                    .doesNotContain("Alerte");
        }

        @Test
        @DisplayName("does nothing when hospitalId is null")
        void noHospitalId() {
            stubHospitalScopeNull();

            service.triggerReorderAlerts();

            verify(inventoryItemRepository, never()).findBelowReorderThresholdByHospital(any());
            verify(lowStockAlertDelivery, never()).deliver(any());
        }

        @Test
        @DisplayName("continues when notification sending fails for an item")
        void handlesNotificationFailure() {
            InventoryItem secondItem = InventoryItem.builder()
                    .pharmacy(pharmacy)
                    .medicationCatalogItem(medication)
                    .quantityOnHand(new BigDecimal("3.00"))
                    .reorderThreshold(new BigDecimal("10.00"))
                    .active(true)
                    .build();
            secondItem.setId(UUID.randomUUID());

            stubHospitalScope();
            when(inventoryItemRepository.findBelowReorderThresholdByHospital(hospitalId))
                    .thenReturn(List.of(inventoryItem, secondItem));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(lowStockAlertDelivery.deliver(any()))
                    .thenThrow(new RuntimeException("Notification service down"))
                    .thenReturn(1);

            service.triggerReorderAlerts();

            // Audit is still logged for both items despite notification failure
            verify(auditEventLogService, times(2)).logEvent(any(AuditEventRequestDTO.class));
            verify(lowStockAlertDelivery, times(2)).deliver(any());
        }
    }

    // ── enforceHospitalScope ─────────────────────────────────────────────

    @Nested
    @DisplayName("enforceHospitalScope")
    class EnforceHospitalScope {

        @Test
        @DisplayName("throws when pharmacy belongs to different hospital")
        void differentHospital() {
            UUID differentHospitalId = UUID.randomUUID();
            when(roleValidator.requireActiveHospitalId()).thenReturn(differentHospitalId);

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));

            assertThatThrownBy(() -> service.getInventoryItem(inventoryItemId))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.notFound");
        }

        @Test
        @DisplayName("allows access when hospitalId is null (superadmin)")
        void superadminAccess() {
            InventoryItemResponseDTO responseDTO = buildItemResponse();

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScopeNull();
            when(inventoryItemMapper.toResponseDTO(inventoryItem)).thenReturn(responseDTO);

            InventoryItemResponseDTO result = service.getInventoryItem(inventoryItemId);

            assertThat(result).isNotNull();
        }
    }

    /* r65-D2674-pack-size */
    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: setPackSize converts packs to units once: lots, stock, price, thresholds, a ledger row per lot")
    void setPackSizeConvertsTheStockToUnits() {
        inventoryItem.setUnit("plaquette");
        inventoryItem.setUnitPrice(new BigDecimal("2500"));
        com.example.hms.model.pharmacy.StockLot lot = com.example.hms.model.pharmacy.StockLot.builder()
                .inventoryItem(inventoryItem).lotNumber("LOT-A-R65-1").remainingQuantity(new BigDecimal("40")).build();
        lot.setId(stockLotId);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(stockLotRepository.findAllByInventoryItemIdOrderByExpiryDateAsc(inventoryItemId)).thenReturn(java.util.List.of(lot));
        when(inventoryItemRepository.save(any(InventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));
        // QA R97-35: a movement is stamped with its item's unit when it is written.
        java.util.concurrent.atomic.AtomicReference<String> unitWhenWritten = new java.util.concurrent.atomic.AtomicReference<>();
        when(stockTransactionRepository.save(any(com.example.hms.model.pharmacy.StockTransaction.class)))
                .thenAnswer(inv -> {
                    com.example.hms.model.pharmacy.StockTransaction row = inv.getArgument(0);
                    unitWhenWritten.set(row.getInventoryItem().getUnit());
                    return row;
                });

        service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO.builder()
                .unitsPerPack(10).unit("comprimé").reason("Stock reçu en plaquettes").build());

        verify(stockLotRepository).scaleQuantitiesOfItem(eq(inventoryItemId),
                org.mockito.ArgumentMatchers.argThat(f -> f.compareTo(BigDecimal.TEN) == 0), any());
        verify(inventoryItemRepository).scaleOnHand(eq(inventoryItemId),
                org.mockito.ArgumentMatchers.argThat(f -> f.compareTo(BigDecimal.TEN) == 0), any());
        org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.StockTransaction> tx =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.StockTransaction.class);
        verify(stockTransactionRepository).save(tx.capture());
        assertThat(tx.getValue().getQuantity()).isEqualByComparingTo("360");
        // QA R97-35: a conversion is its own movement, in the unit converted to; never an adjustment.
        assertThat(tx.getValue().getTransactionType())
                .isEqualTo(com.example.hms.enums.StockTransactionType.CONVERSION);
        assertThat(unitWhenWritten.get()).isEqualTo("comprimé");
        assertThat(com.example.hms.service.pharmacy.PackConversionMovement.termsOf(tx.getValue()))
                .contains(new com.example.hms.service.pharmacy.PackConversionMovement.Terms("plaquette", 10, "comprimé"));
        assertThat(inventoryItem.getUnitsPerPack()).isEqualTo(10);
        assertThat(inventoryItem.getPackUnit()).isEqualTo("plaquette");
        assertThat(inventoryItem.getUnit()).isEqualTo("comprimé");
        assertThat(inventoryItem.getUnitPrice()).isEqualByComparingTo("250");
        assertThat(inventoryItem.getReorderThreshold()).isEqualByComparingTo("100");
        // Review of #1239: the moment is kept (a refund converts across it), and so is the price of one unit.
        assertThat(inventoryItem.getPackSizeSetAt()).isNotNull();
        verify(priceHistory).keep(eq(inventoryItem),
                org.mockito.ArgumentMatchers.argThat(old -> old.compareTo(new BigDecimal("2500")) == 0),
                org.mockito.ArgumentMatchers.argThat(now -> now.compareTo(new BigDecimal("250")) == 0),
                org.mockito.ArgumentMatchers.contains("Conversion: 1 plaquette = 10 comprimé"), eq(userId),
                eq(inventoryItem.getPackSizeSetAt()));
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D3400: a pack size on an item already counted in units multiplies nothing")
    void packSizeOnAnItemAlreadyInUnits() {
        inventoryItem.setUnit("Comprimés");
        inventoryItem.setUnitPrice(new BigDecimal("25"));
        inventoryItem.setReorderThreshold(new BigDecimal("50"));
        inventoryItem.setReorderQuantity(new BigDecimal("500"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.save(any(InventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));

        service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO.builder()
                .unitsPerPack(10).unit("comprimé").packUnit("plaquette").reason("Plaquettes de 10").build());

        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
        verify(inventoryItemRepository, never()).scaleOnHand(any(), any(), any());
        verify(stockTransactionRepository, never()).save(any());
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
        assertThat(inventoryItem.getUnitsPerPack()).isEqualTo(10);
        assertThat(inventoryItem.getPackUnit()).isEqualTo("plaquette");
        assertThat(inventoryItem.getReorderThreshold()).isEqualByComparingTo("50");
        assertThat(inventoryItem.getReorderQuantity()).isEqualByComparingTo("500");
        assertThat(inventoryItem.getUnitPrice()).isEqualByComparingTo("25");
        // No conversion moment: a refund of an earlier fill is never divided by the pack size.
        assertThat(inventoryItem.getPackSizeSetAt()).isNull();
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D3415 review: no conversion to units while units of the item wait in quarantine")
    void noConversionWhileQuarantineHoldsUnits() {
        inventoryItem.setUnit("plaquette");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(stockTransactionRepository.sumQuantityForItem(inventoryItemId,
                java.util.EnumSet.of(com.example.hms.enums.StockTransactionType.QUARANTINE))).thenReturn(BigDecimal.ONE);

        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(10).unit("comprimé").reason("Plaquettes").build()))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("messageKey", "pharmacy.pack.quarantineHeld");
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D3400: the stock is in units when said so, or when the new unit is the item's own")
    void alreadyInUnitsIsReadFromTheUnits() {
        InventoryItem item = new InventoryItem();
        item.setUnit("plaquette");
        assertThat(InventoryServiceImpl.alreadyInUnits(item, "comprimé", null)).isFalse();
        assertThat(InventoryServiceImpl.alreadyInUnits(item, "comprimé", true)).isTrue();
        item.setUnit("comprimé(s)");
        assertThat(InventoryServiceImpl.alreadyInUnits(item, "Comprime", null)).isTrue();
        assertThat(InventoryServiceImpl.alreadyInUnits(item, "comprimé", false)).isFalse();
        item.setUnit(null);
        assertThat(InventoryServiceImpl.alreadyInUnits(item, "comprimé", null)).isFalse();
    }

    // ── review of #1239: list price changes ──────────────────────────────

    private InventoryItemRequestDTO priceRequest(String price, String reason) {
        InventoryItemRequestDTO dto = buildItemRequest();
        dto.setQuantityOnHand(null);
        dto.setUnitPrice(new BigDecimal(price));
        dto.setPriceChangeReason(reason);
        return dto;
    }

    private void stubPricedItem(boolean maySetPrice) {
        inventoryItem.setUnitPrice(new BigDecimal("250"));
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
        org.mockito.Mockito.lenient().when(roleValidator.canSetPharmacyPrice(userId, hospitalId)).thenReturn(maySetPrice);
        org.mockito.Mockito.lenient().when(roleValidator.canSetFreeOfCharge(userId, hospitalId)).thenReturn(maySetPrice);
    }

    @org.junit.jupiter.api.Test
    void evenAPriceSetterCannotRepriceAPartnerStore() {
        stubPricedItem(true);
        pharmacy.setPharmacyType(com.example.hms.enums.PharmacyType.PARTNER_PHARMACY);
        InventoryItemRequestDTO request = priceRequest("990", "Price review");
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, request))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        verify(inventoryItemRepository, never()).save(any());
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("R107-08: without pricing rights nothing is saved or kept")
    void anActorWithoutPricingRightsCannotChangeThePrice() {
        stubPricedItem(false);
        InventoryItemRequestDTO dto = priceRequest("1", "promotion");

        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> {
                    com.example.hms.exception.FieldBusinessException refused =
                            (com.example.hms.exception.FieldBusinessException) e;
                    assertThat(refused.getField()).isEqualTo("unitPrice");
                    assertThat(refused.getMessageKey()).isEqualTo("pharmacy.price.roleRequired");
                });
        verify(inventoryItemMapper, never()).updateEntity(any(), any());
        verify(inventoryItemRepository, never()).save(any());
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1239: the store manager changes a price only with a reason, free of card data")
    void aPriceChangeNeedsAReason() {
        stubPricedItem(true);
        InventoryItemRequestDTO blank = priceRequest("300", "  ");
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, blank))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> {
                    com.example.hms.exception.FieldBusinessException refused =
                            (com.example.hms.exception.FieldBusinessException) e;
                    assertThat(refused.getField()).isEqualTo("priceChangeReason");
                    assertThat(refused.getMessageKey()).isEqualTo("pharmacy.price.reasonRequired");
                });
        InventoryItemRequestDTO card = priceRequest("300", "carte 4111 1111 1111 1111");
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, card))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
        InventoryItemRequestDTO tooLong = priceRequest("300", "x".repeat(501));
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, tooLong))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.price.reasonTooLong");
        verify(inventoryItemRepository, never()).save(any());
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1239: a price change with its reason is saved, kept in the history (old, new, why, who) and audited")
    void aPriceChangeIsKeptAndAudited() {
        stubPricedItem(true);
        when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
        InventoryItemRequestDTO dto = priceRequest("300", " Nouveau tarif fournisseur ");

        service.updateInventoryItem(inventoryItemId, dto);

        verify(inventoryItemMapper).updateEntity(inventoryItem, dto);
        verify(priceHistory).keep(eq(inventoryItem),
                org.mockito.ArgumentMatchers.argThat(old -> old.compareTo(new BigDecimal("250")) == 0),
                org.mockito.ArgumentMatchers.argThat(now -> now.compareTo(new BigDecimal("300")) == 0),
                eq("Nouveau tarif fournisseur"), eq(userId), any());
        org.mockito.ArgumentCaptor<AuditEventRequestDTO> audit = org.mockito.ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.PHARMACY_PRICE_CHANGED);
        assertThat(withoutRandomIds(audit.getValue().getEventDescription())).doesNotContain("300").doesNotContain("250");
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1380 (F1): 0 is never a new selling price, on an existing item or a new one; free is said with a reason")
    void zeroIsNeverANewSellingPrice() {
        stubPricedItem(true);
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, priceRequest("0", "gratuité")))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("field", "messageKey").containsExactly("unitPrice", "pharmacy.price.zeroRefused");
        verify(inventoryItemRepository, never()).save(any());
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());

        // An unpriced item (null) is not priced 0 either.
        inventoryItem.setUnitPrice(null);
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, priceRequest("0", null)))
                .extracting("messageKey").isEqualTo("pharmacy.price.zeroRefused");

        // Lenient: the refusal comes before the twin check reads the pharmacy's items.
        org.mockito.Mockito.lenient().when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
        org.mockito.Mockito.lenient().when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.of(medication));
        org.mockito.Mockito.lenient().when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, medicationId))
                .thenReturn(Optional.empty());
        org.mockito.Mockito.lenient().when(inventoryItemRepository.findByPharmacyIdAndActiveTrue(eq(pharmacyId), any()))
                .thenReturn(org.springframework.data.domain.Page.empty());
        assertThatThrownBy(() -> service.createInventoryItem(priceRequest("0", null)))
                .extracting("messageKey").isEqualTo("pharmacy.price.zeroRefused");
        verify(inventoryItemRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1380 (F1): an item that already carries 0 is still saved with its 0 unchanged")
    void anItemAlreadyAtZeroIsStillEdited() {
        stubPricedItem(false);
        inventoryItem.setUnitPrice(BigDecimal.ZERO);
        when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);

        service.updateInventoryItem(inventoryItemId, priceRequest("0", null));

        verify(inventoryItemRepository).save(inventoryItem);
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1380 (F3): pricing an item closes the task an unpriced fill raised")
    void pricingAnItemClosesItsPricingTask() {
        stubPricedItem(true);
        inventoryItem.setUnitPrice(null);
        when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
        UnpricedFillRelease pricingTask = org.mockito.Mockito.mock(UnpricedFillRelease.class);
        service.setUnpricedFillRelease(pricingTask);

        service.updateInventoryItem(inventoryItemId, priceRequest("300", "Prix fixé après une remise d'urgence"));

        verify(pricingTask).priced(pharmacyId, inventoryItem.getMedicationCatalogItem().getId());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1239: the unchanged price in the form asks for no role and no reason (a pharmacist still edits thresholds)")
    void anUnchangedPriceIsNotAPriceChange() {
        stubPricedItem(false);
        when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);

        service.updateInventoryItem(inventoryItemId, priceRequest("250.00", null));

        verify(inventoryItemRepository).save(inventoryItem);
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
        verify(roleValidator, never()).canSetPharmacyPrice(any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1239: the price history is read back with its reason and author; another hospital's item is missing")
    void thePriceHistoryIsReadBack() {
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        user.setFirstName("Awa");
        user.setLastName("Traoré");
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        java.time.LocalDateTime at = java.time.LocalDateTime.of(2026, 11, 20, 9, 0);
        when(priceHistory.historyOf(inventoryItem)).thenReturn(java.util.List.of(
                com.example.hms.model.pharmacy.PharmacyPriceChange.builder().inventoryItemId(inventoryItemId)
                        .oldPrice(new BigDecimal("250")).newPrice(new BigDecimal("300"))
                        .reason("Nouveau tarif fournisseur").changedBy(userId).changedAt(at).build()));

        assertThat(service.listPriceHistory(inventoryItemId)).singleElement().satisfies(line -> {
            assertThat(line.getOldPrice()).isEqualByComparingTo("250");
            assertThat(line.getNewPrice()).isEqualByComparingTo("300");
            assertThat(line.getReason()).isEqualTo("Nouveau tarif fournisseur");
            assertThat(line.getChangedByName()).isEqualTo("Awa Traoré");
            assertThat(line.getChangedAt()).isEqualTo(at);
        });

        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        assertThatThrownBy(() -> service.listPriceHistory(inventoryItemId))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
    }

    private void stubNewItem() {
        when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(medicationCatalogItemRepository.findById(medicationId)).thenReturn(Optional.of(medication));
        when(inventoryItemRepository.findByPharmacyIdAndMedicationCatalogItemId(pharmacyId, medicationId))
                .thenReturn(Optional.empty());
        when(inventoryItemRepository.findByPharmacyIdAndActiveTrue(eq(pharmacyId), any()))
                .thenReturn(org.springframework.data.domain.Page.empty());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1239: a new item is priced only by the store manager or an admin; its first price opens the history")
    void aNewItemIsPricedByTheStoreManager() {
        stubNewItem();
        InventoryItemRequestDTO dto = priceRequest("250", null);
        when(roleValidator.canSetPharmacyPrice(userId, hospitalId)).thenReturn(false);
        assertThatThrownBy(() -> service.createInventoryItem(dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.price.roleRequired");
        verify(inventoryItemRepository, never()).save(any());

        when(roleValidator.canSetPharmacyPrice(userId, hospitalId)).thenReturn(true);
        when(inventoryItemMapper.toEntity(dto, pharmacy, medication)).thenReturn(inventoryItem);
        when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
        service.createInventoryItem(dto);

        verify(priceHistory).keep(eq(inventoryItem), org.mockito.ArgumentMatchers.isNull(),
                org.mockito.ArgumentMatchers.argThat(now -> now.compareTo(new BigDecimal("250")) == 0),
                eq(InventoryServiceImpl.INITIAL_PRICE_REASON), eq(userId), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D4181: a pharmacist cannot declare an item free of charge; nothing is saved or kept")
    void aPharmacistCannotDeclareAnItemFree() {
        stubPricedItem(false);
        InventoryItemRequestDTO dto = buildItemRequest();
        dto.setQuantityOnHand(null);
        dto.setFreeOfCharge(true);
        dto.setFreeOfChargeReason("Programme national");

        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("field", "messageKey").containsExactly("freeOfCharge", "pharmacy.free.roleRequired");
        verify(inventoryItemRepository, never()).save(any());
        verify(priceHistory, never()).keep(any(), any(), any(), any(), any(), any());
        assertThat(inventoryItem.getFreeOfChargeReason()).isNull();
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D4181: the store manager documents an item as free with a reason, kept in the price history; withdrawing it needs a reason too")
    void theStoreManagerDocumentsAFreeItem() {
        stubPricedItem(true);
        when(inventoryItemRepository.save(inventoryItem)).thenReturn(inventoryItem);
        InventoryItemRequestDTO dto = buildItemRequest();
        dto.setQuantityOnHand(null);
        dto.setFreeOfCharge(true);

        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, dto))
                .extracting("field", "messageKey")
                .containsExactly("freeOfChargeReason", "pharmacy.price.freeReasonRequired");

        dto.setFreeOfChargeReason("  Programme national de lutte contre le paludisme ");
        service.updateInventoryItem(inventoryItemId, dto);

        assertThat(inventoryItem.getFreeOfChargeReason()).isEqualTo("Programme national de lutte contre le paludisme");
        assertThat(PharmacyListPrice.isFree(inventoryItem)).isTrue();
        assertThat(PharmacyListPrice.of(inventoryItem)).as("a free item has no selling price").isEmpty();
        verify(priceHistory).keep(eq(inventoryItem),
                org.mockito.ArgumentMatchers.argThat(old -> old.compareTo(new BigDecimal("250")) == 0),
                org.mockito.ArgumentMatchers.isNull(),
                eq(InventoryServiceImpl.FREE_OF_CHARGE_PREFIX + "Programme national de lutte contre le paludisme"),
                eq(userId), any());

        InventoryItemRequestDTO withdraw = buildItemRequest();
        withdraw.setQuantityOnHand(null);
        withdraw.setFreeOfCharge(false);
        assertThatThrownBy(() -> service.updateInventoryItem(inventoryItemId, withdraw))
                .extracting("field", "messageKey").containsExactly("priceChangeReason", "pharmacy.price.reasonRequired");
        withdraw.setPriceChangeReason("Fin du programme");
        service.updateInventoryItem(inventoryItemId, withdraw);
        assertThat(inventoryItem.getFreeOfChargeReason()).isNull();
        assertThat(PharmacyListPrice.of(inventoryItem)).contains(new BigDecimal("250"));
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D4182: no inventory item is created in a partner pharmacy, and no goods are received into one")
    void aPartnerPharmacyHoldsNoHospitalStock() {
        pharmacy.setPharmacyType(com.example.hms.enums.PharmacyType.PARTNER_PHARMACY);
        when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        InventoryItemRequestDTO dto = buildItemRequest();
        dto.setQuantityOnHand(null);

        assertThatThrownBy(() -> service.createInventoryItem(dto))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("field", "messageKey").containsExactly("pharmacyId", PharmacyStores.NOT_OWN_STORE_KEY);
        verify(inventoryItemRepository, never()).save(any());

        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        com.example.hms.payload.dto.pharmacy.StockLotRequestDTO receipt =
                com.example.hms.payload.dto.pharmacy.StockLotRequestDTO.builder().inventoryItemId(inventoryItemId)
                        .lotNumber("L1").initialQuantity(BigDecimal.TEN).build();
        assertThatThrownBy(() -> service.receiveStock(receipt))
                .extracting("messageKey").isEqualTo(PharmacyStores.NOT_OWN_STORE_KEY);
        verify(inventoryItemRepository, never()).lockById(any());
        verify(stockLotRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: a pack size already set is never changed (the stock would be converted twice)")
    void setPackSizeOnlyOnce() {
        inventoryItem.setUnitsPerPack(10);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));

        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO
                .builder().unitsPerPack(12).unit("comprimé").reason("x").build()))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo("pharmacy.pack.alreadySet");
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "stock in « {0} », pack typed « {1} »")
    @org.junit.jupiter.params.provider.CsvSource({"plaquette de 10, boîte", "plaquette, boîte", "boîte, plaquette",
        "plaquette de 10 comprimés, plaquette de 14 comprimés", "flacon, boîte", "Plaquettes de 10, Boîtes de 10",
        "boîte de 10 comprimés, box of 10 vaginal tablets", "boîte de 10 comprimés pelliculés, blister of 10 film-coated tablets",
        "boîte de 10 comprimés pelliculés, box of 14 film-coated tablets"})
    @org.junit.jupiter.api.DisplayName("S1777-4: stock counted in one pack is never converted under the name of another")
    void s1777_anotherPackNameIsRefused(String countedIn, String typed) {
        inventoryItem.setUnit(countedIn);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));

        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO
                .builder().unitsPerPack(10).unit("comprimé").packUnit(typed).reason("Stock reçu en plaquettes").build()))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(e -> {
                    com.example.hms.exception.FieldBusinessException refusal =
                            (com.example.hms.exception.FieldBusinessException) e;
                    assertThat(refusal.getMessageKey()).isEqualTo("pharmacy.pack.nameNotTheStocks");
                    assertThat(refusal.getFieldErrors()).containsKey("packUnit");
                });
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
        assertThat(inventoryItem.getPackUnit()).isNull();
        assertThat(inventoryItem.getUnitsPerPack()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "stock in « {0} », pack typed « {1} »: {2}")
    @org.junit.jupiter.params.provider.CsvSource({
        // Review of #1786: the stock's name states no size, so the typed label is the only one that does.
        "plaquette, plaquette de 14 comprimés, pharmacy.pack.sizeNotAsLabelled",
        "plaquette, Blister (14 cp), pharmacy.pack.sizeNotAsLabelled",
        "plaquette, plaquette de 10 gélules, pharmacy.pack.unitNotAsLabelled",
        // The reverse: the stock's name states the size, whatever the request types or leaves out.
        "plaquette de 14 comprimés, plaquette, pharmacy.pack.sizeNotAsLabelled",
        "plaquette de 14 comprimés, '', pharmacy.pack.sizeNotAsLabelled",
        "plaquette de 14 comprimés, plaquette de 10 comprimés, pharmacy.pack.nameNotTheStocks"})
    @org.junit.jupiter.api.DisplayName("review of #1786: a label that states another size than the one given is "
            + "refused, typed or the item's own, before anything is multiplied")
    void s1777_aLabelOfAnotherSizeIsRefused(String countedIn, String typed, String key) {
        inventoryItem.setUnit(countedIn);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));

        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO
                .builder().unitsPerPack(10).unit("comprimé").packUnit(typed).reason("Stock reçu en plaquettes").build()))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("messageKey").isEqualTo(key);
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
        verify(inventoryItemRepository, never()).scaleOnHand(any(), any(), any());
        assertThat(inventoryItem.getUnitsPerPack()).isNull();
    }

    @org.junit.jupiter.params.ParameterizedTest(name = "stock in « {0} », pack typed « {1} », kept as « {2} »")
    @org.junit.jupiter.params.provider.CsvSource({"plaquette de 10, plaquette, plaquette de 10",
        "plaquette de 10, Blisters, plaquette de 10", "plaquette de 10, '', plaquette de 10",
        "plaquette de 10, plaquette de 10 comprimés, plaquette de 10", "UNIT, boîte, boîte", "unité, plaquette, plaquette",
        // Review of #1786: the same pack said in another language, or with how the tablet is made.
        "boîte de 10 comprimés pelliculés, box of 10 film-coated tablets, boîte de 10 comprimés pelliculés",
        "boîte de 10 comprimés pelliculés, caja de 10 comprimidos recubiertos, boîte de 10 comprimés pelliculés",
        "box of 10 tablets, boîte de 10 comprimés sécables, box of 10 tablets",
        "plaquette de 10 comprimés, blíster de 10 comprimidos, plaquette de 10 comprimés"})
    @org.junit.jupiter.api.DisplayName("S1777-4: the item's own pack name is kept when the typed one names the same "
            + "pack; a unit that names no pack leaves the typed name")
    void s1777_theItemsOwnPackNameIsKept(String countedIn, String typed, String kept) {
        inventoryItem.setUnit(countedIn);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.save(any(InventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));

        service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO.builder()
                .unitsPerPack(10).unit("comprimé").packUnit(typed).reason("Stock reçu en plaquettes").build());

        assertThat(inventoryItem.getPackUnit()).isEqualTo(kept);
        assertThat(inventoryItem.getUnitsPerPack()).isEqualTo(10);
        // An order written in the item's own pack is counted with it; one written in another pack is not.
        assertThat(DispenseUnitForms.unitsPerPackNamed(kept, inventoryItem)).isEqualTo(10);
    }

    /* r65-D2674-receipt-in-packs */
    private StockLotRequestDTO packsReceipt(String packs, String costPerPack, LocalDate expiry) {
        return StockLotRequestDTO.builder()
                .inventoryItemId(inventoryItemId)
                .lotNumber("LOT-PACKS")
                .expiryDate(expiry)
                .initialQuantity(new BigDecimal(packs))
                .remainingQuantity(new BigDecimal(packs))
                .unitCost(new BigDecimal(costPerPack))
                .receivedDate(LocalDate.now())
                .inPacks(true)
                .build();
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: a receipt in packs is converted to units (quantities ×10, cost ÷10) before it is checked")
    void receiptInPacksIsConvertedToUnits() {
        inventoryItem.setUnitsPerPack(10);
        inventoryItem.setUnit("comprimé");
        StockLotRequestDTO dto = packsReceipt("40", "2500", LocalDate.now().minusDays(1));
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        stubHospitalScope();

        // An expired lot is refused by the receipt's own checks, after the conversion.
        assertThatThrownBy(() -> service.receiveStock(dto)).isInstanceOf(BusinessException.class);

        assertThat(dto.getInitialQuantity()).isEqualByComparingTo("400");
        assertThat(dto.getRemainingQuantity()).isEqualByComparingTo("400");
        assertThat(dto.getUnitCost()).isEqualByComparingTo("250");
        assertThat(dto.getInPacks()).isFalse();
        verify(stockLotRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: a receipt in packs of an item with no pack size is refused")
    void receiptInPacksNeedsAPackSize() {
        StockLotRequestDTO dto = packsReceipt("40", "2500", LocalDate.now().plusYears(1));
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        stubHospitalScope();

        assertThatThrownBy(() -> service.receiveStock(dto))
                .extracting("messageKey").isEqualTo("pharmacy.pack.noPackSize");
    }

    private String auditedDescription() {
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(row.capture());
        return row.getValue().getEventDescription();
    }

    private void stubPackSizeLock() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        when(inventoryItemRepository.lockById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: the pack size names every missing field at once, and refuses a measured unit")
    void packSizeIsChecked() {
        stubPackSizeLock();
        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO empty =
                new com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO();
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, empty))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);

        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO measured = com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(10).unit("ml").reason("flacons").build();
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, measured))
                .extracting("messageKey").isEqualTo("pharmacy.pack.unitMeasured");
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("R116-P5-03: a box of a single vial is counted in vials: the unit's name changes, no figure does")
    void aPackOfOneOnlyChangesTheUnitsName() { // the ledger has no row for it: the audit row keeps its terms
        inventoryItem.setUnit("boîte");
        inventoryItem.setUnitPrice(new BigDecimal("1500"));
        BigDecimal onHand = inventoryItem.getQuantityOnHand();
        stubPackSizeLock();
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(inventoryItemRepository.save(any(InventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));

        service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO.builder()
                .unitsPerPack(1).unit("flacon").reason("Une boîte, un flacon").alreadyInUnits(false).build());

        assertThat(inventoryItem.getUnit()).isEqualTo("flacon");
        assertThat(inventoryItem.getUnitsPerPack()).isNull();
        assertThat(inventoryItem.getPackUnit()).isEqualTo("boîte");
        assertThat(auditedDescription()).isEqualTo(
                "Pack size set on an inventory item: 1 boîte = 1 flacon; reason: Une boîte, un flacon");
        assertThat(inventoryItem.getUnitPrice()).isEqualByComparingTo("1500");
        assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(onHand);
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
        verify(stockTransactionRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("R116-P5-03: a pack that says it holds several is never a pack of one, nor is stock already in units")
    void aPackOfOneIsRefusedWhenTheUnitSaysOtherwise() {
        stubPackSizeLock();
        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO one = com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(1).unit("comprimé").reason("x").alreadyInUnits(false).build();
        inventoryItem.setUnit("plaquette de 10 comprimés");
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, one))
                .extracting("messageKey").isEqualTo("pharmacy.pack.sizeInvalid");
        inventoryItem.setUnit("plaquette");
        for (Boolean inUnits : new Boolean[] {true, false, null}) {
            // Review of #1777: a blister of one tablet would turn 20 blisters into 20 tablets at a blister's price.
            one.setAlreadyInUnits(inUnits);
            assertThatThrownBy(() -> service.setPackSize(inventoryItemId, one))
                    .extracting("messageKey").isEqualTo("pharmacy.pack.sizeInvalid");
        }
        // The unit it already has: a pack size of one would then lock the real conversion out.
        inventoryItem.setUnit("flacon");
        one.setUnit("flacon");
        one.setAlreadyInUnits(null);
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, one))
                .extracting("messageKey").isEqualTo("pharmacy.pack.sizeInvalid");
        verify(inventoryItemRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("Review of #1777: a box that says 10 tablets is never recorded as 12, converted or already in units")
    void aPackSizeIsNotAgainstItsOwnLabel() {
        stubPackSizeLock();
        inventoryItem.setUnit("boîte de 10 comprimés");
        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO dto = com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(12).unit("comprimé").reason("x").build();
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, dto))
                .hasFieldOrPropertyWithValue("field", "unitsPerPack")
                .extracting("messageKey").isEqualTo("pharmacy.pack.sizeNotAsLabelled");
        inventoryItem.setUnit("comprimé");
        dto.setPackUnit("boîte de 10 comprimés");
        dto.setAlreadyInUnits(true);
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, dto))
                .extracting("messageKey").isEqualTo("pharmacy.pack.sizeNotAsLabelled");
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
        verify(inventoryItemRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("Review of #1777: a shorter name typed for the pack does not hide what the stock's own label says")
    void theStocksOwnLabelDecidesWhateverNameTheRequestGivesThePack() {
        stubPackSizeLock();
        inventoryItem.setUnit("boîte de 10 gélules");
        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO dto = com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(12).unit("gélule").packUnit("boîte").reason("x").build();
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, dto))
                .extracting("messageKey").isEqualTo("pharmacy.pack.sizeNotAsLabelled");
        dto.setUnitsPerPack(10);
        dto.setUnit("comprimé");
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, dto))
                .hasFieldOrPropertyWithValue("field", "unit")
                .extracting("messageKey").isEqualTo("pharmacy.pack.unitNotAsLabelled");
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("Review of #1777: stock is not recounted while a preparation taken in packs waits for its patient")
    void aPreparedFillWaitingHoldsTheConversion() {
        stubPackSizeLock();
        inventoryItem.setUnit("plaquette");
        when(dispenseRepository.existsByStockLot_InventoryItem_IdAndStatus(inventoryItemId,
                com.example.hms.enums.DispenseStatus.PENDING)).thenReturn(true);
        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO dto = com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(10).unit("comprimé").reason("x").build();
        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, dto))
                .extracting("messageKey").isEqualTo("pharmacy.pack.fillPrepared");
        verify(stockLotRepository, never()).scaleQuantitiesOfItem(any(), any(), any());
        verify(inventoryItemRepository, never()).save(any());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: a controlled item keeps its register as received: no pack size")
    void packSizeRefusedForAControlledItem() {
        com.example.hms.model.medication.MedicationCatalogItem morphine =
                new com.example.hms.model.medication.MedicationCatalogItem();
        morphine.setId(UUID.randomUUID());
        morphine.setControlled(true);
        inventoryItem.setMedicationCatalogItem(morphine);
        stubPackSizeLock();
        com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO dto = com.example.hms.payload.dto.pharmacy
                .PackSizeRequestDTO.builder().unitsPerPack(10).unit("ampoule").reason("x").build();

        assertThatThrownBy(() -> service.setPackSize(inventoryItemId, dto))
                .extracting("messageKey").isEqualTo("pharmacy.pack.controlledRefused");
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA D2674: an item with no lots converts its stock on hand with one item-level ledger row")
    void packSizeOfAnItemWithoutLots() {
        inventoryItem.setUnit(null);
        stubPackSizeLock();
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        when(stockLotRepository.findAllByInventoryItemIdOrderByExpiryDateAsc(inventoryItemId))
                .thenReturn(java.util.List.of());
        when(inventoryItemRepository.save(any(InventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));

        service.setPackSize(inventoryItemId, com.example.hms.payload.dto.pharmacy.PackSizeRequestDTO.builder()
                .unitsPerPack(12).unit("gélule").reason("boîtes de 12").build());

        org.mockito.ArgumentCaptor<com.example.hms.model.pharmacy.StockTransaction> tx =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.model.pharmacy.StockTransaction.class);
        verify(stockTransactionRepository).save(tx.capture());
        assertThat(tx.getValue().getStockLot()).isNull();
        assertThat(tx.getValue().getQuantity()).isEqualByComparingTo("1100");
        assertThat(inventoryItem.getPackUnit()).isEqualTo("pack");
    }
}
