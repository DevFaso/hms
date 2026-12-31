package com.example.hms.service.billing;

import com.example.hms.enums.EncounterType;
import com.example.hms.enums.PriceListSystemKey;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R127-A-01, the whole class: a stay moved to the bed of the observation ward was billed the emergency night
 * consultation instead of the general one, because the stay's visit follows the patient to the department of each
 * bed and the consultation tariff was read from that department.
 *
 * <p>The rule: a consultation is priced where and when it was held. A transfer moves the visit
 * ({@link Encounter#transferredTo}) and never its price, in either direction; the line's cover and copay are read from
 * the tariff, so they hold with it. Three guards:
 * <ol>
 *   <li>for every kind of visit and every pair of departments that price differently, any chain of transfers leaves
 *       the tariff keys as they were;</li>
 *   <li>nothing under {@code service/billing} reads a visit's current department: a new price rule there must ask
 *       {@link Encounter#consultationDepartment()};</li>
 *   <li>the code that moves a stay's visit moves it as a transfer, never by writing the department.</li>
 * </ol>
 */
@DisplayName("A transfer never re-prices the consultation")
class TransferKeepsConsultationPriceGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");

    /** One department per tariff family, and two that price as the general consultation. */
    private static final List<String[]> DEPARTMENTS = List.of(
        new String[] {"Urgences et observation", "URG"},
        new String[] {"Médecine générale", "MG"},
        new String[] {"Pédiatrie", "PED"},
        new String[] {"Gynécologie-obstétrique", "GYN"},
        new String[] {"Chirurgie générale", "CHIR"},
        new String[] {"Médecine interne", "MED"},
        new String[] {"Consultation prénatale", "CPN"},
        new String[] {"Maternité", "CPON"},
        new String[] {"Cardiologie", "CARDIO"});

    /** A Friday morning, a Friday night and a Sunday: the hour is the arrival's and no move changes it either. */
    private static final List<LocalDateTime> HOURS = List.of(LocalDateTime.of(2026, 11, 27, 10, 0),
        LocalDateTime.of(2026, 11, 27, 23, 30), LocalDateTime.of(2026, 11, 29, 11, 0));

    private static Department department(String[] named) {
        Department department = new Department();
        department.setId(UUID.nameUUIDFromBytes(named[1].getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        department.setName(named[0]);
        department.setCode(named[1]);
        return department;
    }

    private static Encounter visit(EncounterType type, Department heldIn) {
        Encounter visit = new Encounter();
        visit.setEncounterType(type);
        visit.setDepartment(heldIn);
        return visit;
    }

    @Test
    @DisplayName("the QA case: admitted in general medicine at night, moved to the observation bed, billed the general consultation")
    void theQaCase() {
        Department general = department(DEPARTMENTS.get(1));
        Department observation = department(DEPARTMENTS.get(0));
        LocalDateTime night = HOURS.get(1);
        Encounter stay = visit(EncounterType.INPATIENT, general);
        assertThat(ConsultationTariffContext.keysFor(stay, night)).containsExactly(PriceListSystemKey.CONSULTATION_DEFAULT);

        assertThat(stay.transferredTo(observation)).isTrue();

        assertThat(stay.getDepartment()).as("the worklists follow the patient").isSameAs(observation);
        assertThat(ConsultationTariffContext.keysFor(stay, night)).containsExactly(PriceListSystemKey.CONSULTATION_DEFAULT);
    }

    @Test
    @DisplayName("the other direction: seen in the emergency department, moved to a ward, still an emergency consultation")
    void anEmergencyConsultationStaysOne() {
        Encounter stay = visit(EncounterType.INPATIENT, department(DEPARTMENTS.get(0)));

        stay.transferredTo(department(DEPARTMENTS.get(1)));

        assertThat(ConsultationTariffContext.keysFor(stay, HOURS.get(1))).containsExactly(
            PriceListSystemKey.CONSULTATION_EMERGENCY_NIGHT, PriceListSystemKey.CONSULTATION_EMERGENCY,
            PriceListSystemKey.CONSULTATION_DEFAULT);
    }

    @Test
    @DisplayName("every kind of visit, every pair of departments, every hour: one move, a second, and the way back")
    void noChainOfTransfersChangesTheKeys() {
        Set<List<PriceListSystemKey>> seen = new LinkedHashSet<>();
        for (EncounterType type : EncounterType.values()) {
            for (String[] from : DEPARTMENTS) {
                for (String[] to : DEPARTMENTS) {
                    for (LocalDateTime hour : HOURS) {
                        Encounter visit = visit(type, department(from));
                        List<PriceListSystemKey> held = ConsultationTariffContext.keysFor(visit, hour);
                        seen.add(held);
                        String moved = type + ", " + from[0] + " -> " + to[0] + " at " + hour;

                        visit.transferredTo(department(to));
                        assertThat(ConsultationTariffContext.keysFor(visit, hour)).as(moved).isEqualTo(held);
                        visit.transferredTo(department(DEPARTMENTS.get(8)));
                        assertThat(ConsultationTariffContext.keysFor(visit, hour)).as(moved + ", then on").isEqualTo(held);
                        visit.transferredTo(department(from));
                        assertThat(ConsultationTariffContext.keysFor(visit, hour)).as(moved + ", then back").isEqualTo(held);
                        assertThat(visit.consultationDepartment().getId()).isEqualTo(department(from).getId());
                    }
                }
            }
        }
        // The guard is not vacuous: the departments above do price differently.
        assertThat(seen).hasSizeGreaterThan(DEPARTMENTS.size());
    }

    @Test
    @DisplayName("a move to the department the visit is already in is no transfer, and a visit opened with no department is held in its first")
    void theEdges() {
        Department general = department(DEPARTMENTS.get(1));
        Encounter visit = visit(EncounterType.INPATIENT, general);
        assertThat(visit.transferredTo(department(DEPARTMENTS.get(1)))).isFalse();
        assertThat(visit.transferredTo(null)).isFalse();
        assertThat(visit.getOriginDepartment()).isNull();

        Encounter bare = visit(EncounterType.INPATIENT, null);
        bare.transferredTo(general);
        bare.transferredTo(department(DEPARTMENTS.get(0)));
        assertThat(bare.consultationDepartment()).isSameAs(general);
    }

    @Test
    @DisplayName("no price rule reads a visit's current department")
    void billingNeverReadsTheCurrentDepartment() throws IOException {
        // CheckInTariff builds a visit that does not exist yet from its appointment: nothing has moved it.
        Set<String> allowed = Set.of("CheckInTariff.java");
        List<String> readers = new ArrayList<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve("service/billing"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                if (!allowed.contains(file.getFileName().toString())
                    && Files.readString(file).contains(".getDepartment()")) {
                    readers.add(file.getFileName().toString());
                }
            }
        }
        assertThat(readers)
            .as("a price read from a department asks Encounter#consultationDepartment(): the current one follows the bed")
            .isEmpty();
    }

    @Test
    @DisplayName("the stay's visit is moved as a transfer, never by writing its department")
    void theStayMovesItsVisitAsATransfer() throws IOException {
        String stay = Files.readString(MAIN.resolve("service/AdmissionStayEncounterService.java"));
        assertThat(stay).contains(".transferredTo(");
        // Opening the stay's visit names its department in the builder; nothing writes it afterwards.
        assertThat(Pattern.compile("\\.setDepartment\\(").matcher(stay).find())
            .as("AdmissionStayEncounterService must move the visit with Encounter#transferredTo").isFalse();
    }
}
