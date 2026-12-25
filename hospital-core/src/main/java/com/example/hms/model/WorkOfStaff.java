package com.example.hms.model;

import com.example.hms.persistence.JpaProxyUtils;
import jakarta.persistence.MappedSuperclass;
import jakarta.persistence.PostLoad;
import jakarta.persistence.Transient;

import java.util.Objects;
import java.util.UUID;

/**
 * Review of #1807: work a staff record did at a hospital (an order, a visit, an appointment, an act). The record is of
 * that hospital when it is written on the work. It can be moved to another one later, and the work stays where it was
 * done, under who did it: asking again on every update refused each of them (a pharmacist's check, a dispense, a
 * result, a check-in, a shift cancelled) with a 500.
 *
 * <p>So an update accepts exactly what the row was read with, the same record at the same place; a record written on it
 * since must be of the hospital, as on a new row.
 */
@MappedSuperclass
public abstract class WorkOfStaff extends BaseEntity {

    @Transient
    private UUID staffAsRead;

    @Transient
    private UUID placeAsRead;

    /** Who did it. */
    protected abstract Staff whoDidIt();

    /** Where: its hospital, or the visit it belongs to. */
    protected abstract BaseEntity whereItWasDone();

    @PostLoad
    void rememberWhoDidIt() {
        staffAsRead = JpaProxyUtils.idOf(whoDidIt());
        placeAsRead = JpaProxyUtils.idOf(whereItWasDone());
    }

    /** The staff record is of {@code hospital}, or is the one this row was read with, at the same place. */
    protected boolean doneByStaffOf(Hospital hospital) {
        Staff staff = whoDidIt();
        if (staff == null || hospital == null || staff.getHospital() == null) {
            return false;
        }
        return Objects.equals(staff.getHospital().getId(), hospital.getId())
            || (staffAsRead != null && staffAsRead.equals(staff.getId())
                && placeAsRead != null && placeAsRead.equals(JpaProxyUtils.idOf(whereItWasDone())));
    }
}
