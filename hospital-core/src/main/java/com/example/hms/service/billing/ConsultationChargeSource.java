package com.example.hms.service.billing;

import com.example.hms.enums.PriceListCategory;
import com.example.hms.service.clinicalrules.ClinicalRuleSetKey;
import com.example.hms.service.clinicalrules.ProvisionalRule;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.ItemCategory;
import com.example.hms.model.EncounterTreatment;
import com.example.hms.model.Treatment;
import com.example.hms.repository.EncounterTreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * QA D972: each service recorded on the visit at the hospital's own price for
 * it; when none was recorded, one consultation line, priced by the hospital's
 * single active service named for a consultation, else at zero.
 */
@Component
@RequiredArgsConstructor
@ProvisionalRule(ClinicalRuleSetKey.CONSULTATION_FEE)
public class ConsultationChargeSource implements VisitChargeSource {

    /** Words a hospital's priced-service name uses for a consultation (EN/FR/ES). */
    static final List<String> CONSULTATION_WORDS = List.of("consultation", "consulta");

    static final String CONSULTATION_CODE = "billing.checkout.consultation";

    private final EncounterTreatmentRepository encounterTreatmentRepository;
    /**
     * QA R97-31 (owner decision 2026-12-12): whether the visit gets the automatic consultation line is decided in
     * ONE place, for every kind of visit: a planned stay (QA D2701, V345), an episode already billed its
     * consultation. This source only prices the line ({@code ConsultationFeeDecisionGuardTest}).
     */
    private final ConsultationFeeDecision consultationFee;

    @Override
    public BillableOrderType type() {
        return BillableOrderType.CONSULTATION;
    }

    @Override
    public List<VisitCharge> charges(Visit visit) {
        List<EncounterTreatment> services = encounterTreatmentRepository.findByEncounter_Id(visit.encounter().getId());
        List<VisitCharge> lines = new ArrayList<>();
        for (EncounterTreatment given : services) {
            Treatment treatment = given.getTreatment();
            if (treatment != null && treatment.getName() != null) {
                // PR 3: the service's own tariff (a TREATMENT link) first, else the service's price.
                Optional<TariffResolver.Tariff> tariff = treatment.getId() == null ? Optional.empty()
                    : visit.tariff(PriceListLinkType.TREATMENT, treatment.getId().toString());
                // QA D3980 (r77): a line no plan rule can read is never covered (fail closed), so a service with
                // no tariff says what it bills: a consultation when the hospital named it one, else another service
                // (a plan's OTHER_SERVICE rule, or its default rate, applies). A tariffed one reads its item's.
                lines.add(tariff.map(t -> VisitCharge.tariffed(t, ItemCategory.SERVICE, 1))
                    .orElseGet(() -> new VisitCharge(treatment.getName(), null, ItemCategory.SERVICE, 1,
                        treatment.getPrice(), treatment).coveredAs(serviceCategoryOf(treatment))));
            }
        }
        if (!services.isEmpty()) {
            // Owner decision 2026-12-12: a recorded consultation always bills; a repeat in the episode is audited.
            consultationFee.recordedConsultationBilled(visit.encounter());
        }
        if (services.isEmpty() && consultationFee.defaultConsultationDue(visit.encounter())) {
            var keys = tariffKeys(visit);
            Optional<TariffResolver.Tariff> tariff = consultationTariff(visit, keys);
            if (tariff.isPresent()) {
                lines.add(VisitCharge.tariffed(tariff.get(), ItemCategory.SERVICE, 1)
                    .coveredAs(PriceListCategory.CONSULTATION));
                return lines;
            }
            Optional<Treatment> consultation = visit.prices().naming(CONSULTATION_WORDS);
            // QA D1901: the hospital's own service name as written; else the
            // server's word for it, shown in each reader's language.
            // QA D3603 (r71): the default consultation is a consultation to a plan's category rule, however priced.
            if (keys.size() > 1) {
                BillingText.Arg serviceName = consultation.map(t -> BillingText.value(t.getName()))
                    .orElseGet(() -> BillingText.code(CONSULTATION_CODE));
                lines.add(VisitCharge.worded(BillingText.of(ConsultationTariffContext.FALLBACK_LABEL, serviceName),
                    ItemCategory.SERVICE, 1, consultation).coveredAs(PriceListCategory.CONSULTATION));
                return lines;
            }
            lines.add((consultation.isPresent()
                ? VisitCharge.of(consultation.get().getName(), ItemCategory.SERVICE, 1, consultation)
                : VisitCharge.worded(BillingText.of(CONSULTATION_CODE), ItemCategory.SERVICE, 1, consultation))
                .coveredAs(PriceListCategory.CONSULTATION));
        }
        return lines;
    }

    /**
     * QA D4221 (round 81): the consultation tariff of this visit, the most specific its hospital's price list holds
     * ({@link ConsultationTariffContext}): the emergency night tariff for an emergency seen at night, a specialty's
     * for a visit of its department, the default consultation otherwise. The hour is the patient's arrival (else
     * the visit's date) on the hospital's clock.
     */
    private static List<PriceListSystemKey> tariffKeys(Visit visit) {
        return tariffKeys(visit.encounter(), visit.tariffs()::businessTime,
            visit.tariffs().bookingKind(visit.encounter().getAppointment()));
    }

    /** One rule for the checkout and for the warning of unlinked prices ({@link PriceLinkGapsService}). */
    static List<PriceListSystemKey> tariffKeys(com.example.hms.model.Encounter visit,
            java.util.function.UnaryOperator<java.time.LocalDateTime> onTheHospitalsClock, String bookingKind) {
        java.time.LocalDateTime arrived = visit.getArrivalTimestamp() != null
            ? visit.getArrivalTimestamp() : visit.getEncounterDate();
        return ConsultationTariffContext.keysFor(visit, onTheHospitalsClock.apply(arrived), bookingKind);
    }

    private static Optional<TariffResolver.Tariff> consultationTariff(Visit visit, List<PriceListSystemKey> keys) {
        for (PriceListSystemKey key : keys) {
            Optional<TariffResolver.Tariff> tariff = visit.tariff(PriceListLinkType.SYSTEM, key.name());
            if (tariff.isPresent()) {
                return Optional.of(ConsultationTariffContext.labelFallback(keys, key, tariff.get()));
            }
        }
        return Optional.empty();
    }

    /** QA D3980: the category of a hospital's own service billed with no tariff, by the words of its name. */
    static PriceListCategory serviceCategoryOf(Treatment treatment) {
        String name = treatment.getName() == null ? "" : treatment.getName().toLowerCase(java.util.Locale.ROOT);
        return CONSULTATION_WORDS.stream().anyMatch(name::contains)
            ? PriceListCategory.CONSULTATION : PriceListCategory.OTHER_SERVICE;
    }
}
