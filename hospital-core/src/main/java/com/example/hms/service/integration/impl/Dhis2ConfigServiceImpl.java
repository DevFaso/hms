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
import com.example.hms.terminology.TerminologyCodes;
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
    private static final String ORG_UNIT_FIELD = "dhis2OrgUnitUid";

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
        applyOrgUnit(hospital, request);

        final Dhis2FacilityConfig saved = facilityConfigRepository.findByHospital_Id(hospitalId)
            .map(existing -> {
                facilityConfigMapper.applyToEntity(request, hospital, existing);
                return facilityConfigRepository.save(existing);
            })
            .orElseGet(() -> facilityConfigRepository.save(
                facilityConfigMapper.toEntity(request, hospital)));

        return facilityConfigMapper.toResponseDTO(saved);
    }

    /**
     * The organisation unit lives on the hospital, not on the config row: it is the hospital's
     * identity in DHIS2. Saved from this form because nothing else in the portal sets it, and an
     * export cannot run without it.
     *
     * <p>A request that carries none leaves the hospital's as it is (a value set before the form
     * existed, a client that does not send the field); removing it is asked for explicitly. A unit
     * another hospital holds is refused: both would write to the same place in DHIS2, each
     * replacing the other's figures.
     */
    private void applyOrgUnit(Hospital hospital, Dhis2FacilityConfigRequestDTO request) {
        final String orgUnit = request.dhis2OrgUnitUid() == null ? "" : request.dhis2OrgUnitUid().trim();
        final boolean clear = Boolean.TRUE.equals(request.clearDhis2OrgUnit());
        if (clear && !orgUnit.isEmpty()) {
            throw new FieldBusinessException(ORG_UNIT_FIELD, "dhis2.orgUnit.clearWithValue");
        }
        if (clear) {
            if (hospital.getDhis2OrgUnitUid() != null) {
                hospital.setDhis2OrgUnitUid(null);
                hospitalRepository.save(hospital);
            }
            return;
        }
        if (orgUnit.isEmpty() || orgUnit.equals(hospital.getDhis2OrgUnitUid())) {
            return;
        }
        if (hospitalRepository.existsByDhis2OrgUnitUidAndIdNot(orgUnit, hospital.getId())) {
            throw new FieldBusinessException(ORG_UNIT_FIELD, "dhis2.orgUnit.taken");
        }
        hospital.setDhis2OrgUnitUid(orgUnit);
        hospitalRepository.save(hospital);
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
        final Dhis2DataElementMappingRequestDTO canonical = canonical(request);
        requireNotMappedYet(hospitalId, canonical, null);
        final Dhis2DataElementMapping saved = mappingRepository.save(
            mappingMapper.toEntity(canonical, hospital));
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
        final Dhis2DataElementMappingRequestDTO canonical = canonical(request);
        requireNotMappedYet(hospitalId, canonical, mappingId);
        mappingMapper.applyToEntity(canonical, hospital, existing);
        return mappingMapper.toResponseDTO(mappingRepository.save(existing));
    }

    /**
     * A mapping that names an indicator must name one e-Keneya counts: saved otherwise, it would sit
     * in the list looking selected while every export left it out. Vaccine and other systems are
     * accepted as before.
     */
    private static void requireCountable(String system, String code) {
        if (Dhis2Indicators.SYSTEM_INDICATOR.equals(system) && Dhis2Indicators.Fixed.of(code).isEmpty()) {
            throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.indicator.unknown");
        }
        if (Dhis2Indicators.SYSTEM_DISEASE.equals(system)
            && SurveillanceDiseases.ALL.stream().noneMatch(d -> d.key().equals(code))) {
            throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.disease.unknown");
        }
        if (Dhis2Indicators.SYSTEM_DIAGNOSIS.equals(system)) {
            if (!TerminologyCodes.isValidIcd10(code)) {
                // A typo ("J1S.9") would be saved, look selected, and send 0 for ever.
                throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.diagnosis.notIcd10");
            }
            if (SurveillanceDiseases.of(code).isPresent()) {
                // Its cases are counted under the disease on the surveillance page, never on their own.
                throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.diagnosis.listedDisease");
            }
        }
    }

    /**
     * One figure is mapped once per dataset (the table's unique key). Said on the field, before the
     * database refuses it, so "e119" typed beside a stored "E11.9" is answered in words.
     */
    private void requireNotMappedYet(UUID hospitalId, Dhis2DataElementMappingRequestDTO canonical, UUID selfId) {
        mappingRepository.findByHospital_IdAndHmsConceptSystemAndHmsConceptCodeAndDatasetUid(
                hospitalId, canonical.hmsConceptSystem(), canonical.hmsConceptCode(),
                canonical.datasetUid() == null ? null : canonical.datasetUid().trim())
            .filter(other -> !other.getId().equals(selfId))
            .ifPresent(other -> {
                throw new FieldBusinessException(CODE_FIELD, "dhis2.mapping.alreadyMapped");
            });
    }

    /**
     * The request as it is stored: checked ({@link #requireCountable}), and a diagnosis under the one
     * spelling of its code ({@link Dhis2Indicators#canonicalIcd10}). "E119", "e11.9" and "E11.9" are
     * one diagnosis; stored alike, the table's unique key (hospital, system, code, dataset) refuses
     * the second, so the same cases cannot be mapped, and counted, twice.
     */
    private static Dhis2DataElementMappingRequestDTO canonical(Dhis2DataElementMappingRequestDTO request) {
        final String system = request.hmsConceptSystem() == null ? "" : request.hmsConceptSystem().trim();
        String code = request.hmsConceptCode() == null ? "" : request.hmsConceptCode().trim();
        if (Dhis2Indicators.SYSTEM_DIAGNOSIS.equals(system)) {
            code = Dhis2Indicators.canonicalIcd10(code);
        }
        requireCountable(system, code);
        return new Dhis2DataElementMappingRequestDTO(system, code, request.dhis2DataElementUid(),
            request.dhis2CategoryOptionComboUid(), request.periodType(), request.datasetUid(), request.active());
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
