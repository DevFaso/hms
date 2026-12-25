package com.example.hms.enums;

/**
 * A data check of the watch agents: a rule the saved records must always keep, read on a schedule and never on a
 * person's request. A request can succeed and leave a wrong record; these read the records themselves.
 *
 * <p>Every check is one {@code SELECT} that names the record and its hospital by id and nothing else, reads at most
 * {@link #cap()} records, and is bounded: by {@code :since} (the start of the period read) or, where it says so, by a
 * set that is small by nature. A check bounded by a period reads the latest first, so its cap stops the read through
 * the period's index instead of walking every row. {@code :overdue} is the time before which a message should have
 * left. Nothing is ever corrected. {@code WatchDataCheckGuardTest} holds every check to this.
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
        "d.id, d.hospitalId");

    /** The most records one check reads in a round. One more is asked for, only to say that there are more. */
    public static final int CAP = 50;

    private static final String ROW = "SELECT new com.example.hms.service.watch.WatchDataCheckRow(";

    private final WatchAgentName agent;
    private final String onlyWhere;
    private final String query;

    WatchDataCheck(WatchAgentName agent, String fromAndWhere, String recordAndHospital) {
        this(agent, null, fromAndWhere, recordAndHospital);
    }

    WatchDataCheck(WatchAgentName agent, String onlyWhere, String fromAndWhere, String recordAndHospital) {
        this.agent = agent;
        this.onlyWhere = onlyWhere;
        this.query = ROW + recordAndHospital + ") " + fromAndWhere;
    }

    /** The agent whose card shows it. */
    public WatchAgentName agent() {
        return agent;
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
