package com.example.hms.integration;

import com.example.hms.enums.EmploymentType;
import com.example.hms.enums.EncounterType;
import com.example.hms.enums.InvoiceStatus;
import com.example.hms.enums.JobTitle;
import com.example.hms.enums.LabOrderChannel;
import com.example.hms.enums.LabOrderStatus;
import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.model.BillingInvoice;
import com.example.hms.model.Department;
import com.example.hms.model.Encounter;
import com.example.hms.model.LabOrder;
import com.example.hms.model.LabTestDefinition;
import com.example.hms.model.Prescription;
import com.example.hms.model.UserRoleHospitalAssignment;
import com.example.hms.model.medication.MedicationCatalogItem;
import com.example.hms.model.pharmacy.InventoryItem;
import com.example.hms.model.pharmacy.Pharmacy;
import com.example.hms.model.pharmacy.StockLot;
import com.example.hms.repository.BillingInvoiceRepository;
import com.example.hms.repository.DepartmentRepository;
import com.example.hms.repository.EncounterRepository;
import com.example.hms.repository.LabOrderRepository;
import com.example.hms.repository.LabTestDefinitionRepository;
import com.example.hms.repository.MedicationCatalogItemRepository;
import com.example.hms.repository.PrescriptionRepository;
import com.example.hms.repository.StaffRepository;
import com.example.hms.repository.pharmacy.InventoryItemRepository;
import com.example.hms.repository.pharmacy.PharmacyRepository;
import com.example.hms.repository.pharmacy.StockLotRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import com.example.hms.testsupport.ControllerMappingRegistry;
import com.example.hms.testsupport.RandomIds;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.DefaultParameterNameDiscoverer;
import org.springframework.core.MethodParameter;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ValueConstants;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.lang.reflect.Field;
import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.abort;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Cross-hospital guards, isolation: B's staff, in every role, never read what only A holds — table-driven
 * over every GET handler the application serves, so a NEW endpoint without the hospital check fails here.
 *
 * <p>Hospital A owns, and B shares none of: the base's patient (registered at A only), its registration, an
 * encounter, an invoice, a lab order (and A's own lab test definition), a prescription, a pharmacy with a
 * catalogue item, an inventory item and a stock lot, a department, a staff row, an open stay with a nurse's request
 * to discharge it and an urgent alert, and A's doctor's account and assignment. The endpoints are read at runtime from Spring's {@link RequestMappingHandlerMapping}:
 *
 * <ul>
 *   <li><b>Id in the path.</b> Each id path variable is resolved to the A-owned row of its kind, by its name
 *       ({@link #BY_NAME}: {@code patientId}, {@code invoiceId}, {@code hospitalId}...) or, for an ambiguous
 *       name ({@code {id}}, {@code {orderId}}, {@code {providerId}}...), by the endpoint ({@link #BY_ENDPOINT}).
 *       An endpoint whose id resolves to no kind and that is not in {@link #EXEMPT} (each with its reason)
 *       FAILS {@link #everyGetEndpointWithAnIdIsClassified()}: a new endpoint must be added to the table.
 *       For each B role the request with A's id must answer 403 or 404, and that answer must be the one an
 *       unknown id gets: same status, same body once ids and timestamps are masked (the
 *       multi-tenancy-scoping skill: a cross-tenant refusal is indistinguishable from "no such thing").</li>
 *   <li><b>Id in the query</b> ({@code ?patientId=}, {@code ?hospitalId=}, a filter object's field): with A's
 *       id the list or analytics answer is a refusal, or exactly what an unknown id gets (never A's rows).</li>
 *   <li><b>No id at all</b> (B's own lists, dashboards and analytics): a 2xx answer never carries any of A's
 *       rows, read off A's identifying values (ids, MRN, invoice number, lot number...).</li>
 * </ul>
 *
 * <p>A row that answers otherwise is a bug, listed with its reason in {@link #KNOWN_LEAKS} (2xx with A's id
 * that carries something and differs from the unknown id's answer, or A's rows in a list), {@link #KNOWN_UNGATED} (2xx identical to
 * the unknown id's: no gate on the id, nothing of A's shown), {@link #KNOWN_ORACLES} (a refusal, or an empty
 * 2xx, that differs from the unknown id's) or {@link #KNOWN_DEVIATIONS} (any other answer, including a 5xx or a thrown request).
 * An ungated row that starts showing A's data becomes a LEAK and fails. Those rows are reported as aborted with their {@code bug:} text and still assert: a
 * listed row that now behaves fails until it is removed from its list, and a new deviation fails.
 */
@DisplayName("Cross-hospital isolation: every hospital-scoped GET refuses B's staff the ids only A holds")
class CrossHospitalIsolationPostgresIT extends CrossHospitalPostgresSupport {

    /** The kinds of row A owns here. */
    enum Kind {
        PATIENT, REGISTRATION, ENCOUNTER, INVOICE, PAYMENT, LAB_ORDER, LAB_TEST_DEFINITION, PRESCRIPTION, PHARMACY,
        CATALOG_ITEM, INVENTORY_ITEM, STOCK_LOT, DEPARTMENT, STAFF, USER, ASSIGNMENT, HOSPITAL, ORGANISATION,
        ADMISSION, DISCHARGE_APPROVAL
    }

    // ── the table ─────────────────────────────────────────────────────────

    /** Id names that mean one kind wherever they appear, in a path or a query. */
    static final Map<String, Kind> BY_NAME = Map.ofEntries(
        Map.entry("patientId", Kind.PATIENT),
        Map.entry("encounterId", Kind.ENCOUNTER),
        Map.entry("invoiceId", Kind.INVOICE),
        Map.entry("billingInvoiceId", Kind.INVOICE),
        Map.entry("labOrderId", Kind.LAB_ORDER),
        Map.entry("labTestDefinitionId", Kind.LAB_TEST_DEFINITION),
        Map.entry("testDefinitionId", Kind.LAB_TEST_DEFINITION),
        Map.entry("prescriptionId", Kind.PRESCRIPTION),
        Map.entry("pharmacyId", Kind.PHARMACY),
        Map.entry("inventoryItemId", Kind.INVENTORY_ITEM),
        Map.entry("stockLotId", Kind.STOCK_LOT),
        Map.entry("departmentId", Kind.DEPARTMENT),
        Map.entry("staffId", Kind.STAFF),
        Map.entry("hospitalId", Kind.HOSPITAL),
        Map.entry("organizationId", Kind.ORGANISATION));

    /** Path variables that are not ids (a code, a category, a file name): filled with a value of their type. */
    static final Set<String> NOT_AN_ID = Set.of(
        "category", "type", "code", "reportType", "program", "fileName", "region", "environment", "languageCode",
        "serviceType", "vaccineCode", "drugCode", "number", "frame", "versionNumber", "studyUid", "seriesUid",
        "instanceUid", "assignmentCode");

    /** Endpoints whose id variable has an ambiguous name ({id}, {orderId}...): the kind it names there. */
    static final Map<String, Kind> BY_ENDPOINT = new TreeMap<>();

    static {
        endpoints(Kind.PATIENT, "/patients/{id}", "/patients/{id}/address-history", "/patients/{id}/allergies",
            "/patients/{id}/chart-updates", "/patients/{id}/diagnoses");
        endpoints(Kind.REGISTRATION, "/registrations/{id}");
        endpoints(Kind.ENCOUNTER, "/encounters/{id}");
        endpoints(Kind.PAYMENT, "/billing-invoices/{invoiceId}/payments/{paymentId}/receipt",
            "/me/patient/billing/invoices/{invoiceId}/payments/{paymentId}/receipt");
        endpoints(Kind.ADMISSION, "/admissions/{admissionId}", "/admissions/{admissionId}/open-alerts",
            "/transfers/admission/{admissionId}");
        endpoints(Kind.DISCHARGE_APPROVAL, "/discharge-approvals/{id}", "/discharge-approvals/{id}/open-alerts");
        endpoints(Kind.INVOICE, "/billing-invoices/{id}", "/billing-invoices/{id}/email-recipients",
            "/billing-invoices/{id}/pdf");
        endpoints(Kind.LAB_ORDER, "/lab-orders/{id}", "/lab-orders/{id}/specimens",
            "/lab-instrument-outbox/orders/{id}");
        endpoints(Kind.LAB_TEST_DEFINITION, "/lab-test-definitions/{id}",
            "/lab-test-definitions/{definitionId}/validation-studies");
        endpoints(Kind.PRESCRIPTION, "/prescriptions/{id}", "/prescriptions/{id}/allergy-conflict",
            "/prescriptions/{id}/ordonnance", "/prescriptions/{id}/sms-eligible");
        endpoints(Kind.PHARMACY, "/pharmacy/ward-stock/stores/{storeId}/items");
        endpoints(Kind.CATALOG_ITEM, "/medication-catalog/{id}", "/medication-catalog/{id}/versions");
        endpoints(Kind.INVENTORY_ITEM, "/pharmacy/inventory/items/{id}", "/pharmacy/inventory/items/{id}/price-history");
        endpoints(Kind.STOCK_LOT, "/pharmacy/inventory/lots/{id}");
        endpoints(Kind.DEPARTMENT, "/departments/{id}", "/departments/{id}/stats", "/departments/{id}/with-staff");
        endpoints(Kind.STAFF, "/staff/{id}/active", "/staff/{id}/exists-in-hospital", "/staff/{id}/deactivation-impact",
            "/lookup/appointment/staff/id/{id}", "/consultations/assigned-to/{consultantId}",
            "/consultations/requested-by/{providerId}", "/discharge-summaries/provider/{providerId}",
            "/procedure-orders/ordered-by/{providerId}", "/referrals/provider/{providerId}/receiving",
            "/referrals/provider/{providerId}/referring", "/signatures/provider/{providerId}");
        endpoints(Kind.USER, "/users/{id}", "/staff/users/{userId}/first", "/staff/users/{userId}/license",
            "/audit-logs/user/{userId}", "/super-admin/credentials/health/{userId}", "/chat/conversations/{userId}",
            "/chat/messages/{userId}", "/chat/history/{user1Id}/{user2Id}", "/referrals/obgyn/assigned/{obgynUserId}");
        endpoints(Kind.ASSIGNMENT, "/assignments/{id}");
        endpoints(Kind.HOSPITAL, "/hospitals/{id}");
        endpoints(Kind.ORGANISATION, "/organizations/{id}");
    }

    private static final String NO_FIXTURE =
        "NOT PROVEN HERE: hospital-scoped, but this guard creates no A row of this kind";
    private static final String REFERENCE =
        "reference data shared by every hospital (no hospital column), not a hospital's row";
    private static final String PLATFORM =
        "platform operations (super-admin), not a hospital's clinical or financial row";
    private static final String PORTAL =
        "patient portal: the caller is the patient (PatientOwned scope), never a hospital's staff";
    private static final String RETIRED = "retired URL: answers 410 Gone whatever the id";

    /** Endpoints with an id in the path that this guard does not drive, each with its reason. */
    static final Map<String, String> EXEMPT = new TreeMap<>();
    /**
     * "path {variable}": an id variable of a classified endpoint that names no row A owns here, with the reason.
     * Every other id variable must resolve, so a route whose second id is a random miss cannot hide a regression
     * behind the miss.
     */
    static final Map<String, String> PARTIAL = new TreeMap<>();

    static {
        String notHere = "NOT PROVEN HERE: A holds no %s in this test, so this id is an unknown one beside A's %s; "
            + "the route is still driven with A's %s, but a miss on this id could answer first";
        partial("/billing-invoices/{invoiceId}/refunds/{refundId}/receipt {refundId}", notHere, "refund", "invoice", "invoice");
        partial("/me/patient/proxy-access/{patientId}/imaging/images/{imageId}/content {imageId}", notHere,
            "imaging image", "patient", "patient");
        partial("/patients/{patientId}/chart-updates/{updateId} {updateId}", notHere, "chart update", "patient", "patient");
        partial("/patients/{patientId}/documents/{documentId} {documentId}", notHere, "document", "patient", "patient");
        partial("/patients/{patientId}/documents/{documentId}/download {documentId}", notHere, "document", "patient",
            "patient");
        partial("/patients/{patientId}/labor/episodes/{episodeId}/delivery {episodeId}", notHere, "labour episode",
            "patient", "patient");
        partial("/patients/{patientId}/labor/episodes/{episodeId}/entries {episodeId}", notHere, "labour episode",
            "patient", "patient");
        partial("/platform/organizations/{organizationId}/services/{serviceId} {serviceId}", notHere,
            "platform service", "organisation", "organisation");
        partial("/platform/organizations/{organizationId}/services/{serviceId}/hospital-links {serviceId}", notHere,
            "platform service", "organisation", "organisation");
    }

    private static void partial(String key, String format, Object... args) {
        if (PARTIAL.put(key, String.format(format, args)) != null) {
            throw new IllegalStateException("listed twice: " + key);
        }
    }

    static {
        exempt(NO_FIXTURE + " (order set)", "/admissions/order-sets/{orderSetId}", "/order-sets/{id}",
            "/order-sets/{id}/versions");
        exempt(NO_FIXTURE + " (appointment)", "/appointments/{id}");
        exempt(NO_FIXTURE + " (announcement)", "/announcements/{id}");
        exempt(NO_FIXTURE + " (insurer claim batch, insurer payment, payer, price list, cash session)",
            "/billing-invoices/insurer-claims/batches/{batchId}",
            "/billing-invoices/insurer-claims/batches/{batchId}/addable-shares",
            "/billing-invoices/insurer-claims/batches/{batchId}/bordereau.csv",
            "/billing-invoices/insurer-claims/batches/{batchId}/bordereau.pdf",
            "/billing-invoices/insurer-claims/payments/{paymentId}", "/billing/payers/{payerId}",
            "/billing/price-list/{id}", "/cash-sessions/{id}", "/cash-sessions/{id}/pdf", "/invoice-items/{id}",
            "/eligibility/{checkId}", "/patient-insurances/{insuranceId}");
        exempt(NO_FIXTURE + " (maternity: birth plan, high-risk plan, maternal history, obgyn referral)",
            "/birth-plans/{id}", "/high-risk-care-plans/{planId}", "/maternal-history/{id}",
            "/referrals/obgyn/{id}", "/referrals/obgyn/{id}/messages");
        exempt(NO_FIXTURE + " (chat attachment)", "/chat/attachments/{attachmentId}/download");
        exempt(NO_FIXTURE + " (consultation, referral, discharge, treatment, nursing note, signature)",
            "/consultations/{consultationId}", "/referrals/{referralId}", "/referrals/{referralId}/events",
            "/discharge-summaries/{id}", "/treatment-plans/{id}", "/treatments/{id}",
            "/nurse/notes/{noteId}", "/signatures/{signatureId}", "/signatures/{signatureId}/audit-trail",
            "/signatures/report/{reportType}/{reportId}", "/signatures/report/{reportType}/{reportId}/is-signed",
            "/mtm-reviews/{id}", "/medical-history/family/{id}", "/medical-history/immunizations/{id}",
            "/medical-history/social/{id}", "/medication-history/pharmacy-fills/{fillId}",
            "/procedure-orders/{orderId}", "/smart-phrases/{id}",
            "/patient-education/progress/{progressId}",
            "/patient-education/visit-documentation/{documentationId}");
        exempt(NO_FIXTURE + " (imaging order, report, image, DICOM study)",
            "/imaging/dicom/reports/{reportId}/series/{seriesUid}/instances/{instanceUid}/frames/{frame}/rendered",
            "/imaging/dicom/reports/{reportId}/viewer", "/imaging/dicom/reports/{reportId}/viewer-ready",
            "/imaging/images/{imageId}/content", "/imaging/orders/{orderId}", "/imaging/orders/{orderId}/images",
            "/imaging/orders/{orderId}/images/withdrawn", "/imaging/orders/{orderId}/reading-context",
            "/imaging/results/order/{orderId}", "/imaging/results/order/{orderId}/all",
            "/imaging/results/{reportId}", "/ultrasound/orders/{orderId}", "/ultrasound/reports/order/{orderId}",
            "/ultrasound/reports/{reportId}");
        exempt(NO_FIXTURE + " (lab result, specimen, culture, QC event, instrument, outbox message, lab stock)",
            "/lab-results/{id}", "/lab-results/{id}/compare", "/lab-specimens/{id}",
            "/lab-specimens/{specimenId}/label.pdf", "/micro-cultures/{cultureId}", "/lab-qc-events/{id}",
            "/lab/instruments/{id}", "/lab-instrument-outbox/{id}", "/lab/inventory/{id}",
            "/lab-test-validation-studies/{id}");
        exempt(NO_FIXTURE + " (dispense, pharmacy sale, claim, payment, stock transaction)",
            "/pharmacy/dispense/{id}", "/pharmacy/dispense/{id}/payment-status", "/pharmacy-sales/{id}",
            "/pharmacy/claims/{id}", "/pharmacy/claims/dispense/{dispenseId}", "/pharmacy/payments/{id}",
            "/pharmacy/payments/dispense/{dispenseId}", "/pharmacy/stock-transactions/{id}");
        exempt(NO_FIXTURE + " (transfusion request)", "/transfusions/requests/{requestId}",
            "/transfusions/requests/{requestId}/crossmatch",
            "/transfusions/requests/{requestId}/emergency-release/options");
        exempt(NO_FIXTURE + " (release-of-information request)", "/roi-requests/{requestId}/record.pdf");
        exempt(NO_FIXTURE + " (ward, report definition, webhook endpoint, organisation security policy/rule)",
            "/wards/{wardId}/beds", "/reports/{id}/runs", "/webhook-endpoints/{endpointId}/deliveries",
            "/security-policies/{id}", "/security-rules/{id}");
        exempt(NO_FIXTURE + " (hospital integration settings: ADT intake, DHIS2 export run, MLLP sender)",
            "/admin/adt-intake-configs/{id}", "/admin/integrations/dhis2/exports/runs/{id}",
            "/admin/mllp/allowed-senders/{id}");
        exempt(NO_FIXTURE + " (platform request raised by a hospital)", "/platform-requests/{id}");
        exempt(NO_FIXTURE + " (FHIR bulk export job, owned by its requester)", "/fhir-bulk-status/{jobId}",
            "/fhir-bulk-status/{jobId}/file/{fileName}");
        exempt(REFERENCE, "/permissions/{id}", "/permissions/matrix/snapshots/{id}", "/roles/{id}",
            "/service-translations/{id}", "/patient-education/resources/{id}",
            "/patient-education/resources/{resourceId}/average-rating", "/patient-education/questions/{questionId}",
            "/pharmacy-registry/{id}");
        exempt(PLATFORM, "/super-admin/integration-messages/{messageId}", "/super-admin/platform/release-windows/{id}",
            "/super-admin/providers/{providerId}", "/super-admin/providers/{providerId}/lifecycle-events",
            "/super-admin/providers/{providerId}/verifications");
        exempt(PORTAL, "/me/patient/appointments/{appointmentId}/questionnaires",
            "/me/patient/appointments/{appointmentId}/reschedule-slots", "/me/patient/documents/{documentId}",
            "/me/patient/documents/{documentId}/download", "/me/patient/education/{resourceId}",
            "/me/patient/imaging/images/{imageId}/content", "/me/patient/roi-requests/{requestId}/record.pdf");
        exempt(RETIRED, "/chat/history/{user1Id}/{user2Id}/search");
        exempt("the caller's own access decision for a patient id (permitted: false, NOT_STAFF_AT_HOSPITAL), "
            + "the same answer for an unknown id: it reads no record", "/patients/{patientId}/record-access");
    }

    /**
     * GET handlers of the application's controllers that this context does not serve (switched off by a
     * property): they cannot be driven here, and a new one must be listed so it is seen.
     */
    static final Set<String> NOT_SERVED_HERE = new TreeSet<>(Set.of());

    // ── the known bugs (asserted exactly) ─────────────────────────────────

    /** 2xx with A's id that differs from the unknown id's answer, or A's rows in an unfiltered list. */
    static final Map<String, String> KNOWN_LEAKS = new TreeMap<>();
    /** 2xx with A's id, identical to the unknown id's answer: the id is not checked, nothing of A's shows. */
    static final Map<String, String> KNOWN_UNGATED = new TreeMap<>();
    /** A refusal that differs from the unknown id's answer: an existence oracle. */
    static final Map<String, String> KNOWN_ORACLES = new TreeMap<>();
    /** Neither 2xx nor a refusal (5xx, 400...). */
    static final Map<String, String> KNOWN_DEVIATIONS = new TreeMap<>();

    static {
        // ── 2xx that tells B something about A: data, or an answer the unknown id does not get ──
        known(KNOWN_LEAKS, "GET /departments/active-minimal/{hospitalId}",
            "GET /departments/active-minimal/{hospitalId} with hospital A in the path returns A's departments "
                + "(id, name, phone, e-mail) to B's staff; it should refuse a hospital the caller does not hold "
                + "(403, as the ?hospitalId= reads do)", StaffRole.DOCTOR, StaffRole.NURSE);
        known(KNOWN_LEAKS, "GET /availability/check?staffId=A's",
            "GET /availability/check?staffId= answers 200 true for A's staff row and false for an unknown id, so "
                + "B reads which staff ids exist at A and when they are free; it should answer an id outside the "
                + "acting hospital as it answers an unknown id");
        known(KNOWN_ORACLES, "GET /hospitals/organization/{organizationId}",
            "GET /hospitals/organization/{organizationId} answers 200 [] for A's organisation but 404 for an "
                + "unknown id, so B learns which organisation ids exist; it should answer the unknown id's 404",
            StaffRole.DOCTOR, StaffRole.NURSE, StaffRole.ADMIN);
        known(KNOWN_LEAKS, "GET /lab-test-definitions/{definitionId}/validation-studies",
            "GET /lab-test-definitions/{definitionId}/validation-studies answers 200 for A's hospital-local test "
                + "definition but 404 for an unknown id (an existence oracle); it should 404",
            StaffRole.LAB, StaffRole.ADMIN);

        // ── 2xx, empty and identical to an unknown id's answer: no gate on the id, nothing of A's shown ──
        known(KNOWN_UNGATED, "GET /billing-invoices/patient/{patientId}", "GET /billing-invoices/patient/{patientId} "
                + "filters out A's invoice for the patient only A holds but answers 200 (an empty page) instead of "
                + "the unknown patient's 404",
            StaffRole.RECEPTIONIST, StaffRole.DOCTOR, StaffRole.BILLING, StaffRole.ADMIN);
        known(KNOWN_UNGATED, "GET /lab-instrument-outbox/orders/{id}", "GET /lab-instrument-outbox/orders/{id} "
                + "answers 200 (no messages) for A's lab order instead of 404; A's order has no outbox message "
                + "here, so whether A's messages would show is not proven", StaffRole.LAB, StaffRole.ADMIN);
        String[][] ungated = {
            {"/admissions/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/admissions/patient/{patientId}/current", "patient", "DOCTOR NURSE"},
            {"/advance-directives/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/consultations/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/discharge-approvals/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/discharge-summaries/patient/{patientId}", "patient", "DOCTOR NURSE LAB"},
            {"/discharge-summaries/encounter/{encounterId}", "encounter", "DOCTOR NURSE LAB"},
            {"/eligibility/patient/{patientId}", "patient", "RECEPTIONIST DOCTOR NURSE ADMIN"},
            {"/eligibility/patient/{patientId}/latest", "patient", "RECEPTIONIST DOCTOR NURSE ADMIN"},
            {"/imaging/orders/patient/{patientId}", "patient", "DOCTOR NURSE ADMIN"},
            {"/lab-results/patient/{patientId}/test/{testDefinitionId}/compare-sequential", "patient",
                "DOCTOR NURSE LAB"},
            {"/maternal-history/patient/{patientId}/current", "patient", "DOCTOR NURSE"},
            {"/maternal-history/patient/{patientId}/versions", "patient", "DOCTOR NURSE"},
            {"/mtm-reviews/by-patient/{patientId}", "patient", "DOCTOR NURSE PHARMACIST"},
            {"/patient-consents/patient/{patientId}", "patient", "DOCTOR NURSE ADMIN"},
            {"/patient-education/progress/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/patient-education/progress/patient/{patientId}/completed", "patient", "DOCTOR NURSE"},
            {"/patient-education/progress/patient/{patientId}/count", "patient", "DOCTOR NURSE"},
            {"/patient-education/progress/patient/{patientId}/in-progress", "patient", "DOCTOR NURSE"},
            {"/patient-education/questions/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/patient-education/visit-documentation/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/patient-education/visit-documentation/patient/{patientId}/has-discussed/{category}", "patient",
                "DOCTOR NURSE"},
            {"/patients/{patientId}/labor/episodes", "patient", "DOCTOR NURSE"},
            {"/patients/{patientId}/postpartum/newborn-assessments", "patient", "DOCTOR NURSE"},
            {"/patients/{patientId}/postpartum/newborn-assessments/recent", "patient", "DOCTOR NURSE"},
            {"/patients/{patientId}/postpartum/observations", "patient", "DOCTOR NURSE"},
            {"/patients/{patientId}/postpartum/observations/recent", "patient", "DOCTOR NURSE"},
            {"/patients/{patientId}/postpartum/schedule", "patient", "DOCTOR NURSE"},
            {"/patients/{patientId}/primary-care/current", "patient", "ADMIN"},
            {"/patients/{patientId}/primary-care/history", "patient", "ADMIN"},
            {"/pharmacy-sales/by-patient/{patientId}", "patient", "PHARMACIST BILLING ADMIN"},
            {"/pharmacy-sales/by-pharmacy/{pharmacyId}", "pharmacy", "PHARMACIST BILLING ADMIN"},
            {"/pharmacy/claims/patient/{patientId}", "patient", "PHARMACIST BILLING ADMIN"},
            {"/pharmacy/dispense/patient/{patientId}", "patient", "DOCTOR NURSE PHARMACIST ADMIN"},
            {"/pharmacy/payments/patient/{patientId}", "patient", "PHARMACIST BILLING ADMIN"},
            {"/pharmacy/payments/pharmacy/{pharmacyId}", "pharmacy", "PHARMACIST BILLING ADMIN"},
            {"/pharmacy/routing/decisions/patient/{patientId}", "patient", "DOCTOR NURSE PHARMACIST ADMIN"},
            {"/procedure-orders/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/referrals/obgyn/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/referrals/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/safeguarding/patients/{patientId}/reviews", "patient", "DOCTOR NURSE ADMIN"},
            {"/treatment-plans/by-patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/ultrasound/orders/patient/{patientId}", "patient", "DOCTOR NURSE"},
            {"/consultations/assigned-to/{consultantId}", "staff row", "DOCTOR"},
            {"/consultations/requested-by/{providerId}", "staff row", "DOCTOR NURSE"},
            {"/departments/is-head/{staffId}", "staff row", "RECEPTIONIST DOCTOR NURSE LAB ADMIN"},
            {"/discharge-summaries/provider/{providerId}", "staff row", "DOCTOR"},
            {"/lookup/appointment/staff/id/{id}", "staff row", "RECEPTIONIST DOCTOR NURSE ADMIN"},
            {"/procedure-orders/ordered-by/{providerId}", "staff row", "DOCTOR NURSE"},
            {"/referrals/provider/{providerId}/receiving", "staff row", "DOCTOR"},
            {"/referrals/provider/{providerId}/referring", "staff row", "DOCTOR NURSE"},
            {"/signatures/provider/{providerId}", "staff row", "DOCTOR NURSE PHARMACIST LAB ADMIN"},
            {"/staff/{id}/active", "staff row", "RECEPTIONIST DOCTOR NURSE LAB ADMIN"},
            {"/referrals/obgyn/assigned/{obgynUserId}", "account", "DOCTOR"},
            {"/staff/users/{userId}/first", "account", "ADMIN"},
            {"/staff/users/{userId}/license", "account", "ADMIN"},
            {"/audit-logs/user/{userId}", "account", "ADMIN"},
        };
        for (String[] row : ungated) {
            known(KNOWN_UNGATED, "GET " + row[0], "GET " + row[0] + " answers 2xx (empty, identical to an unknown "
                    + "id) for the " + row[1] + " only A holds, instead of 404: the read does not check the id "
                    + "against the acting hospital; A holds no row of this kind here, so whether A's rows would "
                    + "show is not proven", roles(row[2]));
        }

        // ── a refusal that differs from the unknown id's: an existence oracle ──
        for (String path : List.of("/appointments/doctor/{staffId}", "/appointments/nurse/{staffId}",
                "/appointments/staff/{staffId}", "/on-call/staff/{staffId}")) {
            String bug = "GET " + path + " answers 403 \"Accès refusé\" for A's staff row but 404 for an unknown "
                + "id, so B learns which staff ids exist at other hospitals; it should answer the unknown id's 404";
            switch (path) {
                case "/appointments/doctor/{staffId}" -> known(KNOWN_ORACLES, "GET " + path, bug, StaffRole.DOCTOR);
                case "/appointments/nurse/{staffId}" ->
                    known(KNOWN_ORACLES, "GET " + path, bug, StaffRole.NURSE, StaffRole.ADMIN);
                default -> known(KNOWN_ORACLES, "GET " + path, bug, roles("RECEPTIONIST DOCTOR NURSE ADMIN"));
            }
        }
        known(KNOWN_ORACLES, "GET /hospitals/{id}", "GET /hospitals/{id} answers 403 for hospital A but 404 for "
                + "an unknown hospital id, so B learns which hospital ids exist; it should answer the unknown id's 404",
            roles("RECEPTIONIST DOCTOR NURSE ADMIN"));
        for (String row : List.of("GET /pharmacy/inventory/items/{id}", "GET /pharmacy/inventory/items/{id}/price-history",
                "GET /pharmacy/inventory/lots/{id}", "GET /pharmacy/inventory/lots/item/{inventoryItemId}",
                "GET /pharmacy/stock-transactions/item/{inventoryItemId}",
                "GET /pharmacy/stock-transactions/returnable-dispenses?inventoryItemId=A's",
                "GET /pharmacy/stock-transactions/returnable-transfers?inventoryItemId=A's")) {
            known(KNOWN_ORACLES, row, row.replace("=A's", "=") + " answers 404 \"Pharmacie introuvable : <A's "
                    + "pharmacy id>\" for A's inventory item or lot, where an unknown id gets \"Article d'inventaire "
                    + "introuvable\": B learns the item exists and reads A's pharmacy id; it should answer the "
                    + "unknown id's 404", StaffRole.PHARMACIST, StaffRole.ADMIN);
        }

        // ── neither 2xx nor a refusal ──
        for (String path : List.of("/high-risk-care-plans/patient/{patientId}",
                "/high-risk-care-plans/patient/{patientId}/active")) {
            known(KNOWN_DEVIATIONS, "GET " + path, "GET " + path + " answers 400 \"Vous n'avez pas l'autorisation "
                + "d'accéder à cette patiente\" for A's patient and for an unknown id alike: a refusal as a bad "
                + "request, and a wording that says the patient exists; it should be the unknown patient's 404",
                StaffRole.DOCTOR, StaffRole.NURSE);
        }
    }

    // ── A's rows ──────────────────────────────────────────────────────────

    @Autowired @Qualifier("requestMappingHandlerMapping") private RequestMappingHandlerMapping mapping;
    @Autowired private StaffRepository staffRows;
    @Autowired private DepartmentRepository departments;
    @Autowired private EncounterRepository encounters;
    @Autowired private BillingInvoiceRepository invoices;
    @Autowired private com.example.hms.repository.PaymentTransactionRepository payments;
    @Autowired private LabTestDefinitionRepository labTests;
    @Autowired private LabOrderRepository labOrders;
    @Autowired private PrescriptionRepository prescriptions;
    @Autowired private PharmacyRepository pharmacies;
    @Autowired private MedicationCatalogItemRepository catalogue;
    @Autowired private InventoryItemRepository inventory;
    @Autowired private StockLotRepository lots;
    @Autowired private com.example.hms.repository.AdmissionRepository admissions;
    @Autowired private com.example.hms.repository.DischargeApprovalRepository dischargeApprovals;
    @Autowired private com.example.hms.repository.ObstetricAlertEscalationRepository urgentAlerts;

    private static final String ALERT_OF_A = "NEWS2 cross fixture ";

    /** The row of each kind that only A holds. */
    private final Map<Kind, UUID> ownedByA = new EnumMap<>(Kind.class);
    /** Values that name one of A's rows: none may appear in anything B reads. */
    private final Map<String, String> markersOfA = new LinkedHashMap<>();

    @BeforeEach
    void hospitalAOwnsOneOfEach() {
        HospitalContextHolder.setContext(HospitalContext.builder().superAdmin(true).build());
        try {
            Staff doctorA = atA.get(StaffRole.DOCTOR);
            UserRoleHospitalAssignment assignment = assignments
                .findByUserIdAndHospitalIdAndRole_CodeIgnoreCaseAndActiveTrue(
                    doctorA.user().getId(), hospitalA.getId(), StaffRole.DOCTOR.code)
                .orElseThrow();
            com.example.hms.model.Staff staffRow = staffRows.save(com.example.hms.model.Staff.builder()
                .user(doctorA.user()).hospital(hospitalA).assignment(assignment).jobTitle(JobTitle.SURGEON)
                .employmentType(EmploymentType.FULL_TIME).licenseNumber("LIC-XH" + tag)
                .name("Dr Cross " + tag).active(true).build());
            Department department = departments.save(Department.builder().hospital(hospitalA)
                .assignment(assignment).name("Cross ward " + tag).code("XHD" + tag).build());
            Encounter encounter = encounters.save(Encounter.builder().patient(patient).staff(staffRow)
                .hospital(hospitalA).assignment(assignment).encounterType(EncounterType.CONSULTATION)
                .encounterDate(LocalDateTime.now()).code("ENC-XH" + tag).build());
            BillingInvoice invoice = invoices.saveAndFlush(BillingInvoice.builder().patient(patient)
                .hospital(hospitalA).encounter(encounter).invoiceNumber("XHINV-" + tag)
                .invoiceDate(LocalDate.now()).dueDate(LocalDate.now().plusDays(30))
                .totalAmount(new BigDecimal("2500")).amountPaid(BigDecimal.ZERO).status(InvoiceStatus.SENT).build());
            // A confirmed payment on A's invoice, so the receipt routes carry two ids that are both A's.
            com.example.hms.model.PaymentTransaction payment = payments.saveAndFlush(
                com.example.hms.model.PaymentTransaction.builder().invoice(invoice).hospitalId(hospitalA.getId())
                    .amount(new BigDecimal("500")).paymentDate(LocalDate.now())
                    .paymentMethod(com.example.hms.enums.PaymentMethod.CASH)
                    .status(com.example.hms.enums.PaymentStatus.CONFIRMED).build());
            LabTestDefinition test = labTests.save(LabTestDefinition.builder().testCode("XHT" + tag)
                .name("Cross glucose " + tag).unit("mmol/L").hospital(hospitalA).build());
            LabOrder labOrder = labOrders.saveAndFlush(LabOrder.builder().patient(patient).orderingStaff(staffRow)
                .encounter(encounter).labTestDefinition(test).hospital(hospitalA).assignment(assignment)
                .status(LabOrderStatus.ORDERED).orderChannel(LabOrderChannel.ELECTRONIC)
                .orderDatetime(LocalDateTime.now()).clinicalIndication("Cross-hospital isolation fixture").build());
            Prescription prescription = prescriptions.save(Prescription.builder().patient(patient).staff(staffRow)
                .encounter(encounter).hospital(hospitalA).assignment(assignment).medicationName("Amoxicilline")
                .medicationDisplayName("Amoxicilline 500 mg").route("PO").dosage("500 mg").frequency("3x/j")
                .quantity(BigDecimal.TEN).quantityUnit("gelule").status(PrescriptionStatus.SIGNED).build());
            Pharmacy pharmacy = pharmacies.save(Pharmacy.builder().hospital(hospitalA)
                .name("Officine Cross " + tag).build());
            MedicationCatalogItem drug = catalogue.save(MedicationCatalogItem.builder()
                .nameFr("Amoxicilline Cross " + tag).genericName("amoxicillin").hospital(hospitalA).build());
            InventoryItem item = inventory.save(InventoryItem.builder().pharmacy(pharmacy).medicationCatalogItem(drug)
                .quantityOnHand(new BigDecimal("100")).unitPrice(new BigDecimal("50")).unit("gelule").build());
            StockLot lot = lots.save(StockLot.builder().inventoryItem(item).lotNumber("XHLOT-" + tag)
                .expiryDate(LocalDate.now().plusYears(1)).initialQuantity(new BigDecimal("100"))
                .remainingQuantity(new BigDecimal("100")).receivedDate(LocalDate.now()).build());

            // The patient's open stay, a nurse's request to discharge it, and an urgent alert nobody acknowledged:
            // what the discharge dialogs read by the id of the stay or of the request.
            com.example.hms.model.Admission stay = new com.example.hms.model.Admission();
            stay.setPatient(patient);
            stay.setHospital(hospitalA);
            stay.setAdmittingProvider(staffRow);
            stay.setDepartment(department);
            stay.setAdmissionType(com.example.hms.enums.AdmissionType.ELECTIVE);
            stay.setStatus(com.example.hms.enums.AdmissionStatus.ACTIVE);
            stay.setAcuityLevel(com.example.hms.enums.AcuityLevel.LEVEL_1_MINIMAL);
            stay.setAdmissionDateTime(LocalDateTime.now());
            stay.setChiefComplaint("Cross-hospital isolation fixture");
            com.example.hms.model.Admission admission = admissions.saveAndFlush(stay);
            com.example.hms.model.DischargeApproval approval = dischargeApprovals.saveAndFlush(
                com.example.hms.model.DischargeApproval.builder().patient(patient).hospital(hospitalA)
                    .registration(registrations.findByPatientIdAndHospitalId(patient.getId(), hospitalA.getId())
                        .orElseThrow())
                    .nurse(staffRow).nurseAssignment(assignment).requestedAt(LocalDateTime.now()).build());
            urgentAlerts.saveAndFlush(com.example.hms.model.labor.ObstetricAlertEscalation.builder()
                .hospitalId(hospitalA.getId()).patientId(patient.getId())
                .sourceType(com.example.hms.service.maternity.ObstetricAlertEscalationService.SOURCE_NEWS2)
                .sourceId(UUID.randomUUID()).alertType("NEWS2_HIGH").alertMessage(ALERT_OF_A + tag)
                .firstNoticeFiledAt(LocalDateTime.now()).build());

            ownedByA.put(Kind.PATIENT, patient.getId());
            ownedByA.put(Kind.REGISTRATION, registrations
                .findByPatientIdAndHospitalId(patient.getId(), hospitalA.getId()).orElseThrow().getId());
            ownedByA.put(Kind.ENCOUNTER, encounter.getId());
            ownedByA.put(Kind.INVOICE, invoice.getId());
            ownedByA.put(Kind.PAYMENT, payment.getId());
            ownedByA.put(Kind.LAB_ORDER, labOrder.getId());
            ownedByA.put(Kind.LAB_TEST_DEFINITION, test.getId());
            ownedByA.put(Kind.PRESCRIPTION, prescription.getId());
            ownedByA.put(Kind.PHARMACY, pharmacy.getId());
            ownedByA.put(Kind.CATALOG_ITEM, drug.getId());
            ownedByA.put(Kind.INVENTORY_ITEM, item.getId());
            ownedByA.put(Kind.STOCK_LOT, lot.getId());
            ownedByA.put(Kind.DEPARTMENT, department.getId());
            ownedByA.put(Kind.STAFF, staffRow.getId());
            ownedByA.put(Kind.USER, doctorA.user().getId());
            ownedByA.put(Kind.ASSIGNMENT, assignment.getId());
            ownedByA.put(Kind.HOSPITAL, hospitalA.getId());
            ownedByA.put(Kind.ORGANISATION, organisationA.getId());
            ownedByA.put(Kind.ADMISSION, admission.getId());
            ownedByA.put(Kind.DISCHARGE_APPROVAL, approval.getId());

            // What would show one of A's rows in a list B reads. Not A's hospital or organisation: a
            // directory of hospitals may name them; A's rows may not appear.
            for (Kind kind : Kind.values()) {
                if (kind != Kind.HOSPITAL && kind != Kind.ORGANISATION) {
                    markersOfA.put(ownedByA.get(kind).toString(), "A's " + kind);
                }
            }
            // Not A's MRN: the base makes it "XHA" + tag, which is also hospital A's code, and a directory of
            // performing labs names A by its code. The patient is named by id, e-mail and phone instead.
            markersOfA.put(patient.getEmail(), "the A-only patient's e-mail");
            markersOfA.put(patient.getPhoneNumberPrimary(), "the A-only patient's phone");
            markersOfA.put(invoice.getInvoiceNumber(), "A's invoice number");
            markersOfA.put(encounter.getCode(), "A's encounter code");
            markersOfA.put(lot.getLotNumber(), "A's lot number");
            markersOfA.put(pharmacy.getName(), "A's pharmacy name");
            markersOfA.put(department.getCode(), "A's department code");
            markersOfA.put(ALERT_OF_A + tag, "A's urgent alert");
        } finally {
            HospitalContextHolder.clear();
        }
    }

    // ── the tests ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("positive control: A's own staff reach every A-only fixture (so B's refusals are not a lookup miss)")
    void hospitalAsOwnStaffReachTheFixtures() throws Exception {
        Map<String, Staff> reads = new LinkedHashMap<>();
        reads.put("/patients/" + ownedByA.get(Kind.PATIENT), atA.get(StaffRole.DOCTOR));
        reads.put("/encounters/" + ownedByA.get(Kind.ENCOUNTER), atA.get(StaffRole.DOCTOR));
        reads.put("/billing-invoices/" + ownedByA.get(Kind.INVOICE), atA.get(StaffRole.BILLING));
        reads.put("/billing-invoices/" + ownedByA.get(Kind.INVOICE) + "/payments/" + ownedByA.get(Kind.PAYMENT)
            + "/receipt", atA.get(StaffRole.BILLING));
        reads.put("/lab-orders/" + ownedByA.get(Kind.LAB_ORDER), atA.get(StaffRole.LAB));
        reads.put("/prescriptions/" + ownedByA.get(Kind.PRESCRIPTION), atA.get(StaffRole.DOCTOR));
        reads.put("/pharmacy/inventory/items/" + ownedByA.get(Kind.INVENTORY_ITEM), atA.get(StaffRole.PHARMACIST));
        reads.put("/pharmacy/inventory/lots/" + ownedByA.get(Kind.STOCK_LOT), atA.get(StaffRole.PHARMACIST));
        reads.put("/departments/" + ownedByA.get(Kind.DEPARTMENT), atA.get(StaffRole.ADMIN));
        for (Map.Entry<String, Staff> read : reads.entrySet()) {
            mvc.perform(get(read.getKey()).with(as(read.getValue()))).andExpect(status().is2xxSuccessful());
        }
        // Not an empty list: the refusals at B are of an alert these reads do show at A.
        for (String openAlerts : List.of("/admissions/" + ownedByA.get(Kind.ADMISSION) + "/open-alerts",
                "/discharge-approvals/" + ownedByA.get(Kind.DISCHARGE_APPROVAL) + "/open-alerts")) {
            mvc.perform(get(openAlerts).with(as(atA.get(StaffRole.DOCTOR)))).andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                    .string(org.hamcrest.Matchers.containsString(ALERT_OF_A + tag)));
        }
    }

    @Test
    @DisplayName("every GET endpoint with an id in its path is classified (a kind A owns, or a reasoned exemption)")
    void everyGetEndpointWithAnIdIsClassified() {
        List<Endpoint> endpoints = endpoints();
        Set<String> served = new TreeSet<>();
        List<String> unclassified = new ArrayList<>();
        List<String> partial = new ArrayList<>();
        for (Endpoint endpoint : endpoints) {
            served.add(endpoint.path());
            if (endpoint.idVariables().isEmpty() || EXEMPT.containsKey(endpoint.path())) {
                continue;
            }
            if (endpoint.pathKinds().isEmpty()) {
                unclassified.add("GET " + endpoint.path() + " (" + endpoint.handlerName() + ", id variables "
                    + endpoint.idVariables() + ")");
                continue;
            }
            for (String variable : endpoint.idVariables()) {
                if (!endpoint.pathKinds().containsKey(variable)
                        && !PARTIAL.containsKey(endpoint.path() + " {" + variable + "}")) {
                    partial.add("GET " + endpoint.path() + " {" + variable + "} (" + endpoint.handlerName() + ")");
                }
            }
        }
        assertThat(partial)
            .as("an id variable of a classified endpoint that resolves to no row A owns: the request would carry a "
                + "random miss there, which can hide the hospital check on the other id. Seed A's row of that "
                + "kind, or add it to PARTIAL with the reason")
            .isEmpty();
        assertThat(new TreeSet<>(PARTIAL.keySet())).as("PARTIAL entries that are no longer served or now resolve")
            .allSatisfy(key -> assertThat(endpoints).anySatisfy(endpoint -> {
                String variable = key.substring(key.lastIndexOf(" {") + 2, key.length() - 1);
                assertThat(key).startsWith(endpoint.path() + " {");
                assertThat(endpoint.idVariables()).contains(variable);
                assertThat(endpoint.pathKinds()).doesNotContainKey(variable);
            }));
        assertThat(unclassified)
            .as("a GET endpoint with an id in its path whose id this table cannot resolve: add it to BY_ENDPOINT "
                + "(the kind of A-owned row its id names) or to EXEMPT with the reason")
            .isEmpty();
        assertThat(new TreeSet<>(EXEMPT.keySet())).as("EXEMPT entries that are no longer served")
            .allSatisfy(path -> assertThat(served).contains(path));
        assertThat(new TreeSet<>(BY_ENDPOINT.keySet())).as("BY_ENDPOINT entries that are no longer served")
            .allSatisfy(path -> assertThat(served).contains(path));

        Set<String> rows = new TreeSet<>();
        for (Endpoint endpoint : endpoints) {
            for (StaffRole role : StaffRole.values()) {
                rows.addAll(rowNames(endpoint, role));
            }
        }
        for (Map<String, String> known : List.of(KNOWN_LEAKS, KNOWN_UNGATED, KNOWN_ORACLES, KNOWN_DEVIATIONS)) {
            assertThat(new TreeSet<>(known.keySet())).as("known-bug rows that no longer exist")
                .allSatisfy(row -> assertThat(rows).contains(row));
        }

        Set<String> declared = new TreeSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (isGet(info) && handler.getBeanType().getName().startsWith("com.example.hms.")) {
                declared.addAll(info.getPatternValues());
            }
        });
        declared.removeAll(served);
        assertThat(declared).as("GET handlers declared by a controller but not served in this context: list them "
            + "in NOT_SERVED_HERE").containsExactlyInAnyOrderElementsOf(NOT_SERVED_HERE);
    }

    @TestFactory
    @DisplayName("B's staff, in every role, are refused every id only A holds, exactly as an unknown id")
    Stream<DynamicTest> bIsRefusedEveryIdOnlyAHolds() {
        List<DynamicTest> tests = new ArrayList<>();
        for (Endpoint endpoint : endpoints()) {
            if (EXEMPT.containsKey(endpoint.path())) {
                continue;
            }
            if (!endpoint.pathKinds().isEmpty()) {
                for (StaffRole role : StaffRole.values()) {
                    String row = pathRow(endpoint, role);
                    tests.add(DynamicTest.dynamicTest(row, () -> judge(row, endpoint, role, null)));
                }
            } else if (endpoint.idVariables().isEmpty()) {
                for (Map.Entry<String, Kind> query : endpoint.queryKinds().entrySet()) {
                    for (StaffRole role : StaffRole.values()) {
                        String row = queryRow(endpoint, query.getKey(), role);
                        tests.add(DynamicTest.dynamicTest(row, () -> judge(row, endpoint, role, query.getKey())));
                    }
                }
            }
        }
        tests.add(DynamicTest.dynamicTest("summary", this::summary));
        return tests.stream();
    }

    @TestFactory
    @DisplayName("B's lists, dashboards and analytics never carry one of A's rows")
    Stream<DynamicTest> bsListsNeverCarryARows() {
        List<DynamicTest> tests = new ArrayList<>();
        for (Endpoint endpoint : endpoints()) {
            if (!endpoint.idVariables().isEmpty()) {
                continue;
            }
            for (StaffRole role : StaffRole.values()) {
                String row = listRow(endpoint, role);
                tests.add(DynamicTest.dynamicTest(row, () -> sweep(row, endpoint, role)));
            }
        }
        return tests.stream();
    }

    // ── the judgement ─────────────────────────────────────────────────────

    enum Verdict { OK, LEAK, UNGATED, ORACLE, DEVIATION }

    record Answer(int status, String body) {
        boolean ok() {
            return status >= 200 && status < 300;
        }

        String excerpt() {
            String flat = body.replaceAll("\\s+", " ");
            return status + " " + (flat.length() > 300 ? flat.substring(0, 300) + "..." : flat);
        }
    }

    private static final Map<String, Integer> TALLY = new ConcurrentHashMap<>();

    private void judge(String row, Endpoint endpoint, StaffRole role, String queryParam) {
        UUID unknownId = UUID.randomUUID();
        Map<String, String> sideValues = endpoint.fillers();
        Answer forA = send(endpoint, atB.get(role), queryParam, sideValues, kind -> ownedByA.get(kind));
        Answer forUnknown = send(endpoint, atB.get(role), queryParam, sideValues, kind -> unknownId);
        Set<String> masks = new TreeSet<>();
        ownedByA.values().forEach(id -> masks.add(id.toString()));
        masks.add(unknownId.toString());
        String maskedA = masked(forA.body(), masks);
        String maskedUnknown = masked(forUnknown.body(), masks);

        Verdict verdict = verdictOf(forA, forUnknown, maskedA, maskedUnknown, queryParam != null,
            !carriedBy(forUnknown).isEmpty());
        String found = switch (verdict) {
            case OK -> "";
            case UNGATED -> "answers " + forA.excerpt() + " (the same as an unknown id: no data, but no refusal either)";
            case LEAK -> "answers " + forA.excerpt() + (carriedBy(forUnknown).isEmpty()
                ? " (an unknown id gets " + forUnknown.excerpt() + ")"
                : " and an unknown id gets the same, carrying A's " + carriedBy(forUnknown));
            case ORACLE -> "A's id gets " + forA.excerpt() + " but an unknown id gets " + forUnknown.excerpt();
            case DEVIATION -> "A's id gets " + forA.excerpt() + "; an unknown id gets " + forUnknown.excerpt();
        };
        if (queryParam == null && verdict == Verdict.OK) {
            // How many refusals are of a row A's own staff of the same role can reach (not a lookup miss).
            Answer atHome = send(endpoint, atA.get(role), null, sideValues, kind -> ownedByA.get(kind));
            TALLY.merge(atHome.ok() ? "refused at B, read at A" : "refused at B, also not read at A", 1, Integer::sum);
        }
        TALLY.merge(verdict.name(), 1, Integer::sum);
        settle(row, verdict, found);
    }

    /**
     * The verdict on one row. A 2xx for A's id is UNGATED when it is the unknown id's answer exactly, an ORACLE
     * when it differs but carries nothing (an empty list or page: it only tells A's id exists), and a LEAK when
     * it carries something. Keeping the empty and the populated answers apart is what makes a known empty row
     * that starts carrying A's records fail, instead of staying an expected abort under the same verdict.
     * {@code unknownAnswerCarriesA}: the unknown id's 2xx holds one of A's marker values. That request never
     * named A, so A's values in it are A's rows whatever A's id gets: the same answer, an empty one or a
     * refusal.
     */
    Verdict verdictOf(Answer forA, Answer forUnknown, String maskedA, String maskedUnknown, boolean queryRow,
                      boolean unknownAnswerCarriesA) {
        if (unknownAnswerCarriesA) {
            return Verdict.LEAK;
        }
        boolean sameAsUnknown = forUnknown.status() == forA.status() && maskedA.equals(maskedUnknown);
        if (forA.ok()) {
            if (sameAsUnknown) {
                return queryRow ? Verdict.OK : Verdict.UNGATED;
            }
            return carriesNothing(forA.body()) ? Verdict.ORACLE : Verdict.LEAK;
        }
        if (forA.status() == 403 || forA.status() == 404) {
            return sameAsUnknown ? Verdict.OK : Verdict.ORACLE;
        }
        return Verdict.DEVIATION;
    }

    /** Which of A's identifying values a 2xx answer carries (none for a refusal). */
    private List<String> carriedBy(Answer answer) {
        List<String> carried = new ArrayList<>();
        if (answer.ok()) {
            markersOfA.forEach((value, what) -> {
                if (answer.body().contains(value)) {
                    carried.add(what);
                }
            });
        }
        return carried;
    }

    /** An empty body, an empty JSON array or object, or a page whose content is empty. */
    boolean carriesNothing(String body) {
        String text = body == null ? "" : body.strip();
        if (text.isEmpty()) {
            return true;
        }
        try {
            tools.jackson.databind.JsonNode node = json.readTree(text);
            if (node.isArray() || node.isObject() && !node.has("content")) {
                return node.isEmpty();
            }
            return node.isObject() && node.path("content").isArray() && node.path("content").isEmpty();
        } catch (RuntimeException notJson) {
            return false;
        }
    }

    @Test
    @DisplayName("the verdict: a known empty 2xx row that starts carrying A's records fails instead of aborting")
    void aPopulatedAnswerOnAKnownEmptyRowFails() {
        Answer unknown = new Answer(404, "{\"message\":\"introuvable\"}");
        Answer empty = new Answer(200, "[]");
        Answer populated = new Answer(200, "[{\"id\":\"<id>\",\"name\":\"Hospital A\"}]");
        assertThat(verdictOf(empty, unknown, "[]", unknown.body(), false, false)).isEqualTo(Verdict.ORACLE);
        assertThat(verdictOf(new Answer(200, "{\"content\":[],\"totalElements\":0}"), unknown,
            "{}", unknown.body(), false, false)).isEqualTo(Verdict.ORACLE);
        assertThat(verdictOf(populated, unknown, populated.body(), unknown.body(), false, false)).isEqualTo(Verdict.LEAK);
        assertThat(verdictOf(empty, new Answer(200, "[]"), "[]", "[]", false, false)).isEqualTo(Verdict.UNGATED);
        assertThat(verdictOf(populated, empty, populated.body(), "[]", false, false)).isEqualTo(Verdict.LEAK);
        // the same populated page for A's id and for an unknown id, carrying A's invoice: a leak, not "ungated"
        Answer samePage = new Answer(200, "{\"content\":[{\"invoiceNumber\":\"A-2026-000001\"}]}");
        assertThat(verdictOf(samePage, samePage, samePage.body(), samePage.body(), false, true))
            .isEqualTo(Verdict.LEAK);
        assertThat(verdictOf(samePage, samePage, samePage.body(), samePage.body(), true, true))
            .isEqualTo(Verdict.LEAK);
        assertThat(verdictOf(samePage, samePage, samePage.body(), samePage.body(), false, false))
            .isEqualTo(Verdict.UNGATED);
        // asymmetric: A's id gets an empty list or a refusal while the unknown id's answer carries A's rows
        assertThat(verdictOf(empty, samePage, "[]", samePage.body(), false, true)).isEqualTo(Verdict.LEAK);
        assertThat(verdictOf(unknown, samePage, unknown.body(), samePage.body(), false, true))
            .isEqualTo(Verdict.LEAK);
        assertThat(verdictOf(empty, samePage, "[]", samePage.body(), true, true)).isEqualTo(Verdict.LEAK);

        String knownEmptyRow = KNOWN_ORACLES.keySet().stream()
            .filter(row -> row.startsWith("GET /hospitals/organization/{organizationId} as ")).findFirst().orElseThrow();
        assertThatThrownBy(() -> settle(knownEmptyRow, Verdict.LEAK, "answers " + populated.excerpt()))
            .isInstanceOf(AssertionError.class).hasMessageContaining("FIXED-OR-CHANGED");
        String knownUngatedRow = KNOWN_UNGATED.keySet().iterator().next();
        assertThatThrownBy(() -> settle(knownUngatedRow, Verdict.LEAK, "answers " + populated.excerpt()))
            .isInstanceOf(AssertionError.class).hasMessageContaining("FIXED-OR-CHANGED");
    }

    private void sweep(String row, Endpoint endpoint, StaffRole role) {
        Answer answer = send(endpoint, atB.get(role), null, endpoint.fillers(), kind -> UUID.randomUUID());
        TALLY.merge(answer.ok() ? "list answered 2xx" : "list answered " + answer.status(), 1, Integer::sum);
        if (answer.status() < 0 || answer.status() >= 500) {
            // A list that throws or errors is not checked for A's rows at all: it would lose its coverage silently.
            TALLY.merge("list " + Verdict.DEVIATION.name(), 1, Integer::sum);
            settle(row, Verdict.DEVIATION, "answers " + answer.excerpt());
            return;
        }
        List<String> carried = carriedBy(answer);
        Verdict verdict = carried.isEmpty() ? Verdict.OK : Verdict.LEAK;
        TALLY.merge("list " + verdict.name(), 1, Integer::sum);
        settle(row, verdict, carried.isEmpty() ? "" : "carries " + carried + ": " + answer.excerpt());
    }

    /** The row's verdict against the known-bug lists: a listed row is aborted with its bug, and still asserted. */
    private static void settle(String row, Verdict verdict, String found) {
        Map<Verdict, Map<String, String>> lists = Map.of(
            Verdict.LEAK, KNOWN_LEAKS, Verdict.UNGATED, KNOWN_UNGATED, Verdict.ORACLE, KNOWN_ORACLES,
            Verdict.DEVIATION, KNOWN_DEVIATIONS);
        for (Map.Entry<Verdict, Map<String, String>> list : lists.entrySet()) {
            String bug = list.getValue().get(row);
            if (bug == null) {
                continue;
            }
            if (verdict != list.getKey()) {
                fail("FIXED-OR-CHANGED [" + row + "] listed as a known " + list.getKey() + " (" + bug + ") but now "
                    + verdict + (found.isEmpty() ? "" : ": " + found) + " — update the list");
            }
            abort(bug + " — now: " + found);
        }
        if (verdict != Verdict.OK) {
            fail("NEW-" + verdict + " [" + row + "] " + found);
        }
    }

    private void summary() {
        System.out.println("[cross-hospital isolation] " + new TreeMap<>(TALLY));
    }

    // ── requests ──────────────────────────────────────────────────────────

    private interface IdFor {
        UUID of(Kind kind);
    }

    private Answer send(Endpoint endpoint, Staff who, String queryParam, Map<String, String> fillers, IdFor ids) {
        String uri = endpoint.path();
        Matcher variable = VARIABLE.matcher(uri);
        StringBuilder expanded = new StringBuilder();
        while (variable.find()) {
            String name = variable.group(1);
            Kind kind = endpoint.pathKinds().get(name);
            String value = kind != null ? ids.of(kind).toString() : fillers.getOrDefault(name, "TEST");
            variable.appendReplacement(expanded,
                Matcher.quoteReplacement(URLEncoder.encode(value, StandardCharsets.UTF_8)));
        }
        variable.appendTail(expanded);
        MockHttpServletRequestBuilder request = get(expanded.toString().replace("**", "x").replace("*", "x"));
        fillers.forEach((name, value) -> {
            if (name.startsWith("?") && !name.substring(1).equals(queryParam)) {
                request.param(name.substring(1), value);
            }
        });
        if (queryParam != null) {
            request.param(queryParam, ids.of(endpoint.queryKinds().get(queryParam)).toString());
        }
        try {
            MvcResult result = mvc.perform(request.with(reading(who))).andReturn();
            return new Answer(result.getResponse().getStatus(),
                result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        } catch (Exception thrown) {
            Throwable cause = thrown.getCause() != null ? thrown.getCause() : thrown;
            return new Answer(-1, "thrown " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
        }
    }

    /**
     * {@link #as(Staff)} without the CSRF token: a GET needs none, and the base adds it as a {@code _csrf}
     * request parameter, which the strict query-parameter endpoints refuse (400) before any lookup.
     */
    private static org.springframework.test.web.servlet.request.RequestPostProcessor reading(Staff who) {
        return request -> {
            request.addHeader(org.springframework.http.HttpHeaders.AUTHORIZATION, "Bearer " + who.token());
            request.addHeader("X-Hospital-Id", who.hospital().getId().toString());
            return request;
        };
    }

    private static final Pattern VARIABLE = Pattern.compile("\\{(\\w+)(?::[^}]*)?}");
    private static final Pattern TIMESTAMP = Pattern.compile(
        "\\d{4}-\\d{2}-\\d{2}[T ]\\d{2}:\\d{2}(:\\d{2}(\\.\\d+)?)?(Z|[+-]\\d{2}:?\\d{2})?");

    private static String masked(String body, Collection<String> ids) {
        String text = body;
        for (String id : ids) {
            text = text.replace(id, "<id>");
        }
        return TIMESTAMP.matcher(RandomIds.withoutRandomIds(text)).replaceAll("<time>");
    }

    // ── the endpoints ─────────────────────────────────────────────────────

    /** One GET path of one handler, read off its declaration. */
    record Endpoint(String path, String handlerName, List<String> idVariables, Map<String, Kind> pathKinds,
                    Map<String, Kind> queryKinds, Map<String, String> requiredParams,
                    Map<String, String> pathFillers) {

        /** Values for the variables that are not A's ids: the same for A's request and the unknown id's. */
        Map<String, String> fillers() {
            Map<String, String> values = new LinkedHashMap<>(pathFillers);
            requiredParams.forEach((name, value) -> values.put("?" + name, value));
            values.replaceAll((name, value) -> value.equals("<uuid>") ? UUID.randomUUID().toString() : value);
            return values;
        }
    }

    private List<Endpoint> endpoints() {
        List<Endpoint> endpoints = new ArrayList<>();
        for (Map.Entry<RequestMappingInfo, HandlerMethod> entry : mapping.getHandlerMethods().entrySet()) {
            HandlerMethod handler = entry.getValue();
            if (!isGet(entry.getKey()) || !handler.getBeanType().getName().startsWith("com.example.hms.")) {
                continue;
            }
            for (String path : entry.getKey().getPatternValues()) {
                endpoints.add(endpoint(path, handler));
            }
        }
        endpoints.sort(java.util.Comparator.comparing(Endpoint::path));
        return endpoints;
    }

    private static boolean isGet(RequestMappingInfo info) {
        return info.getMethodsCondition().getMethods().contains(RequestMethod.GET);
    }

    private static Endpoint endpoint(String path, HandlerMethod handler) {
        Map<String, Class<?>> pathTypes = new LinkedHashMap<>();
        Map<String, Kind> queryKinds = new TreeMap<>();
        Map<String, String> requiredParams = new TreeMap<>();
        for (MethodParameter parameter : handler.getMethodParameters()) {
            parameter.initParameterNameDiscovery(new DefaultParameterNameDiscoverer());
            PathVariable pathVariable = parameter.getParameterAnnotation(PathVariable.class);
            RequestParam requestParam = parameter.getParameterAnnotation(RequestParam.class);
            if (pathVariable != null) {
                pathTypes.put(name(pathVariable.name(), pathVariable.value(), parameter), parameter.getParameterType());
            } else if (requestParam != null) {
                String name = name(requestParam.name(), requestParam.value(), parameter);
                if (name == null || Map.class.isAssignableFrom(parameter.getParameterType())) {
                    continue;
                }
                Class<?> type = parameter.getNestedParameterType();
                if (BY_NAME.containsKey(name) && (type == UUID.class || type == String.class)) {
                    queryKinds.put(name, BY_NAME.get(name));
                }
                if (isTemporal(type)) {
                    // A window around today, also when optional: some reads refuse a missing period (400).
                    requiredParams.put(name, when(type, name));
                } else if (requestParam.required() && ValueConstants.DEFAULT_NONE.equals(requestParam.defaultValue())
                        && parameter.getParameterType() != java.util.Optional.class) {
                    requiredParams.put(name, sample(type));
                }
            } else if (isFilterObject(parameter)) {
                for (Class<?> type = parameter.getParameterType(); type != null && type != Object.class;
                        type = type.getSuperclass()) {
                    for (Field field : type.getDeclaredFields()) {
                        if (BY_NAME.containsKey(field.getName()) && field.getType() == UUID.class) {
                            queryKinds.put(field.getName(), BY_NAME.get(field.getName()));
                        }
                    }
                }
            }
        }
        List<String> idVariables = new ArrayList<>();
        Map<String, Kind> pathKinds = new LinkedHashMap<>();
        Map<String, String> pathFillers = new LinkedHashMap<>();
        Matcher variable = VARIABLE.matcher(path);
        while (variable.find()) {
            String name = variable.group(1);
            Class<?> type = pathTypes.getOrDefault(name, String.class);
            if (NOT_AN_ID.contains(name)) {
                pathFillers.put(name, sample(type));
                continue;
            }
            idVariables.add(name);
            Kind kind = BY_NAME.containsKey(name) ? BY_NAME.get(name) : BY_ENDPOINT.get(path);
            if (kind != null) {
                pathKinds.put(name, kind);
            } else {
                pathFillers.put(name, sample(type));
            }
        }
        String handlerName = handler.getBeanType().getSimpleName() + "#" + handler.getMethod().getName();
        return new Endpoint(path, handlerName, List.copyOf(idVariables), pathKinds, queryKinds, requiredParams,
            pathFillers);
    }

    private static String name(String name, String value, MethodParameter parameter) {
        if (!name.isEmpty()) {
            return name;
        }
        return value.isEmpty() ? parameter.getParameterName() : value;
    }

    /** A request object bound from the query string (a search filter), not a framework argument. */
    private static boolean isFilterObject(MethodParameter parameter) {
        if (parameter.hasParameterAnnotation(ModelAttribute.class)) {
            return true;
        }
        Class<?> type = parameter.getParameterType();
        return type.getName().startsWith("com.example.hms.") && !type.isEnum()
            && !parameter.hasParameterAnnotation(RequestBody.class)
            && !parameter.hasParameterAnnotation(RequestHeader.class)
            && !parameter.hasParameterAnnotation(RequestAttribute.class)
            && !parameter.hasParameterAnnotation(CookieValue.class)
            && java.util.Arrays.stream(parameter.getParameterAnnotations())
                .noneMatch(a -> a.annotationType().getName().contains("AuthenticationPrincipal"));
    }

    private static boolean isTemporal(Class<?> type) {
        return type == LocalDate.class || type == LocalDateTime.class || type == java.time.LocalTime.class;
    }

    /** A period's end (to, until, end) is tomorrow, any other date yesterday: A's rows, made today, are inside. */
    private static String when(Class<?> type, String name) {
        boolean end = name.startsWith("to") || name.toLowerCase(java.util.Locale.ROOT).contains("end")
            || name.toLowerCase(java.util.Locale.ROOT).contains("until");
        if (type == java.time.LocalTime.class) {
            return "10:00";
        }
        if (type == LocalDate.class) {
            return LocalDate.now().plusDays(end ? 1 : -1).toString();
        }
        return LocalDateTime.now().plusDays(end ? 1 : -1).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    /** A well-formed value of {@code type}; {@code <uuid>} is replaced by a fresh random id per row. */
    private static String sample(Class<?> type) {
        if (type == UUID.class) {
            return "<uuid>";
        }
        if (type.isEnum()) {
            return ((Enum<?>) type.getEnumConstants()[0]).name();
        }
        if (type == LocalDate.class) {
            return LocalDate.now().toString();
        }
        if (type == LocalDateTime.class) {
            return LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString();
        }
        if (type == java.time.Instant.class || type == java.time.OffsetDateTime.class) {
            return java.time.Instant.now().truncatedTo(ChronoUnit.SECONDS).toString();
        }
        if (type == java.time.YearMonth.class) {
            return java.time.YearMonth.now().toString();
        }
        if (type == Boolean.class || type == boolean.class) {
            return "false";
        }
        if (Number.class.isAssignableFrom(type) || type.isPrimitive()) {
            return "1";
        }
        return "TEST";
    }

    // ── row names ─────────────────────────────────────────────────────────

    private static String pathRow(Endpoint endpoint, StaffRole role) {
        return "GET " + endpoint.path() + " as " + role;
    }

    private static String queryRow(Endpoint endpoint, String param, StaffRole role) {
        return "GET " + endpoint.path() + "?" + param + "=A's as " + role;
    }

    private static String listRow(Endpoint endpoint, StaffRole role) {
        return "GET " + endpoint.path() + " (B's list) as " + role;
    }

    private static List<String> rowNames(Endpoint endpoint, StaffRole role) {
        List<String> names = new ArrayList<>();
        if (EXEMPT.containsKey(endpoint.path())) {
            return names;
        }
        if (!endpoint.pathKinds().isEmpty()) {
            names.add(pathRow(endpoint, role));
        }
        if (endpoint.idVariables().isEmpty()) {
            endpoint.queryKinds().keySet().forEach(param -> names.add(queryRow(endpoint, param, role)));
            names.add(listRow(endpoint, role));
        }
        return names;
    }

    // ── table helpers ─────────────────────────────────────────────────────

    private static StaffRole[] roles(String names) {
        return java.util.Arrays.stream(names.split(" ")).map(StaffRole::valueOf).toArray(StaffRole[]::new);
    }

    private static void endpoints(Kind kind, String... paths) {
        for (String path : paths) {
            if (BY_ENDPOINT.put(path, kind) != null) {
                throw new IllegalStateException("listed twice: " + path);
            }
        }
    }

    private static void exempt(String reason, String... paths) {
        for (String path : paths) {
            if (EXEMPT.put(path, reason) != null || BY_ENDPOINT.containsKey(path)) {
                throw new IllegalStateException("listed twice: " + path);
            }
        }
    }

    /** A known bug on {@code row} ("GET path as" without the role) for {@code roles}, or every role. */
    private static void known(Map<String, String> list, String rowPrefix, String bug, StaffRole... roles) {
        for (StaffRole role : roles.length == 0 ? StaffRole.values() : roles) {
            list.put(rowPrefix + " as " + role, "bug: " + bug);
        }
    }
}
