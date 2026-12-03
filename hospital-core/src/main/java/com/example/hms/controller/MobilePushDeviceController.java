package com.example.hms.controller;

import com.example.hms.service.MobilePushDeviceService;
import com.example.hms.security.PrincipalUserIds;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/me/push-devices/{installationId}")
public class MobilePushDeviceController {
    private final MobilePushDeviceService pushDeviceService;

    public MobilePushDeviceController(MobilePushDeviceService pushDeviceService) {
        this.pushDeviceService = pushDeviceService;
    }

    enum Platform { ANDROID, IOS }

    record Registration(@NotBlank @Size(max = 4096) String token, @NotNull Platform platform,
                        @Size(max = 64) String locale, @Size(max = 128) String appVersion) {
        @Override
        public String toString() {
            return "Registration[platform=" + platform + "]";
        }
    }

    @PreAuthorize("hasAuthority('ROLE_PATIENT')")
    @PutMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void register(@PathVariable UUID installationId, @RequestBody @Valid Registration registration,
                         Authentication authentication) {
        pushDeviceService.registerInstallation(installationId, owner(authentication), registration.token(),
            registration.platform().name(), registration.locale(), registration.appVersion());
    }

    @DeleteMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@PathVariable UUID installationId, Authentication authentication) {
        pushDeviceService.unregisterInstallation(installationId, owner(authentication));
    }

    private static UUID owner(Authentication authentication) {
        return PrincipalUserIds.of(authentication)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
    }
}
