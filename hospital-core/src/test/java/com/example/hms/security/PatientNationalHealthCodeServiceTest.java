package com.example.hms.security;

import com.example.hms.exception.FieldBusinessException;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.repository.PatientRepository;
import com.example.hms.service.PatientNationalHealthCodeService;
import com.example.hms.service.RequiredAuditEventLogPort;
import com.example.hms.utility.RoleValidator;
import jakarta.persistence.EntityManager;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class PatientNationalHealthCodeServiceTest {
    private static final String CODE = "AB-12345/X";
    private final UUID actorId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();
    private final PatientRepository patients = mock(PatientRepository.class);
    private final RoleValidator roles = mock(RoleValidator.class);
    private final EntityManager em = mock(EntityManager.class);
    private final Session session = mock(Session.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<RequiredAuditEventLogPort> auditProvider = mock(ObjectProvider.class);
    private final RequiredAuditEventLogPort audit = mock(RequiredAuditEventLogPort.class);
    private final PatientNationalHealthCodeService service =
        new PatientNationalHealthCodeService(patients, roles, em, auditProvider);
    private com.example.hms.security.crypto.EncryptionKeyRing priorIndex;

    @BeforeEach
    void setup() {
        priorIndex = BlindIndexKeyHolder.getRing();
        BlindIndexKeyHolder.setRingForTesting(com.example.hms.security.index.IndexTestKeys.single());
        signIn("ROLE_RECEPTIONIST");
        when(em.unwrap(Session.class)).thenReturn(session);
        when(session.doReturningWork(any())).thenReturn(false);
        when(auditProvider.getObject()).thenReturn(audit);
        when(roles.requireActiveHospitalId()).thenReturn(hospitalId);
        when(patients.findUnindexedNationalHealthCodeCandidatesInScope(any(), anyBoolean())).thenReturn(List.of());
    }

    @AfterEach
    void cleanup() {
        BlindIndexKeyHolder.setRingForTesting(priorIndex);
        SecurityContextHolder.clearContext();
    }

    private void signIn(String role) {
        var authorities = List.of(new SimpleGrantedAuthority(role));
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
            new CustomUserDetails(actorId, "staff", "synthetic", true, authorities), null, authorities));
    }

    private Patient holder(String code) {
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        other.setFirstName("Awa");
        other.setLastName("Synthetic");
        other.setDateOfBirth(LocalDate.of(1990, 1, 1));
        other.setNationalHealthCode(code);
        when(patients.isFindableByPatientSearch(other.getId())).thenReturn(true);
        return other;
    }

    private Patient existing() {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        when(patients.isFindableByPatientSearch(patient.getId())).thenReturn(true);
        when(patients.findByIdUnscoped(patient.getId())).thenReturn(Optional.of(patient));
        return patient;
    }

    @Test
    void omissionAndTheSameCodeWrittenAnotherWayChangeNothing() {
        Patient patient = new Patient();
        patient.setNationalHealthCode(CODE);
        assertThat(service.prepare(patient, null, false, null).changed()).isFalse();
        assertThat(service.prepare(patient, " ab-12 345/x ", false, null).changed()).isFalse();
        service.complete(patient, PatientNationalHealthCodeService.Change.unchanged(), hospitalId);
        verifyNoInteractions(audit);
    }

    @Test
    void aFreeTextCodeIsStoredNormalisedAndAuditedWithoutItsValue() {
        Patient patient = existing();
        var change = service.prepare(patient, " ab-12 345/x ", false, null);
        assertThat(change.changed()).isTrue();
        assertThat(change.operation()).isEqualTo("CREATE");
        assertThat(patient.getNationalHealthCode()).isEqualTo(CODE);
        assertThat(change.toString()).doesNotContain(CODE);
        service.complete(patient, change, hospitalId);
        var event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logRequiredEvent(event.capture());
        assertThat(event.getValue().getEventDescription()).isEqualTo("Patient national health code: CREATE");
        assertThat(event.getValue().getEntityType()).isEqualTo("PATIENT");
        assertThat(event.getValue().getUserId()).isEqualTo(actorId);
        assertThat(event.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(event.getValue().toString()).doesNotContain(CODE);
    }

    @Test
    void updateAndClearAreNamedInTheAudit() {
        Patient patient = existing();
        patient.setNationalHealthCode(CODE);
        assertThat(service.prepare(patient, "ZZ-9999", false, null).operation()).isEqualTo("UPDATE");
        assertThat(patient.getNationalHealthCode()).isEqualTo("ZZ-9999");
        assertThat(service.prepare(patient, "", false, null).operation()).isEqualTo("CLEAR");
        assertThat(patient.getNationalHealthCode()).isNull();
    }

    @Test
    void aCodeAnotherRecordHoldsIsSavedOnlyOnAnExplicitDecisionWithAReasonAndNeverLinksTheRecords() {
        Patient other = holder(CODE);
        when(patients.findByNationalHealthCodeBidxInScope(anyString())).thenReturn(List.of(other));
        Patient patient = existing();
        assertThatThrownBy(() -> service.prepare(patient, CODE, false, null))
            .isInstanceOf(FieldBusinessException.class).hasMessageNotContaining(CODE);
        assertThatThrownBy(() -> service.prepare(patient, CODE, true, " ")).isInstanceOf(FieldBusinessException.class);
        assertThatThrownBy(() -> service.prepare(patient, CODE, true, "a".repeat(1001)))
            .isInstanceOf(FieldBusinessException.class);
        assertThat(patient.getNationalHealthCode()).isNull();

        var change = service.prepare(patient, CODE, true, "Twins, both hold " + CODE);
        assertThat(change.changed()).isTrue();
        assertThat(patient.getNationalHealthCode()).isEqualTo(CODE);
        // The other record is untouched: nothing was merged, linked or re-registered.
        assertThat(other.getNationalHealthCode()).isEqualTo(CODE);
        verify(patients, never()).save(any());
        service.complete(patient, change, hospitalId);
        var event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logRequiredEvent(event.capture());
        assertThat(event.getValue().getDetails().toString()).contains("Twins, both hold [redacted]").doesNotContain(CODE);
    }

    @Test
    void theRecordBeingEditedIsNotItsOwnDuplicate() {
        Patient patient = existing();
        patient.setNationalHealthCode("ZZ-9999");
        Patient self = new Patient();
        self.setId(patient.getId());
        self.setNationalHealthCode(CODE);
        when(patients.findByNationalHealthCodeBidxInScope(anyString())).thenReturn(List.of(self));
        assertThat(service.prepare(patient, CODE, false, null).changed()).isTrue();
    }

    @Test
    void theCheckShowsIdentityOnlyOfTheRecordsTheCallerCanFind() {
        Patient shown = holder(CODE);
        shown.setMedicalHistorySummary("clinical narrative");
        Patient notFindable = holder(CODE);
        when(patients.isFindableByPatientSearch(notFindable.getId())).thenReturn(false);
        // An entry collision, or a row whose value moved since it was indexed, is not a match.
        Patient otherCode = holder("ZZ-9999");
        when(patients.findByNationalHealthCodeBidxInScope(anyString()))
            .thenReturn(List.of(shown, notFindable, otherCode));

        var warning = service.check(" ab-12345/x", null);

        assertThat(warning.duplicate()).isTrue();
        assertThat(warning.matches()).singleElement().satisfies(match -> {
            assertThat(match.id()).isEqualTo(shown.getId());
            assertThat(match.lastName()).isEqualTo("Synthetic");
            assertThat(match.dateOfBirth()).isEqualTo(LocalDate.of(1990, 1, 1));
            assertThat(match.toString()).doesNotContain("clinical narrative", CODE);
        });
        assertThat(service.check("", null).duplicate()).isFalse();
    }

    @Test
    void aCodeWithNoLookupEntryIsStillFound() {
        BlindIndexKeyHolder.setRingForTesting(null);
        Patient other = holder(CODE);
        // 450 coded patients, no index key: three queries of values, and one record loaded (the match).
        java.util.List<Object[]> rows = new java.util.ArrayList<>();
        for (int i = 0; i < 449; i++) rows.add(new Object[] {new UUID(1, i + 1L).toString(), "ZZ-" + (10000 + i)});
        rows.add(new Object[] {other.getId().toString(), "ab-12 345/x"});
        rows.sort(java.util.Comparator.comparing(row -> UUID.fromString((String) row[0])));
        when(patients.findUnindexedNationalHealthCodeCandidatesInScope(any(), anyBoolean())).thenAnswer(call -> {
            UUID after = call.getArgument(0);
            boolean first = call.getArgument(1);
            return rows.stream().filter(row -> first || UUID.fromString((String) row[0]).compareTo(after) > 0)
                .limit(200).toList();
        });
        when(patients.findNationalIdPatientInScope(other.getId())).thenReturn(List.of(other));
        assertThat(service.check(CODE, null).matches()).hasSize(1);
        verify(patients, never()).findByNationalHealthCodeBidxInScope(anyString());
        verify(patients, org.mockito.Mockito.times(3)).findUnindexedNationalHealthCodeCandidatesInScope(any(), anyBoolean());
        verify(patients, org.mockito.Mockito.times(1)).findNationalIdPatientInScope(any());
    }

    @Test
    void theSearchAnswersOnlyThePatientSearchRolesAndOnlyATermThatCanBeACode() {
        Patient other = holder(CODE);
        when(patients.findByNationalHealthCodeBidxInScope(anyString())).thenReturn(List.of(other));
        assertThat(service.matchesForSearch("ab-12345/x")).containsExactly(other);
        assertThat(service.search("ab-12345/x")).singleElement().satisfies(match -> {
            assertThat(match.getId()).isEqualTo(other.getId());
            assertThat(match.getNationalHealthCodeMasked()).isEqualTo("•••• 45/X");
            assertThat(match.getMedicalHistorySummary()).isNull();
        });
        assertThat(service.matchesForSearch("ab")).isEmpty();
        assertThat(service.matchesForSearch(null)).isEmpty();
        signIn("ROLE_PATIENT");
        assertThat(service.matchesForSearch("ab-12345/x")).isEmpty();
        assertThat(service.search("ab-12345/x")).isEmpty();
        SecurityContextHolder.clearContext();
        assertThat(service.matchesForSearch("ab-12345/x")).isEmpty();
    }

    @Test
    void writingAndRevealingNeedAnIdentityEditorAndARecordInScope() {
        Patient outOfScope = new Patient();
        outOfScope.setId(UUID.randomUUID());
        assertThatThrownBy(() -> service.prepare(outOfScope, CODE, false, null))
            .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.reveal(outOfScope.getId())).isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> service.check(CODE, outOfScope.getId())).isInstanceOf(ResourceNotFoundException.class);
        verify(patients, never()).findByIdUnscoped(outOfScope.getId());
        // A role of the patient search that does not edit identity neither writes nor reads the whole code.
        signIn("ROLE_PHARMACIST");
        assertThatThrownBy(() -> service.prepare(new Patient(), CODE, false, null)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.reveal(UUID.randomUUID())).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> service.check(CODE, null)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(audit);
    }

    @Test
    void theWholeCodeIsReadOnlyWithAnAccessAudit() {
        Patient patient = existing();
        patient.setNationalHealthCode(CODE);
        assertThat(service.reveal(patient.getId())).isEqualTo(CODE);
        var event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logRequiredEvent(event.capture());
        assertThat(event.getValue().getEventType()).isEqualTo(com.example.hms.enums.AuditEventType.PATIENT_ACCESS);
        assertThat(event.getValue().getEventDescription()).isEqualTo("Patient national health code: SHOW_FULL");
        assertThat(event.getValue().toString()).doesNotContain(CODE);
    }

    @Test
    void anInvalidCodeNeverBecomesAnExceptionArgument() {
        assertThatThrownBy(() -> service.prepare(new Patient(), "x1", false, null))
            .isInstanceOf(FieldBusinessException.class).hasMessageNotContaining("x1");
    }
}
