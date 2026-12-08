package com.example.hms.health;

import com.example.hms.security.rotation.EncryptedColumn;
import com.example.hms.security.rotation.EncryptionKeyRingStartupCheck;
import com.example.hms.security.rotation.KeyRings;
import com.example.hms.security.rotation.KeyUsageReport;
import com.example.hms.security.crypto.TotpSecretEncryptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Health: the key rings, by id, never DOWN and never with key material")
class EncryptionKeyRingHealthIndicatorTest {

    private static final String TOTP_HEX = "a1b2c3d4e5f6a7b8c9d0e1f2a3b4c5d6e7f8a9b0c1d2e3f4a5b6c7d8e9f0a1b2";

    private final EncryptionKeyRingStartupCheck check = mock(EncryptionKeyRingStartupCheck.class);
    private final EncryptionKeyRingHealthIndicator indicator =
        new EncryptionKeyRingHealthIndicator(check, new KeyRings(new TotpSecretEncryptor(TOTP_HEX)));

    private static KeyUsageReport report(List<String> missingField) {
        return report(missingField, List.of());
    }

    private static KeyUsageReport report(List<String> missingField, List<String> fieldNotScanned) {
        return new KeyUsageReport(Instant.parse("2026-12-05T10:00:00Z"), Map.of(
            EncryptedColumn.Family.FIELD, new KeyUsageReport.FamilyUsage("legacy", List.of("legacy"),
                List.of("legacy"), missingField, List.of(), 40, fieldNotScanned),
            EncryptedColumn.Family.TOTP, new KeyUsageReport.FamilyUsage("legacy", List.of("legacy"),
                List.of("legacy"), List.of(), List.of(), 2, List.of())), List.of());
    }

    @Test
    @DisplayName("no scan finished yet: UNKNOWN, with the configured ids")
    void notScannedYet() {
        when(check.last()).thenReturn(null);

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(health.getDetails()).containsEntry("scanned", false).containsKey("rings");
        assertThat(health.getDetails().toString()).contains("TOTP").contains("activeKeyId=legacy")
            .doesNotContain(TOTP_HEX);
    }

    @Test
    @DisplayName("every key id the data names is configured: UP")
    void allPresent() {
        when(check.last()).thenReturn(report(List.of()));

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UP);
        assertThat(health.getDetails()).containsEntry("keysMissing", false).containsEntry("scanComplete", true);
    }

    @Test
    @DisplayName("a column was not read: UNKNOWN, the column named, even with no key id missing")
    void incompleteScan() {
        when(check.last()).thenReturn(report(List.of(), List.of("clinical_notes.body")));

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(health.getDetails()).containsEntry("keysMissing", false).containsEntry("scanComplete", false)
            .containsEntry("scanGaps", List.of("clinical_notes.body"));
        assertThat(health.getDetails().toString()).contains("columnsNotScanned=[clinical_notes.body]");
    }

    @Test
    @DisplayName("a key id is missing: reported in the details, and still not DOWN")
    void missing() {
        when(check.last()).thenReturn(report(List.of("k7")));

        Health health = indicator.health();

        assertThat(health.getStatus()).isEqualTo(Status.UNKNOWN);
        assertThat(health.getDetails()).containsEntry("keysMissing", true);
        assertThat(health.getDetails().toString()).contains("missingKeyIds=[k7]").doesNotContain(TOTP_HEX);
    }

    @Test
    @DisplayName("the details say how far each table's identifier indexes are built, as counts")
    void identifierIndexCounts() {
        KeyUsageReport scanned = report(List.of());
        when(check.last()).thenReturn(new KeyUsageReport(scanned.scannedAt(), scanned.families(), List.of(),
            List.of(new com.example.hms.security.rotation.IdentifierIndexUsage("clinical.patients", 10, 7, 2, 1, 3,
                List.of(), "clinical.patient_search_tokens", 140, 28))));

        Health health = indicator.health();

        assertThat(health.getStatus()).as("a table still to index is not a missing key").isEqualTo(Status.UP);
        assertThat(health.getDetails().get("identifierIndexes")).isEqualTo(Map.of("clinical.patients",
            Map.of("rows", 10L, "onActiveKey", 7L, "onAnotherKey", 2L, "notIndexed", 1L, "outOfDate", 3L,
                "tokensOnAnotherKey", 28L)));
    }
}
