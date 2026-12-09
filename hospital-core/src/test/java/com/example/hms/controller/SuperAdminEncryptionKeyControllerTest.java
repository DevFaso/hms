package com.example.hms.controller;

import com.example.hms.security.rotation.EncryptedColumn;
import com.example.hms.security.rotation.EncryptionKeyRingStartupCheck;
import com.example.hms.security.rotation.IdentifierIndexRebuildService;
import com.example.hms.security.rotation.IdentifierIndexReport;
import com.example.hms.security.rotation.KeyRingReEncryptionService;
import com.example.hms.security.rotation.KeyUsageReport;
import com.example.hms.security.rotation.ReEncryptionReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SuperAdminEncryptionKeyControllerTest {

    @Mock
    private EncryptionKeyRingStartupCheck check;

    @Mock
    private KeyRingReEncryptionService reEncryption;

    @Mock
    private IdentifierIndexRebuildService indexRebuild;

    @InjectMocks
    private SuperAdminEncryptionKeyController controller;

    private static ReEncryptionReport report(ReEncryptionReport.Outcome outcome) {
        return new ReEncryptionReport(outcome, Map.of(EncryptedColumn.Family.FIELD, "k2"), 3, 3, 0, 0, 0, false,
            List.of());
    }

    @Test
    @DisplayName("every endpoint is for the super-admin only")
    void superAdminOnly() {
        for (Method method : SuperAdminEncryptionKeyController.class.getDeclaredMethods()) {
            if (!java.lang.reflect.Modifier.isPublic(method.getModifiers())) {
                continue;
            }
            PreAuthorize guard = method.getAnnotation(PreAuthorize.class);
            assertThat(guard).as(method.getName()).isNotNull();
            assertThat(guard.value()).as(method.getName()).isEqualTo("hasRole('SUPER_ADMIN')");
        }
    }

    @Test
    void usageRunsAScanAndReturnsIt() {
        KeyUsageReport usage = new KeyUsageReport(Instant.now(), Map.of(), List.of());
        when(check.refresh()).thenReturn(usage);

        ResponseEntity<KeyUsageReport> response = controller.usage();

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isSameAs(usage);
    }

    @Test
    void reEncryptUsesTheDefaultRowLimit() {
        when(reEncryption.run(eq(KeyRingReEncryptionService.DEFAULT_MAX_ROWS), isNull()))
            .thenReturn(report(ReEncryptionReport.Outcome.COMPLETE));

        ResponseEntity<ReEncryptionReport> response = controller.reEncrypt(null, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().outcome()).isEqualTo(ReEncryptionReport.Outcome.COMPLETE);
    }

    @Test
    void reEncryptPassesTheRequestedRowLimit() {
        when(reEncryption.run(eq(250), isNull())).thenReturn(report(ReEncryptionReport.Outcome.PARTIAL));

        ResponseEntity<ReEncryptionReport> response = controller.reEncrypt(250, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(reEncryption).run(250, null);
    }

    @Test
    void aRunAlreadyInProgressIsAConflict() {
        when(reEncryption.run(eq(10), isNull())).thenReturn(report(ReEncryptionReport.Outcome.ALREADY_RUNNING));

        assertThat(controller.reEncrypt(10, null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    private static IdentifierIndexReport indexReport(IdentifierIndexReport.Outcome outcome) {
        return new IdentifierIndexReport(outcome, "legacy", 3, 3, 0, 0, 0, 0, false, List.of());
    }

    @Test
    void rebuildUsesTheDefaultRowLimit() {
        when(indexRebuild.run(eq(IdentifierIndexRebuildService.DEFAULT_MAX_ROWS), isNull()))
            .thenReturn(indexReport(IdentifierIndexReport.Outcome.COMPLETE));

        ResponseEntity<IdentifierIndexReport> response = controller.rebuildIdentifierIndexes(null, null);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody().outcome()).isEqualTo(IdentifierIndexReport.Outcome.COMPLETE);
    }

    @Test
    void rebuildPassesTheRequestedRowLimit() {
        when(indexRebuild.run(eq(250), isNull())).thenReturn(indexReport(IdentifierIndexReport.Outcome.PARTIAL));

        assertThat(controller.rebuildIdentifierIndexes(250, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        verify(indexRebuild).run(250, null);
    }

    @Test
    void aRebuildThatCannotRunIsAConflict() {
        when(indexRebuild.run(eq(10), isNull()))
            .thenReturn(indexReport(IdentifierIndexReport.Outcome.ALREADY_RUNNING))
            .thenReturn(indexReport(IdentifierIndexReport.Outcome.NOT_CONFIGURED));

        assertThat(controller.rebuildIdentifierIndexes(10, null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(controller.rebuildIdentifierIndexes(10, null).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
}
