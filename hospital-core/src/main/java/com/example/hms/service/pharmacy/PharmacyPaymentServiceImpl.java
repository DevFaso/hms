package com.example.hms.service.pharmacy;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.PharmacyPaymentMethod;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.pharmacy.PharmacyPaymentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.PharmacyPayment;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentRequestDTO;
import com.example.hms.payload.dto.pharmacy.PharmacyPaymentResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyPaymentRepository;
import com.example.hms.service.pharmacy.payment.MobileMoneyGateway;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * T-41: pharmacy payment service implementation. Writes {@link PharmacyPayment}
 * records scoped to the caller's active hospital, and routes {@code MOBILE_MONEY}
 * payments through the configured {@link MobileMoneyGateway} (T-42).
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PharmacyPaymentServiceImpl implements PharmacyPaymentService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_AMOUNT = "amount";


    private static final String AUDIT_ENTITY = "PHARMACY_PAYMENT";
    /** Billing plan PR 11 (QA D2430): a payment key sent again for a different payment. */
    private static final String MSG_CLIENT_REQUEST_REUSED = "billing.payment.clientRequestReused";

    private final PharmacyPaymentRepository paymentRepository;
    private final DispenseRepository dispenseRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final UserRepository userRepository;
    private final PharmacyPaymentMapper paymentMapper;
    private final MobileMoneyGateway mobileMoneyGateway;
    private final RoleValidator roleValidator;
    private final PharmacyServiceSupport support;
    private final InventoryItemRepository inventoryItemRepository;
    /** QA D1129: a typed provider reference is recorded once across every till. */
    private final com.example.hms.service.payment.PaymentReferenceRegistry referenceRegistry;
    /** QA D1613 (Rex on #1130): the insurer's share already claimed on a dispense. */
    private final com.example.hms.repository.pharmacy.PharmacyClaimRepository claimRepository;

    /** QA D1032: the receipt counter. Setter-injected so hand-built test instances keep working. */
    private PharmacyReceiptNumberAllocator receiptNumberAllocator;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setReceiptNumberAllocator(PharmacyReceiptNumberAllocator receiptNumberAllocator) {
        this.receiptNumberAllocator = receiptNumberAllocator;
    }

    /** QA D6204 (r94): the hospital's tax office, for the notice the receipt prints. Setter-injected, as above. */
    private com.example.hms.service.billing.HospitalBillingPolicyService billingPolicy;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setBillingPolicy(com.example.hms.service.billing.HospitalBillingPolicyService billingPolicy) {
        this.billingPolicy = billingPolicy;
    }

    private Dispense loadDispenseForPayment(PharmacyPaymentRequestDTO dto, UUID hospitalId) {
        Dispense dispense = dispenseRepository.findLockedById(dto.getDispenseId())
                .orElseThrow(() -> new ResourceNotFoundException("dispense.notfound"));
        if (dispense.getPatient() == null
                || !dispense.getPatient().getId().equals(dto.getPatientId())) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "pharmacy.payment.patientMismatch");
        }
        if (dispense.getPharmacy() == null
                || dispense.getPharmacy().getHospital() == null
                || !hospitalId.equals(dispense.getPharmacy().getHospital().getId())) {
            throw new ResourceNotFoundException("dispense.notfound");
        }
        // QA D404: a cancelled dispense has nothing left to pay for.
        if (dispense.getStatus() == com.example.hms.enums.DispenseStatus.CANCELLED) {
            throw new com.example.hms.exception.FieldBusinessException("dispenseId", "pharmacy.payment.dispenseCancelled");
        }
        return dispense;
    }

    /**
     * QA D204: a dispense is paid once. The same payment sent again (a retry,
     * a double click) answers with the one already recorded; a different
     * one is refused instead of being added on top.
     *
     * <p>Review of #1408 (QA D4753): one exception. When the insurer's share fell after the patient paid theirs (the
     * claim was rejected, the plan lapsed or its rate dropped, another fill used up the ceiling), the patient's share
     * grew past what was paid. A payment of exactly that difference is a top-up: it is recorded (the returned
     * {@code Optional} is empty and {@code topUp} is set), so the fill can leave paid instead of on a deferral. Any
     * other second payment is still refused. Called with the dispense row locked.
     */
    private java.util.Optional<PharmacyPayment> findReplayedPayment(Dispense dispense, PharmacyPaymentRequestDTO dto,
                                                                    UUID hospitalId, boolean[] topUp) {
        java.util.Optional<PharmacyPayment> existing =
                paymentRepository.findFirstByDispense_IdOrderByCreatedAtAsc(dispense.getId());
        if (existing.isEmpty()) {
            return existing;
        }
        BigDecimal due = topUpDue(dispense, hospitalId);
        if (due.signum() > 0 && due.compareTo(dto.getAmount()) == 0) {
            topUp[0] = true;
            return java.util.Optional.empty();
        }
        if (samePayment(existing.get(), dto)) {
            return existing;
        }
        // A top-up sent again answers with the top-up already recorded.
        java.util.Optional<PharmacyPayment> laterSame = java.util.Objects.requireNonNullElse(
                        paymentRepository.findByDispense_IdAndStatus(dispense.getId(),
                                com.example.hms.enums.PharmacyPaymentStatus.POSTED), java.util.List.<PharmacyPayment>of())
                .stream().filter(p -> samePayment(p, dto)).findFirst();
        if (laterSame.isPresent()) {
            return laterSame;
        }
        throw new BusinessException("pharmacy.payment.alreadyPaid");
    }

    private static boolean samePayment(PharmacyPayment prior, PharmacyPaymentRequestDTO dto) {
        return prior.getAmount() != null && prior.getAmount().compareTo(dto.getAmount()) == 0
                && prior.getPaymentMethod() == dto.getPaymentMethod();
    }

    /**
     * Review of #1408: what the patient still owes on a fill already paid once: the patient's share now (the charge
     * less the insurer's share read now, {@link #insurerShareOf}) less what was paid (POSTED payments); zero when
     * nothing more is owed or the fill has no price.
     */
    private BigDecimal topUpDue(Dispense dispense, UUID hospitalId) {
        java.util.Optional<BigDecimal> charge = chargeOf(dispense);
        if (charge.isEmpty()) {
            return BigDecimal.ZERO;
        }
        BigDecimal insurer = java.util.Objects.requireNonNullElse(insurerShareOf(dispense, hospitalId), BigDecimal.ZERO);
        BigDecimal patientShare = charge.get().subtract(insurer.max(BigDecimal.ZERO)).max(BigDecimal.ZERO);
        return patientShare.subtract(heldOn(dispense)).max(BigDecimal.ZERO);
    }

    /**
     * QA D5041 (r83): what the fill comes to after the patient's returns ({@link InsuredFillReturns#netCharge}); its
     * charge when nothing came back, or when the service is built by hand without it.
     */
    private java.util.Optional<BigDecimal> chargeOf(Dispense dispense) {
        return insuredFillReturns != null ? insuredFillReturns.netCharge(dispense)
                : DispenseCharge.of(dispense, inventoryItemRepository);
    }

    /** QA D5041 (r83): the returns of a fill. Optional: a hand-built test instance may omit it. */
    private InsuredFillReturns insuredFillReturns;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInsuredFillReturns(InsuredFillReturns insuredFillReturns) {
        this.insuredFillReturns = insuredFillReturns;
    }

    /**
     * QA D5041 (r83): what the hospital holds from the patient on a fill: the POSTED payments less the refunds asked
     * for, approved or paid on it ({@link InsuredFillReturns#heldFrom}); the payments alone when built by hand.
     */
    private BigDecimal heldOn(Dispense dispense) {
        if (insuredFillReturns != null) {
            return insuredFillReturns.heldFrom(dispense);
        }
        return java.util.Objects.requireNonNullElse(
                paymentRepository.sumPostedForDispense(dispense.getId()), BigDecimal.ZERO);
    }

    /**
     * The provider reference of a mobile-money payment.
     *
     * <p>QA D1033: with no real provider configured (the mock gateway is the
     * fallback bean in every environment), a mobile-money payment is what
     * the cashier saw on the patient's phone: the typed transaction
     * reference is required and stored as typed. The mock is never asked
     * to "charge": it made a payment COMPLETED with no money moved and put
     * "MOCK-&lt;uuid&gt;" on a patient's receipt. With a real provider, the
     * patient's phone is charged and the provider's reference is kept.
     */
    private String mobileMoneyReference(PharmacyPaymentRequestDTO dto, Dispense dispense, Patient patient,
                                        String currency) {
        if (!isRealProvider()) {
            String typed = dto.getReferenceNumber();
            if (typed == null || typed.isBlank()) {
                throw new com.example.hms.exception.FieldBusinessException("referenceNumber", "pharmacy.payment.mobileMoneyReferenceRequired");
            }
            return typed.trim();
        }
        String phone = patient.getPhoneNumberPrimary();
        if (phone == null || phone.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("patientId", "pharmacy.payment.noMobileMoneyPhone");
        }
        try {
            MobileMoneyGateway.MobileMoneyCharge charge = mobileMoneyGateway.charge(
                    new MobileMoneyGateway.MobileMoneyChargeRequest(
                            phone,
                            dto.getAmount(),
                            currency,
                            "Pharmacie : " + dispense.getMedicationName(),
                            dispense.getId().toString()));
            return charge.providerReference();
        } catch (MobileMoneyGateway.MobileMoneyException e) {
            log.warn("Mobile-money charge failed for dispense {}: {}", dispense.getId(), e.getMessage());
            throw new BusinessException("pharmacy.payment.mobileMoneyFailed");
        }
    }

    @Override
    @Transactional
    public PharmacyPaymentResponseDTO createPayment(PharmacyPaymentRequestDTO dto) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();

        validateCreateRequest(dto, hospitalId);
        // Billing plan PR 9: Orange Money and Moov Money are totalled apart at the close.
        com.example.hms.enums.MobileMoneyOperator operator = com.example.hms.service.payment.MobileMoneyOperators
                .require(dto.getPaymentMethod(), dto.getMobileMoneyOperator(), "mobileMoneyOperator");

        Dispense dispense = loadDispenseForPayment(dto, hospitalId);

        // Billing plan PR 11 (QA D2430): the same checkout sent again after its answer was lost.
        PharmacyPayment keyed = findKeyedPayment(hospitalId, dispense, dto);
        // A replay answers with a payment recorded earlier: its receipt prints the prices kept on that payment
        // (QA D4186), never the list price read now.
        if (keyed != null) {
            return toReceiptResponse(keyed, false);
        }
        boolean[] topUp = {false};
        java.util.Optional<PharmacyPayment> replay = findReplayedPayment(dispense, dto, hospitalId, topUp);
        if (replay.isPresent()) {
            return toReceiptResponse(replay.get(), false);
        }
        if (!topUp[0]) {
            requireAmountIsPatientShare(dispense, dto.getAmount(), hospitalId);
        }

        Patient patient = patientRepository.findById(dto.getPatientId())
                .orElseThrow(() -> new ResourceNotFoundException("patient.notfound", dto.getPatientId()));

        Hospital hospital = hospitalRepository.findById(hospitalId)
                .orElseThrow(() -> new ResourceNotFoundException("hospital.notfound", hospitalId));

        // The payer of record is the authenticated cashier/pharmacist.
        UUID currentUserId = roleValidator.getCurrentUserId();
        if (currentUserId == null) {
            throw new BusinessException("pharmacy.currentUserUnknown");
        }
        if (dto.getReceivedBy() != null && !currentUserId.equals(dto.getReceivedBy())) {
            throw new com.example.hms.exception.FieldBusinessException("receivedBy", "pharmacy.payment.receivedByMismatch");
        }
        User receivedBy = userRepository.findById(currentUserId)
                .orElseThrow(() -> new ResourceNotFoundException("user.current.notfound"));
        // Billing plan PR 10 (QA D2672): the pharmacist's till today, before any operator is charged; a closed till
        // refuses the payment and nothing is written.
        java.util.UUID cashSessionId = stampPharmacyTill(hospitalId, currentUserId);

        String providerReference = dto.getReferenceNumber();
        String currency = dto.getCurrency() != null ? dto.getCurrency() : "XOF";
        // QA D1129: a mobile-money reference the cashier typed (not one a real
        // provider generated by charging) already on an invoice, copay, dispense
        // or sale payment of this hospital is the same money: refused before
        // anything is charged. An insurance authorisation is not a provider
        // transaction (one can cover several dispenses), so it is not checked.
        if (dto.getPaymentMethod() == PharmacyPaymentMethod.MOBILE_MONEY && !isRealProvider()) {
            referenceRegistry.requireUnused(hospitalId, providerReference, "referenceNumber");
        }

        if (dto.getPaymentMethod() == PharmacyPaymentMethod.MOBILE_MONEY) {
            providerReference = mobileMoneyReference(dto, dispense, patient, currency);
        }

        PharmacyPayment entity = paymentMapper.toEntity(dto, dispense, patient, hospital, receivedBy);
        entity.setReferenceNumber(providerReference);
        entity.setMobileMoneyOperator(operator);
        entity.setCurrency(currency);
        entity.setReceiptNumber(allocateReceiptNumber(hospital));
        entity.setClientRequestId(dto.getClientRequestId());
        entity.setCashSessionId(cashSessionId);
        // QA D4186 (r81): the price charged is kept on the payment, so its receipt reprints as first printed.
        PharmacyReceiptDetails.Charged charged = PharmacyReceiptDetails.chargedOf(entity, inventoryItemRepository, true);
        if (charged != null) {
            entity.setChargedUnitPrice(charged.unitPrice());
            entity.setChargedLineTotal(charged.lineTotal());
        }
        // QA D5040 (r83): the receipt names each payer from what was recorded, never from the line total less this
        // payment: a top-up after a rejected claim printed the patient's earlier 65 F as « Part de l'assureur ».
        entity.setInsurerShare(java.util.Objects.requireNonNullElse(insurerShareOf(dispense, hospitalId),
                BigDecimal.ZERO).max(BigDecimal.ZERO));
        entity.setPreviouslyPaid(heldOn(dispense).max(BigDecimal.ZERO));
        PharmacyPayment saved = saveKeyed(entity);

        String received = saved.getPaymentMethod() + " " + saved.getAmount() + " " + saved.getCurrency()
                + " for dispense " + dispense.getId();
        support.logPaymentPostedAfterCommit(
                topUp[0] ? "Pharmacy top-up payment " + received
                        + " (the patient's share grew after an earlier payment)"
                        : "Pharmacy payment " + received,
                saved.getId(), AUDIT_ENTITY, hospitalId);

        return toReceiptResponse(saved, true);
    }

    /**
     * Billing plan PR 11 (QA D2430): the payment this request's key already recorded at this hospital, when it
     * is the same payment (same dispense, amount and method). The key on another dispense, or for another
     * amount or method, is refused, never answered with the payment it first named. Called with the dispense
     * row locked, so a second submit waits for the first.
     */
    private PharmacyPayment findKeyedPayment(UUID hospitalId, Dispense dispense, PharmacyPaymentRequestDTO dto) {
        if (dto.getClientRequestId() == null) {
            return null;
        }
        PharmacyPayment prior = paymentRepository
                .findByHospital_IdAndClientRequestId(hospitalId, dto.getClientRequestId()).orElse(null);
        if (prior == null) {
            return null;
        }
        boolean same = prior.getDispense() != null && dispense.getId().equals(prior.getDispense().getId())
                && prior.getAmount() != null && prior.getAmount().compareTo(dto.getAmount()) == 0
                && prior.getPaymentMethod() == dto.getPaymentMethod();
        if (!same) {
            throw new com.example.hms.exception.ConflictException(
                    com.example.hms.utility.MessageUtil.resolve(MSG_CLIENT_REQUEST_REUSED));
        }
        return prior;
    }

    /** Saves the payment; a keyed one is flushed so a key another dispense took is refused here (V310). */
    private PharmacyPayment saveKeyed(PharmacyPayment entity) {
        if (entity.getClientRequestId() == null) {
            return paymentRepository.save(entity);
        }
        try {
            return paymentRepository.saveAndFlush(entity);
        } catch (org.springframework.dao.DataIntegrityViolationException refused) {
            if (String.valueOf(refused.getMostSpecificCause().getMessage()).contains("uk_pp_hospital_client_request")) {
                throw new com.example.hms.exception.ConflictException(
                        com.example.hms.utility.MessageUtil.resolve(MSG_CLIENT_REQUEST_REUSED));
            }
            throw refused;
        }
    }

    /** QA D1033: a configured provider, not the development fallback. */
    private boolean isRealProvider() {
        return mobileMoneyGateway != null
                && !com.example.hms.service.pharmacy.payment.MockMobileMoneyGateway.PROVIDER_CODE
                        .equals(mobileMoneyGateway.providerCode());
    }

    /** QA D1032: every payment read carries the receipt number stored when it was recorded. */
    private PharmacyPaymentResponseDTO toResponse(PharmacyPayment payment) {
        PharmacyPaymentResponseDTO dto = paymentMapper.toResponseDTO(payment);
        if (dto != null) {
            dto.setReceiptNumber(payment.getReceiptNumber());
        }
        return dto;
    }

    /**
     * QA D2310: one payment read for its receipt (the answer to the checkout, a single payment read) also
     * carries the receipt's lines: quantity, record number, cashier, pharmacy and, while the price read is the
     * price charged, the unit price. Lists stay plain: a price lookup per row is not a list's job.
     */
    private PharmacyPaymentResponseDTO toReceiptResponse(PharmacyPayment payment, boolean withPrices) {
        return toReceiptResponse(payment, withPrices, false);
    }

    /** QA D4186 (r81): {@code duplicate} marks a receipt opened again from the history (« Duplicata »). */
    private PharmacyPaymentResponseDTO toReceiptResponse(PharmacyPayment payment, boolean withPrices,
                                                         boolean duplicate) {
        PharmacyPaymentResponseDTO dto = toResponse(payment);
        if (dto != null) {
            dto.setReceipt(PharmacyReceiptDetails.of(payment, inventoryItemRepository, withPrices, duplicate,
                    previouslyPaidOf(payment)));
            // QA D6204 (r94): every receipt carries the hospital's fiscal notice (FiscalNoticeCoverageTest).
            dto.setTaxAttachment(PharmacyReceiptDetails.taxAttachmentOf(billingPolicy,
                    payment.getHospital() != null ? payment.getHospital().getId() : null));
        }
        return dto;
    }

    /**
     * QA D5040 (r83): what the patient had paid on the fill before this payment: the figure kept on it, else (a
     * payment taken before V491) the POSTED payments of the fill made before it.
     */
    private BigDecimal previouslyPaidOf(PharmacyPayment payment) {
        if (payment.getPreviouslyPaid() != null) {
            return payment.getPreviouslyPaid();
        }
        if (payment.getDispense() == null || payment.getDispense().getId() == null || payment.getId() == null
                || payment.getCreatedAt() == null) {
            return BigDecimal.ZERO;
        }
        return java.util.Objects.requireNonNullElse(paymentRepository.sumPostedForDispenseBefore(
                payment.getDispense().getId(), payment.getId(), payment.getCreatedAt()), BigDecimal.ZERO);
    }

    /**
     * QA D4186 (r81): the payments taken for fills of one of the hospital's pharmacies, newest first: the history
     * a paid receipt is reopened and reprinted from. Each row carries its receipt (patient, record number,
     * medication, the prices kept when it was taken), marked as a duplicate. The query is scoped to the acting
     * hospital: a pharmacy of another hospital lists nothing.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyPaymentResponseDTO> listByPharmacy(UUID pharmacyId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("pharmacy.payment.hospitalRequired");
        }
        Pageable newestFirst = org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(),
                Math.min(Math.max(pageable.getPageSize(), 1), 100));
        return paymentRepository.findHistoryForPharmacy(hospitalId, pharmacyId, newestFirst)
                .map(payment -> toReceiptResponse(payment, false, true));
    }

    /**
     * QA D1032: the payment's readable receipt number, allocated once; the
     * first allocation of a year can lose the counter-row insert race, and is
     * retried once (the invoice number's rule).
     */
    private String allocateReceiptNumber(Hospital hospital) {
        if (receiptNumberAllocator == null) {
            return null;
        }
        java.time.LocalDate today = java.time.LocalDate.now(java.time.ZoneId.systemDefault());
        try {
            return receiptNumberAllocator.next(hospital, today);
        } catch (org.springframework.dao.DataIntegrityViolationException firstOfYearRace) {
            return receiptNumberAllocator.next(hospital, today);
        }
    }

    @Override
    @Transactional(readOnly = true)
    public PharmacyPaymentResponseDTO getPayment(UUID id) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        PharmacyPayment entity = paymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("pharmacy.payment.notfound"));
        // SUPER_ADMIN with no active hospital may read across hospitals; otherwise enforce scope.
        if (hospitalId != null
                && (entity.getHospital() == null || !hospitalId.equals(entity.getHospital().getId()))) {
            throw new ResourceNotFoundException("pharmacy.payment.notfound");
        }
        // QA D4186 (r81): a payment read again is a reprint.
        return toReceiptResponse(entity, false, true);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyPaymentResponseDTO> listByDispense(UUID dispenseId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            // SUPER_ADMIN unscoped read (no active hospital).
            return paymentRepository.findByDispenseId(dispenseId, pageable).map(this::toResponse);
        }
        return paymentRepository.findByDispenseIdAndHospital_Id(dispenseId, hospitalId, pageable)
                .map(this::toResponse);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyPaymentResponseDTO> listByPatient(UUID patientId, Pageable pageable) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            return paymentRepository.findByPatientId(patientId, pageable).map(this::toResponse);
        }
        return paymentRepository.findByPatientIdAndHospital_Id(patientId, hospitalId, pageable)
                .map(this::toResponse);
    }

    /**
     * Patient self-service read path: does NOT call {@link RoleValidator#requireActiveHospitalId()}
     * because a patient caller has no staff hospital assignment. The caller (patient portal
     * controller) is responsible for verifying that {@code patientId} is the authenticated
     * patient's own ID before invoking this method.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<PharmacyPaymentResponseDTO> listByPatientForSelf(UUID patientId, Pageable pageable) {
        return paymentRepository.findByPatientId(patientId, pageable).map(this::toNamedResponse)
            .map(com.example.hms.service.support.PatientSafeView::pharmacyPayment);
    }

    /** QA r127 A-19: the patient's own row also says which medicine was paid for, and at which hospital. */
    private PharmacyPaymentResponseDTO toNamedResponse(PharmacyPayment payment) {
        PharmacyPaymentResponseDTO dto = toResponse(payment);
        if (dto != null) {
            dto.setMedicationName(payment.getDispense() != null ? payment.getDispense().getMedicationName() : null);
            dto.setHospitalName(payment.getHospital() != null ? payment.getHospital().getName() : null);
        }
        return dto;
    }

    /**
     * QA D264 (D204 did not hold): the charge comes from the inventory item's unit price; a dispense is paid once,
     * for exactly what the patient owes, and an unpriced one cannot be paid at all. QA D1613: with a live claim on
     * the dispense, the full charge collected on top of it is refused; the caller holds the dispense lock the claim
     * service takes too, and a replayed receipt has already answered before this check.
     *
     * <p>QA D3408 (r70): with an insurer share on the fill (a live claim, or a third-party cover approved by the
     * patient's coverage, {@link FillCoverShare#insurerShare}), the patient pays exactly the rest: the checkout
     * used to take only the whole charge, so the patient share could not be paid and the fill left on the voucher
     * whole. With no insurer share, the patient pays the whole charge.
     */
    private void requireAmountIsPatientShare(Dispense dispense, BigDecimal amount, UUID hospitalId) {
        BigDecimal insurer = insurerShareOf(dispense, hospitalId);
        if (insurer.signum() <= 0) {
            requireAmountMatchesCharge(dispense, amount);
            return;
        }
        BigDecimal charge = chargeOf(dispense)
                .orElseThrow(() -> new BusinessException("pharmacy.payment.noPrice"));
        BigDecimal patientShare = charge.subtract(insurer).max(BigDecimal.ZERO);
        if (amount.compareTo(patientShare) != 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT,
                    "pharmacy.payment.patientShareOnly", insurer, patientShare);
        }
    }

    private BigDecimal insurerShareOf(Dispense dispense, UUID hospitalId) {
        if (fillCoverShare != null) {
            return fillCoverShare.insurerShare(dispense, hospitalId);
        }
        return java.util.Objects.requireNonNullElse(claimRepository.sumLiveForDispense(dispense.getId()),
                BigDecimal.ZERO);
    }

    /** QA D3408: the insurer share of a fill. A required setter; a unit test built by hand may omit it. */
    private FillCoverShare fillCoverShare;

    @org.springframework.beans.factory.annotation.Autowired
    void setFillCoverShare(FillCoverShare fillCoverShare) {
        this.fillCoverShare = fillCoverShare;
    }

    private void requireAmountMatchesCharge(Dispense dispense, BigDecimal amount) {
        BigDecimal charge = chargeOf(dispense)
                .orElseThrow(() -> new BusinessException("pharmacy.payment.noPrice"));
        if (charge.compareTo(amount) != 0) {
            // QA D828: the number itself (grouped in the caller's language) and the
            // bundle writes "F CFA" after it, never a bare figure or the raw XOF code.
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "pharmacy.payment.amountMismatch", charge);
        }
    }

    private void validateCreateRequest(PharmacyPaymentRequestDTO dto, UUID hospitalId) {
        if (dto == null) {
            throw new BusinessException("pharmacy.payment.requestRequired");
        }
        if (dto.getAmount() == null || dto.getAmount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "pharmacy.payment.amountPositive");
        }
        // QA D204 (D184): the franc CFA has no minor unit.
        if (dto.getAmount().stripTrailingZeros().scale() > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.payment.wholeAmountOnly");
        }
        if (dto.getPaymentMethod() == null) {
            throw new com.example.hms.exception.FieldBusinessException("paymentMethod", "pharmacy.payment.methodRequired");
        }
        // QA D1611: the insurer's share of a dispense is a claim, not money at the checkout.
        com.example.hms.service.payment.TillPaymentMethods.requireReceivedAtTill(dto.getPaymentMethod(), "paymentMethod");
        // SUPER_ADMIN may have no active hospital; require one for payment creation.
        if (hospitalId == null) {
            throw new BusinessException("pharmacy.payment.hospitalRequired");
        }
        if (!hospitalId.equals(dto.getHospitalId())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "pharmacy.payment.hospitalMismatch");
        }
    }

    /** Billing plan PR 10 (V309, QA D2672): pharmacy money lands in the pharmacist's PHARMACY cash session. */
    private com.example.hms.service.billing.cash.CashSessionService cashSessions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCashSessionService(com.example.hms.service.billing.cash.CashSessionService service) {
        this.cashSessions = service;
    }

    private java.util.UUID stampPharmacyTill(java.util.UUID hospitalId, java.util.UUID cashierId) {
        return cashSessions == null ? null
                : cashSessions.stamp(com.example.hms.enums.CashTill.PHARMACY, hospitalId, cashierId);
    }
}
