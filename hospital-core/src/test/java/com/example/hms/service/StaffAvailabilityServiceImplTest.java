package com.example.hms.service;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.mapper.StaffAvailabilityMapper;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.StaffAvailability;
import com.example.hms.payload.dto.StaffAvailabilityRequestDTO;
import com.example.hms.payload.dto.StaffAvailabilityResponseDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.StaffAvailabilityRepository;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StaffAvailabilityServiceImplTest {

    @Mock private StaffRepository staffRepository;
    @Mock private HospitalRepository hospitalRepository;
    @Mock private StaffAvailabilityRepository availabilityRepository;
    @Mock private StaffAvailabilityMapper mapper;
    @Mock private MessageSource messageSource;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private com.example.hms.repository.StaffLeaveRequestRepository leaveRepository;
    @Mock private com.example.hms.repository.StaffShiftRepository shiftRepository;

    @InjectMocks private StaffAvailabilityServiceImpl service;

    private UUID staffId, hospitalId, departmentId;
    private Hospital hospital;
    private Staff staff;
    private Department department;
    private Locale locale;

    @BeforeEach
    void setUp() {
        staffId = UUID.randomUUID();
        hospitalId = UUID.randomUUID();
        departmentId = UUID.randomUUID();
        locale = Locale.ENGLISH;

        hospital = new Hospital();
        hospital.setId(hospitalId);
        hospital.setName("Test Hospital");

        department = new Department();
        department.setId(departmentId);
        department.setHospital(hospital);

        staff = Staff.builder().active(true).build();
        staff.setId(staffId);
        staff.setHospital(hospital);
        staff.setDepartment(department);
        staff.setName("Dr. Smith");
        // The record serves the test hospital: the day read is that hospital's.
        org.mockito.Mockito.lenient().when(staffRepository.findHospitalIdAndUserIdById(staffId))
            .thenReturn(servesHere());
    }

    private StaffAvailabilityRequestDTO buildDto(boolean dayOff) {
        return new StaffAvailabilityRequestDTO(
            staffId, hospitalId, LocalDate.now().plusDays(1),
            dayOff ? null : LocalTime.of(9, 0),
            dayOff ? null : LocalTime.of(17, 0),
            dayOff, "Test note", departmentId
        );
    }

    @Test
    void create_success() {
        StaffAvailabilityRequestDTO dto = buildDto(false);
        StaffAvailability entity = new StaffAvailability();
        StaffAvailabilityResponseDTO responseDTO = new StaffAvailabilityResponseDTO(
            UUID.randomUUID(), staffId, "Dr. Smith", "LIC001",
            hospitalId, "Test Hospital", departmentId, "Cardiology", null,
            dto.date(), dto.availableFrom(), dto.availableTo(), false, "note"
        );

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date())).thenReturn(false);
        when(mapper.toEntity(dto, staff, hospital)).thenReturn(entity);
        when(availabilityRepository.save(entity)).thenReturn(entity);
        when(mapper.toDto(entity)).thenReturn(responseDTO);

        StaffAvailabilityResponseDTO result = service.create(dto, locale);
        assertThat(result).isEqualTo(responseDTO);
    }

    @Test
    void create_dayOff_success() {
        StaffAvailabilityRequestDTO dto = buildDto(true);
        StaffAvailability entity = new StaffAvailability();
        StaffAvailabilityResponseDTO responseDTO = new StaffAvailabilityResponseDTO(
            UUID.randomUUID(), staffId, "Dr. Smith", null,
            hospitalId, "Test Hospital", departmentId, "Cardiology", null,
            dto.date(), null, null, true, "note"
        );

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date())).thenReturn(false);
        when(mapper.toEntity(dto, staff, hospital)).thenReturn(entity);
        when(availabilityRepository.save(entity)).thenReturn(entity);
        when(mapper.toDto(entity)).thenReturn(responseDTO);

        StaffAvailabilityResponseDTO result = service.create(dto, locale);
        assertThat(result).isEqualTo(responseDTO);
    }

    @Test
    void create_hospitalNotFound_throws() {
        StaffAvailabilityRequestDTO dto = buildDto(false);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void create_staffNotFound_throws() {
        StaffAvailabilityRequestDTO dto = buildDto(false);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void create_staffInactive_throws() {
        staff.setActive(false);
        StaffAvailabilityRequestDTO dto = buildDto(false);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.create(dto, locale))
            // QA r111 P3-01: the one inactive-practitioner rule, naming the person beside the field.
            .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.FieldBusinessException) e).getMessageKey())
                .isEqualTo("practitioner.inactive"));
    }

    @Test
    void create_staffDifferentHospital_throws() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        other.setName("Other");
        staff.setHospital(other);
        StaffAvailabilityRequestDTO dto = buildDto(false);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.not.assigned"));
    }

    @Test
    void create_nullDepartmentId_throws() {
        StaffAvailabilityRequestDTO dto = new StaffAvailabilityRequestDTO(
            staffId, hospitalId, LocalDate.now().plusDays(1),
            LocalTime.of(9, 0), LocalTime.of(17, 0), false, "note", null
        );
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(any())).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void create_departmentHospitalMismatch_throws() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        Department otherDept = new Department();
        otherDept.setId(departmentId);
        otherDept.setHospital(other);
        StaffAvailabilityRequestDTO dto = buildDto(false);

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(otherDept));

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("department.hospital.mismatch"));
    }

    @Test
    void create_staffDepartmentMismatch_throws() {
        Department otherDept = new Department();
        otherDept.setId(UUID.randomUUID());
        otherDept.setHospital(hospital);
        staff.setDepartment(otherDept);
        StaffAvailabilityRequestDTO dto = buildDto(false);

        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("staff.department.mismatch"));
    }

    @Test
    void create_alreadyExists_throws() {
        StaffAvailabilityRequestDTO dto = buildDto(false);
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date())).thenReturn(true);

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("availability.exists"));
    }

    @Test
    void create_missingTimeForNonDayOff_throws() {
        StaffAvailabilityRequestDTO dto = new StaffAvailabilityRequestDTO(
            staffId, hospitalId, LocalDate.now().plusDays(1),
            null, null, false, "note", departmentId
        );
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date())).thenReturn(false);
        // QA round 29 (assertion changed): a field refusal on availableFrom (it was a field-less BusinessRuleException).
        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("availableFrom"));
    }

    @Test
    void create_invalidTimeRange_throws() {
        StaffAvailabilityRequestDTO dto = new StaffAvailabilityRequestDTO(
            staffId, hospitalId, LocalDate.now().plusDays(1),
            LocalTime.of(17, 0), LocalTime.of(9, 0), false, "note", departmentId
        );
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date())).thenReturn(false);
        // QA round 29 (assertion changed): a field refusal on availableTo (it was a field-less BusinessRuleException).
        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOfSatisfying(com.example.hms.exception.FieldBusinessException.class,
                ex -> assertThat(ex.getField()).isEqualTo("availableTo"));
    }

    @Test
    void create_pastDate_throws() {
        StaffAvailabilityRequestDTO dto = new StaffAvailabilityRequestDTO(
            staffId, hospitalId, LocalDate.now().minusDays(1),
            LocalTime.of(9, 0), LocalTime.of(17, 0), false, "note", departmentId
        );
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date())).thenReturn(false);

        assertThatThrownBy(() -> service.create(dto, locale))
            .isInstanceOf(BusinessRuleException.class)
            .satisfies(e -> assertThat(((com.example.hms.exception.BusinessRuleException) e).getMessageKey()).isEqualTo("availability.date.past"));
    }

    // ---- isStaffAvailable ----

    @Test
    void isStaffAvailable_withinRange_returnsTrue() {
        LocalDateTime appointmentTime = LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(10, 0));
        StaffAvailability avail = new StaffAvailability();
        avail.setAvailableFrom(LocalTime.of(9, 0));
        avail.setAvailableTo(LocalTime.of(17, 0));
        avail.setDayOff(false);

        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, appointmentTime.toLocalDate()))
            .thenReturn(Optional.of(avail));

        assertThat(service.isStaffAvailable(staffId, appointmentTime)).isTrue();
    }

    @Test
    void isStaffAvailable_outsideRange_returnsFalse() {
        LocalDateTime appointmentTime = LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(18, 0));
        StaffAvailability avail = new StaffAvailability();
        avail.setAvailableFrom(LocalTime.of(9, 0));
        avail.setAvailableTo(LocalTime.of(17, 0));
        avail.setDayOff(false);

        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, appointmentTime.toLocalDate()))
            .thenReturn(Optional.of(avail));

        assertThat(service.isStaffAvailable(staffId, appointmentTime)).isFalse();
    }

    @Test
    void isStaffAvailable_dayOff_returnsFalse() {
        LocalDateTime appointmentTime = LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(10, 0));
        StaffAvailability avail = new StaffAvailability();
        avail.setDayOff(true);

        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, appointmentTime.toLocalDate()))
            .thenReturn(Optional.of(avail));

        assertThat(service.isStaffAvailable(staffId, appointmentTime)).isFalse();
    }

    @Test
    void isStaffAvailable_noRecord_returnsTrue() {
        LocalDateTime appointmentTime = LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(10, 0));
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, appointmentTime.toLocalDate()))
            .thenReturn(Optional.empty());

        // No availability record = open schedule → staff is available by default
        assertThat(service.isStaffAvailable(staffId, appointmentTime)).isTrue();
    }

    @Test
    void isStaffAvailable_staffNotActive_returnsFalse() {
        LocalDateTime appointmentTime = LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(10, 0));
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(false);

        assertThat(service.isStaffAvailable(staffId, appointmentTime)).isFalse();
    }

    @Test
    void isStaffAvailable_nullTimes_returnsFalse() {
        LocalDateTime appointmentTime = LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(10, 0));
        StaffAvailability avail = new StaffAvailability();
        avail.setDayOff(false);
        avail.setAvailableFrom(null);
        avail.setAvailableTo(null);

        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, appointmentTime.toLocalDate()))
            .thenReturn(Optional.of(avail));

        assertThat(service.isStaffAvailable(staffId, appointmentTime)).isFalse();
    }

    // ── Approved leave ────────────────────────────────────────────────────────────────────────────────────

    private com.example.hms.model.StaffLeaveRequest approvedLeave(LocalDate day, LocalTime from, LocalTime to,
                                                                  Hospital at) {
        return com.example.hms.model.StaffLeaveRequest.builder().staff(staff).hospital(at)
            .status(com.example.hms.enums.StaffLeaveStatus.APPROVED).startDate(day).endDate(day)
            .startTime(from).endTime(to).build();
    }

    /** The record serves the test hospital: [hospital id, user id]. */
    private java.util.List<Object[]> servesHere() {
        java.util.List<Object[]> rows = new java.util.ArrayList<>();
        rows.add(new Object[] {hospitalId, null});
        return rows;
    }

    private void onLeave(com.example.hms.model.StaffLeaveRequest leave) {
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(staffRepository.findHospitalIdAndUserIdById(staffId)).thenReturn(servesHere());
        when(leaveRepository.findOverlapping(org.mockito.ArgumentMatchers.eq(staffId), any(), any(),
            org.mockito.ArgumentMatchers.eq(java.util.Set.of(com.example.hms.enums.StaffLeaveStatus.APPROVED))))
            .thenReturn(java.util.List.of(leave));
    }

    @Test
    void isStaffAvailable_onApprovedLeave_isNotAvailable_withNoDayOffRecord() {
        LocalDate day = LocalDate.now().plusDays(3);
        onLeave(approvedLeave(day, null, null, hospital));

        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isFalse();
        verifyNoInteractions(availabilityRepository);
    }

    @Test
    void isStaffAvailable_partDayLeave_holdsItsHoursOnly() {
        LocalDate day = LocalDate.now().plusDays(3);
        onLeave(approvedLeave(day, LocalTime.of(13, 0), LocalTime.of(17, 0), hospital));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day)).thenReturn(Optional.empty());

        assertThat(service.isStaffAvailable(staffId, day.atTime(14, 0))).isFalse();
        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.atTime(17, 0))).isTrue();
    }

    @Test
    void isStaffAvailable_leaveAskedAtAnotherHospital_doesNotActHere() {
        LocalDate day = LocalDate.now().plusDays(3);
        Hospital elsewhere = new Hospital();
        elsewhere.setId(UUID.randomUUID());
        onLeave(approvedLeave(day, null, null, elsewhere));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day)).thenReturn(Optional.empty());

        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isTrue();
    }

    @Test
    void isStaffAvailable_asksForApprovedLeaveOnly() {
        LocalDate day = LocalDate.now().plusDays(3);
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(staffRepository.findHospitalIdAndUserIdById(staffId)).thenReturn(servesHere());
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day)).thenReturn(Optional.empty());

        // A pending or refused request is never read: the query is asked for APPROVED alone.
        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isTrue();
        verify(leaveRepository).findOverlapping(org.mockito.ArgumentMatchers.eq(staffId), any(),
            any(), org.mockito.ArgumentMatchers.eq(java.util.Set.of(com.example.hms.enums.StaffLeaveStatus.APPROVED)));
    }

    // ── The availability endpoint's answer: a record of the hospital the request acts at ─────────────────

    private static void actingAt(UUID hospital) {
        com.example.hms.security.context.HospitalContextHolder.setContext(com.example.hms.security.context
            .HospitalContext.builder().principalUserId(UUID.randomUUID()).build().actingAt(hospital));
    }

    @org.junit.jupiter.api.AfterEach
    void clearTheScope() {
        com.example.hms.security.context.HospitalContextHolder.clear();
    }

    @Test
    void isStaffAvailableAtActingHospital_aRecordOfAnotherHospitalAnswersAsAnUnknownOne() {
        LocalDate day = LocalDate.now().plusDays(3);
        when(staffRepository.findHospitalIdAndUserIdById(staffId)).thenReturn(servesHere());

        actingAt(UUID.randomUUID());
        assertThat(service.isStaffAvailableAtActingHospital(staffId, day.atTime(10, 0))).isFalse();
        // An id no record has: the same answer.
        assertThat(service.isStaffAvailableAtActingHospital(UUID.randomUUID(), day.atTime(10, 0))).isFalse();
        // Neither the record nor its schedule or leave was read.
        verify(staffRepository, never()).existsByIdAndActiveTrue(any());
        verifyNoInteractions(availabilityRepository, leaveRepository);
    }

    @Test
    void isStaffAvailableAtActingHospital_aRecordOfTheActingHospitalIsAnswered() {
        LocalDate day = LocalDate.now().plusDays(3);
        when(staffRepository.findHospitalIdAndUserIdById(staffId)).thenReturn(servesHere());
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day)).thenReturn(Optional.empty());

        actingAt(hospitalId);
        assertThat(service.isStaffAvailableAtActingHospital(staffId, day.atTime(10, 0))).isTrue();
    }

    @Test
    void isStaffAvailableAtActingHospital_readsTheLeaveAtTheHospitalItChecked() {
        LocalDate day = LocalDate.now().plusDays(3);
        when(staffRepository.findHospitalIdAndUserIdById(staffId)).thenReturn(servesHere());
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(leaveRepository.findOverlapping(org.mockito.ArgumentMatchers.eq(staffId), any(), any(), any()))
            .thenReturn(java.util.List.of(approvedLeave(day, null, null, hospital)));

        actingAt(hospitalId);
        assertThat(service.isStaffAvailableAtActingHospital(staffId, day.atTime(10, 0))).isFalse();
        // The record's hospital was read once: the one checked is the one the leave is read at.
        verify(staffRepository, times(1)).findHospitalIdAndUserIdById(staffId);
    }

    @Test
    void aDayRecordKeptFromAnotherHospital_doesNotCloseTheDayHere() {
        LocalDate day = LocalDate.now().plusDays(3);
        Hospital left = new Hospital();
        left.setId(UUID.randomUUID());
        StaffAvailability dayOffThere = new StaffAvailability();
        dayOffThere.setHospital(left);
        dayOffThere.setDayOff(true);
        when(staffRepository.findHospitalIdAndUserIdById(staffId)).thenReturn(servesHere());
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        org.mockito.Mockito.lenient()
            .when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, left.getId(), day))
            .thenReturn(Optional.of(dayOffThere));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day))
            .thenReturn(Optional.empty());

        actingAt(hospitalId);
        assertThat(service.isStaffAvailableAtActingHospital(staffId, day.atTime(10, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isTrue();
        // Read at the hospital served, never by staff record and date alone.
        verify(availabilityRepository, never())
            .findByStaff_IdAndHospital_IdAndDate(staffId, left.getId(), day);
    }

    @Test
    void theDayThisHospitalEntered_isTheOneRead_whenTheHospitalLeftAlsoHoldsOne() {
        LocalDate day = LocalDate.now().plusDays(3);
        UUID left = UUID.randomUUID();
        StaffAvailability dayOffThere = new StaffAvailability();
        dayOffThere.setDayOff(true);
        StaffAvailability morningHere = new StaffAvailability();
        morningHere.setHospital(hospital);
        morningHere.setAvailableFrom(LocalTime.of(8, 0));
        morningHere.setAvailableTo(LocalTime.of(12, 0));
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        org.mockito.Mockito.lenient()
            .when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, left, day))
            .thenReturn(Optional.of(dayOffThere));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day))
            .thenReturn(Optional.of(morningHere));

        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.atTime(15, 0))).isFalse();
    }

    /**
     * Review of #1872 (Rex): shifts 06:00-14:00 and 20:00-10:00 on one day. The hours the rota wrote for it are
     * two clock times and stop at 05:59; the next day has its own 12:00-18:00. A visit at 08:00 the next morning is
     * inside the night shift, read from the shifts; one at 11:00 is after it and before that day's hours.
     */
    @Test
    void theMorningAfterALongDay_isInsideTheNightShiftUpToItsRealEnd() {
        LocalDate day = LocalDate.now().plusDays(3);
        StaffAvailability written = new StaffAvailability();
        written.setHospital(hospital);
        written.setAvailableFrom(LocalTime.of(6, 0));
        written.setAvailableTo(LocalTime.of(5, 59));
        written.setWrittenForShift(true);
        StaffAvailability nextDay = new StaffAvailability();
        nextDay.setHospital(hospital);
        nextDay.setAvailableFrom(LocalTime.of(12, 0));
        nextDay.setAvailableTo(LocalTime.of(18, 0));
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day))
            .thenReturn(Optional.of(written));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day.plusDays(1)))
            .thenReturn(Optional.of(nextDay));
        com.example.hms.model.StaffShift morning = com.example.hms.model.StaffShift.builder().shiftDate(day)
            .startTime(LocalTime.of(6, 0)).endTime(LocalTime.of(14, 0)).build();
        com.example.hms.model.StaffShift night = com.example.hms.model.StaffShift.builder().shiftDate(day)
            .startTime(LocalTime.of(20, 0)).endTime(LocalTime.of(10, 0)).build();
        when(shiftRepository.findLiveShiftsOfDay(staffId, hospitalId, day)).thenReturn(java.util.List.of(morning, night));

        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(8, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(10, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(11, 0))).isFalse();
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(13, 0))).isTrue();
    }

    /** Review of #1869 (Rex): the day a night shift writes for the hospital a staff record moved to (22:00-06:00). */
    @Test
    void hoursThatRunPastMidnight_holdFromTheirStart_andNotBeforeIt() {
        LocalDate day = LocalDate.now().plusDays(3);
        UUID left = UUID.randomUUID();
        StaffAvailability nightThere = new StaffAvailability();
        nightThere.setAvailableFrom(LocalTime.of(22, 0));
        nightThere.setAvailableTo(LocalTime.of(6, 0));
        StaffAvailability nightHere = new StaffAvailability();
        nightHere.setHospital(hospital);
        nightHere.setAvailableFrom(LocalTime.of(22, 0));
        nightHere.setAvailableTo(LocalTime.of(6, 0));
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        org.mockito.Mockito.lenient()
            .when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, left, day))
            .thenReturn(Optional.of(nightThere));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day))
            .thenReturn(Optional.of(nightHere));
        // The day before has no record here, the day after has the same night.
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day.minusDays(1)))
            .thenReturn(Optional.empty());
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day.plusDays(1)))
            .thenReturn(Optional.of(nightHere));

        assertThat(service.isStaffAvailable(staffId, day.atTime(22, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.atTime(23, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.atTime(21, 59))).isFalse();
        assertThat(service.isStaffAvailable(staffId, day.atTime(10, 0))).isFalse();
        // No night began the day before: 05:00 of this date is before these hours start.
        assertThat(service.isStaffAvailable(staffId, day.atTime(5, 0))).isFalse();
        // The hours after midnight fall on the next date: inside the night that began this date, until its end.
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(5, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(6, 0))).isTrue();
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(6, 1))).isFalse();
        assertThat(service.isStaffAvailable(staffId, day.plusDays(1).atTime(23, 0))).isTrue();
    }

    @Test
    void theMorningBeforeDayHours_isNotOpenedByADayRecordOfTheDayBefore() {
        LocalDate day = LocalDate.now().plusDays(3);
        StaffAvailability office = new StaffAvailability();
        office.setHospital(hospital);
        office.setAvailableFrom(LocalTime.of(9, 0));
        office.setAvailableTo(LocalTime.of(17, 0));
        when(staffRepository.existsByIdAndActiveTrue(staffId)).thenReturn(true);
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day))
            .thenReturn(Optional.of(office));
        when(availabilityRepository.findByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, day.minusDays(1)))
            .thenReturn(Optional.of(office));

        assertThat(service.isStaffAvailable(staffId, day.atTime(8, 0))).isFalse();
        assertThat(service.isStaffAvailable(staffId, day.atTime(9, 0))).isTrue();
    }

    @Test
    void create_aDayTheHospitalLeftEntered_doesNotStopThisHospitalEnteringItsOwn() {
        StaffAvailabilityRequestDTO dto = buildDto(true);
        UUID left = UUID.randomUUID();
        when(hospitalRepository.findClinicalById(hospitalId)).thenReturn(Optional.of(hospital));
        when(staffRepository.findById(staffId)).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(departmentId)).thenReturn(Optional.of(department));
        // The record keeps a day off for that date from the hospital it left; this hospital has none.
        org.mockito.Mockito.lenient()
            .when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, left, dto.date()))
            .thenReturn(true);
        when(availabilityRepository.existsByStaff_IdAndHospital_IdAndDate(staffId, hospitalId, dto.date()))
            .thenReturn(false);
        StaffAvailability entity = new StaffAvailability();
        when(mapper.toEntity(dto, staff, hospital)).thenReturn(entity);
        when(availabilityRepository.save(entity)).thenReturn(entity);

        service.create(dto, locale);

        verify(availabilityRepository).save(entity);
    }
}
