package com.example.hms.security.audit;

import com.example.hms.enums.AuditEventType;
import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.PatientProxy;
import com.example.hms.model.User;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.repository.PatientProxyRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.repository.UserRoleHospitalAssignmentRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * The names an audit row refers to are looked up when the row is read, once for a page, and only for
 * the patient or the account the row's own typed columns say it is about.
 */
class AuditSubjectNamesTest {

    private static final String ASSIGNMENT = "USER_ROLE_ASSIGNMENT";

    private final PatientRepository patientRepository = mock(PatientRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final UserRoleHospitalAssignmentRepository assignmentRepository =
        mock(UserRoleHospitalAssignmentRepository.class);
    private final PatientProxyRepository grantRepository = mock(PatientProxyRepository.class);
    private final AuditSubjectNames names =
        new AuditSubjectNames(patientRepository, userRepository, assignmentRepository, grantRepository);

    private static Patient patient(String first, String last) {
        Patient patient = new Patient();
        patient.setId(UUID.randomUUID());
        patient.setFirstName(first);
        patient.setLastName(last);
        return patient;
    }

    private static User user(String first, String last, String username) {
        User user = new User();
        user.setId(UUID.randomUUID());
        user.setFirstName(first);
        user.setLastName(last);
        user.setUsername(username);
        return user;
    }

    private static AuditEventLog row(String entityType, String resourceId, String resourceName, String description,
                                     String details) {
        return AuditEventLog.builder().entityType(entityType).resourceId(resourceId).resourceName(resourceName)
            .eventDescription(description).details(details).build();
    }

    private static String patientRef(UUID id) {
        return "{patient:" + id + "}";
    }

    private static String userRef(UUID id) {
        return "{user:" + id + "}";
    }

    private static String usernameRef(UUID id) {
        return "{username:" + id + "}";
    }

    @Test
    @DisplayName("a row about a patient reads that patient's reference as the name the record holds today")
    void aPatientReferenceReadsAsTheName() {
        Patient awa = patient("Awa", "Ouedraogo");
        when(patientRepository.findById(awa.getId())).thenReturn(Optional.of(awa));

        AuditEventLog row = AuditEventLog.builder().entityType("NURSING_NOTE")
            .resourceId(UUID.randomUUID().toString()).patientId(awa.getId())
            .resourceName(patientRef(awa.getId())).eventDescription("Note signed for " + patientRef(awa.getId()))
            .build();
        AuditSubjectNames.Names read = names.of(row);

        assertThat(read.text(row, row.getResourceName())).isEqualTo("Awa Ouedraogo");
        assertThat(read.text(row, row.getEventDescription())).isEqualTo("Note signed for Awa Ouedraogo");
    }

    @Test
    @DisplayName("a row about an account reads that account's references as the person's name and the sign-in name")
    void anAccountReferenceReadsAsTheName() {
        User moussa = user("Moussa", "Kabore", "moussa.kabore");
        when(userRepository.findById(moussa.getId())).thenReturn(Optional.of(moussa));

        AuditEventLog row = row("User", moussa.getId().toString(), userRef(moussa.getId()),
            "Updated " + userRef(moussa.getId()) + " (" + usernameRef(moussa.getId()) + ")", null);
        AuditSubjectNames.Names read = names.of(row);

        assertThat(read.text(row, row.getResourceName())).isEqualTo("Moussa Kabore");
        assertThat(read.text(row, row.getEventDescription())).isEqualTo("Updated Moussa Kabore (moussa.kabore)");
    }

    @Test
    @DisplayName("an account with no first and last name reads as its sign-in name")
    void accountWithoutANameReadsAsItsSignInName() {
        User account = user(null, " ", "p-7f3a");
        when(userRepository.findById(account.getId())).thenReturn(Optional.of(account));

        AuditEventLog row = row("USER", account.getId().toString(), userRef(account.getId()), "x", null);

        assertThat(names.of(row).text(row, row.getResourceName())).isEqualTo("p-7f3a");
    }

    @Test
    @DisplayName("a row about a role assignment reads the reference to the account the assignment belongs to")
    void anAssignmentRowReadsItsAssignee() {
        User moussa = user("Moussa", "Kabore", "moussa.kabore");
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setUser(moussa);
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(userRepository.findById(moussa.getId())).thenReturn(Optional.of(moussa));

        AuditEventLog row = row(ASSIGNMENT, assignment.getId().toString(), userRef(moussa.getId()),
            "Assigned role 'ROLE_NURSE' to " + userRef(moussa.getId()), null);
        AuditSubjectNames.Names read = names.of(row);

        assertThat(read.text(row, row.getResourceName())).isEqualTo("Moussa Kabore");
        assertThat(read.text(row, row.getEventDescription())).isEqualTo("Assigned role 'ROLE_NURSE' to Moussa Kabore");
    }

    @Test
    @DisplayName("the row of a family grant reads the beneficiary, and a name going into the details document"
        + " cannot break it")
    void aGrantRowReadsItsBeneficiaryEscaped() throws Exception {
        User account = user("Jean \"JB\"", "N'Diaye\\", "jb\"x");
        PatientProxy grant = new PatientProxy();
        grant.setId(UUID.randomUUID());
        grant.setProxyUser(account);
        when(grantRepository.findById(grant.getId())).thenReturn(Optional.of(grant));
        when(userRepository.findById(account.getId())).thenReturn(Optional.of(account));
        String details = "{\"beneficiary\":\"" + usernameRef(account.getId()) + "\",\"sections\":[\"LABS\"]}";
        AuditEventLog row = AuditEventLog.builder().entityType("PATIENT").eventType(AuditEventType.CONSENT_GRANTED)
            .resourceId(grant.getId().toString()).patientId(UUID.randomUUID()).eventDescription("POST /me/patient/proxies")
            .details(details).build();

        String read = names.of(row).details(row, details);

        assertThat(read).isEqualTo("{\"beneficiary\":\"jb\\\"x\",\"sections\":[\"LABS\"]}");
        assertThat(new tools.jackson.databind.ObjectMapper().readTree(read).get("beneficiary").asString())
            .isEqualTo("jb\"x");
    }

    @Test
    @DisplayName("a record that no longer exists reads as its id")
    void aGoneRecordReadsAsItsId() {
        UUID gonePatient = UUID.randomUUID();
        UUID goneAccount = UUID.randomUUID();
        AuditEventLog patientRow = row("PATIENT", gonePatient.toString(), patientRef(gonePatient), "x", null);
        AuditEventLog accountRow = row("USER", goneAccount.toString(), null, "for " + userRef(goneAccount), null);

        assertThat(names.of(patientRow).text(patientRow, patientRow.getResourceName()))
            .isEqualTo(gonePatient.toString());
        assertThat(names.of(accountRow).text(accountRow, accountRow.getEventDescription()))
            .isEqualTo("for " + goneAccount);
    }

    @Test
    @DisplayName("reference-shaped text the row does not vouch for stays exactly as stored and nothing is looked up"
        + " for it, whenever the row was written")
    void textTheRowDoesNotVouchForIsNotRead() {
        Patient awa = patient("Awa", "Ouedraogo");
        User moussa = user("Moussa", "Kabore", "moussa.kabore");
        UUID otherPatient = UUID.randomUUID();
        UUID otherAccount = UUID.randomUUID();
        UserRoleHospitalAssignment assignment = new UserRoleHospitalAssignment();
        assignment.setId(UUID.randomUUID());
        assignment.setUser(moussa);
        when(patientRepository.findById(awa.getId())).thenReturn(Optional.of(awa));
        when(userRepository.findById(moussa.getId())).thenReturn(Optional.of(moussa));
        when(assignmentRepository.findById(assignment.getId())).thenReturn(Optional.of(assignment));
        when(assignmentRepository.findUserIdsByIdIn(any()))
            .thenReturn(List.<Object[]>of(new Object[] {assignment.getId(), moussa.getId()}));

        String typed = "Reason: see " + patientRef(otherPatient) + " and " + userRef(otherAccount) + " / "
            + usernameRef(otherAccount);
        // A row about nobody: an invoice, with text a person typed before references existed.
        AuditEventLog invoice = row("INVOICE", UUID.randomUUID().toString(), "INVOICE", typed, typed);
        // A row about one patient whose text points at another.
        AuditEventLog chart = row("PATIENT", awa.getId().toString(), patientRef(awa.getId()), typed, typed);
        // A row about one account whose text points at another.
        AuditEventLog account = row("USER", moussa.getId().toString(), userRef(moussa.getId()), typed, typed);
        // A row about an assignment whose text points at an account the assignment does not belong to.
        AuditEventLog role = row(ASSIGNMENT, assignment.getId().toString(), userRef(moussa.getId()), typed, typed);
        // A row whose resource id is the other account's, but that is not a row about an account.
        AuditEventLog lookalike = row("INVOICE", otherAccount.toString(), userRef(otherAccount), typed, null);
        List<AuditEventLog> page = List.of(invoice, chart, account, role, lookalike);

        AuditSubjectNames.Names read = names.of(page);

        for (AuditEventLog row : page) {
            assertThat(read.text(row, row.getEventDescription())).isEqualTo(typed);
            assertThat(read.details(row, row.getDetails())).isEqualTo(row.getDetails());
        }
        assertThat(read.text(chart, chart.getResourceName())).isEqualTo("Awa Ouedraogo");
        assertThat(read.text(account, account.getResourceName())).isEqualTo("Moussa Kabore");
        assertThat(read.text(role, role.getResourceName())).isEqualTo("Moussa Kabore");
        assertThat(read.text(lookalike, lookalike.getResourceName())).isEqualTo(userRef(otherAccount));
        // The names of one row are never lent to another row of the same page.
        assertThat(read.text(invoice, patientRef(awa.getId()) + " " + userRef(moussa.getId())))
            .isEqualTo(patientRef(awa.getId()) + " " + userRef(moussa.getId()));

        // Exactly one patient and one account were read: the ones the rows are about.
        verify(patientRepository).findById(awa.getId());
        verify(userRepository).findById(moussa.getId());
        verify(patientRepository, never()).findById(otherPatient);
        verify(userRepository, never()).findById(otherAccount);
        verify(patientRepository, never()).findAllById(any());
        verify(userRepository, never()).findAllById(any());
        verifyNoInteractions(grantRepository);
    }

    @Test
    @DisplayName("a row that vouches for nobody costs no lookup at all, however its text reads")
    void anUnvouchedRowAloneCostsNothing() {
        UUID someone = UUID.randomUUID();
        String typed = patientRef(someone) + " " + userRef(someone) + " " + usernameRef(someone);
        AuditEventLog legacy = row("INVOICE", UUID.randomUUID().toString(), typed, typed, typed);

        AuditSubjectNames.Names read = names.of(legacy);

        assertThat(read.text(legacy, legacy.getResourceName())).isEqualTo(typed);
        assertThat(read.text(legacy, legacy.getEventDescription())).isEqualTo(typed);
        assertThat(read.details(legacy, legacy.getDetails())).isEqualTo(typed);
        verifyNoInteractions(patientRepository, userRepository, assignmentRepository, grantRepository);
    }

    @Test
    @DisplayName("an assignment that no longer exists cannot vouch: the reference stays as stored")
    void aGoneAssignmentVouchesForNobody() {
        UUID assignee = UUID.randomUUID();
        UUID assignmentId = UUID.randomUUID();
        when(assignmentRepository.findById(assignmentId)).thenReturn(Optional.empty());
        AuditEventLog row = row(ASSIGNMENT, assignmentId.toString(), userRef(assignee), "x", null);

        assertThat(names.of(row).text(row, row.getResourceName())).isEqualTo(userRef(assignee));
        verifyNoInteractions(userRepository);
    }

    @Test
    @DisplayName("a page costs one query per kind of record, whatever its size")
    void aPageIsOneLookupPerKind() {
        List<AuditEventLog> page = new ArrayList<>();
        List<Object[]> owners = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            UUID patientId = UUID.randomUUID();
            UUID assignmentId = UUID.randomUUID();
            UUID assignee = UUID.randomUUID();
            owners.add(new Object[] {assignmentId, assignee});
            page.add(AuditEventLog.builder().entityType(ASSIGNMENT).resourceId(assignmentId.toString())
                .patientId(patientId).resourceName(userRef(assignee))
                .eventDescription("Code shown for " + patientRef(patientId)).build());
        }
        when(assignmentRepository.findUserIdsByIdIn(any())).thenReturn(owners);
        when(patientRepository.findAllById(any())).thenReturn(List.of());
        when(userRepository.findAllById(any())).thenReturn(List.of());

        names.of(page);

        verify(assignmentRepository, times(1)).findUserIdsByIdIn(any());
        verify(patientRepository, times(1)).findAllById(any());
        verify(userRepository, times(1)).findAllById(any());
        verifyNoInteractions(grantRepository);
    }

    @Test
    @DisplayName("a page of several patients reads every name from its one query")
    void aPageReadsEveryName() {
        Patient awa = patient("Awa", "Ouedraogo");
        Patient issa = patient("Issa", "Sawadogo");
        when(patientRepository.findAllById(any())).thenReturn(List.of(awa, issa));
        List<AuditEventLog> page = List.of(
            row("PATIENT", awa.getId().toString(), patientRef(awa.getId()), "chart opened", null),
            row("PATIENT", issa.getId().toString(), patientRef(issa.getId()), "chart opened", null));

        AuditSubjectNames.Names read = names.of(page);

        assertThat(read.text(page.get(0), page.get(0).getResourceName())).isEqualTo("Awa Ouedraogo");
        assertThat(read.text(page.get(1), page.get(1).getResourceName())).isEqualTo("Issa Sawadogo");
        assertThat(read.patientName(page.get(1))).isEqualTo("Issa Sawadogo");
    }

    @Test
    @DisplayName("rows that refer to nobody cost no query; a feed that shows only sentences does not look up the"
        + " patient of a PATIENT row")
    void noReferenceNoLookup() {
        AuditEventLog plain = row("INVOICE", UUID.randomUUID().toString(), "INVOICE", "Invoice cancelled", "{}");
        AuditEventLog patientRow = row("PATIENT", UUID.randomUUID().toString(), "PATIENT", "chart opened", null);

        assertThat(names.of(plain).text(plain, plain.getEventDescription())).isEqualTo("Invoice cancelled");
        names.referredIn(List.of(plain, patientRow));

        verifyNoInteractions(patientRepository, userRepository, assignmentRepository, grantRepository);
    }

    @Test
    @DisplayName("a legacy PATIENT row is still read by its resource id")
    void legacyPatientRowReadsByResourceId() {
        Patient awa = patient("Awa", "Ouedraogo");
        when(patientRepository.findById(awa.getId())).thenReturn(Optional.of(awa));
        AuditEventLog legacy = row("PATIENT", awa.getId().toString(), "Awa O. (old spelling)", "chart opened", null);

        assertThat(names.of(legacy).patientName(legacy)).isEqualTo("Awa Ouedraogo");
    }
}
