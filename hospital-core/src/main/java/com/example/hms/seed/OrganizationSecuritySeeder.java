package com.example.hms.seed;

import com.example.hms.bootstrap.DeploymentProfiles;
import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import com.example.hms.repository.HospitalRepository;
import com.example.hms.repository.OrganizationRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Seeds the DEFAULT_ORG organization and links the hospitals that have no
 * organization to it, for local-h2 / local profiles where Liquibase is
 * disabled. In dev / uat / prod the organization is created by Liquibase
 * migration V3__seed_default_organization_security.sql.
 */
@Component
@RequiredArgsConstructor
@Slf4j
@Order(2) // Run after RoleSeeder
@Profile(DeploymentProfiles.SEEDING)
@ConditionalOnProperty(prefix = "app.seed", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrganizationSecuritySeeder implements CommandLineRunner {
    private static final String DEFAULT_ORG_NAME = "DEFAULT_ORG";


    private final OrganizationRepository organizationRepository;
    private final HospitalRepository hospitalRepository;

    @Override
    public void run(String... args) {
        seedDefaultOrganization();
        linkHospitalsToDefaultOrganization();
    }

    private void seedDefaultOrganization() {
        if (organizationRepository.findByCode(DEFAULT_ORG_NAME).isEmpty()) {
            Organization defaultOrg = Organization.builder()
                .name("Default Healthcare Organization")
                .code(DEFAULT_ORG_NAME)
                .description("Default organization for hospitals without specific organization assignment")
                .type(OrganizationType.HEALTHCARE_NETWORK)
                .active(true)
                .build();
            
            log.info("Seeding default organization: {}", defaultOrg.getCode());
            organizationRepository.save(defaultOrg);
        }
    }

    private void linkHospitalsToDefaultOrganization() {
        Organization defaultOrg = organizationRepository.findByCode(DEFAULT_ORG_NAME).orElse(null);
        if (defaultOrg == null) {
            log.error("Default organization not found - cannot link hospitals");
            return;
        }

        List<Hospital> hospitalsWithoutOrg = hospitalRepository.findByOrganizationIsNull();
        if (!hospitalsWithoutOrg.isEmpty()) {
            log.info("Linking {} hospitals to default organization", hospitalsWithoutOrg.size());
            
            for (Hospital hospital : hospitalsWithoutOrg) {
                hospital.setOrganization(defaultOrg);
                hospitalRepository.save(hospital);
                log.debug("Linked hospital {} to default organization", hospital.getCode());
            }
        }
    }
}