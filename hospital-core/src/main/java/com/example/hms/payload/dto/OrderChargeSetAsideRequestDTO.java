package com.example.hms.payload.dto;

import com.example.hms.enums.OrderChargeSetAsideReason;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** QA r115: why an order leaves the list of orders to bill. */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class OrderChargeSetAsideRequestDTO {

    @NotNull(message = "{billing.orderCharge.reason.required}")
    private OrderChargeSetAsideReason reason;
}
