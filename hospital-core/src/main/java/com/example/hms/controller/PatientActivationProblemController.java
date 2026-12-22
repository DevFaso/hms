package com.example.hms.controller;

import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.notification.PatientActivationProblemPageDTO;
import com.example.hms.service.notification.PatientActivationProblemService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * QA R115-P3-02: the undelivered patient activation messages of the caller's hospital, read by the patient
 * notifications page. The same administrators as that page ({@link PatientNotificationDeliveryController}), the
 * caller's pinned hospital only.
 */
@RestController
@Tag(name = "Patient notification deliveries",
    description = "Appointment and result-available SMS / email sends to patients, their status and retry")
@RequiredArgsConstructor
public class PatientActivationProblemController {

    private final PatientActivationProblemService service;

    @GetMapping("/patient-notification-deliveries/activation-problems")
    @PreAuthorize(PatientNotificationDeliveryController.ADMIN_ROLES)
    @Operation(summary = "List undelivered patient activation messages",
        description = "The hospital's patients still waiting for their portal activation whose last activation "
            + "message on a channel did not reach them, newest first. Never the code, the number or the address.")
    @ApiResponse(responseCode = "200", description = "List retrieved")
    public ResponseEntity<ApiResponseWrapper<PatientActivationProblemPageDTO>> list() {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(ApiResponseWrapper.success(service.list()));
    }
}
