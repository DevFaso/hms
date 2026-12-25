package com.example.hms.enums;

/**
 * A data check of the watch agents: a rule the saved records must always keep, read on a schedule and never on a
 * person's request. A request can succeed and leave a wrong record; these read the records themselves.
 *
 * <p>Every check is one {@code SELECT} that names the record and its hospital by id and nothing else, reads at most
 * {@link #cap()} records, and is bounded: by {@code :since} (the start of the period read) or, where it says so, by a
 * set that is small by nature. A check bounded by a period reads the latest first, so its cap stops the read through
 * the period's index instead of walking every row. {@code :overdue} is the time before which a message should have
 * left, {@code :reviewDue} the time before which a closed till should have been reviewed, {@code :codeExpired} the
 * time before which an invitation's code was sent for it to be dead now, {@code :dayAhead} and {@code :tomorrow} a day
 * ahead. Nothing is ever corrected.
 * {@code WatchDataCheckGuardTest} holds every check to this.
 *
 * <p>A check that picks one record of a pair ranks the pair by the column its period reads: ranked by another one, a
 * record written today with a date typed in the past is the earlier of the pair, and the pair is not seen.
 *
 * <p>Most checks find wrong records. A few are {@linkplain Kind#INFORMATION information}: records that are as the
 * product allows, which somebody should still know of. The page never counts those as wrong.
 */
public enum WatchDataCheck {

    /**
     * An issued invoice with lines whose total is not the sum of its lines less its standing discounts, waivers and
     * credit notes. An invoice with no line keeps a typed total and is not read. Invoices written in the period, through
     * the index V778 built.
     */
    INVOICE_TOTAL_NOT_ITS_LINES(WatchAgentName.BILLING,
        "FROM BillingInvoice i WHERE i.updatedAt >= :since "
            + "AND i.status IN (com.example.hms.enums.InvoiceStatus.SENT, com.example.hms.enums.InvoiceStatus.PARTIALLY_PAID, "
            + "com.example.hms.enums.InvoiceStatus.PAID) "
            + "AND EXISTS (SELECT 1 FROM InvoiceItem l WHERE l.billingInvoice = i) "
            + "AND i.totalAmount <> (SELECT COALESCE(SUM(l.totalPrice), 0) FROM InvoiceItem l WHERE l.billingInvoice = i) "
            + "- (SELECT COALESCE(SUM(a.amount), 0) FROM InvoiceAdjustment a WHERE a.invoice = i AND a.reversedAt IS NULL) "
            + "ORDER BY i.updatedAt DESC, i.id",
        "i.id, i.hospital.id"),

    /** An invoice on which more was refunded than was ever received. Invoices written in the period (V778). */
    INVOICE_REFUNDED_ABOVE_RECEIVED(WatchAgentName.BILLING,
        "FROM BillingInvoice i WHERE i.updatedAt >= :since AND i.amountRefunded > i.amountPaid "
            + "ORDER BY i.updatedAt DESC, i.id",
        "i.id, i.hospital.id"),

    /** A transfusion whose recorded volume is above the volume of its bag. Transfusions started in the period (V775). */
    TRANSFUSED_ABOVE_THE_BAG(WatchAgentName.BLOOD_BANK,
        "FROM TransfusionAdministration t JOIN t.bloodUnit u WHERE t.startedAt >= :since "
            + "AND t.volumeTransfusedMl > u.volumeMl ORDER BY t.startedAt DESC, t.id",
        "t.id, t.hospital.id"),

    /**
     * A quality control run kept as accepted although what is stored on it rejects it: it is flagged beyond 3 SD of its
     * target, or it names a Westgard rule that rejects (1-3s, 2-2s, R-4s, 4-1s; 1-2s is a warning). Both are refused when
     * a run is recorded, so one found was written round that rule. A run with no target carries neither and is never
     * reported: accepting it is the operator's decision. Runs dated in the period.
     */
    QC_ACCEPTED_AGAINST_ITS_OWN_RULE(WatchAgentName.LAB,
        "FROM LabQcEvent q WHERE q.recordedAt >= :since AND q.passed = true "
            + "AND (q.sdFlag = 'OUTSIDE_3SD' OR q.westgardRule IN ('1_3S', '2_2S', 'R_4S', '4_1S')) "
            + "ORDER BY q.recordedAt DESC, q.id",
        "q.id, q.hospitalId"),

    /**
     * A discharged stay whose discharge time is before its admission time. Stays recorded in the period, through the
     * index on when a stay was recorded (V91): the admission time itself has no index.
     */
    DISCHARGED_BEFORE_ADMITTED(WatchAgentName.STAYS,
        "FROM Admission a WHERE a.createdAt >= :since "
            + "AND a.status = com.example.hms.enums.AdmissionStatus.DISCHARGED "
            + "AND a.actualDischargeDateTime < a.admissionDateTime ORDER BY a.createdAt DESC, a.id",
        "a.id, a.hospital.id"),

    /**
     * A second open stay of one patient at one hospital: of each pair, the one recorded later, when it was recorded in
     * the period (V91). The pair is ranked by when its stays were recorded, the column the period reads, and never by
     * the admission time: that one can be typed in the past, which would make the stay just recorded the earlier of
     * the pair and leave the pair unseen. The database refuses such a pair (V771) except where that index could not be
     * built.
     */
    TWO_OPEN_STAYS(WatchAgentName.STAYS,
        "FROM Admission a WHERE a.createdAt >= :since AND a.status IN (com.example.hms.enums.AdmissionStatus.PENDING, "
            + "com.example.hms.enums.AdmissionStatus.ACTIVE, com.example.hms.enums.AdmissionStatus.ON_LEAVE, "
            + "com.example.hms.enums.AdmissionStatus.AWAITING_DISCHARGE) "
            + "AND EXISTS (SELECT 1 FROM Admission b WHERE b.patient = a.patient AND b.hospital = a.hospital "
            + "AND b.id <> a.id AND b.status IN (com.example.hms.enums.AdmissionStatus.PENDING, "
            + "com.example.hms.enums.AdmissionStatus.ACTIVE, com.example.hms.enums.AdmissionStatus.ON_LEAVE, "
            + "com.example.hms.enums.AdmissionStatus.AWAITING_DISCHARGE) "
            + "AND (b.createdAt < a.createdAt OR (b.createdAt = a.createdAt AND b.id < a.id))) "
            + "ORDER BY a.createdAt DESC, a.id",
        "a.id, a.hospital.id"),

    /**
     * A medicine whose stock on hand at a pharmacy is below zero. Reads every stock summary, one row per medicine and
     * pharmacy, whenever it was last written: a stock that went below zero long ago and was left so is as wrong today,
     * and must not leave the page because it is old.
     */
    STOCK_BELOW_ZERO(WatchAgentName.PHARMACY,
        "FROM InventoryItem s JOIN s.pharmacy p WHERE s.quantityOnHand < 0 ORDER BY s.id",
        "s.id, p.hospital.id"),

    /**
     * A message to a patient still waiting to be sent more than 15 minutes after it was due. Messages due in the
     * period, through the dispatch index (status, next attempt). Not read where the sending of patient messages is
     * switched off: nothing is sent there, so every message waits, and none of them is a finding.
     */
    MESSAGE_NOT_SENT(WatchAgentName.MESSAGES, "app.patient-notifications.enabled",
        "FROM PatientNotificationDelivery d WHERE d.status IN (com.example.hms.enums.NotificationDeliveryStatus.PENDING, "
            + "com.example.hms.enums.NotificationDeliveryStatus.RETRYING) "
            + "AND d.nextAttemptAt >= :since AND d.nextAttemptAt < :overdue ORDER BY d.nextAttemptAt DESC, d.id",
        "d.id, d.hospitalId"),

    /**
     * A bag that was hung at the bedside and that the stock still offers: on hand, reserved for a request, or returned
     * as unused. A bag cannot be given twice: the database refuses a second transfusion of one bag (V134). This reads
     * the step before, the bag that could be sent to a ward again. A bag being given stays « issued » until its
     * transfusion ends and is not reported. Transfusions started in the period (V775).
     */
    BLOOD_UNIT_GIVEN_YET_IN_STOCK(WatchAgentName.BLOOD_BANK,
        "FROM TransfusionAdministration t JOIN t.bloodUnit u WHERE t.startedAt >= :since "
            + "AND u.status IN (com.example.hms.enums.BloodUnitStatus.AVAILABLE, "
            + "com.example.hms.enums.BloodUnitStatus.CROSSMATCHED, com.example.hms.enums.BloodUnitStatus.RETURNED) "
            + "ORDER BY t.startedAt DESC, t.id",
        "t.id, t.hospital.id"),

    /**
     * A bag hung at the bedside on a crossmatch that no longer stood: the result was marked (the patient's group was
     * corrected, or a later screen found antibodies) before the transfusion started. As at the bedside, a bag let out
     * by an emergency release made once the result was marked is not reported: that release was decided knowing it. A
     * mark put after the bag was hung is not a finding, and a crossmatch done again clears the mark: one redone since
     * is not seen. Transfusions started in the period (V775).
     */
    CROSSMATCH_USED_AFTER_INVALIDATED(WatchAgentName.BLOOD_BANK,
        "FROM TransfusionAdministration t WHERE t.startedAt >= :since "
            + "AND EXISTS (SELECT 1 FROM TransfusionCrossmatch c WHERE c.request = t.request AND c.bloodUnit = t.bloodUnit "
            + "AND c.invalidatedAt IS NOT NULL AND c.invalidatedAt <= t.startedAt "
            + "AND NOT EXISTS (SELECT 1 FROM EmergencyBloodRelease e WHERE e.request = t.request "
            + "AND e.bloodUnit = t.bloodUnit AND e.issuedAt >= c.invalidatedAt)) ORDER BY t.startedAt DESC, t.id",
        "t.id, t.hospital.id"),

    /**
     * A dose recorded as given with no time of giving. Every path that records a dose as given saves its time, so one
     * found is a record no path writes. Doses due in the period, through the index on when a dose is due. A dose held,
     * refused or missed is not read.
     */
    DOSE_GIVEN_WITHOUT_TIME(WatchAgentName.STAYS,
        "FROM MedicationAdministrationRecord m WHERE m.scheduledTime >= :since "
            + "AND m.status = com.example.hms.enums.MedicationAdministrationStatus.GIVEN "
            + "AND m.administeredAt IS NULL ORDER BY m.scheduledTime DESC, m.id",
        "m.id, m.hospital.id"),

    /**
     * Information: a dose recorded as given with nobody named as having given it. The product accepts it: the giver is
     * the staff record of the account at that hospital, and the dose is saved without one when the account has none
     * there. Nothing is wrong with the dose; it usually points at a nurse's account with no staff record at that
     * hospital. Doses due in the period, through the index on when a dose is due.
     */
    DOSE_GIVEN_WITHOUT_GIVER(WatchAgentName.STAYS, Kind.INFORMATION,
        "FROM MedicationAdministrationRecord m WHERE m.scheduledTime >= :since "
            + "AND m.status = com.example.hms.enums.MedicationAdministrationStatus.GIVEN "
            + "AND m.administeredByStaff IS NULL ORDER BY m.scheduledTime DESC, m.id",
        "m.id, m.hospital.id"),

    /**
     * A person no longer active for new work who still has work left at their hospital: a free slot to come, an active
     * weekly template, a scheduled shift, or an open visit not yet flagged for reassignment. It is the product's own
     * rule ({@code StaffRepository.findNoLongerActiveWithWorkLeft}): « no longer active » is the staff record off, its
     * account off or deleted, or its assignment off, and a deactivation hands that work over at once, with a catch-up
     * every six hours for the paths that skipped it. That rule lists candidates widely (from yesterday on) and the
     * hand-over then decides with the hospital's own clock; a shift already started when its holder was switched off, a
     * slot of this morning or a visit of today nobody closed stay as they are, and are no fault. So only work certainly
     * still to come is read here: a shift or a visit dated tomorrow or later, a slot starting more than a day from now
     * ({@code :tomorrow}, {@code :dayAhead}), an active template. One found is work neither the hand-over nor its
     * catch-up has taken. Work left for later the same day is not seen. A person switched off whose work was handed
     * over is as it should be and is not reported; nor is an invitation still waiting with no work planned. Reads the
     * staff records that are off, whenever they were switched off.
     */
    STAFF_GONE_WITH_WORK_LEFT(WatchAgentName.SIGN_IN,
        "FROM Staff s LEFT JOIN s.user u LEFT JOIN s.assignment g "
            + "WHERE (s.active = false OR (u IS NOT NULL AND (u.isActive = false OR u.isDeleted = true)) "
            + "OR (g IS NOT NULL AND g.active = false)) "
            + "AND (EXISTS (SELECT 1 FROM AppointmentSlot l WHERE l.staff.id = s.id AND l.hospital.id = s.hospital.id "
            + "AND l.startAt > :dayAhead AND l.status IN (com.example.hms.enums.SlotStatus.OPEN, "
            + "com.example.hms.enums.SlotStatus.HELD)) "
            + "OR EXISTS (SELECT 1 FROM SessionTemplate t WHERE t.staff.id = s.id AND t.hospital.id = s.hospital.id "
            + "AND t.active = true) "
            + "OR EXISTS (SELECT 1 FROM StaffShift h WHERE h.staff.id = s.id AND h.hospital.id = s.hospital.id "
            + "AND h.status = com.example.hms.enums.StaffShiftStatus.SCHEDULED AND h.shiftDate >= :tomorrow) "
            + "OR EXISTS (SELECT 1 FROM Appointment a WHERE a.staff.id = s.id AND a.hospital.id = s.hospital.id "
            + "AND a.needsReassignment = false AND a.status IN (com.example.hms.enums.AppointmentStatus.SCHEDULED, "
            + "com.example.hms.enums.AppointmentStatus.CONFIRMED, com.example.hms.enums.AppointmentStatus.PENDING, "
            + "com.example.hms.enums.AppointmentStatus.RESCHEDULED) AND a.appointmentDate >= :tomorrow)) "
            + "ORDER BY s.id",
        "s.id, s.hospital.id"),

    /**
     * A till closed with a difference between what was counted and what its payments say, in the count of its last
     * closing, and still not reviewed long after ({@code :reviewDue}, 48 hours unless set). A till closed lately waits
     * for its review as it should and is not read; a reviewed one is not either. Tills closed in the period.
     */
    TILL_DIFFERENCE_NOT_REVIEWED(WatchAgentName.BILLING,
        "FROM CashSession c WHERE c.closedAt >= :since AND c.closedAt < :reviewDue "
            + "AND c.status = com.example.hms.enums.CashSessionStatus.CLOSED "
            + "AND EXISTS (SELECT 1 FROM CashSessionCount k WHERE k.sessionId = c.id AND k.closeRound = c.closeRound "
            + "AND k.difference <> 0) ORDER BY c.closedAt DESC, c.id",
        "c.id, c.hospitalId"),

    /**
     * A fill that gives more than it was asked for, or more than its whole prescription allows. The second is compared
     * only where both are counted in the same unit (the fill's own unit, or its count in the order's unit when the
     * order is written in packs), and with one unit of margin: a fill may round what is left up to a whole unit. What
     * several fills give together is not added up. The prescription is read as it is today: nothing stored says what
     * it allowed when the fill was made, so a fill within an order that was reduced afterwards is reported. A cancelled fill is not read. Fills recorded in the period.
     */
    DISPENSED_ABOVE_PRESCRIBED(WatchAgentName.PHARMACY,
        "FROM Dispense d JOIN d.pharmacy p JOIN d.prescription x WHERE d.createdAt >= :since "
            + "AND d.status <> com.example.hms.enums.DispenseStatus.CANCELLED "
            + "AND (d.quantityDispensed > d.quantityRequested OR (x.quantity IS NOT NULL "
            + "AND ((d.orderQuantity IS NULL AND d.unit = x.quantityUnit "
            + "AND d.quantityDispensed >= x.quantity * (1 + x.refillsUsed) + 1) "
            + "OR (d.orderQuantity IS NOT NULL AND d.orderUnit = x.quantityUnit "
            + "AND d.orderQuantity >= x.quantity * (1 + x.refillsUsed) + 1)))) ORDER BY d.createdAt DESC, d.id",
        "d.id, p.hospital.id"),

    /**
     * A rejected control run after which a result of the same test at the same laboratory was released with no recorded
     * override, before any accepted run of the same control level. It is the rule the release of a result asks
     * ({@code LabQcReleaseGate}), read afterwards: the run is the record named. Like the gate, it knows the test and
     * the laboratory (the performing hospital, else the ordering one) and not the instrument, which a result does not
     * carry; a culture or a test with an expected answer takes no control and is not read. A run that could not be
     * judged (recorded with no target) is neither a rejected run nor an accepted one, here as for the gate. Which of
     * two runs is the later one is decided as the gate decides it: by the time recorded, then by when the row was
     * created, so an accepted rerun given the same time as the rejected run clears it. Only orders
     * recorded in the period are looked at, through their index. Runs dated in the period. The costliest of the
     * checks: about two seconds on a heavy synthetic load, under the ten the runner allows.
     */
    RESULT_RELEASED_AFTER_REJECTED_QC(WatchAgentName.LAB,
        "FROM LabQcEvent q WHERE q.recordedAt >= :since AND q.passed = false AND q.evaluable = true "
            + "AND EXISTS (SELECT 1 FROM LabResult r JOIN r.labOrder o JOIN o.labTestDefinition d "
            + "WHERE d = q.testDefinition AND o.createdAt >= :since "
            + "AND COALESCE(o.performingHospital.id, o.hospital.id) = q.hospitalId "
            + "AND d.culture = false AND (d.expectedResult IS NULL OR TRIM(d.expectedResult) = '') "
            + "AND r.released = true AND r.releasedAt > q.recordedAt AND r.qcOverrideReason IS NULL "
            + "AND NOT EXISTS (SELECT 1 FROM LabQcEvent n WHERE n.hospitalId = q.hospitalId "
            + "AND n.testDefinition = q.testDefinition AND n.qcLevel = q.qcLevel AND n.passed = true AND n.evaluable = true "
            + "AND (n.recordedAt > q.recordedAt OR (n.recordedAt = q.recordedAt AND n.createdAt > q.createdAt)) "
            + "AND n.recordedAt <= r.releasedAt)) ORDER BY q.recordedAt DESC, q.id",
        "q.id, q.hospitalId"),

    /**
     * An activation SMS the provider accepted and the operator then reported as impossible to deliver, for an invitation
     * still waiting on the code that SMS carried: the product holds it as sent, and the person waits for a code that
     * did not arrive. Not read: an invitation already active or withdrawn, one given a newer code since, one whose
     * later SMS was accepted, and one dealt with since (code shown at the desk, account activated). The record named is
     * the delivery receipt. SMS accepted in the period, through the receipts' index (state, accepted).
     */
    ACTIVATION_SMS_NOT_DELIVERED(WatchAgentName.SIGN_IN,
        "FROM SmsDeliveryReceipt r WHERE r.acceptedAt >= :since AND r.purpose = 'ACTIVATION' "
            + "AND r.state = com.example.hms.enums.platform.SmsDeliveryState.DELIVERY_IMPOSSIBLE "
            + "AND EXISTS (SELECT 1 FROM UserRoleHospitalAssignment a WHERE a.id = r.assignmentId AND a.active = false "
            + "AND a.confirmationCode IS NOT NULL AND a.confirmationSentAt <= r.acceptedAt) "
            + "AND NOT EXISTS (SELECT 1 FROM SmsDeliveryReceipt n WHERE n.assignmentId = r.assignmentId "
            + "AND n.purpose = 'ACTIVATION' AND n.acceptedAt > r.acceptedAt) "
            + "AND NOT EXISTS (SELECT 1 FROM ActivationDeliveryState d WHERE d.assignmentId = r.assignmentId "
            + "AND d.resolvedAt >= r.acceptedAt) ORDER BY r.acceptedAt DESC, r.id",
        "r.id, r.hospitalId"),

    /**
     * Information: a staff invitation still waiting although its code is dead ({@code :codeExpired}: sent longer ago
     * than the life the assignment service gives a code, read from its own constant). Nothing is wrong with the record; the person cannot start until a new code is sent.
     * Patients' invitations are not read: many are never taken up. Codes sent in the period.
     */
    INVITATION_PAST_ITS_CODE(WatchAgentName.SIGN_IN, Kind.INFORMATION,
        "FROM UserRoleHospitalAssignment a JOIN a.role g WHERE a.confirmationSentAt >= :since "
            + "AND a.confirmationSentAt < :codeExpired AND a.active = false AND a.confirmationCode IS NOT NULL "
            + "AND a.confirmationVerifiedAt IS NULL AND UPPER(g.code) NOT IN ('PATIENT', 'ROLE_PATIENT') "
            + "ORDER BY a.confirmationSentAt DESC, a.id",
        "a.id, a.hospital.id"),

    /**
     * Information: an active medicine of the catalogue that records no strength. It can be prescribed and given; the
     * strength check cannot decide anything for it. Reads the whole catalogue, a list of medicines and not of events.
     */
    MEDICINE_WITHOUT_STRENGTH(WatchAgentName.PHARMACY, Kind.INFORMATION,
        "FROM MedicationCatalogItem m WHERE m.active = true AND (m.strength IS NULL OR TRIM(m.strength) = '') "
            + "ORDER BY m.id",
        "m.id, m.hospital.id");

    /** What a record found means. */
    public enum Kind {
        /** The record breaks a rule: it is wrong. */
        WRONG,
        /** The record is as the product allows, and somebody should know of it. Never counted as wrong. */
        INFORMATION
    }

    /** The most records one check reads in a round. One more is asked for, only to say that there are more. */
    public static final int CAP = 50;

    private static final String ROW = "SELECT new com.example.hms.service.watch.WatchDataCheckRow(";

    private final WatchAgentName agent;
    private final Kind kind;
    private final String onlyWhere;
    private final String query;

    WatchDataCheck(WatchAgentName agent, String fromAndWhere, String recordAndHospital) {
        this(agent, Kind.WRONG, null, fromAndWhere, recordAndHospital);
    }

    WatchDataCheck(WatchAgentName agent, Kind kind, String fromAndWhere, String recordAndHospital) {
        this(agent, kind, null, fromAndWhere, recordAndHospital);
    }

    WatchDataCheck(WatchAgentName agent, String onlyWhere, String fromAndWhere, String recordAndHospital) {
        this(agent, Kind.WRONG, onlyWhere, fromAndWhere, recordAndHospital);
    }

    WatchDataCheck(WatchAgentName agent, Kind kind, String onlyWhere, String fromAndWhere, String recordAndHospital) {
        this.agent = agent;
        this.kind = kind;
        this.onlyWhere = onlyWhere;
        this.query = ROW + recordAndHospital + ") " + fromAndWhere;
    }

    /** The agent whose card shows it. */
    public WatchAgentName agent() {
        return agent;
    }

    /** Whether a record found is wrong, or only worth knowing of. */
    public Kind kind() {
        return kind;
    }

    /**
     * The setting (true unless set) that switches on what the check reads, or null. Where it is false the check is not
     * read and says so: what it would find there is how the environment is set, not a wrong record.
     */
    public String onlyWhere() {
        return onlyWhere;
    }

    /** The whole query: it selects the record's id and its hospital's id, and nothing else. */
    public String query() {
        return query;
    }

    public int cap() {
        return CAP;
    }
}
