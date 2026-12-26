package com.example.hms.event;

import com.example.hms.service.billing.BillableOrderType;

import java.util.UUID;

/**
 * QA r115: an order was carried out (an act completed, a transfusion finished). Published by the clinic; billing
 * listens after the commit and bills the order when no visit does ({@code OrderChargeService}). Ids only.
 */
public record BillableOrderServedEvent(BillableOrderType type, UUID orderId, UUID hospitalId) {
}
