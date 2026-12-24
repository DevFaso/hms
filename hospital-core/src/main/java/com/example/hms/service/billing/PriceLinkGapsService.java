package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.model.Encounter;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.payload.dto.billing.PriceLinkGapDTO;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.PriceLinkUseRepository;
import com.example.hms.repository.TreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * QA r117 M-02: a stay in observation was billed a full ward day, and a specialist's visit the general consultation,
 * because their price-list items were not linked; nothing said so. This names, for the hospital admin and the
 * accountant, what the hospital did in the last {@link #PERIOD_DAYS} days that its price list does not price.
 *
 * <p>Each lookup is the one the checkout makes ({@link TariffResolver#peek}, {@link ConsultationTariffContext},
 * {@link VisitPriceList}), without its locks: a price found there is not a gap. Counts only leave this class, never a visit or a patient.
 */
@Service
@RequiredArgsConstructor
public class PriceLinkGapsService {

    static final int PERIOD_DAYS = 90;
    /** The latest visits judged: enough to find what a hospital does, without reading a whole quarter of a large one. */
    static final int VISITS_READ = 3000;

    private final PriceListService priceListService;
    private final PriceLinkUseRepository uses;
    private final TariffResolver tariffResolver;
    private final TreatmentRepository treatmentRepository;
    private final LabTestDefinitionRepository labTestDefinitionRepository;

    /** The gaps of the acting hospital, the most used first. Its admin and its accountant only. */
    @Transactional(readOnly = true)
    public List<PriceLinkGapDTO> gaps() {
        UUID hospitalId = priceListService.requireMaintainer().hospitalId();
        LocalDate today = priceListService.today();
        LocalDateTime since = today.minusDays(PERIOD_DAYS).atStartOfDay();
        VisitPriceList services = new VisitPriceList(treatmentRepository.findByHospital_Id(hospitalId));
        Lookup lookup = new Lookup(hospitalId, today, services);
        List<PriceLinkGapDTO> gaps = new ArrayList<>();
        stays(lookup, since, gaps);
        consultations(lookup, since, gaps);
        acts(lookup, since, gaps);
        gaps.sort(Comparator.comparing((PriceLinkGapDTO gap) -> gap.billedAs() == null)
            .thenComparing(Comparator.comparingLong(PriceLinkGapDTO::uses).reversed()));
        return gaps;
    }

    private void stays(Lookup lookup, LocalDateTime since, List<PriceLinkGapDTO> gaps) {
        long observed = 0;
        long perWardDay = 0;
        for (Object[] row : uses.endedStays(lookup.hospitalId, since)) {
            // As the checkout bills them: a newborn only with a cot of their own, an observation apart under 24 hours.
            if (row[0] == AdmissionType.NEWBORN && ((Number) row[3]).longValue() == 0) {
                continue;
            }
            if (row[0] == AdmissionType.OBSERVATION
                    && BedDaysChargeSource.underADay((LocalDateTime) row[1], (LocalDateTime) row[2])) {
                observed++;
            } else {
                perWardDay++;
            }
        }
        boolean perDay = lookup.prices(PriceListSystemKey.BED_DAY)
            || lookup.services.naming(BedDaysChargeSource.STAY_WORDS).isPresent();
        if (observed > 0 && !lookup.prices(PriceListSystemKey.BED_DAY_OBSERVATION)) {
            gaps.add(system(PriceListSystemKey.BED_DAY_OBSERVATION, observed, perDay ? PriceListSystemKey.BED_DAY : null));
        }
        if (perWardDay > 0 && !perDay) {
            gaps.add(system(PriceListSystemKey.BED_DAY, perWardDay, null));
        }
    }

    private void consultations(Lookup lookup, LocalDateTime since, List<PriceLinkGapDTO> gaps) {
        Map<List<PriceListSystemKey>, Long> byKeys = new LinkedHashMap<>();
        for (Object[] row : uses.visitsBilledAConsultation(lookup.hospitalId, since, Limit.of(VISITS_READ))) {
            // The checkout's own choice, over the same visit: its schedule, department, reason, clinician and hour.
            Encounter visit = (Encounter) row[0];
            byKeys.merge(ConsultationChargeSource.tariffKeys(visit, tariffResolver::businessTimeOf, row[1] == null && row[2] == null
                ? null : ConsultationTariffContext.bookingLabel((String) row[1], (String) row[2])), 1L, Long::sum);
        }
        boolean named = lookup.services.naming(ConsultationChargeSource.CONSULTATION_WORDS).isPresent();
        Map<PriceLinkGapDTO, Long> found = new LinkedHashMap<>();
        byKeys.forEach((keys, count) -> {
            PriceListSystemKey billed = keys.stream().filter(key -> lookup.prices(key)
                || (named && key == PriceListSystemKey.CONSULTATION_DEFAULT)).findFirst().orElse(null);
            if (billed != keys.get(0)) {
                found.merge(system(keys.get(0), 0, billed), count, Long::sum);
            }
        });
        found.forEach((gap, count) ->
            gaps.add(new PriceLinkGapDTO(gap.linkType(), gap.linkKey(), gap.name(), count, gap.billedAs())));
    }

    private void acts(Lookup lookup, LocalDateTime since, List<PriceLinkGapDTO> gaps) {
        Map<String, Long> procedures = new LinkedHashMap<>();
        for (Object[] row : uses.countProcedures(lookup.hospitalId, since)) {
            String code = (String) row[0];
            String name = (String) row[1];
            if (!lookup.prices(PriceListLinkType.PROCEDURE_CODE, code != null && !code.isBlank() ? code : name, name)) {
                procedures.merge(name, ((Number) row[2]).longValue(), Long::sum);
            }
        }
        procedures.forEach((name, count) ->
            gaps.add(new PriceLinkGapDTO(PriceListLinkType.PROCEDURE_CODE, null, name, count, null)));
        for (Object[] row : uses.countLabTests(lookup.hospitalId, since)) {
            LabTestDefinition test = (LabTestDefinition) row[0];
            boolean priced = LabTestLineage.ancestry(test, labTestDefinitionRepository).stream()
                .anyMatch(version -> lookup.prices(PriceListLinkType.LAB_TEST_DEFINITION, version.toString(), test.getName()));
            if (!priced) {
                gaps.add(new PriceLinkGapDTO(PriceListLinkType.LAB_TEST_DEFINITION, null, test.getName(),
                    ((Number) row[1]).longValue(), null));
            }
        }
        for (Object[] row : uses.countFreeTextImaging(lookup.hospitalId, since)) {
            String study = (String) row[1];
            if (!lookup.prices(PriceListLinkType.IMAGING_STUDY, ((ImagingModality) row[0]).name() + ":" + study, study)) {
                gaps.add(new PriceLinkGapDTO(PriceListLinkType.IMAGING_STUDY, null, study,
                    ((Number) row[2]).longValue(), null));
            }
        }
    }

    private static PriceLinkGapDTO system(PriceListSystemKey key, long uses, PriceListSystemKey billedAs) {
        return new PriceLinkGapDTO(PriceListLinkType.SYSTEM, key.name(), null, uses,
            billedAs == null ? null : billedAs.name());
    }

    /** What the checkout would find today, asked without charging. */
    private final class Lookup {
        private final UUID hospitalId;
        private final LocalDate day;
        private final VisitPriceList services;

        private Lookup(UUID hospitalId, LocalDate day, VisitPriceList services) {
            this.hospitalId = hospitalId;
            this.day = day;
            this.services = services;
        }

        private boolean prices(PriceListSystemKey key) {
            return find(PriceListLinkType.SYSTEM, key.name()).isPresent();
        }

        /** The tariff of the link, else the hospital's service of the same name. */
        private boolean prices(PriceListLinkType type, String key, String name) {
            return find(type, key).isPresent() || services.sameName(name).isPresent();
        }

        private Optional<TariffResolver.Tariff> find(PriceListLinkType type, String key) {
            return tariffResolver.peek(hospitalId, type, key, day);
        }
    }
}
