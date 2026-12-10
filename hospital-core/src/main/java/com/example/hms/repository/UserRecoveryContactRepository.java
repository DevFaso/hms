package com.example.hms.repository;

import com.example.hms.model.UserRecoveryContact;
import com.example.hms.enums.RecoveryContactType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface UserRecoveryContactRepository extends JpaRepository<UserRecoveryContact, UUID> {

    List<UserRecoveryContact> findByUserId(UUID userId);

    long countByUserId(UUID userId);

    long countByUserIdAndVerifiedTrue(UUID userId);

    boolean existsByUserIdAndPrimaryContactTrue(UUID userId);

    /** A holder has a small contact set: compare its decrypted values, including stale or missing entries. */
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    default Optional<UserRecoveryContact> findByUserIdAndContactTypeAndContactValueIgnoreCase(UUID userId,
            RecoveryContactType contactType, String contactValue) {
        if (userId == null || contactType == null || contactValue == null) return Optional.empty();
        var matches = findByUserId(userId).stream().filter(contact -> contact.getContactType() == contactType)
            .filter(contact -> com.example.hms.security.index.ContactIdentifierIndexes.sameRecovery(
                contactType, contact.getContactValue(), contactValue)).limit(2).toList();
        if (matches.size() > 1) throw new org.springframework.dao.IncorrectResultSizeDataAccessException(1);
        return matches.stream().findFirst();
    }
}
