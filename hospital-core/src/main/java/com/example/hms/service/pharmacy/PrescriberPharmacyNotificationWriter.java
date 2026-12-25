package com.example.hms.service.pharmacy;

import com.example.hms.service.i18n.NotificationLocalizer;
import com.example.hms.service.i18n.NotificationText;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.enums.RoutingDecisionStatus;
import com.example.hms.enums.RoutingType;
import com.example.hms.model.pharmacy.PrescriptionRoutingDecision;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.pharmacy.PrescriptionRoutingDecisionRepository;
import com.example.hms.service.NotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

/**
 * The after-commit half of {@link PrescriberPharmacyNotifier}: reloads the
 * prescription in a transaction of its own, walks {@code staff.user} while a
 * session exists, and writes the notification row.
 *
 * <p>Separate from the notifier so the REQUIRES_NEW proxy is a real one — a
 * self-invocation inside the notifier would run with no transaction at all
 * and the first LAZY read would throw.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class PrescriberPharmacyNotificationWriter {

    /** {@code Notification.type} for every pharmacy outcome; the inbox groups on it. */
    public static final String NOTIFICATION_TYPE = "PHARMACY_EVENT";

    private static final String KEY_PREFIX = "prescription.pharmacy.event.";

    /** The timeout has no status of its own (the row is PARTNER_REJECTED), so its key is named here. */
    static final String PARTNER_TIMED_OUT_KEY = KEY_PREFIX + "PARTNER_TIMED_OUT";
    /** A partner's dispense of an order the prescriber had withdrawn; the row stays withdrawn. */
    static final String PARTNER_DISPENSED_WITHDRAWN_KEY = KEY_PREFIX + "PARTNER_DISPENSED_WITHDRAWN";
    private static final String PATIENT_FALLBACK_KEY = "prescription.pharmacy.patientFallback";

    private final PrescriptionRepository prescriptionRepository;
    private final PrescriptionRoutingDecisionRepository routingDecisionRepository;
    private final NotificationService notificationService;

    /** QA D3940: the fills of the order, to name a substituted product; absent in a pure-unit test. */
    private com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository;

    @org.springframework.beans.factory.annotation.Autowired
    public void setDispenseRepository(com.example.hms.repository.pharmacy.DispenseRepository dispenseRepository) {
        this.dispenseRepository = dispenseRepository;
    }

    /**
     * @return true when a notification was written, false when the
     *         prescription or its prescriber account could not be resolved
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean write(UUID prescriptionId, PrescriptionStatus event) {
        return writeMessage(prescriptionId, KEY_PREFIX + event.name(), event);
    }

    /**
     * The partner never answered and the offer was withdrawn after the
     * timeout. The row is PARTNER_REJECTED like a refusal, and names the
     * partner the same way, but the message says what happened.
     *
     * @return as {@link #write}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean writePartnerTimedOut(UUID prescriptionId) {
        return writeMessage(prescriptionId, PARTNER_TIMED_OUT_KEY, PrescriptionStatus.PARTNER_REJECTED);
    }

    /**
     * The partner confirmed a dispense of an order the prescriber had already
     * withdrawn. The prescription keeps its withdrawn status; the message
     * names the partner and asks the prescriber to check with the patient.
     *
     * @return as {@link #write}
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean writePartnerDispensedAfterWithdrawal(UUID prescriptionId) {
        return writeMessage(prescriptionId, PARTNER_DISPENSED_WITHDRAWN_KEY, PrescriptionStatus.PARTNER_DISPENSED);
    }

    private boolean writeMessage(UUID prescriptionId, String key, PrescriptionStatus event) {
        Prescription prescription = prescriptionRepository.findById(prescriptionId).orElse(null);
        if (prescription == null) {
            log.warn("Prescriber notification skipped: prescription {} not found", prescriptionId);
            return false;
        }
        String username = prescriberUsername(prescription);
        if (username == null) {
            log.warn("Prescriber notification skipped: prescription {} has no prescriber account",
                    prescriptionId);
            return false;
        }
        NotificationText text = message(prescription, key, event);
        // The service caps the stored French text to the column.
        notificationService.createNotification(text.key(), text.args(), username, NOTIFICATION_TYPE, prescriptionId);
        return true;
    }

    private static String prescriberUsername(Prescription prescription) {
        Staff staff = prescription.getStaff();
        User user = staff != null ? staff.getUser() : null;
        return user != null ? user.getUsername() : null;
    }

    /**
     * Rendered in the prescriber's language when they read it (QA D665): the
     * row is persisted once and read later, not by whoever triggered it.
     *
     * <p>The clarification body names the medication only. The pharmacist's
     * question is clinical narrative, stored encrypted on the prescription
     * where the prescriber reads it; the notification row is plaintext and
     * 255 characters wide, so it must not carry the question (or the patient).
     */
    private NotificationText message(Prescription prescription, String key, PrescriptionStatus event) {
        String medication = prescription.getMedicationName() != null
                ? prescription.getMedicationName() : "";
        if (event == PrescriptionStatus.PENDING_CLARIFICATION) {
            return NotificationText.of(key, medication);
        }
        Object patient = patientName(prescription.getPatient());
        // QA D3940 (r77): a fill of another product names it. The notice said « Ibuprofène 400 mg a été entièrement
        // délivré » when amoxicillin had been given in its place.
        String substituted = substitutedProducts(prescription, event);
        if (substituted != null) {
            // R117-D-12: the notice says why, as the pharmacist recorded it.
            String why = substitutionReasons(prescription);
            if (why != null) {
                return NotificationText.of(event == PrescriptionStatus.DISPENSED
                        ? DISPENSED_SUBSTITUTED_REASON_KEY : PARTIALLY_FILLED_SUBSTITUTED_REASON_KEY,
                        medication, patient, substituted, why);
            }
            String substitutedKey = event == PrescriptionStatus.DISPENSED
                    ? DISPENSED_SUBSTITUTED_KEY : PARTIALLY_FILLED_SUBSTITUTED_KEY;
            return NotificationText.of(substitutedKey, medication, patient, substituted);
        }
        Object third = switch (event) {
            case PARTNER_ACCEPTED, PARTNER_REJECTED, PARTNER_DISPENSED -> partnerName(prescription);
            default -> "";
        };
        return NotificationText.of(key, medication, patient, third);
    }

    /** QA D3940: the fill notices of an order (partly) filled with a substitute, which name it. */
    static final String DISPENSED_SUBSTITUTED_KEY = KEY_PREFIX + "DISPENSED_SUBSTITUTED";
    static final String PARTIALLY_FILLED_SUBSTITUTED_KEY = KEY_PREFIX + "PARTIALLY_FILLED_SUBSTITUTED";

    /** R117-D-12: the same notices with the reason of the substitution. */
    static final String DISPENSED_SUBSTITUTED_REASON_KEY = KEY_PREFIX + "DISPENSED_SUBSTITUTED_REASON";
    static final String PARTIALLY_FILLED_SUBSTITUTED_REASON_KEY = KEY_PREFIX + "PARTIALLY_FILLED_SUBSTITUTED_REASON";

    /** The reasons recorded on the order's substituted fills, joined, or null when none was written. */
    private String substitutionReasons(Prescription prescription) {
        java.util.List<String> reasons = dispenseRepository.findSubstitutionReasons(prescription.getId());
        if (reasons == null) {
            return null;
        }
        java.util.List<String> written = reasons.stream().filter(r -> r != null && !r.isBlank()).map(String::trim)
                .distinct().sorted().toList();
        return written.isEmpty() ? null : String.join(" ; ", written);
    }

    /** The substituted products of an in-house fill notice, joined, or null when none. */
    private String substitutedProducts(Prescription prescription, PrescriptionStatus event) {
        if (dispenseRepository == null
                || (event != PrescriptionStatus.DISPENSED && event != PrescriptionStatus.PARTIALLY_FILLED)) {
            return null;
        }
        java.util.List<String> names = dispenseRepository.findSubstitutedProductNames(prescription.getId()).stream()
                .filter(n -> n != null && !n.isBlank()).map(String::trim).distinct().sorted().toList();
        return names.isEmpty() ? null : String.join(", ", names);
    }

    /**
     * Which partner the message names.
     *
     * <p>The prescription's own pharmacy columns are cleared when a partner
     * refuses (the work queue must group the row under the in-house
     * dispensary), and this writer reads the committed row — so a refusal
     * would otherwise always say "the partner pharmacy" and never name who
     * refused. The routing decisions are the durable record of that, so fall
     * back to the newest one that carries a target pharmacy.
     */
    private Object partnerName(Prescription prescription) {
        String name = prescription.getPharmacyName();
        if (name != null && !name.isBlank()) {
            return name;
        }
        String fromDecision = latestPartnerPharmacyName(prescription);
        if (fromDecision != null) {
            return fromDecision;
        }
        return NotificationLocalizer.key("prescription.pharmacy.partnerFallback");
    }

    private String latestPartnerPharmacyName(Prescription prescription) {
        for (PrescriptionRoutingDecision decision
                : routingDecisionRepository.findByPrescriptionIdOrderByDecidedAtDesc(prescription.getId())) {
            if (decision.getRoutingType() == RoutingType.PARTNER
                    && decision.getStatus() != RoutingDecisionStatus.CANCELLED
                    && decision.getTargetPharmacy() != null
                    && decision.getTargetPharmacy().getName() != null
                    && !decision.getTargetPharmacy().getName().isBlank()) {
                return decision.getTargetPharmacy().getName();
            }
        }
        return null;
    }

    private Object patientName(Patient patient) {
        if (patient == null) {
            return NotificationLocalizer.key(PATIENT_FALLBACK_KEY);
        }
        String first = patient.getFirstName() != null ? patient.getFirstName().trim() : "";
        String last = patient.getLastName() != null ? patient.getLastName().trim() : "";
        String full = (first + " " + last).trim();
        return full.isEmpty()
                ? NotificationLocalizer.key(PATIENT_FALLBACK_KEY)
                : full;
    }
}
