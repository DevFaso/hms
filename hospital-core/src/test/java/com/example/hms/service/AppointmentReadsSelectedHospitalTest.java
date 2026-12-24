package com.example.hms.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.AppointmentMapper;
import com.example.hms.model.Appointment;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.Role;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.UserRole;
import com.example.hms.payload.dto.AppointmentFilterDTO;
import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.repository.AppointmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import com.example.hms.security.tenant.ActingScopeTestSupport;
import com.example.hms.specification.AppointmentSpecification;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.AccessDeniedException;

/**
 * Follow-up to #1752: a visit's reason and notes are its hospital's own text. A super-admin who selected a hospital
 * reads that one's visits, on every appointment read; in global view they still read every hospital's.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class AppointmentReadsSelectedHospitalTest {

    private static final String ROOT = "root";

    @Mock private AppointmentRepository appointmentRepository;
    @Mock private PatientRepository patientRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private UserRepository userRepository;
    @Mock private UserRoleHospitalAssignmentRepository assignmentRepository;
    @Mock private AppointmentMapper appointmentMapper;
    @Mock private MessageSource messageSource;
    @Mock private com.example.hms.service.PatientSubjectReadGuard subjectReadGuard;

    @InjectMocks private AppointmentServiceImpl service;

    private final Hospital hospital = new Hospital();
    private final Patient patient = new Patient();
    private final Staff staff = new Staff();
    private final Appointment visit = new Appointment();
    private final User root = new User();

    @BeforeEach
    void setUp() {
        hospital.setId(UUID.randomUUID());
        patient.setId(UUID.randomUUID());
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);
        visit.setId(UUID.randomUUID());
        visit.setHospital(hospital);
        visit.setPatient(patient);
        visit.setStaff(staff);
        visit.setReason("Follow-up");
        root.setId(UUID.randomUUID());
        root.setUsername(ROOT);
        // Also a patient somewhere: the selected hospital still decides what a super-admin reads.
        root.setUserRoles(new LinkedHashSet<>(List.of(link("ROLE_SUPER_ADMIN"), link("ROLE_PATIENT"))));

        when(userRepository.findByUsername(ROOT)).thenReturn(Optional.of(root));
        when(subjectReadGuard.mayRead(any(), any(Patient.class))).thenReturn(true);
        when(subjectReadGuard.mayRead(any(), any(UUID.class))).thenReturn(true);
        when(patientRepository.findById(patient.getId())).thenReturn(Optional.of(patient));
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(hospitalRepository.findAllHospitals()).thenReturn(List.of(hospital));
        when(appointmentRepository.findById(visit.getId())).thenReturn(Optional.of(visit));
        when(appointmentRepository.findAllDistinct()).thenReturn(List.of(visit));
        when(appointmentRepository.findAllByHospitalIdIn(any())).thenAnswer(call ->
            call.<Set<UUID>>getArgument(0).contains(hospital.getId()) ? List.of(visit) : List.of());
        when(appointmentRepository.findByPatient_Id(patient.getId())).thenReturn(List.of(visit));
        when(appointmentRepository.findByStaff_Id(staff.getId())).thenReturn(List.of(visit));
        when(appointmentRepository.findByHospital_IdAndStaff_Id(hospital.getId(), staff.getId())).thenReturn(List.of(visit));
        when(appointmentRepository.findByHospital_IdAndAppointmentDateBetween(any(), any(), any()))
            .thenReturn(List.of(visit));
        when(appointmentMapper.toAppointmentResponseDTO(visit))
            .thenReturn(AppointmentResponseDTO.builder().reason("Follow-up").build());
    }

    @AfterEach
    void clearTheScope() {
        ActingScopeTestSupport.clear();
    }

    private static UserRole link(String code) {
        Role role = new Role();
        role.setCode(code);
        UserRole link = new UserRole();
        link.setRole(role);
        return link;
    }

    @Test
    @DisplayName("having selected another hospital, a super-admin reads none of this one's visits")
    void selectedElsewhere() {
        ActingScopeTestSupport.superAdminAt(root.getId(), UUID.randomUUID());
        UUID visitId = visit.getId();
        UUID staffId = staff.getId();
        UUID hospitalId = hospital.getId();
        LocalDate day = LocalDate.now();

        assertThatThrownBy(() -> service.getAppointmentById(visitId, Locale.FRENCH, ROOT))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThat(service.getAppointmentsForUser(ROOT, Locale.FRENCH)).isEmpty();
        assertThat(service.getAppointmentsByPatientId(patient.getId(), Locale.FRENCH, ROOT)).isEmpty();
        assertThatThrownBy(() -> service.getAppointmentsByStaffId(staffId, Locale.FRENCH, ROOT))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.getAppointmentsByDoctorId(staffId, Locale.FRENCH, ROOT))
            .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.getCalendarEvents(hospitalId, day, day, null, ROOT, Locale.FRENCH))
            .isInstanceOf(AccessDeniedException.class);
        verify(appointmentRepository, never()).findAllDistinct();
    }

    @Test
    @DisplayName("having selected this hospital, or none, a super-admin reads its visits")
    void selectedHereOrNone() {
        ActingScopeTestSupport.superAdminAt(root.getId(), hospital.getId());
        assertReadsEverywhereAsked();

        ActingScopeTestSupport.clear();
        ActingScopeTestSupport.globalSuperAdmin(root.getId());
        assertReadsEverywhereAsked();
    }

    private void assertReadsEverywhereAsked() {
        LocalDate day = LocalDate.now();
        assertThat(service.getAppointmentById(visit.getId(), Locale.FRENCH, ROOT).getReason()).isEqualTo("Follow-up");
        assertThat(service.getAppointmentsForUser(ROOT, Locale.FRENCH)).hasSize(1);
        assertThat(service.getAppointmentsByPatientId(patient.getId(), Locale.FRENCH, ROOT)).hasSize(1);
        assertThat(service.getAppointmentsByStaffId(staff.getId(), Locale.FRENCH, ROOT)).hasSize(1);
        assertThat(service.getAppointmentsByDoctorId(staff.getId(), Locale.FRENCH, ROOT)).hasSize(1);
        assertThat(service.getCalendarEvents(hospital.getId(), day, day, null, ROOT, Locale.FRENCH)).hasSize(1);
    }

    @Test
    @DisplayName("review of #1759: a refused scope is not global view, though it names no hospital either")
    void aRefusedScopeIsNotGlobalView() {
        // The account is a super-admin's; the request carries no verified scope.
        ActingScopeTestSupport.clear();
        UUID visitId = visit.getId();

        assertThat(service.getAppointmentsForUser(ROOT, Locale.FRENCH)).isEmpty();
        assertThat(service.getAppointmentsByPatientId(patient.getId(), Locale.FRENCH, ROOT)).isEmpty();
        assertThatThrownBy(() -> service.getAppointmentById(visitId, Locale.FRENCH, ROOT))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(appointmentRepository, never()).findAllDistinct();
    }

    @Test
    @DisplayName("review of #1759 (S1759-1): a clinician's visits made at a former hospital are not the new one's to read")
    void aMovedCliniciansFormerVisitsStayThere() {
        Hospital former = new Hospital();
        former.setId(UUID.randomUUID());
        Appointment old = new Appointment();
        old.setId(UUID.randomUUID());
        old.setHospital(former);
        old.setPatient(patient);
        old.setStaff(staff);
        when(appointmentRepository.findByStaff_Id(staff.getId())).thenReturn(List.of(old, visit));
        when(appointmentMapper.toAppointmentResponseDTO(old))
            .thenReturn(AppointmentResponseDTO.builder().reason("Elsewhere").build());

        ActingScopeTestSupport.superAdminAt(root.getId(), hospital.getId());
        assertThat(service.getAppointmentsByStaffId(staff.getId(), Locale.FRENCH, ROOT))
            .extracting(AppointmentResponseDTO::getReason).containsExactly("Follow-up");

        // The desk of the new hospital: the same.
        User desk = new User();
        desk.setId(UUID.randomUUID());
        desk.setUserRoles(Set.of(link("ROLE_RECEPTIONIST")));
        when(userRepository.findByUsername("desk")).thenReturn(Optional.of(desk));
        com.example.hms.model.UserRoleHospitalAssignment works = new com.example.hms.model.UserRoleHospitalAssignment();
        works.setHospital(hospital);
        works.setRole(link("ROLE_RECEPTIONIST").getRole());
        works.setActive(true);
        when(assignmentRepository.findAllByUserId(desk.getId())).thenReturn(List.of(works));
        ActingScopeTestSupport.actingAt(desk.getId(), hospital.getId());
        assertThat(service.getAppointmentsByStaffId(staff.getId(), Locale.FRENCH, "desk"))
            .extracting(AppointmentResponseDTO::getReason).containsExactly("Follow-up");

        ActingScopeTestSupport.clear();
        ActingScopeTestSupport.globalSuperAdmin(root.getId());
        assertThat(service.getAppointmentsByStaffId(staff.getId(), Locale.FRENCH, ROOT)).hasSize(2);
    }

    @Test
    @DisplayName("the search is held to the hospital a super-admin selected")
    void theSearchFollowsTheSelectedHospital() {
        Pageable page = PageRequest.of(0, 10);
        AppointmentFilterDTO filter = AppointmentFilterDTO.builder().build();
        when(appointmentRepository.findAll(any(Specification.class), any(Pageable.class)))
            .thenReturn(new PageImpl<>(List.of()));
        UUID selected = UUID.randomUUID();
        Specification<Appointment> any = (from, query, cb) -> null;

        try (MockedStatic<AppointmentSpecification> specifications = Mockito.mockStatic(AppointmentSpecification.class)) {
            specifications.when(() -> AppointmentSpecification.withFilter(filter)).thenReturn(any);
            specifications.when(() -> AppointmentSpecification.inHospitals(any())).thenReturn(any);

            ActingScopeTestSupport.superAdminAt(root.getId(), selected);
            service.searchAppointments(filter, page, Locale.FRENCH, ROOT);
            specifications.verify(() -> AppointmentSpecification.inHospitals(Set.of(selected)));

            specifications.clearInvocations();
            ActingScopeTestSupport.clear();
            ActingScopeTestSupport.globalSuperAdmin(root.getId());
            service.searchAppointments(filter, page, Locale.FRENCH, ROOT);
            specifications.verify(() -> AppointmentSpecification.inHospitals(any()), never());
        }
    }

    /**
     * The guard: a super-admin test on its own opens a read to every hospital whatever was selected. In the
     * appointment service it is asked only by the helpers that also ask for the selected hospital, and by the
     * role gate of the doctor's list.
     */
    @Test
    @DisplayName("guard: no appointment read asks « super-admin? » without asking which hospital was selected")
    void noBareSuperAdminTest() throws IOException {
        Pattern bare = Pattern.compile("(?<![.\\w])isSuperAdmin\\(");
        List<String> allowed = List.of(
            "private boolean isSuperAdmin(User user) {",
            "return isSuperAdmin(user) && ActingScopeResolver.currentScope() instanceof ActingScope.Global;",
            "return hasRole(user, ROLE_PATIENT_CODE) && !isSuperAdmin(user);",
            "if (!hasRole(user, ROLE_DOCTOR_CODE) && !isSuperAdmin(user)) {");
        List<String> found = Files.readAllLines(
                Path.of("src/main/java/com/example/hms/service/AppointmentServiceImpl.java")).stream()
            .map(String::strip)
            .filter(line -> !line.startsWith("*") && !line.startsWith("//"))
            .filter(line -> bare.matcher(line).find())
            .toList();
        assertThat(found).containsExactlyInAnyOrderElementsOf(allowed);
    }
}
