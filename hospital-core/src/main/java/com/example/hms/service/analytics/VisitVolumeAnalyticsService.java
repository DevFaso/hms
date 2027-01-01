package com.example.hms.service.analytics;

import com.example.hms.payload.dto.analytics.HospitalVisitsDTO;

import java.util.UUID;

/** Visits per hospital, behind the comparison chart of the surveillance page. */
public interface VisitVolumeAnalyticsService {

    /**
     * The visits each hospital received in {@code period}, totals only.
     *
     * <p>Scope follows the CALLER exactly as
     * {@link MorbidityAnalyticsService#topDiagnoses(SurveillancePeriod, int, UUID)} does: a verified
     * super-admin in global view reads every hospital, and may narrow to any one of them; anyone
     * else reads the hospital the request acts at. A {@code hospitalFilter} naming any other
     * hospital answers as unknown (404), never with its count.
     */
    HospitalVisitsDTO visitsByHospital(SurveillancePeriod period, UUID hospitalFilter);

    /**
     * The visits one hospital received from {@code from} (included) to {@code to} (excluded): the
     * count behind {@link #visitsByHospital}, for code that reports the same figure elsewhere (the
     * DHIS2 export). A total only.
     *
     * <p><strong>No scope is checked here.</strong> The caller has already established that the
     * request may act for {@code hospitalId}; never pass an id taken from a request unchecked.
     */
    long receivedVisitsAt(UUID hospitalId, java.time.LocalDateTime from, java.time.LocalDateTime to);
}
