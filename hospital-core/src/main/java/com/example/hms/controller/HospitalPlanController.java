package com.example.hms.controller;

import com.example.hms.service.subscription.HospitalPlanAccess;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequiredArgsConstructor
public class HospitalPlanController {
    private final HospitalPlanAccess plans;

    @GetMapping("/me/hospital-plan")
    @PreAuthorize("hasAnyAuthority('ROLE_HOSPITAL_ADMIN','ROLE_SUPER_ADMIN')")
    public HospitalPlanAccess.Summary current() {
        return plans.summary(plans.hospital());
    }

    /**
     * R115-P4b-M1: every current subscription with its seats and out-of-plan modules, for the platform
     * screens. The platform super-admin's alone: a support session carries the target's roles, not this one.
     */
    @GetMapping("/super-admin/subscriptions/usage")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public List<HospitalPlanAccess.OrganizationUse> usage() {
        return plans.organizations();
    }
}
