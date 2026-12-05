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

    /**
     * Makes sure the counter row of {@code hospitalId} for {@code year} exists, starting at 0. Two first credit
     * notes of a year at once both arrive here: the second waits for the first one's transaction, then inserts
     * nothing, and both go on to {@link #findForUpdate} on the one row. Never a unique-key failure.
     */
    @org.springframework.data.jpa.repository.Modifying
    @Query(value = "INSERT INTO billing.credit_note_number_sequences"
            + " (id, hospital_id, sequence_year, last_value, created_at, updated_at)"
            + " VALUES (gen_random_uuid(), :hospitalId, :year, 0, now(), now())"
            + " ON CONFLICT (hospital_id, sequence_year) DO NOTHING", nativeQuery = true)
    int ensureRow(@Param("hospitalId") UUID hospitalId, @Param("year") int year);

    /** The counter row, locked until the transaction that writes the credit note ends. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM CreditNoteNumberSequence s WHERE s.hospitalId = :hospitalId AND s.sequenceYear = :year")
    Optional<CreditNoteNumberSequence> findForUpdate(@Param("hospitalId") UUID hospitalId, @Param("year") int year);
}
