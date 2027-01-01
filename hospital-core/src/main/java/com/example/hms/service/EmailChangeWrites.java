package com.example.hms.service;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.EmailChangeRequest;
import com.example.hms.model.User;
import com.example.hms.repository.EmailChangeRequestRepository;
import com.example.hms.repository.PasswordResetTokenRepository;
import com.example.hms.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * The two writes of {@link OwnEmailChangeService} that can meet a unique
 * index another request just claimed, each in its own transaction. A unique
 * violation then rolls back only that inner transaction and reaches the
 * caller as a {@code DataIntegrityViolationException}, which the caller turns
 * into its answer; the caller's own transaction, and the counters and audit
 * it already recorded, are unaffected. Done in the caller's transaction
 * instead, the failed flush would mark it rollback-only and the request would
 * end as a 500.
 */
@Component
@RequiredArgsConstructor
public class EmailChangeWrites {

    private final EmailChangeRequestRepository requestRepository;
    private final UserRepository userRepository;
    private final PasswordResetTokenRepository resetTokenRepository;
    private final com.example.hms.service.notification.OwnContactRecipientProof recipientProof;

    /**
     * Insert the user's row. Two first requests racing both try; the loser
     * gets the {@code uq_email_change_user} violation, and the caller then
     * reads the winner's row.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void createRow(UUID userId) {
        requestRepository.saveAndFlush(EmailChangeRequest.builder().userId(userId).build());
    }

    /**
     * Apply the confirmed address, and delete the account's unconsumed
     * password-reset tokens in the same transaction: a reset link already
     * mailed to the OLD address would otherwise stay valid for its two hours,
     * and whoever holds the old mailbox could still reset the password after
     * the move. Flushed here, so a unique violation (another account took the
     * address after the last check) surfaces now, to the caller, and nothing
     * of this write survives it.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void applyEmail(UUID userId, String email) {
        User user = userRepository.findById(userId)
            .orElseThrow(() -> new ResourceNotFoundException("user.notFound", userId));
        user.setEmail(email);
        user.setLoginVerifiedEmail(email);
        userRepository.saveAndFlush(user);
        resetTokenRepository.deleteByUser_IdAndConsumedAtIsNull(userId);
        // In this transaction: the address and the proof on the holder's own record commit together or not at all.
        proveOnOwnRecord(userId, email);
    }
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void verifyCurrentEmail(UUID userId, String email) {
        User user = userRepository.lockForNotificationPreferences(userId)
            .orElseThrow(() -> new ResourceNotFoundException("user.notFound", userId));
        if (user.getEmail() == null || !user.getEmail().equalsIgnoreCase(email)) {
            throw new com.example.hms.exception.BusinessException("user.email.change.nopending");
        }
        user.setLoginVerifiedEmail(user.getEmail());
        userRepository.saveAndFlush(user);
        // The holder read the code at this address: their own record that carries it is proved too, in this
        // same transaction. A failure here undoes the account's proof as well and reaches the caller, whose
        // transaction then keeps the code usable for another try.
        proveOnOwnRecord(userId, user.getEmail());
    }

    /**
     * The account's own write was flushed before this, so an address taken by another account has already
     * surfaced. A constraint failure from here on is about the record's proof or its audit row, never about
     * the address: it leaves as a plain failure, so the caller does not answer "address taken" and its
     * transaction rolls back with the code still usable.
     */
    private void proveOnOwnRecord(UUID userId, String email) {
        try {
            recipientProof.emailProven(userId, email);
            userRepository.flush();
        } catch (org.springframework.dao.DataIntegrityViolationException notTheAddress) {
            throw new IllegalStateException("recipientVerification.auditMissing", notTheAddress);
        }
    }

}
