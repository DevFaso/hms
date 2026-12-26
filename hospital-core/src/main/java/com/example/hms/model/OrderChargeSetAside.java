package com.example.hms.model;

import com.example.hms.enums.OrderChargeSetAsideReason;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * QA r115 (V740): a cashier's decision that an order listed to bill ({@code OrderChargeService}) is not to be charged
 * by the system: it is on an invoice typed by hand, or the hospital does not charge for it. One per order.
 */
@Entity
@Table(
    name = "order_charge_set_asides",
    schema = "billing",
    uniqueConstraints = @UniqueConstraint(name = "uq_order_charge_set_aside",
        columnNames = {"hospital_id", "order_type", "order_id"})
)
@Getter @Setter @NoArgsConstructor @AllArgsConstructor @Builder
@ToString
@EqualsAndHashCode(callSuper = true, onlyExplicitlyIncluded = true)
public class OrderChargeSetAside extends BaseEntity {

    @Column(name = "hospital_id", nullable = false)
    private UUID hospitalId;

    /** The {@code BillableOrderType} of the order. */
    @Column(name = "order_type", nullable = false, length = 30)
    private String orderType;

    @Column(name = "order_id", nullable = false)
    private UUID orderId;

    @Enumerated(EnumType.STRING)
    @Column(name = "reason", nullable = false, length = 30)
    private OrderChargeSetAsideReason reason;

    @Column(name = "decided_by", nullable = false)
    private UUID decidedBy;

    @Column(name = "decided_at", nullable = false)
    private LocalDateTime decidedAt;
}
