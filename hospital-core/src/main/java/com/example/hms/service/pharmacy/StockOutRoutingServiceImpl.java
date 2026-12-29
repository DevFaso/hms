package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.enums.PharmacyType;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.enums.QueueClaimExitActor;
import com.example.hms.enums.QueueClaimReleaseReason;
import com.example.hms.enums.RoutingDecisionStatus;
import com.example.hms.enums.RoutingType;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.PrescriptionRoutingMapper;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.payload.dto.pharmacy.PartnerOptionDTO;
import com.example.hms.payload.dto.pharmacy.RoutingDecisionRequestDTO;
import com.example.hms.payload.dto.pharmacy.RoutingDecisionResponseDTO;
import com.example.hms.payload.dto.pharmacy.StockCheckResultDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class StockOutRoutingServiceImpl implements StockOutRoutingService {

    private final PrescriptionRepository prescriptionRepository;
    private final PharmacyRepository pharmacyRepository;
    private final InventoryItemRepository inventoryItemRepository;
    private final MedicationCatalogItemRepository medicationCatalogItemRepository;
    private final PrescriptionRoutingDecisionRepository routingDecisionRepository;
    private final DispenseRepository dispenseRepository;
    private final UserRepository userRepository;
    private final PrescriptionRoutingMapper routingMapper;
    private final RoleValidator roleValidator;
    private final PharmacyServiceSupport support;
    /** QA D899: the dispense DRUG rule, so a stock check and a fill agree on which drug an order is. */
    private final DispenseVerificationService dispenseVerificationService;
    private final com.example.hms.service.pharmacy.partner.PartnerNotificationChannel partnerChannel;
    private final PrescriberPharmacyNotifier prescriberNotifier;
    private final com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler withdrawnOrders;
    /**
     * G13: routing, printing and back-ordering end the work-queue claim
     * (plan rule 4). The unlocked partner writers (accept/reject, no-show,
     * confirm) never touch it: they do not hold the prescription row lock.
     */
    private final PrescriptionQueueClaimService queueClaimService;
    /** QA D792: whether an order ended with a stay, whatever its shape (the V233 rule). */
    private final com.example.hms.service.EndedStayOrderGuard endedStayOrders;
    /** QA D792 (#953 review, round 2): ends an ended-stay order once its partner offer closes. */
    private final com.example.hms.service.StayOrderDiscontinuation stayOrderDiscontinuation;
    /** K4-M3: no sensitive prescription by SMS, and none without the patient's consent on record. */
    private final com.example.hms.service.pharmacy.partner.PartnerSmsPrivacyGate privacyGate;

    private static final String AUDIT_ENTITY = "PRESCRIPTION_ROUTING";

    /** {@code prescription_routing_decisions.no_show_reason} is 1024 characters. */
    private static final int NO_SHOW_REASON_MAX_LENGTH = 1024;

    /**
     * What a pharmacist may route (to a partner, to paper, or to a back
     * order).
     *
     * <p>PENDING_STOCK and PARTNER_REJECTED are routable (gap G3): a back
     * order the supplier cannot fill goes to a partner instead, and a partner
     * that refused sends the order back to be routed elsewhere. Both used to
     * be dead ends. SENT_TO_PARTNER is deliberately NOT routable: its PARTNER
     * decision is still PENDING and a late "1" reply from that partner would
     * flip the prescription to PARTNER_ACCEPTED under the new route. The
     * pharmacist records the refusal first ({@link #partnerRespond}), or the
     * timeout sweep does it for them, and PARTNER_REJECTED is routable.
     * PARTIALLY_FILLED is routable so the remainder of a fill the shelf could
     * not complete can be back-ordered or sent to a partner.
     *
     * <p>PARTNER_ACCEPTED is routable too (gap G3, round 3): a partner that
     * accepted and then never delivered left the order with no exit at all —
     * not dispensable, not routable, reachable only by that partner
     * confirming a dispense that is not going to happen. Re-routing it
     * supersedes the accepted decision ({@link #supersedeOpenDecisions}), so
     * a late confirmation from the original partner is refused rather than
     * flipping an order somebody else has since filled.
     *
     * <p>TRANSMISSION_FAILED is routable: the SMS dispatch never reached a
     * pharmacy, and the dispatch only records that state when no other
     * pharmacy holds an open offer, so nobody else has the order.
     */
    static final Set<PrescriptionStatus> ROUTABLE_STATUSES = Set.of(
            PrescriptionStatus.SIGNED,
            PrescriptionStatus.TRANSMITTED,
            PrescriptionStatus.PARTIALLY_FILLED,
            PrescriptionStatus.PENDING_STOCK,
            PrescriptionStatus.PARTNER_REJECTED,
            PrescriptionStatus.PARTNER_ACCEPTED,
            PrescriptionStatus.TRANSMISSION_FAILED
    );

    /**
     * Pharmacies a prescription can be handed to from here. Both are reached by
     * SMS and reply through the same partner webhook; the directory the portal
     * offers for dispatch (PharmacyDirectoryController) lists both, so the
     * routing gate must admit both (G2).
     */
    static final Set<PharmacyType> EXTERNAL_PHARMACY_TYPES = Set.of(
            PharmacyType.PARTNER_PHARMACY,
            PharmacyType.COMMUNITY_PHARMACY
    );

    /** Decisions nothing has closed yet: a re-route supersedes these. */
    private static final Set<RoutingDecisionStatus> OPEN_DECISION_STATUSES =
            Set.of(RoutingDecisionStatus.PENDING, RoutingDecisionStatus.ACCEPTED);

    private static final String PRESCRIPTION_PREFIX = "Prescription ";

    /**
     * R117-D-11: an item's stock counted in the unit the order is written in, by the rule the fill applies
     * ({@link DispenseUnitForms}): 18 bottles of 100 mL cover an order of 100 mL (they were compared as 18 against
     * 100), and 20 tablets do not cover 3 blisters of 10. Any other stock is compared as it is counted.
     */
    static BigDecimal inOrderUnit(Prescription prescription, InventoryItem item) {
        BigDecimal onHand = item.getQuantityOnHand();
        BigDecimal perContainer = DispenseUnitForms.measurePerContainer(prescription.getQuantityUnit(), item.getUnit());
        if (perContainer != null) {
            return onHand.multiply(perContainer);
        }
        Integer perPack = DispenseUnitForms.unitsPerOrderedPack(prescription, item);
        return perPack == null ? onHand
                : onHand.divide(BigDecimal.valueOf(perPack.longValue()), 0, java.math.RoundingMode.FLOOR);
    }

    /**
     * Review of #1798: whether the fill would take what the order still owes from this item's containers, by the
     * rule the fill applies ({@link DispenseUnitForms#containerRelease}); true for stock not counted in containers
     * of the order's measure, and for an amount owed that is unknown. Controlled by the order or by the stock item,
     * as the fill reads it.
     */
    private boolean fillAccepts(Prescription prescription, InventoryItem item, BigDecimal owed) {
        BigDecimal perContainer = DispenseUnitForms.measurePerContainer(prescription.getQuantityUnit(), item.getUnit());
        if (perContainer == null || owed == null || owed.signum() <= 0) {
            return true;
        }
        boolean controlled = ControlledStockWitness.isControlled(item)
                || (controlledResolver != null && controlledResolver.isControlled(prescription));
        return DispenseUnitForms.containerRelease(owed, owed, perContainer, controlled).isPresent();
    }

    /** Whether the order is of a controlled substance. A required setter, wired by the application. */
    private PrescriptionControlledResolver controlledResolver;

    @org.springframework.beans.factory.annotation.Autowired
    public void setControlledResolver(PrescriptionControlledResolver controlledResolver) {
        this.controlledResolver = controlledResolver;
    }

    @Override
    @Transactional(readOnly = true)
    public StockCheckResultDTO checkStock(UUID prescriptionId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        Prescription prescription = findPrescription(prescriptionId, hospitalId);
        // Every question below — what is on hand, which partners exist — is
        // asked OF A HOSPITAL, so it is asked of the one that wrote the order,
        // not of the caller's scope. For a scoped caller they are the same
        // hospital (findPrescription has just proved it). For a super-admin in
        // global view the caller's scope is null, and passing that down would
        // have answered "0 on hand, no partner pharmacies" with confidence —
        // a wrong clinical answer that the page then offers a back order on.
        if (prescription.getHospital() == null) {
            // Only reachable for a global-view super-admin, because the scoped
            // path has already refused a hospital-less order. Answering it
            // would mean feeding null into all three queries and reporting
            // "0 on hand, no partners" about nothing.
            throw new ResourceNotFoundException("prescription.notfound");
        }
        UUID orderHospitalId = prescription.getHospital().getId();

        // QA D899: resolved by the rule the dispense lot picker applies, so
        // the shelf this answers about is the shelf the fill then takes from.
        List<MedicationCatalogItem> catalogItems = resolveCatalogItems(prescription, orderHospitalId);

        BigDecimal totalOnHand = BigDecimal.ZERO;
        // Review of #1798: the stock held in containers the fill would refuse for this order (a controlled liquid
        // whose owed amount whole bottles do not make exactly) is on hand, and covers nothing.
        BigDecimal unusable = BigDecimal.ZERO;
        BigDecimal owed = remainingQuantity(prescription);
        // QA D4193: the same stock, store by store (insertion order: the order the stores are read in).
        java.util.Map<UUID, StockCheckResultDTO.StoreStock> perStore = new java.util.LinkedHashMap<>();

        // One query per resolved item (almost always one) for hospital-wide
        // on-hand stock, which avoids N+1 across dispensaries.
        for (MedicationCatalogItem catalogItem : catalogItems) {
            List<InventoryItem> items = inventoryItemRepository
                    .findByPharmacyHospitalIdAndMedicationCatalogItemIdAndActiveTrue(
                            orderHospitalId, catalogItem.getId());
            for (InventoryItem item : items) {
                if (item.getPharmacy() != null
                        && item.getPharmacy().getPharmacyType() == PharmacyType.HOSPITAL_DISPENSARY
                        && item.getQuantityOnHand() != null) {
                    totalOnHand = totalOnHand.add(inOrderUnit(prescription, item));
                    if (!fillAccepts(prescription, item, owed)) {
                        unusable = unusable.add(inOrderUnit(prescription, item));
                    }
                    perStore.merge(item.getPharmacy().getId(),
                        new StockCheckResultDTO.StoreStock(item.getPharmacy().getId(), item.getPharmacy().getName(),
                            item.getQuantityOnHand(), item.getUnit()),
                        (held, more) -> new StockCheckResultDTO.StoreStock(held.pharmacyId(), held.pharmacyName(),
                            held.quantityOnHand().add(more.quantityOnHand()), held.unit()));
                }
            }
        }

        // QA D913 (#967 review): what the shelf must cover is what is still
        // OWED, the same remainder route, back-order and print use. A partially
        // filled order (routable) was compared against its full prescribed
        // quantity, and a legacy order without one against an invented 1 instead
        // of its regimen estimate. Unknown stays unknown (null on the wire, the
        // page then says "insufficient" without numbers); the comparison still
        // needs at least one unit on the shelf.
        BigDecimal remaining = owed;
        BigDecimal needed = remaining != null ? remaining : BigDecimal.ONE;
        boolean sufficient = totalOnHand.subtract(unusable).compareTo(needed) >= 0;

        List<PartnerOptionDTO> partnerOptions = new ArrayList<>();
        if (!sufficient) {
            List<Pharmacy> partners = pharmacyRepository.findByHospitalIdAndPharmacyTypeInAndActiveTrue(
                    orderHospitalId, EXTERNAL_PHARMACY_TYPES);
            for (Pharmacy partner : partners) {
                boolean hasOnFormulary = catalogItems.stream()
                        .anyMatch(catalogItem -> inventoryItemRepository
                                .findByPharmacyIdAndMedicationCatalogItemId(partner.getId(), catalogItem.getId())
                                .isPresent());
                partnerOptions.add(PartnerOptionDTO.builder()
                        .pharmacyId(partner.getId())
                        .pharmacyName(partner.getName())
                        .pharmacyType(partner.getPharmacyType().name())
                        .city(partner.getCity())
                        .phoneNumber(partner.getPhoneNumber())
                        .hasOnFormulary(hasOnFormulary)
                        .build());
            }
        }

        // pharmacyName/pharmacyId are intentionally null: quantityOnHand is the total across the hospital's own
        // stores; `stores` says what each one holds (QA D4193).
        return StockCheckResultDTO.builder()
                .stores(perStore.values().stream()
                    .sorted(java.util.Comparator.comparing(StockCheckResultDTO.StoreStock::pharmacyName,
                        java.util.Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
                    .toList())
                .medicationName(prescription.getMedicationName())
                .pharmacyName(null)
                .pharmacyId(null)
                .quantityOnHand(totalOnHand)
                .quantityRequired(remaining)
                .sufficient(sufficient)
                .partnerPharmacies(partnerOptions)
                .prescriptionStatus(prescription.getStatus() != null ? prescription.getStatus().name() : null)
                .routable(ROUTABLE_STATUSES.contains(prescription.getStatus()))
                .build();
    }

    /**
     * QA D1555: the one allergy re-check after the signature. A required setter: the application
     * always wires it; only a service built by hand in a unit test has none.
     */
    private com.example.hms.service.allergy.CurrentAllergyRecheck allergyRecheck;

    @org.springframework.beans.factory.annotation.Autowired
    public void setAllergyRecheck(com.example.hms.service.allergy.CurrentAllergyRecheck allergyRecheck) {
        this.allergyRecheck = allergyRecheck;
    }

    /** QA D1555: the routing gate of the re-check (AllergyRecheckGuardTest). */
    private com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement requireAllergyAcknowledged(Prescription prescription) {
        if (allergyRecheck == null) {
            return null;
        }
        return allergyRecheck.requirePrescriberReview(com.example.hms.service.allergy.CurrentAllergyRecheck.Gate.PARTNER_ROUTING, prescription,
                prescription.getMedicationName());
    }

    @Override
    @Transactional
    public RoutingDecisionResponseDTO routeToPartner(UUID prescriptionId, RoutingDecisionRequestDTO dto) {
        support.requireDispensingRole();
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        Prescription prescription = findPrescriptionForWrite(prescriptionId, hospitalId);
        validateRoutableStatus(prescription);
        // The offer names the catalogue item's strength to the partner: not for an order whose name states another.
        dispenseVerificationService.refuseStrengthConflict(prescription);

        UUID targetPharmacyId = dto.getTargetPharmacyId();
        if (targetPharmacyId == null) {
            // QA D1282 (sweep): named, so the form marks the field.
            throw new com.example.hms.exception.FieldBusinessException("targetPharmacyId", "stock.routing.targetRequired");
        }

        Pharmacy targetPharmacy = pharmacyRepository.findById(targetPharmacyId)
                .orElseThrow(() -> new ResourceNotFoundException("pharmacy.notfound"));

        if (!targetPharmacy.getHospital().getId().equals(hospitalId)) {
            throw new ResourceNotFoundException("pharmacy.notfound");
        }
        if (!EXTERNAL_PHARMACY_TYPES.contains(targetPharmacy.getPharmacyType())) {
            throw new BusinessException(
                    "stock.routing.targetTypeInvalid");
        }
        // The offer is an SMS and the send is best-effort: without a number the
        // prescription would leave the dispense queue and the patient be sent to
        // a pharmacy that was never told anything. Same check the SMS dispatch
        // path makes, and for the same reason.
        String targetPhone = targetPharmacy.getPhoneNumber();
        if (targetPhone == null || targetPhone.isBlank()) {
            throw new BusinessException("stock.routing.targetNoPhone");
        }
        // QA D1555: the partner fills it outside, so the order's drug is read against the patient's
        // CURRENT allergies before it leaves; the acknowledgement is kept on the routing decision.
        com.example.hms.service.allergy.CurrentAllergyRecheck.Acknowledgement allergyAck = requireAllergyAcknowledged(prescription);
        if (allergyAck != null) {
            dto.setReason(com.example.hms.service.allergy.CurrentAllergyRecheck.withRecordLine(dto.getReason(), allergyAck, 1024, "reason"));
        }

        User currentUser = resolveCurrentUser();
        // K4-M3 rules (b) then (a), before anything moves: a sensitive prescription is never offered by SMS
        // (the patient takes the printed copy), and none is offered without the patient's consent to this pharmacy.
        privacyGate.requireOfferAllowed(prescription, targetPharmacy, dto.getConsent(), currentUser);
        Patient patient = prescription.getPatient();
        BigDecimal remaining = remainingQuantity(prescription);
        supersedeOpenDecisions(prescription);

        // Update prescription
        prescription.setStatus(PrescriptionStatus.SENT_TO_PARTNER);
        prescription.setPharmacyId(targetPharmacy.getId());
        prescription.setPharmacyName(targetPharmacy.getName());
        prescription.setPharmacyContact(targetPharmacy.getPhoneNumber());
        prescription.setPharmacyAddress(targetPharmacy.getAddressLine1());
        prescriptionRepository.save(prescription);

        // Create routing decision
        dto.setRoutingType(RoutingType.PARTNER);
        PrescriptionRoutingMapper.RoutingContext ctx = new PrescriptionRoutingMapper.RoutingContext(
                prescription, targetPharmacy, currentUser, patient, remaining);
        PrescriptionRoutingDecision decision = routingMapper.toEntity(dto, ctx);
        PrescriptionRoutingDecision saved = routingDecisionRepository.save(decision);
        queueClaimService.releaseOnExit(prescription, QueueClaimReleaseReason.ROUTED,
                currentUser.getId(), QueueClaimExitActor.QUEUE_ROLE);

        if (allergyAck != null && allergyRecheck != null) {
            allergyRecheck.auditAfterCommit(allergyAck, currentUser.getId(), hospitalId,
                    patient != null ? patient.getId() : null, prescriptionId);
        }
        logAudit(AuditEventType.PRESCRIPTION_SENT_TO_PARTNER,
                PRESCRIPTION_PREFIX + prescriptionId + " routed to partner pharmacy " + targetPharmacy.getName(),
                prescriptionId.toString());

        // T-40: notify patient the medication is unavailable at hospital; routed to partner
        support.notifyOutOfStock(prescription, patient,
                PharmacyServiceSupport.OUT_OF_STOCK_PARTNER, targetPharmacy.getName());

        // T-54: notify the partner pharmacy via SMS (best-effort, never fails the routing)
        try {
            partnerChannel.sendPrescriptionOffer(saved, prescription, targetPharmacy);
        } catch (Exception ex) {
            log.warn("Partner outbound SMS failed for decision {}: {}", saved.getId(), ex.getMessage());
        }

        return routingMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional
    public RoutingDecisionResponseDTO printForPatient(UUID prescriptionId) {
        support.requireDispensingRole();
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        Prescription prescription = findPrescriptionForWrite(prescriptionId, hospitalId);
        validateRoutableStatus(prescription);

        User currentUser = resolveCurrentUser();
        Patient patient = prescription.getPatient();
        BigDecimal remaining = remainingQuantity(prescription);
        supersedeOpenDecisions(prescription);

        prescription.setStatus(PrescriptionStatus.PRINTED_FOR_PATIENT);
        prescriptionRepository.save(prescription);

        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .routingType(RoutingType.PRINT)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                // QA D1000: a key, rendered in the reader's language by the mapper.
                .reason(com.example.hms.mapper.pharmacy.RoutingReasonText.PRINT_KEY)
                .remainingQuantity(remaining)
                .status(RoutingDecisionStatus.COMPLETED)
                .decidedAt(LocalDateTime.now())
                .build();
        PrescriptionRoutingDecision saved = routingDecisionRepository.save(decision);
        queueClaimService.releaseOnExit(prescription, QueueClaimReleaseReason.ROUTED,
                currentUser.getId(), QueueClaimExitActor.QUEUE_ROLE);

        logAudit(AuditEventType.PRESCRIPTION_PRINTED,
                PRESCRIPTION_PREFIX + prescriptionId + " printed for patient",
                prescriptionId.toString());

        // T-40: notify patient the medication is unavailable; Rx printed for any pharmacy
        support.notifyOutOfStock(prescription, patient,
                PharmacyServiceSupport.OUT_OF_STOCK_PRINT);

        return routingMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional
    public RoutingDecisionResponseDTO backOrder(UUID prescriptionId, LocalDate estimatedRestockDate) {
        support.requireDispensingRole();
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        Prescription prescription = findPrescriptionForWrite(prescriptionId, hospitalId);
        validateRoutableStatus(prescription);

        User currentUser = resolveCurrentUser();
        Patient patient = prescription.getPatient();
        BigDecimal remaining = remainingQuantity(prescription);
        supersedeOpenDecisions(prescription);

        prescription.setStatus(PrescriptionStatus.PENDING_STOCK);
        prescriptionRepository.save(prescription);
        prescriberNotifier.notifyPrescriber(prescription, PrescriptionStatus.PENDING_STOCK);

        PrescriptionRoutingDecision decision = PrescriptionRoutingDecision.builder()
                .prescription(prescription)
                .routingType(RoutingType.BACKORDER)
                .decidedByUser(currentUser)
                .decidedForPatient(patient)
                .reason(com.example.hms.mapper.pharmacy.RoutingReasonText.BACK_ORDER_KEY)
                .remainingQuantity(remaining)
                .estimatedRestockDate(estimatedRestockDate)
                .status(RoutingDecisionStatus.PENDING)
                .decidedAt(LocalDateTime.now())
                .build();
        PrescriptionRoutingDecision saved = routingDecisionRepository.save(decision);
        // Restock may take days, far beyond the claim's TTL (decision D6).
        queueClaimService.releaseOnExit(prescription, QueueClaimReleaseReason.BACK_ORDERED,
                currentUser.getId(), QueueClaimExitActor.QUEUE_ROLE);

        logAudit(AuditEventType.PRESCRIPTION_BACKORDER,
                PRESCRIPTION_PREFIX + prescriptionId + " placed on back order"
                        + (estimatedRestockDate != null ? ", estimated restock: " + estimatedRestockDate : ""),
                prescriptionId.toString());

        // T-40: notify patient the medication is unavailable; back-ordered with optional restock date
        if (estimatedRestockDate != null) {
            support.notifyOutOfStock(prescription, patient,
                    PharmacyServiceSupport.OUT_OF_STOCK_BACKORDER_DATED, estimatedRestockDate.toString());
        } else {
            support.notifyOutOfStock(prescription, patient,
                    PharmacyServiceSupport.OUT_OF_STOCK_BACKORDER);
        }

        return routingMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional
    public RoutingDecisionResponseDTO partnerRespond(UUID routingDecisionId, boolean accepted) {
        support.requireDispensingRole();
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        PrescriptionRoutingDecision decision = routingDecisionRepository.findById(routingDecisionId)
                .orElseThrow(() -> new ResourceNotFoundException("routing.decision.notfound"));
        enforceDecisionHospitalScopeForWrite(decision, hospitalId);

        if (decision.getRoutingType() != RoutingType.PARTNER) {
            throw new BusinessException("stock.routing.responseNotPartner");
        }
        if (decision.getStatus() != RoutingDecisionStatus.PENDING) {
            throw new BusinessException("stock.routing.notPending");
        }

        Prescription prescription = decision.getPrescription();
        // QA D792 (#953 review, round 2): a ward order of a stay that has
        // ended is withdrawn now that its partner answers, accept or refuse;
        // either answer would otherwise put it back in the work queue, where
        // every action on it is refused. Then it closes as any withdrawn offer.
        endOrderOfEndedStay(prescription, "Pharmacist-recorded partner " + (accepted ? "acceptance" : "refusal"));
        if (com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.isWithdrawn(prescription)) {
            // An offer left open from before the withdrawal: close it, move nothing.
            return routingMapper.toResponseDTO(withdrawnOrders.closeOffer(decision, prescription,
                    "Pharmacist-recorded partner " + (accepted ? "acceptance" : "refusal")));
        }

        if (accepted) {
            com.example.hms.service.support.OrderReviewHoldGuard.refusePrescriptionIfHeld(prescription.getId(), "accepted");
            decision.setStatus(RoutingDecisionStatus.ACCEPTED);
            prescription.setStatus(PrescriptionStatus.PARTNER_ACCEPTED);
        } else {
            decision.setStatus(RoutingDecisionStatus.REJECTED);
            prescription.setStatus(PrescriptionStatus.PARTNER_REJECTED);
            // The refusing partner is no longer this order's pharmacy: the
            // work queue groups the row under the in-house dispensary and
            // shows the refusal from the decision (lastRefusedBy).
            prescription.clearPharmacy();
        }

        prescriptionRepository.save(prescription);
        PrescriptionRoutingDecision saved = routingDecisionRepository.save(decision);
        prescriberNotifier.notifyPrescriber(prescription, prescription.getStatus());

        logAudit(accepted ? AuditEventType.PRESCRIPTION_SENT_TO_PARTNER : AuditEventType.PRESCRIPTION_ROUTED_EXTERNAL,
                "Partner pharmacy " + (accepted ? "accepted" : "rejected")
                        + " prescription " + prescription.getId(),
                routingDecisionId.toString());

        // T-61: notify the patient when the partner accepts
        if (accepted) {
            try {
                partnerChannel.notifyPatientAccepted(decision, prescription.getPatient(), decision.getTargetPharmacy());
            } catch (Exception ex) {
                log.warn("Patient accept SMS failed: {}", ex.getMessage());
            }
        }

        return routingMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional
    public RoutingDecisionResponseDTO confirmPartnerDispense(UUID routingDecisionId) {
        support.requireDispensingRole();
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        PrescriptionRoutingDecision decision = routingDecisionRepository.findById(routingDecisionId)
                .orElseThrow(() -> new ResourceNotFoundException("routing.decision.notfound"));
        enforceDecisionHospitalScopeForWrite(decision, hospitalId);

        if (decision.getRoutingType() != RoutingType.PARTNER) {
            throw new BusinessException("stock.routing.dispenseNotPartner");
        }
        if (decision.getStatus() != RoutingDecisionStatus.ACCEPTED) {
            throw new BusinessException("stock.routing.dispenseNotAccepted");
        }

        Prescription prescription = decision.getPrescription();
        if (com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.isWithdrawn(prescription)) {
            // Exactly as the SMS confirmation: recorded and raised, the order
            // stays withdrawn, the patient is not told "dispensed".
            return routingMapper.toResponseDTO(withdrawnOrders.recordDispenseOfWithdrawn(
                    decision, prescription, "Pharmacist-recorded partner dispense"));
        }
        // A confirmation must not overwrite an open question: PENDING_CLARIFICATION
        // has no writer but this one, and silently stamping PARTNER_DISPENSED over
        // it would leave the pharmacist's question unanswerable for good.
        if (prescription.getStatus() == PrescriptionStatus.PENDING_CLARIFICATION) {
            throw new BusinessException("stock.routing.awaitingClarification");
        }
        if (com.example.hms.service.support.OrderReviewHoldGuard.isHeld(
                com.example.hms.enums.OrderReviewType.PRESCRIPTION, prescription.getId())) {
            withdrawnOrders.raiseDispenseOfHeld(decision, prescription, "Pharmacist-recorded partner dispense");
        }
        prescription.setStatus(PrescriptionStatus.PARTNER_DISPENSED);
        prescriptionRepository.save(prescription);
        prescriberNotifier.notifyPrescriber(prescription, PrescriptionStatus.PARTNER_DISPENSED);

        decision.setStatus(RoutingDecisionStatus.COMPLETED);
        PrescriptionRoutingDecision saved = routingDecisionRepository.save(decision);

        logAudit(AuditEventType.PRESCRIPTION_SENT_TO_PARTNER,
                "Partner pharmacy confirmed dispense for prescription " + prescription.getId(),
                routingDecisionId.toString());

        // T-61: notify the patient their medication has been dispensed by the partner
        try {
            partnerChannel.notifyPatientDispensed(decision, prescription.getPatient(), decision.getTargetPharmacy());
        } catch (Exception ex) {
            log.warn("Patient dispense SMS failed: {}", ex.getMessage());
        }

        return routingMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional
    public RoutingDecisionResponseDTO partnerNoShow(UUID routingDecisionId, String reason) {
        support.requireDispensingRole();
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        PrescriptionRoutingDecision decision = routingDecisionRepository.findById(routingDecisionId)
                .orElseThrow(() -> new ResourceNotFoundException("routing.decision.notfound"));
        enforceDecisionHospitalScopeForWrite(decision, hospitalId);

        if (reason == null || reason.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "stock.routing.noShowReasonRequired");
        }
        if (decision.getRoutingType() != RoutingType.PARTNER) {
            throw new BusinessException("stock.routing.noShowNotPartner");
        }
        if (decision.getStatus() != RoutingDecisionStatus.ACCEPTED) {
            throw new BusinessException("stock.routing.noShowNotAccepted",
                RoutingDecisionStatus.labelOf(decision.getStatus()));
        }

        String words = reason.trim();
        if (words.length() > NO_SHOW_REASON_MAX_LENGTH) {
            // Refused rather than shortened: eating the end of a sentence
            // somebody typed, with nothing on screen to say so, is not
            // something a pharmacy record should do quietly.
            throw new BusinessException("stock.routing.noShowReasonTooLong",
                    String.valueOf(words.length() - NO_SHOW_REASON_MAX_LENGTH));
        }

        Prescription prescription = decision.getPrescription();
        decision.setStatus(RoutingDecisionStatus.CANCELLED);
        // The fact and the pharmacist's words have columns of their own (V167),
        // so the routing reason the decision was taken for stays untouched and
        // nothing a client types can be mistaken for the fact.
        decision.setPartnerNoShow(true);
        decision.setNoShowReason(words);
        // QA D792 (#953 review, round 2): a no-show sends the order back to
        // SIGNED in the queue; a ward order of a stay that has ended goes
        // nowhere but DISCONTINUED (every queue action on it is refused).
        endOrderOfEndedStay(prescription, "Partner no-show");
        if (com.example.hms.service.pharmacy.partner.WithdrawnOrderPartnerHandler.isWithdrawn(prescription)) {
            // Never back into the in-house queue: SIGNED is dispensable, and
            // the prescriber withdrew this order. The no-show stays recorded.
            return routingMapper.toResponseDTO(
                    withdrawnOrders.closeOffer(decision, prescription, "Partner no-show"));
        }
        prescription.setStatus(PrescriptionStatus.SIGNED);
        // The partner that did not deliver is no longer this order's pharmacy.
        prescription.clearPharmacy();
        prescriptionRepository.save(prescription);
        PrescriptionRoutingDecision saved = routingDecisionRepository.save(decision);

        logAudit(AuditEventType.PRESCRIPTION_ROUTED_EXTERNAL,
                "Partner no-show recorded for prescription " + prescription.getId()
                        + "; returned to the hospital queue",
                routingDecisionId.toString());

        return routingMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<RoutingDecisionResponseDTO> listByPrescription(UUID prescriptionId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        // Enforce scope on the prescription before returning history
        findPrescription(prescriptionId, hospitalId);
        return routingDecisionRepository.findByPrescriptionId(prescriptionId, pageable)
                .map(routingMapper::toResponseDTO);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<RoutingDecisionResponseDTO> listByPatient(UUID patientId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new ResourceNotFoundException("routing.decision.notfound");
        }
        var decisions = hospitalId == null
            ? routingDecisionRepository.findByDecidedForPatientId(patientId, pageable)
            : routingDecisionRepository.findByDecidedForPatientIdAndPrescription_Hospital_Id(patientId, hospitalId, pageable);
        return decisions
                .map(d -> {
                    enforceDecisionHospitalScope(d, hospitalId);
                    return routingMapper.toResponseDTO(d);
                });
    }

    // ── Private helpers ──

    /**
     * Scope for a READ. A null {@code hospitalId} means a super-admin in
     * GLOBAL view, who has no single hospital to be in scope for, and the row
     * is then not narrowed — the stance of
     * {@code DispenseServiceImpl.enforceHospitalScope},
     * {@code PrescriptionClarificationService.findInScope} and the rest of the
     * hospital-scoped read surface. Dereferencing it answered that caller with
     * a 500 on every routing read.
     *
     * <p><b>Null alone is not the licence.</b> {@code requireActiveHospitalId}
     * has a second way of returning null: step 4 falls back to
     * {@code isSuperAdminFromAuth()}, which reads the AUTHORITIES, and
     * {@code RoleValidator}'s own Javadoc warns those can be inflated — an
     * impersonation context could carry ROLE_SUPER_ADMIN without the token
     * having been minted for one. Before this PR such a principal hit the
     * dereference and got a 500, which blocked the read by accident; widening
     * it to a cross-tenant read of another hospital's orders would be a real
     * escalation. So the unscoped path is gated on the discrete JWT claim,
     * the only safe signal for a cross-tenant decision, and anyone else with
     * no hospital is refused as before — as a 404 rather than a 500.
     */
    private Prescription findPrescription(UUID prescriptionId, UUID hospitalId) {
        return requirePrescriptionInScope(prescriptionRepository.findById(prescriptionId)
                .orElseThrow(() -> new ResourceNotFoundException("prescription.notfound")), hospitalId);
    }

    private Prescription requirePrescriptionInScope(Prescription prescription, UUID hospitalId) {
        if (hospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new ResourceNotFoundException("prescription.notfound");
        }
        if (hospitalId != null
                && (prescription.getHospital() == null
                    || !hospitalId.equals(prescription.getHospital().getId()))) {
            throw new ResourceNotFoundException("prescription.notfound");
        }
        return prescription;
    }

    /**
     * Scope for a WRITE, which is a different question from a read.
     *
     * <p>Reading across tenants is what a super-admin in global view is for.
     * ROUTING a prescription, recording a partner's answer or cancelling a
     * partner's claim is an act on one hospital's order, and letting an
     * unscoped caller do it would be a new permission rather than a bug fix —
     * it is also not what happened before, since the unguarded dereference
     * refused every one of these with a 500. The refusal is kept and only its
     * shape is fixed: pick a hospital first, and the same 404 the rest of this
     * surface answers with.
     */
    private Prescription findPrescriptionForWrite(UUID prescriptionId, UUID hospitalId) {
        if (hospitalId == null) {
            throw new ResourceNotFoundException("prescription.notfound");
        }
        // Locked (G15 rule 1): routing writes the prescription, a prepared
        // fill does not, so without the row lock both could commit.
        // The hospital is in the locking query (#825 security finding 3).
        Prescription prescription = requirePrescriptionInScope(prescriptionRepository
                .findByIdAndHospitalIdForUpdate(prescriptionId, hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("prescription.notfound")), hospitalId);
        // G15 AC-10: a prepared fill holds stock for this order at the
        // counter; sending the order elsewhere first would leave a bag nobody
        // may collect. Hand it over or cancel the preparation first.
        if (dispenseRepository.existsByPrescription_IdAndStatus(prescription.getId(), DispenseStatus.PENDING)) {
            throw new ConflictException(MessageUtil.resolve("dispense.ready.openPreparation"));
        }
        return prescription;
    }

    /**
     * Same global-view stance as {@link #findPrescription} for the HOSPITAL
     * check. A decision with no prescription is refused whoever is asking:
     * every caller of this method goes on to read or act on that prescription.
     */
    private void enforceDecisionHospitalScope(PrescriptionRoutingDecision decision, UUID hospitalId) {
        if (decision.getPrescription() == null) {
            throw new ResourceNotFoundException("routing.decision.notfound");
        }
        // Same reasoning as findPrescription: a null hospital only licenses an
        // unscoped read for a principal the JWT itself calls a super-admin.
        if (hospitalId == null && !roleValidator.isSuperAdminFromJwtClaim()) {
            throw new ResourceNotFoundException("routing.decision.notfound");
        }
        if (hospitalId != null
                && (decision.getPrescription().getHospital() == null
                    || !hospitalId.equals(decision.getPrescription().getHospital().getId()))) {
            throw new ResourceNotFoundException("routing.decision.notfound");
        }
    }

    /** Write counterpart of {@link #enforceDecisionHospitalScope}; see
     * {@link #findPrescriptionForWrite} for why a write is not a read. */
    private void enforceDecisionHospitalScopeForWrite(PrescriptionRoutingDecision decision, UUID hospitalId) {
        if (hospitalId == null) {
            throw new ResourceNotFoundException("routing.decision.notfound");
        }
        enforceDecisionHospitalScope(decision, hospitalId);
    }

    /**
     * Whatever this order was waiting for, the pharmacist has just decided
     * something else: every decision still open (a back order waiting for
     * stock, a partner offer, a partner that accepted and never delivered)
     * is CANCELLED so the routing history reads as it happened — and so a
     * late partner reply cannot act on a decision this route replaced.
     * Best-effort: a bookkeeping miss must not stop the re-route.
     */
    private void supersedeOpenDecisions(Prescription prescription) {
        try {
            for (PrescriptionRoutingDecision decision
                    : routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescription.getId())) {
                if (OPEN_DECISION_STATUSES.contains(decision.getStatus())) {
                    decision.setStatus(RoutingDecisionStatus.CANCELLED);
                    routingDecisionRepository.save(decision);
                }
            }
        } catch (RuntimeException ex) {
            log.warn("Could not supersede the open routing decisions of prescription {}: {}",
                    prescription.getId(), ex.getMessage());
        }
    }

    /**
     * What this routing is actually for. A partially filled order routes its
     * REMAINDER: the partner SMS, the printed copy and the supplier's back
     * order all used to carry the full prescribed amount, which invites the
     * external filler to hand over a second complete course.
     */
    private BigDecimal remainingQuantity(Prescription prescription) {
        BigDecimal dispensedToDate = dispenseRepository
                .sumQuantityDispensedForPrescription(prescription.getId(), DispenseRepository.NOT_A_FILL);
        return FillAccounting.remaining(prescription, dispensedToDate);
    }

    /**
     * QA D792 (#953 review, round 2): the partner offer was what kept a ward
     * order of an ended stay live; once it closes the order is discontinued
     * as the discharge would have (StayOrderDiscontinuation). A no-op for
     * every other order.
     */
    private void endOrderOfEndedStay(Prescription prescription, String trigger) {
        stayOrderDiscontinuation.discontinueIfStayEnded(prescription, roleValidator.getCurrentUserId(), trigger);
    }

    private void validateRoutableStatus(Prescription prescription) {
        com.example.hms.service.support.DeceasedPatientGuard.refuseNewCare(prescription.getPatient());
        com.example.hms.service.support.OrderReviewHoldGuard.refusePrescriptionIfHeld(prescription.getId(), "prescriptionId");
        if (!ROUTABLE_STATUSES.contains(prescription.getStatus())) {
            throw new BusinessException("stock.routing.notRoutable", prescription.getStatus() == null ? "" : prescription.getStatus().localizedLabel());
        }
        // QA D792: a ward order of an ended stay is not sent to a partner,
        // printed for the patient or back-ordered: the patient has gone home
        // without it, and only a take-home order goes with them.
        if (endedStayOrders.endedWithAStay(prescription)) {
            throw new BusinessException("pharmacy.prescription.stayEnded");
        }
    }

    /**
     * QA D899: the catalog item(s) a prescription is for, at the order's own
     * hospital. This used to be the exact {@code medicationCode} and nothing
     * else, so every order written as free text ("Amoxicilline", no code)
     * resolved to no item and was reported "out of stock, 0 on hand" while
     * the dispense lot picker offered the 300-unit lot and the fill went
     * through. The order of evidence is the dispense one:
     * <ol>
     *   <li>the catalog item picked at order time (V221), when it is this
     *       hospital's;</li>
     *   <li>the exact formulary code;</li>
     *   <li>otherwise every catalog item stocked here that the dispense DRUG
     *       check accepts ({@link DispenseVerificationService#matchesPrescribedDrug}:
     *       RxNorm/ATC code, then the accent- and case-folded name).</li>
     * </ol>
     * An order with neither code nor name resolves to nothing: the DRUG check
     * is permissive there (it would accept any lot), which must not turn into
     * "the whole shelf is in stock" here.
     */
    private List<MedicationCatalogItem> resolveCatalogItems(Prescription prescription, UUID hospitalId) {
        UUID pickedId = prescription.getMedicationCatalogItemId();
        if (pickedId != null) {
            java.util.Optional<MedicationCatalogItem> picked =
                    medicationCatalogItemRepository.findByIdAndHospital_Id(pickedId, hospitalId);
            if (picked.isPresent()) {
                return List.of(picked.get());
            }
        }
        String code = prescription.getMedicationCode();
        boolean hasCode = code != null && !code.isBlank();
        if (hasCode) {
            java.util.Optional<MedicationCatalogItem> coded =
                    medicationCatalogItemRepository.findByHospitalIdAndCode(hospitalId, code.trim());
            if (coded.isPresent()) {
                return List.of(coded.get());
            }
        }
        String name = prescription.getMedicationName();
        if (!hasCode && (name == null || name.isBlank())) {
            return List.of();
        }
        java.util.Map<UUID, MedicationCatalogItem> matched = new java.util.LinkedHashMap<>();
        for (InventoryItem item : inventoryItemRepository.findActiveWithCatalogItemByHospitalId(hospitalId)) {
            MedicationCatalogItem catalogItem = item.getMedicationCatalogItem();
            if (catalogItem != null && catalogItem.getId() != null
                    && !matched.containsKey(catalogItem.getId())
                    && dispenseVerificationService.matchesPrescribedDrug(prescription, catalogItem)) {
                matched.put(catalogItem.getId(), catalogItem);
            }
        }
        return new ArrayList<>(matched.values());
    }

    private User resolveCurrentUser() {
        UUID userId = roleValidator.getCurrentUserId();
        if (userId == null) {
            throw new BusinessException("stock.user.unknown");
        }
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));
    }

    private void logAudit(AuditEventType eventType, String description, String resourceId) {
        support.logAudit(eventType, description, resourceId, AUDIT_ENTITY);
    }
}
