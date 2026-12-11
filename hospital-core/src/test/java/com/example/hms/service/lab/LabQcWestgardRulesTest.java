package com.example.hms.service.lab;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** The Westgard multirules, each at its limit: a control exactly on a limit is inside it. */
class LabQcWestgardRulesTest {

    private static final List<Double> NONE = List.of();

    @Test
    void aControlWithoutATargetBreaksNoRule() {
        assertThat(LabQcWestgardRules.evaluate(null, List.of(2.5), List.of(-2.5))).isNull();
    }

    @Test
    void aControlInsideTwoSdAloneBreaksNoRule() {
        assertThat(LabQcWestgardRules.evaluate(2.0, NONE, NONE)).isNull();
        assertThat(LabQcWestgardRules.evaluate(-2.0, NONE, NONE)).isNull();
        assertThat(LabQcWestgardRules.evaluate(0.0, NONE, NONE)).isNull();
    }

    @Test
    void oneControlBeyondTwoSdIsTheWarning_notARejection() {
        assertThat(LabQcWestgardRules.evaluate(2.01, NONE, NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
        assertThat(LabQcWestgardRules.evaluate(-3.0, NONE, NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
        assertThat(LabQcWestgardRules.rejects(LabQcWestgardRules.RULE_1_2S)).isFalse();
        assertThat(LabQcWestgardRules.rejects(null)).isFalse();
    }

    @Test
    void rule13s_oneControlBeyondThreeSdRejects_exactlyThreeDoesNot() {
        assertThat(LabQcWestgardRules.evaluate(3.01, NONE, NONE)).isEqualTo(LabQcWestgardRules.RULE_1_3S);
        assertThat(LabQcWestgardRules.evaluate(-3.01, NONE, NONE)).isEqualTo(LabQcWestgardRules.RULE_1_3S);
        assertThat(LabQcWestgardRules.evaluate(3.0, NONE, NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
        assertThat(LabQcWestgardRules.rejects(LabQcWestgardRules.RULE_1_3S)).isTrue();
    }

    @Test
    void rule22s_twoConsecutiveControlsBeyondTwoSdOnTheSameSideReject() {
        // The walkthrough's pair: 4.30 then 4.25 against 4.00 +/- 0.10 is +3.0 SD then +2.5 SD.
        assertThat(LabQcWestgardRules.evaluate(2.5, List.of(3.0), NONE)).isEqualTo(LabQcWestgardRules.RULE_2_2S);
        assertThat(LabQcWestgardRules.evaluate(-2.01, List.of(-2.01), NONE)).isEqualTo(LabQcWestgardRules.RULE_2_2S);
        assertThat(LabQcWestgardRules.rejects(LabQcWestgardRules.RULE_2_2S)).isTrue();
    }

    @Test
    void rule22s_boundaries_exactlyTwoSd_oppositeSides_andANonConsecutivePairDoNotReject() {
        // The earlier control exactly on 2 SD is inside it.
        assertThat(LabQcWestgardRules.evaluate(2.5, List.of(2.0), NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
        // This control exactly on 2 SD is inside it.
        assertThat(LabQcWestgardRules.evaluate(2.0, List.of(2.5), NONE)).isNull();
        // Opposite sides: random scatter, not a shift (and no run to read a range in).
        assertThat(LabQcWestgardRules.evaluate(2.5, List.of(-2.5), NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
        // A control inside the limits between the two ends the sequence.
        assertThat(LabQcWestgardRules.evaluate(2.5, List.of(0.4, 2.5), NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
        // So does a control that had no target.
        assertThat(LabQcWestgardRules.evaluate(2.5, Arrays.asList(null, 2.5), NONE))
            .isEqualTo(LabQcWestgardRules.RULE_1_2S);
    }

    @Test
    void rule22s_alsoReadsTheOtherLevelOfTheSameRun() {
        assertThat(LabQcWestgardRules.evaluate(2.2, NONE, List.of(2.4))).isEqualTo(LabQcWestgardRules.RULE_2_2S);
        assertThat(LabQcWestgardRules.evaluate(2.2, NONE, List.of(2.0))).isEqualTo(LabQcWestgardRules.RULE_1_2S);
    }

    @Test
    void ruleR4s_theTwoLevelsOfARunMoreThanFourSdApartReject_exactlyFourDoesNot() {
        assertThat(LabQcWestgardRules.evaluate(2.1, NONE, List.of(-2.0))).isEqualTo(LabQcWestgardRules.RULE_R_4S);
        assertThat(LabQcWestgardRules.evaluate(-1.5, NONE, List.of(2.6))).isEqualTo(LabQcWestgardRules.RULE_R_4S);
        assertThat(LabQcWestgardRules.rejects(LabQcWestgardRules.RULE_R_4S)).isTrue();
        // Exactly 4 SD apart: inside the limit.
        assertThat(LabQcWestgardRules.evaluate(2.0, NONE, List.of(-2.0))).isNull();
        assertThat(LabQcWestgardRules.evaluate(1.5, NONE, List.of(-2.5))).isNull();
    }

    @Test
    void ruleR4s_isNeverReadBetweenRuns() {
        // The same two values on the same level, one run after the other: a warning, not a range.
        assertThat(LabQcWestgardRules.evaluate(2.5, List.of(-2.5), NONE)).isEqualTo(LabQcWestgardRules.RULE_1_2S);
    }

    @Test
    void rule41s_fourConsecutiveControlsBeyondOneSdOnTheSameSideReject() {
        assertThat(LabQcWestgardRules.evaluate(1.01, List.of(1.2, 1.5, 1.1), NONE))
            .isEqualTo(LabQcWestgardRules.RULE_4_1S);
        assertThat(LabQcWestgardRules.evaluate(-1.3, List.of(-1.2, -1.9, -1.1, 0.0), NONE))
            .isEqualTo(LabQcWestgardRules.RULE_4_1S);
        assertThat(LabQcWestgardRules.rejects(LabQcWestgardRules.RULE_4_1S)).isTrue();
    }

    @Test
    void rule41s_boundaries_exactlyOneSd_threeInARow_andAChangeOfSideDoNotReject() {
        // This control exactly on 1 SD.
        assertThat(LabQcWestgardRules.evaluate(1.0, List.of(1.2, 1.5, 1.1), NONE)).isNull();
        // An earlier one exactly on 1 SD.
        assertThat(LabQcWestgardRules.evaluate(1.2, List.of(1.2, 1.0, 1.1), NONE)).isNull();
        // Only three in a row.
        assertThat(LabQcWestgardRules.evaluate(1.2, List.of(1.2, 1.5), NONE)).isNull();
        // One of the four on the other side.
        assertThat(LabQcWestgardRules.evaluate(1.2, List.of(1.2, -1.5, 1.1), NONE)).isNull();
        // One of the four without a target.
        assertThat(LabQcWestgardRules.evaluate(1.2, Arrays.asList(1.2, null, 1.1), NONE)).isNull();
    }

    @Test
    void theMostSevereRuleIsTheOneNamed() {
        // Beyond 3 SD and second of a pair beyond 2 SD: 1-3s.
        assertThat(LabQcWestgardRules.evaluate(3.5, List.of(2.5), List.of(-2.5)))
            .isEqualTo(LabQcWestgardRules.RULE_1_3S);
        // A pair beyond 2 SD that also closes four beyond 1 SD: 2-2s.
        assertThat(LabQcWestgardRules.evaluate(2.5, List.of(2.5, 1.5, 1.5), NONE))
            .isEqualTo(LabQcWestgardRules.RULE_2_2S);
    }

    @Test
    void theRuleIsWrittenAsLaboratoriesWriteIt() {
        assertThat(LabQcWestgardRules.displayName(LabQcWestgardRules.RULE_1_3S)).isEqualTo("1-3s");
        assertThat(LabQcWestgardRules.displayName(LabQcWestgardRules.RULE_2_2S)).isEqualTo("2-2s");
        assertThat(LabQcWestgardRules.displayName(LabQcWestgardRules.RULE_R_4S)).isEqualTo("R-4s");
        assertThat(LabQcWestgardRules.displayName(LabQcWestgardRules.RULE_4_1S)).isEqualTo("4-1s");
        assertThat(LabQcWestgardRules.displayName(LabQcWestgardRules.RULE_1_2S)).isEqualTo("1-2s");
        assertThat(LabQcWestgardRules.displayName(null)).isNull();
    }
}
