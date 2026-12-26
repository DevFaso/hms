package com.example.hms.service.notification;

import com.example.hms.model.Patient;
import com.example.hms.payload.dto.notification.PatientActivationProblemDTO;
import com.example.hms.payload.dto.notification.PatientActivationProblemPageDTO;
import com.example.hms.repository.ActivationDeliveryStateRepository;
import com.example.hms.repository.ActivationDeliveryStateRepository.PatientActivationProblem;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * QA R115-P3-02: the patients of the caller's hospital whose activation message did not reach them. Since #1739 a
 * patient is on no administrator list (the assignments page names staff only, deliberately), so a failed
 * activation SMS was written down (#1738, #1740) and shown nowhere. It is read here from that same record, the
 * activation delivery state: no second store.
 *
 * <p>Pinned to one hospital ({@link ActingScopeResolver#requirePinned()}), as the sends of the same page are: a
 * super-admin in global view picks a hospital first, and every row the query joins is of that hospital.
 */
@Service
@RequiredArgsConstructor
public class PatientActivationProblemService {

    /** One page is the whole answer: an administrator works this list down, newest first. */
    static final int MAX_ROWS = 100;

    private final ActivationDeliveryStateRepository deliveries;
    private final PatientRepository patientRepository;
    private final ActingScopeResolver actingScopeResolver;

    @Transactional(readOnly = true)
    public PatientActivationProblemPageDTO list() {
        UUID hospitalId = actingScopeResolver.requirePinned();
        Page<PatientActivationProblem> rows =
            deliveries.findPatientActivationProblems(hospitalId, PageRequest.of(0, MAX_ROWS));
        Set<UUID> patientIds = rows.getContent().stream().map(PatientActivationProblem::getPatientId)
            .collect(Collectors.toSet());
        Map<UUID, String> names = patientIds.isEmpty() ? Map.of()
            : patientRepository.findAllById(patientIds).stream()
                .collect(Collectors.toMap(Patient::getId, PatientActivationProblemService::nameOf, (a, b) -> a));
        return PatientActivationProblemPageDTO.builder()
            .content(rows.getContent().stream().map(row -> PatientActivationProblemDTO.builder()
                .id(row.getDeliveryId())
                .patientId(row.getPatientId())
                .patientName(names.getOrDefault(row.getPatientId(), ""))
                .channel(row.getChannel())
                .outcome(row.getOutcome())
                .reasonCode(row.getReasonCode())
                .attemptedAt(row.getAttemptedAt())
                .attemptCount(row.getAttemptCount())
                .build()).toList())
            .totalElements(rows.getTotalElements())
            .build();
    }

    private static String nameOf(Patient patient) {
        return patient.getFullName() == null ? "" : patient.getFullName();
    }
}
