package com.example.hms.security.rotation;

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

    /** What the usage scan reports as not read when a statement here fails. */
    static final List<String> SCANNED = List.of(PATIENTS + ".search_index_key_id", PATIENT_TOKENS + ".key_id");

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

    private final JdbcTemplate jdbcTemplate;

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
                List.copyOf(columns), PATIENT_TOKENS, tokens[0], tokens[1]);
        }, activeKeyId);
        return new Result(List.of(patients), keyIds);
    }
}
