package com.example.hms.service.billing;

import com.example.hms.enums.PriceListSystemKey;

/** Financial classification only. A routine visit still uses the booked service and clinician. */
public enum CheckInVisitType {
    CONSULTATION(null),
    CPN(PriceListSystemKey.CONSULTATION_PRENATAL),
    CPON(PriceListSystemKey.CONSULTATION_POSTNATAL),
    FOLLOW_UP(PriceListSystemKey.CONSULTATION_FOLLOW_UP),
    EMERGENCY(PriceListSystemKey.CONSULTATION_EMERGENCY);

    final PriceListSystemKey tariff;

    CheckInVisitType(PriceListSystemKey tariff) {
        this.tariff = tariff;
    }
}
