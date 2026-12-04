package com.example.hms.repository.platform;

import com.example.hms.enums.platform.SmsDeliveryState;
import com.example.hms.model.platform.SmsDeliveryReceipt;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

/**
 * V474 (QA D4712). Platform bookkeeping: a receipt names no hospital, so it is
 * matched by the provider's message id alone; the desk's read is scoped by the
 * invitation AND its hospital.
 */
public interface SmsDeliveryReceiptRepository extends JpaRepository<SmsDeliveryReceipt, UUID> {

    /** The message a receipt is about, locked so two receipts for it apply one after the other. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select r from SmsDeliveryReceipt r where r.provider = :provider and r.providerMessageId = :messageId")
    Optional<SmsDeliveryReceipt> lockByProviderMessageId(@Param("provider") String provider,
                                                         @Param("messageId") String messageId);

    /** The latest tracked message of one invitation at one hospital. */
    Optional<SmsDeliveryReceipt> findFirstByAssignmentIdAndHospitalIdAndPurposeOrderByAcceptedAtDesc(
        UUID assignmentId, UUID hospitalId, String purpose);

    /** Messages accepted before {@code cutoff} that never had a receipt become NO_RECEIPT. */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("update SmsDeliveryReceipt r set r.state = :noReceipt, r.stateChangedAt = :now, r.updatedAt = :now "
        + "where r.state = :accepted and r.acceptedAt < :cutoff")
    int markWithoutReceipt(@Param("accepted") SmsDeliveryState accepted,
                           @Param("noReceipt") SmsDeliveryState noReceipt,
                           @Param("cutoff") LocalDateTime cutoff,
                           @Param("now") LocalDateTime now);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query("delete from SmsDeliveryReceipt r where r.acceptedAt < :cutoff")
    int deleteAcceptedBefore(@Param("cutoff") LocalDateTime cutoff);
}
