package com.example.hms.controller;

import com.example.hms.security.PrincipalUserIds;
import com.example.hms.security.rotation.EncryptionKeyRingStartupCheck;
import com.example.hms.security.rotation.IdentifierIndexRebuildService;
import com.example.hms.security.rotation.IdentifierEncryptionBackfill;
import com.example.hms.security.rotation.IdentifierIndexReport;
import com.example.hms.security.rotation.KeyRingReEncryptionService;
import com.example.hms.security.rotation.KeyUsageReport;
import com.example.hms.security.rotation.ReEncryptionReport;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Key rotation for the super-admin (docs/runbooks/key-rotation.md): which key ids the stored data
 * names, the bounded run that moves values to the active key, and the bounded run that builds the
 * identifier indexes under the active index key. All answer with key ids, table and column names and
 * counts only.
 */
@RestController
@RequestMapping("/super-admin/encryption-keys")
@RequiredArgsConstructor
@Tag(name = "Super Admin Encryption Keys", description = "Key ring status and re-encryption under the active key")
@SecurityRequirement(name = "bearerAuth")
public class SuperAdminEncryptionKeyController {

    private final EncryptionKeyRingStartupCheck check;
    private final KeyRingReEncryptionService reEncryption;
    private final IdentifierIndexRebuildService indexRebuild;
    private final IdentifierEncryptionBackfill identifierBackfill;

    @GetMapping("/usage")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Key ids named by the stored data against the configured key rings (runs a scan)")
    public ResponseEntity<KeyUsageReport> usage() {
        return ResponseEntity.ok(check.refresh());
    }

    @PostMapping("/re-encrypt")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Move up to maxRows stored values to the active key; repeat until the outcome is COMPLETE")
    public ResponseEntity<ReEncryptionReport> reEncrypt(
        @RequestParam(value = "maxRows", required = false) Integer maxRows,
        Authentication authentication
    ) {
        int limit = maxRows == null ? KeyRingReEncryptionService.DEFAULT_MAX_ROWS : maxRows;
        ReEncryptionReport report = reEncryption.run(limit, PrincipalUserIds.of(authentication).orElse(null));
        HttpStatus status = report.outcome() == ReEncryptionReport.Outcome.ALREADY_RUNNING
            ? HttpStatus.CONFLICT : HttpStatus.OK;
        return ResponseEntity.status(status).body(report);
    }

    @PostMapping("/backfill-identifiers")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<IdentifierEncryptionBackfill.Report> encryptIdentifiers(
            @RequestParam(value = "maxRows", defaultValue = "5000") int maxRows, Authentication authentication) {
        return conversion(false, maxRows, authentication);
    }

    @PostMapping("/decrypt-identifiers")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public ResponseEntity<IdentifierEncryptionBackfill.Report> decryptIdentifiers(
            @RequestParam(value = "maxRows", defaultValue = "5000") int maxRows, Authentication authentication) {
        return conversion(true, maxRows, authentication);
    }

    private ResponseEntity<IdentifierEncryptionBackfill.Report> conversion(boolean reverse, int maxRows, Authentication authentication) {
        var report = identifierBackfill.run(reverse, maxRows, PrincipalUserIds.of(authentication).orElse(null));
        return ResponseEntity.status(switch (report.outcome()) {
            case NOT_READY, ALREADY_RUNNING -> HttpStatus.CONFLICT;
            case FAILED -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.OK;
        }).body(report);
    }

    @PostMapping("/rebuild-identifier-indexes")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Index up to maxRows rows that are not indexed under the active index key; repeat until"
        + " the outcome is COMPLETE")
    public ResponseEntity<IdentifierIndexReport> rebuildIdentifierIndexes(
        @RequestParam(value = "maxRows", required = false) Integer maxRows,
        Authentication authentication
    ) {
        int limit = maxRows == null ? IdentifierIndexRebuildService.DEFAULT_MAX_ROWS : maxRows;
        IdentifierIndexReport report = indexRebuild.run(limit, PrincipalUserIds.of(authentication).orElse(null));
        HttpStatus status = switch (report.outcome()) {
            case ALREADY_RUNNING, NOT_CONFIGURED -> HttpStatus.CONFLICT;
            default -> HttpStatus.OK;
        };
        return ResponseEntity.status(status).body(report);
    }
}
