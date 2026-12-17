package com.example.hms.architecture;

import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.PatientInsuranceRequestDTO;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.service.support.ForeignPatientWrite;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A writer of another organisation changes only {@link ForeignPatientWrite#MAY_CHANGE}. Every field of the two patient
 * write requests is classified, and none outside the allow-list carries what was sent.
 */
@DisplayName("Another organisation's writer changes only the fields of one allow-list")
class ForeignPatientWriteGuardTest {

    private static final List<Class<?>> REQUESTS = List.of(PatientRequestDTO.class,
        PatientProfileUpdateRequestDTO.class);

    @Test
    @DisplayName("every field of the patient write requests is classified once: may change, scope, or kept")
    void everyRequestFieldIsClassified() {
        Set<String> all = new HashSet<>(ForeignPatientWrite.MAY_CHANGE);
        all.addAll(ForeignPatientWrite.SCOPE);
        all.addAll(ForeignPatientWrite.KEPT);
        assertThat(all).as("a field in two classes")
            .hasSize(ForeignPatientWrite.MAY_CHANGE.size() + ForeignPatientWrite.SCOPE.size()
                + ForeignPatientWrite.KEPT.size());
        Set<String> unclassified = new TreeSet<>();
        for (Class<?> request : REQUESTS) {
            for (Field field : fields(request)) {
                if (!all.contains(field.getName())) {
                    unclassified.add(request.getSimpleName() + "." + field.getName());
                }
            }
        }
        assertThat(unclassified)
            .as("classify the new request field in ForeignPatientWrite (MAY_CHANGE only for shared clinical data)")
            .isEmpty();
    }

    @Test
    @DisplayName("a full replace carries only the allowed fields from what was sent")
    void theFullReplaceKeepsEveryOtherField() throws Exception {
        PatientRequestDTO sent = new PatientRequestDTO();
        fill(sent);
        Patient stored = new Patient();
        stored.setId(UUID.randomUUID());
        stored.setFirstName("Stored");
        User account = new User();
        account.setId(UUID.randomUUID());
        stored.setUser(account);

        PatientRequestDTO kept = ForeignPatientWrite.keepAllBut(sent, stored);

        for (Field field : fields(PatientRequestDTO.class)) {
            field.setAccessible(true);
            boolean allowed = ForeignPatientWrite.MAY_CHANGE.contains(field.getName())
                || ForeignPatientWrite.SCOPE.contains(field.getName());
            if (allowed) {
                assertThat(field.get(kept)).as(field.getName()).isEqualTo(field.get(sent));
            } else {
                assertThat(field.get(kept)).as(field.getName() + " came from the request").isNotEqualTo(field.get(sent));
            }
        }
    }

    @Test
    @DisplayName("a partial update leaves out every field but the allowed ones")
    void thePartialUpdateLeavesOutEveryOtherField() throws Exception {
        PatientProfileUpdateRequestDTO sent = new PatientProfileUpdateRequestDTO();
        fill(sent);
        PatientProfileUpdateRequestDTO original = new PatientProfileUpdateRequestDTO();
        fill(original);

        ForeignPatientWrite.keepAllBut(sent);

        for (Field field : fields(PatientProfileUpdateRequestDTO.class)) {
            field.setAccessible(true);
            if (ForeignPatientWrite.MAY_CHANGE.contains(field.getName())) {
                assertThat(field.get(sent)).as(field.getName()).isEqualTo(field.get(original));
            } else {
                assertThat(field.get(sent)).as(field.getName() + " left in the request")
                    .isIn(null, Boolean.FALSE);
            }
        }
    }

    private static List<Field> fields(Class<?> type) {
        List<Field> out = new ArrayList<>();
        for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    out.add(field);
                }
            }
        }
        return out;
    }

    /** Sets every field to a value no stored record holds. */
    private static void fill(Object request) throws Exception {
        for (Field field : fields(request.getClass())) {
            field.setAccessible(true);
            Class<?> type = field.getType();
            Object value;
            if (type == String.class) {
                value = "sent-" + field.getName();
            } else if (type == UUID.class) {
                value = UUID.nameUUIDFromBytes(field.getName().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } else if (type == LocalDate.class) {
                value = LocalDate.of(1901, 2, 3);
            } else if (type == boolean.class || type == Boolean.class) {
                value = !(Boolean.TRUE.equals(field.get(request)));
            } else if (type == List.class) {
                value = List.of("sent-" + field.getName());
            } else if (type == PatientInsuranceRequestDTO.class) {
                value = new PatientInsuranceRequestDTO();
            } else {
                throw new AssertionError("give the guard a value for " + field.getName() + " (" + type + ")");
            }
            field.set(request, value);
        }
    }
}
