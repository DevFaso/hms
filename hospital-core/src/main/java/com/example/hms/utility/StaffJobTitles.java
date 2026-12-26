package com.example.hms.utility;

import com.example.hms.enums.JobTitle;

import java.util.Locale;
import java.util.Set;

/**
 * The job title a staff row gets from the role it is created for, when the registrar names none. Shared by the
 * staff registration and the acceptance of an invitation from another hospital (V755).
 */
public final class StaffJobTitles {

    private static final Set<JobTitle> DOCTORS = Set.of(JobTitle.DOCTOR, JobTitle.PHYSICIAN, JobTitle.SURGEON,
        JobTitle.ANESTHESIOLOGIST, JobTitle.RADIOLOGIST);
    private static final Set<JobTitle> NURSES = Set.of(JobTitle.NURSE, JobTitle.NURSE_PRACTITIONER);
    private static final Set<JobTitle> LABORATORY = Set.of(JobTitle.LAB_TECHNICIAN, JobTitle.LAB_SCIENTIST,
        JobTitle.LABORATORY_SCIENTIST, JobTitle.LAB_DIRECTOR);
    private static final Set<JobTitle> OFFICE = Set.of(JobTitle.ADMINISTRATIVE_STAFF, JobTitle.ADMINISTRATIVE_ASSISTANT);

    private StaffJobTitles() {
    }

    /**
     * Whether a record with this title is one of the profession of {@code roleCode}: its own title, or another a
     * registrar may have chosen for it (a surgeon filed as a doctor). A role with no title of its own takes the office
     * titles, or those of the profession it belongs to.
     */
    public static boolean fits(JobTitle title, String roleCode) {
        JobTitle own = forRoleCode(roleCode);
        if (title == null || title == own) {
            return true;
        }
        if (own == null) {
            return switch (roleCode == null ? "" : roleCode.toUpperCase(Locale.ROOT)) {
                case "ROLE_PHARMACY_VERIFIER" -> title == JobTitle.PHARMACIST;
                case "ROLE_LAB_MANAGER" -> LABORATORY.contains(title);
                default -> false;
            } || OFFICE.contains(title);
        }
        return java.util.stream.Stream.of(DOCTORS, NURSES, LABORATORY)
            .anyMatch(profession -> profession.contains(own) && profession.contains(title));
    }

    /** The title of {@code roleCode} ({@code ROLE_DOCTOR}...), or {@code null} for a role with no title of its own. */
    public static JobTitle forRoleCode(String roleCode) {
        if (roleCode == null)
            return null;
        String code = roleCode.toUpperCase(Locale.ROOT);

        switch (code) {
            case "ROLE_HOSPITAL_ADMIN":
                return JobTitle.HOSPITAL_ADMIN;
            case "ROLE_DOCTOR":
                return JobTitle.DOCTOR;
            case "ROLE_NURSE":
                return JobTitle.NURSE;
            case "ROLE_LAB_SCIENTIST":
                return JobTitle.LAB_TECHNICIAN;
            case "ROLE_PHARMACIST":
                return JobTitle.PHARMACIST;
            // QA D137: every role that gets a staff row needs a title -
            // staff.job_title is NOT NULL, and a receptionist registered with
            // no title used to fail the whole onboarding with a 400.
            case "ROLE_RECEPTIONIST":
                return JobTitle.RECEPTIONIST;
            case "ROLE_MIDWIFE":
                return JobTitle.MIDWIFE;
            case "ROLE_RADIOLOGIST":
                return JobTitle.RADIOLOGIST;
            case "ROLE_SURGEON":
                return JobTitle.SURGEON;
            case "ROLE_PHYSICIAN":
                return JobTitle.PHYSICIAN;
            case "ROLE_LAB_TECHNICIAN":
                return JobTitle.LAB_TECHNICIAN;
            case "ROLE_LAB_DIRECTOR":
                return JobTitle.LAB_DIRECTOR;
            case "ROLE_BILLING_SPECIALIST":
                return JobTitle.BILLING_SPECIALIST;
            case "ROLE_ANESTHESIOLOGIST":
                return JobTitle.ANESTHESIOLOGIST;
            case "ROLE_PHYSIOTHERAPIST":
                return JobTitle.PHYSIOTHERAPIST;
            case "ROLE_QUALITY_MANAGER":
                return JobTitle.QUALITY_MANAGER;
            case "ROLE_IMAGING_TECHNICIAN":
                return JobTitle.TECHNICIAN;
            default:
                return null;
        }
    }
}
