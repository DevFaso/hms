package com.example.hms.cdshooks.rules;

import com.example.hms.cdshooks.dto.CdsHookDtos.CdsCard;
import com.example.hms.cdshooks.dto.CdsHookDtos.Source;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientVitalSign;
import com.example.hms.model.Prescription;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PatientVitalSignRepository;
import com.example.hms.repository.PrescriptionRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.offset;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CdsRuleEngineTest {

    private final PrescriptionRepository prescriptionRepository = mock(PrescriptionRepository.class);
    private final MedicationCatalogItemRepository catalogRepository = mock(MedicationCatalogItemRepository.class);
    private final PatientVitalSignRepository vitalSignRepository = mock(PatientVitalSignRepository.class);

    private CdsRuleEngine engineWith(List<CdsRule> rules) {
        return new CdsRuleEngine(rules, prescriptionRepository, catalogRepository, vitalSignRepository);
    }

    @Test
    void parsesSimpleMgDose() {
        assertThat(CdsRuleEngine.parseDoseMg("500 mg")).isEqualTo(500.0);
    }

    @Test
    void parsesGramsAsMg() {
        assertThat(CdsRuleEngine.parseDoseMg("0.25 g")).isCloseTo(250.0, offset(0.001));
    }

    @Test
    void parsesCommaDecimalSeparator() {
        assertThat(CdsRuleEngine.parseDoseMg("12,5 mg PO BID"))
            .isCloseTo(12.5, offset(0.001));
    }

    @Test
    void parsesUnknownFormatReturnsNull() {
        assertThat(CdsRuleEngine.parseDoseMg("BID after meals")).isNull();
        assertThat(CdsRuleEngine.parseDoseMg(null)).isNull();
        assertThat(CdsRuleEngine.parseDoseMg("")).isNull();
    }

    @Test
    void filtersTerminalStatusFromActivePrescriptionList() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        Prescription active = Prescription.builder()
            .medicationName("Amoxicillin")
            .status(PrescriptionStatus.SIGNED)
            .build();
        Prescription terminal = Prescription.builder()
            .medicationName("Ibuprofen")
            .status(PrescriptionStatus.CANCELLED)
            .build();
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId))
            .thenReturn(List.of(active, terminal));

        CdsRuleEngine engine = engineWith(List.of());
        List<Prescription> kept = engine.loadActivePrescriptions(patientId, hospitalId);

        assertThat(kept).containsExactly(active);
    }

    /**
     * QA D1523: the context's other orders hold the proposals (a draft, an order waiting for its signature)
     * beside the orders in force, for the duplicate and interaction warnings; withdrawn and rejected ones stay out.
     */
    @Test
    void theOtherOrdersHoldProposalsAndLeaveOutWithdrawnOnes() {
        UUID patientId = UUID.randomUUID();
        UUID hospitalId = UUID.randomUUID();
        List<Prescription> all = new java.util.ArrayList<>();
        for (PrescriptionStatus status : PrescriptionStatus.values()) {
            all.add(Prescription.builder().medicationName(status.name()).status(status).build());
        }
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(patientId, hospitalId)).thenReturn(all);

        List<String> kept = engineWith(List.of()).loadActivePrescriptions(patientId, hospitalId).stream()
            .map(Prescription::getMedicationName).toList();

        assertThat(kept).contains("DRAFT", "PENDING_SIGNATURE", "SIGNED", "DISPENSED")
            .doesNotContain("CANCELLED", "DISCONTINUED", "PARTNER_REJECTED");
        assertThat(kept).hasSize(PrescriptionStatus.values().length - 3);
    }

    /** QA D1523: a second draft of a drug is warned about as a duplicate of the first, naming its status. */
    @Test
    void aSecondDraftOfTheSameDrugIsADuplicateOfTheFirst() {
        UUID hospitalId = UUID.randomUUID();
        Patient patient = Patient.builder().build();
        patient.setId(UUID.randomUUID());
        patient.setDateOfBirth(LocalDate.now().minusYears(40));
        Prescription firstDraft = Prescription.builder()
            .medicationName("Amoxicilline 500 mg").status(PrescriptionStatus.DRAFT).build();
        firstDraft.setId(UUID.randomUUID());
        firstDraft.setCreatedAt(java.time.LocalDateTime.now().minusMinutes(5));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(patient.getId(), hospitalId))
            .thenReturn(List.of(firstDraft));

        List<CdsCard> cards = engineWith(List.of(new DuplicateMedicationOrderRule()))
            .evaluateProposedPrescription(patient, hospitalId, "Amoxicilline 500 mg", null, "500 mg", "PO");

        assertThat(cards).singleElement().satisfies(card -> {
            assertThat(card.indicator()).isEqualTo(CdsCard.Indicator.WARNING);
            assertThat(card.detail()).containsIgnoringCase("draft");
        });
    }

    @Test
    void buildContextResolvesRxnormFromCatalog() {
        UUID hospitalId = UUID.randomUUID();
        MedicationCatalogItem item = MedicationCatalogItem.builder()
            .nameFr("amoxicilline").genericName("amoxicillin")
            .code("AMOX-500").rxnormCode("723")
            .build();
        when(catalogRepository.findByHospitalIdAndCode(hospitalId, "AMOX-500"))
            .thenReturn(Optional.of(item));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(any(), eq(hospitalId)))
            .thenReturn(List.of());

        Patient p = Patient.builder().build();
        p.setId(UUID.randomUUID());
        p.setDateOfBirth(LocalDate.now().minusYears(40));

        CdsRuleEngine engine = engineWith(List.of());
        CdsRuleContext ctx = engine.buildContext(p, hospitalId,
            "Amoxicillin 500", "AMOX-500", "500 mg", null);

        assertThat(ctx.proposedRxnormCode()).isEqualTo("723");
        assertThat(ctx.proposedDoseMg()).isEqualTo(500.0);
        assertThat(ctx.proposedCatalogItem()).isSameAs(item);
    }

    @Test
    void buildContextLoadsLatestWeight() {
        UUID hospitalId = UUID.randomUUID();
        Patient p = Patient.builder().build();
        p.setId(UUID.randomUUID());
        p.setDateOfBirth(LocalDate.now().minusYears(5));
        PatientVitalSign vs = new PatientVitalSign();
        vs.setWeightKg(20.0);
        when(vitalSignRepository.findFirstByPatient_IdAndHospital_IdAndWeightKgIsNotNullOrderByRecordedAtDesc(p.getId(), hospitalId))
            .thenReturn(Optional.of(vs));
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(p.getId(), hospitalId))
            .thenReturn(List.of());

        CdsRuleContext ctx = engineWith(List.of()).buildContext(p, hospitalId,
            "Amoxicillin", null, "500 mg", null);

        assertThat(ctx.patientWeightKg()).isEqualTo(20.0);
    }

    @Test
    void evaluateAggregatesAllRuleCards() {
        CdsCard cardA = card("from-A");
        CdsCard cardB = card("from-B");
        CdsRule a = stubRule("a", List.of(cardA));
        CdsRule b = stubRule("b", List.of(cardB));

        List<CdsCard> result = engineWith(List.of(a, b)).evaluate(emptyContext());

        assertThat(result).extracting(CdsCard::summary)
            .containsExactly("from-A", "from-B");
    }

    @Test
    void buggyRuleDoesNotBlockOtherRules() {
        CdsRule explosive = new CdsRule() {
            @Override public String id() { return "explosive"; }
            @Override public List<CdsCard> evaluate(CdsRuleContext c) {
                throw new RuntimeException("boom");
            }
        };
        CdsRule healthy = stubRule("healthy", List.of(card("ok")));

        List<CdsCard> result = engineWith(List.of(explosive, healthy)).evaluate(emptyContext());

        assertThat(result).extracting(CdsCard::summary).containsExactly("ok");
    }

    /** The watch agents hear of a rule that broke by its code, and a listener that breaks costs no card. */
    @Test
    void aRuleThatBreaksIsToldByItsCodeAndTellingNeverCostsTheOtherRules() {
        CdsRule explosive = new CdsRule() {
            @Override public String id() { return "explosive"; }
            @Override public List<CdsCard> evaluate(CdsRuleContext c) {
                throw new IllegalStateException("boom");
            }
        };
        List<String> told = new java.util.ArrayList<>();
        CdsRuleEngine engine = engineWith(List.of(explosive, stubRule("healthy", List.of(card("ok")))));
        engine.setFailureListener(told::add);

        assertThat(engine.evaluate(emptyContext())).extracting(CdsCard::summary).containsExactly("ok");
        assertThat(told).containsExactly("explosive");

        engine.setFailureListener(check -> {
            throw new IllegalStateException("the listener broke");
        });
        assertThat(engine.evaluate(emptyContext())).extracting(CdsCard::summary).containsExactly("ok");
    }

    @Test
    void unpagedFallbackWhenHospitalIdMissing() {
        UUID patientId = UUID.randomUUID();
        Prescription active = Prescription.builder()
            .medicationName("Amox")
            .status(PrescriptionStatus.SIGNED)
            .build();
        Page<Prescription> page = new PageImpl<>(List.of(active));
        when(prescriptionRepository.findByPatient_Id(patientId, Pageable.unpaged()))
            .thenReturn(page);

        List<Prescription> active2 = engineWith(List.of()).loadActivePrescriptions(patientId, null);
        assertThat(active2).containsExactly(active);
    }

    /* ------------------------------------------------------------------ */

    private static CdsRule stubRule(String id, List<CdsCard> cards) {
        return new CdsRule() {
            @Override public String id() { return id; }
            @Override public List<CdsCard> evaluate(CdsRuleContext c) { return cards; }
        };
    }

    private static CdsCard card(String summary) {
        return new CdsCard(summary, null, CdsCard.Indicator.INFO,
            new Source("test", null, null), null, null, null, "uuid-" + summary);
    }

    private static CdsRuleContext emptyContext() {
        return new CdsRuleContext(null, null, null, null, null, null, null, null, List.of(), List.of());
    }

    /** CR-02: a dose rule that throws is no clean check: its card holds the signature. Fail-fast stays off here. */
    @Test
    void aDoseRuleThatThrowsLeavesAHeldCardNotSilence() {
        CdsRule explosive = new CdsRule() {
            @Override public String id() { return "adult-paracetamol"; }
            @Override public List<CdsCard> evaluate(CdsRuleContext c) {
                throw new IllegalStateException("boom");
            }
        };

        assertThat(engineWith(List.of(explosive)).evaluate(emptyContext())).singleElement().satisfies(held -> {
            assertThat(held.needsReasonAtSignature()).isTrue();
            assertThat(held.exceptionKey()).isEqualTo("checkFailed:adult-paracetamol");
        });
    }

    /** QA R117-D-16: the context reads a dose in mL through the concentration the order's name states. */
    @Test
    void buildContextReadsMillilitresThroughTheConcentrationInTheName() {
        UUID hospitalId = UUID.randomUUID();
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(any(), eq(hospitalId))).thenReturn(List.of());
        Patient p = Patient.builder().build();
        p.setId(UUID.randomUUID());
        p.setDateOfBirth(LocalDate.now().minusYears(40));

        CdsRuleEngine engine = engineWith(List.of());

        assertThat(engine.buildContext(p, hospitalId, "Amoxicilline sirop 250 mg/5 ml", null, "10 ml", null)
            .proposedDoseMg()).isEqualTo(500.0);
        assertThat(engine.buildContext(p, hospitalId, "Amoxicilline sirop", null, "10 ml", null)
            .proposedDoseMg()).isNull();
    }

    private static com.example.hms.model.medication.MedicationCatalogItem product(String name, String strength,
                                                                                  String unit, String form) {
        com.example.hms.model.medication.MedicationCatalogItem item =
            new com.example.hms.model.medication.MedicationCatalogItem();
        item.setId(UUID.randomUUID());
        item.setNameFr(name);
        item.setGenericName(name);
        item.setStrength(strength);
        item.setStrengthUnit(unit);
        item.setForm(form);
        return item;
    }

    private Double doseOf(String name, String dose, com.example.hms.model.medication.MedicationCatalogItem item,
                          boolean oneOfSeveral) {
        UUID hospitalId = UUID.randomUUID();
        when(prescriptionRepository.findByPatient_IdAndHospital_Id(any(), eq(hospitalId))).thenReturn(List.of());
        Patient p = Patient.builder().build();
        p.setId(UUID.randomUUID());
        p.setDateOfBirth(LocalDate.now().minusYears(40));
        return engineWith(List.of()).buildContext(p, hospitalId, new CdsRuleEngine.ProposedOrder(name, null, dose,
            null, item, null, null, null, null, false, oneOfSeveral)).proposedDoseMg();
    }

    /**
     * Review of R117-D-16: a name that matches several syrups links none, and the item kept for the dose limits
     * is one of them. Its concentration is not the ordered product's: 10 mL is 240 mg of one and 500 mg of the
     * other, so the dose is not read, whichever of the two the catalogue handed over.
     */
    @Test
    void theStrengthOfAnItemThatStandsForSeveralProductsIsNeverTheOrdersStrength() {
        var weak = product("Paracétamol sirop", "120", "mg/5 mL", "SYRUP");
        var strong = product("Paracétamol sirop", "250", "mg/5 mL", "SYRUP");
        // Either ordering of the catalogue: whichever item was kept, the volume is not converted.
        assertThat(doseOf("Paracétamol sirop", "10 mL", weak, true)).isNull();
        assertThat(doseOf("Paracétamol sirop", "10 mL", strong, true)).isNull();
        // The same for a count of tablets.
        assertThat(doseOf("Paracétamol", "2 cp", product("Paracétamol", "500", "mg", "TABLET"), true)).isNull();
        assertThat(doseOf("Paracétamol", "2 cp", product("Paracétamol", "1", "g", "TABLET"), true)).isNull();
        // Review: a count is read from the strength the name itself states, whatever the kept item says.
        assertThat(doseOf("Paracétamol 500 mg", "2 cp", product("Paracétamol", "500", "mg", "TABLET"), true))
            .isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 500 mg cp", "2 cp", product("Paracétamol", "1", "g", "TABLET"), true))
            .isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 1 g", "2 comprimés", product("Paracétamol", "500", "mg", "TABLET"), true))
            .isEqualTo(2000.0);
        // A name whose strength is not one mass leaves the count unread.
        assertThat(doseOf("Paracétamol 500 mg/5 mL", "2 cp", product("Paracétamol", "500", "mg", "TABLET"), true))
            .isNull();
        assertThat(doseOf("Paracétamol 500", "2 cp", product("Paracétamol", "500", "mg", "TABLET"), true)).isNull();
        // The strength the name itself states is the order's own.
        assertThat(doseOf("Paracétamol sirop 250 mg/5 mL", "10 mL", weak, true)).isEqualTo(500.0);
        // A dose written in mg needs no strength; an order linked to its item reads the item's.
        assertThat(doseOf("Paracétamol sirop", "500 mg", weak, true)).isEqualTo(500.0);
        assertThat(doseOf("Paracétamol sirop", "10 mL", weak, false)).isEqualTo(240.0);
        assertThat(doseOf("Paracétamol sirop", "10 mL", strong, false)).isEqualTo(500.0);
    }

    /**
     * Review: a linked 500 mg item and a name that says « 1 g » beside the count of its pack. Two tablets were
     * counted as 1000 mg from the item. The pack is now read past, so the name's 1 g is seen: the two strengths
     * differ and the count is not read (the strength alert stops the order); with no item to contradict it reads
     * 2000 mg. A name whose strength is not understood, one that states none, or a bare number, leaves the item's
     * strength in use, as before.
     */
    @Test
    void aCountIsNeverReadFromAnItemWhoseStrengthTheNameDoesNotConfirm() {
        var tablet500 = product("Paracétamol", "500", "mg", "TABLET");
        var tablet1g = product("Paracétamol", "1", "g", "TABLET");
        assertThat(doseOf("Paracétamol 1 g boîte de 16", "2 cp", tablet500, false)).isNull();
        assertThat(doseOf("Paracétamol 1 g B/16", "2 cp", tablet500, false)).isNull();
        assertThat(doseOf("Paracétamol 1 000 mg", "2 cp", tablet500, false)).isNull();
        assertThat(doseOf("Paracétamol 1 g boîte de 16", "2 cp", tablet1g, false)).isEqualTo(2000.0);
        assertThat(doseOf("Paracétamol 1 000 mg 8 cp", "2 cp", tablet1g, false)).isEqualTo(2000.0);
        assertThat(doseOf("Paracétamol 1 g boîte de 16", "2 cp", tablet500, true)).isEqualTo(2000.0);
        assertThat(doseOf("Paracétamol 1 g boîte de 16", "2 cp", null, false)).isEqualTo(2000.0);
        // A name whose strength is not understood (a number nothing explains beside it, a bare count of tablets)
        // contradicts nothing: the linked item's strength counts the tablets, as on the base branch. Review: every
        // rule that left such a count unread lost the dose of a correct order (« 500 mg 16 cp », « 500 mg 3 cp »).
        assertThat(doseOf("Paracétamol 1 g x 2", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 500 mg + caféine 50 mg", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 500 250 mg", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 500 mg 16 cp", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Azithromycine 500 mg 3 cp", "1 cp", tablet500, false)).isEqualTo(500.0);
        assertThat(doseOf("Paracétamol 500 mg comprimé effervescent 16 cp", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 500 mg 16 cp", "2 cp", null, false)).isNull();
        // No strength stated: the linked item's, as it always was.
        assertThat(doseOf("Paracétamol", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol comprimé boîte de 16", "2 cp", tablet500, false)).isEqualTo(1000.0);
        assertThat(doseOf("Paracétamol 500 mg boîte de 16", "2 cp", tablet500, false)).isEqualTo(1000.0);
    }
}
