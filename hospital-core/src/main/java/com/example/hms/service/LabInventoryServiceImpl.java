package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.LabInventoryItemMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.LabInventoryItem;
import com.example.hms.model.LabInventoryLot;
import com.example.hms.payload.dto.LabInventoryItemRequestDTO;
import com.example.hms.payload.dto.LabInventoryItemResponseDTO;
import com.example.hms.payload.dto.LabInventoryLotDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.LabInventoryItemRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.support.HospitalScopeUtils;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class LabInventoryServiceImpl implements LabInventoryService {

    private static final String INVENTORY_NOT_FOUND_KEY = "inventory.notFound";

    private final LabInventoryItemRepository inventoryRepository;
    private final HospitalRepository hospitalRepository;
    private final LabInventoryItemMapper mapper;
    private final com.example.hms.repository.LabInventoryLotRepository lotRepository;

    @Override
    public Page<LabInventoryItemResponseDTO> getByHospital(UUID hospitalId, Pageable pageable, Locale locale) {
        LabFacilityAccess.require(hospitalId, false);
        return withLots(inventoryRepository.findByHospitalIdAndActiveTrue(hospitalId, pageable));
    }

    @Override
    public Page<LabInventoryItemResponseDTO> searchByHospital(UUID hospitalId, String search, Pageable pageable, Locale locale) {
        LabFacilityAccess.require(hospitalId, false);
        if (search == null || search.isBlank()) return withLots(inventoryRepository.findByHospitalIdAndActiveTrue(hospitalId, pageable));
        return withLots(inventoryRepository.searchActive(hospitalId, search.trim(), pageable));
    }

    @Override
    public LabInventoryItemResponseDTO getById(UUID id, Locale locale) {
        LabInventoryItem item = inventoryRepository.findByIdAndActiveTrue(id)
            .orElseThrow(() -> new ResourceNotFoundException(INVENTORY_NOT_FOUND_KEY, id));
        requireOwnItem(item, id);
        LabFacilityAccess.require(item.getHospital().getId(), false);
        return withLots(item);
    }

    @Override
    @Transactional
    public LabInventoryItemResponseDTO create(UUID hospitalId, LabInventoryItemRequestDTO dto, Locale locale) {
        LabFacilityAccess.require(hospitalId, true);

        Hospital hospital = hospitalRepository.findById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", hospitalId));

        if (inventoryRepository.existsByHospitalIdAndItemCode(hospitalId, dto.getItemCode())) {
            throw BusinessRuleException.ofKey("inventory.duplicate.code", dto.getItemCode());
        }

        if (dto.getQuantity() != null && dto.getQuantity() < 0) {
            throw BusinessRuleException.ofKey("inventory.quantity.negative");
        }

        LabInventoryItem item = mapper.toEntity(dto, hospital);
        item = inventoryRepository.save(item);
        // QA D4146: the lot typed with the item is its first lot.
        if (hasText(dto.getLotNumber())) {
            lotRepository.save(LabInventoryLot.builder().item(item).lotNumber(dto.getLotNumber().trim())
                .expirationDate(dto.getExpirationDate()).quantity(item.getQuantity()).build());
        }
        return withLots(item);
    }

    @Override
    @Transactional
    public LabInventoryItemResponseDTO update(UUID id, LabInventoryItemRequestDTO dto, Locale locale) {
        inventoryRepository.lockById(id);
        LabInventoryItem item = inventoryRepository.findByIdAndActiveTrue(id)
            .orElseThrow(() -> new ResourceNotFoundException(INVENTORY_NOT_FOUND_KEY, id));
        requireOwnItem(item, id);
        LabFacilityAccess.require(item.getHospital().getId(), true);

        // Check item code uniqueness if changed
        if (dto.getItemCode() != null
                && !dto.getItemCode().equals(item.getItemCode())
                && inventoryRepository.existsByHospitalIdAndItemCode(
                    item.getHospital().getId(), dto.getItemCode())) {
            throw BusinessRuleException.ofKey("inventory.duplicate.code", dto.getItemCode());
        }

        if (dto.getQuantity() != null && dto.getQuantity() < 0) {
            throw BusinessRuleException.ofKey("inventory.quantity.negative");
        }

        List<LabInventoryLot> lots = lotRepository.findActiveForItem(item.getId());
        mapper.updateEntity(item, dto);
        if (!lots.isEmpty()) {
            // QA D4146: an item with lots takes its quantity, lot and expiry from them; lots are edited one by one.
            summarise(item, lots);
        } else if (hasText(dto.getLotNumber())) {
            // Review of #1416 (F2): a lot number removed earlier is brought back, as addLot does, rather than
            // written twice against uq_lab_inventory_lot.
            String number = dto.getLotNumber().trim();
            LabInventoryItem owner = item;
            LabInventoryLot lot = lotRepository.findByItem_IdAndLotNumberIgnoreCase(item.getId(), number)
                .orElseGet(() -> LabInventoryLot.builder().item(owner).lotNumber(number).build());
            lot.setActive(true);
            lot.setExpirationDate(item.getExpirationDate());
            lot.setQuantity(item.getQuantity());
            lotRepository.save(lot);
        }
        item = inventoryRepository.save(item);
        return withLots(item);
    }

    @Override
    @Transactional
    public void deactivate(UUID id, Locale locale) {
        LabInventoryItem item = inventoryRepository.findByIdAndActiveTrue(id)
            .orElseThrow(() -> new ResourceNotFoundException(INVENTORY_NOT_FOUND_KEY, id));
        requireOwnItem(item, id);
        LabFacilityAccess.require(item.getHospital().getId(), true);
        item.setActive(false);
        inventoryRepository.save(item);
    }

    @Override
    public List<LabInventoryItemResponseDTO> getLowStockItems(UUID hospitalId, Locale locale) {
        LabFacilityAccess.require(hospitalId, true);
        return inventoryRepository.findLowStockItems(hospitalId).stream()
            .map(mapper::toDto)
            .toList();
    }

    @Override
    @Transactional
    public LabInventoryItemResponseDTO addLot(UUID itemId, com.example.hms.payload.dto.LabInventoryLotRequestDTO dto) {
        LabInventoryItem item = itemToWrite(itemId);
        String number = requireLotNumber(dto);
        requireQuantity(dto);
        LabInventoryLot lot = lotRepository.findByItem_IdAndLotNumberIgnoreCase(item.getId(), number).orElse(null);
        if (lot != null && lot.isActive()) {
            throw BusinessRuleException.ofKey("inventory.lot.duplicate", number);
        }
        if (lot == null) {
            if (lotRepository.findActiveForItem(item.getId()).isEmpty() && hasText(item.getLotNumber())
                    && !item.getLotNumber().trim().equalsIgnoreCase(number)) {
                // The item's own lot, written without a lot row, becomes its first lot before the new one joins it.
                lotRepository.save(LabInventoryLot.builder().item(item).lotNumber(item.getLotNumber().trim())
                    .expirationDate(item.getExpirationDate()).quantity(item.getQuantity()).build());
            }
            lot = LabInventoryLot.builder().item(item).lotNumber(number).build();
        }
        lot.setActive(true);
        lot.setExpirationDate(dto.getExpirationDate());
        lot.setQuantity(dto.getQuantity());
        lotRepository.save(lot);
        return resummarised(item);
    }

    @Override
    @Transactional
    public LabInventoryItemResponseDTO updateLot(UUID itemId, UUID lotId, com.example.hms.payload.dto.LabInventoryLotRequestDTO dto) {
        LabInventoryItem item = itemToWrite(itemId);
        LabInventoryLot lot = activeLot(item, lotId);
        String number = requireLotNumber(dto);
        requireQuantity(dto);
        if (!number.equalsIgnoreCase(lot.getLotNumber())) {
            lotRepository.findByItem_IdAndLotNumberIgnoreCase(item.getId(), number)
                .filter(other -> !other.getId().equals(lot.getId()))
                .ifPresent(other -> {
                    throw BusinessRuleException.ofKey("inventory.lot.duplicate", number);
                });
        }
        lot.setLotNumber(number);
        lot.setExpirationDate(dto.getExpirationDate());
        lot.setQuantity(dto.getQuantity());
        lotRepository.save(lot);
        return resummarised(item);
    }

    @Override
    @Transactional
    public LabInventoryItemResponseDTO removeLot(UUID itemId, UUID lotId) {
        LabInventoryItem item = itemToWrite(itemId);
        LabInventoryLot lot = lotRepository.findByIdAndItem_Id(lotId, item.getId())
            .orElseThrow(() -> new ResourceNotFoundException("inventory.lot.notFound"));
        // A lot already removed is not removed again (QA D1242): it answers as an unknown lot.
        if (!lot.isActive()) {
            throw new ResourceNotFoundException("inventory.lot.notFound");
        }
        lot.setActive(false);
        lotRepository.save(lot);
        return resummarised(item);
    }

    // ── helpers ───────────────────────────────────────────────────

    private LabInventoryItem itemToWrite(UUID itemId) {
        // Review of #1416 (F1): the item row is locked before it is read, so concurrent lot writes are serialised and
        // the item's quantity is always the sum of its lots.
        inventoryRepository.lockById(itemId);
        LabInventoryItem item = inventoryRepository.findByIdAndActiveTrue(itemId)
            .orElseThrow(() -> new ResourceNotFoundException(INVENTORY_NOT_FOUND_KEY, itemId));
        requireOwnItem(item, itemId);
        LabFacilityAccess.require(item.getHospital().getId(), true);
        return item;
    }

    private LabInventoryLot activeLot(LabInventoryItem item, UUID lotId) {
        return lotRepository.findByIdAndItem_Id(lotId, item.getId())
            .filter(LabInventoryLot::isActive)
            .orElseThrow(() -> new ResourceNotFoundException("inventory.lot.notFound"));
    }

    private static String requireLotNumber(com.example.hms.payload.dto.LabInventoryLotRequestDTO dto) {
        if (dto == null || !hasText(dto.getLotNumber())) {
            throw new com.example.hms.exception.FieldBusinessException("lotNumber", "inventory.lot.numberRequired");
        }
        return dto.getLotNumber().trim();
    }

    private static void requireQuantity(com.example.hms.payload.dto.LabInventoryLotRequestDTO dto) {
        if (dto.getQuantity() == null || dto.getQuantity() < 0) {
            throw new com.example.hms.exception.FieldBusinessException("quantity", "inventory.quantity.negative");
        }
    }

    private LabInventoryItemResponseDTO resummarised(LabInventoryItem item) {
        summarise(item, lotRepository.findActiveForItem(item.getId()));
        return withLots(inventoryRepository.save(item));
    }

    /**
     * QA D4146: the item as its list reads it. Its quantity is the sum of its active lots; its lot and expiry are
     * those of the first lot to expire that still has stock (else the first lot), so « Expiré » and « Expire
     * bientôt » follow the lot used first. No lot left: no stock, no lot.
     */
    static void summarise(LabInventoryItem item, List<LabInventoryLot> lots) {
        item.setQuantity(lots.stream().mapToInt(lot -> lot.getQuantity() == null ? 0 : lot.getQuantity()).sum());
        LabInventoryLot first = lots.stream().filter(lot -> lot.getQuantity() != null && lot.getQuantity() > 0)
            .findFirst().orElse(lots.isEmpty() ? null : lots.get(0));
        item.setLotNumber(first == null ? null : first.getLotNumber());
        item.setExpirationDate(first == null ? null : first.getExpirationDate());
    }

    private LabInventoryItemResponseDTO withLots(LabInventoryItem item) {
        LabInventoryItemResponseDTO dto = mapper.toDto(item);
        if (dto != null) {
            dto.setLots(lotRepository.findActiveForItem(item.getId()).stream().map(LabInventoryServiceImpl::lotDto).toList());
        }
        return dto;
    }

    /** A page of items with their lots, read in one query (QA D1314: never per row). */
    private Page<LabInventoryItemResponseDTO> withLots(Page<LabInventoryItem> page) {
        List<UUID> ids = page.getContent().stream().map(LabInventoryItem::getId).toList();
        java.util.Map<UUID, List<LabInventoryLotDTO>> lots = new java.util.HashMap<>();
        if (!ids.isEmpty()) {
            for (LabInventoryLot lot : lotRepository.findActiveForItems(ids)) {
                lots.computeIfAbsent(lot.getItem().getId(), id -> new java.util.ArrayList<>()).add(lotDto(lot));
            }
        }
        return page.map(item -> {
            LabInventoryItemResponseDTO dto = mapper.toDto(item);
            dto.setLots(lots.getOrDefault(item.getId(), List.of()));
            return dto;
        });
    }

    private static LabInventoryLotDTO lotDto(LabInventoryLot lot) {
        return LabInventoryLotDTO.builder()
            .id(lot.getId() == null ? null : lot.getId().toString())
            .lotNumber(lot.getLotNumber())
            .expirationDate(lot.getExpirationDate())
            .quantity(lot.getQuantity())
            .expired(lot.getExpirationDate() != null
                && !lot.getExpirationDate().isAfter(java.time.LocalDate.now(java.time.ZoneId.systemDefault())))
            .build();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    /** The acting scope decides, as in {@link LabFacilityAccess}: global view sees every hospital, a
     *  super-admin pinned to a hospital sees that one, anyone else their own hospitals. */
    private boolean hasHospitalAccess(UUID hospitalId) {
        if (hospitalId == null) return false;
        if (ActingScopeResolver.currentScope() instanceof ActingScope.Global) return true;
        UUID superAdminPin = ActingScopeResolver.superAdminPinnedHospitalIdOrNull();
        if (superAdminPin != null) return superAdminPin.equals(hospitalId);
        return HospitalScopeUtils.resolveScope(HospitalContextHolder.getContextOrEmpty()).contains(hospitalId);
    }

    /**
     * Another hospital's item answers exactly as an unknown id (404): a 403
     * here told the caller that the id exists somewhere else.
     */
    private void requireOwnItem(LabInventoryItem item, UUID id) {
        if (item.getHospital() == null || !hasHospitalAccess(item.getHospital().getId())) {
            throw new ResourceNotFoundException(INVENTORY_NOT_FOUND_KEY, id);
        }
    }

}
