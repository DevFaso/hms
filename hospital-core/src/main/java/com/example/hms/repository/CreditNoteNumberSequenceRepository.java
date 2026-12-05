package com.example.hms.repository;

import com.example.hms.model.CreditNoteNumberSequence;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface CreditNoteNumberSequenceRepository extends JpaRepository<CreditNoteNumberSequence, UUID> {

    /** The counter row, locked until the transaction that writes the credit note ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM CreditNoteNumberSequence s WHERE s.hospitalId = :hospitalId AND s.sequenceYear = :year")
    Optional<CreditNoteNumberSequence> findForUpdate(@Param("hospitalId") UUID hospitalId, @Param("year") int year);
}
