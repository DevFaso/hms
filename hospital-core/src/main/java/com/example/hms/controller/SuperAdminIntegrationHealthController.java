package com.example.hms.controller;

import com.example.hms.exception.BusinessRuleException;
import com.example.hms.service.integration.probe.Probe;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.payload.dto.superadmin.IntegrationHealthRowDTO;
import com.example.hms.payload.dto.superadmin.IntegrationHealthSummaryDTO;
import com.example.hms.payload.dto.superadmin.IntegrationHistoryBucketDTO;
import com.example.hms.payload.dto.superadmin.IntegrationProbeResultDTO;
import com.example.hms.service.SuperAdminIntegrationHealthService;
import com.example.hms.service.integration.health.IntegrationHealthActionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/super-admin/integrations")
@RequiredArgsConstructor
@Tag(name = "Super Admin Integration Health",
    description = "Cross-tenant inventory and health for partner connectors and platform integrations (MVP-3 in docs/super-admin-gaps.md)")
@SecurityRequirement(name = "bearerAuth")
public class SuperAdminIntegrationHealthController {

    private final SuperAdminIntegrationHealthService service;
    private final IntegrationHealthActionService actionService;

    @GetMapping
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Inventory of every integration with rolled-up health and per-org snapshot rows")
    public ResponseEntity<IntegrationHealthSummaryDTO> getInventory() {
        return ResponseEntity.ok(service.getInventory());
    }

    // QA R117-P-07: the id is a query parameter, never a path segment. A partner connector's id holds a slash
    // ("MLLP:<application>/<facility>"), and Tomcat refuses an encoded slash in a path before Spring sees it.
    @GetMapping("/detail")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "Drill-down for one integration: rolled-up status plus per-org snapshot history")
    public ResponseEntity<IntegrationHealthRowDTO> getIntegration(@RequestParam String integrationId) {
        return ResponseEntity.ok(service.getIntegration(integrationId));
    }

    @PostMapping("/probe")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "MVP-3b: Test connection — runs the registered probe and records the outcome")
    public ResponseEntity<IntegrationProbeResultDTO> probe(
        @RequestParam String integrationId,
        @RequestParam(value = "organizationId", required = false) UUID organizationId
    ) {
        requireKnown(integrationId);
        // QA D851: a listed integration with no probe is a refusal the
        // console can explain, not "integration not found".
        if (actionService.supportsProbe(integrationId)) {
            return ResponseEntity.ok(actionService.testConnection(integrationId, organizationId));
        }
        // QA D4300: a listed integration with no probe of its own is tested on its
        // configuration, and the outcome is recorded like any other test.
        Probe check = service.configurationCheck(integrationId)
            .orElseThrow(() -> BusinessRuleException.ofKey("integration.probe.unsupported", integrationId));
        return ResponseEntity.ok(actionService.recordOutcome(integrationId, organizationId, check));
    }

    @PostMapping("/resync")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "MVP-3b: Re-sync — dispatches an asynchronous re-sync; returns 400 if not supported")
    public ResponseEntity<Void> resync(
        @RequestParam String integrationId,
        @RequestParam(value = "organizationId", required = false) UUID organizationId
    ) {
        requireKnown(integrationId);
        if (!actionService.supportsResync(integrationId)) {
            throw BusinessRuleException.ofKey("integration.resync.unsupported", integrationId);
        }
        actionService.resync(integrationId, organizationId);
        return ResponseEntity.accepted().build();
    }

    @GetMapping("/history")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    @Operation(summary = "MVP-3b: 24h bucketed success/failure history for the sparkline")
    public ResponseEntity<List<IntegrationHistoryBucketDTO>> getHistory(
        @RequestParam String integrationId,
        @RequestParam(value = "windowHours", defaultValue = "24") int windowHours
    ) {
        // Copilot review fix — /history previously returned 200 [] for
        // an unknown integration id, while /probe and /resync 404'd on
        // the same id. API consumers couldn't distinguish "no history
        // yet" from "integration does not exist". Now consistent.
        requireKnown(integrationId);
        return ResponseEntity.ok(actionService.getHistory(integrationId, windowHours));
    }

    /**
     * QA D851: an integration is known when the inventory lists it OR a probe
     * or re-sync bean is registered for it. Before, only the beans counted,
     * so every integration the console listed answered 404 on history and
     * re-sync.
     */
    private void requireKnown(String integrationId) {
        if (!actionService.isKnownIntegration(integrationId) && !service.isListed(integrationId)) {
            throw new ResourceNotFoundException("integration.health.notfound", integrationId);
        }
    }
}
