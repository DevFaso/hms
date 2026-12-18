package com.example.hms.service.recordaccess;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.GuardianRelationship;
import com.example.hms.enums.IdentityDocumentType;
import com.example.hms.enums.PhoneOtpPurpose;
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
import com.example.hms.model.PatientRecordSharingOptOut;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessGrantRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessOverviewDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRefusalRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessRevokeRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianAccessWithdrawalDTO;
import com.example.hms.payload.dto.recordaccess.GuardianHolderCodeRequestDTO;
import com.example.hms.payload.dto.recordaccess.GuardianHolderCodeResponseDTO;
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
import com.example.hms.service.PhoneVerificationService;
import com.example.hms.exception.NotificationTransportUnavailableException;
import com.example.hms.service.support.AccountIdentifierLookup;
import com.example.hms.service.support.DeskAccountLookupThrottle;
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

import java.lang.reflect.RecordComponent;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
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
 * QA D4803 (r82): the desk gives a parent or the legal guardian access to a minor's record once the parent's own
 * account was proven by a code to its phone, records a refusal, withdraws an access and re-opens sharing with the
 * parent present (and from 15 the patient agreeing). The desk never learns who holds an account.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("D4803: a minor's family access and sharing, managed at the desk")
class GuardianAccessServiceTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 11, 28);
    private static final String MOTHER_PHONE = "+22670112233";
    private static final String NOT_ELIGIBLE = "guardianAccess.holderNotEligible";
    private static final String CODE_NOT_CONFIRMED = "guardianAccess.codeNotConfirmed";
    private static final String KEY = "messageKey";

    @Mock private PatientRepository patientRepository;
    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private PatientProxyRepository patientProxyRepository;
    @Mock private PatientRecordSharingOptOutRepository optOutRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private AccountIdentifierLookup accountLookup;
    @Mock private PhoneVerificationService phoneVerificationService;
    @Mock private RecordSharingOptOutService optOutService;
    @Mock private AuditEventLogService auditEventLogService;
    /** Whose record it is: the acting hospital's own organisation's, unless a test says otherwise. */
    @Mock private com.example.hms.service.support.PatientOrganisationBoundary organisationBoundary;

    private GuardianAccessService service;
    private Clock clock;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID deskUserId = UUID.randomUUID();
    private final UUID codeId = UUID.randomUUID();
    private Patient child;
    private User mother;

    @BeforeEach
    void setUp() {
        clock = Clock.fixed(TODAY.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        service = newService();
        HospitalContextHolder.setContext(HospitalContext.builder().activeHospitalId(hospitalId).build());

        child = patient(9);
        mother = adultPatientAccount("awa.mere", MOTHER_PHONE, "ROLE_PATIENT");
        when(patientRepository.findByIdUnscoped(child.getId())).thenReturn(Optional.of(child));
        when(registrationRepository.existsByPatientIdAndHospitalId(child.getId(), hospitalId)).thenReturn(true);
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(child.getId(), hospitalId))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));
        stubHolder("awa.mere", mother);
        when(patientProxyRepository.save(any(PatientProxy.class))).thenAnswer(inv -> {
            PatientProxy saved = inv.getArgument(0);
            if (saved.getId() == null) {
                saved.setId(UUID.randomUUID());
            }
            return saved;
        });
        when(hospitalRepository.findById(hospitalId)).thenReturn(Optional.of(new Hospital()));
        // The code read back for this step, from this desk, to the mother's own phone.
        // ... and about this minor.
        when(phoneVerificationService.consumeBoundChallenge(codeId, MOTHER_PHONE, PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT,
            deskUserId, hospitalId, child.getId())).thenReturn(true);
        when(phoneVerificationService.requestVerification(anyString(), any(), any(), any(), any()))
            .thenAnswer(inv -> new PhoneVerificationService.ChallengeView(codeId, "+•••••••••33",
                LocalDateTime.of(2026, 11, 28, 10, 5), false));
    }

    /** A service with a fresh refusal count for each desk user. */
    private GuardianAccessService newService() {
        MinorPortalRightsGuard rights = new MinorPortalRightsGuard(auditEventLogService, clock);
        GuardianAccessService built = new GuardianAccessService(patientRepository, registrationRepository,
            patientProxyRepository, optOutRepository, assignmentRepository, hospitalRepository, accountLookup,
            phoneVerificationService, new DeskAccountLookupThrottle(clock, auditEventLogService), optOutService,
            rights, auditEventLogService, clock);
        built.setOrganisationBoundary(organisationBoundary);
        return built;
    }

    @AfterEach
    void clearContext() {
        HospitalContextHolder.clear();
    }

    // ── F1: the parent's own account is proven before the grant ─────────────

    @Test
    @DisplayName("a parent checked in person who read back the code gets a verified grant")
    void theDeskGivesAVerifiedGrant() {
        ArgumentCaptor<PatientProxy> saved = ArgumentCaptor.forClass(PatientProxy.class);

        GuardianAccessOverviewDTO overview = service.grant(child.getId(), grantRequest(GuardianRelationship.MOTHER),
            deskUserId, false);

        verify(phoneVerificationService).consumeBoundChallenge(codeId, MOTHER_PHONE,
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, deskUserId, hospitalId, child.getId());
        verify(patientRepository).lockByIdUnscoped(child.getId());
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
        assertThat(details(audit)).containsEntry("holderCodeConfirmed", true);
        assertThat(String.valueOf(audit.getDetails())).doesNotContain("AN-2017-0042");
    }

    @Test
    @DisplayName("F1: no grant without the code read back from the account's own phone, for this step")
    void aGrantWithoutTheConfirmedCodeIsRefused() {
        UUID childId = child.getId();
        GuardianAccessGrantRequestDTO otherCode = new GuardianAccessGrantRequestDTO("awa.mere",
            GuardianRelationship.MOTHER, IdentityDocumentType.BIRTH_CERTIFICATE, "AN-2017-0042", true,
            UUID.randomUUID());

        assertThatThrownBy(() -> service.grant(childId, otherCode, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class)
            .extracting(KEY).isEqualTo(CODE_NOT_CONFIRMED);
        verify(patientProxyRepository, never()).save(any());

        // The right code, read back at another desk, proves nothing for this one.
        UUID otherDesk = UUID.randomUUID();
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);
        assertThatThrownBy(() -> service.grant(childId, request, otherDesk, false))
            .isInstanceOf(FieldBusinessException.class)
            .extracting(KEY).isEqualTo(CODE_NOT_CONFIRMED);
        verify(patientProxyRepository, never()).save(any());
    }

    @Test
    @DisplayName("F1/F2: the code goes to the account's own phone; the desk sees the masked number and the relationship")
    void theCodeGoesToTheAccountsOwnPhone() {
        GuardianHolderCodeResponseDTO sent = service.sendHolderCode(child.getId(),
            new GuardianHolderCodeRequestDTO("awa.mere", GuardianRelationship.MOTHER), deskUserId, false);

        verify(phoneVerificationService).requestVerification(MOTHER_PHONE, deskUserId, hospitalId,
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, child.getId());
        assertThat(sent.challengeId()).isEqualTo(codeId);
        assertThat(sent.maskedPhone()).isEqualTo("+•••••••••33");
        assertThat(sent.relationship()).isEqualTo(GuardianRelationship.MOTHER);
        assertThat(String.valueOf(sent)).doesNotContain("awa.mere", "Awa", "Sawadogo", MOTHER_PHONE);
        assertThat(componentNames(GuardianHolderCodeResponseDTO.class))
            .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("name"));
        verify(patientProxyRepository, never()).save(any());
    }

    @Test
    @DisplayName("F1/F2: every account that cannot receive access is one answer, and no code is sent")
    void everyIneligibleHolderIsOneAnswerAndNoSms() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        stubHolder("nurse.only", adultPatientAccount("nurse.only", "+22670000001", "ROLE_NURSE"));
        User teen = adultPatientAccount("grand.frere", "+22670000002", "ROLE_PATIENT");
        when(patientRepository.existsByUserIdBornAfter(eq(teen.getId()), any())).thenReturn(true);
        stubHolder("grand.frere", teen);
        User noRecord = adultPatientAccount("sans.dossier", "+22670000003", "ROLE_PATIENT");
        when(patientRepository.findIdsByUserId(noRecord.getId())).thenReturn(List.of());
        stubHolder("sans.dossier", noRecord);
        stubHolder("sans.tel", adultPatientAccount("sans.tel", null, "ROLE_PATIENT"));
        User switchedOff = adultPatientAccount("ferme", "+22670000004", "ROLE_PATIENT");
        switchedOff.setActive(false);
        stubHolder("ferme", switchedOff);
        User desk = adultPatientAccount("guichet", "+22670000005", "ROLE_PATIENT");
        stubHolder("guichet", desk);
        UUID childId = child.getId();

        for (String identifier : List.of("nobody", "nurse.only", "grand.frere", "sans.dossier", "sans.tel", "ferme",
                "guichet")) {
            UUID actor = "guichet".equals(identifier) ? desk.getId() : deskUserId;
            service = newService();
            GuardianHolderCodeRequestDTO codeRequest = new GuardianHolderCodeRequestDTO(identifier,
                GuardianRelationship.FATHER);
            assertThatThrownBy(() -> service.sendHolderCode(childId, codeRequest, actor, false))
                .as(identifier)
                .isInstanceOfSatisfying(FieldBusinessException.class, ex -> {
                    assertThat(ex.getMessageKey()).isEqualTo(NOT_ELIGIBLE);
                    assertThat(ex.getField()).isEqualTo("holderIdentifier");
                });
            GuardianAccessGrantRequestDTO grantRequest = new GuardianAccessGrantRequestDTO(identifier,
                GuardianRelationship.FATHER, IdentityDocumentType.NATIONAL_ID_CARD, "B1234567", true, codeId);
            // At the grant, an account no code could be sent to answers as a code not read back.
            assertThatThrownBy(() -> service.grant(childId, grantRequest, actor, false))
                .as(identifier)
                .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(CODE_NOT_CONFIRMED);
        }
        // The patient's own account is not a parent's, and answers the same.
        child.setUser(mother);
        GuardianHolderCodeRequestDTO own = new GuardianHolderCodeRequestDTO("awa.mere", GuardianRelationship.MOTHER);
        assertThatThrownBy(() -> service.sendHolderCode(childId, own, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(NOT_ELIGIBLE);

        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
        verify(phoneVerificationService, never()).consumeBoundChallenge(any(), any(), any(), any(), any(), any());
        verify(patientProxyRepository, never()).save(any());
    }

    @Test
    @DisplayName("F1: a holder under 18 is refused, even with a code read back")
    void aHolderUnder18IsRefused() {
        when(patientRepository.existsByUserIdBornAfter(mother.getId(), TODAY.minusYears(18))).thenReturn(true);
        UUID childId = child.getId();
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(CODE_NOT_CONFIRMED);
        verify(patientProxyRepository, never()).save(any());
    }

    @Test
    @DisplayName("F1: a phone no code can be sent to answers as any ineligible account")
    void aPhoneThatCannotReceiveACodeIsOneAnswer() {
        when(phoneVerificationService.requestVerification(anyString(), any(), any(), any(), any()))
            .thenThrow(new FieldBusinessException("phoneNumber", "phoneVerification.phone.countryNotSupported"));
        UUID childId = child.getId();
        GuardianHolderCodeRequestDTO request = new GuardianHolderCodeRequestDTO("awa.mere", GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.sendHolderCode(childId, request, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(NOT_ELIGIBLE);
    }

    @Test
    @DisplayName("F1: a staff colleague who is also a parent receives access only through the same code")
    void aColleagueWhoIsAParentGoesThroughTheCode() {
        UUID colleagueCode = UUID.randomUUID();
        User colleague = adultPatientAccount("ines.infirmiere", "+22670445566", "ROLE_PATIENT", "ROLE_NURSE");
        stubHolder("ines.infirmiere", colleague);
        UUID childId = child.getId();

        service.sendHolderCode(childId, new GuardianHolderCodeRequestDTO("ines.infirmiere",
            GuardianRelationship.MOTHER), deskUserId, false);
        verify(phoneVerificationService).requestVerification("+22670445566", deskUserId, hospitalId,
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, child.getId());

        GuardianAccessGrantRequestDTO request = new GuardianAccessGrantRequestDTO("ines.infirmiere",
            GuardianRelationship.MOTHER, IdentityDocumentType.NATIONAL_ID_CARD, "B7654321", true, colleagueCode);
        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(CODE_NOT_CONFIRMED);
        verify(patientProxyRepository, never()).save(any());

        when(phoneVerificationService.consumeBoundChallenge(colleagueCode, "+22670445566",
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, deskUserId, hospitalId, child.getId())).thenReturn(true);
        service.grant(childId, request, deskUserId, false);
        ArgumentCaptor<PatientProxy> saved = ArgumentCaptor.forClass(PatientProxy.class);
        verify(patientProxyRepository).save(saved.capture());
        assertThat(saved.getValue().getProxyUser()).isSameAs(colleague);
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
        UUID childId = child.getId();
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);
        GuardianHolderCodeRequestDTO codeRequest = new GuardianHolderCodeRequestDTO("awa.mere",
            GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
            .isInstanceOf(BusinessException.class).extracting(KEY).isEqualTo("guardianAccess.notMinor");
        assertThatThrownBy(() -> service.sendHolderCode(childId, codeRequest, deskUserId, false))
            .isInstanceOf(BusinessException.class).extracting(KEY).isEqualTo("guardianAccess.notMinor");
        verify(patientProxyRepository, never()).save(any());
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("a patient not registered at the acting hospital answers as an unknown one")
    void aPatientOfAnotherHospitalIsUnknown() {
        when(registrationRepository.existsByPatientIdAndHospitalId(child.getId(), hospitalId)).thenReturn(false);
        UUID childId = child.getId();
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.overview(childId)).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(patientRepository, never()).findByIdUnscoped(childId);
    }

    @Test
    @DisplayName("a hospital of another organisation, where the minor is also registered, gives no access: answered "
        + "as an unknown patient before any account is looked up; it reads the overview and may withdraw an access")
    void anotherOrganisationsDeskGivesNoAccess() {
        UUID childId = child.getId();
        when(organisationBoundary.foreignAmong(Set.of(childId), hospitalId)).thenReturn(Set.of(childId));
        PatientProxy verified = PatientProxy.builder().grantorPatient(child).proxyUser(mother)
            .status(ProxyStatus.ACTIVE).relationship(com.example.hms.enums.ProxyRelationship.PARENT)
            .relationshipVerifiedAt(LocalDateTime.now(clock)).build();
        verified.setId(UUID.randomUUID());
        when(patientProxyRepository.findById(verified.getId())).thenReturn(Optional.of(verified));
        GuardianHolderCodeRequestDTO code = new GuardianHolderCodeRequestDTO("awa.mere", GuardianRelationship.MOTHER);
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.sendHolderCode(childId, code, deskUserId, true))
            .isInstanceOf(ResourceNotFoundException.class);
        Throwable refused = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.grant(childId, request, deskUserId, true));
        // Exactly the answer for a patient this hospital does not know.
        when(registrationRepository.existsByPatientIdAndHospitalId(childId, hospitalId)).thenReturn(false);
        Throwable unknown = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.grant(childId, request, deskUserId, true));
        when(registrationRepository.existsByPatientIdAndHospitalId(childId, hospitalId)).thenReturn(true);
        assertThat(refused).isInstanceOf(ResourceNotFoundException.class).hasMessage(unknown.getMessage());
        assertThat(refused.getClass()).isEqualTo(unknown.getClass());
        // And nothing was looked up, sent or written.
        verify(accountLookup, never()).find(any(), any());
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
        verify(phoneVerificationService, never()).consumeBoundChallenge(any(), any(), any(), any(), any(), any());
        verify(patientProxyRepository, never()).save(any());

        assertThat(service.overview(childId).homeOrganisation()).isFalse();
        service.revoke(childId, verified.getId(), "Décision du juge des enfants", deskUserId, true);
        assertThat(verified.getStatus()).isEqualTo(ProxyStatus.REVOKED);
    }

    @Test
    @DisplayName("the home organisation's overview says so; with no boundary to confirm it, nothing is given")
    void onlyAConfirmedHomeGivesAccess() {
        UUID childId = child.getId();
        assertThat(service.overview(childId).homeOrganisation()).isTrue();

        service.setOrganisationBoundary(null);
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);
        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, true))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(service.overview(childId).homeOrganisation()).isFalse();
    }

    @Test
    @DisplayName("a super-admin's global view acts at no hospital: refused")
    void aGlobalViewIsRefused() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        UUID childId = child.getId();

        assertThatThrownBy(() -> service.overview(childId)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("a restricted chart: the desk is refused, a hospital admin may give the access")
    void aRestrictedChartIsTheAdminsOnly() {
        child.setChartRestricted(true);
        UUID childId = child.getId();
        GuardianHolderCodeRequestDTO codeRequest = new GuardianHolderCodeRequestDTO("awa.mere",
            GuardianRelationship.MOTHER);
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.sendHolderCode(childId, codeRequest, deskUserId, false))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
            .isInstanceOf(AccessDeniedException.class);
        service.grant(childId, request, deskUserId, true);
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
        assertThat(details(auditOf(AuditEventType.GUARDIAN_ACCESS_GRANTED)))
            .containsEntry("verifiedExistingGrant", true);

        UUID childId = child.getId();
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);
        GuardianHolderCodeRequestDTO codeRequest = new GuardianHolderCodeRequestDTO("awa.mere",
            GuardianRelationship.MOTHER);
        assertThatThrownBy(() -> service.grant(childId, request, deskUserId, false))
            .isInstanceOf(ConflictException.class).hasMessage("holderIdentifier:guardianAccess.alreadyGranted");
        // The code step answers as for any account that cannot receive this access (F2 round 2).
        assertThatThrownBy(() -> service.sendHolderCode(childId, codeRequest, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(NOT_ELIGIBLE);
    }

    @Test
    @DisplayName("a refusal grants nothing and is audited with its reason code")
    void aRefusalIsAudited() {
        service.refuse(child.getId(), new GuardianAccessRefusalRequestDTO(GuardianRelationship.FATHER,
            GuardianAccessRefusalRequestDTO.Reason.DOCUMENT_DOES_NOT_MATCH), deskUserId);

        verify(patientProxyRepository, never()).save(any());
        AuditEventRequestDTO audit = auditOf(AuditEventType.GUARDIAN_ACCESS_REFUSED);
        assertThat(audit.getStatus()).isEqualTo(AuditStatus.FAILURE);
        assertThat(details(audit)).containsEntry("reason", "DOCUMENT_DOES_NOT_MATCH");
    }

    @Test
    @DisplayName("staff withdraw any access to the minor's record, a verified guardian's included, with a reason")
    void theDeskWithdrawsAnAccess() {
        PatientProxy verified = verifiedGrant();
        when(patientProxyRepository.findById(verified.getId())).thenReturn(Optional.of(verified));

        service.revoke(child.getId(), verified.getId(), "Décision du juge des enfants", deskUserId, false);

        assertThat(verified.getStatus()).isEqualTo(ProxyStatus.REVOKED);
        assertThat(verified.getRevokedByUserId()).isEqualTo(deskUserId);
        assertThat(verified.getRevocationReason()).isEqualTo("Décision du juge des enfants");
        assertThat(verified.getRevokedAt()).isNotNull();
        AuditEventRequestDTO audit = auditOf(AuditEventType.GUARDIAN_ACCESS_REVOKED);
        assertThat(String.valueOf(audit.getDetails())).doesNotContain("juge");

        UUID childId = child.getId();
        UUID grantId = verified.getId();
        assertThatThrownBy(() -> service.revoke(childId, grantId, "encore une fois", deskUserId, false))
            .isInstanceOf(BusinessException.class);
    }

    @Test
    @DisplayName("a withdrawal states why: a blank or too short reason is refused on its field")
    void aWithdrawalNeedsAReason() {
        jakarta.validation.Validator validator = jakarta.validation.Validation.buildDefaultValidatorFactory()
            .getValidator();
        for (String reason : java.util.Arrays.asList(null, "", "   ", "abc")) {
            assertThat(validator.validate(new GuardianAccessRevokeRequestDTO(reason)))
                .as(String.valueOf(reason))
                .anyMatch(v -> "reason".equals(v.getPropertyPath().toString()));
        }
        assertThat(validator.validate(new GuardianAccessRevokeRequestDTO("Décision du juge"))).isEmpty();
    }

    @Test
    @DisplayName("a restricted chart: the desk does not withdraw an access on it, a hospital admin does")
    void aRestrictedChartsAccessIsWithdrawnByTheAdmin() {
        child.setChartRestricted(true);
        PatientProxy verified = verifiedGrant();
        when(patientProxyRepository.findById(verified.getId())).thenReturn(Optional.of(verified));
        UUID childId = child.getId();
        UUID grantId = verified.getId();

        assertThatThrownBy(() -> service.revoke(childId, grantId, "Décision du juge", deskUserId, false))
            .isInstanceOf(AccessDeniedException.class).hasMessage("guardianAccess.restrictedChartWithdraw");
        assertThat(verified.getStatus()).isEqualTo(ProxyStatus.ACTIVE);
        service.revoke(childId, grantId, "Décision du juge", deskUserId, true);
        assertThat(verified.getStatus()).isEqualTo(ProxyStatus.REVOKED);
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

        assertThatThrownBy(() -> service.revoke(childId, grantId, "pas le sien", deskUserId, false))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(foreign.getStatus()).isEqualTo(ProxyStatus.ACTIVE);
    }

    // ── F6: no answer tells eligible and ineligible identifiers apart ─────────

    @Test
    @DisplayName("F6: once the desk's codes are used up, an eligible and an unknown identifier get the same answer")
    void aCappedDeskGetsOneAnswerWhateverItNames() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        when(phoneVerificationService.sendCapReached(deskUserId)).thenReturn(true);
        UUID childId = child.getId();

        for (String identifier : List.of("awa.mere", "nobody")) {
            GuardianHolderCodeRequestDTO request = new GuardianHolderCodeRequestDTO(identifier,
                GuardianRelationship.MOTHER);
            assertThatThrownBy(() -> service.sendHolderCode(childId, request, deskUserId, false))
                .as(identifier)
                .isInstanceOfSatisfying(BusinessException.class, ex -> {
                    assertThat(ex).isNotInstanceOf(FieldBusinessException.class);
                    assertThat(ex.getMessageKey()).isEqualTo("phoneVerification.limitReached");
                });
        }
        verify(accountLookup, never()).find(any(), any());
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("F6: refusals count: after the hour's allowance an eligible identifier answers as the capped desk")
    void refusalsCountTowardsTheLimit() {
        when(accountLookup.find(eq("nobody"), anyString())).thenReturn(Optional.empty());
        UUID childId = child.getId();
        GuardianHolderCodeRequestDTO unknown = new GuardianHolderCodeRequestDTO("nobody", GuardianRelationship.FATHER);
        for (int i = 0; i < DeskAccountLookupThrottle.MAX_REFUSALS; i++) {
            assertThatThrownBy(() -> service.sendHolderCode(childId, unknown, deskUserId, false))
                .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(NOT_ELIGIBLE);
        }
        GuardianHolderCodeRequestDTO eligible = new GuardianHolderCodeRequestDTO("awa.mere",
            GuardianRelationship.MOTHER);
        GuardianAccessGrantRequestDTO grant = grantRequest(GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.sendHolderCode(childId, eligible, deskUserId, false))
            .isInstanceOf(BusinessException.class).extracting(KEY).isEqualTo("phoneVerification.limitReached");
        assertThatThrownBy(() -> service.grant(childId, grant, deskUserId, false))
            .isInstanceOf(BusinessException.class).extracting(KEY).isEqualTo("phoneVerification.limitReached");
        verify(phoneVerificationService, never()).requestVerification(any(), any(), any(), any(), any());
        verify(patientProxyRepository, never()).save(any());

        // Each refusal is audited with its step and reason, never the identifier typed.
        ArgumentCaptor<AuditEventRequestDTO> events = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeast(DeskAccountLookupThrottle.MAX_REFUSALS + 1))
            .logEvent(events.capture());
        List<AuditEventRequestDTO> refusals = events.getAllValues().stream()
            .filter(e -> e.getStatus() == AuditStatus.FAILURE && e.getEventType() == AuditEventType.MFA_CHALLENGE)
            .toList();
        assertThat(refusals).hasSizeGreaterThanOrEqualTo(DeskAccountLookupThrottle.MAX_REFUSALS + 1);
        assertThat(refusals).allSatisfy(e -> {
            assertThat(e.getUserId()).isEqualTo(deskUserId);
            assertThat(String.valueOf(e.getDetails()) + e.getEventDescription())
                .doesNotContain("nobody", "awa.mere", MOTHER_PHONE);
        });
        assertThat(refusals).anySatisfy(e -> assertThat(details(e))
            .containsEntry("reason", DeskAccountLookupThrottle.REASON_LIMIT_REACHED));
    }

    @Test
    @DisplayName("F6: a code the gateway, or a code just sent, keeps from going out answers as an ineligible account")
    void aCodeNotSentAnswersAsAnIneligibleAccount() {
        UUID childId = child.getId();
        GuardianHolderCodeRequestDTO request = new GuardianHolderCodeRequestDTO("awa.mere",
            GuardianRelationship.MOTHER);
        List<RuntimeException> refusals = List.of(new BusinessException("phoneVerification.cooldown"),
            new BusinessException("phoneVerification.providerRefused"),
            new NotificationTransportUnavailableException("sms"));
        for (RuntimeException refusal : refusals) {
            org.mockito.Mockito.doThrow(refusal).when(phoneVerificationService)
                .requestVerification(anyString(), any(), any(), any(), any());
            assertThatThrownBy(() -> service.sendHolderCode(childId, request, deskUserId, false))
                .as(refusal.getClass().getSimpleName())
                .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(NOT_ELIGIBLE);
        }
    }

    @Test
    @DisplayName("F6: the parent's code gives access to the minor it was sent about only")
    void theCodeIsForItsMinorOnly() {
        Patient sibling = patient(7);
        when(patientRepository.findByIdUnscoped(sibling.getId())).thenReturn(Optional.of(sibling));
        when(registrationRepository.existsByPatientIdAndHospitalId(sibling.getId(), hospitalId)).thenReturn(true);
        when(registrationRepository.findByPatientIdAndHospitalIdAndActiveTrue(sibling.getId(), hospitalId))
            .thenReturn(Optional.of(new PatientHospitalRegistration()));
        UUID siblingId = sibling.getId();
        GuardianAccessGrantRequestDTO request = grantRequest(GuardianRelationship.MOTHER);

        assertThatThrownBy(() -> service.grant(siblingId, request, deskUserId, false))
            .isInstanceOf(FieldBusinessException.class).extracting(KEY).isEqualTo(CODE_NOT_CONFIRMED);
        verify(phoneVerificationService).consumeBoundChallenge(codeId, MOTHER_PHONE,
            PhoneOtpPurpose.GUARDIAN_ACCESS_GRANT, deskUserId, hospitalId, siblingId);
        verify(patientProxyRepository, never()).save(any());
    }

    // ── F4: re-opening a minor's sharing ─────────────────────────────────────

    @Test
    @DisplayName("F4: a 16-year-old's sharing is not re-opened by the parent alone; with the patient agreeing it is")
    void aTeensSharingNeedsTheTeensAgreement() {
        child.setDateOfBirth(TODAY.minusYears(16));
        openOptOutRecordedBy(child.getId());
        UUID childId = child.getId();
        GuardianSharingReopenRequestDTO parentAlone = reopen(null);
        GuardianSharingReopenRequestDTO teenSaysNo = reopen(false);

        assertThatThrownBy(() -> service.reopenSharing(childId, parentAlone, deskUserId, false, Locale.FRENCH))
            .isInstanceOfSatisfying(FieldBusinessException.class, ex -> {
                assertThat(ex.getMessageKey()).isEqualTo("guardianAccess.minorCoApproval.required");
                assertThat(ex.getField()).isEqualTo("minorCoApproved");
            });
        assertThatThrownBy(() -> service.reopenSharing(childId, teenSaysNo, deskUserId, false, Locale.FRENCH))
            .isInstanceOf(FieldBusinessException.class);
        verify(optOutService, never()).revokeWithGuardian(any(), any(), any(), any(), any(), any(), any());

        service.reopenSharing(childId, reopen(true), deskUserId, false, Locale.FRENCH);

        verify(optOutService).revokeWithGuardian(child.getId(), deskUserId, GuardianRelationship.FATHER,
            IdentityDocumentType.NATIONAL_ID_CARD, " B1234567 ", Boolean.TRUE, Locale.FRENCH);
    }

    @Test
    @DisplayName("F4: under 15 the parent re-opens sharing alone; no agreement is recorded")
    void underFifteenTheParentDecides() {
        openOptOutRecordedBy(deskUserId);

        service.reopenSharing(child.getId(), reopen(null), deskUserId, false, Locale.FRENCH);

        verify(optOutService).revokeWithGuardian(child.getId(), deskUserId, GuardianRelationship.FATHER,
            IdentityDocumentType.NATIONAL_ID_CARD, " B1234567 ", null, Locale.FRENCH);
    }

    @Test
    @DisplayName("F4: an opt-out an administrator recorded is ended by an administrator only")
    void anAdministratorsOptOutIsTheAdministrators() {
        UUID adminId = UUID.randomUUID();
        Role adminRole = new Role();
        adminRole.setCode("ROLE_HOSPITAL_ADMIN");
        UserRoleHospitalAssignment adminAssignment = new UserRoleHospitalAssignment();
        adminAssignment.setRole(adminRole);
        when(assignmentRepository.findByUserId(adminId)).thenReturn(List.of(adminAssignment));
        openOptOutRecordedBy(adminId);
        UUID childId = child.getId();
        GuardianSharingReopenRequestDTO request = reopen(null);

        assertThatThrownBy(() -> service.reopenSharing(childId, request, deskUserId, false, Locale.FRENCH))
            .isInstanceOf(AccessDeniedException.class);
        verify(optOutService, never()).revokeWithGuardian(any(), any(), any(), any(), any(), any(), any());

        service.reopenSharing(childId, request, deskUserId, true, Locale.FRENCH);
        verify(optOutService).revokeWithGuardian(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("F4: a restricted chart's sharing is re-opened by a hospital admin, not the desk")
    void aRestrictedChartsSharingIsTheAdmins() {
        child.setChartRestricted(true);
        openOptOutRecordedBy(deskUserId);
        UUID childId = child.getId();
        GuardianSharingReopenRequestDTO request = reopen(null);

        assertThatThrownBy(() -> service.reopenSharing(childId, request, deskUserId, false, Locale.FRENCH))
            .isInstanceOf(AccessDeniedException.class).hasMessage("guardianAccess.restrictedChartReopen");
        verify(optOutService, never()).revokeWithGuardian(any(), any(), any(), any(), any(), any(), any());
        service.reopenSharing(childId, request, deskUserId, true, Locale.FRENCH);
        verify(optOutService).revokeWithGuardian(any(), any(), any(), any(), any(), any(), any());
    }

    // ── F2: the overview identifies nobody ───────────────────────────────────

    @Test
    @DisplayName("F2: the overview shows a masked phone, never a name or username; withdrawals carry their reason")
    void theOverviewIdentifiesNobody() {
        PatientProxy verified = verifiedGrant();
        verified.setVerificationDocumentType(IdentityDocumentType.PASSPORT);
        verified.setVerificationDocumentReference("PA-998877");
        verified.setGrantedByStaffUserId(deskUserId);
        PatientProxy withdrawn = verifiedGrant();
        withdrawn.setStatus(ProxyStatus.REVOKED);
        withdrawn.setRevokedAt(LocalDateTime.of(2026, 11, 1, 9, 0));
        withdrawn.setRevokedByUserId(deskUserId);
        withdrawn.setRevocationReason("Décision du juge des enfants");
        when(patientProxyRepository.findByGrantorPatient_IdAndStatus(child.getId(), ProxyStatus.ACTIVE))
            .thenReturn(List.of(verified));
        when(patientProxyRepository.findByGrantorPatient_IdAndStatus(child.getId(), ProxyStatus.REVOKED))
            .thenReturn(List.of(withdrawn));
        when(optOutRepository.existsByPatient_IdAndRevokedAtIsNull(child.getId())).thenReturn(true);

        GuardianAccessOverviewDTO overview = service.overview(child.getId());

        assertThat(overview.sharingClosed()).isTrue();
        GuardianAccessOverviewDTO.GrantResponse grant = overview.grants().get(0);
        assertThat(grant.verifiedParentOrGuardian()).isTrue();
        assertThat(grant.grantedAtDesk()).isTrue();
        assertThat(grant.documentReferenceEnding()).isEqualTo("…8877");
        assertThat(grant.holderMaskedPhone()).isEqualTo("+226*****33");
        assertThat(String.valueOf(overview)).doesNotContain("awa.mere", "Awa", "Sawadogo", MOTHER_PHONE);
        assertThat(componentNames(GuardianAccessOverviewDTO.GrantResponse.class))
            .noneMatch(name -> name.toLowerCase(Locale.ROOT).contains("name"));
        GuardianAccessWithdrawalDTO withdrawal = overview.withdrawals().get(0);
        assertThat(withdrawal.getRevocationReason()).isEqualTo("Décision du juge des enfants");
        assertThat(withdrawal.getHolderMaskedPhone()).isEqualTo("+226*****33");
        assertThat(GuardianAccessService.endingOf("abc")).isEqualTo("…");
    }

    /* --------------------------------------------------------------------- */

    private PatientProxy verifiedGrant() {
        PatientProxy verified = PatientProxy.builder().grantorPatient(child).proxyUser(mother)
            .relationship(ProxyRelationship.PARENT).guardianRelationship(GuardianRelationship.MOTHER)
            .status(ProxyStatus.ACTIVE).permissions("ALL")
            .relationshipVerifiedAt(LocalDateTime.of(2026, 3, 1, 9, 0)).build();
        verified.setId(UUID.randomUUID());
        return verified;
    }

    private void openOptOutRecordedBy(UUID recordedBy) {
        PatientRecordSharingOptOut row = PatientRecordSharingOptOut.builder().patient(child)
            .optedOutAt(LocalDateTime.of(2026, 10, 1, 9, 0)).recordedByUserId(recordedBy).build();
        when(optOutRepository.findFirstByPatient_IdAndRevokedAtIsNullOrderByOptedOutAtDesc(child.getId()))
            .thenReturn(Optional.of(row));
    }

    private static GuardianSharingReopenRequestDTO reopen(Boolean minorCoApproved) {
        return new GuardianSharingReopenRequestDTO(GuardianRelationship.FATHER, IdentityDocumentType.NATIONAL_ID_CARD,
            " B1234567 ", true, minorCoApproved);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> details(AuditEventRequestDTO audit) {
        return (Map<String, Object>) audit.getDetails();
    }

    private static List<String> componentNames(Class<?> recordType) {
        return Arrays.stream(recordType.getRecordComponents()).map(RecordComponent::getName).toList();
    }

    private AuditEventRequestDTO auditOf(AuditEventType type) {
        ArgumentCaptor<AuditEventRequestDTO> events = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService, org.mockito.Mockito.atLeastOnce()).logEvent(events.capture());
        return events.getAllValues().stream().filter(e -> e.getEventType() == type).reduce((a, b) -> b)
            .orElseThrow(() -> new AssertionError("no " + type + " audit row"));
    }

    private GuardianAccessGrantRequestDTO grantRequest(GuardianRelationship relationship) {
        return new GuardianAccessGrantRequestDTO("awa.mere", relationship, IdentityDocumentType.BIRTH_CERTIFICATE,
            " AN-2017-0042 ", true, codeId);
    }

    private void stubHolder(String identifier, User account) {
        when(accountLookup.find(eq(identifier), anyString())).thenReturn(Optional.of(account));
    }

    private static Patient patient(int age) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(TODAY.minusYears(age).minusDays(3));
        return patient;
    }

    /** An active account with the given roles, a phone, and an adult patient record. */
    private User adultPatientAccount(String username, String phone, String... roleCodes) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setUsername(username);
        user.setFirstName("Awa");
        user.setLastName("Sawadogo");
        user.setPhoneNumber(phone);
        user.setActive(true);
        List<UserRoleHospitalAssignment> assignments = new ArrayList<>();
        for (String code : roleCodes) {
            Role role = new Role();
            role.setCode(code);
            UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
            assignment.setId(UUID.randomUUID());
            assignment.setRole(role);
            assignment.setActive(true);
            assignments.add(assignment);
        }
        when(assignmentRepository.findByUser(user)).thenReturn(Set.copyOf(assignments));
        when(patientRepository.findIdsByUserId(user.getId())).thenReturn(List.of(UUID.randomUUID()));
        when(patientRepository.existsByUserIdBornAfter(eq(user.getId()), any())).thenReturn(false);
        return user;
    }
}
