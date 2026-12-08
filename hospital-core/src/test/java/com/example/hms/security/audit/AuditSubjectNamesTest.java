package com.example.hms.security.audit;

import com.example.hms.model.AuditEventLog;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The names an audit row refers to are looked up when the row is read, once for a page. */
class AuditSubjectNamesTest {

    private final PatientRepository patientRepository = mock(PatientRepository.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final AuditSubjectNames names = new AuditSubjectNames(patientRepository, userRepository);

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

    @Test
    @DisplayName("each kind of reference reads as the name the record holds today")
    void referencesReadAsNames() {
        Patient awa = patient("Awa", "Ouedraogo");
        User moussa = user("Moussa", "Kabore", "moussa.kabore");
        when(patientRepository.findById(awa.getId())).thenReturn(Optional.of(awa));
        when(userRepository.findById(moussa.getId())).thenReturn(Optional.of(moussa));

        AuditEventLog row = row("NURSING_NOTE", UUID.randomUUID().toString(), "{patient:" + awa.getId() + "}",
            "Shared with {user:" + moussa.getId() + "} ({username:" + moussa.getId() + "})", null);
        AuditSubjectNames.Names read = names.of(row);

        assertThat(read.text(row.getResourceName())).isEqualTo("Awa Ouedraogo");
        assertThat(read.text(row.getEventDescription())).isEqualTo("Shared with Moussa Kabore (moussa.kabore)");
    }

    @Test
    @DisplayName("an account with no first and last name reads as its sign-in name")
    void accountWithoutANameReadsAsItsSignInName() {
        User account = user(null, " ", "p-7f3a");
        when(userRepository.findById(account.getId())).thenReturn(Optional.of(account));

        AuditEventLog row = row("USER", account.getId().toString(), "{user:" + account.getId() + "}", "x", null);

        assertThat(names.of(row).text(row.getResourceName())).isEqualTo("p-7f3a");
    }

    @Test
    @DisplayName("a record that no longer exists reads as its id")
    void aGoneRecordReadsAsItsId() {
        UUID gone = UUID.randomUUID();

        AuditEventLog row = row("X", null, "{patient:" + gone + "}", "for {user:" + gone + "}", null);
        AuditSubjectNames.Names read = names.of(row);

        assertThat(read.text(row.getResourceName())).isEqualTo(gone.toString());
        assertThat(read.text(row.getEventDescription())).isEqualTo("for " + gone);
    }

    @Test
    @DisplayName("a name going into a details document cannot break it")
    void aNameIsEscapedForADetailsDocument() {
        User account = user("Jean \"JB\"", "N'Diaye\\", "jb");
        when(userRepository.findById(account.getId())).thenReturn(Optional.of(account));
        String details = "{\"beneficiary\":\"{user:" + account.getId() + "}\",\"sections\":[\"LABS\"]}";

        String read = names.of(row("PROXY", null, null, "x", details)).details(details);

        assertThat(read).isEqualTo("{\"beneficiary\":\"Jean \\\"JB\\\" N'Diaye\\\\\",\"sections\":[\"LABS\"]}");
        assertThat(new tools.jackson.databind.ObjectMapper().readTree(read).get("beneficiary").asString())
            .isEqualTo("Jean \"JB\" N'Diaye\\");
    }

    @Test
    @DisplayName("a page costs one patient query and one account query, whatever its size")
    void aPageIsOneLookupPerKind() {
        List<AuditEventLog> page = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            page.add(row("PATIENT", UUID.randomUUID().toString(), "{patient:" + UUID.randomUUID() + "}",
                "Assigned to {user:" + UUID.randomUUID() + "}", null));
        }
        when(patientRepository.findAllById(any())).thenReturn(List.of());
        when(userRepository.findAllById(any())).thenReturn(List.of());

        names.of(page);

        verify(patientRepository, times(1)).findAllById(any());
        verify(userRepository, times(1)).findAllById(any());
    }

    @Test
    @DisplayName("a page of several patients reads every name from its one query")
    void aPageReadsEveryName() {
        Patient awa = patient("Awa", "Ouedraogo");
        Patient issa = patient("Issa", "Sawadogo");
        when(patientRepository.findAllById(any())).thenReturn(List.of(awa, issa));
        List<AuditEventLog> page = List.of(
            row("PATIENT", awa.getId().toString(), "{patient:" + awa.getId() + "}", "chart opened", null),
            row("PATIENT", issa.getId().toString(), "{patient:" + issa.getId() + "}", "chart opened", null));

        AuditSubjectNames.Names read = names.of(page);

        assertThat(read.text(page.get(0).getResourceName())).isEqualTo("Awa Ouedraogo");
        assertThat(read.text(page.get(1).getResourceName())).isEqualTo("Issa Sawadogo");
        assertThat(read.patientName(page.get(1))).isEqualTo("Issa Sawadogo");
    }

    @Test
    @DisplayName("rows that refer to nobody cost no query; a feed that shows only sentences does not look up the"
        + " patient of a PATIENT row")
    void noReferenceNoLookup() {
        AuditEventLog plain = row("INVOICE", UUID.randomUUID().toString(), "INVOICE", "Invoice cancelled", "{}");
        AuditEventLog patientRow = row("PATIENT", UUID.randomUUID().toString(), "PATIENT", "chart opened", null);

        assertThat(names.of(plain).text(plain.getEventDescription())).isEqualTo("Invoice cancelled");
        names.referredIn(List.of(plain, patientRow));

        verifyNoInteractions(patientRepository, userRepository);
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
