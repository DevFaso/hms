package com.example.hms.repository;

import com.example.hms.enums.LaborStatus;
import com.example.hms.payload.dto.StayLeftInLabourDTO;
import com.example.hms.service.support.OpenStayRule;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Review of #1800: where a labour is now, as a table of transfer chains. The same table is read on H2 through the
 * entities ({@code OpenStayAfterLabourTransferTest}) and on PostgreSQL through the migrated schema
 * ({@code OpenStayPerHospitalPostgresIT}): each test only says how a hospital, a stay and an episode are stored.
 *
 * <p>Each case states, for every hospital A to D and a stranger X, what an admission there is answered
 * ({@code YES}, {@code OPEN_HERE}, {@code OPEN_ELSEWHERE}), and which hospitals read one of their own open stays
 * as left in labour and still to be closed.
 */
final class LabourChainTable {

    static final String YES = "YES";
    static final String HERE = OpenStayRule.Refusal.OPEN_HERE.name();
    static final String ELSEWHERE = OpenStayRule.Refusal.OPEN_ELSEWHERE.name();
    private static final List<String> HOSPITALS = List.of("A", "B", "C", "D", "X");

    /** How a test stores the rows. Times are whole seconds, so both databases keep them exactly. */
    interface World {
        UUID hospital(String name);

        void stay(UUID hospital, LocalDateTime admittedAt);

        UUID episode(UUID hospital, LaborStatus status, LocalDateTime admittedAt, LocalDateTime leftAt, UUID handedTo,
                     UUID continues);
    }

    /** One chain being written: hospitals by letter, hours counted back from now. */
    static final class Chain {
        private final World world;
        private final Map<String, UUID> hospitals = new LinkedHashMap<>();
        private final LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);

        Chain(World world) {
            this.world = world;
            HOSPITALS.forEach(name -> hospitals.put(name, world.hospital(name)));
        }

        UUID id(String hospital) {
            return hospitals.get(hospital);
        }

        void stay(String hospital, int hoursAgo) {
            world.stay(id(hospital), now.minusHours(hoursAgo));
        }

        /** An episode at {@code hospital} that is still there: active, or closed there (a delivery). */
        UUID here(String hospital, LaborStatus status, int admittedHoursAgo, UUID continues) {
            return world.episode(id(hospital), status, now.minusHours(admittedHoursAgo), null, null, continues);
        }

        /** An episode at {@code hospital} that went on to {@code to}, with a handover. */
        UUID handedOn(String hospital, int admittedHoursAgo, int leftHoursAgo, String to, UUID continues) {
            return world.episode(id(hospital), LaborStatus.TRANSFERRED_OUT, now.minusHours(admittedHoursAgo),
                now.minusHours(leftHoursAgo), id(to), continues);
        }
    }

    /**
     * @param admit     hospital letter → the answer to an admission there
     * @param flaggedAt the hospitals that read an open stay of theirs as left in labour
     */
    record Case(String name, Consumer<Chain> rows, Map<String, String> admit, Set<String> flaggedAt) {
        @Override
        public String toString() {
            return name;
        }
    }

    private LabourChainTable() {
    }

    static List<Case> cases() {
        int day = 24;
        return List.of(
            new Case("A→B: B holds the labour", chain -> {
                chain.stay("A", 10);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                chain.here("B", LaborStatus.ACTIVE, 6, a);
            }, Map.of("A", HERE, "B", YES, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("A")),

            new Case("A→B→C: C holds it, B only passed it on", chain -> {
                chain.stay("A", 10);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                UUID b = chain.handedOn("B", 6, 4, "C", a);
                chain.here("C", LaborStatus.ACTIVE, 4, b);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", YES, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("A")),

            new Case("A→B→C→D: D holds it; B and C, which received it once, do not", chain -> {
                chain.stay("A", 10);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                UUID b = chain.handedOn("B", 6, 4, "C", a);
                UUID c = chain.handedOn("C", 4, 2, "D", b);
                chain.here("D", LaborStatus.ACTIVE, 2, c);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", ELSEWHERE, "D", YES, "X", ELSEWHERE), Set.of("A")),

            new Case("A→B→C with B's stay open too: both stays are left behind, C admits", chain -> {
                chain.stay("A", 10);
                chain.stay("B", 5);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                UUID b = chain.handedOn("B", 6, 4, "C", a);
                chain.here("C", LaborStatus.ACTIVE, 4, b);
            }, Map.of("A", HERE, "B", HERE, "C", YES, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("A", "B")),

            new Case("A→B→A, both stays open: she is back at A, whose stay is its own; B's is the one left", chain -> {
                chain.stay("A", 10);
                chain.stay("B", 5);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                UUID b = chain.handedOn("B", 6, 3, "A", a);
                chain.here("A", LaborStatus.ACTIVE, 3, b);
            }, Map.of("A", HERE, "B", HERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("B")),

            new Case("A→B→A, only A's stay open: the old departure no longer opens B", chain -> {
                chain.stay("A", 10);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                UUID b = chain.handedOn("B", 6, 3, "A", a);
                chain.here("A", LaborStatus.ACTIVE, 3, b);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of()),

            new Case("A→B→A, only B's stay open: A, where she is, admits her", chain -> {
                chain.stay("B", 5);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                UUID b = chain.handedOn("B", 6, 3, "A", a);
                chain.here("A", LaborStatus.ACTIVE, 3, b);
            }, Map.of("A", YES, "B", HERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("B")),

            new Case("A→B, then B closes the episode by the delivery: B admits as before, A still has its stay to close",
                chain -> {
                    chain.stay("A", 10);
                    UUID a = chain.handedOn("A", 9, 6, "B", null);
                    chain.here("B", LaborStatus.DELIVERED, 6, a);
                }, Map.of("A", HERE, "B", YES, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("A")),

            new Case("A→B delivered, B's stay open: an ordinary stay at B, never flagged there", chain -> {
                chain.stay("A", 10);
                chain.stay("B", 5);
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                chain.here("B", LaborStatus.DELIVERED, 6, a);
            }, Map.of("A", HERE, "B", HERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of("A")),

            new Case("an earlier pregnancy's A→B, then a new stay at A: the old chain opens nothing", chain -> {
                UUID a = chain.handedOn("A", 400 * day, 399 * day, "B", null);
                chain.here("B", LaborStatus.DELIVERED, 399 * day, a);
                chain.stay("A", 10);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of()),

            new Case("a stay at A never closed since an old A→B, and a new labour at A now: she is at A", chain -> {
                chain.stay("A", 500 * day);
                UUID a = chain.handedOn("A", 400 * day, 399 * day, "B", null);
                chain.here("B", LaborStatus.DELIVERED, 399 * day, a);
                chain.here("A", LaborStatus.ACTIVE, 3, null);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of()),

            new Case("an old A→B→C, then a new chain A→D from a new stay: only D", chain -> {
                UUID a = chain.handedOn("A", 400 * day, 399 * day, "B", null);
                UUID b = chain.handedOn("B", 399 * day, 398 * day, "C", a);
                chain.here("C", LaborStatus.DELIVERED, 398 * day, b);
                chain.stay("A", 10);
                UUID again = chain.handedOn("A", 9, 6, "D", null);
                chain.here("D", LaborStatus.ACTIVE, 6, again);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", ELSEWHERE, "D", YES, "X", ELSEWHERE), Set.of("A")),

            new Case("in labour at A, never transferred: one open stay is the rule", chain -> {
                chain.stay("A", 10);
                chain.here("A", LaborStatus.ACTIVE, 9, null);
            }, Map.of("A", HERE, "B", ELSEWHERE, "C", ELSEWHERE, "D", ELSEWHERE, "X", ELSEWHERE), Set.of()),

            new Case("no open stay anywhere: every hospital admits", chain -> {
                UUID a = chain.handedOn("A", 9, 6, "B", null);
                chain.here("B", LaborStatus.ACTIVE, 6, a);
            }, Map.of("A", YES, "B", YES, "C", YES, "D", YES, "X", YES), Set.of()));
    }

    /** Writes the case through {@code world}, then reads every hospital's two answers. */
    static void check(Case scenario, World world, AdmissionRepository admissions, UUID patient) {
        Chain chain = new Chain(world);
        scenario.rows().accept(chain);

        assertThat(scenario.admit().keySet()).as("the case answers for every hospital").containsExactlyInAnyOrderElementsOf(HOSPITALS);
        Map<String, String> admit = new LinkedHashMap<>();
        Set<String> flagged = new TreeSet<>();
        for (String hospital : HOSPITALS) {
            admit.put(hospital, OpenStayRule.refusal(admissions, patient, chain.id(hospital)).map(Enum::name).orElse(YES));
            List<StayLeftInLabourDTO> left = OpenStayRule.leftInLabourAt(admissions, chain.id(hospital), patient);
            assertThat(left).as("one row per stay at " + hospital).hasSizeLessThanOrEqualTo(1);
            if (!left.isEmpty()) {
                flagged.add(hospital);
            }
        }
        assertThat(admit).as(scenario.name() + ": an admission at each hospital")
            .containsExactlyInAnyOrderEntriesOf(scenario.admit());
        assertThat(flagged).as(scenario.name() + ": hospitals whose open stay is left in labour")
            .isEqualTo(new TreeSet<>(scenario.flaggedAt()));
    }
}
