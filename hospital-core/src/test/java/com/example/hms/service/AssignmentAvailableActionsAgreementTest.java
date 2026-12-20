package com.example.hms.service;

import com.example.hms.enums.HospitalLifecycleState;
import com.example.hms.mapper.UserRoleHospitalAssignmentMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AssignmentAction;
import com.example.hms.payload.dto.UserRoleHospitalAssignmentRequestDTO;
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
import com.example.hms.service.support.AssignmentReferences;
import com.example.hms.service.support.UserAccountAccess;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.MessageSource;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * QA R107-07 guard, server half: for every row state and caller the
 * assignments page meets, an action is in the row's {@code availableActions}
 * exactly when its endpoint takes it. « Renvoyer l'activation » and the other
 * row buttons were shown from the row's own flags and answered 404; the portal
 * now shows a button only from this set, so the set and the endpoints must
 * never disagree. A new refusal added to an endpoint without the matching
 * clause in {@code availableActions} (or the reverse) fails here.
 *
 * <p>"Takes it": the endpoint returns without a refusal and changes the row
 * (a deactivate of a row with nothing left to switch off is a no-op, not an
 * action). Payload-dependent refusals (a new role, a duplicate, the re-send
 * cooldown, records still pointing at a row) are out of scope: the payload
 * here is the row as it stands.
 */
@org.junit.jupiter.api.extension.ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AssignmentAvailableActionsAgreementTest {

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

    @InjectMocks
    private UserRoleHospitalAssignmentServiceImpl service;

    private static final UUID HOSPITAL_ID = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    private static final UUID ROW_ID = UUID.fromString("00000000-0000-0000-0000-0000000000b1");
    private static final UUID HOLDER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000c1");
    private static final UUID CALLER_ID = UUID.fromString("00000000-0000-0000-0000-0000000000d1");
    private static final UUID OTHER_SUPER_ROW = UUID.fromString("00000000-0000-0000-0000-0000000000e1");

    /** Who asks: the platform's super-admin, or the hospital administrator of HOSPITAL_ID. */
    /** Each caller with the role it holds; an organisation administrator (ROLE_ADMIN) reaches the list, not every action. */
    enum Caller {
        SUPER_ADMIN("ROLE_SUPER_ADMIN"), HOSPITAL_ADMIN("ROLE_HOSPITAL_ADMIN"), ORGANISATION_ADMIN("ROLE_ADMIN");

        final String role;

        Caller(String role) {
            this.role = role;
        }
    }

    /** Each state of a row the assignments page lists, as a change to the default (a pending nurse row). */
    enum RowState {
        PENDING_REGISTERED_BY_CALLER(row -> row.setRegisteredBy(account(CALLER_ID))),
        PENDING_REGISTERED_BY_SOMEONE_ELSE(row -> row.setRegisteredBy(account(UUID.randomUUID()))),
        PENDING_REVOKED_NO_CODE(row -> {
            // deactivating an unverified invitation clears its code
            row.setRegisteredBy(account(CALLER_ID));
            row.setActive(false);
            row.setConfirmationCode(null);
        }),
        PENDING_CODE_EXPIRED(row -> {
            row.setRegisteredBy(account(CALLER_ID));
            row.setConfirmationSentAt(LocalDateTime.now().minusDays(30));
        }),
        PENDING_HOLDER_UNKNOWN_TO_CALLER(row -> row.setRegisteredBy(account(CALLER_ID))),
        ACTIVE_VERIFIED(row -> {
            row.setActive(true);
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        }),
        RETIRED_VERIFIED(row -> {
            row.setActive(false);
            row.setConfirmationCode(null);
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        }),
        ANOTHER_ADMINS_ROW(row -> {
            row.setRole(role("ROLE_HOSPITAL_ADMIN"));
            row.setActive(true);
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        }),
        CALLERS_OWN_ROW(row -> {
            row.getUser().setId(CALLER_ID);
            row.setRegisteredBy(account(CALLER_ID));
        }),
        CALLERS_OWN_RETIRED_ROW(row -> {
            row.getUser().setId(CALLER_ID);
            row.setActive(false);
            row.setConfirmationCode(null);
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        }),
        AT_ARCHIVED_HOSPITAL(row -> {
            row.getHospital().setLifecycleState(HospitalLifecycleState.ARCHIVED);
            row.setRegisteredBy(account(CALLER_ID));
        }),
        HOLDER_IS_A_SUPER_ADMIN(row -> row.setRegisteredBy(account(CALLER_ID))),
        LAST_LIVE_SUPER_ADMIN(row -> {
            row.setRole(role("ROLE_SUPER_ADMIN"));
            row.setHospital(null);
            row.setActive(true);
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        }),
        PENDING_PATIENT_UNDER_13(row -> {
            row.setRole(role("ROLE_PATIENT"));
            row.setRegisteredBy(account(CALLER_ID));
        }),
        RETIRED_PATIENT(row -> {
            row.setRole(role("ROLE_PATIENT"));
            row.setActive(false);
            row.setConfirmationCode(null);
            row.setConfirmationVerifiedAt(LocalDateTime.now().minusDays(3));
        });

        final Consumer<UserRoleHospitalAssignment> shape;

        RowState(Consumer<UserRoleHospitalAssignment> shape) {
            this.shape = shape;
        }
    }

    private final AtomicReference<UserRoleHospitalAssignment> current = new AtomicReference<>();
    private Caller caller;
    private RowState state;

    @ParameterizedTest(name = "{0}")
    @EnumSource(RowState.class)
    void superAdmin_theListedActionsAreExactlyTheOnesTheEndpointsTake(RowState rowState) {
        assertAgreement(Caller.SUPER_ADMIN, rowState);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RowState.class)
    void hospitalAdmin_theListedActionsAreExactlyTheOnesTheEndpointsTake(RowState rowState) {
        assertAgreement(Caller.HOSPITAL_ADMIN, rowState);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(RowState.class)
    void organisationAdmin_theListedActionsAreExactlyTheOnesTheEndpointsTake(RowState rowState) {
        assertAgreement(Caller.ORGANISATION_ADMIN, rowState);
    }

    /**
     * The roles the controller endpoint of {@code action} admits, read off its {@code @PreAuthorize}: the service
     * is never reached by a caller the endpoint refuses, so that refusal counts as the endpoint's answer.
     */
    private static boolean endpointAdmits(AssignmentAction action, Caller who) {
        String method = switch (action) {
            case EDIT, REACTIVATE -> "updateAssignment";
            case DELETE -> "deleteAssignment";
            case REGENERATE_CODE -> "regenerateAssignmentCode";
            case RESEND_ACTIVATION -> "resendNotification";
            case REVEAL_CODE -> "revealActivationCode";
            case DEACTIVATE -> "deactivateAssignment";
        };
        java.lang.reflect.Method handler = java.util.Arrays.stream(
                com.example.hms.controller.UserRoleHospitalAssignmentController.class.getDeclaredMethods())
            .filter(m -> m.getName().equals(method) && m.isAnnotationPresent(
                org.springframework.security.access.prepost.PreAuthorize.class))
            .findFirst().orElseThrow(() -> new IllegalStateException("no guarded handler " + method));
        String expression = handler.getAnnotation(org.springframework.security.access.prepost.PreAuthorize.class).value();
        java.util.regex.Matcher quoted = java.util.regex.Pattern.compile("'([A-Z_]+)'").matcher(expression);
        while (quoted.find()) {
            String role = quoted.group(1).startsWith("ROLE_") ? quoted.group(1) : "ROLE_" + quoted.group(1);
            if (role.equals(who.role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The staff page's « Désactiver » (DELETE /staff/{id}): the server lists a
     * record as retirable exactly when retireStaffAccessAtHospital takes it.
     */
    @ParameterizedTest(name = "{0} / {1}")
    @org.junit.jupiter.params.provider.MethodSource("staffCases")
    void staffDeactivate_theListedRecordsAreExactlyTheOnesTheEndpointTakes(Caller who, RowState rowState) {
        this.caller = who;
        this.state = rowState;
        setUp();
        UserRoleHospitalAssignment row = current.get();
        UUID staffId = UUID.randomUUID();
        UUID holderId = row.getUser().getId();
        boolean listed = service.staffAccessRetirable(List.of(new UserRoleHospitalAssignmentService.StaffAccessRef(
            staffId, holderId, HOSPITAL_ID, row.getId()))).contains(staffId);

        setUp();
        String outcome;
        try {
            service.retireStaffAccessAtHospital(holderId, HOSPITAL_ID, ROW_ID);
            outcome = "taken";
        } catch (RuntimeException refused) {
            outcome = refused.getClass().getSimpleName();
        }
        assertThat(listed).as("%s on a %s staff record: endpoint %s", who, rowState, outcome)
            .isEqualTo("taken".equals(outcome));
    }

    static java.util.stream.Stream<org.junit.jupiter.params.provider.Arguments> staffCases() {
        return java.util.stream.Stream.of(Caller.SUPER_ADMIN, Caller.HOSPITAL_ADMIN).flatMap(who -> java.util.stream.Stream.of(
                RowState.ACTIVE_VERIFIED, RowState.PENDING_REGISTERED_BY_CALLER, RowState.RETIRED_VERIFIED,
                RowState.ANOTHER_ADMINS_ROW, RowState.CALLERS_OWN_ROW, RowState.HOLDER_IS_A_SUPER_ADMIN)
            .map(state -> org.junit.jupiter.params.provider.Arguments.of(who, state)));
    }

    private void assertAgreement(Caller who, RowState rowState) {
        this.caller = who;
        this.state = rowState;
        Set<AssignmentAction> listed = freshServiceView();
        if (listed == null) {
            // A row the caller may not read is not listed either: then no endpoint takes it.
            listed = Set.of();
        }

        Map<AssignmentAction, String> taken = new EnumMap<>(AssignmentAction.class);
        for (AssignmentAction action : AssignmentAction.values()) {
            String outcome = attempt(action);
            taken.put(action, outcome);
        }
        List<String> disagreements = new ArrayList<>();
        for (AssignmentAction action : AssignmentAction.values()) {
            boolean endpointTakes = "taken".equals(taken.get(action));
            if (endpointTakes != listed.contains(action)) {
                disagreements.add(action + ": listed=" + listed.contains(action) + ", endpoint=" + taken.get(action));
            }
        }
        assertThat(disagreements)
            .as("%s on a %s row: availableActions=%s", who, rowState, listed)
            .isEmpty();
    }

    /**
     * Review of #1711: activateVerifiedAssignment refuses a row at a closed hospital (QA D789), so its code is a
     * dead one. Asserted outright, not only as agreement: the code is neither listed nor handed to its registrar,
     * and neither is a re-send, for every caller.
     */
    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Caller.class, names = {"SUPER_ADMIN", "HOSPITAL_ADMIN"})
    void anArchivedHospitalHandsOverNoCode(Caller who) {
        this.caller = who;
        this.state = RowState.AT_ARCHIVED_HOSPITAL;
        Set<AssignmentAction> listed = freshServiceView();
        // Sonar (#1729): the row is listed with its other actions (deactivate, at least), so the absence below
        // is asserted on a set that holds something; an empty set would pass it for the wrong reason.
        assertThat(listed).as("%s: the row's actions at an archived hospital", who).isNotEmpty();
        assertThat(listed).as("%s: neither the code nor a re-send at an archived hospital", who)
            .doesNotContain(AssignmentAction.REVEAL_CODE, AssignmentAction.RESEND_ACTIVATION);
        setUp();
        assertThatThrownBy(() -> service.revealActivationCode(ROW_ID))
            .as("%s: the registrar is not shown a code the activation would refuse", who)
            .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verifyNoInteractions(auditEventLogService);
    }

    /** The row as the list shows it to the caller. */
    private Set<AssignmentAction> freshServiceView() {
        setUp();
        Set<AssignmentAction> listed;
        try {
            listed = service.getAssignmentById(ROW_ID).getAvailableActions();
        } catch (com.example.hms.exception.ResourceNotFoundException unreadable) {
            return null;
        }
        assertThat(listed).as("every row the caller reads carries its actions").isNotNull();
        return listed;
    }

    /** Runs the endpoint of {@code action} on a fresh copy of the row: "taken" or why it was not. */
    private String attempt(AssignmentAction action) {
        if (!endpointAdmits(action, caller)) {
            return "AccessDenied (the endpoint's @PreAuthorize)";
        }
        setUp();
        boolean wasActive = Boolean.TRUE.equals(current.get().getActive());
        try {
            switch (action) {
                case EDIT -> service.updateAssignment(ROW_ID, sameRow(null));
                case REACTIVATE -> service.updateAssignment(ROW_ID, sameRow(true));
                case REGENERATE_CODE -> service.regenerateAssignmentCode(ROW_ID, false);
                case RESEND_ACTIVATION -> service.resendNotifications(ROW_ID);
                case REVEAL_CODE -> service.revealActivationCode(ROW_ID);
                case DEACTIVATE -> {
                    service.deactivateAssignment(ROW_ID);
                    if (mockingDetails(assignmentRepository).getInvocations().stream()
                            .noneMatch(inv -> inv.getMethod().getName().equals("save"))) {
                        return "no-op (nothing left to switch off)";
                    }
                }
                case DELETE -> service.deleteAssignment(ROW_ID);
            }
            if (action == AssignmentAction.REACTIVATE && (wasActive || !Boolean.TRUE.equals(current.get().getActive()))) {
                return "no-op (not switched on by it)";
            }
            return "taken";
        } catch (RuntimeException refused) {
            return refused.getClass().getSimpleName();
        }
    }

    private UserRoleHospitalAssignmentRequestDTO sameRow(Boolean active) {
        UserRoleHospitalAssignmentRequestDTO dto = new UserRoleHospitalAssignmentRequestDTO();
        dto.setActive(active);
        return dto;
    }

    private void setUp() {
        reset(assignmentRepository, accountAccess, roleValidator, userRepository,
            patientRepository, minorPortalRights);
        clearInvocations(eventPublisher, auditEventLogService);
        UserRoleHospitalAssignment row = buildRow();
        current.set(row);
        boolean superAdmin = caller == Caller.SUPER_ADMIN;

        when(messageSource.getMessage(anyString(), any(), anyString(), any())).thenAnswer(inv -> inv.getArgument(2));
        when(assignmentRepository.findById(ROW_ID)).thenAnswer(inv -> Optional.ofNullable(current.get()));
        when(assignmentRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        List<UserRoleHospitalAssignment> holderRows = new ArrayList<>(List.of(row));
        if (state == RowState.HOLDER_IS_A_SUPER_ADMIN) {
            UserRoleHospitalAssignment platform = new UserRoleHospitalAssignment();
            platform.setId(UUID.randomUUID());
            platform.setUser(row.getUser());
            platform.setRole(role("ROLE_SUPER_ADMIN"));
            platform.setActive(false);
            holderRows.add(platform);
        }
        when(assignmentRepository.findByUserId(row.getUser().getId())).thenReturn(holderRows);
        when(assignmentRepository.findAllByUserId(row.getUser().getId())).thenReturn(holderRows);
        when(assignmentRepository.findByUserIdIn(any())).thenReturn(holderRows);
        // The last-super-admin count: LAST_LIVE_SUPER_ADMIN is the only one; otherwise another remains.
        UserRoleHospitalAssignment another = new UserRoleHospitalAssignment();
        another.setId(OTHER_SUPER_ROW);
        when(assignmentRepository.findLiveAssignmentsWithRoleCodes(any()))
            .thenReturn(state == RowState.LAST_LIVE_SUPER_ADMIN ? List.of(row) : List.of(row, another));
        // The re-send claim, as its SQL decides it (no cooldown in play here).
        when(assignmentRepository.claimDeskActivationResend(eq(ROW_ID), anyString(), any(), any(), any()))
            .thenAnswer(inv -> {
                UserRoleHospitalAssignment r = current.get();
                boolean closed = r.getHospital() != null && FacilityAssignmentGuard.isClosed(r.getHospital().getLifecycleState());
                return !Boolean.TRUE.equals(r.getActive()) && r.getConfirmationVerifiedAt() == null && !closed ? 1 : 0;
            });

        when(accountAccess.assignmentScope()).thenReturn(superAdmin
            ? new UserAccountAccess.AssignmentScope(true, Set.of())
            : new UserAccountAccess.AssignmentScope(false, Set.of(HOSPITAL_ID)));
        UserAccountAccess.HolderReach reach = mock(UserAccountAccess.HolderReach.class);
        when(reach.everywhere()).thenReturn(superAdmin);
        when(reach.knowsHolderOf(any(), any()))
            .thenReturn(superAdmin || state != RowState.PENDING_HOLDER_UNKNOWN_TO_CALLER);
        when(reach.mayName(any())).thenReturn(true);
        when(accountAccess.holderReach()).thenReturn(reach);
        UserAccountAccess.Grant anywhere = mock(UserAccountAccess.Grant.class);
        when(accountAccess.requireMayGrant(any())).thenReturn(anywhere);
        when(accountAccess.currentUserId()).thenReturn(Optional.of(CALLER_ID));
        when(accountAccess.isSelf(any())).thenAnswer(inv -> {
            User target = inv.getArgument(0);
            return target != null && CALLER_ID.equals(target.getId());
        });
        when(roleValidator.isSuperAdminFromJwtClaim()).thenReturn(superAdmin);
        when(roleValidator.hasAnyAuthority("HOSPITAL_ADMIN", "SUPER_ADMIN")).thenReturn(caller != Caller.ORGANISATION_ADMIN);
        when(userRepository.findById(CALLER_ID)).thenReturn(Optional.of(account(CALLER_ID)));
        when(userRepository.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.claimFirstPassword(any(), any(), any())).thenReturn(1);
        when(userRepository.claimFirstPasswordNeverChanged(any(), any())).thenReturn(1);

        // QA D4269: the patient of PENDING_PATIENT_UNDER_13 is a child; the guard's
        // refusal and its no-audit question answer alike (MinorPortalRightsGuard).
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        boolean child = state == RowState.PENDING_PATIENT_UNDER_13;
        when(patientRepository.findIdsByUserId(row.getUser().getId())).thenReturn(List.of(patient.getId()));
        when(patientRepository.findByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        when(minorPortalRights.mayHaveOwnAccount(any())).thenReturn(!child);
        if (child) {
            doThrow(new com.example.hms.exception.BusinessException("minor.portal.activate.under13"))
                .when(minorPortalRights).requireActivatable(any());
        }
        service.setMinorPortalRights(minorPortalRights);
        service.setPasswordResetService(passwordResetService);
    }

    private UserRoleHospitalAssignment buildRow() {
        Hospital hospital = new Hospital();
        hospital.setId(HOSPITAL_ID);
        hospital.setName("Hospital A");
        hospital.setCode("HA01");
        User holder = account(HOLDER_ID);
        holder.setFirstName("Test");
        holder.setLastName("Holder");
        holder.setEmail("holder@example.test");
        UserRoleHospitalAssignment row = new UserRoleHospitalAssignment();
        row.setId(ROW_ID);
        row.setUser(holder);
        row.setRole(role("ROLE_NURSE"));
        row.setHospital(hospital);
        row.setActive(false);
        row.setAssignmentCode("HA01-ROW-0001");
        row.setConfirmationCode("123456");
        row.setConfirmationSentAt(LocalDateTime.now().minusMinutes(30));
        state.shape.accept(row);
        return row;
    }

    private static User account(UUID id) {
        User user = new User();
        user.setId(id);
        user.setUsername("user-" + id.toString().substring(id.toString().length() - 4));
        user.setActive(true);
        return user;
    }

    private static Role role(String code) {
        Role role = new Role();
        role.setId(UUID.nameUUIDFromBytes(code.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        role.setCode(code);
        role.setName(code);
        return role;
    }
}
