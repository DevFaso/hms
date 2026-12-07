package com.example.hms.service.impl;

import com.example.hms.controller.support.ControllerAuthUtils;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.portal.ProxyGrantRequestDTO;
import com.example.hms.payload.dto.portal.ProxyResponseDTO;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.service.AppointmentService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.times;

/**
 * Proxy / family-access tests: permission-vocabulary normalization
 * (legacy un-prefixed tokens vs canonical VIEW_*), expiry enforcement,
 * and canonical storage on grant.
 */
@ExtendWith(MockitoExtension.class)
@SuppressWarnings({"java:S100", "java:S1192"})
class PatientPortalServiceImplProxyTest {

    @Mock private PatientRepository patientRepository;
    @Mock private ControllerAuthUtils authUtils;
    @Mock private PatientProxyRepository patientProxyRepository;
    @Mock private UserRepository userRepository;
    @Mock private com.example.hms.repository.UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private AppointmentService appointmentService;
    /** Policy 2026-11-20: the grant check hands the verified grant to the read filter. */
    @org.mockito.Spy
    private com.example.hms.service.recordaccess.ProxyReadScope proxyReadScope =
        new com.example.hms.service.recordaccess.ProxyReadScope();

    @Mock private com.example.hms.service.pharmacy.PrescriptionControlledResolver controlledResolver;

    @InjectMocks
    private PatientPortalServiceImpl service;

    @Mock private Authentication auth;

    private UUID proxyUserId;
    private UUID grantorPatientId;
    private Patient grantor;
    private User proxyUser;

    @BeforeEach
    void setUp() {
        proxyUserId = UUID.randomUUID();
        grantorPatientId = UUID.randomUUID();

        proxyUser = new User();
        proxyUser.setId(proxyUserId);
        proxyUser.setUsername("caregiver.sam");
        proxyUser.setFirstName("Sam");
        proxyUser.setLastName("Kabore");
        proxyUser.setActive(true);
        holdsRole(proxyUser, "ROLE_PATIENT");

        grantor = new Patient();
        grantor.setId(grantorPatientId);
        grantor.setFirstName("Awa");
        grantor.setLastName("Diallo");
    }

    private static void holdsRole(User account, String code) {
        com.example.hms.model.Role role = new com.example.hms.model.Role();
        role.setCode(code);
        com.example.hms.model.UserRole link = new com.example.hms.model.UserRole();
        link.setUser(account);
        link.setRole(role);
        account.getUserRoles().clear();
        account.getUserRoles().add(link);
    }

    private PatientProxy buildGrant(String permissions, LocalDateTime expiresAt) {
        PatientProxy grant = PatientProxy.builder()
                .grantorPatient(grantor)
                .proxyUser(proxyUser)
                .relationship(ProxyRelationship.CAREGIVER)
                .status(ProxyStatus.ACTIVE)
                .permissions(permissions)
                .expiresAt(expiresAt)
                .build();
        grant.setId(UUID.randomUUID());
        return grant;
    }

    private void stubActiveGrant(PatientProxy grant) {
        when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(proxyUserId));
        when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                grantorPatientId, proxyUserId, ProxyStatus.ACTIVE))
                .thenReturn(Optional.ofNullable(grant));
    }

    @Nested
    @DisplayName("verifyProxyAccess via getProxyAppointments")
    class VerifyProxyAccess {

        @Test
        @DisplayName("canonical VIEW_* scope grants access")
        void canonicalScope_allowed() {
            stubActiveGrant(buildGrant("VIEW_APPOINTMENTS", null));
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));
            when(appointmentService.getAppointmentsForProxy(grantorPatientId))
                    .thenReturn(List.of(AppointmentResponseDTO.builder().id(UUID.randomUUID()).build()));

            List<AppointmentResponseDTO> result =
                    service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH);

            assertThat(result).hasSize(1);
        }

        /**
         * QA D1212 (round 23): the grantor is registered only at another
         * hospital than the proxy's. The tenant-scoped finder sees no such
         * patient under the proxy's hospital (404 "Patient introuvable"); the
         * grant is the authority, so the grantor is read unscoped.
         */
        @Test
        @DisplayName("QA D1212: a grantor registered only at another hospital is reached through the grant")
        void grantorAtAnotherHospital_reached() {
            stubActiveGrant(buildGrant("VIEW_APPOINTMENTS", null));
            org.mockito.Mockito.lenient().when(patientRepository.findById(grantorPatientId)).thenReturn(Optional.empty());
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));
            when(appointmentService.getAppointmentsForProxy(grantorPatientId))
                    .thenReturn(List.of(AppointmentResponseDTO.builder().id(UUID.randomUUID()).build()));

            assertThat(service.getProxyAppointments(auth, grantorPatientId, Locale.FRENCH)).hasSize(1);
            verify(patientRepository, never()).findById(grantorPatientId);
        }

        @Test
        @DisplayName("QA D1212: without an active grant the unscoped read never happens")
        void noGrant_noUnscopedRead() {
            stubActiveGrant(null);

            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> service.getProxyAppointments(auth, grantorPatientId, Locale.FRENCH))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            verify(patientRepository, never()).findByIdUnscoped(any());
        }

        @Test
        @DisplayName("legacy un-prefixed scope is normalized and grants access")
        void legacyScope_normalized() {
            stubActiveGrant(buildGrant("APPOINTMENTS,LAB_RESULTS", null));
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));
            when(appointmentService.getAppointmentsForProxy(grantorPatientId))
                    .thenReturn(List.of());

            assertThat(service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH)).isEmpty();
        }

        @Test
        @DisplayName("ALL scope grants every domain")
        void allScope_allowed() {
            stubActiveGrant(buildGrant("ALL", null));
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));
            when(appointmentService.getAppointmentsForProxy(grantorPatientId))
                    .thenReturn(List.of());

            assertThat(service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH)).isEmpty();
        }

        @Test
        @DisplayName("QA D3451: a read the grant allows is recorded for the patient's access list, with its part")
        void allowedReadIsRecorded() {
            com.example.hms.service.recordaccess.ProxyReadAudit proxyReadAudit =
                org.mockito.Mockito.mock(com.example.hms.service.recordaccess.ProxyReadAudit.class);
            service.setProxyReadAudit(proxyReadAudit);
            PatientProxy grant = buildGrant("VIEW_APPOINTMENTS", null);
            stubActiveGrant(grant);
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));

            service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH);

            verify(proxyReadAudit).record(grant.getId(), ProxyRelationship.CAREGIVER, grantorPatientId, proxyUserId,
                "VIEW_APPOINTMENTS");
        }

        @Test
        @DisplayName("QA D3451: a refused read is not recorded as a read")
        void refusedReadIsNotRecorded() {
            com.example.hms.service.recordaccess.ProxyReadAudit proxyReadAudit =
                org.mockito.Mockito.mock(com.example.hms.service.recordaccess.ProxyReadAudit.class);
            service.setProxyReadAudit(proxyReadAudit);
            stubActiveGrant(buildGrant("VIEW_BILLING", null));

            assertThatThrownBy(() -> service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH))
                    .isInstanceOf(AccessDeniedException.class);

            org.mockito.Mockito.verifyNoInteractions(proxyReadAudit);
        }

        /**
         * QA D3451 (class): every read a proxy makes goes through the one grant check, and that check records
         * it. A new proxy read that skips the check would be both unauthorised and invisible to the patient.
         */
        @Test
        @DisplayName("QA D3451 guard: every proxy read passes the one grant check, which records the read")
        void everyProxyReadPassesTheRecordingCheck() throws java.io.IOException {
            String source = java.nio.file.Files.readString(java.nio.file.Path.of(
                "src/main/java/com/example/hms/service/impl/PatientPortalServiceImpl.java"));
            java.util.regex.Matcher method = java.util.regex.Pattern.compile(
                "public [\\w<>\\[\\], .]+ ((?:get|count)Proxy\\w+|resolveProxyRecordsPatientId)"
                    + "\\(Authentication auth, UUID patientId[^)]*\\) \\{")
                .matcher(source);
            String methodEnd = source.contains("\r\n") ? "\r\n    }" : "\n    }";
            int reads = 0;
            while (method.find()) {
                reads++;
                String body = source.substring(method.end(), source.indexOf(methodEnd, method.end()));
                assertThat(body).as("%s reads a grantor's data", method.group(1)).contains("verifyProxyAccess(auth, patientId,");
            }
            assertThat(reads).as("proxy reads found").isGreaterThanOrEqualTo(8);
            String check = source.substring(source.indexOf("private Patient verifyProxyAccess("));
            check = check.substring(0, check.indexOf(methodEnd));
            assertThat(check).contains("proxyReadAudit.record(proxy.getId(), proxy.getRelationship(), patientId, userId, requiredPermission)");
        }

        @Test
        @DisplayName("scope for a different domain is denied")
        void wrongScope_denied() {
            stubActiveGrant(buildGrant("VIEW_BILLING", null));

            assertThatThrownBy(() -> service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("does not include");
        }

        @Test
        @DisplayName("expired grant is denied even while status is still ACTIVE")
        void expiredGrant_denied() {
            stubActiveGrant(buildGrant("ALL", LocalDateTime.now().minusDays(1)));

            assertThatThrownBy(() -> service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("expired");

            verify(appointmentService, never()).getAppointmentsForProxy(any());
        }

        @Test
        @DisplayName("future expiry still grants access")
        void futureExpiry_allowed() {
            stubActiveGrant(buildGrant("ALL", LocalDateTime.now().plusDays(30)));
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));
            when(appointmentService.getAppointmentsForProxy(grantorPatientId))
                    .thenReturn(List.of());

            assertThat(service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH)).isEmpty();
        }

        @Test
        @DisplayName("no grant at all is denied")
        void noGrant_denied() {
            stubActiveGrant(null);

            assertThatThrownBy(() -> service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH))
                    .isInstanceOf(AccessDeniedException.class)
                    .hasMessageContaining("do not have proxy access");
        }
    }

    @Nested
    @DisplayName("proxy listings")
    class ProxyListings {

        @Test
        @DisplayName("getMyProxyAccess filters out expired grants")
        void proxyAccess_filtersExpired() {
            PatientProxy live = buildGrant("ALL", LocalDateTime.now().plusDays(5));
            PatientProxy expired = buildGrant("ALL", LocalDateTime.now().minusDays(5));

            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(proxyUserId));
            when(patientProxyRepository.findByProxyUser_IdAndStatus(proxyUserId, ProxyStatus.ACTIVE))
                    .thenReturn(List.of(live, expired));

            List<ProxyResponseDTO> result = service.getMyProxyAccess(auth);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getId()).isEqualTo(live.getId());
        }

        @Test
        void returnsRevocationOnlyForAnAuthorizedGrantorRow() {
            grantor.setUser(new User());
            PatientProxy live = buildGrant("ALL", LocalDateTime.now().plusDays(1));
            service.setMinorPortalRights(new com.example.hms.service.recordaccess.MinorPortalRightsGuard(
                mock(com.example.hms.service.AuditEventLogService.class), java.time.Clock.systemUTC()));
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(proxyUserId));
            when(patientRepository.findByUserId(proxyUserId)).thenReturn(Optional.of(grantor));
            when(patientProxyRepository.findByGrantorPatient_IdAndStatus(grantorPatientId, ProxyStatus.ACTIVE))
                .thenReturn(List.of(live));
            when(patientProxyRepository.findByProxyUser_IdAndStatus(proxyUserId, ProxyStatus.ACTIVE))
                .thenReturn(List.of(live));

            assertThat(service.getMyProxies(auth).getFirst().isRevocableByMe()).isTrue();
            assertThat(service.getMyProxyAccess(auth).getFirst().isRevocableByMe()).isFalse();
        }

        @Test
        @DisplayName("getMyProxies shows expired-but-ACTIVE rows with effective status EXPIRED")
        void myProxies_effectiveExpiredStatus() {
            grantor.setUser(new User());
            PatientProxy expired = buildGrant("ALL", LocalDateTime.now().minusDays(5));

            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(proxyUserId));
            when(patientRepository.findByUserId(proxyUserId)).thenReturn(Optional.of(grantor));
            when(patientProxyRepository.findByGrantorPatient_IdAndStatus(grantorPatientId, ProxyStatus.ACTIVE))
                    .thenReturn(List.of(expired));

            List<ProxyResponseDTO> result = service.getMyProxies(auth);

            assertThat(result).hasSize(1);
            assertThat(result.get(0).getStatus()).isEqualTo(ProxyStatus.EXPIRED);
        }

        @Test
        @DisplayName("QA D6405/D6503: ended grants list newest first, with who gave them, and none is revocable")
        void myEndedProxies_newestFirstWithOrigin() {
            grantor.setUser(new User());
            PatientProxy older = buildGrant("ALL", null);
            older.setStatus(ProxyStatus.REVOKED);
            older.setRevokedAt(LocalDateTime.now().minusDays(10));
            PatientProxy newer = buildGrant("ALL", null);
            newer.setStatus(ProxyStatus.REVOKED);
            newer.setRevokedAt(LocalDateTime.now().minusDays(1));
            newer.setGrantedByStaffUserId(UUID.randomUUID());
            newer.setRelationshipVerifiedAt(LocalDateTime.now().minusDays(20));
            service.setMinorPortalRights(new com.example.hms.service.recordaccess.MinorPortalRightsGuard(
                mock(com.example.hms.service.AuditEventLogService.class), java.time.Clock.systemUTC()));
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(proxyUserId));
            when(patientRepository.findByUserId(proxyUserId)).thenReturn(Optional.of(grantor));
            when(patientProxyRepository.findByGrantorPatient_IdAndStatusIn(org.mockito.ArgumentMatchers.eq(grantorPatientId),
                    org.mockito.ArgumentMatchers.anyCollection()))
                    .thenReturn(List.of(older, newer));

            List<ProxyResponseDTO> result = service.getMyEndedProxies(auth);

            assertThat(result).extracting(ProxyResponseDTO::getId).containsExactly(newer.getId(), older.getId());
            assertThat(result.get(0).isGrantedAtDesk()).isTrue();
            assertThat(result.get(0).getRelationshipVerifiedAt()).isNotNull();
            assertThat(result.get(1).isGrantedAtDesk()).isFalse();
            assertThat(result).noneMatch(ProxyResponseDTO::isRevocableByMe);
        }

        @Test
        @DisplayName("QA D6405: a grant given during minority ends on the 18th birthday, and says so")
        void endedGrantLapsedAtMajorityCarriesTheBirthday() {
            grantor.setUser(new User());
            java.time.LocalDate born = java.time.LocalDate.now().minusYears(20);
            grantor.setDateOfBirth(born);
            PatientProxy lapsed = buildGrant("ALL", null);
            lapsed.setStatus(ProxyStatus.EXPIRED);
            lapsed.setCreatedAt(LocalDateTime.now().minusYears(5));
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(proxyUserId));
            when(patientRepository.findByUserId(proxyUserId)).thenReturn(Optional.of(grantor));
            when(patientProxyRepository.findByGrantorPatient_IdAndStatusIn(org.mockito.ArgumentMatchers.eq(grantorPatientId),
                    org.mockito.ArgumentMatchers.anyCollection()))
                    .thenReturn(List.of(lapsed));

            assertThat(service.getMyEndedProxies(auth).getFirst().getEndedAt())
                .isEqualTo(born.plusYears(18).atStartOfDay());
        }
    }

    @Nested
    @DisplayName("QA D893: a refused grant tells the patient what to fix, in their language")
    class GrantProxyRefusals {

        @org.junit.jupiter.api.AfterEach
        void resetMessages() {
            com.example.hms.utility.MessageUtil.setMessageSource(null);
            org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        }

        private static final String NEUTRAL = "Cet identifiant ne correspond à aucun compte patient ou aidant "
            + "pouvant recevoir cet accès. Vérifiez-le auprès de la personne.";

        private void grantorSignedInFrench() {
            com.example.hms.utility.MessageUtil.setMessageSource(com.example.hms.i18n.TestMessageSources.bundles());
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.FRENCH);
            User grantorUser = new User();
            grantorUser.setId(UUID.randomUUID());
            grantor.setUser(grantorUser);
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(grantorUser.getId()));
            when(patientRepository.findByUserId(grantorUser.getId())).thenReturn(Optional.of(grantor));
        }

        private ProxyGrantRequestDTO grantTo(String username) {
            return ProxyGrantRequestDTO.builder()
                    .proxyUsername(username)
                    .relationship(ProxyRelationship.CAREGIVER)
                    .permissions("VIEW_APPOINTMENTS")
                    .build();
        }

        @Test
        @DisplayName("D4266: an identifier nobody holds is refused with the neutral sentence")
        void unknownIdentifierIsRefusedNeutrally() {
            grantorSignedInFrench();
            when(userRepository.findByUsername("inconnu.xyz")).thenReturn(Optional.empty());
            ProxyGrantRequestDTO dto = grantTo(" inconnu.xyz ");

            assertThatThrownBy(() -> service.grantProxy(auth, dto))
                    .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class)
                    .hasMessage(NEUTRAL);
            verify(patientProxyRepository, never()).save(any());
        }

        @Test
        @DisplayName("D4266: an account that cannot use family access gets the same answer as nobody, and no grant")
        void anAccountThatCannotUseItIsRefusedTheSameWay() {
            grantorSignedInFrench();
            User doctor = new User();
            doctor.setId(UUID.randomUUID());
            doctor.setUsername("dr.kone");
            doctor.setFirstName("Mariam");
            doctor.setLastName("Koné");
            doctor.setActive(true);
            holdsRole(doctor, "ROLE_DOCTOR");
            User switchedOff = new User();
            switchedOff.setId(UUID.randomUUID());
            switchedOff.setUsername("parti.x");
            switchedOff.setActive(false);
            holdsRole(switchedOff, "ROLE_PATIENT");
            when(userRepository.findByUsername("dr.kone")).thenReturn(Optional.of(doctor));
            when(userRepository.findByUsername("parti.x")).thenReturn(Optional.of(switchedOff));

            for (String username : List.of("dr.kone", "parti.x")) {
                ProxyGrantRequestDTO dto = grantTo(username);
                assertThatThrownBy(() -> service.grantProxy(auth, dto))
                        .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class)
                        .hasMessage(NEUTRAL)
                        .hasMessageNotContaining("Mariam")
                        .hasMessageNotContaining("Koné");
            }
            verify(patientProxyRepository, never()).save(any());
        }

        @Test
        @DisplayName("D4266: after five refusals the form stops answering for the hour, also for a valid identifier")
        void refusalsAreCounted() {
            grantorSignedInFrench();
            when(userRepository.findByUsername(org.mockito.ArgumentMatchers.startsWith("essai"))).thenReturn(Optional.empty());
            for (int attempt = 1; attempt <= 5; attempt++) {
                ProxyGrantRequestDTO dto = grantTo("essai" + attempt);
                assertThatThrownBy(() -> service.grantProxy(auth, dto)).hasMessage(NEUTRAL);
            }

            ProxyGrantRequestDTO valid = grantTo("caregiver.sam");
            assertThatThrownBy(() -> service.grantProxy(auth, valid))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .extracting("messageKey").isEqualTo("portal.proxy.tooManyAttempts");
            verify(userRepository, never()).findByUsername("caregiver.sam");
            verify(patientProxyRepository, never()).save(any());
        }

        @Test
        @DisplayName("D4266: the grantor reads back the identifier they typed, not the holder's name or account id")
        void theGrantorDoesNotReadTheHoldersName() {
            grantorSignedInFrench();
            when(userRepository.findByUsername("caregiver.sam")).thenReturn(Optional.of(proxyUser));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                    grantorPatientId, proxyUserId, ProxyStatus.ACTIVE)).thenReturn(Optional.empty());
            when(patientProxyRepository.save(any(PatientProxy.class))).thenAnswer(inv -> inv.getArgument(0));
            when(patientProxyRepository.findByGrantorPatient_IdAndStatus(grantorPatientId, ProxyStatus.ACTIVE))
                    .thenReturn(List.of(buildGrant("ALL", null)));

            ProxyResponseDTO granted = service.grantProxy(auth, grantTo("caregiver.sam"));
            ProxyResponseDTO listed = service.getMyProxies(auth).get(0);

            for (ProxyResponseDTO seen : List.of(granted, listed)) {
                assertThat(seen.getProxyUsername()).isEqualTo("caregiver.sam");
                assertThat(seen.getProxyDisplayName()).isEqualTo("caregiver.sam");
                assertThat(seen.getProxyUserId()).isNull();
            }
        }
    }

    @Nested
    @DisplayName("grantProxy canonical storage")
    class GrantProxyCanonical {

        @Test
        @DisplayName("legacy vocabulary is stored in canonical VIEW_* form")
        void legacyGrant_storedCanonical() {
            User grantorUser = new User();
            grantorUser.setId(UUID.randomUUID());
            grantor.setUser(grantorUser);

            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(grantorUser.getId()));
            when(patientRepository.findByUserId(grantorUser.getId())).thenReturn(Optional.of(grantor));
            when(userRepository.findByUsername("caregiver.sam")).thenReturn(Optional.of(proxyUser));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                    grantorPatientId, proxyUserId, ProxyStatus.ACTIVE)).thenReturn(Optional.empty());
            when(patientProxyRepository.save(any(PatientProxy.class))).thenAnswer(inv -> inv.getArgument(0));

            ProxyGrantRequestDTO dto = ProxyGrantRequestDTO.builder()
                    .proxyUsername("caregiver.sam")
                    .relationship(ProxyRelationship.CAREGIVER)
                    .permissions("appointments, Medications")
                    .build();

            service.grantProxy(auth, dto);

            ArgumentCaptor<PatientProxy> captor = ArgumentCaptor.forClass(PatientProxy.class);
            verify(patientProxyRepository).save(captor.capture());
            assertThat(captor.getValue().getPermissions()).isEqualTo("VIEW_APPOINTMENTS,VIEW_MEDICATIONS");
        }
    }

    @Nested
    @DisplayName("revokeProxy (QA D1186 class)")
    class RevokeProxy {

        @Test
        @DisplayName("a revoked grant is not revoked again: revokedAt keeps the first revocation")
        void revokedGrantIsNotRevokedAgain_D1186() {
            User grantorUser = new User();
            grantorUser.setId(UUID.randomUUID());
            grantor.setUser(grantorUser);
            LocalDateTime firstRevocation = LocalDateTime.now().minusDays(3);
            PatientProxy grant = buildGrant("ALL", null);
            grant.setStatus(ProxyStatus.REVOKED);
            grant.setRevokedAt(firstRevocation);

            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(grantorUser.getId()));
            when(patientRepository.findByUserId(grantorUser.getId())).thenReturn(Optional.of(grantor));
            when(patientProxyRepository.findById(grant.getId())).thenReturn(Optional.of(grant));

            UUID grantId = grant.getId();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.revokeProxy(auth, grantId))
                    .isInstanceOf(com.example.hms.exception.BusinessException.class)
                    .extracting("messageKey").isEqualTo("proxyGrant.alreadyRevoked");
            assertThat(grant.getRevokedAt()).isEqualTo(firstRevocation);
            verify(patientProxyRepository, never()).save(any());
        }
    }

    @Nested
    @DisplayName("QA D1464 / D1468: what a new grant may say")
    class NewGrantRules {

        private void grantorSignedIn() {
            User grantorUser = new User();
            grantorUser.setId(UUID.randomUUID());
            grantor.setUser(grantorUser);
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(grantorUser.getId()));
            when(patientRepository.findByUserId(grantorUser.getId())).thenReturn(Optional.of(grantor));
            when(userRepository.findByUsername("caregiver.sam")).thenReturn(Optional.of(proxyUser));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                    grantorPatientId, proxyUserId, ProxyStatus.ACTIVE)).thenReturn(Optional.empty());
        }

        private ProxyGrantRequestDTO.ProxyGrantRequestDTOBuilder grant() {
            return ProxyGrantRequestDTO.builder().proxyUsername("caregiver.sam")
                    .relationship(com.example.hms.enums.ProxyRelationship.values()[0]).permissions("ALL");
        }

        @Test
        @DisplayName("an end date in the past is refused on its field, and nothing is saved")
        void pastExpiryRefused() {
            grantorSignedIn();
            ProxyGrantRequestDTO dto = grant().expiresAt(java.time.LocalDateTime.of(2020, 1, 1, 0, 0)).build();

            assertThatThrownBy(() -> service.grantProxy(auth, dto))
                    .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                        refused -> assertThat(refused.getField()).isEqualTo("expiresAt"));
            verify(patientProxyRepository, never()).save(any());
        }

        @Test
        @DisplayName("no end date (open-ended) and an end date ahead are both granted")
        void openEndedAndFutureGranted() {
            grantorSignedIn();
            when(patientProxyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            service.grantProxy(auth, grant().build());
            service.grantProxy(auth, grant().expiresAt(java.time.LocalDateTime.now(java.time.ZoneId.systemDefault()).plusDays(1)).build());

            verify(patientProxyRepository, times(2)).save(any());
        }

        @Test
        @DisplayName("an unknown scope is refused on permissions; every known and legacy scope passes")
        void unknownScopeRefused() {
            grantorSignedIn();
            when(patientProxyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
            ProxyGrantRequestDTO banana = grant().permissions("VIEW_BILLING,BANANA").build();

            assertThatThrownBy(() -> service.grantProxy(auth, banana))
                    .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                        refused -> assertThat(refused.getField()).isEqualTo("permissions"));

            for (String known : List.of("ALL", "VIEW_APPOINTMENTS", "VIEW_MEDICATIONS", "VIEW_LAB_RESULTS", "VIEW_BILLING",
                    "VIEW_RECORDS", "appointments, Medications", "LAB_RESULTS,BILLING,RECORDS")) {
                service.grantProxy(auth, grant().permissions(known).build());
            }
            verify(patientProxyRepository, times(8)).save(any());
        }
    }

    @Nested
    @DisplayName("QA D4269: a minor's own family access, by age")
    class MinorsOwnFamilyAccess {

        private final com.example.hms.service.AuditEventLogService audit =
            org.mockito.Mockito.mock(com.example.hms.service.AuditEventLogService.class);

        private void signedInBorn(java.time.LocalDate dateOfBirth) {
            service.setMinorPortalRights(new com.example.hms.service.recordaccess.MinorPortalRightsGuard(
                audit, java.time.Clock.systemDefaultZone()));
            User grantorUser = new User();
            grantorUser.setId(UUID.randomUUID());
            grantor.setUser(grantorUser);
            grantor.setDateOfBirth(dateOfBirth);
            when(authUtils.resolveUserId(auth)).thenReturn(Optional.of(grantorUser.getId()));
            when(patientRepository.findByUserId(grantorUser.getId())).thenReturn(Optional.of(grantor));
        }

        private ProxyGrantRequestDTO fullAccess() {
            return ProxyGrantRequestDTO.builder().proxyUsername("caregiver.sam")
                .relationship(ProxyRelationship.CAREGIVER).permissions("ALL").build();
        }

        @org.junit.jupiter.params.ParameterizedTest
        @org.junit.jupiter.params.provider.ValueSource(ints = {9, 13, 14, 15, 17})
        @DisplayName("no minor gives another account access alone: refused before the other account is looked up, audited")
        void aMinorsGrantIsRefused(int age) {
            signedInBorn(java.time.LocalDate.now().minusYears(age).minusDays(1));
            ProxyGrantRequestDTO dto = fullAccess();

            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.grantProxy(auth, dto))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);

            verify(patientProxyRepository, never()).save(any());
            org.mockito.Mockito.verifyNoInteractions(userRepository);
            org.mockito.ArgumentCaptor<com.example.hms.payload.dto.AuditEventRequestDTO> row =
                org.mockito.ArgumentCaptor.forClass(com.example.hms.payload.dto.AuditEventRequestDTO.class);
            verify(audit).logEvent(row.capture());
            assertThat(row.getValue().getEventType())
                .isEqualTo(com.example.hms.enums.AuditEventType.MINOR_PORTAL_ACTION_REFUSED);
        }

        @Test
        @DisplayName("an adult's grant is unchanged")
        void anAdultGrantsAsBefore() {
            signedInBorn(java.time.LocalDate.now().minusYears(18));
            when(userRepository.findByUsername("caregiver.sam")).thenReturn(Optional.of(proxyUser));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                grantorPatientId, proxyUserId, ProxyStatus.ACTIVE)).thenReturn(Optional.empty());
            when(patientProxyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            service.grantProxy(auth, fullAccess());

            verify(patientProxyRepository).save(any());
            org.mockito.Mockito.verifyNoInteractions(audit);
        }

        @Test
        @DisplayName("review: a grant that lapsed at 18 does not block giving the same person access again")
        void aLapsedGrantDoesNotBlockGivingItAgain() {
            signedInBorn(java.time.LocalDate.now().minusYears(18).minusDays(5));
            PatientProxy lapsed = buildGrant("ALL", null);
            lapsed.setCreatedAt(LocalDateTime.now().minusYears(1));
            when(userRepository.findByUsername("caregiver.sam")).thenReturn(Optional.of(proxyUser));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                grantorPatientId, proxyUserId, ProxyStatus.ACTIVE)).thenReturn(Optional.of(lapsed));
            when(patientProxyRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

            service.grantProxy(auth, fullAccess());

            assertThat(lapsed.getStatus()).isEqualTo(ProxyStatus.EXPIRED);
            // The ended grant is flushed before the new one (V483's one-active-grant index), then the new one saved.
            verify(patientProxyRepository).saveAndFlush(lapsed);
            verify(patientProxyRepository, times(1)).save(any());

            // A live grant to the same person is still a duplicate.
            PatientProxy live = buildGrant("ALL", null);
            live.setCreatedAt(LocalDateTime.now().minusDays(1));
            when(patientProxyRepository.findByGrantorPatient_IdAndProxyUser_IdAndStatus(
                grantorPatientId, proxyUserId, ProxyStatus.ACTIVE)).thenReturn(Optional.of(live));
            ProxyGrantRequestDTO again = fullAccess();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.grantProxy(auth, again))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            assertThat(live.getStatus()).isEqualTo(ProxyStatus.ACTIVE);
        }

        @Test
        @DisplayName("at 13-14 a grant is not withdrawn alone; at 15-17 it is, except a verified parent's")
        void withdrawingByAge() {
            signedInBorn(java.time.LocalDate.now().minusYears(14));
            PatientProxy grant = buildGrant("ALL", null);
            when(patientProxyRepository.findById(grant.getId())).thenReturn(Optional.of(grant));
            UUID grantId = grant.getId();
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.revokeProxy(auth, grantId))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThat(grant.getStatus()).isEqualTo(ProxyStatus.ACTIVE);

            grantor.setDateOfBirth(java.time.LocalDate.now().minusYears(16));
            grant.setRelationship(ProxyRelationship.PARENT);
            grant.setRelationshipVerifiedAt(LocalDateTime.now().minusDays(10));
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.revokeProxy(auth, grantId))
                .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
            assertThat(grant.getStatus()).isEqualTo(ProxyStatus.ACTIVE);

            grant.setRelationshipVerifiedAt(null);
            service.revokeProxy(auth, grantId);
            assertThat(grant.getStatus()).isEqualTo(ProxyStatus.REVOKED);
        }

        @Test
        @DisplayName("an access given while the patient was a minor no longer opens the record once they are 18")
        void aGrantFromMinorityIsEndedAtMajority() {
            grantor.setDateOfBirth(java.time.LocalDate.now().minusYears(18).minusDays(5));
            PatientProxy grant = buildGrant("ALL", null);
            grant.setCreatedAt(LocalDateTime.now().minusYears(1));
            stubActiveGrant(grant);

            org.assertj.core.api.Assertions.assertThatThrownBy(
                    () -> service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
            org.mockito.Mockito.verifyNoInteractions(appointmentService);

            // Given again after the birthday: the adult's own decision.
            grant.setCreatedAt(LocalDateTime.now().minusDays(2));
            when(patientRepository.findByIdUnscoped(grantorPatientId)).thenReturn(Optional.of(grantor));
            when(appointmentService.getAppointmentsForProxy(grantorPatientId)).thenReturn(List.of());
            assertThat(service.getProxyAppointments(auth, grantorPatientId, Locale.ENGLISH)).isEmpty();
        }
    }
}
