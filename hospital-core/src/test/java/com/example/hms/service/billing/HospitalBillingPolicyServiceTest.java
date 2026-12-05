package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Admission;
import com.example.hms.model.Encounter;
import com.example.hms.model.Hospital;
import com.example.hms.model.HospitalBillingPolicy;
import com.example.hms.payload.dto.billing.HospitalBillingPolicyDTO;
import com.example.hms.payload.dto.billing.HospitalBillingPolicyUpdateDTO;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.EncounterTreatmentRepository;
import com.example.hms.repository.HospitalBillingPolicyRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Policy rules 1 and 6 (provisional, V345): a hospital's own billing policy. Its defaults are the report's rules; a
 * hospital admin of the hospital changes the consultation default; the pharmacist-renewal flag stays off.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class HospitalBillingPolicyServiceTest {

    @Mock private HospitalBillingPolicyRepository policyRepository;
    @Mock private RoleValidator roleValidator;
    @Mock private EncounterTreatmentRepository encounterTreatmentRepository;
    @Mock private AdmissionRepository admissionRepository;

    private HospitalBillingPolicyService service;

    private final UUID hospitalId = UUID.randomUUID();
    private final UUID admin = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        service = new HospitalBillingPolicyService(policyRepository, roleValidator);
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roleValidator.getCurrentUserId()).thenReturn(admin);
        when(roleValidator.canSetHospitalBillingPolicy(admin, hospitalId)).thenReturn(true);
        when(policyRepository.saveAndFlush(any(HospitalBillingPolicy.class))).thenAnswer(saved -> saved.getArgument(0));
    }

    private org.assertj.core.api.ThrowableAssert.ThrowingCallable updating(HospitalBillingPolicyUpdateDTO body) {
        return () -> service.update(body);
    }

    @Test
    @DisplayName("a hospital that never chose uses the report's rules: no automatic consultation, no pharmacist renewal")
    void theDefaultsAreTheReportsRules() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        HospitalBillingPolicyDTO policy = service.current();

        assertThat(policy.getAutoConsultationOnPlannedAdmission()).isFalse();
        assertThat(policy.getPharmacistExceptionalRenewal()).isFalse();
        assertThat(policy.isCanEdit()).isTrue();
        assertThat(service.autoConsultationOnPlannedAdmission(hospitalId)).isFalse();
        assertThat(service.autoConsultationOnPlannedAdmission(null)).isFalse();
    }

    @Test
    @DisplayName("a hospital admin changes the consultation default: the row is written for that hospital and read back")
    void anAdminChangesTheConsultationDefault() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        HospitalBillingPolicyDTO updated = service.update(new HospitalBillingPolicyUpdateDTO(true, null, null, null));

        ArgumentCaptor<HospitalBillingPolicy> row = ArgumentCaptor.forClass(HospitalBillingPolicy.class);
        verify(policyRepository).saveAndFlush(row.capture());
        assertThat(row.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(row.getValue().isAutoConsultationOnPlannedAdmission()).isTrue();
        assertThat(row.getValue().getUpdatedBy()).isEqualTo(admin);
        assertThat(updated.getAutoConsultationOnPlannedAdmission()).isTrue();

        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.of(row.getValue()));
        assertThat(service.current().getAutoConsultationOnPlannedAdmission()).isTrue();
        assertThat(service.autoConsultationOnPlannedAdmission(hospitalId)).isTrue();
    }

    @Test
    @DisplayName("the pharmacist-renewal flag stays off: turning it on is refused and nothing is written")
    void thePharmacistRenewalFlagStaysOff() {
        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(null, true, null, null)))
                .isInstanceOf(FieldBusinessException.class)
                .extracting("field", "messageKey")
                .containsExactly("pharmacistExceptionalRenewal", "billing.policy.pharmacistRenewalUnavailable");
        verify(policyRepository, never()).saveAndFlush(any());
    }

    @Test
    @DisplayName("only a hospital admin of the hospital changes it; a field left out keeps its value")
    void onlyAnAdminAndOnlyWhatIsSent() {
        HospitalBillingPolicy stored = HospitalBillingPolicy.builder().hospitalId(hospitalId)
                .autoConsultationOnPlannedAdmission(true).build();
        stored.setUpdatedAt(LocalDateTime.now());
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.of(stored));

        service.update(new HospitalBillingPolicyUpdateDTO(null, false, null, null));
        assertThat(stored.isAutoConsultationOnPlannedAdmission()).as("left out: kept").isTrue();

        when(roleValidator.canSetHospitalBillingPolicy(admin, hospitalId)).thenReturn(false);
        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(false, null, null, null)))
                .isInstanceOf(ClientSafeAccessDeniedException.class);
        assertThat(stored.isAutoConsultationOnPlannedAdmission()).isTrue();
        assertThat(service.current().isCanEdit()).isFalse();
    }

    // ── Rule 6: the consultation line reads the hospital's choice ────────────────────────────

    private List<VisitChargeSource.VisitCharge> consultationLines(AdmissionType type) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Admission stay = new Admission();
        stay.setId(UUID.randomUUID());
        stay.setAdmissionType(type);
        Encounter visit = new Encounter();
        visit.setId(UUID.randomUUID());
        visit.setHospital(hospital);
        visit.setAdmissionId(stay.getId());
        when(admissionRepository.findById(stay.getId())).thenReturn(Optional.of(stay));
        when(encounterTreatmentRepository.findByEncounter_Id(visit.getId())).thenReturn(List.of());
        ConsultationChargeSource source = new ConsultationChargeSource(encounterTreatmentRepository,
                admissionRepository);
        source.setBillingPolicy(service);
        return source.charges(new VisitChargeSource.Visit(visit, LocalDateTime.now(),
                new VisitPriceList(List.of()), null));
    }

    @ParameterizedTest
    @EnumSource(value = AdmissionType.class, names = {"ELECTIVE", "DAY_CASE", "NEWBORN", "TRANSFER", "LABOR_DELIVERY"})
    @DisplayName("by default a planned, day-case, newborn, labour or transfer admission gets no consultation line")
    void noAutomaticConsultationByDefault(AdmissionType type) {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        assertThat(consultationLines(type)).isEmpty();
    }

    @ParameterizedTest
    @EnumSource(value = AdmissionType.class, names = {"ELECTIVE", "DAY_CASE", "NEWBORN", "TRANSFER", "LABOR_DELIVERY"})
    @DisplayName("a hospital that chose the default consultation gets exactly one line on such an admission")
    void aHospitalMayChooseTheDefaultConsultation(AdmissionType type) {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.of(
                HospitalBillingPolicy.builder().hospitalId(hospitalId).autoConsultationOnPlannedAdmission(true).build()));

        assertThat(consultationLines(type)).hasSize(1);
    }

    @Test
    @DisplayName("an emergency admission keeps its one consultation line whatever the hospital chose")
    void anEmergencyAdmissionKeepsItsLine() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        assertThat(consultationLines(AdmissionType.EMERGENCY)).hasSize(1);
    }

    // ── Owner decision 2026-12-05: the refund settings ──

    @Test
    @DisplayName("refund defaults: four listed reasons (goodwill off) and 50 000 F CFA for a hospital that never chose")
    void theRefundDefaults() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        HospitalBillingPolicyDTO policy = service.current();

        assertThat(policy.getMedicineRefundReasons()).containsExactly(
            com.example.hms.enums.MedicineRefundReason.DISPENSING_ERROR,
            com.example.hms.enums.MedicineRefundReason.DEFECTIVE_PRODUCT,
            com.example.hms.enums.MedicineRefundReason.RECALLED_BATCH,
            com.example.hms.enums.MedicineRefundReason.OVERCHARGE);
        assertThat(policy.getAlwaysAllowedRefundReasons()).containsExactly(
            com.example.hms.enums.MedicineRefundReason.RECALLED_BATCH,
            com.example.hms.enums.MedicineRefundReason.OVERCHARGE);
        assertThat(policy.getRefundAdminThreshold()).isEqualByComparingTo("50000");
    }

    @Test
    @DisplayName("a hospital admin sets the reasons and the threshold; a recall and an overcharge cannot be dropped")
    void anAdminSetsTheRefundSettings() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        HospitalBillingPolicyDTO updated = service.update(new HospitalBillingPolicyUpdateDTO(null, null,
            java.util.EnumSet.of(com.example.hms.enums.MedicineRefundReason.GOODWILL), new java.math.BigDecimal("25000")));

        ArgumentCaptor<HospitalBillingPolicy> row = ArgumentCaptor.forClass(HospitalBillingPolicy.class);
        verify(policyRepository).saveAndFlush(row.capture());
        assertThat(row.getValue().getMedicineRefundReasons()).isEqualTo("RECALLED_BATCH,OVERCHARGE,GOODWILL");
        assertThat(row.getValue().getRefundAdminThreshold()).isEqualByComparingTo("25000");
        assertThat(updated.getMedicineRefundReasons()).containsExactly(
            com.example.hms.enums.MedicineRefundReason.RECALLED_BATCH,
            com.example.hms.enums.MedicineRefundReason.OVERCHARGE,
            com.example.hms.enums.MedicineRefundReason.GOODWILL);
        // The consultation default was not sent: it keeps its value.
        assertThat(row.getValue().isAutoConsultationOnPlannedAdmission()).isFalse();
    }

    @Test
    @DisplayName("a threshold below zero, with centimes or beyond the column is refused on its field; nobody else sets it")
    void aThresholdIsAWholeAmount() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());
        for (String bad : new String[] {"-1", "100.50", "1000000001"}) {
            assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(null, null, null,
                new java.math.BigDecimal(bad))))
                .isInstanceOf(com.example.hms.exception.FieldBusinessException.class)
                .extracting("field").isEqualTo("refundAdminThreshold");
        }
        // Zero is a choice: every refund is then approved by an administrator.
        assertThat(service.update(new HospitalBillingPolicyUpdateDTO(null, null, null, java.math.BigDecimal.ZERO))
            .getRefundAdminThreshold()).isEqualByComparingTo("0");

        when(roleValidator.canSetHospitalBillingPolicy(admin, hospitalId)).thenReturn(false);
        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(null, null, null,
            new java.math.BigDecimal("10"))))
            .isInstanceOf(com.example.hms.exception.ClientSafeAccessDeniedException.class);
    }

    @Test
    void aSaveMadeOnAnOlderCopyIsRefused_neverMerged() {
        // V511: the reader held version 3; another administrator has saved since (the row is at 4).
        HospitalBillingPolicy stored = HospitalBillingPolicy.builder().hospitalId(hospitalId)
                .refundAdminThreshold(new java.math.BigDecimal("20000.00")).version(4L).build();
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.of(stored));

        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(true, null, null, null, 3L)))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);

        verify(policyRepository, never()).saveAndFlush(any());
        assertThat(stored.isAutoConsultationOnPlannedAdmission()).isFalse();
        assertThat(stored.getRefundAdminThreshold()).isEqualByComparingTo("20000");
    }

    @Test
    void aSaveOnTheCurrentCopyLands_andTheReaderIsGivenTheVersion() {
        HospitalBillingPolicy stored = HospitalBillingPolicy.builder().hospitalId(hospitalId).version(4L).build();
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.of(stored));

        assertThat(service.current().getPolicyVersion()).isEqualTo(4L);
        assertThat(service.update(new HospitalBillingPolicyUpdateDTO(true, null, null, null, 4L))
                .getAutoConsultationOnPlannedAdmission()).isTrue();
    }

    @Test
    void twoSavesThatOverlapAreRefusedWithTheirOwnMessage() {
        // The flush finds the row changed under it (two changes), or the hospital's row just created (two first saves).
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());
        when(policyRepository.saveAndFlush(any(HospitalBillingPolicy.class)))
                .thenThrow(new org.springframework.orm.ObjectOptimisticLockingFailureException(HospitalBillingPolicy.class, hospitalId))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("uk_hbpolicy_hospital"));

        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(true, null, null, null)))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);
        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(true, null, null, null)))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);
    }

    @Test
    void aFormOpenedOnTheDefaultsNeverOverwritesAFirstSave() {
        // No row yet: the reader is given a version no stored row can hold.
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());
        assertThat(service.current().getPolicyVersion()).isEqualTo(HospitalBillingPolicyService.NO_ROW_YET);

        // Another administrator saves first: the row now exists, at Hibernate's first version, 0.
        HospitalBillingPolicy stored = HospitalBillingPolicy.builder().hospitalId(hospitalId)
                .refundAdminThreshold(new java.math.BigDecimal("20000.00")).version(0L).build();
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.of(stored));

        assertThatThrownBy(updating(new HospitalBillingPolicyUpdateDTO(null, null, null,
                new java.math.BigDecimal("90000"), HospitalBillingPolicyService.NO_ROW_YET)))
                .isInstanceOf(com.example.hms.exception.ConflictException.class);
        verify(policyRepository, never()).saveAndFlush(any());
        assertThat(stored.getRefundAdminThreshold()).isEqualByComparingTo("20000");
    }

    @Test
    void theFirstSaveFromTheDefaultsCreatesTheRow() {
        when(policyRepository.findByHospitalId(hospitalId)).thenReturn(Optional.empty());

        assertThat(service.update(new HospitalBillingPolicyUpdateDTO(null, null, null,
                new java.math.BigDecimal("20000"), HospitalBillingPolicyService.NO_ROW_YET))
                .getRefundAdminThreshold()).isEqualByComparingTo("20000");
    }
}
