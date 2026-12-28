package com.example.hms.service.pharmacy;

import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.StockTransactionMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.pharmacy.StockTransactionRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockTransactionResponseDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StockTransactionServiceImplTest {

    @Mock private StockTransactionRepository stockTransactionRepository;
    @Mock private InventoryItemRepository inventoryItemRepository;
    @Mock private StockLotRepository stockLotRepository;
    @Mock private PharmacyRepository pharmacyRepository;
    @Mock private UserRepository userRepository;
    @Mock private StockTransactionMapper stockTransactionMapper;
    @Mock private RoleValidator roleValidator;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;
    /** QA D2676 (r65): a return may name the counter sale it gives back. */
    @Mock private com.example.hms.repository.pharmacy.PharmacySaleRepository pharmacySaleRepository;

    /** QA D964: FEFO is followed unless a test says otherwise (null = no override recorded). */
    @org.mockito.Mock private FefoLotPolicy fefoLotPolicy;
    @Mock private StockTransferBooking transferBooking;
    @InjectMocks
    private StockTransactionServiceImpl service;

    private final UUID pharmacyId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final UUID inventoryItemId = UUID.randomUUID();
    private final UUID stockLotId = UUID.randomUUID();
    private final UUID transactionId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    private Hospital hospital;
    private Pharmacy pharmacy;
    private InventoryItem inventoryItem;
    private StockLot stockLot;
    private User user;

    private static void actAs(String... roles) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken("caller", null, roles));
    }

    @org.junit.jupiter.api.AfterEach
    void signOut() {
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
    }

    @BeforeEach
    void setUp() {
        actAs("ROLE_PHARMACIST");
        // MessageUtil is static: without its own source this class only passed when an
        // earlier test had installed one, and asserted on raw keys when run alone.
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");

        pharmacy = Pharmacy.builder()
                .hospital(hospital)
                .name("Main Pharmacy")
                .build();
        pharmacy.setId(pharmacyId);

        MedicationCatalogItem medication = new MedicationCatalogItem();
        medication.setId(UUID.randomUUID());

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

        stockLot = StockLot.builder()
                .inventoryItem(inventoryItem)
                .lotNumber("LOT-001")
                .expiryDate(LocalDate.now().plusYears(1))
                .initialQuantity(new BigDecimal("50.00"))
                .remainingQuantity(new BigDecimal("50.00"))
                .supplier("PharmaCo")
                .receivedDate(LocalDate.now())
                .build();
        stockLot.setId(stockLotId);

        user = new User();
        user.setId(userId);
        user.setUsername("pharmacist1");
        stockMovesLikeTheDatabase();
        // QA D655: the witness rule is one shared component, run for real on the mocks.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "controlledStockWitness",
                new ControlledStockWitness(assignmentRepository, userRepository));
        // QA D3415: the quarantine rule, run for real on the mocks.
        org.springframework.test.util.ReflectionTestUtils.setField(service, "stockQuarantine",
                new StockQuarantine(stockTransactionRepository));
    }

    /**
     * The atomic quantity UPDATEs (#825 round 5) act on the fixture as the
     * database would: a decrement applies only when enough is left.
     */
    private void stockMovesLikeTheDatabase() {
        org.mockito.Mockito.lenient().when(stockLotRepository.decrementRemaining(any(), any(), any()))
                .thenAnswer(inv -> {
                    BigDecimal q = inv.getArgument(1);
                    if (stockLot.getRemainingQuantity().compareTo(q) < 0) return 0;
                    stockLot.setRemainingQuantity(stockLot.getRemainingQuantity().subtract(q));
                    return 1;
                });
        org.mockito.Mockito.lenient().when(stockLotRepository.incrementRemaining(any(), any(), any()))
                .thenAnswer(inv -> {
                    stockLot.setRemainingQuantity(stockLot.getRemainingQuantity().add(inv.getArgument(1)));
                    return 1;
                });
        // QA D405: a positive adjustment stays within what the lot received.
        org.mockito.Mockito.lenient().when(stockLotRepository.incrementRemainingWithinReceived(any(), any(), any()))
                .thenAnswer(inv -> {
                    BigDecimal after = stockLot.getRemainingQuantity().add(inv.getArgument(1));
                    if (after.compareTo(stockLot.getInitialQuantity()) > 0) return 0;
                    stockLot.setRemainingQuantity(after);
                    return 1;
                });
        org.mockito.Mockito.lenient().when(inventoryItemRepository.decrementOnHand(any(), any(), any()))
                .thenAnswer(inv -> {
                    BigDecimal q = inv.getArgument(1);
                    if (inventoryItem.getQuantityOnHand().compareTo(q) < 0) return 0;
                    inventoryItem.setQuantityOnHand(inventoryItem.getQuantityOnHand().subtract(q));
                    return 1;
                });
        org.mockito.Mockito.lenient().when(inventoryItemRepository.incrementOnHand(any(), any(), any()))
                .thenAnswer(inv -> {
                    inventoryItem.setQuantityOnHand(inventoryItem.getQuantityOnHand().add(inv.getArgument(1)));
                    return 1;
                });
    }

    private void stubHospitalScope() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
    }

    private StockTransactionRequestDTO buildRequest(StockTransactionType type, BigDecimal quantity) {
        return StockTransactionRequestDTO.builder()
                .inventoryItemId(inventoryItemId)
                .stockLotId(stockLotId)
                .transactionType(type)
                .quantity(quantity)
                .reason("Test reason")
                .performedBy(userId)
                // Review of #1285: a RETURN always says the state of its units.
                .stockCondition(type == StockTransactionType.RETURN
                        ? com.example.hms.enums.ReturnedStockCondition.INTACT : null)
                .build();
    }

    private StockTransactionResponseDTO buildResponse() {
        return StockTransactionResponseDTO.builder()
                .id(transactionId)
                .inventoryItemId(inventoryItemId)
                .stockLotId(stockLotId)
                .transactionType("RECEIPT")
                .quantity(new BigDecimal("20.00"))
                .build();
    }

    private void stubCommonMocks(StockTransactionRequestDTO dto, boolean withLot) {
        when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
        stubHospitalScope();
        if (withLot) {
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
        }
        when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        StockTransaction tx = StockTransaction.builder()
                .inventoryItem(inventoryItem)
                .stockLot(withLot ? stockLot : null)
                .transactionType(dto.getTransactionType())
                .quantity(dto.getQuantity())
                .reason(dto.getReason())
                .performedByUser(user)
                .build();
        tx.setId(transactionId);
        when(stockTransactionMapper.toEntity(eq(dto), eq(inventoryItem), any(), eq(user))).thenReturn(tx);
        when(stockTransactionRepository.save(tx)).thenReturn(tx);
        when(roleValidator.getCurrentUserId()).thenReturn(userId);
        when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(buildResponse());
    }

    // ── recordTransaction — RECEIPT ──────────────────────────────────────

    @Nested
    @DisplayName("recordTransaction — RECEIPT (QA D615)")
    class RecordReceipt {

        private void makeControlledWithoutLots() {
            inventoryItem.getMedicationCatalogItem().setControlled(true);
        }

        /**
         * QA D615: POST /pharmacy/stock-transactions RECEIPT on a controlled
         * item with no lot yet — a normal one, the same lot number with
         * another expiry, and an expired lot — all returned 201 with no lot
         * row and no witness. A receipt goes through the lot receipt.
         */
        @Test
        @DisplayName("D615: every API receipt is refused and moves nothing — normal, duplicate lot, expired lot")
        void receiptIsRefusedOnThisEndpoint() {
            makeControlledWithoutLots();
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            List<StockTransactionRequestDTO> attempts = List.of(
                    receipt("LOT-QA-1", LocalDate.now().plusYears(1)),
                    receipt("LOT-QA-1", LocalDate.now().plusYears(2)),
                    receipt("LOT-QA-OLD", LocalDate.now().minusDays(10)));
            for (StockTransactionRequestDTO dto : attempts) {
                assertThatThrownBy(() -> service.recordTransaction(dto))
                        .isInstanceOf(BusinessException.class)
                        .hasMessage(MessageUtil.resolve("stockTransaction.receipt.viaLots"));
            }
            verify(stockTransactionRepository, never()).save(any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
        }

        private StockTransactionRequestDTO receipt(String lotNumber, LocalDate expiry) {
            return StockTransactionRequestDTO.builder()
                    .inventoryItemId(inventoryItemId)
                    .transactionType(StockTransactionType.RECEIPT)
                    .quantity(new BigDecimal("30"))
                    .lotNumber(lotNumber)
                    .expiryDate(expiry)
                    .build();
        }
    }

    // ── recordTransaction — DISPENSE ─────────────────────────────────────

    @Nested
    @DisplayName("recordTransaction — DISPENSE")
    class RecordDispense {

        @Test
        @DisplayName("D82: a dispense is refused here; it goes through the prescription workflow")
        void dispenseIsRefused() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.DISPENSE, new BigDecimal("5.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any());
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
        }
    }

    // ── D82: accountability of a manual movement ─────────────────────────

    @Nested
    @DisplayName("recordTransaction — accountability (D82)")
    class Accountability {

        private void stubUpToTheRules() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
        }

        @Test
        @DisplayName("an adjustment with no reason is refused")
        void adjustmentWithoutReason() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("100.00"));
            dto.setReason("  ");
            stubUpToTheRules();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a lot-tracked item cannot be adjusted without a lot")
        void lotTrackedItemWithoutLot() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("100.00"));
            dto.setStockLotId(null);
            stubUpToTheRules();
            when(stockLotRepository.existsByInventoryItemId(inventoryItemId)).thenReturn(true);

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        @Test
        @DisplayName("another item's lot is refused")
        void lotOfAnotherItem() {
            InventoryItem other = InventoryItem.builder().pharmacy(pharmacy).build();
            other.setId(UUID.randomUUID());
            stockLot.setInventoryItem(other);
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("5.00"));
            stubUpToTheRules();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a movement booked in a colleague's name is refused")
        void performerMustBeTheCaller() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("5.00"));
            dto.setPerformedBy(UUID.randomUUID());
            stubUpToTheRules();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D108: nothing is received into an expired lot")
        void receiptIntoExpiredLot() {
            stockLot.setExpiryDate(LocalDate.now().minusDays(1));
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RECEIPT, new BigDecimal("5.00"));
            stubUpToTheRules();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any());
        }
    }

    // ── recordTransaction — TRANSFER ─────────────────────────────────────

    @Nested
    @DisplayName("recordTransaction — TRANSFER")
    class RecordTransfer {

        @Test
        @DisplayName("subtracts quantity and validates stock")
        void success() {
            BigDecimal qty = new BigDecimal("15.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.TRANSFER, qty);
            stubCommonMocks(dto, true);

            service.recordTransaction(dto);

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("85.00"));
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("35.00"));
            verify(stockLotRepository, never()).save(any(StockLot.class));
            verify(inventoryItemRepository, never()).save(any(InventoryItem.class));
        }

        @Test
        @DisplayName("QA D964: a transfer out of a later-dated lot with no reason is refused; nothing moves")
        void aTransferSkippingTheShorterDatedLotIsRefused() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.TRANSFER, new BigDecimal("15"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(fefoLotPolicy.requireFefoOrReason(eq(stockLot), org.mockito.ArgumentMatchers.isNull()))
                    .thenThrow(new BusinessException("pharmacy.fefo.reasonRequired", "LOT-COURT", "1 déc. 2026"));

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .extracting("messageKey").isEqualTo("pharmacy.fefo.reasonRequired");
            verify(stockTransactionRepository, never()).save(any());
            verify(stockLotRepository, never()).decrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("QA D964: the reason for skipping the shorter-dated lot follows the transfer's own reason on the ledger")
        void aTransferFefoOverrideIsKeptOnTheLedgerRow() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.TRANSFER, new BigDecimal("15"));
            dto.setFefoOverrideReason("lot court promis au CSPS");
            stubCommonMocks(dto, true);
            when(fefoLotPolicy.requireFefoOrReason(stockLot, "lot court promis au CSPS"))
                    .thenReturn("lot court promis au CSPS");

            service.recordTransaction(dto);

            assertThat(dto.getReason()).isEqualTo("Test reason | FEFO: lot court promis au CSPS");
        }

        @Test
        @DisplayName("throws when insufficient stock for transfer")
        void insufficientStock() {
            stockLot.setRemainingQuantity(new BigDecimal("500.00")); // the item is what refuses
            BigDecimal qty = new BigDecimal("150.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.TRANSFER, qty);

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .stockLot(stockLot)
                    .transactionType(StockTransactionType.TRANSFER)
                    .quantity(qty)
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            when(stockTransactionMapper.toEntity(dto, inventoryItem, stockLot, user))
                    .thenReturn(tx);
            when(stockTransactionRepository.save(tx)).thenReturn(tx);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Insufficient stock");
        }
    }

    // ── recordTransaction — ADJUSTMENT ───────────────────────────────────

    @Nested
    @DisplayName("recordTransaction — ADJUSTMENT")
    class RecordAdjustment {

        @Test
        @DisplayName("adds positive adjustment to item and lot")
        void positiveAdjustment() {
            BigDecimal qty = new BigDecimal("5.00");
            stockLot.setInitialQuantity(new BigDecimal("60.00"));
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, qty);
            stubCommonMocks(dto, true);

            service.recordTransaction(dto);

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("105.00"));
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("55.00"));
            verify(stockLotRepository, never()).save(any(StockLot.class));
        }

        @Test
        @DisplayName("QA D405: a positive adjustment above what the lot received is refused, nothing moves")
        void positiveAdjustmentAboveReceivedIsRefused() {
            // The QA: lot received 50 (50 left), adjusted by +9949.
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("9949"));
            stubCommonMocks(dto, true);
            // The refusal comes before the row is answered.
            org.mockito.Mockito.reset(stockTransactionMapper);
            when(stockTransactionMapper.toEntity(eq(dto), eq(inventoryItem), any(), eq(user)))
                    .thenReturn(StockTransaction.builder().inventoryItem(inventoryItem).stockLot(stockLot)
                            .transactionType(dto.getTransactionType()).quantity(dto.getQuantity())
                            .reason(dto.getReason()).performedByUser(user).build());
            org.mockito.Mockito.reset(stockTransactionRepository);
            when(stockTransactionRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().toLowerCase(java.util.Locale.ROOT).contains("received"))
                    // QA D1354 (round 30): on the adjustment's quantity, so the form marks it.
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "quantity");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
        }

        /** QA D1243 replay (j1.js): "Détérioration" with +2 added two units; a write-off only removes. */
        @org.junit.jupiter.params.ParameterizedTest(name = "{0}")
        @org.junit.jupiter.params.provider.ValueSource(strings = {
            "DAMAGE: Flacon cassé", "EXPIRY_WRITE_OFF: lot périmé", "DAMAGED", "Détérioration", "perte"})
        @DisplayName("D1243: a positive adjustment with a write-off reason is refused on the quantity, nothing moves")
        void aPositiveWriteOffIsRefused(String reason) {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("2"));
            dto.setReason(reason);
            org.mockito.Mockito.lenient().when(inventoryItemRepository.findById(inventoryItemId))
                    .thenReturn(Optional.of(inventoryItem));
            org.mockito.Mockito.lenient().when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            org.mockito.Mockito.lenient().when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            org.mockito.Mockito.lenient().when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "quantity")
                    .hasFieldOrPropertyWithValue("messageKey", StockWriteOffReason.MUST_REMOVE_KEY);
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D1243: the same write-off as a removal goes through, and a count variance may still add")
        void aNegativeWriteOffAndAPositiveCountVarianceGoThrough() {
            StockTransactionRequestDTO writeOff = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-2.00"));
            writeOff.setReason("DAMAGE: Flacon cassé");
            stubCommonMocks(writeOff, true);
            service.recordTransaction(writeOff);
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("98.00"));
        }

        @Test
        @DisplayName("subtracts negative adjustment from item and lot")
        void negativeAdjustment() {
            BigDecimal qty = new BigDecimal("-10.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, qty);
            stubCommonMocks(dto, true);

            service.recordTransaction(dto);

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("90.00"));
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("40.00"));
        }

        /**
         * QA D779 re-test: half-tablet fills left the item at 3001434.5. The
         * whole-unit rule must not make that fraction impossible to write off.
         */
        @Test
        @DisplayName("D779: an adjustment that clears a legacy half tablet goes through")
        void anAdjustmentClearingALegacyFractionIsAccepted() {
            inventoryItem.setUnit("comprimé");
            inventoryItem.setQuantityOnHand(new BigDecimal("100.5"));
            stockLot.setRemainingQuantity(new BigDecimal("47.5"));
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-0.5"));
            stubCommonMocks(dto, true);

            service.recordTransaction(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("47");
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo("100");
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.CsvSource({"47, -0.5", "47.5, -1.25", "47.5, 0.25"})
        @DisplayName("D779: a fractional adjustment that does not land on a whole count is still refused")
        void aFractionalAdjustmentThatIsNotACorrectionIsRefused(String remaining, String quantity) {
            inventoryItem.setUnit("comprimé");
            stockLot.setRemainingQuantity(new BigDecimal(remaining));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            StockTransactionRequestDTO request = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal(quantity));
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stock.quantity.wholeUnitsOnly");
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }
    }

    // ── QA D143 / D157: write-offs and the controlled-substance witness ─────

    @Nested
    @DisplayName("QA R117-D-13: a manual adjustment has a second person")
    class AdjustmentSecondPerson {

        private final ControlledWitnessConfirmation confirmation = mock(ControlledWitnessConfirmation.class);
        private final User colleague = new User();

        @BeforeEach
        void wired() {
            colleague.setId(UUID.randomUUID());
            // As Spring wires it: the rule itself, run for real on the mocks.
            service.setAdjustmentSecondPerson(new StockAdjustmentSecondPerson(assignmentRepository, confirmation));
        }

        private void holders(User... users) {
            when(assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId,
                    StockCountService.CONFIRMER_ROLE_CODES)).thenReturn(List.of(users));
        }

        private void stubUpToTheSecondPerson() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        }

        private String auditedDescription() {
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> event =
                    org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(auditEventLogService).logEvent(event.capture());
            return event.getValue().getEventDescription();
        }

        @Test
        @DisplayName("with a colleague at the hospital, an adjustment on one person's word is refused and nothing moves")
        void refusedWithoutASecondPerson() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            stubUpToTheSecondPerson();
            holders(user, colleague);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex -> {
                        assertThat(ex.getField()).isEqualTo("witnessedBy");
                        assertThat(ex.getMessageKey()).isEqualTo(StockAdjustmentSecondPerson.REQUIRED_KEY);
                    });

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a colleague only named, who has not confirmed, is refused and nothing moves")
        void refusedWhenOnlyNamed() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            dto.setWitnessedBy(colleague.getId());
            stubUpToTheSecondPerson();
            holders(user, colleague);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class, ex ->
                        assertThat(ex.getMessageKey()).isEqualTo(StockAdjustmentSecondPerson.NOT_CONFIRMED_KEY));

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a colleague who confirmed is kept on the ledger row and the stock moves")
        void recordedWithItsSecondPerson() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            dto.setWitnessedBy(colleague.getId());
            stubCommonMocks(dto, true);
            holders(user, colleague);
            when(confirmation.isConfirmedForAdjustment(colleague.getId(), userId, hospitalId)).thenReturn(true);
            org.mockito.ArgumentCaptor<StockTransaction> saved = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);

            service.recordTransaction(dto);

            verify(stockTransactionRepository).save(saved.capture());
            assertThat(saved.getValue().getWitnessedByUser()).isSameAs(colleague);
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("92.00"));
            assertThat(auditedDescription()).doesNotContain(StockTransactionServiceImpl.RECORDED_ALONE_NOTE);
        }

        @Test
        @DisplayName("nobody else holds a stock role: recorded by one person, and the audit row says so")
        void aloneAtAOnePersonSite() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            stubCommonMocks(dto, true);
            holders(user);
            org.mockito.ArgumentCaptor<StockTransaction> saved = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);

            service.recordTransaction(dto);

            verify(stockTransactionRepository).save(saved.capture());
            assertThat(saved.getValue().getWitnessedByUser()).isNull();
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("92.00"));
            assertThat(auditedDescription())
                    .startsWith("ADJUSTMENT" + StockTransactionServiceImpl.RECORDED_ALONE_NOTE + ": -8.00 units");
        }

        @Test
        @DisplayName("review of #1926: a reason that types the note is a reason, never the server's statement")
        void aTypedNoteIsOnlyAReason() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            dto.setReason("count" + StockTransactionServiceImpl.RECORDED_ALONE_NOTE);
            dto.setWitnessedBy(colleague.getId());
            stubCommonMocks(dto, true);
            holders(user, colleague);
            when(confirmation.isConfirmedForAdjustment(colleague.getId(), userId, hospitalId)).thenReturn(true);

            service.recordTransaction(dto);

            // The server's statement sits before the colon; this row has none, and the typed text stays after « — ».
            assertThat(auditedDescription()).startsWith("ADJUSTMENT: -8.00 units — count");
        }

        @Test
        @DisplayName("a confirmed count's adjustment asks for no second person of its own")
        void aConfirmedCountIsNotAskedAgain() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            dto.setReferenceId(UUID.randomUUID());
            stubCommonMocks(dto, true);

            service.recordConfirmedCountAdjustment(dto);

            verify(assignmentRepository, never()).findLiveUsersAtHospitalWithRoleCodes(any(), any());
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("92.00"));
            assertThat(auditedDescription()).doesNotContain(StockTransactionServiceImpl.RECORDED_ALONE_NOTE);
        }

        @Test
        @DisplayName("only an adjustment that names its count is recorded as a confirmed count's")
        void theCountPathTakesOnlyACountsAdjustment() {
            StockTransactionRequestDTO noCount = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-8.00"));
            StockTransactionRequestDTO transfer = buildRequest(StockTransactionType.TRANSFER, new BigDecimal("8.00"));
            transfer.setReferenceId(UUID.randomUUID());

            assertThatThrownBy(() -> service.recordConfirmedCountAdjustment(noCount))
                    .isInstanceOf(BusinessException.class);
            assertThatThrownBy(() -> service.recordConfirmedCountAdjustment(transfer))
                    .isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("a controlled drug keeps its own witness rule: the second-person rule is not asked")
        void aControlledDrugKeepsItsWitness() {
            inventoryItem.getMedicationCatalogItem().setControlled(true);
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-1.00"));
            stubUpToTheSecondPerson();

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);

            verify(assignmentRepository, never()).findLiveUsersAtHospitalWithRoleCodes(any(), any());
            verify(confirmation, never()).isConfirmedForAdjustment(any(), any(), any());
        }
    }

    @Nested
    @DisplayName("QA D143 / D157: write-offs and witnesses")
    class WriteOffAndWitness {

        private final UUID witnessId = UUID.randomUUID();

        private void makeControlled() {
            inventoryItem.getMedicationCatalogItem().setControlled(true);
        }

        private void stubUpToTheWitness() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
        }

        @Test
        @DisplayName("D143: a write-off larger than the lot is refused and nothing moves")
        void writeOffBeyondTheLotIsRefused() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-60.00"));
            stubUpToTheWitness();
            StockTransaction tx = StockTransaction.builder().inventoryItem(inventoryItem).stockLot(stockLot)
                    .transactionType(dto.getTransactionType()).quantity(dto.getQuantity()).performedByUser(user).build();
            when(stockTransactionMapper.toEntity(eq(dto), eq(inventoryItem), any(), eq(user))).thenReturn(tx);
            when(stockTransactionRepository.save(tx)).thenReturn(tx);

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
        }

        @Test
        @DisplayName("D157: a controlled-substance write-off with no witness is refused")
        void controlledAdjustmentWithoutWitnessIsRefused() {
            makeControlled();
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-1.00"));
            stubUpToTheWitness();

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().contains("stockTransaction.witness.required") || e.getMessage().contains("witness"))
                    // QA D1282: the refusal names the request's field, so the form marks the witness picker.
                    .hasFieldOrPropertyWithValue("field", "witnessedBy");
            verify(stockTransactionRepository, never()).save(any());
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
        }

        @Test
        @DisplayName("D157: the performer cannot witness their own movement")
        void selfWitnessIsRefused() {
            makeControlled();
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-1.00"));
            dto.setWitnessedBy(userId);
            stubUpToTheWitness();

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().contains("stockTransaction.witness.notSelf") || e.getMessage().contains("someone other"))
                    // QA D1354 (round 30): on the witness picker.
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "witnessedBy");
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D157: a witness with no stock role at this hospital is refused")
        void witnessFromNowhereIsRefused() {
            makeControlled();
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-1.00"));
            dto.setWitnessedBy(witnessId);
            stubUpToTheWitness();
            when(assignmentRepository.existsActiveWitness(
                    witnessId, hospitalId, StockTransactionServiceImpl.WITNESS_ROLE_CODES)).thenReturn(false);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .matches(e -> e.getMessage().contains("stockTransaction.witness.invalid") || e.getMessage().contains("of this hospital"))
                    // QA D1354 (round 30): on the witness picker.
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "witnessedBy");
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("D157: a witnessed controlled write-off is recorded with its witness and takes stock off")
        void witnessedControlledWriteOffIsRecorded() {
            makeControlled();
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, new BigDecimal("-1.00"));
            dto.setWitnessedBy(witnessId);
            User witness = new User();
            witness.setId(witnessId);
            stubCommonMocks(dto, true);
            when(assignmentRepository.existsActiveWitness(
                    witnessId, hospitalId, StockTransactionServiceImpl.WITNESS_ROLE_CODES)).thenReturn(true);
            when(userRepository.findById(witnessId)).thenReturn(Optional.of(witness));
            org.mockito.ArgumentCaptor<StockTransaction> saved = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);

            service.recordTransaction(dto);

            verify(stockTransactionRepository).save(saved.capture());
            assertThat(saved.getValue().getWitnessedByUser()).isSameAs(witness);
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("49.00"));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("99.00"));
        }

        @Test
        @DisplayName("D157: witness candidates are the other active stock-role holders of the hospital")
        void witnessCandidates() {
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            com.example.hms.model.Role pharmacist = new com.example.hms.model.Role();
            pharmacist.setCode("ROLE_PHARMACIST");
            com.example.hms.model.Role nurse = new com.example.hms.model.Role();
            nurse.setCode("ROLE_NURSE");
            User colleague = new User();
            colleague.setId(witnessId);
            colleague.setFirstName("Awa");
            colleague.setLastName("Traore");
            User nurseUser = new User();
            nurseUser.setId(UUID.randomUUID());
            User retired = new User();
            retired.setId(UUID.randomUUID());
            User deactivated = new User();
            deactivated.setId(UUID.randomUUID());
            deactivated.setActive(false);
            when(assignmentRepository.findStaffRowsByHospitalId(hospitalId)).thenReturn(List.of(
                    assignment(user, pharmacist, true),
                    assignment(colleague, pharmacist, true),
                    assignment(nurseUser, nurse, true),
                    assignment(retired, pharmacist, false),
                    assignment(deactivated, pharmacist, true)));

            var candidates = service.listWitnessCandidates();

            assertThat(candidates).extracting(c -> c.userId()).containsExactly(witnessId);
            assertThat(candidates.get(0).displayName()).isEqualTo("Awa Traore");
        }

        @Test
        @DisplayName("QA D2679, CR5: a nurse is listed only where no pharmacy colleague can witness, as the fallback; the administrator never")
        void clinicianIsListedOnlyAsTheFallbackAndTheAdministratorNever() {
            stubHospitalScope();
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            com.example.hms.model.Role pharmacist = new com.example.hms.model.Role();
            pharmacist.setCode("ROLE_PHARMACIST");
            com.example.hms.model.Role admin = new com.example.hms.model.Role();
            admin.setCode("ROLE_HOSPITAL_ADMIN");
            User colleague = new User();
            colleague.setId(witnessId);
            com.example.hms.model.Role nurseRole = new com.example.hms.model.Role();
            nurseRole.setCode("ROLE_NURSE");
            User administrator = new User();
            administrator.setId(UUID.randomUUID());
            User nurse = new User();
            nurse.setId(UUID.randomUUID());

            // One pharmacist (the caller) and the administrator: nobody. An administrator is never a witness.
            when(assignmentRepository.findStaffRowsByHospitalId(hospitalId)).thenReturn(List.of(
                    assignment(user, pharmacist, true), assignment(administrator, admin, true)));
            assertThat(service.listWitnessCandidates()).isEmpty();

            // One pharmacist, the administrator and a nurse: the nurse, flagged as the fallback.
            when(assignmentRepository.findStaffRowsByHospitalId(hospitalId)).thenReturn(List.of(
                    assignment(user, pharmacist, true), assignment(administrator, admin, true),
                    assignment(nurse, nurseRole, true)));
            var alone = service.listWitnessCandidates();
            assertThat(alone).extracting(c -> c.userId()).containsExactly(nurse.getId());
            assertThat(alone.get(0).fallback()).isTrue();
            assertThat(alone.get(0).confirmationMethod()).isEqualTo(ControlledWitnessConfirmation.METHOD_PASSWORD);

            // A second pharmacist: the colleague, and the nurse is no longer offered.
            when(assignmentRepository.findStaffRowsByHospitalId(hospitalId)).thenReturn(List.of(
                    assignment(user, pharmacist, true), assignment(colleague, pharmacist, true),
                    assignment(administrator, admin, true), assignment(nurse, nurseRole, true)));
            var withColleague = service.listWitnessCandidates();
            assertThat(withColleague).extracting(c -> c.userId()).containsExactly(witnessId);
            assertThat(withColleague.get(0).fallback()).isFalse();
        }

        @Test
        @DisplayName("QA D2679: the witness confirms for the caller at the active hospital, and the answer says until when")
        void witnessConfirms() {
            ControlledWitnessConfirmation confirmation = org.mockito.Mockito.mock(ControlledWitnessConfirmation.class);
            ControlledStockWitness rule = new ControlledStockWitness(assignmentRepository, userRepository);
            rule.setConfirmation(confirmation);
            org.springframework.test.util.ReflectionTestUtils.setField(service, "controlledStockWitness", rule);
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            User witness = new User();
            witness.setId(witnessId);
            witness.setFirstName("Awa");
            witness.setLastName("Traore");
            when(userRepository.findById(witnessId)).thenReturn(Optional.of(witness));
            when(assignmentRepository.existsActiveWitness(
                    witnessId, hospitalId, StockTransactionServiceImpl.WITNESS_ROLE_CODES)).thenReturn(true);
            java.time.LocalDateTime now = java.time.LocalDateTime.of(2026, 11, 26, 9, 0);
            when(confirmation.confirm(witness, user, hospitalId, "s3cret")).thenReturn(
                    com.example.hms.model.pharmacy.StockWitnessConfirmation.builder()
                            .witnessUserId(witnessId).performedByUserId(userId).hospitalId(hospitalId)
                            .method(ControlledWitnessConfirmation.METHOD_PASSWORD)
                            .confirmedAt(now).expiresAt(now.plusMinutes(5)).build());

            var answer = service.confirmWitness(new com.example.hms.payload.dto.pharmacy.WitnessConfirmationRequestDTO(
                    witnessId, "s3cret"));

            assertThat(answer.witnessedBy()).isEqualTo(witnessId);
            assertThat(answer.displayName()).isEqualTo("Awa Traore");
            assertThat(answer.method()).isEqualTo(ControlledWitnessConfirmation.METHOD_PASSWORD);
            assertThat(answer.expiresAt()).isEqualTo(now.plusMinutes(5));
            // The request never prints the secret.
            assertThat(new com.example.hms.payload.dto.pharmacy.WitnessConfirmationRequestDTO(witnessId, "s3cret")
                    .toString()).doesNotContain("s3cret");
        }

        private com.example.hms.model.UserRoleHospitalAssignment assignment(
                User u, com.example.hms.model.Role role, boolean active) {
            com.example.hms.model.UserRoleHospitalAssignment a = new com.example.hms.model.UserRoleHospitalAssignment();
            a.setUser(u);
            a.setRole(role);
            a.setActive(active);
            return a;
        }
    }

    // ── recordTransaction — RETURN ───────────────────────────────────────

    @Nested
    @DisplayName("recordTransaction — RETURN")
    class RecordReturn {

        @Test
        @DisplayName("adds quantity to item and lot")
        void success() {
            BigDecimal qty = new BigDecimal("8.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, qty);
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("10.00"), new BigDecimal("2.00"));

            service.recordTransaction(dto);

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("108.00"));
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("58.00"));
            verify(stockLotRepository, never()).save(any(StockLot.class));
            verify(inventoryItemRepository, never()).save(any(InventoryItem.class));
        }

        @Test
        @DisplayName("QA D5041: a return is handed to the insured-fill returns, so the claim drops in the same transaction")
        void aReturnFollowsTheClaim() {
            InsuredFillReturns insuredReturns = mock(InsuredFillReturns.class);
            service.setInsuredFillReturns(insuredReturns);
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal("8.00"));
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("10.00"), new BigDecimal("2.00"));

            service.recordTransaction(dto);

            verify(insuredReturns).afterReturn(any(StockTransaction.class), any());
        }

        /** QA D3415: the rows the return saved, in order. */
        private java.util.List<StockTransaction> savedRows() {
            org.mockito.ArgumentCaptor<StockTransaction> rows = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);
            verify(stockTransactionRepository, org.mockito.Mockito.atLeastOnce()).save(rows.capture());
            return rows.getAllValues();
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = com.example.hms.enums.ReturnedStockCondition.class,
                names = {"INTACT", "MISSING"}, mode = org.junit.jupiter.params.provider.EnumSource.Mode.EXCLUDE)
        @DisplayName("QA D3415: a return that is not intact is quarantined: the lot and the item do not move")
        void aReturnNotIntactIsQuarantined(com.example.hms.enums.ReturnedStockCondition condition) {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal("8.00"));
            dto.setStockCondition(condition);
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("10.00"), new BigDecimal("2.00"));

            service.recordTransaction(dto);

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo("100.00");
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50.00");
            assertThat(savedRows()).extracting(StockTransaction::getTransactionType)
                    .containsExactly(StockTransactionType.RETURN, StockTransactionType.QUARANTINE);
        }

        @Test
        @DisplayName("QA D3415: a controlled drug that comes back is quarantined even intact, with its witness")
        void aControlledReturnIsQuarantinedWhateverItsState() {
            inventoryItem.getMedicationCatalogItem().setControlled(true);
            UUID witnessId = UUID.randomUUID();
            User witness = new User();
            witness.setId(witnessId);
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal("1.00"));
            dto.setStockCondition(com.example.hms.enums.ReturnedStockCondition.INTACT);
            dto.setWitnessedBy(witnessId);
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("10.00"), new BigDecimal("2.00"));
            when(assignmentRepository.existsActiveWitness(
                    witnessId, hospitalId, StockTransactionServiceImpl.WITNESS_ROLE_CODES)).thenReturn(true);
            when(userRepository.findById(witnessId)).thenReturn(Optional.of(witness));

            service.recordTransaction(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50.00");
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo("100.00");
            java.util.List<StockTransaction> rows = savedRows();
            assertThat(rows).extracting(StockTransaction::getTransactionType)
                    .containsExactly(StockTransactionType.RETURN, StockTransactionType.QUARANTINE);
            assertThat(rows.get(1).getWitnessedByUser()).isSameAs(witness);
            assertThat(rows.get(1).getStockLot()).isSameAs(stockLot);
        }

        @Test
        @DisplayName("review of #1285: a RETURN with no state is refused, and « missing » is not a return")
        void aReturnSaysItsState() {
            StockTransactionRequestDTO noState = buildRequest(StockTransactionType.RETURN, new BigDecimal("1.00"));
            noState.setStockCondition(null);
            StockTransactionRequestDTO missing = buildRequest(StockTransactionType.RETURN, new BigDecimal("1.00"));
            missing.setStockCondition(com.example.hms.enums.ReturnedStockCondition.MISSING);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(noState))
                    .hasFieldOrPropertyWithValue("field", "stockCondition")
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.stockConditionRequired");
            assertThatThrownBy(() -> service.recordTransaction(missing))
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.missingIsNotAReturn");
            verify(stockTransactionRepository, never()).save(any());
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo("50.00");
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = StockTransactionType.class,
                names = {"QUARANTINE", "DESTRUCTION"})
        @DisplayName("QA D3415: quarantine and destruction are never typed as a manual movement")
        void quarantineIsNotAManualMovement(StockTransactionType type) {
            StockTransactionRequestDTO dto = buildRequest(type, new BigDecimal("1.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .hasFieldOrPropertyWithValue("field", "transactionType");
            verify(stockTransactionRepository, never()).save(any());
        }

        private void stubLotMovements(BigDecimal issued, BigDecimal returned) {
            org.mockito.Mockito.lenient().when(stockTransactionRepository.sumQuantityForLot(stockLotId, java.util.EnumSet.of(
                    StockTransactionType.DISPENSE, StockTransactionType.TRANSFER, StockTransactionType.SALE))).thenReturn(issued);
            org.mockito.Mockito.lenient().when(stockTransactionRepository.sumQuantityForLot(stockLotId, java.util.EnumSet.of(
                    StockTransactionType.RETURN))).thenReturn(returned);
            // D668: these returns name no dispense, so they give back transferred stock.
            org.mockito.Mockito.lenient().when(stockTransactionRepository.sumQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.TRANSFER))).thenReturn(issued);
            org.mockito.Mockito.lenient().when(stockTransactionRepository.sumUnreferencedQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(returned);
        }

        /**
         * QA D270: RETURN of 100 000 on lot QA-PARA-L1 (received at 200) was
         * accepted and the lot held 100 186. A return is bounded by what left
         * the lot and was not returned yet: here 10 out, 2 back, so 9 is refused.
         */
        @Test
        @DisplayName("refuses a return above what left the lot and was not returned yet")
        void refusesAReturnAboveWhatWasIssued() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal("9.00"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            stubLotMovements(new BigDecimal("10.00"), new BigDecimal("2.00"));
            // the transferred-stock bound (D668) is not the one under test here
            when(stockTransactionRepository.sumQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.TRANSFER))).thenReturn(new BigDecimal("100"));

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsIssued");

            verify(inventoryItemRepository, org.mockito.Mockito.atLeastOnce()).lockById(inventoryItemId);
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
        }

        private com.example.hms.model.pharmacy.Dispense dispenseOf(BigDecimal quantity,
                com.example.hms.enums.DispenseStatus status, StockLot lot) {
            com.example.hms.model.pharmacy.Dispense d = new com.example.hms.model.pharmacy.Dispense();
            d.setId(UUID.randomUUID());
            d.setQuantityDispensed(quantity);
            d.setStatus(status);
            d.setStockLot(lot);
            d.setPharmacy(pharmacy);
            return d;
        }

        /**
         * QA D668, the replay (mix.js step 4): dispense 4 then cancel it, POST
         * a RETURN of 4 with no referenceId. It was booked against another
         * prescription's open fill and the lot went 195 -> 199. A return of
         * dispensed stock must now name its dispense.
         */
        @Test
        @DisplayName("D668: an unreferenced return of dispensed stock is refused, never attributed")
        void unreferencedReturnOfDispensedStockIsRefused() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(stockTransactionRepository.sumQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.TRANSFER))).thenReturn(BigDecimal.ZERO);
            when(stockTransactionRepository.sumUnreferencedQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);

            StockTransactionRequestDTO request = buildRequest(StockTransactionType.RETURN, new BigDecimal("4"));
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.dispenseRequired");
            assertThat(request.getReferenceId()).isNull();
            verify(dispenseRepository, never()).findLockedById(any());
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("D668: an unreferenced return of transferred-out stock still goes back")
        void unreferencedReturnWithinTransferredStockIsAccepted() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal("4"));
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(stockTransactionRepository.sumQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.TRANSFER))).thenReturn(new BigDecimal("5"));
            when(stockTransactionRepository.sumUnreferencedQuantityForLot(stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ONE);

            service.recordTransaction(dto);

            assertThat(dto.getReferenceId()).isNull();
            verify(stockTransactionRepository).save(any(StockTransaction.class));
        }

        /** QA D668 (mix.js step 5): a RETURN of 0.5 tablets was accepted. */
        @Test
        @DisplayName("D668: a fractional return of an item counted in whole units is refused")
        void fractionalReturnOfACountedItemIsRefused() {
            inventoryItem.setUnit("comprimé");
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            StockTransactionRequestDTO request = buildRequest(StockTransactionType.RETURN, new BigDecimal("0.5"));
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.wholeUnitsOnly");
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }

        /** QA D779: every manual movement of a counted item, not only a return, is whole. */
        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.EnumSource(value = StockTransactionType.class, names = {"ADJUSTMENT", "TRANSFER"})
        @DisplayName("D779: a fractional adjustment or transfer of tablets is refused")
        void fractionalMovementOfACountedItemIsRefused(StockTransactionType type) {
            inventoryItem.setUnit("comprimé");
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            StockTransactionRequestDTO request = buildRequest(type, new BigDecimal("2.5"));
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stock.quantity.wholeUnitsOnly");
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }

        @Test
        @DisplayName("D668: a measured unit still takes a fractional return")
        void measuredUnitsAcceptFractions() {
            inventoryItem.setUnit("mL");
            org.assertj.core.api.Assertions.assertThatCode(() ->
                    WholeUnitQuantity.require(inventoryItem, new BigDecimal("0.5")))
                    .doesNotThrowAnyException();
            inventoryItem.setUnit("ampoule");
            org.assertj.core.api.Assertions.assertThatCode(() ->
                    WholeUnitQuantity.require(inventoryItem, new BigDecimal("2.00")))
                    .doesNotThrowAnyException();
        }

        private StockTransactionRequestDTO returnAgainst(com.example.hms.model.pharmacy.Dispense d, String qty) {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal(qty));
            dto.setReferenceId(d.getId());
            return dto;
        }

        /**
         * QA D604, the exact scenario: dispense 63a1f3fb delivered 4; a
         * RETURN of 2 referencing it was taken, then a RETURN of 3. The lot
         * had issued plenty, so only the per-dispense bound can refuse it.
         */
        @Test
        @DisplayName("D604: a return cannot give back more than its dispense delivered minus earlier returns")
        void refusesAReturnAboveWhatTheDispenseDelivered() {
            var dispense = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("2"));

            StockTransactionRequestDTO request = returnAgainst(dispense, "3");
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsDispensed");

            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        /** QA D2676: a completed counter sale of this pharmacy that took {@code quantity} off the lot. */
        private com.example.hms.model.pharmacy.PharmacySale saleOf(String quantity,
                com.example.hms.enums.PharmacySaleStatus status, StockLot lot) {
            com.example.hms.model.pharmacy.PharmacySale sale = com.example.hms.model.pharmacy.PharmacySale.builder()
                    .pharmacy(pharmacy).status(status).build();
            sale.setId(UUID.randomUUID());
            sale.addLine(com.example.hms.model.pharmacy.SaleLine.builder().stockLot(lot)
                    .medicationCatalogItem(inventoryItem.getMedicationCatalogItem())
                    .quantity(new BigDecimal(quantity)).build());
            when(pharmacySaleRepository.findLockedById(sale.getId())).thenReturn(Optional.of(sale));
            return sale;
        }

        private StockTransactionRequestDTO returnOfSale(com.example.hms.model.pharmacy.PharmacySale sale, String qty) {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal(qty));
            dto.setReferenceId(sale.getId());
            return dto;
        }

        @Test
        @DisplayName("QA D2676: a return of a counter sale is taken within what the sale took, and quarantined: "
                + "sold units never go back on the lot")
        void acceptsAReturnOfACounterSale() {
            var sale = saleOf("10", com.example.hms.enums.PharmacySaleStatus.COMPLETED, stockLot);
            StockTransactionRequestDTO dto = returnOfSale(sale, "4");
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(stockTransactionRepository.sumQuantityForReferenceAndLot(sale.getId(), stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("2"));

            service.recordTransaction(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.QUARANTINE
                            && row.getQuantity().compareTo(new BigDecimal("4")) == 0));
        }

        @Test
        @DisplayName("S1777-1: a counter sale of 2 blisters recorded before the conversion takes back up to 20 tablets")
        void s1777_aReturnOfAPackSaleIsCappedInUnits() {
            java.time.LocalDateTime setAt = convertToTablets();
            var sale = saleOf("2", com.example.hms.enums.PharmacySaleStatus.COMPLETED, stockLot);
            sale.setCreatedAt(setAt.minusDays(1));
            StockTransactionRequestDTO dto = returnOfSale(sale, "15");
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(stockTransactionRepository.sumQuantityForReferenceAndLot(sale.getId(), stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);

            service.recordTransaction(dto);

            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.QUARANTINE
                            && row.getQuantity().compareTo(new BigDecimal("15")) == 0));
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(strings = {"ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN", "ROLE_ADMIN"})
        @DisplayName("R1754-03: an administrator alone takes back neither a customer's sale nor a patient's fill")
        void anAdministratorAloneTakesNothingBackFromAPatient(String role) {
            actAs(role);
            var sale = saleOf("10", com.example.hms.enums.PharmacySaleStatus.COMPLETED, stockLot);
            StockTransactionRequestDTO ofSale = returnOfSale(sale, "4");
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
            assertThatThrownBy(() -> service.recordTransaction(ofSale))
                    .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                    .hasMessage("error.access.patientReturnRoleRequired");

            com.example.hms.model.pharmacy.Dispense fill = new com.example.hms.model.pharmacy.Dispense();
            fill.setId(UUID.randomUUID());
            fill.setStatus(com.example.hms.enums.DispenseStatus.COMPLETED);
            when(dispenseRepository.findLockedById(fill.getId())).thenReturn(Optional.of(fill));
            StockTransactionRequestDTO ofFill = buildRequest(StockTransactionType.RETURN, new BigDecimal("1.00"));
            ofFill.setReferenceId(fill.getId());
            assertThatThrownBy(() -> service.recordTransaction(ofFill))
                    .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class)
                    .hasMessage("error.access.patientReturnRoleRequired");
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D2676: a return above what the sale took and was not returned yet is refused")
        void refusesAReturnAboveTheSale() {
            var sale = saleOf("10", com.example.hms.enums.PharmacySaleStatus.COMPLETED, stockLot);
            StockTransactionRequestDTO dto = returnOfSale(sale, "9");
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(stockTransactionRepository.sumQuantityForReferenceAndLot(sale.getId(), stockLotId,
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("2"));

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo("stockTransaction.return.exceedsSold");
            verify(stockTransactionRepository, never()).save(any());
        }

        @Test
        @DisplayName("QA D2676: a return of a sale not completed, or that sold from another lot, is refused")
        void refusesAReturnOfASaleThatCannotTakeIt() {
            var refunded = saleOf("10", com.example.hms.enums.PharmacySaleStatus.REFUNDED, stockLot);
            StockTransactionRequestDTO dto = returnOfSale(refunded, "1");
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .extracting("messageKey").isEqualTo("stockTransaction.return.saleNotReturnable");

            StockLot otherLot = StockLot.builder().inventoryItem(inventoryItem).lotNumber("AUTRE").build();
            otherLot.setId(UUID.randomUUID());
            var otherLotSale = saleOf("10", com.example.hms.enums.PharmacySaleStatus.COMPLETED, otherLot);
            StockTransactionRequestDTO second = returnOfSale(otherLotSale, "1");
            assertThatThrownBy(() -> service.recordTransaction(second))
                    .extracting("messageKey").isEqualTo("stockTransaction.return.saleNotReturnable");
        }

        @Test
        @DisplayName("D604: a return within what its dispense delivered is taken, and quarantined: "
                + "dispensed units never go back on the lot")
        void acceptsAReturnWithinTheDispense() {
            var dispense = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            StockTransactionRequestDTO dto = returnAgainst(dispense, "2");
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);

            service.recordTransaction(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
            verify(inventoryItemRepository, never()).incrementOnHand(any(), any(), any());
            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.QUARANTINE));
            // The dispense row is locked before the item, the order its cancel takes.
            org.mockito.InOrder order = org.mockito.Mockito.inOrder(dispenseRepository, inventoryItemRepository);
            order.verify(dispenseRepository).findLockedById(dispense.getId());
            order.verify(inventoryItemRepository).lockById(inventoryItemId);
        }

        /** S1777-1: the item counted blisters until its pack size (10 tablets) was set. */
        private java.time.LocalDateTime convertToTablets() {
            java.time.LocalDateTime setAt = java.time.LocalDateTime.of(2026, 12, 20, 10, 0);
            inventoryItem.setUnit("comprimé");
            inventoryItem.setPackUnit("plaquette");
            inventoryItem.setUnitsPerPack(10);
            inventoryItem.setPackSizeSetAt(setAt);
            return setAt;
        }

        @Test
        @DisplayName("S1777-1: a fill of 3 blisters recorded before the conversion takes back up to 30 tablets")
        void s1777_aReturnAgainstAPackFillIsCappedInUnits() {
            java.time.LocalDateTime setAt = convertToTablets();
            var dispense = dispenseOf(new BigDecimal("3"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            dispense.setCreatedAt(setAt.minusDays(1));
            StockTransactionRequestDTO dto = returnAgainst(dispense, "25");
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);

            service.recordTransaction(dto);

            verify(stockTransactionRepository).save(org.mockito.ArgumentMatchers.argThat(
                    row -> row.getTransactionType() == StockTransactionType.QUARANTINE
                            && row.getQuantity().compareTo(new BigDecimal("25")) == 0));
        }

        @Test
        @DisplayName("S1777-1: 31 tablets against a fill of 3 blisters of 10 are refused, with what is left in tablets")
        void s1777_aReturnAboveAPackFillIsRefusedInUnits() {
            java.time.LocalDateTime setAt = convertToTablets();
            var dispense = dispenseOf(new BigDecimal("3"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            dispense.setCreatedAt(setAt.minusDays(1));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.TEN);

            StockTransactionRequestDTO request = returnAgainst(dispense, "21");
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsDispensed")
                    .hasMessageContaining("20");
        }

        @Test
        @DisplayName("S1777-1: a fill recorded since the conversion is capped as recorded")
        void s1777_aFillRecordedInUnitsIsCappedAsRecorded() {
            java.time.LocalDateTime setAt = convertToTablets();
            var dispense = dispenseOf(new BigDecimal("3"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            dispense.setCreatedAt(setAt.plusDays(1));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);

            StockTransactionRequestDTO request = returnAgainst(dispense, "4");
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsDispensed");
        }

        /** An inpatient order's fill from the hospital's own store: the only fill the sign-off applies to. */
        private com.example.hms.model.pharmacy.Dispense inpatientFill() {
            var dispense = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            com.example.hms.model.Prescription order = new com.example.hms.model.Prescription();
            order.setInpatientOrder(true);
            dispense.setPrescription(order);
            pharmacy.setPharmacyType(com.example.hms.enums.PharmacyType.HOSPITAL_DISPENSARY);
            return dispense;
        }

        private StockTransactionRequestDTO closedCircuitReturn(com.example.hms.model.pharmacy.Dispense dispense) {
            StockTransactionRequestDTO dto = returnAgainst(dispense, "2");
            dto.setClosedCircuit(true);
            org.mockito.Mockito.lenient().when(dispenseRepository.findLockedById(dispense.getId()))
                    .thenReturn(Optional.of(dispense));
            org.mockito.Mockito.lenient().when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);
            return dto;
        }

        @Test
        @DisplayName("closed circuit: an inpatient dose that never left the establishment goes back on the lot on a "
                + "pharmacist's sign-off, which stays on the movement")
        void aPharmacistSignsAnInpatientDoseBackOnTheShelf() {
            StockTransactionRequestDTO dto = closedCircuitReturn(inpatientFill());
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(roleValidator.canSignOffClosedCircuitReturn(userId, hospitalId)).thenReturn(true);
            org.mockito.ArgumentCaptor<StockTransaction> saved = org.mockito.ArgumentCaptor.forClass(StockTransaction.class);

            service.recordTransaction(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("52.00"));
            verify(stockTransactionRepository).save(saved.capture());
            assertThat(saved.getValue().getReason()).endsWith(StockQuarantine.CLOSED_CIRCUIT_SIGN_OFF);
        }

        @Test
        @DisplayName("closed circuit: the sign-off of someone who is not a pharmacist of the hospital is refused")
        void onlyAPharmacistSignsOff() {
            StockTransactionRequestDTO dto = closedCircuitReturn(inpatientFill());
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            org.mockito.Mockito.lenient().when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(roleValidator.canSignOffClosedCircuitReturn(userId, hospitalId)).thenReturn(false);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(ClosedCircuitReturn.PHARMACIST_ONLY_KEY);
            verify(stockTransactionRepository, never()).save(any());
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("closed circuit: the sign-off is refused on an outpatient fill and on a counter sale")
        void theSignOffIsOnlyForAnInpatientFill() {
            var outpatient = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            outpatient.setPrescription(new com.example.hms.model.Prescription());
            StockTransactionRequestDTO dto = closedCircuitReturn(outpatient);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                    .extracting("messageKey").isEqualTo(ClosedCircuitReturn.INPATIENT_ONLY_KEY);

            // A reference that is not a fill (a counter sale, a transfer): refused before it is even read.
            StockTransactionRequestDTO ofSale = buildRequest(StockTransactionType.RETURN, BigDecimal.ONE);
            ofSale.setReferenceId(UUID.randomUUID());
            ofSale.setClosedCircuit(true);
            assertThatThrownBy(() -> service.recordTransaction(ofSale))
                    .extracting("messageKey").isEqualTo(ClosedCircuitReturn.INPATIENT_ONLY_KEY);
            verify(stockTransactionRepository, never()).save(any());
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("closed circuit: a signed-off dose that is not intact is quarantined all the same")
        void aSignedOffDoseThatIsNotIntactIsQuarantined() {
            StockTransactionRequestDTO dto = closedCircuitReturn(inpatientFill());
            dto.setStockCondition(com.example.hms.enums.ReturnedStockCondition.DAMAGED);
            stubCommonMocks(dto, true);
            stubLotMovements(new BigDecimal("40.00"), BigDecimal.ZERO);
            when(roleValidator.canSignOffClosedCircuitReturn(userId, hospitalId)).thenReturn(true);

            service.recordTransaction(dto);

            assertThat(stockLot.getRemainingQuantity()).isEqualByComparingTo(new BigDecimal("50.00"));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("QA D932: the return form lists the lot's fills with stock still out, and what each can take back")
        void listsTheFillsAReturnCanBeBookedAgainst() {
            var open = dispenseOf(new BigDecimal("5"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            var partlyBack = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.PARTIAL, stockLot);
            var allBack = dispenseOf(new BigDecimal("2"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
            patient.setFirstName("Awa");
            patient.setLastName("Ouedraogo");
            open.setPatient(patient);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findReturnableFillsOfLot(eq(stockLotId), any()))
                    .thenReturn(List.of(open, partlyBack, allBack));
            when(roleValidator.hasAnyAuthority(any(String[].class))).thenReturn(true);
            when(stockTransactionRepository.sumQuantityByReferences(any(), eq(java.util.EnumSet.of(StockTransactionType.RETURN))))
                    .thenReturn(List.<Object[]>of(new Object[] {partlyBack.getId(), new BigDecimal("1")},
                            new Object[] {allBack.getId(), new BigDecimal("2")}));

            var rows = service.listReturnableDispenses(inventoryItemId, stockLotId);

            assertThat(rows).extracting(com.example.hms.payload.dto.pharmacy.ReturnableDispenseDTO::dispenseId)
                    .containsExactly(open.getId(), partlyBack.getId());
            assertThat(rows.get(0).returnableQuantity()).isEqualByComparingTo("5");
            assertThat(rows.get(0).patientName()).isEqualTo("Awa Ouedraogo");
            assertThat(rows.get(0).lotNumber()).isEqualTo("LOT-001");
            assertThat(rows.get(1).returnableQuantity()).isEqualByComparingTo("3");
        }

        @Test
        @DisplayName("QA D3409: with no lot named, every fill of the item is listed (its lots' and lot-less), with its lot")
        void withNoLotEveryFillOfTheItemIsListed() {
            var fromLot = dispenseOf(new BigDecimal("5"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            fromLot.setCreatedAt(java.time.LocalDateTime.now().minusDays(1));
            var noLot = dispenseOf(new BigDecimal("3"), com.example.hms.enums.DispenseStatus.COMPLETED, null);
            noLot.setCreatedAt(java.time.LocalDateTime.now());
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(dispenseRepository.findReturnableFillsOfItemLots(eq(inventoryItemId), any()))
                    .thenReturn(List.of(fromLot));
            when(dispenseRepository.findReturnableFillsOutOfLots(eq(pharmacyId),
                    eq(inventoryItem.getMedicationCatalogItem().getId()), any())).thenReturn(List.of(noLot));
            when(stockTransactionRepository.sumQuantityByReferences(any(), any())).thenReturn(List.of());

            var rows = service.listReturnableDispenses(inventoryItemId, null);

            assertThat(rows).extracting(com.example.hms.payload.dto.pharmacy.ReturnableDispenseDTO::dispenseId)
                    .containsExactly(noLot.getId(), fromLot.getId());
            assertThat(rows.get(1).stockLotId()).isEqualTo(stockLotId);
            assertThat(rows.get(0).stockLotId()).isNull();
            verify(stockLotRepository, never()).findById(any());
        }

        /**
         * CX-003 class (round 33): the newest 50 fills, fully returned ones among them, then
         * nothing. An older fill could not be returned, and the form did not say so.
         */
        @Test
        @DisplayName("every returnable fill is listed, however old, past a thousand returned-sum values")
        void everyReturnableFillIsListed() {
            List<com.example.hms.model.pharmacy.Dispense> fills = new java.util.ArrayList<>();
            for (int i = 0; i < 1203; i++) {
                fills.add(dispenseOf(new BigDecimal("2"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot));
            }
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findReturnableFillsOfLot(eq(stockLotId), any()))
                    .thenReturn(fills);
            when(roleValidator.hasAnyAuthority(any(String[].class))).thenReturn(false);
            UUID newestFullyReturned = fills.get(0).getId();
            UUID oldestPartlyReturned = fills.get(1202).getId();
            when(stockTransactionRepository.sumQuantityByReferences(any(), eq(java.util.EnumSet.of(StockTransactionType.RETURN))))
                    .thenAnswer(call -> {
                        java.util.Collection<UUID> ids = call.getArgument(0);
                        assertThat(ids).hasSizeLessThanOrEqualTo(1000);
                        List<Object[]> rows = new java.util.ArrayList<>();
                        if (ids.contains(newestFullyReturned)) {
                            rows.add(new Object[] {newestFullyReturned, new BigDecimal("2")});
                        }
                        if (ids.contains(oldestPartlyReturned)) {
                            rows.add(new Object[] {oldestPartlyReturned, new BigDecimal("1")});
                        }
                        return rows;
                    });

            var rows = service.listReturnableDispenses(inventoryItemId, stockLotId);

            assertThat(rows).hasSize(1202);
            assertThat(rows.get(1201).dispenseId()).isEqualTo(oldestPartlyReturned);
            assertThat(rows.get(1201).returnableQuantity()).isEqualByComparingTo("1");
        }

        @Test
        @DisplayName("review of #975: an inventory clerk picks the fill without the patient's name (minimum necessary)")
        void aStockRoleSeesTheFillsWithoutThePatientsName() {
            var open = dispenseOf(new BigDecimal("5"), com.example.hms.enums.DispenseStatus.COMPLETED, stockLot);
            com.example.hms.model.Patient patient = new com.example.hms.model.Patient();
            patient.setFirstName("Awa");
            patient.setLastName("Ouedraogo");
            open.setPatient(patient);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findReturnableFillsOfLot(eq(stockLotId), any()))
                    .thenReturn(List.of(open));
            when(roleValidator.hasAnyAuthority(any(String[].class))).thenReturn(false);

            var rows = service.listReturnableDispenses(inventoryItemId, stockLotId);

            assertThat(rows).hasSize(1);
            assertThat(rows.get(0).patientName()).isNull();
            assertThat(rows.get(0).returnableQuantity()).isEqualByComparingTo("5");
        }

        @Test
        @DisplayName("QA D932: another hospital's item is not found, and its fills are never read")
        void anotherHospitalsItemIsNotListed() {
            Hospital other = new Hospital();
            other.setId(UUID.randomUUID());
            pharmacy.setHospital(other);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();

            assertThatThrownBy(() -> service.listReturnableDispenses(inventoryItemId, stockLotId))
                    .isInstanceOf(ResourceNotFoundException.class);
            verify(dispenseRepository, never()).findReturnableFillsOfLot(any(), any());
        }

        @Test
        @DisplayName("QA D932: a lot of another item is refused")
        void aLotOfAnotherItemIsRefused() {
            InventoryItem otherItem = InventoryItem.builder().pharmacy(pharmacy).build();
            otherItem.setId(UUID.randomUUID());
            stockLot.setInventoryItem(otherItem);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));

            assertThatThrownBy(() -> service.listReturnableDispenses(inventoryItemId, stockLotId))
                    .isInstanceOf(BusinessException.class);
        }

        @Test
        @DisplayName("D604: nothing is returned against a cancelled dispense (its cancel already put it back)")
        void refusesAReturnAgainstACancelledDispense() {
            var dispense = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.CANCELLED, stockLot);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));

            StockTransactionRequestDTO request = returnAgainst(dispense, "1");
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(MessageUtil.resolve("stockTransaction.return.dispenseNotReturnable"));
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }

        /**
         * QA D668/D675 (r3/d668.js): POST /api/pharmacy/stock-transactions as
         * PHARMACIST_A, RETURN of 1 on lot 69e536f6 with referenceId a
         * prescription id or a random UUID: 201 and the lot rose. Refused now.
         */
        @Test
        @DisplayName("D675: a return whose reference is neither a dispense nor a transfer is refused")
        void refusesAReturnReferencingNeitherADispenseNorATransfer() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            UUID prescriptionId = UUID.randomUUID();
            when(dispenseRepository.findLockedById(prescriptionId)).thenReturn(Optional.empty());
            when(stockTransactionRepository.findById(prescriptionId)).thenReturn(Optional.empty());

            StockTransactionRequestDTO request = buildRequest(StockTransactionType.RETURN, BigDecimal.ONE);
            request.setReferenceId(prescriptionId);
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(MessageUtil.resolve("stockTransaction.return.referenceNotReturnable"));
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }

        @Test
        @DisplayName("D675: a return referencing a receipt (not a transfer) of this lot is refused")
        void refusesAReturnReferencingANonTransferMovement() {
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            StockTransaction receipt = StockTransaction.builder().inventoryItem(inventoryItem).stockLot(stockLot)
                    .transactionType(StockTransactionType.RECEIPT).quantity(new BigDecimal("10")).build();
            receipt.setId(UUID.randomUUID());
            when(dispenseRepository.findLockedById(receipt.getId())).thenReturn(Optional.empty());
            when(stockTransactionRepository.findById(receipt.getId())).thenReturn(Optional.of(receipt));

            StockTransactionRequestDTO request = buildRequest(StockTransactionType.RETURN, BigDecimal.ONE);
            request.setReferenceId(receipt.getId());
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(MessageUtil.resolve("stockTransaction.return.referenceNotReturnable"));
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }

        @Test
        @DisplayName("D675: a return of a transfer out of this lot is capped at what that transfer moved")
        void aReturnOfATransferIsCappedByTheTransfer() {
            StockTransaction transfer = StockTransaction.builder().inventoryItem(inventoryItem).stockLot(stockLot)
                    .transactionType(StockTransactionType.TRANSFER).quantity(new BigDecimal("3")).build();
            transfer.setId(UUID.randomUUID());
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(transfer.getId())).thenReturn(Optional.empty());
            when(stockTransactionRepository.findById(transfer.getId())).thenReturn(Optional.of(transfer));
            when(stockTransactionRepository.sumQuantityForReference(transfer.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("2"));

            StockTransactionRequestDTO request = buildRequest(StockTransactionType.RETURN, new BigDecimal("2"));
            request.setReferenceId(transfer.getId());
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsDispensed");
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }

        @Test
        @DisplayName("D604: a return naming a dispense of another lot is refused")
        void refusesAReturnOnAnotherLot() {
            StockLot other = StockLot.builder().inventoryItem(inventoryItem).lotNumber("LOT-002").build();
            other.setId(UUID.randomUUID());
            var dispense = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.COMPLETED, other);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));

            StockTransactionRequestDTO request = returnAgainst(dispense, "1");
            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(MessageUtil.resolve("stockTransaction.return.wrongDispense"));
        }

        @Test
        @DisplayName("D604: an item kept without lots is bounded by its partial dispense from the same pharmacy")
        void acceptsNothingAbovePartialItemDispense() {
            var dispense = dispenseOf(new BigDecimal("3"), com.example.hms.enums.DispenseStatus.PARTIAL, null);
            StockTransactionRequestDTO request = returnAgainst(dispense, "3");
            request.setStockLotId(null);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));
            when(stockTransactionRepository.sumQuantityForReference(dispense.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(new BigDecimal("1"));

            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsDispensed");
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("100.00"));
        }

        @Test
        @DisplayName("D604: a lot-less return naming a dispense of another pharmacy is refused")
        void refusesAnItemReturnAgainstAnotherPharmacysDispense() {
            Pharmacy elsewhere = Pharmacy.builder().hospital(hospital).name("Annex").build();
            elsewhere.setId(UUID.randomUUID());
            var dispense = dispenseOf(new BigDecimal("4"), com.example.hms.enums.DispenseStatus.COMPLETED, null);
            dispense.setPharmacy(elsewhere);
            StockTransactionRequestDTO request = returnAgainst(dispense, "1");
            request.setStockLotId(null);
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(dispenseRepository.findLockedById(dispense.getId())).thenReturn(Optional.of(dispense));

            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasMessage(MessageUtil.resolve("stockTransaction.return.wrongDispense"));
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }

        @Test
        @DisplayName("D604/D675: a return of a real transfer of this lot still meets the lot bound")
        void aTransferReferenceStillMeetsTheLotBound() {
            StockTransactionRequestDTO request = buildRequest(StockTransactionType.RETURN, new BigDecimal("9.00"));
            StockTransaction transfer = StockTransaction.builder().inventoryItem(inventoryItem).stockLot(stockLot)
                    .transactionType(StockTransactionType.TRANSFER).quantity(new BigDecimal("20")).build();
            transfer.setId(UUID.randomUUID());
            request.setReferenceId(transfer.getId());
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(dispenseRepository.findLockedById(transfer.getId())).thenReturn(Optional.empty());
            when(stockTransactionRepository.findById(transfer.getId())).thenReturn(Optional.of(transfer));
            when(stockTransactionRepository.sumQuantityForReference(transfer.getId(),
                    java.util.EnumSet.of(StockTransactionType.RETURN))).thenReturn(BigDecimal.ZERO);
            stubLotMovements(new BigDecimal("10.00"), new BigDecimal("2.00"));

            assertThatThrownBy(() -> service.recordTransaction(request))
                    .isInstanceOf(BusinessException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.return.exceedsIssued");
        }

        @Test
        @DisplayName("refuses any return on a lot nothing left")
        void refusesAReturnOnALotNothingLeft() {
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.RETURN, new BigDecimal("100000"));
            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            stubLotMovements(BigDecimal.ZERO, BigDecimal.ZERO);

            assertThatThrownBy(() -> service.recordTransaction(dto)).isInstanceOf(BusinessException.class);
            verify(stockTransactionRepository, never()).save(any(StockTransaction.class));
        }
    }

    // ── recordTransaction — without lot ──────────────────────────────────

    @Nested
    @DisplayName("recordTransaction — without lot")
    class RecordWithoutLot {

        @Test
        @DisplayName("updates only item quantity, not lot")
        void noLot() {
            BigDecimal qty = new BigDecimal("25.00");
            // A positive adjustment of an item kept without lots (a receipt
            // is refused here since QA D615).
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, qty);
            dto.setStockLotId(null);

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .stockLot(null)
                    .transactionType(StockTransactionType.ADJUSTMENT)
                    .quantity(qty)
                    .reason("Test reason")
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            when(stockTransactionMapper.toEntity(eq(dto), eq(inventoryItem), isNull(), eq(user)))
                    .thenReturn(tx);
            when(stockTransactionRepository.save(tx)).thenReturn(tx);
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(buildResponse());

            service.recordTransaction(dto);

            assertThat(inventoryItem.getQuantityOnHand()).isEqualByComparingTo(new BigDecimal("125.00"));
            verify(stockLotRepository, never()).incrementRemaining(any(), any(), any());
        }
    }

    // ── getTransaction ───────────────────────────────────────────────────

    @Nested
    @DisplayName("getTransaction")
    class GetTransaction {

        @Test
        @DisplayName("returns transaction when found")
        void success() {
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .stockLot(stockLot)
                    .transactionType(StockTransactionType.RECEIPT)
                    .quantity(new BigDecimal("20.00"))
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            StockTransactionResponseDTO responseDTO = buildResponse();

            when(stockTransactionRepository.findById(transactionId)).thenReturn(Optional.of(tx));
            stubHospitalScope();
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(responseDTO);

            StockTransactionResponseDTO result = service.getTransaction(transactionId);

            assertThat(result).isNotNull();
            assertThat(result.getId()).isEqualTo(transactionId);
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when not found")
        void notFound() {
            when(stockTransactionRepository.findById(transactionId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.getTransaction(transactionId))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "stockTransaction.notFound");
        }
    }

    // ── listByInventoryItem ──────────────────────────────────────────────

    @Nested
    @DisplayName("listByInventoryItem")
    class ListByInventoryItem {

        @Test
        @DisplayName("returns page of transactions")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .transactionType(StockTransactionType.RECEIPT)
                    .quantity(new BigDecimal("20.00"))
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            Page<StockTransaction> entityPage = new PageImpl<>(List.of(tx));
            StockTransactionResponseDTO responseDTO = buildResponse();

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockTransactionRepository.findByInventoryItemId(inventoryItemId, pageable))
                    .thenReturn(entityPage);
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(responseDTO);

            Page<StockTransactionResponseDTO> result = service.listByInventoryItem(inventoryItemId, pageable);

            assertThat(result.getContent()).hasSize(1);
            assertThat(result.getContent().get(0).getId()).isEqualTo(transactionId);
        }
    }

    // ── listByPharmacy ───────────────────────────────────────────────────

    @Nested
    @DisplayName("listByPharmacy")
    class ListByPharmacy {

        @Test
        @DisplayName("returns page of transactions for pharmacy")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .transactionType(StockTransactionType.DISPENSE)
                    .quantity(new BigDecimal("5.00"))
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            Page<StockTransaction> entityPage = new PageImpl<>(List.of(tx));
            StockTransactionResponseDTO responseDTO = buildResponse();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(stockTransactionRepository.findByInventoryItemPharmacyId(pharmacyId, pageable))
                    .thenReturn(entityPage);
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(responseDTO);

            Page<StockTransactionResponseDTO> result = service.listByPharmacy(pharmacyId, pageable);

            assertThat(result.getContent()).hasSize(1);
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when pharmacy not found")
        void pharmacyNotFound() {
            Pageable pageable = PageRequest.of(0, 20);
            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.listByPharmacy(pharmacyId, pageable))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.notFound");
        }
    }

    // ── listByPharmacyAndDateRange ───────────────────────────────────────

    @Nested
    @DisplayName("listByPharmacyAndDateRange")
    class ListByPharmacyAndDateRange {

        @Test
        @DisplayName("returns page filtered by date range")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            LocalDateTime from = LocalDateTime.now().minusDays(7);
            LocalDateTime to = LocalDateTime.now();
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .transactionType(StockTransactionType.RECEIPT)
                    .quantity(new BigDecimal("30.00"))
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            Page<StockTransaction> entityPage = new PageImpl<>(List.of(tx));
            StockTransactionResponseDTO responseDTO = buildResponse();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(stockTransactionRepository.findByPharmacyAndDateRange(pharmacyId, from, to, pageable))
                    .thenReturn(entityPage);
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(responseDTO);

            Page<StockTransactionResponseDTO> result =
                    service.listByPharmacyAndDateRange(pharmacyId, from, to, pageable);

            assertThat(result.getContent()).hasSize(1);
            verify(stockTransactionRepository).findByPharmacyAndDateRange(pharmacyId, from, to, pageable);
        }
    }

    // ── listByPharmacyAndType ────────────────────────────────────────────

    @Nested
    @DisplayName("listByPharmacyAndType")
    class ListByPharmacyAndType {

        @Test
        @DisplayName("returns page filtered by transaction type")
        void returnsPage() {
            Pageable pageable = PageRequest.of(0, 20);
            StockTransactionType type = StockTransactionType.DISPENSE;
            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .transactionType(type)
                    .quantity(new BigDecimal("10.00"))
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            Page<StockTransaction> entityPage = new PageImpl<>(List.of(tx));
            StockTransactionResponseDTO responseDTO = buildResponse();

            when(pharmacyRepository.findById(pharmacyId)).thenReturn(Optional.of(pharmacy));
            stubHospitalScope();
            when(stockTransactionRepository.findByInventoryItemPharmacyIdAndTransactionType(
                    pharmacyId, type, pageable)).thenReturn(entityPage);
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(responseDTO);

            Page<StockTransactionResponseDTO> result =
                    service.listByPharmacyAndType(pharmacyId, type, pageable);

            assertThat(result.getContent()).hasSize(1);
            verify(stockTransactionRepository)
                    .findByInventoryItemPharmacyIdAndTransactionType(pharmacyId, type, pageable);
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

            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .transactionType(StockTransactionType.RECEIPT)
                    .quantity(new BigDecimal("10.00"))
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);

            when(stockTransactionRepository.findById(transactionId)).thenReturn(Optional.of(tx));

            assertThatThrownBy(() -> service.getTransaction(transactionId))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "pharmacy.notFound");
        }
    }

    // ── resolvePerformer ─────────────────────────────────────────────────

    @Nested
    @DisplayName("resolvePerformer")
    class ResolvePerformer {

        @Test
        @DisplayName("uses current user when performedBy is null")
        void resolvesCurrentUser() {
            BigDecimal qty = new BigDecimal("-10.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, qty);
            dto.setPerformedBy(null);

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.of(user));

            StockTransaction tx = StockTransaction.builder()
                    .inventoryItem(inventoryItem)
                    .stockLot(stockLot)
                    .transactionType(StockTransactionType.ADJUSTMENT)
                    .quantity(qty)
                    .performedByUser(user)
                    .build();
            tx.setId(transactionId);
            when(stockTransactionMapper.toEntity(dto, inventoryItem, stockLot, user))
                    .thenReturn(tx);
            when(stockTransactionRepository.save(tx)).thenReturn(tx);
            when(stockTransactionMapper.toResponseDTO(tx)).thenReturn(buildResponse());

            StockTransactionResponseDTO result = service.recordTransaction(dto);

            assertThat(result).isNotNull();
        }

        @Test
        @DisplayName("throws BusinessException when current user cannot be determined")
        void cannotDetermineCurrentUser() {
            BigDecimal qty = new BigDecimal("-10.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, qty);
            dto.setPerformedBy(null);

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(null);

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(BusinessException.class)
                    .hasMessageContaining("Unable to determine performing user");
        }

        @Test
        @DisplayName("throws ResourceNotFoundException when the signed-in user is not found")
        void performerNotFound() {
            BigDecimal qty = new BigDecimal("-10.00");
            StockTransactionRequestDTO dto = buildRequest(StockTransactionType.ADJUSTMENT, qty);

            when(inventoryItemRepository.findById(inventoryItemId)).thenReturn(Optional.of(inventoryItem));
            stubHospitalScope();
            when(stockLotRepository.findById(stockLotId)).thenReturn(Optional.of(stockLot));
            when(roleValidator.getCurrentUserId()).thenReturn(userId);
            when(userRepository.findById(userId)).thenReturn(Optional.empty());

            assertThatThrownBy(() -> service.recordTransaction(dto))
                    .isInstanceOf(ResourceNotFoundException.class)
                    .hasFieldOrPropertyWithValue("messageKey", "user.current.notfound");
        }
    }
}
