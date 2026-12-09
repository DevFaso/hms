package com.example.hms.controller;

import com.example.hms.payload.dto.credential.LoginPreferencesResponseDTO;
import com.example.hms.security.audit.WriteAudited;
import com.example.hms.service.LoginPreferenceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/auth/me/login-preferences")
@PreAuthorize("hasAuthority('ROLE_PATIENT')")
@RequiredArgsConstructor
public class LoginPreferenceController {
    private final LoginPreferenceService service;
    private final com.example.hms.service.OwnAccountPhoneService phoneVerification;
    public record Update(@NotNull Boolean loginByEmail, @NotNull Boolean loginByPhone) { }

    @GetMapping
    public LoginPreferencesResponseDTO read(Authentication auth) { return service.read(auth); }

    @PutMapping
    @WriteAudited(skip = true, reason = "LoginPreferenceService audits each change of the caller's own choices")
    public LoginPreferencesResponseDTO update(Authentication auth, @Valid @RequestBody Update request) {
        return service.update(auth, request.loginByEmail(), request.loginByPhone());
    }
    public record PhoneConfirmation(@NotNull java.util.UUID challengeId,
        @jakarta.validation.constraints.NotBlank @jakarta.validation.constraints.Pattern(regexp = "[0-9]{6}") String code) {
        @Override public String toString() { return "PhoneConfirmation"; }
    }

    @PostMapping("/verify-phone")
    @WriteAudited(entity = "USER")
    public com.example.hms.service.OwnAccountPhoneService.PhoneState requestPhone(Authentication auth) {
        service.read(auth);
        return phoneVerification.requestCurrentVerification(auth);
    }

    @PostMapping("/verify-phone/confirm")
    @WriteAudited(entity = "USER")
    public void confirmPhone(Authentication auth, @Valid @RequestBody PhoneConfirmation request) {
        service.read(auth);
        phoneVerification.confirmCurrentVerification(auth, request.challengeId(), request.code());
    }

}
