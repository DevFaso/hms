package com.example.hms.controller;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.LabReflexRuleRequestDTO;
import com.example.hms.payload.dto.LabReflexRuleResponseDTO;
import com.example.hms.service.LabReflexRuleService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/lab-reflex-rules")
@Tag(name = "Lab Reflex Rules", description = "Manage auto-reflex and add-on test rules triggered on result entry")
@RequiredArgsConstructor
public class LabReflexRuleController {

    private final LabReflexRuleService labReflexRuleService;

    @PostMapping
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_RULE_CREATED)
    @PreAuthorize("hasAnyRole('LAB_MANAGER', 'LAB_SCIENTIST', 'LAB_DIRECTOR', 'QUALITY_MANAGER', "
        + "'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Create Reflex Rule",
               description = "Creates a new reflex/add-on rule. Condition JSON examples: {\"severityFlag\":\"ABNORMAL\"} or {\"thresholdOperator\":\"GT\",\"thresholdValue\":11.0}")
    @ApiResponse(responseCode = "201", description = "Rule created")
    public ResponseEntity<ApiResponseWrapper<LabReflexRuleResponseDTO>> createRule(
        // QA D1349 (round 30): the required values of a new rule are named at the edge.
        @org.springframework.validation.annotation.Validated({jakarta.validation.groups.Default.class,
            com.example.hms.validation.OnCreate.class}) @RequestBody LabReflexRuleRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabReflexRuleResponseDTO created = labReflexRuleService.createRule(request, locale);
        return ResponseEntity.status(201).body(ApiResponseWrapper.success(created));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('LAB_TECHNICIAN', 'LAB_SCIENTIST', 'LAB_MANAGER', 'LAB_DIRECTOR', "
        + "'QUALITY_MANAGER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "List All Reflex Rules")
    @ApiResponse(responseCode = "200", description = "Rules retrieved")
    public ResponseEntity<ApiResponseWrapper<List<LabReflexRuleResponseDTO>>> getAllRules(
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        return ResponseEntity.ok(ApiResponseWrapper.success(
            labReflexRuleService.getAllRules(locale)));
    }

    @PutMapping("/{id}")
    @com.example.hms.security.audit.WriteAudited(eventType = com.example.hms.enums.AuditEventType.LAB_RULE_UPDATED)
    @PreAuthorize("hasAnyRole('LAB_MANAGER', 'LAB_SCIENTIST', 'LAB_DIRECTOR', 'QUALITY_MANAGER', "
        + "'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "Update Reflex Rule", description = "Updates condition, active flag, or description of an existing reflex rule.")
    @ApiResponse(responseCode = "200", description = "Rule updated")
    @ApiResponse(responseCode = "404", description = "Rule not found")
    public ResponseEntity<ApiResponseWrapper<LabReflexRuleResponseDTO>> updateRule(
        @PathVariable UUID id,
        // A partial edit: the Default group only (the OnCreate requirements are the create's).
        @jakarta.validation.Valid @RequestBody LabReflexRuleRequestDTO request,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {

        LabReflexRuleResponseDTO updated = labReflexRuleService.updateRule(id, request, locale);
        com.example.hms.security.audit.WriteAuditDetail.describe(
            com.example.hms.enums.AuditEventType.LAB_RULE_UPDATED, id, null, java.util.Map.of("active", updated.isActive()));
        return ResponseEntity.ok(ApiResponseWrapper.success(updated));
    }
}
