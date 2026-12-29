package com.example.hms.service.integration.impl;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.integration.Dhis2DataElementMappingMapper;
import com.example.hms.mapper.integration.Dhis2FacilityConfigMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.integration.Dhis2DataElementMapping;
import com.example.hms.model.integration.Dhis2FacilityConfig;
import com.example.hms.payload.dto.integration.Dhis2DataElementMappingRequestDTO;
import com.example.hms.payload.dto.integration.Dhis2DataElementMappingResponseDTO;
import com.example.hms.payload.dto.integration.Dhis2FacilityConfigRequestDTO;
import com.example.hms.payload.dto.integration.Dhis2FacilityConfigResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.integration.Dhis2DataElementMappingRepository;
import com.example.hms.repository.integration.Dhis2FacilityConfigRepository;
import com.example.hms.service.analytics.SurveillanceDiseases;
import com.example.hms.service.integration.Dhis2ConfigService;
import com.example.hms.service.integration.Dhis2Indicators;
import com.example.hms.service.support.OutboundUrlGuard;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional
public class Dhis2ConfigServiceImpl implements Dhis2ConfigService {
    private static final String HOSPITAL_NOT_FOUND_KEY = "hospital.notFound";
    private static final String CODE_FIELD = "hmsConceptCode";

    private final Dhis2FacilityConfigRepository facilityConfigRepository;
    private final Dhis2DataElementMappingRepository mappingRepository;
    private final HospitalRepository hospitalRepository;
    private final Dhis2FacilityConfigMapper facilityConfigMapper;
    private final Dhis2DataElementMappingMapper mappingMapper;

    public Dhis2ConfigServiceImpl(Dhis2FacilityConfigRepository facilityConfigRepository,
                                  Dhis2DataElementMappingRepository mappingRepository,
                                  HospitalRepository hospitalRepository,
                                  Dhis2FacilityConfigMapper facilityConfigMapper,
                                  Dhis2DataElementMappingMapper mappingMapper) {
        this.facilityConfigRepository = facilityConfigRepository;
        this.mappingRepository = mappingRepository;
        this.hospitalRepository = hospitalRepository;
        this.facilityConfigMapper = facilityConfigMapper;
        this.mappingMapper = mappingMapper;
    }

    /**
     * QA D898: the DHIS2 base URL is admin-supplied and the export POSTs to
     * it from inside the deployment, so it must be HTTPS to a public host —
     * the same SSRF gate as webhook URLs. Checked when the config is saved
     * and again right before every push (rows saved before this check, and
     * names that resolve differently by the time the export runs).
     *
     * @throws com.example.hms.exception.FieldBusinessException (400, field
     *         {@code baseUrl}) when the URL may not be called
     */
    public static void requireCallableBaseUrl(String baseUrl) {
        OutboundUrlGuard.requirePublicHttps(baseUrl, "baseUrl", "dhis2FacilityConfig.baseUrl");
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Dhis2FacilityConfigResponseDTO> getFacilityConfig(UUID hospitalId) {
        return facilityConfigRepository.findByHospital_Id(hospitalId)
            .map(facilityConfigMapper::toResponseDTO);
    }

    @Override
    public Dhis2FacilityConfigResponseDTO upsertFacilityConfig(UUID hospitalId,
                                                               Dhis2FacilityConfigRequestDTO request) {
        final Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        requireCallableBaseUrl(request.baseUrl());
        // The organisation unit lives on the hospital, not on the config row: it is the hospital's
        // identity in DHIS2. Saved from this form because nothing else in the portal sets it, and
        // an export cannot run without it. Empty = the hospital has none.
        final String orgUnit = request.dhis2OrgUnitUid() == null ? "" : request.dhis2OrgUnitUid().trim();
        hospital.setDhis2OrgUnitUid(orgUnit.isEmpty() ? null : orgUnit);
        hospitalRepository.save(hospital);

        final Dhis2FacilityConfig saved = facilityConfigRepository.findByHospital_Id(hospitalId)
            .map(existing -> {
                facilityConfigMapper.applyToEntity(request, hospital, existing);
                return facilityConfigRepository.save(existing);
            })
            .orElseGet(() -> facilityConfigRepository.save(
                facilityConfigMapper.toEntity(request, hospital)));

        return facilityConfigMapper.toResponseDTO(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Page<Dhis2DataElementMappingResponseDTO> listMappings(UUID hospitalId,
                                                                 String datasetUid,
                                                                 Pageable pageable) {
        return mappingRepository.findByHospital_IdAndDatasetUid(hospitalId, datasetUid, pageable)
            .map(mappingMapper::toResponseDTO);
    }

    @Override
    public Dhis2DataElementMappingResponseDTO createMapping(UUID hospitalId,
                                                            Dhis2DataElementMappingRequestDTO request) {
        final Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        requireCountable(request);
        final Dhis2DataElementMapping saved = mappingRepository.save(
            mappingMapper.toEntity(request, hospital));
        return mappingMapper.toResponseDTO(saved);
    }

    @Override
    public Dhis2DataElementMappingResponseDTO updateMapping(UUID mappingId,
                                                            UUID hospitalId,
                                                            Dhis2DataElementMappingRequestDTO request) {
        final Hospital hospital = hospitalRepository.findClinicalById(hospitalId)
            .orElseThrow(() -> new ResourceNotFoundException(HOSPITAL_NOT_FOUND_KEY, hospitalId));
        final Dhis2DataElementMapping existing = mappingRepository.findById(mappingId)
            .orElseThrow(() -> new ResourceNotFoundException("dhis2.mapping.notFound", mappingId));
        if (!existing.getHospital().getId().equals(hospitalId)) {
            throw new BusinessException("dhis.mapping.otherOwner");
        }
        requireCountable(request);
        mappingMapper.applyToEntity(request, hospital, existing);
        return mappingMapper.toResponseDTO(mappingRepository.save(existing));
    }

    /**
     * A mapping that names an indicator must name one e-Keneya counts: saved otherwise, it would sit
     * in the list looking selected while every export left it out. Vaccine and other systems are
     * accepted as before.
     */
    private static void requireCountable(Dhis2DataElementMappingRequestDTO request) {
        final String system = request.hmsConceptSystem() == null ? "" : request.hmsConceptSystem().trim();
        final String code = request.hmsConceptCode() == null ? "" : request.hmsConceptCode().trim();
        if (Dhis2Indicators.SYSTEM_INDICATOR.equals(system) && Dhis2Indicators.Fixed.of(code).isEmpty()) {
            throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.indicator.unknown");
        }
        if (Dhis2Indicators.SYSTEM_DISEASE.equals(system)
            && SurveillanceDiseases.ALL.stream().noneMatch(d -> d.key().equals(code))) {
            throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.disease.unknown");
        }
        if (Dhis2Indicators.SYSTEM_DIAGNOSIS.equals(system) && SurveillanceDiseases.of(code).isPresent()) {
            // Its cases are counted under the disease on the surveillance page, never on their own.
            throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.diagnosis.listedDisease");
        }
    }

    @Override
    public void deleteMapping(UUID mappingId, UUID hospitalId) {
        final Dhis2DataElementMapping existing = mappingRepository.findById(mappingId)
            .orElseThrow(() -> new ResourceNotFoundException("dhis2.mapping.notFound", mappingId));
        if (!existing.getHospital().getId().equals(hospitalId)) {
            throw new BusinessException("dhis.mapping.otherOwner");
        }
        mappingRepository.delete(existing);
    }
}
