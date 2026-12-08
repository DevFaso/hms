package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRingException;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reads how far the identifier indexes are built, and which index key ids the stored entries name.
 * Read-only; it returns key ids, names and counts, never an entry.
 *
 * <p>Every statement is a constant: known tables and columns, values bound.
 */
@Component
@RequiredArgsConstructor
public class IdentifierIndexUsageScanner {

    static final String PATIENTS = "clinical.patients";
    static final String PATIENT_TOKENS = "clinical.patient_search_tokens";

    static final String USERS = "security.users";
    static final String USER_TOKENS = "security.user_search_tokens";

    /** What the usage scan reports as not read when a statement here fails. */
    static final List<String> SCANNED = List.of(PATIENTS + ".search_index_key_id", PATIENT_TOKENS + ".key_id",
        USERS + ".search_index_key_id", USER_TOKENS + ".key_id");

    private static final String USER_COUNTS = """
        SELECT COUNT(*) AS total,
               SUM(CASE WHEN search_index_key_id IS NULL THEN 1 ELSE 0 END) AS not_indexed,
               SUM(CASE WHEN search_index_key_id = ? THEN 1 ELSE 0 END) AS on_active,
               SUM(CASE WHEN email IS NOT NULL AND email <> '' THEN 1 ELSE 0 END) AS email_values,
               SUM(CASE WHEN email_bidx IS NOT NULL THEN 1 ELSE 0 END) AS email_indexed,
               SUM(CASE WHEN phone_number IS NOT NULL AND phone_number <> '' THEN 1 ELSE 0 END) AS phone_values,
               SUM(CASE WHEN phone_e164_bidx IS NOT NULL THEN 1 ELSE 0 END) AS phone_indexed
          FROM \"security\".users
        """;

    private static final String USER_KEY_IDS =
        "SELECT DISTINCT search_index_key_id FROM \"security\".users WHERE search_index_key_id IS NOT NULL";

    private static final String USER_TOKEN_COUNTS =
        "SELECT key_id, COUNT(*) AS total FROM \"security\".user_search_tokens GROUP BY key_id";

    private static final String PATIENT_COUNTS = """
        SELECT COUNT(*) AS total,
               SUM(CASE WHEN search_index_key_id IS NULL THEN 1 ELSE 0 END) AS not_indexed,
               SUM(CASE WHEN search_index_key_id = ? THEN 1 ELSE 0 END) AS on_active,
               SUM(CASE WHEN email IS NOT NULL AND email <> '' THEN 1 ELSE 0 END) AS email_values,
               SUM(CASE WHEN email_bidx IS NOT NULL THEN 1 ELSE 0 END) AS email_indexed,
               SUM(CASE WHEN phone_number_primary IS NOT NULL AND phone_number_primary <> '' THEN 1 ELSE 0 END)
                   AS primary_values,
               SUM(CASE WHEN phone_primary_e164_bidx IS NOT NULL THEN 1 ELSE 0 END) AS primary_indexed,
               SUM(CASE WHEN phone_number_secondary IS NOT NULL AND phone_number_secondary <> '' THEN 1 ELSE 0 END)
                   AS secondary_values,
               SUM(CASE WHEN phone_secondary_e164_bidx IS NOT NULL THEN 1 ELSE 0 END) AS secondary_indexed,
               SUM(CASE WHEN last_name IS NOT NULL AND last_name <> '' THEN 1 ELSE 0 END) AS family_values,
               SUM(CASE WHEN family_key_bidx IS NOT NULL THEN 1 ELSE 0 END) AS family_indexed
          FROM clinical.patients
        """;

    private static final String PATIENT_KEY_IDS =
        "SELECT DISTINCT search_index_key_id FROM clinical.patients WHERE search_index_key_id IS NOT NULL";

    private static final String TOKEN_COUNTS =
        "SELECT key_id, COUNT(*) AS total FROM clinical.patient_search_tokens GROUP BY key_id";

    /** Rows per page of the pass that makes each row's entries again. */
    private static final int PAGE = 200;

    private final JdbcTemplate jdbcTemplate;
    private final KeyRings keyRings;

    /** The tables' usage and the key ids their entries name. */
    public record Result(List<IdentifierIndexUsage> tables, Set<String> keyIds) {
    }

    /**
     * @param activeKeyId the active index key's id, {@code null} when no index key is configured
     */
    public Result scan(String activeKeyId) {
        Set<String> keyIds = new TreeSet<>(jdbcTemplate.queryForList(PATIENT_KEY_IDS, String.class));
        long[] tokens = new long[2];
        jdbcTemplate.query(TOKEN_COUNTS, row -> {
            String keyId = row.getString("key_id");
            long count = row.getLong("total");
            keyIds.add(keyId);
            tokens[0] += count;
            tokens[1] += keyId.equals(activeKeyId) ? 0 : count;
        });
        long outOfDate = activeKeyId == null ? 0 : outOfDate(activeKeyId);
        IdentifierIndexUsage patients = jdbcTemplate.queryForObject(PATIENT_COUNTS, (row, rowNum) -> {
            long total = row.getLong("total");
            long notIndexed = row.getLong("not_indexed");
            long onActive = row.getLong("on_active");
            List<IdentifierIndexUsage.ColumnUsage> columns = new ArrayList<>();
            columns.add(new IdentifierIndexUsage.ColumnUsage("email", row.getLong("email_values"),
                row.getLong("email_indexed")));
            columns.add(new IdentifierIndexUsage.ColumnUsage("phone_number_primary", row.getLong("primary_values"),
                row.getLong("primary_indexed")));
            columns.add(new IdentifierIndexUsage.ColumnUsage("phone_number_secondary",
                row.getLong("secondary_values"), row.getLong("secondary_indexed")));
            columns.add(new IdentifierIndexUsage.ColumnUsage("last_name", row.getLong("family_values"),
                row.getLong("family_indexed")));
            return new IdentifierIndexUsage(PATIENTS, total, onActive, total - notIndexed - onActive, notIndexed,
                outOfDate, List.copyOf(columns), PATIENT_TOKENS, tokens[0], tokens[1]);
        }, activeKeyId);
        return new Result(List.of(patients, users(activeKeyId, keyIds)), keyIds);
    }

    /** The accounts' usage; the key ids their entries and tokens name are added to {@code keyIds}. */
    private IdentifierIndexUsage users(String activeKeyId, Set<String> keyIds) {
        keyIds.addAll(jdbcTemplate.queryForList(USER_KEY_IDS, String.class));
        long[] tokens = new long[2];
        jdbcTemplate.query(USER_TOKEN_COUNTS, row -> {
            String keyId = row.getString("key_id");
            long count = row.getLong("total");
            keyIds.add(keyId);
            tokens[0] += count;
            tokens[1] += keyId.equals(activeKeyId) ? 0 : count;
        });
        long outOfDate = activeKeyId == null ? 0 : usersOutOfDate(activeKeyId);
        return jdbcTemplate.queryForObject(USER_COUNTS, (row, rowNum) -> {
            long total = row.getLong("total");
            long notIndexed = row.getLong("not_indexed");
            long onActive = row.getLong("on_active");
            List<IdentifierIndexUsage.ColumnUsage> columns = List.of(
                new IdentifierIndexUsage.ColumnUsage("email", row.getLong("email_values"),
                    row.getLong("email_indexed")),
                new IdentifierIndexUsage.ColumnUsage("phone_number", row.getLong("phone_values"),
                    row.getLong("phone_indexed")));
            return new IdentifierIndexUsage(USERS, total, onActive, total - notIndexed - onActive, notIndexed,
                outOfDate, columns, USER_TOKENS, tokens[0], tokens[1]);
        }, activeKeyId);
    }

    /** {@link #outOfDate} for the accounts. */
    private long usersOutOfDate(String activeKeyId) {
        UserIndexRows rows = new UserIndexRows(jdbcTemplate, keyRings);
        long count = 0;
        Object lastId = null;
        while (true) {
            List<UserIndexRows.Row> page = rows.page(lastId, PAGE);
            for (UserIndexRows.Row row : page) {
                count += activeKeyId.equals(row.keyId()) && !holdsItsEntries(rows, row) ? 1 : 0;
            }
            if (page.size() < PAGE) {
                return count;
            }
            lastId = page.get(page.size() - 1).id();
        }
    }

    private static boolean holdsItsEntries(UserIndexRows rows, UserIndexRows.Row row) {
        try {
            return row.holds(rows.entriesOf(row));
        } catch (EncryptionKeyRingException ex) {
            return true;
        }
    }

    /**
     * Rows on the active key whose entries are not the ones their values give. A keyed hash cannot be
     * made in SQL, so each row's entries are made again here, as the rebuild run does. A row that
     * cannot be read is not counted: the run reports it as unreadable.
     */
    private long outOfDate(String activeKeyId) {
        PatientIndexRows rows = new PatientIndexRows(jdbcTemplate, keyRings);
        long count = 0;
        Object lastId = null;
        while (true) {
            List<PatientIndexRows.Row> page = rows.page(lastId, PAGE);
            for (PatientIndexRows.Row row : page) {
                count += activeKeyId.equals(row.keyId()) && !holdsItsEntries(rows, row) ? 1 : 0;
            }
            if (page.size() < PAGE) {
                return count;
            }
            lastId = page.get(page.size() - 1).id();
        }
    }

    private static boolean holdsItsEntries(PatientIndexRows rows, PatientIndexRows.Row row) {
        try {
            return row.holds(rows.entriesOf(row));
        } catch (EncryptionKeyRingException ex) {
            return true;
        }
    }
}
