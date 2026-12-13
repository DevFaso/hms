package com.example.hms.repository;

import com.example.hms.security.EncryptedIdentifierConverter;
import com.example.hms.security.PatientNationalUniqueId;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;

/** Checks staged-key entries and legacy rows in bounded pages, without loading an unscoped entity. */
public class PatientNationalIdCandidatesImpl implements PatientNationalIdCandidates {
    private static final int PAGE = 200;
    private static final UUID ZERO = new UUID(0, 0);
    private static final String CANDIDATES = """
        SELECT id, national_unique_id FROM clinical.patients
        WHERE national_unique_id IS NOT NULL
          AND (:hasExclude = false OR id <> :exclude)
          AND (:hasAfter = false OR id > :after)
          AND (national_unique_id_hash IN (:entries) OR national_unique_id_hash IS NULL
               OR (LENGTH(national_unique_id_hash) = 64 AND national_unique_id_hash NOT LIKE '%.%'))
        ORDER BY id LIMIT :limit
        """;
    private final NamedParameterJdbcTemplate jdbc;
    private final EncryptedIdentifierConverter converter = new EncryptedIdentifierConverter();

    public PatientNationalIdCandidatesImpl(JdbcTemplate jdbc) {
        this.jdbc = new NamedParameterJdbcTemplate(jdbc);
    }

    @Override
    public boolean existsOtherNationalUniqueIdValue(String input, UUID exclude) {
        String canonical = PatientNationalUniqueId.normalize(input);
        if (canonical == null) return false;
        var entries = PatientNationalUniqueId.candidates(canonical);
        UUID after = null;
        while (true) {
            var page = jdbc.query(CANDIDATES, Map.of("entries", entries, "hasExclude", exclude != null,
                "exclude", exclude == null ? ZERO : exclude, "hasAfter", after != null,
                "after", after == null ? ZERO : after, "limit", PAGE),
                (row, n) -> new Value(row.getObject(1, UUID.class), converter.readSearchCandidate(row.getString(2))));
            for (Value value : page) if (canonical.equals(PatientNationalUniqueId.normalize(value.value()))) return true;
            if (page.size() < PAGE) return false;
            after = page.getLast().id();
        }
    }

    private record Value(UUID id, String value) {
        @Override public String toString() { return "Value[]"; }
    }
}
