package com.example.hms.service.orderset;

import com.example.hms.exception.FieldBusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * QA D1419 / D1426 (round 34): an order-set item goes through the three outcomes
 * of a frequency as an order does, at save and at apply: a schedule passes, a
 * condition is refused on the tick, anything else is asked about once on the
 * item's own {@code frequencyConfirmed}, and the answer stays on the item.
 */
class OrderSetItemPrnRulesTest {

    private static Map<String, Object> item(String frequency) {
        return Map.of("orderType", "MEDICATION", "medicationName", "Fansidar", "frequency", frequency);
    }

    @ParameterizedTest
    @ValueSource(strings = {"QD", "BID", "TID", "QID", "Q4H", "Q6H", "Q8H", "prendre 1 comprimé 3 fois par jour",
        "H0 H8 H24", "J1 J2 J3", "au coucher", "TPI-SP", "perfusion continue"})
    void aScheduleIsNeverAsked(String frequency) {
        assertThatCode(() -> OrderSetItemPrnRules.requireValid(List.of(item(frequency)))).doesNotThrowAnyException();
    }

    @Test
    void aWordingNotReadIsAskedOnTheItemsOwnField() {
        List<Map<String, Object>> items = List.of(item("QD"), item("SP + AQ"));
        assertThatThrownBy(() -> OrderSetItemPrnRules.requireValid(items))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "orderItems[1].frequencyConfirmed");
    }

    /**
     * QA D1452: a set saved when "3 fois par jour pendant 5 jours" was accepted is not stopped at apply, where nobody
     * can answer: its order is created and flagged on the MAR. A save is still asked, and a condition still refused.
     */
    @Test
    void aSavedSetIsNotStoppedAtApplyByAQuestion() {
        Map<String, Object> saved = item("3 fois par jour pendant 5 jours");
        List<Map<String, Object>> set = List.of(saved);
        assertThatThrownBy(() -> OrderSetItemPrnRules.requireValid(set))
            .hasFieldOrPropertyWithValue("field", "orderItems[0].frequencyConfirmed");
        assertThatCode(() -> OrderSetItemPrnRules.requireValidToApply(set)).doesNotThrowAnyException();
        assertThat(OrderSetItemPrnRules.frequencyAnsweredAtApply(saved)).isTrue();
        assertThat(OrderSetItemPrnRules.frequencyAnsweredAtApply(item("BID"))).isFalse();
        assertThat(OrderSetItemPrnRules.frequencyAnsweredAtApply(item("pour douleur"))).isFalse();
        List<Map<String, Object>> condition = List.of(item("pour douleur"));
        assertThatThrownBy(() -> OrderSetItemPrnRules.requireValidToApply(condition))
            .hasFieldOrPropertyWithValue("field", "orderItems[0].asNeeded");
    }

    @Test
    void theAuthorsAnswerStaysOnTheItem() {
        Map<String, Object> confirmed = Map.of("orderType", "MEDICATION", "medicationName", "Fansidar",
            "frequency", "SP + AQ", "frequencyConfirmed", true);
        assertThat(OrderSetItemPrnRules.frequencyConfirmed(confirmed)).isTrue();
        assertThat(OrderSetItemPrnRules.frequencyConfirmed(item("SP + AQ"))).isFalse();
        assertThatCode(() -> OrderSetItemPrnRules.requireValid(List.of(confirmed))).doesNotThrowAnyException();
    }

    /** D1395: a condition is not answered by confirming it, on an item either. */
    @Test
    void aConditionStaysRefusedOnTheTick() {
        Map<String, Object> confirmed = Map.of("orderType", "MEDICATION", "medicationName", "Morphine",
            "frequency", "toutes les 6 h pour douleur", "frequencyConfirmed", true);
        assertThatThrownBy(() -> OrderSetItemPrnRules.requireValid(List.of(confirmed)))
            .hasFieldOrPropertyWithValue("field", "orderItems[0].asNeeded");
    }

    /** QA R108-03: an item's duration is written with its unit; a set saved before still applies. */
    @Test
    void aDurationWithoutItsUnitIsRefusedWhenTheSetIsWritten() {
        Map<String, Object> bare = Map.of("orderType", "MEDICATION", "medicationName", "Amoxicilline",
            "frequency", "TID", "duration", "3");
        Map<String, Object> number = Map.of("orderType", "MEDICATION", "medicationName", "Amoxicilline",
            "frequency", "TID", "duration", 3);
        Map<String, Object> withUnit = Map.of("orderType", "MEDICATION", "medicationName", "Amoxicilline",
            "frequency", "TID", "duration", "3 jours");
        assertThatThrownBy(() -> OrderSetItemPrnRules.requireValid(List.of(withUnit, bare)))
            .isInstanceOf(FieldBusinessException.class)
            .hasFieldOrPropertyWithValue("field", "orderItems[1].duration");
        assertThatThrownBy(() -> OrderSetItemPrnRules.requireValid(List.of(number)))
            .hasFieldOrPropertyWithValue("field", "orderItems[0].duration");
        assertThatCode(() -> OrderSetItemPrnRules.requireValid(List.of(withUnit))).doesNotThrowAnyException();
        assertThatCode(() -> OrderSetItemPrnRules.requireValidToApply(List.of(bare))).doesNotThrowAnyException();
    }
}
