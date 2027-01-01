package com.example.hms.architecture;

import com.example.hms.payload.dto.AppointmentResponseDTO;
import com.example.hms.payload.dto.BillingInvoiceResponseDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.portal.PortalAppointmentDTO;
import com.example.hms.service.support.PatientSafeView;
import com.example.hms.testsupport.ControllerMappingRegistry;
import com.example.hms.testsupport.SourceScan;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA R117-R-02: the patient portal answered a patient, and a proxy reading for one, with the staff
 * appointment, prescription and invoice. The patient screens show a handful of their fields; the rest
 * (the desk's notes, why a status changed, who booked or raised the record, staff e-mail and record
 * ids, the patient's contact details, the verification workflow) went out with them.
 *
 * <p>The rule: a patient receives what the patient screens show (the web portal is the reference).
 * {@link PatientReachableStaffFieldGuardTest} catches a field NAMED like staff-only text; an e-mail, a
 * staff record id or a workflow flag has no such name. This guard pins instead:
 * <ul>
 *   <li>the exact field set of each patient view fixed here, with why the patient has each field, so a
 *       field reaches a patient only when someone adds it on purpose;</li>
 *   <li>that no {@code /me/patient} endpoint answers with the staff appointment type;</li>
 *   <li>across every type a {@code /me/patient} endpoint returns, each field named like a contact
 *       detail, a staff record id or an audit id: withheld by a pinned view, or listed with why it is
 *       the patient's, or listed as still open.</li>
 * </ul>
 */
@DisplayName("R117-R-02: a patient-portal answer carries only the fields the patient screens show")
class PatientPortalFieldSetGuardTest {

    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();

    private static final String WHEN = "when the visit is: every patient screen shows it";
    private static final String WHO = "whom the patient sees or who prescribed: a display name, never a contact detail";
    private static final String WHERE = "where to go: the hospital is public information";
    private static final String KEY = "the record's own id, or the id of a record the patient already reads";
    private static final String MONEY = "the patient's own bill: what is billed, paid and left";
    private static final String CHAT = "the clinician's account id: what the patient's message composer addresses";
    private static final String OWN = "the caller's own contact details, on their own profile";
    private static final String OWN_CHART = "the patient's own contact details, on the chart embedded in their consents";
    private static final String PUBLIC = "how to reach the hospital or the pharmacy: public information";
    private static final String UNSURE = "kept, not read by the web portal: listed for the product owner (R117 hand-back)";

    /** PortalAppointmentDTO, field by field. */
    private static final Map<String, String> APPOINTMENT = Map.ofEntries(
        Map.entry("id", KEY),
        Map.entry("patientId", "whose visit it is: a proxy holds several patients"),
        Map.entry("patientName", "whose visit it is, by name: the iOS detail screen shows it"),
        Map.entry("staffUserId", "what the patient's message composer addresses (web and both apps)"),
        Map.entry("staffName", WHO),
        Map.entry("hospitalId", "the booking and reschedule forms key their lists on it"),
        Map.entry("hospitalName", WHERE),
        Map.entry("hospitalAddress", WHERE),
        Map.entry("departmentId", "the booking and reschedule forms key their lists on it"),
        Map.entry("departmentName", "which department: every patient screen shows it"),
        Map.entry("treatmentName", "the service booked, from the hospital's catalogue: the iOS detail screen shows it"),
        Map.entry("treatmentDescription", "the catalogue's description of the service booked (iOS detail screen)"),
        Map.entry("reason", "why the patient is coming, as given at booking: every patient screen shows it"),
        Map.entry("appointmentDate", WHEN),
        Map.entry("startTime", WHEN),
        Map.entry("endTime", WHEN),
        Map.entry("status", "where the booking stands: every patient screen shows it"),
        Map.entry("upcoming", "whether the visit is still ahead, on the hospital's clock"),
        Map.entry("preCheckedIn", "the patient's own pre-check-in"),
        Map.entry("preCheckinTimestamp", "the patient's own pre-check-in"),
        Map.entry("createdAt", "when the visit was booked (iOS detail screen)"));

    /** What PatientSafeView.prescription leaves on the staff type, field by field. */
    private static final Map<String, String> PRESCRIPTION = Map.ofEntries(
        Map.entry("id", KEY),
        Map.entry("patientId", KEY),
        Map.entry("patientFullName", "the patient's own name, on the printable prescription"),
        Map.entry("staffFullName", WHO),
        Map.entry("encounterId", KEY),
        Map.entry("hospitalId", KEY),
        Map.entry("hospitalName", WHERE),
        Map.entry("medicationName", "the medicine"),
        Map.entry("medicationDisplayName", "the medicine"),
        Map.entry("dosage", "how to take it"),
        Map.entry("frequency", "how to take it"),
        Map.entry("prnMinIntervalHours", "how to take it (as needed: the least time between two doses)"),
        Map.entry("asNeeded", "how to take it"),
        Map.entry("duration", "how to take it"),
        Map.entry("route", "how to take it"),
        Map.entry("medicationForm", "how to take it"),
        Map.entry("instructions", "how to take it"),
        Map.entry("notes", "the prescriber's directions, told to the patient (D660): the web portal shows them"),
        Map.entry("quantity", "what was prescribed, on the printable prescription"),
        Map.entry("quantityUnit", "what was prescribed, on the printable prescription"),
        Map.entry("refillsAllowed", "the patient's refills"),
        Map.entry("refillsRemaining", "the patient's refills"),
        Map.entry("refillsUsed", "the patient's refills"),
        Map.entry("status", "where the prescription stands"),
        Map.entry("stoppedAfterAllergyReview", "why it shows as stopped: every patient screen reads it"),
        Map.entry("controlledSubstance", "a fact about the medicine; left out it would read as not controlled (D1080)"),
        Map.entry("takeHome", "whether the medicine goes home with the patient; never a default false (review of #1789)"),
        Map.entry("signedAt", "when it was issued, on the printable prescription"),
        Map.entry("signatureValue", "the prescriber's attestation on the patient's own prescription (D1960 decision); " + UNSURE),
        Map.entry("signatureAlgorithm", "goes with the attestation; " + UNSURE),
        Map.entry("pharmacyId", KEY),
        Map.entry("pharmacyName", "where the prescription went: both apps show it"),
        Map.entry("pharmacyContact", "how to reach the pharmacy the prescription went to; " + UNSURE),
        Map.entry("readyForCollectionAt", "ready for collection (G15)"),
        Map.entry("readyForCollectionPharmacyName", "ready for collection (G15)"),
        Map.entry("dispatchChannel", "how it was sent to the pharmacy; " + UNSURE),
        Map.entry("dispatchStatus", "whether it reached the pharmacy; " + UNSURE),
        Map.entry("dispatchedAt", "when it was sent to the pharmacy; " + UNSURE),
        Map.entry("lastPharmacyEvent", "what the pharmacy last did (G7 keeps it unless it is the clarification); " + UNSURE),
        Map.entry("lastPharmacyEventAt", "goes with the last pharmacy event; " + UNSURE),
        Map.entry("withdrawalReason", "why a signed order was withdrawn, told to the patient (D660)"),
        Map.entry("createdAt", "when it was prescribed: every patient screen shows it"),
        Map.entry("updatedAt", "when it last changed; " + UNSURE));

    /** What PatientSafeView.invoice leaves on the staff type, field by field. */
    private static final Map<String, String> INVOICE = Map.ofEntries(
        Map.entry("id", KEY),
        Map.entry("taxAttachment", "which « not a certified invoice » notice the screen prints (scorecard M6)"),
        Map.entry("patientId", KEY),
        Map.entry("patientFullName", "the patient's own name on their bill"),
        Map.entry("patientName", "the patient's own name on their bill"),
        Map.entry("hospitalName", WHERE),
        Map.entry("hospitalCode", "the hospital's public code; " + UNSURE),
        Map.entry("hospitalAddress", WHERE),
        Map.entry("encounterType", "the visit billed, named by its type and date (D1421)"),
        Map.entry("encounterDate", "the visit billed, named by its type and date (D1421)"),
        Map.entry("encounterTime", "the visit billed; " + UNSURE),
        Map.entry("creditedToInvoiceNumber", "the invoice a folded check-in copay was credited to (D428)"),
        Map.entry("checkInCopay", "whether this is the copay paid at check-in; " + UNSURE),
        Map.entry("pendingDeclaredAmount", "what the patient declared and staff have not confirmed (D421)"),
        Map.entry("invoiceNumber", MONEY),
        Map.entry("invoiceDate", MONEY),
        Map.entry("dueDate", MONEY),
        Map.entry("totalAmount", MONEY),
        Map.entry("amountPaid", MONEY),
        Map.entry("balanceDue", MONEY),
        Map.entry("refundDue", "paid above the total, owed back to the patient (D1466)"),
        Map.entry("amountRefunded", "what was handed back to the patient"),
        Map.entry("insuranceCoverageAmount", "the payer's part (billing-money plan PR 7)"),
        Map.entry("patientResponsibilityAmount", "the patient's part (billing-money plan PR 7)"),
        Map.entry("estimatedInsuranceCoverageAmount", "the payer's part while it is an estimate; " + UNSURE),
        Map.entry("payerShares", "the payer's shares, a refused one with the insurer's reason (PR 7)"),
        Map.entry("createdAt", "when the bill was raised; " + UNSURE),
        Map.entry("updatedAt", "when the bill last changed; " + UNSURE),
        Map.entry("status", MONEY),
        Map.entry("fullyCredited", "credit notes took the whole bill off and nothing was paid (QA r129 B-07)"),
        Map.entry("cancelledAt", "when a cancelled bill was cancelled; " + UNSURE));

    @Test
    @DisplayName("the patient's appointment type declares exactly the pinned fields, and the view fills each one")
    void thePatientAppointmentIsExactlyThePinnedFields() throws Exception {
        assertThat(declared(PortalAppointmentDTO.class))
            .as("a field on PortalAppointmentDTO reaches every patient and proxy: add it to APPOINTMENT with why")
            .containsExactlyInAnyOrderElementsOf(APPOINTMENT.keySet());
        AppointmentResponseDTO staff =
            (AppointmentResponseDTO) PatientReachableStaffFieldGuardTest.filled(AppointmentResponseDTO.class, 0);
        staff.setStartTime(java.time.LocalTime.of(9, 0));
        staff.setEndTime(java.time.LocalTime.of(9, 30));
        JsonNode before = JSON.valueToTree(staff);
        assertFaithful(before, JSON.valueToTree(PatientSafeView.appointment(staff)), APPOINTMENT.keySet(),
            "PatientSafeView.appointment copies every field the patient's type declares");
    }

    @Test
    @DisplayName("the patient's prescription carries exactly the pinned fields of the staff type")
    void thePatientPrescriptionIsExactlyThePinnedFields() throws Exception {
        Object staff = PatientReachableStaffFieldGuardTest.filled(PrescriptionResponseDTO.class, 0);
        JsonNode before = JSON.valueToTree(staff);
        assertFaithful(before, JSON.valueToTree(PatientSafeView.prescription((PrescriptionResponseDTO) staff)),
            PRESCRIPTION.keySet(),
            "a field PatientSafeView.prescription copies reaches every patient: add it to PRESCRIPTION with why");
    }

    @Test
    @DisplayName("the patient's invoice header carries exactly the pinned fields of the staff type")
    void thePatientInvoiceIsExactlyThePinnedFields() throws Exception {
        Object staff = PatientReachableStaffFieldGuardTest.filled(BillingInvoiceResponseDTO.class, 0);
        JsonNode before = JSON.valueToTree(staff);
        assertFaithful(before, JSON.valueToTree(PatientSafeView.invoice((BillingInvoiceResponseDTO) staff)),
            INVOICE.keySet(),
            "a field PatientSafeView.invoice copies reaches every patient and proxy: add it to INVOICE with why");
    }

    @Test
    @DisplayName("no patient-portal endpoint answers with the staff appointment type")
    void noPortalEndpointReturnsTheStaffAppointment() {
        Set<String> handlers = new TreeSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (!isPortal(info.getPatternValues())) {
                return;
            }
            Set<Class<?>> types = new HashSet<>();
            walk(handler.getMethod().getGenericReturnType(), types);
            if (types.contains(AppointmentResponseDTO.class)) {
                handlers.add(handler.getMethod().getDeclaringClass().getSimpleName() + "#" + handler.getMethod().getName());
            }
        });
        assertThat(handlers).as("answer with PortalAppointmentDTO (PatientSafeView.appointment)" + SourceScan.MANDATE)
            .isEmpty();
    }

    @Test
    @DisplayName("a patient on the /appointments reads gets the patient's appointment type, alone, listed or paged")
    void theShapedStaffAppointmentCarriesThePatientFieldsOnly() throws Exception {
        AppointmentResponseDTO staff =
            (AppointmentResponseDTO) PatientReachableStaffFieldGuardTest.filled(AppointmentResponseDTO.class, 0);
        staff.setStartTime(java.time.LocalTime.of(9, 0));
        staff.setEndTime(java.time.LocalTime.of(9, 30));
        JsonNode before = JSON.valueToTree(staff);
        Object alone = asAPatientReads(staff);
        Object listed = ((java.util.List<?>) asAPatientReads(java.util.List.of(staff))).get(0);
        Object paged = ((org.springframework.data.domain.Page<?>) asAPatientReads(
            new org.springframework.data.domain.PageImpl<>(java.util.List.of(staff)))).getContent().get(0);
        Object wrapped = ((com.example.hms.payload.dto.ApiResponseWrapper<?>) asAPatientReads(
            com.example.hms.payload.dto.ApiResponseWrapper.success(staff))).getData();
        for (Object shown : java.util.List.of(alone, listed, paged, wrapped)) {
            assertFaithful(before, JSON.valueToTree(shown), APPOINTMENT.keySet(),
                "PatientResponseShaping hands a patient what PortalAppointmentDTO carries: a field the patient does"
                    + " not get is absent from the JSON, never blanked to a default");
        }
        assertThat(JSON.valueToTree(staff).equals(before)).as("the staff DTO is not blanked in place").isTrue();
    }

    private static Object asAPatientReads(Object body) {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken("someone", "n/a",
                java.util.List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_PATIENT"))));
        try {
            @SuppressWarnings("unchecked")
            Class<? extends org.springframework.http.converter.HttpMessageConverter<?>> converter =
                (Class<? extends org.springframework.http.converter.HttpMessageConverter<?>>) (Class<?>)
                    org.springframework.http.converter.HttpMessageConverter.class;
            return new com.example.hms.controller.support.PatientResponseShaping().beforeBodyWrite(body,
                org.mockito.Mockito.mock(org.springframework.core.MethodParameter.class),
                org.springframework.http.MediaType.APPLICATION_JSON, converter,
                new org.springframework.http.server.ServletServerHttpRequest(
                    new org.springframework.mock.web.MockHttpServletRequest("GET", "/api/appointments/1")),
                org.mockito.Mockito.mock(org.springframework.http.server.ServerHttpResponse.class));
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    /**
     * Pre-existing views that still send a default in place of a value they withhold, by view and JSON path.
     * Each is a follow-up; an entry that no longer happens comes off (the test fails while it is listed).
     */
    private static final Map<String, String> DEFAULTS_PENDING = new TreeMap<>(Map.ofEntries(
    ));

    @Test
    @DisplayName("no patient view sends false, 0 or an empty value in place of a value it withholds")
    void noViewSendsADefaultInPlaceOfAWithheldValue() throws Exception {
        Set<String> found = new TreeSet<>();
        for (Method view : PatientSafeView.class.getDeclaredMethods()) {
            if (Modifier.isPublic(view.getModifiers()) && Modifier.isStatic(view.getModifiers())) {
                Object staff = PatientReachableStaffFieldGuardTest.filled(view.getParameterTypes()[0], 0);
                // Read before the view runs: some views clear the staff fields in place.
                JsonNode before = JSON.valueToTree(staff);
                wrongDefaults(before, JSON.valueToTree(view.invoke(null, staff)), view.getName(), found);
            }
        }
        Object line = PatientReachableStaffFieldGuardTest.filled(com.example.hms.payload.dto.InvoiceItemResponseDTO.class, 0);
        JsonNode lineBefore = JSON.valueToTree(line);
        wrongDefaults(lineBefore, JSON.valueToTree(com.example.hms.mapper.InvoiceItemMapper.forPatient(
            (com.example.hms.payload.dto.InvoiceItemResponseDTO) line)), "invoiceLine", found);
        assertThat(found).as("a field the patient does not get must be ABSENT (or null) in the JSON. A primitive left"
                + " unset still serialises, as a wrong false or 0: copy the real value, or keep the key out of the"
                + " patient's JSON (a patient type, @JsonIncludeProperties)" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(DEFAULTS_PENDING.keySet());
    }

    /** JSON paths where the patient's copy holds a default (false, 0, "", []) and the staff value was something else. */
    private static void wrongDefaults(JsonNode before, JsonNode after, String path, Set<String> out) {
        if (before == null || after == null) {
            return;
        }
        if (after.isObject()) {
            after.fieldNames().forEachRemaining(name -> {
                JsonNode was = before.get(name);
                JsonNode is = after.get(name);
                if (was == null || was.isNull() || is.isNull()) {
                    return;
                }
                boolean isDefault = (is.isBoolean() && !is.asBoolean()) || (is.isNumber() && is.asDouble() == 0.0)
                    || (is.isTextual() && is.asText().isEmpty()) || (is.isArray() && is.isEmpty());
                if (isDefault && !is.equals(was)) {
                    out.add(path + "." + name);
                } else {
                    wrongDefaults(was, is, path + "." + name, out);
                }
            });
        } else if (after.isArray() && before.isArray()) {
            for (int i = 0; i < Math.min(after.size(), before.size()); i++) {
                wrongDefaults(before.get(i), after.get(i), path + "[" + i + "]", out);
            }
        }
    }

    /** Where a portal read hands its rows to the view that takes the staff record ids off: file#method, token. */
    private static final Map<String, String> VIEW_SITES = Map.of(
        "service/impl/ImmunizationServiceImpl.java#portalImmunizations", "PatientSafeView::immunization",
        "service/TreatmentPlanServiceImpl.java#listForPortalPatient", "PatientSafeView::treatmentPlan",
        "service/pharmacy/PharmacyPaymentServiceImpl.java#listByPatientForSelf", "PatientSafeView::pharmacyPayment",
        "service/BillingInvoiceServiceImpl.java#getInvoicesForProxy", "this::toPatientResponse",
        "service/PrescriptionServiceImpl.java#getPrescriptionById", "PatientSafeView.prescription(");

    @Test
    @DisplayName("each portal read of a staff type still hands its rows to the patient view")
    void everyPortalReadStillGoesThroughItsView() throws Exception {
        java.util.List<String> missing = new java.util.ArrayList<>();
        for (Map.Entry<String, String> site : VIEW_SITES.entrySet()) {
            String[] where = site.getKey().split("#");
            String code = SourceScan.stripComments(java.nio.file.Files.readString(
                java.nio.file.Path.of("src/main/java/com/example/hms").resolve(where[0]),
                java.nio.charset.StandardCharsets.UTF_8));
            String body = SourceScan.methodBody(code, where[1]);
            if (body == null || !body.contains(site.getValue())) {
                missing.add(site.getKey() + " no longer holds `" + site.getValue() + "`");
            }
        }
        assertThat(missing).as(SourceScan.MANDATE).isEmpty();
    }

    // ── The class: contact details, staff record ids and audit ids on any patient-portal answer ──

    /** A field that names a contact detail, a staff record or user id, or who wrote the row. */
    private static final Pattern CONTACT_OR_STAFF_KEY = Pattern.compile(
        "(?i)e?mail|phone|"
            + "^(?:staff|createdBy|updatedBy|modifiedBy|receivedBy|submittedBy|recordedBy|uploadedBy|signedBy|cosignedBy"
            + "|verifiedBy|pharmacistVerifiedBy|administeredBy|author|supervising|signOff|assignment|doctor|provider"
            + "|dischargingProvider|orderingProvider|performedBy|reviewedBy|approvedBy|decidedBy)\\w*Id$"
            + "|^(?:createdBy|updatedBy|modifiedBy|receivedBy|submittedBy)$");

    /** Type#field to why the patient has it, or why it is still open. */
    private static final Map<String, String> CONTACT_OR_STAFF_KEYS = new TreeMap<>(Map.ofEntries(
        // ── What the patient's message composer addresses ──
        Map.entry("PortalAppointmentDTO#staffUserId", CHAT),
        Map.entry("CareTeamDTO$PrimaryCareEntry#doctorUserId", CHAT),
        // ── The caller's own contact details ──
        Map.entry("PatientProfileDTO#email", OWN),
        Map.entry("PatientProfileDTO#phoneNumberPrimary", OWN),
        Map.entry("PatientProfileDTO#phoneNumberSecondary", OWN),
        Map.entry("PatientProfileDTO#emergencyContactPhone", OWN),
        Map.entry("OwnAccountPhoneController$Phone#phoneNumber", OWN),
        Map.entry("OwnAccountPhoneService$PhoneState#phoneNumber", OWN),
        Map.entry("PatientResponseDTO#email", OWN_CHART),
        Map.entry("PatientResponseDTO#patientEmail", OWN_CHART),
        Map.entry("PatientResponseDTO#patientPhoneNumber", OWN_CHART),
        Map.entry("PatientResponseDTO#phoneNumberPrimary", OWN_CHART),
        Map.entry("PatientResponseDTO#phoneNumberSecondary", OWN_CHART),
        Map.entry("PatientResponseDTO#emergencyContactPhone", OWN_CHART),
        Map.entry("PatientResponseDTO#accountPhoneSynced", OWN_CHART),
        Map.entry("PatientResponseDTO#accountPhoneSyncIssue", OWN_CHART),
        // ── How to reach the hospital or the pharmacy: public ──
        Map.entry("EncounterResponseDTO#hospitalEmail", PUBLIC),
        Map.entry("EncounterResponseDTO#hospitalPhoneNumber", PUBLIC),
        Map.entry("HospitalResponseDTO#email", PUBLIC),
        Map.entry("HospitalResponseDTO#phoneNumber", PUBLIC),
        Map.entry("PharmacyReceiptDetailsDTO#pharmacyPhone", PUBLIC),
        Map.entry("FollowUpAppointmentDTO#phoneNumber",
            "the number to call for the follow-up visit, written on the patient's discharge summary"),
        // ── Still open ──
        Map.entry("PatientDocumentResponseDTO#uploadedByUserId", "open (R117 follow-up): the patient's own account id on"
            + " their upload, a staff account id on a document the hospital issued; the web type declares it"),
        Map.entry("ImagingStudyImageDTO#uploadedByUserId", "open (R117 follow-up): the staff account that uploaded the"
            + " image; no patient screen reads it"),
        Map.entry("ReferralAttachmentResponseDTO#uploadedById", "open (R117 follow-up): the staff account that attached"
            + " the file; no patient screen reads it")));

    @Test
    @DisplayName("every contact detail, staff id or audit id on a patient-portal answer is withheld or listed with why")
    void everyContactOrStaffKeyOnAPortalAnswerIsAccountedFor() throws Exception {
        Set<Class<?>> types = new HashSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (isPortal(info.getPatternValues())) {
                walk(handler.getMethod().getGenericReturnType(), types);
            }
        });
        // What each patient view leaves, read off its output for a staff DTO with every field filled.
        Set<String> found = new TreeSet<>();
        Set<Class<?>> viewed = new HashSet<>();
        for (Method view : PatientSafeView.class.getDeclaredMethods()) {
            if (Modifier.isPublic(view.getModifiers()) && Modifier.isStatic(view.getModifiers())) {
                Object out = view.invoke(null, PatientReachableStaffFieldGuardTest.filled(view.getParameterTypes()[0], 0));
                collect(out, found, viewed, new HashSet<>());
            }
        }
        // The patient's invoice lines go through their own view (#1197 M1).
        collect(com.example.hms.mapper.InvoiceItemMapper.forPatient((com.example.hms.payload.dto.InvoiceItemResponseDTO)
            PatientReachableStaffFieldGuardTest.filled(com.example.hms.payload.dto.InvoiceItemResponseDTO.class, 0)),
            found, viewed, new HashSet<>());
        // A type no view hands out goes to the patient as declared.
        for (Class<?> type : types) {
            if (!viewed.contains(type)) {
                for (String field : declared(type)) {
                    if (CONTACT_OR_STAFF_KEY.matcher(field).find()) {
                        found.add(nameOf(type) + "#" + field);
                    }
                }
            }
        }
        found.removeIf(entry -> types.stream().noneMatch(type -> entry.startsWith(nameOf(type) + "#")));
        assertThat(found).as("a contact detail, a staff record id or an audit id on a patient-portal answer: withhold it"
                + " (a pinned PatientSafeView view), or list it with why the patient has it; an entry no endpoint"
                + " returns any more comes off" + SourceScan.MANDATE)
            .containsExactlyInAnyOrderElementsOf(CONTACT_OR_STAFF_KEYS.keySet());
    }

    // ── Helpers ──

    /** The contact, staff-id and audit fields that still carry a value on a view's output, through its nested rows. */
    private static void collect(Object row, Set<String> found, Set<Class<?>> viewed, Set<Integer> seen)
            throws IllegalAccessException {
        if (row == null || !row.getClass().getName().startsWith("com.example.hms.") || row.getClass().isEnum()
                || !seen.add(System.identityHashCode(row))) {
            return;
        }
        // A patient type extends the staff type it stands for: the staff type is viewed with it.
        for (Class<?> c = row.getClass(); c != null && c.getName().startsWith("com.example.hms."); c = c.getSuperclass()) {
            viewed.add(c);
        }
        for (Class<?> c = row.getClass(); c != null && c.getName().startsWith("com.example.hms."); c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (Modifier.isStatic(field.getModifiers())) {
                    continue;
                }
                field.setAccessible(true);
                Object value = field.get(row);
                boolean empty = value == null || Boolean.FALSE.equals(value)
                    || (value instanceof java.util.Collection<?> many && many.isEmpty());
                if (!empty && CONTACT_OR_STAFF_KEY.matcher(field.getName()).find()) {
                    found.add(nameOf(row.getClass()) + "#" + field.getName());
                }
                if (value instanceof java.util.Collection<?> many) {
                    for (Object element : many) {
                        collect(element, found, viewed, seen);
                    }
                } else {
                    collect(value, found, viewed, seen);
                }
            }
        }
    }

    private static boolean isPortal(Set<String> patterns) {
        return patterns.stream().anyMatch(p -> p.startsWith("/me/patient/") || "/me/patient".equals(p));
    }

    /**
     * The serialised patient copy holds exactly the pinned keys, each with the staff value. A key counts as
     * soon as it is in the JSON with anything but {@code null}: a {@code false}, a {@code 0} or an empty list
     * is a value the patient receives, so a primitive left at its default is caught here.
     */
    private static void assertFaithful(JsonNode staffBefore, JsonNode patient, Set<String> pinned, String why) {
        assertThat(carried(patient)).as(why).containsExactlyInAnyOrderElementsOf(pinned);
        for (String key : pinned) {
            assertThat(String.valueOf(patient.get(key)))
                .as("%s: the patient's copy sends the real value, not a default", key)
                .isEqualTo(String.valueOf(staffBefore.get(key)));
        }
    }

    /** The JSON keys that are sent with a value: every key whose value is not {@code null}. */
    private static Set<String> carried(JsonNode row) {
        Set<String> keys = new TreeSet<>();
        row.fieldNames().forEachRemaining(name -> {
            if (!row.get(name).isNull()) {
                keys.add(name);
            }
        });
        return keys;
    }

    private static Set<String> declared(Class<?> type) {
        Set<String> names = new TreeSet<>();
        for (Class<?> c = type; c != null && c.getName().startsWith("com.example.hms."); c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
                if (!Modifier.isStatic(field.getModifiers()) && !field.isSynthetic()) {
                    names.add(field.getName());
                }
            }
        }
        return names;
    }

    private static void walk(Type type, Set<Class<?>> seen) {
        if (type instanceof WildcardType wildcard) {
            for (Type bound : wildcard.getUpperBounds()) {
                walk(bound, seen);
            }
        } else if (type instanceof ParameterizedType parameterized) {
            walk(parameterized.getRawType(), seen);
            for (Type argument : parameterized.getActualTypeArguments()) {
                walk(argument, seen);
            }
        } else if (type instanceof Class<?> raw && raw.getName().startsWith("com.example.hms.") && !raw.isEnum()
                && seen.add(raw)) {
            for (Class<?> c = raw; c != null && c.getName().startsWith("com.example.hms."); c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers())) {
                        walk(field.getGenericType(), seen);
                    }
                }
            }
        }
    }

    private static String nameOf(Class<?> type) {
        String name = type.getName();
        return name.substring(name.lastIndexOf('.') + 1);
    }
}
