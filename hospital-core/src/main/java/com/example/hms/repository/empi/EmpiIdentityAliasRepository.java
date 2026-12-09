package com.example.hms.repository.empi;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.empi.EmpiIdentityAlias;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface EmpiIdentityAliasRepository extends JpaRepository<EmpiIdentityAlias, UUID> {

    default boolean existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType aliasType, String aliasValue) {
        return matches(aliasType, aliasValue).findAny().isPresent();
    }

    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    default Optional<EmpiIdentityAlias> findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType aliasType, String aliasValue) {
        var found = matches(aliasType, aliasValue).limit(2).toList();
        if (found.size() > 1) throw new org.springframework.dao.IncorrectResultSizeDataAccessException(1);
        return found.stream().findFirst();
    }

    private java.util.stream.Stream<EmpiIdentityAlias> matches(EmpiAliasType aliasType, String aliasValue) {
        if (aliasType == null || aliasValue == null) return java.util.stream.Stream.empty();
        var entries = com.example.hms.security.index.EmpiAliasIndex.candidates(aliasType, aliasValue);
        return publicAliasCandidates(aliasType, entries.isEmpty() ? java.util.List.of("") : entries,
            !com.example.hms.security.BlindIndex.isConfigured()).stream()
            .filter(alias -> com.example.hms.security.index.EmpiAliasIndex.same(alias.getAliasValue(), aliasValue));
    }

    @org.springframework.data.jpa.repository.Query("SELECT a FROM EmpiIdentityAlias a "
        + "WHERE a.aliasType = :aliasType AND a.nationalUniqueIdPatientId IS NULL "
        + "AND (:withoutKey = true OR a.aliasValueBidx IN :entries OR a.aliasValueBidx IS NULL)")
    java.util.List<EmpiIdentityAlias> publicAliasCandidates(
        @org.springframework.data.repository.query.Param("aliasType") EmpiAliasType aliasType,
        @org.springframework.data.repository.query.Param("entries") java.util.Collection<String> entries,
        @org.springframework.data.repository.query.Param("withoutKey") boolean withoutKey);

    /** Internal Patient-authorized IU maintenance; never a public identifier lookup. */
    Optional<EmpiIdentityAlias> findByNationalUniqueIdPatientId(UUID patientId);

    java.util.List<EmpiIdentityAlias> findByMasterIdentity_Id(UUID masterIdentityId);
}
