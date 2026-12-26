package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Staff;
import com.example.hms.model.Treatment;
import com.example.hms.payload.dto.billing.PriceLinkGapDTO;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.PriceLinkUseRepository;
import com.example.hms.repository.TreatmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** QA r117 M-02: what the hospital does that its price list does not price, asked as the checkout asks it. */
@DisplayName("The prices a hospital has not linked")
class PriceLinkGapsServiceTest {

    private static final UUID HOSPITAL = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 24);

    private final PriceListService priceList = mock(PriceListService.class);
    private final PriceLinkUseRepository uses = mock(PriceLinkUseRepository.class);
    private final TariffResolver tariffs = mock(TariffResolver.class);
    private final TreatmentRepository treatments = mock(TreatmentRepository.class);
    private final PriceLinkGapsService service = new PriceLinkGapsService(priceList, uses, tariffs, treatments,
        mock(LabTestDefinitionRepository.class));

    @BeforeEach
    void setUp() {
        when(priceList.requireMaintainer()).thenReturn(new PriceListService.Maintainer(UUID.randomUUID(), HOSPITAL));
        when(priceList.today()).thenReturn(TODAY);
        when(tariffs.peek(any(), any(), any(), any())).thenReturn(Optional.empty());
    }

    private void linked(PriceListLinkType type, String key) {
        when(tariffs.peek(eq(HOSPITAL), eq(type), eq(key), eq(TODAY))).thenReturn(Optional.of(
            new TariffResolver.Tariff(UUID.randomUUID(), UUID.randomUUID(), key, BigDecimal.TEN)));
    }

    private static PriceLinkGapDTO system(PriceListSystemKey key, long uses, PriceListSystemKey billedAs) {
        return new PriceLinkGapDTO(PriceListLinkType.SYSTEM, key.name(), null, uses, billedAs == null ? null : billedAs.name());
    }

    private static Object[] stay(AdmissionType type, int hours, long beds) {
        java.time.LocalDateTime in = TODAY.minusDays(10).atTime(8, 0);
        return new Object[]{type, in, in.plusHours(hours), beds};
    }

    private void stays(Object[]... stays) {
        when(uses.endedStays(HOSPITAL, TODAY.minusDays(90).atStartOfDay())).thenReturn(List.of(stays));
    }

    @Test
    @DisplayName("an observation under a day is billed the ward day until its own price is linked; a longer one is a ward stay")
    void observation() {
        stays(stay(AdmissionType.OBSERVATION, 6, 1), stay(AdmissionType.OBSERVATION, 48, 1),
            stay(AdmissionType.EMERGENCY, 30, 1));
        linked(PriceListLinkType.SYSTEM, "BED_DAY");
        assertThat(service.gaps()).containsExactly(
            system(PriceListSystemKey.BED_DAY_OBSERVATION, 1, PriceListSystemKey.BED_DAY));

        linked(PriceListLinkType.SYSTEM, "BED_DAY_OBSERVATION");
        assertThat(service.gaps()).isEmpty();

        stays(stay(AdmissionType.OBSERVATION, 48, 1));
        when(tariffs.peek(eq(HOSPITAL), eq(PriceListLinkType.SYSTEM), eq("BED_DAY_OBSERVATION"), eq(TODAY)))
            .thenReturn(Optional.empty());
        assertThat(service.gaps()).as("no observation of under a day").isEmpty();
    }

    @Test
    @DisplayName("a stay with no ward-day price is posted at zero, unless a service names it or the stay is not billed one")
    void wardDay() {
        stays(stay(AdmissionType.EMERGENCY, 30, 1), stay(AdmissionType.NEWBORN, 30, 1),
            stay(AdmissionType.NEWBORN, 30, 0));
        assertThat(service.gaps()).as("a newborn with no cot is billed no day")
            .containsExactly(system(PriceListSystemKey.BED_DAY, 2, null));

        stays(stay(AdmissionType.OBSERVATION, 6, 1));
        linked(PriceListLinkType.SYSTEM, "BED_DAY_OBSERVATION");
        assertThat(service.gaps()).as("a priced short observation needs no ward-day price").isEmpty();

        stays(stay(AdmissionType.EMERGENCY, 30, 1));
        Treatment ward = new Treatment();
        ward.setName("Hospitalisation");
        ward.setPrice(new BigDecimal("5000"));
        ward.setActive(true);
        when(treatments.findByHospital_Id(HOSPITAL)).thenReturn(List.of(ward));
        assertThat(service.gaps()).isEmpty();
    }

    private static Encounter visit(EncounterType type, String department, JobTitle title, int hour) {
        Department at = new Department();
        at.setName(department);
        Staff clinician = new Staff();
        clinician.setJobTitle(title);
        clinician.setSpecialization("CARDIOLOGY");
        Encounter visit = new Encounter();
        visit.setEncounterType(type);
        visit.setDepartment(at);
        visit.setStaff(clinician);
        visit.setEncounterDate(LocalDate.of(2026, 12, 18).atTime(hour, 0));
        return visit;
    }

    private void visits(Object[]... visits) {
        when(tariffs.businessTimeOf(any())).thenAnswer(asked -> asked.getArgument(0));
        when(uses.visitsBilledAConsultation(eq(HOSPITAL), any(), any())).thenReturn(List.of(visits));
    }

    @Test
    @DisplayName("consultations take the checkout's own choice: the schedule first, then type, department, clinician and hour")
    void consultations() {
        visits(new Object[]{visit(EncounterType.CONSULTATION, "Consultations", JobTitle.DOCTOR, 10), null, null},
            new Object[]{visit(EncounterType.CONSULTATION, "Consultations", JobTitle.MIDWIFE, 10), "CS-CPN", "Suivi"},
            new Object[]{visit(EncounterType.EMERGENCY, "Consultations", JobTitle.DOCTOR, 10), null, null},
            new Object[]{visit(EncounterType.CONSULTATION, "Service des urgences", JobTitle.DOCTOR, 23), null, null});
        linked(PriceListLinkType.SYSTEM, "CONSULTATION_DEFAULT");
        linked(PriceListLinkType.SYSTEM, "CONSULTATION_MIDWIFE");
        assertThat(service.gaps()).containsExactlyInAnyOrder(
            system(PriceListSystemKey.CONSULTATION_SPECIALIST, 1, PriceListSystemKey.CONSULTATION_DEFAULT),
            system(PriceListSystemKey.CONSULTATION_PRENATAL, 1, PriceListSystemKey.CONSULTATION_DEFAULT),
            system(PriceListSystemKey.CONSULTATION_EMERGENCY, 1, PriceListSystemKey.CONSULTATION_DEFAULT),
            system(PriceListSystemKey.CONSULTATION_EMERGENCY_NIGHT, 1, PriceListSystemKey.CONSULTATION_DEFAULT));

        linked(PriceListLinkType.SYSTEM, "CONSULTATION_EMERGENCY");
        assertThat(service.gaps()).as("the night one is billed the emergency price")
            .contains(system(PriceListSystemKey.CONSULTATION_EMERGENCY_NIGHT, 1, PriceListSystemKey.CONSULTATION_EMERGENCY))
            .hasSize(3);
    }

    @Test
    @DisplayName("acts: a linked one, or one a service of the same name prices, is no gap; the most used first")
    void acts() {
        LabTestDefinition blood = new LabTestDefinition();
        blood.setId(UUID.randomUUID());
        blood.setName("NFS");
        LabTestDefinition sugar = new LabTestDefinition();
        sugar.setId(UUID.randomUUID());
        sugar.setName("Glycémie");
        when(uses.countLabTests(any(), any())).thenReturn(List.of(new Object[]{blood, 9L}, new Object[]{sugar, 7L}));
        when(uses.countProcedures(any(), any())).thenReturn(List.of(new Object[]{"P-1", "Suture", 2L},
            new Object[]{null, "Pansement", 8L}));
        when(uses.countFreeTextImaging(any(), any())).thenReturn(
            List.<Object[]>of(new Object[]{ImagingModality.XRAY, "Thorax", 3L}));
        linked(PriceListLinkType.LAB_TEST_DEFINITION, blood.getId().toString());
        linked(PriceListLinkType.PROCEDURE_CODE, "P-1");
        Treatment dressing = new Treatment();
        dressing.setName("pansement");
        dressing.setPrice(BigDecimal.ONE);
        dressing.setActive(true);
        when(treatments.findByHospital_Id(HOSPITAL)).thenReturn(List.of(dressing));

        assertThat(service.gaps()).containsExactly(
            new PriceLinkGapDTO(PriceListLinkType.LAB_TEST_DEFINITION, null, "Glycémie", 7, null),
            new PriceLinkGapDTO(PriceListLinkType.IMAGING_STUDY, null, "Thorax", 3, null));
    }
}
