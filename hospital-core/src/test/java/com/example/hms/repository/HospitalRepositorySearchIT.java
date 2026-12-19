package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.data.domain.PageRequest;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The hospital-scope picker's query. An empty query must list active
 * hospitals by name so the picker has something to show on open; what is typed
 * narrows on any part of the name or the code (QA R108-02: it was a prefix of the
 * name alone); archived tenants are never offered.
 */
@TenantScopedDataJpaTest
class HospitalRepositorySearchIT {

    @Autowired
    private HospitalRepository hospitalRepository;
    @Autowired
    private TestEntityManager em;

    @BeforeEach
    void seed() {
        Organization organization = em.persist(HospitalFixtures.organization("Scope Org", "ORG-SC1"));
        em.persist(hospital("Memorial Hospital", "MEM-01", true, organization));
        em.persist(hospital("Central Clinic", "HCX-02", true, organization));
        em.persist(hospital("Archived Place", "ARC-03", false, organization));
        em.flush();
        em.clear();
    }

    @Test
    void emptyQueryListsActiveHospitalsByName() {
        var page = hospitalRepository.searchHospitals(null, null, null, Boolean.TRUE, PageRequest.of(0, 20));

        assertThat(page.getContent()).extracting(Hospital::getName)
            .containsExactly("Central Clinic", "Memorial Hospital");
    }

    @Test
    void prefixNarrowsOnTheStartOfTheName() {
        assertThat(hospitalRepository.searchHospitals("mem", null, null, Boolean.TRUE, PageRequest.of(0, 20)).getContent())
            .extracting(Hospital::getName).containsExactly("Memorial Hospital");
    }

    @Test
    void aWordInsideTheNameOrTheCodeNarrowsToo() {
        assertThat(hospitalRepository.searchHospitals("clinic", null, null, Boolean.TRUE, PageRequest.of(0, 20)).getContent())
            .extracting(Hospital::getName).containsExactly("Central Clinic");
        assertThat(hospitalRepository.searchHospitals("hcx", null, null, Boolean.TRUE, PageRequest.of(0, 20)).getContent())
            .extracting(Hospital::getName).containsExactly("Central Clinic");
        assertThat(hospitalRepository.searchHospitals("arc", null, null, Boolean.TRUE, PageRequest.of(0, 20)).getContent())
            .as("an archived tenant is never offered, by name or code").isEmpty();
    }

    private static Hospital hospital(String name, String code, boolean active, Organization organization) {
        Hospital hospital = HospitalFixtures.hospital(organization, name, code);
        hospital.setActive(active);
        return hospital;
    }
}
