package com.example.hms.service.notification;

import com.example.hms.model.ImagingOrder;

/** Lets a test of another package ask the notice's own « is this urgent work » question. */
public final class UrgentOrderNoticesTestAccess {

    private UrgentOrderNoticesTestAccess() {
    }

    public static boolean urgentWork(ImagingOrder order, boolean awaitsPhysician) {
        return UrgentOrderNotices.isUrgentWork(order.getStatus(), order.getPriority(), awaitsPhysician);
    }

    public static boolean urgentWork(UrgentOrderNotices.ImagingBefore before) {
        return UrgentOrderNotices.isUrgentWork(before.status(), before.priority(), before.awaitedPhysician());
    }
}
