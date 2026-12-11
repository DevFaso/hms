package com.example.hms.repository;

import com.example.hms.enums.LabQcEventLevel;
import com.example.hms.model.LabQcEvent;
import com.example.hms.model.LabQcTarget;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.PageRequest;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The sequence the Westgard multirules read, against a real database: the service tests mock the repository, so
 * only this sees that the analyzer is filtered by the query, before the page cuts the list, and that the controls
 * recorded with no analyzer named form their own sequence.
 */
@TenantScopedDataJpaTest
class LabQcEventSequenceQueryTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 9, 0);

    @Autowired private LabQcEventRepository qcEventRepository;
    @Autowired private LabQcTargetRepository qcTargetRepository;
    @Autowired private LabTestDefinitionRepository labTestDefinitionRepository;

    private final UUID hospitalId = UUID.randomUUID();
    private LabTestDefinition potassium;

    @BeforeEach
    void seed() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        potassium = labTestDefinitionRepository.save(LabTestDefinition.builder()
            .testCode("QCK" + UUID.randomUUID().toString().substring(0, 8)).name("Potassium").build());
    }

    @AfterEach
    void clear() {
        HospitalContextHolder.clear();
    }

    private LabQcEvent control(UUID atHospital, LabQcEventLevel level, String analyzer, String measured,
                               LocalDateTime at) {
        return qcEventRepository.save(LabQcEvent.builder().hospitalId(atHospital).testDefinition(potassium)
            .qcLevel(level).analyzerId(analyzer).measuredValue(new BigDecimal(measured))
            .expectedValue(new BigDecimal("4.00")).recordedAt(at).passed(true).build());
    }

    @Test
    void anotherAnalyzersNewerControlsNeverPushThisAnalyzersOutOfThePage() {
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "4.30", NOW.minusDays(2));
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "4.25", NOW.minusDays(1));
        for (int i = 1; i <= 25; i++) {
            control(hospitalId, LabQcEventLevel.LOW_CONTROL, "AU-480", "4.02", NOW.minusMinutes(i));
        }

        List<LabQcEvent> sequence = qcEventRepository.findSequenceOnAnalyzerUpTo(hospitalId, potassium.getId(),
            LabQcEventLevel.LOW_CONTROL, "XN-350", NOW, PageRequest.of(0, 3));

        assertThat(sequence).extracting(event -> event.getMeasuredValue().stripTrailingZeros().toPlainString())
            .containsExactly("4.25", "4.3");
    }

    @Test
    void theSequenceIsOneTestOneLevelOneHospitalUpToTheMoment_newestFirst() {
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "4.10", NOW.minusHours(3));
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "4.20", NOW.minusHours(2));
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "4.30", NOW.minusHours(1));
        // Not in the sequence: recorded after the moment, another level, another hospital, no analyzer named.
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "9.01", NOW.plusHours(1));
        control(hospitalId, LabQcEventLevel.HIGH_CONTROL, "XN-350", "9.02", NOW.minusMinutes(5));
        control(UUID.randomUUID(), LabQcEventLevel.LOW_CONTROL, "XN-350", "9.03", NOW.minusMinutes(5));
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, null, "9.04", NOW.minusMinutes(5));

        List<LabQcEvent> sequence = qcEventRepository.findSequenceOnAnalyzerUpTo(hospitalId, potassium.getId(),
            LabQcEventLevel.LOW_CONTROL, "XN-350", NOW, PageRequest.of(0, 2));

        assertThat(sequence).extracting(event -> event.getMeasuredValue().stripTrailingZeros().toPlainString())
            .containsExactly("4.3", "4.2");
    }

    @Test
    void theControlsWithNoAnalyzerNamedFormTheirOwnSequence() {
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, null, "4.30", NOW.minusDays(1));
        control(hospitalId, LabQcEventLevel.LOW_CONTROL, "XN-350", "4.02", NOW.minusHours(1));

        List<LabQcEvent> sequence = qcEventRepository.findSequenceWithoutAnalyzerUpTo(hospitalId, potassium.getId(),
            LabQcEventLevel.LOW_CONTROL, NOW, PageRequest.of(0, 3));

        assertThat(sequence).extracting(event -> event.getMeasuredValue().stripTrailingZeros().toPlainString())
            .containsExactly("4.3");
    }

    @Test
    void theLockTakesEveryLevelsTargetOfTheTestAtTheHospital_inAFixedOrder() {
        target(hospitalId, LabQcEventLevel.LOW_CONTROL);
        target(hospitalId, LabQcEventLevel.HIGH_CONTROL);
        target(UUID.randomUUID(), LabQcEventLevel.LOW_CONTROL);

        List<LabQcTarget> locked = qcTargetRepository.lockTargetsOfTest(hospitalId, potassium.getId());

        assertThat(locked).extracting(LabQcTarget::getQcLevel)
            .containsExactly(LabQcEventLevel.HIGH_CONTROL, LabQcEventLevel.LOW_CONTROL);
    }

    private void target(UUID atHospital, LabQcEventLevel level) {
        qcTargetRepository.save(LabQcTarget.builder().hospitalId(atHospital).testDefinition(potassium).qcLevel(level)
            .targetMean(new BigDecimal("4.00")).targetSd(new BigDecimal("0.10")).build());
    }
}
