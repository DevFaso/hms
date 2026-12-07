package com.example.hms.service.disclosure;

import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.enums.DisclosureCategory;
import com.example.hms.enums.ProxyRelationship;
import com.example.hms.model.AuditEventLog;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.portal.AccessLogEntryDTO;
import com.example.hms.enums.ProxyStatus;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.service.AuditEventLogService;
import com.example.hms.service.recordaccess.ProxyReadAudit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import tools.jackson.databind.ObjectMapper;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/**
 * QA D3451 (proxy-read part, r70 → r77): a parent read her daughter's medications, records and imaging, and the
 * daughter's « Qui a consulté mon dossier » listed only the doctor. A read through family access wrote no
 * audit row; these pin the row it writes now and what the patient is told of it.
 */
@DisplayName("QA D3451: a read through family access is on the patient's access list")
class FamilyAccessDisclosureTest {

    private final AuditEventLogService audit = mock(AuditEventLogService.class);
    private final ProxyReadAudit proxyReadAudit = new ProxyReadAudit(audit);
    private final UUID patientId = UUID.randomUUID();
    private final UUID parentUserId = UUID.randomUUID();

    private AuditEventRequestDTO recorded() {
        ArgumentCaptor<AuditEventRequestDTO> event = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(audit).logEvent(event.capture());
        return event.getValue();
    }

    @Test
    @DisplayName("the row is keyed to the patient read, names the reader and the part, and holds no content")
    void theRowOfARead() {
        UUID grantId = UUID.randomUUID();

        proxyReadAudit.record(grantId, ProxyRelationship.PARENT, patientId, parentUserId, "VIEW_MEDICATIONS");

        AuditEventRequestDTO event = recorded();
        assertThat(event.getEventType()).isEqualTo(AuditEventType.PATIENT_ACCESS);
        assertThat(event.getEntityType()).isEqualTo(ProxyReadAudit.ENTITY_TYPE);
        assertThat(event.getPatientId()).isEqualTo(patientId);
        assertThat(event.getUserId()).isEqualTo(parentUserId);
        assertThat(event.getStatus()).isEqualTo(AuditStatus.SUCCESS);
        assertThat(event.getResourceId()).isEqualTo(grantId.toString());
        assertThat(event.getDetails()).asInstanceOf(org.assertj.core.api.InstanceOfAssertFactories.MAP)
            .containsExactlyInAnyOrderEntriesOf(Map.of(
                ProxyReadAudit.DETAIL_GRANT, grantId.toString(),
                ProxyReadAudit.DETAIL_SECTION, "MEDICATIONS",
                ProxyReadAudit.DETAIL_RELATIONSHIP, "PARENT"));
    }

    @Test
    @DisplayName("nothing is written without a grant, a patient and a reader")
    void nothingWithoutAGrant() {
        proxyReadAudit.record(null, ProxyRelationship.PARENT, patientId, parentUserId, "VIEW_RECORDS");
        proxyReadAudit.record(UUID.randomUUID(), ProxyRelationship.PARENT, null, parentUserId, "VIEW_RECORDS");
        proxyReadAudit.record(UUID.randomUUID(), ProxyRelationship.PARENT, patientId, null, "VIEW_RECORDS");
        verifyNoInteractions(audit);
    }

    @Test
    @DisplayName("the patient reads it as family access: outside the care team, never a treatment access")
    void classifiedAsFamilyAccess() {
        assertThat(DisclosureCategory.classify(AuditEventType.PATIENT_ACCESS, ProxyReadAudit.ENTITY_TYPE))
            .isEqualTo(DisclosureCategory.FAMILY_ACCESS);
        assertThat(DisclosureCategory.FAMILY_ACCESS.isExternalDisclosure()).isTrue();
        // The care team's own reads and the insurer's are untouched.
        assertThat(DisclosureCategory.classify(AuditEventType.PATIENT_ACCESS, "PATIENT"))
            .isEqualTo(DisclosureCategory.TREATMENT_ACCESS);
        assertThat(DisclosureCategory.classify(AuditEventType.PATIENT_ACCESS, "EligibilityCheck"))
            .isEqualTo(DisclosureCategory.INSURANCE);
    }

    @Test
    @DisplayName("the entry says how the reader is related and which part they opened")
    void describedFromTheRowsOwnDetails() {
        AuditEventLog row = new AuditEventLog();
        row.setDetails("{\"grantId\":\"" + UUID.randomUUID() + "\",\"section\":\"LAB_RESULTS\",\"relationship\":\"PARENT\"}");
        AccessLogEntryDTO entry = AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS).build();

        new FamilyAccessDisclosure(new ObjectMapper(), mock(PatientProxyRepository.class)).describe(row, entry);

        assertThat(entry.getRecipientRelationship()).isEqualTo("PARENT");
        assertThat(entry.getAccessedSection()).isEqualTo("LAB_RESULTS");
    }

    @Test
    @DisplayName("QA D6405: the entry names the grant it was read under, read from the row's own details")
    void describedWithItsGrant() {
        UUID grantId = UUID.randomUUID();
        AuditEventLog row = new AuditEventLog();
        row.setDetails("{\"grantId\":\"" + grantId + "\",\"section\":\"LAB_RESULTS\",\"relationship\":\"PARENT\"}");
        AccessLogEntryDTO entry = AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS).build();

        new FamilyAccessDisclosure(new ObjectMapper(), mock(PatientProxyRepository.class)).describe(row, entry);

        assertThat(entry.getGrantId()).isEqualTo(grantId);
    }

    @Test
    @DisplayName("QA D6405: a read under a since-withdrawn desk grant says when it was given, withdrawn and verified")
    void withdrawnGrantStillExplainsTheRead() {
        PatientProxyRepository proxies = mock(PatientProxyRepository.class);
        Patient patient = new Patient();
        patient.setId(patientId);
        PatientProxy grant = PatientProxy.builder().grantorPatient(patient).status(ProxyStatus.REVOKED)
            .relationship(ProxyRelationship.PARENT)
            .relationshipVerifiedAt(LocalDateTime.of(2026, 11, 1, 9, 0))
            .grantedByStaffUserId(UUID.randomUUID())
            .revokedAt(LocalDateTime.of(2026, 12, 1, 9, 0)).build();
        UUID grantId = UUID.randomUUID();
        grant.setId(grantId);
        grant.setCreatedAt(LocalDateTime.of(2026, 11, 1, 9, 0));
        when(proxies.findAllById(any())).thenReturn(List.of(grant));
        AccessLogEntryDTO entry = AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS)
            .grantId(grantId).build();

        new FamilyAccessDisclosure(new ObjectMapper(), proxies).attachGrants(patientId, List.of(entry));

        assertThat(entry.getGrantStatus()).isEqualTo("REVOKED");
        assertThat(entry.getGrantGivenAt()).isEqualTo(LocalDateTime.of(2026, 11, 1, 9, 0));
        assertThat(entry.getGrantEndedAt()).isEqualTo(LocalDateTime.of(2026, 12, 1, 9, 0));
        assertThat(entry.getGrantVerifiedParentOrGuardian()).isTrue();
        assertThat(entry.getGrantGivenAtDesk()).isTrue();
    }

    @Test
    @DisplayName("QA D6405: another patient's grant is never described, and its id leaves the row")
    void anotherPatientsGrantIsNotDescribed() {
        PatientProxyRepository proxies = mock(PatientProxyRepository.class);
        Patient other = new Patient();
        other.setId(UUID.randomUUID());
        PatientProxy grant = PatientProxy.builder().grantorPatient(other).status(ProxyStatus.ACTIVE)
            .relationship(ProxyRelationship.PARENT).build();
        UUID grantId = UUID.randomUUID();
        grant.setId(grantId);
        when(proxies.findAllById(any())).thenReturn(List.of(grant));
        AccessLogEntryDTO entry = AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS)
            .grantId(grantId).build();

        new FamilyAccessDisclosure(new ObjectMapper(), proxies).attachGrants(patientId, List.of(entry));

        assertThat(entry.getGrantId()).isNull();
        assertThat(entry.getGrantStatus()).isNull();
        assertThat(entry.getGrantGivenAtDesk()).isNull();
    }

    private PatientProxy ownGrant(ProxyStatus status) {
        Patient patient = new Patient();
        patient.setId(patientId);
        PatientProxy grant = PatientProxy.builder().grantorPatient(patient).status(status)
            .relationship(ProxyRelationship.CAREGIVER).build();
        grant.setId(UUID.randomUUID());
        grant.setCreatedAt(LocalDateTime.now().minusMonths(2));
        return grant;
    }

    private AccessLogEntryDTO attached(PatientProxy grant) {
        PatientProxyRepository proxies = mock(PatientProxyRepository.class);
        when(proxies.findAllById(any())).thenReturn(List.of(grant));
        AccessLogEntryDTO entry = AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS)
            .grantId(grant.getId()).build();
        AccessLogEntryDTO other = AccessLogEntryDTO.builder().category(DisclosureCategory.TREATMENT_ACCESS).build();
        new FamilyAccessDisclosure(new ObjectMapper(), proxies).attachGrants(patientId, List.of(entry, other));
        assertThat(other.getGrantStatus()).isNull();
        return entry;
    }

    @Test
    @DisplayName("QA D6405: a grant still open is said active, with no end")
    void activeGrant() {
        AccessLogEntryDTO entry = attached(ownGrant(ProxyStatus.ACTIVE));
        assertThat(entry.getGrantStatus()).isEqualTo("ACTIVE");
        assertThat(entry.getGrantEndedAt()).isNull();
        assertThat(entry.getGrantVerifiedParentOrGuardian()).isFalse();
        assertThat(entry.getGrantGivenAtDesk()).isFalse();
    }

    @Test
    @DisplayName("QA D6405: an active grant past its end date is said ended on that date")
    void pastItsEndDate() {
        PatientProxy grant = ownGrant(ProxyStatus.ACTIVE);
        LocalDateTime end = LocalDateTime.now().minusDays(3);
        grant.setExpiresAt(end);
        AccessLogEntryDTO entry = attached(grant);
        assertThat(entry.getGrantStatus()).isEqualTo("EXPIRED");
        assertThat(entry.getGrantEndedAt()).isEqualTo(end);
    }

    @Test
    @DisplayName("QA D6405: a grant given during minority ended on the 18th birthday")
    void lapsedAtMajority() {
        PatientProxy grant = ownGrant(ProxyStatus.ACTIVE);
        java.time.LocalDate born = java.time.LocalDate.now().minusYears(20);
        grant.getGrantorPatient().setDateOfBirth(born);
        grant.setCreatedAt(LocalDateTime.now().minusYears(5));
        AccessLogEntryDTO entry = attached(grant);
        assertThat(entry.getGrantStatus()).isEqualTo("EXPIRED");
        assertThat(entry.getGrantEndedAt()).isEqualTo(born.plusYears(18).atStartOfDay());
    }

    @Test
    @DisplayName("QA D6405: a grant the desk marked ended keeps its recorded end date")
    void markedEnded() {
        PatientProxy grant = ownGrant(ProxyStatus.EXPIRED);
        AccessLogEntryDTO entry = attached(grant);
        assertThat(entry.getGrantStatus()).isEqualTo("EXPIRED");
        assertThat(entry.getGrantEndedAt()).isNull();
    }

    @Test
    @DisplayName("QA D6405: an unreadable grant id, no patient or no rows describe nothing and read nothing")
    void nothingToDescribe() {
        AuditEventLog row = new AuditEventLog();
        row.setDetails("{\"grantId\":\"not-an-id\",\"section\":\"RECORDS\"}");
        AccessLogEntryDTO entry = AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS).build();
        PatientProxyRepository proxies = mock(PatientProxyRepository.class);
        FamilyAccessDisclosure disclosure = new FamilyAccessDisclosure(new ObjectMapper(), proxies);

        disclosure.describe(row, entry);
        disclosure.attachGrants(patientId, List.of(entry));
        disclosure.attachGrants(null, List.of(entry));
        disclosure.attachGrants(patientId, List.of());

        assertThat(entry.getGrantId()).isNull();
        verifyNoInteractions(proxies);
    }

    @Test
    @DisplayName("one opening of the family tab shows each part once; another part is another line")
    void foldedPerPart() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 25, 10, 0);
        List<AccessLogEntryDTO> folded = DisclosureAccountingServiceImpl.foldRepeats(List.of(
            read("MEDICATIONS", now),
            read("MEDICATIONS", now.minusSeconds(20)),
            read("RECORDS", now.minusSeconds(30)),
            read("MEDICATIONS", now.minusHours(2))));

        assertThat(folded).extracting(AccessLogEntryDTO::getAccessedSection)
            .containsExactly("MEDICATIONS", "RECORDS", "MEDICATIONS");
    }

    private static AccessLogEntryDTO read(String section, LocalDateTime when) {
        return AccessLogEntryDTO.builder().category(DisclosureCategory.FAMILY_ACCESS).actor("Mariam Ouédraogo")
            .accessedSection(section).timestamp(when).build();
    }
}
