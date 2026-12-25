package com.example.hms.service.impl;

import com.example.hms.enums.AuditEventType;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.MedicationCatalogItemMapper;
import com.example.hms.model.Hospital;
import com.example.hms.enums.MedicationCatalogScope;
import com.example.hms.enums.MedicationCatalogVersionStatus;
import com.example.hms.model.medication.FormularySnapshot;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.medication.MedicationCatalogVersion;
import com.example.hms.payload.dto.medication.MedicationCatalogVersionResponseDTO;
import com.example.hms.service.formulary.MedicationCatalogVersionService;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.medication.MedicationCatalogItemRequestDTO;
import com.example.hms.payload.dto.medication.MedicationCatalogItemResponseDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.RoleValidator;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MedicationCatalogItemServiceImplTest {

    @Mock private MedicationCatalogItemRepository catalogRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private MedicationCatalogItemMapper mapper;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private RoleValidator roleValidator;
    /** Go-live D2 (V385): the approval circuit; what it does with a proposal is MedicationCatalogVersionServiceTest's. */
    @Mock private MedicationCatalogVersionService versionService;

    @InjectMocks private MedicationCatalogItemServiceImpl service;

    private UUID hospitalId;
    private UUID itemId;
    private Hospital hospital;
    private MedicationCatalogItem item;
    private MedicationCatalogItemRequestDTO requestDTO;
    private MedicationCatalogItemResponseDTO responseDTO;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        itemId = UUID.randomUUID();

        hospital = new Hospital();
        ReflectionTestUtils.setField(hospital, "id", hospitalId);

        item = MedicationCatalogItem.builder()
                .nameFr("Paracétamol")
                .genericName("Paracetamol")
                .brandName("Doliprane")
                .form("Tablet")
                .strength("500")
                .strengthUnit("mg")
                .category("Analgesic")
                .active(true)
                .hospital(hospital)
                .build();
        ReflectionTestUtils.setField(item, "id", itemId);

        requestDTO = MedicationCatalogItemRequestDTO.builder()
                .nameFr("Paracétamol")
                .genericName("Paracetamol")
                .brandName("Doliprane")
                .form("Tablet")
                .strength("500")
                .strengthUnit("mg")
                .category("Analgesic")
                .hospitalId(hospitalId)
                .scope(MedicationCatalogScope.HOSPITAL)
                .active(true)
                .build();

        responseDTO = new MedicationCatalogItemResponseDTO();
        responseDTO.setId(itemId);
        responseDTO.setNameFr("Paracétamol");
    }

    // ── create ──

    /** Go-live D2 (V385): what a create proposes, as the version service receives it. */
    private FormularySnapshot proposedFor(Hospital expectedHospital) {
        ArgumentCaptor<FormularySnapshot> proposed = ArgumentCaptor.forClass(FormularySnapshot.class);
        if (expectedHospital == null) {
            verify(versionService).proposeNewEntry(isNull(), proposed.capture(), any());
        } else {
            verify(versionService).proposeNewEntry(same(expectedHospital), proposed.capture(), any());
        }
        return proposed.getValue();
    }

    private void theVersionServiceAcceptsTheProposal() {
        MedicationCatalogVersion version = new MedicationCatalogVersion();
        when(versionService.proposeNewEntry(any(), any(), any())).thenReturn(version);
        when(versionService.toDto(version)).thenReturn(MedicationCatalogVersionResponseDTO.builder()
            .status(MedicationCatalogVersionStatus.PENDING_APPROVAL).build());
    }

    @Test
    void create_proposesAVersion_andWritesNothingToTheCatalogue() {
        // Go-live D2 (V385): a hospital admin's new entry is a proposal; the catalogue row is the approval's.
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.hasAnyAuthority("ROLE_HOSPITAL_ADMIN")).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        theVersionServiceAcceptsTheProposal();
        requestDTO.setChangeReason("Ajout au formulaire");

        MedicationCatalogVersionResponseDTO result = service.create(requestDTO);

        assertThat(result.getStatus()).isEqualTo(MedicationCatalogVersionStatus.PENDING_APPROVAL);
        FormularySnapshot proposed = proposedFor(hospital);
        assertThat(proposed.nameFr()).isEqualTo("Paracétamol");
        assertThat(proposed.strength()).isEqualTo("500");
        verify(versionService).proposeNewEntry(any(), any(), eq("Ajout au formulaire"));
        verify(catalogRepository, never()).save(any());
    }

    @Test
    void create_hospitalNotFound_throws() {
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(requestDTO))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── create — V95 platform-catalog scope ──

    /**
     * Regression for the dev 400 reported on 2026-05-10: super-admin posted
     * a medication payload without {@code hospitalId}. After V95 that is a
     * global / platform / LNME entry: the proposal names no hospital.
     */
    @Test
    void create_asSuperAdmin_withoutHospitalId_proposesAPlatformEntry() {
        MedicationCatalogItemRequestDTO global = MedicationCatalogItemRequestDTO.builder()
                .nameFr("Amoxicilline")
                .genericName("Amoxicillin")
                .atcCode("J01CA04")
                .rxnormCode("112233")
                .scope(MedicationCatalogScope.NATIONAL)
                .active(true)
                .build(); // no hospitalId

        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        theVersionServiceAcceptsTheProposal();

        service.create(global);

        assertThat(proposedFor(null).atcCode()).isEqualTo("J01CA04");
        // And we must NOT have looked up a hospital — there's no UUID to look up.
        verify(hospitalRepository, never()).findById(any());
        verify(catalogRepository, never()).save(any());
    }

    /**
     * Guard: a hospital admin (not super-admin) cannot mint a platform/global
     * entry by omitting hospitalId. Catalog governance stays with super-admin.
     */
    @Test
    void create_asHospitalAdmin_withoutHospitalId_defaultsToActingHospital() {
        // D34: the portal form never sends hospitalId; the admin's entry goes to
        // the hospital they act for, never to the global catalog.
        MedicationCatalogItemRequestDTO noHospital = MedicationCatalogItemRequestDTO.builder()
                .nameFr("Amoxicilline")
                .genericName("Amoxicillin")
                .scope(MedicationCatalogScope.HOSPITAL)
                .build();
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.hasAnyAuthority("ROLE_HOSPITAL_ADMIN")).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        theVersionServiceAcceptsTheProposal();

        service.create(noHospital);

        assertThat(proposedFor(hospital).nameFr()).isEqualTo("Amoxicilline");
    }

    @Test
    void create_asHospitalAdmin_withoutHospitalIdOrScope_throws() {
        MedicationCatalogItemRequestDTO global = MedicationCatalogItemRequestDTO.builder()
                .nameFr("Amoxicilline")
                .genericName("Amoxicillin")
                .scope(MedicationCatalogScope.HOSPITAL)
                .build();
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.hasAnyAuthority("ROLE_HOSPITAL_ADMIN")).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);

        assertThatThrownBy(() -> service.create(global))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("catalog.hospital.required"))
                .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("catalog.hospital.required"));
        verify(catalogRepository, never()).save(any());
    }

    /**
     * Guard: a hospital admin cannot insert a medication into <em>another</em>
     * hospital's catalog. The hospitalId in the request must match their JWT
     * scope. Without this check, a Hospital A admin could mutate Hospital B's
     * formulary by setting {@code hospitalId} in the body — a cross-tenant
     * write that bypasses the JWT's hospital binding.
     */
    @Test
    void create_asHospitalAdmin_withForeignHospitalId_throws() {
        UUID foreignHospitalId = UUID.randomUUID();
        Hospital foreign = new Hospital();
        ReflectionTestUtils.setField(foreign, "id", foreignHospitalId);

        MedicationCatalogItemRequestDTO foreignReq = MedicationCatalogItemRequestDTO.builder()
                .nameFr("X")
                .genericName("X")
                .hospitalId(foreignHospitalId)
                .scope(MedicationCatalogScope.HOSPITAL)
                .build();

        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.hasAnyAuthority("ROLE_HOSPITAL_ADMIN")).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId); // NOT foreign
        when(hospitalRepository.findClinicalById(foreignHospitalId)).thenReturn(Optional.of(foreign));

        assertThatThrownBy(() -> service.create(foreignReq))
                .isInstanceOf(com.example.hms.exception.BusinessException.class)
                .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("catalog.hospital.otherOwner"));
        verify(catalogRepository, never()).save(any());
    }

    /**
     * Super-admin may still create hospital-scoped entries by supplying an
     * explicit hospitalId. This is a useful escape hatch for adding a SKU
     * that only one site stocks.
     */
    @Test
    void create_asSuperAdmin_withExplicitHospitalId_proposesItForThatHospital() {
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        theVersionServiceAcceptsTheProposal();

        service.create(requestDTO);

        assertThat(proposedFor(hospital).genericName()).isEqualTo("Paracetamol");
    }

    // ── create — QA r82 D5150 / D5156: the scope is the author's explicit choice ──

    private MedicationCatalogItemRequestDTO amoxicillin(MedicationCatalogScope scope) {
        return MedicationCatalogItemRequestDTO.builder()
                .nameFr("Amoxicilline")
                .genericName("Amoxicillin")
                .scope(scope)
                .changeReason("Ajout")
                .build();
    }

    @Test
    void create_withNoScope_isRefusedOnTheScopeField_andNothingIsInferred() {
        assertThatThrownBy(() -> service.create(amoxicillin(null)))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(error -> assertThat(error).extracting("field").isEqualTo("scope"))
                .satisfies(error -> assertThat(error).extracting("messageKey")
                    .isEqualTo("medication.catalog.scope.required"));
        verify(versionService, never()).proposeNewEntry(any(), any(), any());
    }

    @Test
    void create_aSuperAdminPinnedToAHospital_whoChoosesTheHospital_proposesItForThatHospital_notNationally() {
        // QA r82 D5150: pinned to hospital A with no hospitalId in the body, the entry became a national proposal.
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        theVersionServiceAcceptsTheProposal();

        service.create(amoxicillin(MedicationCatalogScope.HOSPITAL));

        assertThat(proposedFor(hospital).nameFr()).isEqualTo("Amoxicilline");
        verify(versionService, never()).proposeNewEntry(isNull(), any(), any());
    }

    @Test
    void create_aSuperAdminPinnedToAHospital_whoChoosesTheNationalList_proposesANationalEntry() {
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        theVersionServiceAcceptsTheProposal();

        service.create(amoxicillin(MedicationCatalogScope.NATIONAL));

        assertThat(proposedFor(null).nameFr()).isEqualTo("Amoxicilline");
        verify(hospitalRepository, never()).findClinicalById(any());
    }

    @Test
    void create_aSuperAdminInGlobalView_whoChoosesAHospital_mustNameIt() {
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(null);

        assertThatThrownBy(() -> service.create(amoxicillin(MedicationCatalogScope.HOSPITAL)))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(error -> assertThat(error).extracting("field").isEqualTo("hospitalId"))
                .satisfies(error -> assertThat(error).extracting("messageKey").isEqualTo("catalog.hospital.required"));
        verify(versionService, never()).proposeNewEntry(any(), any(), any());
    }

    @Test
    void create_aHospitalPharmacistsNationalProposal_namesNoHospital() {
        // QA r82 D5156: a hospital may propose for the national list; a platform administrator decides it.
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        theVersionServiceAcceptsTheProposal();

        service.create(amoxicillin(MedicationCatalogScope.NATIONAL));

        assertThat(proposedFor(null).nameFr()).isEqualTo("Amoxicilline");
        verify(hospitalRepository, never()).findClinicalById(any());
    }

    @Test
    void create_aPharmacistAddingToTheHospitalsOwnCatalogue_isToldWhoDoes() {
        // QA r82 D5156: the pharmacist proposes for the national list; the hospital's own catalogue is its admin's.
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.hasAnyAuthority("ROLE_HOSPITAL_ADMIN")).thenReturn(false);

        assertThatThrownBy(() -> service.create(amoxicillin(MedicationCatalogScope.HOSPITAL)))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
        verify(versionService, never()).proposeNewEntry(any(), any(), any());
    }

    @Test
    void create_aNationalProposal_thatNamesAHospital_isRefused() {
        MedicationCatalogItemRequestDTO named = amoxicillin(MedicationCatalogScope.NATIONAL);
        named.setHospitalId(hospitalId);

        assertThatThrownBy(() -> service.create(named))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .satisfies(error -> assertThat(error).extracting("messageKey")
                    .isEqualTo("medication.catalog.scope.nationalHasNoHospital"));
        verify(versionService, never()).proposeNewEntry(any(), any(), any());
    }

    // ── getById ──

    @Test
    void getById_success() {
        when(catalogRepository.findByIdAndHospital_Id(itemId, hospitalId))
                .thenReturn(Optional.of(item));
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        MedicationCatalogItemResponseDTO result = service.getById(itemId, hospitalId);

        assertThat(result.getId()).isEqualTo(itemId);
    }

    @Test
    void getById_notFound_throws() {
        when(catalogRepository.findByIdAndHospital_Id(itemId, hospitalId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.getById(itemId, hospitalId))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    // ── listByHospital ──

    @Test
    void listByHospital_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MedicationCatalogItem> page = new PageImpl<>(List.of(item));
        when(catalogRepository.findActivePage(hospitalId, pageable)).thenReturn(page);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        Page<MedicationCatalogItemResponseDTO> result = service.listByHospital(hospitalId, pageable);

        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    // ── search ──

    @Test
    void search_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MedicationCatalogItem> page = new PageImpl<>(List.of(item));
        when(catalogRepository.searchByHospital(hospitalId, "Para", pageable)).thenReturn(page);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        Page<MedicationCatalogItemResponseDTO> result = service.search(hospitalId, "Para", pageable);

        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    // ── listByDispensingClass (QA r117) ──

    @Test
    void listByDispensingClass_narrowsWithinTheOwnerAndTheSearch() {
        Pageable pageable = PageRequest.of(0, 10);
        var unclassified = com.example.hms.enums.MedicationDispensingClass.UNCLASSIFIED;
        when(catalogRepository.searchActiveByDispensingClass(hospitalId, unclassified, "NATIONAL", "Para", pageable))
            .thenReturn(new PageImpl<>(List.of(item)));
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        Page<MedicationCatalogItemResponseDTO> result = service.listByDispensingClass(hospitalId, unclassified,
            com.example.hms.enums.MedicationCatalogScope.NATIONAL, "Para", pageable);

        assertThat(result.getContent()).containsExactly(responseDTO);
    }

    @Test
    void listByDispensingClass_withNoOwnerAndNoSearchListsTheWholeScope() {
        Pageable pageable = PageRequest.of(0, 10);
        var unclassified = com.example.hms.enums.MedicationDispensingClass.UNCLASSIFIED;
        // No owner is passed on as none (the repository reads it as « any »), never as a made-up one.
        when(catalogRepository.searchActiveByDispensingClass(hospitalId, unclassified, null, null, pageable))
            .thenReturn(new PageImpl<>(List.of(item)));
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        assertThat(service.listByDispensingClass(hospitalId, unclassified, null, null, pageable).getContent())
            .containsExactly(responseDTO);
    }

    // ── listByCategory ──

    @Test
    void listByCategory_globalViewListsEveryTenant() {
        // Review of #975: a null scope (verified super-admin, no hospital pinned) is the whole platform.
        Pageable pageable = PageRequest.of(0, 20);
        when(catalogRepository.findByCategoryAndActiveTrue("Analgesic", pageable))
                .thenReturn(new PageImpl<>(List.of()));

        assertThat(service.listByCategory(null, "Analgesic", pageable).getContent()).isEmpty();
        verify(catalogRepository).findByCategoryAndActiveTrue("Analgesic", pageable);
    }

    @Test
    void listByCategory_returnsPage() {
        Pageable pageable = PageRequest.of(0, 10);
        Page<MedicationCatalogItem> page = new PageImpl<>(List.of(item));
        when(catalogRepository.findByHospital_IdAndCategoryAndActiveTrue(hospitalId, "Analgesic", pageable))
                .thenReturn(page);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        Page<MedicationCatalogItemResponseDTO> result = service.listByCategory(hospitalId, "Analgesic", pageable);

        assertThat(result.getTotalElements()).isEqualTo(1);
    }

    // ── update ──

    @Test
    void update_success() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        MedicationCatalogItemResponseDTO result = service.update(itemId, requestDTO);

        assertThat(result.getNameFr()).isEqualTo("Paracétamol");
        verify(catalogRepository).save(item);
    }

    // ── Go-live D2 (V385): what prescribing and dispensing read is never edited in place ──

    @Test
    void update_aChangeOfStrength_isProposed_andTheRowKeepsTheStrengthInForce() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);
        requestDTO.setStrength("1000");
        requestDTO.setControlled(true);
        requestDTO.setChangeReason("Nouveau dosage référencé");

        service.update(itemId, requestDTO);

        ArgumentCaptor<FormularySnapshot> proposed = ArgumentCaptor.forClass(FormularySnapshot.class);
        verify(versionService).proposeFormulary(same(item), proposed.capture(), eq("Nouveau dosage référencé"));
        assertThat(proposed.getValue().strength()).isEqualTo("1000");
        assertThat(proposed.getValue().controlled()).isTrue();
        // The row prescribing and dispensing read is untouched until the approval.
        assertThat(item.getStrength()).isEqualTo("500");
        assertThat(item.isControlled()).isFalse();
    }

    @Test
    void update_aChangeOfDispensingClass_isProposed_andTheRowStaysUnclassified_untilApproved() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);
        requestDTO.setDispensingClass(com.example.hms.enums.MedicationDispensingClass.PRESCRIPTION_ONLY);
        requestDTO.setChangeReason("Liste I");

        service.update(itemId, requestDTO);

        ArgumentCaptor<FormularySnapshot> proposed = ArgumentCaptor.forClass(FormularySnapshot.class);
        verify(versionService).proposeFormulary(same(item), proposed.capture(), eq("Liste I"));
        assertThat(proposed.getValue().dispensingClass())
            .isEqualTo(com.example.hms.enums.MedicationDispensingClass.PRESCRIPTION_ONLY);
        assertThat(item.getDispensingClass()).isEqualTo(com.example.hms.enums.MedicationDispensingClass.UNCLASSIFIED);
    }

    @Test
    void update_thatLeavesTheDispensingClassOut_keepsTheClassInForce_withNoVersion() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);
        item.setDispensingClass(com.example.hms.enums.MedicationDispensingClass.PRESCRIPTION_ONLY);
        requestDTO.setDispensingClass(null);

        service.update(itemId, requestDTO);

        verify(versionService, never()).proposeFormulary(any(), any(), any());
        assertThat(item.getDispensingClass())
            .isEqualTo(com.example.hms.enums.MedicationDispensingClass.PRESCRIPTION_ONLY);
    }

    @Test
    void update_ofTheDescriptionAndCategoryOnly_isSavedAtOnce_withNoVersion() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);
        requestDTO.setDescription("Antalgique de palier 1");
        requestDTO.setCategory("Antalgique");
        requestDTO.setEssentialList(true);

        service.update(itemId, requestDTO);

        verify(versionService, never()).proposeFormulary(any(), any(), any());
        assertThat(item.getDescription()).isEqualTo("Antalgique de palier 1");
        assertThat(item.getCategory()).isEqualTo("Antalgique");
        assertThat(item.isEssentialList()).isTrue();
    }

    @Test
    void update_thatWithdrawsTheEntry_takesEffectAtOnce_andIsAudited() {
        // A recalled medicine does not wait for a second person; putting it back does.
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);
        requestDTO.setActive(false);
        requestDTO.setChangeReason("Rappel de lot");

        service.update(itemId, requestDTO);

        assertThat(item.isActive()).isFalse();
        // QA D4190: the withdrawal is a line of the entry's history, with its reason.
        verify(versionService).recordWithdrawal(item, "Rappel de lot", "changeReason");
        verify(versionService, never()).proposeFormulary(any(), any(), any());
        ArgumentCaptor<AuditEventRequestDTO> row = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(row.capture());
        assertThat(row.getValue().getEventType()).isEqualTo(AuditEventType.MEDICATION_DEACTIVATED);
    }

    @Test
    void update_thatPutsAWithdrawnEntryBack_isProposed_andTheEntryStaysWithdrawn() {
        item.deactivate();
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);
        requestDTO.setChangeReason("Rappel de lot levé");

        service.update(itemId, requestDTO);

        ArgumentCaptor<FormularySnapshot> proposed = ArgumentCaptor.forClass(FormularySnapshot.class);
        verify(versionService).proposeFormulary(same(item), proposed.capture(), eq("Rappel de lot levé"));
        assertThat(proposed.getValue().active()).isTrue();
        assertThat(item.isActive()).isFalse();
    }

    @Test
    void requestFormularyApproval_submitsTheEntryAsItStands() {
        actingAtTheItemsHospital();
        when(mapper.toResponseDTO(item)).thenReturn(responseDTO);

        service.requestFormularyApproval(itemId, "Revue du formulaire à la mise en service");

        ArgumentCaptor<FormularySnapshot> proposed = ArgumentCaptor.forClass(FormularySnapshot.class);
        verify(versionService).proposeFormulary(same(item), proposed.capture(),
            eq("Revue du formulaire à la mise en service"));
        assertThat(proposed.getValue().clinicalDifferences(FormularySnapshot.of(item))).isEmpty();
        verify(catalogRepository, never()).save(any());
    }

    @Test
    void requestFormularyApproval_ofAnotherHospitalsEntry_isNotFound() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.requestFormularyApproval(itemId, "x"))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(versionService, never()).proposeFormulary(any(), any(), any());
    }

    // Policy 2026-11-20 (provisional): a medicine's sensitive category.

    @Test
    void update_setsTheSensitiveCategory_andAuditsIt() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        requestDTO.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);

        service.update(itemId, requestDTO);

        assertThat(item.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
        org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> audit =
            org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType())
            .isEqualTo(com.example.hms.enums.AuditEventType.CONFIGURATION_CHANGED);
        assertThat(audit.getValue().getEventDescription()).contains("from null to HIV").doesNotContain("Paracétamol");
    }

    @Test
    void update_leftOut_keepsTheSensitiveCategory_andOnlyTheExplicitClearRemovesIt() {
        item.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);

        // The full-replace edit carries no category: the tag must survive it.
        service.update(itemId, requestDTO);
        assertThat(item.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
        verify(auditEventLogService, never()).logEvent(any());

        requestDTO.setClearSensitivityCategory(true);
        service.update(itemId, requestDTO);
        assertThat(item.getSensitivityCategory()).isNull();
        verify(auditEventLogService).logEvent(any());
    }

    @Test
    void update_notFound_throws() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.update(itemId, requestDTO))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    /** A hospital admin acting at the hospital that owns {@link #item}. */
    private void actingAtTheItemsHospital() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
    }

    // ── r66 D2901: the hospital of a catalogue write is the acting hospital, never a request field ──

    @Test
    void update_withNoHospitalInTheBody_savesAtTheActingHospital_andTheSensitiveTagRoundTrips() {
        // What the portal's editor sends: no hospitalId. Every save answered 404 since the editor shipped.
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(mapper.toResponseDTO(item)).thenAnswer(call -> new MedicationCatalogItemMapper().toResponseDTO(item));
        requestDTO.setHospitalId(null);
        requestDTO.setSensitivityCategory(com.example.hms.enums.SensitivityCategory.HIV);

        MedicationCatalogItemResponseDTO saved = service.update(itemId, requestDTO);

        assertThat(saved.getSensitivityCategory()).isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
        assertThat(saved.getHospitalId()).isEqualTo(hospitalId);
        verify(catalogRepository).save(item);
        verify(auditEventLogService).logEvent(any());

        // The next edit carries no category (unchanged in the editor): the tag stays, read back as HIV.
        requestDTO.setSensitivityCategory(null);
        assertThat(service.update(itemId, requestDTO).getSensitivityCategory())
            .isEqualTo(com.example.hms.enums.SensitivityCategory.HIV);
    }

    @Test
    void update_anotherHospitalsEntry_isNotFound_evenWhenTheBodyNamesItsHospital() {
        // The lookup used the body's hospital as given: an admin of B naming A edited A's formulary.
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.update(itemId, requestDTO))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(catalogRepository, never()).save(any());
    }

    @Test
    void update_aHospitalIdThatIsNotTheEntrys_isNotFound() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        requestDTO.setHospitalId(UUID.randomUUID());

        assertThatThrownBy(() -> service.update(itemId, requestDTO))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(catalogRepository, never()).save(any());
    }

    @Test
    void update_aPlatformEntry_isTheSuperAdminsOnly_andAHospitalAdminIsToldWhy() {
        item.setHospital(null);
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        requestDTO.setHospitalId(null);

        assertThatThrownBy(() -> service.update(itemId, requestDTO))
            .isInstanceOf(com.example.hms.exception.BusinessException.class)
            .hasMessage("medication.catalog.platformEntry");
        verify(catalogRepository, never()).save(any());

        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        service.update(itemId, requestDTO);
        verify(catalogRepository).save(item);
    }

    @Test
    void update_aSuperAdminInGlobalView_editsAHospitalsEntryWithoutNamingTheHospital() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        requestDTO.setHospitalId(null);

        service.update(itemId, requestDTO);

        verify(catalogRepository).save(item);
    }

    @Test
    void update_aSuperAdminPinnedToAnotherHospital_doesNotReachThisHospitalsEntryByItsId() {
        // Review of #1250: the super-admin bypass ignored the pin. Acting at hospital B, the id of
        // hospital A's entry is "not found", for an edit and for a deactivation.
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());
        requestDTO.setHospitalId(null);

        assertThatThrownBy(() -> service.update(itemId, requestDTO))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.deactivate(itemId, null, "Rappel de lot"))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(catalogRepository, never()).save(any());
        assertThat(item.isActive()).isTrue();

        // Pinned to the entry's own hospital, the super-admin edits it.
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        service.update(itemId, requestDTO);
        verify(catalogRepository).save(item);
    }

    @Test
    void update_aPlatformEntry_isEditedByASuperAdminPinnedToAHospital() {
        // A platform entry is in every hospital's list: the pin does not hide it from the platform admin.
        item.setHospital(null);
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(true);
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        requestDTO.setHospitalId(null);

        service.update(itemId, requestDTO);

        verify(catalogRepository).save(item);
        verify(roleValidator, never()).requireActiveHospitalId();
    }

    @Test
    void deactivate_withNoHospitalSent_actsAtTheActingHospital() {
        // The portal sends no hospitalId on DELETE either.
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);

        service.deactivate(itemId, null, "Rappel de lot");

        assertThat(item.isActive()).isFalse();
        // Review F1 (#1360): the row is read under its lock, so an approval being applied lands first or waits.
        verify(catalogRepository).findLockedById(itemId);
        verify(catalogRepository, never()).findById(any());
    }

    @Test
    void deactivate_anotherHospitalsEntry_isNotFound() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.of(item));
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(false);
        when(roleValidator.requireActiveHospitalId()).thenReturn(UUID.randomUUID());

        assertThatThrownBy(() -> service.deactivate(itemId, null, "Rappel de lot"))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(item.isActive()).isTrue();
    }

    // ── deactivate ──

    @Test
    void deactivate_success() {
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);

        service.deactivate(itemId, hospitalId, "Rappel de lot");

        assertThat(item.isActive()).isFalse();
        verify(catalogRepository).save(item);
    }

    @Test
    void deactivate_emitsMedicationDeactivatedAuditEvent() {
        // P-04: formulary deactivation must produce a distinct audit event so admin
        // actions are queryable independently of routine catalog edits.
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);

        service.deactivate(itemId, hospitalId, "Rappel de lot");

        ArgumentCaptor<AuditEventRequestDTO> captor = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(captor.capture());
        AuditEventRequestDTO logged = captor.getValue();
        assertThat(logged.getEventType()).isEqualTo(AuditEventType.MEDICATION_DEACTIVATED);
        assertThat(logged.getResourceId()).isEqualTo(itemId.toString());
        assertThat(logged.getEntityType()).isEqualTo("MEDICATION_CATALOG_ITEM");
    }

    @Test
    void deactivate_writesTheWithdrawalOnTheEntrysHistory_withItsReason_beforeTheRowIsDeactivated() {
        // QA D4190 (r81): who withdrew it, when and why. It asked no reason and left no line.
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);
        when(versionService.recordWithdrawal(any(), any(), any())).thenAnswer(call -> {
            assertThat(((MedicationCatalogItem) call.getArgument(0)).isActive())
                .as("the history line is written from the entry still in force").isTrue();
            return null;
        });

        service.deactivate(itemId, hospitalId, "Rappel de lot");

        verify(versionService).recordWithdrawal(item, "Rappel de lot", "reason");
        assertThat(item.isActive()).isFalse();
    }

    @Test
    void deactivate_withoutAReason_isRefused_andTheEntryStaysInTheCatalogue() {
        actingAtTheItemsHospital();
        when(versionService.recordWithdrawal(any(), any(), any())).thenThrow(
            new com.example.hms.exception.FieldBusinessException("reason", "medication.catalog.withdrawal.reasonRequired"));

        assertThatThrownBy(() -> service.deactivate(itemId, hospitalId, " "))
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "reason");
        assertThat(item.isActive()).isTrue();
        verify(catalogRepository, never()).save(any());
    }

    @Test
    void deactivate_ofAnEntryAlreadyWithdrawn_writesNoSecondLine() {
        item.deactivate();
        actingAtTheItemsHospital();
        when(catalogRepository.save(any(MedicationCatalogItem.class))).thenReturn(item);

        service.deactivate(itemId, hospitalId, null);

        verify(versionService, never()).recordWithdrawal(any(), any(), any());
    }

    @Test
    void deactivate_notFound_throws() {
        when(catalogRepository.findLockedById(itemId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.deactivate(itemId, hospitalId, "Rappel de lot"))
                .isInstanceOf(ResourceNotFoundException.class);
    }
}
