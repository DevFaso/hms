package com.example.hms.service.pharmacy.partner;

import com.example.hms.enums.AdmissionStatus;
import com.example.hms.enums.PartnerSmsConsentMethod;
import com.example.hms.enums.ProblemStatus;
import com.example.hms.enums.SensitivityCategory;
import com.example.hms.exception.BusinessException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Admission;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientDiagnosis;
import com.example.hms.model.PatientProblem;
import com.example.hms.model.Prescription;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.PartnerSmsConsent;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.payload.dto.pharmacy.PartnerSmsConsentRequestDTO;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.PatientDiagnosisRepository;
import com.example.hms.repository.PatientProblemRepository;
import com.example.hms.repository.pharmacy.PartnerSmsConsentRepository;
import com.example.hms.service.AuditEventLogService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** K4-M3 rules (a) and (b): the gate every partner SMS offer passes. */
@DisplayName("Partner SMS privacy gate (K4-M3)")
class PartnerSmsPrivacyGateTest {

    private final PartnerSmsConsentRepository consents = mock(PartnerSmsConsentRepository.class);
    private final PatientDiagnosisRepository diagnoses = mock(PatientDiagnosisRepository.class);
    private final PartnerOfferLine offerLine = new PartnerOfferLine(mock(MedicationCatalogItemRepository.class),
        new PartnerSmsTemplates(TestMessageSources.bundles()));
    private final PatientProblemRepository problems = mock(PatientProblemRepository.class);
    private final AdmissionRepository admissions = mock(AdmissionRepository.class);
    private final PartnerSmsPrivacyGate gate = new PartnerSmsPrivacyGate(consents, diagnoses, problems, admissions,
        offerLine, mock(AuditEventLogService.class));

    private Prescription rx;
    private Pharmacy pharmacy;
    private User staff;

    @BeforeEach
    void setUp() {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        Hospital hospital = new Hospital();
        hospital.setId(UUID.randomUUID());
        rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setPatient(patient);
        rx.setHospital(hospital);
        rx.setMedicationName("Amoxicilline");
        rx.setDosage("500");
        rx.setDoseUnit("mg");
        rx.setQuantity(new BigDecimal("21"));
        pharmacy = Pharmacy.builder().name("Pharmacie du Marché").phoneNumber("+22670000000").build();
        pharmacy.setId(UUID.randomUUID());
        staff = new User();
        staff.setId(UUID.randomUUID());
        when(diagnoses.findByPatient_IdOrderByDiagnosedAtDesc(any())).thenReturn(List.of());
        when(problems.findByPatient_Id(any())).thenReturn(List.of());
        when(admissions.findByPatientIdOrderByAdmissionDateTimeDesc(any())).thenReturn(List.of());
        when(consents.save(any(PartnerSmsConsent.class))).thenAnswer(inv -> {
            PartnerSmsConsent c = inv.getArgument(0);
            c.setId(UUID.randomUUID());
            return c;
        });
    }

    private static PartnerSmsConsentRequestDTO consent() {
        return PartnerSmsConsentRequestDTO.builder().freeChoiceStatementRead(true).smsRiskStatementRead(true)
            .method(PartnerSmsConsentMethod.VERBAL_ATTESTED).language("moore").interpreterUsed(true).build();
    }

    private PartnerSmsConsent stored(String fingerprint) {
        return PartnerSmsConsent.builder().prescription(rx).pharmacy(pharmacy).freeChoiceStatementRead(true)
            .smsRiskStatementRead(true).lineFingerprint(fingerprint).attestedAt(LocalDateTime.now()).build();
    }

    @Test
    void noConsentOnRecordAndNoneGivenIsRefused() {
        when(consents.findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(rx.getId(), pharmacy.getId()))
            .thenReturn(Optional.empty());
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, null, staff))
            .isInstanceOf(FieldBusinessException.class)
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_CONSENT_REQUIRED);
        assertThat(gate.offerPermitted(rx, pharmacy)).isFalse();
    }

    @Test
    void aGivenConsentIsRecordedForThisPrescriptionAndPharmacy() {
        ArgumentCaptor<PartnerSmsConsent> saved = ArgumentCaptor.forClass(PartnerSmsConsent.class);
        when(consents.findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(rx.getId(), pharmacy.getId()))
            .thenAnswer(inv -> Optional.of(stored(offerLine.fingerprint(rx))));

        gate.requireOfferAllowed(rx, pharmacy, consent(), staff);

        verify(consents).save(saved.capture());
        PartnerSmsConsent c = saved.getValue();
        assertThat(c.getPrescription()).isSameAs(rx);
        assertThat(c.getPharmacy()).isSameAs(pharmacy);
        assertThat(c.getAttestedBy()).isSameAs(staff);
        assertThat(c.getMethod()).isEqualTo(PartnerSmsConsentMethod.VERBAL_ATTESTED);
        assertThat(c.getLanguage()).isEqualTo("MOORE");
        assertThat(c.isInterpreterUsed()).isTrue();
        assertThat(c.getSensitiveCheckResult()).isEqualTo("NONE");
        assertThat(c.getSensitiveCatalogueVersion()).isEqualTo(PartnerSmsSensitiveCatalogue.VERSION);
        assertThat(c.getLineFingerprint()).isEqualTo(offerLine.fingerprint(rx));
        assertThat(c.getAttestedAt()).isNotNull();
    }

    @Test
    void aConsentForADifferentLineNoLongerCounts() {
        when(consents.findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(rx.getId(), pharmacy.getId()))
            .thenReturn(Optional.of(stored(offerLine.fingerprint(rx))));
        assertThat(gate.offerPermitted(rx, pharmacy)).isTrue();
        rx.setQuantity(new BigDecimal("42"));
        assertThat(gate.offerPermitted(rx, pharmacy)).isFalse();
    }

    @Test
    void statementsNotReadAreRefused() {
        PartnerSmsConsentRequestDTO unread = consent();
        unread.setSmsRiskStatementRead(false);
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, unread, staff))
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_STATEMENTS_REQUIRED);
        verify(consents, never()).save(any());
    }

    @Test
    void aPatientReplyCannotBeClaimedYet() {
        PartnerSmsConsentRequestDTO reply = consent();
        reply.setMethod(PartnerSmsConsentMethod.PATIENT_REPLY);
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, reply, staff))
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_METHOD_UNSUPPORTED);
    }

    @Test
    void anUnknownLanguageAndARepresentativeWithoutRelationshipAreRefused() {
        PartnerSmsConsentRequestDTO language = consent();
        language.setLanguage("klingon");
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, language, staff))
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_LANGUAGE_INVALID);
        PartnerSmsConsentRequestDTO representative = consent();
        representative.setRepresentativeName("Awa");
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, representative, staff))
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_RELATIONSHIP_REQUIRED);
    }

    @Test
    void aSensitivePrescriptionIsRefusedEvenWithConsent() {
        rx.setSmsSensitive(true);
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, consent(), staff))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_SENSITIVE);
        verify(consents, never()).save(any());
        assertThat(gate.offerPermitted(rx, pharmacy)).isFalse();
    }

    @Test
    void aSensitiveActiveDiagnosisRefusesAnOrdinaryMedicine() {
        PatientDiagnosis hiv = PatientDiagnosis.builder().icdCode("B20").status("ACTIVE").build();
        when(diagnoses.findByPatient_IdOrderByDiagnosedAtDesc(rx.getPatient().getId())).thenReturn(List.of(hiv));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);
        PatientDiagnosis resolved = PatientDiagnosis.builder().icdCode("B20").status("RESOLVED").build();
        when(diagnoses.findByPatient_IdOrderByDiagnosedAtDesc(rx.getPatient().getId())).thenReturn(List.of(resolved));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.NONE);
    }

    private PatientProblem problem(String code, String version, ProblemStatus status) {
        return PatientProblem.builder().problemCode(code).icdVersion(version).status(status).build();
    }

    @Test
    void aSensitiveProblemOnTheProblemListRefusesAnOrdinaryMedicine() {
        UUID patientId = rx.getPatient().getId();
        when(problems.findByPatient_Id(patientId)).thenReturn(List.of(problem("B20", "ICD-10", ProblemStatus.ACTIVE)));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, consent(), staff))
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_SENSITIVE);

        when(problems.findByPatient_Id(patientId)).thenReturn(List.of(problem("B20", "ICD-10", ProblemStatus.RESOLVED)));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.NONE);

        PatientProblem chronic = problem("B20", "ICD-10", ProblemStatus.INACTIVE);
        chronic.setChronic(true);
        when(problems.findByPatient_Id(patientId)).thenReturn(List.of(chronic));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);

        PatientProblem error = problem("B20", "ICD-10", ProblemStatus.ACTIVE);
        error.setEnteredInError(true);
        when(problems.findByPatient_Id(patientId)).thenReturn(List.of(error));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.NONE);
    }

    @Test
    void aLinkedDiagnosisCodeAndAnIcd11CodeAreRead() {
        UUID patientId = rx.getPatient().getId();
        PatientProblem linked = problem("J45.9", "ICD-10", ProblemStatus.ACTIVE);
        linked.setDiagnosisCodes(List.of("I10", "A15.0"));
        when(problems.findByPatient_Id(patientId)).thenReturn(List.of(linked));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);

        when(problems.findByPatient_Id(patientId)).thenReturn(List.of(problem("1C62.Z", "ICD-11", ProblemStatus.ACTIVE)));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);
    }

    @Test
    void aProblemTaggedWithASensitiveCategoryRefusesWhateverItsCode() {
        PatientProblem tagged = problem("R50.9", "ICD-10", ProblemStatus.ACTIVE);
        tagged.setSensitivityCategory(SensitivityCategory.HIV);
        when(problems.findByPatient_Id(rx.getPatient().getId())).thenReturn(List.of(tagged));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);
    }

    @Test
    void theOpenAdmissionsPrimaryDiagnosisIsRead() {
        Admission open = new Admission();
        open.setStatus(AdmissionStatus.ACTIVE);
        open.setPrimaryDiagnosisCode("F20.0");
        when(admissions.findByPatientIdOrderByAdmissionDateTimeDesc(rx.getPatient().getId())).thenReturn(List.of(open));
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.DIAGNOSIS);
        open.setStatus(AdmissionStatus.DISCHARGED);
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.NONE);
    }

    @Test
    void aConsentOlderThan24HoursNoLongerCounts() {
        PartnerSmsConsent old = PartnerSmsConsent.builder().prescription(rx).pharmacy(pharmacy)
            .freeChoiceStatementRead(true).smsRiskStatementRead(true).lineFingerprint(offerLine.fingerprint(rx))
            .attestedAt(LocalDateTime.now().minusHours(24).minusMinutes(1)).build();
        when(consents.findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(rx.getId(), pharmacy.getId()))
            .thenReturn(Optional.of(old));
        assertThat(gate.offerPermitted(rx, pharmacy)).isFalse();
        assertThatThrownBy(() -> gate.requireOfferAllowed(rx, pharmacy, null, staff))
            .extracting("messageKey").isEqualTo(PartnerSmsPrivacyGate.KEY_CONSENT_REQUIRED);

        PartnerSmsConsent fresh = PartnerSmsConsent.builder().prescription(rx).pharmacy(pharmacy)
            .freeChoiceStatementRead(true).smsRiskStatementRead(true).lineFingerprint(offerLine.fingerprint(rx))
            .attestedAt(LocalDateTime.now().minusHours(23)).build();
        when(consents.findFirstByPrescription_IdAndPharmacy_IdOrderByAttestedAtDesc(rx.getId(), pharmacy.getId()))
            .thenReturn(Optional.of(fresh));
        assertThat(gate.offerPermitted(rx, pharmacy)).isTrue();
    }

    @Test
    void anAtcShapedMedicationCodeIsChecked() {
        rx.setMedicationCode("J05AR03");
        assertThat(gate.sensitiveCheck(rx)).isEqualTo(PartnerSmsSensitiveCatalogue.Trigger.ATC_CODE);
    }
}
