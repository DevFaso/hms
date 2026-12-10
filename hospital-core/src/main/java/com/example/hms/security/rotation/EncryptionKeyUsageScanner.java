package com.example.hms.security.rotation;

import com.example.hms.security.crypto.EncryptionKeyRing;
import com.example.hms.security.crypto.KeyRingCipher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * Reads, for every encrypted column, which key ids its stored values name. Read-only; it decrypts
 * nothing and returns ids only.
 *
 * <p>Each column costs up to two scans of its table, so this runs off the request path: on a background
 * thread after startup, or on an administrator's explicit request.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class EncryptionKeyUsageScanner {

    /** What a stored key id that is not a well-formed id is reported as. */
    static final String MALFORMED = "(malformed)";

    private final JdbcTemplate jdbcTemplate;
    private final EncryptedColumnRegistry registry;
    private final KeyRings keyRings;
    private final IdentifierIndexUsageScanner identifierIndexes;

    public KeyUsageReport scan() {
        boolean postgres = onPostgres();
        Map<EncryptedColumn.Family, FamilyUsage> usage = new EnumMap<>(EncryptedColumn.Family.class);
        for (EncryptedColumn.Family family : EncryptedColumn.Family.values()) {
            usage.put(family, new FamilyUsage());
        }
        for (EncryptedColumn column : registry.columns()) {
            FamilyUsage family = usage.get(column.family());
            if (column.shape() == EncryptedColumn.Shape.SEALED_JSON && !postgres) {
                family.notScanned.add(column.label());
                continue;
            }
            try {
                family.referenced.addAll(keyIdsOf(column));
                family.scanned++;
            } catch (RuntimeException ex) {
                family.notScanned.add(column.label());
                log.warn("Key usage scan: {} not read ({})", column.label(), ex.getClass().getSimpleName());
            }
        }
        List<IdentifierIndexUsage> indexes = indexUsage(usage.get(EncryptedColumn.Family.INDEX));
        List<KeyUsageReport.IdentifierStorage> storage = identifierStorage(postgres, indexes, usage.get(EncryptedColumn.Family.FIELD));
        Map<EncryptedColumn.Family, KeyUsageReport.FamilyUsage> families = new EnumMap<>(EncryptedColumn.Family.class);
        usage.forEach((family, found) -> families.put(family, found.against(keyRings.ring(family))));
        return new KeyUsageReport(Instant.now(), families, registry.unsupported(), indexes, storage);
    }

    private List<KeyUsageReport.IdentifierStorage> identifierStorage(boolean postgres,
            List<IdentifierIndexUsage> indexes, FamilyUsage field) {
        Map<String, Long> indexed = new java.util.HashMap<>();
        for (var table : indexes) {
            for (var column : table.columns()) indexed.put(table.table() + "." + column.column(), column.indexed());
        }
        List<KeyUsageReport.IdentifierStorage> result = new ArrayList<>();
        for (EncryptedColumn column : registry.identifiers()) {
            if (column.shape() == EncryptedColumn.Shape.SEALED_JSON && !postgres) continue;
            var target = new IdentifierStorageColumn(column, true);
            String sql = "SELECT COUNT(*) AS total, COUNT(CASE WHEN " + target.predicate()
                + " THEN 1 END) AS encrypted, COUNT(CASE WHEN " + new IdentifierStorageColumn(column, false).predicate()
                + " THEN 1 END) AS plaintext FROM " + column.table();
            try {
                result.add(jdbcTemplate.queryForObject(sql, (rs, n) -> new KeyUsageReport.IdentifierStorage(
                    column.label(), rs.getLong("total"), rs.getLong("encrypted"), rs.getLong("plaintext"), indexed.get(column.label()))));
            } catch (RuntimeException ex) {
                field.notScanned.add(column.label());
                log.warn("Identifier storage counts unavailable for {}", column.label());
            }
        }
        return List.copyOf(result);
    }

    /**
     * The index ring has no column of ciphertext: the key ids its data names are those of the index
     * entries and of the name search tokens.
     */
    private List<IdentifierIndexUsage> indexUsage(FamilyUsage index) {
        try {
            IdentifierIndexUsageScanner.Result found =
                identifierIndexes.scan(keyRings.ring(EncryptedColumn.Family.INDEX).activeKeyId());
            for (String id : found.keyIds()) {
                index.referenced.add(EncryptionKeyRing.isWellFormedId(id) ? id : MALFORMED);
            }
            index.scanned += IdentifierIndexUsageScanner.SCANNED.size();
            return found.tables();
        } catch (RuntimeException ex) {
            index.notScanned.addAll(IdentifierIndexUsageScanner.SCANNED);
            log.warn("Key usage scan: identifier indexes not read ({})", ex.getClass().getSimpleName());
            return List.of();
        }
    }

    private Set<String> keyIdsOf(EncryptedColumn column) {
        KeyRingCipher cipher = keyRings.cipher(column.family());
        EncryptedColumnSql sql = new EncryptedColumnSql(column);
        Set<String> ids = new TreeSet<>();
        if (!jdbcTemplate.queryForList(sql.anyLegacy(), cipher.legacyPrefix() + "%").isEmpty()) {
            ids.add(EncryptionKeyRing.LEGACY_KEY_ID);
        }
        List<String> keyed = jdbcTemplate.queryForList(sql.distinctKeyIds(cipher.versionedPrefix().length()),
            String.class, cipher.versionedPrefix() + "%:%");
        for (String id : keyed) {
            boolean readable = EncryptionKeyRing.isWellFormedId(id) && !EncryptionKeyRing.LEGACY_KEY_ID.equals(id);
            ids.add(readable ? id : MALFORMED);
        }
        return ids;
    }

    private boolean onPostgres() {
        try {
            return Boolean.TRUE.equals(jdbcTemplate.execute((ConnectionCallback<Boolean>) connection ->
                "PostgreSQL".equalsIgnoreCase(connection.getMetaData().getDatabaseProductName())));
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static final class FamilyUsage {
        private final Set<String> referenced = new TreeSet<>();
        private final List<String> notScanned = new ArrayList<>();
        private int scanned;

        private KeyUsageReport.FamilyUsage against(EncryptionKeyRing ring) {
            List<String> configured = new ArrayList<>(new TreeSet<>(ring.keyIds()));
            List<String> missing = new ArrayList<>();
            List<String> stale = new ArrayList<>();
            for (String id : referenced) {
                if (!ring.keyIds().contains(id)) {
                    missing.add(id);
                } else if (!id.equals(ring.activeKeyId())) {
                    stale.add(id);
                }
            }
            return new KeyUsageReport.FamilyUsage(ring.activeKeyId(), configured, List.copyOf(referenced),
                missing, stale, scanned, List.copyOf(notScanned));
        }
    }
}
