package com.example.hms.service.support;

import com.example.hms.exception.FieldBusinessException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Owner decision: a sample collected before its order was entered is accepted with a short reason. */
class OrderTimelineTest {

    private static final LocalDateTime ORDERED = LocalDateTime.of(2026, 12, 1, 9, 10, 42);
    private static final LocalDateTime EARLY = LocalDateTime.of(2026, 12, 1, 9, 9);

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "   "})
    void withoutAReasonTheCollectionTimeIsRefused(String reason) {
        assertThatThrownBy(() -> OrderTimeline.reasonBeforeOrder(EARLY, ORDERED, reason))
            .isInstanceOfSatisfying(FieldBusinessException.class,
                refused -> assertThat(refused.getField()).isEqualTo("collectedAt"));
    }

    @Test
    void aReasonTooShortOrTooLongIsRefusedOnItself() {
        for (String reason : new String[] {" ab ", "x".repeat(501)}) {
            assertThatThrownBy(() -> OrderTimeline.reasonBeforeOrder(EARLY, ORDERED, reason))
                .isInstanceOfSatisfying(FieldBusinessException.class,
                    refused -> assertThat(refused.getField()).isEqualTo("collectedBeforeOrderReason"));
        }
    }

    @Test
    void aReasonIsKeptTrimmed() {
        assertThat(OrderTimeline.reasonBeforeOrder(EARLY, ORDERED, "  Emergency draw  ")).isEqualTo("Emergency draw");
        assertThat(OrderTimeline.reasonBeforeOrder(EARLY, ORDERED, "abc")).isEqualTo("abc");
        assertThat(OrderTimeline.reasonBeforeOrder(EARLY, ORDERED, "x".repeat(500))).hasSize(500);
    }

    @Test
    void anOrdinaryCollectionNeedsNoneAndKeepsNone() {
        assertThat(OrderTimeline.reasonBeforeOrder(ORDERED.withSecond(0), ORDERED, null)).isNull();
        assertThat(OrderTimeline.reasonBeforeOrder(ORDERED.plusHours(1), ORDERED, "not needed")).isNull();
        assertThat(OrderTimeline.reasonBeforeOrder(null, ORDERED, null)).isNull();
        assertThat(OrderTimeline.reasonBeforeOrder(EARLY, null, null)).isNull();
    }
}
