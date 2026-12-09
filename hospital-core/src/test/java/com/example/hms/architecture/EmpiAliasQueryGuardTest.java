package com.example.hms.architecture;

import com.example.hms.repository.empi.EmpiIdentityAliasRepository;
import com.example.hms.repository.empi.EmpiMasterIdentityRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import java.util.regex.Pattern;
import static org.assertj.core.api.Assertions.assertThat;

/** Comparing encrypted alias ciphertext must never become a repository lookup again. */
class EmpiAliasQueryGuardTest {
    private static final Pattern VALUE_COMPARISON = Pattern.compile(
        "(?i)(?:\\b[a-z]+\\.aliasValue(?!Bidx)\\s*(?:=|LIKE)|LOWER\\s*\\([^)]*aliasValue(?!Bidx)|ORDER BY[^,]*aliasValue(?!Bidx))");
    @Test void allAliasRepositoryQueriesUseTheEntryAndKeepThePrivateNamespaceExcluded() {
        for (Class<?> repository : new Class<?>[] {EmpiIdentityAliasRepository.class, EmpiMasterIdentityRepository.class}) {
            assertThat(com.example.hms.repository.empi.EmpiPublicAliasLookup.class.isAssignableFrom(repository)).isTrue();
            for (var method : repository.getDeclaredMethods()) {
                var query = method.getAnnotation(Query.class);
                if (query != null) assertThat(VALUE_COMPARISON.matcher(query.value()).find()).as(method.toString()).isFalse();
                if (method.getName().contains("publicAlias")) {
                    assertThat(query).isNotNull();
                    assertThat(query.value()).contains("aliasValueBidx", "nationalUniqueIdPatientId IS NULL");
                }
            }
        }
        assertThat(VALUE_COMPARISON.matcher("a.aliasValue = :value").find()).isTrue();
        assertThat(VALUE_COMPARISON.matcher("LOWER(a.aliasValue) = :value").find()).isTrue();
        assertThat(VALUE_COMPARISON.matcher("a.aliasValueBidx IN :entries").find()).isFalse();
    }
}
