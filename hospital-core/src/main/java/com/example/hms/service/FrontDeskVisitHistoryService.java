package com.example.hms.service;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.payload.dto.FrontDeskVisitPageDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.security.tenant.ActingScopeResolver;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class FrontDeskVisitHistoryService {
    static final int PAGE_SIZE = 25;
    private final ActingScopeResolver scopes;
    private final PatientHospitalRegistrationRepository registrations;
    private final EncounterRepository encounters;

    @Transactional(readOnly = true)
    public FrontDeskVisitPageDTO read(UUID patientId, int page) {
        UUID hospitalId = scopes.requirePinned();
        if (!registrations.existsByPatientIdAndHospitalId(patientId, hospitalId)) {
            throw new ResourceNotFoundException("patient.notfound", patientId);
        }
        var result = encounters.findFrontDeskVisitHistory(patientId, hospitalId, PageRequest.of(page, PAGE_SIZE));
        return new FrontDeskVisitPageDTO(result.getContent(), result.hasNext());
    }
}
