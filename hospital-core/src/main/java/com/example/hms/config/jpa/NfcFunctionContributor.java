package com.example.hms.config.jpa;

import org.hibernate.boot.model.FunctionContributions;
import org.hibernate.boot.model.FunctionContributor;
import org.hibernate.dialect.PostgreSQLDialect;
import org.hibernate.type.StandardBasicTypes;

/**
 * Review of #1675: {@code nfc(text)} in JPQL, the text in Unicode composed form (NFC), so a name stored
 * decomposed ("e" then U+0301) compares as the typed side does, which {@code PatientMatchKeys} reads in NFC
 * before folding. On PostgreSQL it is {@code normalize(text, NFC)} (immutable, so an index can be built on
 * it: V684); another database (H2 in the tests) leaves the text as it is.
 */
public class NfcFunctionContributor implements FunctionContributor {

    /** The JPQL name. */
    public static final String NFC = "nfc";

    @Override
    public void contributeFunctions(FunctionContributions contributions) {
        String pattern = contributions.getDialect() instanceof PostgreSQLDialect ? "normalize(?1, NFC)" : "(?1)";
        contributions.getFunctionRegistry().registerPattern(NFC, pattern,
            contributions.getTypeConfiguration().getBasicTypeRegistry().resolve(StandardBasicTypes.STRING));
    }
}
