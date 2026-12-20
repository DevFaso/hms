package com.example.hms.controller;

import com.example.hms.service.subscription.HospitalPlanAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class HospitalPlanController {
    private final HospitalPlanAccess plans;

    @GetMapping("/me/hospital-modules")
    @PreAuthorize("isAuthenticated()")
    public java.util.List<String> modules() {
        var plan = plans.summary(plans.hospital());
        return com.example.hms.service.subscription.PlanModuleCatalogue.KEYS.stream()
            .filter(plan::permits).toList();
    }

    @GetMapping("/me/hospital-plan")
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public HospitalPlanAccess.Summary current() {
        return plans.summary(plans.hospital());
    }
}
