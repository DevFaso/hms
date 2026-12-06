package com.example.hms.service.recordaccess;

import com.example.hms.model.Patient;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

/**
 * QA D6502 (r94): whether the signed-in account may make a write on the portal, by the age of its own patient
 * record ({@link MinorPortalRights.Action#OWN_RECORD_WRITE}). Called for every write request by
 * {@code MinorPortalWriteInterceptor}; the rule itself stays in {@link MinorPortalRights}, the refusal (audit and
 * message) in {@link MinorPortalRightsGuard}.
 *
 * <p>The common answer costs one count on ids and dates: an account with no patient row under 15 passes without
 * any record being read. Only a refusal reads the row, the youngest when a tenant carries duplicates (V113), so
 * the strictest band decides.
 */
@ProvisionalRule(ClinicalRuleSetKey.MINOR_PORTAL_RIGHTS)
@Component
@RequiredArgsConstructor
public class MinorPortalWriteGate {

    private final PatientRepository patientRepository;
    private final MinorPortalRightsGuard minorPortalRights;
    private final Clock clock;

    /** Refuses (403, in the reader's language, audited) a write the account holder's age does not allow alone. */
    @Transactional(readOnly = true)
    public void requireOwnRecordWrite(UUID userId) {
        if (userId == null) {
            return;
        }
        LocalDate youngestFree = LocalDate.now(clock).minusYears(MinorPortalRights.NARROWING_AGE);
        if (!patientRepository.existsByUserIdBornAfter(userId, youngestFree)) {
            return;
        }
        Patient youngest = null;
        for (UUID patientId : patientRepository.findIdsByUserId(userId)) {
            Patient candidate = patientRepository.findByIdUnscoped(patientId).orElse(null);
            if (candidate != null && candidate.getDateOfBirth() != null
                && (youngest == null || candidate.getDateOfBirth().isAfter(youngest.getDateOfBirth()))) {
                youngest = candidate;
            }
        }
        minorPortalRights.require(youngest, MinorPortalRights.Action.OWN_RECORD_WRITE);
    }
}
