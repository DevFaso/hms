package com.example.hms.service.pharmacy;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.User;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.payload.dto.pharmacy.StockWitnessCandidateDTO;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * QA R117-D-13: one person could change the stock of a drug alone. A stock count's variance is applied by a
 * second person ({@link StockCountService#confirm}): whoever counted does not confirm their own count while
 * anybody else at the hospital can. The manual adjustment beside it (« Ajustement de stock ») wrote the same
 * change at once, on one person's word: an inventory variance of −1, or eight sachets written off as expired.
 *
 * <p>The rule of the count, for every manual adjustment of a drug that is not controlled (a controlled drug has
 * the stricter witness of {@link ControlledStockWitness}, unchanged):
 * <ul>
 *   <li>a <b>second person</b> confirms the adjustment: somebody other than whoever records it, who holds a
 *       stock role at the hospital that owns the stock (the roles that may confirm a count,
 *       {@link StockCountService#CONFIRMER_ROLE_CODES});</li>
 *   <li>they confirm <b>themselves</b>, with their own password or authenticator code, a few minutes before at
 *       most, and for <b>one adjustment</b> ({@link ControlledWitnessConfirmation#consumeAdjustment}): a name
 *       picked in a list is not a second person, and one confirmation does not cover the next adjustment;</li>
 *   <li>where <b>nobody else</b> at the hospital holds such a role (one pharmacist, no clerk, no store manager,
 *       no administrator), the adjustment is recorded by that one person, as a count is confirmed by whoever
 *       counted there, and its audit row says so.</li>
 * </ul>
 *
 * <p>The hospital is the one that owns the stock, never one named by the request.
 */
@Component
@RequiredArgsConstructor
public class StockAdjustmentSecondPerson {

    static final String FIELD = "witnessedBy";
    public static final String REQUIRED_KEY = "stockTransaction.secondPerson.required";
    public static final String NOT_SELF_KEY = "stockTransaction.secondPerson.notSelf";
    public static final String INVALID_KEY = "stockTransaction.secondPerson.invalid";
    public static final String NOT_CONFIRMED_KEY = "stockTransaction.secondPerson.notConfirmed";

    private final UserRoleHospitalAssignmentRepository assignmentRepository;
    private final ControlledWitnessConfirmation confirmation;

    /** Who confirmed an adjustment: {@code secondPerson} is null where nobody else could. */
    public record Decision(User secondPerson) {

        public boolean recordedAlone() {
            return secondPerson == null;
        }
    }

    /**
     * The second person of a manual adjustment of {@code item}'s stock that {@code performer} records. Call it
     * inside the transaction that writes the adjustment: it spends the confirmation.
     *
     * @throws FieldBusinessException (400, on {@value #FIELD}) when one is needed and none is named, the one
     *         named is the performer or holds no stock role at the hospital, or has not confirmed
     */
    public Decision require(UUID secondPersonId, InventoryItem item, User performer) {
        UUID hospitalId = hospitalOf(item);
        UUID performerId = performer == null ? null : performer.getId();
        Map<UUID, User> others = othersAt(hospitalId, performerId);
        if (others.isEmpty()) {
            // Nobody else to ask: the count's own rule for a one-person site. Any name sent is not recorded.
            return new Decision(null);
        }
        String refusal = whyNotEligible(secondPersonId, performerId, others);
        // One confirmation, one adjustment: it is spent here, in the adjustment's own transaction, so an
        // adjustment refused further on gives it back, and a second adjustment asks the second person again.
        if (refusal == null && !confirmation.consumeAdjustment(secondPersonId, performerId, hospitalId)) {
            refusal = NOT_CONFIRMED_KEY;
        }
        if (refusal != null) {
            throw new FieldBusinessException(FIELD, refusal);
        }
        return new Decision(others.get(secondPersonId));
    }

    /** Why the colleague named cannot be the second person of {@code performerId}; null when they can. */
    private static String whyNotEligible(UUID secondPersonId, UUID performerId, Map<UUID, User> others) {
        if (secondPersonId == null) {
            return REQUIRED_KEY;
        }
        if (performerId == null || secondPersonId.equals(performerId)) {
            return NOT_SELF_KEY;
        }
        return others.containsKey(secondPersonId) ? null : INVALID_KEY;
    }

    /**
     * The second person's own confirmation for the adjustments {@code performer} is about to record at
     * {@code hospitalId}: the same eligibility as {@link #require}, then their password or authenticator code.
     */
    public com.example.hms.model.pharmacy.StockWitnessConfirmation confirm(UUID secondPersonId, String secret,
                                                                           User performer, UUID hospitalId) {
        UUID performerId = performer == null ? null : performer.getId();
        Map<UUID, User> others = othersAt(hospitalId, performerId);
        String refusal = whyNotEligible(secondPersonId, performerId, others);
        if (refusal != null) {
            throw new FieldBusinessException(FIELD, refusal);
        }
        return confirmation.confirmForAdjustment(others.get(secondPersonId), performer, hospitalId, secret);
    }

    /** May this colleague be the second person of {@code performerId} at {@code hospitalId}? Asked at the edge. */
    public boolean mayConfirm(UUID secondPersonId, UUID performerId, UUID hospitalId) {
        return whyNotEligible(secondPersonId, performerId, othersAt(hospitalId, performerId)) == null;
    }

    /** The colleagues {@code performerId} may ask at {@code hospitalId}, by name; empty where there is nobody. */
    public List<StockWitnessCandidateDTO> candidates(UUID hospitalId, UUID performerId) {
        return othersAt(hospitalId, performerId).values().stream()
            .map(user -> new StockWitnessCandidateDTO(user.getId(), displayName(user),
                confirmation.methodFor(user), false))
            .sorted(Comparator.comparing(StockWitnessCandidateDTO::displayName,
                Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)))
            .toList();
    }

    /** The live holders of a stock role at the hospital, the performer aside. */
    private Map<UUID, User> othersAt(UUID hospitalId, UUID performerId) {
        Map<UUID, User> others = new LinkedHashMap<>();
        if (hospitalId == null) {
            return others;
        }
        Set<String> roles = StockCountService.CONFIRMER_ROLE_CODES;
        List<User> holders = assignmentRepository.findLiveUsersAtHospitalWithRoleCodes(hospitalId, roles);
        for (User holder : holders == null ? List.<User>of() : holders) {
            if (holder != null && holder.getId() != null && !holder.getId().equals(performerId)
                    && !ControlledWitnessConfirmation.METHOD_UNAVAILABLE.equals(confirmation.methodFor(holder))) {
                others.putIfAbsent(holder.getId(), holder);
            }
        }
        return others;
    }

    private static UUID hospitalOf(InventoryItem item) {
        return item != null && item.getPharmacy() != null && item.getPharmacy().getHospital() != null
            ? item.getPharmacy().getHospital().getId() : null;
    }

    private static String displayName(User user) {
        String full = (Objects.toString(user.getFirstName(), "").trim() + " "
            + Objects.toString(user.getLastName(), "").trim()).trim();
        return full.isEmpty() ? user.getUsername() : full;
    }
}
