package com.example.hms.service.impl;

import com.example.hms.model.platform.OrganizationSubscription;
import com.example.hms.model.platform.SubscriptionPlan;
import com.example.hms.repository.OrganizationSubscriptionRepository;
import com.example.hms.service.SubscriptionFeatureGateService;
import com.example.hms.service.subscription.PlanModuleCatalogue;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class SubscriptionFeatureGateServiceImpl implements SubscriptionFeatureGateService {

    private static final ObjectMapper FEATURE_KEYS_MAPPER = new ObjectMapper();
    private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {};
    private static final Set<String> MODULE_KEYS = PlanModuleCatalogue.KEYS.stream()
        .map(key -> key.toLowerCase(java.util.Locale.ROOT))
        .collect(Collectors.toUnmodifiableSet());

    private final OrganizationSubscriptionRepository subscriptionRepository;

    @Override
    public boolean isFeatureAllowedForOrg(UUID organizationId, String featureKey) {
        if (organizationId == null || featureKey == null || featureKey.isBlank()) {
            // No tenant context (system caller / super admin) → ungated.
            // Blank key passes through so callers don't have to short-circuit.
            return true;
        }
        Optional<Set<String>> allowed = loadAllowedKeysForOrg(organizationId);
        if (allowed.isEmpty()) {
            // No active subscription, or active plan has empty featureKeys —
            // both treated as "no plan-tier gating yet". See interface
            // docstring for rationale.
            return true;
        }
        return allowed.get().contains(normalize(featureKey));
    }

    @Override
    public Set<String> filterAllowedKeys(UUID organizationId, Set<String> keys) {
        if (keys == null || keys.isEmpty()) {
            return keys == null ? Set.of() : keys;
        }
        if (organizationId == null) {
            return keys;
        }
        Optional<Set<String>> allowed = loadAllowedKeysForOrg(organizationId);
        if (allowed.isEmpty()) {
            return keys;
        }
        Set<String> allowedSet = allowed.get();
        // Preserve input ordering — callers (FeatureFlagServiceImpl) merge
        // the result back into a LinkedHashMap and a stable order keeps
        // the response deterministic for cache-busting.
        return keys.stream()
            .filter(key -> key != null && allowedSet.contains(normalize(key)))
            .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Sonar S1168 — returning {@code null} from a method whose return type is a
     * collection is a smell because callers commonly forget the null-check.
     * Here {@code null} did not mean "empty allow-list" (which would gate
     * everything OUT); it meant "no plan-tier gating yet — pass through". An
     * empty {@code Set} would silently invert that semantic. The safe fix is
     * {@link Optional}: {@code empty()} = ungated/passthrough, {@code present}
     * = the explicit allow-list to enforce.
     *
     * @return an empty Optional when the org has no active subscription or the
     *     active plan exposes no feature keys (treat as ungated); a present
     *     Optional wrapping an immutable lower-cased set otherwise.
     */
    private Optional<Set<String>> loadAllowedKeysForOrg(UUID organizationId) {
        Optional<OrganizationSubscription> active = subscriptionRepository
            .findByOrganizationIdAndStatus(organizationId, OrganizationSubscription.Status.ACTIVE);
        if (active.isEmpty()) {
            return Optional.empty();
        }
        SubscriptionPlan plan = active.get().getPlan();
        if (plan == null) {
            log.warn("[FEATURE-GATE] Active subscription for org {} has no plan attached", organizationId);
            return Optional.empty();
        }
        // MVP-6c: prefer the jsonb mirror when populated. Fall back to the
        // legacy comma-separated TEXT column so older plan rows that were
        // written before the V85 backfill (or rows partial-rolled-back to
        // the prior schema) keep working.
        Set<String> fromJsonb = parseJsonbKeys(plan.getFeatureKeysJson());
        if (!fromJsonb.isEmpty()) {
            return flagKeysOnly(fromJsonb);
        }
        String featureKeys = plan.getFeatureKeys();
        if (featureKeys == null || featureKeys.isBlank()) {
            return Optional.empty();
        }
        return flagKeysOnly(Arrays.stream(featureKeys.split(","))
            .map(this::normalize)
            .filter(s -> !s.isEmpty())
            .collect(Collectors.toUnmodifiableSet()));
    }

    /**
     * QA D4700 (r82): a plan may also name the modules it sells
     * ({@link PlanModuleCatalogue}). Those are not flags, so they never enter the
     * allow-list: a plan that names only modules gates no flag at all, and a
     * mixed plan gates only by the flags it names.
     */
    private static Optional<Set<String>> flagKeysOnly(Set<String> planKeys) {
        Set<String> flags = planKeys.stream()
            .filter(key -> !MODULE_KEYS.contains(key))
            .collect(Collectors.toUnmodifiableSet());
        return flags.isEmpty() ? Optional.empty() : Optional.of(flags);
    }

    private Set<String> parseJsonbKeys(String json) {
        if (json == null || json.isBlank()) {
            return Set.of();
        }
        try {
            List<String> raw = FEATURE_KEYS_MAPPER.readValue(json, STRING_LIST);
            if (raw == null || raw.isEmpty()) {
                return Set.of();
            }
            return raw.stream()
                .map(this::normalize)
                .filter(s -> !s.isEmpty())
                .collect(Collectors.toUnmodifiableSet());
        } catch (RuntimeException ex) { // Jackson 3 throws unchecked JacksonException
            // Malformed jsonb cell — degrade to ungated rather than block
            // every flag for the org. Logged so the operator can retag the
            // plan; the legacy TEXT column is still consulted on next call.
            log.warn("[FEATURE-GATE] feature_keys_jsonb parse failed: {}", ex.getMessage());
            return Set.of();
        }
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }
}
