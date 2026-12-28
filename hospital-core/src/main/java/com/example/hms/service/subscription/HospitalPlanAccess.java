package com.example.hms.service.subscription;

import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HospitalPlanAccess {
    private static final String ORGANIZATION_ID = "organization_id";

    private final JdbcTemplate jdbc;

    public record Summary(String name, Set<String> modules, List<String> retained,
                          int used, int allowed, Instant endsAt) {}

    public UUID hospital() {
        ActingScope scope = ActingScopeResolver.currentScope();
        if (scope instanceof ActingScope.Pinned pinned) return pinned.hospitalId();
        if (scope instanceof ActingScope.PatientOwned patient) {
            return jdbc.query("select hospital_id from clinical.patients where user_id = ?",
                rs -> rs.next() ? rs.getObject(1, UUID.class) : null, patient.patientUserId());
        }
        return null;
    }

    public Summary summary(UUID hospitalId) {
        if (hospitalId == null) return unrestricted();
        return jdbc.query("""
            select p.name, p.feature_keys, s.seat_limit, s.ends_at, s.organization_id
            from hospital.hospitals h join platform.organization_subscriptions s
              on s.organization_id = h.organization_id
            join platform.subscription_plans p on p.id = s.plan_id
            where h.id = ? and s.status = 'ACTIVE' and s.started_at <= current_timestamp
              and (s.ends_at is null or s.ends_at > current_timestamp)
            """, rs -> {
            if (!rs.next()) return unrestricted();
            Set<String> modules = planModules(rs.getString("feature_keys"));
            List<String> retained = jdbc.queryForList("""
                select module_key from platform.hospital_module_usage where hospital_id = ? order by module_key
                """, String.class, hospitalId).stream().filter(key -> !modules.contains(key)).toList();
            Integer used = jdbc.queryForObject("""
                select count(distinct st.user_id) from hospital.staff st
                join hospital.hospitals h on h.id = st.hospital_id
                join "security".users u on u.id = st.user_id
                where h.organization_id = ? and st.active and u.is_active and not u.is_deleted
                """, Integer.class, rs.getObject(ORGANIZATION_ID));
            var end = rs.getTimestamp("ends_at");
            return new Summary(rs.getString("name"), modules, retained, used == null ? 0 : used,
                rs.getInt("seat_limit"), end == null ? null : end.toInstant());
        }, hospitalId);
    }

    /** One module a hospital has used although its organisation's plan does not include it. */
    public record ModuleUse(String module, long uses, Instant lastUsedAt) {}

    /** A hospital of a subscribed organisation and what it uses outside the plan. */
    public record HospitalUse(UUID hospitalId, String hospitalName, List<ModuleUse> outOfPlan) {}

    /** What an organisation's current subscription includes, beside what is really used. */
    public record OrganizationUse(UUID organizationId, String organizationName, String organizationCode,
                                  String planName, int used, int allowed, Instant endsAt,
                                  List<HospitalUse> hospitals) {}

    private record Plan(String organizationName, String organizationCode, String planName, Set<String> modules,
                        int allowed, Instant endsAt) {}

    private record Observed(long uses, Instant lastUsedAt) {}

    /**
     * R115-P4b-M1: the platform's view of every current subscription. The same seats and the same
     * out-of-plan modules a hospital administrator is shown ({@link #summary}), for every organisation at
     * once, so no hospital has to be picked to learn of an overage. Counts and module keys only.
     */
    public List<OrganizationUse> organizations() {
        Map<UUID, Plan> plans = new LinkedHashMap<>();
        jdbc.query("""
            select o.id, o.name, o.code, p.name as plan_name, p.feature_keys, s.seat_limit, s.ends_at
            from platform.organization_subscriptions s
            join platform.subscription_plans p on p.id = s.plan_id
            join hospital.organizations o on o.id = s.organization_id
            where s.status = 'ACTIVE' and s.started_at <= current_timestamp
              and (s.ends_at is null or s.ends_at > current_timestamp)
            order by lower(o.name), o.id, s.started_at desc
            """, rs -> {
            var end = rs.getTimestamp("ends_at");
            plans.putIfAbsent(rs.getObject("id", UUID.class), new Plan(rs.getString("name"), rs.getString("code"),
                rs.getString("plan_name"), planModules(rs.getString("feature_keys")), rs.getInt("seat_limit"),
                end == null ? null : end.toInstant()));
        });
        if (plans.isEmpty()) return List.of();

        Map<UUID, Integer> seats = new HashMap<>();
        jdbc.query("""
            select h.organization_id, count(distinct st.user_id) as used from hospital.staff st
            join hospital.hospitals h on h.id = st.hospital_id
            join "security".users u on u.id = st.user_id
            where h.organization_id is not null and st.active and u.is_active and not u.is_deleted
            group by h.organization_id
            """, rs -> {
            seats.put(rs.getObject(ORGANIZATION_ID, UUID.class), rs.getInt("used"));
        });

        Map<String, Observed> observed = new HashMap<>();
        jdbc.query("""
            select u.hospital_id, u.module_key, count(*) as uses, max(u.occurred_at) as last_at
            from platform.out_of_plan_usage u
            join hospital.hospitals h on h.id = u.hospital_id
            join (
                select organization_id, max(started_at) as started_at
                from platform.organization_subscriptions
                where status = 'ACTIVE' and started_at <= current_timestamp
                  and (ends_at is null or ends_at > current_timestamp)
                group by organization_id
            ) current_plan on current_plan.organization_id = h.organization_id
            where u.occurred_at >= current_plan.started_at and u.occurred_at <= current_timestamp
            group by u.hospital_id, u.module_key
            """, rs -> {
            var last = rs.getTimestamp("last_at");
            observed.put(rs.getObject("hospital_id", UUID.class) + "/" + rs.getString("module_key"),
                new Observed(rs.getLong("uses"), last == null ? null : last.toInstant()));
        });

        Map<UUID, Map<UUID, HospitalUse>> hospitals = new HashMap<>();
        jdbc.query("""
            select h.organization_id, h.id, h.name, u.module_key
            from platform.hospital_module_usage u join hospital.hospitals h on h.id = u.hospital_id
            where h.organization_id is not null
            order by lower(h.name), h.id, u.module_key
            """, rs -> {
            UUID organizationId = rs.getObject(ORGANIZATION_ID, UUID.class);
            Plan plan = plans.get(organizationId);
            String module = rs.getString("module_key");
            if (plan == null || plan.modules().contains(module)) return;
            UUID hospitalId = rs.getObject("id", UUID.class);
            String hospitalName = rs.getString("name");
            Observed seen = observed.get(hospitalId + "/" + module);
            hospitals.computeIfAbsent(organizationId, id -> new LinkedHashMap<>())
                .computeIfAbsent(hospitalId, id -> new HospitalUse(hospitalId, hospitalName, new ArrayList<>()))
                .outOfPlan().add(new ModuleUse(module, seen == null ? 0 : seen.uses(),
                    seen == null ? null : seen.lastUsedAt()));
        });

        List<OrganizationUse> rows = new ArrayList<>();
        plans.forEach((organizationId, plan) -> rows.add(new OrganizationUse(organizationId,
            plan.organizationName(), plan.organizationCode(), plan.planName(),
            seats.getOrDefault(organizationId, 0), plan.allowed(), plan.endsAt(),
            List.copyOf(hospitals.getOrDefault(organizationId, Map.of()).values()))));
        return rows;
    }

    private static Set<String> planModules(String featureKeys) {
        return Arrays.stream(featureKeys.split(",")).map(String::trim)
            .filter(PlanModuleCatalogue.KEYS::contains).collect(Collectors.toSet());
    }

    private static Summary unrestricted() {
        return new Summary(null, Set.copyOf(PlanModuleCatalogue.KEYS), List.of(), 0, 0, null);
    }

    public void remember(UUID hospitalId, String module, String outsidePlan) {
        if (outsidePlan != null) {
            jdbc.update("insert into platform.out_of_plan_usage(hospital_id, module_key, plan_name) values (?, ?, ?)",
                hospitalId, module, outsidePlan);
        }
        jdbc.update("""
            insert into platform.hospital_module_usage(hospital_id, module_key)
            values (?, ?) on conflict do nothing
            """, hospitalId, module);
    }

    public void recordUse(UUID hospitalId, String module) {
        Summary current = summary(hospitalId);
        remember(hospitalId, module, current.modules().contains(module) ? null : current.name());
    }

}
