package com.example.hms.security.rotation;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * Which key ids the stored data names, against which ids are configured. Ids, table and column names and
 * counts only: never key material, never a stored value.
 *
 * @param scannedAt          when the scan finished
 * @param families           one entry per key ring
 * @param unsupportedMappings encrypted attributes the scan cannot reach
 */
public record KeyUsageReport(Instant scannedAt, Map<EncryptedColumn.Family, FamilyUsage> families,
                             List<String> unsupportedMappings) {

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
}
