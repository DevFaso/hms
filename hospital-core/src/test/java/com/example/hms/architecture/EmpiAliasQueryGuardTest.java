package com.example.hms.architecture;

import com.example.hms.repository.empi.EmpiIdentityAliasRepository;
import com.example.hms.repository.empi.EmpiMasterIdentityRepository;
import com.example.hms.repository.empi.EmpiPublicAliasLookupImpl;
import com.example.hms.security.index.EmpiIdentifierIndexWriter;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.assertThat;

/** Comparing encrypted alias ciphertext must never become a repository lookup again. */
class EmpiAliasQueryGuardTest {
    private static final Pattern VALUE_COMPARISON = Pattern.compile(
        "(?i)(?:\\b[a-z]+\\.aliasValue(?!Bidx)\\s*(?:=|LIKE)|LOWER\\s*\\([^)]*aliasValue(?!Bidx)|ORDER BY[^,]*aliasValue(?!Bidx))");
    private static final Pattern PUBLIC_ONLY = Pattern.compile(
        "(?:nationalUniqueIdPatientId|national_unique_id_patient_id) IS NULL");

    @Test void allAliasRepositoryQueriesUseTheEntryAndKeepThePrivateNamespaceExcluded() {
        for (Class<?> repository : new Class<?>[] {EmpiIdentityAliasRepository.class, EmpiMasterIdentityRepository.class}) {
            assertThat(com.example.hms.repository.empi.EmpiPublicAliasLookup.class.isAssignableFrom(repository)).isTrue();
            for (var method : repository.getDeclaredMethods()) {
                var query = method.getAnnotation(Query.class);
                if (query != null) assertThat(VALUE_COMPARISON.matcher(query.value()).find()).as(method.toString()).isFalse();
            }
        }
        assertThat(VALUE_COMPARISON.matcher("a.aliasValue = :value").find()).isTrue();
        assertThat(VALUE_COMPARISON.matcher("LOWER(a.aliasValue) = :value").find()).isTrue();
        assertThat(VALUE_COMPARISON.matcher("a.aliasValueBidx IN :entries").find()).isFalse();
    }

    /** The queries the public lookup and the conflict check really run are string constants: read those. */
    @Test void everyPublicAliasSelectLeavesThePrivateNamespaceOut() throws IllegalAccessException {
        List<String> selects = new ArrayList<>();
        for (Field constant : EmpiPublicAliasLookupImpl.class.getDeclaredFields()) {
            String sql = text(constant);
            if (sql != null && sql.startsWith("SELECT")) selects.add(sql);
        }
        assertThat(selects).as("lookup selects").hasSizeGreaterThanOrEqualTo(7);
        int conflictChecks = 0;
        for (Field constant : EmpiIdentifierIndexWriter.class.getDeclaredFields()) {
            String sql = text(constant);
            if (sql != null && constant.getName().startsWith("HELD_")) { selects.add(sql); conflictChecks++; }
        }
        assertThat(conflictChecks).as("conflict-check selects").isGreaterThanOrEqualTo(4);
        for (String sql : selects) assertThat(PUBLIC_ONLY.matcher(sql).find()).as(sql).isTrue();
        assertThat(PUBLIC_ONLY.matcher("WHERE a.aliasType = :type").find()).isFalse();
    }

    private static String text(Field constant) throws IllegalAccessException {
        if (!Modifier.isStatic(constant.getModifiers()) || constant.getType() != String.class) return null;
        constant.setAccessible(true);
        return (String) constant.get(null);
    }
}
