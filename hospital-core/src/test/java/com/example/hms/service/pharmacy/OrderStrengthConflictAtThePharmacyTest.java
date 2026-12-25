package com.example.hms.service.pharmacy;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.i18n.TestMessageSources;
import com.example.hms.model.Hospital;
import com.example.hms.model.Prescription;
import com.example.hms.model.Staff;
import com.example.hms.model.User;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.utility.MessageUtil;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.time.Clock;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Owner decision 2026-12-24: an order signed before the rule whose name states another strength than its
 * catalogue item is not verified or dispensed in silence. Nothing is the prescribed product, the refusal names
 * both strengths and sends the pharmacist to the clarification request. Every other order is untouched.
 */
@DisplayName("A signed order whose name contradicts its item's strength, at the pharmacy")
class OrderStrengthConflictAtThePharmacyTest {

    private final UUID hospitalId = UUID.randomUUID();
    private MedicationCatalogItemRepository catalogue;
    private DispenseVerificationService check;

    private static MedicationCatalogItem item(String name, String strength, String unit, String form) {
        MedicationCatalogItem item = new MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setNameFr(name);
        item.setGenericName(name);
        item.setAtcCode("N02BE01");
        item.setForm(form);
        item.setStrength(strength);
        item.setStrengthUnit(unit);
        return item;
    }

    private final MedicationCatalogItem tablet500 = item("Paracétamol", "500", "mg", "TABLET");
    private final MedicationCatalogItem twin500 = item("Paracétamol", "500", "mg", "TABLET");
    private final MedicationCatalogItem tablet1g = item("Paracétamol", "1", "g", "TABLET");
    private final MedicationCatalogItem syrup = item("Paracétamol sirop", "120", "mg/5 mL", "SYRUP");

    private Prescription linked(String name, MedicationCatalogItem item) {
        Hospital hospital = new Hospital();
        hospital.setId(hospitalId);
        Prescription rx = new Prescription();
        rx.setId(UUID.randomUUID());
        rx.setHospital(hospital);
        rx.setMedicationName(name);
        rx.setMedicationCatalogItemId(item == null ? null : item.getId());
        rx.setStatus(PrescriptionStatus.SIGNED);
        if (item != null) {
            when(catalogue.findByIdAndHospital_Id(item.getId(), hospitalId)).thenReturn(Optional.of(item));
        }
        return rx;
    }

    @BeforeEach
    void setUp() {
        MessageUtil.setMessageSource(TestMessageSources.bundles());
        LocaleContextHolder.setLocale(Locale.FRENCH);
        catalogue = mock(MedicationCatalogItemRepository.class);
        check = new DispenseVerificationService(Clock.systemUTC(), catalogue);
    }

    @AfterEach
    void tearDown() {
        LocaleContextHolder.resetLocaleContext();
    }

    @Test
    void theLinkedItemIsNotThePrescribedProductWhileTheNameStatesAnotherStrength() {
        Prescription tablets = linked("Paracétamol 1 g", tablet500);
        Prescription liquid = linked("Paracétamol sirop 250 mg/5 mL", syrup);

        assertThat(check.classify(tablets, tablet500)).isEqualTo(DispensedProductMatch.OTHER_STRENGTH);
        assertThat(check.classify(liquid, syrup)).isEqualTo(DispensedProductMatch.OTHER_STRENGTH);
        assertThat(check.matchesPrescribedDrug(tablets, tablet500)).isFalse();
    }

    @Test
    void neitherStrengthWinsSoNoOtherProductIsDispensedEither() {
        Prescription rx = linked("Paracétamol 1 g", tablet500);

        // Not the item's twin (the item's strength), not the 1 g tablet (the name's): the prescriber says which.
        assertThat(check.classify(rx, twin500)).isEqualTo(DispensedProductMatch.OTHER_STRENGTH);
        assertThat(check.classify(rx, tablet1g)).isEqualTo(DispensedProductMatch.OTHER_STRENGTH);
        assertThat(check.classify(rx, twin500).mayBeDispensed(true)).isFalse();
        assertThat(DispenseVerificationService.strengthIsShown(rx, tablet500, twin500)).isFalse();
    }

    @Test
    void anOrderIdentifiedByItsFormularyCodeIsReadTheSameWay() {
        tablet500.setCode("PARA500");
        Prescription rx = linked("Paracétamol 1 g", null);
        rx.setMedicationCode("PARA500");
        when(catalogue.findByHospitalIdAndCode(hospitalId, "PARA500")).thenReturn(Optional.of(tablet500));

        assertThat(DispenseVerificationService.classify(rx, null, tablet500)).isEqualTo(DispensedProductMatch.OTHER_STRENGTH);
        assertThat(check.strengthConflictOf(rx)).isPresent();
    }

    @Test
    void theRefusalNamesBothStrengthsAndAsksForAClarification() {
        Prescription rx = linked("Paracétamol 1 g", tablet500);

        String refusal = check.refusalOf(check.classify(rx, tablet500), rx, tablet500);

        assertThat(refusal).contains("000 mg").contains("500 mg").contains("demande de clarification");
    }

    @Test
    void anOrderWhoseNameAndItemAgreeIsDispensedAsBefore() {
        assertThat(check.classify(linked("Paracétamol 500 mg", tablet500), tablet500)).isEqualTo(DispensedProductMatch.PRESCRIBED);
        assertThat(check.classify(linked("Paracétamol 0,5 g comprimé", tablet500), tablet500)).isEqualTo(DispensedProductMatch.PRESCRIBED);
        assertThat(check.classify(linked("Paracétamol", tablet500), tablet500)).isEqualTo(DispensedProductMatch.PRESCRIBED);
        // A doubt in the name is no contradiction: the link decides, as before.
        assertThat(check.classify(linked("Paracétamol 500 mg boîte de 16", tablet500), tablet500)).isEqualTo(DispensedProductMatch.PRESCRIBED);
        // The same concentration written another way.
        assertThat(check.classify(linked("Paracétamol sirop 24 mg/mL", syrup), syrup)).isEqualTo(DispensedProductMatch.PRESCRIBED);
        assertThat(check.classify(linked("Paracétamol 500 mg", tablet500), twin500)).isEqualTo(DispensedProductMatch.EQUIVALENT);
        assertThat(check.strengthConflictOf(linked("Paracétamol 500 mg", tablet500))).isEmpty();
    }

    /** Review: a count of tablets beside the strength is not interpreted; no item is refused for it. */
    @Test
    void anAmountBesideACountThatMayBeTheTakeRefusesNoItem() {
        for (String name : java.util.List.of("Paracétamol 1 g (2 cp)", "Paracétamol 1 g pour 2 cp",
                "Paracétamol 1000 mg pour 2 comprimés", "Paracétamol 1 g soit 2 cp", "Paracétamol 1 g = 2 cp",
                "Paracétamol 1 g - 2 cp", "Paracétamol 1 g 2 cp", "Paracétamol 1 g, 2 cp", "Paracétamol 1 g 4 cp",
                "Paracétamol 1 g (8 cp)")) {
            assertThat(check.strengthConflictOf(linked(name, tablet500))).as(name).isEmpty();
        }
        // A bare count is not interpreted at all, whatever its size.
        assertThat(check.strengthConflictOf(linked("Paracétamol 1 g 8 cp", tablet500))).isEmpty();
        assertThat(check.strengthConflictOf(linked("Paracétamol 500 mg 16 cp", tablet1g))).isEmpty();
        // A pack its own word names is read through: the item is another strength.
        assertThat(check.strengthConflictOf(linked("Paracétamol 1 g (boîte de 16)", tablet500))).isPresent();
    }

    @Test
    void anOrderWrittenWithoutACatalogueItemIsFilledAtTheStrengthItsNameStates() {
        Prescription rx = linked("Paracétamol 1 g", null);

        assertThat(check.strengthConflictOf(rx)).isEmpty();
        assertThat(check.classify(rx, tablet1g)).isEqualTo(DispensedProductMatch.PRESCRIBED);
        assertThat(check.classify(rx, tablet500)).isEqualTo(DispensedProductMatch.OTHER_STRENGTH);
    }

    // ── The pharmacist's verification ──

    private PharmacistVerificationService verification(PrescriptionRepository prescriptions, Prescription rx) {
        UserRepository users = mock(UserRepository.class);
        RoleValidator roles = mock(RoleValidator.class);
        UUID pharmacistId = UUID.randomUUID();
        User pharmacist = new User();
        pharmacist.setId(pharmacistId);
        User prescriberUser = new User();
        prescriberUser.setId(UUID.randomUUID());
        Staff prescriber = new Staff();
        prescriber.setId(UUID.randomUUID());
        prescriber.setUser(prescriberUser);
        rx.setStaff(prescriber);
        when(roles.requireActiveHospitalId()).thenReturn(hospitalId);
        when(roles.getCurrentUserId()).thenReturn(pharmacistId);
        when(users.findById(pharmacistId)).thenReturn(Optional.of(pharmacist));
        when(prescriptions.findById(rx.getId())).thenReturn(Optional.of(rx));
        when(prescriptions.save(any(Prescription.class))).thenAnswer(i -> i.getArgument(0));
        PharmacistVerificationService service = new PharmacistVerificationService(prescriptions, users, roles,
            Clock.systemUTC(),
            new com.example.hms.service.EndedStayOrderGuard(mock(com.example.hms.repository.AdmissionRepository.class)));
        service.setProductCheck(check);
        return service;
    }

    @Test
    void theVerificationIsRefusedAndNothingIsStamped() {
        Prescription rx = linked("Paracétamol sirop 250 mg/5 mL", syrup);
        PrescriptionRepository prescriptions = mock(PrescriptionRepository.class);
        PharmacistVerificationService service = verification(prescriptions, rx);

        assertThatThrownBy(() -> service.verify(rx.getId(), "vu"))
            .isInstanceOf(BusinessException.class)
            .hasMessageContaining("250 mg/5 ml").hasMessageContaining("120 mg/5 ml")
            .hasMessageContaining("demande de clarification");
        assertThat(rx.getPharmacistVerifiedAt()).isNull();
        verify(prescriptions, never()).save(any());
    }

    @Test
    void anOrderWhoseNameAndItemAgreeIsVerifiedAsBefore() {
        Prescription rx = linked("Paracétamol sirop 120 mg/5 mL", syrup);
        PrescriptionRepository prescriptions = mock(PrescriptionRepository.class);

        Prescription verified = verification(prescriptions, rx).verify(rx.getId(), null);

        assertThat(verified.getPharmacistVerifiedAt()).isNotNull();
    }

    /** Review: the attestation at the counter is a verification, and the hand-over asks the same question. */
    @Test
    void theAttestationAtTheCounterIsRefusedAndNothingIsStamped() {
        Prescription rx = linked("Paracétamol 1 g", tablet500);
        PharmacistVerificationService service = verification(mock(PrescriptionRepository.class), rx);
        User pharmacist = new User();
        pharmacist.setId(UUID.randomUUID());

        assertThatThrownBy(() -> service.verifyAtCounter(rx, pharmacist))
            .isInstanceOf(BusinessException.class)
            .extracting("messageKey").isEqualTo("pharmacy.r7.nameStrengthConflict");
        assertThat(rx.getPharmacistVerifiedAt()).isNull();
        assertThatThrownBy(() -> check.refuseStrengthConflict(rx)).isInstanceOf(BusinessException.class)
            .hasMessageContaining("1000 mg").hasMessageContaining("500 mg").hasMessageContaining("délivrer");

        Prescription agreeing = linked("Paracétamol 500 mg", tablet500);
        verification(mock(PrescriptionRepository.class), agreeing).verifyAtCounter(agreeing, pharmacist);
        assertThat(agreeing.getPharmacistVerifiedAt()).isNotNull();
        check.refuseStrengthConflict(agreeing);
        check.refuseStrengthConflict(linked("Paracétamol 1 g", null));
    }
}
