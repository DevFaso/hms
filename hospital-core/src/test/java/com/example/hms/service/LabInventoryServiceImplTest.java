package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabInventoryItemMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabInventoryItem;
import com.example.hms.payload.dto.LabInventoryItemRequestDTO;
import com.example.hms.payload.dto.LabInventoryItemResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabInventoryItemRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LabInventoryServiceImplTest {

    @Mock private LabInventoryItemRepository inventoryRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private LabInventoryItemMapper mapper;
    @Mock private MessageSource messageSource;
    @Mock private com.example.hms.repository.LabInventoryLotRepository lotRepository;

    @InjectMocks
    private LabInventoryServiceImpl service;

    private static final UUID HOSPITAL_ID = UUID.randomUUID();
    private static final UUID ITEM_ID = UUID.randomUUID();
    private static final Locale LOCALE = Locale.ENGLISH;

    private Hospital hospital;
    private LabInventoryItem item;
    private LabInventoryItemRequestDTO requestDto;
    private LabInventoryItemResponseDTO responseDto;

    @BeforeEach
    void setUp() {
        HospitalContext context = HospitalContext.builder()
            .permittedHospitalIds(Set.of(HOSPITAL_ID))
            .hospitalRoles(java.util.Map.of(HOSPITAL_ID, Set.of("ROLE_LAB_MANAGER")))
            .activeHospitalId(HOSPITAL_ID)
            .superAdmin(false)
            .build();
        HospitalContextHolder.setContext(context);

        hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);

        item = new LabInventoryItem();
        item.setId(ITEM_ID);
        item.setName("Reagent A");
        item.setItemCode("REA-001");
        item.setHospital(hospital);
        item.setQuantity(100);
        item.setReorderThreshold(10);
        item.setActive(true);

        requestDto = new LabInventoryItemRequestDTO();
        requestDto.setName("Reagent A");
        requestDto.setItemCode("REA-001");
        requestDto.setQuantity(100);
        requestDto.setReorderThreshold(10);

        responseDto = new LabInventoryItemResponseDTO();
        responseDto.setId(ITEM_ID.toString());
        responseDto.setName("Reagent A");

        when(messageSource.getMessage(anyString(), any(), anyString(), any(Locale.class)))
            .thenAnswer(inv -> inv.getArgument(0));
    }

    @AfterEach
    void tearDown() {
        HospitalContextHolder.clear();
    }

    // ── getByHospital ────────────────────────────────────────────

    @Test
    @DisplayName("getByHospital returns paginated items")
    void getByHospitalReturnsPaginatedResults() {
        Pageable pageable = PageRequest.of(0, 20);
        Page<LabInventoryItem> page = new PageImpl<>(List.of(item));
        when(inventoryRepository.findByHospitalIdAndActiveTrue(HOSPITAL_ID, pageable)).thenReturn(page);
        when(mapper.toDto(item)).thenReturn(responseDto);

        Page<LabInventoryItemResponseDTO> result = service.getByHospital(HOSPITAL_ID, pageable, LOCALE);

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).getName()).isEqualTo("Reagent A");
    }

    @Test
    @DisplayName("getByHospital throws AccessDeniedException for wrong scope")
    void getByHospitalDeniedForWrongScope() {
        UUID otherHospital = UUID.randomUUID();
        Pageable pageable = PageRequest.of(0, 20);

        assertThatThrownBy(() -> service.getByHospital(otherHospital, pageable, LOCALE))
            .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("another hospital's item is 'not found' on read, update and deactivate, exactly like an unknown id")
    void anotherHospitalsItemAnswersAsUnknown() {
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        item.setHospital(elsewhere);
        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));

        assertThatThrownBy(() -> service.getById(ITEM_ID, LOCALE))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.update(ITEM_ID, requestDto, LOCALE))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.deactivate(ITEM_ID, LOCALE))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(inventoryRepository, never()).save(any());
    }

    // ── getById ──────────────────────────────────────────────────

    @Test
    void inventorySearchKeepsTheHospitalScopeAndPaging() {
        Pageable page = PageRequest.of(1, 20);
        when(inventoryRepository.searchActive(HOSPITAL_ID, "reagent", page)).thenReturn(new PageImpl<>(List.of(item)));
        when(mapper.toDto(item)).thenReturn(responseDto);
        assertThat(service.searchByHospital(HOSPITAL_ID, "  reagent  ", page, LOCALE).getContent()).containsExactly(responseDto);
        UUID otherHospital = UUID.randomUUID();
        assertThatThrownBy(() -> service.searchByHospital(otherHospital, "reagent", page, LOCALE)).isInstanceOf(AccessDeniedException.class);
        verify(inventoryRepository, never()).searchActive(org.mockito.ArgumentMatchers.eq(otherHospital), anyString(), any());
    }

    @Test
    @DisplayName("getById returns item when found")
    void getByIdReturnsItem() {
        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));
        when(mapper.toDto(item)).thenReturn(responseDto);

        LabInventoryItemResponseDTO result = service.getById(ITEM_ID, LOCALE);

        assertThat(result.getId()).isEqualTo(ITEM_ID.toString());
    }

    @Test
    @DisplayName("getById throws ResourceNotFoundException when not found")
    void getByIdThrowsWhenNotFound() {
        UUID unknownId = UUID.randomUUID();
        when(inventoryRepository.findByIdAndActiveTrue(unknownId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getById(unknownId, LOCALE))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── create ───────────────────────────────────────────────────

    @Test
    @DisplayName("create saves and returns new item")
    void createSavesItem() {
        when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
        when(inventoryRepository.existsByHospitalIdAndItemCode(HOSPITAL_ID, "REA-001")).thenReturn(false);
        when(mapper.toEntity(requestDto, hospital)).thenReturn(item);
        when(inventoryRepository.save(item)).thenReturn(item);
        when(mapper.toDto(item)).thenReturn(responseDto);

        LabInventoryItemResponseDTO result = service.create(HOSPITAL_ID, requestDto, LOCALE);

        assertThat(result.getName()).isEqualTo("Reagent A");
        verify(inventoryRepository).save(item);
    }

    @Test
    @DisplayName("create throws when item code is duplicated")
    void createThrowsOnDuplicateCode() {
        when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
        when(inventoryRepository.existsByHospitalIdAndItemCode(HOSPITAL_ID, "REA-001")).thenReturn(true);

        assertThatThrownBy(() -> service.create(HOSPITAL_ID, requestDto, LOCALE))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("inventory.duplicate.code"));
    }

    @Test
    @DisplayName("create throws when hospital not found")
    void createThrowsWhenHospitalNotFound() {
        when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(HOSPITAL_ID, requestDto, LOCALE))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("create throws when quantity is negative")
    void createThrowsOnNegativeQuantity() {
        requestDto.setQuantity(-5);
        when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
        when(inventoryRepository.existsByHospitalIdAndItemCode(HOSPITAL_ID, "REA-001")).thenReturn(false);

        assertThatThrownBy(() -> service.create(HOSPITAL_ID, requestDto, LOCALE))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("inventory.quantity.negative"));
    }

    // ── update ───────────────────────────────────────────────────

    @Test
    @DisplayName("update modifies and returns item")
    void updateModifiesItem() {
        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));
        when(inventoryRepository.save(item)).thenReturn(item);
        when(mapper.toDto(item)).thenReturn(responseDto);

        LabInventoryItemResponseDTO result = service.update(ITEM_ID, requestDto, LOCALE);

        assertThat(result).isNotNull();
        verify(mapper).updateEntity(item, requestDto);
    }

    @Test
    @DisplayName("update throws when item code changes to existing value")
    void updateThrowsOnDuplicateCode() {
        LabInventoryItemRequestDTO updateDto = new LabInventoryItemRequestDTO();
        updateDto.setItemCode("REA-NEW");
        updateDto.setQuantity(50);
        updateDto.setReorderThreshold(5);

        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));
        when(inventoryRepository.existsByHospitalIdAndItemCode(HOSPITAL_ID, "REA-NEW")).thenReturn(true);

        assertThatThrownBy(() -> service.update(ITEM_ID, updateDto, LOCALE))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("inventory.duplicate.code"));
    }

    @Test
    @DisplayName("update throws when quantity is negative")
    void updateThrowsOnNegativeQuantity() {
        LabInventoryItemRequestDTO updateDto = new LabInventoryItemRequestDTO();
        updateDto.setQuantity(-1);
        updateDto.setReorderThreshold(5);

        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));

        assertThatThrownBy(() -> service.update(ITEM_ID, updateDto, LOCALE))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("inventory.quantity.negative"));
    }

    // ── deactivate ───────────────────────────────────────────────

    @Test
    @DisplayName("deactivate sets active=false and saves")
    void deactivateSetsActiveFalse() {
        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));
        when(inventoryRepository.save(item)).thenReturn(item);

        service.deactivate(ITEM_ID, LOCALE);

        assertThat(item.isActive()).isFalse();
        verify(inventoryRepository).save(item);
    }

    @Test
    @DisplayName("deactivate throws when item not found")
    void deactivateThrowsWhenNotFound() {
        UUID unknownId = UUID.randomUUID();
        when(inventoryRepository.findByIdAndActiveTrue(unknownId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deactivate(unknownId, LOCALE))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── getLowStockItems ─────────────────────────────────────────

    @Test
    @DisplayName("getLowStockItems returns items below threshold")
    void getLowStockItemsReturnsList() {
        when(inventoryRepository.findLowStockItems(HOSPITAL_ID)).thenReturn(List.of(item));
        when(mapper.toDto(item)).thenReturn(responseDto);

        List<LabInventoryItemResponseDTO> result = service.getLowStockItems(HOSPITAL_ID, LOCALE);

        assertThat(result).hasSize(1);
    }

    @Test
    @DisplayName("getLowStockItems returns empty when none below threshold")
    void getLowStockItemsReturnsEmpty() {
        when(inventoryRepository.findLowStockItems(HOSPITAL_ID)).thenReturn(List.of());

        List<LabInventoryItemResponseDTO> result = service.getLowStockItems(HOSPITAL_ID, LOCALE);

        assertThat(result).isEmpty();
    }

    // ── scope checks ─────────────────────────────────────────────

    @Test
    @DisplayName("superAdmin can access any hospital")
    void superAdminBypassesScopeCheck() {
        HospitalContextHolder.setContext(HospitalContext.builder()
            .superAdmin(true)
            .build());

        UUID anyHospital = UUID.randomUUID();
        Hospital otherHospital = new Hospital();
        otherHospital.setId(anyHospital);

        LabInventoryItem otherItem = new LabInventoryItem();
        otherItem.setId(UUID.randomUUID());
        otherItem.setHospital(otherHospital);
        otherItem.setActive(true);

        when(inventoryRepository.findByIdAndActiveTrue(otherItem.getId()))
            .thenReturn(Optional.of(otherItem));
        when(mapper.toDto(otherItem)).thenReturn(responseDto);

        LabInventoryItemResponseDTO result = service.getById(otherItem.getId(), LOCALE);
        assertThat(result).isNotNull();
    }

    @Test
    @DisplayName("create denied when no hospital scope")
    void createDeniedWithoutScope() {
        HospitalContextHolder.setContext(HospitalContext.empty());
        UUID otherHospital = UUID.randomUUID();

        assertThatThrownBy(() -> service.create(otherHospital, requestDto, LOCALE))
            .isInstanceOf(AccessDeniedException.class);

        verify(inventoryRepository, never()).save(any());
    }

    // ── QA D4146 (r81, r82): several lots of one item ─────────────

    /** The lot rows of the item, kept in memory as the repository would. */
    private final java.util.List<com.example.hms.model.LabInventoryLot> lots = new java.util.ArrayList<>();

    private void lotsInMemory() {
        when(inventoryRepository.findByIdAndActiveTrue(ITEM_ID)).thenReturn(Optional.of(item));
        when(inventoryRepository.save(any(LabInventoryItem.class))).thenAnswer(inv -> inv.getArgument(0));
        when(mapper.toDto(any(LabInventoryItem.class))).thenAnswer(inv -> {
            LabInventoryItem it = inv.getArgument(0);
            LabInventoryItemResponseDTO dto = new LabInventoryItemResponseDTO();
            dto.setQuantity(it.getQuantity());
            dto.setLotNumber(it.getLotNumber());
            dto.setExpirationDate(it.getExpirationDate());
            return dto;
        });
        when(lotRepository.save(any(com.example.hms.model.LabInventoryLot.class))).thenAnswer(inv -> {
            com.example.hms.model.LabInventoryLot lot = inv.getArgument(0);
            if (lot.getId() == null) {
                lot.setId(UUID.randomUUID());
                lots.add(lot);
            }
            return lot;
        });
        when(lotRepository.findActiveForItem(ITEM_ID)).thenAnswer(inv -> lots.stream()
            .filter(com.example.hms.model.LabInventoryLot::isActive)
            .sorted(java.util.Comparator.comparing(com.example.hms.model.LabInventoryLot::getExpirationDate,
                java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
            .toList());
        when(lotRepository.findByItem_IdAndLotNumberIgnoreCase(any(), anyString())).thenAnswer(inv -> lots.stream()
            .filter(l -> l.getLotNumber().equalsIgnoreCase(inv.getArgument(1))).findFirst());
        when(lotRepository.findByIdAndItem_Id(any(), any())).thenAnswer(inv -> lots.stream()
            .filter(l -> l.getId().equals(inv.getArgument(0))).findFirst());
    }

    private static com.example.hms.payload.dto.LabInventoryLotRequestDTO lot(String number, String expiry, int quantity) {
        return com.example.hms.payload.dto.LabInventoryLotRequestDTO.builder().lotNumber(number)
            .expirationDate(java.time.LocalDate.parse(expiry)).quantity(quantity).build();
    }

    @Test
    @DisplayName("QA D4146: a second lot of an item is recorded beside the first; the item sums them")
    void d4146_aSecondLotIsRecordedBesideTheFirst() {
        item.setLotNumber("LOT-01");
        item.setExpirationDate(java.time.LocalDate.now().plusDays(20));
        item.setQuantity(3);
        lotsInMemory();

        LabInventoryItemResponseDTO after = service.addLot(ITEM_ID,
            lot("LOT-02", java.time.LocalDate.now().plusDays(200).toString(), 10));

        assertThat(lots).extracting(com.example.hms.model.LabInventoryLot::getLotNumber)
            .containsExactlyInAnyOrder("LOT-01", "LOT-02");
        assertThat(after.getLots()).hasSize(2);
        assertThat(item.getQuantity()).isEqualTo(13);
        // The lot used first is the one that expires first.
        assertThat(item.getLotNumber()).isEqualTo("LOT-01");
    }

    @Test
    @DisplayName("QA D4146: the same lot twice is refused; a used-up lot leaves the stock")
    void d4146_theSameLotTwiceIsRefused_andAUsedUpLotLeavesTheStock() {
        lotsInMemory();
        service.addLot(ITEM_ID, lot("LOT-A", "2027-01-31", 4));
        service.addLot(ITEM_ID, lot("LOT-B", "2027-06-30", 6));
        com.example.hms.payload.dto.LabInventoryLotRequestDTO again = lot("lot-a", "2027-02-01", 1);

        assertThatThrownBy(() -> service.addLot(ITEM_ID, again)).isInstanceOf(BusinessRuleException.class);

        UUID first = lots.get(0).getId();
        service.removeLot(ITEM_ID, first);
        assertThat(item.getQuantity()).isEqualTo(6);
        assertThat(item.getLotNumber()).isEqualTo("LOT-B");
        assertThat(item.getExpirationDate()).isEqualTo(java.time.LocalDate.parse("2027-06-30"));
    }

    @Test
    @DisplayName("QA D4146: a lot's quantity and expiry change and the item reads them back; a removed lot is gone")
    void d4146_aLotIsChangedAndReadBack_andARemovedLotIsNotRemovedTwice() {
        lotsInMemory();
        service.addLot(ITEM_ID, lot("LOT-A", "2027-01-31", 4));
        UUID id = lots.get(0).getId();

        LabInventoryItemResponseDTO after = service.updateLot(ITEM_ID, id, lot("LOT-A", "2027-03-31", 9));

        assertThat(after.getLots()).singleElement().satisfies(read -> {
            assertThat(read.getQuantity()).isEqualTo(9);
            assertThat(read.getExpirationDate()).isEqualTo(java.time.LocalDate.parse("2027-03-31"));
        });
        assertThat(item.getQuantity()).isEqualTo(9);
        service.removeLot(ITEM_ID, id);
        assertThatThrownBy(() -> service.removeLot(ITEM_ID, id)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("QA D4146: the lot typed with a new item is its first lot; an item edited with a lot gets one too")
    void d4146_theLotTypedWithTheItemIsItsFirstLot() {
        lotsInMemory();
        when(hospitalRepository.findById(HOSPITAL_ID)).thenReturn(Optional.of(hospital));
        when(mapper.toEntity(any(), any())).thenReturn(item);
        requestDto.setLotNumber(" LOT-NEW ");
        requestDto.setExpirationDate(java.time.LocalDate.parse("2027-02-28"));
        item.setQuantity(100);

        service.create(HOSPITAL_ID, requestDto, LOCALE);
        assertThat(lots).singleElement().satisfies(l -> {
            assertThat(l.getLotNumber()).isEqualTo("LOT-NEW");
            assertThat(l.getQuantity()).isEqualTo(100);
        });

        // With lots, an edit of the item keeps the quantity its lots give it.
        requestDto.setQuantity(5);
        doAnswer(inv -> { item.setQuantity(5); return null; }).when(mapper).updateEntity(any(), any());
        service.update(ITEM_ID, requestDto, LOCALE);
        assertThat(item.getQuantity()).isEqualTo(100);
    }

    @Test
    @DisplayName("QA D4146: an item without lots, edited with a lot number, gets its first lot")
    void d4146_anItemEditedWithALotNumberGetsItsFirstLot() {
        lotsInMemory();
        requestDto.setLotNumber("LOT-X");
        service.update(ITEM_ID, requestDto, LOCALE);
        assertThat(lots).extracting(com.example.hms.model.LabInventoryLot::getLotNumber).containsExactly("LOT-X");
    }

    @Test
    @DisplayName("QA D4146: a lot needs its number and a quantity of zero or more; a rename onto another lot is refused")
    void d4146_aLotNeedsItsNumberAndQuantity_andARenameOntoAnotherLotIsRefused() {
        lotsInMemory();
        com.example.hms.payload.dto.LabInventoryLotRequestDTO blank = lot("LOT-Z", "2027-01-01", 1);
        blank.setLotNumber(" ");
        assertThatThrownBy(() -> service.addLot(ITEM_ID, blank))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("lotNumber"));
        com.example.hms.payload.dto.LabInventoryLotRequestDTO negative = lot("LOT-Z", "2027-01-01", 1);
        negative.setQuantity(-1);
        assertThatThrownBy(() -> service.addLot(ITEM_ID, negative))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("quantity"));

        service.addLot(ITEM_ID, lot("LOT-A", "2027-01-31", 4));
        service.addLot(ITEM_ID, lot("LOT-B", "2027-06-30", 6));
        UUID second = lots.get(1).getId();
        com.example.hms.payload.dto.LabInventoryLotRequestDTO rename = lot("lot-a", "2027-06-30", 6);
        assertThatThrownBy(() -> service.updateLot(ITEM_ID, second, rename)).isInstanceOf(BusinessRuleException.class);
    }

    @Test
    @DisplayName("QA D4146: the inventory list carries each item's lots, read in one query")
    void d4146_theListCarriesEachItemsLots() {
        lotsInMemory();
        service.addLot(ITEM_ID, lot("LOT-A", "2027-01-31", 4));
        lots.forEach(l -> l.setItem(item));
        Pageable pageable = PageRequest.of(0, 20);
        when(inventoryRepository.findByHospitalIdAndActiveTrue(HOSPITAL_ID, pageable))
            .thenReturn(new PageImpl<>(List.of(item)));
        when(lotRepository.findActiveForItems(any())).thenReturn(List.copyOf(lots));

        Page<LabInventoryItemResponseDTO> page = service.getByHospital(HOSPITAL_ID, pageable, LOCALE);

        assertThat(page.getContent()).singleElement()
            .satisfies(dto -> assertThat(dto.getLots()).extracting(l -> l.getLotNumber()).containsExactly("LOT-A"));
    }

    @Test
    @DisplayName("Review of #1416 (F1): every lot write and item edit locks the item row before reading it")
    void d4146_everyLotWriteAndItemEditLocksTheItemFirst() {
        lotsInMemory();
        service.addLot(ITEM_ID, lot("LOT-A", "2027-01-31", 4));
        UUID id = lots.get(0).getId();
        service.updateLot(ITEM_ID, id, lot("LOT-A", "2027-01-31", 5));
        service.removeLot(ITEM_ID, id);
        service.update(ITEM_ID, requestDto, LOCALE);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(inventoryRepository);
        for (int write = 0; write < 4; write++) {
            order.verify(inventoryRepository).lockById(ITEM_ID);
            order.verify(inventoryRepository).findByIdAndActiveTrue(ITEM_ID);
        }
    }

    @Test
    @DisplayName("Review of #1416 (F2): a removed lot's number typed again on the item form brings the lot back")
    void d4146_aRemovedLotNumberTypedOnTheItemFormBringsTheLotBack() {
        lotsInMemory();
        service.addLot(ITEM_ID, lot("LOT-A", "2027-01-31", 4));
        com.example.hms.model.LabInventoryLot removed = lots.get(0);
        service.removeLot(ITEM_ID, removed.getId());
        requestDto.setLotNumber("lot-a");

        service.update(ITEM_ID, requestDto, LOCALE);

        assertThat(lots).singleElement().isSameAs(removed);
        assertThat(removed.isActive()).isTrue();
    }

    @Test
    @DisplayName("QA D4146: an empty first lot gives way to the next lot that has stock")
    void d4146_theItemShowsTheFirstLotThatStillHasStock() {
        LabInventoryItem it = new LabInventoryItem();
        com.example.hms.model.LabInventoryLot empty = com.example.hms.model.LabInventoryLot.builder()
            .lotNumber("OLD").quantity(0).expirationDate(java.time.LocalDate.parse("2026-12-01")).build();
        com.example.hms.model.LabInventoryLot full = com.example.hms.model.LabInventoryLot.builder()
            .lotNumber("NEW").quantity(5).expirationDate(java.time.LocalDate.parse("2027-05-01")).build();

        LabInventoryServiceImpl.summarise(it, List.of(empty, full));

        assertThat(it.getQuantity()).isEqualTo(5);
        assertThat(it.getLotNumber()).isEqualTo("NEW");
    }
}
