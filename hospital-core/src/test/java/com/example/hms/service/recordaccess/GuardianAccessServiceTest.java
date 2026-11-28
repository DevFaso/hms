package com.example.hms.service.recordaccess;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.IdentityDocumentType;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ConflictException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessGrantRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessOverviewDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRefusalRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianSharingReopenRequestDTO;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRecordSharingOptOutRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.support.AccountIdentifierLookup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * QA D4803 (r82): the desk gives a parent or the legal guardian access to a minor's record after an in-person
 * check, records a refusal, withdraws an access and re-opens sharing with the parent present.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("D4803: a minor's family access and sharing, managed at the desk")
class GuardianAccessServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 28);

    @Mock private PatientRepository patientRepository;
    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private PatientProxyRepository patientProxyRepository;
    @Mock private PatientRecordSharingOptOutRepository optOutRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private AccountIdentifierLookup accountLookup;
    @Mock private RecordSharingOptOutService optOutService;
    @Mock private AuditEventLogService auditEventLogService;

    private GuardianAccessService service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID deskUserId = UUID.randomUUID();
    private Patient child;
    private User mother;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        MinorPortalRightsGuard rights = new MinorPortalRightsGuard(auditEventLogService, clock);
        service = new GuardianAccessService(patientRepository, registrationRepository, patientProxyRepository,
            optOutRepository, assignmentRepository, hospitalRepository, accountLookup, optOutService, rights,
            auditEventLogService, clock);
        HospitalContextHolder.setContext(HospitalContext.builder().activeHospitalId(hospitalId).build());

        child = patient(9);
        mother = patientAccount("awa.mere");
        when(patientRepository.findByIdUnscoped(child.getId())).thenReturn(Optional.of(child));
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(child.getId(), hospitalId))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));
        when(accountLookup.find(eq("awa.mere"), anyString())).thenReturn(Optional.of(mother));
        when(patientProxyRepository.save(any(PatientProxy.class))).thenAnswer(inv -> {
            PatientProxy saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(new Hospital()));
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    @Test
    @DisplayName("a parent checked in person gets a verified grant: relationship, document, who checked it")
    void theDeskGivesAVerifiedGrant() {
        ArgumentCaptor<PatientProxy> saved = ArgumentCaptor.forClass(PatientProxy.class);

        GuardianAccessOverviewDTO overview = service.grant(child.getId(), grantRequest(GuardianRelationship.MOTHER),
            deskUserId, false);

        verify(patientProxyRepository).save(saved.capture());
        PatientProxy grant = saved.getValue();
        assertThat(grant.getProxyUser()).isSameAs(mother);
        assertThat(grant.getGrantorPatient()).isSameAs(child);
        assertThat(grant.getStatus()).isEqualTo(ProxyStatus.ACTIVE);
        assertThat(grant.getRelationship()).isEqualTo(ProxyRelationship.PARENT);
        assertThat(grant.getGuardianRelationship()).isEqualTo(GuardianRelationship.MOTHER);
        assertThat(grant.getVerificationDocumentType()).isEqualTo(IdentityDocumentType.BIRTH_CERTIFICATE);
        assertThat(grant.getVerificationDocumentReference()).isEqualTo("AN-2017-0042");
        assertThat(grant.getRelationshipVerifiedByUserId()).isEqualTo(deskUserId);
        assertThat(grant.getRelationshipVerifiedAt()).isNotNull();
        assertThat(grant.getGrantedByStaffUserId()).isEqualTo(deskUserId);
        assertThat(grant.getGrantedAtHospitalId()).isEqualTo(hospitalId);
        assertThat(grant.isVerifiedParentOrGuardian()).isTrue();
        // Restricted categories stay with the record filter: the grant names no tuberculosis scope.
        assertThat(grant.getPermissions()).isEqualTo("ALL");
        assertThat(overview.minor()).isTrue();
        assertThat(overview.ageBand()).isEqualTo("UNDER_13");

        AuditEventRequestDTO audit = auditOf(AuditEventType.GUARDIAN_ACCESS_GRANTED);
        assertThat(audit.getUserId()).isEqualTo(deskUserId);
        assertThat(audit.getHospitalId()).isEqualTo(hospitalId);
        assertThat(String.valueOf(audit.getDetails())).doesNotContain("AN-2017-0042");
    }

    @Test
    @DisplayName("a legal guardian is recorded as LEGAL_GUARDIAN on the grant")
    void aLegalGuardianKeepsItsRelationship() {
        service.grant(child.getId(), grantRequest(GuardianRelationship.LEGAL_GUARDIAN), deskUserId, false);

        ArgumentCaptor<PatientProxy> saved = ArgumentCaptor.forClass(PatientProxy.class);
        verify(patientProxyRepository).save(saved.capture());
        assertThat(saved.getValue().getRelationship()).isEqualTo(ProxyRelationship.LEGAL_GUARDIAN);
    }

    @Test
    @DisplayName("an adult's access is the adult's own: the desk path refuses an adult patient")
    void anAdultIsRefused() {
        child.setDateOfBirth(TODAY.minusYears(18));

        assertThatThrownBy(() -> service.grant(child.getId(), grantRequest(GuardianRelationship.MOTHER), deskUserId,
            false))
            .isInstanceOf(BusinessException.class).hasMessageContaining("guardianAccess.notMinor");
        verify(patientProxyRepository, never()).save(any());
    }

    @Test
    @DisplayName("a patient not registered at the acting hospital answers as an unknown one")
    void aPatientOfAnotherHospitalIsUnknown() {
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(child.getId(), hospitalId))
            .thenReturn(Optional.empty());
        UUID childId = child.getId();

        assertThatThrownBy(() -> service.overview(childId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.grant(childId, grantRequest(GuardianRelationship.MOTHER), deskUserId, false))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    @DisplayName("a super-admin's global view acts at no hospital: refused")
    void aGlobalViewIsRefused() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        UUID childId = child.getId();

        assertThatThrownBy(() -> service.overview(childId)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("an identifier that names no usable patient-portal account is one answer on the holder field")
    void anUnknownOrStaffOnlyHolderIsOneAnswer() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        User staffOnly = account("nurse.only", "ROLE_NURSE");
        when(accountLookup.find(eq("nurse.only"), anyString())).thenReturn(Optional.of(staffOnly));
        UUID childId = child.getId();

        for (String identifier : List.of("nobody", "nurse.only")) {
            GuardianAccessGrantRequestDTO request = new GuardianAccessGrantRequestDTO(identifier,
                GuardianRelationship.FATHER, IdentityDocumentType.NATIONAL_ID_CARD, "B1234567", true);
            assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
                .isInstanceOf(FieldBusinessException.class)
                .hasMessageContaining("guardianAccess.holderNotFound");
        }
    }

    @Test
    @DisplayName("nobody gives or verifies an access for themselves, and the patient's own account is not a parent")
    void ownAndPatientAccountsAreRefused() {
        UUID childId = child.getId();
        assertThatThrownBy(() -> service.grant(childId, grantRequest(GuardianRelationship.MOTHER), mother.getId(),
            false)).isInstanceOf(AccessDeniedException.class);

        child.setUser(mother);
        assertThatThrownBy(() -> service.grant(childId, grantRequest(GuardianRelationship.MOTHER), deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).hasMessageContaining("guardianAccess.holderIsPatient");
    }

    @Test
    @DisplayName("a restricted chart: the desk is refused, a hospital admin may give the access")
    void aRestrictedChartIsTheAdminsOnly() {
        child.setChartRestricted(true);
        UUID childId = child.getId();

        assertThatThrownBy(() -> service.grant(childId, grantRequest(GuardianRelationship.MOTHER), deskUserId, false))
            .isInstanceOf(AccessDeniedException.class);
        service.grant(childId, grantRequest(GuardianRelationship.MOTHER), deskUserId, true);
        verify(patientProxyRepository).save(any(PatientProxy.class));
    }

    @Test
    @DisplayName("a verified grant held already is a conflict; an unverified one is verified in place")
    void anExistingGrantIsVerifiedOnceOnly() {
        PatientProxy existing = PatientProxy.builder().grantorPatient(child).proxyUser(mother)
            .relationship(ProxyRelationship.PARENT).status(ProxyStatus.ACTIVE).permissions("VIEW_APPOINTMENTS")
            .build();
        existing.setId(UUID.randomUUID());
        existing.setCreatedAt(LocalDateTime.of(2026, 1, 5, 9, 0));
        when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(child.getId(), mother.getId(),
            ProxyStatus.ACTIVE)).thenReturn(Optional.of(existing));

        service.grant(child.getId(), grantRequest(GuardianRelationship.MOTHER), deskUserId, false);

        assertThat(existing.isVerifiedParentOrGuardian()).isTrue();
        assertThat(existing.getGrantedByStaffUserId()).isEqualTo(deskUserId);
        assertThat(existing.getPermissions()).as("what the holder was given is kept").isEqualTo("VIEW_APPOINTMENTS");
        assertThat(((Map<?, ?>) auditOf(AuditEventType.GUARDIAN_ACCESS_GRANTED).getDetails())
            .get("verifiedExistingGrant")).isEqualTo(true);

        UUID childId = child.getId();
        assertThatThrownBy(() -> service.grant(childId, grantRequest(GuardianRelationship.MOTHER), deskUserId, false))
            .isInstanceOf(ConflictException.class).hasMessageContaining("guardianAccess.alreadyGranted");
    }

    @Test
    @DisplayName("a refusal grants nothing and is audited with its reason code")
    void aRefusalIsAudited() {
        service.refuse(child.getId(), new GuardianAccessRefusalRequestDTO(GuardianRelationship.FATHER,
            GuardianAccessRefusalRequestDTO.Reason.DOCUMENT_DOES_NOT_MATCH), deskUserId);

        verify(patientProxyRepository, never()).save(any());
        AuditEventRequestDTO audit = auditOf(AuditEventType.GUARDIAN_ACCESS_REFUSED);
        assertThat(audit.getStatus()).isEqualTo(AuditStatus.FAILURE);
        assertThat(((Map<?, ?>) audit.getDetails()).get("reason")).isEqualTo("DOCUMENT_DOES_NOT_MATCH");
    }

    @Test
    @DisplayName("staff withdraw any access to the minor's record, a verified guardian's included, with a reason")
    void theDeskWithdrawsAnAccess() {
        PatientProxy verified = PatientProxy.builder().grantorPatient(child).proxyUser(mother)
            .relationship(ProxyRelationship.PARENT).status(ProxyStatus.ACTIVE).permissions("ALL")
            .relationshipVerifiedAt(LocalDateTime.of(2026, 3, 1, 9, 0)).build();
        verified.setId(UUID.randomUUID());
        when(patientProxyRepository.findById(verified.getId())).thenReturn(Optional.of(verified));

        service.revoke(child.getId(), verified.getId(), "Décision du juge des enfants", deskUserId);

        assertThat(verified.getStatus()).isEqualTo(ProxyStatus.REVOKED);
        assertThat(verified.getRevokedByUserId()).isEqualTo(deskUserId);
        assertThat(verified.getRevocationReason()).isEqualTo("Décision du juge des enfants");
        assertThat(verified.getRevokedAt()).isNotNull();
        AuditEventRequestDTO audit = auditOf(AuditEventType.GUARDIAN_ACCESS_REVOKED);
        assertThat(String.valueOf(audit.getDetails())).doesNotContain("juge");

        UUID childId = child.getId();
        UUID grantId = verified.getId();
        assertThatThrownBy(() -> service.revoke(childId, grantId, "encore une fois", deskUserId))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("another patient's grant answers as an unknown one")
    void anotherPatientsGrantIsUnknown() {
        Patient other = patient(10);
        PatientProxy foreign = PatientProxy.builder().grantorPatient(other).proxyUser(mother)
            .relationship(ProxyRelationship.PARENT).status(ProxyStatus.ACTIVE).permissions("ALL").build();
        foreign.setId(UUID.randomUUID());
        when(patientProxyRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));
        UUID childId = child.getId();
        UUID grantId = foreign.getId();

        assertThatThrownBy(() -> service.revoke(childId, grantId, "pas le sien", deskUserId))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(foreign.getStatus()).isEqualTo(ProxyStatus.ACTIVE);
    }

    @Test
    @DisplayName("a 16-year-old's sharing is re-opened with the parent present: relationship and document recorded")
    void sharingIsReopenedWithTheParent() {
        child.setDateOfBirth(TODAY.minusYears(16));

        service.reopenSharing(child.getId(), new GuardianSharingReopenRequestDTO(GuardianRelationship.FATHER,
            IdentityDocumentType.NATIONAL_ID_CARD, " B1234567 ", true), deskUserId, Locale.FRENCH);

        verify(optOutService).revokeWithGuardian(child.getId(), deskUserId, GuardianRelationship.FATHER,
            IdentityDocumentType.NATIONAL_ID_CARD, " B1234567 ", Locale.FRENCH);
    }

    @Test
    @DisplayName("the overview shows who holds access and how, the document only by its last characters")
    void theOverviewShowsNoContent() {
        PatientProxy verified = PatientProxy.builder().grantorPatient(child).proxyUser(mother)
            .relationship(ProxyRelationship.PARENT).guardianRelationship(GuardianRelationship.MOTHER)
            .status(ProxyStatus.ACTIVE).permissions("ALL").verificationDocumentType(IdentityDocumentType.PASSPORT)
            .verificationDocumentReference("PA-998877").grantedByStaffUserId(deskUserId)
            .relationshipVerifiedAt(LocalDateTime.of(2026, 3, 1, 9, 0)).build();
        verified.setId(UUID.randomUUID());
        when(patientProxyRepository.findByGrantorPatient_IdAndStatus(child.getId(), ProxyStatus.ACTIVE))
            .thenReturn(List.of(verified));
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(child.getId())).thenReturn(true);

        GuardianAccessOverviewDTO overview = service.overview(child.getId());

        assertThat(overview.sharingClosed()).isTrue();
        GuardianAccessOverviewDTO.Grant grant = overview.grants().get(0);
        assertThat(grant.verifiedParentOrGuardian()).isTrue();
        assertThat(grant.grantedAtDesk()).isTrue();
        assertThat(grant.documentReferenceEnding()).isEqualTo("…8877");
        assertThat(grant.holderUsername()).isEqualTo("awa.mere");
        assertThat(GuardianAccessService.endingOf("abc")).isEqualTo("…");
    }

    /* --------------------------------------------------------------------- */

    private AuditEventRequestDTO auditOf(AuditEventType type) {
        ArgumentCaptor<AuditEventRequestDTO> events = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeastOnce()).logEvent(events.capture());
        return events.getAllValues().stream().filter(e -> e.getEventType() == type).reduce((a, b) -> b)
            .orElseThrow(() -> new AssertionError("no " + type + " audit row"));
    }

    private static GuardianAccessGrantRequestDTO grantRequest(GuardianRelationship relationship) {
        return new GuardianAccessGrantRequestDTO("awa.mere", relationship, IdentityDocumentType.BIRTH_CERTIFICATE,
            " AN-2017-0042 ", true);
    }

    private static Patient patient(int age) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(TODAY.minusYears(age).minusDays(3));
        return patient;
    }

    private User patientAccount(String username) {
        return account(username, "ROLE_PATIENT");
    }

    private User account(String username, String roleCode) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setFirstName("Awa");
        user.setLastName("Sawadogo");
        user.setActive(true);
        Role role = new Role();
        role.setCode(roleCode);
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setRole(role);
        assignment.setActive(true);
        when(assignmentRepository.findByUser(user)).thenReturn(Set.of(assignment));
        return user;
    }
}
