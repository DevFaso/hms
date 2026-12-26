package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Owner decision 2026-12-12 (one consultation fee per admission episode, #1683). The class this guards: the members
 * of an admission's episode assembled differently depending on who asks (a visit the admission ended saw only the
 * linked visits, the stay also saw the emergency visit found by the fallback, so the episode was billed twice).
 *
 * <p>The members are assembled in ONE place, {@code ConsultationFeeDecision#episodeMembers}. The reads that find
 * members (the stay's own visits, the visits the admission ended, the emergency visits that led to the stay) appear
 * nowhere else in the main code, except where each read is defined and the emergency rule's own billed check.
 */
@DisplayName("The members of an admission's episode are assembled in one place (#1683)")
class EpisodeMemberSetGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** A read that finds members of an admission's episode. */
    private static final Pattern MEMBER_READ = Pattern.compile(
        "\\b(findByLedToAdmissionIdAndHospital_Id|findByAdmissionIdAndHospital_Id|visitsThatLedToTheStay"
            + "|findDeskVisitsClosedBetween)\\s*\\(");

    /** Where each read may appear: the one assembly, the reads' own declarations, and the emergency billed check. */
    private static final Map<String, Integer> ALLOWED = Map.of(
        "service/billing/ConsultationFeeDecision.java", 4,
        "repository/EncounterRepository.java", 3,
        "service/billing/EmergencyEpisodeConsultation.java", 2);

    @Test
    @DisplayName("no other code reads the members of an episode")
    void membersAreReadOnlyByTheOneAssembly() throws IOException {
        Map<String, Integer> found = new TreeMap<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String code = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher m = MEMBER_READ.matcher(code);
                int count = 0;
                while (m.find()) {
                    count++;
                }
                if (count > 0) {
                    found.put(MAIN.relativize(file).toString().replace('\\', '/'), count);
                }
            }
        }
        assertThat(found).as("files that read the members of an admission's episode (only "
            + "ConsultationFeeDecision#episodeMembers assembles them)").isEqualTo(new TreeMap<>(ALLOWED));
    }

    @Test
    @DisplayName("in the decision, every member read is inside episodeMembers")
    void theDecisionReadsMembersOnlyInTheAssembly() throws IOException {
        String code = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/billing/ConsultationFeeDecision.java"), StandardCharsets.UTF_8));
        int start = code.indexOf("List<Member> episodeMembers(");
        assertThat(start).as("the one assembly exists").isPositive();
        int end = code.indexOf("\n    }\n", start);
        String assembly = code.substring(start, end);
        String outside = code.substring(0, start) + code.substring(end);
        assertThat(MEMBER_READ.matcher(assembly).results().count()).isEqualTo(4);
        assertThat(MEMBER_READ.matcher(outside).find()).as("a member read outside episodeMembers").isFalse();
    }
}
