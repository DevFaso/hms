package com.example.hms.service.pharmacy.partner;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.PartnerSmsConsentMethod;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.ProblemStatus;
import com.example.hms.model.Admission;
import com.example.hms.model.PatientDiagnosis;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.PartnerSmsConsent;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.pharmacy.PartnerSmsConsentRequestDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.PatientDiagnosisRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.repository.pharmacy.PartnerSmsConsentRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.utility.TransactionCallbacks;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * K4-M3 — the gate every SMS offer of a prescription to an outside pharmacy passes before it is built
 * (rules decided 2026-12-05 on the K4-M3 research, pending a lawyer's confirmation):
 * <ol>
 *   <li>(b) a prescription in a sensitive category ({@link PartnerSmsSensitiveCatalogue}, or ticked
 *       sensitive by its prescriber) is never sent by SMS: refused, and staff are told to give the patient
 *       the printed ordonnance;</li>
 *   <li>(a) otherwise, the patient's consent to THIS prescription going to THIS pharmacy must be on record —
 *       taken now from the request, or recorded earlier — must still cover the line as it stands, and must be
 *       less than {@link #CONSENT_VALIDITY} old (24 hours, decided 2026-12-05 for K4-M3: a consent is given at
 *       the desk for the visit, not as a standing permission).</li>
 * </ol>
 * Both offer paths call {@link #requireOfferAllowed} before anything is written, and the channel checks
 * {@link #offerPermitted} once more before it hands a message to the transport.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class PartnerSmsPrivacyGate {

    /** The version of the free-choice and SMS-risk statements staff read (portal PARTNER_SMS_CONSENT.*). */
    public static final String STATEMENT_VERSION = "k4m3-2026-12-05";

    static final String KEY_SENSITIVE = "partner.sms.sensitive";
    static final String KEY_CONSENT_REQUIRED = "partner.sms.consentRequired";
    static final String KEY_STATEMENTS_REQUIRED = "partner.sms.consent.statementsRequired";
    static final String KEY_METHOD_UNSUPPORTED = "partner.sms.consent.methodUnsupported";
    static final String KEY_LANGUAGE_INVALID = "partner.sms.consent.languageInvalid";
    static final String KEY_RELATIONSHIP_REQUIRED = "partner.sms.consent.relationshipRequired";
    static final String FIELD_CONSENT = "consent";

    /** The languages a consent may be read in. */
    static final Set<String> LANGUAGES = Set.of("FR", "MOORE", "DIOULA", "FULFULDE", "OTHER");

    /** The roles a consent's attester is recorded under, the first one held wins. */
    private static final List<String> ATTESTER_ROLES = List.of("ROLE_PHARMACIST", "ROLE_PHARMACY_VERIFIER",
        "ROLE_DOCTOR", "ROLE_MIDWIFE", "ROLE_NURSE", "ROLE_RECEPTIONIST", "ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN");

    /** How long a recorded consent covers an offer (K4-M3 decision 2026-12-05). */
    static final Duration CONSENT_VALIDITY = Duration.ofHours(24);

    private static final String ACTIVE = "ACTIVE";

    private final PartnerSmsConsentRepository consents;
    private final PatientDiagnosisRepository diagnoses;
    private final PatientProblemRepository problems;
    private final AdmissionRepository admissions;
    private final PartnerOfferLine offerLine;
    private final AuditEventLogService auditEventLogService;

    /**
     * Rule (b), then rule (a): refuses a sensitive prescription, records the consent the request carries
     * (when it carries one), then refuses unless a consent covers this prescription, this pharmacy and the
     * line as it stands. Call it before anything about the offer is written.
     */
    public void requireOfferAllowed(Prescription rx, Pharmacy pharmacy, PartnerSmsConsentRequestDTO consent,
                                    User attestedBy) {
        PartnerSmsSensitiveCatalogue.Trigger trigger = sensitiveCheck(rx);
        if (trigger != PartnerSmsSensitiveCatalogue.Trigger.NONE) {
            // Neither the reason nor the log names a category: the message reaches the desk, the log an operator.
            log.info("SMS offer of prescription {} refused: sensitive", rx.getId());
            throw new BusinessException(KEY_SENSITIVE);
        }
        if (consent != null) {
            record(rx, pharmacy, consent, attestedBy, trigger);
        }
        if (!hasValidConsent(rx, pharmacy)) {
            throw new FieldBusinessException(FIELD_CONSENT, KEY_CONSENT_REQUIRED);
        }
    }

    /** The channel's last check before a message leaves: not sensitive, and consented. Never throws. */
    public boolean offerPermitted(Prescription rx, Pharmacy pharmacy) {
        try {
            return sensitiveCheck(rx) == PartnerSmsSensitiveCatalogue.Trigger.NONE && hasValidConsent(rx, pharmacy);
        } catch (RuntimeException ex) {
            log.warn("SMS offer check failed for prescription {}; not sent: {}",
                rx != null ? rx.getId() : null, ex.getClass().getSimpleName());
            return false;
        }
    }

    /** Rule (b) for one prescription: the prescriber's tick, the medicine's ATC code, the patient's diagnoses, the name. */
    public PartnerSmsSensitiveCatalogue.Trigger sensitiveCheck(Prescription rx) {
        if (rx == null) {
            return PartnerSmsSensitiveCatalogue.Trigger.PRESCRIBER_FLAG;
        }
        List<String> atcCodes = new ArrayList<>();
        offerLine.catalogItem(rx).map(MedicationCatalogItem::getAtcCode).ifPresent(atcCodes::add);
        if (PartnerSmsSensitiveCatalogue.looksLikeAtc(rx.getMedicationCode())) {
            atcCodes.add(rx.getMedicationCode());
        }
        UUID patientId = rx.getPatient() != null ? rx.getPatient().getId() : null;
        List<PatientProblem> current = patientId != null ? currentProblems(patientId) : List.of();
        // A current problem the clinician (or its visit) tagged with a sensitive category is sensitive whatever
        // its code.
        if (current.stream().anyMatch(p -> p.getSensitivityCategory() != null)) {
            return PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS;
        }
        return PartnerSmsSensitiveCatalogue.check(rx.isSmsSensitive(), atcCodes, rx.getMedicationName(),
            activeDiagnoses(patientId, current));
    }

    /**
     * Every current diagnosis of the patient, at every hospital (the check discloses nothing, and a diagnosis
     * recorded elsewhere is just as revealing in a pharmacy's inbox), from three places:
     * <ul>
     *   <li>the problem list ({@code clinical.patient_problems}), where every current write path lands: active,
     *       recurring and chronic problems, their main code and every linked diagnosis code;</li>
     *   <li>the legacy {@code clinical.patient_diagnoses} rows (read-only since the problem list replaced it);</li>
     *   <li>the primary diagnosis of an admission still open.</li>
     * </ul>
     */
    private List<PartnerSmsSensitiveCatalogue.DiagnosisCode> activeDiagnoses(UUID patientId,
                                                                           List<PatientProblem> current) {
        List<PartnerSmsSensitiveCatalogue.DiagnosisCode> codes = new ArrayList<>();
        if (patientId == null) {
            return codes;
        }
        for (PatientProblem problem : current) {
            codes.add(new PartnerSmsSensitiveCatalogue.DiagnosisCode(problem.getProblemCode(), problem.getIcdVersion()));
            if (problem.getDiagnosisCodes() != null) {
                for (String code : problem.getDiagnosisCodes()) {
                    codes.add(new PartnerSmsSensitiveCatalogue.DiagnosisCode(code, problem.getIcdVersion()));
                }
            }
        }
        diagnoses.findByPatient_IdOrderByDiagnosedAtDesc(patientId).stream()
            .filter(d -> d.getStatus() == null || ACTIVE.equalsIgnoreCase(d.getStatus()))
            .map(PatientDiagnosis::getIcdCode)
            .forEach(code -> codes.add(new PartnerSmsSensitiveCatalogue.DiagnosisCode(code, null)));
        admissions.findByPatientIdOrderByAdmissionDateTimeDesc(patientId).stream()
            .filter(a -> a.getStatus() != null && AdmissionStatus.OPEN.contains(a.getStatus()))
            .map(Admission::getPrimaryDiagnosisCode)
            .forEach(code -> codes.add(new PartnerSmsSensitiveCatalogue.DiagnosisCode(code, null)));
        return codes;
    }

    private List<PatientProblem> currentProblems(UUID patientId) {
        return problems.findByPatient_Id(patientId).stream()
            .filter(p -> !p.isEnteredInError())
            .filter(p -> p.isChronic() || p.getStatus() == null
                || p.getStatus() == ProblemStatus.ACTIVE || p.getStatus() == ProblemStatus.RECURRENCE)
            .toList();
    }

    private boolean hasValidConsent(Prescription rx, Pharmacy pharmacy) {
        if (rx == null || rx.getId() == null || pharmacy == null || pharmacy.getId() == null) {
            return false;
        }
        return consents.findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(rx.getId(), pharmacy.getId())
            .filter(c -> c.isFreeChoiceStatementRead() && c.isSmsRiskStatementRead())
            .filter(c -> c.getAttestedAt() != null
                && c.getAttestedAt().isAfter(LocalDateTime.now().minus(CONSENT_VALIDITY)))
            .filter(c -> offerLine.fingerprint(rx).equals(c.getLineFingerprint()))
            .isPresent();
    }

    private void record(Prescription rx, Pharmacy pharmacy, PartnerSmsConsentRequestDTO request, User attestedBy,
                        PartnerSmsSensitiveCatalogue.Trigger trigger) {
        if (!Boolean.TRUE.equals(request.getFreeChoiceStatementRead())
            || !Boolean.TRUE.equals(request.getSmsRiskStatementRead())) {
            throw new FieldBusinessException("smsRiskStatementRead", KEY_STATEMENTS_REQUIRED);
        }
        PartnerSmsConsentMethod method = request.getMethod() != null
            ? request.getMethod() : PartnerSmsConsentMethod.VERBAL_ATTESTED;
        if (method != PartnerSmsConsentMethod.VERBAL_ATTESTED) {
            // The patient-reply flow is not built: nothing may claim it without a message we received.
            throw new FieldBusinessException("method", KEY_METHOD_UNSUPPORTED);
        }
        String language = request.getLanguage() != null ? request.getLanguage().trim().toUpperCase(Locale.ROOT) : "FR";
        if (!LANGUAGES.contains(language)) {
            throw new FieldBusinessException("language", KEY_LANGUAGE_INVALID);
        }
        String representative = blankToNull(request.getRepresentativeName());
        String relationship = blankToNull(request.getRepresentativeRelationship());
        if (representative != null && relationship == null) {
            throw new FieldBusinessException("representativeRelationship", KEY_RELATIONSHIP_REQUIRED);
        }
        PartnerSmsConsent saved = consents.save(PartnerSmsConsent.builder()
            .prescription(rx)
            .pharmacy(pharmacy)
            .patient(rx.getPatient())
            .hospital(rx.getHospital())
            .lineFingerprint(offerLine.fingerprint(rx))
            .templateVersion(PartnerSmsTemplates.OFFER_TEMPLATE_VERSION)
            .freeChoiceStatementRead(true)
            .smsRiskStatementRead(true)
            .statementVersion(STATEMENT_VERSION)
            .method(method)
            .attestedBy(attestedBy)
            .attestedByRole(currentRole())
            .attestedAt(LocalDateTime.now())
            .language(language)
            .interpreterUsed(Boolean.TRUE.equals(request.getInterpreterUsed()))
            .representativeName(representative)
            .representativeRelationship(relationship)
            .sensitiveCheckResult(trigger.name())
            .sensitiveCatalogueVersion(PartnerSmsSensitiveCatalogue.VERSION)
            .build());
        audit(saved.getId(), attestedBy != null ? attestedBy.getId() : null,
            rx.getHospital() != null ? rx.getHospital().getId() : null,
            rx.getPatient() != null ? rx.getPatient().getId() : null);
    }

    /**
     * A generic trace, after the commit and from ids only (no persistence context there): who recorded a
     * consent, at which hospital, for which patient. No medicine, no pharmacy name, no clinical detail.
     */
    private void audit(UUID consentId, UUID userId, UUID hospitalId, UUID patientId) {
        TransactionCallbacks.afterCommit(() -> {
            try {
                auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                    .userId(userId)
                    .hospitalId(hospitalId)
                    .patientId(patientId)
                    .eventType(AuditEventType.CONSENT_GRANTED)
                    .eventDescription("Partner pharmacy SMS consent recorded")
                    .status(AuditStatus.SUCCESS)
                    .resourceId(consentId != null ? consentId.toString() : null)
                    .entityType("PARTNER_SMS_CONSENT")
                    .build());
            } catch (RuntimeException ex) {
                log.warn("Could not audit partner SMS consent {}: {}", consentId, ex.getClass().getSimpleName());
            }
        });
    }

    private static String currentRole() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null) {
            return null;
        }
        Set<String> held = new java.util.HashSet<>();
        for (GrantedAuthority authority : auth.getAuthorities()) {
            held.add(authority.getAuthority());
        }
        return ATTESTER_ROLES.stream().filter(held::contains).findFirst().orElse(null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
