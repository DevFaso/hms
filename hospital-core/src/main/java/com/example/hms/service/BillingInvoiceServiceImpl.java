package com.example.hms.service;

import com.example.hms.enums.InvoiceStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.BillingInvoiceMapper;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.InvoiceItem;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.BillingInvoiceRequestDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceSearchRequest;
import com.example.hms.payload.dto.InvoicePdfResponseDTO;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.InvoiceItemRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.PaymentTransactionRepository;
import com.example.hms.enums.PaymentMethod;
import com.example.hms.enums.PaymentStatus;
import com.example.hms.enums.AuditEventType;
import com.example.hms.payload.dto.PaymentTransactionResponseDTO;
import com.example.hms.model.PaymentTransaction;
import com.example.hms.payload.dto.portal.PatientPaymentRequestDTO;
import com.example.hms.utility.RoleValidator;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.context.i18n.LocaleContextHolder;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

@Service
public class BillingInvoiceServiceImpl implements BillingInvoiceService {
    /** Request properties a refusal names (QA D1352 class, round 30). */
    private static final String FIELD_AMOUNT = "amount";
    private static final String FIELD_INVOICE_ITEM_ID = "invoiceItemId";
    private static final String FIELD_STATUS = "status";


    private static final String BILLING_INVOICE_NOT_FOUND = "billinginvoice.notfound";
    /** QA D1293: a payment without a method. */
    private static final String MSG_PAYMENT_METHOD_REQUIRED = "billing.payment.methodRequired";
    private static final String MSG_REFERENCE_REQUIRED = "billing.payment.referenceRequired";
    /** Billing plan PR 11 (QA D2430): a payment key sent again for a different payment. */
    static final String MSG_CLIENT_REQUEST_REUSED = "billing.payment.clientRequestReused";
    /** QA D1069: the longest cancellation reason kept (the column is 500). */
    static final int CANCEL_REASON_MAX = 500;
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(BillingInvoiceServiceImpl.class);

    /** Optional so the unit tests that build the service by hand keep working. */
    private AuditEventLogService auditEventLogService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAuditEventLogService(AuditEventLogService auditEventLogService) {
        this.auditEventLogService = auditEventLogService;
    }

    private final BillingInvoiceRepository invoiceRepository;
    private final PatientRepository patientRepository;
    private final HospitalRepository hospitalRepository;
    private final EncounterRepository encounterRepository;
    private final InvoiceItemRepository invoiceItemRepository;
    private final PdfInvoiceService pdfInvoiceService;
    private final BillingInvoiceMapper invoiceMapper;
    private final RoleValidator roleValidator;
    private final PaymentTransactionRepository paymentTransactionRepository;
    private final ActingScopeResolver actingScopeResolver;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final InvoiceNumberAllocator invoiceNumberAllocator;
    /** QA D1129: one provider reference, recorded once across every till. */
    private final com.example.hms.service.payment.PaymentReferenceRegistry referenceRegistry;

    public BillingInvoiceServiceImpl(
            BillingInvoiceRepository invoiceRepository,
            PatientRepository patientRepository,
            HospitalRepository hospitalRepository,
            EncounterRepository encounterRepository,
            InvoiceItemRepository invoiceItemRepository,
            PdfInvoiceService pdfInvoiceService,
            BillingInvoiceMapper invoiceMapper,
            RoleValidator roleValidator,
            PaymentTransactionRepository paymentTransactionRepository,
            ActingScopeResolver actingScopeResolver,
            PatientHospitalRegistrationRepository registrationRepository,
            InvoiceNumberAllocator invoiceNumberAllocator,
            org.springframework.transaction.PlatformTransactionManager transactionManager,
            com.example.hms.service.payment.PaymentReferenceRegistry referenceRegistry) {
        this.referenceRegistry = referenceRegistry;
        this.invoiceRepository = invoiceRepository;
        this.patientRepository = patientRepository;
        this.hospitalRepository = hospitalRepository;
        this.encounterRepository = encounterRepository;
        this.invoiceItemRepository = invoiceItemRepository;
        this.pdfInvoiceService = pdfInvoiceService;
        this.invoiceMapper = invoiceMapper;
        this.roleValidator = roleValidator;
        this.paymentTransactionRepository = paymentTransactionRepository;
        this.actingScopeResolver = actingScopeResolver;
        this.registrationRepository = registrationRepository;
        this.invoiceNumberAllocator = invoiceNumberAllocator;
        this.createTx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.replayTx = new org.springframework.transaction.support.TransactionTemplate(transactionManager);
        this.replayTx.setReadOnly(true);
    }

    /**
     * QA D537: reads the creator for the create response. createdByUser is a
     * read-only association, so the freshly built entity had it null and the
     * create response said createdByName=null.
     */
    private com.example.hms.repository.UserRepository userRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setUserRepository(com.example.hms.repository.UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    /** Billing-money plan PR 8: the refunds (money out); optional so the hand-built unit tests keep working. */
    private com.example.hms.repository.InvoiceRefundRepository refundRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRefundRepository(com.example.hms.repository.InvoiceRefundRepository refundRepository) {
        this.refundRepository = refundRepository;
    }

    /**
     * Billing-money plan PR 7: the payer's coverage applied when an invoice is issued, recomputed when a credit note
     * changes a line, cancelled with the invoice. Optional so the hand-built unit tests keep working.
     */
    private com.example.hms.service.billing.InvoiceCoverageService coverageService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCoverageService(com.example.hms.service.billing.InvoiceCoverageService coverageService) {
        this.coverageService = coverageService;
    }

    /** QA r117 M-04: the insurer's part of each draft of the list; null in a hand-built unit test. */
    private com.example.hms.service.billing.DraftInsurerEstimates draftEstimates;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDraftEstimates(com.example.hms.service.billing.DraftInsurerEstimates draftEstimates) {
        this.draftEstimates = draftEstimates;
    }

    /** QA r117 M-09: says why an insured patient pays everything; null in a hand-built unit test. */
    private com.example.hms.service.billing.CoverageWithoutPlan coverageWithoutPlan;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCoverageWithoutPlan(com.example.hms.service.billing.CoverageWithoutPlan coverageWithoutPlan) {
        this.coverageWithoutPlan = coverageWithoutPlan;
    }

    /** QA R116-P2-01: refuses issuing a draft that still bills a withdrawn order; null in a hand-built unit test. */
    private com.example.hms.service.billing.CancelledOrderBilling cancelledOrderBilling;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCancelledOrderBilling(com.example.hms.service.billing.CancelledOrderBilling cancelledOrderBilling) {
        this.cancelledOrderBilling = cancelledOrderBilling;
    }

    /**
     * QA r128: care a checkout counted as billed on this invoice is charged to its visit when the invoice stops
     * billing it (cancelled, or a credit note). Null in a hand-built unit test.
     */
    private com.example.hms.service.billing.CountedCare countedCare;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCountedCare(com.example.hms.service.billing.CountedCare countedCare) {
        this.countedCare = countedCare;
    }

    /** Review of #1775: the consultation fee of an episode is never lost with its invoice. Optional like the above. */
    private com.example.hms.service.billing.EpisodeFeeGuard episodeFee;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setEpisodeFee(com.example.hms.service.billing.EpisodeFeeGuard episodeFee) {
        this.episodeFee = episodeFee;
    }

    private void attachCreator(BillingInvoice invoice, UUID creatorId) {
        if (creatorId != null && userRepository != null) {
            userRepository.findById(creatorId).ifPresent(invoice::setCreatedByUser);
        }
    }

    private final org.springframework.transaction.support.TransactionTemplate createTx;
    private final org.springframework.transaction.support.TransactionTemplate replayTx;

    @Override
    public BillingInvoiceResponseDTO createInvoice(BillingInvoiceRequestDTO dto, Locale locale) {
        // The invoice is written at the caller's acting hospital: a hospital
        // named in the body is a claim, not a scope. Global view must pick one.
        UUID hospitalId = actingScopeResolver.requirePinned();
        try {
            return createTx.execute(status -> createAt(hospitalId, dto));
        } catch (org.springframework.dao.DataIntegrityViolationException lostRace) {
            // QA D94: two submits with the same key both missed the lookup and the
            // second hit uk_bi_hospital_client_request. Its transaction is rolled
            // back; answer with the invoice the first one committed.
            if (dto.getClientRequestId() == null) {
                throw lostRace;
            }
            java.util.Optional<BillingInvoiceResponseDTO> winner = replayTx.execute(status -> invoiceRepository
                .findByHospital_IdAndClientRequestId(hospitalId, dto.getClientRequestId())
                .map(invoiceMapper.listMapping()));
            if (winner.isEmpty()) {
                throw lostRace;
            }
            return winner.get();
        }
    }

    private BillingInvoiceResponseDTO createAt(UUID hospitalId, BillingInvoiceRequestDTO dto) {
        Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException("hospital.notFoundByIdentifier", hospitalId));

        // QA D94: a retry or a double submit with the same key is the same invoice.
        if (dto.getClientRequestId() != null) {
            var existing = invoiceRepository.findByHospital_IdAndClientRequestId(hospitalId, dto.getClientRequestId());
            if (existing.isPresent()) {
                return invoiceMapper.toBillingInvoiceResponseDTO(existing.get());
            }
        }

        // QA D183: a hospital or a number in the body that is not what the
        // server will write is refused, not silently rewritten.
        rejectHospitalMismatch(dto, hospital);
        if (dto.getInvoiceNumber() != null && !dto.getInvoiceNumber().isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("invoiceNumber", "billing.invoice.numberAssignedByServer");
        }
        // QA D307: a typed total is whole francs, like the payments that settle it.
        requireWholeAmount(dto.getTotalAmount());
        requireCoherentDates(dto.getInvoiceDate(), dto.getDueDate(), null, hospital);
        Patient patient = resolvePatient(dto, hospitalId);
        Encounter encounter = resolveEncounter(dto, hospitalId);
        // QA D403: the visit billed must be this patient's visit.
        rejectEncounterOfOtherPatient(encounter, patient);
        rejectUnconfirmedSecondInvoice(encounter, dto);

        BillingInvoice invoice = invoiceMapper.toBillingInvoice(dto, patient, hospital, encounter);
        // QA D91: nothing is paid until a payment is recorded.
        invoice.setAmountPaid(BigDecimal.ZERO);
        invoice.setTotalAmount(dto.getTotalAmount() != null ? dto.getTotalAmount() : BigDecimal.ZERO);
        invoice.setStatus(requestedStatusOnCreate(dto.getStatus()));
        requireIssuableTotal(invoice.getStatus(), invoice.getTotalAmount());
        invoice.setClientRequestId(dto.getClientRequestId());
        // QA D428: no auditing listener stamps it, so the creator is set here.
        invoice.setCreatedBy(roleValidator.getCurrentUserId());
        attachCreator(invoice, invoice.getCreatedBy());
        // QA D94: the server numbers the invoice; a typed number is ignored.
        invoice.setInvoiceNumber(allocateNumber(hospital));

        BillingInvoice saved = invoiceRepository.saveAndFlush(invoice);
        creditCheckInCopays(saved);
        return invoiceMapper.toBillingInvoiceResponseDTO(saved);
    }

    /**
     * QA D272: an issued visit invoice takes the copay whether or not it has
     * been part-paid; a copay paid after the invoice was issued is taken when
     * the clerk records the next payment on it. A DRAFT is not issued yet.
     */
    private static final java.util.Set<InvoiceStatus> COPAY_CREDITABLE =
        java.util.EnumSet.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID);

    /**
     * QA D210: once a visit's invoice is issued, the copay already paid at
     * check-in for that visit is moved onto it as a payment, and the
     * stand-alone copay invoice is closed, so the patient is not billed twice.
     * QA D1466: a copay larger than what the invoice still owes folds whole
     * too: it counts against the visit, nothing further is owed, and the
     * excess is the refund due ({@code InvoiceBalance.refundDueOf}). It used to
     * stay on its own invoice while the whole visit was billed again.
     */
    private void creditCheckInCopays(BillingInvoice target) {
        creditCheckInCopays(target, BigDecimal.ZERO);
    }

    /**
     * As above, keeping {@code reserved} of what is owed free: a payment the
     * patient declared and the cashier has not confirmed yet (QA D724) must
     * still fit once the copay is moved, or it could never be confirmed.
     */
    private void creditCheckInCopays(BillingInvoice target, BigDecimal reserved) {
        if (target.getEncounter() == null || target.getEncounter().getId() == null
                || target.isBesideTheVisitInvoice() || !COPAY_CREDITABLE.contains(target.getStatus())) {
            return;
        }
        for (BillingInvoice candidate : paidCopaysOf(target)) {
            BillingInvoice copay = lockCreditableCopay(candidate, target, reserved);
            if (copay != null) {
                moveCopayOnto(copay, target);
            }
        }
    }

    /**
     * The visit's paid copays, in the order a visit closed unseen locks them in: PostgreSQL's, which is the order of
     * the ids as text (UUID.compareTo puts the ids from 8 to f before the others).
     */
    private List<BillingInvoice> paidCopaysOf(BillingInvoice target) {
        List<BillingInvoice> copays = invoiceRepository
            .findByEncounter_IdAndCheckInCopayTrueAndStatus(target.getEncounter().getId(), InvoiceStatus.PAID);
        return copays == null ? List.of() : copays.stream()
            .sorted(java.util.Comparator.comparing(copay -> String.valueOf(copay.getId()))).toList();
    }

    /** The copay, locked and re-read, when it may be credited to the target; else null. */
    private BillingInvoice lockCreditableCopay(BillingInvoice candidate, BillingInvoice target, BigDecimal reserved) {
        BillingInvoice copay = lockStandingCopay(candidate, target);
        if (copay == null) {
            return null;
        }
        BigDecimal credit = copayCredit(copay);
        // Nothing is owed on an invoice already settled, so a second copay of the visit stays apart.
        // Billing-money plan PR 8: money refunded since is no longer held against the bill.
        // Billing-money plan PR 7: against the patient's share; the payers' share is never the copay's to pay.
        BigDecimal owed = com.example.hms.utility.InvoiceBalance.dueOf(target).subtract(reserved);
        if (credit.signum() <= 0 || owed.signum() <= 0) {
            return null;
        }
        // QA D724: a declared payment still waiting for the cashier must stay confirmable,
        // so a copay above what is owed waits for that declaration to be settled.
        return credit.compareTo(owed) <= 0 || (reserved.signum() == 0 && !hasPendingDeclaration(target)) ? copay : null;
    }

    /** The copay, locked and re-read, when it still stands paid for the target's patient; else null. */
    private BillingInvoice lockStandingCopay(BillingInvoice candidate, BillingInvoice target) {
        if (candidate.getId() == null || candidate.getId().equals(target.getId())) {
            return null;
        }
        // Locked and re-read: two invoices issued at once must not both take the same copay.
        BillingInvoice copay = invoiceRepository.findLockedById(candidate.getId()).orElse(null);
        if (copay != null && entityManager != null) {
            // The list read above put the copay in the session; a locking query hands that
            // instance back as it was before the wait, so it is re-read under the lock.
            entityManager.refresh(copay);
        }
        if (copay == null || copay.getStatus() != InvoiceStatus.PAID || copay.getPatient() == null
                || target.getPatient() == null || !copay.getPatient().getId().equals(target.getPatient().getId())) {
            return null;
        }
        return copay;
    }

    /**
     * QA D1466: a copay held back for a declaration (above). Once none is pending it folds, also
     * onto a visit the declaration has just paid in full: that money is then all to refund, not a
     * second invoice paid and silent.
     */
    private void creditCopaysAfterDeclarationSettled(BillingInvoice target) {
        if (hasPendingDeclaration(target)) {
            return;
        }
        if (target.getStatus() != InvoiceStatus.PAID) {
            creditCheckInCopays(target);
            return;
        }
        if (target.getEncounter() == null || target.getEncounter().getId() == null || target.isBesideTheVisitInvoice()) {
            return;
        }
        for (BillingInvoice candidate : paidCopaysOf(target)) {
            BillingInvoice copay = lockStandingCopay(candidate, target);
            if (copay != null && copayCredit(copay).signum() > 0) {
                moveCopayOnto(copay, target);
            }
        }
    }

    private boolean hasPendingDeclaration(BillingInvoice invoice) {
        BigDecimal pending = paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            PaymentStatus.PENDING);
        return pending != null && pending.signum() > 0;
    }

    private static BigDecimal copayCredit(BillingInvoice copay) {
        return copay.getAmountPaid() != null ? copay.getAmountPaid() : BigDecimal.ZERO;
    }

    private void moveCopayOnto(BillingInvoice copay, BillingInvoice target) {
        // QA D1186 class: a copay already cancelled is never cancelled again
        // (its kept reason and stamps would be overwritten).
        if (copay.getStatus() == InvoiceStatus.CANCELLED) {
            return;
        }
        BigDecimal credit = copayCredit(copay);
        for (PaymentTransaction row : paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(copay.getId())) {
            if (row.getStatus() == PaymentStatus.CONFIRMED) {
                row.setInvoice(target);
                paymentTransactionRepository.save(row);
            }
        }
        copay.setAmountPaid(BigDecimal.ZERO);
        copay.setStatus(InvoiceStatus.CANCELLED);
        // QA D1217: every cancellation says why, when and by whom - here the
        // server's reason: the copay was carried onto the visit invoice.
        // QA D1901: kept as its code and the invoice number, shown in each
        // reader's language; cancelReason holds the French copy.
        com.example.hms.service.billing.BillingText reason = com.example.hms.service.billing.BillingText.of(
            "billing.invoice.copayCreditedReason",
            com.example.hms.service.billing.BillingText.value(target.getInvoiceNumber()));
        copay.setCancelReason(reason.french());
        copay.setCancelReasonCode(reason.code());
        copay.setCancelReasonArgs(reason.argsJson());
        copay.setCancelledAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
        copay.setCancelledBy(roleValidator.getCurrentUserId());
        copay.setCreditedToInvoice(target); // QA D428
        invoiceRepository.save(copay);
        settle(target, credit);
    }

    /** QA D183: the hospital never moves; one named in the body must be the invoice's own. */
    private static void rejectHospitalMismatch(BillingInvoiceRequestDTO dto, Hospital hospital) {
        // QA D230: a hospital id in the body is a claim; one that is not the
        // acting hospital is refused, never rewritten.
        if (dto.getHospitalId() != null && !dto.getHospitalId().equals(hospital.getId())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalId", "billing.invoice.hospitalMismatch");
        }
        String named = dto.getHospitalName();
        if (named == null || named.isBlank()) {
            return;
        }
        String actual = hospital.getName();
        if (actual == null || !actual.trim().equalsIgnoreCase(named.trim())) {
            throw new com.example.hms.exception.FieldBusinessException("hospitalName", "billing.invoice.hospitalMismatch");
        }
    }

    private String allocateNumber(Hospital hospital) {
        LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());
        try {
            return invoiceNumberAllocator.next(hospital, today);
        } catch (org.springframework.dao.DataIntegrityViolationException firstOfYearRace) {
            // Another create inserted this year's counter row first; it exists now.
            return invoiceNumberAllocator.next(hospital, today);
        }
    }

    /**
     * QA D92: the patient by id (picked in the portal, phone-only patients
     * included), else by the legacy e-mail/username key; either way they must
     * be registered at the invoicing hospital.
     */
    private Patient resolvePatient(BillingInvoiceRequestDTO dto, UUID hospitalId) {
        Object key;
        Patient patient;
        if (dto.getPatientId() != null) {
            key = dto.getPatientId();
            patient = patientRepository.findById(dto.getPatientId()).orElse(null);
        } else if (dto.getPatientEmail() != null && !dto.getPatientEmail().isBlank()) {
            key = dto.getPatientEmail().trim();
            patient = patientByLegacyKey(dto.getPatientEmail().trim(), hospitalId);
        } else {
            // QA D1282: the refusal names the field, so the form can mark it.
            throw new FieldBusinessException("patientId", "billing.invoice.patientRequired");
        }
        // A patient of another hospital gets the answer of an unknown one.
        if (patient == null || !registrationRepository.existsByPatientIdAndHospitalId(patient.getId(), hospitalId)) {
            throw new ResourceNotFoundException("patient.notFoundByIdentifier", key);
        }
        return patient;
    }

    /**
     * QA D269: most patients here have a phone number and no e-mail, so the
     * legacy key also takes the patient's id or their MRN at this hospital
     * before the e-mail/username.
     */
    private Patient patientByLegacyKey(String key, UUID hospitalId) {
        UUID asId = parseUuid(key);
        if (asId != null) {
            return patientRepository.findById(asId).orElse(null);
        }
        List<Patient> byMrn = registrationRepository.findActiveByHospitalIdAndIdentifier(hospitalId, key).stream()
            .filter(r -> r.getMrn() != null && r.getMrn().equalsIgnoreCase(key))
            .map(com.example.hms.model.PatientHospitalRegistration::getPatient)
            .distinct()
            .toList();
        if (byMrn.size() == 1) {
            return byMrn.get(0);
        }
        return patientRepository.findByUsernameOrEmail(key).orElse(null);
    }

    private static UUID parseUuid(String value) {
        if (value.length() != 36) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException notAnId) {
            return null;
        }
    }

    /**
     * QA D529: a second invoice for a stay already invoiced (and paid) was
     * created with no warning, billing the patient twice. A check-in copay is
     * folded into the visit invoice and does not count; a cancelled invoice
     * does not either.
     */
    private void rejectUnconfirmedSecondInvoice(Encounter encounter, BillingInvoiceRequestDTO dto) {
        if (encounter == null || encounter.getId() == null || Boolean.TRUE.equals(dto.getSupplementary())) {
            return;
        }
        invoiceRepository.findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.CANCELLED).stream()
            .filter(existing -> !existing.isBesideTheVisitInvoice())
            .findFirst()
            .ifPresent(existing -> {
                throw new com.example.hms.exception.ConflictException(com.example.hms.utility.MessageUtil.resolve("billing.invoice.encounterAlreadyInvoiced",
                    existing.getInvoiceNumber(), InvoiceStatus.labelOf(existing.getStatus())));
            });
    }

    private static void rejectEncounterOfOtherPatient(Encounter encounter, Patient patient) {
        if (encounter == null || patient == null || encounter.getPatient() == null) {
            return;
        }
        if (!java.util.Objects.equals(encounter.getPatient().getId(), patient.getId())) {
            // QA D1367 class (round 31): the visit given is named, so the form marks it.
            throw new com.example.hms.exception.FieldBusinessException("encounterReference", "billing.encounter.otherPatient");
        }
    }

    /** The encounter named by code, only when it belongs to the invoicing hospital. */
    private Encounter resolveEncounter(BillingInvoiceRequestDTO dto, UUID hospitalId) {
        if (dto.getEncounterReference() == null || dto.getEncounterReference().isBlank()) {
            return null;
        }
        // QA D219: an unknown code is refused, not silently dropped.
        Encounter encounter = encounterRepository.findByCode(dto.getEncounterReference().trim())
            .filter(e -> e.getHospital() != null)
            .orElseThrow(() -> new BusinessException("billing.invoice.encounterNotFound"));
        // QA D70: an encounter code is a claim; one of another hospital is refused, not dropped.
        if (!hospitalId.equals(encounter.getHospital().getId())) {
            throw new com.example.hms.exception.FieldBusinessException("encounterReference", "billing.encounter.otherHospital");
        }
        return encounter;
    }

    /**
     * QA D767: an invoice issued at 0 showed as sent and outstanding forever
     * (nothing can ever be paid on it). Issuing needs a positive total; a
     * draft may still be 0 while its lines are added.
     */
    private static void requireIssuableTotal(InvoiceStatus status, BigDecimal total) {
        if (status == InvoiceStatus.SENT && (total == null || total.signum() <= 0)) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "billing.invoice.zeroTotal");
        }
    }

    /**
     * QA D1467: lines at 0 F CFA lock when the invoice is issued, so a test or an
     * X-ray left unpriced at checkout went out free, in silence. Issuing asks first:
     * refused on {@code confirmUnpricedLines}, naming the lines, unless the request
     * confirms them (a line that really is free stays possible). On the server, so
     * an API call does not slip through either.
     *
     * <p>PR 10 review (QA D2703): the confirmation alone let an unpriced line go out at
     * 0 F with no reason. Confirming now needs {@code unpricedLinesReason}: kept on each
     * such line, audited ({@code INVOICE_LINE_PRICED_MANUALLY}, ids in the description,
     * the reason in the details) and listed in the day report with the prices set by hand.
     */
    private void requireUnpricedLinesConfirmed(BillingInvoice invoice, InvoiceStatus nextStatus,
                                               BillingInvoiceRequestDTO dto) {
        if (nextStatus != InvoiceStatus.SENT || invoiceItemRepository == null) {
            return;
        }
        List<InvoiceItem> lines = invoiceItemRepository.findByBillingInvoiceId(invoice.getId());
        if (lines == null) {
            return;
        }
        List<InvoiceItem> free = lines.stream().filter(line -> nz(line.getTotalPrice()).signum() == 0).toList();
        if (free.isEmpty()) {
            return;
        }
        // QA D1901: each line named in the reader's language.
        String unpriced = free.stream()
            .map(line -> com.example.hms.service.billing.BillingTextRenderer.render(line.getTextCode(), line.getTextArgs(),
                line.getItemDescription()))
            .collect(java.util.stream.Collectors.joining(", "));
        if (!Boolean.TRUE.equals(dto.getConfirmUnpricedLines())) {
            throw new com.example.hms.exception.FieldBusinessException("confirmUnpricedLines",
                "billing.invoice.unpricedLines", unpriced);
        }
        String reason = dto.getUnpricedLinesReason() == null ? "" : dto.getUnpricedLinesReason().trim();
        if (reason.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_UNPRICED_REASON,
                "billing.invoice.unpricedLinesReasonRequired", unpriced);
        }
        if (reason.length() > UNPRICED_REASON_MAX) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_UNPRICED_REASON,
                "billing.item.overrideReasonTooLong", UNPRICED_REASON_MAX);
        }
        com.example.hms.utility.CardNumbers.requireNone(reason, FIELD_UNPRICED_REASON);
        UUID actorId = roleValidator.getCurrentUserId();
        for (InvoiceItem line : free) {
            line.setOverrideReason(reason);
            invoiceItemRepository.save(line);
            auditFreeLineAfterCommit(actorId, invoice, line.getId(), reason);
        }
    }

    private static final String FIELD_UNPRICED_REASON = "unpricedLinesReason";
    private static final int UNPRICED_REASON_MAX = 500;

    /** PR 10 review (QA D2703): one row per line issued at 0 F; ids in the description, the reason in the details. */
    private void auditFreeLineAfterCommit(UUID actorId, BillingInvoice invoice, UUID lineId, String reason) {
        if (auditEventLogService == null) {
            return;
        }
        String line = String.valueOf(lineId);
        String invoiceIdText = String.valueOf(invoice.getId());
        UUID hospitalId = invoice.getHospital() != null ? invoice.getHospital().getId() : null;
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.INVOICE_LINE_PRICED_MANUALLY)
                    .status(com.example.hms.enums.AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(hospitalId)
                    .eventDescription("Draft line " + line + " of invoice " + invoiceIdText + " priced by hand")
                    .entityType("INVOICE_ITEM")
                    .resourceId(line)
                    .details(java.util.Map.of("reason", reason))
                    .build());
            } catch (RuntimeException ex) {
                LOG.warn("Free line audit not written for line {}: {}", line, ex.getClass().getSimpleName());
            }
        });
    }

    /** QA D768: methods whose money can only be traced by its transaction reference. */
    private static final java.util.Set<PaymentMethod> REFERENCE_REQUIRED =
        java.util.EnumSet.of(PaymentMethod.MOBILE_MONEY, PaymentMethod.INSURANCE, PaymentMethod.BANK_TRANSFER);

    /** QA D91: a new invoice is DRAFT or SENT; a paid status follows payments. */
    private static InvoiceStatus requestedStatusOnCreate(InvoiceStatus requested) {
        if (requested == null || requested == InvoiceStatus.DRAFT) {
            return InvoiceStatus.DRAFT;
        }
        if (requested == InvoiceStatus.SENT) {
            return InvoiceStatus.SENT;
        }
        throw new BusinessException("billing.invoice.statusFollowsPayments");
    }

    @Override
    @Transactional(readOnly = true)
    public BillingInvoiceResponseDTO getInvoiceById(UUID id, Locale locale) {
        BillingInvoice invoice = invoiceRepository.findWithAllById(id)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, id));
        // ── Tenant isolation: verify caller has access to this invoice's hospital ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, id); // 404, not 403
        }
        BillingInvoiceResponseDTO dto = invoiceMapper.toBillingInvoiceResponseDTO(invoice);
        // Billing-money plan PR 7: the payers' shares with their history (a rejected one with the payer's reason).
        dto.setPayerShares(payerSharesOf(invoice));
        // QA D2437: a draft's estimated payer part, so the cashier can tell the patient their share before issuing.
        BigDecimal insurerPart = insurerPartOf(invoice);
        if (insurerPart != null) {
            dto.setEstimatedInsuranceCoverageAmount(insurerPart);
        }
        if (coverageWithoutPlan != null && (dto.getPayerShares() == null || dto.getPayerShares().isEmpty())) {
            coverageWithoutPlan.insurerOf(invoice).ifPresent(dto::setInsurerWithoutPlan);
        }
        dto.setBilledTo(com.example.hms.service.billing.InvoiceState.billedTo(invoice));
        // From the estimate shown, not one read again: another invoice may use the yearly ceiling in between.
        dto.setState(com.example.hms.service.billing.InvoiceState.of(invoice, insurerPart, standingAdjustmentsOf(invoice)));
        return dto;
    }

    /** RT-H: the invoice's state now ({@code InvoiceState}), compared under its lock with the one a screen showed. */
    private String stateOf(BillingInvoice invoice) {
        return com.example.hms.service.billing.InvoiceState.of(invoice, insurerPartOf(invoice), standingAdjustmentsOf(invoice));
    }

    /** What the insurer would pay of a draft issued now; null where there is none. */
    private BigDecimal insurerPartOf(BillingInvoice invoice) {
        return coverageService == null ? null
            : coverageService.previewForDraft(invoice).map(preview -> preview.total()).orElse(null);
    }

    /** The discounts and credits that stand; a draft takes none. */
    private List<com.example.hms.model.InvoiceAdjustment> standingAdjustmentsOf(BillingInvoice invoice) {
        return adjustmentRepository == null || invoice.getStatus() == InvoiceStatus.DRAFT ? List.of()
            : adjustmentRepository.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoice.getId());
    }

    /** Billing-money plan PR 7: the invoice's payer shares, oldest first; none when coverage is not wired. */
    private List<com.example.hms.payload.dto.billing.InvoicePayerShareDTO> payerSharesOf(BillingInvoice invoice) {
        return coverageService != null ? coverageService.sharesOf(invoice) : List.of();
    }



    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> getInvoicesByPatientId(UUID patientId, Pageable pageable, Locale locale) {
        // ── Tenant isolation: scope by active hospital when present ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null) {
            return invoiceRepository.findByPatient_IdAndHospital_Id(patientId, activeHospitalId, pageable)
                .map(invoiceMapper.listMapping());
        }
        return invoiceRepository.findByPatient_Id(patientId, pageable)
            .map(invoiceMapper.listMapping());
    }

    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> getInvoicesForPortalPatient(UUID patientId, Pageable pageable, Locale locale) {
        // QA D101: a DRAFT invoice is not yet issued to the patient.
        return invoiceRepository.findByPatient_IdAndStatusNot(patientId, InvoiceStatus.DRAFT, pageable)
            .map(this::toPatientResponse);
    }

    /**
     * QA D2730 (r65): the grantor's invoices as a proxy reads them. An
     * invoice names its visit's services, so one for a sensitive visit is
     * not a proxy's to read ({@code ProxyRecordFilter}). Filtered before it
     * is paged, so a page is never short and the total is the proxy's.
     */
    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> getInvoicesForProxy(UUID patientId, Pageable pageable, Locale locale) {
        java.util.List<BillingInvoice> shown = invoiceRepository
            .findByPatient_IdAndStatusNot(patientId, InvoiceStatus.DRAFT,
                org.springframework.data.domain.PageRequest.of(0, Integer.MAX_VALUE / 2, pageable.getSort()))
            .getContent().stream()
            .filter(proxyRecordFilter::admits)
            .toList();
        if (pageable.isUnpaged()) {
            return new org.springframework.data.domain.PageImpl<>(
                shown.stream().map(this::toPatientResponse).toList(), pageable, shown.size());
        }
        int from = (int) Math.min(pageable.getOffset(), shown.size());
        int to = Math.min(from + pageable.getPageSize(), shown.size());
        return new org.springframework.data.domain.PageImpl<>(
            shown.subList(from, to).stream().map(this::toPatientResponse).toList(), pageable, shown.size());
    }

    /** QA D2730: what a proxy may read of the grantor's invoices. */
    private com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter;

    @org.springframework.beans.factory.annotation.Autowired
    void setProxyRecordFilter(com.example.hms.service.recordaccess.ProxyRecordFilter proxyRecordFilter) {
        this.proxyRecordFilter = proxyRecordFilter;
    }

    private com.example.hms.mapper.InvoiceItemMapper invoiceItemMapper;

    /** Re-reads a copay under its row lock (see lockCreditableCopay). Setter-injected; absent in unit tests. */
    private jakarta.persistence.EntityManager entityManager;

    @jakarta.persistence.PersistenceContext
    void setEntityManager(jakarta.persistence.EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    /** QA D974: the adjustments ledger. Setter-injected, like the other late additions. */
    private com.example.hms.repository.InvoiceAdjustmentRepository adjustmentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setAdjustmentRepository(com.example.hms.repository.InvoiceAdjustmentRepository adjustmentRepository) {
        this.adjustmentRepository = adjustmentRepository;
    }

    /** QA D974: an adjustment lowers what is owed on an issued invoice; a draft's lines are edited instead. */
    private static final java.util.Set<InvoiceStatus> ADJUSTABLE =
        java.util.EnumSet.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID);

    /** QA D1450: the refusal fits the state: a paid or cancelled invoice has no draft lines to edit. */
    private static void requireAdjustable(InvoiceStatus status) {
        if (ADJUSTABLE.contains(status)) {
            return;
        }
        throw new BusinessException(switch (status) {
            case PAID -> "billing.adjustment.paid";
            case CANCELLED -> "billing.adjustment.cancelled";
            case null, default -> "billing.adjustment.notIssued";
        });
    }

    @Override
    @Transactional
    public BillingInvoiceResponseDTO addAdjustment(UUID invoiceId,
                                                   com.example.hms.payload.dto.InvoiceAdjustmentRequestDTO request,
                                                   UUID staffId, Locale locale) {
        requireAdjustmentLedger();
        BillingInvoice invoice = loadInScopeForUpdate(invoiceId);
        com.example.hms.service.billing.InvoiceState.requireSeen(request.getSeenState(), () -> stateOf(invoice));
        requireAdjustable(invoice.getStatus());
        String reason = request.getReason() != null ? request.getReason().trim() : "";
        if (reason.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "billing.adjustment.reasonRequired");
        }
        boolean creditNote = request.getType() == com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE;
        if (creditNote && request.getInvoiceItemId() == null) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_INVOICE_ITEM_ID, "billing.adjustment.lineRequired");
        }
        BigDecimal total = nz(invoice.getTotalAmount());
        BigDecimal paid = com.example.hms.utility.InvoiceBalance.keptOf(invoice); // PR 8: less what was refunded
        BigDecimal pending = nz(paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            PaymentStatus.PENDING));
        // A discount or a waiver may name a line too: it is then held against that line.
        InvoiceItem line = request.getInvoiceItemId() != null ? lineOf(invoice, request.getInvoiceItemId()) : null;
        BigDecimal amount = line != null
            ? amountAgainstLine(line, request.getAmount(), creditNote, total, paid.add(pending), locale)
            : request.getAmount();
        if (amount == null || amount.signum() <= 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.adjustment.amountPositive");
        }
        requireWholeAmount(amount);
        // QA r128: what a line counted for a visit bills before this credit note (null for any other line).
        Integer actsCountedBefore = creditNote && countedCare != null ? countedCare.actsCounted(line) : null;
        // Earlier discounts may already have lowered the total under the line.
        if (amount.compareTo(total) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.adjustment.moreThanTotal", formatFrancs(total, locale));
        }
        // Billing-money plan PR 7 (owner default D-6): a discount or a waiver lowers the patient's share only, so it
        // can never take more than that share; the payer pays its rate on the tariff.
        BigDecimal patientShare = com.example.hms.utility.InvoiceBalance.patientShareOf(invoice);
        if (!creditNote && com.example.hms.utility.InvoiceBalance.payerShareOf(invoice).signum() > 0
                && amount.compareTo(patientShare) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT,
                "billing.adjustment.moreThanPatientShare", formatFrancs(patientShare, locale));
        }
        BigDecimal newTotal = total.subtract(amount);
        if (!creditNote) {
            requireRoomUnderPayments(newTotal.subtract(com.example.hms.utility.InvoiceBalance.payerShareOf(invoice)),
                paid, pending);
        }
        adjustmentRepository.save(com.example.hms.model.InvoiceAdjustment.builder()
            .invoice(invoice)
            .invoiceItem(line)
            .type(request.getType())
            .amount(amount)
            .reason(reason)
            .createdBy(staffId)
            .creditNoteNumber(creditNote ? creditNoteNumber(invoice) : null)
            .build());
        invoice.setTotalAmount(newTotal);
        if (creditNote) {
            // PR 7: the payer's share follows the credited line (a share already claimed or paid refuses it), and
            // only then is the patient's share judged against the money received.
            recomputeCoverage(invoice, staffId);
            requireRoomUnderPayments(com.example.hms.utility.InvoiceBalance.patientShareOf(invoice), paid, pending);
        }
        if (paid.compareTo(com.example.hms.utility.InvoiceBalance.patientShareOf(invoice)) >= 0) {
            invoice.setStatus(InvoiceStatus.PAID);
        } else if (paid.signum() > 0) {
            invoice.setStatus(InvoiceStatus.PARTIALLY_PAID);
        }
        BillingInvoice saved = invoiceRepository.save(invoice);
        // QA r128: the acts this credit note took off a line counted for a visit are charged to that visit.
        List<UUID> countedCareVisits = creditNote && countedCare != null
            ? countedCare.afterCredited(saved, line, actsCountedBefore) : List.of();
        // QA D936: like a payment (D272), an adjustment is a moment the copay paid at
        // check-in after the invoice was issued is taken, when it still fits what is owed
        // beside the payments the patient declared and the cashier has not confirmed (D724).
        creditCheckInCopays(saved, pending);
        auditAdjustmentAfterCommit(staffId, saved, request.getType());
        return tellingWhereCountedCareWent(toPortalResponse(saved), countedCareVisits);
    }

    private static BigDecimal nz(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }

    /** Owner decision 2026-12-05 (V514): the credit notes' own series. Setter-injected, like the other late additions. */
    private CreditNoteNumberAllocator creditNoteNumberAllocator;

    @org.springframework.beans.factory.annotation.Autowired
    void setCreditNoteNumberAllocator(CreditNoteNumberAllocator creditNoteNumberAllocator) {
        this.creditNoteNumberAllocator = creditNoteNumberAllocator;
    }

    /**
     * The next number of the hospital's credit-note series, taken inside this write: a credit note refused further
     * down rolls the counter back, so the series has no gap. Null only on a service built by hand in a unit test.
     */
    private String creditNoteNumber(BillingInvoice invoice) {
        if (creditNoteNumberAllocator == null || invoice.getHospital() == null) {
            return null;
        }
        return creditNoteNumberAllocator.next(invoice.getHospital(), LocalDate.now(java.time.ZoneId.systemDefault()));
    }

    /** Billing-money plan PR 7: a credit note made or reversed changes a line, so the payer's share is computed again. */
    private void recomputeCoverage(BillingInvoice invoice, UUID actorId) {
        if (coverageService != null) {
            // The adjustment row is read by the recomputation.
            if (entityManager != null) {
                entityManager.flush();
            }
            coverageService.recomputeAfterLineChange(invoice, actorId);
        }
    }

    /** The line the adjustment names; it must be a line of this invoice. */
    private InvoiceItem lineOf(BillingInvoice invoice, UUID itemId) {
        return invoiceItemRepository.findById(itemId)
            .filter(item -> item.getBillingInvoice() != null && invoice.getId().equals(item.getBillingInvoice().getId()))
            .orElseThrow(() -> new BusinessException("billing.adjustment.lineNotOnInvoice"));
    }

    /**
     * What a line-bound adjustment takes off the line: never more than is left
     * on it; a credit note with no amount takes all that is left, and says how
     * much could be credited when a payment would have to be reversed first.
     * QA D1417: with no money received or declared, an earlier discount is what
     * keeps the total under the line, and the refusal says so: a sentence about
     * reversing a payment was untrue on an invoice with none.
     */
    private BigDecimal amountAgainstLine(InvoiceItem line, BigDecimal requested, boolean creditNote,
                                         BigDecimal total, BigDecimal moneyIn, Locale locale) {
        BigDecimal left = nz(line.getTotalPrice()).subtract(nz(adjustmentRepository.sumByInvoiceItemId(line.getId())));
        if (left.signum() <= 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_INVOICE_ITEM_ID, "billing.adjustment.lineFullyCredited");
        }
        BigDecimal amount = requested;
        if (amount == null && creditNote) {
            BigDecimal room = total.subtract(moneyIn);
            if (left.compareTo(room) > 0) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_INVOICE_ITEM_ID,
                    moneyIn.signum() > 0 ? "billing.adjustment.creditBeyondUnpaid" : "billing.adjustment.creditBeyondDiscount",
                    formatFrancs(room.max(BigDecimal.ZERO), locale));
            }
            amount = left;
        }
        if (amount != null && amount.compareTo(left) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.adjustment.moreThanLine", formatFrancs(left, locale));
        }
        return amount;
    }

    /**
     * Money already received is never written off silently (reverse the payment
     * first), nor is a payment the patient declared and the cashier has not
     * confirmed yet (QA D724: lowering the total under it would orphan it).
     */
    private static void requireRoomUnderPayments(BigDecimal newTotal, BigDecimal paid, BigDecimal pending) {
        if (newTotal.compareTo(paid) < 0) {
            throw new BusinessException("billing.adjustment.belowPaid");
        }
        if (newTotal.compareTo(paid.add(pending)) < 0) {
            throw new BusinessException("billing.adjustment.belowPending");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<com.example.hms.payload.dto.InvoiceAdjustmentResponseDTO> listAdjustments(UUID invoiceId) {
        requireAdjustmentLedger();
        BillingInvoice invoice = loadInScope(invoiceId);
        return adjustmentRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()).stream()
            .map(com.example.hms.payload.dto.InvoiceAdjustmentResponseDTO::from)
            .toList();
    }

    /** QA D1105: the statuses an adjustment may be reversed in: an issued invoice still standing. */
    private static final java.util.Set<InvoiceStatus> REVERSIBLE =
        java.util.EnumSet.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID, InvoiceStatus.PAID);

    @Override
    @Transactional
    public BillingInvoiceResponseDTO reverseAdjustment(UUID invoiceId, UUID adjustmentId, String reason, UUID staffId,
                                                       Locale locale) {
        requireAdjustmentLedger();
        BillingInvoice invoice = loadInScopeForUpdate(invoiceId);
        com.example.hms.model.InvoiceAdjustment adjustment = adjustmentRepository.findById(adjustmentId)
            .filter(a -> a.getInvoice() != null && invoice.getId().equals(a.getInvoice().getId()))
            .orElseThrow(() -> new ResourceNotFoundException("billing.adjustment.notFound"));
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "billing.adjustment.reversalReasonRequired");
        }
        if (why.length() > CANCEL_REASON_MAX) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "billing.adjustment.reversalReasonTooLong", String.valueOf(CANCEL_REASON_MAX));
        }
        if (!adjustment.isLive()) {
            throw new BusinessException("billing.adjustment.alreadyReversed");
        }
        if (!REVERSIBLE.contains(invoice.getStatus())) {
            throw new BusinessException("billing.adjustment.notReversible");
        }
        if (adjustment.getType() == com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE && countedCare != null) {
            // Review of #1949: care a visit was charged for when this credit note took it off is not billed here
            // again.
            countedCare.requireReversalBillsNothingTwice(adjustment);
        }
        adjustment.setReversedAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
        adjustment.setReversedBy(staffId);
        adjustment.setReversalReason(why);
        adjustmentRepository.save(adjustment);
        // The amount goes back on what is owed; the money received is not
        // touched (QA D1105: a folded check-in copay stays CONFIRMED), so the
        // status follows it.
        BigDecimal newTotal = nz(invoice.getTotalAmount()).add(nz(adjustment.getAmount()));
        invoice.setTotalAmount(newTotal);
        if (adjustment.getType() == com.example.hms.enums.InvoiceAdjustmentType.CREDIT_NOTE) {
            // PR 7: the line is whole again, so the payer's share is computed again on it.
            recomputeCoverage(invoice, staffId);
        }
        BigDecimal paid = com.example.hms.utility.InvoiceBalance.keptOf(invoice); // PR 8: less what was refunded
        if (paid.compareTo(com.example.hms.utility.InvoiceBalance.patientShareOf(invoice)) >= 0) {
            invoice.setStatus(InvoiceStatus.PAID);
        } else if (paid.signum() > 0) {
            invoice.setStatus(InvoiceStatus.PARTIALLY_PAID);
        } else {
            invoice.setStatus(InvoiceStatus.SENT);
        }
        BillingInvoice saved = invoiceRepository.save(invoice);
        auditAdjustmentReversalAfterCommit(staffId, saved, adjustment);
        return toPortalResponse(saved);
    }

    /** QA D1105: who reversed which adjustment (ids and the kind only: no amount, no reason text). */
    private void auditAdjustmentReversalAfterCommit(UUID actorId, BillingInvoice invoice,
                                                    com.example.hms.model.InvoiceAdjustment adjustment) {
        if (auditEventLogService == null) {
            return;
        }
        String invoiceIdText = String.valueOf(invoice.getId());
        String adjustmentIdText = String.valueOf(adjustment.getId());
        com.example.hms.enums.InvoiceAdjustmentType type = adjustment.getType();
        // QA D2924 (r66): the invoice's hospital anchors the row for the hospital admin's audit log.
        UUID auditHospitalId = invoice.getHospital() != null ? invoice.getHospital().getId() : null;
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.INVOICE_UPDATED)
                    .status(com.example.hms.enums.AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(auditHospitalId)
                    .eventDescription("Invoice adjustment " + type + " " + adjustmentIdText
                        + " reversed with a recorded reason on invoice " + invoiceIdText)
                    .entityType(AUDIT_ENTITY_INVOICE)
                    .resourceId(invoiceIdText)
                    .build());
            } catch (RuntimeException ex) {
                LOG.warn("Adjustment reversal audit not written for invoice {}: {}", invoiceIdText,
                    ex.getClass().getSimpleName());
            }
        });
    }

    /** The ledger is a Spring bean in every running context; a test that builds the service by hand sets it. */
    private void requireAdjustmentLedger() {
        java.util.Objects.requireNonNull(adjustmentRepository, "adjustmentRepository");
    }

    /** Whole francs grouped as the reader writes them ("4 000", "4,000", "4.000"). */
    private static String formatFrancs(BigDecimal amount, Locale locale) {
        java.text.NumberFormat format = java.text.NumberFormat.getIntegerInstance(
            locale != null ? locale : LocaleContextHolder.getLocale());
        format.setGroupingUsed(true);
        return format.format(amount.setScale(0, java.math.RoundingMode.HALF_UP).longValueExact())
            .replace('\u00a0', ' ').replace('\u202f', ' ');
    }

    /** QA D974: who lowered which invoice and how (ids and the kind only, as the payment audit: no amount, no reason text). */
    private void auditAdjustmentAfterCommit(UUID actorId, BillingInvoice invoice,
                                            com.example.hms.enums.InvoiceAdjustmentType type) {
        if (auditEventLogService == null) {
            return;
        }
        String invoiceIdText = String.valueOf(invoice.getId());
        // QA D2924 (r66): the invoice's hospital anchors the row for the hospital admin's audit log.
        UUID auditHospitalId = invoice.getHospital() != null ? invoice.getHospital().getId() : null;
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.INVOICE_UPDATED)
                    .status(com.example.hms.enums.AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(auditHospitalId)
                    .eventDescription("Invoice adjustment " + type + " on invoice " + invoiceIdText)
                    .entityType(AUDIT_ENTITY_INVOICE)
                    .resourceId(invoiceIdText)
                    .build());
            } catch (RuntimeException ex) {
                LOG.warn("Adjustment audit not written for invoice {}: {}", invoiceIdText, ex.getClass().getSimpleName());
            }
        });
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInvoiceItemMapper(com.example.hms.mapper.InvoiceItemMapper invoiceItemMapper) {
        this.invoiceItemMapper = invoiceItemMapper;
    }

    /**
     * QA D982: the patient's own issued invoice. Another patient's, or one
     * still in draft, answers exactly as a missing one.
     */
    private BillingInvoice requirePortalVisible(BillingInvoice invoice, UUID patientId) {
        if (invoice.getPatient() == null || !invoice.getPatient().getId().equals(patientId)
                || invoice.getStatus() == InvoiceStatus.DRAFT) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoice.getId());
        }
        return invoice;
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO getPortalInvoiceDetail(UUID invoiceId, UUID patientId) {
        BillingInvoice invoice = requirePortalVisible(invoiceRepository.findByIdWithRefs(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId)), patientId);
        List<com.example.hms.payload.dto.InvoiceItemResponseDTO> items = invoiceItemRepository
            .findByBillingInvoiceId(invoiceId).stream()
            .map((invoiceItemMapper != null ? invoiceItemMapper : new com.example.hms.mapper.InvoiceItemMapper())
                ::toInvoiceItemResponseDTO)
            // Review #1197 M1: the patient sees the price charged, never the cashier's override or the grid price.
            .map(com.example.hms.mapper.InvoiceItemMapper::forPatient)
            .toList();
        List<PaymentTransactionResponseDTO> payments = paymentTransactionRepository
            .findByInvoice_IdOrderByCreatedAtAsc(invoiceId).stream()
            .map(PaymentTransactionResponseDTO::from)
            // The cashier's notes and reversal reasons stay with the cashier.
            .map(row -> new PaymentTransactionResponseDTO(row.id(), row.amount(), row.paymentDate(),
                row.paymentMethod(), row.referenceNumber(), row.mobileMoneyOperator(), null, row.status(), null,
                row.reversedAt(), row.createdAt()))
            .toList();
        List<com.example.hms.payload.dto.InvoiceAdjustmentResponseDTO> adjustments = adjustmentRepository == null
            ? List.of()
            : adjustmentRepository.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoiceId).stream()
                .map(com.example.hms.payload.dto.InvoiceAdjustmentResponseDTO::from)
                // QA D1105: the patient sees what still lowers the bill, never the clerk's reasons.
                .map(a -> new com.example.hms.payload.dto.InvoiceAdjustmentResponseDTO(a.id(), a.type(), a.amount(),
                    null, a.invoiceItemId(), a.invoiceItemDescription(), a.createdAt(), null, null,
                    a.creditNoteNumber()))
                .toList();
        // Billing-money plan PR 8: the money handed back, as the patient sees it (amount, how, when).
        List<com.example.hms.payload.dto.portal.PortalRefundDTO> refunds = refundRepository == null
            ? List.of()
            : refundRepository.findByInvoice_IdAndStatusInOrderByCreatedAtAsc(invoiceId,
                    List.of(com.example.hms.enums.InvoiceRefundStatus.PAID)).stream()
                .map(BillingInvoiceServiceImpl::portalRefund)
                .toList();
        BillingInvoiceResponseDTO header = toPatientResponse(invoice);
        // Billing-money plan PR 7: what the payer covers, and a share it rejected with its reason (the patient owes it).
        if (header != null) {
            header.setPayerShares(payerSharesOf(invoice));
        }
        return new com.example.hms.payload.dto.portal.PortalInvoiceDetailDTO(header, items, payments,
            adjustments, refunds);
    }

    /** Billing-money plan PR 8: a refund handed back, as the patient sees it (amount, how, when). */
    private static com.example.hms.payload.dto.portal.PortalRefundDTO portalRefund(com.example.hms.model.InvoiceRefund r) {
        String method = r.getMethod() != null ? r.getMethod().name() : null;
        String operator = r.getMobileMoneyOperator() != null ? r.getMobileMoneyOperator().name() : null;
        return new com.example.hms.payload.dto.portal.PortalRefundDTO(r.getId(), r.getAmount(), method, operator,
            r.getPaidAt());
    }

    @Override
    @Transactional(readOnly = true)
    public InvoicePdfResponseDTO getPortalInvoicePdf(UUID invoiceId, UUID patientId, Locale locale) {
        BillingInvoice invoice = requirePortalVisible(invoiceRepository.findByIdWithRefs(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId)), patientId);
        // QA D974: the clerk's reason stays with billing, on paper too.
        return renderInvoicePdf(invoice, locale, false);
    }

    @Override
    @Transactional(readOnly = true)
    public InvoicePdfResponseDTO getPortalReceiptPdf(UUID invoiceId, UUID paymentId, UUID patientId, Locale locale) {
        BillingInvoice invoice = requirePortalVisible(invoiceRepository.findByIdWithRefs(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId)), patientId);
        return renderReceiptPdf(invoice, paymentId, locale);
    }

    /** QA D421: the patient's invoice with what they already declared and staff have not confirmed. */
    /** Running-app check of #1949: the answer names the visits whose draft takes the care this invoice stopped billing. */
    private BillingInvoiceResponseDTO tellingWhereCountedCareWent(BillingInvoiceResponseDTO answer, List<UUID> visits) {
        if (answer == null || visits == null || visits.isEmpty()) {
            return answer;
        }
        List<String> codes = encounterRepository.findAllById(visits).stream()
            .map(Encounter::getCode).filter(java.util.Objects::nonNull).sorted().toList();
        answer.setCountedCareVisits(codes.isEmpty() ? null : codes);
        return answer;
    }

    private BillingInvoiceResponseDTO toPortalResponse(BillingInvoice invoice) {
        BillingInvoiceResponseDTO dto = invoiceMapper.toBillingInvoiceResponseDTO(invoice);
        if (dto == null) {
            return null;
        }
        BigDecimal pending = paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            PaymentStatus.PENDING);
        dto.setPendingDeclaredAmount(pending != null ? pending : BigDecimal.ZERO);
        return dto;
    }

    /** The invoice as its patient, or a proxy reading for them, receives it: only what the patient screens show. */
    private BillingInvoiceResponseDTO toPatientResponse(BillingInvoice invoice) {
        return com.example.hms.service.support.PatientSafeView.invoice(toPortalResponse(invoice));
    }

    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> getInvoicesByHospitalId(UUID hospitalId, Pageable pageable, Locale locale) {
        // ── Tenant isolation: the caller's active hospital overrides the requested
        //    path variable; only super-admin (null) may read the hospital they asked for ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        UUID effectiveHospitalId = activeHospitalId != null ? activeHospitalId : hospitalId;
        return invoiceRepository.findByHospital_Id(effectiveHospitalId, pageable)
            .map(invoiceMapper.listMapping());
    }

    @Override
    @Transactional(readOnly = true)
    public List<BillingInvoiceResponseDTO> getOverdueInvoices(LocalDate referenceDate, Locale locale) {
        // ── Tenant isolation: super-admin sees all, others scoped ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        List<BillingInvoice> overdue = invoiceRepository.findOverdue(
            referenceDate,
            List.of(InvoiceStatus.SENT, InvoiceStatus.PARTIALLY_PAID)
        );
        if (activeHospitalId != null) {
            overdue = overdue.stream()
                .filter(inv -> inv.getHospital() != null && activeHospitalId.equals(inv.getHospital().getId()))
                .toList();
        }
        return overdue.stream()
            .map(invoiceMapper.listMapping())
            .toList();
    }

    @Override
    @Transactional
    public BillingInvoiceResponseDTO updateInvoice(UUID id, BillingInvoiceRequestDTO dto, Locale locale) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        // Locked like a payment declaration, so a declaration cannot slip in
        // between the patient-lock check and the reassignment.
        BillingInvoice invoice = lockedAfterItsVisit(id, activeHospitalId, dto)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, id));

        // ── Tenant isolation ──
        requireInActiveHospital(invoice, activeHospitalId, id);

        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new BusinessException("billing.invoice.cancelledLocked");
        }
        // RT-H: issued, cancelled or edited as the cashier saw it, or not at all.
        // The insurer's part is computed once: compared with the screen here, and with what the coverage's lock gives below.
        // Computed again, another invoice issued in between would pass for what the screen showed.
        BigDecimal insurerPart = dto.getSeenState() == null ? null : insurerPartOf(invoice);
        com.example.hms.service.billing.InvoiceState.requireSeen(dto.getSeenState(), () ->
            com.example.hms.service.billing.InvoiceState.of(invoice, insurerPart, standingAdjustmentsOf(invoice)));
        java.util.Optional<BigDecimal> shownInsurerPart = dto.getSeenState() == null ? java.util.Optional.empty()
            : java.util.Optional.of(nz(insurerPart));
        LocalDate shownDate = invoice.getInvoiceDate();
        String shownBilledTo = com.example.hms.service.billing.InvoiceState.billedTo(invoice);
        UUID hospitalId = invoice.getHospital().getId();
        BigDecimal paid = invoice.getAmountPaid() != null ? invoice.getAmountPaid() : BigDecimal.ZERO;
        // Reversed, rejected or pending rows no longer lock the invoice
        // (QA D140, D142): only money still counted does.
        boolean hasPayments = paid.signum() > 0;

        // The hospital never moves and the number stays the server's (D94);
        // a body that says otherwise is refused (D183).
        rejectHospitalMismatch(dto, invoice.getHospital());
        rejectNumberChange(dto, invoice);
        // A pending or confirmed declaration belongs to the patient who made
        // it: the invoice cannot move to another patient while one is open,
        // or confirming it would settle the new patient's bill with it.
        boolean patientLocked = hasPayments || paymentTransactionRepository.existsByInvoice_IdAndStatusIn(id,
            java.util.List.of(PaymentStatus.PENDING, PaymentStatus.CONFIRMED));
        // QA D614: an issued invoice (anything past DRAFT) is a document the
        // patient may hold; it is cancelled and re-issued, never re-addressed.
        applyPatientChange(invoice, dto, hospitalId, patientLocked,
            invoice.getStatus() != InvoiceStatus.DRAFT);

        // QA D656: an issued invoice is immutable apart from its status
        // (cancel) and payments/credits: its date was moved and its total
        // retyped on a SENT invoice. The edit form echoes the stored values,
        // so only a value that differs is refused.
        // The status move is judged first, so a refused move says why.
        InvoiceStatus nextStatus = requestedStatusOnUpdate(invoice.getStatus(), dto.getStatus(), hasPayments);
        boolean wasDraft = invoice.getStatus() == InvoiceStatus.DRAFT;
        if (!wasDraft) {
            requireIssuedContentUnchanged(invoice, dto);
        }
        // QA D303/D308: a body without an encounter reference keeps the visit
        // link (the QA's PUT and older clients omit it); a blank one unlinks.
        if (dto.getEncounterReference() != null) {
            com.example.hms.model.Encounter named = resolveEncounter(dto, hospitalId);
            if (episodeFee != null && invoice.getEncounter() != null
                && (named == null || !invoice.getEncounter().getId().equals(named.getId()))) {
                episodeFee.requireInvoiceNotReliedOn(invoice);
            }
            invoice.setEncounter(named);
        }
        // QA D403: checked after both moves, so a new patient with the kept
        // visit, or a new visit with the kept patient, is refused alike.
        rejectEncounterOfOtherPatient(invoice.getEncounter(), invoice.getPatient());
        requireCoherentDates(dto.getInvoiceDate(), dto.getDueDate(), invoice.getInvoiceDate(),
            invoice.getHospital());
        invoice.setInvoiceDate(dto.getInvoiceDate());
        invoice.setDueDate(dto.getDueDate());
        applyTypedTotal(invoice, id, dto, paid);
        // QA D91: amountPaid is never taken from the form.
        if (wasDraft) {
            requireIssuableTotal(nextStatus, invoice.getTotalAmount());
            // QA R116-P2-01: a line of an order cancelled meanwhile is never issued.
            if (nextStatus == InvoiceStatus.SENT && cancelledOrderBilling != null) {
                cancelledOrderBilling.requireNoWithdrawnOrderLines(invoice);
            }
            requireUnpricedLinesConfirmed(invoice, nextStatus, dto);
        }
        boolean cancelling = nextStatus == InvoiceStatus.CANCELLED && invoice.getStatus() != InvoiceStatus.CANCELLED;
        if (cancelling) {
            // Review of #1826: money the patient says they sent is confirmed or rejected first, never left with no bill.
            if (paymentTransactionRepository.existsByInvoice_IdAndStatusIn(id, List.of(PaymentStatus.PENDING))) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS,
                    "billing.invoice.cancelPendingPayment");
            }
            if (episodeFee != null) {
                episodeFee.requireInvoiceNotReliedOn(invoice);
            }
            recordCancellation(invoice, dto.getCancelReason(), wasDraft);
        }
        invoice.setStatus(nextStatus);
        boolean issuing = wasDraft && nextStatus == InvoiceStatus.SENT;
        applyCoverageOnStatusMove(invoice, cancelling, issuing);
        // Review of #1815: another invoice of the patient, issued at the same moment, may have used the yearly ceiling:
        // the split is computed under the coverage's lock, and is not issued other than shown. A date, a patient or a
        // visit changed in this same save changes the split by itself, and is no surprise to its author.
        if (issuing && shownInsurerPart.isPresent() && java.util.Objects.equals(shownDate, invoice.getInvoiceDate())
                && shownBilledTo.equals(com.example.hms.service.billing.InvoiceState.billedTo(invoice))
                && shownInsurerPart.get().compareTo(
                    nz(com.example.hms.utility.InvoiceBalance.payerShareOf(invoice))) != 0) {
            com.example.hms.service.billing.InvoiceState.refuseAsChanged();
        }
        // D656: an issued invoice keeps its notes (checked unchanged above).
        // QA D1901: the form echoes the notes in the reader's language; an
        // echo keeps the server's code, anything else is the person's text.
        if (wasDraft && !com.example.hms.service.billing.BillingTextRenderer.isShownText(dto.getNotes(),
                invoice.getNotesCode(), invoice.getNotesArgs(), invoice.getNotes())) {
            invoice.setNotes(dto.getNotes());
            invoice.setNotesCode(null);
            invoice.setNotesArgs(null);
        }

        BillingInvoice saved = invoiceRepository.save(invoice);
        List<UUID> countedCareVisits = List.of();
        if (cancelling) {
            auditCancellationAfterCommit(saved.getCancelledBy(), saved);
            // QA r128: the care a checkout counted as billed here is charged to its visit.
            if (countedCare != null) {
                countedCareVisits = countedCare.afterCancelled(saved);
            }
        }
        if (issuing && countedCare != null) {
            // Running-app check of #1949: care a visit's draft took that this invoice now bills leaves the draft.
            countedCare.afterIssued(saved);
        }
        // QA D210: issuing the visit invoice takes over the check-in copay.
        creditCheckInCopays(saved);
        return tellingWhereCountedCareWent(invoiceMapper.toBillingInvoiceResponseDTO(saved), countedCareVisits);
    }

    /**
     * Billing-money plan PR 7: an open payer share is cancelled with its invoice (it frees the annual ceiling); the
     * payer's share is computed when the invoice is issued, before the check-in copay folds against the patient's
     * share. A share covering the whole bill leaves nothing for the patient to pay.
     */
    private void applyCoverageOnStatusMove(BillingInvoice invoice, boolean cancelling, boolean issuing) {
        if (coverageService == null) {
            return;
        }
        if (cancelling) {
            coverageService.cancelWithInvoice(invoice, roleValidator.getCurrentUserId());
        } else if (issuing) {
            // Review of #1829: a draft holds no insurer share. One left on it (put back to DRAFT by a race fixed since)
            // is cancelled and computed again: standing, it differed from the screen and refused every issue.
            // A draft bordereau that held it holds the new one instead.
            UUID actor = roleValidator.getCurrentUserId();
            List<com.example.hms.model.InvoicePayerShare> left = coverageService.takeOffDraft(invoice, actor);
            coverageService.applyAtIssue(invoice, actor);
            coverageService.followReplacement(left, invoice);
            invoice.setStatus(com.example.hms.utility.InvoiceBalance.settledStatusOf(invoice));
        }
    }

    /** Tenant isolation: an invoice of another hospital than the acting one is answered as not found. */
    private static void requireInActiveHospital(BillingInvoice invoice, UUID activeHospitalId, UUID id) {
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, id);
        }
    }

    /** D94/D183: the invoice number stays the server's; a body naming another one is refused. */
    private static void rejectNumberChange(BillingInvoiceRequestDTO dto, BillingInvoice invoice) {
        if (dto.getInvoiceNumber() != null && !dto.getInvoiceNumber().isBlank()
                && !dto.getInvoiceNumber().trim().equals(invoice.getInvoiceNumber())) {
            throw new com.example.hms.exception.FieldBusinessException("invoiceNumber", "billing.invoice.numberAssignedByServer");
        }
    }

    /** QA D72: with lines the total is their sum; without, the typed amount (whole, D307; not below what is paid). */
    private void applyTypedTotal(BillingInvoice invoice, UUID id, BillingInvoiceRequestDTO dto, BigDecimal paid) {
        if (dto.getTotalAmount() != null && !invoiceRepository.hasItems(id)) {
            requireWholeAmount(dto.getTotalAmount()); // QA D307
            // QA D1466: echoing the total of an invoice holding a refund due moves nothing.
            boolean unchanged = invoice.getTotalAmount() != null
                && dto.getTotalAmount().compareTo(invoice.getTotalAmount()) == 0;
            if (!unchanged && dto.getTotalAmount().compareTo(paid) < 0) {
                throw new com.example.hms.exception.FieldBusinessException("totalAmount", "billing.invoice.totalBelowPaid");
            }
            invoice.setTotalAmount(dto.getTotalAmount());
        }
    }

    /**
     * QA D1069: an issued invoice is a document the patient may hold; it is
     * cancelled only with the reason why, kept with when and by whom, as a
     * discount, a waiver or a credit note keeps its reason (D974).
     *
     * <p>QA D1217 (round 23, decision): a DRAFT too. Drafts are generated at
     * checkout with priced lines, and real hospitals audit every void; the
     * D1069 draft exemption is withdrawn.
     */
    private void recordCancellation(BillingInvoice invoice, String reason, boolean wasDraft) {
        String why = reason == null ? "" : reason.trim();
        if (why.isEmpty()) {
            throw new com.example.hms.exception.FieldBusinessException("cancelReason",
                wasDraft ? "billing.invoice.cancelReasonRequiredAll" : "billing.invoice.cancelReasonRequired");
        }
        if (why.length() > CANCEL_REASON_MAX) {
            throw new com.example.hms.exception.FieldBusinessException("cancelReason", "billing.invoice.cancelReasonTooLong", String.valueOf(CANCEL_REASON_MAX));
        }
        invoice.setCancelReason(why.isEmpty() ? null : why);
        // QA D1901: a reason a person typed has no code; it is shown as typed.
        invoice.setCancelReasonCode(null);
        invoice.setCancelReasonArgs(null);
        invoice.setCancelledAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
        invoice.setCancelledBy(roleValidator.getCurrentUserId());
    }

    /** QA D1069: who cancelled which invoice (ids only, as the adjustment audit: never the reason text). */
    private void auditCancellationAfterCommit(UUID actorId, BillingInvoice invoice) {
        if (auditEventLogService == null) {
            return;
        }
        String invoiceIdText = String.valueOf(invoice.getId());
        // QA D2924 (r66): the invoice's hospital anchors the row for the hospital admin's audit log.
        UUID auditHospitalId = invoice.getHospital() != null ? invoice.getHospital().getId() : null;
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                    .eventType(AuditEventType.INVOICE_UPDATED)
                    .status(com.example.hms.enums.AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(auditHospitalId)
                    .eventDescription("Invoice cancelled with a recorded reason: invoice " + invoiceIdText)
                    .entityType(AUDIT_ENTITY_INVOICE)
                    .resourceId(invoiceIdText)
                    .build());
            } catch (RuntimeException ex) {
                LOG.warn("Cancellation audit not written for invoice {}: {}", invoiceIdText, ex.getClass().getSimpleName());
            }
        });
    }

    /**
     * QA D656: the dates, total, visit and notes of an issued invoice do not
     * change (round-9 re-test: notes were still editable on a SENT invoice).
     * Cancel or credit are the only ways forward.
     */
    private void requireIssuedContentUnchanged(BillingInvoice invoice, BillingInvoiceRequestDTO dto) {
        boolean changed = !java.util.Objects.equals(dto.getInvoiceDate(), invoice.getInvoiceDate())
            || !java.util.Objects.equals(dto.getDueDate(), invoice.getDueDate())
            || (dto.getTotalAmount() != null && invoice.getTotalAmount() != null
                && dto.getTotalAmount().compareTo(invoice.getTotalAmount()) != 0)
            || encounterChanged(invoice, dto)
            || notesChanged(invoice, dto);
        if (changed) {
            throw new BusinessException("billing.invoice.issuedLocked");
        }
    }

    /** D656: the edit form echoes the stored notes; null means "not sent". */
    private static boolean notesChanged(BillingInvoice invoice, BillingInvoiceRequestDTO dto) {
        if (dto.getNotes() == null) {
            return false;
        }
        String stored = invoice.getNotes() == null ? "" : invoice.getNotes().trim();
        if (dto.getNotes().trim().equals(stored)) {
            return false;
        }
        // QA D1901: the echo of server notes shown in the reader's language.
        return !com.example.hms.service.billing.BillingTextRenderer.isShownText(dto.getNotes(), invoice.getNotesCode(),
            invoice.getNotesArgs(), invoice.getNotes());
    }

    private static boolean encounterChanged(BillingInvoice invoice, BillingInvoiceRequestDTO dto) {
        if (dto.getEncounterReference() == null) {
            return false;
        }
        String requested = dto.getEncounterReference().trim();
        if (invoice.getEncounter() == null) {
            return !requested.isEmpty();
        }
        return !requested.equals(String.valueOf(invoice.getEncounter().getId()))
            && !requested.equals(invoice.getEncounter().getCode());
    }

    private void applyPatientChange(BillingInvoice invoice, BillingInvoiceRequestDTO dto,
                                    UUID hospitalId, boolean hasPayments, boolean issued) {
        boolean patientNamed = dto.getPatientId() != null
            || (dto.getPatientEmail() != null && !dto.getPatientEmail().isBlank());
        if (!patientNamed) {
            return;
        }
        Patient patient = resolvePatient(dto, hospitalId);
        if (invoice.getPatient() != null && patient.getId().equals(invoice.getPatient().getId())) {
            return;
        }
        if (hasPayments) {
            throw new BusinessException("billing.invoice.patientLockedByPayments");
        }
        if (issued) {
            throw new BusinessException("billing.invoice.patientLockedIssued");
        }
        invoice.setPatient(patient);
    }

    /**
     * QA D612: a due date before the invoice date reached the database CHECK
     * and came back as a 500. QA D632: an invoice cannot be dated in the
     * future. QA D842: the D632 check allowed one day of grace for a clerk
     * ahead of the server's clock, so tomorrow's date was accepted; "today"
     * is now the HOSPITAL's day (its organisation's time zone), with no
     * grace. An update that keeps the stored date is not re-judged by
     * today's clock.
     */
    private static void requireCoherentDates(LocalDate invoiceDate, LocalDate dueDate, LocalDate storedInvoiceDate,
                                             Hospital hospital) {
        if (invoiceDate != null && dueDate != null && dueDate.isBefore(invoiceDate)) {
            throw new com.example.hms.exception.FieldBusinessException("dueDate", "billing.invoice.dueBeforeInvoiceDate");
        }
        if (invoiceDate != null && !invoiceDate.equals(storedInvoiceDate)
                && invoiceDate.isAfter(com.example.hms.utility.HospitalCalendar.today(hospital))) {
            throw new com.example.hms.exception.FieldBusinessException("invoiceDate", "billing.invoice.dateInFuture");
        }
    }

    @Override
    @Transactional
    public void deleteInvoice(UUID id, String seenState, Locale locale) {
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        // Locked like every other write on it: a payment or an issue made meanwhile is seen.
        BillingInvoice invoice = lockedAfterItsVisit(id, activeHospitalId, (String) null)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, id));
        // ── Tenant isolation ──
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, id);
        }
        // A payment row references the invoice (fk_pt_invoice, no cascade):
        // an invoice somebody has paid against is a financial record, so it
        // is refused with a reason rather than failing on the foreign key.
        if (paymentTransactionRepository.existsByInvoice_Id(id)) {
            throw new BusinessException("billing.invoice.hasPayments");
        }
        // QA D613: an issued invoice holds a number in the hospital's
        // sequence; deleting it left a gap. Only a DRAFT is deleted; an issued
        // one is cancelled (status CANCELLED), which keeps its number.
        if (invoice.getStatus() != InvoiceStatus.DRAFT) {
            throw new BusinessException("billing.invoice.deleteOnlyDraft");
        }
        com.example.hms.service.billing.InvoiceState.requireSeen(seenState, () -> stateOf(invoice));
        if (episodeFee != null) {
            episodeFee.requireInvoiceNotReliedOn(invoice);
        }
        invoiceRepository.deleteById(id);
    }

    /**
     * QA D91: staff move an invoice between DRAFT, SENT and CANCELLED; PAID
     * and PARTIALLY_PAID follow the recorded payments, so they are accepted
     * only unchanged (the edit form echoes the current status). Once money
     * is recorded the invoice cannot go back to draft or be cancelled.
     */
    private static InvoiceStatus requestedStatusOnUpdate(InvoiceStatus current, InvoiceStatus requested,
            boolean hasPayments) {
        if (requested == null || requested == current) {
            return current;
        }
        if (requested == InvoiceStatus.PAID || requested == InvoiceStatus.PARTIALLY_PAID) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "billing.invoice.statusFollowsPayments");
        }
        // QA D613/D614 (#926 review): an issued invoice holds its number and
        // its patient; going back to DRAFT would reopen both (delete, patient
        // swap). Once out of DRAFT it only moves on, or to CANCELLED.
        if (requested == InvoiceStatus.DRAFT) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "billing.invoice.noReturnToDraft");
        }
        // QA D142: a paid or partly paid invoice is cancelled or re-drafted
        // only once its payments are reversed; the message says so.
        // QA D974: an invoice a waiver settled took no money; it may still be
        // cancelled (and re-issued) when the waiver was a mistake.
        if (current == InvoiceStatus.PAID && !hasPayments) {
            if (requested != InvoiceStatus.CANCELLED) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "billing.invoice.statusLockedByPayments");
            }
            return requested;
        }
        if (hasPayments || current == InvoiceStatus.PARTIALLY_PAID) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_STATUS, "billing.invoice.statusLockedByPayments");
        }
        return requested;
    }

    @Override
    @Transactional
    public void recomputeAndPersistTotals(UUID invoiceId) {
        BillingInvoice invoice = invoiceRepository.findById(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId));
        BigDecimal sum = invoiceRepository.sumItemsByInvoiceId(invoiceId);
        BigDecimal total = sum != null ? sum : BigDecimal.ZERO;
        BigDecimal paid = com.example.hms.utility.InvoiceBalance.keptOf(invoice); // PR 8: less what was refunded
        // QA D1466: a line added to an invoice holding a refund due lowers that refund; only
        // a total going DOWN under the money received is refused.
        BigDecimal before = invoice.getTotalAmount() != null ? invoice.getTotalAmount() : BigDecimal.ZERO;
        if (total.compareTo(paid) < 0 && total.compareTo(before) < 0) {
            throw new BusinessException("billing.invoice.totalBelowPaid");
        }
        invoice.setTotalAmount(total);
        // A line added after a payment re-opens the balance; one removed may settle it.
        if (paid.signum() > 0) {
            // PR 7: against the patient's share.
            invoice.setStatus(paid.compareTo(com.example.hms.utility.InvoiceBalance.patientShareOf(invoice)) >= 0
                ? InvoiceStatus.PAID : InvoiceStatus.PARTIALLY_PAID);
        }
        BillingInvoice saved = invoiceRepository.save(invoice);
        // QA D210: a visit invoice issued at 0 and priced later by its lines takes the copay now.
        creditCheckInCopays(saved);
    }

    @Override
    @Transactional
    public void creditCheckInCopays(UUID invoiceId) {
        invoiceRepository.findById(invoiceId).ifPresent(this::creditCheckInCopays);
    }

    @Override
    @Transactional(readOnly = true)
    public InvoicePdfResponseDTO getInvoicePdf(UUID invoiceId, Locale locale) {
        BillingInvoice invoice = invoiceRepository.findByIdWithRefs(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId));

        // ── Tenant isolation ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId);
        }
        return renderInvoicePdf(invoice, locale, true);
    }

    /** The invoice PDF of an invoice the caller may already read; the adjustment reasons for staff only. */
    private InvoicePdfResponseDTO renderInvoicePdf(BillingInvoice invoice, Locale locale, boolean withReasons) {
        UUID invoiceId = invoice.getId();
        List<InvoiceItem> items = invoiceItemRepository.findByBillingInvoiceId(invoiceId);
        Locale effectiveLocale = locale != null ? locale : LocaleContextHolder.getLocale();

        // QA D141: the confirmed payments are printed under the totals.
        List<PaymentTransaction> payments = paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoiceId);
        // QA D974: the adjustments are on the paper too, so lines and total agree.
        // QA D1105: a reversed adjustment no longer lowers the total, so it is not printed under it.
        List<com.example.hms.model.InvoiceAdjustment> adjustments = adjustmentRepository != null
            ? adjustmentRepository.findByInvoice_IdAndReversedAtIsNullOrderByCreatedAtAsc(invoiceId) : List.of();
        if (!withReasons && adjustments != null) {
            adjustments = adjustments.stream()
                .map(a -> com.example.hms.model.InvoiceAdjustment.builder().invoice(a.getInvoice())
                    .invoiceItem(a.getInvoiceItem()).type(a.getType()).amount(a.getAmount())
                    .creditNoteNumber(a.getCreditNoteNumber()).build())
                .toList();
        }
        // Billing-money plan PR 7: "Part assureur / Part patient" and any share the payer rejected, with its reason.
        byte[] pdf = pdfInvoiceService.generateInvoicePdf(invoice, items,
            payments != null ? payments : List.of(), adjustments != null ? adjustments : List.of(),
            payerSharesOf(invoice), effectiveLocale);
        return new InvoicePdfResponseDTO(pdf, invoice.getInvoiceNumber(), invoice.getId());
    }

    @Override
    @Transactional(readOnly = true)
    public InvoicePdfResponseDTO getPaymentReceiptPdf(UUID invoiceId, UUID paymentId, Locale locale) {
        BillingInvoice invoice = invoiceRepository.findByIdWithRefs(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId));
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId);
        }
        return renderReceiptPdf(invoice, paymentId, locale);
    }

    /** The receipt of one confirmed payment on an invoice the caller may already read. */
    private InvoicePdfResponseDTO renderReceiptPdf(BillingInvoice invoice, UUID paymentId, Locale locale) {
        UUID invoiceId = invoice.getId();
        PaymentTransaction row = loadPaymentRow(invoice, paymentId);
        // A receipt says money was received: never for a pending, rejected or reversed row.
        if (row.getStatus() != PaymentStatus.CONFIRMED) {
            throw new BusinessException("billing.payment.notConfirmed");
        }
        Locale effectiveLocale = locale != null ? locale : LocaleContextHolder.getLocale();
        // QA D228: a readable number (invoice number + the payment's rank among
        // the money ever received on it) and the amount paid as of THIS payment,
        // not as of today. Ranked by confirmation time, which never changes.
        List<PaymentTransaction> received = paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoiceId)
            .stream()
            .filter(p -> p.getStatus() == PaymentStatus.CONFIRMED || p.getStatus() == PaymentStatus.REVERSED)
            // A row confirmed before confirmation times were kept ranks by when it was written.
            .sorted(java.util.Comparator.comparing(BillingInvoiceServiceImpl::receivedAt,
                    java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder()))
                .thenComparing(p -> String.valueOf(p.getId())))
            .toList();
        ReceiptPosition position = receiptPosition(received, row);
        int rank = position.rank();
        BigDecimal paidThen = position.paidThen();
        String receiptNumber = invoice.getInvoiceNumber() + "-R" + rank;
        // QA D1056: a check-in copay folded onto this visit invoice (QA D210)
        // was received before the invoice existed, and its row still carries
        // the copay's own total (1 500) - printed under the visit invoice's
        // number it read "Total 1 500, nothing due" while 1 000 was owed. Its
        // receipt shows this invoice's total, the amount paid as of it, and
        // says it was paid at the front desk and carried over.
        // QA D1244 (round 25): that total was TODAY's (after a later discount
        // and credit note: 5 500) beside the amount paid THEN (2 000), so it
        // printed a balance of 3 500 that was never true. Every receipt now
        // prints the state when its money was received: the total recorded
        // with the payment, else (a folded copay, or a row from before that
        // total was kept) the invoice's total with the adjustments made
        // since put back.
        boolean folded = isFoldedPayment(invoice, row);
        BigDecimal totalThen = !folded && row.getInvoiceTotalAtReceipt() != null
            ? row.getInvoiceTotalAtReceipt() : totalWhenReceived(invoice, row);
        // Billing-money plan PR 7: the payers' share standing then, so the balance printed is the patient's then.
        BigDecimal payerShareThen = coverageService != null ? coverageService.shareAt(invoice, receivedAt(row))
            : BigDecimal.ZERO;
        // QA D2523: who took the money (the cashier who confirmed it, else who recorded it).
        UUID receivedBy = row.getConfirmedBy() != null ? row.getConfirmedBy() : row.getRecordedBy();
        // Review of #1276 (QA D2523): the lines that stood when this money was received; a folded copay's own line.
        List<com.example.hms.model.InvoiceItem> paidFor = folded ? foldedCopayLines(invoice, row)
            : PdfInvoiceService.linesWhenReceived(invoice.getInvoiceItems(), row);
        // Insurer claims plan PR 1 (QA D2712): who covered the bill then, under which plan and policy.
        List<com.example.hms.payload.dto.billing.InvoicePayerShareDTO> sharesThen = coverageService != null
            ? coverageService.sharesStandingAt(invoice, receivedAt(row)) : List.of();
        // QA r127 (B-01): the credit notes and the payers' part of each line at that same moment, so the receipt's
        // lines add up to its totals. A folded copay's own line carries neither.
        PdfInvoiceService.ReceiptLines lines = PdfInvoiceService.ReceiptLines.asToday(paidFor);
        if (!folded) {
            lines = new PdfInvoiceService.ReceiptLines(paidFor, adjustmentsInForceAt(invoice, receivedAt(row)),
                coverageService != null ? coverageService.payerByLineAt(invoice, receivedAt(row), paidFor)
                    : lines.payerByLineThen());
        }
        byte[] pdf = pdfInvoiceService.generateReceiptPdf(invoice, row, receiptNumber, paidThen, totalThen,
            payerShareThen, folded, receivedBy != null ? cashierName(receivedBy) : null, lines, sharesThen,
            effectiveLocale);
        return new InvoicePdfResponseDTO(pdf, receiptNumber, invoice.getId());
    }

    /**
     * QA r127 (B-01): the discounts, waivers and credit notes in force at {@code at}: made by then and not reversed
     * by then (the rule {@link #totalWhenReceived} puts the total back by). With no moment, those in force today.
     */
    List<com.example.hms.model.InvoiceAdjustment> adjustmentsInForceAt(BillingInvoice invoice,
                                                                      java.time.LocalDateTime at) {
        if (adjustmentRepository == null || invoice.getId() == null) {
            return List.of();
        }
        List<com.example.hms.model.InvoiceAdjustment> all =
            adjustmentRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId());
        if (all == null) {
            return List.of();
        }
        return all.stream()
            .filter(a -> at == null ? a.getReversedAt() == null
                : !(a.getCreatedAt() != null && a.getCreatedAt().isAfter(at))
                    && (a.getReversedAt() == null || a.getReversedAt().isAfter(at)))
            .toList();
    }

    /**
     * QA D1244: the invoice's total when {@code row}'s money was received.
     * Discounts, waivers and credit notes are the only changes to an issued
     * invoice's total; each lowers it when made and raises it back when
     * reversed. So the total then is today's, plus every adjustment made
     * after the payment and still in force, less every adjustment in force
     * then and reversed since.
     */
    BigDecimal totalWhenReceived(BillingInvoice invoice, PaymentTransaction row) {
        BigDecimal total = invoice.getTotalAmount() != null ? invoice.getTotalAmount() : BigDecimal.ZERO;
        java.time.LocalDateTime at = receivedAt(row);
        if (at == null || adjustmentRepository == null || invoice.getId() == null) {
            return total;
        }
        for (com.example.hms.model.InvoiceAdjustment a : adjustmentRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId())) {
            BigDecimal amount = a.getAmount() != null ? a.getAmount() : BigDecimal.ZERO;
            boolean madeAfter = a.getCreatedAt() != null && a.getCreatedAt().isAfter(at);
            boolean reversedAfter = a.getReversedAt() != null && a.getReversedAt().isAfter(at);
            if (madeAfter && a.getReversedAt() == null) {
                total = total.add(amount);
            } else if (!madeAfter && reversedAfter) {
                total = total.subtract(amount);
            }
        }
        return total.max(BigDecimal.ZERO);
    }

    private record ReceiptPosition(int rank, BigDecimal paidThen) { }

    /**
     * QA D1056: money received on another invoice and moved onto this one (a
     * check-in copay folded onto the visit invoice, QA D210): it was received
     * before this invoice existed.
     */
    static boolean isFoldedPayment(BillingInvoice invoice, PaymentTransaction row) {
        java.time.LocalDateTime received = receivedAt(row);
        return invoice.getCreatedAt() != null && received != null && received.isBefore(invoice.getCreatedAt());
    }

    /** QA D228: the payment's rank among the money received, and the amount paid as of it. */
    private static ReceiptPosition receiptPosition(List<PaymentTransaction> received, PaymentTransaction row) {
        int rank = 0;
        BigDecimal paidThen = BigDecimal.ZERO;
        for (PaymentTransaction p : received) {
            rank++;
            // A row reversed before this payment was received no longer counted as paid then.
            boolean countedThen = p.getStatus() != PaymentStatus.REVERSED || p.getReversedAt() == null
                || receivedAt(row) == null || p.getReversedAt().isAfter(receivedAt(row));
            if (countedThen && p.getAmount() != null) {
                paidThen = paidThen.add(p.getAmount());
            }
            if (p.getId() != null && p.getId().equals(row.getId())) {
                break;
            }
        }
        if (received.stream().noneMatch(p -> p.getId() != null && p.getId().equals(row.getId()))) {
            rank = received.size() + 1;
            paidThen = paidThen.add(row.getAmount() != null ? row.getAmount() : BigDecimal.ZERO);
        }
        return new ReceiptPosition(rank, paidThen);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<BillingInvoiceResponseDTO> searchInvoices(BillingInvoiceSearchRequest searchRequest, Pageable pageable, Locale locale) {
        // ── Tenant isolation: force hospital scope for non-superadmin ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        UUID effectiveHospitalId = (searchRequest != null ? searchRequest.getHospitalId() : null);
        if (activeHospitalId != null) {
            // QA D230: another hospital named in the body is refused, not rewritten.
            // QA D1011: with a search message, not the invoice-create one.
            if (effectiveHospitalId != null && !effectiveHospitalId.equals(activeHospitalId)) {
                throw new com.example.hms.exception.FieldBusinessException("hospitalId", "billing.search.otherHospital");
            }
            effectiveHospitalId = activeHospitalId;
        }

        List<InvoiceStatus> statuses = null;
        if (searchRequest != null && searchRequest.getStatuses() != null) {
            statuses = searchRequest.getStatuses().stream()
                .map(InvoiceStatus::valueOf)
                .toList();
        }
        String typed = searchRequest != null ? searchRequest.getQuery() : null;
        Page<BillingInvoice> page = invoiceRepository.findAllWithFilters(
            searchRequest != null ? searchRequest.getPatientId() : null,
            effectiveHospitalId,
            statuses,
            searchRequest != null ? searchRequest.getFromDate() : null,
            searchRequest != null ? searchRequest.getToDate() : null,
            likePattern(typed),
            typed,
            typedBirthDate(typed),
            typedPhonePattern(typed),
            stableOrder(pageable)
        );
        java.util.Map<UUID, BigDecimal> estimates = draftEstimates == null ? java.util.Map.of()
            : draftEstimates.of(page.getContent());
        java.util.function.Function<BillingInvoice, BillingInvoiceResponseDTO> toRow = invoiceMapper.listMapping();
        return page.map(invoice -> {
            BillingInvoiceResponseDTO row = toRow.apply(invoice);
            if (row != null) {
                row.setEstimatedInsuranceCoverageAmount(estimates.get(invoice.getId()));
            }
            return row;
        });
    }

    /**
     * QA D1310 (round 28): the invoice list's search found a patient by name
     * and MRN only; a birth date typed in any accepted format (15/06/1990,
     * 1990-06-15) is the patient's date of birth, as on every patient search
     * (the router of QA D1274). Null when the term is not a date.
     */
    public static String typedBirthDate(String typed) {
        return typed == null || com.example.hms.utility.PatientMatchKeys.birthDate(typed.trim()) == null
            ? null : com.example.hms.utility.PatientMatchKeys.birthDateKey(typed.trim());
    }

    /**
     * QA D1310: a typed number (70284317, +226 70 28 43 17) is also matched
     * against the patient's phones; a birth date is a date, never a phone (the router's order).
     */
    public static String typedPhonePattern(String typed) {
        return typed == null || typedBirthDate(typed) != null
                || !com.example.hms.utility.PatientMatchKeys.looksLikePhone(typed.trim())
            ? null : com.example.hms.utility.PatientMatchKeys.phoneContainsPattern(typed.trim());
    }

    /**
     * Review of #1276 (QA D2523): what a folded check-in copay paid for: the line of the copay invoice it was
     * taken on (the latest copay folded onto this invoice written at or before the money was received), as it
     * stood then. Empty when none is found: the receipt then names no line rather than the visit's later ones.
     */
    private List<com.example.hms.model.InvoiceItem> foldedCopayLines(BillingInvoice invoice, PaymentTransaction row) {
        java.time.LocalDateTime received = receivedAt(row);
        if (invoice.getId() == null || received == null) {
            return List.of();
        }
        List<BillingInvoice> copays = invoiceRepository.findByCreditedToInvoice_IdAndCheckInCopayTrue(invoice.getId());
        if (copays == null) {
            return List.of();
        }
        return copays.stream()
            .filter(c -> c.getCreatedAt() != null && !c.getCreatedAt().isAfter(received))
            .max(java.util.Comparator.comparing(BillingInvoice::getCreatedAt))
            .map(c -> PdfInvoiceService.linesWhenReceived(c.getInvoiceItems(), row))
            .orElse(List.of());
    }

    private static java.time.LocalDateTime receivedAt(PaymentTransaction row) {
        return row.getConfirmedAt() != null ? row.getConfirmedAt() : row.getCreatedAt();
    }

    /** QA D203: a lower-case contains-pattern with LIKE wildcards in the term escaped away, or null. */
    static String likePattern(String query) {
        if (query == null || query.isBlank()) {
            return null;
        }
        String term = query.trim().toLowerCase(java.util.Locale.ROOT).replace("%", "").replace("_", "");
        return term.isEmpty() ? null : "%" + term + "%";
    }

    /**
     * QA D203: newest first with the id as the last key, so a row sits on
     * exactly one page; a caller's sort is kept and the tiebreakers follow it.
     */
    static org.springframework.data.domain.Pageable stableOrder(org.springframework.data.domain.Pageable pageable) {
        org.springframework.data.domain.Sort base = pageable.getSort().isSorted()
            ? pageable.getSort()
            // QA D326: newest = most recently created; a back-dated invoice
            // date must not push a new invoice down the list.
            : org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.desc("createdAt"));
        org.springframework.data.domain.Sort sort = base.getOrderFor("id") != null
            ? base : base.and(org.springframework.data.domain.Sort.by(org.springframework.data.domain.Sort.Order.desc("id")));
        if (pageable.isUnpaged()) {
            return pageable;
        }
        return org.springframework.data.domain.PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
    }

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.BillingSummaryDTO summarize(Locale locale) {
        return summarizeScope();
    }

    /** QA D209: the KPIs over the whole scope, inside the caller's read-only transaction. */
    private com.example.hms.payload.dto.BillingSummaryDTO summarizeScope() {
        // QA D209: the KPIs cover the whole scope; global view reads every hospital.
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        List<Object[]> rows = invoiceRepository.summarize(hospitalId, LocalDate.now(java.time.ZoneId.systemDefault()));
        return summaryOf(rows);
    }

    /**
     * The KPI row of {@code summarize}/{@code summarizeBetween}. QA D3981 (r77): « Revenus » is net of the refunds
     * paid out (it counted the 3 000 F handed back on an invoice as revenue); the gross received and the refunds are
     * given beside it so the tile can say how it is made.
     */
    private static com.example.hms.payload.dto.BillingSummaryDTO summaryOf(List<Object[]> rows) {
        Object[] row = rows.isEmpty() || rows.get(0) == null ? new Object[8] : java.util.Arrays.copyOf(rows.get(0), 8);
        return com.example.hms.payload.dto.BillingSummaryDTO.builder()
            .total(asLong(row[0]))
            .paid(asLong(row[1]))
            .outstanding(asLong(row[2]))
            .overdue(asLong(row[3]))
            .totalRevenue(asAmount(row[4]))
            .balance(asAmount(row[5]))
            .grossReceived(asAmount(row[6]))
            .refunded(asAmount(row[7]))
            .build();
    }

    /** QA D1059: the widest invoice-date range, sent when a bound of the filter is open. */
    private static final LocalDate OPEN_FROM = LocalDate.of(1900, java.time.Month.JANUARY, 1);
    private static final LocalDate OPEN_TO = LocalDate.of(9999, java.time.Month.DECEMBER, 31);
    /** The audit entity type of an invoice row. */
    private static final String AUDIT_ENTITY_INVOICE = "BillingInvoice";

    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.BillingSummaryDTO summarize(LocalDate fromDate, LocalDate toDate, Locale locale) {
        if (fromDate == null && toDate == null) {
            return summarizeScope();
        }
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new BusinessException("billing.summary.rangeInverted");
        }
        // QA D1059: the tiles follow the list's date filter (invoice date, as the search reads it).
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        List<Object[]> rows = invoiceRepository.summarizeBetween(hospitalId,
            LocalDate.now(java.time.ZoneId.systemDefault()),
            fromDate != null ? fromDate : OPEN_FROM, toDate != null ? toDate : OPEN_TO);
        return summaryOf(rows);
    }

    /** Billing plan PR 10 (V309): every money movement names the cash session it was taken in. */
    private com.example.hms.service.billing.cash.CashSessionService cashSessions;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setCashSessionService(com.example.hms.service.billing.cash.CashSessionService service) {
        this.cashSessions = service;
    }

    /** The cashier's open session for {@code till} today (opened if needed); refused when it is closed. */
    private UUID stampCashSession(com.example.hms.enums.CashTill till, BillingInvoice invoice, UUID cashierId) {
        if (cashSessions == null || invoice.getHospital() == null) {
            return null;
        }
        return cashSessions.stamp(till, invoice.getHospital().getId(), cashierId);
    }

    /** QA D1059: the pharmacy payments, for the cashier's closing. Setter-injected like the other late additions. */
    private com.example.hms.repository.pharmacy.PharmacyPaymentRepository pharmacyPaymentRepository;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setPharmacyPaymentRepository(com.example.hms.repository.pharmacy.PharmacyPaymentRepository repository) {
        this.pharmacyPaymentRepository = repository;
    }

    private static final String SOURCE_BILLING = "BILLING";
    private static final String SOURCE_PHARMACY = "PHARMACY";
    /** Billing-money plan PR 8: money received at the till, and money handed back (a refund paid out). */
    private static final String DIRECTION_IN = "IN";
    private static final String DIRECTION_OUT = "OUT";

    /**
     * QA D1059: the cashier's daily cash closing. What the signed-in cashier
     * received on {@code date} at the acting hospital (every hospital in global
     * view): the invoice payments they confirmed (or took at the desk), and the
     * pharmacy payments they took, totalled per source and method. A payment
     * reversed or voided since is listed and counted apart: it is not in the
     * till. Read-only: the closing is a count, not a state change.
     */
    @Override
    @Transactional(readOnly = true)
    public com.example.hms.payload.dto.CashClosingDTO cashClosing(LocalDate date, Locale locale) {
        UUID cashierId = roleValidator.getCurrentUserId();
        if (cashierId == null) {
            throw new BusinessException("billing.cashClosing.userUnknown");
        }
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        LocalDate day = date != null ? date : LocalDate.now(java.time.ZoneId.systemDefault());
        java.time.LocalDateTime start = day.atStartOfDay();
        java.time.LocalDateTime end = day.plusDays(1).atStartOfDay();

        List<com.example.hms.payload.dto.CashClosingDTO.Entry> entries = new java.util.ArrayList<>();
        for (PaymentTransaction p : paymentTransactionRepository.findReceivedByCashier(cashierId, hospitalId, start, end)) {
            entries.add(cashEntry(p));
        }
        if (pharmacyPaymentRepository != null) {
            for (com.example.hms.model.pharmacy.PharmacyPayment p
                    : pharmacyPaymentRepository.findReceivedByCashier(cashierId, hospitalId, start, end)) {
                entries.add(cashEntry(p));
            }
        }
        // Billing-money plan PR 8 (QA D1900): refunds this cashier handed back that day are money OUT of this
        // till, today; the day the money came in is never rewritten.
        if (refundRepository != null) {
            for (com.example.hms.model.InvoiceRefund r
                    : refundRepository.findPaidByCashier(cashierId, hospitalId, start, end)) {
                entries.add(cashEntry(r));
            }
        }
        entries.sort(java.util.Comparator.comparing(com.example.hms.payload.dto.CashClosingDTO.Entry::getReceivedAt,
            java.util.Comparator.nullsFirst(java.util.Comparator.naturalOrder())));

        CashTally tally = new CashTally();
        entries.forEach(tally::add);
        return com.example.hms.payload.dto.CashClosingDTO.builder()
            .date(day)
            .cashierId(cashierId)
            .cashierName(cashierName(cashierId))
            .byMethod(new java.util.ArrayList<>(tally.totals.values()))
            .entries(entries)
            .receivedCount(tally.receivedCount)
            .receivedAmount(tally.received)
            .reversedCount(tally.reversedCount)
            .reversedAmount(tally.reversed)
            .refundedCount(tally.refundedCount)
            .refundedAmount(tally.refunded)
            .netAmount(tally.received.subtract(tally.refunded))
            .build();
    }

    /** Billing-money plan PR 8: a refund handed back, a line of money OUT of the cash closing. */
    private static com.example.hms.payload.dto.CashClosingDTO.Entry cashEntry(com.example.hms.model.InvoiceRefund r) {
        BillingInvoice invoice = r.getInvoice();
        return com.example.hms.payload.dto.CashClosingDTO.Entry.builder()
            .id(r.getId())
            .source(SOURCE_BILLING)
            .receivedAt(r.getPaidAt())
            .document(invoice != null ? invoice.getInvoiceNumber() : null)
            .patientName(invoice != null && invoice.getPatient() != null ? invoice.getPatient().getFullName() : null)
            .method(r.getMethod() != null ? r.getMethod().name() : null)
            // Refund outflows are totalled per operator too (Orange Money, Moov Money).
            .operator(r.getMobileMoneyOperator() != null ? r.getMobileMoneyOperator().name() : null)
            .reference(r.getReference())
            .amount(r.getAmount())
            .status(r.getStatus() != null ? r.getStatus().name() : null)
            .direction(DIRECTION_OUT)
            .build();
    }

    /** A confirmed (or desk-taken) invoice payment as a line of the cash closing. */
    private com.example.hms.payload.dto.CashClosingDTO.Entry cashEntry(PaymentTransaction p) {
        BillingInvoice invoice = p.getInvoice();
        return com.example.hms.payload.dto.CashClosingDTO.Entry.builder()
            .id(p.getId())
            .source(SOURCE_BILLING)
            .receivedAt(receivedAt(p))
            .document(invoice != null ? invoice.getInvoiceNumber() : null)
            .patientName(invoice != null && invoice.getPatient() != null ? invoice.getPatient().getFullName() : null)
            .method(p.getPaymentMethod() != null ? p.getPaymentMethod().name() : null)
            .operator(p.getMobileMoneyOperator() != null ? p.getMobileMoneyOperator().name() : null)
            .reference(p.getReferenceNumber())
            .amount(p.getAmount())
            .status(p.getStatus() != null ? p.getStatus().name() : null)
            .direction(DIRECTION_IN)
            .reversalPaidOut(p.getReversalRefundId() != null)
            .build();
    }

    /** A pharmacy payment as a line of the cash closing. */
    private static com.example.hms.payload.dto.CashClosingDTO.Entry cashEntry(
            com.example.hms.model.pharmacy.PharmacyPayment p) {
        return com.example.hms.payload.dto.CashClosingDTO.Entry.builder()
            .id(p.getId())
            .source(SOURCE_PHARMACY)
            .receivedAt(p.getCreatedAt())
            .document(p.getDispense() != null ? p.getDispense().getMedicationName() : null)
            .patientName(p.getPatient() != null ? p.getPatient().getFullName() : null)
            .method(p.getPaymentMethod() != null ? p.getPaymentMethod().name() : null)
            .operator(p.getMobileMoneyOperator() != null ? p.getMobileMoneyOperator().name() : null)
            .reference(p.getReferenceNumber())
            .amount(p.getAmount())
            .status(p.getStatus() != null ? p.getStatus().name() : null)
            .direction(DIRECTION_IN)
            .build();
    }

    /** The cashier's name as shown on the closing (a staff user: first and last name). */
    private String cashierName(UUID cashierId) {
        if (userRepository == null) {
            return null;
        }
        return userRepository.findById(cashierId)
            .map(u -> (nullToEmpty(u.getFirstName()) + " " + nullToEmpty(u.getLastName())).trim())
            .orElse(null);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    /** The closing's counts: what is still in the till per source and method, and what was reversed since. */
    private static final class CashTally {
        private final java.util.Map<String, com.example.hms.payload.dto.CashClosingDTO.MethodTotal> totals =
            new java.util.LinkedHashMap<>();
        private long receivedCount;
        private long reversedCount;
        private long refundedCount;
        private BigDecimal received = BigDecimal.ZERO;
        private BigDecimal reversed = BigDecimal.ZERO;
        private BigDecimal refunded = BigDecimal.ZERO;

        private static boolean stillCounted(String status) {
            return PaymentStatus.CONFIRMED.name().equals(status)
                || com.example.hms.enums.PharmacyPaymentStatus.POSTED.name().equals(status);
        }

        void add(com.example.hms.payload.dto.CashClosingDTO.Entry e) {
            BigDecimal amount = e.getAmount() != null ? e.getAmount() : BigDecimal.ZERO;
            boolean out = DIRECTION_OUT.equals(e.getDirection());
            if (out) {
                // A refund handed back: money out of the till, with its own total per method.
                refundedCount++;
                refunded = refunded.add(amount);
            } else if (!stillCounted(e.getStatus()) && !e.isReversalPaidOut()) {
                reversedCount++;
                reversed = reversed.add(amount);
                return;
            } else {
                receivedCount++;
                received = received.add(amount);
            }
            String direction = out ? DIRECTION_OUT : DIRECTION_IN;
            com.example.hms.payload.dto.CashClosingDTO.MethodTotal t = totals.computeIfAbsent(
                // Billing plan PR 9: Orange Money and Moov Money are counted apart, in and out (PR 8).
                e.getSource() + "|" + e.getMethod() + "|" + e.getOperator() + "|" + direction,
                k -> com.example.hms.payload.dto.CashClosingDTO.MethodTotal.builder()
                    .source(e.getSource()).method(e.getMethod()).operator(e.getOperator()).direction(direction)
                    .count(0).amount(BigDecimal.ZERO).build());
            t.setCount(t.getCount() + 1);
            t.setAmount(t.getAmount().add(amount));
        }
    }


    private static long asLong(Object value) {
        return value instanceof Number n ? n.longValue() : 0L;
    }

    private static BigDecimal asAmount(Object value) {
        if (value instanceof BigDecimal b) {
            return b;
        }
        return value instanceof Number n ? BigDecimal.valueOf(n.doubleValue()) : BigDecimal.ZERO;
    }

    @Override
    @Transactional
    public BillingInvoiceResponseDTO recordPayment(UUID invoiceId, UUID patientId, BigDecimal amount, Locale locale) {
        return invoiceMapper.toBillingInvoiceResponseDTO(applyPayment(invoiceId, patientId, amount));
    }

    @Override
    @Transactional
    public BillingInvoiceResponseDTO recordPatientPayment(UUID invoiceId, UUID patientId, UUID recordedBy,
            PatientPaymentRequestDTO payment, Locale locale) {
        // Parse the method first: an unknown one must refuse the payment
        // before the invoice total moves.
        PaymentMethod method = parsePaymentMethod(payment.getPaymentMethod(), "paymentMethod");
        // QA D1611: an insurer's share is claimed, never declared as paid.
        com.example.hms.service.payment.TillPaymentMethods.requireReceivedAtTill(method, "paymentMethod");
        // Billing plan PR 9: kept when given; the mobile apps send none yet ("not stated").
        com.example.hms.enums.MobileMoneyOperator operator = com.example.hms.service.payment.MobileMoneyOperators
            .keep(method, payment.getMobileMoneyOperator());
        requireWholeAmount(payment.getAmount());
        // QA D140: nothing verifies a patient's declaration (no payment
        // provider callback exists), so it settles nothing. It is recorded as
        // PENDING and the invoice moves only when a cashier confirms it.
        // QA D231: locked, and the open declarations count against the
        // balance, so a patient cannot stack PENDING payments above what is owed.
        BillingInvoice invoice = invoiceRepository.findLockedOfPatient(invoiceId, patientId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId));
        BigDecimal pending = paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoiceId, PaymentStatus.PENDING);
        BigDecimal declared = payment.getAmount().add(pending != null ? pending : BigDecimal.ZERO);
        requirePayable(invoice, patientId, payment.getAmount());
        // QA D421: refused in the patient's own figures (what they typed, what
        // is already declared, what is left), not as one sum they never typed.
        BigDecimal open = pending != null ? pending : BigDecimal.ZERO;
        if (open.signum() > 0) {
            BigDecimal balanceDue = com.example.hms.utility.InvoiceBalance.dueOf(invoice); // PR 7: the patient's share
            if (declared.compareTo(balanceDue) > 0) {
                throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.payment.exceedsWithPending", payment.getAmount(), open,
                    balanceDue.subtract(open).max(BigDecimal.ZERO));
            }
        }
        requirePayable(invoice, patientId, declared);
        rejectReusedReference(invoice, method, payment.getTransactionReference(), "transactionReference");
        savePaymentRow(invoice, payment.getAmount(), new Tender(method, payment.getTransactionReference(), operator),
            payment.getNotes(), recordedBy, PaymentStatus.PENDING, null, null);
        BillingInvoiceResponseDTO response = invoiceMapper.toBillingInvoiceResponseDTO(invoice);
        response.setPendingDeclaredAmount(open.add(payment.getAmount()));
        return com.example.hms.service.support.PatientSafeView.invoice(response);
    }

    /**
     * QA D345: a card, transfer or mobile-money reference names one provider
     * transaction; a second live row with it (any invoice of the hospital)
     * would count the same money twice. Cash has no provider reference.
     *
     * <p>QA D782 (decision): the check stays PER HOSPITAL on purpose. A
     * cross-hospital check would answer "already recorded" for a reference
     * held by another tenant, which tells a clerk of hospital B that a given
     * operator transaction id was paid at some other hospital (a disclosure
     * of another tenant's transactions, and a probe for them). A reference
     * reused across hospitals is reconciled against the operator's statement
     * by each hospital, not refused here.
     */
    private void rejectReusedReference(BillingInvoice invoice, PaymentMethod method, String reference, String field) {
        if (method == PaymentMethod.CASH || invoice.getHospital() == null) {
            return;
        }
        // QA D1129: the pharmacy payments and walk-in sales are read too.
        referenceRegistry.requireUnused(invoice.getHospital().getId(), reference, field);
    }

    /**
     * How the money came in: the method, the operator's or terminal's reference, and (billing plan
     * PR 9) the Mobile Money operator, null for any other method.
     */
    private record Tender(PaymentMethod method, String reference, com.example.hms.enums.MobileMoneyOperator operator) {
    }

    /** The ledger row a cashier reconciles against: one per recorded payment, patient or staff. */
    @SuppressWarnings("java:S107") // the row's own fields; a parameter object would only rename them
    private PaymentTransaction savePaymentRow(BillingInvoice invoice, BigDecimal amount, Tender tender,
            String notes, UUID recordedBy, PaymentStatus status, UUID clientRequestId,
            com.example.hms.enums.CashTill till) {
        boolean confirmed = status == PaymentStatus.CONFIRMED;
        // Billing plan PR 10: money received now lands in the cashier's session of this till (a declaration waits).
        UUID cashSessionId = confirmed ? stampCashSession(till, invoice, recordedBy) : null;
        PaymentTransaction row = PaymentTransaction.builder()
            .invoice(invoice)
            .amount(amount)
            .paymentDate(LocalDate.now(java.time.ZoneId.systemDefault()))
            .paymentMethod(tender.method())
            .referenceNumber(blankToNull(tender.reference()))
            .mobileMoneyOperator(tender.operator())
            .notes(blankToNull(notes))
            .recordedBy(recordedBy)
            .status(status)
            .confirmedBy(confirmed ? recordedBy : null)
            .confirmedAt(confirmed ? java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()) : null)
            // QA D228: the total as it stands when the money is received.
            .invoiceTotalAtReceipt(confirmed ? invoice.getTotalAmount() : null)
            // Billing plan PR 11 (V310): the key is unique per hospital, so the row names its hospital.
            .hospitalId(invoice.getHospital() != null ? invoice.getHospital().getId() : null)
            .clientRequestId(clientRequestId)
            .cashSessionId(cashSessionId)
            .build();
        if (clientRequestId == null) {
            PaymentTransaction saved = paymentTransactionRepository.save(row);
            return java.util.Objects.requireNonNullElse(saved, row);
        }
        try {
            // Flushed now: a key already taken by another payment of this hospital is refused here, not at commit.
            PaymentTransaction saved = paymentTransactionRepository.saveAndFlush(row);
            return java.util.Objects.requireNonNullElse(saved, row);
        } catch (org.springframework.dao.DataIntegrityViolationException refused) {
            // Only the V310 index means "key taken" (a submit with this key on another invoice raced this one).
            if (String.valueOf(refused.getMostSpecificCause().getMessage()).contains("uk_pt_hospital_client_request")) {
                throw new com.example.hms.exception.ConflictException(
                    com.example.hms.utility.MessageUtil.resolve(MSG_CLIENT_REQUEST_REUSED));
            }
            throw refused;
        }
    }

    /**
     * Billing plan PR 11 (QA D2430): the payment a staff request key already recorded, when it is the same
     * payment (same invoice, amount and method), so a retry after a lost answer records nothing again. The
     * same key on another invoice, or for another amount or method, is refused, never answered with the
     * payment it first named. Called with the invoice row locked, so a second submit waits for the first.
     */
    private PaymentTransaction replayedStaffPayment(BillingInvoice invoice, UUID clientRequestId,
            BigDecimal amount, PaymentMethod method) {
        if (clientRequestId == null || invoice.getHospital() == null) {
            return null;
        }
        PaymentTransaction prior = paymentTransactionRepository
            .findByHospitalIdAndClientRequestId(invoice.getHospital().getId(), clientRequestId).orElse(null);
        if (prior == null) {
            return null;
        }
        boolean same = prior.getInvoice() != null && invoice.getId().equals(prior.getInvoice().getId())
            && amount != null && prior.getAmount() != null && amount.compareTo(prior.getAmount()) == 0
            && prior.getPaymentMethod() == method;
        if (!same) {
            throw new com.example.hms.exception.ConflictException(
                com.example.hms.utility.MessageUtil.resolve(MSG_CLIENT_REQUEST_REUSED));
        }
        return prior;
    }

    @Override
    @Transactional(readOnly = true)
    public java.util.Optional<PaymentTransaction> findPaymentByClientRequest(UUID hospitalId, UUID clientRequestId) {
        if (hospitalId == null || clientRequestId == null) {
            return java.util.Optional.empty();
        }
        return paymentTransactionRepository.findByHospitalIdAndClientRequestId(hospitalId, clientRequestId);
    }

    /**
     * QA D184: the franc CFA has no minor unit, so a payment is a whole
     * number of francs. 0.50 is refused rather than stored.
     */
    private static void requireWholeAmount(BigDecimal amount) {
        if (amount != null && amount.stripTrailingZeros().scale() > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.payment.wholeAmountOnly");
        }
    }

    /**
     * QA D1293 (round 27): a payment needs a method, as a till requires one.
     * A missing or blank method is refused with the field named (the staff
     * path used to record it as OTHER, counted in the till as "not stated"),
     * and so is an unknown one.
     */
    private static PaymentMethod parsePaymentMethod(String raw, String field) {
        if (raw == null || raw.isBlank()) {
            throw new FieldBusinessException(field, MSG_PAYMENT_METHOD_REQUIRED);
        }
        for (PaymentMethod candidate : PaymentMethod.values()) {
            if (candidate.name().equalsIgnoreCase(raw.trim())) {
                return candidate;
            }
        }
        throw new FieldBusinessException(field, "billing.payment.methodUnsupported");
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    /** Validate the invoice is this patient's and payable, then add the amount and settle the status. */
    private BillingInvoice applyPayment(UUID invoiceId, UUID patientId, BigDecimal amount) {
        // Locked: two payments on one invoice must not both add to a stale amount paid.
        BillingInvoice invoice = invoiceRepository.findLockedOfPatient(invoiceId, patientId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId));
        return settle(requirePayable(invoice, patientId, amount), amount);
    }

    /** {@code invoice} checked to be this patient's, issued, open, and owing at least {@code amount}. */
    private static BillingInvoice requirePayable(BillingInvoice invoice, UUID patientId, BigDecimal amount) {
        UUID invoiceId = invoice.getId();
        // ── Ownership check: ensure invoice belongs to this patient ──
        if (!invoice.getPatient().getId().equals(patientId)) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId);
        }

        // ── Validate the invoice is payable ──
        if (invoice.getStatus() == InvoiceStatus.PAID) {
            throw new BusinessException("billing.invoice.alreadyPaid");
        }
        if (invoice.getStatus() == InvoiceStatus.CANCELLED) {
            throw new BusinessException("billing.invoice.paymentOnCancelled");
        }
        if (invoice.getStatus() == InvoiceStatus.DRAFT) {
            throw new BusinessException("billing.invoice.notIssued");
        }

        // Billing-money plan PR 8: what is held is what came in less what was refunded.
        // PR 7: a payment is capped at the patient's share; the payers' share is claimed from them, never paid here.
        BigDecimal balanceDue = com.example.hms.utility.InvoiceBalance.dueOf(invoice);

        if (amount.compareTo(balanceDue) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.payment.exceedsBalance", amount, balanceDue);
        }
        return invoice;
    }

    /** QA D1466: nothing is left to take: the copay just credited covers the visit. The credit stands. */
    static final class CopayCoversVisitException extends FieldBusinessException {
        private static final long serialVersionUID = 1L;

        CopayCoversVisitException() {
            super(FIELD_AMOUNT, "billing.payment.copayCoversVisit");
        }
    }

    /** Add a confirmed amount and settle the status. */
    private BillingInvoice settle(BillingInvoice invoice, BigDecimal amount) {
        BigDecimal currentPaid = invoice.getAmountPaid() != null ? invoice.getAmountPaid() : BigDecimal.ZERO;
        BigDecimal newAmountPaid = currentPaid.add(amount);
        invoice.setAmountPaid(newAmountPaid);

        // Billing-money plan PR 8: settled by what the hospital holds (received less refunded).
        // PR 7: against the patient's share.
        invoice.setStatus(com.example.hms.utility.InvoiceBalance.settledStatusOf(invoice));

        return invoiceRepository.save(invoice);
    }

    /**
     * QA D1466 (review): the copay credited first may leave nothing owed. The refusal must not undo
     * that credit, or every retry would fold it again and be refused again with the visit still open.
     */
    @Override
    @Transactional(noRollbackFor = CopayCoversVisitException.class)
    public BillingInvoiceResponseDTO recordStaffPayment(UUID invoiceId,
            com.example.hms.payload.dto.StaffPaymentRequestDTO payment, UUID recordedBy, Locale locale) {
        // ── Tenant isolation: staff record payments on their own hospital's invoices only ──
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        BillingInvoice invoice = invoiceRepository.findLockedForStaff(invoiceId, activeHospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId));
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId);
        }
        // QA D1293: no method, no payment (it used to be recorded as OTHER).
        PaymentMethod method = parsePaymentMethod(payment.getMethod(), "method");
        // Billing plan PR 11 (QA D2430): the same payment sent again (a lost answer, a double submit of one dialog)
        // answers with the invoice as it stands, before any rule that the first payment itself changed.
        if (replayedStaffPayment(invoice, payment.getClientRequestId(), payment.getAmount(), method) != null) {
            return invoiceMapper.toBillingInvoiceResponseDTO(invoice);
        }
        // QA D1611: an insurer's share is claimed, never counted as received at the till.
        com.example.hms.service.payment.TillPaymentMethods.requireReceivedAtTill(method, "method");
        requireWholeAmount(payment.getAmount());
        // QA D2704: the same handover pressed in a second tab is asked about, never recorded twice in silence.
        requireNoRecentDuplicate(invoice, payment, method);
        if (REFERENCE_REQUIRED.contains(method)
                && (payment.getReference() == null || payment.getReference().isBlank())) {
            throw new FieldBusinessException("reference", MSG_REFERENCE_REQUIRED);
        }
        rejectReusedReference(invoice, method, payment.getReference(), "reference");
        // Billing plan PR 9: Orange Money and Moov Money are totalled apart at the close.
        com.example.hms.enums.MobileMoneyOperator operator = com.example.hms.service.payment.MobileMoneyOperators
            .require(method, payment.getMobileMoneyOperator(), "mobileMoneyOperator");
        // QA D272: the copay already taken at check-in counts before the clerk's payment.
        boolean wasOpen = invoice.getStatus() != InvoiceStatus.PAID;
        creditCheckInCopays(invoice);
        if (wasOpen && invoice.getStatus() == InvoiceStatus.PAID) {
            throw new CopayCoversVisitException();
        }
        requireRoomBesidePendingDeclarations(invoice, payment.getAmount());
        BillingInvoice saved = applyPayment(invoiceId, invoice.getPatient().getId(), payment.getAmount());
        PaymentTransaction row = savePaymentRow(saved, payment.getAmount(),
            new Tender(method, payment.getReference(), operator), payment.getNotes(), recordedBy,
            PaymentStatus.CONFIRMED, payment.getClientRequestId(), com.example.hms.enums.CashTill.BILLING);
        auditPaymentAfterCommit(AuditEventType.PAYMENT_POSTED, recordedBy, saved, row.getId(), "Payment recorded");
        return invoiceMapper.toBillingInvoiceResponseDTO(saved);
    }

    /** QA D2704: how long a second payment of the same amount, method and reference is taken for a duplicate. */
    static final java.time.Duration DUPLICATE_WINDOW = java.time.Duration.ofMinutes(10);

    /**
     * QA D2704: two tabs (or two dialogs) on one invoice each carry their own idempotency key, so the same handover
     * pressed in both was recorded twice. A confirmed payment of the same amount and method, with the same reference
     * (or none), recorded on this invoice in the last {@link #DUPLICATE_WINDOW}, is refused on
     * {@code confirmDuplicate} unless the request confirms it. Called with the invoice row locked, so two submits at
     * once meet here one after the other. A mobile-money reference is already unique (QA D1129).
     */
    private void requireNoRecentDuplicate(BillingInvoice invoice,
            com.example.hms.payload.dto.StaffPaymentRequestDTO payment, PaymentMethod method) {
        if (Boolean.TRUE.equals(payment.getConfirmDuplicate()) || payment.getAmount() == null) {
            return;
        }
        java.time.LocalDateTime since = java.time.LocalDateTime.now(java.time.ZoneId.systemDefault())
            .minus(DUPLICATE_WINDOW);
        List<PaymentTransaction> same = paymentTransactionRepository.findRecentSamePayments(invoice.getId(),
            payment.getAmount(), method, since);
        if (same == null || same.isEmpty()) {
            return;
        }
        String reference = normalisedReference(payment.getReference());
        boolean duplicate = same.stream()
            .anyMatch(p -> java.util.Objects.equals(normalisedReference(p.getReferenceNumber()), reference));
        if (duplicate) {
            throw new FieldBusinessException("confirmDuplicate", "billing.payment.possibleDuplicate",
                com.example.hms.service.billing.InvoiceRefundService.francs(payment.getAmount()));
        }
    }

    private static String normalisedReference(String reference) {
        if (reference == null || reference.isBlank()) {
            return null;
        }
        return reference.replaceAll("\\s+", "").toUpperCase(java.util.Locale.ROOT);
    }

    /**
     * QA D724: a cashier's payment settled the invoice in full while the
     * patient's declaration was still PENDING, which then could never be
     * confirmed (nothing left to pay) and stayed orphaned. The open
     * declarations count against the balance here too: the cashier confirms
     * or rejects them first, or takes only what is left beside them.
     * Called with the invoice row locked.
     */
    private void requireRoomBesidePendingDeclarations(BillingInvoice invoice, BigDecimal amount) {
        BigDecimal pending = paymentTransactionRepository.sumAmountByInvoiceAndStatus(invoice.getId(),
            PaymentStatus.PENDING);
        if (pending == null || pending.signum() <= 0 || amount == null) {
            return;
        }
        BigDecimal balanceDue = com.example.hms.utility.InvoiceBalance.dueOf(invoice); // PR 7: the patient's share
        if (amount.add(pending).compareTo(balanceDue) > 0) {
            throw new com.example.hms.exception.FieldBusinessException(FIELD_AMOUNT, "billing.payment.staffExceedsWithPending", amount, pending,
                balanceDue.subtract(pending).max(BigDecimal.ZERO));
        }
    }

    /** The invoice in the caller's hospital, or 404 (never 403) for one elsewhere. */
    private BillingInvoice loadInScope(UUID invoiceId) {
        return requireInScope(invoiceRepository.findById(invoiceId)
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId)));
    }

    /**
     * The visit, then the invoice, then whether it still bills that visit: the order a checkout locks them in.
     * {@code movedTo}: the code of the visit an edit gives it, locked with the one it leaves, in one order (two edits
     * that swap the visits of two invoices never wait on each other); an unknown one is refused later.
     */
    private java.util.Optional<BillingInvoice> lockedAfterItsVisit(UUID invoiceId, UUID hospitalId, String movedTo) {
        if (episodeFee == null) {
            return invoiceRepository.findLockedForStaff(invoiceId, hospitalId);
        }
        UUID destination = movedTo == null || movedTo.isBlank() ? null
            : encounterRepository.findIdByCode(movedTo.trim(), hospitalId).orElse(null);
        java.util.Optional<UUID> visit = episodeFee.lockVisitOf(invoiceId, hospitalId, destination);
        java.util.Optional<BillingInvoice> invoice = invoiceRepository.findLockedForStaff(invoiceId, hospitalId);
        invoice.ifPresent(locked -> episodeFee.requireSameVisit(visit, locked));
        return invoice;
    }

    /** Review of #1775: an edit that cancels it or names its visit locks the visit first; any other, the invoice alone. */
    private java.util.Optional<BillingInvoice> lockedAfterItsVisit(UUID invoiceId, UUID hospitalId,
                                                                  BillingInvoiceRequestDTO edit) {
        return edit.getStatus() == InvoiceStatus.CANCELLED || edit.getEncounterReference() != null
            ? lockedAfterItsVisit(invoiceId, hospitalId, edit.getEncounterReference())
            : invoiceRepository.findLockedForStaff(invoiceId, hospitalId);
    }

    /** As {@link #loadInScope} but with the invoice row locked: every payment transition goes through here. */
    private BillingInvoice loadInScopeForUpdate(UUID invoiceId) {
        return requireInScope(invoiceRepository.findLockedForStaff(invoiceId, roleValidator.requireActiveHospitalId())
            .orElseThrow(() -> new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId)));
    }

    private BillingInvoice requireInScope(BillingInvoice invoice) {
        UUID invoiceId = invoice.getId();
        UUID activeHospitalId = roleValidator.requireActiveHospitalId();
        if (activeHospitalId != null && invoice.getHospital() != null
                && !activeHospitalId.equals(invoice.getHospital().getId())) {
            throw new ResourceNotFoundException(BILLING_INVOICE_NOT_FOUND, invoiceId);
        }
        return invoice;
    }

    private PaymentTransaction loadPaymentRow(BillingInvoice invoice, UUID paymentId) {
        return paymentTransactionRepository.findByIdAndInvoice_Id(paymentId, invoice.getId())
            .orElseThrow(() -> new ResourceNotFoundException("billing.payment.notFound"));
    }

    @Override
    @Transactional(readOnly = true)
    public List<PaymentTransactionResponseDTO> listPayments(UUID invoiceId) {
        BillingInvoice invoice = loadInScope(invoiceId);
        return paymentTransactionRepository.findByInvoice_IdOrderByCreatedAtAsc(invoice.getId()).stream()
            .map(PaymentTransactionResponseDTO::from)
            .toList();
    }

    @Override
    @Transactional
    public BillingInvoiceResponseDTO confirmPayment(UUID invoiceId, UUID paymentId, UUID staffId, Locale locale) {
        BillingInvoice invoice = loadInScopeForUpdate(invoiceId);
        PaymentTransaction row = loadPaymentRow(invoice, paymentId);
        if (row.getStatus() != PaymentStatus.PENDING) {
            throw new BusinessException("billing.payment.notPending");
        }
        // The balance may have moved since the patient declared it: the same
        // checks as a cashier's payment apply now.
        requirePayable(invoice, invoice.getPatient().getId(), row.getAmount());
        // Billing plan PR 10: a declaration confirmed lands in the confirming cashier's session, today.
        UUID cashSessionId = stampCashSession(com.example.hms.enums.CashTill.BILLING, invoice, staffId);
        claimTransition(row, invoice, PaymentStatus.PENDING, PaymentStatus.CONFIRMED, "billing.payment.notPending");
        BillingInvoice saved = settle(invoice, row.getAmount());
        row.setStatus(PaymentStatus.CONFIRMED);
        row.setConfirmedBy(staffId);
        row.setConfirmedAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
        row.setInvoiceTotalAtReceipt(invoice.getTotalAmount()); // QA D228
        row.setCashSessionId(cashSessionId);
        paymentTransactionRepository.save(row);
        auditPaymentAfterCommit(AuditEventType.PAYMENT_POSTED, staffId, saved, row.getId(), "Pending payment confirmed");
        // QA D1466: the copay that waited for this declaration counts now.
        creditCopaysAfterDeclarationSettled(saved);
        return invoiceMapper.toBillingInvoiceResponseDTO(saved);
    }

    @Override
    @Transactional
    public BillingInvoiceResponseDTO rejectPayment(UUID invoiceId, UUID paymentId, String reason, UUID staffId,
            Locale locale) {
        BillingInvoice invoice = loadInScopeForUpdate(invoiceId);
        PaymentTransaction row = loadPaymentRow(invoice, paymentId);
        if (row.getStatus() != PaymentStatus.PENDING) {
            throw new BusinessException("billing.payment.notPending");
        }
        String why = requireReason(reason);
        claimTransition(row, invoice, PaymentStatus.PENDING, PaymentStatus.REJECTED, "billing.payment.notPending");
        row.setStatus(PaymentStatus.REJECTED);
        row.setReversedBy(staffId);
        row.setReversedAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()));
        row.setReversalReason(why);
        paymentTransactionRepository.save(row);
        auditPaymentAfterCommit(AuditEventType.PAYMENT_REJECTED, staffId, invoice, row.getId(), "Pending payment rejected");
        // QA D1466: the copay that waited for this declaration counts now.
        creditCopaysAfterDeclarationSettled(invoice);
        return invoiceMapper.toBillingInvoiceResponseDTO(invoice);
    }

    /**
     * QA D142, D2702: a confirmed payment entered in error is reversed by billing staff with a reason, but never by
     * one person alone: this only asks for the reversal. It is a refund of that payment (billing-money plan PR 8,
     * owner decision D-3): another hospital admin or accountant approves it, and it reverses the payment only when the
     * cashier hands the money back, as money out of that cashier's till. Until then the payment stays CONFIRMED and
     * the till still expects its money.
     */
    @Override
    @Transactional
    public BillingInvoiceResponseDTO reversePayment(UUID invoiceId, UUID paymentId, String reason, UUID staffId,
            Locale locale) {
        java.util.Objects.requireNonNull(refundService).requestReversal(invoiceId, paymentId, reason);
        return invoiceMapper.toBillingInvoiceResponseDTO(loadInScope(invoiceId));
    }

    /** QA D2702: a reversal goes through the refund approval. Setter-injected like the other late additions. */
    private com.example.hms.service.billing.InvoiceRefundService refundService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setInvoiceRefundService(com.example.hms.service.billing.InvoiceRefundService service) {
        this.refundService = service;
    }

    /**
     * The status check above is a read; this conditional UPDATE is the
     * guarantee. A concurrent or repeated transition on the same row updates
     * nothing and is refused, so its amount is never counted twice.
     */
    private void claimTransition(PaymentTransaction row, BillingInvoice invoice, PaymentStatus from,
            PaymentStatus to, String refusalKey) {
        if (paymentTransactionRepository.transitionStatus(row.getId(), invoice.getId(), from, to) != 1) {
            throw new BusinessException(refusalKey);
        }
    }

    private static String requireReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new com.example.hms.exception.FieldBusinessException("reason", "billing.payment.reasonRequired");
        }
        String trimmed = reason.trim();
        return trimmed.length() > 500 ? trimmed.substring(0, 500) : trimmed;
    }

    /** Ids only in the audit row: no names, no amounts tied to a person (no PHI). */
    private void auditPaymentAfterCommit(AuditEventType type, UUID actorId, BillingInvoice invoice, UUID paymentId,
            String what) {
        if (auditEventLogService == null) {
            return;
        }
        String invoiceIdText = String.valueOf(invoice.getId());
        // QA D2924 (r66): the invoice's hospital anchors the row for the hospital admin's audit log.
        UUID auditHospitalId = invoice.getHospital() != null ? invoice.getHospital().getId() : null;
        com.example.hms.utility.TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(com.example.hms.payload.dto.AuditEventRequestDTO.builder()
                    .eventType(type)
                    .status(com.example.hms.enums.AuditStatus.SUCCESS)
                    .userId(actorId)
                    .hospitalId(auditHospitalId)
                    .eventDescription(what + ": payment " + paymentId + " on invoice " + invoiceIdText)
                    .entityType(AUDIT_ENTITY_INVOICE)
                    .resourceId(invoiceIdText)
                    .build());
            } catch (RuntimeException ex) {
                LOG.warn("Payment audit not written for invoice {}: {}", invoiceIdText, ex.getClass().getSimpleName());
            }
        });
    }

    @Override
    @Transactional
    public void recordCheckInCopay(Encounter encounter, BigDecimal amount, UUID recordedBy) {
        doRecordCheckInCopay(encounter, amount, new Tender(PaymentMethod.CASH, null, null), recordedBy, null);
    }

    @Override
    @Transactional
    public PaymentTransaction recordCheckInCopay(Encounter encounter, BigDecimal amount, PaymentMethod method,
                                                 String reference, com.example.hms.enums.MobileMoneyOperator operator,
                                                 UUID recordedBy, UUID clientRequestId) {
        return doRecordCheckInCopay(encounter, amount, new Tender(method, reference, operator), recordedBy,
            clientRequestId);
    }

    /**
     * QA D2523: the one line of a check-in copay, « Participation du patient : consultation » and the
     * clinician seen, kept as a code (shown in each reader's language; the description holds the
     * French copy). Owned by the visit's assignment, as the visit's own lines are.
     */
    static InvoiceItem copayLine(Encounter encounter, BigDecimal amount) {
        String clinician = encounter.getStaff() != null ? encounter.getStaff().getFullName() : null;
        com.example.hms.service.billing.BillingText text = clinician == null || clinician.isBlank()
            ? com.example.hms.service.billing.BillingText.of(COPAY_LINE_CODE)
            : com.example.hms.service.billing.BillingText.of(COPAY_LINE_WITH_CLINICIAN_CODE,
                com.example.hms.service.billing.BillingText.value(clinician.strip()));
        String french = text.french();
        return InvoiceItem.builder()
            .itemDescription(french.length() > 255 ? french.substring(0, 255) : french)
            .textCode(text.code())
            .textArgs(text.argsJson())
            .quantity(1)
            .itemCategory(com.example.hms.enums.ItemCategory.SERVICE)
            .unitPrice(amount)
            .totalPrice(amount)
            .assignment(encounter.getAssignment())
            .priceSource(com.example.hms.enums.InvoiceLinePriceSource.MANUAL)
            .build();
    }

    static final String COPAY_LINE_CODE = "billing.copay.line";
    static final String COPAY_LINE_WITH_CLINICIAN_CODE = "billing.copay.lineWithClinician";

    /** Both entry points share this body (Sonar S6809: no self-call through a transactional method). */
    private PaymentTransaction doRecordCheckInCopay(Encounter encounter, BigDecimal amount, Tender tender,
                                                    UUID recordedBy, UUID clientRequestId) {
        PaymentMethod method = tender.method();
        String reference = tender.reference();
        com.example.hms.enums.MobileMoneyOperator operator = tender.operator();
        if (amount == null || amount.signum() <= 0) {
            return null;
        }
        // Billing-money plan PR 8 review: a support session never takes money as the user it impersonates. The
        // check-in itself is not money (its path stays open); the copay inside it is.
        com.example.hms.security.context.ImpersonationLimits.refuseMoneyWrite(() -> auditEventLogService,
            "check-in copay");
        // QA D975: every copay used to be recorded as cash with no reference.
        // QA D1293: and a copay with no method is refused, never guessed as cash.
        if (method == null) {
            throw new FieldBusinessException("copayMethod", MSG_PAYMENT_METHOD_REQUIRED);
        }
        PaymentMethod copayMethod = method;
        // QA D1611: a copay is money taken at the desk, not an insurer's share.
        com.example.hms.service.payment.TillPaymentMethods.requireReceivedAtTill(copayMethod, "copayMethod");
        // Billing plan PR 9: Orange Money and Moov Money are totalled apart at the close.
        com.example.hms.enums.MobileMoneyOperator copayOperator = com.example.hms.service.payment.MobileMoneyOperators
            .require(copayMethod, operator, "copayMobileMoneyOperator");
        String copayReference = reference == null || reference.isBlank() ? null : reference.trim();
        if (REFERENCE_REQUIRED.contains(copayMethod) && copayReference == null) {
            throw new FieldBusinessException("copayReference", MSG_REFERENCE_REQUIRED);
        }
        requireWholeAmount(amount);
        // QA D936 (class): two check-ins of one appointment are serialised by the
        // appointment lock in ReceptionServiceImpl.checkInPatient (each makes a new
        // encounter). This check is the second line: a copay recorded again on the
        // same encounter (a retried call) is not billed twice.
        if (encounter.getId() != null && invoiceRepository
                .findByEncounter_IdAndStatusNot(encounter.getId(), InvoiceStatus.DRAFT).stream()
                .anyMatch(existing -> existing.isCheckInCopay()
                    && (existing.getStatus() != InvoiceStatus.CANCELLED || existing.getCreditedToInvoice() != null))) {
            LOG.info("Check-in copay already recorded for encounter {}; not billed again", encounter.getId());
            // No new payment row, so no receipt: the caller reads null as "nothing was recorded now".
            return null;
        }
        Hospital hospital = encounter.getHospital();
        LocalDate today = LocalDate.now(java.time.ZoneId.systemDefault());
        BillingInvoice invoice = BillingInvoice.builder()
            .patient(encounter.getPatient())
            .hospital(hospital)
            .encounter(encounter)
            .invoiceNumber(allocateNumber(hospital))
            .invoiceDate(today)
            .dueDate(today)
            .totalAmount(amount)
            .amountPaid(BigDecimal.ZERO)
            .status(InvoiceStatus.SENT)
            .checkInCopay(true)
            .createdBy(recordedBy) // QA D428
            .build();
        // QA D2523 (r65): the copay invoice says what the money is for. It had no line
        // (« Aucune ligne pour le moment »), and its receipt could not name the service.
        invoice.addItem(copayLine(encounter, amount));
        // addItem drafts an unpaid priced invoice and rescales its total; this one is issued, at the amount taken.
        invoice.setTotalAmount(amount);
        invoice.setStatus(InvoiceStatus.SENT);
        BillingInvoice saved = invoiceRepository.saveAndFlush(invoice);
        // One operator transaction pays once: the same rule as the desk payment.
        rejectReusedReference(saved, copayMethod, copayReference, "copayReference");
        BillingInvoice settled = settle(saved, amount);
        PaymentTransaction row = savePaymentRow(settled, amount, new Tender(copayMethod, copayReference, copayOperator),
            null, recordedBy, PaymentStatus.CONFIRMED, clientRequestId, com.example.hms.enums.CashTill.RECEPTION);
        auditPaymentAfterCommit(AuditEventType.PAYMENT_POSTED, recordedBy, settled, row.getId(), "Check-in copay recorded");
        return row;
    }
}
