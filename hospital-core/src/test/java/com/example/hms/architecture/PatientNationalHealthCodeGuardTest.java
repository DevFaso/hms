package com.example.hms.architecture;

import com.example.hms.controller.PatientNationalHealthCodeController;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.PatientProfileUpdateRequestDTO;
import com.example.hms.payload.dto.PatientRequestDTO;
import com.example.hms.payload.dto.PatientResponseDTO;
import com.example.hms.security.EncryptedStringConverter;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.prepost.PreAuthorize;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The national health code (V810) is optional identity data: stored encrypted with a keyed, non-unique
 * lookup entry, written through one audited boundary by every patient write, read whole by few files,
 * never logged, and never the reason two records are linked.
 */
class PatientNationalHealthCodeGuardTest {
    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    /** The files that read the whole code. A new reader is a new place the code can leave from: add it with its reason. */
    private static final Set<String> READERS = Set.of(
        "model/Patient.java",
        // the masked end, for ordinary answers
        "mapper/PatientMapper.java",
        // the boundary: duplicate check, scoped search, audited reveal
        "service/PatientNationalHealthCodeService.java",
        // the lookup entry follows the value on every write
        "security/index/PatientSearchIndex.java",
        // the identifier an exchange with another health system is keyed on; inbound resources never set it
        "fhir/mapper/PatientFhirMapper.java",
        // hands the code a request carries to the boundary; never the stored one
        "controller/PatientNationalHealthCodeController.java",
        "service/PatientServiceImpl.java",
        // asks only whether another organisation's write carries a code (refused); never the stored one
        "service/support/ForeignPatientWrite.java");

    @Test
    void theCodeIsOptionalEncryptedAndItsLookupEntryIsNeverUnique() throws Exception {
        for (Class<?> type : new Class<?>[] {Patient.class, PatientRequestDTO.class, PatientProfileUpdateRequestDTO.class,
                PatientNationalHealthCodeController.Lookup.class}) {
            var field = type.getDeclaredField("nationalHealthCode");
            assertThat(field.getAnnotations()).as(type.getSimpleName()).noneMatch(annotation ->
                Set.of("NotBlank", "NotNull", "NotEmpty", "Pattern").contains(annotation.annotationType().getSimpleName()));
        }
        var field = Patient.class.getDeclaredField("nationalHealthCode");
        assertThat(field.getAnnotation(Convert.class).converter()).isEqualTo(EncryptedStringConverter.class);
        assertThat(field.getAnnotation(Column.class).columnDefinition()).isEqualTo("TEXT");
        assertThat(Patient.class.getDeclaredField("nationalHealthCodeBidx").getAnnotation(Column.class).unique()).isFalse();
        // An ordinary answer has the masked end only: no field for the whole code or its lookup entry.
        assertThat(PatientResponseDTO.class.getDeclaredFields()).extracting(java.lang.reflect.Field::getName)
            .contains("nationalHealthCodeMasked").doesNotContain("nationalHealthCode", "nationalHealthCodeBidx");
        Path migrations = Path.of("src/main/resources/db/migration");
        assertThat(Files.readString(migrations.resolve("changelog.xml"))).contains("V810__patient_national_health_code.sql");
        String migration = Files.readString(migrations.resolve("V810__patient_national_health_code.sql"));
        assertThat(migration).contains("national_health_code TEXT", "national_health_code_bidx VARCHAR(76)",
            "CREATE INDEX IF NOT EXISTS idx_patient_national_health_code_bidx");
        assertThat(migration.toUpperCase(java.util.Locale.ROOT)).doesNotContain("UNIQUE INDEX", "ADD CONSTRAINT");
    }

    @Test
    void theWholeCodeIsReadByTheIdentityBoundaryOnlyAndNeverLogged() throws Exception {
        try (var files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = com.example.hms.testsupport.SourceScan.stripComments(Files.readString(file));
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (Pattern.compile("getNationalHealthCode(?:Bidx)?\\s*\\(").matcher(source).find()) {
                    assertThat(READERS).as(relative).contains(relative);
                }
                assertThat(logsCode(source)).as(relative + " must not log the code or its property name").isFalse();
            }
        }
        assertThat(logsCode("log.info(\"nationalHealthCode={}\", value);")).isTrue();
        assertThat(logsCode("log.info(\"Patient updated: {}\", patient.getId());")).isFalse();
    }

    @Test
    void everyPatientIdentityWriterGoesThroughTheAuditedBoundary() throws Exception {
        String source = Files.readString(MAIN.resolve("service/PatientServiceImpl.java"));
        for (String method : Set.of("createPatient", "updatePatient", "patchPatient")) {
            assertThat(methodBody(source, "public PatientResponseDTO " + method + "(")).as(method)
                .contains("prepareNationalHealthCode(", "completeNationalHealthCode(");
        }
        assertThat(methodBody(source, "private PatientResponseDTO createByStaff(")).as("createByStaff")
            .contains("prepareNationalHealthCode(", "completeNationalHealthCode(");
        // Nothing else assigns the code: an inbound message or resource cannot set it past the duplicate check.
        try (var files = Files.walk(MAIN)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                String code = com.example.hms.testsupport.SourceScan.stripComments(Files.readString(file));
                if (code.contains(".setNationalHealthCode(")) {
                    assertThat(Set.of("service/PatientNationalHealthCodeService.java",
                        // another organisation's write: the field is emptied, never set
                        "service/support/ForeignPatientWrite.java")).as(relative).contains(relative);
                }
            }
        }
        String service = Files.readString(MAIN.resolve("service/PatientNationalHealthCodeService.java"));
        assertThat(service).contains("audit.getObject().logRequiredEvent(", "patients.isFindableByPatientSearch(");
        String identityLoad = methodBody(service, "private Patient requirePatient(");
        assertThat(identityLoad.indexOf("patients.isFindableByPatientSearch(id)")).isNotNegative()
            .isLessThan(identityLoad.indexOf("patients.findByIdUnscoped(id)"));
        // Every match is one the caller's own patient search finds.
        assertThat(methodBody(service, "private List<Patient> holders("))
            .contains("findByNationalHealthCodeBidxInScope(", "isFindableByPatientSearch(");
    }

    @Test
    void aMatchNeverMergesLinksOrRegistersAPatient() throws Exception {
        String service = com.example.hms.testsupport.SourceScan.stripComments(
            Files.readString(MAIN.resolve("service/PatientNationalHealthCodeService.java")));
        assertThat(service).doesNotContain("Empi", "Registration", "merge(", "Merge", ".save(", "Unscoped(hash",
            "findAllBy", "existsOther");
    }

    @Test
    void theWholeCodeAndTheDuplicateCheckKeepTheIdentityEditorGateAndTheAuditComesFirst() throws Exception {
        Set<String> editors = Set.of("ROLE_RECEPTIONIST", "ROLE_NURSE", "ROLE_MIDWIFE", "ROLE_DOCTOR",
            "ROLE_HOSPITAL_ADMIN", "ROLE_SUPER_ADMIN");
        for (var method : PatientNationalHealthCodeController.class.getDeclaredMethods()) {
            var authorization = method.getAnnotation(PreAuthorize.class);
            if (authorization == null) continue;
            Set<String> actual = Pattern.compile("ROLE_[A-Z_]+").matcher(authorization.value()).results()
                .map(MatchResult::group).collect(Collectors.toSet());
            if (Set.of("check", "reveal").contains(method.getName())) assertThat(actual).as(method.getName()).isEqualTo(editors);
            assertThat(method.isAnnotationPresent(com.example.hms.security.ReadsOnly.class)).as(method.getName()).isTrue();
        }
        String service = Files.readString(MAIN.resolve("service/PatientNationalHealthCodeService.java"));
        String reveal = methodBody(service, "public String reveal(");
        assertThat(reveal).contains("requireEditor()", "requirePatient(patientId)", "recordAudit(");
        assertThat(reveal.indexOf("recordAudit(")).isLessThan(reveal.indexOf("return patient.getNationalHealthCode()"));
    }

    private static boolean logsCode(String source) {
        return Pattern.compile("(?:log|logger)\\.(?:trace|debug|info|warn|error)\\s*\\([^;]*(?:nationalHealthCode|NationalHealthCode)[^;]*;",
            Pattern.DOTALL).matcher(source).find();
    }

    private static String methodBody(String source, String signature) {
        int start = source.indexOf(signature);
        assertThat(start).as(signature).isNotNegative();
        int open = source.indexOf('{', start), depth = 1, end = open + 1;
        while (depth != 0 && end < source.length()) {
            char c = source.charAt(end++);
            if (c == '{') depth++; else if (c == '}') depth--;
        }
        return source.substring(open, end);
    }
}
