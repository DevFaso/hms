package com.example.hms.controller;

import com.example.hms.payload.dto.watch.WatchFindingDTO;
import com.example.hms.payload.dto.watch.WatchFixDTO;
import com.example.hms.payload.dto.watch.WatchOverviewDTO;
import com.example.hms.security.audit.PolledView;
import com.example.hms.service.watch.WatchConsoleService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/super-admin/watch")
@RequiredArgsConstructor
@Tag(name = "Super Admin Watch", description = "The watch agents: live state of each function and confirmed findings")
@SecurityRequirement(name = "bearerAuth")
public class SuperAdminWatchController {

    private static final MediaType XLSX =
        MediaType.parseMediaType("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");

    private final WatchConsoleService service;

    @GetMapping
    @PolledView
    @PreAuthorize("hasAuthority('ROLE_SUPER_ADMIN')")
    @Operation(summary = "How every watched function stands, and the findings; enabled=false where the agents are off")
    public ResponseEntity<WatchOverviewDTO> overview() {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.overview());
    }

    @GetMapping("/findings.xlsx")
    @PreAuthorize("hasAuthority('ROLE_SUPER_ADMIN')")
    @Operation(summary = "The confirmed findings as an Excel workbook, one sheet per severity")
    public ResponseEntity<byte[]> workbook(@RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        byte[] content = service.workbook(locale);
        return ResponseEntity.ok()
            .contentType(XLSX)
            .cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION,
                ContentDisposition.attachment().filename("HMS-findings.xlsx").build().toString())
            .contentLength(content.length)
            .body(content);
    }

    @PostMapping("/findings/{id}/resolve")
    @PreAuthorize("hasAuthority('ROLE_SUPER_ADMIN')")
    @Operation(summary = "Mark a confirmed finding as fixed, by which pull request when there is one")
    public ResponseEntity<WatchFindingDTO> resolve(@PathVariable UUID id, @Valid @RequestBody WatchFixDTO fix) {
        return ResponseEntity.ok(service.resolve(id, fix.pullRequest()));
    }
}
