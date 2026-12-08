package com.example.hms.health;

import com.example.hms.security.rotation.EncryptedColumn;
import com.example.hms.security.rotation.EncryptionKeyRingStartupCheck;
import com.example.hms.security.index.PatientIndexReads;
import com.example.hms.security.rotation.IdentifierIndexUsage;
import com.example.hms.security.rotation.KeyRings;
import com.example.hms.security.rotation.KeyUsageReport;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * The encryption key rings under {@code /api/actuator/health/encryptionKeyRing}
 * (docs/runbooks/key-rotation.md).
 *
 * <ul>
 *   <li>{@code UP}: the last scan read every encrypted column and found no key id in the data that is
 *       not configured.</li>
 *   <li>{@code UNKNOWN}: no scan has finished yet, the last scan found key ids that are not configured
 *       ({@code missingKeyIds} lists them per ring), or it did not read every encrypted column
 *       ({@code scanGaps} lists what it did not read).</li>
 * </ul>
 *
 * <p>The details carry key ids, never key material. A health call never scans: it answers from the last
 * result of {@link EncryptionKeyRingStartupCheck}.
 *
 * <p>Never {@code DOWN}: a missing key makes some values unreadable, it does not take the API down, so
 * the public {@code /api/actuator/health} (the deploy check and the "prod down" probe) is unaffected.
 * Opt out with {@code management.health.encryptionKeyRing.enabled=false}.
 */
@Component("encryptionKeyRing")
@ConditionalOnEnabledHealthIndicator("encryptionKeyRing")
public class EncryptionKeyRingHealthIndicator implements HealthIndicator {

    private final EncryptionKeyRingStartupCheck check;
    private final KeyRings keyRings;

    public EncryptionKeyRingHealthIndicator(EncryptionKeyRingStartupCheck check, KeyRings keyRings) {
        this.check = check;
        this.keyRings = keyRings;
    }

    @Override
    public Health health() {
        KeyUsageReport report = check.last();
        Map<String, Object> rings = new LinkedHashMap<>();
        boolean missing = false;
        for (EncryptedColumn.Family family : EncryptedColumn.Family.values()) {
            Map<String, Object> ring = new LinkedHashMap<>();
            ring.put("activeKeyId", keyRings.ring(family).activeKeyId());
            ring.put("configuredKeyIds", new TreeSet<>(keyRings.ring(family).keyIds()));
            KeyUsageReport.FamilyUsage usage = report == null ? null : report.families().get(family);
            if (usage != null) {
                ring.put("referencedKeyIds", usage.referencedKeyIds());
                ring.put("missingKeyIds", usage.missingKeyIds());
                ring.put("staleKeyIds", usage.staleKeyIds());
                ring.put("columnsNotScanned", usage.columnsNotScanned());
                missing |= !usage.missingKeyIds().isEmpty();
            }
            rings.put(family.name(), ring);
        }
        boolean complete = report != null && report.isComplete();
        Health.Builder health = complete && !missing ? Health.up() : Health.unknown();
        health.withDetail("scanned", report != null);
        if (report != null) {
            health.withDetail("scannedAt", report.scannedAt().toString());
            health.withDetail("keysMissing", missing);
            health.withDetail("scanComplete", complete);
            health.withDetail("scanGaps", report.scanGaps());
            Map<String, Object> indexes = new LinkedHashMap<>();
            for (IdentifierIndexUsage usage : report.identifierIndexes()) {
                Map<String, Object> table = new LinkedHashMap<>();
                table.put("rows", usage.rows());
                table.put("onActiveKey", usage.onActiveKey());
                table.put("onAnotherKey", usage.onAnotherKey());
                table.put("notIndexed", usage.notIndexed());
                table.put("outOfDate", usage.outOfDate());
                table.put("tokensOnAnotherKey", usage.tokensOnAnotherKey());
                indexes.put(usage.table(), table);
            }
            health.withDetail("identifierIndexes", indexes);
        }
        // Whether patient lookups read the indexes on this instance, or still compare the columns.
        health.withDetail("patientSearchReadsIndexes", PatientIndexReads.on());
        return health.withDetail("rings", rings).build();
    }
}
