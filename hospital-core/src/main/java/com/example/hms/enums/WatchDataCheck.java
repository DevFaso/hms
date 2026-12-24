package com.example.hms.enums;

/**
 * A data check of the watch agents: a rule the saved records must always keep, read on a schedule and never on a
 * person's request. A request can succeed and leave a wrong record; these read the records themselves.
 *
 * <p>Every check is one {@code SELECT} that names the record and its hospital by id and nothing else, reads at most
 * {@link #cap()} records, and is bounded: by {@code :since} (the start of the period read) or, where it says so, by a
 * set that is small by nature. {@code :overdue} is the time before which a message should have left. Nothing is ever
 * corrected. {@code WatchDataCheckGuardTest} holds every check to this.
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
            + "ORDER BY i.id",
        "i.id, i.hospital.id"),

    /** An invoice on which more was refunded than was ever received. Invoices written in the period (V778). */
    INVOICE_REFUNDED_ABOVE_RECEIVED(WatchAgentName.BILLING,
        "FROM BillingInvoice i WHERE i.updatedAt >= :since AND i.amountRefunded > i.amountPaid ORDER BY i.id",
        "i.id, i.hospital.id"),

    /** A transfusion whose recorded volume is above the volume of its bag. Transfusions started in the period (V775). */
    TRANSFUSED_ABOVE_THE_BAG(WatchAgentName.BLOOD_BANK,
        "FROM TransfusionAdministration t JOIN t.bloodUnit u WHERE t.startedAt >= :since "
            + "AND t.volumeTransfusedMl > u.volumeMl ORDER BY t.id",
        "t.id, t.hospital.id"),

    /** A quality control run kept as accepted with no target mean or no target deviation. Runs dated in the period. */
    QC_ACCEPTED_WITHOUT_TARGET(WatchAgentName.LAB,
        "FROM LabQcEvent q WHERE q.recordedAt >= :since AND q.passed = true "
            + "AND (q.targetMean IS NULL OR q.targetSd IS NULL) ORDER BY q.id",
        "q.id, q.hospitalId"),

    /**
     * A discharged stay whose discharge time is before its admission time. Stays recorded in the period, through the
     * index on when a stay was recorded (V91): the admission time itself has no index.
     */
    DISCHARGED_BEFORE_ADMITTED(WatchAgentName.STAYS,
        "FROM Admission a WHERE a.createdAt >= :since "
            + "AND a.status = com.example.hms.enums.AdmissionStatus.DISCHARGED "
            + "AND a.actualDischargeDateTime < a.admissionDateTime ORDER BY a.id",
        "a.id, a.hospital.id"),

    /**
     * A second open stay of one patient at one hospital: the later one of each pair, when it was recorded in the period
     * (V91). The database refuses such a pair (V771) except where that index could not be built.
     */
    TWO_OPEN_STAYS(WatchAgentName.STAYS,
        "FROM Admission a WHERE a.createdAt >= :since AND a.status IN (com.example.hms.enums.AdmissionStatus.PENDING, "
            + "com.example.hms.enums.AdmissionStatus.ACTIVE, com.example.hms.enums.AdmissionStatus.ON_LEAVE, "
            + "com.example.hms.enums.AdmissionStatus.AWAITING_DISCHARGE) "
            + "AND EXISTS (SELECT 1 FROM Admission b WHERE b.patient = a.patient AND b.hospital = a.hospital "
            + "AND b.id <> a.id AND b.status IN (com.example.hms.enums.AdmissionStatus.PENDING, "
            + "com.example.hms.enums.AdmissionStatus.ACTIVE, com.example.hms.enums.AdmissionStatus.ON_LEAVE, "
            + "com.example.hms.enums.AdmissionStatus.AWAITING_DISCHARGE) "
            + "AND (b.admissionDateTime < a.admissionDateTime "
            + "OR (b.admissionDateTime = a.admissionDateTime AND b.id < a.id))) ORDER BY a.id",
        "a.id, a.hospital.id"),

    /**
     * A medicine whose stock on hand at a pharmacy is below zero. Reads the pharmacies' stock summaries, one row per
     * medicine and pharmacy: the stock is written by statements that do not date the row, so no period can bound it.
     */
    STOCK_BELOW_ZERO(WatchAgentName.PHARMACY,
        "FROM InventoryItem s JOIN s.pharmacy p WHERE s.quantityOnHand < 0 ORDER BY s.id",
        "s.id, p.hospital.id"),

    /**
     * A message to a patient still waiting to be sent more than 15 minutes after it was due. Messages due in the
     * period, through the dispatch index (status, next attempt).
     */
    MESSAGE_NOT_SENT(WatchAgentName.MESSAGES,
        "FROM PatientNotificationDelivery d WHERE d.status IN (com.example.hms.enums.NotificationDeliveryStatus.PENDING, "
            + "com.example.hms.enums.NotificationDeliveryStatus.RETRYING) "
            + "AND d.nextAttemptAt >= :since AND d.nextAttemptAt < :overdue ORDER BY d.id",
        "d.id, d.hospitalId");

    /** The most records one check reads in a round. One more is asked for, only to say that there are more. */
    public static final int CAP = 50;

    private static final String ROW = "SELECT new com.example.hms.service.watch.WatchDataCheckRow(";

    private final WatchAgentName agent;
    private final String query;

    WatchDataCheck(WatchAgentName agent, String fromAndWhere, String recordAndHospital) {
        this.agent = agent;
        this.query = ROW + recordAndHospital + ") " + fromAndWhere;
    }

    /** The agent whose card shows it. */
    public WatchAgentName agent() {
        return agent;
    }

    /** The whole query: it selects the record's id and its hospital's id, and nothing else. */
    public String query() {
        return query;
    }

    public int cap() {
        return CAP;
    }
}
