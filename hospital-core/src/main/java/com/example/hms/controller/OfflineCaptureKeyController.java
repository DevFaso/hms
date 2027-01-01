package com.example.hms.controller;

import com.example.hms.security.PrincipalUserIds;
import com.example.hms.service.offline.OfflineCaptureKeyService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Offline capture: the signed-in account's own key for what its device keeps while it waits for the
 * connection. Only the roles that record vital signs may ask, and only for themselves.
 */
@RestController
@RequestMapping("/me/offline-capture-key")
@RequiredArgsConstructor
@Tag(name = "Offline capture")
public class OfflineCaptureKeyController {

    private final OfflineCaptureKeyService keyService;

    /** The answer: the key, and nothing that says whose it is. */
    public record KeyResponse(String key) {
        @Override
        public String toString() {
            return "KeyResponse[key=***]";
        }
    }

    @GetMapping
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'NURSE','MIDWIFE','DOCTOR')")
    @Operation(summary = "The caller's own offline-capture key")
    public ResponseEntity<KeyResponse> ownKey(Authentication authentication) {
        var userId = PrincipalUserIds.of(authentication)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(new KeyResponse(keyService.keyFor(userId)));
    }
}
