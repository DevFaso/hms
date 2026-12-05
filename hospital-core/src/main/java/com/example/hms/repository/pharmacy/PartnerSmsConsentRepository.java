package com.example.hms.repository.pharmacy;

import com.example.hms.model.pharmacy.PartnerSmsConsent;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PartnerSmsConsentRepository extends JpaRepository<PartnerSmsConsent, UUID> {

    /** The latest consent to an SMS offer of this prescription to this pharmacy (K4-M3 rule (a)). */
    Optional<PartnerSmsConsent> findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(
        UUID prescriptionId, UUID pharmacyId);
}
