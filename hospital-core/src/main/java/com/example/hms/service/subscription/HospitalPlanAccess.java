package com.example.hms.service.subscription;

import com.example.hms.exception.ClientSafeAccessDeniedException;
import com.example.hms.security.tenant.ActingScope;
import com.example.hms.security.tenant.ActingScopeResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class HospitalPlanAccess {
    private final JdbcTemplate jdbc;

    // D1476. Shared admission, delivery and transfusion surfaces must remain reachable in emergencies.
    public static final Set<String> VITAL = Set.of("emergency", "admissions", "blood-bank", "maternity");

    public record Summary(String name, Set<String> modules, List<String> retained,
                          int used, int allowed, Instant endsAt) {
        public boolean permits(String module) {
            return name == null || VITAL.contains(module) || modules.contains(module) || retained.contains(module);
        }
    }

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
            Set<String> modules = Arrays.stream(rs.getString("feature_keys").split(","))
                .map(String::trim).filter(PlanModuleCatalogue.KEYS::contains).collect(Collectors.toSet());
            List<String> retained = jdbc.queryForList("""
                select module_key from platform.hospital_module_usage where hospital_id = ? order by module_key
                """, String.class, hospitalId).stream().filter(key -> !modules.contains(key)).toList();
            Integer used = jdbc.queryForObject("""
                select count(distinct st.user_id) from hospital.staff st
                join hospital.hospitals h on h.id = st.hospital_id
                join "security".users u on u.id = st.user_id
                where h.organization_id = ? and st.active and u.is_active and not u.is_deleted
                """, Integer.class, rs.getObject("organization_id"));
            var end = rs.getTimestamp("ends_at");
            return new Summary(rs.getString("name"), modules, retained, used == null ? 0 : used,
                rs.getInt("seat_limit"), end == null ? null : end.toInstant());
        }, hospitalId);
    }

    private static Summary unrestricted() {
        return new Summary(null, Set.copyOf(PlanModuleCatalogue.KEYS), List.of(), 0, 0, null);
    }

    public Summary require(UUID hospitalId, String module) {
        Summary current = summary(hospitalId);
        if (!current.permits(module)) {
            throw new ClientSafeAccessDeniedException("subscription.module.excluded");
        }
        return current;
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

    public void recordVitalUse(UUID hospitalId, String module) {
        Summary current = summary(hospitalId);
        remember(hospitalId, module, current.modules().contains(module) ? null : current.name());
    }

}
