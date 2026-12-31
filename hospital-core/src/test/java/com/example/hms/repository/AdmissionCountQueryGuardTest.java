package com.example.hms.repository;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

import java.time.LocalDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r127 B-02 guard: « Admis aujourd'hui » counted a cancelled admission. The count of admissions in a period
 * leaves out the cancelled stays, which never happened, wherever it is read (the hospital administrator's
 * dashboard, the organisation's).
 */
class AdmissionCountQueryGuardTest {

    @Test
    @DisplayName("the admissions-in-a-period count leaves out cancelled stays")
    void theCountLeavesOutStaysThatNeverHappened() throws NoSuchMethodException {
        String jpql = AdmissionRepository.class
            .getMethod("countAdmissionsByHospitalAndDateRange", UUID.class, LocalDateTime.class, LocalDateTime.class)
            .getAnnotation(Query.class).value();

        assertThat(jpql).contains("a.status <> 'CANCELLED'");
    }
}
