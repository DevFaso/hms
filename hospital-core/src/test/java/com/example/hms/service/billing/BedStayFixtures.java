package com.example.hms.service.billing;

import com.example.hms.model.AdmissionBedStay;
import com.example.hms.repository.AdmissionBedStayRepository;

import java.time.LocalDateTime;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QA R101-04: bed periods for the checkout tests whose subject is not the bed (V680). */
public final class BedStayFixtures {

    private BedStayFixtures() {
    }

    /** Every stay lay in one structured bed from before its admission and still does: the whole stay is bed days. */
    public static AdmissionBedStayRepository inBedTheWholeStay() {
        AdmissionBedStayRepository bedStays = mock(AdmissionBedStayRepository.class);
        when(bedStays.findByAdmissionIdAndHospitalIdOrderByStartedAtAsc(any(), any()))
            .thenReturn(List.of(period(java.util.UUID.randomUUID(), LocalDateTime.of(2000, 1, 1, 0, 0), null)));
        return bedStays;
    }

    /** One period: {@code bedId} null is a room typed as free text; {@code endedAt} null is still held. */
    public static AdmissionBedStay period(java.util.UUID bedId, LocalDateTime startedAt, LocalDateTime endedAt) {
        return AdmissionBedStay.builder().bedId(bedId).startedAt(startedAt).endedAt(endedAt).build();
    }
}
