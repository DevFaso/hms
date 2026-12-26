package com.example.hms.mapper.pharmacy;

import com.example.hms.enums.DispenseCheck;
import com.example.hms.enums.DispenseStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.payload.dto.pharmacy.DispenseRequestDTO;
import com.example.hms.payload.dto.pharmacy.DispenseResponseDTO;

import java.util.Arrays;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class DispenseMapper {

    public record DispenseContext(
            Prescription prescription,
            Patient patient,
            Pharmacy pharmacy,
            StockLot stockLot,
            User dispensedByUser,
            User verifiedByUser,
            MedicationCatalogItem medicationCatalogItem
    ) {}

    public DispenseResponseDTO toResponseDTO(Dispense entity) {
        if (entity == null) {
            return null;
        }

        return DispenseResponseDTO.builder()
            .id(entity.getId())
            .prescriptionId(entity.getPrescription() != null ? entity.getPrescription().getId() : null)
            .patientId(entity.getPatient() != null ? entity.getPatient().getId() : null)
            // QA D1058 (round 18): the name is mapped here, for every read. Only
            // GET /dispenses/{id} used to add it, so the pharmacy checkout picker
            // (the pharmacy's list) read "Non renseigné" on every row.
            .patientName(patientNameOf(entity.getPatient()))
            .patientMrn(PatientIdentityLine.mrnOf(entity.getPatient(), hospitalIdOf(entity.getPharmacy())))
            .patientDateOfBirth(PatientIdentityLine.dateOfBirthOf(entity.getPatient()))
            .pharmacyId(entity.getPharmacy() != null ? entity.getPharmacy().getId() : null)
            .pharmacyName(pharmacyNameOf(entity.getPharmacy()))
            .stockLotId(entity.getStockLot() != null ? entity.getStockLot().getId() : null)
            .dispensedBy(entity.getDispensedByUser() != null ? entity.getDispensedByUser().getId() : null)
            .dispensedByName(displayNameOf(entity.getDispensedByUser()))
            .verifiedBy(entity.getVerifiedByUser() != null ? entity.getVerifiedByUser().getId() : null)
            .medicationCatalogItemId(entity.getMedicationCatalogItem() != null
                ? entity.getMedicationCatalogItem().getId() : null)
            .medicationName(entity.getMedicationName())
            .quantityRequested(entity.getQuantityRequested())
            .quantityDispensed(entity.getQuantityDispensed())
            .unit(entity.getUnit())
            .orderQuantity(entity.getOrderQuantity())
            .orderUnit(entity.getOrderUnit())
            .substitution(entity.isSubstitution())
            .substitutionReason(entity.getSubstitutionReason())
            .status(entity.getStatus() != null ? entity.getStatus().name() : null)
            .closedCircuitEligible(closedCircuitEligibleOf(entity))
            .notes(entity.getNotes())
            .dispensedAt(entity.getDispensedAt())
            .verificationStatus(entity.getVerificationStatus() != null
                ? entity.getVerificationStatus().name() : null)
            .scanVerifiedAt(entity.getScanVerifiedAt())
            .verificationOverrides(parseOverrides(entity.getVerificationOverrides()))
            .verificationOverrideReason(entity.getVerificationOverrideReason())
            .billingDeferredReason(entity.getBillingDeferredReason())
            .billingDeferredAt(entity.getBillingDeferredAt())
            .billingDeferralId(entity.getBillingDeferralId())
            .preparedBy(entity.getPreparedByUser() != null ? entity.getPreparedByUser().getId() : null)
            .preparedByName(displayNameOf(entity.getPreparedByUser()))
            .readyAt(entity.getPreparedByUser() != null ? entity.getCreatedAt() : null)
            .cancelReason(entity.getCancelReason() != null ? entity.getCancelReason().name() : null)
            .cancelNote(entity.getCancelNote())
            .createdAt(entity.getCreatedAt())
            .updatedAt(entity.getUpdatedAt())
            .build();
    }

    /**
     * First and last name, or null. The user is a LAZY association: inside
     * the service's transaction reading it loads the row; on the idempotency
     * replay path the entity is mapped outside any transaction, and a display
     * name is not worth failing a dispense response over, so a detached proxy
     * answers null there rather than throwing.
     */
    public static String displayNameOf(User user) {
        if (user == null) {
            return null;
        }
        try {
            String first = user.getFirstName() != null ? user.getFirstName().trim() : "";
            String last = user.getLastName() != null ? user.getLastName().trim() : "";
            String full = (first + " " + last).trim();
            return full.isEmpty() ? null : full;
        } catch (org.hibernate.LazyInitializationException detached) {
            return null;
        }
    }

    /**
     * The patient's full name (middle name included), or null. A LAZY
     * association: a detached proxy on the idempotency replay path answers
     * null rather than failing the response, as {@link #displayNameOf} does.
     */
    static String patientNameOf(Patient patient) {
        if (patient == null) {
            return null;
        }
        try {
            return patient.getFullName();
        } catch (org.hibernate.LazyInitializationException detached) {
            return null;
        }
    }

    /** The hospital of a fill's pharmacy, or null; a detached proxy answers null. */
    static java.util.UUID hospitalIdOf(Pharmacy pharmacy) {
        try {
            return pharmacy != null && pharmacy.getHospital() != null ? pharmacy.getHospital().getId() : null;
        } catch (org.hibernate.LazyInitializationException detached) {
            return null;
        }
    }

    /**
     * Whether the fill may come back under the closed-circuit exception. It reads the order and the pharmacy,
     * both LAZY: a row mapped outside its session with neither loaded answers false, never an error. The offer
     * is only a hint to the screen; the return itself checks again inside its own transaction.
     */
    static boolean closedCircuitEligibleOf(Dispense entity) {
        try {
            return com.example.hms.service.pharmacy.ClosedCircuitReturn.eligible(entity, entity.getPharmacy());
        } catch (org.hibernate.LazyInitializationException detached) {
            return false;
        }
    }

    /** The pharmacy's name, or null; a detached proxy answers null. */
    static String pharmacyNameOf(Pharmacy pharmacy) {
        if (pharmacy == null) {
            return null;
        }
        try {
            return pharmacy.getName();
        } catch (org.hibernate.LazyInitializationException detached) {
            return null;
        }
    }

    /**
     * The column holds a JSON array of {@link DispenseCheck} names. Parsed by
     * matching against the enum rather than by reading the JSON, so a
     * malformed or hand-edited value yields the checks it does name and
     * silently drops anything that is not a real check — a display field
     * must not be able to fail a dispense read.
     */
    private List<String> parseOverrides(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        return Arrays.stream(DispenseCheck.values())
            .map(Enum::name)
            .filter(name -> json.contains("\"" + name + "\""))
            .toList();
    }

    public Dispense toEntity(DispenseRequestDTO dto, DispenseContext ctx) {
        if (dto == null) {
            return null;
        }

        return Dispense.builder()
            .prescription(ctx.prescription())
            .patient(ctx.patient())
            .pharmacy(ctx.pharmacy())
            .stockLot(ctx.stockLot())
            .dispensedByUser(ctx.dispensedByUser())
            .verifiedByUser(ctx.verifiedByUser())
            .medicationCatalogItem(ctx.medicationCatalogItem())
            .medicationName(dto.getMedicationName())
            .quantityRequested(dto.getQuantityRequested())
            .quantityDispensed(dto.getQuantityDispensed())
            .unit(dto.getUnit())
            .substitution(Boolean.TRUE.equals(dto.getSubstitution()))
            .substitutionReason(dto.getSubstitutionReason())
            // COMPLETED or PARTIAL only: DispenseServiceImpl refuses PENDING and
            // CANCELLED before mapping (AC-15), and the ready path sets PENDING
            // itself after mapping.
            .status(dto.getStatus() != null ? dto.getStatus() : DispenseStatus.COMPLETED)
            .notes(dto.getNotes())
            // Roadmap row 4 / T-68: blank → null so the partial UNIQUE
            // index (uq_disp_idempotency_key) ignores opted-out callers.
            .idempotencyKey(blankToNull(dto.getIdempotencyKey()))
            .build();
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
