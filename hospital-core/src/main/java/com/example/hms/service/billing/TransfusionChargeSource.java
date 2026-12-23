package com.example.hms.service.billing;

import com.example.hms.enums.PriceListLinkType;
import com.example.hms.enums.BloodUnitStatus;
import com.example.hms.enums.ItemCategory;
import com.example.hms.enums.TransfusionRequestStatus;
import com.example.hms.model.BloodUnit;
import com.example.hms.model.TransfusionRequest;
import com.example.hms.repository.BloodUnitRepository;
import com.example.hms.repository.TransfusionAdministrationRepository;
import com.example.hms.repository.TransfusionRequestRepository;
import com.example.hms.model.Treatment;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * QA D972: blood given on the visit. A request is charged once its blood was
 * issued (ISSUED or COMPLETED), for the units issued against it (a unit
 * returned unused is not charged); a facility that does not track units per
 * request is charged the units requested. QA R117-I-05: a bag that was hung is
 * charged whatever became of it: one stopped for a reaction is quarantined,
 * then destroyed. It was left out, and when it was the only bag the units
 * requested were charged in its place. A request still waiting, or
 * cancelled, is not charged. The line is stored as a code (QA D1901) and
 * priced by the hospital's service named as the product, else at zero.
 */
@Component
@RequiredArgsConstructor
public class TransfusionChargeSource implements OrderChargeSource {

    static final EnumSet<TransfusionRequestStatus> BILLED =
        EnumSet.of(TransfusionRequestStatus.ISSUED, TransfusionRequestStatus.COMPLETED);
    private static final Set<BloodUnitStatus> GIVEN = EnumSet.of(BloodUnitStatus.ISSUED, BloodUnitStatus.TRANSFUSED);

    static final String TRANSFUSION_CODE = "billing.checkout.transfusion";

    private final TransfusionRequestRepository transfusionRequestRepository;
    private final BloodUnitRepository bloodUnitRepository;
    private final TransfusionAdministrationRepository administrationRepository;

    @Override
    public BillableOrderType type() {
        return BillableOrderType.TRANSFUSION;
    }

    @Override
    public List<VisitCharge> charges(Visit visit) {
        List<VisitCharge> lines = new ArrayList<>();
        List<TransfusionRequest> requests = transfusionRequestRepository.findByEncounter_IdAndStatusIn(
            visit.encounter().getId(), BILLED);
        if (requests == null) {
            return lines;
        }
        for (TransfusionRequest request : requests) {
            lineOf(request, visit).ifPresent(lines::add);
        }
        return lines;
    }

    @Override
    public Optional<ServedOrder> servedOrder(UUID orderId, UUID hospitalId) {
        return transfusionRequestRepository.findById(orderId)
            .filter(request -> BILLED.contains(request.getStatus()))
            .filter(request -> request.getHospital() != null && hospitalId.equals(request.getHospital().getId()))
            .map(this::served);
    }

    @Override
    public Optional<VisitCharge> chargeOf(UUID orderId, UUID hospitalId, Visit pricing) {
        return transfusionRequestRepository.findById(orderId)
            .filter(request -> request.getHospital() != null && hospitalId.equals(request.getHospital().getId()))
            .flatMap(request -> lineOf(request, pricing));
    }

    @Override
    public Page<ServedOrder> unbilled(UUID hospitalId, Pageable page) {
        return transfusionRequestRepository.findUnbilled(hospitalId, type().name(), page)
            .map(this::served);
    }

    /**
     * QA r115: the first bag hung dates the blood, so one hung after the visit was closed (asked for before) is still
     * billed; a request with no bag hung is dated by the request.
     */
    private ServedOrder served(TransfusionRequest request) {
        LocalDateTime at = administrationRepository.findFirstStartOfRequest(request.getId())
            .orElse(request.getRequestedAt());
        return new ServedOrder(request.getId(), request.getPatient().getId(), request.getPatient().getFullName(),
            request.getEncounter() != null ? request.getEncounter().getId() : null, at, at,
            request.getRequestedBy() != null && request.getRequestedBy().getUser() != null
                ? request.getRequestedBy().getUser().getId() : null,
            null, request.getProductType() != null ? productCodeOf(request) : null);
    }

    private Optional<VisitCharge> lineOf(TransfusionRequest request, Visit visit) {
        if (request.getProductType() == null) {
            return Optional.empty();
        }
        String productCode = productCodeOf(request);
        int units = unitsGiven(request);
        if (units == 0) {
            return Optional.empty();
        }
        // QA D1901: stored as its code and the product's code, shown in each
        // reader's language. The hospital names its priced services in its
        // own language (French), so the price is matched on the French words.
        BillingText text = BillingText.of(TRANSFUSION_CODE, BillingText.code(productCode));
        // PR 3: the tariff linked to the product first, else the service named as the product.
        Optional<TariffResolver.Tariff> tariff =
            visit.tariff(PriceListLinkType.TRANSFUSION_PRODUCT, request.getProductType().name());
        // QA r115: the line names its request, so the blood is never billed twice and what is left can be told.
        return Optional.of(tariff.map(t -> VisitCharge.tariffed(t, ItemCategory.SERVICE, units))
            .orElseGet(() -> VisitCharge.worded(text, ItemCategory.SERVICE, units, priceOf(visit, productCode, text)))
            .forOrder(request.getId(), null));
    }

    /** The bags that went to the patient; the units requested only where no bag was ever recorded on the request. */
    private int unitsGiven(TransfusionRequest request) {
        List<BloodUnit> bags = bloodUnitRepository.findByRequest_IdOrderByUnitNumberAsc(request.getId());
        if (bags.isEmpty()) {
            return request.getUnitsRequested() != null ? request.getUnitsRequested() : 1;
        }
        return (int) bags.stream()
            .filter(bag -> GIVEN.contains(bag.getStatus())
                || administrationRepository.findByBloodUnit_Id(bag.getId()).isPresent())
            .count();
    }

    /** The message key of the product's name. */
    private static String productCodeOf(TransfusionRequest request) {
        return "transfusion.productType." + request.getProductType().name();
    }

    /** The hospital's service named as the product, else as the whole line, in the stored (French) words. */
    private static Optional<Treatment> priceOf(Visit visit, String productCode, BillingText line) {
        String productWords = BillingText.of(productCode).french();
        String lineWords = line.french();
        return visit.prices().sameName(productWords).or(() -> visit.prices().sameName(lineWords));
    }
}
