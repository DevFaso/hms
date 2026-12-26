package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.mapper.StaffMapper;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.payload.dto.AssignmentAction;
import com.example.hms.payload.dto.StaffResponseDTO;
import com.example.hms.payload.dto.staff.StaffEligibleUserDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.RoleRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.audit.WriteAuditDetail;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.security.tenant.ActingScopeResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.LocalDateTime;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** QA r111 pack 3: the staff lifecycle (P3-01, P3-04), the account picker (P3-05) and the audit row (P3-06). */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
@DisplayName("QA r111 P3: staff lifecycle, picker and audit")
class StaffServiceR111Test {

    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private StaffMapper staffMapper;
    @Mock private MessageSource messageSource;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private RoleRepository roleRepository;
    @Mock private ActingScopeResolver actingScopeResolver;
    @Mock private UserRoleHospitalAssignmentService assignmentService;
    @Mock private StaffDeactivationEffects deactivationEffects;
    @Mock private com.example.hms.service.support.UserAccountAccess accountAccess;

    private StaffServiceImpl service;
    private MockHttpServletRequest request;

    @BeforeEach
    void setUp() {
        service = new StaffServiceImpl(staffRepository, departmentRepository, staffMapper, messageSource,
            hospitalRepository, userRepository, assignmentRepository, roleRepository, actingScopeResolver,
            assignmentService, deactivationEffects);
        service.setAccountAccess(accountAccess);
        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(true, Set.of()));
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(true);
        request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    @AfterEach
    void tearDown() {
        RequestContextHolder.resetRequestAttributes();
        HospitalContextHolder.clear();
    }

    private static UserRoleHospitalAssignment assignment(boolean codeEntered) {
        UserRoleHospitalAssignment a = new UserRoleHospitalAssignment();
        a.setId(UUID.randomUUID());
        a.setActive(false);
        a.setConfirmationCode("000000");
        a.setConfirmationVerifiedAt(codeEntered ? LocalDateTime.of(2026, 12, 1, 9, 0) : null);
        return a;
    }

    private static StaffResponseDTO inactiveRow(UserRoleHospitalAssignment a) {
        StaffResponseDTO row = new StaffResponseDTO();
        row.setId(UUID.randomUUID().toString());
        row.setActive(false);
        row.setAssignmentId(a.getId().toString());
        return row;
    }

    @Test
    void p3_04_aMemberWhoNeverEnteredTheirCodeIsPendingAndOffersNoReactivate() {
        UserRoleHospitalAssignment pending = assignment(false);
        UserRoleHospitalAssignment retired = assignment(true);
        StaffResponseDTO pendingRow = inactiveRow(pending);
        StaffResponseDTO retiredRow = inactiveRow(retired);
        when(assignmentRepository.findAllById(any())).thenReturn(List.of(pending, retired));
        Set<AssignmentAction> both = EnumSet.of(AssignmentAction.REACTIVATE, AssignmentAction.REGENERATE_CODE);
        when(assignmentService.availableActionsFor(anyCollection()))
            .thenReturn(Map.of(pending.getId(), both, retired.getId(), both));

        service.withAvailableActions(List.of(pendingRow, retiredRow));

        assertThat(pendingRow.getStatus()).isEqualTo(StaffResponseDTO.STATUS_PENDING_ACTIVATION);
        assertThat(pendingRow.getAvailableActions())
            .contains(AssignmentAction.REGENERATE_CODE).doesNotContain(AssignmentAction.REACTIVATE);
        assertThat(retiredRow.getStatus()).isEqualTo(StaffResponseDTO.STATUS_INACTIVE);
        assertThat(retiredRow.getAvailableActions()).contains(AssignmentAction.REACTIVATE);
    }

    @Test
    void p3_04_reactivateIsOfferedOnlyWhenTheServerTakesIt() {
        UserRoleHospitalAssignment retired = assignment(true);
        StaffResponseDTO row = inactiveRow(retired);
        when(assignmentRepository.findAllById(any())).thenReturn(List.of(retired));
        when(assignmentService.availableActionsFor(anyCollection())).thenReturn(Map.of(retired.getId(), Set.of()));

        service.withAvailableActions(List.of(row));

        assertThat(row.getAvailableActions()).isEmpty();
    }

    private Staff activeStaff() {
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setFirstName("Essai");
        user.setLastName("FICTIF");
        Staff staff = new Staff();
        staff.setId(UUID.randomUUID());
        staff.setUser(user);
        staff.setHospital(hospital);
        staff.setActive(true);
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        return staff;
    }

    @Test
    void p3_01_deactivatingAppliesTheEffectsToTheirFutureWork() {
        Staff staff = activeStaff();

        service.deleteStaff(staff.getId(), Locale.FRENCH);

        verify(deactivationEffects).apply(staff);
        assertThat(staff.isActive()).isFalse();
    }

    @Test
    void p3_06_theDeactivationIsAuditedAsAnUpdateNamingThePerson() {
        Staff staff = activeStaff();

        service.deleteStaff(staff.getId(), Locale.FRENCH);

        WriteAuditDetail.Detail detail = (WriteAuditDetail.Detail) request.getAttribute(WriteAuditDetail.class.getName());
        assertThat(detail).isNotNull();
        assertThat(detail.eventType()).isEqualTo(AuditEventType.DATA_UPDATE);
        assertThat(detail.resourceId()).isEqualTo(staff.getId());
        assertThat(detail.details()).containsEntry("target", "Essai FICTIF");
        assertThat(detail.details().get("changes"))
            .isEqualTo(List.of(Map.of("field", "active", "from", "true", "to", "false")));
    }

    @Test
    void p3_05_privacyTheEligibleAccountsCarryNameAndUsernameOnly() {
        UUID hospitalId = UUID.randomUUID();
        User awa = new User();
        awa.setId(UUID.randomUUID());
        awa.setFirstName("Awa");
        awa.setLastName("FICTIF");
        awa.setUsername("awa.fictif");
        awa.setEmail("awa@example.test");
        User noName = new User();
        noName.setId(UUID.randomUUID());
        noName.setUsername("aaa.sans.nom");
        when(assignmentRepository.findStaffEligibleUsers(hospitalId)).thenReturn(List.of(awa, noName));

        List<StaffEligibleUserDTO> users = service.staffEligibleUsers(hospitalId, Locale.FRENCH);

        verify(assignmentRepository).findStaffEligibleUsers(hospitalId);
        assertThat(users).extracting(StaffEligibleUserDTO::name).containsExactly("aaa.sans.nom", "Awa FICTIF");
        assertThat(users).extracting(StaffEligibleUserDTO::username).containsExactly("aaa.sans.nom", "awa.fictif");
        assertThat(users.toString()).doesNotContain("example.test");
    }

    @Test
    void privacyALoginThatIsAnEmailAddressIsNeverShown() {
        // Review of #1732: nothing stops a username from being an address; the picker shows neither.
        UUID hospitalId = UUID.randomUUID();
        User named = new User();
        named.setId(UUID.randomUUID());
        named.setFirstName("Binta");
        named.setLastName("FICTIF");
        named.setUsername("binta@example.test");
        User unnamed = new User();
        unnamed.setId(UUID.fromString("1a2b3c4d-0000-0000-0000-000000000000"));
        unnamed.setUsername("anonyme@example.test");
        when(assignmentRepository.findStaffEligibleUsers(hospitalId)).thenReturn(List.of(named, unnamed));

        List<StaffEligibleUserDTO> users = service.staffEligibleUsers(hospitalId, Locale.FRENCH);

        assertThat(users).extracting(StaffEligibleUserDTO::name).containsExactly("#1a2b3c4d", "Binta FICTIF");
        assertThat(users).extracting(StaffEligibleUserDTO::username).containsOnlyNulls();
        assertThat(users.toString()).doesNotContain("@");
    }

    @Test
    void theFormNamesTheAccountByItsId() {
        // Review of #1732/#1734 (privacy): the picker sends the account id in userId, so no login or address travels.
        User awa = new User();
        awa.setId(UUID.randomUUID());
        when(userRepository.findById(awa.getId())).thenReturn(Optional.of(awa));
        com.example.hms.payload.dto.StaffRequestDTO dto = new com.example.hms.payload.dto.StaffRequestDTO();
        dto.setUserId(awa.getId());

        User resolved = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "resolveStaffUser", dto);

        assertThat(resolved).isSameAs(awa);
        verify(userRepository, org.mockito.Mockito.never()).findByEmail(any());
        verify(userRepository, org.mockito.Mockito.never()).findByUsername(any());
    }

    @Test
    void privacyAnotherHospitalsAccountIsRefusedLikeAnUnknownOneNamingNothing() {
        // Review of #1734: a direct request naming another hospital's account by id (the picker never offers it)
        // learns neither that account's name nor that it exists: the answer is the one an unknown id gets.
        com.example.hms.model.Hospital mine = new com.example.hms.model.Hospital();
        mine.setId(UUID.randomUUID());
        mine.setName("Clinique A FICTIF");
        when(hospitalRepository.findByName("Clinique A FICTIF")).thenReturn(Optional.of(mine));
        User elsewhere = new User();
        elsewhere.setId(UUID.randomUUID());
        elsewhere.setFirstName("Awa");
        elsewhere.setLastName("FICTIF");
        elsewhere.setUsername("awa.fictif");
        when(userRepository.findById(elsewhere.getId())).thenReturn(Optional.of(elsewhere));
        UUID unknownId = UUID.randomUUID();
        when(userRepository.findById(unknownId)).thenReturn(Optional.empty());

        com.example.hms.exception.ResourceNotFoundException foreign = refusalFor(elsewhere.getId());
        com.example.hms.exception.ResourceNotFoundException unknown = refusalFor(unknownId);

        assertThat(foreign.getMessageKey()).isEqualTo("staff.user.unavailable").isEqualTo(unknown.getMessageKey());
        assertThat(foreign.getArgs()).isNullOrEmpty();
        assertThat(String.valueOf(foreign.getMessage())).doesNotContain("Awa", "awa.fictif");
        verify(staffRepository, org.mockito.Mockito.never()).save(any());
    }

    private com.example.hms.exception.ResourceNotFoundException refusalFor(UUID accountId) {
        com.example.hms.payload.dto.StaffRequestDTO dto = new com.example.hms.payload.dto.StaffRequestDTO();
        dto.setUserId(accountId);
        dto.setHospitalName("Clinique A FICTIF");
        dto.setJobTitle("NURSE");
        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.createStaff(dto, java.util.Locale.FRENCH));
        assertThat(thrown).isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        return (com.example.hms.exception.ResourceNotFoundException) thrown;
    }

    @Test
    void privacyAnOutOfScopeHospitalIsRefusedBeforeAnyAccountIsLookedUp() {
        // Review of #1734: a hospital the caller does not administer answers the same for a known and an unknown
        // account, because the account is never looked up.
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(false).build());
        com.example.hms.model.Hospital theirs = new com.example.hms.model.Hospital();
        theirs.setId(UUID.randomUUID());
        theirs.setName("Clinique B FICTIF");
        when(hospitalRepository.findByName("Clinique B FICTIF")).thenReturn(Optional.of(theirs));
        User known = new User();
        known.setId(UUID.randomUUID());
        when(userRepository.findById(known.getId())).thenReturn(Optional.of(known));

        for (UUID accountId : java.util.List.of(known.getId(), UUID.randomUUID())) {
            com.example.hms.payload.dto.StaffRequestDTO dto = new com.example.hms.payload.dto.StaffRequestDTO();
            dto.setUserId(accountId);
            dto.setHospitalName("Clinique B FICTIF");
            dto.setJobTitle("NURSE");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createStaff(dto, java.util.Locale.FRENCH))
                .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        }
        verify(userRepository, org.mockito.Mockito.never()).findById(any());
        verify(userRepository, org.mockito.Mockito.never()).findByEmail(any());
    }

    @Test
    void privacyAnUnknownRoleOrDepartmentIsRefusedBeforeAnyAccountIsLookedUp() {
        // Review of #1734: at the caller's own hospital, an unknown role or department answers the same for
        // another hospital's account and an unknown one, because the account is never looked up.
        com.example.hms.model.Hospital mine = new com.example.hms.model.Hospital();
        mine.setId(UUID.randomUUID());
        mine.setName("Clinique A FICTIF");
        when(hospitalRepository.findByName("Clinique A FICTIF")).thenReturn(Optional.of(mine));
        when(roleRepository.findByCode("ROLE_INVENTE")).thenReturn(Optional.empty());
        when(departmentRepository.findByHospitalIdAndNameIgnoreCase(mine.getId(), "Service FICTIF"))
            .thenReturn(Optional.empty());
        User elsewhere = new User();
        elsewhere.setId(UUID.randomUUID());
        when(userRepository.findById(elsewhere.getId())).thenReturn(Optional.of(elsewhere));

        for (UUID accountId : java.util.List.of(elsewhere.getId(), UUID.randomUUID())) {
            com.example.hms.payload.dto.StaffRequestDTO role = new com.example.hms.payload.dto.StaffRequestDTO();
            role.setUserId(accountId);
            role.setHospitalName("Clinique A FICTIF");
            role.setJobTitle("NURSE");
            role.setRoleName("ROLE_INVENTE");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createStaff(role, java.util.Locale.FRENCH))
                .isInstanceOfSatisfying(com.example.hms.exception.ResourceNotFoundException.class,
                    refused -> assertThat(refused.getMessageKey()).isEqualTo("role.notfound.byname"));

            com.example.hms.payload.dto.StaffRequestDTO dept = new com.example.hms.payload.dto.StaffRequestDTO();
            dept.setUserId(accountId);
            dept.setHospitalName("Clinique A FICTIF");
            dept.setJobTitle("NURSE");
            dept.setDepartmentName("Service FICTIF");
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createStaff(dept, java.util.Locale.FRENCH))
                .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class)
                .extracting("messageKey").isNotEqualTo("staff.user.unavailable");
        }
        verify(userRepository, org.mockito.Mockito.never()).findById(any());
    }

    @Test
    void aUsernameShapedLikeAnIdStillNamesItsAccount() {
        // Review of #1734: a login is free text, and one that looks like an id is still a login, never taken for
        // another account's id.
        String idShapedLogin = UUID.randomUUID().toString();
        User owner = new User();
        owner.setId(UUID.randomUUID());
        owner.setUsername(idShapedLogin);
        when(userRepository.findByEmail(idShapedLogin)).thenReturn(Optional.empty());
        when(userRepository.findByUsername(idShapedLogin)).thenReturn(Optional.of(owner));
        com.example.hms.payload.dto.StaffRequestDTO dto = new com.example.hms.payload.dto.StaffRequestDTO();
        dto.setUserEmail(idShapedLogin);

        User resolved = org.springframework.test.util.ReflectionTestUtils.invokeMethod(service, "resolveStaffUser", dto);

        assertThat(resolved).isSameAs(owner);
        verify(userRepository, org.mockito.Mockito.never()).findById(any());
    }

    @Test
    void anAccountNamedByIdOnlyPassesTheRequiredCheck() {
        com.example.hms.payload.dto.StaffRequestDTO dto = new com.example.hms.payload.dto.StaffRequestDTO();
        dto.setUserId(UUID.randomUUID());
        dto.setHospitalName("Clinique FICTIF");
        dto.setJobTitle("NURSE");

        org.assertj.core.api.Assertions.assertThatCode(() -> org.springframework.test.util.ReflectionTestUtils
            .invokeMethod(service, "validateBaseStaffRequirements", dto)).doesNotThrowAnyException();
    }

    @Test
    void p3_01_aRecordMovedToAnotherHospitalHandsOverWhatItLeftBehind() {
        // Review of #1732: a staff record keeps its id when it moves; its slots, templates and visits at the old
        // hospital are handed over there, to that reception.
        com.example.hms.model.Hospital oldHospital = new com.example.hms.model.Hospital();
        oldHospital.setId(UUID.randomUUID());
        com.example.hms.model.Hospital newHospital = new com.example.hms.model.Hospital();
        newHospital.setId(UUID.randomUUID());
        newHospital.setName("Clinique B FICTIF");
        User user = new User();
        user.setId(UUID.randomUUID());
        com.example.hms.model.Staff moved = movingRecord(user, oldHospital, newHospital);
        // Review of #1734: the account works at the new hospital under a role of its own there.
        UserRoleHospitalAssignment there = activeAssignmentAt(newHospital);
        when(assignmentRepository.findActiveStaffAssignments(user.getId(), newHospital.getId()))
            .thenReturn(List.of(there));
        when(staffRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        service.updateStaff(moved.getId(), moveTo("Clinique B FICTIF", user), Locale.FRENCH);

        verify(deactivationEffects).handOverAt(moved, oldHospital);
        verify(staffMapper).updateStaffFromDto(any(), org.mockito.ArgumentMatchers.eq(moved), any(),
            org.mockito.ArgumentMatchers.eq(newHospital), any(), org.mockito.ArgumentMatchers.same(there));
    }

    @Test
    void reviewOf1734_aMoveWithNoRoleAtTheNewHospitalIsRefusedAndKeepsNothingOfTheOldOne() {
        // Review of #1734 (privacy): with no role named and none held at the destination, the record never carries
        // the old hospital's assignment along; the answer is the one an unknown account gets, and nothing moves.
        com.example.hms.model.Hospital oldHospital = new com.example.hms.model.Hospital();
        oldHospital.setId(UUID.randomUUID());
        com.example.hms.model.Hospital newHospital = new com.example.hms.model.Hospital();
        newHospital.setId(UUID.randomUUID());
        newHospital.setName("Clinique B FICTIF");
        User user = new User();
        user.setId(UUID.randomUUID());
        com.example.hms.model.Staff moved = movingRecord(user, oldHospital, newHospital);
        UserRoleHospitalAssignment old = moved.getAssignment();
        when(assignmentRepository.findActiveStaffAssignments(user.getId(), newHospital.getId())).thenReturn(List.of());

        Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
            () -> service.updateStaff(moved.getId(), moveTo("Clinique B FICTIF", user), Locale.FRENCH));

        assertThat(thrown).isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        assertThat(((com.example.hms.exception.ResourceNotFoundException) thrown).getMessageKey())
            .isEqualTo("staff.user.unavailable");
        assertThat(moved.getHospital()).isSameAs(oldHospital);
        assertThat(moved.getAssignment()).isSameAs(old);
        verify(deactivationEffects, org.mockito.Mockito.never()).handOverAt(any(), any());
        verify(staffRepository, org.mockito.Mockito.never()).save(any());
        // Only the destination's assignments are read, never the account's at every hospital.
        verify(assignmentRepository, org.mockito.Mockito.never()).findByUser_IdAndActiveTrue(any());
    }

    /** A staff record at {@code from} whose own active assignment is there too; the form moves it to {@code to}. */
    private com.example.hms.model.Staff movingRecord(User user, com.example.hms.model.Hospital from,
                                                     com.example.hms.model.Hospital to) {
        com.example.hms.model.Staff record = new com.example.hms.model.Staff();
        record.setId(UUID.randomUUID());
        record.setUser(user);
        record.setHospital(from);
        record.setAssignment(activeAssignmentAt(from));
        when(staffRepository.findById(record.getId())).thenReturn(Optional.of(record));
        when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));
        when(hospitalRepository.findByName(to.getName())).thenReturn(Optional.of(to));
        return record;
    }

    /** An active assignment at that hospital (its role is not what this test is about, so none is named). */
    private static UserRoleHospitalAssignment activeAssignmentAt(com.example.hms.model.Hospital hospital) {
        UserRoleHospitalAssignment a = new UserRoleHospitalAssignment();
        a.setId(UUID.randomUUID());
        a.setActive(true);
        a.setHospital(hospital);
        return a;
    }

    private static com.example.hms.payload.dto.StaffRequestDTO moveTo(String hospitalName, User user) {
        com.example.hms.payload.dto.StaffRequestDTO dto = new com.example.hms.payload.dto.StaffRequestDTO();
        dto.setUserId(user.getId());
        dto.setHospitalName(hospitalName);
        dto.setJobTitle("NURSE");
        // QA r117: a move takes the caller's explicit word.
        dto.setConfirmHospitalMove(true);
        return dto;
    }

    @Test
    void r117_aMoveToAnotherHospitalWithoutItsConfirmationIsRefusedAndMovesNothing() {
        com.example.hms.model.Hospital oldHospital = new com.example.hms.model.Hospital();
        oldHospital.setId(UUID.randomUUID());
        oldHospital.setName("Clinique A FICTIF");
        com.example.hms.model.Hospital newHospital = new com.example.hms.model.Hospital();
        newHospital.setId(UUID.randomUUID());
        newHospital.setName("Clinique B FICTIF");
        User user = new User();
        user.setId(UUID.randomUUID());
        com.example.hms.model.Staff moved = movingRecord(user, oldHospital, newHospital);
        // The stubs of movingRecord the refusal never reaches (it answers before any account is read).
        org.mockito.Mockito.lenient().when(userRepository.findById(user.getId())).thenReturn(Optional.of(user));

        for (Boolean word : new Boolean[] {null, Boolean.FALSE}) {
            com.example.hms.payload.dto.StaffRequestDTO dto = moveTo("Clinique B FICTIF", user);
            dto.setConfirmHospitalMove(word);

            Throwable thrown = org.assertj.core.api.Assertions.catchThrowable(
                () -> service.updateStaff(moved.getId(), dto, Locale.FRENCH));

            assertThat(thrown).isInstanceOf(com.example.hms.exception.FieldBusinessException.class);
            com.example.hms.exception.FieldBusinessException refusal =
                (com.example.hms.exception.FieldBusinessException) thrown;
            assertThat(refusal.getMessageKey()).isEqualTo("staff.hospital.moveNotConfirmed");
            assertThat(refusal.getField()).isEqualTo("hospitalName");
        }
        assertThat(moved.getHospital()).isSameAs(oldHospital);
        verify(deactivationEffects, org.mockito.Mockito.never()).handOverAt(any(), any());
        verify(staffRepository, org.mockito.Mockito.never()).save(any());
        verify(staffMapper, org.mockito.Mockito.never()).updateStaffFromDto(any(), any(), any(), any(), any(), any());
        verify(userRepository, org.mockito.Mockito.never()).findById(any());
    }

    @Test
    void r117_anEditThatKeepsTheHospitalNeedsNoConfirmation() {
        com.example.hms.model.Hospital hospital = new com.example.hms.model.Hospital();
        hospital.setId(UUID.randomUUID());
        hospital.setName("Clinique A FICTIF");
        User user = new User();
        user.setId(UUID.randomUUID());
        com.example.hms.model.Staff record = movingRecord(user, hospital, hospital);
        when(staffRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        com.example.hms.payload.dto.StaffRequestDTO dto = moveTo("Clinique A FICTIF", user);
        dto.setConfirmHospitalMove(null);

        service.updateStaff(record.getId(), dto, Locale.FRENCH);

        verify(staffRepository).save(record);
        verify(deactivationEffects, org.mockito.Mockito.never()).handOverAt(any(), any());
    }

    @Test
    void r117_theRefusalIsTranslatedAndNamesBothHospitals() {
        for (Locale l : List.of(Locale.FRENCH, Locale.ENGLISH, Locale.of("es"))) {
            java.util.ResourceBundle bundle = java.util.ResourceBundle.getBundle("i18n/messages-admin", l);
            assertThat(bundle.getString("staff.hospital.moveNotConfirmed")).contains("{0}", "{1}");
        }
        assertThat(java.util.ResourceBundle.getBundle("i18n/messages-admin", Locale.FRENCH)
            .getString("staff.hospital.moveNotConfirmed")).contains("ne travaillera plus", "affectations");
    }

    /** Admin at hospital A, a clinician at B, acting at B: a member of B who does not administer it. */
    private UUID clinicianHereAdminElsewhere() {
        UUID adminAt = UUID.randomUUID();
        UUID clinicianAt = UUID.randomUUID();
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(false)
            .permittedHospitalIds(Set.of(adminAt, clinicianAt)).activeHospitalId(clinicianAt).headerOverridden(true)
            .build());
        when(actingScopeResolver.isVerifiedSuperAdmin()).thenReturn(false);
        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(false, Set.of(adminAt)));
        return clinicianAt;
    }

    @Test
    @DisplayName("review of #1732: privacy: an admin elsewhere who only works here gets no account list of this hospital")
    void eligibleAccountsNeedAdminAuthorityAtThatHospital() {
        UUID here = clinicianHereAdminElsewhere();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.staffEligibleUsers(here, Locale.FRENCH))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verify(assignmentRepository, org.mockito.Mockito.never()).findStaffEligibleUsers(any());
    }

    @Test
    @DisplayName("review of #1732: the deactivation preview of a hospital the caller does not administer reads as unknown")
    void deactivationPreviewNeedsAdminAuthorityAtThatHospital() {
        UUID here = clinicianHereAdminElsewhere();
        Hospital hospital = new Hospital();
        hospital.setId(here);
        Staff staff = Staff.builder().hospital(hospital).build();
        staff.setId(UUID.randomUUID());
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.deactivationImpact(staff.getId(), Locale.FRENCH))
            .isInstanceOf(com.example.hms.exception.ResourceNotFoundException.class);
        verify(deactivationEffects, org.mockito.Mockito.never()).preview(any());

        when(accountAccess.assignmentScope())
            .thenReturn(new com.example.hms.service.support.UserAccountAccess.AssignmentScope(false, Set.of(here)));
        service.deactivationImpact(staff.getId(), Locale.FRENCH);
        verify(deactivationEffects).preview(staff);
    }
}
