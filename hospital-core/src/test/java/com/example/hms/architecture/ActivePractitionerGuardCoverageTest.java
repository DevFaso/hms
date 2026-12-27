package com.example.hms.architecture;

import com.example.hms.testsupport.SourceScan;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA r111 P3-01/P3-02: a staff member who was deactivated could still be booked, given a weekly template, a shift,
 * an on-call slot or a referral, because each write checked only that the staff member belonged to the hospital.
 *
 * <p>Every write endpoint whose request body names a practitioner is listed here, found by scanning the request
 * classes for a practitioner field. It is in {@link #REFUSED}, whose service method must call
 * {@code ActivePractitionerGuard}, or in {@link #NOT_AN_ASSIGNMENT} with the reason the field gives nobody new work.
 * A new endpoint, or a new practitioner field on an existing request, fails until somebody decides.
 */
@DisplayName("Every endpoint that assigns a practitioner refuses one who is no longer active")
class ActivePractitionerGuardCoverageTest {

    private static final Path CONTROLLERS = Path.of("src/main/java/com/example/hms/controller");
    private static final Path SERVICES = Path.of("src/main/java/com/example/hms/service");
    private static final Path PAYLOADS = Path.of("src/main/java/com/example/hms/payload");

    private static final Pattern WRITE_MAPPING = Pattern.compile("@(?:Post|Put|Patch)Mapping\\b");
    private static final Pattern ENDPOINT = Pattern.compile("\\n\\s*+public\\s[^;{=(]*+\\(");
    private static final Pattern ANY_METHOD = Pattern.compile("\\n    (?:public|private|protected)\\s[^;{=(]*+\\(");
    private static final Pattern BODY_TYPE = Pattern.compile("@RequestBody\\b[^,)]*?\\b([A-Z]\\w*)(?:<[^>]*>)?\\s++\\w++\\s*+(?:[,)]|$)");
    private static final Pattern TYPE_DECLARATION = Pattern.compile("\\b(?:class|record)\\s++([A-Z]\\w*)");
    /**
     * The name of a field naming a practitioner: who will do the work. {@code ...ByStaffId} names who did something.
     * QA r112 R112-01 added the consultant, the obstetrician taking a referral, the department head and the
     * free-text {@code assignedTo}, which the first scan could not see.
     */
    private static final String PRACTITIONER_NAME =
        "(?:staffId|staffIds|newStaffId|staffIdentifier|staffEmail|staffUsername|consultantId|obgynUserId"
            + "|headOfDepartmentEmail|assignedTo)"
            + "|\\w*(?:StaffId|StaffIds|ProviderId|PhysicianId|PractitionerId|ProviderUserId|ConsultantId)";
    /** A field naming a practitioner. */
    private static final Pattern PRACTITIONER_FIELD = Pattern.compile(
        "\\b(?:UUID|String|List<UUID>|Set<UUID>)\\s++(" + PRACTITIONER_NAME + ")\\s*+[;,)=]");
    /** QA r112 R112-01: a practitioner named in the path or the query (PUT /departments/{id}/update-head/{staffId}). */
    private static final Pattern PRACTITIONER_PARAM = Pattern.compile(
        "@(?:PathVariable|RequestParam)\\b[^,)]*?\\b(?:UUID|String)\\s++(" + PRACTITIONER_NAME + ")\\s*+(?:[,)]|$)");
    /** {@code recordedByStaffId}, {@code orderedByStaffId}: who did it, not who will. */
    private static final Pattern ACTOR_FIELD = Pattern.compile("\\w*By[A-Z]\\w*");
    private static final String GUARD_CALL = "ActivePractitionerGuard.";

    /** {@code Controller#endpoint | ServiceClass#method} (the method holding the guard's call). */
    private static final String REFUSED = """
        Admission#admitPatient | AdmissionServiceImpl#admitPatient
        Admission#updateAdmission | AdmissionServiceImpl#updateAdmission
        AdmissionOrderSet#apply | AdmissionOrderSetServiceImpl#applyToAdmission
        AdtIntakeProviderConfig#upsert | AdtIntakeProviderConfigServiceImpl#requireReferencesAt
        Appointment#createAppointment | AppointmentServiceImpl#createAppointment
        Appointment#updateAppointment | AppointmentServiceImpl#updateAppointment
        Consultation#assignConsultation | ConsultationServiceImpl#requireConsultantAtHospital
        Consultation#createConsultation | ConsultationServiceImpl#requireConsultantAtHospital
        Consultation#reassignConsultation | ConsultationServiceImpl#requireConsultantAtHospital
        Consultation#updateConsultation | ConsultationServiceImpl#requireConsultantAtHospital
        Department#createDepartment | DepartmentServiceImpl#resolveHeadOfDepartment
        Department#updateDepartment | DepartmentServiceImpl#updateDepartment
        Department#updateDepartmentHead | DepartmentServiceImpl#updateDepartmentHead
        Encounter#create | EncounterServiceImpl#createEncounter
        Encounter#update | EncounterServiceImpl#updateEncounter
        GeneralReferral#acknowledgeReferral | GeneralReferralServiceImpl#acknowledgeReferral
        GeneralReferral#createReferral | GeneralReferralServiceImpl#createReferral
        ObgynReferral#acknowledgeReferral | ObgynReferralServiceImpl#acknowledgeReferral
        OnCallSchedule#create | OnCallScheduleServiceImpl#requireStaffInTenant
        OnCallSchedule#update | OnCallScheduleServiceImpl#requireStaffInTenant
        PatientPanel#assign | PanelService#assign
        PatientPortal#scheduleMyAppointment | PatientPortalServiceImpl#scheduleMyAppointment
        PatientRecall#create | PatientRecallServiceImpl#createRecall
        PrenatalScheduling#generateSchedule | PrenatalSchedulingServiceImpl#resolveStaffIfPresent
        PrenatalScheduling#reschedulePrenatalAppointment | PrenatalSchedulingServiceImpl#resolveStaffForReschedule
        Reception#addToWaitlist | ReceptionServiceImpl#addToWaitlist
        SessionTemplate#create | SessionTemplateServiceImpl#create
        SessionTemplate#update | SessionTemplateServiceImpl#update
        StaffAvailability#create | StaffAvailabilityServiceImpl#create
        StaffScheduling#bulkScheduleShifts | StaffSchedulingServiceImpl#ensureStaffActive
        StaffScheduling#scheduleShift | StaffSchedulingServiceImpl#ensureStaffActive
        StaffScheduling#updateShift | StaffSchedulingServiceImpl#ensureStaffActive
        TreatmentPlan#addFollowUp | TreatmentPlanServiceImpl#addFollowUp
        TreatmentPlan#create | TreatmentPlanServiceImpl#create
        TreatmentPlan#update | TreatmentPlanServiceImpl#update
        TreatmentPlan#updateFollowUp | TreatmentPlanServiceImpl#updateFollowUp
        """;

    /** Not new work for the practitioner named: who did, decided or recorded something. Each says why. */
    private static final String NOT_AN_ASSIGNMENT = """
        Admission#dischargePatient | the discharging provider records who discharged, now
        Credentialing#renew | records a licence renewal for the staff member in the path; it gives them no work (QA r112 R112-01)
        DischargeApproval#requestDischarge | the requesting nurse is the caller's own act, already refused when inactive (findByIdAndActiveTrue)
        DischargeApproval#approve,reject | the deciding doctor is the caller's own act, already refused when inactive (findByIdAndActiveTrue)
        DischargeSummary#createDischargeSummary,updateDischargeSummary | names who wrote the summary; late documentation stays open (as in DeceasedPatientCareGuardTest)
        EncounterTreatment#addTreatmentToEncounter | the performer of a treatment already given, resolved as the caller
        Encounter#addEncounterNoteAddendum,upsertEncounterNote | the author of a note records who wrote it
        HighRiskPregnancyCarePlan#createPlan,updatePlan | assignedTo is free text on a plan item, not a staff record: no lookup to refuse (QA r112 R112-01)
        ImagingResult#createReport,updateReport | the interpreting provider records who read the images
        LabOrder#createLabOrder,updateLabOrder | the ordering staff is the caller (QA D432), already refused without an active staff row (resolveOrderingStaff)
        Prescription#create,update | the prescriber is the signer of the prescription, resolved as the caller at the acting hospital
        StaffScheduling#requestLeave | leave gives no work: it takes it away
        TreatmentPlan#addReview | the reviewer records who reviewed
        """;

    /** Writes that name no practitioner in their body but give practitioners work: they must still ask. */
    private static final String ALSO_GUARDED = """
        SlotInventory#generate | SlotInventoryServiceImpl#materialise
        SlotInventory#hold | SlotInventoryServiceImpl#hold
        SlotInventory#book | SlotInventoryServiceImpl#book
        SessionTemplate#reactivate | SessionTemplateServiceImpl#reactivate
        """;

    @Test
    @DisplayName("every write naming a practitioner is refused for an inactive one, or says why it assigns nothing")
    void everyAssigningEndpointIsClassified() throws IOException {
        Set<String> assigning = assigningEndpoints();
        Set<String> classified = new TreeSet<>(table(REFUSED).keySet());
        classified.addAll(table(NOT_AN_ASSIGNMENT).keySet());

        assertThat(assigning).as("the scan must find the API's practitioner writes, or it scans nothing").hasSizeGreaterThan(25);
        assertThat(assigning.stream().filter(e -> !classified.contains(e)).toList())
            .as("a write that names a practitioner and was never decided about: can it give work to a staff member who "
                + "has left? Call ActivePractitionerGuard and add it to REFUSED, or add it to NOT_AN_ASSIGNMENT with why "
                + "(QA r111 P3-01)" + SourceScan.MANDATE)
            .isEmpty();
        assertThat(classified.stream().filter(e -> !assigning.contains(e)).toList())
            .as("classified, but it no longer names a practitioner (or no longer exists): delete its line").isEmpty();
        assertThat(table(REFUSED).keySet()).as("both refused and open")
            .doesNotContainAnyElementsOf(table(NOT_AN_ASSIGNMENT).keySet());
    }

    @Test
    @DisplayName("a refused endpoint's service method calls ActivePractitionerGuard")
    void everyRefusedEndpointReachesTheGuard() throws IOException {
        Map<String, Path> services = servicesByName();
        Set<String> endpoints = writeEndpoints().keySet();
        Map<String, String> rows = new TreeMap<>(table(REFUSED));
        rows.putAll(table(ALSO_GUARDED));
        List<String> missing = new ArrayList<>();
        for (Map.Entry<String, String> row : rows.entrySet()) {
            assertThat(endpoints).as("no such write endpoint: " + row.getKey()).contains(row.getKey());
            String[] target = row.getValue().split("#");
            Path file = services.get(target[0]);
            assertThat(file).as(target[0]).isNotNull();
            String body = bodyOf(SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8)), target[1]);
            if (body == null || !body.contains(GUARD_CALL)) {
                missing.add(row.getKey() + " -> " + row.getValue());
            }
        }
        assertThat(missing).as("gives new work to a practitioner who has left (QA r111 P3-01)" + SourceScan.MANDATE).isEmpty();
    }

    /** Portal screens that may read every staff member, inactive ones included, with why. */
    private static final Map<String, String> UNFILTERED_STAFF_READERS = Map.of(
        "staff/staff-list.ts", "the staff page itself: it lists and reactivates deactivated members",
        "treatment-plans/treatment-plans.ts", "names the authors of existing plans; its picker keeps active providers only");

    @Test
    @DisplayName("a portal picker offers active staff only")
    void portalPickersOfferActiveStaffOnly() throws IOException {
        Path portal = Path.of("../hospital-portal/src/app");
        List<String> unfiltered = new ArrayList<>();
        try (Stream<Path> files = Files.walk(portal)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".ts") && !f.toString().endsWith(".spec.ts")).toList()) {
                String rel = portal.relativize(file).toString().replace('\\', '/');
                // GET /staff (no hospital) answers deactivated members too; the hospital-scoped list is active only.
                if (!UNFILTERED_STAFF_READERS.containsKey(rel)
                        && Files.readString(file, StandardCharsets.UTF_8).contains("staffService.list()")) {
                    unfiltered.add(rel);
                }
            }
        }
        assertThat(unfiltered).as("a picker built on every staff member offers people who have left: use "
            + "StaffService.assignable() (QA r111 P3-02)" + SourceScan.MANDATE).isEmpty();
        String treatmentPlans = Files.readString(portal.resolve("treatment-plans/treatment-plans.ts"), StandardCharsets.UTF_8);
        assertThat(treatmentPlans).as("its picker keeps active providers only").contains("m.active !== false");
    }

    /** {@code Controller#endpoint} of every POST/PUT/PATCH whose body type names a practitioner. */
    private static Set<String> assigningEndpoints() throws IOException {
        Set<String> withPractitioner = practitionerRequestTypes();
        Set<String> assigning = new TreeSet<>();
        writeEndpoints().forEach((endpoint, params) -> {
            Matcher param = PRACTITIONER_PARAM.matcher(params);
            while (param.find()) {
                if (!ACTOR_FIELD.matcher(param.group(1)).matches()) {
                    assigning.add(endpoint);
                }
            }
            Matcher body = BODY_TYPE.matcher(params);
            while (body.find()) {
                if (withPractitioner.contains(body.group(1))) {
                    assigning.add(endpoint);
                }
            }
        });
        return assigning;
    }

    private static Set<String> practitionerRequestTypes() throws IOException {
        Set<String> types = new TreeSet<>();
        try (Stream<Path> files = Files.walk(PAYLOADS)) {
            for (Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                Matcher type = TYPE_DECLARATION.matcher(source);
                Matcher field = PRACTITIONER_FIELD.matcher(source);
                boolean names = false;
                while (field.find()) {
                    names |= !ACTOR_FIELD.matcher(field.group(1)).matches();
                }
                if (type.find() && names) {
                    types.add(type.group(1));
                }
            }
        }
        return types;
    }

    /** {@code Controller#endpoint} to its parameter list. */
    private static Map<String, String> writeEndpoints() throws IOException {
        Map<String, String> endpoints = new TreeMap<>();
        try (Stream<Path> files = Files.walk(CONTROLLERS)) {
            for (Path file : files.filter(f -> f.toString().endsWith("Controller.java")).toList()) {
                String source = SourceScan.stripComments(Files.readString(file, StandardCharsets.UTF_8));
                String controller = file.getFileName().toString().replace("Controller.java", "");
                Matcher mapping = WRITE_MAPPING.matcher(source);
                while (mapping.find()) {
                    Matcher endpoint = ENDPOINT.matcher(source);
                    if (endpoint.find(mapping.end())) {
                        int close = SourceScan.closingParen(source, endpoint.end() - 1);
                        endpoints.merge(controller + "#" + nameOf(endpoint.group()),
                            source.substring(endpoint.end(), close), (a, b) -> a + "," + b);
                    }
                }
            }
        }
        return endpoints;
    }

    private static Map<String, String> table(String rows) {
        Map<String, String> table = new TreeMap<>();
        rows.lines().map(String::strip).filter(line -> !line.isEmpty()).forEach(line -> {
            String[] cells = line.split("\\s*+\\|\\s*+", 2);
            String[] head = cells[0].split("#", 2);
            for (String endpoint : head[1].split(",")) {
                table.put(head[0] + "#" + endpoint, cells[1]);
            }
        });
        return table;
    }

    private static Map<String, Path> servicesByName() throws IOException {
        Map<String, Path> services = new TreeMap<>();
        try (Stream<Path> files = Files.walk(SERVICES)) {
            files.filter(f -> f.toString().endsWith(".java"))
                .forEach(f -> services.put(f.getFileName().toString().replace(".java", ""), f));
        }
        return services;
    }

    private static String nameOf(String declaration) {
        String[] words = declaration.substring(0, declaration.length() - 1).strip().split("\\s++");
        return words[words.length - 1];
    }

    /** Every overload's body joined: the guard in any of them counts. */
    private static String bodyOf(String source, String method) {
        Matcher m = ANY_METHOD.matcher(source);
        StringBuilder bodies = new StringBuilder();
        while (m.find()) {
            if (!method.equals(nameOf(m.group()))) {
                continue;
            }
            int close = SourceScan.closingParen(source, m.end() - 1);
            int open = source.indexOf('{', close);
            int semi = source.indexOf(';', close);
            if (open >= 0 && (semi < 0 || open < semi)) {
                bodies.append(source, open, SourceScan.closingBrace(source, open));
            }
        }
        return bodies.isEmpty() ? null : bodies.toString();
    }
}
