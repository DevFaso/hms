package com.example.hms.repository.empi;

import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.model.empi.EmpiIdentityAlias;
import com.example.hms.model.empi.EmpiMasterIdentity;
import java.util.Optional;

public interface EmpiPublicAliasLookup {
    boolean existsByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType type, String value);
    Optional<EmpiIdentityAlias> findByAliasTypeAndAliasValueIgnoreCase(EmpiAliasType type, String value);
    Optional<EmpiMasterIdentity> findByAliasesAliasTypeAndAliasesAliasValue(EmpiAliasType type, String value);
}
