package com.example.hms.integration;

import com.example.hms.enums.AdmissionType;
import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.JobTitle;
import com.example.hms.model.AdmissionOrderSet;
import com.example.hms.payload.dto.orderset.ApplyOrderSetRequestDTO;
import com.example.hms.repository.AdmissionOrderSetRepository;
import com.example.hms.repository.AdmissionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.service.AdmissionOrderSetService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class AdmissionInstructionsPostgresIT extends CrossHospitalPostgresSupport {
    @Autowired private StaffRepository staff;
    @Autowired private AdmissionRepository admissions;
    @Autowired private AdmissionOrderSetRepository sets;
    @Autowired private AdmissionOrderSetService service;
    @Autowired private PlatformTransactionManager transactions;

    private UUID instruction(String diet) {
        var set = new AdmissionOrderSet();
        set.setName("Diet " + diet);
        set.setHospital(hospitalA);
        set.setAdmissionType(AdmissionType.EMERGENCY);
        set.setOrderItems(List.of(Map.of("orderType", "DIET", "dietType", diet)));
        return sets.save(set).getId();
    }

    private void apply(UUID stay, UUID set, UUID actor) {
        var context = SecurityContextHolder.getContext();
        var previous = context.getAuthentication();
        var previousHospital = HospitalContextHolder.getContext();
        HospitalContextHolder.setContext(HospitalContext.builder()
            .principalUserId(atA.get(StaffRole.DOCTOR).user().getId())
            .activeHospitalId(hospitalA.getId()).permittedHospitalIds(java.util.Set.of(hospitalA.getId())).build());
        try {
            context.setAuthentication(new UsernamePasswordAuthenticationToken(
                atA.get(StaffRole.DOCTOR).user(), null, List.of()));
            service.applyToAdmission(stay, set, new ApplyOrderSetRequestDTO(null, actor, false), Locale.ENGLISH);
        } finally {
            context.setAuthentication(previous);
            HospitalContextHolder.clear();
            previousHospital.ifPresent(HospitalContextHolder::setContext);
        }
    }

    @Test
    void concurrentApplicationsRetainBothInstructions() throws Exception {
        var doctor = atA.get(StaffRole.DOCTOR);
        var assignment = assignments.findFirstByUser_IdAndHospital_IdAndActiveTrue(
            doctor.user().getId(), hospitalA.getId()).orElseThrow();
        UUID actor = staff.save(com.example.hms.model.Staff.builder()
            .user(doctor.user()).hospital(hospitalA).assignment(assignment)
            .jobTitle(JobTitle.DOCTOR).employmentType(EmploymentType.FULL_TIME).active(true).build()).getId();
        UUID stay = UUID.randomUUID();
        jdbc.update("""
            INSERT INTO public.admissions (id, patient_id, hospital_id, admitting_provider_id, admission_date_time,
                chief_complaint, acuity_level, admission_type, status, created_at, updated_at)
            VALUES (?, ?, ?, ?, now(), 'Test', 'LEVEL_3_MAJOR', 'EMERGENCY', 'ACTIVE', now(), now())
            """, stay, patient.getId(), hospitalA.getId(), actor);
        UUID first = instruction("A");
        UUID second = instruction("B");
        var read = new CountDownLatch(1);
        var tx = new TransactionTemplate(transactions);
        var pool = Executors.newSingleThreadExecutor();
        try {
            var pending = tx.execute(status -> {
                apply(stay, first, actor);
                var writer = pool.submit(() -> tx.executeWithoutResult(other -> {
                    // This transaction already holds the pre-commit copy when it asks for the lock.
                    var stale = admissions.findById(stay).orElseThrow();
                    assertThat(stale.getCustomOrders()).isNullOrEmpty();
                    read.countDown();
                    apply(stay, second, actor);
                }));
                try {
                    assertThat(read.await(20, TimeUnit.SECONDS)).isTrue();
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return writer;
            });
            java.util.Objects.requireNonNull(pending).get(30, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        var orders = admissions.findById(stay).orElseThrow().getCustomOrders();
        assertThat(orders).extracting(row -> row.get("sourceOrderSetId"))
            .containsExactly(first.toString(), second.toString());
    }
}
