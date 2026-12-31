package com.example.hms.service.pharmacy;

import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Prescription;
import com.example.hms.payload.dto.pharmacy.DispensePatientStripDTO;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.service.InpatientOrderEnd;
import com.example.hms.service.PatientStoryboardService;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * R116-RT1-M1: the patient strip of the dispense form. It opens from a prescription on the caller's own work
 * queue, never from a patient id alone: the order must belong to the active hospital, still be on the queue (a
 * ward order leaves it when its stay ends, QA D757), and be that patient's.
 *
 * <p>QA r126 A-02: it also opens from an order of the active hospital that waits for its paediatric dose review.
 * That order is not signed yet, so it is on no queue, and the reviewer judged a child's dose without the age
 * or the weight. Same roles, same hospital, same patient check; once reviewed or withdrawn it closes again.
 */
@Service
@RequiredArgsConstructor
public class DispensePatientStripService {

    private static final String PRESCRIPTION_NOT_FOUND = "prescription.notfound";

    private final PrescriptionRepository prescriptionRepository;
    private final RoleValidator roleValidator;
    private final PatientStoryboardService patientStoryboardService;

    @Transactional(readOnly = true)
    public DispensePatientStripDTO stripFor(UUID prescriptionId, UUID patientId) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            // A fill happens at one hospital's dispensary; there is no global one.
            throw new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND);
        }
        Prescription prescription = prescriptionRepository.findById(prescriptionId)
            .filter(rx -> rx.getHospital() != null && hospitalId.equals(rx.getHospital().getId()))
            .filter(rx -> rx.getPatient() != null && rx.getPatient().getId().equals(patientId))
            .filter(rx -> awaitsDoseReview(rx) || DispenseServiceImpl.WORK_QUEUE_STATUSES.contains(rx.getStatus()))
            .filter(rx -> !InpatientOrderEnd.endedWithItsStay(rx))
            .orElseThrow(() -> new ResourceNotFoundException(PRESCRIPTION_NOT_FOUND));
        return patientStoryboardService.getDispenseStrip(prescription.getPatient().getId(), hospitalId);
    }

    private static boolean awaitsDoseReview(Prescription rx) {
        return rx.isPediatricDoseReviewRequired() && rx.getPediatricDoseReviewedAt() == null
            && (rx.getStatus() == null || !rx.getStatus().isWithdrawn());
    }
}
