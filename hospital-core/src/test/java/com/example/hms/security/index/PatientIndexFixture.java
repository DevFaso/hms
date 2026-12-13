package com.example.hms.security.index;

import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Made-up patients for the identifier-index tests, committed for real (the index is written at commit),
 * and removed again by {@link #cleanUp()} so a cached test database is left as it was found.
 */
public final class PatientIndexFixture {

    private static final AtomicInteger SEQUENCE = new AtomicInteger();

    private final PatientRepository patients;
    private final UserRepository users;
    private final JdbcTemplate jdbc;
    private final List<UUID> patientIds = new ArrayList<>();
    private final List<UUID> userIds = new ArrayList<>();

    public PatientIndexFixture(PatientRepository patients, UserRepository users, JdbcTemplate jdbc) {
        this.patients = patients;
        this.users = users;
        this.jdbc = jdbc;
    }

    /** A committed patient with these identifiers; a made-up account behind it. */
    public UUID patient(String firstName, String middleName, String lastName, String phone, String email) {
        int n = SEQUENCE.incrementAndGet();
        String tag = "idx" + n + "-" + UUID.randomUUID().toString().substring(0, 8);
        // The account phone must be unique even when a rebuild spans hundreds of rows.
        User user = users.save(User.builder().username(tag).passwordHash("hashed-password")
            .email(tag + "@index.test").firstName("Compte").lastName("Fictif")
            .phoneNumber("+2265" + String.format("%07d", n))
            .isActive(true).build());
        userIds.add(user.getId());
        Patient patient = patients.save(Patient.builder().firstName(firstName).middleName(middleName)
            .lastName(lastName).dateOfBirth(LocalDate.of(1990, 5, 2)).gender("F").country("Burkina Faso")
            .phoneNumberPrimary(phone).email(email).user(user).build());
        patientIds.add(patient.getId());
        return patient.getId();
    }

    /** The patient's index columns as the table holds them. */
    public Map<String, Object> columns(UUID id) {
        return jdbc.queryForMap("SELECT email_bidx, phone_primary_e164_bidx, phone_primary_sub8_bidx,"
            + " phone_secondary_e164_bidx, phone_secondary_sub8_bidx, family_key_bidx, name_bidx, search_index_key_id"
            + " FROM clinical.patients WHERE id = ?", id);
    }

    /** The patient's tokens as the table holds them, each as {@code kind:token:keyId}. */
    public Set<String> tokens(UUID id) {
        return new TreeSet<>(jdbc.query("SELECT kind, token, key_id FROM clinical.patient_search_tokens"
            + " WHERE patient_id = ?", (rs, n) -> rs.getInt(1) + ":" + rs.getString(2) + ":" + rs.getString(3), id));
    }

    /** What {@link #tokens(UUID)} holds for a patient with these names, indexed under {@code keyId}. */
    public static Set<String> expectedTokens(String keyId, String firstName, String middleName, String lastName) {
        Set<String> expected = new TreeSet<>();
        for (PatientSearchIndex.Token token : PatientSearchIndex.tokens(firstName, middleName, lastName)) {
            expected.add(token.kind() + ":" + token.token() + ":" + keyId);
        }
        return expected;
    }

    public List<UUID> patientIds() {
        return List.copyOf(patientIds);
    }

    public void cleanUp() {
        for (UUID id : patientIds) {
            jdbc.update("DELETE FROM clinical.patient_search_tokens WHERE patient_id = ?", id);
            jdbc.update("DELETE FROM clinical.patients WHERE id = ?", id);
        }
        for (UUID id : userIds) {
            jdbc.update("DELETE FROM \"security\".user_search_tokens WHERE user_id = ?", id);
            jdbc.update("DELETE FROM \"security\".users WHERE id = ?", id);
        }
        patientIds.clear();
        userIds.clear();
    }
}
