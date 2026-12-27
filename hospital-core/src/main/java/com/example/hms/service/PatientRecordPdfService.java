package com.example.hms.service;

import com.example.hms.security.tenant.ActingScopeResolver;
import com.example.hms.enums.AuditEventType;
import com.example.hms.enums.AuditStatus;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.model.User;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.SecurityUtils;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.springframework.context.MessageSource;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

/**
 * The patient's chart as one printable PDF: identity, the four storyboard cards, then the
 * chart-review sections (encounters, notes, results, medications, imaging, procedures).
 * It is the human-readable sibling of the FHIR bundle export: same roles, same active-hospital
 * scope, same registration gate, same PATIENT_EXPORT audit row, and the same reason it
 * exists (a referral, a transfer, a patient asking for their record). It reads through
 * {@link PatientStoryboardService} and {@link ChartReviewService}, so the E8 cross-hospital
 * rules that decide what a clinician may see on screen decide what is on a treatment export.
 * QA J125-03: a row recorded at another hospital is printed with that hospital's name, as the screen
 * labels it; the header names only the hospital that printed the copy.
 * Approved ROI copies instead use hospital-owned disclosure views, without treatment reach
 * or break-glass; shared narrative fields without source-hospital provenance are omitted.
 *
 * <p>Every label on the page comes from the message bundle in the locale of the request that
 * asked for the document (the clinician who clicked), resolved once in {@link #render(UUID)}
 * and handed down as a {@link PdfLabels}; the drawing helpers never consult the request
 * themselves. Dates follow the same locale. Patient data, codes and units are printed as
 * stored.
 *
 * <p>PDFBox with the standard Helvetica faces, like the wristband and invoice PDFs: no font
 * file to ship. Text outside WinAnsi (the fonts' encoding) is written as '?' rather than
 * failing the whole document on one character.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class PatientRecordPdfService {

    private static final String AUDIT_ENTITY_TYPE = "PATIENT";
    private static final String NOT_FOUND_KEY = "patient.notFound";
    private static final String SEPARATOR = " · ";

    private final PatientRepository patientRepository;
    private final PatientHospitalRegistrationRepository registrationRepository;
    private final PatientStoryboardService storyboardService;
    private final ChartReviewService chartReviewService;
    private final AuditEventLogService auditEventLogService;
    private final UserRepository userRepository;
    private final MessageSource messageSource;
    private final com.example.hms.repository.PatientAllergyRepository allergyRepository;
    private final com.example.hms.service.allergy.LegacyAllergyImportLedger allergyImportLedger;

    public byte[] render(UUID patientId) {
        return render(patientId, null, null, false);
    }

    /** Retrieval is audited durably; fulfilment remains the single accounted disclosure. */
    public byte[] renderForRoi(com.example.hms.service.roi.RoiRequestService.ApprovedCopy copy) {
        java.util.Objects.requireNonNull(copy, "copy");
        return render(copy.patientId(), copy.requestId(), copy.hospitalId(), copy.selfService());
    }

    private byte[] render(UUID patientId, UUID requestId, UUID approvedHospitalId, boolean selfService) {
        PdfLabels labels = PdfLabels.ofRequest(messageSource);
        // QA D4270: the patient collecting their own approved copy acts at no hospital; the copy is the one of the
        // hospital that approved it, resolved from the request (RoiRequestService.copyForSelf), never from the caller.
        UUID hospitalId = requestId != null && selfService
            ? approvedHospitalId : ActingScopeResolver.pinnedHospitalIdOrNull();
        if (hospitalId == null || (requestId != null && !hospitalId.equals(approvedHospitalId))) {
            throw new AccessDeniedException(
                "A patient record download requires an active hospital scope; supply X-Hospital-Id or scope the session.");
        }
        Patient patient = patientRepository.findByIdUnscoped(patientId)
            .orElseThrow(() -> new ResourceNotFoundException(NOT_FOUND_KEY, patientId));
        // 404, not 403: a scoped caller asking about an unregistered patient learns nothing.
        if (!registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)) {
            throw new ResourceNotFoundException(NOT_FOUND_KEY, patientId);
        }
        PatientStoryboardDTO storyboard = requestId == null
            ? storyboardService.getStoryboard(patientId, hospitalId)
            : storyboardService.getHospitalReleaseStoryboard(patientId, hospitalId);
        // QA D1380: the printed record carries every row of every section. It
        // asked for 200 per section and the chart review silently cut it at 100.
        // QA D4270 review: the patient's own copy prints only what the portal releases to the patient (signed notes,
        // released results and imaging reads); the staff release view would print the care team's unsigned work.
        ChartReviewDTO chart = requestId == null
            ? chartReviewService.getCompleteChartReview(patientId, hospitalId)
            : selfService ? chartReviewService.getPatientReleaseChart(patientId, hospitalId)
            : chartReviewService.getHospitalReleaseChart(patientId, hospitalId);

        // QA r117 (RT-N): patients.allergies is the registration's free text while the patient has no allergy
        // row, or while the legacy import has not processed it yet: it is then the only record of the allergens
        // it names and is printed, beside any row. Otherwise it is the rows' derived summary, rewritten at each
        // allergy write, and can still name a row since refuted or entered in error: the rows decide then.
        // Review of #1833: no ledger entry does not by itself make the text registration text. An allergy
        // recorded on the chart rewrites the column from the rows, and only the start-up import writes the
        // ledger: until then the text is the rows' own summary. It is recognised as exactly what the rows
        // derive now; anything else that awaits the import is printed, never dropped.
        String registrationText = requestId == null ? patient.getAllergies() : null;
        if (registrationText != null) {
            List<com.example.hms.model.PatientAllergy> rows = allergyRepository.findByPatient_Id(patientId);
            if (!rows.isEmpty() && (com.example.hms.service.allergy.PatientAllergySummarySync.isDerivedFrom(registrationText, rows)
                || !allergyImportLedger.awaitsImport(patientId, registrationText))) {
                registrationText = null;
            }
        }
        byte[] pdf = write(storyboard, chart, registrationText, labels, requestId != null, printedByName());
        emitAudit(patient, hospitalId, chart, requestId);
        return pdf;
    }

    // ---------------------------------------------------------------- layout

    static byte[] write(PatientStoryboardDTO storyboard, ChartReviewDTO chart, String allergySummary, PdfLabels t) {
        return write(storyboard, chart, allergySummary, t, false);
    }

    static byte[] write(PatientStoryboardDTO storyboard, ChartReviewDTO chart, String allergySummary,
                        PdfLabels t, boolean release) {
        return write(storyboard, chart, allergySummary, t, release, null);
    }

    /**
     * QA D4807: the person who printed the copy, by name; never the sign-in
     * name, which a copy handed to a patient must not carry. {@code null} (no
     * line) when the account has no name on record.
     */
    private String printedByName() {
        String username = SecurityUtils.getCurrentUsername();
        if (username == null || username.isBlank()) {
            return null;
        }
        return userRepository.findByUsername(username)
            .map(user -> {
                String first = user.getFirstName() == null ? "" : user.getFirstName().strip();
                String last = user.getLastName() == null ? "" : user.getLastName().strip();
                String name = (first + " " + last).strip();
                return name.isEmpty() ? null : name;
            })
            .orElse(null);
    }

    static byte[] write(PatientStoryboardDTO storyboard, ChartReviewDTO chart, String allergySummary,
                        PdfLabels t, boolean release, String printedBy) {
        try (Pages pages = new Pages(t, release, readerHospitalOf(storyboard, chart))) {
            writeIdentity(pages, storyboard, t, printedBy);
            if (release) pages.wrapped(t.get("pdf.record.releaseScope"));
            writeStoryboard(pages, storyboard, allergySummary, t);
            writeChart(pages, chart, t);
            int held = storyboard.getRestrictedRows() == null ? 0 : storyboard.getRestrictedRows().size();
            if (held > 0) {
                pages.gap();
                pages.text(t.get("pdf.record.heldRows", String.valueOf(held)));
            }
            return pages.finish();
        } catch (IOException e) {
            throw new IllegalStateException("Failed to generate the patient record PDF", e);
        }
    }

    /** The hospital the copy is printed at: its own rows carry no hospital label. */
    private static UUID readerHospitalOf(PatientStoryboardDTO storyboard, ChartReviewDTO chart) {
        return storyboard.getHospitalId() != null ? storyboard.getHospitalId() : chart.getHospitalId();
    }

    private static void writeIdentity(Pages pages, PatientStoryboardDTO storyboard, PdfLabels t, String printedBy)
            throws IOException {
        pages.title(t.get("pdf.record.title"));
        pages.text(join("   -   ", safe(storyboard.getHospitalName()),
            t.get("pdf.record.generatedAt", t.fmt(LocalDateTime.now(ZoneOffset.UTC))),
            printedBy != null ? t.get("pdf.record.printedBy", printedBy) : null));
        pages.gap();
        pages.heading(t.get("pdf.record.section.identity"));
        PatientStoryboardDTO.PatientHeaderDTO p = storyboard.getPatient();
        if (p == null) return;
        pages.field(t.get("pdf.record.field.name"), p.getFullName());
        pages.field(t.get("pdf.record.field.mrn"), p.getMrn());
        pages.field(t.get("pdf.record.field.dob"), join(" ", t.fmt(p.getDateOfBirth()),
            p.getAgeYears() != null ? t.get("pdf.record.field.ageYears", String.valueOf(p.getAgeYears())) : null));
        pages.field(t.get("pdf.record.field.sex"), label(t, p.getGender()));
        writeBloodGroup(pages, p, t);
    }

    /**
     * QA D3901: the printed group is the laboratory's confirmed one, with where and when; a typed group is printed
     * as declared and not verified, and on its own line when it differs from the laboratory's.
     */
    private static void writeBloodGroup(Pages pages, PatientStoryboardDTO.PatientHeaderDTO p, PdfLabels t)
            throws IOException {
        com.example.hms.payload.dto.BloodGroupStatusDTO group = p.getBloodGroup() != null ? p.getBloodGroup()
            : com.example.hms.service.transfusion.PatientBloodGroupStatusService.declaredOnly(p.getBloodType());
        String label = t.get("pdf.record.field.bloodType");
        if (group.getConfirmed() != null) {
            pages.field(label, t.get("pdf.record.field.bloodType.confirmed", group.getConfirmed(),
                safe(group.getConfirmedHospitalName()), t.fmt(group.getConfirmedAt())));
            if (group.isDiscrepancy()) {
                pages.field(t.get("pdf.record.field.bloodTypeDeclared"),
                    t.get("pdf.record.field.bloodType.differs", group.getDeclared()));
            }
        } else if (group.getDeclared() != null) {
            pages.field(label, t.get("pdf.record.field.bloodType.declaredOnly", group.getDeclared()));
        }
        if (Boolean.TRUE.equals(group.getAlloImmunised())) {
            pages.field(t.get("pdf.record.field.alloImmunisation"), group.getAntibodySpecificities() != null
                ? group.getAntibodySpecificities() : t.get("pdf.record.field.alloImmunisation.unidentified"));
        }
    }

    private static void writeAllergies(Pages pages, PatientStoryboardDTO storyboard, String allergySummary,
                                       PdfLabels t) throws IOException {
        pages.heading(t.get("pdf.record.section.allergies"));
        boolean noStructured = storyboard.getAllergies() == null || storyboard.getAllergies().isEmpty();
        // QA r117 (review of #1833): the patient declined record sharing and another hospital's allergy rows
        // are withheld here. That is never "none recorded": the notice is printed, alone when nothing else is.
        boolean withheld = storyboard.isAllergiesWithheld();
        if (withheld) {
            pages.wrapped(t.get("pdf.record.allergies.withheld"));
        }
        // The registration's text is the patient's, not one hospital's: under the opt-out it stays
        // withheld with the other hospitals' rows, and the notice above stands for it.
        boolean text = !withheld && allergySummary != null && !allergySummary.isBlank();
        if (noStructured && (withheld || text)) {
            // Withheld, or D85: allergies known only as the registration text, must not print "none".
            if (text) {
                pages.wrapped(t.get("pdf.record.allergies.summary", allergySummary.trim()));
            }
            return;
        }
        pages.rows(storyboard.getAllergies(), a -> join(SEPARATOR,
            a.getAllergenDisplay(), severityLabel(t, a.getSeverity()), a.getReaction(),
            label(t, a.getVerificationStatus())));
        if (text) {
            // Review of #1833: text the import has not turned into rows yet, printed beside the rows.
            pages.wrapped(t.get("pdf.record.allergies.summary", allergySummary.trim()));
        }
    }

    private static void writeStoryboard(Pages pages, PatientStoryboardDTO storyboard, String allergySummary,
                                        PdfLabels t) throws IOException {
        writeAllergies(pages, storyboard, allergySummary, t);

        pages.heading(t.get("pdf.record.section.problems"));
        pages.rows(storyboard.getProblems(), pr -> join(SEPARATOR,
            pr.getProblemDisplay(), code(pr.getProblemCode()), label(t, pr.getStatus()),
            pr.isChronic() ? t.get("pdf.record.problem.chronic") : null,
            pr.getOnsetDate() != null ? t.get("pdf.record.problem.since", t.fmt(pr.getOnsetDate())) : null));

        pages.heading(t.get("pdf.record.section.activeEncounter"));
        PatientStoryboardDTO.ActiveEncounterDTO enc = storyboard.getActiveEncounter();
        if (enc == null) {
            pages.none(t.get("pdf.record.encounter.none"));
        } else {
            pages.text(join(SEPARATOR, label(t, enc.getEncounterType()), label(t, enc.getStatus()), t.fmt(enc.getEncounterDate()),
                enc.getDepartmentName(), enc.getStaffFullName(), enc.getRoomAssignment()));
            if (enc.getChiefComplaint() != null) {
                pages.wrapped(t.get("pdf.record.encounter.chiefComplaint", enc.getChiefComplaint()));
            }
        }

        pages.heading(t.get("pdf.record.section.codeStatus"));
        PatientStoryboardDTO.CodeStatusDTO code = storyboard.getCodeStatus();
        boolean hasDirectives = code != null && code.getDirectives() != null && !code.getDirectives().isEmpty();
        if (code == null || (code.getStatus() == null && !hasDirectives)) {
            pages.none(t.get("pdf.record.codeStatus.none"));
        } else {
            if (code.getStatus() != null) pages.text(label(t, code.getStatus()));
            pages.rows(code.getDirectives(), d -> join(SEPARATOR, label(t, d.getDirectiveType()), label(t, d.getStatus()),
                d.getEffectiveDate() != null ? t.get("pdf.record.directive.from", t.fmt(d.getEffectiveDate())) : null,
                d.getDescription()));
        }
    }

    private static void writeChart(Pages pages, ChartReviewDTO chart, PdfLabels t) throws IOException {
        pages.heading(t.get("pdf.record.section.encounters"));
        pages.rows(chart.getEncounters(), e -> join(SEPARATOR, t.fmt(e.getEncounterDate()), label(t, e.getEncounterType()),
            label(t, e.getStatus()), e.getDepartmentName(), e.getStaffFullName(), e.getChiefComplaint()));

        pages.heading(t.get("pdf.record.section.notes"));
        // QA D1076: the ward's nursing notes print too, said to be nursing
        // notes, and the template by its name (never "DAR").
        pages.rows(chart.getNotes(), n -> noteRow(n, t));

        pages.heading(t.get("pdf.record.section.results"));
        pages.rows(chart.getResults(), r -> resultRow(r, t));

        pages.heading(t.get("pdf.record.section.medications"));
        pages.rows(chart.getMedications(), m -> join(SEPARATOR, t.fmt(m.getCreatedAt()), m.getMedicationName(),
            m.getDosage(), join(" / ", m.getFrequency(),
                com.example.hms.service.emar.MedicationRoutes.label(m.getRoute(), t.locale()),
                com.example.hms.service.support.TreatmentDurations.label(m.getDuration(), t.locale())), label(t, m.getStatus()),
            m.getPrescriberName(), m.isControlledSubstance() ? t.get("pdf.record.medication.controlled") : null));

        pages.heading(t.get("pdf.record.section.imaging"));
        pages.rows(chart.getImaging(), i -> join(SEPARATOR, t.fmt(i.getOrderedAt()),
            join(" ", label(t, i.getModality()), i.getStudyType(), i.getBodyRegion(), lateralityLabel(t, i.getLaterality())),
            label(t, i.getStatus()), imagingConclusions(i, t),
            i.getImageCount() != null && i.getImageCount() > 0 ? t.get("pdf.record.imaging.images", i.getImageCount()) : null));

        pages.heading(t.get("pdf.record.section.procedures"));
        pages.rows(chart.getProcedures(), pr -> join(SEPARATOR, t.fmt(pr.getOrderedAt()), pr.getProcedureName(),
            label(t, pr.getProcedureCategory()), label(t, pr.getUrgency()), label(t, pr.getStatus()), pr.getOrderingProviderName(),
            t.get(pr.isConsentObtained() ? "pdf.record.procedure.consentObtained"
                : "pdf.record.procedure.consentNotRecorded")));
    }

    /** QA D1076: a nursing note prints as one, with its template by name (never "DAR"). */
    private static String noteRow(ChartReviewDTO.NoteEntryDTO n, PdfLabels t) {
        return join(SEPARATOR, t.fmt(n.getDocumentedAt()),
            "NURSING".equals(n.getSource()) ? t.get("pdf.record.note.nursing") : null,
            label(t, n.getTemplate()),
            // QA D1107: the note's title, as the chart review shows it.
            n.getTitle(),
            n.getAuthorName(), t.get(n.isSigned() ? "pdf.record.note.signed" : "pdf.record.note.draft"),
            n.getPreview(), addendaOf(n, t));
    }

    /**
     * QA D2260 (r63): each addendum prints under its note, dated and signed; a correction to a signed
     * note the printed record left out was invisible to the reader of the PDF.
     */
    private static String addendaOf(ChartReviewDTO.NoteEntryDTO n, PdfLabels t) {
        if (n.getAddenda() == null || n.getAddenda().isEmpty()) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (ChartReviewDTO.NoteAddendumEntryDTO a : n.getAddenda()) {
            if (!out.isEmpty()) {
                out.append(SEPARATOR);
            }
            // An addendum saved without its author's attestation says so.
            out.append(t.get(a.getSignedAt() != null ? "pdf.record.note.addendum" : "pdf.record.note.addendumNotAttested",
                t.fmt(com.example.hms.service.support.NoteAddenda.when(a)),
                a.getAuthorName() != null ? a.getAuthorName() : "—",
                a.getContent()));
        }
        return out.toString();
    }

    /** QA D740: an unreleased row prints as pending. QA D5020: an administrator's copy says the value is withheld. */
    private static String resultValueText(ChartReviewDTO.ResultEntryDTO r, PdfLabels t) {
        if (r.isValueWithheld()) {
            return t.get("pdf.record.result.withheld");
        }
        if (!r.isReleased()) {
            return t.get("pdf.record.result.pending");
        }
        return join(" ", com.example.hms.utility.DisplayNumbers.labValue(r.getResultValue(), t.locale()), r.getResultUnit());
    }

    private static String resultRow(ChartReviewDTO.ResultEntryDTO r, PdfLabels t) {
        return join(SEPARATOR, t.fmt(r.getResultDate()),
            safe(r.getTestName()) + code(r.getTestCode()),
            resultValueText(r, t),
            // QA D1016: a correction says so on the printed record too.
            r.isCorrected() ? t.get("pdf.record.result.corrected") : null,
            r.isReleased() ? label(t, r.getAbnormalFlag()) : null, r.getOrderingStaffName());
    }

    // ---------------------------------------------------------------- audit

    private void emitAudit(Patient patient, UUID hospitalId, ChartReviewDTO chart, UUID requestId) {
        try {
            String username = SecurityUtils.getCurrentUsername();
            User actor = username == null ? null : userRepository.findByUsername(username).orElse(null);
            int entries = size(chart.getEncounters()) + size(chart.getNotes()) + size(chart.getResults())
                + size(chart.getMedications()) + size(chart.getImaging()) + size(chart.getProcedures());
            var persisted = auditEventLogService.logEvent(AuditEventRequestDTO.builder()
                .eventType(requestId == null ? AuditEventType.PATIENT_EXPORT : AuditEventType.DATA_ACCESS)
                .status(AuditStatus.SUCCESS)
                .entityType(requestId == null ? AUDIT_ENTITY_TYPE : "ROI_REQUEST")
                .hospitalId(hospitalId) // QA D533: anchored at the exporting hospital
                .userId(actor != null ? actor.getId() : null)
                .userName(actor != null ? actor.getUsername() : username)
                .resourceId(requestId == null ? patient.getId().toString() : requestId.toString())
                .patientId(requestId == null ? null : patient.getId())
                // No PHI in the description: the id is the resource, the name is not.
                .eventDescription("Patient record PDF downloaded for Patient/" + patient.getId()
                    + " at hospital " + hospitalId + " (" + entries + " chart entries)"
                    + (requestId == null ? "" : " under ROI request " + requestId))
                .build());
            if (requestId != null && persisted == null)
                throw new com.example.hms.exception.RoiAuditUnavailableException("roi.request.disclosureNotRecorded");
        } catch (RuntimeException ex) {
            if (requestId != null)
                throw new com.example.hms.exception.RoiAuditUnavailableException("roi.request.disclosureNotRecorded", ex);
            log.warn("audit emission failed for the patient record PDF of {}: {}", patient.getId(), ex.toString());
        }
    }

    // ---------------------------------------------------------------- helpers

    private static int size(List<?> list) {
        return list == null ? 0 : list.size();
    }

    /**
     * D85: a stored code (SIGNED, WAITING_FOR_PHYSICIAN, SEVERE...) printed in
     * the reader's language: the PDF bundle, then the shared clinical enum
     * bundle, then the code made readable - never the raw constant.
     *
     * <p>QA D1168 (D1134 class, round 21): a severity is read as the allergy's
     * "gravité", so it takes the feminine {@code cds.severity.*} word
     * ("modérée"), as the chart and the alert do; the generic enum word was
     * masculine ("Pénicilline - modéré - … - Confirmée").
     */
    static String severityLabel(PdfLabels t, String code) {
        if (code == null || code.isBlank()) return null;
        return t.getOrCode("cds.severity." + code, label(t, code));
    }

    /** QA D1926 (r53): a laterality marked not applicable is not printed ("Sans objet"). */
    private static String lateralityLabel(PdfLabels t, String laterality) {
        return "NOT_APPLICABLE".equals(laterality) ? null : label(t, laterality);
    }

    /**
     * QA D1924 (r53): the signed conclusion and each addendum, oldest first;
     * an addendum printed alone hid the conclusion it adds to.
     */
    static String imagingConclusions(ChartReviewDTO.ImagingEntryDTO i, PdfLabels t) {
        List<ChartReviewDTO.ImagingReportEntryDTO> reports = i.getReports();
        if (reports == null || reports.isEmpty()) {
            return i.getReportImpression() != null ? t.get("pdf.record.imaging.impression", i.getReportImpression()) : null;
        }
        String joined = reports.stream()
            .filter(r -> r.getImpression() != null && !r.getImpression().isBlank())
            .map(r -> identifiedImagingConclusion(r, t))
            .collect(java.util.stream.Collectors.joining(SEPARATOR));
        return joined.isEmpty() ? null : joined;
    }

    private static String identifiedImagingConclusion(ChartReviewDTO.ImagingReportEntryDTO report, PdfLabels t) {
        List<String> identity = new ArrayList<>();
        String kind = label(t, report.getReportStatus());
        if (kind != null) identity.add(kind);
        if (report.getReportVersion() != null) {
            identity.add(t.get("pdf.record.imaging.versionNumber", report.getReportVersion()));
        }
        LocalDateTime date = report.getSignedAt() != null ? report.getSignedAt() : report.getCreatedAt();
        if (date != null) identity.add(t.fmt(date));
        boolean addendum = "ADDENDUM".equals(report.getReportStatus());
        if (identity.isEmpty()) {
            return t.get(addendum ? "pdf.record.imaging.addendum" : "pdf.record.imaging.impression", report.getImpression());
        }
        return t.get(addendum ? "pdf.record.imaging.identifiedAddendum" : "pdf.record.imaging.identifiedImpression",
            String.join(", ", identity), report.getImpression());
    }

    static String label(PdfLabels t, String code) {
        if (code == null || code.isBlank()) return null;
        String readable = code.replace('_', ' ').toLowerCase(java.util.Locale.ROOT);
        String shared = t.getOrCode("cds.enum." + code, readable);
        return t.getOrCode("pdf.record.enum." + code, shared);
    }

    private static String safe(String v) {
        return v == null ? "" : v;
    }

    private static String code(String v) {
        return v == null || v.isBlank() ? "" : " (" + v + ")";
    }

    /** Joins the non-blank parts; a row never shows "null" or a dangling separator. */
    static String join(String separator, String... parts) {
        List<String> kept = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) kept.add(part.trim());
        }
        return String.join(separator, kept);
    }

    /**
     * A flowing page cursor over PDFBox: headings, single lines and wrapped paragraphs, with a
     * new page whenever the next line would cross the bottom margin. Closes the open content
     * stream on every page break and on {@link #finish()}.
     */
    static final class Pages implements AutoCloseable {
        private static final float MARGIN = 50f;
        private static final float LINE = 12f;
        private static final int BODY_SIZE = 9;
        /** The printable width between the side margins: text wraps there, where the rules end. */
        private static final float TEXT_WIDTH = PDRectangle.LETTER.getWidth() - 2 * MARGIN;
        private static final String CONTINUATION = "    ";
        private static final PDFont BODY = PDType1Font.HELVETICA;
        private static final PDFont BOLD = PDType1Font.HELVETICA_BOLD;

        private final PDDocument doc = new PDDocument();
        private final PdfLabels labels;
        private final boolean release;
        /** QA J125-03: the hospital the copy is printed at; {@code null} when it is not known. */
        private final UUID readerHospitalId;
        private PDPageContentStream cs;
        private float y;
        private int pageNumber;

        Pages(PdfLabels labels, boolean release) throws IOException {
            this(labels, release, null);
        }

        Pages(PdfLabels labels, boolean release, UUID readerHospitalId) throws IOException {
            this.labels = labels;
            this.release = release;
            this.readerHospitalId = readerHospitalId;
            newPage();
        }

        void title(String text) throws IOException {
            line(BOLD, 16, text);
            y -= 6;
        }

        void heading(String text) throws IOException {
            ensure(LINE * 3);
            y -= 8;
            line(BOLD, 11, text);
            // The rule sits just under the heading's baseline, clear of the first line below it.
            cs.setLineWidth(0.5f);
            cs.moveTo(MARGIN, y + LINE - 3);
            cs.lineTo(PDRectangle.LETTER.getWidth() - MARGIN, y + LINE - 3);
            cs.stroke();
            y -= 3;
        }

        void field(String label, String value) throws IOException {
            if (value != null && !value.isBlank()) wrapped(labels.get("pdf.record.field", label, value));
        }

        void text(String text) throws IOException {
            wrapped(text);
        }

        <T> void rows(List<T> rows, Function<T, String> render) throws IOException {
            if (rows == null || rows.isEmpty()) {
                none(labels.get("pdf.record.none"));
                return;
            }
            // A section that mixes hospitals names the hospital of every row, the printing one included.
            java.util.Set<UUID> hospitals = new java.util.HashSet<>();
            for (T row : rows) {
                if (row instanceof com.example.hms.payload.dto.SourceHospitalRow source && source.getHospitalId() != null) {
                    hospitals.add(source.getHospitalId());
                }
            }
            boolean mixed = hospitals.size() > 1;
            for (T row : rows) {
                String rendered = render.apply(row);
                if (rendered != null && !rendered.isBlank()) {
                    wrapped("• " + join(SEPARATOR, recordedAt(row, mixed), rendered));
                }
            }
        }

        /**
         * QA J125-03: the hospital a row was recorded at, when it is not the one printing the copy, or
         * when its section holds rows of more than one hospital ({@code mixed}). Every section goes
         * through {@link #rows}, so a section of rows that follow the patient cannot be printed without
         * it. A row whose hospital has no name on file still says it comes from elsewhere; with no
         * printing hospital known, every row that names its hospital is labelled.
         */
        private String recordedAt(Object row, boolean mixed) {
            if (!(row instanceof com.example.hms.payload.dto.SourceHospitalRow source)) return null;
            String name = source.getHospitalName() == null ? "" : source.getHospitalName().trim();
            if (source.getHospitalId() == null) {
                return name.isEmpty() ? null : labels.get("pdf.record.row.recordedAt", name);
            }
            if (source.getHospitalId().equals(readerHospitalId)) {
                return mixed && !name.isEmpty() ? labels.get("pdf.record.row.recordedAt", name) : null;
            }
            return name.isEmpty() ? labels.get("pdf.record.row.recordedElsewhere")
                : labels.get("pdf.record.row.recordedAt", name);
        }

        void none(String treatmentText) throws IOException {
            text(release ? labels.get("pdf.record.notIncluded") : treatmentText);
        }

        void wrapped(String text) throws IOException {
            String rest = text == null ? "" : text.trim();
            boolean first = true;
            while (!rest.isEmpty()) {
                String prefix = first ? "" : CONTINUATION;
                int cut = breakPoint(prefix, rest);
                line(BODY, BODY_SIZE, prefix + rest.substring(0, cut).trim());
                rest = rest.substring(cut).trim();
                first = false;
            }
        }

        void gap() {
            y -= LINE;
        }

        byte[] finish() throws IOException {
            closeStream();
            try (ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                doc.save(out);
                return out.toByteArray();
            }
        }

        @Override
        public void close() throws IOException {
            closeStream();
            doc.close();
        }

        /**
         * How many characters of {@code rest} fit on one line after {@code prefix}, measured in the
         * body font: the last space that fits, or as many characters as fit when one word is longer
         * than the line.
         */
        private static int breakPoint(String prefix, String rest) throws IOException {
            if (fits(prefix + rest)) return rest.length();
            int lastSpace = -1;
            int fitting = 0;
            for (int i = 1; i <= rest.length(); i++) {
                if (!fits(prefix + rest.substring(0, i))) break;
                fitting = i;
                // Never start the next line with a separator: break before the word ahead of it.
                if (i < rest.length() && rest.charAt(i) == ' ' && !startsWithSeparator(rest, i + 1)) lastSpace = i;
            }
            if (lastSpace > 0) return lastSpace;
            return Math.max(1, fitting);
        }

        private static boolean startsWithSeparator(String rest, int at) {
            return at < rest.length() && rest.charAt(at) == '·';
        }

        private static boolean fits(String text) throws IOException {
            return BODY.getStringWidth(sanitize(BODY, text)) / 1000f * BODY_SIZE <= TEXT_WIDTH;
        }

        private void line(PDFont font, int size, String text) throws IOException {
            ensure(LINE);
            cs.beginText();
            cs.setFont(font, size);
            cs.newLineAtOffset(MARGIN, y);
            cs.showText(sanitize(font, text));
            cs.endText();
            y -= LINE;
        }

        private void ensure(float needed) throws IOException {
            if (y - needed < MARGIN) newPage();
        }

        private void newPage() throws IOException {
            closeStream();
            PDPage page = new PDPage(PDRectangle.LETTER);
            doc.addPage(page);
            cs = new PDPageContentStream(doc, page);
            pageNumber++;
            y = page.getMediaBox().getHeight() - MARGIN;
        }

        private void closeStream() throws IOException {
            if (cs == null) return;
            cs.beginText();
            cs.setFont(BODY, 8);
            cs.newLineAtOffset(MARGIN, MARGIN / 2);
            cs.showText(sanitize(BODY, labels.get("pdf.record.page", String.valueOf(pageNumber))));
            cs.endText();
            cs.close();
            cs = null;
        }

        /** Standard-14 fonts carry WinAnsi only; a glyph outside it becomes '?', not an exception. */
        private static String sanitize(PDFont font, String text) {
            StringBuilder out = new StringBuilder(text.length());
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '\n' || c == '\r' || c == '\t') {
                    out.append(' ');
                    continue;
                }
                try {
                    font.encode(String.valueOf(c));
                    out.append(c);
                } catch (IllegalArgumentException | IOException e) {
                    out.append('?');
                }
            }
            return out.toString();
        }
    }
}
