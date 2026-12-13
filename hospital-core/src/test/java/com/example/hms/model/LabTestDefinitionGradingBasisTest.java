package com.example.hms.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * r96 (D-M1): a blood-grouping test could not be submitted for validation, because it has neither a reference
 * range nor an expected answer and {@link LabTestDefinition#hasGradingBasis()} asked for one. The class: every
 * result type that is recorded through its own workflow grades there.
 */
@DisplayName("r96 D-M1: a result type graded by its own workflow needs no range to enter validation")
class LabTestDefinitionGradingBasisTest {

    @Test
    void aBloodGroupingHasAGradingBasisWithNoRangeAndNoExpectedAnswer() {
        LabTestDefinition grouping = LabTestDefinition.builder().testCode("GS-RH").name("Groupe sanguin").bloodGrouping(true).build();
        assertThat(grouping.hasExpectedResult()).isFalse();
        assertThat(grouping.hasGradingBasis()).isTrue();
    }

    @Test
    void aCultureHasAGradingBasisWithNoRangeAndNoExpectedAnswer() {
        LabTestDefinition culture = LabTestDefinition.builder().testCode("ECBU").name("Culture").culture(true).build();
        assertThat(culture.hasGradingBasis()).isTrue();
    }

    @Test
    void anOrdinaryTestStillNeedsARangeOrAnExpectedAnswer() {
        LabTestDefinition plain = LabTestDefinition.builder().testCode("K").name("Potassium").build();
        assertThat(plain.hasGradingBasis()).isFalse();
        plain.setExpectedResult("Négatif");
        assertThat(plain.hasGradingBasis()).isTrue();
    }

    /**
     * The class guard: every boolean flag of the definition is either a result type graded by its own workflow
     * (and then counts as a grading basis on its own) or listed here as something else. A new result-type flag
     * fails until it is decided.
     */
    @Test
    void everyBooleanFlagOfTheDefinitionIsDecided() throws ReflectiveOperationException {
        Set<String> ownWorkflow = Set.of("culture", "bloodGrouping");
        Set<String> notAResultType = Set.of("active", "pointOfCare");
        Set<String> undecided = new TreeSet<>();
        for (Field field : LabTestDefinition.class.getDeclaredFields()) {
            if (field.getType() != boolean.class || java.lang.reflect.Modifier.isStatic(field.getModifiers())) {
                continue;
            }
            String name = field.getName();
            if (notAResultType.contains(name)) {
                continue;
            }
            if (!ownWorkflow.contains(name)) {
                undecided.add(name);
                continue;
            }
            LabTestDefinition definition = LabTestDefinition.builder().testCode("X").name("x").build();
            field.setAccessible(true);
            field.setBoolean(definition, true);
            assertThat(definition.hasGradingBasis()).as(name + " grades through its own workflow").isTrue();
        }
        assertThat(undecided).as("a new boolean flag of LabTestDefinition: a result type graded by its own workflow"
            + " (add it to isGradedByItsOwnWorkflow) or not a result type (list it here)").isEmpty();
        assertThat(List.copyOf(ownWorkflow)).hasSize(2);
    }
}
