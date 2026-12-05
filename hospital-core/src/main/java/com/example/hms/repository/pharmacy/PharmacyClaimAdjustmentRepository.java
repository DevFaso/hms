package com.example.hms.repository.pharmacy;

import com.example.hms.model.pharmacy.PharmacyClaimAdjustment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

/** QA D5041 (r83, V491): the changes patient returns made to pharmacy claims. */
@Repository
public interface PharmacyClaimAdjustmentRepository extends JpaRepository<PharmacyClaimAdjustment, UUID> {

    List<PharmacyClaimAdjustment> findByClaimIdOrderByCreatedAtAsc(UUID claimId);

    boolean existsByClaimIdAndReturnTransactionId(UUID claimId, UUID returnTransactionId);
}
