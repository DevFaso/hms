package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.PharmacyFulfillmentMode;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.pharmacy.WardStockDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.DisplayNumbers;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * QA D2681 (r65, re-filed through r82): the pharmacy issued stock to a second store, but no ward used it: a nurse could
 * neither read the ward store (403) nor take from it, and no ward screen showed it.
 *
 * <p>A <b>ward store</b> is one of the hospital's own stores kept for the wards: a hospital store
 * ({@link PharmacyType#HOSPITAL_DISPENSARY}) whose fulfilment mode is « Pharmacie d'hospitalisation »
 * ({@link PharmacyFulfillmentMode#INPATIENT_DISPENSARY}), set on the store by the administrator. A nurse of the
 * hospital reads its shelf and records what the ward takes off it: the units leave the shortest-dated usable lots
 * first (FEFO), each lot as a {@code WARD_DRAW} movement whose reason starts « Ward draw: », so the consumption report,
 * the movement list and the counts see it as stock that left for care. A controlled medicine never leaves this way: it
 * is witnessed at the pharmacy. Everything is scoped to the nurse's active hospital; another hospital's store answers
 * as a missing one.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class WardStockService {

    /** The reason prefix of a ward draw's movements; the portal's movement list reads it. */
    public static final String REASON_PREFIX = "Ward draw: ";
    private static final String STORE_NOT_FOUND = "wardStock.store.notFound";

    private final PharmacyRepository pharmacyRepository;
    private final InventoryItemRepository inventoryItemRepository;
    private final StockLotRepository stockLotRepository;
    private final StockTransactionRepository stockTransactionRepository;
    private final UserRepository userRepository;
    private final RoleValidator roleValidator;
    private final AuditEventLogService auditEventLogService;
    /** QA D964: the lot taken is the shortest-dated usable one (the draw takes them in that order). */
    private final FefoLotPolicy fefoLotPolicy;

    /** The ward stores of the nurse's hospital, by name. */
    @Transactional(readOnly = true)
    public List<WardStockDTO.WardStore> stores() {
        UUID hospitalId = requireNurseHospital();
        return pharmacyRepository.findByHospitalIdAndPharmacyTypeAndActiveTrue(hospitalId,
                        PharmacyType.HOSPITAL_DISPENSARY).stream()
                .filter(PharmacyStores::isOwnStore)
                .filter(WardStockService::isWardStore)
                .sorted(Comparator.comparing(Pharmacy::getName, Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .map(store -> new WardStockDTO.WardStore(store.getId(), store.getName()))
                .toList();
    }

    /** The active medicines of one ward store, by name. */
    @Transactional(readOnly = true)
    public List<WardStockDTO.WardShelfItem> items(UUID storeId) {
        Pharmacy store = requireWardStore(storeId, requireNurseHospital());
        return inventoryItemRepository.findByPharmacyIdAndActiveTrue(store.getId(),
                        org.springframework.data.domain.Pageable.unpaged()).stream()
                .map(WardStockService::toItem)
                .sorted(Comparator.comparing(WardStockDTO.WardShelfItem::medicationName,
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
    }

    /** Records what the ward takes off one of its store's medicines; the units leave FEFO. */
    @Transactional
    public WardStockDTO.WardDrawResult draw(UUID storeId, WardStockDTO.WardDrawRequest request) {
        UUID hospitalId = requireNurseHospital();
        Pharmacy store = requireWardStore(storeId, hospitalId);
        InventoryItem item = inventoryItemRepository.findById(request.inventoryItemId())
                .filter(found -> found.getPharmacy() != null && store.getId().equals(found.getPharmacy().getId()))
                .filter(InventoryItem::isActive)
                .orElseThrow(() -> new FieldBusinessException("inventoryItemId", "wardStock.draw.itemNotInStore"));
        if (ControlledStockWitness.isControlled(item)) {
            throw new FieldBusinessException("inventoryItemId", "wardStock.draw.controlled");
        }
        BigDecimal quantity = request.quantity();
        WholeUnitQuantity.require(item, quantity);
        String reason = request.reason().trim();
        User nurse = userRepository.findById(roleValidator.getCurrentUserId())
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());

        List<WardStockDTO.WardDrawnLot> drawn = new ArrayList<>();
        if (stockLotRepository.existsByInventoryItemId(item.getId())) {
            BigDecimal left = quantity;
            for (StockLot lot : stockLotRepository.findAvailableLotsByFEFO(item.getId())) {
                if (left.signum() <= 0) {
                    break;
                }
                BigDecimal take = left.min(lot.getRemainingQuantity());
                if (take.signum() <= 0) {
                    continue;
                }
                // The lots come shortest-dated first, so no reason is ever needed; the rule stays the one judge.
                fefoLotPolicy.requireFefoOrReason(lot, null);
                if (stockLotRepository.decrementRemaining(lot.getId(), take, now) == 0) {
                    continue;
                }
                record(item, lot, take, reason, nurse);
                drawn.add(new WardStockDTO.WardDrawnLot(lot.getLotNumber(), lot.getExpiryDate(), take));
                left = left.subtract(take);
            }
            if (left.signum() > 0) {
                throw new FieldBusinessException("quantity", "wardStock.draw.notEnough",
                        DisplayNumbers.countedUnit(quantity.subtract(left), item.getUnit(),
                                DisplayNumbers.requestLocale()));
            }
        } else {
            record(item, null, quantity, reason, nurse);
        }
        if (inventoryItemRepository.decrementOnHand(item.getId(), quantity, now) == 0) {
            throw new FieldBusinessException("quantity", "wardStock.draw.notEnough",
                    DisplayNumbers.countedUnit(item.getQuantityOnHand(), item.getUnit(),
                            DisplayNumbers.requestLocale()));
        }
        InventoryItem after = inventoryItemRepository.findById(item.getId()).orElse(item);
        audit(item, quantity, reason, hospitalId);
        return new WardStockDTO.WardDrawResult(item.getId(), StockProductLabel.nameOf(item), item.getUnit(), quantity,
                after.getQuantityOnHand(), drawn);
    }

    private void record(InventoryItem item, StockLot lot, BigDecimal quantity, String reason, User nurse) {
        stockTransactionRepository.save(StockTransaction.builder()
                .inventoryItem(item)
                .stockLot(lot)
                .transactionType(StockTransactionType.WARD_DRAW)
                .quantity(quantity)
                .reason(REASON_PREFIX + reason)
                .performedByUser(nurse)
                .build());
    }

    /** The movement's audit row, worded as every stock movement's (the audit log's pattern for it). */
    private void audit(InventoryItem item, BigDecimal quantity, String reason, UUID hospitalId) {
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .userId(roleValidator.getCurrentUserId())
                    .hospitalId(hospitalId)
                    .eventType(AuditEventType.STOCK_ADJUSTMENT)
                    .eventDescription("WARD_DRAW: " + quantity + " units — Ward draw: " + reason)
                    .status(AuditStatus.SUCCESS)
                    .resourceId(item.getId().toString())
                    .entityType("STOCK_TRANSACTION")
                    .build());
        } catch (Exception e) {
            log.warn("Failed to log the ward draw audit event: {}", e.getMessage());
        }
    }

    /** The nurse's active hospital, where they hold the nurse role; refused otherwise. */
    private UUID requireNurseHospital() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        UUID userId = roleValidator.getCurrentUserId();
        if (hospitalId == null || userId == null || !roleValidator.isNurse(userId, hospitalId)) {
            throw new com.example.hms.exception.ClientSafeAccessDeniedException(
                    com.example.hms.utility.MessageUtil.resolve("wardStock.nurseOnly"));
        }
        return hospitalId;
    }

    private Pharmacy requireWardStore(UUID storeId, UUID hospitalId) {
        return pharmacyRepository.findByIdAndHospital_Id(storeId, hospitalId)
                .filter(Pharmacy::isActive)
                .filter(PharmacyStores::isOwnStore)
                .filter(WardStockService::isWardStore)
                .orElseThrow(() -> new ResourceNotFoundException(STORE_NOT_FOUND));
    }

    static boolean isWardStore(Pharmacy store) {
        return store.getFulfillmentMode() == PharmacyFulfillmentMode.INPATIENT_DISPENSARY;
    }

    private static WardStockDTO.WardShelfItem toItem(InventoryItem item) {
        return new WardStockDTO.WardShelfItem(item.getId(), StockProductLabel.nameOf(item),
                StockProductLabel.strengthOf(item.getMedicationCatalogItem()),
                StockProductLabel.formOf(item.getMedicationCatalogItem()), item.getUnit(),
                item.getQuantityOnHand() == null ? BigDecimal.ZERO : item.getQuantityOnHand(),
                ControlledStockWitness.isControlled(item));
    }
}
