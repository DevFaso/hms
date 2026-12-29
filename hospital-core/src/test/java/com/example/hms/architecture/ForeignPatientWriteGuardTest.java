package com.example.hms.architecture;

import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.mapper.PatientMapper;
import com.example.hms.controller.support.ForeignOrganisationDemographics;
import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.model.Organization;
import com.example.hms.model.Hospital;
import com.example.hms.exception.FieldBusinessException;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.PatientInsuranceRequestDTO;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.service.support.ForeignPatientWrite;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Map;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * A writer of another organisation changes only {@link ForeignPatientWrite#MAY_CHANGE}. Every field of the two patient
 * write requests is classified, and none outside the allow-list carries what was sent; a change to any of them is
 * refused by name (never dropped while the answer says saved), and the values read sent back pass.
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

    /** Read at creation only, by no update of any writer: not compared. */
    private static final Set<String> CREATION_ONLY = Set.of("duplicateReviewReason", "phoneVerificationId",
        "insurance");

    @Test
    @DisplayName("what this writer reads decides what is compared: a field the shaped answer does not give in clear is "
        + "masked or not read, and no other is")
    void theShapedAnswerDecidesWhatIsCompared() throws Exception {
        Patient stored = storedRecord();
        PatientResponseDTO read = readByAnotherOrganisation(stored);
        List<String> wrong = new ArrayList<>();
        for (Class<?> request : REQUESTS) {
            for (Field field : compared(request)) {
                Object shown = shown(read, field.getName());
                boolean clear = Objects.equals(shown, storedValue(stored, field.getName()));
                boolean masked = ForeignPatientWrite.READ_MASKED.contains(field.getName());
                boolean notRead = ForeignPatientWrite.NOT_READ.contains(field.getName());
                if (clear == (masked || notRead) || (masked && (shown == null || notRead))) {
                    wrong.add(request.getSimpleName() + "." + field.getName() + " read as " + shown);
                }
            }
        }
        assertThat(wrong).as("a field another organisation reads masked belongs in ForeignPatientWrite.READ_MASKED, one "
            + "it does not read in NOT_READ: only a field read in clear is compared with the stored value").isEmpty();
    }

    @Test
    @DisplayName("a full replace sending back what was read passes; any other value of a kept field is refused by name")
    void everyProtectedChangeOfAFullReplaceIsRefused() throws Exception {
        Patient stored = storedRecord();
        PatientResponseDTO read = readByAnotherOrganisation(stored);
        // QA R109-04: every field as read, the organisation the answer names included.
        assertThat(asRead(read).getOrganizationId()).isNotNull();
        assertThatCode(() -> ForeignPatientWrite.refuseProtectedChanges(asRead(read), stored, shownAt(stored, read)))
            .doesNotThrowAnyException();

        List<String> wrong = new ArrayList<>();
        for (Field field : compared(PatientRequestDTO.class)) {
            PatientRequestDTO changed = asRead(read);
            change(changed, field);
            if (!refusal(() -> ForeignPatientWrite.refuseProtectedChanges(changed, stored, shownAt(stored, read)))
                    .equals(onlyNaming(field))) {
                wrong.add(field.getName());
            }
        }
        assertThat(wrong).as("a change to these fields is not refused by name: compare them in "
            + "ForeignPatientWrite.refuseProtectedChanges").isEmpty();
    }

    @Test
    @DisplayName("a partial update sending back what was read passes; any other value of a kept field is refused by name")
    void everyProtectedChangeOfAPartialUpdateIsRefused() throws Exception {
        Patient stored = storedRecord();
        PatientResponseDTO read = readByAnotherOrganisation(stored);
        PatientProfileUpdateRequestDTO asRead = new PatientProfileUpdateRequestDTO();
        for (Field field : compared(PatientProfileUpdateRequestDTO.class)) {
            if (field.getType() != boolean.class) {
                field.setAccessible(true);
                field.set(asRead, shown(read, field.getName()));
            }
        }
        assertThatCode(() -> ForeignPatientWrite.refuseProtectedChanges(asRead, stored)).doesNotThrowAnyException();

        List<String> wrong = new ArrayList<>();
        for (Field field : compared(PatientProfileUpdateRequestDTO.class)) {
            PatientProfileUpdateRequestDTO changed = new PatientProfileUpdateRequestDTO();
            change(changed, field);
            if (!refusal(() -> ForeignPatientWrite.refuseProtectedChanges(changed, stored)).equals(onlyNaming(field))) {
                wrong.add(field.getName());
            }
        }
        assertThat(wrong).as("a change to these fields is not refused by name: compare them in "
            + "ForeignPatientWrite.refuseProtectedChanges").isEmpty();
    }

    @Test
    @DisplayName("a field not read in clear: the stored value and any other get one and the same refusal, by PUT and PATCH")
    void theStoredValueOfAFieldNotReadIsRefusedAsAnyOther() throws Exception {
        Patient stored = storedRecord();
        PatientResponseDTO read = readByAnotherOrganisation(stored);
        Set<String> checked = new TreeSet<>();
        for (Class<?> request : REQUESTS) {
            for (Field field : compared(request)) {
                Object truth = storedValue(stored, field.getName());
                if (truth == null || field.getType() == boolean.class || Objects.equals(truth, shown(read, field.getName()))) {
                    continue;
                }
                field.setAccessible(true);
                Object right = request == PatientRequestDTO.class ? asRead(read) : new PatientProfileUpdateRequestDTO();
                Object other = request == PatientRequestDTO.class ? asRead(read) : new PatientProfileUpdateRequestDTO();
                field.set(right, truth);
                change(other, field);
                assertThat(refusal(() -> write(right, stored, read))).as(request.getSimpleName() + "." + field.getName())
                    .isEqualTo(refusal(() -> write(other, stored, read))).isEqualTo(onlyNaming(field));
                checked.add(field.getName());
            }
        }
        assertThat(checked).contains("phoneNumberPrimary", "phoneNumberSecondary", "email", "address", "addressLine1",
            "addressLine2", "zipCode", "postalCode", "emergencyContactName", "emergencyContactPhone",
            "emergencyContactRelationship", "userId", "organizationId", "nationalUniqueId");
    }

    @Test
    @DisplayName("a number written another way, or an address in another case, is refused as any other value")
    void anotherWritingOfAMaskedContactIsRefused() throws Exception {
        Patient stored = storedRecord();
        for (String written : List.of("+226 70 00 12 34", "70001234", "0022670001234")) {
            PatientProfileUpdateRequestDTO sent = new PatientProfileUpdateRequestDTO();
            sent.setPhoneNumberPrimary(written);
            assertThat(refusal(() -> ForeignPatientWrite.refuseProtectedChanges(sent, stored)))
                .containsOnlyKeys("phoneNumberPrimary");
        }
        PatientProfileUpdateRequestDTO sent = new PatientProfileUpdateRequestDTO();
        sent.setEmail("STORED@example.test");
        assertThat(refusal(() -> ForeignPatientWrite.refuseProtectedChanges(sent, stored))).containsOnlyKeys("email");
    }

    private static void write(Object request, Patient stored, PatientResponseDTO read) {
        if (request instanceof PatientRequestDTO replace) {
            ForeignPatientWrite.refuseProtectedChanges(replace, stored, shownAt(stored, read));
        } else {
            ForeignPatientWrite.refuseProtectedChanges((PatientProfileUpdateRequestDTO) request, stored);
        }
    }

    /** The fields of the request an update compares. */
    private static List<Field> compared(Class<?> request) {
        return fields(request).stream().filter(field -> ForeignPatientWrite.KEPT.contains(field.getName())
            && !CREATION_ONLY.contains(field.getName()) && !"id".equals(field.getName())).toList();
    }

    /** The record as the application answers it to a hospital of another organisation it is registered at. */
    private static PatientResponseDTO readByAnotherOrganisation(Patient stored) {
        Organization organisation = new Organization();
        organisation.setId(UUID.randomUUID());
        return readAt(stored, organisation);
    }

    /** {@link #readByAnotherOrganisation} at a hospital of this organisation, or of none. */
    private static PatientResponseDTO readAt(Patient stored, Organization organisation) {
        Hospital acting = new Hospital();
        acting.setId(UUID.randomUUID());
        acting.setName("Elsewhere");
        acting.setOrganization(organisation);
        stored.setHospitalRegistrations(new HashSet<>(Set.of(PatientHospitalRegistration.builder().patient(stored)
            .hospital(acting).mrn("E1").active(true).registrationDate(LocalDate.of(2026, 1, 1)).build())));
        PatientResponseDTO answer = new PatientMapper(new StaticMessageSource()).toPatientDTO(stored, acting.getId());
        ForeignOrganisationDemographics.shape(answer, Set.of(stored.getId()), acting.getId());
        return answer;
    }

    /** The full replace a client builds from the answer: what it read, and nothing for what it did not. */
    private static PatientRequestDTO asRead(PatientResponseDTO read) throws Exception {
        PatientRequestDTO sent = new PatientRequestDTO();
        for (Field field : compared(PatientRequestDTO.class)) {
            // QA R109-04: the answer's organisation (the reader's own hospital's) is sent back as read, too.
            if (field.getType() != boolean.class) {
                field.setAccessible(true);
                field.set(sent, shown(read, field.getName()));
            }
        }
        sent.setActive(read.isActive());
        return sent;
    }

    /** The organisation the write accepts back: the one the answer at the reader's hospital names. */
    private static UUID shownAt(Patient stored, PatientResponseDTO read) {
        return PatientMapper.organizationIdShownAt(stored, read.getHospitalId());
    }

    @Test
    @DisplayName("QA R109-04: the organisation the answer names is the one the write takes back; the record's home and "
        + "any other are refused alike")
    void theOrganisationReadIsTheOneTakenBack() throws Exception {
        Patient stored = storedRecord();
        PatientResponseDTO read = readByAnotherOrganisation(stored);
        assertThat(read.getOrganizationId()).isEqualTo(shownAt(stored, read)).isNotEqualTo(stored.getOrganizationId());

        PatientRequestDTO home = asRead(read);
        home.setOrganizationId(stored.getOrganizationId());
        PatientRequestDTO other = asRead(read);
        other.setOrganizationId(UUID.randomUUID());
        assertThat(refusal(() -> ForeignPatientWrite.refuseProtectedChanges(home, stored, shownAt(stored, read))))
            .isEqualTo(refusal(() -> ForeignPatientWrite.refuseProtectedChanges(other, stored, shownAt(stored, read))))
            .isEqualTo(Map.of("organizationId", ForeignPatientWrite.HOME_ONLY));
        // A writer the answer was not scoped to (no registration at its hospital) sends nothing back but nothing.
        assertThat(refusal(() -> ForeignPatientWrite.refuseProtectedChanges(asRead(read), stored, null)))
            .isEqualTo(Map.of("organizationId", ForeignPatientWrite.HOME_ONLY));
        assertThat(PatientMapper.organizationIdShownAt(stored, UUID.randomUUID())).isNull();
    }

    @Test
    @DisplayName("review of #1720: at a hospital with no organisation the answer names none, never the record's home, "
        + "and only leaving it out passes")
    void aHospitalWithoutOrganisationNamesNone() throws Exception {
        Patient stored = storedRecord();
        PatientResponseDTO read = readAt(stored, null);
        assertThat(read.getHospitalId()).as("the answer is scoped to the registration there").isNotEqualTo(new UUID(0, 0));
        assertThat(shownAt(stored, read)).isNull();
        assertThat(read.getOrganizationId()).isEqualTo(new UUID(0L, 0L)).isNotEqualTo(stored.getOrganizationId());

        assertThatCode(() -> ForeignPatientWrite.refuseProtectedChanges(asRead(read), stored, shownAt(stored, read)))
            .as("the record as read").doesNotThrowAnyException();
        PatientRequestDTO home = asRead(read);
        home.setOrganizationId(stored.getOrganizationId());
        assertThat(refusal(() -> ForeignPatientWrite.refuseProtectedChanges(home, stored, shownAt(stored, read))))
            .isEqualTo(Map.of("organizationId", ForeignPatientWrite.HOME_ONLY));
    }

    @Test
    @DisplayName("review of #1720: an answer not built on the reader's registration names no organisation")
    void anAnswerNotScopedToTheReaderNamesNoOrganisation() {
        Patient stored;
        try {
            stored = storedRecord();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
        PatientResponseDTO answer = new PatientMapper(new StaticMessageSource()).toPatientDTO(stored, null);
        assertThat(answer.getOrganizationId()).as("unshaped, the home's").isEqualTo(stored.getOrganizationId());
        UUID elsewhere = UUID.randomUUID();
        ForeignOrganisationDemographics.shape(answer, Set.of(stored.getId()), elsewhere);
        assertThat(answer.getOrganizationId()).isEqualTo(new UUID(0L, 0L));
    }

    /** What the answer gives for a request field; nothing when it carries no such field. */
    private static Object shown(PatientResponseDTO read, String requestField) throws Exception {
        String name = "isActive".equals(requestField) ? "active" : requestField;
        for (Field field : fields(PatientResponseDTO.class)) {
            if (field.getName().equals(name)) {
                field.setAccessible(true);
                return field.get(read);
            }
        }
        return null;
    }

    /** What the record holds for a request field; the duplicate decision is held by no record. */
    private static Object storedValue(Patient stored, String requestField) throws Exception {
        return switch (requestField) {
            case "userId" -> stored.getUser().getId();
            case "isActive" -> stored.isActive();
            case "allowNationalUniqueIdDuplicate", "nationalUniqueIdDuplicateReason",
                 "allowNationalHealthCodeDuplicate", "nationalHealthCodeDuplicateReason" -> "held by no record";
            default -> storedField(requestField).get(stored);
        };
    }

    /** The fields a write is refused on, with their messages; empty when it passes. */
    private static Map<String, String> refusal(org.assertj.core.api.ThrowableAssert.ThrowingCallable write) {
        FieldBusinessException refused = catchThrowableOfType(FieldBusinessException.class, write);
        return refused == null ? Map.of() : refused.getFieldErrors();
    }

    private static Map<String, String> onlyNaming(Field field) {
        return Map.of("isActive".equals(field.getName()) ? "active" : field.getName(), ForeignPatientWrite.HOME_ONLY);
    }

    /** A value no stored record holds, in the field. */
    private static void change(Object request, Field field) throws Exception {
        field.setAccessible(true);
        Class<?> type = field.getType();
        if (type == String.class) {
            field.set(request, "sent-" + field.getName());
        } else if (type == UUID.class) {
            field.set(request, UUID.randomUUID());
        } else if (type == LocalDate.class) {
            field.set(request, LocalDate.of(1901, 2, 3));
        } else if (type == boolean.class) {
            field.set(request, !field.getBoolean(request));
        } else {
            throw new AssertionError("give the guard a change for " + field.getName() + " (" + type + ")");
        }
    }

    /** The record's own field a request field is read from (the partial update's postal code is the zip code). */
    private static Field storedField(String requestField) {
        String name = "postalCode".equals(requestField) ? "zipCode" : requestField;
        for (Field field : fields(Patient.class)) {
            if (field.getName().equals(name)) {
                field.setAccessible(true);
                return field;
            }
        }
        return null;
    }

    /** A record with a value in every field a request can name. */
    private static Patient storedRecord() throws Exception {
        Patient stored = new Patient();
        stored.setId(UUID.randomUUID());
        User account = new User();
        account.setId(UUID.randomUUID());
        stored.setUser(account);
        for (String name : ForeignPatientWrite.KEPT) {
            Field field = storedField(name);
            if (field != null && field.getType() == String.class) {
                field.set(stored, "stored-" + name);
            }
        }
        stored.setZipCode("stored-zip");
        stored.setPhoneNumberPrimary("+22670001234");
        stored.setPhoneNumberSecondary("+22676005678");
        stored.setEmail("stored@example.test");
        stored.setNationalUniqueId("000123456789");
        stored.setGender("FEMALE");
        stored.setDateOfBirth(LocalDate.of(1980, 4, 5));
        stored.setOrganizationId(UUID.randomUUID());
        stored.setDepartmentId(UUID.randomUUID());
        stored.setActive(true);
        return stored;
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
