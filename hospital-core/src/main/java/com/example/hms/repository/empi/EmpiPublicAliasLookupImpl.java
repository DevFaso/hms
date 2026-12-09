package com.example.hms.repository.empi;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.empi.EmpiIdentityAlias;
import com.example.hms.model.empi.EmpiMasterIdentity;
import com.example.hms.security.BlindIndex;
import com.example.hms.security.index.EmpiAliasIndex;
import jakarta.persistence.EntityManager;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.IncorrectResultSizeDataAccessException;
import org.springframework.transaction.annotation.Transactional;

/** Exact plaintext lookup before provisioning; retained-key lookup and paged legacy reads afterward. */
@Transactional(readOnly = true)
public class EmpiPublicAliasLookupImpl implements EmpiPublicAliasLookup {
    private static final int PAGE = 200;
    private static final String SELECT = "SELECT a FROM EmpiIdentityAlias a JOIN FETCH a.masterIdentity"
        + " WHERE a.aliasType = :type AND a.nationalUniqueIdPatientId IS NULL";
    private static final String PLAIN = " AND LOWER(a.aliasValue) = :value";
    private static final String INDEXED = " AND a.aliasValueBidx IN :entries";
    private static final String LEGACY = " AND a.aliasValueBidx IS NULL";
    private final EntityManager entities;
    public EmpiPublicAliasLookupImpl(EntityManager entities) { this.entities = entities; }

    @Override public boolean existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType type, String value) {
        return !matches(type, value, false, 1).isEmpty();
    }
    @Override public Optional<EmpiIdentityAlias> findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType type, String value) {
        var rows = matches(type, value, false, 2);
        if (rows.size() > 1) throw new IncorrectResultSizeDataAccessException(1);
        return rows.stream().findFirst();
    }
    @Override public Optional<EmpiMasterIdentity> findByAliasesAliasTypeAndAliasesAliasValue(EmpiAliasType type, String value) {
        var rows = matches(type, value, true, 2);
        if (rows.size() > 1) throw new IncorrectResultSizeDataAccessException(1);
        return rows.stream().findFirst().map(EmpiIdentityAlias::getMasterIdentity);
    }
    private List<EmpiIdentityAlias> matches(EmpiAliasType type, String value, boolean identities, int limit) {
        if (type == null || value == null) return List.of();
        Map<UUID, EmpiIdentityAlias> found = new LinkedHashMap<>();
        if (!BlindIndex.isConfigured()) {
            read(PLAIN, type, value, found, identities, limit);
        } else {
            read(INDEXED, type, value, found, identities, limit);
            if (found.size() < limit) read(PLAIN, type, value, found, identities, limit);
            if (found.size() < limit) readLegacy(type, value, found, identities, limit);
        }
        return List.copyOf(found.values());
    }
    private void read(String predicate, EmpiAliasType type, String value, Map<UUID, EmpiIdentityAlias> found,
                      boolean identities, int limit) {
        UUID after = null;
        int batch = identities ? PAGE : limit;
        while (found.size() < limit) {
            var query = entities.createQuery(SELECT + predicate + (after == null ? "" : " AND a.id > :after")
                + " ORDER BY a.id", EmpiIdentityAlias.class).setParameter("type", type).setMaxResults(batch);
            if (predicate.equals(PLAIN)) query.setParameter("value", value.trim().toLowerCase(Locale.ROOT));
            if (predicate.equals(INDEXED)) query.setParameter("entries", EmpiAliasIndex.candidates(type, value));
            if (after != null) query.setParameter("after", after);
            var rows = query.getResultList();
            for (var row : rows) {
                if (EmpiAliasIndex.same(row.getAliasValue(), value)) {
                    found.putIfAbsent(identities ? row.getMasterIdentity().getId() : row.getId(), row);
                    if (found.size() == limit) return;
                }
            }
            if (rows.size() < batch) return;
            after = rows.getLast().getId();
        }
    }
    private void readLegacy(EmpiAliasType type, String value, Map<UUID, EmpiIdentityAlias> found,
                            boolean identities, int limit) {
        UUID after = null;
        while (found.size() < limit) {
            // Scalars keep a long legacy pass out of the caller's persistence context.
            var query = entities.createQuery("SELECT a.id, a.masterIdentity.id, a.aliasValue FROM EmpiIdentityAlias a"
                + " WHERE a.aliasType = :type AND a.nationalUniqueIdPatientId IS NULL" + LEGACY
                + (after == null ? "" : " AND a.id > :after") + " ORDER BY a.id", Object[].class)
                .setParameter("type", type).setMaxResults(PAGE);
            if (after != null) query.setParameter("after", after);
            var rows = query.getResultList();
            for (Object[] row : rows) {
                UUID key = (UUID) row[identities ? 1 : 0];
                if (found.containsKey(key) || !EmpiAliasIndex.same((String) row[2], value)) continue;
                var matches = entities.createQuery(SELECT + " AND a.id = :id", EmpiIdentityAlias.class)
                    .setParameter("type", type).setParameter("id", row[0]).setMaxResults(1).getResultList();
                for (var match : matches) {
                    if (EmpiAliasIndex.same(match.getAliasValue(), value)) {
                        found.putIfAbsent(identities ? match.getMasterIdentity().getId() : match.getId(), match);
                    }
                }
                if (found.size() == limit) return;
            }
            if (rows.size() < PAGE) return;
            after = (UUID) rows.getLast()[0];
        }
    }

}
