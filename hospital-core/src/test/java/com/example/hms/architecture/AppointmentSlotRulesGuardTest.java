package com.example.hms.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * QA D937, D977, D978 guard: every booking path decides overlaps and patient
 * booking times with {@code AppointmentSlotRules}, so a cancelled booking can
 * never block a slot again on one path while another is fixed.
 */
class AppointmentSlotRulesGuardTest {

    private static final Path MAIN = Paths.get("src/main/java/com/example/hms");

    @Test
    void everyScheduleMutationReleasesLegacyIdentityAtTheEntityBoundary() throws IOException {
        String entity = com.example.hms.testsupport.SourceScan.stripComments(read(MAIN.resolve("model/Appointment.java")));
        for (String setter : List.of("setAppointmentDate", "setStartTime", "setStaff", "setDepartment", "setStatus")) {
            int at = entity.indexOf("void " + setter + "(");
            assertThat(at).as("Appointment.%s must protect every caller, including mapper and portal edits", setter)
                .isNotNegative();
            assertThat(enclosingMethod(entity, entity.indexOf('{', at) + 1))
                .as("Appointment.%s releases legacy retry identity", setter)
                .contains("releaseLegacyBookingIdentity()");
        }
        assertThat(entity).contains("if (!bookingRequestDurable)", "bookingRequestKey = null",
            "bookingRequestFingerprint = null");
        // All persistence writers are included, rather than just the two HTTP
        // handlers: a bulk schedule update would bypass the setter boundary.
        for (Path file : javaFiles()) {
            String source = com.example.hms.testsupport.SourceScan.stripComments(read(file));
            assertThat(source).as("%s must not bypass Appointment schedule setters", file)
                .doesNotContain("UPDATE clinical.appointments SET appointment_date", "UPDATE clinical.appointments SET start_time",
                    "update Appointment a set a.appointmentDate", "update Appointment a set a.startTime");
        }
    }

    @Test
    void bookingIdentityUniquenessLivesInARegisteredMigration() throws IOException {
        Path migrations = Paths.get("src/main/resources/db/migration");
        String sql = Files.readString(migrations.resolve("V320__appointment_booking_identity.sql"));
        assertThat(sql).contains("CREATE UNIQUE INDEX IF NOT EXISTS uq_appointment_booking_request",
            "ON clinical.appointments (booking_request_key)",
            "booking_request_durable OR status NOT IN ('CANCELLED', 'NO_SHOW')");
        assertThat(Files.readString(migrations.resolve("changelog.xml")))
            .contains("path=\"V320__appointment_booking_identity.sql\"");
        // Keep the partial index aligned with the existing slot-occupancy rule.
        for (com.example.hms.enums.AppointmentStatus status : com.example.hms.enums.AppointmentStatus.values()) {
            assertThat(status.holdsSlot()).isEqualTo(status != com.example.hms.enums.AppointmentStatus.CANCELLED
                && status != com.example.hms.enums.AppointmentStatus.NO_SHOW);
        }
    }

    @Test
    void everyNewAppointmentWriterHasAnIdempotencyBoundary() throws IOException {
        int publicBookingPaths = 0;
        for (Path file : javaFiles()) {
            String rel = MAIN.relativize(file).toString().replace('\\', '/');
            // Mapping is not persistence; the synthetic seeder is disabled outside dev.
            if (rel.startsWith("mapper/") || rel.startsWith("fhir/")
                    || rel.equals("bootstrap/DevSyntheticDataSeeder.java")) continue;
            String src = com.example.hms.testsupport.SourceScan.stripComments(read(file));
            for (String token : List.of("new Appointment(", "Appointment.builder(")) {
                for (int at = src.indexOf(token); at >= 0; at = src.indexOf(token, at + 1)) {
                    String body = enclosingMethod(src, at);
                    // These derived writes commit with an existing versioned parent whose
                    // one-way transition rejects retries; they do not accept a fresh booking intent.
                    boolean derived = (rel.equals("service/EncounterServiceImpl.java")
                            && body.contains("createFollowUpAppointmentFromCheckout("))
                        || (rel.equals("service/impl/GeneralReferralServiceImpl.java")
                            && body.contains("createAppointmentForReferral("))
                        || (rel.equals("service/scheduling/SlotInventoryServiceImpl.java")
                            && body.contains(" book("));
                    if (derived) continue;
                    // Review of #1788: a time already taken, handed to the overlap checks and never saved.
                    if (rel.equals("model/Appointment.java") && body.contains(" timeTaken(")) continue;
                    publicBookingPaths++;
                    assertThat(body).as(rel + " must replay before writing and stamp the persisted booking")
                        .contains("bookingIdentity.replay(appointmentRepository)", "bookingIdentity.stamp(appointment)",
                            "appointmentRepository.flush()");
                    // Review of #1732: the practitioner is checked again under the staff row's lock, the lock a
                    // deactivation takes, so a booking never lands on someone deactivated while it waited.
                    assertThat(body).as(rel + " must check the practitioner under the staff lock (QA r111 P3-01)")
                        .contains("requireUnderLock(staffRepository");
                    assertThat(body.indexOf("bookingIdentity.replay("))
                        .isLessThan(body.indexOf(token));
                }
            }
        }
        assertThat(publicBookingPaths).as("staff and patient public booking writers").isEqualTo(2);
    }

    /**
     * Whether {@code src} holds the hand-written interval-overlap idiom, in its
     * two spellings and with any argument ({@code a.isBefore(x) && y.isBefore(b)},
     * {@code !a.isAfter(LocalDateTime.of(d, t)) && !b.isAfter(c)}): an
     * isBefore/isAfter call, then in the same statement a {@code )} followed by
     * {@code &&}, then (after an optional {@code !}) a receiver chain that makes
     * another isBefore/isAfter call. A linear scan, not a backtracking regex.
     */
    static boolean hasOverlapIdiom(String src) {
        for (int i = nextComparison(src, 0); i >= 0; i = nextComparison(src, i + 1)) {
            int end = src.indexOf(';', i);
            if (end < 0) {
                end = src.length();
            }
            for (int j = src.indexOf("&&", i); j >= 0 && j < end; j = src.indexOf("&&", j + 2)) {
                if (closesACallBefore(src, i, j) && opensAComparison(src, j + 2)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int nextComparison(String src, int from) {
        int before = src.indexOf(".isBefore(", from);
        int after = src.indexOf(".isAfter(", from);
        if (before < 0) {
            return after;
        }
        return after < 0 ? before : Math.min(before, after);
    }

    /** The last non-blank character before {@code and} (and after {@code start}) is a ')'. */
    private static boolean closesACallBefore(String src, int start, int and) {
        int k = and - 1;
        while (k > start && Character.isWhitespace(src.charAt(k))) {
            k--;
        }
        return k > start && src.charAt(k) == ')';
    }

    /** After blanks and an optional '!', a run of [\\w.()] that contains an isBefore/isAfter call. */
    private static boolean opensAComparison(String src, int from) {
        int k = skipBlanks(src, from);
        if (k < src.length() && src.charAt(k) == '!') {
            k = skipBlanks(src, k + 1);
        }
        int start = k;
        while (k < src.length() && isReceiverChar(src.charAt(k))) {
            k++;
        }
        String run = src.substring(start, k);
        return run.contains(".isBefore(") || run.contains(".isAfter(");
    }

    private static int skipBlanks(String src, int from) {
        int k = from;
        while (k < src.length() && Character.isWhitespace(src.charAt(k))) {
            k++;
        }
        return k;
    }

    private static boolean isReceiverChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')
            || c == '_' || c == '.' || c == '(' || c == ')';
    }

    @Test
    void noAppointmentOverlapIsHandWrittenOutsideTheRules() throws IOException {
        for (Path f : javaFiles()) {
            String src = read(f);
            if (f.endsWith("AppointmentSlotRules.java") || !src.contains("Appointment")) {
                continue;
            }
            assertThat(hasOverlapIdiom(src))
                .as(f + " decides an appointment overlap by hand; use AppointmentSlotRules.overlapsHeldSlot")
                .isFalse();
        }
    }

    @Test
    void everyBookingPathUsesTheRules() {
        String staff = read(MAIN.resolve("service/AppointmentServiceImpl.java"));
        assertThat(count(staff, "AppointmentSlotRules.overlapsHeldSlot(")).as("staff create + edit")
            .isGreaterThanOrEqualTo(2);

        String portal = read(MAIN.resolve("service/impl/PatientPortalServiceImpl.java"));
        assertThat(count(portal, "AppointmentSlotRules.overlapsHeldSlot(")).as("portal book + reschedule")
            .isGreaterThanOrEqualTo(2);
        assertThat(count(portal, "AppointmentSlotRules.requirePatientBookable(")).as("portal book + reschedule")
            .isGreaterThanOrEqualTo(2);
        // QA D977: a moved appointment is booked at its new time, never parked in RESCHEDULED.
        assertThat(portal).doesNotContain("appointment.setStatus(AppointmentStatus.RESCHEDULED)");

        // The check-out follow-up placeholder books a time too (review round 4).
        String encounters = read(MAIN.resolve("service/EncounterServiceImpl.java"));
        assertThat(count(encounters, "AppointmentSlotRules.overlapsHeldSlot(")).as("check-out follow-up placeholder")
            .isGreaterThanOrEqualTo(1);
    }

    /**
     * QA D1013 (class guard): every method that gives a clinician's time to a
     * patient - builds a new appointment, or moves one to another date or
     * clinician - checks in its own body that the clinician is free, through
     * the shared rule. The slot inventory's {@code book} (an accepted waitlist
     * offer) and the referral's appointment had no check, and a clinician got
     * two patients at 09:20. The mappers only copy fields (their callers are
     * checked), the dev seeder writes fixtures, and the FHIR mapper builds
     * HAPI's own {@code Appointment}.
     */
    @Test
    void everyMethodThatBooksAClinicianChecksTheyAreFree() throws IOException {
        List<String> unchecked = new java.util.ArrayList<>();
        int seen = 0;
        for (Path f : javaFiles()) {
            String rel = MAIN.relativize(f).toString().replace('\\', '/');
            if (rel.startsWith("mapper/") || rel.startsWith("fhir/") || rel.startsWith("model/")
                    || rel.contains("/dto/") || rel.equals("bootstrap/DevSyntheticDataSeeder.java")) {
                continue;
            }
            String src = com.example.hms.testsupport.SourceScan.stripComments(read(f));
            List<String> checks = checksIn(src);
            for (String token : BOOKING_WRITES) {
                for (int at = src.indexOf(token); at >= 0; at = src.indexOf(token, at + 1)) {
                    if (token.equals(".setAppointmentDate(") && !rel.startsWith("service/")) {
                        continue;
                    }
                    seen++;
                    String body = enclosingMethod(src, at);
                    if (checks.stream().noneMatch(body::contains)) {
                        unchecked.add(rel + ":" + com.example.hms.testsupport.SourceScan.lineOf(src, at) + " " + token);
                    }
                }
            }
        }
        assertThat(seen).as("booking writes found").isGreaterThanOrEqualTo(7);
        assertThat(unchecked)
            .as("a method gives a clinician's time without checking they are free (QA D1013): "
                + "call AppointmentSlotRules.overlapsHeldSlot in it")
            .isEmpty();
    }

    /**
     * QA D1060 / D1063 (class guard): every method that gives a clinician's
     * time to a patient takes the visit's END from the slot rules
     * ({@code AppointmentSlotPolicy.endFor}, or the slot row itself) and
     * refuses a slot HELD for a waitlist offer ({@code requireNoLiveHold}, or
     * the slot's own {@code isOfferable}). The portal took the patient's end
     * time (a 12-hour self-booking), and the desk booked over a held slot.
     */
    @Test
    void everyMethodThatBooksAClinicianTakesTheSlotRules() throws IOException {
        List<String> missing = new java.util.ArrayList<>();
        int seen = 0;
        for (Path f : javaFiles()) {
            String rel = MAIN.relativize(f).toString().replace('\\', '/');
            if (rel.startsWith("mapper/") || rel.startsWith("fhir/") || rel.startsWith("model/")
                    || rel.contains("/dto/") || rel.equals("bootstrap/DevSyntheticDataSeeder.java")) {
                continue;
            }
            String src = com.example.hms.testsupport.SourceScan.stripComments(read(f));
            List<String> ends = checksIn(src, SLOT_LENGTH_CHECKS);
            List<String> holds = checksIn(src, SLOT_HOLD_CHECKS);
            for (String token : BOOKING_WRITES) {
                for (int at = src.indexOf(token); at >= 0; at = src.indexOf(token, at + 1)) {
                    if (token.equals(".setAppointmentDate(") && !rel.startsWith("service/")) {
                        continue;
                    }
                    seen++;
                    String body = enclosingMethod(src, at);
                    String site = rel + ":" + com.example.hms.testsupport.SourceScan.lineOf(src, at) + " " + token;
                    if (ends.stream().noneMatch(body::contains)) {
                        missing.add(site + " (end time not from the slot rules)");
                    }
                    if (holds.stream().noneMatch(body::contains)) {
                        missing.add(site + " (a slot held for a waitlist offer is not refused)");
                    }
                }
            }
        }
        assertThat(seen).as("booking writes found").isGreaterThanOrEqualTo(7);
        assertThat(missing)
            .as("a method books a clinician without the slot rules (QA D1060 / D1063): take the end from "
                + "AppointmentSlotPolicy.endFor and call AppointmentSlotPolicy.requireNoLiveHold")
            .isEmpty();
    }

    /**
     * QA D1429 (coordinator's decision): the two ways staff give a clinician's time at a chosen minute
     * (create, move) ask for the reason off the slots, and a patient on POST /appointments takes a slot.
     * The other booking writes choose no minute by hand: the slot writer books the slot row, the check-out
     * follow-up takes the first free published slot, a referral's time is the referring clinician's.
     */
    @Test
    void aStaffBookingOffTheSlotsNeedsItsReasonAndAPatientTakesASlot() {
        String staff = com.example.hms.testsupport.SourceScan.stripComments(read(MAIN.resolve("service/AppointmentServiceImpl.java")));
        assertThat(count(staff, "slotPolicy.overbookReasonOffSlot(")).as("staff create + move").isEqualTo(2);
        assertThat(count(staff, "slotPolicy.requirePublishedFreeSlot(")).as("a patient on POST /appointments").isEqualTo(1);
        String portal = com.example.hms.testsupport.SourceScan.stripComments(read(MAIN.resolve("service/impl/PatientPortalServiceImpl.java")));
        assertThat(count(portal, "slotPolicy.requirePublishedFreeSlot(")).as("portal book + reschedule").isGreaterThanOrEqualTo(2);
        assertThat(portal).doesNotContain("overbookReasonOffSlot");
    }

    /**
     * QA D1073 (class guard): every method that creates an appointment names
     * who booked it. The slot inventory (a slot or an accepted waitlist offer),
     * the referral and the check-out follow-up wrote no creator, so the list
     * showed nobody where a desk booking shows the receptionist.
     */
    @Test
    void everyMethodThatCreatesAnAppointmentNamesItsCreator() throws IOException {
        List<String> anonymous = new java.util.ArrayList<>();
        int seen = 0;
        for (Path f : javaFiles()) {
            String rel = MAIN.relativize(f).toString().replace('\\', '/');
            if (rel.startsWith("mapper/") || rel.startsWith("fhir/") || rel.startsWith("model/")
                    || rel.contains("/dto/") || rel.equals("bootstrap/DevSyntheticDataSeeder.java")) {
                continue;
            }
            String src = com.example.hms.testsupport.SourceScan.stripComments(read(f));
            for (String token : List.of("Appointment.builder()", "new Appointment()")) {
                for (int at = src.indexOf(token); at >= 0; at = src.indexOf(token, at + 1)) {
                    seen++;
                    String body = enclosingMethod(src, at);
                    if (!body.contains(".createdBy(") && !body.contains(".setCreatedBy(")) {
                        anonymous.add(rel + ":" + com.example.hms.testsupport.SourceScan.lineOf(src, at));
                    }
                }
            }
        }
        assertThat(seen).as("appointment creations found").isGreaterThanOrEqualTo(5);
        assertThat(anonymous).as("an appointment created without its creator (QA D1073)").isEmpty();
    }

    /**
     * QA D1093 (class guard): every write a PATIENT may make that gives them a
     * clinician's time (a booking, a reschedule, from the portal or any other
     * patient endpoint) takes exactly one published, free slot:
     * {@code AppointmentSlotPolicy.requirePublishedFreeSlot}, or the slot
     * inventory's own {@code book}. The scan starts from the controllers:
     * every POST/PUT/PATCH handler whose {@code @PreAuthorize} admits
     * ROLE_PATIENT, the service methods it calls, and (to a fixpoint) the
     * same-file helpers those call. Any of those that builds or moves an
     * appointment without the published-slot check fails. The portal's time
     * input took any minute between 07:00 and 19:00, any day.
     */
    @Test
    void everyPatientBookingPathTakesAPublishedSlot() throws IOException {
        java.util.Set<String> patientCalls = new java.util.TreeSet<>();
        java.util.regex.Pattern handler = java.util.regex.Pattern.compile(
            "@(Post|Put|Patch)Mapping");
        java.util.regex.Pattern serviceCall = java.util.regex.Pattern.compile("\\b\\w*[Ss]ervice\\.(\\w+)\\(");
        for (Path f : javaFiles()) {
            String rel = MAIN.relativize(f).toString().replace('\\', '/');
            if (!rel.startsWith("controller/")) {
                continue;
            }
            String src = com.example.hms.testsupport.SourceScan.stripComments(read(f));
            java.util.regex.Matcher m = handler.matcher(src);
            while (m.find()) {
                int open = src.indexOf('{', m.end());
                String head = src.substring(Math.max(0, m.start() - 400), open);
                String annotations = head.substring(Math.max(0, head.lastIndexOf('}')));
                if (!annotations.contains("@PreAuthorize(")
                        || !(annotations.contains("ROLE_PATIENT") || annotations.contains("'PATIENT'"))) {
                    continue;
                }
                String body = src.substring(open, com.example.hms.testsupport.SourceScan.closingBrace(src, open));
                java.util.regex.Matcher c = serviceCall.matcher(body);
                while (c.find()) {
                    patientCalls.add(c.group(1) + "(");
                }
            }
        }
        assertThat(patientCalls).as("patient write handlers found").contains("scheduleMyAppointment(",
            "rescheduleMyAppointment(");

        List<String> unchecked = new java.util.ArrayList<>();
        int bookingPaths = 0;
        for (Path f : javaFiles()) {
            String rel = MAIN.relativize(f).toString().replace('\\', '/');
            if (!rel.startsWith("service/")) {
                continue;
            }
            String src = com.example.hms.testsupport.SourceScan.stripComments(read(f));
            List<String> writers = checksIn(src, BOOKING_WRITES);
            List<String> published = checksIn(src, PUBLISHED_SLOT_CHECKS);
            for (String call : patientCalls) {
                for (int at = src.indexOf(" " + call); at >= 0; at = src.indexOf(" " + call, at + 1)) {
                    int open = com.example.hms.testsupport.SourceScan.indexOfOutsideLiterals(src, '{', at);
                    int semi = com.example.hms.testsupport.SourceScan.indexOfOutsideLiterals(src, ';', at);
                    String header = src.substring(src.lastIndexOf('\n', at) + 1, at);
                    if (open < 0 || (semi >= 0 && semi < open) || !header.startsWith("    public ")) {
                        continue;
                    }
                    String body = src.substring(open, com.example.hms.testsupport.SourceScan.closingBrace(src, open));
                    if (writers.stream().noneMatch(body::contains)) {
                        continue;
                    }
                    bookingPaths++;
                    if (published.stream().noneMatch(body::contains)) {
                        unchecked.add(rel + ":" + com.example.hms.testsupport.SourceScan.lineOf(src, at) + " " + call);
                    }
                }
            }
        }
        assertThat(bookingPaths).as("patient booking paths found (book + reschedule)").isGreaterThanOrEqualTo(2);
        assertThat(unchecked)
            .as("a patient books or moves a visit off the published slots (QA D1093): call "
                + "AppointmentSlotPolicy.requirePublishedFreeSlot in it")
            .isEmpty();
    }

    @Test
    void thePublishedSlotScanSeesAFreeTimeBooking() {
        String src = """
            class X {
                public Appointment scheduleMine(Request r) {
                    Appointment a = new Appointment();
                    a.setEndTime(slotPolicy.endFor(id, r.getDate(), r.getStartTime()));
                    return a;
                }
            }
            """;
        String body = enclosingMethod(src, src.indexOf("new Appointment()"));
        assertThat(checksIn(src, BOOKING_WRITES).stream().anyMatch(body::contains)).isTrue();
        assertThat(checksIn(src, PUBLISHED_SLOT_CHECKS).stream().noneMatch(body::contains)).isTrue();
    }

    private static final List<String> PUBLISHED_SLOT_CHECKS =
        List.of("slotPolicy.requirePublishedFreeSlot(", "slotInventoryService.book(");

    @Test
    void theSlotRuleScanSeesAClientEndTime() {
        String src = """
            class X {
                public Appointment book(Request r) {
                    Appointment a = new Appointment();
                    a.setEndTime(r.getEndTime());
                    return a;
                }
            }
            """;
        String body = enclosingMethod(src, src.indexOf("new Appointment()"));
        assertThat(checksIn(src, SLOT_LENGTH_CHECKS).stream().noneMatch(body::contains)).isTrue();
        assertThat(checksIn(src, SLOT_HOLD_CHECKS).stream().noneMatch(body::contains)).isTrue();
    }

    private static final List<String> SLOT_LENGTH_CHECKS = List.of("slotPolicy.endFor(", "slot.getEndAt()");

    private static final List<String> SLOT_HOLD_CHECKS = List.of("slotPolicy.requireNoLiveHold(", ".isOfferable(");

    @Test
    void theBookingScanSeesAnUncheckedBuilder() {
        String src = """
            class X {
                public Appointment book(UUID id) {
                    return repo.save(Appointment.builder().build());
                }
            }
            """;
        String body = enclosingMethod(src, src.indexOf("Appointment.builder()"));
        assertThat(body).contains("public Appointment book");
        assertThat(CLINICIAN_FREE_CHECKS.stream().noneMatch(body::contains)).isTrue();
    }

    private static final List<String> BOOKING_WRITES = List.of(
        "Appointment.builder()", "new Appointment()", ".setAppointmentDate(", "updateAppointmentFromDto(");

    private static final List<String> CLINICIAN_FREE_CHECKS = List.of("AppointmentSlotRules.overlapsHeldSlot(");

    /**
     * The shared rule, plus every method of the same file whose own body calls
     * it (a helper such as {@code requireClinicianFree} or
     * {@code freeFollowUpSlot}): calling one of those is the check too.
     */
    static List<String> checksIn(String src) {
        return checksIn(src, CLINICIAN_FREE_CHECKS);
    }

    /** {@link #checksIn(String)} for any set of base checks. */
    static List<String> checksIn(String src, List<String> base) {
        List<String> out = new java.util.ArrayList<>(base);
        java.util.Map<String, String> bodies = new java.util.LinkedHashMap<>();
        java.util.regex.Matcher header = java.util.regex.Pattern.compile("(?m)^    [a-zA-Z][^\\n(]*\\(").matcher(src);
        while (header.find()) {
            int open = com.example.hms.testsupport.SourceScan.indexOfOutsideLiterals(src, '{', header.end());
            int semi = com.example.hms.testsupport.SourceScan.indexOfOutsideLiterals(src, ';', header.end());
            if (open < 0 || (semi >= 0 && semi < open)) {
                continue;
            }
            String head = src.substring(header.start(), header.end() - 1).trim();
            bodies.merge(head.substring(head.lastIndexOf(' ') + 1) + "(",
                src.substring(open, com.example.hms.testsupport.SourceScan.closingBrace(src, open)), String::concat);
        }
        // To a fixpoint: a helper that calls a helper that calls the rule is a check too.
        boolean grew = true;
        while (grew) {
            grew = false;
            for (java.util.Map.Entry<String, String> m : bodies.entrySet()) {
                if (!out.contains(m.getKey()) && out.stream().anyMatch(m.getValue()::contains)) {
                    out.add(m.getKey());
                    grew = true;
                }
            }
        }
        return out;
    }

    /**
     * The first identifier of {@code text} followed by a "(" (spaces allowed),
     * or "?". Sonar S8786 (round 30): the regex {@code (\w++)\s*+\(} run with
     * {@code find()} retried from every character of a long word; this scan
     * reads each character once and returns exactly what that regex found (the
     * leftmost match always starts at the start of a word).
     */
    static String firstCalledName(String text) {
        int i = 0;
        int n = text.length();
        while (i < n) {
            if (!isWordChar(text.charAt(i))) {
                i++;
                continue;
            }
            int start = i;
            while (i < n && isWordChar(text.charAt(i))) {
                i++;
            }
            int j = i;
            while (j < n && isRegexSpace(text.charAt(j))) {
                j++;
            }
            if (j < n && text.charAt(j) == '(') {
                return text.substring(start, i);
            }
        }
        return "?";
    }

    /** Java regex {@code \w}: an ASCII letter, digit or underscore. */
    static boolean isWordChar(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '_';
    }

    /** Java regex {@code \s}: space, tab, newline, vertical tab, form feed, carriage return. */
    static boolean isRegexSpace(char c) {
        return c == ' ' || c == 0x09 || c == 0x0A || c == 0x0B || c == 0x0C || c == 0x0D;
    }

    /** The body of the method (4-space indented member) around {@code index}. Sonar S8491 (round 31): moved onto it. */
    static String enclosingMethod(String src, int index) {
        java.util.regex.Matcher header = java.util.regex.Pattern.compile(
            "(?m)^    [a-zA-Z][^\\n(]*\\(")
            .matcher(src);
        int bestStart = -1;
        int bestEnd = -1;
        while (header.find() && header.start() < index) {
            int open = com.example.hms.testsupport.SourceScan.indexOfOutsideLiterals(src, '{', header.end());
            int semi = com.example.hms.testsupport.SourceScan.indexOfOutsideLiterals(src, ';', header.end());
            if (open < 0 || (semi >= 0 && semi < open)) {
                continue;
            }
            int close = com.example.hms.testsupport.SourceScan.closingBrace(src, open);
            if (close > index) {
                bestStart = header.start();
                bestEnd = close;
            }
        }
        assertThat(bestStart).as("no method encloses offset %d", index).isNotNegative();
        return src.substring(bestStart, bestEnd);
    }

    @Test
    void everyPatientBookingCheckReadsTheHospitalsClock() throws IOException {
        // QA D978 (review round 8): "in the past" is judged at the hospital,
        // never on the server's zone, wherever requirePatientBookable is called.
        int calls = 0;
        for (Path f : javaFiles()) {
            if (f.endsWith("AppointmentSlotRules.java")) {
                continue;
            }
            String src = read(f);
            for (int at = src.indexOf("requirePatientBookable("); at >= 0;
                    at = src.indexOf("requirePatientBookable(", at + 1)) {
                String call = src.substring(at, src.indexOf(';', at));
                assertThat(call).as(f + ": " + call).doesNotContain("systemDefault").doesNotContain("now()")
                    .contains("nowAt(");
                calls++;
            }
        }
        assertThat(calls).as("portal book + reschedule").isGreaterThanOrEqualTo(2);
    }

    private static int count(String src, String needle) {
        int n = 0;
        for (int at = src.indexOf(needle); at >= 0; at = src.indexOf(needle, at + 1)) {
            n++;
        }
        return n;
    }

    private static List<Path> javaFiles() throws IOException {
        try (Stream<Path> files = Files.walk(MAIN)) {
            return files.filter(f -> f.toString().endsWith(".java")).toList();
        }
    }

    private static String read(Path f) {
        try {
            return Files.readString(f, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
