package com.example.hms.service;

import com.example.hms.enums.SensitivityCategory;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Department;
import com.example.hms.payload.dto.FrontDeskVisitDTO;
import com.example.hms.payload.dto.FrontDeskVisitPageDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.security.chart.RestrictedChartGate;
import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.service.recordaccess.SensitivityClassifier;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * D6219: the desk's administrative visit list. The rows carry no patient id,
 * so the restricted-chart response masking cannot see them: the decision is
 * taken here instead.
 *
 * <ul>
 *   <li>A restricted chart (E8 #54) shows only when and status, unless the
 *       caller is subject to the restriction and holds a live break-the-glass
 *       session. The front desk is outside the restriction (it reads nothing
 *       clinical) but cannot declare a session, so it always gets the
 *       neutral rows for such a patient.</li>
 *   <li>A visit with an effective sensitivity category (E8 #51: HIV,
 *       behavioural health, ...) is neutral for everyone here: the type and
 *       the service would name the category.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class FrontDeskVisitHistoryService {
    static final int PAGE_SIZE = 25;
    private final ActingScopeResolver scopes;
    private final PatientHospitalRegistrationRepository registrations;
    private final EncounterRepository encounters;
    private final PatientRepository patients;
    private final RestrictedChartGate chartGate;
    private final SensitivityClassifier classifier;

    @Transactional(readOnly = true)
    public FrontDeskVisitPageDTO read(UUID patientId, int page) {
        UUID hospitalId = scopes.requirePinned();
        if (!registrations.existsByPatientIdAndHospitalId(patientId, hospitalId)) {
            throw new ResourceNotFoundException("patient.notfound", patientId);
        }
        var result = encounters.findFrontDeskVisitHistory(patientId, hospitalId, PageRequest.of(page, PAGE_SIZE));
        List<FrontDeskVisitDTO> rows = result.getContent();
        if (rows.isEmpty()) {
            return new FrontDeskVisitPageDTO(rows, result.hasNext());
        }
        if (restrictedForCaller(patientId)) {
            return new FrontDeskVisitPageDTO(rows.stream().map(FrontDeskVisitHistoryService::neutral).toList(),
                result.hasNext());
        }
        Set<UUID> sensitive = sensitiveAmong(rows);
        List<FrontDeskVisitDTO> items = sensitive.isEmpty() ? rows
            : rows.stream().map(r -> sensitive.contains(r.id()) ? neutral(r) : r).toList();
        return new FrontDeskVisitPageDTO(items, result.hasNext());
    }

    private boolean restrictedForCaller(UUID patientId) {
        if (!Boolean.TRUE.equals(patients.findChartRestrictedById(patientId).orElse(false))) {
            return false;
        }
        // Subject callers keep the rows only under a live session; the desk never can.
        return !chartGate.isSubject() || chartGate.isBlocked(patientId);
    }

    private Set<UUID> sensitiveAmong(List<FrontDeskVisitDTO> rows) {
        List<UUID> ids = rows.stream().map(FrontDeskVisitDTO::id).toList();
        Set<UUID> sensitive = new HashSet<>();
        for (Object[] input : encounters.findSensitivityInputsByIdIn(ids)) {
            SensitivityCategory category =
                classifier.effectiveCategory((SensitivityCategory) input[1], (Department) input[2]);
            if (category != null) {
                sensitive.add((UUID) input[0]);
            }
        }
        return sensitive;
    }

    /** When and status only: the portal labels the row "Visit". */
    private static FrontDeskVisitDTO neutral(FrontDeskVisitDTO row) {
        return new FrontDeskVisitDTO(row.id(), row.occurredAt(), null, row.status(), null);
    }
}
