package com.example.hms.repository;

import com.example.hms.enums.OrganizationType;
import com.example.hms.model.Hospital;
import com.example.hms.model.Organization;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

/** Review F2: whether ANOTHER hospital holds a DHIS2 organisation unit, on H2. */
@DataJpaTest
@ActiveProfiles("test")
@org.springframework.context.annotation.Import(com.example.hms.security.EncryptionKeyHolder.class)
@DisplayName("A DHIS2 organisation unit held by another hospital")
class HospitalDhis2OrgUnitRepositoryTest {

    @Autowired private HospitalRepository hospitalRepository;
    @Autowired private TestEntityManager em;

    @Test
    @DisplayName("another hospital's unit is seen; the hospital's own, and a free one, are not")
    void seesOnlyAnotherHospitalsUnit() {
        Organization organization = em.persist(Organization.builder()
            .name("Unit Network").code("ORG-OU").type(OrganizationType.HOSPITAL_CHAIN).active(true).build());
        Hospital first = hospital(organization, "A", "OU0000000AA");
        Hospital second = hospital(organization, "B", null);
        em.flush();
        em.clear();

        assertThat(hospitalRepository.existsByDhis2OrgUnitUidAndIdNot("OU0000000AA", second.getId())).isTrue();
        assertThat(hospitalRepository.existsByDhis2OrgUnitUidAndIdNot("OU0000000AA", first.getId())).isFalse();
        assertThat(hospitalRepository.existsByDhis2OrgUnitUidAndIdNot("OU0000000ZZ", second.getId())).isFalse();
        // DHIS2 identifiers are case-sensitive: another case is another unit.
        assertThat(hospitalRepository.existsByDhis2OrgUnitUidAndIdNot("ou0000000aa", second.getId())).isFalse();
    }

    private Hospital hospital(Organization organization, String tag, String orgUnit) {
        Hospital hospital = Hospital.builder()
            .name("Unit Hospital " + tag).code("HU" + tag)
            .city("Ouagadougou").country("Burkina Faso").address("1 Main St")
            .phoneNumber("+2265552" + (tag.equals("A") ? 1 : 2)).email("hu" + tag.toLowerCase() + "@hospital.test")
            .organization(organization).build();
        hospital.setDhis2OrgUnitUid(orgUnit);
        return em.persist(hospital);
    }
}
