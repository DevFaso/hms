package com.example.hms.service.pharmacy;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Prescription;
import com.example.hms.repository.pharmacy.DispenseRepository;
import com.example.hms.service.impl.OrderReviewHoldServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Review of #1413: the renewal gate reads an order that left the pharmacy the way the rest of the code does. */
@DisplayName("PrescriptionFirstFill")
class PrescriptionFirstFillTest {

    private final DispenseRepository fills = mock(DispenseRepository.class);
    private final PrescriptionFirstFill firstFill = new PrescriptionFirstFill(fills);

    private static Prescription order(PrescriptionStatus status) {
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setStatus(status);
        return rx;
    }

    @Test
    @DisplayName("an order printed for the patient (filled at an outside pharmacy, no fill row here) has had its first fill")
    void printedForThePatientCountsAsFilled() {
        Prescription printed = order(PrescriptionStatus.PRINTED_FOR_PATIENT);

        assertThat(firstFill.filled(printed)).isTrue();
        assertThat(firstFill.filledAmong(List.of(printed))).containsExactly(printed.getId());
    }

    @Test
    @DisplayName("an order still at the pharmacy, with no fill, has not")
    void anOrderNotLeftIsNotFilled() {
        Prescription signed = order(PrescriptionStatus.SIGNED);

        assertThat(firstFill.filled(signed)).isFalse();
        assertThat(firstFill.filledAmong(List.of(signed))).isEmpty();
    }

    @Test
    @DisplayName("every status the order review reads as a finished order counts as filled")
    @SuppressWarnings("unchecked")
    void agreesWithTheOrderReviewsFinishedStatuses() throws ReflectiveOperationException {
        Field finished = OrderReviewHoldServiceImpl.class.getDeclaredField("FINISHED");
        finished.setAccessible(true);
        Set<PrescriptionStatus> reviewFinished = (Set<PrescriptionStatus>) finished.get(null);

        assertThat(PrescriptionFirstFill.FILLED_STATUSES).containsAll(reviewFinished);
    }
}
