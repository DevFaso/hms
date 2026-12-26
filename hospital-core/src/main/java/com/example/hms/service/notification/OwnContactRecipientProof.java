package com.example.hms.service.notification;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.NotificationChannel;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.PhoneNumbers;
import com.example.hms.utility.TransactionCallbacks;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * A contact its holder proved on the sign-in account is proved for the holder's own patient record too.
 *
 * <p>A patient who confirms a code sent to the account's phone or e-mail (sign-in options, or a change of
 * the account's own contact) has shown the same thing the desk's recipient check shows: that they read
 * messages sent there. Until now only the account kept that proof, and every notice to the record was still
 * skipped as unverified until a desk repeated the check.
 *
 * <p>The proof is written only on records of the SAME account, and only where the record carries the very
 * contact that was proved:
 * <ul>
 *   <li>a record of another person that shares the number (a child under a parent's phone) is never
 *       touched: it belongs to another account;</li>
 *   <li>a record that carries another contact (a parent's number beside the holder's own sign-in number)
 *       keeps its state: nothing was proved about that contact;</li>
 *   <li>a record's phone kept as national digits is not matched: no calling code is guessed for it, the
 *       desk check remains for those.</li>
 * </ul>
 * Consent and channel choices are not read or written here; the proof is cleared, as before, by the
 * record's own setters of its primary phone and e-mail when the record's contact changes.
 * Runs in the caller's transaction; the audit rows carry ids only.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OwnContactRecipientProof {
    private final PatientRepository patients;
    private final AuditEventLogService audit;
    private final Clock clock;

    /** {@code provenPhone}: the international number the holder just confirmed with a code. */
    public List<UUID> phoneProven(UUID accountId, String provenPhone) {
        if (accountId == null || provenPhone == null || !provenPhone.startsWith("+")) return List.of();
        List<UUID> stamped = new ArrayList<>();
        LocalDateTime now = LocalDateTime.now(clock);
        for (UUID id : patients.findIdsByUserId(accountId)) {
            Patient patient = patients.lockByIdUnscoped(id).orElse(null);
            if (!ownedBy(patient, accountId) || !samePhone(patient.getPhoneNumberPrimary(), provenPhone)) continue;
            patient.setVerifiedSmsRecipient(patient.getPhoneNumberPrimary());
            patient.setPhoneVerifiedAt(now);
            patients.save(patient);
            stamped.add(id);
        }
        auditProved(accountId, stamped, NotificationChannel.SMS);
        return stamped;
    }

    /** {@code provenEmail}: the address the holder just confirmed with a code. */
    public List<UUID> emailProven(UUID accountId, String provenEmail) {
        if (accountId == null || provenEmail == null || provenEmail.isBlank()) return List.of();
        String proven = PatientRecipientVerification.normalize(provenEmail, NotificationChannel.EMAIL);
        List<UUID> stamped = new ArrayList<>();
        for (UUID id : patients.findIdsByUserId(accountId)) {
            Patient patient = patients.lockByIdUnscoped(id).orElse(null);
            if (!ownedBy(patient, accountId) || patient.getEmail() == null || patient.getEmail().isBlank()
                || !proven.equals(PatientRecipientVerification.normalize(patient.getEmail(), NotificationChannel.EMAIL))) {
                continue;
            }
            patient.setVerifiedEmailRecipient(patient.getEmail());
            patients.save(patient);
            stamped.add(id);
        }
        auditProved(accountId, stamped, NotificationChannel.EMAIL);
        return stamped;
    }

    /** Read again under the lock: the record is still this account's. */
    private static boolean ownedBy(Patient patient, UUID accountId) {
        return patient != null && patient.getUser() != null && accountId.equals(patient.getUser().getId());
    }

    /**
     * The record's number, written in international form, is the proved number. National digits are never
     * given a calling code here: a guess could mark a stranger's number as verified.
     */
    static boolean samePhone(String recorded, String provenE164) {
        if (recorded == null || recorded.isBlank()) return false;
        String compact = recorded.strip();
        if (!compact.startsWith("+") && !compact.startsWith("00")) return false;
        return provenE164.equals(PhoneNumbers.toE164(compact, PhoneNumbers.DEFAULT_CALLING_CODE));
    }

    private void auditProved(UUID accountId, List<UUID> patientIds, NotificationChannel channel) {
        if (patientIds.isEmpty()) return;
        List<UUID> ids = List.copyOf(patientIds);
        TransactionCallbacks.afterCommit(() -> {
            for (UUID patientId : ids) {
                try {
                    audit.logEvent(AuditEventRequestDTO.builder()
                        .userId(accountId)
                        .eventType(AuditEventType.PATIENT_UPDATE)
                        .eventDescription(channel == NotificationChannel.SMS
                            ? "Notification phone verified by the patient with a code sent to it"
                            : "Notification e-mail verified by the patient with a code sent to it")
                        .patientId(patientId)
                        .subjectUserId(accountId)
                        .resourceId(patientId.toString())
                        .entityType("PATIENT")
                        .status(AuditStatus.SUCCESS)
                        .build());
                } catch (RuntimeException ex) {
                    log.warn("Recipient proof of patient {} (account {}) not audited: {}", patientId, accountId,
                        ex.getClass().getSimpleName());
                }
            }
        });
    }
}
