package com.example.hms.service;

import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.UserRoleHospitalAssignmentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AssignmentAction;
import com.example.hms.payload.dto.PatientPortalActivationStateDTO;
import com.example.hms.payload.dto.PatientPortalActivationStateDTO.Invitation;
import com.example.hms.payload.dto.PortalActivationSmsStatusDTO;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.repository.UserRoleRepository;
import com.example.hms.security.provider.FacilityAssignmentGuard;
import com.example.hms.service.recordaccess.MinorPortalRightsGuard;
import com.example.hms.service.sms.SmsDeliveryReceiptService;
import com.example.hms.service.support.AssignmentReferences;
import com.example.hms.service.support.UserAccountAccess;
import com.example.hms.utility.ActivationDeliveryTracker;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;
import com.example.hms.model.PatientHospitalRegistration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.provider.EnumSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * QA R108-01 guard, server half: on the patient page the desk's « Afficher le code d'activation » and « Renvoyer
 * l'activation » are shown only from {@code GET /patients/{id}/portal-activation}'s {@code availableActions}, so for
 * every invitation state and caller the desk meets, an action is listed exactly when its endpoint
 * ({@code POST /code}, {@code POST /resend}) takes it. And the state says {@link Invitation#NONE} exactly when the
 * SMS status would answer 404, so the card never asks for it on a patient without an invitation here.
 *
 * <p>A new refusal added to {@code revealPatientActivationCode} or {@code resendPatientActivation} without the
 * matching clause in {@code patientActivationState} (or the reverse) fails here. The re-send cooldown is out of
 * scope, as in {@code AssignmentAvailableActionsAgreementTest}: it is answered on submit, and the card counts it down.
 */
@ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PatientActivationAvailableActionsAgreementTest {

    @Mock private SmsService smsService;
    @Mock private EmailService emailService;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private AssignmentLinkService assignmentLinkService;
    @Mock private UserRepository userRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRoleRepository userRoleRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private OrganizationRepository organizationRepository;
    @Spy private UserRoleHospitalAssignmentMapper mapper = new UserRoleHospitalAssignmentMapper();
    @Mock private MessageSource messageSource;
    @Mock private FacilityAssignmentGuard facilityAssignmentGuard;
    @Mock private RoleValidator roleValidator;
    @Mock private com.example.hms.security.LoginAttemptService loginAttemptService;
    @Mock private StaffRepository staffRepository;
    @Mock private EncounterRepository encounterRepository;
    @Mock private UserAccountAccess accountAccess;
    @Mock private ApplicationEventPublisher eventPublisher;
    @Mock private AssignmentReferences assignmentReferences;
    @Mock private PatientRepository patientRepository;
    @Mock private com.example.hms.service.support.ActivationCodeBurner activationCodeBurner;
    @Mock private org.springframework.beans.factory.ObjectProvider<org.springframework.security.crypto.password.PasswordEncoder>
        passwordEncoderProvider;
    @Mock private PasswordResetService passwordResetService;
    @Mock private MinorPortalRightsGuard minorPortalRights;
    @Mock private SmsDeliveryReceiptService receipts;
    @Mock private com.example.hms.repository.PatientHospitalRegistrationRepository registrations;

    @InjectMocks
    private UserRoleHospitalAssignmentServiceImpl service;

    private static final UUID HOSPITAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID OTHER_HOSPITAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a2");
    private static final UUID PATIENT_ID = UUID.fromString("00000000-0000-0000-0000-0000000000f1");
    private static final UUID ROW_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID HOLDER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID CALLER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");

    /** Who opens the patient page: the two desk roles the endpoints admit, and a clinician who is not one. */
    enum Caller {
        RECEPTIONIST("ROLE_RECEPTIONIST"), HOSPITAL_ADMIN("ROLE_HOSPITAL_ADMIN"), NURSE("ROLE_NURSE");

        final String role;

        Caller(String role) {
            this.role = role;
        }
    }

    /** The patient record and its PATIENT invitation, as a change to the default (pending, fresh code, here). */
    enum InvitationState {
        PENDING_FRESH_CODE(c -> { }),
        PENDING_CODE_EXPIRED(c -> c.row.setConfirmationSentAt(LocalDateTime.now().minusDays(30))),
        PENDING_CODE_BURNED(c -> c.row.setConfirmationCode(null)),
        PENDING_NEVER_SENT(c -> c.row.setConfirmationSentAt(null)),
        CONFIRMED_ACTIVE(c -> {
            c.row.setActive(true);
            c.row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(2));
        }),
        VERIFIED_SWITCHED_OFF(c -> c.row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(2))),
        AT_ARCHIVED_HOSPITAL(c -> c.row.getHospital().setLifecycleState(HospitalLifecycleState.ARCHIVED)),
        PATIENT_RECORDED_DECEASED(c -> c.patient.setDeceasedAt(LocalDateTime.now().minusDays(1))),
        CHILD_UNDER_13(c -> c.child = true),
        NO_PORTAL_ACCOUNT(c -> c.patient.setUser(null)),
        INVITATION_AT_ANOTHER_HOSPITAL(c -> c.row.getHospital().setId(OTHER_HOSPITAL_ID)),
        STAFF_ROW_ONLY(c -> c.row.setRole(role("ROLE_NURSE"))),
        NO_PATIENT_RECORD(c -> c.patientExists = false);

        final Consumer<Case> shape;

        InvitationState(Consumer<Case> shape) {
            this.shape = shape;
        }
    }

    /** One fresh world: the patient, the invitation row, and the switches a state flips. */
    static final class Case {
        final Patient patient = new Patient();
        final UserRoleHospitalAssignment row = new UserRoleHospitalAssignment();
        boolean child;
        boolean patientExists = true;
        /** Registered at HOSPITAL_ID (PatientHospitalRegistration), as every state above but the review cases. */
        boolean registered = true;
    }

    private final AtomicReference<Case> current = new AtomicReference<>();

    static Stream<Arguments> cases() {
        return Stream.of(Caller.values()).flatMap(who -> Stream.of(InvitationState.values())
            .map(state -> Arguments.of(who, state)));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        ActivationDeliveryTracker.close();
    }

    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("cases")
    void theListedActionsAreExactlyTheOnesTheEndpointsTake(Caller who, InvitationState state) {
        setUp(who, state);
        PatientPortalActivationStateDTO shown = service.patientActivationState(PATIENT_ID, HOSPITAL_ID);
        assertThat(shown).as("the state always answers").isNotNull();
        assertThat(shown.availableActions()).as("the state always lists its actions").isNotNull();

        List<String> disagreements = new ArrayList<>();
        for (AssignmentAction action : List.of(AssignmentAction.REVEAL_CODE, AssignmentAction.RESEND_ACTIVATION)) {
            setUp(who, state);
            String outcome = attempt(action, who);
            if ("taken".equals(outcome) != shown.availableActions().contains(action)) {
                disagreements.add(action + ": listed=" + shown.availableActions().contains(action)
                    + ", endpoint=" + outcome);
            }
        }
        assertThat(disagreements).as("%s on a %s patient: state=%s", who, state, shown).isEmpty();
        assertThat(shown.availableActions())
            .as("nothing but the two desk actions is offered on the patient page")
            .isSubsetOf(AssignmentAction.REVEAL_CODE, AssignmentAction.RESEND_ACTIVATION);
    }

    /** The card asks for no SMS status the server would answer 404 to: NONE is exactly that case. */
    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("cases")
    void noneIsExactlyWhereTheInvitationIsMissing(Caller who, InvitationState state) {
        setUp(who, state);
        PatientPortalActivationStateDTO shown = service.patientActivationState(PATIENT_ID, HOSPITAL_ID);

        setUp(who, state);
        boolean missing;
        try {
            service.patientActivationSmsStatus(PATIENT_ID, HOSPITAL_ID);
            missing = false;
        } catch (ResourceNotFoundException notFound) {
            missing = true;
        } catch (RuntimeException otherRefusal) {
            // The death or the age rule: the invitation exists, the status is refused for another reason.
            missing = false;
        }
        assertThat(shown.invitation() == Invitation.NONE)
            .as("%s on a %s patient: state=%s, sms-status 404=%s", who, state, shown.invitation(), missing)
            .isEqualTo(missing);
        if (shown.invitation() == Invitation.NONE) {
            assertThat(shown.availableActions()).isEmpty();
            assertThat(shown.sms()).isNull();
        }
    }

    /** The state reads the tracked SMS of the invitation it found, and refuses nothing (no audit of a refusal). */
    @ParameterizedTest(name = "{0} / {1}")
    @MethodSource("cases")
    void theStateNeverRefusesAndAuditsNothing(Caller who, InvitationState state) {
        setUp(who, state);
        assertThatCode(() -> service.patientActivationState(PATIENT_ID, HOSPITAL_ID)).doesNotThrowAnyException();
        verifyNoInteractions(auditEventLogService);
        verify(minorPortalRights, never()).requireActivatable(any());
    }

    /** "taken" when the endpoint returns, else the refusal's class. */
    private String attempt(AssignmentAction action, Caller who) {
        try {
            switch (action) {
                case REVEAL_CODE -> service.revealPatientActivationCode(PATIENT_ID, HOSPITAL_ID);
                case RESEND_ACTIVATION -> {
                    ActivationDeliveryTracker.open();
                    service.resendPatientActivation(PATIENT_ID, HOSPITAL_ID);
                }
                default -> throw new IllegalStateException("not a desk action: " + action);
            }
            return "taken";
        } catch (RuntimeException refused) {
            return refused.getClass().getSimpleName() + " (" + who + ")";
        } finally {
            ActivationDeliveryTracker.close();
        }
    }

    private void setUp(Caller who, InvitationState state) {
        setUp(who, state, true);
    }

    private void setUp(Caller who, InvitationState state, boolean registered) {
        reset(assignmentRepository, patientRepository, minorPortalRights, auditEventLogService,
            accountAccess, userRepository, receipts, smsService, emailService, registrations);
        Case c = new Case();
        c.registered = registered;
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        hospital.setName("Hospital A");
        hospital.setCode("HA01");
        User holder = new User();
        holder.setId(HOLDER_ID);
        holder.setUsername("patient-0001");
        holder.setActive(false);
        c.patient.setId(PATIENT_ID);
        c.patient.setUser(holder);
        c.patient.setDateOfBirth(LocalDate.now().minusYears(30));
        c.row.setId(ROW_ID);
        c.row.setUser(holder);
        c.row.setRole(role("ROLE_PATIENT"));
        c.row.setHospital(hospital);
        c.row.setActive(false);
        c.row.setAssignmentCode("HA01-ROW-0001");
        c.row.setConfirmationCode("123456");
        c.row.setConfirmationSentAt(LocalDateTime.now().minusMinutes(30));
        state.shape.accept(c);
        current.set(c);

        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("desk", "x",
            List.of(new SimpleGrantedAuthority(who.role))));
        User caller = new User();
        caller.setId(CALLER_ID);
        caller.setUsername("desk");
        when(accountAccess.currentUserId()).thenReturn(Optional.of(CALLER_ID));
        when(userRepository.findById(CALLER_ID)).thenReturn(Optional.of(caller));
        when(messageSource.getMessage(anyString(), any(), anyString(), any())).thenAnswer(inv -> inv.getArgument(2));

        when(patientRepository.findByIdUnscoped(PATIENT_ID))
            .thenAnswer(inv -> c.patientExists ? Optional.of(c.patient) : Optional.empty());
        when(patientRepository.findIdsByUserId(HOLDER_ID)).thenReturn(List.of(PATIENT_ID));
        when(assignmentRepository.findByUserId(HOLDER_ID)).thenAnswer(inv -> List.of(c.row));
        when(assignmentRepository.findById(ROW_ID)).thenAnswer(inv -> Optional.of(c.row));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(assignmentRepository.saveAndFlush(any())).thenAnswer(inv -> inv.getArgument(0));
        // The re-send claim, as its SQL decides it (no cooldown in play here).
        when(assignmentRepository.claimDeskActivationResend(eq(ROW_ID), anyString(), any(), any(), any()))
            .thenAnswer(inv -> {
                UserRoleHospitalAssignment r = c.row;
                boolean closed = r.getHospital() != null
                    && FacilityAssignmentGuard.isClosed(r.getHospital().getLifecycleState());
                return !Boolean.TRUE.equals(r.getActive()) && r.getConfirmationVerifiedAt() == null && !closed ? 1 : 0;
            });

        // QA D4269: the guard's refusal and its no-audit question answer alike (MinorPortalRightsGuard).
        when(minorPortalRights.mayHaveOwnAccount(any())).thenReturn(!c.child);
        if (c.child) {
            doThrow(new com.example.hms.exception.BusinessException("portal.minor.noAccountUnder13"))
                .when(minorPortalRights).requireActivatable(any());
        }
        service.setMinorPortalRights(minorPortalRights);
        service.setPasswordResetService(passwordResetService);
        when(receipts.latestActivationSms(ROW_ID, HOSPITAL_ID)).thenReturn(Optional.of(
            new PortalActivationSmsStatusDTO("ACCEPTED", LocalDateTime.now().minusMinutes(30), "+000*****00",
                false, true, false)));
        service.setSmsDeliveryReceipts(receipts);
        // The application context always injects it (review of #1711): the matrix runs as production does.
        // Only an ACTIVE registration counts (review of #1729): a deactivated one keeps its row.
        lenient().when(registrations.findByPatientIdAndHospitalIdAndActiveTrue(PATIENT_ID, HOSPITAL_ID))
            .thenAnswer(inv -> c.registered
                ? Optional.of(new PatientHospitalRegistration()) : Optional.empty());
        lenient().when(registrations.existsByPatientIdAndHospitalId(PATIENT_ID, HOSPITAL_ID))
            .thenAnswer(inv -> c.registered);
        service.setRegistrations(registrations);
    }

    /** Review of #1711: a patient registered here without an invitation is NONE (200), never the unknown 404. */
    @Test
    void aRegisteredPatientWithoutAnInvitationIsNone() {
        setUp(Caller.RECEPTIONIST, InvitationState.STAFF_ROW_ONLY, true);
        PatientPortalActivationStateDTO shown = service.patientActivationState(PATIENT_ID, HOSPITAL_ID);
        assertThat(shown.invitation()).isEqualTo(Invitation.NONE);
        assertThat(shown.availableActions()).isEmpty();
    }

    /**
     * Review of #1711: the four entry points hold one hospital scope. A patient not registered here whose PATIENT
     * assignment remains is unknown to the state (404) AND to the reveal, the re-send and the SMS status (404): no
     * code shown, nothing sent, nothing audited.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Caller.class, names = {"RECEPTIONIST", "HOSPITAL_ADMIN"})
    void aPatientNotRegisteredHereIsUnknownToEveryPath(Caller who) {
        setUp(who, InvitationState.PENDING_FRESH_CODE, false);
        assertThatThrownBy(() -> service.patientActivationState(PATIENT_ID, HOSPITAL_ID))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(
                () -> service.revealPatientActivationCode(PATIENT_ID, HOSPITAL_ID))
            .as("reveal").isInstanceOf(ResourceNotFoundException.class);
        ActivationDeliveryTracker.open();
        assertThatThrownBy(() -> service.resendPatientActivation(PATIENT_ID, HOSPITAL_ID))
            .as("re-send").isInstanceOf(ResourceNotFoundException.class);
        ActivationDeliveryTracker.close();
        assertThatThrownBy(
                () -> service.patientActivationSmsStatus(PATIENT_ID, HOSPITAL_ID))
            .as("sms status").isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(auditEventLogService, smsService, emailService);
        verify(assignmentRepository, never())
            .claimDeskActivationResend(any(), anyString(), any(), any(), any());
    }

    /**
     * Review of #1729 (Rex): the check is the ACTIVE registration at the ACTING hospital, not "registered somewhere"
     * nor "active somewhere". The patient's registration here was deactivated and one at another hospital is active;
     * every patient-level and any-hospital check is made to answer « yes », so a check that used any of them would
     * let the desk act. All four paths answer 404. Positive control: once the registration here is active again, the
     * same desk acts.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Caller.class, names = {"RECEPTIONIST", "HOSPITAL_ADMIN"})
    void anActiveRegistrationElsewhereDoesNotOpenTheDeskHere(Caller who) {
        setUp(who, InvitationState.PENDING_FRESH_CODE, true);
        PatientHospitalRegistration here = new PatientHospitalRegistration();
        here.setActive(false);
        PatientHospitalRegistration elsewhere = new PatientHospitalRegistration();
        elsewhere.setActive(true);
        when(registrations.findByPatientIdAndHospitalIdAndActiveTrue(PATIENT_ID, HOSPITAL_ID)).thenReturn(Optional.empty());
        when(registrations.findByPatientIdAndHospitalIdAndActiveTrue(PATIENT_ID, OTHER_HOSPITAL_ID))
            .thenReturn(Optional.of(elsewhere));
        when(registrations.existsByPatientIdAndHospitalId(PATIENT_ID, HOSPITAL_ID)).thenReturn(true);
        when(registrations.existsByPatientIdAndHospitalId(PATIENT_ID, OTHER_HOSPITAL_ID)).thenReturn(true);
        when(registrations.findByPatientIdAndHospitalId(PATIENT_ID, HOSPITAL_ID)).thenReturn(Optional.of(here));
        when(registrations.existsByPatientId(PATIENT_ID)).thenReturn(true);
        when(registrations.existsByPatientIdAndHospitalIdIn(eq(PATIENT_ID), any())).thenReturn(true);
        when(registrations.findByPatientId(PATIENT_ID)).thenReturn(List.of(here, elsewhere));

        assertThatThrownBy(() -> service.patientActivationState(PATIENT_ID, HOSPITAL_ID))
            .as("state (the advertised actions)").isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.revealPatientActivationCode(PATIENT_ID, HOSPITAL_ID))
            .as("reveal").isInstanceOf(ResourceNotFoundException.class);
        ActivationDeliveryTracker.open();
        try {
            assertThatThrownBy(() -> service.resendPatientActivation(PATIENT_ID, HOSPITAL_ID))
                .as("re-send").isInstanceOf(ResourceNotFoundException.class);
        } finally {
            ActivationDeliveryTracker.close();
        }
        assertThatThrownBy(() -> service.patientActivationSmsStatus(PATIENT_ID, HOSPITAL_ID))
            .as("sms status").isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(auditEventLogService, smsService, emailService);

        // Positive control: the registration here is active again.
        here.setActive(true);
        when(registrations.findByPatientIdAndHospitalIdAndActiveTrue(PATIENT_ID, HOSPITAL_ID)).thenReturn(Optional.of(here));
        assertThatCode(() -> service.patientActivationState(PATIENT_ID, HOSPITAL_ID)).as("state")
            .doesNotThrowAnyException();
        assertThatCode(() -> service.revealPatientActivationCode(PATIENT_ID, HOSPITAL_ID)).as("reveal")
            .doesNotThrowAnyException();
        assertThatCode(() -> service.patientActivationSmsStatus(PATIENT_ID, HOSPITAL_ID)).as("sms status")
            .doesNotThrowAnyException();
        ActivationDeliveryTracker.open();
        try {
            assertThatCode(() -> service.resendPatientActivation(PATIENT_ID, HOSPITAL_ID)).as("re-send")
                .doesNotThrowAnyException();
        } finally {
            ActivationDeliveryTracker.close();
        }
    }

    /**
     * Review of #1729: a registration that ended keeps its row (active = false). A patient whose registration here
     * was deactivated, with a PATIENT assignment left behind, is unknown to all four paths: no code, nothing sent,
     * nothing audited.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Caller.class, names = {"RECEPTIONIST", "HOSPITAL_ADMIN"})
    void aDeactivatedRegistrationIsUnknownToEveryPath(Caller who) {
        setUp(who, InvitationState.PENDING_FRESH_CODE, true);
        // The row is still there; it is no longer active.
        when(registrations.findByPatientIdAndHospitalIdAndActiveTrue(PATIENT_ID, HOSPITAL_ID)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.patientActivationState(PATIENT_ID, HOSPITAL_ID))
            .as("state").isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(
                () -> service.revealPatientActivationCode(PATIENT_ID, HOSPITAL_ID))
            .as("reveal").isInstanceOf(ResourceNotFoundException.class);
        ActivationDeliveryTracker.open();
        assertThatThrownBy(() -> service.resendPatientActivation(PATIENT_ID, HOSPITAL_ID))
            .as("re-send").isInstanceOf(ResourceNotFoundException.class);
        ActivationDeliveryTracker.close();
        assertThatThrownBy(
                () -> service.patientActivationSmsStatus(PATIENT_ID, HOSPITAL_ID))
            .as("sms status").isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(auditEventLogService, smsService, emailService);
        verify(assignmentRepository, never())
            .claimDeskActivationResend(any(), anyString(), any(), any(), any());
    }

    /**
     * Review of #1711: a closed hospital takes no activation (activateVerifiedAssignment, QA D789), so with a fresh
     * code it offers NEITHER action, and the reveal refuses as the re-send does. Asserted outright: the agreement
     * matrix alone passes when the state and the endpoint share the same wrong policy.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Caller.class, names = {"RECEPTIONIST", "HOSPITAL_ADMIN"})
    void anArchivedHospitalOffersNeitherAction(Caller who) {
        setUp(who, InvitationState.AT_ARCHIVED_HOSPITAL, true);
        PatientPortalActivationStateDTO shown = service.patientActivationState(PATIENT_ID, HOSPITAL_ID);
        assertThat(shown.invitation()).isEqualTo(Invitation.PENDING);
        assertThat(shown.availableActions()).isEmpty();
        assertThatThrownBy(
                () -> service.revealPatientActivationCode(PATIENT_ID, HOSPITAL_ID))
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verifyNoInteractions(auditEventLogService);
    }

    private static Role role(String code) {
        Role role = new Role();
        role.setId(UUID.nameUUIDFromBytes(code.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        role.setCode(code);
        role.setName(code);
        return role;
    }
}
