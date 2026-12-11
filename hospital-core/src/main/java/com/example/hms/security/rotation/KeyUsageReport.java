package com.example.hms.security.rotation;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Which key ids the stored data names, against which ids are configured. Ids, table and column names and
 * counts only: never key material, never a stored value.
 *
 * @param scannedAt          when the scan finished
 * @param families           one entry per key ring
 * @param unsupportedMappings encrypted attributes the scan cannot reach
 * @param identifierIndexes  how far each table's identifier indexes are built; empty when that scan
 *                           did not run
 */
public record KeyUsageReport(Instant scannedAt, Map<EncryptedColumn.Family, FamilyUsage> families,
                             List<String> unsupportedMappings, List<IdentifierIndexUsage> identifierIndexes,
                             List<IdentifierStorage> identifierStorage) {

    /** Populated values only. Indexed is absent for columns without a corresponding index measure. */
    public record IdentifierStorage(String column, long rows, long encrypted, long plaintext, Long indexed) { }

    public KeyUsageReport(Instant scannedAt, Map<EncryptedColumn.Family, FamilyUsage> families,
                          List<String> unsupportedMappings, List<IdentifierIndexUsage> identifierIndexes) {
        this(scannedAt, families, unsupportedMappings, identifierIndexes, List.of());
    }

    /** A report with no identifier-index part. */
    public KeyUsageReport(Instant scannedAt, Map<EncryptedColumn.Family, FamilyUsage> families,
                          List<String> unsupportedMappings) {
        this(scannedAt, families, unsupportedMappings, List.of());
    }

    /**
     * @param activeKeyId       the id new values are encrypted under, {@code null} when no key is configured
     * @param configuredKeyIds  every id in the ring
     * @param referencedKeyIds  every id the stored values name
     * @param missingKeyIds     ids the data names that the ring does not hold
     * @param staleKeyIds       ids the data names that are configured but not active: values still to move
     * @param columnsScanned    how many columns were read
     * @param columnsNotScanned columns whose scan failed or does not run on this database
     */
    public record FamilyUsage(String activeKeyId, List<String> configuredKeyIds, List<String> referencedKeyIds,
                              List<String> missingKeyIds, List<String> staleKeyIds, int columnsScanned,
                              List<String> columnsNotScanned) {
    }

    /** @return {@code true} when the data names a key id that no ring holds. */
    public boolean hasMissingKeys() {
        return families.values().stream().anyMatch(usage -> !usage.missingKeyIds().isEmpty());
    }

    /**
     * What the scan did not read: each column whose scan failed or does not run on this database, as
     * {@code table.column}, then each encrypted attribute the scan cannot reach, as
     * {@code Entity.attribute}. A value under a key id that is not configured can sit in any of them, so a
     * report with gaps does not show that every key the data needs is present.
     *
     * @return the gaps, empty when the scan read every encrypted column
     */
    public List<String> scanGaps() {
        List<String> gaps = new ArrayList<>();
        families.values().forEach(usage -> gaps.addAll(usage.columnsNotScanned()));
        gaps.addAll(unsupportedMappings);
        return List.copyOf(gaps);
    }

    /** @return {@code true} when the scan read every encrypted column. */
    public boolean isComplete() {
        return scanGaps().isEmpty();
    }
}
