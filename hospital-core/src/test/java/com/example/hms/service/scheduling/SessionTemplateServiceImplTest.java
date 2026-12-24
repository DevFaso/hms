package com.example.hms.service.scheduling;

import com.example.hms.exception.BusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Department;
import com.example.hms.model.Hospital;
import com.example.hms.model.Staff;
import com.example.hms.model.scheduling.SessionTemplate;
import com.example.hms.model.scheduling.VisitType;
import com.example.hms.payload.dto.scheduling.SessionTemplateRequestDTO;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.scheduling.SessionTemplateRepository;
import com.example.hms.repository.scheduling.VisitTypeRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Session templates (P2 #11) — what the slot generator materialises. Without
 * this writer the generator had nothing to apply.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class SessionTemplateServiceImplTest {

    @Mock private SessionTemplateRepository templateRepository;
    @Mock private VisitTypeRepository visitTypeRepository;
    @Mock private StaffRepository staffRepository;
    @Mock private DepartmentRepository departmentRepository;
    @Mock private RoleValidator roleValidator;

    private SessionTemplateServiceImpl service;

    private UUID hospitalId;
    private Hospital hospital;
    private Staff staff;
    private Department department;

    @BeforeEach
    void setUp() {
        // Review of #1739: the practitioner is read fresh under the staff lock, active and at the work's hospital;
        // the tests about a practitioner who left or moved say so themselves.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any()))
            .thenReturn(true);
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any())).thenReturn(true);
        // Review of #1732: the practitioner is read again under the staff lock; these fixtures are active.
        org.mockito.Mockito.lenient().when(staffRepository.isActivePractitionerNow(org.mockito.ArgumentMatchers.any())).thenReturn(true);
        service = new SessionTemplateServiceImpl(
            templateRepository, visitTypeRepository, staffRepository, departmentRepository,
            roleValidator);

        hospitalId = UUID.randomUUID();
        hospital = new Hospital();
        hospital.setId(hospitalId);

        staff = Staff.builder().build();
        staff.setId(UUID.randomUUID());
        staff.setHospital(hospital);

        department = new Department();
        department.setId(UUID.randomUUID());
        department.setHospital(hospital);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        // Review of #1732, round 12: staff named in an edit are checked to be of the acting hospital before any lock.
        org.mockito.Mockito.lenient().when(staffRepository.existsByIdAndHospital_Id(
            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(hospitalId))).thenReturn(true);
        when(staffRepository.findById(staff.getId())).thenReturn(Optional.of(staff));
        when(departmentRepository.findById(department.getId())).thenReturn(Optional.of(department));
        when(templateRepository.save(any(SessionTemplate.class))).thenAnswer(i -> i.getArgument(0));
    }

    private SessionTemplateRequestDTO valid() {
        return SessionTemplateRequestDTO.builder()
            .staffId(staff.getId())
            .departmentId(department.getId())
            .dayOfWeek(1)
            .startTime(LocalTime.of(9, 0))
            .endTime(LocalTime.of(12, 0))
            .slotMinutes(20)
            .effectiveFrom(LocalDate.of(2026, 9, 1))
            .build();
    }

    @Test
    void createStoresATemplateForTheCallersHospital() {
        service.create(valid());

        ArgumentCaptor<SessionTemplate> captor = ArgumentCaptor.forClass(SessionTemplate.class);
        verify(templateRepository).save(captor.capture());
        assertThat(captor.getValue().getHospital()).isEqualTo(hospital);
        assertThat(captor.getValue().getStaff()).isEqualTo(staff);
        assertThat(captor.getValue().getDayOfWeek()).isEqualTo((short) 1);
        assertThat(captor.getValue().isActive()).isTrue();
    }

    @Test
    void aSessionMustEndAfterItStarts() {
        SessionTemplateRequestDTO request = valid();
        request.setEndTime(LocalTime.of(9, 0));
        request.setStartTime(LocalTime.of(12, 0));

        assertThatThrownBy(() -> service.create(request))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.window.inverted");
    }

    @Test
    void aWindowShorterThanOneSlotIsRefusedRatherThanGeneratingNothing() {
        // The generator would silently produce zero slots from it — the exact
        // silent-emptiness failure this feature exists to close.
        SessionTemplateRequestDTO request = valid();
        request.setStartTime(LocalTime.of(9, 0));
        request.setEndTime(LocalTime.of(9, 15));
        request.setSlotMinutes(20);

        assertThatThrownBy(() -> service.create(request))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.window.shorterThanSlot");
    }

    @Test
    void theTemplateCannotEndBeforeItTakesEffect() {
        SessionTemplateRequestDTO request = valid();
        request.setEffectiveTo(request.getEffectiveFrom().minusDays(1));

        assertThatThrownBy(() -> service.create(request))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.effective.inverted");
    }

    @Test
    void aForeignStaffMemberReadsAsNotFound() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        staff.setHospital(other);

        SessionTemplateRequestDTO request = valid();
        assertThatThrownBy(() -> service.create(request))
            .isInstanceOf(ResourceNotFoundException.class);
        verify(templateRepository, never()).save(any());
    }

    @Test
    void aRetiredVisitTypeCannotBeScheduled() {
        VisitType retired = VisitType.builder().hospital(hospital).active(false).build();
        retired.setId(UUID.randomUUID());
        when(visitTypeRepository.findById(retired.getId())).thenReturn(Optional.of(retired));

        SessionTemplateRequestDTO request = valid();
        request.setVisitTypeId(retired.getId());

        assertThatThrownBy(() -> service.create(request))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.visitType.retired");
    }

    @Test
    void deactivateStopsFutureGenerationWithoutDeleting() {
        SessionTemplate entity = SessionTemplate.builder()
            .hospital(hospital).staff(staff).department(department)
            .dayOfWeek((short) 1)
            .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(12, 0))
            .slotMinutes(20).effectiveFrom(LocalDate.of(2026, 9, 1))
            .active(true)
            .build();
        entity.setId(UUID.randomUUID());
        when(templateRepository.findById(entity.getId())).thenReturn(Optional.of(entity));

        assertThat(service.deactivate(entity.getId()).isActive()).isFalse();
        verify(templateRepository, never()).delete(any());
    }

    @Test
    void listIncludesRetiredRowsOnlyWhenAsked() {
        SessionTemplate active = template(hospital, true);
        SessionTemplate retired = template(hospital, false);
        when(templateRepository.findByHospital_IdAndActiveTrue(hospitalId))
            .thenReturn(java.util.List.of(active));
        when(templateRepository.findByHospital_IdOrderByDayOfWeekAscStartTimeAsc(hospitalId))
            .thenReturn(java.util.List.of(active, retired));

        assertThat(service.list(false)).hasSize(1);
        assertThat(service.list(true)).hasSize(2);
    }

    @Test
    void updateChangesWhatFutureGenerationProduces() {
        SessionTemplate entity = template(hospital, true);
        when(templateRepository.findById(entity.getId())).thenReturn(Optional.of(entity));

        VisitType visitType = VisitType.builder().hospital(hospital).active(true).name("New consult").build();
        visitType.setId(UUID.randomUUID());
        when(visitTypeRepository.findById(visitType.getId())).thenReturn(Optional.of(visitType));

        SessionTemplateRequestDTO request = valid();
        request.setVisitTypeId(visitType.getId());
        request.setDayOfWeek(3);
        request.setSlotMinutes(30);
        request.setNotes("Wednesday clinic");

        var dto = service.update(entity.getId(), request);

        assertThat(entity.getDayOfWeek()).isEqualTo((short) 3);
        assertThat(entity.getSlotMinutes()).isEqualTo(30);
        assertThat(entity.getVisitType()).isEqualTo(visitType);
        assertThat(dto.getVisitTypeName()).isEqualTo("New consult");
        assertThat(dto.getNotes()).isEqualTo("Wednesday clinic");
    }

    @Test
    void reactivateRestoresARetiredTemplateToTheGenerator() {
        SessionTemplate entity = template(hospital, false);
        when(templateRepository.findById(entity.getId())).thenReturn(Optional.of(entity));

        assertThat(service.reactivate(entity.getId()).isActive()).isTrue();
        assertThat(entity.isActive()).isTrue();
    }

    private SessionTemplate template(Hospital owner, boolean active) {
        SessionTemplate entity = SessionTemplate.builder()
            .hospital(owner).staff(staff).department(department)
            .dayOfWeek((short) 1)
            .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(12, 0))
            .slotMinutes(20).effectiveFrom(LocalDate.of(2026, 9, 1))
            .active(active)
            .build();
        entity.setId(UUID.randomUUID());
        return entity;
    }

    @Test
    void aForeignTemplateReadsAsNotFound() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        SessionTemplate foreign = SessionTemplate.builder()
            .hospital(other).staff(staff).department(department)
            .dayOfWeek((short) 1)
            .startTime(LocalTime.of(9, 0)).endTime(LocalTime.of(12, 0))
            .slotMinutes(20).effectiveFrom(LocalDate.of(2026, 9, 1))
            .build();
        foreign.setId(UUID.randomUUID());
        when(templateRepository.findById(foreign.getId())).thenReturn(Optional.of(foreign));

        UUID foreignId = foreign.getId();
        assertThatThrownBy(() -> service.deactivate(foreignId))
            .isInstanceOf(ResourceNotFoundException.class);
    }

    /**
     * QA D6305 (r94): a template switched on whose validity has ended is shown « Expiré », by the same rule that
     * stops it producing slots ({@code SessionTemplate.isExpiredOn} under {@code appliesOn}).
     */
    @Test
    void aTemplatePastItsLastDayIsExpiredAndProducesNoSlot_D6305() {
        SessionTemplate ended = template(hospital, true);
        // Relative to the hospital's today (the day toDto judges by), so the test holds on any clock.
        LocalDate lastDay = com.example.hms.utility.HospitalCalendar.today(hospital).minusDays(7);
        ended.setEffectiveTo(lastDay);
        LocalDate dayAfter = lastDay.plusDays(1);

        assertThat(ended.isExpiredOn(lastDay)).isFalse();
        assertThat(ended.isExpiredOn(dayAfter)).isTrue();
        // Every later date of its weekday is refused by the generator: expired and in use cannot both be true.
        for (int d = 0; d < 14; d++) {
            assertThat(ended.appliesOn(dayAfter.plusDays(d))).isFalse();
        }
        SessionTemplate open = template(hospital, true);
        assertThat(open.isExpiredOn(dayAfter.plusYears(50))).isFalse();

        when(templateRepository.findById(ended.getId())).thenReturn(java.util.Optional.of(ended));
        assertThat(service.deactivate(ended.getId()).isExpired()).isTrue();
    }

    /* ---------------- QA r111 P3-01 / P3-03 / P3-06 ---------------- */

    private SessionTemplate existing(int day, int fromHour, int toHour) {
        SessionTemplate other = SessionTemplate.builder()
            .hospital(hospital).staff(staff).department(department)
            .dayOfWeek((short) day).startTime(LocalTime.of(fromHour, 0)).endTime(LocalTime.of(toHour, 0))
            .slotMinutes(20).effectiveFrom(LocalDate.of(2026, 9, 1)).active(true).build();
        other.setId(UUID.randomUUID());
        return other;
    }

    @Test
    void p3_03_aTemplateOverlappingAnotherOfTheSamePractitionerIsRefused() {
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId()))
            .thenReturn(java.util.List.of(existing(1, 8, 11)));

        assertThatThrownBy(() -> service.create(valid()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.overlap");
        verify(templateRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: the overlap check runs under the practitioner's lock, so concurrent creates queue")
    void p3_03_theOverlapCheckRunsUnderThePractitionersLock() {
        service.create(valid());

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, templateRepository);
        order.verify(staffRepository, org.mockito.Mockito.atLeastOnce()).findLockedById(staff.getId());
        order.verify(templateRepository).findByStaff_IdAndActiveTrue(staff.getId());
        order.verify(templateRepository).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: a practitioner deactivated while the create waited for the lock is refused")
    void p3_01_aPractitionerDeactivatedMeanwhileGetsNoTemplate() {
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(false);

        assertThatThrownBy(() -> service.create(valid()))
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        verify(templateRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1739: a practitioner moved to another hospital while the create waited for the lock is refused")
    void reviewOf1739_aPractitionerMovedMeanwhileGetsNoTemplateAtTheOldHospital() {
        when(staffRepository.belongsToHospitalNow(staff.getId(), staff.getHospital().getId())).thenReturn(false);

        assertThatThrownBy(() -> service.create(valid()))
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository, org.mockito.Mockito.atLeastOnce()).findLockedById(staff.getId());
        order.verify(staffRepository).belongsToHospitalNow(staff.getId(), staff.getHospital().getId());
        verify(templateRepository, never()).save(any());
    }

    @Test
    void p3_03_backToBackWindowsAndOtherDaysAreAccepted() {
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId()))
            .thenReturn(java.util.List.of(existing(1, 7, 9), existing(1, 12, 14), existing(2, 9, 12)));

        service.create(valid());

        verify(templateRepository).save(any(SessionTemplate.class));
    }

    @Test
    void p3_03_aTemplateWhoseValidityEndedBeforeIsNoOverlap() {
        SessionTemplate past = existing(1, 9, 12);
        past.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        past.setEffectiveTo(LocalDate.of(2026, 8, 31));
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId())).thenReturn(java.util.List.of(past));

        service.create(valid());

        verify(templateRepository).save(any(SessionTemplate.class));
    }

    @Test
    void p3_03_anOngoingTemplateIsNotBlockedByOneThatExpiredBeforeToday() {
        LocalDate today = com.example.hms.utility.HospitalCalendar.today(hospital);
        // Shared the same hours with the edited template until yesterday, and expired then.
        SessionTemplate expired = existing(1, 9, 12);
        expired.setEffectiveFrom(today.minusMonths(6));
        expired.setEffectiveTo(today.minusDays(1));
        SessionTemplate edited = existing(1, 9, 12);
        edited.setEffectiveFrom(today.minusMonths(3));
        when(templateRepository.findById(edited.getId())).thenReturn(Optional.of(edited));
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId())).thenReturn(java.util.List.of(expired, edited));
        SessionTemplateRequestDTO request = valid();
        request.setEffectiveFrom(today.minusMonths(3));

        service.update(edited.getId(), request);

        verify(templateRepository).save(edited);

        // Still running on its next Monday, the same template collides (round 15: ending today shares a Monday
        // only when today is one).
        expired.setEffectiveTo(today.with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY)));
        assertThatThrownBy(() -> service.update(edited.getId(), request))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.overlap");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 15: periods that overlap on no shared weekday do not collide")
    void p3_03_aReplacementStartingAfterTheLastSharedWeekdayIsNoOverlap() {
        LocalDate today = com.example.hms.utility.HospitalCalendar.today(hospital);
        LocalDate monday = today.plusWeeks(2).with(java.time.temporal.TemporalAdjusters.nextOrSame(DayOfWeek.MONDAY));
        // A Monday template whose last day is the Friday of that week.
        SessionTemplate ending = existing(1, 9, 12);
        ending.setEffectiveFrom(monday.minusWeeks(2));
        ending.setEffectiveTo(monday.plusDays(4));
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId())).thenReturn(java.util.List.of(ending));
        SessionTemplateRequestDTO replacement = valid();
        replacement.setEffectiveFrom(monday.plusDays(1)); // the Tuesday: their next shared Monday is after Friday

        service.create(replacement);
        verify(templateRepository).save(any(SessionTemplate.class));

        // Starting on that Monday, both would generate it: refused.
        SessionTemplateRequestDTO clash = valid();
        clash.setEffectiveFrom(monday);
        assertThatThrownBy(() -> service.create(clash))
            .hasFieldOrPropertyWithValue("messageKey", "sessionTemplate.overlap");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 15: a shared weekday already past is no overlap")
    void p3_03_theOnlySharedWeekdayAlreadyPastIsNoOverlap() {
        LocalDate tuesday = LocalDate.of(2026, 12, 22); // a Tuesday
        SessionTemplate other = existing(1, 9, 12);
        other.setEffectiveFrom(LocalDate.of(2026, 12, 1));
        other.setEffectiveTo(tuesday.plusDays(4)); // the Saturday: its last Monday was yesterday
        assertThat(SessionTemplateServiceImpl.shareADayToCome((short) 1, tuesday, LocalDate.of(2026, 12, 14), null, other))
            .isFalse();
        other.setEffectiveTo(tuesday.plusDays(6)); // through next Monday
        assertThat(SessionTemplateServiceImpl.shareADayToCome((short) 1, tuesday, LocalDate.of(2026, 12, 14), null, other))
            .isTrue();
        // The new template ending on the Sunday shares nothing either.
        assertThat(SessionTemplateServiceImpl.shareADayToCome((short) 1, tuesday, null, tuesday.plusDays(5), other))
            .isFalse();
    }

    @Test
    void p3_03_anEditDoesNotCollideWithItself() {
        SessionTemplate self = existing(1, 9, 12);
        when(templateRepository.findById(self.getId())).thenReturn(Optional.of(self));
        when(templateRepository.findByStaff_IdAndActiveTrue(staff.getId())).thenReturn(java.util.List.of(self));

        service.update(self.getId(), valid());

        verify(templateRepository).save(self);
    }

    @Test
    void p3_01_noNewTemplateForAPractitionerWhoWasDeactivated() {
        staff.setActive(false);

        assertThatThrownBy(() -> service.create(valid()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        verify(templateRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: a deactivation that committed while the reactivation waited keeps the template off")
    void p3_01_aReactivationRacingADeactivationIsRefusedUnderTheLock() {
        SessionTemplate stopped = existing(1, 9, 12);
        stopped.setActive(false);
        when(templateRepository.findById(stopped.getId())).thenReturn(Optional.of(stopped));
        // The loaded copy still says active; the database, read under the lock, no longer does.
        when(staffRepository.isActivePractitionerNow(staff.getId())).thenReturn(false);

        assertThatThrownBy(() -> service.reactivate(stopped.getId()))
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        assertThat(stopped.isActive()).isFalse();
        verify(templateRepository, never()).save(any());
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(staff.getId());
        order.verify(staffRepository).isActivePractitionerNow(staff.getId());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: an edit locks the practitioner before reading the template, so it sees a deactivation's stop")
    void p3_01_anEditReadsTheTemplateOnlyUnderThePractitionersLock() {
        SessionTemplate entity = existing(1, 9, 12);
        when(templateRepository.findStaffIdByIdAndHospitalId(entity.getId(), hospitalId)).thenReturn(Optional.of(staff.getId()));
        when(templateRepository.findById(entity.getId())).thenReturn(Optional.of(entity));

        service.deactivate(entity.getId());

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, templateRepository);
        order.verify(templateRepository).findStaffIdByIdAndHospitalId(entity.getId(), hospitalId);
        order.verify(staffRepository).lockAllOfSamePeople(java.util.List.of(staff.getId()));
        order.verify(templateRepository).findById(entity.getId());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: a transfer locks both practitioners in one fixed order, whichever way it goes")
    void p3_01_aTransferLocksBothPractitionersInOneGo() {
        Staff other = Staff.builder().hospital(hospital).build();
        other.setId(UUID.randomUUID());
        SessionTemplate entity = existing(1, 9, 12);
        when(templateRepository.findStaffIdByIdAndHospitalId(entity.getId(), hospitalId)).thenReturn(Optional.of(staff.getId()));
        when(templateRepository.findById(entity.getId())).thenReturn(Optional.of(entity));
        when(staffRepository.findById(other.getId())).thenReturn(Optional.of(other));
        org.mockito.Mockito.lenient().when(templateRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        SessionTemplateRequestDTO request = valid();
        request.setStaffId(other.getId());

        service.update(entity.getId(), request);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(staffRepository, templateRepository);
        // One statement takes every record of both people in one order; none is locked alone before it.
        order.verify(staffRepository).lockAllOfSamePeople(java.util.List.of(staff.getId(), other.getId()));
        order.verify(templateRepository).findById(entity.getId());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732: a template that changed hands before the lock is refused with 409, never re-locked")
    void p3_01_aTemplateThatChangedHandsIsRefusedNotReLocked() {
        UUID newOwner = UUID.randomUUID();
        SessionTemplate entity = existing(1, 9, 12);
        when(templateRepository.findStaffIdByIdAndHospitalId(entity.getId(), hospitalId))
            .thenReturn(Optional.of(staff.getId()), Optional.of(newOwner));

        assertThatThrownBy(() -> service.deactivate(entity.getId()))
            .isInstanceOf(org.springframework.dao.OptimisticLockingFailureException.class);

        verify(staffRepository).lockAllOfSamePeople(java.util.List.of(staff.getId()));
        verify(staffRepository, never()).lockAllOfSamePerson(newOwner);
        verify(templateRepository, never()).findById(any());
        assertThat(entity.isActive()).isTrue();
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 12: an edit naming another hospital's staff locks nobody")
    void p3_01_anEditNamingAnotherHospitalsStaffLocksNobody() {
        UUID elsewhere = UUID.randomUUID();
        org.mockito.Mockito.when(staffRepository.existsByIdAndHospital_Id(elsewhere, hospitalId)).thenReturn(false);
        SessionTemplate entity = existing(1, 9, 12);
        SessionTemplateRequestDTO request = valid();
        request.setStaffId(elsewhere);

        assertThatThrownBy(() -> service.update(entity.getId(), request))
            .isInstanceOf(ResourceNotFoundException.class)
            .hasFieldOrPropertyWithValue("messageKey", "staff.notFound");

        verify(staffRepository, never()).lockAllOfSamePeople(any());
        verify(staffRepository, never()).findLockedById(any());
        verify(templateRepository, never()).save(any());
    }

    @Test
    @org.junit.jupiter.api.DisplayName("review of #1732, round 12: another hospital's template is not found, and its practitioner is not locked")
    void p3_01_anotherHospitalsTemplateIsNotFoundWithoutALock() {
        Hospital other = new Hospital();
        other.setId(UUID.randomUUID());
        SessionTemplate entity = existing(1, 9, 12);
        entity.setHospital(other);
        // The scoped owner query answers nothing for a template of another hospital.
        when(templateRepository.findById(entity.getId())).thenReturn(Optional.of(entity));

        assertThatThrownBy(() -> service.deactivate(entity.getId()))
            .isInstanceOf(ResourceNotFoundException.class);

        verify(staffRepository, never()).lockAllOfSamePeople(any());
        verify(staffRepository, never()).findLockedById(any());
        verify(templateRepository, org.mockito.Mockito.atLeastOnce()).findStaffIdByIdAndHospitalId(entity.getId(), hospitalId);
    }

    @Test
    void p3_01_aStoppedTemplateOfADeactivatedPractitionerCannotBeRestarted() {
        SessionTemplate stopped = existing(1, 9, 12);
        stopped.setActive(false);
        staff.setActive(false);
        when(templateRepository.findById(stopped.getId())).thenReturn(Optional.of(stopped));

        assertThatThrownBy(() -> service.reactivate(stopped.getId()))
            .isInstanceOf(BusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", "practitioner.inactive");
        assertThat(stopped.isActive()).isFalse();
    }

    @Test
    void p3_06_theAuditRowNamesTheTemplateAndItsChanges() {
        org.springframework.mock.web.MockHttpServletRequest request = new org.springframework.mock.web.MockHttpServletRequest();
        org.springframework.web.context.request.RequestContextHolder.setRequestAttributes(
            new org.springframework.web.context.request.ServletRequestAttributes(request));
        try {
            staff.setName("Essai FICTIF");
            SessionTemplate self = existing(1, 9, 12);
            when(templateRepository.findById(self.getId())).thenReturn(Optional.of(self));
            SessionTemplateRequestDTO edit = valid();
            edit.setDayOfWeek(7);
            edit.setEndTime(LocalTime.of(11, 0));

            service.update(self.getId(), edit);

            Object detail = request.getAttribute(com.example.hms.security.audit.WriteAuditDetail.class.getName());
            assertThat(detail).isInstanceOf(com.example.hms.security.audit.WriteAuditDetail.Detail.class);
            java.util.Map<String, Object> details =
                ((com.example.hms.security.audit.WriteAuditDetail.Detail) detail).details();
            assertThat(details).containsEntry("target", "Essai FICTIF · 09:00–11:00").containsEntry("day", "SUNDAY");
            assertThat(details.get("changes").toString())
                .contains("field=dayOfWeek, from=MONDAY, to=SUNDAY")
                .contains("field=endTime, from=12:00, to=11:00");
        } finally {
            org.springframework.web.context.request.RequestContextHolder.resetRequestAttributes();
        }
    }
}
