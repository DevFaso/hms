package com.example.hms.repository;

import com.example.hms.model.OrderChargeSetAside;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.UUID;

public interface OrderChargeSetAsideRepository extends JpaRepository<OrderChargeSetAside, UUID> {

    boolean existsByHospitalIdAndOrderTypeAndOrderId(UUID hospitalId, String orderType, UUID orderId);
}
