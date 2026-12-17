package com.example.hms.service.maternity;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.InfantSex;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.labor.DeliveryNewborn;
import com.example.hms.model.labor.DeliveryRecord;
import com.example.hms.payload.dto.AdminSignupRequest;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.payload.dto.clinical.labor.DeliveryNewbornDTO;
import com.example.hms.payload.dto.clinical.labor.NewbornContactRequestDTO;
import com.example.hms.payload.dto.clinical.labor.PendingNewbornRegistrationDTO;
import com.example.hms.payload.dto.clinical.labor.RegisteredNewbornDTO;
import com.example.hms.repository.DeliveryNewbornRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.PatientAccountRegistrationService;
import com.example.hms.service.i18n.NotificationLocales;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * QA D1592: a recorded live birth registers each baby as its own patient.
 *
 * <p>One patient per live-born baby ({@code numberOfInfants}; twins are two),
 * at the delivering hospital, through the normal registration path
 * ({@link PatientAccountRegistrationService#registerNewborn}: account, record,
 * hospital registration and MRN). The baby's date of birth is the delivery's;
 * its sex is the recorded one for the first baby (the record carries the
 * primary infant's sex only), otherwise left unknown. The name is provisional
 * ("Bébé" + the mother's surname, numbered for a multiple birth) until the
 * desk edits it. The mother is linked as parent: the delivery link
 * ({@link DeliveryNewborn}), the baby's emergency contact, and a portal proxy
 * grant so the mother's portal shows the baby.
 *
 * <p>Idempotent: babies already registered for the delivery are never
 * registered again. A stillborn baby is never registered (QA D1714: it creates
 * a fetal-death event instead), so mixed twins register the live one. A count that falls below
 * the babies already registered (or a delivery no longer a live birth) never
 * deletes a patient: the extra rows are flagged for review.
 *
 * <p>Tenancy: the baby is registered at the delivering hospital only. The
 * mother's registrations or sharing elsewhere are not copied to the baby.
 *
 * <p>Two ways in, one writer ({@link #registerMissing}): as the birth is recorded ({@link #registerLiveBorn}),
 * with the mother's contact details, and at the desk ({@link #registerAtTheDesk}), with the contact the family
 * gives. The first leaves the babies of a mother of another organisation to the second, which takes nothing of
 * hers but the surname of the provisional name. Both hold the delivery's lock, so each baby is registered once.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class NewbornRegistrationService {

    static final String PROXY_PERMISSIONS = "ALL";
    static final String REVIEW_COUNT_LOWERED = "LIVE_BIRTH_COUNT_LOWERED";
    static final String REVIEW_NOT_LIVE_BIRTH = "NO_LONGER_LIVE_BIRTH";
    private static final String ENTITY_PATIENT = "PATIENT";

    private final DeliveryNewbornRepository deliveryNewbornRepository;
    private final com.example.hms.repository.DeliveryRecordRepository deliveryRecordRepository;
    private final PatientAccountRegistrationService patientAccountRegistrationService;
    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientProxyRepository patientProxyRepository;
    private final MessageSource messageSource;
    private final AuditEventLogService auditEventLogService;
    /** QA D1592: reception is told when a baby could not be registered. */
    private final com.example.hms.service.InBasketService inBasketService;
    private final com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;

    /** The in-basket reference type of a delivery whose babies wait for registration. */
    static final String PENDING_REFERENCE_TYPE = "NEWBORN_REGISTRATION";
    static final String PENDING_TITLE_KEY = "newborn.registration.pending.title";
    static final String PENDING_BODY_KEY = "newborn.registration.pending.body";
    /**
     * Who registers a patient at the delivering hospital: reception. Not the
     * hospital administrator: the dispute review is the one in-basket item
     * an administrator reads (E9 #67, InBasketRecipientGuardTest).
     */
    static final java.util.Set<String> PENDING_ROLE_CODES = java.util.Set.of(
        com.example.hms.config.SecurityConstants.ROLE_RECEPTIONIST);

    /**
     * Register the live-born babies of a saved delivery that are not yet
     * registered, and flag any registered baby the record no longer counts.
     *
     * @return every baby registered for this delivery, in birth order
     */
    @Transactional(propagation = org.springframework.transaction.annotation.Propagation.REQUIRES_NEW)
    public List<DeliveryNewbornDTO> registerLiveBorn(DeliveryRecord recorded, UUID recorderUserId) {
        // Its own transaction, after the delivery committed: the committed row.
        DeliveryRecord delivery = recorded.getId() == null ? recorded
            : deliveryRecordRepository.lockById(recorded.getId()).orElse(recorded);
        return registerMissing(delivery, null, recorderUserId);
    }

    /**
     * Reception registers the babies of a delivery of its hospital that have no patient record yet, with the contact
     * the family gives: each becomes a patient of the delivering hospital (its organisation is the baby's home),
     * linked to the delivery. Nothing of the mother's contacts, address, insurance or identifiers is copied. Sent
     * again, or while another attempt runs, it registers no one twice and answers with the babies registered.
     */
    @Transactional
    public List<RegisteredNewbornDTO> registerAtTheDesk(UUID deliveryRecordId, UUID hospitalId,
                                                        NewbornContactRequestDTO contact, UUID actorUserId) {
        DeliveryRecord delivery = (hospitalId == null ? java.util.Optional.<DeliveryRecord>empty()
            : deliveryRecordRepository.lockByIdAtHospital(deliveryRecordId, hospitalId))
            .orElseThrow(() -> new com.example.hms.exception.ResourceNotFoundException(
                "newborn.registration.deliveryNotFound"));
        // The babies of the birth as it now stands: a baby a correction no longer counts as live keeps its record and
        // its link, flagged for clinical review, but is not answered as registered from this birth.
        java.util.Set<Integer> live = java.util.Arrays.stream(delivery.liveOrders()).boxed()
            .collect(java.util.stream.Collectors.toSet());
        return registerMissing(delivery, contact, actorUserId).stream()
            .filter(baby -> live.contains(baby.getBirthOrder()))
            .map(baby -> new RegisteredNewbornDTO(baby.getPatientId(), baby.getDisplayName(), baby.getMrn(),
                baby.getBirthOrder()))
            .toList();
    }

    /**
     * The births of this hospital whose babies wait for reception, oldest first: every one of them. A birth leaves
     * the list once its live-born babies are registered ({@link #registerMissing} clears its mark), so the list
     * holds only the births still waiting. No hospital, none.
     */
    @Transactional(readOnly = true)
    public List<PendingNewbornRegistrationDTO> pendingAt(UUID hospitalId) {
        if (hospitalId == null) {
            return List.of();
        }
        List<DeliveryRecord> deliveries = deliveryRecordRepository
            .findByHospital_IdAndNewbornRegistrationPendingTrueOrderByBirthDateTimeAscIdAsc(hospitalId);
        if (deliveries.isEmpty()) {
            return List.of();
        }
        Map<UUID, java.util.Set<Integer>> registered = new java.util.HashMap<>();
        deliveryNewbornRepository.findByDeliveryRecord_IdIn(deliveries.stream().map(DeliveryRecord::getId).toList())
            .forEach(row -> registered.computeIfAbsent(row.getDeliveryRecord().getId(),
                id -> new java.util.HashSet<>()).add(row.getBirthOrder()));
        return deliveries.stream()
            .map(delivery -> PendingNewbornRegistrationDTO.builder()
                .deliveryRecordId(delivery.getId())
                .motherPatientId(delivery.getPatient().getId())
                .motherName(delivery.getPatient().getFullName())
                .birthDateTime(delivery.getBirthDateTime())
                .babiesToRegister((int) java.util.Arrays.stream(delivery.liveOrders())
                    .filter(order -> !registered.getOrDefault(delivery.getId(), java.util.Set.of()).contains(order))
                    .count())
                .build())
            .filter(pending -> pending.getBabiesToRegister() > 0)
            .toList();
    }

    /**
     * Registers the live-born babies of the (locked) delivery that have no record yet, and clears its pending mark.
     *
     * @param deskContact the contact typed at the desk, or null for the mother's own details
     */
    private List<DeliveryNewbornDTO> registerMissing(DeliveryRecord delivery, NewbornContactRequestDTO deskContact,
                                                     UUID recorderUserId) {
        List<DeliveryNewborn> existing = new ArrayList<>(
            deliveryNewbornRepository.findByDeliveryRecord_IdOrderByBirthOrderAsc(delivery.getId()));
        // QA D1714: one outcome per baby. Only the live-born babies are registered (mixed twins: the live one).
        java.util.Set<Integer> liveOrders = new java.util.TreeSet<>();
        for (int order : delivery.liveOrders()) {
            liveOrders.add(order);
        }
        int count = Math.max(delivery.getNumberOfInfants(), 1);

        for (DeliveryNewborn row : existing) {
            if (!liveOrders.contains(row.getBirthOrder()) && !row.isNeedsReview()) {
                row.setNeedsReview(true);
                row.setReviewReason(delivery.isLiveBirth() && row.getBirthOrder() > count
                    ? REVIEW_COUNT_LOWERED : REVIEW_NOT_LIVE_BIRTH);
                deliveryNewbornRepository.save(row);
                log.warn("Delivery {} no longer counts newborn {}: flagged for review", delivery.getId(), row.getId());
            }
        }

        java.util.Set<Integer> registeredOrders = new java.util.HashSet<>();
        existing.forEach(row -> registeredOrders.add(row.getBirthOrder()));
        for (int order : liveOrders) {
            if (!registeredOrders.contains(order)) {
                existing.add(registerOne(delivery, order, count, deskContact, recorderUserId));
            }
        }
        existing.sort(java.util.Comparator.comparingInt(DeliveryNewborn::getBirthOrder));
        // The row was read in this transaction: the change is flushed at its commit.
        if (delivery.isNewbornRegistrationPending() && delivery.getId() != null) {
            // The reception item filed when an earlier attempt failed is done.
            inBasketService.removeAllItemsForReference(delivery.getId(), PENDING_REFERENCE_TYPE);
        }
        delivery.setNewbornRegistrationPending(false);
        return existing.stream().map(this::toDto).toList();
    }

    /**
     * QA D1592: a registration that failed is audited (ids and the error
     * class only); the delivery keeps its pending flag for reception. Never
     * throws.
     */
    public void recordRegistrationFailure(DeliveryRecord delivery, UUID recorderUserId, RuntimeException cause) {
        try {
            fileReceptionItems(delivery);
        } catch (RuntimeException ex) {
            log.warn("Reception not told of the pending newborns of delivery {}: {}", delivery.getId(),
                ex.getClass().getSimpleName());
        }
        try {
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(AuditEventType.PATIENT_CREATE)
                .status(AuditStatus.FAILURE)
                .entityType("DELIVERY_RECORD")
                .resourceId(delivery.getId() == null ? null : delivery.getId().toString())
                .hospitalId(delivery.getHospital() == null ? null : delivery.getHospital().getId())
                .userId(recorderUserId)
                .userName(HospitalContextHolder.getContextOrEmpty().getPrincipalUsername())
                .eventDescription("Newborn registration pending after a recorded delivery")
                .details(Map.of("error", cause == null ? "unknown" : cause.getClass().getSimpleName()))
                .build());
        } catch (RuntimeException ex) {
            log.warn("Newborn registration failure not audited for delivery {}: {}", delivery.getId(),
                ex.getClass().getSimpleName());
        }
    }

    /** The babies a delivery registered, in birth order (read side of the delivery record). */
    @Transactional(readOnly = true)
    public List<DeliveryNewbornDTO> newbornsOf(DeliveryRecord delivery) {
        if (delivery == null || delivery.getId() == null) {
            return List.of();
        }
        return deliveryNewbornRepository.findByDeliveryRecord_IdOrderByBirthOrderAsc(delivery.getId()).stream()
            .map(this::toDto)
            .toList();
    }

    private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;

    @org.springframework.beans.factory.annotation.Autowired
    void setOrganisationBoundary(com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary) {
        this.organisationBoundary = organisationBoundary;
    }

    private DeliveryNewborn registerOne(DeliveryRecord delivery, int order, int count,
                                        NewbornContactRequestDTO deskContact, UUID recorderUserId) {
        Patient mother = delivery.getPatient();
        // Without a contact typed at the desk, the baby's record takes the mother's contact details. A hospital of
        // another organisation than hers reads them masked, so it does not receive them through her baby either:
        // reception registers that baby with the contact the family gives (the delivery stays pending until then).
        if (deskContact == null && (organisationBoundary == null
            || !organisationBoundary.sameOrganisation(mother, delivery.getHospital()))) {
            throw new MotherOfAnotherOrganisationException();
        }
        UUID hospitalId = delivery.getHospital().getId();
        Locale locale = NotificationLocales.STAFF;
        String firstName = count > 1
            ? messageSource.getMessage("newborn.registration.provisionalFirstNameOrdered", new Object[]{order}, locale)
            : messageSource.getMessage("newborn.registration.provisionalFirstName", null, locale);
        String lastName = mother.getLastName();

        AdminSignupRequest account = new AdminSignupRequest();
        account.setFirstName(firstName);
        account.setLastName(lastName);
        account.setPatientRegistration(true);

        PatientRequestDTO record = new PatientRequestDTO();
        record.setFirstName(firstName);
        record.setLastName(lastName);
        record.setDateOfBirth(delivery.getBirthDateTime().toLocalDate());
        record.setGender(order == 1 ? genderOf(delivery.getInfantSex()) : null);
        if (deskContact != null) {
            record.setPhoneNumberPrimary(deskContact.getContactPhone().strip());
            record.setEmergencyContactName(deskContact.getContactName().strip());
            record.setEmergencyContactPhone(deskContact.getContactPhone().strip());
            record.setEmergencyContactRelationship(deskContact.getContactRelationship().strip());
        } else {
            copyMotherContacts(record, mother, locale);
        }
        record.setActive(true);

        PatientResponseDTO created = patientAccountRegistrationService.registerNewborn(account, record, hospitalId, locale);
        Patient baby = patientRepository.getReferenceById(created.getId());

        DeliveryNewborn link = deliveryNewbornRepository.save(DeliveryNewborn.builder()
            .deliveryRecord(delivery)
            .newbornPatient(baby)
            .motherPatient(mother)
            .hospital(delivery.getHospital())
            .birthOrder(order)
            .build());
        grantMotherProxy(baby, mother, locale, recorderUserId);
        auditAfterCommit(created.getId(), hospitalId, delivery.getHospital().getName(), delivery.getId(), order,
            recorderUserId);
        return link;
    }

    /** The baby of a mother of this organisation is reached as she is. */
    private void copyMotherContacts(PatientRequestDTO record, Patient mother, Locale locale) {
        record.setPhoneNumberPrimary(mother.getPhoneNumberPrimary());
        record.setAddress(mother.getAddress());
        record.setAddressLine1(mother.getAddressLine1());
        record.setAddressLine2(mother.getAddressLine2());
        record.setCity(mother.getCity());
        record.setState(mother.getState());
        record.setZipCode(mother.getZipCode());
        record.setCountry(mother.getCountry());
        record.setEmergencyContactName(mother.getFullName());
        record.setEmergencyContactPhone(mother.getPhoneNumberPrimary());
        record.setEmergencyContactRelationship(
            messageSource.getMessage("newborn.registration.motherRelationship", null, locale));
    }

    /** The mother sees the baby under her portal's family access (the parent of a newborn). */
    private void grantMotherProxy(Patient baby, Patient mother, Locale locale, UUID recorderUserId) {
        if (mother.getUser() == null) {
            return;
        }
        boolean already = patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
            baby.getId(), mother.getUser().getId(), ProxyStatus.ACTIVE).isPresent();
        if (already) {
            return;
        }
        patientProxyRepository.save(PatientProxy.builder()
            .grantorPatient(baby)
            .proxyUser(mother.getUser())
            .relationship(ProxyRelationship.PARENT)
            .status(ProxyStatus.ACTIVE)
            .permissions(PROXY_PERMISSIONS)
            .notes(messageSource.getMessage("newborn.registration.proxyNote", null, locale))
            // Policy 2026-11-20: staff recorded this birth, so the mother is a verified parent.
            .relationshipVerifiedAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()))
            .relationshipVerifiedByUserId(recorderUserId)
            .build());
    }

    /**
     * The creation is audited once the delivery commits, ids only (the
     * baby's row must exist before the audit row names it).
     */
    private void auditAfterCommit(UUID babyId, UUID hospitalId, String hospitalName, UUID deliveryId, int order,
                                  UUID recorderUserId) {
        String userName = HospitalContextHolder.getContextOrEmpty().getPrincipalUsername();
        AuditEventRequestDTO event = AuditEventRequestDTO.builder()
            .eventType(AuditEventType.PATIENT_CREATE)
            .status(AuditStatus.SUCCESS)
            .entityType(ENTITY_PATIENT)
            .resourceId(babyId.toString())
            .patientId(babyId)
            .hospitalId(hospitalId)
            .hospitalName(hospitalName)
            .userId(recorderUserId)
            .userName(userName)
            .eventDescription("Newborn registered from a recorded delivery")
            .details(Map.of("deliveryRecordId", deliveryId.toString(), "birthOrder", order))
            .build();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    audit(event);
                }
            });
        } else {
            audit(event);
        }
    }

    private void audit(AuditEventRequestDTO event) {
        try {
            auditEventLogService.logEvent(event);
        } catch (RuntimeException ex) {
            log.warn("Newborn registration not audited for patient {}: {}", event.getResourceId(),
                ex.getClass().getSimpleName());
        }
    }

    /**
     * QA D1592: one in-basket TASK per receptionist of the
     * delivering hospital (that hospital only), deduplicated per delivery and
     * reader by the in-basket itself; removed when the babies are registered.
     */
    private void fileReceptionItems(DeliveryRecord delivery) {
        if (delivery.getId() == null || delivery.getHospital() == null) {
            return;
        }
        UUID hospitalId = delivery.getHospital().getId();
        Patient mother = delivery.getPatient();
        String motherName = mother == null ? null : mother.getFullName();
        Object[] bodyArgs = {motherName};
        for (com.example.hms.model.User reader
            : assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, PENDING_ROLE_CODES)) {
            com.example.hms.payload.dto.clinical.CreateInBasketItemRequest item =
                new com.example.hms.payload.dto.clinical.CreateInBasketItemRequest();
            item.setRecipientUserId(reader.getId());
            item.setHospitalId(hospitalId);
            item.setItemType(com.example.hms.enums.InBasketItemType.TASK);
            item.setPriority(com.example.hms.enums.InBasketPriority.URGENT);
            item.setReferenceId(delivery.getId());
            item.setReferenceType(PENDING_REFERENCE_TYPE);
            item.setPatientId(mother == null ? null : mother.getId());
            item.setPatientName(motherName);
            item.setTitleKey(PENDING_TITLE_KEY);
            item.setTitle(messageSource.getMessage(PENDING_TITLE_KEY, null, NotificationLocales.STAFF));
            item.setBodyKey(PENDING_BODY_KEY);
            item.setBodyArgs(bodyArgs);
            item.setBody(messageSource.getMessage(PENDING_BODY_KEY, bodyArgs, NotificationLocales.STAFF));
            // Each item in its own transaction: the delivery has committed already.
            inBasketService.createItemInNewTransaction(item);
        }
    }

    private DeliveryNewbornDTO toDto(DeliveryNewborn row) {
        Patient baby = row.getNewbornPatient();
        UUID hospitalId = row.getHospital() != null ? row.getHospital().getId() : null;
        String mrn = hospitalId == null ? null
            : registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(baby.getId(), hospitalId)
                .map(com.example.hms.model.PatientHospitalRegistration::getMrn)
                .orElse(null);
        return DeliveryNewbornDTO.builder()
            .patientId(baby.getId())
            .displayName(baby.getFullName())
            .mrn(mrn)
            .birthOrder(row.getBirthOrder())
            .needsReview(row.isNeedsReview())
            .reviewReason(row.getReviewReason())
            .build();
    }

    /** The registered sex for a recorded infant sex; undetermined or not recorded stays unknown (null). */
    static String genderOf(InfantSex sex) {
        if (sex == null) {
            return null;
        }
        return switch (sex) {
            case MALE -> "MALE";
            case FEMALE -> "FEMALE";
            case UNDETERMINED -> null;
        };
    }

    /** A mother whose record another organisation holds: her babies are registered by reception. */
    static final class MotherOfAnotherOrganisationException extends RuntimeException {
        MotherOfAnotherOrganisationException() {
            super("newborn.registration.motherOfAnotherOrganisation", null, false, false);
        }
    }
}
