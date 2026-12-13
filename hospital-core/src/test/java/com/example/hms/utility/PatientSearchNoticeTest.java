package com.example.hms.utility;

import com.example.hms.model.Patient;
import com.example.hms.repository.PatientSearchPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("What a patient search tells the screen about itself")
class PatientSearchNoticeTest {

    private static PatientSearchPage indexed(boolean refine) {
        return new PatientSearchPage(List.of(), PageRequest.of(0, 20), 0, refine);
    }

    private static void inARequest() {
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest()));
    }

    @AfterEach
    void clear() {
        RequestContextHolder.resetRequestAttributes();
    }

    @Test
    @DisplayName("a search that compared the columns says nothing")
    void aColumnSearchSaysNothing() {
        inARequest();
        PatientSearchNotice.record(new PageImpl<Patient>(List.of()));
        assertThat(PatientSearchNotice.headers().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("a search read through the index says so")
    void anIndexedSearchSaysSo() {
        inARequest();
        PatientSearchNotice.record(indexed(false));
        assertThat(PatientSearchNotice.headers().get(PatientSearchNotice.HEADER))
            .containsExactly(PatientSearchNotice.WORD_START);
    }

    @Test
    @DisplayName("a search that matched more than it read asks to be refined, and a later page does not take that back")
    void aCappedSearchAsksToBeRefined() {
        inARequest();
        PatientSearchNotice.record(indexed(true));
        PatientSearchNotice.record(indexed(false));
        PatientSearchNotice.record(new PageImpl<Patient>(List.of()));
        assertThat(PatientSearchNotice.headers().get(PatientSearchNotice.HEADER))
            .containsExactly(PatientSearchNotice.WORD_START_REFINE);
    }

    @Test
    @DisplayName("outside a request nothing is recorded and nothing fails")
    void outsideARequest() {
        PatientSearchNotice.record(indexed(true));
        assertThat(PatientSearchNotice.headers().isEmpty()).isTrue();
    }

    @Test
    @DisplayName("the term of a contains pattern is what was typed, wildcards and escapes undone")
    void theTermOfAPattern() {
        assertThat(PatientMatchKeys.containsPatternTerm(PatientMatchKeys.nameContainsPattern("Kaboré"))).isEqualTo("kabore");
        assertThat(PatientMatchKeys.containsPatternTerm(PatientMatchKeys.nameContainsPattern("100%_sûr\\x")))
            .isEqualTo("100%_sur\\x");
        assertThat(PatientMatchKeys.containsPatternTerm(PatientMatchKeys.phoneContainsPattern("+226 70 00 10 02")))
            .isEqualTo("70001002");
        assertThat(PatientMatchKeys.containsPatternTerm("%awa.kabore@exemple.test%")).isEqualTo("awa.kabore@exemple.test");
        assertThat(PatientMatchKeys.containsPatternTerm("%")).isEqualTo("%");
        assertThat(PatientMatchKeys.containsPatternTerm("%%")).isEmpty();
        assertThat(PatientMatchKeys.containsPatternTerm(null)).isNull();
    }
}
