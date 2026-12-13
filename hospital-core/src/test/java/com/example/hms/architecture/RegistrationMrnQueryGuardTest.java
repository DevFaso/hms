package com.example.hms.architecture;

import com.example.hms.model.PatientHospitalRegistration;
import com.example.hms.security.EncryptedIdentifierConverter;
import jakarta.persistence.Convert;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A registration's record number (MRN) and registration name are stored through
 * {@code EncryptedIdentifierConverter}: once they are encrypted, {@code =}, {@code LIKE} and
 * {@code LOWER()} on their columns mean nothing, and a lookup goes through the record number's
 * blind-index entry ({@code RegistrationMrnIndex}).
 *
 * <p>This guard reads every query text and Criteria path of the repositories and specifications, and
 * holds each mention of the two columns to one of two forms:
 * <ul>
 *   <li><b>guarded</b>: the comparison is made only while the column can still be compared (the query
 *       asks {@code columnReadable} on the same statement, next to an entry lookup);</li>
 *   <li><b>listed</b> in {@link #UNGUARDED}, by file and count: the queries kept for a deployment with
 *       no index key (each is reached only from the {@code default} method that chooses between it and
 *       the index), and the projections that only read the value, which the converter decrypts.</li>
 * </ul>
 * The list is exact: a new unguarded mention fails, and so does an entry that no longer matches, so it
 * can only shrink.
 */
@DisplayName("Record number and registration name: compared through the index, or only while readable")
class RegistrationMrnQueryGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    /** A mention of one of the two columns in a query text or a Criteria path. */
    private static final Pattern MENTION =
        Pattern.compile("\\br\\.(mrn|patientFullName)\\b(?!\\s*\\()|get\\(\"(mrn|patientFullName)\"\\)");

    /** What a guarded comparison carries, on its line or just above it. */
    private static final Pattern GUARD = Pattern.compile("columnReadable|mrnColumnReadable");

    /** How many lines above a mention its guard may stand (a condition broken over lines). */
    private static final int LOOK_BACK = 2;

    /**
     * The mentions that carry no guard, by file: the plain queries of a deployment with no index key,
     * and the projections that read the value.
     */
    private static final Map<String, Integer> UNGUARDED = Map.of(
        // plainFindByPatientMrn, plainFindByPatientMrnAndHospitalId
        "repository/AppointmentRepository.java", 2,
        // TERM_MATCH (plainFindAllWithFilters)
        "repository/BillingInvoiceRepository.java", 1,
        // findDeskRowsByHospitalId and findActiveNamesForHospital (projections), plainExistsByMrnAndHospitalId,
        // plainFindByMrnAndHospitalName, plainFindActiveByHospitalIdAndIdentifier (number and name)
        "repository/PatientHospitalRegistrationRepository.java", 6,
        // NAME_OR_MRN_MATCH and plainSearchPatientsExtended (query and count), plainFindByMrn,
        // findMrnForHospital (projection)
        "repository/PatientRepository.java", 5,
        // WORK_QUEUE_SEARCH_RECORD_NUMBER (the plain queue searches)
        "repository/PrescriptionRepository.java", 1,
        // patientIdsHoldingRecordNumber: the number it reads back to check, selected above its guarded comparison
        "repository/RegistrationMrnEntriesImpl.java", 1);

    private static Map<String, Integer> unguardedMentions() {
        Map<String, Integer> found = new TreeMap<>();
        for (String directory : List.of("repository", "specification")) {
            try (Stream<Path> files = Files.walk(MAIN.resolve(directory))) {
                files.filter(path -> path.toString().endsWith(".java")).forEach(path -> count(path, found));
            } catch (IOException ex) {
                throw new UncheckedIOException(ex);
            }
        }
        return found;
    }

    private static void count(Path file, Map<String, Integer> found) {
        List<String> lines;
        try {
            lines = Files.readAllLines(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        int unguarded = 0;
        for (int i = 0; i < lines.size(); i++) {
            if (MENTION.matcher(lines.get(i)).find() && !guarded(lines, i)) {
                unguarded++;
            }
        }
        if (unguarded > 0) {
            found.put(MAIN.relativize(file).toString().replace('\\', '/'), unguarded);
        }
    }

    private static boolean guarded(List<String> lines, int at) {
        for (int i = Math.max(0, at - LOOK_BACK); i <= at; i++) {
            if (GUARD.matcher(lines.get(i)).find()) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("every comparison of the two columns is guarded, or is one of the listed plain queries and projections")
    void everyMentionIsGuardedOrListed() {
        assertThat(unguardedMentions())
            .as("A query compares the record number or the registration name without asking whether the"
                + " column can still be compared. Look the number up through RegistrationMrnIndex (and"
                + " compare the column only behind columnReadable), or, for a query kept for a deployment"
                + " with no index key or a projection, correct the count in UNGUARDED")
            .containsExactlyInAnyOrderEntriesOf(UNGUARDED);
    }

    @Test
    @DisplayName("the two columns are the ones the registration stores through the identifier converter")
    void theGuardCoversTheEncryptedRegistrationAttributes() throws NoSuchFieldException {
        for (String attribute : List.of("mrn", "patientFullName")) {
            Convert convert = PatientHospitalRegistration.class.getDeclaredField(attribute).getAnnotation(Convert.class);
            assertThat(convert).as(attribute).isNotNull();
            assertThat(convert.converter()).as(attribute).isEqualTo(EncryptedIdentifierConverter.class);
        }
        assertThat(PatientHospitalRegistration.class.getDeclaredField("mrnBidx").getAnnotation(Convert.class))
            .as("the entry is one-way already").isNull();
    }

    @Test
    @DisplayName("the guard tells a guarded comparison from an unguarded one")
    void theScanSeesWhatItShould() {
        assertThat(MENTION.matcher("AND (r.mrnBidx IN :entries OR (:columnReadable = true AND r.mrn = :mrn))").find())
            .isTrue();
        assertThat(MENTION.matcher("WHERE r.mrnBidx IN :entries").find()).as("the entry is not the column").isFalse();
        assertThat(MENTION.matcher("cb.like(cb.lower(r.get(\"mrn\")), localLike)").find()).isTrue();
        assertThat(MENTION.matcher("LOWER(COALESCE(r.patientFullName, ''))").find()).isTrue();
        assertThat(MENTION.matcher("terms.mrn(), lookup.mrn()").find()).as("an accessor is not a query").isFalse();
        assertThat(guarded(List.of("if (columnReadable) {", "  conditions.add(\"r.mrn = :mrn\");"), 1)).isTrue();
        assertThat(guarded(List.of("WHERE r.mrn = :mrn"), 0)).isFalse();
    }
}
