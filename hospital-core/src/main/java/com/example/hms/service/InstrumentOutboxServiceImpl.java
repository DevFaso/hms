package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.InstrumentOutboxStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.hl7.mllp.MllpOutboundProperties;
import com.example.hms.model.InstrumentOutbox;
import com.example.hms.model.LabResult;
import com.example.hms.model.LabSpecimen;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.InstrumentOutboxPageDTO;
import com.example.hms.payload.dto.InstrumentOutboxResponseDTO;
import com.example.hms.payload.dto.InstrumentOutboxTransportDTO;
import com.example.hms.repository.InstrumentOutboxRepository;
import com.example.hms.repository.LabResultRepository;
import com.example.hms.security.ClinicalActor;
import com.example.hms.security.SecurityUtils;
import com.example.hms.security.chart.RestrictedChartGate;
import com.example.hms.security.audit.ActingAssignments;
import com.example.hms.utility.Hl7v2MessageBuilder;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class InstrumentOutboxServiceImpl implements InstrumentOutboxService {

    private static final int MAX_PAGE_SIZE = 100;

    private final InstrumentOutboxRepository outboxRepository;
    private final Hl7v2MessageBuilder hl7v2MessageBuilder;
    private final RoleValidator roleValidator;
    private final MllpOutboundProperties outboundProperties;
    /** Last, so an existing positional constructor call in a test only appends. */
    private final LabResultRepository labResultRepository;
    /** Appended for the same reason: every payload read is a PHI read, audited like one. */
    private final AuditEventLogService auditEventLogService;
    private final RestrictedChartGate restrictedChartGate;

    /** Audit entity type for a payload read of one outbox message. */
    static final String AUDIT_ENTITY_TYPE = "INSTRUMENT_OUTBOX_MESSAGE";

    private static final String ORU_R01 = "ORU^R01";

    @Override
    @Transactional
    public void enqueueSpecimenReceived(LabSpecimen specimen) {
        try {
            String payload = hl7v2MessageBuilder.buildOml021(specimen);
            InstrumentOutbox message = InstrumentOutbox.builder()
                .labOrder(specimen.getLabOrder())
                .messageType("OML^O21")
                .payload(payload)
                .status(InstrumentOutboxStatus.PENDING)
                .build();
            outboxRepository.save(message);
            log.debug("Enqueued OML^O21 for specimen {} / order {}",
                specimen.getAccessionNumber(), specimen.getLabOrder().getId());
        } catch (Exception ex) {
            log.error("Failed to enqueue OML^O21 for specimen {}: {}", specimen.getId(), ex.getMessage(), ex);
        }
    }

    /**
     * Runs in its own transaction, after the release has committed, so a
     * failure here cannot roll the release back — and cannot be rolled back BY
     * it either: the result really is released, and the message really is
     * owed. Takes the id rather than the entity because the caller's
     * persistence context is gone by the time this runs.
     *
     * <p><strong>This method does not catch its own failures, and must not.</strong>
     * The INSERT and its bean validation happen when this transaction commits,
     * which is after any {@code catch} inside the method body has gone out of
     * scope — the same commit-time blind spot that made the in-caller enqueue
     * a rollback trap. The only place that can see a commit failure here is the
     * caller, outside this proxy, which is where the handler lives.
     */
    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void enqueueReleasedObservation(UUID labResultId) {
        if (labResultId == null) {
            return;
        }
        LabResult result = labResultRepository.findById(labResultId).orElse(null);
        if (result == null) {
            log.warn("Released ORU^R01 not enqueued — labResult {} no longer exists", labResultId);
            return;
        }
        // The shared writer, not the sibling public method: calling that
        // through `this` bypasses the proxy, which would leave ITS
        // @Transactional inert. Nothing about the behaviour here depended on
        // that annotation — this method already holds the REQUIRES_NEW
        // transaction the release needs, and it holds it for real, because the
        // release calls in through the injected interface — but an annotation
        // that silently does nothing is a trap for whoever edits it next.
        saveResultObservation(result);
    }

    @Override
    @Transactional
    public void enqueueResultObservation(LabResult result) {
        // NOT wrapped in a catch, deliberately. This runs in the caller's
        // transaction — the outbox row and the result commit together or not
        // at all, which is the whole point of an outbox — and a persistence
        // failure in here marks that transaction rollback-only whatever this
        // method does with the exception. Swallowing it therefore bought
        // nothing and lied twice: the caller believed the write was contained
        // and then got a 500 at commit anyway, with the cause logged as a
        // warning instead of raised (the #553 lesson, in a new place).
        // Failing loudly means the caller sees the real error and retries the
        // whole clinical write, which is recoverable; a result on the chart
        // with no ORU behind it is not.
        // Building the message is pure formatting, and it dereferences the
        // order's patient and test definition: a null one is an interface
        // defect, not a reason to refuse the clinician's result. Uncontaining
        // the SAVE is what the rollback-only argument justifies — a failed
        // INSERT poisons this transaction whatever anyone catches — and that
        // argument says nothing about the formatting, which fails on its own
        // and leaves the transaction untouched. So the build is contained and
        // the save is not: a formatting bug costs this one outbound message,
        // logged loudly, instead of blocking every result entry on the order.
        String payload;
        try {
            payload = hl7v2MessageBuilder.buildOruR01(result);
        } catch (RuntimeException cannotFormat) {
            log.error("ORU^R01 could not be built for result {}; the result stands, the message is not queued: {}",
                result.getId(), cannotFormat.getMessage(), cannotFormat);
            return;
        }
        InstrumentOutbox message = InstrumentOutbox.builder()
            .labOrder(result.getLabOrder())
            .messageType(ORU_R01)
            .payload(payload)
            .status(InstrumentOutboxStatus.PENDING)
            .build();
        outboxRepository.save(message);
        log.debug("Enqueued ORU^R01 for result {} / order {}",
            result.getId(), result.getLabOrder().getId());
    }

    /**
     * Builds and stores the outbound observation. Deliberately unannotated: it
     * runs in whatever transaction its caller already holds, and both callers
     * hold one. The released path does NOT wrap this in a catch — a failure
     * there belongs to the handler outside that proxy, which is the only place
     * that can see the commit.
     */
    private void saveResultObservation(LabResult result) {
        String payload = hl7v2MessageBuilder.buildOruR01(result);
        InstrumentOutbox message = InstrumentOutbox.builder()
            .labOrder(result.getLabOrder())
            .messageType(ORU_R01)
            .payload(payload)
            .status(InstrumentOutboxStatus.PENDING)
            .build();
        outboxRepository.save(message);
        log.debug("Enqueued ORU^R01 for result {} / order {}",
            result.getId(), result.getLabOrder().getId());
    }

    @Override
    @Transactional(readOnly = true)
    public List<InstrumentOutboxResponseDTO> getMessagesByLabOrder(UUID labOrderId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        // Summaries, not payloads: the monitor lists an order's other messages
        // by type, status and OBX-11; the PHI-bearing HL7 text travels only on
        // the audited single-message read.
        return outboxRepository.findByLabOrder_Id(labOrderId).stream()
            .filter(m -> m.getLabOrder().isHandledBy(hospitalId))
            .map(this::toSummaryDTO)
            .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public InstrumentOutboxPageDTO search(String status, int page, int size) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        InstrumentOutboxStatus statusFilter = parseStatus(status);

        Page<InstrumentOutbox> result = outboxRepository.searchScoped(
            hospitalId, statusFilter,
            PageRequest.of(Math.max(0, page),
                Math.min(Math.max(1, size), MAX_PAGE_SIZE),
                Sort.by(Sort.Direction.DESC, "createdAt")));

        long pending = 0;
        long error = 0;
        long ack = 0;
        for (Object[] row : outboxRepository.countByStatusScoped(hospitalId)) {
            InstrumentOutboxStatus rowStatus = (InstrumentOutboxStatus) row[0];
            long count = (Long) row[1];
            switch (rowStatus) {
                case PENDING -> pending = count;
                case ERROR -> error = count;
                case ACK -> ack = count;
                default -> { /* SENT is declared but never written; fold nothing */ }
            }
        }

        return InstrumentOutboxPageDTO.builder()
            .content(result.getContent().stream().map(this::toSummaryDTO).toList())
            .page(result.getNumber())
            .size(result.getSize())
            .totalElements(result.getTotalElements())
            .pendingCount(pending)
            .errorCount(error)
            .ackCount(ack)
            .build();
    }

    @Override
    @Transactional(readOnly = true)
    public InstrumentOutboxResponseDTO getMessage(UUID id) {
        // The payload carries the patient's name and identifiers: it is read at
        // a hospital the caller acts for, never from the unscoped super-admin
        // view (which still lists the queue, payload elided).
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
        }
        InstrumentOutbox message = loadScoped(id);
        requireReadablePatient(message);
        auditPayloadRead(message, hospitalId);
        // QA D5020 (class of D4152): the HL7 text carries the result value (OBX-5); a caller with no laboratory
        // role of their own reads the routing facts only.
        // Review of #1481: the laboratory role must be the caller's own where the request acts (never inherited,
        // never from another hospital, never during a support session).
        if (!ClinicalActor.holdsOwnRoleWhereTheRequestActs(SecurityContextHolder.getContext().getAuthentication(),
                PAYLOAD_READERS)) {
            return withCommonFields(message).payloadWithheld(true).build();
        }
        return toResponseDTO(message);
    }

    /** The roles that read an outbox message's HL7 text, and with it the result value. */
    static final Set<String> PAYLOAD_READERS = Set.of("ROLE_LAB_TECHNICIAN", "ROLE_LAB_SCIENTIST",
        "ROLE_LAB_MANAGER", "ROLE_LAB_DIRECTOR", "ROLE_QUALITY_MANAGER");

    /**
     * One DATA_ACCESS row per payload read — the house pattern for a PHI
     * document read (imaging images, patient documents). An audit failure is
     * logged, never raised: the read itself already passed every check.
     */
    private void auditPayloadRead(InstrumentOutbox message, UUID hospitalId) {
        try {
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            UUID patientId = message.getLabOrder() != null && message.getLabOrder().getPatient() != null
                ? message.getLabOrder().getPatient().getId() : null;
            auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .userName(SecurityUtils.getCurrentUsername())
                .userId(roleValidator.getCurrentUserId())
                .hospitalId(hospitalId)
                .roleName(ActingAssignments.roleName(null, ActingAssignments.actingRoles(auth)))
                .patientId(patientId)
                .eventType(AuditEventType.LAB_OUTBOX_VIEWED)
                .entityType(AUDIT_ENTITY_TYPE)
                .resourceId(String.valueOf(message.getId()))
                .eventDescription("Instrument outbox message " + message.getId() + " ("
                    + message.getMessageType() + ") viewed")
                .status(AuditStatus.SUCCESS)
                .build());
        } catch (RuntimeException ex) {
            log.warn("Audit emit failed for instrument outbox message {}: {}", message.getId(), ex.getMessage());
        }
    }

    @Override
    @Transactional
    public InstrumentOutboxResponseDTO retry(UUID id) {
        if (roleValidator.requireActiveHospitalId() == null) {
            throw new BusinessException(RoleValidator.HOSPITAL_CONTEXT_REQUIRED);
        }
        InstrumentOutbox message = loadScoped(id);
        requireReadablePatient(message);
        if (message.getStatus() != InstrumentOutboxStatus.ERROR) {
            // QA D1187 class (round 22): a key, in the reader's language.
            throw new BusinessException("instrumentOutbox.retry.notInError");
        }
        // Reset the attempt counter rather than just flipping the status: the
        // sweep's findDispatchable requires attempts < maxAttempts, and a row
        // parked at the ceiling would be re-parked before ever reaching the
        // wire. lastError is left in place so the queue still shows WHY it
        // failed until the next attempt overwrites or clears it.
        message.setStatus(InstrumentOutboxStatus.PENDING);
        message.setAttempts(0);
        message.setLastAttemptAt(null);
        InstrumentOutbox saved = outboxRepository.save(message);
        log.info("Instrument outbox {} manually requeued", saved.getId());
        // Requeueing does not require returning the PHI-bearing HL7 payload.
        return toSummaryDTO(saved);
    }

    private void requireReadablePatient(InstrumentOutbox message) {
        if (message.getLabOrder() == null || message.getLabOrder().getPatient() == null
            || message.getLabOrder().getPatient().getId() == null) {
            throw new ResourceNotFoundException("instrumentOutbox.message.notFound", message.getId());
        }
        restrictedChartGate.requireReadable(message.getLabOrder().getPatient().getId());
    }

    @Override
    public InstrumentOutboxTransportDTO getTransportStatus() {
        return InstrumentOutboxTransportDTO.builder()
            .enabled(outboundProperties.isEnabled())
            .host(outboundProperties.getHost())
            .port(outboundProperties.getPort())
            .maxAttempts(outboundProperties.getMaxAttempts())
            .retryAfterSeconds(outboundProperties.getRetryAfterSeconds())
            .batchSize(outboundProperties.getBatchSize())
            .build();
    }

    /**
     * Scoped load with the house 404 idiom: a message belonging to another
     * hospital is indistinguishable from one that does not exist.
     */
    private InstrumentOutbox loadScoped(UUID id) {
        InstrumentOutbox message = outboxRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException("instrumentOutbox.message.notFound", id));
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        // B1: the performing laboratory's own result messages are its to see and retry.
        if (message.getLabOrder() == null || !message.getLabOrder().isHandledBy(hospitalId)) {
            throw new ResourceNotFoundException("instrumentOutbox.message.notFound", id);
        }
        return message;
    }

    private InstrumentOutboxStatus parseStatus(String status) {
        if (status == null || status.isBlank()) {
            return null;
        }
        try {
            return InstrumentOutboxStatus.valueOf(status.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BusinessException("instrumentOutbox.status.unknown", status);
        }
    }

    private InstrumentOutboxResponseDTO toResponseDTO(InstrumentOutbox msg) {
        return withCommonFields(msg).payload(msg.getPayload()).build();
    }

    /** List rows travel without the payload — it is PHI-bearing and TEXT-sized. */
    private InstrumentOutboxResponseDTO toSummaryDTO(InstrumentOutbox msg) {
        return withCommonFields(msg).build();
    }

    private InstrumentOutboxResponseDTO.InstrumentOutboxResponseDTOBuilder withCommonFields(InstrumentOutbox msg) {
        return InstrumentOutboxResponseDTO.builder()
            .id(msg.getId())
            .labOrderId(msg.getLabOrder() != null ? msg.getLabOrder().getId() : null)
            .labOrderCode(com.example.hms.mapper.LabOrderMapper.orderCodeOf(msg.getLabOrder()))
            .patientName(msg.getLabOrder() != null && msg.getLabOrder().getPatient() != null
                ? msg.getLabOrder().getPatient().getFullName() : null)
            .testName(msg.getLabOrder() != null && msg.getLabOrder().getLabTestDefinition() != null
                ? msg.getLabOrder().getLabTestDefinition().getName() : null)
            .orderingHospitalId(msg.getLabOrder() != null && msg.getLabOrder().getHospital() != null
                ? msg.getLabOrder().getHospital().getId() : null)
            .orderingHospitalName(msg.getLabOrder() != null && msg.getLabOrder().getHospital() != null
                ? msg.getLabOrder().getHospital().getName() : null)
            .messageType(msg.getMessageType())
            // OBX-11 (F / P / C) so a preliminary + final pair does not read as a duplicate.
            .resultStatus(Hl7v2MessageBuilder.observationStatusOf(msg.getPayload()))
            .status(msg.getStatus() != null ? msg.getStatus().name() : null)
            .createdAt(msg.getCreatedAt())
            .sentAt(msg.getSentAt())
            .attempts(msg.getAttempts())
            // QA D4078: a cause in the reader's language, never the text of an exception.
            .lastError(com.example.hms.service.integration.InstrumentOutboxErrorText.describe(
                msg.getLastError(), org.springframework.context.i18n.LocaleContextHolder.getLocale()))
            .lastAttemptAt(msg.getLastAttemptAt());
    }
}
