package com.example.hms.controller;

import com.example.hms.service.OwnAccountPhoneService;
import com.example.hms.security.audit.WriteAudited;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/me/patient/account-phone")
@PreAuthorize("hasAuthority('ROLE_PATIENT')")
@RequiredArgsConstructor
public class OwnAccountPhoneController {
    private final OwnAccountPhoneService service;

    public record Phone(String phoneNumber) {}
    public record Update(@NotBlank @Size(max = 100) String phoneNumber, java.util.UUID challengeId,
                         @jakarta.validation.constraints.Pattern(regexp = "[0-9]{6}") String code) {
        @Override public String toString() { return "AccountPhoneUpdate"; }
    }

    @GetMapping
    public Phone read(Authentication auth) {
        return new Phone(service.read(auth));
    }

    @WriteAudited(skip = true, reason = "UserService.updateUser audits the account change")
    @PutMapping
    public OwnAccountPhoneService.PhoneState update(Authentication auth, @Valid @RequestBody Update request) {
        if (request.challengeId() == null && request.code() == null) return service.update(auth, request.phoneNumber());
        if (request.challengeId() == null || request.code() == null) {
            throw new com.example.hms.exception.FieldBusinessException("code", "phoneVerification.code.invalid");
        }
        return service.confirm(auth, request.phoneNumber(), request.challengeId(), request.code());
    }
}
