package com.example.hms.service.integration.impl;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.integration.Dhis2DataElementMappingMapper;
import com.example.hms.mapper.integration.Dhis2FacilityConfigMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.integration.Dhis2AuthMode;
import com.example.hms.model.integration.Dhis2DataElementMapping;
import com.example.hms.model.integration.Dhis2FacilityConfig;
import com.example.hms.model.integration.Dhis2PeriodType;
import com.example.hms.payload.dto.integration.Dhis2DataElementMappingRequestDTO;
import com.example.hms.payload.dto.integration.Dhis2FacilityConfigRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.integration.Dhis2DataElementMappingRepository;
import com.example.hms.repository.integration.Dhis2FacilityConfigRepository;
import com.example.hms.service.integration.Dhis2Indicators;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;

@ExtendWith(MockitoExtension.class)
class Dhis2ConfigServiceImplTest {

    /** An IP literal, so the public-host check needs no DNS in CI. */
    private static final String PUBLIC_URL = "https://93.184.216.34";

    @Mock private Dhis2FacilityConfigRepository facilityConfigRepository;
    @Mock private Dhis2DataElementMappingRepository mappingRepository;
    @Mock private HospitalRepository hospitalRepository;

    private final Dhis2FacilityConfigMapper facilityConfigMapper = new Dhis2FacilityConfigMapper();
    private final Dhis2DataElementMappingMapper mappingMapper = new Dhis2DataElementMappingMapper();

    private Dhis2ConfigServiceImpl service;
    private UUID hospitalId;
    private Hospital hospital;

    @BeforeEach
    void setUp() {
        service = new Dhis2ConfigServiceImpl(facilityConfigRepository, mappingRepository,
            hospitalRepository, facilityConfigMapper, mappingMapper);
        hospitalId = UUID.randomUUID();
        hospital = new Hospital();
        hospital.setId(hospitalId);
    }

    @Test
    @DisplayName("getFacilityConfig returns Optional.empty when no config exists")
    void getFacilityConfigEmpty() {
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.empty());
        assertThat(service.getFacilityConfig(hospitalId)).isEmpty();
    }

    @Test
    @DisplayName("getFacilityConfig maps the entity to a DTO when present")
    void getFacilityConfigMapsToDto() {
        when(facilityConfigRepository.findByHospital_Id(hospitalId))
            .thenReturn(Optional.of(facility()));
        var dto = service.getFacilityConfig(hospitalId);
        assertThat(dto).isPresent();
        assertThat(dto.get().hospitalId()).isEqualTo(hospitalId);
        assertThat(dto.get().baseUrl()).isEqualTo(PUBLIC_URL);
    }

    @Test
    @DisplayName("upsertFacilityConfig CREATE: persists a new config when none exists")
    void upsertFacilityCreatePath() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.empty());
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.upsertFacilityConfig(hospitalId, request());

        assertThat(dto.baseUrl()).isEqualTo(PUBLIC_URL);
        verify(facilityConfigRepository, times(1)).save(any());
    }

    @Test
    @DisplayName("upsertFacilityConfig UPDATE: modifies existing config in place")
    void upsertFacilityUpdatePath() {
        Dhis2FacilityConfig existing = facility();
        existing.setBaseUrl("https://dhis2.old.org");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.of(existing));
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.upsertFacilityConfig(hospitalId, request());

        assertThat(dto.baseUrl()).isEqualTo(PUBLIC_URL);
        verify(facilityConfigRepository, times(1)).save(existing);
    }

    @Test
    @DisplayName("the organisation unit is saved on the hospital and read back with the config")
    void upsertFacilitySavesTheOrganisationUnitOnTheHospital() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.empty());
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.upsertFacilityConfig(hospitalId, request(PUBLIC_URL, " OU0000000AB "));

        assertThat(hospital.getDhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        assertThat(dto.dhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        verify(hospitalRepository).save(hospital);
    }

    @Test
    @DisplayName("review F1: a first save that carries no organisation unit keeps the one the hospital has")
    void firstSaveWithoutAnOrganisationUnitKeepsTheHospitals() {
        // Set before the form existed, and no config row yet: the form could not have read it.
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.empty());
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.upsertFacilityConfig(hospitalId, request(PUBLIC_URL, null));

        assertThat(hospital.getDhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        assertThat(dto.dhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        verify(hospitalRepository, never()).save(any());
    }

    @Test
    @DisplayName("Rex P2: a client that omits the field on an existing config does not erase the organisation unit")
    void olderPayloadOnAnExistingConfigKeepsTheOrganisationUnit() {
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.of(facility()));
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.upsertFacilityConfig(hospitalId, request(PUBLIC_URL, null, false));

        assertThat(hospital.getDhis2OrgUnitUid()).isEqualTo("OU0000000AB");
    }

    @Test
    @DisplayName("removing the organisation unit is asked for explicitly")
    void explicitClearRemovesTheOrganisationUnit() {
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.empty());
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.upsertFacilityConfig(hospitalId, request(PUBLIC_URL, null, true));

        assertThat(hospital.getDhis2OrgUnitUid()).isNull();
        assertThat(dto.dhis2OrgUnitUid()).isNull();
        verify(hospitalRepository).save(hospital);
    }

    @Test
    @DisplayName("a request that both gives a unit and removes it is refused, and nothing changes")
    void clearTogetherWithAValueIsRefused() {
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThatThrownBy(() -> service.upsertFacilityConfig(hospitalId,
            request(PUBLIC_URL, "OU0000000ZZ", true)))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                e -> assertThat(e.getField()).isEqualTo("dhis2OrgUnitUid"));

        assertThat(hospital.getDhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        verify(facilityConfigRepository, never()).save(any());
    }

    @Test
    @DisplayName("review F2: a unit another hospital holds is refused on the field; the stored one stays")
    void organisationUnitOfAnotherHospitalIsRefused() {
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(hospitalRepository.existsByDhis2OrgUnitUidAndIdNot("OU0000TAKEN", hospitalId)).thenReturn(true);

        assertThatThrownBy(() -> service.upsertFacilityConfig(hospitalId, request(PUBLIC_URL, "OU0000TAKEN")))
            .isInstanceOfSatisfying(FieldBusinessException.class, e -> {
                assertThat(e.getField()).isEqualTo("dhis2OrgUnitUid");
                assertThat(e.getMessageKey()).isEqualTo("dhis2.orgUnit.taken");
            });

        assertThat(hospital.getDhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        verify(hospitalRepository, never()).save(any());
        verify(facilityConfigRepository, never()).save(any());
    }

    @Test
    @DisplayName("saving the unit the hospital already has asks nothing of other hospitals")
    void sameOrganisationUnitIsNotChecked() {
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(facilityConfigRepository.findByHospital_Id(hospitalId)).thenReturn(Optional.empty());
        when(facilityConfigRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.upsertFacilityConfig(hospitalId, request(PUBLIC_URL, "OU0000000AB"));

        verify(hospitalRepository, never()).existsByDhis2OrgUnitUidAndIdNot(any(), any());
    }

    @Test
    @DisplayName("Rex P1: an ICD-10 code is stored under one spelling, so its second spelling is the same mapping")
    void diagnosisCodeIsStoredCanonical() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(mappingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        for (String spelling : new String[] {"E119", "e11.9", " E11.9 ", "e119"}) {
            assertThat(service.createMapping(hospitalId,
                mappingRequest(Dhis2Indicators.SYSTEM_DIAGNOSIS, spelling)).hmsConceptCode())
                .as(spelling).isEqualTo("E11.9");
        }
        assertThat(service.createMapping(hospitalId,
            mappingRequest(Dhis2Indicators.SYSTEM_DIAGNOSIS, "j18")).hmsConceptCode()).isEqualTo("J18");
    }

    @Test
    @DisplayName("Rex P1: a second spelling of a code already mapped in the dataset is refused on the code")
    void equivalentDiagnosisMappingIsRefused() {
        Dhis2DataElementMapping stored = mappingRow(hospitalId);
        stored.setId(UUID.randomUUID());
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(mappingRepository.findByHospital_IdAndHmsConceptSystemAndHmsConceptCodeAndDatasetUid(
            hospitalId, Dhis2Indicators.SYSTEM_DIAGNOSIS, "E11.9", "DS00000DEFK")).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.createMapping(hospitalId,
            mappingRequest(Dhis2Indicators.SYSTEM_DIAGNOSIS, "E119")))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                e -> assertThat(e.getMessageKey()).isEqualTo("dhis2.mapping.alreadyMapped"));
        verify(mappingRepository, never()).save(any());

        // Saving the stored row again (its own id) is not a duplicate of itself.
        when(mappingRepository.findById(stored.getId())).thenReturn(Optional.of(stored));
        when(mappingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        assertThatCode(() -> service.updateMapping(stored.getId(), hospitalId,
            mappingRequest(Dhis2Indicators.SYSTEM_DIAGNOSIS, "e11.9"))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("a refused base URL leaves the hospital's organisation unit as it was")
    void refusedBaseUrlDoesNotTouchTheOrganisationUnit() {
        hospital.setDhis2OrgUnitUid("OU0000000AB");
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));

        assertThatThrownBy(() -> service.upsertFacilityConfig(hospitalId,
            request("https://10.0.0.5/dhis", "OU0000000ZZ")))
            .isInstanceOf(FieldBusinessException.class);

        assertThat(hospital.getDhis2OrgUnitUid()).isEqualTo("OU0000000AB");
        verify(hospitalRepository, never()).save(any());
    }

    @Test
    @DisplayName("a mapping names an indicator e-Keneya counts, or it is refused on the code and not saved")
    void mappingMustNameSomethingCounted() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        String[][] refused = {
            {Dhis2Indicators.SYSTEM_INDICATOR, "ADMISSIONS", "dhis2.mapping.indicator.unknown"},
            {Dhis2Indicators.SYSTEM_INDICATOR, "consultations", "dhis2.mapping.indicator.unknown"},
            {Dhis2Indicators.SYSTEM_DISEASE, "FLU", "dhis2.mapping.disease.unknown"},
            // Malaria's codes are counted under MALARIA on the surveillance page, never alone.
            {Dhis2Indicators.SYSTEM_DIAGNOSIS, "B50.9", "dhis2.mapping.diagnosis.listedDisease"},
            {Dhis2Indicators.SYSTEM_DIAGNOSIS, "b54", "dhis2.mapping.diagnosis.listedDisease"},
            // Review F3: a typo is not an ICD-10 code; saved, it would send 0 for ever.
            {Dhis2Indicators.SYSTEM_DIAGNOSIS, "J1S.9", "dhis2.mapping.diagnosis.notIcd10"},
            {Dhis2Indicators.SYSTEM_DIAGNOSIS, "pneumonia", "dhis2.mapping.diagnosis.notIcd10"},
        };
        for (String[] row : refused) {
            assertThatThrownBy(() -> service.createMapping(hospitalId, mappingRequest(row[0], row[1])))
                .as(row[0] + " " + row[1])
                .isInstanceOfSatisfying(FieldBusinessException.class, e -> {
                    assertThat(e.getField()).isEqualTo("hmsConceptCode");
                    assertThat(e.getMessageKey()).isEqualTo(row[2]);
                });
        }
        verify(mappingRepository, never()).save(any());
    }

    @Test
    @DisplayName("every indicator, a listed disease and a plain ICD-10 code are accepted")
    void countedMappingsAreSaved() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(mappingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        for (Dhis2Indicators.Fixed fixed : Dhis2Indicators.Fixed.values()) {
            assertThatCode(() -> service.createMapping(hospitalId,
                mappingRequest(Dhis2Indicators.SYSTEM_INDICATOR, fixed.name()))).doesNotThrowAnyException();
        }
        assertThatCode(() -> service.createMapping(hospitalId,
            mappingRequest(Dhis2Indicators.SYSTEM_DISEASE, "MALARIA"))).doesNotThrowAnyException();
        assertThatCode(() -> service.createMapping(hospitalId,
            mappingRequest(Dhis2Indicators.SYSTEM_DIAGNOSIS, "J18.9"))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("an update is held to the same rule as a creation")
    void updateMappingMustNameSomethingCounted() {
        UUID mappingId = UUID.randomUUID();
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(mappingRepository.findById(mappingId)).thenReturn(Optional.of(mappingRow(hospitalId)));

        assertThatThrownBy(() -> service.updateMapping(mappingId, hospitalId,
            mappingRequest(Dhis2Indicators.SYSTEM_INDICATOR, "ADMISSIONS")))
            .isInstanceOf(FieldBusinessException.class);
        verify(mappingRepository, never()).save(any());
    }

    @Test
    @DisplayName("QA D898: an internal or plain-http base URL is refused on baseUrl and never saved")
    void upsertFacilityRefusesInternalBaseUrls() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        String[][] cases = {
            {"https://169.254.169.254/latest", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://localhost/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://10.0.0.5/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://192.168.1.20/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://127.0.0.1/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://[::1]/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://[fd00::1]/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://0.0.0.0/dhis", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"https://dhis.internal/api", "dhis2FacilityConfig.baseUrl.publicHostRequired"},
            {"http://93.184.216.34", "dhis2FacilityConfig.baseUrl.httpsRequired"},
            {"https://admin:pw@93.184.216.34", "dhis2FacilityConfig.baseUrl.credentials"},
        };
        for (String[] c : cases) {
            Dhis2FacilityConfigRequestDTO refused = request(c[0]);
            assertThatThrownBy(() -> service.upsertFacilityConfig(hospitalId, refused))
                .as(c[0])
                .isInstanceOf(FieldBusinessException.class)
                .hasFieldOrPropertyWithValue("field", "baseUrl")
                .hasFieldOrPropertyWithValue("messageKey", c[1]);
        }
        verify(facilityConfigRepository, never()).save(any());
        // A public HTTPS host is still accepted (the create/update tests save it).
        assertThatCode(() -> Dhis2ConfigServiceImpl.requireCallableBaseUrl(PUBLIC_URL + "/dhis"))
            .doesNotThrowAnyException();
    }

    @Test
    @DisplayName("upsertFacilityConfig throws ResourceNotFoundException on missing hospital")
    void upsertFacilityMissingHospital() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.upsertFacilityConfig(hospitalId, request()))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(facilityConfigRepository, never()).save(any());
    }

    @Test
    @DisplayName("createMapping persists a new mapping")
    void createMappingHappyPath() {
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(mappingRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.createMapping(hospitalId, mappingRequest());

        assertThat(dto.dhis2DataElementUid()).isEqualTo("DE000000049");
        verify(mappingRepository, times(1)).save(any());
    }

    @Test
    @DisplayName("updateMapping rejects cross-tenant edit")
    void updateMappingCrossTenantBlocked() {
        Dhis2DataElementMapping existing = mappingRow(UUID.randomUUID()); // different hospital
        UUID mappingId = UUID.randomUUID();
        existing.setId(mappingId);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(mappingRepository.findById(mappingId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() ->
            service.updateMapping(mappingId, hospitalId, mappingRequest()))
            .isInstanceOf(BusinessException.class)
            .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("dhis.mapping.otherOwner"));
        verify(mappingRepository, never()).save(any());
    }

    @Test
    @DisplayName("deleteMapping rejects cross-tenant delete")
    void deleteMappingCrossTenantBlocked() {
        Dhis2DataElementMapping existing = mappingRow(UUID.randomUUID());
        UUID mappingId = UUID.randomUUID();
        existing.setId(mappingId);
        when(mappingRepository.findById(mappingId)).thenReturn(Optional.of(existing));

        assertThatThrownBy(() -> service.deleteMapping(mappingId, hospitalId))
            .isInstanceOf(BusinessException.class);
        verify(mappingRepository, never()).delete(any());
    }

    @Test
    @DisplayName("listMappings returns paged DTOs")
    void listMappingsPaginated() {
        Page<Dhis2DataElementMapping> page = new PageImpl<>(java.util.List.of(mappingRow(hospitalId)));
        when(mappingRepository.findByHospital_IdAndDatasetUid(hospitalId, "DS00000DEFK",
            PageRequest.of(0, 20))).thenReturn(page);

        var result = service.listMappings(hospitalId, "DS00000DEFK", PageRequest.of(0, 20));

        assertThat(result.getContent()).hasSize(1);
        assertThat(result.getContent().get(0).datasetUid()).isEqualTo("DS00000DEFK");
    }

    private Dhis2FacilityConfig facility() {
        return Dhis2FacilityConfig.builder()
            .hospital(hospital)
            .baseUrl(PUBLIC_URL)
            .authMode(Dhis2AuthMode.PAT)
            .authSecretEnvVar("DHIS2_TOKEN")
            .defaultPeriodType(Dhis2PeriodType.MONTHLY)
            .active(true)
            .build();
    }

    private Dhis2FacilityConfigRequestDTO request() {
        return request(PUBLIC_URL);
    }

    private Dhis2FacilityConfigRequestDTO request(String baseUrl) {
        return request(baseUrl, "OU000000001");
    }

    private Dhis2FacilityConfigRequestDTO request(String baseUrl, String orgUnit) {
        return request(baseUrl, orgUnit, null);
    }

    private Dhis2FacilityConfigRequestDTO request(String baseUrl, String orgUnit, Boolean clear) {
        return new Dhis2FacilityConfigRequestDTO(
            baseUrl, Dhis2AuthMode.PAT, "DHIS2_TOKEN",
            Dhis2PeriodType.MONTHLY, "DS00000DEFK", orgUnit, clear, true);
    }

    private static Dhis2DataElementMappingRequestDTO mappingRequest(String system, String code) {
        return new Dhis2DataElementMappingRequestDTO(
            system, code, "DE000000049", null, Dhis2PeriodType.MONTHLY, "DS00000DEFK", true);
    }

    private Dhis2DataElementMappingRequestDTO mappingRequest() {
        return new Dhis2DataElementMappingRequestDTO(
            "http://hl7.org/fhir/sid/cvx", "49", "DE000000049", null,
            Dhis2PeriodType.MONTHLY, "DS00000DEFK", true);
    }

    private Dhis2DataElementMapping mappingRow(UUID hid) {
        Hospital h = new Hospital();
        h.setId(hid);
        return Dhis2DataElementMapping.builder()
            .hospital(h)
            .hmsConceptSystem("http://hl7.org/fhir/sid/cvx")
            .hmsConceptCode("49")
            .dhis2DataElementUid("DE000000049")
            .periodType(Dhis2PeriodType.MONTHLY)
            .datasetUid("DS00000DEFK")
            .active(true)
            .build();
    }
}
