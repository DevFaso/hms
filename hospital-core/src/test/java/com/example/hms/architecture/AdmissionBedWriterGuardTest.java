package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R101-04 (r101): bed days are billed from the dated periods a stay held a bed
 * ({@code clinical.admission_bed_stays}, V680), and {@code BedAssignmentService} writes those
 * periods whenever a stay takes or leaves a bed. A new place that sets an admission's bed or typed
 * room without going through it would hold a bed billing never sees (or bill one the patient left).
 *
 * <p>Guard: {@code setBed(} and {@code setRoomBed(} are called only in the files listed here. The
 * admission service writes the typed room and then calls {@code followTypedRoom}; the other two set
 * a DTO field of the same name.
 */
class AdmissionBedWriterGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    private static final Pattern BED_WRITE = Pattern.compile("\\.set(Bed|RoomBed)\\(");

    private static final Set<String> KNOWN = Set.of(
        "service/BedAssignmentService.java",
        "service/impl/AdmissionServiceImpl.java",
        // DTO fields, not the admission.
        "mapper/AdmissionMapper.java",
        "service/impl/NurseDashboardServiceImpl.java");

    @Test
    void onlyTheBedServiceAndTheAdmissionServiceWriteAStaysBed() throws IOException {
        List<String> strangers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String relative = MAIN.relativize(file).toString().replace('\\', '/');
                if (KNOWN.contains(relative)) {
                    continue;
                }
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                if (BED_WRITE.matcher(source).find()) {
                    strangers.add(relative);
                }
            }
        }
        assertThat(strangers)
            .as("a stay's bed or typed room is written through BedAssignmentService, which records the "
                + "period billing counts bed days from (R101-04)")
            .isEmpty();
    }

    @Test
    void theAdmissionServiceTellsTheBedServiceAboutEveryTypedRoom() throws IOException {
        String source = SourceScan.stripComments(Files.readString(
            MAIN.resolve("service/impl/AdmissionServiceImpl.java"), StandardCharsets.UTF_8));
        long typedRoomWrites = source.split("applyRoomBed\\(admission,", -1).length - 1
            + source.split("admission\\.setRoomBed\\(request", -1).length - 1;
        long followed = source.split("bedAssignmentService\\.followTypedRoom\\(", -1).length - 1;

        assertThat(typedRoomWrites).isEqualTo(2);
        assertThat(followed).as("each write of the typed room is followed by followTypedRoom").isEqualTo(2);
    }
}
