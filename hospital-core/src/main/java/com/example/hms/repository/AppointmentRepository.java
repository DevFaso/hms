package com.example.hms.repository;

import com.example.hms.model.Appointment;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.BlindIndex.Label;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.index.UserSearchIndex;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Repository
public interface AppointmentRepository
    extends JpaRepository<Appointment, UUID>, JpaSpecificationExecutor<Appointment>, RegistrationMrnEntries {

    List<Appointment> findAllByBookingRequestKey(String bookingRequestKey);

    /**
     * Claims an appointment for reminding: sets the stamp only if nobody has.
     * Returns 1 for the caller that won and 0 for everyone else, so the sweep
     * and its manual trigger — or two overlapping sweeps — cannot both remind
     * the same patient. The stamp goes down BEFORE anything is sent (the
     * claim-then-send shape from the webhook outbox); a message lost to a
     * crash between the two is the accepted cost, a double message is not.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = false)
    @Query("UPDATE Appointment a SET a.reminderSentAt = :now WHERE a.id = :id AND a.reminderSentAt IS NULL")
    int claimReminder(@Param("id") UUID id, @Param("now") LocalDateTime now);

    // -- Appointments by the patient's e-mail address or phone number --
    // Read through the patient's blind-index entries when patients are read through their indexes
    // (PatientIndexReads.on()), by comparing the columns as before otherwise: the queries named
    // plain…, which nothing but the default method next to each one calls (BlindIndexQueryGuardTest).
    // The hospital condition is part of each statement, and nothing is capped.
    // A patient of another organisation than the caller's is never found by a number or an address
    // (PatientContactMatch): its appointments are not among the answers.

    /** The patient {@code p} of the appointment is of the caller's own organisation. */
    String OF_OWN_ORGANISATION = " AND " + PatientContactMatch.OF_OWN_ORGANISATION;

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE LOWER(p.email) = LOWER(CAST(:email AS string))"
        + OF_OWN_ORGANISATION)
    List<Appointment> plainFindByPatientEmail(@Param("email") String email);

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE p.emailBidx IN :entries" + OF_OWN_ORGANISATION)
    List<Appointment> indexedFindByPatientEmail(@Param("entries") Collection<String> entries);

    /** The appointments of the patients at this e-mail address, in any letter case. */
    default List<Appointment> findByPatientEmail(String email) {
        if (PatientIndexReads.on()) {
            List<String> entries = BlindIndex.candidates(Label.PATIENT_EMAIL, email);
            return entries.isEmpty() ? List.of() : indexedFindByPatientEmail(entries);
        }
        return plainFindByPatientEmail(email);
    }

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE LOWER(p.email) = LOWER(CAST(:email AS string))"
        + " AND a.hospital.id = :hospitalId" + OF_OWN_ORGANISATION)
    List<Appointment> plainFindByPatientEmailAndHospitalId(@Param("email") String email, @Param("hospitalId") UUID hospitalId);

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE p.emailBidx IN :entries AND a.hospital.id = :hospitalId"
        + OF_OWN_ORGANISATION)
    List<Appointment> indexedFindByPatientEmailAndHospitalId(@Param("entries") Collection<String> entries,
                                                             @Param("hospitalId") UUID hospitalId);

    /** {@link #findByPatientEmail} among the appointments of one hospital. */
    default List<Appointment> findByPatientEmailAndHospitalId(String email, UUID hospitalId) {
        if (PatientIndexReads.on()) {
            List<String> entries = BlindIndex.candidates(Label.PATIENT_EMAIL, email);
            return entries.isEmpty() ? List.of() : indexedFindByPatientEmailAndHospitalId(entries, hospitalId);
        }
        return plainFindByPatientEmailAndHospitalId(email, hospitalId);
    }

    /**
     * QA D942: the patient's primary number reduced to its digits, so a number
     * stored in E.164 ("+22670001002") is found whatever form is typed. The
     * caller binds {@code :phonePattern} from PatientMatchKeys.
     */
    String PATIENT_PHONE_DIGITS = com.example.hms.utility.PatientMatchKeys.DIGITS_SQL_OPEN
        + "p.phoneNumberPrimary" + com.example.hms.utility.PatientMatchKeys.DIGITS_SQL_CLOSE;

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE " + PATIENT_PHONE_DIGITS + " LIKE :phonePattern"
        + OF_OWN_ORGANISATION)
    List<Appointment> plainFindByPatientPhoneNumber(@Param("phonePattern") String phonePattern);

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE p.phonePrimarySub8Bidx IN :entries" + OF_OWN_ORGANISATION)
    List<Appointment> indexedFindByPatientPhoneNumber(@Param("entries") Collection<String> entries);

    /**
     * The appointments of the patients whose primary number has these digits.
     *
     * <p>Read through the index, the digits narrow the rows by the entry of the number's national
     * digits, whatever its country: the caller compares the full numbers, as it always did.
     *
     * @param phonePattern {@code "%" + the eight national digits}, or all the digits of a shorter number
     */
    default List<Appointment> findByPatientPhoneNumber(String phonePattern) {
        if (PatientIndexReads.on()) {
            List<String> entries = phoneEntries(phonePattern);
            return entries.isEmpty() ? List.of() : indexedFindByPatientPhoneNumber(entries);
        }
        return plainFindByPatientPhoneNumber(phonePattern);
    }

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE " + PATIENT_PHONE_DIGITS + " LIKE :phonePattern"
        + " AND a.hospital.id = :hospitalId" + OF_OWN_ORGANISATION)
    List<Appointment> plainFindByPatientPhoneNumberAndHospitalId(@Param("phonePattern") String phonePattern,
                                                                 @Param("hospitalId") UUID hospitalId);

    @Query("SELECT a FROM Appointment a JOIN a.patient p WHERE p.phonePrimarySub8Bidx IN :entries"
        + " AND a.hospital.id = :hospitalId" + OF_OWN_ORGANISATION)
    List<Appointment> indexedFindByPatientPhoneNumberAndHospitalId(@Param("entries") Collection<String> entries,
                                                                   @Param("hospitalId") UUID hospitalId);

    /** {@link #findByPatientPhoneNumber} among the appointments of one hospital. */
    default List<Appointment> findByPatientPhoneNumberAndHospitalId(String phonePattern, UUID hospitalId) {
        if (PatientIndexReads.on()) {
            List<String> entries = phoneEntries(phonePattern);
            return entries.isEmpty() ? List.of() : indexedFindByPatientPhoneNumberAndHospitalId(entries, hospitalId);
        }
        return plainFindByPatientPhoneNumberAndHospitalId(phonePattern, hospitalId);
    }

    /** The entries of the key in {@code "%" + key}, hashed as it is (QA R109-01); none for no pattern. */
    private static List<String> phoneEntries(String phonePattern) {
        return phonePattern == null ? List.of()
            : BlindIndex.candidatesOfKey(Label.PATIENT_PHONE_SUB8, phonePattern.replace("%", ""));
    }

    /**
     * The appointments of the patients one of whose registrations, at any hospital, holds this record
     * number (MRN) as it is written.
     *
     * <p>With an index key the registrations are found through the blind-index entries of the number
     * (and, until the numbers are stored encrypted, through the column too), and an appointment is kept
     * when its patient holds exactly the number asked for. With no index key the column is compared, as
     * before.
     */
    default List<Appointment> findByPatientMrn(String mrn) {
        if (!BlindIndex.isConfigured()) {
            return plainFindByPatientMrn(mrn);
        }
        Set<UUID> holders = patientIdsHoldingRecordNumber(mrn);
        return holders.isEmpty() ? List.of() : indexedFindByPatientIn(holders);
    }

    /** {@link #findByPatientMrn}, held to the appointments at one hospital. */
    default List<Appointment> findByPatientMrnAndHospitalId(String mrn, UUID hospitalId) {
        if (!BlindIndex.isConfigured()) {
            return plainFindByPatientMrnAndHospitalId(mrn, hospitalId);
        }
        Set<UUID> holders = patientIdsHoldingRecordNumber(mrn);
        return holders.isEmpty() ? List.of() : indexedFindByPatientInAndHospitalId(holders, hospitalId);
    }

    /** {@link #findByPatientMrn} by comparing the column: the query it always was. */
    @Query("SELECT a FROM Appointment a JOIN a.patient.hospitalRegistrations r WHERE r.mrn = :mrn")
    List<Appointment> plainFindByPatientMrn(@Param("mrn") String mrn);

    /** {@link #findByPatientMrnAndHospitalId} by comparing the column: the query it always was. */
    @Query("SELECT a FROM Appointment a JOIN a.patient.hospitalRegistrations r WHERE r.mrn = :mrn AND a.hospital.id = :hospitalId")
    List<Appointment> plainFindByPatientMrnAndHospitalId(@Param("mrn") String mrn, @Param("hospitalId") UUID hospitalId);

    /** The appointments of the holders of a record number: each appointment once. */
    @Query("SELECT a FROM Appointment a WHERE a.patient.id IN :patientIds")
    List<Appointment> indexedFindByPatientIn(@Param("patientIds") Collection<UUID> patientIds);

    /** {@link #indexedFindByPatientIn}, at one hospital. */
    @Query("SELECT a FROM Appointment a WHERE a.patient.id IN :patientIds AND a.hospital.id = :hospitalId")
    List<Appointment> indexedFindByPatientInAndHospitalId(@Param("patientIds") Collection<UUID> patientIds,
                                                          @Param("hospitalId") UUID hospitalId);

    @Query("SELECT a FROM Appointment a WHERE a.staff.licenseNumber = :number")
    List<Appointment> findByStaffNumber(@Param("number") String number);

    @Query("SELECT a FROM Appointment a WHERE a.staff.licenseNumber = :number AND a.hospital.id = :hospitalId")
    List<Appointment> findByStaffNumberAndHospitalId(@Param("number") String number, @Param("hospitalId") UUID hospitalId);

    @Query("SELECT a FROM Appointment a JOIN a.staff s JOIN s.user u WHERE " + UserRepository.EMAIL_IS)
    List<Appointment> findByStaffEmailEntry(@Param("email") String email,
                                            @Param("emailEntries") java.util.Collection<String> emailEntries,
                                            @Param("indexed") boolean indexed);

    /** The appointments of the staff member whose account has this e-mail address ({@link UserRepository#EMAIL_IS}). */
    default List<Appointment> findByStaffEmail(String email) {
        return findByStaffEmailEntry(email, UserSearchIndex.emailEntries(email), UserSearchIndex.indexed());
    }

    @Query("SELECT a FROM Appointment a JOIN a.staff s JOIN s.user u WHERE " + UserRepository.EMAIL_IS
        + " AND a.hospital.id = :hospitalId")
    List<Appointment> findByStaffEmailEntryAndHospitalId(@Param("email") String email,
                                                         @Param("emailEntries") java.util.Collection<String> emailEntries,
                                                         @Param("indexed") boolean indexed,
                                                         @Param("hospitalId") UUID hospitalId);

    default List<Appointment> findByStaffEmailAndHospitalId(String email, UUID hospitalId) {
        return findByStaffEmailEntryAndHospitalId(email, UserSearchIndex.emailEntries(email),
            UserSearchIndex.indexed(), hospitalId);
    }

    @Query("SELECT a FROM Appointment a WHERE a.staff.id = :id")
    List<Appointment> findByStaffId(@Param("id") UUID id);

    @Query("SELECT a FROM Appointment a WHERE a.staff.user.id" + StaffRepository.PERSON + " AND a.hospital.id = :hospitalId")
    List<Appointment> findByStaffIdAndHospitalId(@Param("staffId") UUID id, @Param("hospitalId") UUID hospitalId);

    List<Appointment> findByPatient_Id(UUID patientId);

    List<Appointment> findByStaff_Id(UUID staffId); // ✅ Fixed

    List<Appointment> findByHospital_Id(UUID hospitalId);

    List<Appointment> findByAppointmentDateBetween(LocalDate startDate, LocalDate endDate);

    long countByAppointmentDateBetween(LocalDate startDate, LocalDate endDate);

    List<Appointment> findByPatient_IdAndAppointmentDateAfter(UUID patientId, LocalDate date);


    /** The clinician's visits of the day at {@code hospitalId}, under any of their records: for their lists. */
    @Query("SELECT a FROM Appointment a WHERE a.staff.user.id" + StaffRepository.PERSON
            + " AND a.hospital.id = :hospitalId AND a.appointmentDate = :date")
    List<Appointment> findOfPersonAtHospitalOn(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId,
                                               @Param("date") LocalDate date);

    /**
     * The same at the record's own hospital, for {@code ClinicianBookings} alone: with
     * {@link #findOfSamePersonElsewhere}, the two halves of when the person is taken.
     */
    @org.springframework.data.jpa.repository.Query("SELECT a FROM Appointment a WHERE a.staff.user.id" + StaffRepository.PERSON
            + " AND a.hospital.id = (SELECT own.hospital.id FROM Staff own WHERE own.id = :staffId)"
            + " AND a.appointmentDate = :date")
    List<Appointment> findByStaff_IdAndAppointmentDate(
        @org.springframework.data.repository.query.Param("staffId") UUID staffId,
        @org.springframework.data.repository.query.Param("date") LocalDate date); // ✅ Fixed

    /**
     * Review of #1788: what the same person is booked for under their other staff records, in a period:
     * {@code [id, day, start, end, status, its hospital, the hospital of staffId]}. For {@code ClinicianBookings} alone,
     * which keeps only the time: the rows are of other hospitals, and no patient of theirs is read.
     */
    @Query("SELECT a.id, a.appointmentDate, a.startTime, a.endTime, a.status, there, own.hospital"
        + " FROM Appointment a JOIN a.hospital there, Staff own"
        + " WHERE own.id = :staffId AND a.staff.user = own.user AND a.hospital <> own.hospital"
        + " AND a.appointmentDate BETWEEN :from AND :to")
    List<Object[]> findOfSamePersonElsewhere(@Param("staffId") UUID staffId, @Param("from") LocalDate from,
                                             @Param("to") LocalDate to);

    /** QA r111 P3-01: the practitioner's visits still to come, in the statuses a deactivation hands over. */
    /**
     * QA r111 P3-01 (review of #1732): flags the practitioner's open future visits « à réaffecter » in one
     * statement that writes only the two flag columns, on the rows as they are when it runs. A visit cancelled
     * meanwhile is no longer open and is left alone, and no other column is written back from an older copy.
     * It bumps the optimistic version, so an edit that read the visit before fails instead of clearing the flag.
     */
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true)
    @Query("UPDATE Appointment a SET a.needsReassignment = true, a.reassignmentFlaggedAt = :flaggedAt,"
        + " a.version = a.version + 1"
        + " WHERE a.staff.id = :staffId AND a.hospital.id = :hospitalId AND a.status IN :statuses"
        + " AND a.needsReassignment = false" + UPCOMING)
    int flagForReassignment(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId,
                            @Param("today") java.time.LocalDate today,
                            @Param("nowTime") java.time.LocalTime nowTime,
                            @Param("statuses") java.util.Collection<com.example.hms.enums.AppointmentStatus> statuses,
                            @Param("flaggedAt") java.time.LocalDateTime flaggedAt);

    /**
     * Review of #1732, round 13: a visit is still to come when its day is after today, or it is today and has not
     * started yet, both at the hospital's wall clock. The deactivation preview, the flagging and reception's list
     * all use this one rule, so a visit whose time has passed is neither handed over nor left in the list.
     */
    String UPCOMING = " AND (a.appointmentDate > :today OR (a.appointmentDate = :today AND (a.startTime IS NULL OR a.startTime >= :nowTime)))";

    /** QA r111 P3-01: the practitioner's open visits still to come (round 13: not ones already started today). */
    @Query("SELECT a FROM Appointment a WHERE a.staff.id = :staffId AND a.hospital.id = :hospitalId"
        + " AND a.status IN :statuses" + UPCOMING + " ORDER BY a.appointmentDate ASC, a.startTime ASC, a.id ASC")
    List<Appointment> findUpcomingForStaff(@Param("staffId") UUID staffId, @Param("hospitalId") UUID hospitalId,
                                           @Param("today") LocalDate today,
                                           @Param("nowTime") java.time.LocalTime nowTime,
                                           @Param("statuses") Collection<com.example.hms.enums.AppointmentStatus> statuses);

    /**
     * Review of #1732: the practitioner of the visit {@code a} (joined as {@code s}, {@code u}, {@code asg}) can no
     * longer take it at the visit's hospital: the staff record is off, its account disabled or deleted, its
     * assignment retired, or the record moved to another hospital. The rule of {@code StaffRepository
     * .isActivePractitionerNow}, read for every row.
     */
    String PRACTITIONER_GONE = " (s.active = false OR (u IS NOT NULL AND (u.isActive = false OR u.isDeleted = true))"
        + " OR (asg IS NOT NULL AND asg.active = false) OR s.hospital.id <> a.hospital.id)";

    /**
     * QA r111 P3-01: reception's "to reassign" list for one hospital, earliest first, visits still to come only
     * (round 13: one whose time has passed leaves the list). The id breaks ties (review of #1732, round 12): two
     * practitioners' visits at the same time would otherwise sort differently from one page to the next.
     *
     * <p>Review of #1732: a visit is listed when its practitioner is gone, flagged by a deactivation or not (rows
     * from before this list existed were never flagged). R112-11: the flag alone no longer lists a visit, so one
     * whose practitioner serves here again, or that another practitioner took, leaves the list.
     */
    @Query(value = "SELECT a FROM Appointment a JOIN a.staff s LEFT JOIN s.user u LEFT JOIN s.assignment asg"
        + " WHERE a.hospital.id = :hospitalId AND a.status IN :statuses"
        + " AND" + PRACTITIONER_GONE + UPCOMING
        + " ORDER BY a.appointmentDate ASC, a.startTime ASC, a.id ASC",
        countQuery = "SELECT COUNT(a) FROM Appointment a JOIN a.staff s LEFT JOIN s.user u LEFT JOIN s.assignment asg"
            + " WHERE a.hospital.id = :hospitalId AND a.status IN :statuses"
            + " AND" + PRACTITIONER_GONE + UPCOMING)
    org.springframework.data.domain.Page<Appointment> findToReassign(
        @Param("hospitalId") UUID hospitalId,
        @Param("statuses") Collection<com.example.hms.enums.AppointmentStatus> statuses,
        @Param("today") LocalDate today, @Param("nowTime") java.time.LocalTime nowTime,
        org.springframework.data.domain.Pageable pageable);

    @org.springframework.data.jpa.repository.Query("SELECT a FROM Appointment a WHERE a.staff.user.id" + StaffRepository.PERSON
            + " AND a.hospital.id = :hospitalId")
    List<Appointment> findByHospital_IdAndStaff_Id(
        @org.springframework.data.repository.query.Param("hospitalId") UUID hospitalId,
        @org.springframework.data.repository.query.Param("staffId") UUID staffId); // ✅ Fixed

    List<Appointment> findByHospital_IdAndPatient_Id(UUID hospitalId, UUID patientId);

    /**
     * FHIR Appointment search (Tier 2 item 43): newest first, capped by the
     * caller. The graph pre-fetches what the mapper renders — with
     * open-in-view=false a lazy walk after the transaction is a
     * LazyInitializationException, and inside one it is N+1.
     */
    @org.springframework.data.jpa.repository.EntityGraph(
        attributePaths = {"patient", "staff", "staff.user", "hospital"})
    org.springframework.data.domain.Page<Appointment>
        findByHospital_IdAndPatient_IdOrderByAppointmentDateDescStartTimeDesc(
            UUID hospitalId, UUID patientId, org.springframework.data.domain.Pageable pageable);

    List<Appointment> findByCreatedBy_Id(UUID userId);

    List<Appointment> findByHospital_IdAndCreatedBy_Id(UUID hospitalId, UUID userId);

    List<Appointment> findByHospital_IdOrderByAppointmentDateDesc(UUID hospitalId);
    List<Appointment> findAllByHospitalIdIn(Set<UUID> allowedHospitals);

    List<Appointment> findByHospital_IdAndAppointmentDate(UUID hospitalId, LocalDate appointmentDate);

    /**
     * Returns all appointments with DISTINCT applied at the JPQL level.
     * This guards against Hibernate "More than one row with the given identifier" errors
     * that can occur when a joined association (e.g. Staff) appears in multiple result rows.
     */
    @Query("SELECT DISTINCT a FROM Appointment a")
    List<Appointment> findAllDistinct();

    /**
     * Hospital-scoped date-range slice used by the Cadence calendar grid.
     * Backed by the existing index on hospital + appointment_date.
     */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff"})
    java.util.List<com.example.hms.model.Appointment> findByHospital_IdAndAppointmentDateBetween(
        java.util.UUID hospitalId, java.time.LocalDate startDate, java.time.LocalDate endDate);

    /** Same range query, additionally filtered by provider. */
    @org.springframework.data.jpa.repository.EntityGraph(attributePaths = {"patient", "staff"})
    @org.springframework.data.jpa.repository.Query("SELECT a FROM Appointment a WHERE a.staff.user.id" + StaffRepository.PERSON
            + " AND a.hospital.id = :hospitalId AND a.appointmentDate BETWEEN :startDate AND :endDate")
    java.util.List<com.example.hms.model.Appointment> findByHospital_IdAndStaff_IdAndAppointmentDateBetween(
        @org.springframework.data.repository.query.Param("hospitalId") java.util.UUID hospitalId,
        @org.springframework.data.repository.query.Param("staffId") java.util.UUID staffId,
        @org.springframework.data.repository.query.Param("startDate") java.time.LocalDate startDate,
        @org.springframework.data.repository.query.Param("endDate") java.time.LocalDate endDate);

    /**
     * Reminder-sweep feed (P1 #7): un-reminded appointments in the given
     * date range and statuses. Unscoped by design — the sweep is a system
     * actor covering every hospital. The exact "next N hours" window is
     * narrowed in Java because appointment date and start time are
     * separate columns. EntityGraph pulls what the reminder needs:
     * patient (+user for the in-app push), staff, hospital.
     *
     * <p>Tier 2 item 29 added the {@code deceasedAt IS NULL} clause. This
     * sweep selected purely on appointment state, so a patient who died last
     * week still had their follow-up reminder texted to the family. The
     * predicate is a column on the patient rather than a join to the death
     * record precisely so it stays cheap enough to belong here.
     */
    @org.springframework.data.jpa.repository.EntityGraph(
        attributePaths = {"patient", "patient.user", "staff", "staff.user", "hospital"})
    @org.springframework.data.jpa.repository.Query(
        "SELECT a FROM Appointment a WHERE a.reminderSentAt IS NULL "
        + "AND a.status IN :statuses "
        + "AND a.patient.deceasedAt IS NULL "
        + "AND a.appointmentDate BETWEEN :fromDate AND :toDate")
    java.util.List<com.example.hms.model.Appointment> findAwaitingReminder(
        @org.springframework.data.repository.query.Param("statuses")
        java.util.Collection<com.example.hms.enums.AppointmentStatus> statuses,
        @org.springframework.data.repository.query.Param("fromDate") java.time.LocalDate fromDate,
        @org.springframework.data.repository.query.Param("toDate") java.time.LocalDate toDate);

    /** E8 #48 — appointments of this patient here inside the lookback/lookahead window. */
    List<Appointment> findByPatient_IdAndHospital_IdAndAppointmentDateBetween(
        UUID patientId, UUID hospitalId, LocalDate from, LocalDate to);

    /** QA D936: serialises two check-ins of one appointment (row lock until the transaction ends). */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @org.springframework.data.jpa.repository.Query("SELECT a FROM Appointment a WHERE a.id = :id")
    java.util.Optional<Appointment> lockById(@org.springframework.data.repository.query.Param("id") java.util.UUID id);

    /** QA CX-002: appointments per department, by the database. */
    @org.springframework.data.jpa.repository.Query("SELECT a.department.id AS ownerId, COUNT(a) AS total FROM Appointment a "
        + "WHERE a.department IS NOT NULL AND (:hospitalId IS NULL OR a.hospital.id = :hospitalId) GROUP BY a.department.id")
    java.util.List<PlatformCountRows.IdCount> countPerDepartment(@org.springframework.data.repository.query.Param("hospitalId") java.util.UUID hospitalId);

    /** QA CX-002: appointments per hospital, by the database. */
    @org.springframework.data.jpa.repository.Query("SELECT a.hospital.id AS ownerId, COUNT(a) AS total FROM Appointment a "
        + "WHERE a.hospital IS NOT NULL AND (:hospitalId IS NULL OR a.hospital.id = :hospitalId) GROUP BY a.hospital.id")
    java.util.List<PlatformCountRows.IdCount> countPerHospital(@org.springframework.data.repository.query.Param("hospitalId") java.util.UUID hospitalId);

    /** The analytics' appointment total: one hospital's, or with a null hospital the platform's. */
    @org.springframework.data.jpa.repository.Query("SELECT COUNT(a) FROM Appointment a WHERE (:hospitalId IS NULL OR a.hospital.id = :hospitalId)")
    long countForAnalytics(@org.springframework.data.repository.query.Param("hospitalId") java.util.UUID hospitalId);

    /** QA CX-002: appointments per status, by the database. */
    @org.springframework.data.jpa.repository.Query("SELECT CAST(a.status AS string) AS label, COUNT(a) AS total FROM Appointment a "
        + "WHERE (:hospitalId IS NULL OR a.hospital.id = :hospitalId) GROUP BY a.status")
    java.util.List<PlatformCountRows.StatusCount> countPerStatus(@org.springframework.data.repository.query.Param("hospitalId") java.util.UUID hospitalId);

    /** QA CX-002: appointments per day of a window, both ends included. */
    @org.springframework.data.jpa.repository.Query("SELECT a.appointmentDate AS day, COUNT(a) AS total FROM Appointment a "
        + "WHERE a.appointmentDate BETWEEN :from AND :to AND (:hospitalId IS NULL OR a.hospital.id = :hospitalId) GROUP BY a.appointmentDate")
    java.util.List<PlatformCountRows.DayCount> countPerDay(
        @org.springframework.data.repository.query.Param("from") java.time.LocalDate from,
        @org.springframework.data.repository.query.Param("to") java.time.LocalDate to,
        @org.springframework.data.repository.query.Param("hospitalId") java.util.UUID hospitalId);
}
