package com.example.hms.security.rotation;

import com.example.hms.security.BlindIndex;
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
        USERS + ".search_index_key_id", USER_TOKENS + ".key_id",
        InsurancePolicyIndexRows.TABLE + ".policy_number_bidx",
        "security.user_recovery_contacts.contact_value_bidx", "security.phone_otp_challenges.phone_number_bidx",
        "clinical.patients.national_unique_id_hash", "empi.identity_aliases.alias_value_bidx",
        RegistrationMrnIndexRows.TABLE + ".mrn_bidx");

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

    private static final String INSURANCE_COUNTS = """
        SELECT COUNT(*) AS total,
               SUM(CASE WHEN policy_number IS NOT NULL AND policy_number <> '' THEN 1 ELSE 0 END) AS policy_values,
               SUM(CASE WHEN policy_number_bidx IS NOT NULL THEN 1 ELSE 0 END) AS policy_indexed
          FROM clinical.patient_insurances
        """;

    /** The key id each stored entry starts with; an entry with no separator gives an empty text. */
    private static final String INSURANCE_KEY_IDS = """
        SELECT DISTINCT CASE WHEN POSITION('.' IN policy_number_bidx) > 1
                             THEN SUBSTRING(policy_number_bidx FROM 1 FOR POSITION('.' IN policy_number_bidx) - 1)
                             ELSE '' END
          FROM clinical.patient_insurances
         WHERE policy_number_bidx IS NOT NULL
        """;

    /** Rows per page of the pass that makes each row's entries again. */
    private static final int PAGE = 200;
    private static final String TOTAL = "total";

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
            long count = row.getLong(TOTAL);
            keyIds.add(keyId);
            tokens[0] += count;
            tokens[1] += keyId.equals(activeKeyId) ? 0 : count;
        });
        long outOfDate = activeKeyId == null ? 0 : outOfDate(activeKeyId);
        IdentifierIndexUsage patients = jdbcTemplate.queryForObject(PATIENT_COUNTS, (row, rowNum) -> {
            long total = row.getLong(TOTAL);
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
        IdentifierIndexUsage insurances = insuranceUsage(activeKeyId, keyIds);
        return new Result(List.of(patients, insurances, users(activeKeyId, keyIds),
            ContactIdentifierIndexPass.usage(jdbcTemplate, ContactIdentifierIndexPass.Kind.RECOVERY, activeKeyId, keyIds),
            ContactIdentifierIndexPass.usage(jdbcTemplate, ContactIdentifierIndexPass.Kind.OTP, activeKeyId, keyIds),
            EmpiIdentifierIndexPass.usage(jdbcTemplate, com.example.hms.security.index.EmpiIdentifierIndexWriter.Kind.NATIONAL_ID, activeKeyId, keyIds),
            EmpiIdentifierIndexPass.usage(jdbcTemplate, com.example.hms.security.index.EmpiIdentifierIndexWriter.Kind.ALIAS, activeKeyId, keyIds),
            RegistrationMrnIndexPass.usage(jdbcTemplate, keyRings, activeKeyId, keyIds)), keyIds);
    }

    /**
     * The coverage rows: one entry per row, which names its own key.
     *
     * <p>With an index key configured each row's entry is made again here, as the rebuild run does: a
     * row whose policy number has nothing to index (no letter and no digit) rightly holds no entry and
     * is not counted as {@code notIndexed}. A row that cannot be read is not counted as to index: the
     * run reports it as unreadable. With no index key the table is counted in SQL only.
     */
    private IdentifierIndexUsage insuranceUsage(String activeKeyId, Set<String> keyIds) {
        keyIds.addAll(jdbcTemplate.queryForList(INSURANCE_KEY_IDS, String.class));
        InsuranceCounts counts = activeKeyId == null ? null : insuranceCounts(activeKeyId);
        return jdbcTemplate.queryForObject(INSURANCE_COUNTS, (row, rowNum) -> {
            long total = row.getLong(TOTAL);
            long indexed = row.getLong("policy_indexed");
            InsuranceCounts found = counts != null ? counts : new InsuranceCounts(0, indexed, total - indexed, 0);
            return new IdentifierIndexUsage(InsurancePolicyIndexRows.TABLE, total, found.onActive(),
                found.onAnother(), found.notIndexed(), found.outOfDate(),
                List.of(new IdentifierIndexUsage.ColumnUsage("policy_number", row.getLong("policy_values"), indexed)),
                null, 0, 0);
        });
    }

    private record InsuranceCounts(long onActive, long onAnother, long notIndexed, long outOfDate) {
    }

    private InsuranceCounts insuranceCounts(String activeKeyId) {
        InsurancePolicyIndexRows rows = new InsurancePolicyIndexRows(jdbcTemplate, keyRings);
        InsuranceTally tally = new InsuranceTally();
        Object lastId = null;
        List<InsurancePolicyIndexRows.Row> page;
        do {
            page = rows.page(lastId, PAGE);
            for (InsurancePolicyIndexRows.Row row : page) {
                tally.add(activeKeyId, row, isToIndex(rows, row));
            }
            lastId = page.isEmpty() ? lastId : page.get(page.size() - 1).id();
        } while (page.size() == PAGE);
        return new InsuranceCounts(tally.onActive, tally.onAnother, tally.notIndexed, tally.outOfDate);
    }

    /** The running counts of one pass over the coverage rows. */
    private static final class InsuranceTally {
        private long onActive;
        private long onAnother;
        private long notIndexed;
        private long outOfDate;

        private void add(String activeKeyId, InsurancePolicyIndexRows.Row row, boolean toIndex) {
            if (row.entry() == null) {
                notIndexed += toIndex ? 1 : 0;
            } else if (activeKeyId.equals(BlindIndex.keyIdOf(row.entry()))) {
                onActive++;
                outOfDate += toIndex ? 1 : 0;
            } else {
                onAnother++;
            }
        }
    }

    /** Whether the row's entry is not the one its policy number gives; a row that cannot be read is left out. */
    private static boolean isToIndex(InsurancePolicyIndexRows rows, InsurancePolicyIndexRows.Row row) {
        try {
            return !InsurancePolicyIndexRows.holds(row, rows.entryOf(row));
        } catch (EncryptionKeyRingException ex) {
            return false;
        }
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
