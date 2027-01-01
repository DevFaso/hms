package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.StockTransactionType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.StockTransactionMapper;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.model.pharmacy.StockTransaction;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockTransactionRequestDTO;
import com.example.hms.payload.dto.pharmacy.StockTransactionResponseDTO;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.repository.pharmacy.StockTransactionRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.ClinicalActor;

@Service
@RequiredArgsConstructor
@Slf4j
public class StockTransactionServiceImpl implements StockTransactionService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_QUANTITY = "quantity";


    private final StockTransactionRepository stockTransactionRepository;
    private final InventoryItemRepository inventoryItemRepository;
    private final StockLotRepository stockLotRepository;
    private final com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;
    /** QA D2676 (r65): a return may name the counter sale it gives back. */
    private final com.example.hms.repository.pharmacy.PharmacySaleRepository pharmacySaleRepository;
    private final PharmacyRepository pharmacyRepository;
    private final UserRepository userRepository;
    private final StockTransactionMapper stockTransactionMapper;
    private final RoleValidator roleValidator;
    private final AuditEventLogService auditEventLogService;
    /** QA D157: the witness must hold an active stock role in the same hospital. */
    private final UserRoleHospitalAssignmentRepository assignmentRepository;

    /** Roles whose holder may witness a controlled-substance movement (QA D157). */
    static final Set<String> WITNESS_ROLE_CODES = ControlledStockWitness.WITNESS_ROLE_CODES;
    /** QA D655: the one copy of the controlled-stock witness rule. */
    private final ControlledStockWitness controlledStockWitness;
    /** Re-reads the lot and item after the atomic quantity UPDATEs (#825 round 5). */
    private final EntityManager entityManager;
    /** QA D964: a transfer out follows first expired, first out. */
    private final FefoLotPolicy fefoLotPolicy;
    /** QA D3415 (r70): a return that may not go back on sale is set aside. */
    private final StockQuarantine stockQuarantine;
    private final StockTransferBooking transferBooking;

    /** QA D5041 (r83): the claim of a returned insured fill. Optional: a hand-built test instance may omit it. */
    private InsuredFillReturns insuredFillReturns;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInsuredFillReturns(InsuredFillReturns insuredFillReturns) {
        this.insuredFillReturns = insuredFillReturns;
    }

    /**
     * QA R117-D-13: the second person of a manual adjustment. Setter-injected so the hand-built instances of the
     * unit tests keep working; Spring refuses to start without it, so the running application always asks.
     */
    private StockAdjustmentSecondPerson adjustmentSecondPerson;

    @org.springframework.beans.factory.annotation.Autowired
    void setAdjustmentSecondPerson(StockAdjustmentSecondPerson adjustmentSecondPerson) {
        this.adjustmentSecondPerson = adjustmentSecondPerson;
    }

    @Override
    @Transactional
    public StockTransactionResponseDTO recordTransaction(StockTransactionRequestDTO dto) {
        return record(dto, false);
    }

    @Override
    @Transactional
    public StockTransactionResponseDTO recordConfirmedCountAdjustment(StockTransactionRequestDTO dto) {
        if (!isCountAdjustment(dto)) {
            throw new BusinessException("stockTransaction.countAdjustmentOnly");
        }
        return record(dto, true);
    }

    /** An ADJUSTMENT that names the stock count it applies: what {@link StockCountService#confirm} sends. */
    private static boolean isCountAdjustment(StockTransactionRequestDTO dto) {
        return dto.getTransactionType() == StockTransactionType.ADJUSTMENT && dto.getReferenceId() != null;
    }

    /**
     * @param countConfirmed the adjustment of a stock count a second person confirmed (or the one person of a
     *                       hospital with nobody else): it asks for no second person of its own
     */
    private StockTransactionResponseDTO record(StockTransactionRequestDTO dto, boolean countConfirmed) {
        InventoryItem item = resolveInventoryItem(dto.getInventoryItemId());
        enforceHospitalScope(item.getPharmacy());

        StockLot lot = dto.getStockLotId() != null
                ? stockLotRepository.findById(dto.getStockLotId())
                    .orElseThrow(() -> new ResourceNotFoundException("stockLot.notFound", dto.getStockLotId()))
                : null;

        requireMovementIsAccountable(dto, item, lot);
        StockTransferBooking.Route transferRoute = transferBooking.prepare(dto, item);
        requireFefoForTransfer(dto, lot);
        // QA D668 (returns), D779 (every movement): an item counted in whole
        // units never moves by a fraction, or its stock shows decimals.
        if (!correctsALegacyFraction(dto, item, lot)) {
            WholeUnitQuantity.require(item, dto.getQuantity(),
                    dto.getTransactionType() == StockTransactionType.RETURN
                            ? "stockTransaction.return.wholeUnitsOnly" : WholeUnitQuantity.DEFAULT_KEY);
        }
        com.example.hms.enums.ReturnedStockOrigin origin = null;
        if (dto.getTransactionType() == StockTransactionType.RETURN) {
            requireReturnCondition(dto);
            // QA D604: the dispense row first (the lock its cancel takes), then the item.
            origin = requireReturnWithinDispense(dto, item, lot);
            requireReturnWithinIssued(item, lot, dto.getQuantity());
        }

        User performer = resolvePerformer(dto.getPerformedBy());
        User witness = resolveWitness(dto, item, performer);
        // QA R117-D-13: a manual adjustment of a drug that is not controlled is confirmed by a second person,
        // as a count's variance is; where nobody else can, it is recorded alone and the audit row says so.
        boolean recordedAlone = false;
        if (needsSecondPerson(dto, item, countConfirmed)) {
            StockAdjustmentSecondPerson.Decision decision =
                    adjustmentSecondPerson.require(dto.getWitnessedBy(), item, performer);
            witness = decision.secondPerson();
            recordedAlone = decision.recordedAlone();
        }

        StockTransaction tx = stockTransactionMapper.toEntity(dto, item, lot, performer);
        tx.setWitnessedByUser(witness);
        if (origin == com.example.hms.enums.ReturnedStockOrigin.CLOSED_CIRCUIT) {
            // The sign-off stays on the movement: who attested is its performer.
            tx.setReason(StockQuarantine.withClosedCircuitSignOff(tx.getReason()));
        }
        StockTransaction saved = stockTransactionRepository.save(tx);
        transferBooking.bookCounterpart(transferRoute, saved);
        // QA D5041 (r83): a return of an insured fill takes the insurer's share of the returned units off its claim,
        // in this transaction (the fill row is locked above), whether the stock goes back on sale or is set aside.
        if (insuredFillReturns != null && dto.getTransactionType() == StockTransactionType.RETURN) {
            insuredFillReturns.afterReturn(saved, performer != null ? performer.getId() : null);
        }

        // QA D3415 (r70): a returned morphine ampoule went straight back into the saleable lot. A return that may
        // not be sold again stays off the lot, set aside: anything a patient or a customer brings back (owner
        // decision 2026-12-05), stock that is not intact, a controlled drug back from outside.
        if (dto.getTransactionType() == StockTransactionType.RETURN
                && StockQuarantine.quarantines(item, conditionOf(dto), origin)) {
            stockQuarantine.quarantine(item, lot, dto.getQuantity(), dto.getReferenceId(), conditionOf(dto),
                    performer, witness);
            logAudit(AuditEventType.STOCK_RETURN, "RETURN: " + dto.getQuantity() + " units — quarantined "
                    + conditionOf(dto).name(), saved.getId().toString());
            return stockTransactionMapper.toResponseDTO(saved);
        }

        // Update inventory and lot quantities based on transaction type
        applyQuantityChange(item, lot, dto.getTransactionType(), dto.getQuantity());

        // Audit
        AuditEventType auditType = mapToAuditType(dto.getTransactionType());
        logAudit(auditType,
                // The note sits before the colon, where only the server writes: a reason typed by a user comes
                // after « — » and can never be read as it (review of #1926).
                dto.getTransactionType() + (recordedAlone ? RECORDED_ALONE_NOTE : "") + ": " + dto.getQuantity()
                        + " units" + (dto.getReason() != null ? " — " + dto.getReason() : ""),
                saved.getId().toString());

        return stockTransactionMapper.toResponseDTO(saved);
    }

    /** What the audit row of an adjustment says when nobody else at the hospital could confirm it. */
    static final String RECORDED_ALONE_NOTE = " [no second person: no other stock user can confirm at this hospital]";

    /**
     * QA R117-D-13: a manual ADJUSTMENT of a drug that is not controlled. A controlled drug has its witness
     * ({@link #resolveWitness}); a confirmed count has its own second person; every other movement is bounded
     * by a document (what a fill delivered, what a transfer moved).
     */
    private boolean needsSecondPerson(StockTransactionRequestDTO dto, InventoryItem item, boolean countConfirmed) {
        return adjustmentSecondPerson != null && !countConfirmed
                && dto.getTransactionType() == StockTransactionType.ADJUSTMENT
                && !ControlledStockWitness.isControlled(item);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StockWitnessCandidateDTO> listAdjustmentSecondPersons() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null || adjustmentSecondPerson == null) {
            return List.of();
        }
        return adjustmentSecondPerson.candidates(hospitalId, roleValidator.getCurrentUserId());
    }

    /** No {@code @Transactional}, as {@link #confirmWitness}: a refused attempt stays counted and audited. */
    @Override
    public com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO confirmAdjustmentSecondPerson(
            com.example.hms.payload.dto.pharmacy.SecondPersonConfirmationRequestDTO dto) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("witnessConfirmation.hospitalRequired");
        }
        UUID self = roleValidator.getCurrentUserId();
        User performer = self == null ? null : userRepository.findById(self).orElse(null);
        if (performer == null) {
            throw new BusinessException("pharmacy.currentUserUnknown");
        }
        com.example.hms.model.pharmacy.StockWitnessConfirmation confirmed =
                adjustmentSecondPerson.confirm(dto.getWitnessedBy(), dto.getSecret(), performer, hospitalId);
        User secondPerson = userRepository.findById(confirmed.getWitnessUserId()).orElse(null);
        return new com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO(confirmed.getWitnessUserId(),
                secondPerson == null ? null : displayName(secondPerson), confirmed.getMethod(),
                confirmed.getConfirmedAt(), confirmed.getExpiresAt());
    }

    @Override
    @Transactional(readOnly = true)
    public StockTransactionResponseDTO getTransaction(UUID id) {
        StockTransaction tx = stockTransactionRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("stockTransaction.notFound", id));
        enforceHospitalScope(tx.getInventoryItem().getPharmacy());
        return withTransferStores(new org.springframework.data.domain.PageImpl<>(List.of(tx))).getContent().get(0);
    }

    /**
     * QA D4184 (r81): the movements as the ledger lists them: each names its product ({@code StockTransactionMapper})
     * and, for a transfer, the other store. Two statements for the page, whatever its size.
     */
    private Page<StockTransactionResponseDTO> withTransferStores(Page<StockTransaction> page) {
        List<UUID> ids = page.getContent().stream().map(StockTransaction::getId)
            .filter(java.util.Objects::nonNull).toList();
        java.util.Map<UUID, String> stores = new java.util.HashMap<>();
        if (!ids.isEmpty()) {
            for (Object[] row : stockTransactionRepository.transferDestinationNames(ids)) {
                stores.put((UUID) row[0], (String) row[1]);
            }
            for (Object[] row : stockTransactionRepository.transferSourceNames(ids)) {
                stores.put((UUID) row[0], (String) row[1]);
            }
        }
        return page.map(tx -> {
            StockTransactionResponseDTO dto = stockTransactionMapper.toResponseDTO(tx);
            if (dto != null) {
                dto.setCounterpartPharmacyName(stores.get(tx.getId()));
            }
            return dto;
        });
    }

    @Override
    @Transactional(readOnly = true)
    public Page<StockTransactionResponseDTO> listByInventoryItem(UUID inventoryItemId, Pageable pageable) {
        InventoryItem item = resolveInventoryItem(inventoryItemId);
        enforceHospitalScope(item.getPharmacy());
        return withTransferStores(stockTransactionRepository.findByInventoryItemId(inventoryItemId, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<StockTransactionResponseDTO> listByPharmacy(UUID pharmacyId, Pageable pageable) {
        enforcePharmacyScope(pharmacyId);
        return withTransferStores(stockTransactionRepository.findByInventoryItemPharmacyId(pharmacyId, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<StockTransactionResponseDTO> listByPharmacyAndDateRange(
            UUID pharmacyId, LocalDateTime from, LocalDateTime to, Pageable pageable) {
        enforcePharmacyScope(pharmacyId);
        return withTransferStores(stockTransactionRepository.findByPharmacyAndDateRange(pharmacyId, from, to, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<StockTransactionResponseDTO> listByPharmacyAndType(
            UUID pharmacyId, StockTransactionType type, Pageable pageable) {
        enforcePharmacyScope(pharmacyId);
        return withTransferStores(stockTransactionRepository.findByInventoryItemPharmacyIdAndTransactionType(
                        pharmacyId, type, pageable));
    }

    @Override
    @Transactional(readOnly = true)
    public List<StockWitnessCandidateDTO> listWitnessCandidates() {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            return List.of();
        }
        UUID self = roleValidator.getCurrentUserId();
        // QA D2679, CR5: pharmacy staff first. A nurse, midwife or doctor is listed only when none of them can
        // witness; the administrator, never.
        Map<UUID, User> pharmacyStaff = new LinkedHashMap<>();
        Map<UUID, User> clinicians = new LinkedHashMap<>();
        for (UserRoleHospitalAssignment a : assignmentRepository.findStaffRowsByHospitalId(hospitalId)) {
            User user = a.getUser();
            if (!Boolean.TRUE.equals(a.getActive()) || user == null || !user.isActive() || user.isDeleted()
                    || a.getRole() == null
                    || user.getId() == null || user.getId().equals(self)
                    || !WITNESS_ROLE_CODES.contains(upper(a.getRole().getCode()))) {
                continue;
            }
            boolean pharmacyRole = ControlledStockWitness.PHARMACY_WITNESS_ROLE_CODES.contains(upper(a.getRole().getCode()));
            (pharmacyRole ? pharmacyStaff : clinicians).putIfAbsent(user.getId(), user);
        }
        Map<UUID, StockWitnessCandidateDTO> byUser = new LinkedHashMap<>();
        pharmacyStaff.forEach((id, user) -> byUser.put(id, new StockWitnessCandidateDTO(id, displayName(user),
                controlledStockWitness.confirmationMethodOf(user), false)));
        if (pharmacyStaff.isEmpty()) {
            clinicians.forEach((id, user) -> byUser.put(id, new StockWitnessCandidateDTO(id, displayName(user),
                    controlledStockWitness.confirmationMethodOf(user), true)));
        }
        return byUser.values().stream()
                .sorted(Comparator.comparing(StockWitnessCandidateDTO::displayName,
                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                .toList();
    }

    /**
     * QA D2679: no {@code @Transactional} here on purpose. A refused confirmation throws, and the witness's
     * failed attempt (the sign-in bucket, the audit row) must stay counted: each of those writes commits in its
     * own transaction, and the confirmation row is one repository save.
     */
    @Override
    public com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO confirmWitness(
            com.example.hms.payload.dto.pharmacy.WitnessConfirmationRequestDTO dto) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("witnessConfirmation.hospitalRequired");
        }
        UUID self = roleValidator.getCurrentUserId();
        User performer = self == null ? null : userRepository.findById(self).orElse(null);
        if (performer == null) {
            throw new BusinessException("pharmacy.currentUserUnknown");
        }
        com.example.hms.model.pharmacy.StockWitnessConfirmation confirmed =
                controlledStockWitness.confirmWitness(dto.getWitnessedBy(), dto.getSecret(), performer, hospitalId);
        User witness = userRepository.findById(confirmed.getWitnessUserId()).orElse(null);
        return new com.example.hms.payload.dto.pharmacy.WitnessConfirmationResponseDTO(confirmed.getWitnessUserId(),
                witness == null ? null : displayName(witness), confirmed.getMethod(), confirmed.getConfirmedAt(),
                confirmed.getExpiresAt());
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.pharmacy.ReturnableTransferDTO> listReturnableTransfers(UUID inventoryItemId, UUID stockLotId) {
        InventoryItem item = resolveInventoryItem(inventoryItemId);
        enforceHospitalScope(item.getPharmacy());
        if (stockLotId != null) requireLotOfItem(stockLotId, item);
        return stockTransactionRepository.findReturnablePairedTransfers(item.getId(), stockLotId != null, stockLotId).stream()
            .map(row -> {
                BigDecimal available = nz(row.getOutstandingQuantity()).min(nz(row.getDestinationQuantity()));
                if (row.getLotQuantity() != null) available = available.min(row.getLotQuantity());
                return new com.example.hms.payload.dto.pharmacy.ReturnableTransferDTO(row.getTransferId(), row.getStockLotId(), row.getDestinationName(),
                    row.getTransferredAt(), available.max(BigDecimal.ZERO));
            })
            .filter(row -> row.returnableQuantity().signum() > 0)
            .toList();
    }

    /** QA D932: the states a fill can be returned against (the same as requireReturnWithinDispense). */
    private static final List<com.example.hms.enums.DispenseStatus> RETURNABLE_FILL_STATES = List.of(
            com.example.hms.enums.DispenseStatus.COMPLETED, com.example.hms.enums.DispenseStatus.PARTIAL);
    /** A row count for one IN list: PostgreSQL takes at most 32767 bind values. */
    private static final int RETURNED_SUM_BATCH = 1000;

    /**
     * QA D932: a return of dispensed stock must name its dispense, and the
     * form had no way to: it cleared the reference and the server refused
     * every return ("Un retour de stock délivré doit indiquer sa délivrance").
     * The fills listed are those {@link #requireReturnWithinDispense} accepts
     * for this item and lot, with what each can still take back. Round 33
     * (CX-003 class): every one of them. The form stopped at the newest 50 fills,
     * fully returned ones included, so an older fill could not be returned at all.
     */
    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.pharmacy.ReturnableDispenseDTO> listReturnableDispenses(
            UUID inventoryItemId, UUID stockLotId) {
        InventoryItem item = resolveInventoryItem(inventoryItemId);
        enforceHospitalScope(item.getPharmacy());
        List<com.example.hms.model.pharmacy.Dispense> fills = returnableFills(item, stockLotId);
        if (fills == null || fills.isEmpty()) {
            return List.of();
        }
        Map<UUID, BigDecimal> returned = returnedSoFar(fills);
        // Review of #975 (minimum necessary): the patient's name is for the
        // roles that dispense; an inventory clerk picks the fill by its date,
        // quantity and lot.
        boolean showsPatient = roleValidator.hasAnyAuthority(
                "ROLE_PHARMACIST", "ROLE_STORE_MANAGER", "ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN");
        List<com.example.hms.payload.dto.pharmacy.ReturnableDispenseDTO> out = new java.util.ArrayList<>();
        for (com.example.hms.model.pharmacy.Dispense d : fills) {
            // S1777-1: a fill recorded in packs is listed in the unit the stock is counted in today.
            boolean inPacks = PackCountedQuantity.countsPacks(item, d.getCreatedAt());
            BigDecimal given = PackCountedQuantity.inTodaysUnit(d.getQuantityDispensed(), item, d.getCreatedAt());
            BigDecimal returnable = given.subtract(nz(returned.get(d.getId())));
            if (returnable.signum() <= 0) {
                continue;
            }
            out.add(new com.example.hms.payload.dto.pharmacy.ReturnableDispenseDTO(
                    d.getId(),
                    d.getPrescription() != null ? d.getPrescription().getId() : null,
                    showsPatient ? patientName(d.getPatient()) : null,
                    d.getMedicationName(),
                    d.getDispensedAt(),
                    given,
                    returnable,
                    inPacks && item.getUnit() != null ? item.getUnit() : d.getUnit(),
                    d.getStockLot() != null ? d.getStockLot().getLotNumber() : null,
                    d.getStockLot() != null ? d.getStockLot().getId() : null,
                    ClosedCircuitReturn.eligible(d, item.getPharmacy())));
        }
        return out;
    }

    private StockLot requireLotOfItem(UUID stockLotId, InventoryItem item) {
        StockLot lot = stockLotRepository.findById(stockLotId)
            .orElseThrow(() -> new ResourceNotFoundException("stockLot.notFound", stockLotId));
        if (lot.getInventoryItem() == null || !item.getId().equals(lot.getInventoryItem().getId())) {
            throw new BusinessException(MessageUtil.resolve("stockTransaction.lot.wrongItem"));
        }
        return lot;
    }

    /** Every fill of the item (of the lot, when one is named) a return may be booked against, newest first. */
    private List<com.example.hms.model.pharmacy.Dispense> returnableFills(InventoryItem item, UUID stockLotId) {
        if (stockLotId != null) {
            requireLotOfItem(stockLotId, item);
            return dispenseRepository.findReturnableFillsOfLot(stockLotId,
                    RETURNABLE_FILL_STATES);
        }
        // QA D3409 (r70): no lot named lists every fill of the item, from its lots and from none (the list stayed
        // empty until the lot was chosen, although the item is what the pharmacist knows first).
        List<com.example.hms.model.pharmacy.Dispense> fromLots = nzList(
                dispenseRepository.findReturnableFillsOfItemLots(item.getId(), RETURNABLE_FILL_STATES));
        if (item.getMedicationCatalogItem() == null || item.getPharmacy() == null) {
            return fromLots;
        }
        List<com.example.hms.model.pharmacy.Dispense> outOfLots = nzList(dispenseRepository
                .findReturnableFillsOutOfLots(
                        item.getPharmacy().getId(), item.getMedicationCatalogItem().getId(),
                        RETURNABLE_FILL_STATES));
        if (fromLots.isEmpty()) {
            return outOfLots;
        }
        List<com.example.hms.model.pharmacy.Dispense> all = new java.util.ArrayList<>(fromLots);
        all.addAll(outOfLots);
        all.sort(Comparator.comparing(com.example.hms.model.pharmacy.Dispense::getCreatedAt,
                Comparator.nullsLast(Comparator.reverseOrder())));
        return all;
    }

    private static List<com.example.hms.model.pharmacy.Dispense> nzList(
            List<com.example.hms.model.pharmacy.Dispense> list) {
        return list != null ? list : List.of();
    }

    /** What has already been returned against each fill, in one query. */
    private Map<UUID, BigDecimal> returnedSoFar(List<com.example.hms.model.pharmacy.Dispense> fills) {
        Map<UUID, BigDecimal> returned = new java.util.HashMap<>();
        List<UUID> ids = fills.stream().map(com.example.hms.model.pharmacy.Dispense::getId).toList();
        for (int from = 0; from < ids.size(); from += RETURNED_SUM_BATCH) {
            List<Object[]> rows = stockTransactionRepository.sumQuantityByReferences(
                    ids.subList(from, Math.min(from + RETURNED_SUM_BATCH, ids.size())), RETURNED_TYPES);
            collectReturned(rows, returned);
        }
        return returned;
    }

    private static void collectReturned(List<Object[]> rows, Map<UUID, BigDecimal> returned) {
        if (rows == null) {
            return;
        }
        for (Object[] row : rows) {
            if (row != null && row.length == 2 && row[0] instanceof UUID id && row[1] instanceof BigDecimal sum) {
                returned.put(id, sum);
            }
        }
    }

    private static String patientName(com.example.hms.model.Patient patient) {
        if (patient == null) {
            return null;
        }
        return patient.getFullName();
    }

    // ── Private helpers ──────────────────────────────────────────────────

    /** Movements written only by their own workflow, never typed on the movement form. */
    private static void refuseWorkflowMovements(StockTransactionType type) {
        // QA D3415 (r70): the quarantine is fed by returns and cancelled fills, and emptied by its destruction.
        if (type == StockTransactionType.QUARANTINE || type == StockTransactionType.DESTRUCTION) {
            throw new com.example.hms.exception.FieldBusinessException("transactionType",
                    MessageUtil.resolve("stockTransaction.quarantine.viaWorkflow"));
        }
        // QA R97-28: the discarded remainder of a dose is written by the dose alone, with its witness.
        if (type == StockTransactionType.ADMINISTRATION_WASTE) {
            throw new com.example.hms.exception.FieldBusinessException("transactionType",
                    MessageUtil.resolve("stockTransaction.administrationWaste.viaWorkflow"));
        }
        // QA R97-35: a pack conversion is written by the pack-size conversion alone.
        if (type == StockTransactionType.CONVERSION) {
            throw new com.example.hms.exception.FieldBusinessException("transactionType",
                    MessageUtil.resolve("stockTransaction.conversion.viaWorkflow"));
        }
        // QA D2670 (r65): a SALE leaves stock through the counter sale, which writes it with the sale's id.
        if (type == StockTransactionType.DISPENSE || type == StockTransactionType.SALE
                || type == StockTransactionType.WARD_DRAW) {
            throw new com.example.hms.exception.FieldBusinessException("transactionType", MessageUtil.resolve("stockTransaction.dispense.viaWorkflow"));
        }
    }

    /**
     * D82: a manual stock movement must be accountable and keep the lots and
     * the item total in step. Morphine was "dispensed" here with no
     * prescription, and adjusted +100 with no lot and no reason, leaving the
     * item at 145 while its only lot held 50.
     *
     * <ul>
     *   <li>DISPENSE is refused: medication leaves stock through the dispense
     *       workflow, which is tied to a prescription, never from here.</li>
     *   <li>Every movement other than a receipt carries a reason.</li>
     *   <li>An item that is tracked in lots moves through a lot, and the lot
     *       must be that item's own.</li>
     *   <li>Quantities are positive; an adjustment is signed but not zero, and
     *       negative when its reason writes stock off (QA D1243).</li>
     *   <li>Nothing is received into an expired lot (D108).</li>
     * </ul>
     */
    private void requireMovementIsAccountable(StockTransactionRequestDTO dto, InventoryItem item, StockLot lot) {
        StockTransactionType type = dto.getTransactionType();
        refuseWorkflowMovements(type);
        // QA R97-35: the reason a pack conversion writes is the workflow's own; a movement typed by hand never
        // carries it, or an adjustment would read as a conversion and leave the adjusted column.
        if (PackConversionMovement.claimsConversion(dto.getReason())) {
            throw new com.example.hms.exception.FieldBusinessException("reason",
                    MessageUtil.resolve("stockTransaction.conversion.viaWorkflow"));
        }
        // QA D615: a receipt here created no lot row, so an expired lot, a
        // lot number re-used with another expiry and an item total above its
        // lots all went through. Goods are received through the lot receipt
        // (POST /pharmacy/inventory/lots), which owns those rules; the portal
        // already uses it.
        if (type == StockTransactionType.RECEIPT) {
            throw new com.example.hms.exception.FieldBusinessException("transactionType", MessageUtil.resolve("stockTransaction.receipt.viaLots"));
        }
        BigDecimal quantity = dto.getQuantity();
        boolean quantityValid = quantity != null
                && (type == StockTransactionType.ADJUSTMENT ? quantity.signum() != 0 : quantity.signum() > 0);
        if (!quantityValid) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, MessageUtil.resolve("stockTransaction.quantity.invalid"));
        }
        if (dto.getReason() == null || dto.getReason().isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "stockTransaction.reason.required");
        }
        // QA D1243: a write-off reason (damage, expiry, loss) only removes stock.
        if (type == StockTransactionType.ADJUSTMENT && quantity.signum() > 0
                && StockWriteOffReason.isWriteOff(dto.getReason())) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, StockWriteOffReason.MUST_REMOVE_KEY);
        }
        if (lot != null) {
            if (lot.getInventoryItem() == null || !item.getId().equals(lot.getInventoryItem().getId())) {
                throw new com.example.hms.exception.FieldBusinessException("stockLotId", MessageUtil.resolve("stockTransaction.lot.wrongItem"));
            }
        } else if (stockLotRepository.existsByInventoryItemId(item.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("stockLotId", "stockTransaction.lot.required");
        }
    }

    /**
     * QA D964: a transfer sends the shortest-dated usable lot unless a reason
     * says otherwise; the reason is kept on the ledger row after the movement's
     * own reason ("... | FEFO: ..."). A write-off (negative adjustment) names
     * its lot on purpose (that lot is damaged or expiring) and is not FEFO.
     */
    private void requireFefoForTransfer(StockTransactionRequestDTO dto, StockLot lot) {
        if (dto.getTransactionType() != StockTransactionType.TRANSFER || lot == null) {
            return;
        }
        String reason = fefoLotPolicy.requireFefoOrReason(lot, dto.getFefoOverrideReason());
        if (reason != null) {
            String combined = dto.getReason().trim() + FEFO_LEDGER_SEPARATOR + reason;
            if (combined.length() > 500) {
                throw new com.example.hms.exception.FieldBusinessException("reason", "pharmacy.fefo.reasonTooLong",
                        String.valueOf(Math.max(0, 500 - dto.getReason().trim().length()
                                - FEFO_LEDGER_SEPARATOR.length())));
            }
            dto.setReason(combined);
        }
    }

    /** How a FEFO override follows a ledger reason; the ledger screen splits on it. */
    static final String FEFO_LEDGER_SEPARATOR = " | FEFO: ";

    /**
     * Movements that take stock off a lot or item, which a return may put back. The one list (review of #1239):
     * the cancel of a fill counts what is still out of a lot with it too ({@code DispenseServiceImpl.lotStillOut}).
     */
    static final Set<StockTransactionType> ISSUED_TYPES = java.util.Collections.unmodifiableSet(
            java.util.EnumSet.of(StockTransactionType.DISPENSE, StockTransactionType.TRANSFER, StockTransactionType.SALE));
    static final Set<StockTransactionType> RETURNED_TYPES = java.util.Collections.unmodifiableSet(
            java.util.EnumSet.of(StockTransactionType.RETURN));

    /**
     * QA D270 (bypass of D208): a manual RETURN put any quantity back, and a
     * lot received at 200 held 100 186. A return gives back what left: it is
     * bounded by what was dispensed or transferred out of that lot (or, for
     * an item not tracked in lots, that item) and not already returned. The
     * item row is locked first so concurrent returns are counted in turn.
     */
    private void requireReturnWithinIssued(InventoryItem item, StockLot lot, BigDecimal quantity) {
        inventoryItemRepository.lockById(item.getId());
        BigDecimal issued;
        BigDecimal returned;
        if (lot != null) {
            issued = stockTransactionRepository.sumQuantityForLot(lot.getId(), ISSUED_TYPES);
            returned = stockTransactionRepository.sumQuantityForLot(lot.getId(), RETURNED_TYPES);
        } else {
            issued = stockTransactionRepository.sumQuantityForItem(item.getId(), ISSUED_TYPES);
            returned = stockTransactionRepository.sumQuantityForItem(item.getId(), RETURNED_TYPES);
        }
        BigDecimal returnable = nz(issued).subtract(nz(returned));
        if (quantity.compareTo(returnable) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, "stockTransaction.return.exceedsIssued",
                    com.example.hms.utility.DisplayNumbers.quantity(returnable.max(BigDecimal.ZERO)));
        }
    }

    /**
     * QA D604: a return that names a dispense ({@code referenceId}) gives
     * back at most what that dispense delivered and was not returned yet
     * (a 4-unit fill took returns of 2, 3 and 4). The dispense row is locked
     * so two returns, or a return and the cancel of that fill, are counted
     * in turn. A cancelled fill already went back to stock, so nothing more
     * can be returned against it. A reference that is not a dispense (a
     * transfer) keeps the lot / item bound below.
     */
    private com.example.hms.enums.ReturnedStockOrigin requireReturnWithinDispense(StockTransactionRequestDTO dto,
                                                                                  InventoryItem item, StockLot lot) {
        boolean closedCircuit = Boolean.TRUE.equals(dto.getClosedCircuit());
        if (dto.getReferenceId() == null) {
            requireNoClosedCircuit(closedCircuit);
            attributeUnreferencedReturn(dto, item, lot);
            return com.example.hms.enums.ReturnedStockOrigin.OWN_STORE;
        }
        if (dispenseRepository == null) {
            // What the reference is cannot be told: the strictest origin.
            return com.example.hms.enums.ReturnedStockOrigin.PATIENT;
        }
        com.example.hms.model.pharmacy.Dispense dispense =
                dispenseRepository.findLockedById(dto.getReferenceId()).orElse(null);
        if (dispense == null) {
            requireNoClosedCircuit(closedCircuit);
            com.example.hms.model.pharmacy.PharmacySale sale = pharmacySaleRepository == null ? null
                    : pharmacySaleRepository.findLockedById(dto.getReferenceId()).orElse(null);
            if (sale != null) {
                ClinicalActor.requirePatientReturnRole();
                requireReturnOfSale(dto, item, lot, sale);
                return com.example.hms.enums.ReturnedStockOrigin.PATIENT;
            }
            requireReturnOfTransfer(dto, item, lot);
            return com.example.hms.enums.ReturnedStockOrigin.OWN_STORE;
        }
        // R1754-03: what a patient was given is taken back by the pharmacy or its stores, never an administrator alone.
        ClinicalActor.requirePatientReturnRole();
        if (dispense.getStatus() != com.example.hms.enums.DispenseStatus.COMPLETED
                && dispense.getStatus() != com.example.hms.enums.DispenseStatus.PARTIAL) {
            throw new com.example.hms.exception.FieldBusinessException("referenceId", MessageUtil.resolve("stockTransaction.return.dispenseNotReturnable"));
        }
        StockLot dispensedLot = dispense.getStockLot();
        boolean sameStock = dispensedLot != null
                ? lot != null && dispensedLot.getId().equals(lot.getId())
                : lot == null && dispense.getPharmacy() != null && item.getPharmacy() != null
                    && dispense.getPharmacy().getId() != null
                    && dispense.getPharmacy().getId().equals(item.getPharmacy().getId());
        if (!sameStock) {
            throw new BusinessException(MessageUtil.resolve("stockTransaction.return.wrongDispense"));
        }
        // S1777-1: the fill in the unit the stock is counted in today (a fill of 3 blisters takes back 30 tablets).
        BigDecimal returnable = PackCountedQuantity.inTodaysUnit(dispense.getQuantityDispensed(), item,
                dispense.getCreatedAt()).subtract(nz(
                stockTransactionRepository.sumQuantityForReference(dispense.getId(), RETURNED_TYPES)));
        if (dto.getQuantity().compareTo(returnable) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, "stockTransaction.return.exceedsDispensed",
                    com.example.hms.utility.DisplayNumbers.quantity(returnable.max(BigDecimal.ZERO)));
        }
        if (!closedCircuit) {
            return com.example.hms.enums.ReturnedStockOrigin.PATIENT;
        }
        ClosedCircuitReturn.require(dispense, item.getPharmacy(), roleValidator);
        return com.example.hms.enums.ReturnedStockOrigin.CLOSED_CIRCUIT;
    }

    /** The closed-circuit sign-off is only for the return of an inpatient fill. */
    private static void requireNoClosedCircuit(boolean closedCircuit) {
        if (closedCircuit) {
            throw new com.example.hms.exception.FieldBusinessException(ClosedCircuitReturn.FIELD,
                    ClosedCircuitReturn.INPATIENT_ONLY_KEY);
        }
    }

    /**
     * QA D2676 (r65): a return that names a counter sale gives back at most what that sale took off this lot (or
     * item) and was not returned yet. The sale row is locked so two returns are counted in turn. A sale of
     * another pharmacy, or not completed, is refused.
     */
    private void requireReturnOfSale(StockTransactionRequestDTO dto, InventoryItem item, StockLot lot,
                                     com.example.hms.model.pharmacy.PharmacySale sale) {
        if (sale.getPharmacy() == null || item.getPharmacy() == null
                || !sale.getPharmacy().getId().equals(item.getPharmacy().getId())
                || sale.getStatus() != com.example.hms.enums.PharmacySaleStatus.COMPLETED) {
            throw new com.example.hms.exception.FieldBusinessException("referenceId",
                    "stockTransaction.return.saleNotReturnable");
        }
        BigDecimal sold = BigDecimal.ZERO;
        for (com.example.hms.model.pharmacy.SaleLine line : sale.getLines()) {
            boolean sameStock = line.getStockLot() != null
                    ? lot != null && line.getStockLot().getId().equals(lot.getId())
                    : lot == null && line.getMedicationCatalogItem() != null && item.getMedicationCatalogItem() != null
                        && line.getMedicationCatalogItem().getId().equals(item.getMedicationCatalogItem().getId());
            if (sameStock) {
                // S1777-1: a sale recorded in packs, in the unit the stock is counted in today.
                sold = sold.add(PackCountedQuantity.inTodaysUnit(line.getQuantity(), item, sale.getCreatedAt()));
            }
        }
        if (sold.signum() <= 0) {
            throw new com.example.hms.exception.FieldBusinessException("referenceId",
                    "stockTransaction.return.saleNotReturnable");
        }
        // What already came back of this sale on this lot (or item).
        BigDecimal returned = lot != null
                ? stockTransactionRepository.sumQuantityForReferenceAndLot(sale.getId(), lot.getId(), RETURNED_TYPES)
                : stockTransactionRepository.sumQuantityForReferenceAndItem(sale.getId(), item.getId(), RETURNED_TYPES);
        BigDecimal returnable = sold.subtract(nz(returned));
        if (dto.getQuantity().compareTo(returnable) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, "stockTransaction.return.exceedsSold",
                    com.example.hms.utility.DisplayNumbers.quantity(returnable.max(BigDecimal.ZERO)));
        }
    }

    /**
     * QA D668/D675: a referenceId that is not a dispense (a prescription id,
     * a random UUID) was accepted and created stock. It must then be a
     * TRANSFER out of this lot (or item, for an unlotted item), and the
     * return is capped at what that transfer moved and has not come back.
     */
    private void requireReturnOfTransfer(StockTransactionRequestDTO dto, InventoryItem item, StockLot lot) {
        StockTransaction transfer = stockTransactionRepository.findById(dto.getReferenceId())
                .filter(t -> t.getTransactionType() == StockTransactionType.TRANSFER)
                .orElseThrow(() -> new BusinessException(
                        MessageUtil.resolve("stockTransaction.return.referenceNotReturnable")));
        boolean sameStock = transfer.getStockLot() != null
                ? lot != null && transfer.getStockLot().getId().equals(lot.getId())
                : lot == null && transfer.getInventoryItem() != null
                    && item.getId().equals(transfer.getInventoryItem().getId());
        if (!sameStock) {
            throw new BusinessException(MessageUtil.resolve("stockTransaction.return.referenceNotReturnable"));
        }
        BigDecimal returnable = PackCountedQuantity.inTodaysUnit(transfer.getQuantity(), item,
                transfer.getCreatedAt()).subtract(nz(
                stockTransactionRepository.sumQuantityForReference(transfer.getId(), RETURNED_TYPES)));
        if (dto.getQuantity().compareTo(returnable) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, "stockTransaction.return.exceedsDispensed",
                    com.example.hms.utility.DisplayNumbers.quantity(returnable.max(BigDecimal.ZERO)));
        }
    }

    /**
     * QA D653 then D668: a return that names no dispense was booked against
     * whichever open fill could take it, another prescription's included
     * (round-9 re-test). A return of a dispensed item names its dispense
     * now; a return without one only gives back stock that left this lot
     * (or item) by an unreferenced transfer and has not come back yet.
     */
    private void attributeUnreferencedReturn(StockTransactionRequestDTO dto, InventoryItem item, StockLot lot) {
        inventoryItemRepository.lockById(item.getId());
        if (stockTransactionRepository.hasPairedTransfer(item.getId(), lot != null, lot == null ? null : lot.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("referenceId",
                "stockTransaction.transfer.referenceRequired");
        }
        BigDecimal transferred;
        BigDecimal returned;
        if (lot != null) {
            transferred = stockTransactionRepository.sumQuantityForLot(lot.getId(), TRANSFERRED_TYPES);
            returned = stockTransactionRepository.sumUnreferencedQuantityForLot(lot.getId(), RETURNED_TYPES);
        } else {
            transferred = stockTransactionRepository.sumQuantityForItem(item.getId(), TRANSFERRED_TYPES);
            returned = stockTransactionRepository.sumUnreferencedQuantityForItem(item.getId(), RETURNED_TYPES);
        }
        if (dto.getQuantity().compareTo(nz(transferred).subtract(nz(returned))) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, "stockTransaction.return.dispenseRequired");
        }
    }

    private static final Set<StockTransactionType> TRANSFERRED_TYPES =
            java.util.EnumSet.of(StockTransactionType.TRANSFER);

    /**
     * QA D779: fills taken before the whole-unit rule left counted lots at
     * 7.5 tablets (the re-test item shows 3001434.5 on hand). Only an
     * adjustment can put that right, and the rule refused every fractional
     * one, so the half tablet could never be written off. An adjustment is
     * let through when it is exactly that correction: the count it moves
     * (the lot, else the item) is fractional now and whole afterwards.
     */
    private static boolean correctsALegacyFraction(StockTransactionRequestDTO dto, InventoryItem item, StockLot lot) {
        if (dto.getTransactionType() != StockTransactionType.ADJUSTMENT || dto.getQuantity() == null) {
            return false;
        }
        BigDecimal current = lot != null ? lot.getRemainingQuantity() : item.getQuantityOnHand();
        return current != null && !WholeUnitQuantity.isWhole(current)
                && WholeUnitQuantity.isWhole(current.add(dto.getQuantity()));
    }

    /**
     * Review of #1285: a RETURN says the state of its units (a missing one was counted intact and put back on sale);
     * « missing » is not a return, since nothing comes back.
     */
    private static void requireReturnCondition(StockTransactionRequestDTO dto) {
        if (dto.getStockCondition() == null) {
            throw new com.example.hms.exception.FieldBusinessException("stockCondition",
                    "stockTransaction.return.stockConditionRequired");
        }
        if (dto.getStockCondition().isLoss()) {
            throw new com.example.hms.exception.FieldBusinessException("stockCondition",
                    "stockTransaction.return.missingIsNotAReturn");
        }
    }

    /** The state a return's units are in (required on a RETURN, checked by requireReturnCondition). */
    private static com.example.hms.enums.ReturnedStockCondition conditionOf(StockTransactionRequestDTO dto) {
        return dto.getStockCondition();
    }

    private static BigDecimal nz(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    /**
     * QA D157 (D82 follow-up), D655: a manual movement of a controlled
     * substance, a receipt included, is witnessed (the rule lives in
     * {@link ControlledStockWitness}).
     */
    private User resolveWitness(StockTransactionRequestDTO dto, InventoryItem item, User performer) {
        if (!ControlledStockWitness.isControlled(item)) {
            return null;
        }
        return controlledStockWitness.resolve(dto.getWitnessedBy(), item, performer);
    }

    private static String upper(String code) {
        return code == null ? "" : code.toUpperCase(Locale.ROOT);
    }

    private static String displayName(User user) {
        String full = (Objects.toString(user.getFirstName(), "").trim() + " "
                + Objects.toString(user.getLastName(), "").trim()).trim();
        return full.isEmpty() ? user.getUsername() : full;
    }

    private InventoryItem resolveInventoryItem(UUID id) {
        return inventoryItemRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("inventoryItem.notFound", id));
    }

    private User resolvePerformer(UUID performedBy) {
        UUID userId = roleValidator.getCurrentUserId();
        if (userId == null) {
            throw new com.example.hms.exception.FieldBusinessException("performedBy", "stock.user.performingUnknown");
        }
        // D82: the movement is recorded against the signed-in user. A
        // caller-supplied performer let one user book a movement in a
        // colleague's name.
        if (performedBy != null && !performedBy.equals(userId)) {
            throw new com.example.hms.exception.FieldBusinessException("performedBy", MessageUtil.resolve("stockTransaction.performer.notSelf"));
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));
    }

    private void enforceHospitalScope(Pharmacy pharmacy) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId != null && pharmacy.getHospital() != null
                && !pharmacy.getHospital().getId().equals(hospitalId)) {
            throw new ResourceNotFoundException("pharmacy.notFound", pharmacy.getId());
        }
    }

    private void enforcePharmacyScope(UUID pharmacyId) {
        Pharmacy pharmacy = pharmacyRepository.findById(pharmacyId)
                .orElseThrow(() -> new ResourceNotFoundException("pharmacy.notFound", pharmacyId));
        enforceHospitalScope(pharmacy);
    }

    /**
     * Moves the quantities in the database, never by writing back a value
     * read earlier (#825 round 5): an adjustment racing a fill or a return of
     * the same lot used to overwrite it (lot 10, adjustment +5 reads 10, the
     * fill commits 9, the adjustment saved 15 instead of 14). Same queries
     * and same order as the dispense path: the lot first, then the item, so
     * the two paths cannot deadlock against each other.
     */
    private void applyQuantityChange(InventoryItem item, StockLot lot,
                                     StockTransactionType type, BigDecimal quantity) {
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        switch (type) {
            case DISPENSE, TRANSFER, SALE, WARD_DRAW -> takeOff(item, lot, quantity, now);
            case RECEIPT, RETURN -> putOn(item, lot, quantity, now);
            // Never through this path (requireMovementIsAccountable refuses them).
            case QUARANTINE, DESTRUCTION -> throw new com.example.hms.exception.FieldBusinessException(
                    "transactionType", "stockTransaction.quarantine.viaWorkflow");
            case CONVERSION -> throw new com.example.hms.exception.FieldBusinessException(
                    "transactionType", "stockTransaction.conversion.viaWorkflow");
            case ADMINISTRATION_WASTE -> throw new com.example.hms.exception.FieldBusinessException(
                    "transactionType", "stockTransaction.administrationWaste.viaWorkflow");
            // QA D143: a negative adjustment (a write-off) goes through the
            // guarded decrement, so it can never drive a lot or the item
            // below zero; a positive one adds.
            case ADJUSTMENT -> {
                if (quantity.signum() < 0) {
                    takeOff(item, lot, quantity.negate(), now);
                } else {
                    putOnWithinReceived(item, lot, quantity, now);
                }
            }
        }
        refreshIfManaged(lot);
        refreshIfManaged(item);
    }

    private void takeOff(InventoryItem item, StockLot lot, BigDecimal quantity, LocalDateTime now) {
        if (lot != null && stockLotRepository.decrementRemaining(lot.getId(), quantity, now) == 0) {
            throw new BusinessException("stock.lot.insufficient", lot.getLotNumber(), String.valueOf(quantity));
        }
        if (inventoryItemRepository.decrementOnHand(item.getId(), quantity, now) == 0) {
            throw new BusinessException("stock.item.insufficient", String.valueOf(quantity));
        }
    }

    /**
     * QA D405: a positive adjustment of a lot cannot take it above what it
     * received (lot 50 adjusted to 9999). Checked in the UPDATE itself, so a
     * concurrent return cannot slip past it.
     */
    private void putOnWithinReceived(InventoryItem item, StockLot lot, BigDecimal quantity, LocalDateTime now) {
        if (lot != null && stockLotRepository.incrementRemainingWithinReceived(lot.getId(), quantity, now) == 0) {
            // QA D1354 (round 30): the adjustment's quantity is what the lot cannot take.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_QUANTITY, MessageUtil.resolve("stockLot.quantity.aboveReceived"));
        }
        inventoryItemRepository.incrementOnHand(item.getId(), quantity, now);
    }

    private void putOn(InventoryItem item, StockLot lot, BigDecimal quantity, LocalDateTime now) {
        if (lot != null) {
            stockLotRepository.incrementRemaining(lot.getId(), quantity, now);
        }
        inventoryItemRepository.incrementOnHand(item.getId(), quantity, now);
    }

    private void refreshIfManaged(Object entity) {
        if (entity != null && entityManager != null && entityManager.contains(entity)) {
            entityManager.refresh(entity);
        }
    }

    private AuditEventType mapToAuditType(StockTransactionType type) {
        return switch (type) {
            case RECEIPT -> AuditEventType.STOCK_RECEIPT;
            case ADJUSTMENT -> AuditEventType.STOCK_ADJUSTMENT;
            case TRANSFER -> AuditEventType.STOCK_TRANSFER;
            case RETURN -> AuditEventType.STOCK_RETURN;
            case DISPENSE, SALE, QUARANTINE, DESTRUCTION, WARD_DRAW, CONVERSION, ADMINISTRATION_WASTE ->
                AuditEventType.STOCK_ADJUSTMENT;
        };
    }

    private void logAudit(AuditEventType eventType, String description, String resourceId) {
        try {
            UUID userId = roleValidator.getCurrentUserId();
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .userId(userId)
                    // QA D2924 (r66): the acting hospital anchors the row for the hospital admin's audit log.
                    .hospitalId(roleValidator.getCurrentHospitalId())
                    .eventType(eventType)
                    .eventDescription(description)
                    .status(AuditStatus.SUCCESS)
                    .resourceId(resourceId)
                    .entityType("STOCK_TRANSACTION")
                    .build());
        } catch (Exception e) {
            log.warn("Failed to log audit event {}: {}", eventType, e.getMessage());
        }
    }
}
