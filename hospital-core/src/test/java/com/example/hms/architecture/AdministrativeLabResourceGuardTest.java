package com.example.hms.architecture;

import com.example.hms.testsupport.ControllerMappingRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.io.IOException;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static java.util.Map.entry;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * QA D5020, review of #1481 (F2): the lab values an administrator could read outside the JSON answers that
 * {@link AdministrativeLabValueGuardTest} walks.
 * <ol>
 *   <li><b>FHIR.</b> The FHIR read gate ({@code SecurityConfig.FHIR_READER_AUTHORITIES}) admits a super-admin.
 *       Every FHIR source that turns a lab result or a culture into a resource is recorded here: either it masks
 *       the resource with {@code AdministrativeLabResourceView} for {@code ClinicalActor.isAdministrativeLabReader()}
 *       (and the call must be there), or it says why it needs none. A new FHIR source of lab content fails here.</li>
 *   <li><b>Documents.</b> A handler that answers a String, bytes, a file or a stream (a PDF, a FHIR bundle, a CSV)
 *       has no fields to walk. Every such handler an administrator reaches is recorded: where the lab values are
 *       taken out, or why the document carries none, or why it is released with them.</li>
 * </ol>
 */
@DisplayName("QA D5020: no lab result value reaches an administrator through FHIR or a document")
class AdministrativeLabResourceGuardTest {

    private static final Path MAIN = Path.of("src/main/java/com/example/hms");
    private static final Set<String> ADMINISTRATOR_ROLES = Set.of("ROLE_SUPER_ADMIN", "ROLE_HOSPITAL_ADMIN");

    /** Where a source masks lab content: the file and the calls that must be in it. */
    private record Masking(String file, List<String> calls) {
    }

    /** A FHIR source that turns lab results or cultures into resources, keyed by its file under the package root. */
    static final Map<String, Masking> FHIR_MASKED = Map.ofEntries(
        entry("fhir/provider/ObservationFhirResourceProvider.java", new Masking(
            "fhir/provider/ObservationFhirResourceProvider.java",
            List.of("isAdministrativeLabReader() ? AdministrativeLabResourceView.labObservation(observation) : observation",
                "administrative ? AdministrativeLabResourceView.labObservation(mapped) : mapped",
                "rendered = AdministrativeLabResourceView.labObservation(rendered)"))),
        entry("fhir/provider/DiagnosticReportFhirResourceProvider.java", new Masking(
            "fhir/provider/DiagnosticReportFhirResourceProvider.java",
            List.of("isAdministrativeLabReader() ? AdministrativeLabResourceView.cultureReport(report) : report",
                "administrative ? AdministrativeLabResourceView.cultureReport(mapped) : mapped"))),
        entry("fhir/everything/PatientEverythingService.java", new Masking(
            "fhir/everything/PatientEverythingService.java",
            List.of("administrative ? AdministrativeLabResourceView.labObservation(mapped) : mapped"))));

    /** A FHIR source that touches lab results or cultures and needs no masking of its own, with why. */
    static final Map<String, String> FHIR_EXEMPT = Map.ofEntries(
        entry("fhir/mapper/ObservationFhirMapper.java",
            "builds the full resource; every caller that answers a reader is in FHIR_MASKED"),
        entry("fhir/mapper/DiagnosticReportFhirMapper.java",
            "builds the full resource; every caller that answers a reader is in FHIR_MASKED"),
        entry("fhir/write/ObservationFhirWriteService.java",
            "applies a write and returns the entity; the provider masks what it answers"),
        entry("fhir/FhirTenantBoundary.java",
            "checks which hospital a lab result belongs to; returns no resource"),
        entry("fhir/bulk/FhirBulkExportRunner.java",
            "the bulk $export: an audited, population-scoped extract only an administrator starts, for data "
                + "portability. It carries diagnoses and prescriptions as well as results by design; what it may "
                + "carry is a product decision recorded on the PR, not a per-reader view"));

    /**
     * A document an administrator reaches: why it is safe, and, where its lab values are taken out, the file and
     * the call that does it (both null for a document that carries no lab value or is released with it).
     */
    private record Document(String why, String file, String call) {
        static Document reason(String why) {
            return new Document(why, null, null);
        }
    }

    private static final String CONFIRMATION = "a delete's confirmation sentence";
    private static final String MONEY = "a billing, cash or claims document: amounts and lines, no result";
    private static final String STOCK = "a pharmacy or stock document: medicines and quantities, no result";
    private static final String OWN = "a /me/patient document with no lab result value in it (an uploaded file, an "
        + "invoice, a receipt, the printed prescription)";
    private static final String FILE = "an uploaded file or image served under its own access rules; no stored lab "
        + "result row is written into it";
    private static final String CONFIG = "configuration or an access matrix: no patient data";

    static final Map<String, Document> DOCUMENTS = Map.ofEntries(
        // The two record downloads go through the redacted builders.
        entry("PatientRecordExportController#downloadRecord", new Document(
            "the FHIR bundle is built by PatientEverythingService, which masks lab Observations",
            "fhir/everything/PatientEverythingService.java", "AdministrativeLabResourceView.labObservation(mapped)")),
        entry("PatientRecordExportController#downloadRecordPdf", new Document(
            "the PDF's results come from the chart review, which withholds values for an administrator",
            "service/impl/ChartReviewServiceImpl.java", "LabValueRedaction.chartResults(results)")),
        // Review of #1481 (F6): explicit exemptions.
        entry("RoiRecordExportController#download", new Document(
            "a release of information: the approved copy is released TO the patient or their representative, so it "
                + "keeps the values; a support session never does (Rex, review of #1481)",
            "service/impl/ChartReviewServiceImpl.java", "|| ImpersonationContextHolder.isImpersonating()")),
        entry("RoiRecordExportController#downloadOwn", new Document(
            "the patient's own approved copy keeps the values; a support session acting as the patient does not",
            "service/impl/ChartReviewServiceImpl.java", "|| ImpersonationContextHolder.isImpersonating()")),
        entry("FhirBulkExportStatusController#download", Document.reason(
            "the bulk $export file: see AdministrativeLabResourceGuardTest.FHIR_EXEMPT (FhirBulkExportRunner)")),
        entry("FhirBulkExportStatusController#getStatus", Document.reason("the export job's status manifest")),
        entry("FhirBulkExportStatusController#cancel", Document.reason("the export job's cancellation answer")),
        entry("SuperAdminAuditSearchController#exportCsv", Document.reason(
            "audit rows: lab audit descriptions carry ids, never a value")),
        entry("SuperAdminWatchController#workbook", Document.reason(
            "the watch agents' findings: route patterns, response codes and record ids of pharmacy and billing")),
        entry("PrintLabelController#specimenLabel", Document.reason("a specimen label: test, patient and barcode")),
        entry("PrintLabelController#wristband", Document.reason("a wristband: identity only")),
        entry("PrintLabelController#stockLotLabel", Document.reason(STOCK)),
        entry("ChatController#downloadAttachment", Document.reason(
            "a chat attachment, served to the conversation's participants only")),
        entry("ImagingStudyImageController#content", Document.reason(
            "an imaging image, under the imaging access decision of 2026-11-14")),
        entry("PatientDocumentStaffController#download", Document.reason(FILE)),
        entry("PatientPhotoController#get", Document.reason(FILE)),
        entry("ProfileImageController#profileImage", Document.reason(FILE)),
        entry("PatientPortalController#downloadDocument", Document.reason(OWN)),
        entry("PatientPortalController#downloadMyInvoicePdf", Document.reason(OWN)),
        entry("PatientPortalController#downloadMyReceiptPdf", Document.reason(OWN)),
        entry("PatientPortalController#getMyPrintedPrescription", Document.reason(OWN)),
        entry("PatientImagingPortalController#getMyImagingImage", Document.reason(OWN)),
        entry("PatientImagingPortalController#getProxyImagingImage", Document.reason(
            "the caller's own family access: a grant the patient gave this person, checked per patient")),
        entry("BillingInvoiceController#downloadInvoicePdf", Document.reason(MONEY)),
        entry("BillingInvoiceController#downloadReceiptPdf", Document.reason(MONEY)),
        entry("CashSessionController#dayReportCsv", Document.reason(MONEY)),
        entry("CashSessionController#dayReportPdf", Document.reason(MONEY)),
        entry("CashSessionController#sessionPdf", Document.reason(MONEY)),
        entry("InsurerClaimController#ageingCsv", Document.reason(MONEY)),
        entry("InsurerClaimController#bordereauCsv", Document.reason(MONEY)),
        entry("InsurerClaimController#bordereauPdf", Document.reason(MONEY)),
        entry("InsurerClaimController#reconciliationCsv", Document.reason(MONEY)),
        entry("InvoiceRefundController#receipt", Document.reason(MONEY)),
        entry("PharmacyClaimController#exportCsv", Document.reason(MONEY)),
        entry("PharmacyClaimController#exportFhir", Document.reason(MONEY)),
        entry("PharmacyReconciliationController#export", Document.reason(STOCK)),
        entry("ControlledRegisterController#exportCsv", Document.reason(STOCK)),
        entry("ControlledRegisterController#exportPdf", Document.reason(STOCK)),
        entry("StockOutRoutingController#printedCopy", Document.reason(STOCK)),
        entry("PriceListController#exportCsv", Document.reason(MONEY)),
        entry("HospitalClinicalRulesController#pack", Document.reason(CONFIG)),
        entry("RoleController#exportMatrix", Document.reason(CONFIG)),
        entry("AppointmentController#deleteAppointment", Document.reason(CONFIRMATION)),
        entry("BillingInvoiceController#deleteInvoice", Document.reason(CONFIRMATION)),
        entry("LabResultController#deleteLabResult", Document.reason(CONFIRMATION)),
        entry("PatientInsuranceController#deletePatientInsurance", Document.reason(CONFIRMATION)),
        entry("PermissionController#deletePermission", Document.reason(CONFIRMATION)),
        entry("PrescriptionController#delete", Document.reason(CONFIRMATION)),
        entry("ServiceTranslationController#deleteTranslation", Document.reason(CONFIRMATION)));

    @Test
    @DisplayName("the FHIR read gate admits an administrator")
    void theFhirReadGateAdmitsAnAdministrator() throws IOException {
        // If this ever fails, FHIR is closed to administrators and FHIR_MASKED can shrink: change this test.
        assertThat(fhirReaderAuthorities()).containsAnyElementsOf(ADMINISTRATOR_ROLES);
    }

    @Test
    @DisplayName("every FHIR source of lab content masks it for an administrator or says why it need not")
    void everyFhirLabSourceIsPlaced() throws IOException {
        Set<String> sources = new TreeSet<>();
        try (Stream<Path> files = Files.walk(MAIN.resolve("fhir"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                if (text.contains("LabResult") || text.contains("MicroCulture")) {
                    sources.add(MAIN.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        sources.remove("fhir/AdministrativeLabResourceView.java");
        Set<String> unplaced = new TreeSet<>(sources);
        unplaced.removeAll(FHIR_MASKED.keySet());
        unplaced.removeAll(FHIR_EXEMPT.keySet());
        assertThat(unplaced).as("mask the lab resource with AdministrativeLabResourceView for "
            + "ClinicalActor.isAdministrativeLabReader() and list it in FHIR_MASKED, or say in FHIR_EXEMPT why not")
            .isEmpty();

        Set<String> stale = new TreeSet<>(FHIR_MASKED.keySet());
        stale.addAll(FHIR_EXEMPT.keySet());
        stale.removeAll(sources);
        assertThat(stale).as("listed, and no longer a source of lab content: remove it").isEmpty();

        Set<String> missing = new TreeSet<>();
        for (Map.Entry<String, Masking> masked : FHIR_MASKED.entrySet()) {
            String text = source(masked.getValue().file());
            for (String call : masked.getValue().calls()) {
                if (!text.contains(call)) {
                    missing.add(masked.getKey() + ": " + call);
                }
            }
        }
        assertThat(missing).isEmpty();
    }

    @Test
    @DisplayName("every document an administrator reaches is placed")
    void everyDocumentAnAdministratorReachesIsPlaced() throws IOException {
        Set<String> documents = new TreeSet<>();
        ControllerMappingRegistry.mapping().getHandlerMethods().forEach((info, handler) -> {
            if (AdministrativeLabValueGuardTest.reachedByAnAdministrator(handler)
                    && isDocument(handler.getMethod().getGenericReturnType())) {
                documents.add(AdministrativeLabValueGuardTest.name(handler));
            }
        });
        Set<String> unplaced = new TreeSet<>(documents);
        unplaced.removeAll(DOCUMENTS.keySet());
        assertThat(unplaced).as("take the lab values out of the document for an administrator, or say in "
            + "DOCUMENTS why it carries none or is released with them").isEmpty();

        Set<String> stale = new TreeSet<>(DOCUMENTS.keySet());
        stale.removeAll(documents);
        assertThat(stale).as("listed, and no administrator reaches it as a document any more: remove it").isEmpty();

        Map<String, String> missing = new TreeMap<>();
        for (Map.Entry<String, Document> document : DOCUMENTS.entrySet()) {
            if (document.getValue().file() != null && !source(document.getValue().file()).contains(document.getValue().call())) {
                missing.put(document.getKey(), document.getValue().file() + ": " + document.getValue().call());
            }
        }
        assertThat(missing).isEmpty();
    }

    private static boolean isDocument(Type type) {
        Type body = type;
        if (type instanceof ParameterizedType parameterized && parameterized.getRawType() instanceof Class<?> raw
                && (ResponseEntity.class.isAssignableFrom(raw) || CompletableFuture.class.isAssignableFrom(raw))) {
            body = parameterized.getActualTypeArguments()[0];
        }
        return body == String.class || body == byte[].class || body == StreamingResponseBody.class
            || (body instanceof Class<?> raw && Resource.class.isAssignableFrom(raw));
    }

    /** The constants named in {@code SecurityConfig.FHIR_READER_AUTHORITIES}, as {@code ROLE_} codes. */
    private static Set<String> fhirReaderAuthorities() throws IOException {
        String text = source("config/SecurityConfig.java");
        int start = text.indexOf("FHIR_READER_AUTHORITIES = {");
        assertThat(start).as("SecurityConfig.FHIR_READER_AUTHORITIES").isNotNegative();
        String body = text.substring(start, text.indexOf('}', start));
        Set<String> roles = new TreeSet<>();
        Matcher constant = Pattern.compile("ROLE_[A-Z_]+").matcher(body);
        while (constant.find()) {
            roles.add(constant.group());
        }
        return roles;
    }

    private static String source(String relative) throws IOException {
        return Files.readString(MAIN.resolve(relative), StandardCharsets.UTF_8);
    }
}
