package com.example.hms.service.billing;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Staff;
import com.example.hms.payload.dto.billing.PriceLinkGapDTO;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.PriceLinkUseRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.TreatmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * QA r117 M-02: a stay in observation was billed a full ward day, and a specialist's visit the general consultation,
 * because their price-list items were not linked; nothing said so. This names, for the hospital admin and the
 * accountant, what the hospital did in the last {@link #PERIOD_DAYS} days that its price list does not price.
 *
 * <p>Each lookup is the one the checkout makes ({@link TariffResolver#peek}, {@link ConsultationTariffContext},
 * {@link VisitPriceList}), without its locks: a price found there is not a gap. Counts only: no patient is read.
 * The emergency night tariff is not judged (the hour of a visit is not part of the count), nor is a consultation
 * chosen by the words of a visit's reason.
 */
@Service
@RequiredArgsConstructor
public class PriceLinkGapsService {

    static final int PERIOD_DAYS = 90;

    private final PriceListService priceListService;
    private final PriceLinkUseRepository uses;
    private final TariffResolver tariffResolver;
    private final TreatmentRepository treatmentRepository;
    private final StaffRepository staffRepository;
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
        List<Object[]> visits = uses.countVisits(lookup.hospitalId, since);
        Map<UUID, Staff> clinicians = staffRepository.findAllById(visits.stream().map(row -> (UUID) row[3])
            .filter(Objects::nonNull).distinct().toList()).stream()
            .collect(Collectors.toMap(Staff::getId, Function.identity()));
        Map<PriceListSystemKey, Long> byKey = new EnumMap<>(PriceListSystemKey.class);
        for (Object[] row : visits) {
            PriceListSystemKey key = ConsultationTariffContext.usualKey((EncounterType) row[0], (String) row[1],
                (String) row[2], clinicians.get((UUID) row[3]));
            byKey.merge(key, ((Number) row[4]).longValue(), Long::sum);
        }
        boolean general = lookup.prices(PriceListSystemKey.CONSULTATION_DEFAULT)
            || lookup.services.naming(ConsultationChargeSource.CONSULTATION_WORDS).isPresent();
        byKey.forEach((key, count) -> {
            boolean priced = key == PriceListSystemKey.CONSULTATION_DEFAULT ? general : lookup.prices(key);
            if (!priced) {
                gaps.add(system(key, count, general ? PriceListSystemKey.CONSULTATION_DEFAULT : null));
            }
        });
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
