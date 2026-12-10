package com.example.hms.security.index;

import com.example.hms.model.empi.EmpiIdentityAlias;
import com.example.hms.enums.empi.EmpiAliasType;
import com.example.hms.security.BlindIndex;
import java.util.List;
import java.util.Objects;

/** Public alias entries are scoped by type; private patient IU aliases have no public entry. */
public final class EmpiAliasIndex {
    private EmpiAliasIndex() { }

    public static String entry(EmpiAliasType type, String value) {
        return type == null ? null : BlindIndex.of(BlindIndex.Label.EMPI_ALIAS, type.name(), value);
    }

    public static List<String> candidates(EmpiAliasType type, String value) {
        return type == null || !BlindIndex.isConfigured() ? List.of()
            : BlindIndex.candidates(BlindIndex.Label.EMPI_ALIAS, type.name(), value);
    }

    public static boolean same(String stored, String typed) {
        return stored != null && typed != null && Objects.equals(
            BlindIndex.normalise(BlindIndex.Label.EMPI_ALIAS, stored),
            BlindIndex.normalise(BlindIndex.Label.EMPI_ALIAS, typed));
    }

    public static void stamp(EmpiIdentityAlias alias) {
        alias.setAliasValueBidx(BlindIndex.isConfigured() && !alias.isNationalUniqueIdAlias()
            ? entry(alias.getAliasType(), alias.getAliasValue()) : null);
    }
}
