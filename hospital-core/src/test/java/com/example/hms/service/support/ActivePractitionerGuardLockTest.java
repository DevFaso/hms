package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Staff;
import com.example.hms.repository.StaffRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Review of #1732: a booking checked the practitioner, then waited for the staff lock while a deactivation
 * committed, and booked someone who had left without their visit reaching reception's list. The check is now
 * repeated under the lock, read from the database, which a deactivation (holding the same lock) has updated.
 */
@DisplayName("Review of #1732: the practitioner is checked again under the staff lock")
class ActivePractitionerGuardLockTest {

    private final StaffRepository staffRepository = mock(StaffRepository.class);

    private final com.example.hms.model.Hospital hospital = hospital();

    private static com.example.hms.model.Hospital hospital() {
        com.example.hms.model.Hospital h = new com.example.hms.model.Hospital();
        h.setId(UUID.randomUUID());
        return h;
    }

    private Staff activeCopy() {
        Staff staff = Staff.builder().build();
        staff.setId(UUID.randomUUID());
        staff.setActive(true);
        staff.setHospital(hospital);
        // Unless a test says otherwise, the row is still at that hospital in the database.
        org.mockito.Mockito.lenient().when(staffRepository.belongsToHospitalNow(staff.getId(), hospital.getId()))
            .thenReturn(true);
        return staff;
    }

    @Test
    @DisplayName("deactivated while the caller waited for the lock: refused, though the loaded copy still says active")
    void deactivatedWhileWaitingIsRefused() {
        Staff copy = activeCopy();
        when(staffRepository.isActivePractitionerNow(copy.getId())).thenReturn(false);

        assertThatThrownBy(() -> ActivePractitionerGuard.requireUnderLock(staffRepository, copy, hospital.getId(), "staffId"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", ActivePractitionerGuard.INACTIVE_KEY);

        InOrder order = inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(copy.getId());
        order.verify(staffRepository).isActivePractitionerNow(copy.getId());
    }

    @Test
    @DisplayName("still active under the lock: allowed")
    void stillActiveIsAllowed() {
        Staff copy = activeCopy();
        when(staffRepository.isActivePractitionerNow(copy.getId())).thenReturn(true);

        assertThat(ActivePractitionerGuard.requireUnderLock(staffRepository, copy, hospital.getId(), "staffId")).isSameAs(copy);
    }

    @Test
    @DisplayName("already inactive in the loaded copy: refused before any lock is taken")
    void inactiveCopyIsRefusedWithoutLocking() {
        Staff copy = activeCopy();
        copy.setActive(false);

        assertThatThrownBy(() -> ActivePractitionerGuard.requireUnderLock(staffRepository, copy, hospital.getId(), "staffId"))
            .isInstanceOf(FieldBusinessException.class);
        verify(staffRepository, never()).findLockedById(copy.getId());
    }

    @Test
    @DisplayName("an edit that moves work to another practitioner checks them under their lock; keeping one does not")
    void aChangedPractitionerIsCheckedUnderTheLock() {
        Staff kept = activeCopy();
        Staff next = activeCopy();
        when(staffRepository.isActivePractitionerNow(next.getId())).thenReturn(false);

        assertThat(ActivePractitionerGuard.requireIfChangedUnderLock(staffRepository, kept, kept, hospital.getId(), "staffId"))
            .isSameAs(kept);
        verify(staffRepository, never()).findLockedById(kept.getId());

        assertThatThrownBy(() -> ActivePractitionerGuard.requireIfChangedUnderLock(staffRepository, kept, next, hospital.getId(), "staffId"))
            .isInstanceOf(FieldBusinessException.class);
        verify(staffRepository).findLockedById(next.getId());
    }

    @Test
    @DisplayName("Review of #1739: moved to another hospital while the caller waited for the lock: refused at the old one")
    void movedToAnotherHospitalWhileWaitingIsRefused() {
        Staff copy = activeCopy();
        when(staffRepository.isActivePractitionerNow(copy.getId())).thenReturn(true);
        when(staffRepository.belongsToHospitalNow(copy.getId(), hospital.getId())).thenReturn(false);

        assertThatThrownBy(() -> ActivePractitionerGuard.requireUnderLock(staffRepository, copy, hospital.getId(), "staffId"))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("messageKey", ActivePractitionerGuard.INACTIVE_KEY);

        InOrder order = inOrder(staffRepository);
        order.verify(staffRepository).findLockedById(copy.getId());
        order.verify(staffRepository).belongsToHospitalNow(copy.getId(), hospital.getId());
    }

    @Test
    @DisplayName("Review of #1739: a practitioner of another hospital, or no hospital named: refused before any lock")
    void anotherHospitalIsRefusedWithoutLocking() {
        Staff copy = activeCopy();
        UUID elsewhere = UUID.randomUUID();

        assertThatThrownBy(() -> ActivePractitionerGuard.requireUnderLock(staffRepository, copy, elsewhere, "staffId"))
            .isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> ActivePractitionerGuard.requireUnderLock(staffRepository, copy, null, "staffId"))
            .isInstanceOf(FieldBusinessException.class);
        verify(staffRepository, never()).findLockedById(copy.getId());
        assertThat(ActivePractitionerGuard.servesNowUnderLock(staffRepository, copy.getId(), null)).isFalse();
        verify(staffRepository, never()).findLockedById(copy.getId());
    }
}
