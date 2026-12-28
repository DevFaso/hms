package com.example.hms.service;

import com.example.hms.payload.dto.analytics.PlatformAnalyticsDTO;

import java.util.UUID;

public interface PlatformAnalyticsService {
    /**
     * The analytics of one hospital, or of the whole platform when {@code hospitalId} is null.
     * {@code activeHospitals} is the platform's in both cases: the answer names its scope
     * ({@code hospitalId}) so the screen can say so.
     */
    PlatformAnalyticsDTO getAnalytics(int trendDays, UUID hospitalId);
}
