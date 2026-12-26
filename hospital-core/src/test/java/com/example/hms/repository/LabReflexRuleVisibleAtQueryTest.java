package com.example.hms.repository;

import com.example.hms.model.Hospital;
import com.example.hms.model.LabReflexRule;
import com.example.hms.model.LabTestDefinition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jpa.test.autoconfigure.TestEntityManager;
import org.springframework.test.context.ActiveProfiles;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The list a caller acting at a hospital reads: rules whose trigger test AND
 * ordered test are each shared or defined at that hospital. A row written
 * before the ordered test was checked (a shared trigger ordering hospital B's
 * test) is not listed at hospital A, nor in the shared-only read.
 */
@DataJpaTest
@ActiveProfiles("test")
class LabReflexRuleVisibleAtQueryTest {

    @Autowired private LabReflexRuleRepository repository;
    @Autowired private TestEntityManager entityManager;

    private Hospital hospitalA;
    private Hospital hospitalB;
    private LabReflexRule sharedToShared;
    private LabReflexRule sharedToB;
    private LabReflexRule aToA;
    private LabReflexRule aToShared;
    private LabReflexRule bToB;

    @BeforeEach
    void setUp() {
        hospitalA = hospital("RVA1");
        hospitalB = hospital("RVB1");
        LabTestDefinition sharedTrigger = definition("RSHT", null);
        LabTestDefinition sharedOrdered = definition("RSHO", null);
        LabTestDefinition aTrigger = definition("RAT", hospitalA);
        LabTestDefinition aOrdered = definition("RAO", hospitalA);
        LabTestDefinition bTrigger = definition("RBT", hospitalB);
        LabTestDefinition bOrdered = definition("RBO", hospitalB);
        sharedToShared = rule(sharedTrigger, sharedOrdered);
        sharedToB = rule(sharedTrigger, bOrdered);
        aToA = rule(aTrigger, aOrdered);
        aToShared = rule(aTrigger, sharedOrdered);
        bToB = rule(bTrigger, bOrdered);
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void hospitalAReadsTheSharedRulesAndItsOwnButNoneNamingHospitalBsTest() {
        assertThat(repository.findVisibleAt(hospitalA.getId()))
            .extracting(LabReflexRule::getId)
            .containsExactlyInAnyOrder(sharedToShared.getId(), aToA.getId(), aToShared.getId());
    }

    @Test
    void hospitalBReadsTheSharedRuleThatOrdersItsOwnTest() {
        assertThat(repository.findVisibleAt(hospitalB.getId()))
            .extracting(LabReflexRule::getId)
            .containsExactlyInAnyOrder(sharedToShared.getId(), sharedToB.getId(), bToB.getId());
    }

    @Test
    void theSharedOnlyReadListsOnlyRulesNamingSharedTests() {
        assertThat(repository.findVisibleAt(null))
            .extracting(LabReflexRule::getId)
            .containsExactly(sharedToShared.getId());
    }

    private Hospital hospital(String code) {
        return entityManager.persist(Hospital.builder()
            .name("Reflex Scope " + code)
            .code(code)
            .city("Ouagadougou")
            .state("Kadiogo")
            .country("Burkina Faso")
            .address("1 Main St")
            .email(code.toLowerCase(java.util.Locale.ROOT) + "@facility.test")
            .active(true)
            .build());
    }

    private LabTestDefinition definition(String code, Hospital hospital) {
        LabTestDefinition definition = LabTestDefinition.builder()
            .testCode(code + UUID.randomUUID().toString().substring(0, 4))
            .name("Test " + code)
            .active(true)
            .build();
        definition.setHospital(hospital);
        return entityManager.persist(definition);
    }

    private LabReflexRule rule(LabTestDefinition trigger, LabTestDefinition ordered) {
        return entityManager.persist(LabReflexRule.builder()
            .triggerTestDefinition(trigger)
            .reflexTestDefinition(ordered)
            .condition("{\"severityFlag\":\"ABNORMAL\"}")
            .active(true)
            .build());
    }
}
