package com.example.hms.security.rotation;

import com.example.hms.enums.RecoveryContactType;
import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.index.ContactIdentifierIndexes;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

/** Recovery and OTP entries: bounded reads, CAS writes, no value in a report or log. */
final class ContactIdentifierIndexPass {
    enum Kind {
        RECOVERY("security.user_recovery_contacts"), OTP("security.phone_otp_challenges");
        private final String table;
        Kind(String table) { this.table = table; }
        String table() { return table; }
    }
    private static final int PAGE = 200;
    private static final EncryptedIdentifierConverter CONVERTER = new EncryptedIdentifierConverter();
    private static final String RECOVERY_SELECT = "SELECT id, contact_type, contact_value AS stored_value, contact_value_bidx AS stored_entry FROM \"security\".user_recovery_contacts";
    private static final String OTP_SELECT = "SELECT id, phone_number AS stored_value, phone_number_bidx AS stored_entry FROM \"security\".phone_otp_challenges";
    private static final String RECOVERY_WRITE = "UPDATE \"security\".user_recovery_contacts SET contact_value_bidx = ?"
        + " WHERE id = ? AND contact_value IS NOT DISTINCT FROM ? AND contact_type = ?";
    private static final String OTP_WRITE = "UPDATE \"security\".phone_otp_challenges SET phone_number_bidx = ?"
        + " WHERE id = ? AND phone_number IS NOT DISTINCT FROM ?";
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transaction;
    private final Kind kind;
    private final int allowance;
    private final int scanCap;
    private final Runnable pause;
    private long examined, indexed, changed, unreadable, failed;
    private boolean stopped, cutShort;

    ContactIdentifierIndexPass(JdbcTemplate jdbc, TransactionTemplate transaction, Kind kind,
                               int allowance, int scanCap, Runnable pause) {
        this.jdbc = jdbc; this.transaction = transaction; this.kind = kind;
        this.allowance = Math.max(0, allowance); this.scanCap = scanCap; this.pause = pause;
    }
    private record Row(UUID id, String value, String entry, RecoveryContactType type) {
        @Override public String toString() { return "Row[]"; }
    }
    private static List<Row> page(JdbcTemplate jdbc, Kind kind, UUID after) {
        String sql;
        if (kind == Kind.RECOVERY) sql = after == null ? RECOVERY_SELECT + " ORDER BY id LIMIT ?"
            : RECOVERY_SELECT + " WHERE id > ? ORDER BY id LIMIT ?";
        else sql = after == null ? OTP_SELECT + " ORDER BY id LIMIT ?" : OTP_SELECT + " WHERE id > ? ORDER BY id LIMIT ?";
        Object[] parameters = after == null ? new Object[] {PAGE} : new Object[] {after, PAGE};
        return jdbc.query(sql, (row, n) -> new Row(row.getObject("id", UUID.class), row.getString("stored_value"),
            row.getString("stored_entry"), kind == Kind.RECOVERY ? RecoveryContactType.valueOf(row.getString("contact_type")) : null), parameters);
    }
    private static String entry(Kind kind, Row row) {
        String plain = CONVERTER.convertToEntityAttribute(row.value());
        return kind == Kind.RECOVERY ? ContactIdentifierIndexes.recoveryEntry(row.type(), plain)
            : ContactIdentifierIndexes.otpEntry(plain);
    }
    void run() {
        UUID cursor = null;
        try {
            List<Row> rows;
            do {
                rows = page(jdbc, kind, cursor);
                for (Row row : rows) if (!process(row)) { cutShort = true; return; }
                if (!rows.isEmpty()) cursor = rows.getLast().id();
                if (rows.size() == PAGE) pause.run();
            } while (rows.size() == PAGE);
        } catch (RuntimeException databaseFailure) { stopped = true; }
    }
    private boolean process(Row row) {
        String expected;
        try { expected = entry(kind, row); }
        catch (RuntimeException unreadableValue) {
            if (examined >= scanCap) return false;
            examined++; unreadable++; return true;
        }
        if (Objects.equals(expected, row.entry())) return true;
        if (indexed + changed >= allowance || examined >= scanCap) return false;
        examined++;
        try {
            Integer count = transaction.execute(status -> kind == Kind.RECOVERY
                ? jdbc.update(RECOVERY_WRITE, expected, row.id(), row.value(), row.type().name())
                : jdbc.update(OTP_WRITE, expected, row.id(), row.value()));
            if (Integer.valueOf(1).equals(count)) indexed++; else changed++;
        } catch (RuntimeException writeFailure) { failed++; }
        return true;
    }
    long used() { return indexed + changed; }
    boolean cutShort() { return cutShort; }
    IdentifierIndexReport.TableResult result() {
        return new IdentifierIndexReport.TableResult(kind.table(), examined, indexed, changed, unreadable, failed, stopped);
    }
    static IdentifierIndexUsage usage(JdbcTemplate jdbc, Kind kind, String activeKey, Set<String> keys) {
        long total = 0, active = 0, other = 0, missing = 0, outdated = 0, indexed = 0;
        UUID cursor = null;
        List<Row> rows;
        do {
            rows = page(jdbc, kind, cursor);
            for (Row row : rows) {
                total++;
                int separator = row.entry() == null ? -1 : row.entry().indexOf('.');
                if (separator > 0) {
                    String key = row.entry().substring(0, separator);
                    keys.add(key); indexed++;
                    if (key.equals(activeKey)) active++; else other++;
                }
                if (activeKey != null) {
                    try {
                        String expected = entry(kind, row);
                        if (expected != null && separator < 1) missing++;
                        if (!Objects.equals(expected, row.entry())) outdated++;
                    } catch (RuntimeException unreadableValue) { outdated++; }
                }
            }
            if (!rows.isEmpty()) cursor = rows.getLast().id();
        } while (rows.size() == PAGE);
        return new IdentifierIndexUsage(kind.table(), total, active, other, missing, outdated,
            List.of(new IdentifierIndexUsage.ColumnUsage(kind == Kind.RECOVERY ? "contact_value" : "phone_number", total, indexed)), null, 0, 0);
    }
}
