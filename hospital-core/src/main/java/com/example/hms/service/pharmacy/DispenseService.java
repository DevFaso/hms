package com.example.hms.service.pharmacy;

import com.example.hms.enums.QueueClaimFilter;
import com.example.hms.payload.dto.pharmacy.CancelReadyRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseResponseDTO;
import com.example.hms.payload.dto.pharmacy.HandOverRequestDTO;
import com.example.hms.payload.dto.pharmacy.WorkQueuePrescriptionDTO;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.UUID;

public interface DispenseService {

    record Review(java.util.List<String> alerts, String prescriberReason) {}

    Review reviewForDispense(java.util.UUID prescriptionId);

    DispenseResponseDTO createDispense(DispenseRequestDTO dto);

    /**
     * Transactional body of {@link #createDispense}. Exposed on the interface
     * (not on the impl alone) so a Spring AOP proxy can intercept the
     * self-invocation that {@link #createDispense} performs to enforce
     * idempotency-key race recovery — see DispenseServiceImpl Javadoc for
     * the three-path flow. Callers should NOT invoke this directly; they
     * lose pre-check + race-recovery semantics if they do.
     */
    DispenseResponseDTO createDispenseTransactionally(DispenseRequestDTO dto);

    /**
     * G15: prepare a fill (stock set aside, status PENDING) and tell the
     * patient it is ready for collection. 404 when
     * {@code pharmacy.ready-for-collection.enabled} is off.
     */
    DispenseResponseDTO markReadyForCollection(DispenseRequestDTO dto);

    /** Transactional body of {@link #markReadyForCollection}; same contract as {@link #createDispenseTransactionally}. */
    DispenseResponseDTO markReadyForCollectionTransactionally(DispenseRequestDTO dto);

    /** {@code pharmacy.ready-for-collection.enabled}, for {@code GET /pharmacy/dispense/settings}. */
    boolean isReadyForCollectionEnabled();

    /** G15: hand a prepared (PENDING) fill over to the patient. */
    DispenseResponseDTO handOver(UUID dispenseId, HandOverRequestDTO request);

    /** G15: cancel a prepared (PENDING) fill; the stock is returned and the patient told. */
    DispenseResponseDTO cancelReady(UUID dispenseId, CancelReadyRequestDTO request);

    DispenseResponseDTO getDispense(UUID id);

    Page<DispenseResponseDTO> listByPrescription(UUID prescriptionId, Pageable pageable);

    /**
     * QA D241: the lots of {@code pharmacyId} that hold the prescribed drug
     * and still have stock, for the dispense lot picker.
     */
    java.util.List<com.example.hms.payload.dto.pharmacy.StockLotResponseDTO> listDispensableLots(
            UUID prescriptionId, UUID pharmacyId);

    Page<DispenseResponseDTO> listByPatient(UUID patientId, Pageable pageable);

    Page<DispenseResponseDTO> listByPharmacy(UUID pharmacyId, Pageable pageable);

    /**
     * QA D654: {@code witnessedBy} is required when the cancel returns a
     * controlled substance. QA D1069: {@code reason} is always required (it
     * voids the payment and returns the stock); it is kept on the dispense and
     * on the voided payment. There is no overload without it.
     */
    DispenseResponseDTO cancelDispense(UUID id, UUID witnessedBy, String reason);

    /**
     * Owner decision 2026-12-05: the cancel of a fill that was handed over sends its units to quarantine, never
     * back on sale. {@code closedCircuit} is the pharmacist's sign-off that an inpatient order's dose never left
     * the establishment; only then do intact units go back on the shelf.
     */
    DispenseResponseDTO cancelDispense(UUID id, UUID witnessedBy, String reason, boolean closedCircuit);

    /** Paginated list of prescriptions ready to dispense at the caller's active hospital. */
    default Page<WorkQueuePrescriptionDTO> getWorkQueue(Pageable pageable) {
        return getWorkQueue(pageable, QueueClaimFilter.ALL);
    }

    /**
     * G13: the work queue, filtered by claim ({@link QueueClaimFilter}); each
     * row carries its active claim. The filter is ignored when claims are off.
     */
    Page<WorkQueuePrescriptionDTO> getWorkQueue(Pageable pageable, QueueClaimFilter claimFilter);

    /**
     * QA D2319: the work queue of the caller's active hospital narrowed to a typed term (a patient's name,
     * their record number at this hospital, or a medication), under the same claim filter. A blank term is
     * the queue itself.
     */
    Page<WorkQueuePrescriptionDTO> searchWorkQueue(String term, Pageable pageable, QueueClaimFilter claimFilter);

    /** QA D2675 (r65): what a fill costs and how it is settled (paid, covered, « à facturer », unpaid). */
    com.example.hms.payload.dto.pharmacy.DispensePaymentStatusDTO getPaymentStatus(UUID dispenseId);
}
