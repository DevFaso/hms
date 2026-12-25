package com.example.hms.service;

import com.example.hms.enums.AuditEventType;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.model.Patient;
import com.example.hms.payload.dto.AuditEventRequestDTO;
import com.example.hms.payload.dto.RestrictedRowsDTO;
import com.example.hms.payload.dto.chartreview.ChartReviewDTO;
import com.example.hms.payload.dto.storyboard.PatientStoryboardDTO;
import com.example.hms.repository.PatientHospitalRegistrationRepository;
import com.example.hms.repository.PatientRepository;
import com.example.hms.repository.UserRepository;
import com.example.hms.security.context.HospitalContext;
import com.example.hms.security.context.HospitalContextHolder;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.MessageSource;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PatientRecordPdfServiceTest {

    @Mock private PatientRepository patientRepository;
    @Mock private PatientHospitalRegistrationRepository registrationRepository;
    @Mock private PatientStoryboardService storyboardService;
    @Mock private ChartReviewService chartReviewService;
    @Mock private AuditEventLogService auditEventLogService;
    @Mock private UserRepository userRepository;
    @Mock private MessageSource messageSource;
    @Mock private com.example.hms.repository.PatientAllergyRepository allergyRepository;
    @Mock private com.example.hms.service.allergy.LegacyAllergyImportLedger allergyImportLedger;
    @InjectMocks private PatientRecordPdfService service;

    private final UUID patientId = UUID.randomUUID();
    private final UUID hospitalId = UUID.randomUUID();

    @BeforeEach
    void scopeToHospital() {
        HospitalContextHolder.setContext(HospitalContext.builder().activeHospitalId(hospitalId).build());
        LocaleContextHolder.setLocale(Locale.FRENCH);
    }

    @AfterEach
    void clearScope() {
        HospitalContextHolder.clear();
        LocaleContextHolder.resetLocaleContext();
    }

    /**
     * The bundle is mocked the way the other service tests mock it: every lookup echoes its
     * key, followed by its arguments. What the test then pins is that each label goes through
     * the bundle (no English literal survives) and in which locale.
     */
    private void echoKeys() {
        when(messageSource.getMessage(anyString(), any(), any(Locale.class))).thenAnswer(inv -> {
            String key = inv.getArgument(0);
            Object[] args = inv.getArgument(1);
            return args == null || args.length == 0 ? key
                : key + " " + Arrays.stream(args).map(String::valueOf).collect(Collectors.joining(" "));
        });
        // getOrCode: a stored code goes through the bundle too (D85), echoed as its key.
        org.mockito.Mockito.lenient().when(messageSource.getMessage(anyString(), any(), anyString(), any(Locale.class)))
            .thenAnswer(inv -> inv.getArgument(0));
    }

    private List<Locale> localesAskedOfTheBundle() {
        ArgumentCaptor<Locale> locales = ArgumentCaptor.forClass(Locale.class);
        verify(messageSource, atLeastOnce()).getMessage(anyString(), any(), locales.capture());
        return locales.getAllValues();
    }

    private void stubCommonPath() {
        Patient patient = new Patient();
        patient.setId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        echoKeys();
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("QA r117 RT-N: the registration's allergy text is printed only for a patient with no allergy row")
    void theDerivedAllergyTextDoesNotStandInForRowsThatNoLongerCount() throws Exception {
        Patient patient = new Patient();
        patient.setId(patientId);
        patient.setAllergies("Penicillin");
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        echoKeys();
        when(storyboardService.getStoryboard(patientId, hospitalId))
            .thenReturn(PatientStoryboardDTO.builder().allergies(List.of()).build());
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId)).thenReturn(chart());

        when(allergyRepository.findByPatient_Id(patientId)).thenReturn(List.of());
        assertThat(textOf(service.render(patientId))).contains("pdf.record.allergies.summary Penicillin");

        // A row exists (refuted since, so it is off the storyboard) and the import has processed the
        // patient: the text is the rows' summary, and the stale text no longer names it.
        when(allergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(new com.example.hms.model.PatientAllergy()));
        when(allergyImportLedger.awaitsImport(patientId, "Penicillin")).thenReturn(false);
        assertThat(textOf(service.render(patientId))).doesNotContain("Penicillin");
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1833: free text the import has not processed yet is printed beside the rows, never dropped")
    void textNotImportedYetIsPrintedEvenWhenRowsExist() throws Exception {
        Patient patient = new Patient();
        patient.setId(patientId);
        patient.setAllergies("Arachide, Penicillin");
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        echoKeys();
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId)).thenReturn(chart());
        // The only row is the refuted penicillin, which the storyboard leaves out.
        when(allergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(new com.example.hms.model.PatientAllergy()));
        when(allergyImportLedger.awaitsImport(patientId, "Arachide, Penicillin")).thenReturn(true);

        when(storyboardService.getStoryboard(patientId, hospitalId))
            .thenReturn(PatientStoryboardDTO.builder().allergies(List.of()).build());
        assertThat(textOf(service.render(patientId))).contains("pdf.record.allergies.summary Arachide, Penicillin");

        // With a visible row: the row and the text.
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(PatientStoryboardDTO.builder()
            .allergies(List.of(PatientStoryboardDTO.AllergySummaryDTO.builder().allergenDisplay("Latex").build())).build());
        assertThat(textOf(service.render(patientId)))
            .contains("Latex", "pdf.record.allergies.summary Arachide, Penicillin");

        // Withheld by the patient's opt-out: the notice, and the text stays withheld with the rows.
        when(storyboardService.getStoryboard(patientId, hospitalId))
            .thenReturn(PatientStoryboardDTO.builder().allergies(List.of()).allergiesWithheld(true).build());
        assertThat(textOf(service.render(patientId)))
            .contains("pdf.record.allergies.withheld").doesNotContain("Arachide");

        // Once the import has recorded the patient, the rows decide.
        when(allergyImportLedger.awaitsImport(patientId, "Arachide, Penicillin")).thenReturn(false);
        when(storyboardService.getStoryboard(patientId, hospitalId))
            .thenReturn(PatientStoryboardDTO.builder().allergies(List.of()).build());
        assertThat(textOf(service.render(patientId))).doesNotContain("Arachide");
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("review of #1833: a summary derived from the rows is not registration text, whatever the import ledger says")
    void aSummaryDerivedFromTheRowsIsNotPrintedAsRegistrationText() throws Exception {
        Patient patient = new Patient();
        patient.setId(patientId);
        patient.setAllergies("Penicillin");
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        echoKeys();
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId)).thenReturn(chart());
        // An allergy recorded on the chart: the write derived the summary from the row, and the
        // import, which runs at start-up, has no ledger entry for the patient yet.
        com.example.hms.model.PatientAllergy row = new com.example.hms.model.PatientAllergy();
        row.setAllergenDisplay("Penicillin");
        row.setActive(true);
        when(allergyRepository.findByPatient_Id(patientId)).thenReturn(List.of(row));
        org.mockito.Mockito.lenient().when(allergyImportLedger.awaitsImport(any(), any())).thenReturn(true);
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(PatientStoryboardDTO.builder()
            .allergies(List.of(PatientStoryboardDTO.AllergySummaryDTO.builder().allergenDisplay("Penicillin").build())).build());

        assertThat(textOf(service.render(patientId)))
            .contains("Penicillin").doesNotContain("pdf.record.allergies.summary");

        // Text that names what no current row holds is not that summary: it is printed.
        patient.setAllergies("Arachide, Penicillin");
        assertThat(textOf(service.render(patientId)))
            .contains("pdf.record.allergies.summary Arachide, Penicillin");
    }

    private void stubHappyPath() {
        stubCommonPath();
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(storyboard());
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId)).thenReturn(chart());
    }

    private static String textOf(byte[] pdf) throws Exception {
        try (PDDocument doc = PDDocument.load(pdf)) {
            return new PDFTextStripper().getText(doc);
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"en", "fr", "es"})
    void exportedImagingHistoryKeepsRevisionIdentityAndLongConclusions(String language) throws Exception {
        Locale locale = Locale.forLanguageTag(language);
        LocaleContextHolder.setLocale(locale);
        Patient patient = new Patient();
        patient.setId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(storyboard());
        var chart = chart();
        var signed = LocalDateTime.of(2026, 11, 15, 10, 20);
        chart.setImaging(List.of(ChartReviewDTO.ImagingEntryDTO.builder().modality("CT").reports(List.of(
            ChartReviewDTO.ImagingReportEntryDTO.builder().reportStatus("FINAL").reportVersion(1)
                .signedAt(signed).impression("Original conclusion").build(),
            ChartReviewDTO.ImagingReportEntryDTO.builder().reportStatus("CORRECTED").reportVersion(2)
                .signedAt(signed.plusHours(1)).impression("Unchanged clinical wording ".repeat(100) + "END-OF-CONCLUSION").build()
        )).build()));
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId)).thenReturn(chart);
        var bundles = com.example.hms.i18n.TestMessageSources.bundles();
        var realLabels = new PatientRecordPdfService(patientRepository, registrationRepository,
            storyboardService, chartReviewService, auditEventLogService, userRepository, bundles, allergyRepository,
            allergyImportLedger);
        String text = textOf(realLabels.render(patientId));
        assertThat(text).contains("Original conclusion", "v1", "v2", "END-OF-CONCLUSION",
            PdfLabels.of(bundles, locale).fmt(signed), PdfLabels.of(bundles, locale).fmt(signed.plusHours(1)))
            .doesNotContain("pdf.record.");
        assertThat(text.indexOf("Original conclusion")).isLessThan(text.indexOf("END-OF-CONCLUSION"));
        assertThat(text).contains(switch (language) {
            case "fr" -> "Corrigé";
            case "es" -> "Corregido";
            default -> "Corrected";
        });
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"en", "fr", "es"})
    void anApprovedDirectivePrintsWithoutAGlobalCodeStatus(String language) throws Exception {
        var bundles = com.example.hms.i18n.TestMessageSources.bundles();
        var board = PatientStoryboardDTO.builder().codeStatus(PatientStoryboardDTO.CodeStatusDTO.builder()
            .status(null).directives(List.of(PatientStoryboardDTO.DirectiveSummaryDTO.builder()
                .directiveType("LIVING_WILL").status("ACTIVE")
                .description("Hospital-owned approved directive").build())).build()).build();
        var labels = PdfLabels.of(bundles, Locale.forLanguageTag(language));
        String text = textOf(PatientRecordPdfService.write(board, ChartReviewDTO.builder().build(), null, labels));
        assertThat(text).contains("Hospital-owned approved directive")
            .doesNotContain(labels.get("pdf.record.codeStatus.none"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"en", "fr", "es"})
    @DisplayName("QA D3901: the printed group is the laboratory's; a typed one is declared, its disagreement and the antibody printed")
    void printsTheConfirmedGroupTheDeclaredOneAndTheAntibody(String language) throws Exception {
        var bundles = com.example.hms.i18n.TestMessageSources.bundles();
        var labels = PdfLabels.of(bundles, Locale.forLanguageTag(language));
        var confirmed = PatientStoryboardDTO.builder().patient(PatientStoryboardDTO.PatientHeaderDTO.builder()
            .fullName("Issouf Kabore").bloodType("A+")
            .bloodGroup(com.example.hms.payload.dto.BloodGroupStatusDTO.builder().declared("A+").confirmed("B+")
                .confirmedAt(LocalDateTime.of(2026, 11, 25, 9, 30)).confirmedHospitalName("Centre Test")
                .discrepancy(true).alloImmunised(true).antibodySpecificities("anti-E").build())
            .build()).build();
        // A long line may wrap: compared with its whitespace folded.
        String text = textOf(PatientRecordPdfService.write(confirmed, ChartReviewDTO.builder().build(), null, labels))
            .replaceAll("\\s+", " ");
        assertThat(text).contains(labels.get("pdf.record.field.bloodType.confirmed", "B+", "Centre Test",
                labels.fmt(LocalDateTime.of(2026, 11, 25, 9, 30))))
            .contains(labels.get("pdf.record.field.bloodType.differs", "A+"))
            .contains(labels.get("pdf.record.field.alloImmunisation"))
            .contains("anti-E");

        var unidentified = PatientStoryboardDTO.builder().patient(PatientStoryboardDTO.PatientHeaderDTO.builder()
            .fullName("Awa Kabore").bloodGroup(com.example.hms.payload.dto.BloodGroupStatusDTO.builder()
                .alloImmunised(true).build()).build()).build();
        assertThat(textOf(PatientRecordPdfService.write(unidentified, ChartReviewDTO.builder().build(), null, labels))
            .replaceAll("\\s+", " "))
            .contains(labels.get("pdf.record.field.alloImmunisation.unidentified"));

        // A payload with the typed group alone (no status): printed as declared, never as the laboratory's.
        var typedOnly = PatientStoryboardDTO.builder().patient(PatientStoryboardDTO.PatientHeaderDTO.builder()
            .fullName("Rasmata Ouedraogo").bloodType("O-").build()).build();
        String typed = textOf(PatientRecordPdfService.write(typedOnly, ChartReviewDTO.builder().build(), null, labels));
        assertThat(typed).contains(labels.get("pdf.record.field.bloodType.declaredOnly", "O-"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"en", "fr", "es"})
    void omittedReleaseFieldsNeverAssertClinicalAbsence(String language) throws Exception {
        var bundles = com.example.hms.i18n.TestMessageSources.bundles();
        var labels = PdfLabels.of(bundles, Locale.forLanguageTag(language));
        var board = PatientStoryboardDTO.builder().codeStatus(PatientStoryboardDTO.CodeStatusDTO.builder()
            .status(null).directives(List.of()).build()).build();
        String release = textOf(PatientRecordPdfService.write(board, ChartReviewDTO.builder().build(), null, labels, true));
        assertThat(release).contains(labels.get("pdf.record.notIncluded"))
            .contains(labels.get("pdf.record.releaseScope").substring(0, 45))
            .doesNotContain(labels.get("pdf.record.none"), labels.get("pdf.record.codeStatus.none"), labels.get("pdf.record.encounter.none"));
        board.getCodeStatus().setStatus("DNR");
        String treatment = textOf(PatientRecordPdfService.write(board, ChartReviewDTO.builder().build(), "LEGACY-PENICILLIN-ALLERGY", labels));
        assertThat(treatment).contains("LEGACY-PENICILLIN-ALLERGY", labels.get("pdf.record.none"))
            .doesNotContain(labels.get("pdf.record.notIncluded"));
    }

    @Test
    void anApprovedHospitalMismatchFailsBeforeAnyPatientRead() {
        var approved = new com.example.hms.service.roi.RoiRequestService.ApprovedCopy(patientId, UUID.randomUUID(), UUID.randomUUID());
        assertThatThrownBy(() -> service.renderForRoi(approved)).isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        verifyNoInteractions(patientRepository, registrationRepository, storyboardService, chartReviewService, auditEventLogService);
    }

    @Test
    void thePatientsOwnApprovedCopyIsRenderedAtTheApprovingHospitalWithNoPinnedScope_D4270() throws Exception {
        HospitalContextHolder.clear();
        stubCommonPath();
        when(storyboardService.getHospitalReleaseStoryboard(patientId, hospitalId)).thenReturn(storyboard());
        // QA D4270 review: the patient's own copy reads the patient release view, never the staff release view.
        when(chartReviewService.getPatientReleaseChart(patientId, hospitalId)).thenReturn(chart());
        UUID requestId = UUID.randomUUID();
        when(auditEventLogService.logEvent(any())).thenReturn(
            com.example.hms.payload.dto.AuditEventLogResponseDTO.builder().id(UUID.randomUUID()).build());
        // A staff copy with no pinned scope stays refused: only the resolved own copy carries its hospital.
        assertThatThrownBy(() -> service.renderForRoi(new com.example.hms.service.roi.RoiRequestService.ApprovedCopy(patientId, requestId, hospitalId)))
            .isInstanceOf(org.springframework.security.access.AccessDeniedException.class);
        assertThat(textOf(service.renderForRoi(new com.example.hms.service.roi.RoiRequestService.ApprovedCopy(patientId, requestId, hospitalId, true)))).contains("Karim Porgo");
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.DATA_ACCESS);
        assertThat(audit.getValue().getResourceId()).isEqualTo(requestId.toString());
        assertThat(audit.getValue().getHospitalId()).isEqualTo(hospitalId);
        verify(storyboardService, never()).getStoryboard(any(), any());
        verify(chartReviewService, never()).getHospitalReleaseChart(any(), any());
        verify(chartReviewService, never()).getCompleteChartReview(any(), any());
    }

    @Test
    void roiDownloadEmitsExactlyOneRequestLinkedEventAndReturnsARealPdf() throws Exception {
        stubCommonPath();
        when(storyboardService.getHospitalReleaseStoryboard(patientId, hospitalId)).thenReturn(storyboard());
        when(chartReviewService.getHospitalReleaseChart(patientId, hospitalId)).thenReturn(chart());
        UUID requestId = UUID.randomUUID();
        when(auditEventLogService.logEvent(any())).thenReturn(
            com.example.hms.payload.dto.AuditEventLogResponseDTO.builder().id(UUID.randomUUID()).build());
        assertThat(textOf(service.renderForRoi(new com.example.hms.service.roi.RoiRequestService.ApprovedCopy(patientId, requestId, hospitalId)))).contains("Karim Porgo");
        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.DATA_ACCESS);
        assertThat(com.example.hms.enums.DisclosureCategory.classify(audit.getValue().getEventType(), audit.getValue().getEntityType())).isNull();
        assertThat(audit.getValue().getEntityType()).isEqualTo("ROI_REQUEST");
        assertThat(audit.getValue().getResourceId()).isEqualTo(requestId.toString());
        assertThat(audit.getValue().getPatientId()).isEqualTo(patientId);
        assertThat(audit.getValue().getHospitalId()).isEqualTo(hospitalId);
    }

    @Test
    void roiDownloadRefusesBothANullAuditResultAndAnAuditException() {
        stubCommonPath();
        when(storyboardService.getHospitalReleaseStoryboard(patientId, hospitalId)).thenReturn(storyboard());
        when(chartReviewService.getHospitalReleaseChart(patientId, hospitalId)).thenReturn(chart());
        UUID requestId = UUID.randomUUID();
        assertThatThrownBy(() -> service.renderForRoi(new com.example.hms.service.roi.RoiRequestService.ApprovedCopy(patientId, requestId, hospitalId)))
            .isInstanceOf(com.example.hms.exception.RoiAuditUnavailableException.class);
        when(auditEventLogService.logEvent(any())).thenThrow(new IllegalStateException("cdx-audit-down"));
        assertThatThrownBy(() -> service.renderForRoi(new com.example.hms.service.roi.RoiRequestService.ApprovedCopy(patientId, requestId, hospitalId)))
            .isInstanceOf(com.example.hms.exception.RoiAuditUnavailableException.class);
    }

    @Test
    void theCopyNamesWhoPrintedIt_neverTheirSignInName_D4807() throws Exception {
        stubHappyPath();
        com.example.hms.model.User printer = new com.example.hms.model.User();
        printer.setUsername("r81s.printer.r81");
        printer.setFirstName("Awa");
        printer.setLastName("Sawadogo");
        org.mockito.Mockito.lenient().when(userRepository.findByUsername("r81s.printer.r81"))
            .thenReturn(Optional.of(printer));
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
            new org.springframework.security.authentication.UsernamePasswordAuthenticationToken(
                "r81s.printer.r81", null, List.of()));
        try {
            String text = textOf(service.render(patientId));
            assertThat(text).contains("pdf.record.printedBy Awa Sawadogo").doesNotContain("r81s.printer.r81");

            // No name on record: no line at all, rather than the sign-in name.
            printer.setFirstName(" ");
            printer.setLastName(null);
            String nameless = textOf(service.render(patientId));
            assertThat(nameless).doesNotContain("pdf.record.printedBy").doesNotContain("r81s.printer.r81");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void rendersIdentityStoryboardAndChartAndAuditsTheExportWithoutTheName() throws Exception {
        stubHappyPath();

        byte[] pdf = service.render(patientId);

        assertThat(new String(pdf, 0, 5, java.nio.charset.StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        try (PDDocument doc = PDDocument.load(pdf)) {
            String text = new PDFTextStripper().getText(doc);
            // Every label is a bundle key; dates are the request locale's (French here).
            assertThat(text)
                .contains("pdf.record.title", "Hospital B", "Karim Porgo", "HBX4939", "28 janv. 1985",
                    "pdf.record.field.ageYears 41", "Peanut butter", "Hypertension", "pdf.record.enum.CONSULTATION",
                    "8 mai 2026 23:10", "Haemoglobin", "Amoxicillin", "pdf.record.codeStatus.none",
                    "pdf.record.section.procedures", "pdf.record.none", "pdf.record.page 1")
                .doesNotContain("Patient record", "Code status", "None recorded", "1985-01-28");
            // A tab in a note preview and a glyph outside WinAnsi must not break the file.
            assertThat(text).contains("SOAP").doesNotContain("\t");
            assertThat(doc.getNumberOfPages()).isGreaterThanOrEqualTo(1);
        }
        assertThat(localesAskedOfTheBundle()).containsOnly(Locale.FRENCH);

        ArgumentCaptor<AuditEventRequestDTO> audit = ArgumentCaptor.forClass(AuditEventRequestDTO.class);
        verify(auditEventLogService).logEvent(audit.capture());
        assertThat(audit.getValue().getEventType()).isEqualTo(AuditEventType.PATIENT_EXPORT);
        assertThat(audit.getValue().getResourceId()).isEqualTo(patientId.toString());
        assertThat(audit.getValue().getPatientId()).as("ordinary treatment retains its pre-ROI DTO shape").isNull();
        // QA D533: anchored at the exporting hospital so the row names it.
        assertThat(audit.getValue().getHospitalId()).isEqualTo(hospitalId);
        assertThat(audit.getValue().getEventDescription())
            .contains("Patient/" + patientId, "4 chart entries")
            .doesNotContain("Karim", "Porgo", "HBX4939");
    }

    @Test
    void aLongChartFlowsOntoFurtherPages() throws Exception {
        Patient patient = new Patient();
        patient.setId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(storyboard());
        ChartReviewDTO chart = chart();
        chart.setEncounters(IntStream.range(0, 120).mapToObj(i -> {
            ChartReviewDTO.EncounterEntryDTO e = new ChartReviewDTO.EncounterEntryDTO();
            e.setEncounterDate(LocalDateTime.of(2026, 1, 1, 8, 0).plusDays(i));
            e.setEncounterType("FOLLOW_UP");
            e.setChiefComplaint("Visit " + i + " " + "x".repeat(140));
            return e;
        }).toList());
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId))
            .thenReturn(chart);
        echoKeys();

        try (PDDocument doc = PDDocument.load(service.render(patientId))) {
            assertThat(doc.getNumberOfPages()).isGreaterThan(2);
            assertThat(new PDFTextStripper().getText(doc))
                .contains("Visit 119", "pdf.record.page " + doc.getNumberOfPages());
        }
    }

    @Test
    void labelsAndDatesFollowTheRequestLocale() throws Exception {
        LocaleContextHolder.setLocale(Locale.ENGLISH);
        stubHappyPath();

        String text = textOf(service.render(patientId));

        assertThat(text).contains("Jan 28, 1985", "May 8, 2026 23:10").doesNotContain("28 janv. 1985");
        assertThat(localesAskedOfTheBundle()).containsOnly(Locale.ENGLISH);
    }

    @Test
    void fallsBackToFrenchOutsideARequest() throws Exception {
        // No locale context at all (a job, a test): the product's first language, not the JVM default.
        LocaleContextHolder.resetLocaleContext();
        stubHappyPath();

        String text = textOf(service.render(patientId));

        assertThat(text).contains("28 janv. 1985");
        assertThat(localesAskedOfTheBundle()).containsOnly(Locale.FRENCH);
    }

    @Test
    void refusesWithoutAnActiveHospitalScope() {
        HospitalContextHolder.clear();

        assertThatThrownBy(() -> service.render(patientId)).isInstanceOf(AccessDeniedException.class);
        verify(auditEventLogService, never()).logEvent(any());
        verify(messageSource, never()).getMessage(anyString(), any(), any(Locale.class));
    }

    @Test
    void answersNotFoundForAPatientNotRegisteredAtTheActiveHospital() {
        Patient patient = new Patient();
        patient.setId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(false);

        assertThatThrownBy(() -> service.render(patientId)).isInstanceOf(ResourceNotFoundException.class);
        verify(storyboardService, never()).getStoryboard(any(), any());
        verify(auditEventLogService, never()).logEvent(any());
    }

    @Test
    @DisplayName("the optional sections render: no active encounter, directives, an impression, consent, held rows")
    void rendersTheOptionalSections() throws Exception {
        // The happy-path fixture leaves these empty, so every branch below was
        // unexercised: a chart with no active encounter, a code status carrying
        // directives, imaging with an impression, procedures with and without
        // consent, and rows another hospital withheld.
        Patient patient = new Patient();
        patient.setId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        echoKeys();

        PatientStoryboardDTO board = storyboard();
        board.setActiveEncounter(null);
        board.setCodeStatus(PatientStoryboardDTO.CodeStatusDTO.builder()
            .status("DNR")
            .directives(List.of(PatientStoryboardDTO.DirectiveSummaryDTO.builder()
                .directiveType("LIVING_WILL").status("ACTIVE")
                .effectiveDate(LocalDate.of(2024, 3, 9))
                .description("No intubation").build()))
            .build());
        board.setRestrictedRows(List.of(
            RestrictedRowsDTO.builder().hospitalName("Hospital C").departmentName("Maternity").count(4).build()));
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(board);

        ChartReviewDTO chart = chart();
        chart.setImaging(List.of(ChartReviewDTO.ImagingEntryDTO.builder()
            .orderedAt(LocalDateTime.of(2026, 5, 10, 9, 30))
            .modality("CT").studyType("Head").bodyRegion("Cranium").status("FINAL")
            .reportImpression("No acute intracranial abnormality").build(),
            // QA D1924 / D1926 (r53): the conclusion and its addendum; no "Sans objet" laterality.
            ChartReviewDTO.ImagingEntryDTO.builder()
                .orderedAt(LocalDateTime.of(2026, 5, 10, 10, 30))
                .modality("CT").studyType("Abdomen").laterality("NOT_APPLICABLE").status("RESULTS_AVAILABLE")
                .reportImpression("Appendicite").reports(List.of(
                    ChartReviewDTO.ImagingReportEntryDTO.builder().reportStatus("FINAL").impression("Appendicite").build(),
                    ChartReviewDTO.ImagingReportEntryDTO.builder().reportStatus("ADDENDUM").impression("Inchangé").build()))
                .build()));
        chart.setProcedures(List.of(
            ChartReviewDTO.ProcedureEntryDTO.builder()
                .orderedAt(LocalDateTime.of(2026, 5, 11, 8, 0))
                .procedureName("Lumbar puncture").procedureCategory("DIAGNOSTIC")
                .urgency("ROUTINE").status("ORDERED").orderingProviderName("DoctorBF DoctorBL")
                .consentObtained(true).build(),
            ChartReviewDTO.ProcedureEntryDTO.builder()
                .orderedAt(LocalDateTime.of(2026, 5, 12, 8, 0))
                .procedureName("Paracentesis").procedureCategory("THERAPEUTIC")
                .urgency("URGENT").status("ORDERED").orderingProviderName("DoctorBF DoctorBL")
                .consentObtained(false).build()));
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId))
            .thenReturn(chart);

        String text = textOf(service.render(patientId));

        assertThat(text)
            .contains("pdf.record.encounter.none",
                "DNR", "LIVING_WILL", "pdf.record.directive.from", "intubation",
                "CT", "pdf.record.imaging.impression",
                "pdf.record.imaging.identifiedImpression", "Appendicite", "pdf.record.imaging.identifiedAddendum", "Inchangé",
                "Lumbar puncture", "pdf.record.procedure.consentObtained",
                "Paracentesis", "pdf.record.procedure.consentNotRecorded",
                // The count only; never the withheld rows themselves.
                "pdf.record.heldRows")
            .doesNotContain("Maternity", "Hospital C", "NOT_APPLICABLE");
    }

    @Test
    @DisplayName("a chief complaint on the active encounter is carried onto the page")
    void rendersTheChiefComplaint() throws Exception {
        Patient patient = new Patient();
        patient.setId(patientId);
        when(patientRepository.findByIdUnscoped(patientId)).thenReturn(Optional.of(patient));
        when(registrationRepository.existsByPatientIdAndHospitalId(patientId, hospitalId)).thenReturn(true);
        echoKeys();

        PatientStoryboardDTO board = storyboard();
        board.getActiveEncounter().setChiefComplaint("Fièvre depuis trois jours");
        when(storyboardService.getStoryboard(patientId, hospitalId)).thenReturn(board);
        when(chartReviewService.getCompleteChartReview(patientId, hospitalId))
            .thenReturn(chart());

        assertThat(textOf(service.render(patientId)))
            .contains("pdf.record.encounter.chiefComplaint", "Fièvre depuis trois jours");
    }

    private PatientStoryboardDTO storyboard() {
        return PatientStoryboardDTO.builder()
            .hospitalId(hospitalId)
            .hospitalName("Hospital B")
            .patient(PatientStoryboardDTO.PatientHeaderDTO.builder()
                .id(patientId).mrn("HBX4939").firstName("Karim").lastName("Porgo").fullName("Karim Porgo")
                .dateOfBirth(LocalDate.of(1985, 1, 28)).ageYears(41).gender("MALE").bloodType("A-").build())
            .allergies(List.of(PatientStoryboardDTO.AllergySummaryDTO.builder()
                .allergenDisplay("Peanut butter").severity("HIGH").reaction("Urticaria").build()))
            .problems(List.of(PatientStoryboardDTO.ProblemSummaryDTO.builder()
                .problemDisplay("Hypertension").problemCode("I10").status("ACTIVE").chronic(true)
                .onsetDate(LocalDate.of(2020, 5, 1)).build()))
            .activeEncounter(PatientStoryboardDTO.ActiveEncounterDTO.builder()
                .encounterType("CONSULTATION").status("ARRIVED").encounterDate(LocalDateTime.of(2026, 8, 27, 1, 39))
                .departmentName("General Practices").staffFullName("DoctorBF DoctorBL").build())
            .codeStatus(null)
            .build();
    }

    private ChartReviewDTO chart() {
        ChartReviewDTO chart = new ChartReviewDTO();
        ChartReviewDTO.EncounterEntryDTO e = new ChartReviewDTO.EncounterEntryDTO();
        e.setEncounterDate(LocalDateTime.of(2026, 5, 8, 23, 10));
        e.setEncounterType("CONSULTATION");
        e.setStatus("COMPLETED");
        e.setDepartmentName("General Practices");
        e.setChiefComplaint("Headaches");
        ChartReviewDTO.NoteEntryDTO n = new ChartReviewDTO.NoteEntryDTO();
        n.setDocumentedAt(LocalDateTime.of(2026, 5, 8, 23, 32));
        n.setTemplate("SOAP");
        n.setAuthorName("DoctorBF DoctorBL");
        n.setSigned(true);
        n.setPreview("A — Assessment\tstable ☃");
        ChartReviewDTO.ResultEntryDTO r = new ChartReviewDTO.ResultEntryDTO();
        r.setResultDate(LocalDateTime.of(2026, 5, 9, 8, 0));
        r.setTestName("Haemoglobin");
        r.setTestCode("718-7");
        r.setResultValue("13.2");
        r.setReleased(true);
        r.setResultUnit("g/dL");
        ChartReviewDTO.MedicationEntryDTO m = new ChartReviewDTO.MedicationEntryDTO();
        m.setCreatedAt(LocalDateTime.of(2026, 5, 9, 0, 13));
        m.setMedicationName("Amoxicillin");
        m.setDosage("1000 mg");
        m.setFrequency("3 daily");
        m.setDuration("10 days");
        m.setStatus("SIGNED");
        chart.setEncounters(List.of(e));
        chart.setNotes(List.of(n));
        chart.setResults(List.of(r));
        chart.setMedications(List.of(m));
        chart.setImaging(List.of());
        chart.setProcedures(null);
        return chart;
    }

    @Test
    void anAllergyKnownOnlyAsTheRegistrationSummaryIsPrintedNotNone() throws Exception {
        echoKeys();
        PatientStoryboardDTO board = PatientStoryboardDTO.builder().allergies(List.of()).build();
        ChartReviewDTO emptyChart = ChartReviewDTO.builder().build();
        byte[] pdf = PatientRecordPdfService.write(board, emptyChart, "Penicillin",
            PdfLabels.of(messageSource, Locale.FRENCH));
        assertThat(textOf(pdf)).contains("pdf.record.allergies.summary Penicillin");
    }

    @Test
    @org.junit.jupiter.api.DisplayName("QA r117: allergies withheld by the patient's opt-out are never printed as none recorded")
    void withheldAllergiesAreSaidNotPrintedAsNone() throws Exception {
        echoKeys();
        ChartReviewDTO emptyChart = ChartReviewDTO.builder().build();
        PatientStoryboardDTO nothingShown = PatientStoryboardDTO.builder().allergies(List.of()).allergiesWithheld(true).build();
        String text = textOf(PatientRecordPdfService.write(nothingShown, emptyChart, null,
            PdfLabels.of(messageSource, Locale.FRENCH)));
        int section = text.indexOf("pdf.record.section.allergies");
        String allergies = text.substring(section, text.indexOf("pdf.record.section.", section + 1));
        assertThat(allergies).contains("pdf.record.allergies.withheld").doesNotContain("pdf.record.none");

        PatientStoryboardDTO oneShown = PatientStoryboardDTO.builder().allergiesWithheld(true)
            .allergies(List.of(PatientStoryboardDTO.AllergySummaryDTO.builder().allergenDisplay("Latex").build())).build();
        assertThat(textOf(PatientRecordPdfService.write(oneShown, emptyChart, null, PdfLabels.of(messageSource, Locale.FRENCH))))
            .contains("pdf.record.allergies.withheld", "Latex");

        PatientStoryboardDTO notWithheld = PatientStoryboardDTO.builder().allergies(List.of()).build();
        assertThat(textOf(PatientRecordPdfService.write(notWithheld, emptyChart, null, PdfLabels.of(messageSource, Locale.FRENCH))))
            .doesNotContain("pdf.record.allergies.withheld");
    }

    /** QA D2260 (r63): an addendum prints under its note, dated and signed, in the reader's language. */
    @Test
    void aNotesAddendumIsPrintedUnderIt_D2260() throws Exception {
        org.springframework.context.MessageSource real = com.example.hms.i18n.TestMessageSources.bundles();
        ChartReviewDTO chart = chart();
        chart.getNotes().get(0).setAddenda(List.of(ChartReviewDTO.NoteAddendumEntryDTO.builder()
            .content("CRP 85 mg/L, confirme l infection")
            .authorName("Aminata Ouedraogo")
            .signedAt(LocalDateTime.of(2026, 11, 19, 4, 13))
            .build(), ChartReviewDTO.NoteAddendumEntryDTO.builder()
            .content("second addendum")
            .documentedAt(LocalDateTime.of(2026, 11, 19, 5, 0))
            .build()));
        byte[] pdf = PatientRecordPdfService.write(PatientStoryboardDTO.builder().allergies(List.of()).build(), chart,
            null, PdfLabels.of(real, Locale.FRENCH));
        String text = textOf(pdf).replaceAll("\\s+", " ");
        assertThat(text).contains("Addendum").contains("Aminata Ouedraogo").contains("CRP 85 mg/L, confirme l infection")
            .contains("second addendum");
    }

    @Test
    void aStoredCodeIsNeverPrintedRaw() {
        PdfLabels t = PdfLabels.of(messageSource, Locale.FRENCH);
        when(messageSource.getMessage(anyString(), any(), anyString(), any(Locale.class)))
            .thenAnswer(inv -> inv.getArgument(2));
        assertThat(PatientRecordPdfService.label(t, "WAITING_FOR_PHYSICIAN")).isEqualTo("waiting for physician");
        assertThat(PatientRecordPdfService.label(t, null)).isNull();
    }

    /** QA D1168 (D1134 class): the allergy's severity is the feminine "gravité" word, as on the chart. */
    @Test
    void theAllergySeverityAgreesWithGraviteInEveryLocale_D1168() {
        org.springframework.context.MessageSource real = com.example.hms.i18n.TestMessageSources.bundles();
        assertThat(PatientRecordPdfService.severityLabel(PdfLabels.of(real, Locale.FRENCH), "MODERATE"))
            .isEqualTo("modérée");
        assertThat(PatientRecordPdfService.severityLabel(PdfLabels.of(real, Locale.forLanguageTag("es")), "MODERATE"))
            .isEqualTo("moderada");
        assertThat(PatientRecordPdfService.severityLabel(PdfLabels.of(real, Locale.FRENCH), null)).isNull();
    }

    @Test
    void d740_anUnreleasedResultPrintsAsPendingWithNoValueOrFlag() throws Exception {
        // Re-test D740: record.pdf printed "Kaliémie (KAL-A) - 1.8 mmol/L - Critique" before release.
        echoKeys();
        ChartReviewDTO.ResultEntryDTO r = new ChartReviewDTO.ResultEntryDTO();
        r.setTestName("Kaliemie");
        r.setTestCode("KAL-A");
        r.setResultValue("1.8");
        r.setResultUnit("mmol/L");
        r.setAbnormalFlag("CRITICAL");
        r.setReleased(false);
        ChartReviewDTO chart = ChartReviewDTO.builder().results(List.of(r)).build();
        String text = textOf(PatientRecordPdfService.write(PatientStoryboardDTO.builder().allergies(List.of()).build(),
            chart, null, PdfLabels.of(messageSource, Locale.FRENCH)));
        assertThat(text).contains("Kaliemie").contains("pdf.record.result.pending")
            .doesNotContain("1.8").doesNotContain("mmol/L").doesNotContain("CRITICAL");
    }

    @Test
    void qaD678AControlledMedicationFromTheChartIsMarkedInThePdf() throws Exception {
        // The chart review now marks catalog-controlled orders (ChartReviewServiceImplTest); the PDF prints that flag.
        echoKeys();
        ChartReviewDTO.MedicationEntryDTO m = new ChartReviewDTO.MedicationEntryDTO();
        m.setMedicationName("Morphine");
        m.setControlledSubstance(true);
        ChartReviewDTO chart = ChartReviewDTO.builder().medications(List.of(m)).build();
        byte[] pdf = PatientRecordPdfService.write(PatientStoryboardDTO.builder().allergies(List.of()).build(),
            chart, null, PdfLabels.of(messageSource, Locale.FRENCH));
        assertThat(textOf(pdf)).contains("pdf.record.medication.controlled");
    }
    @Test
    void qaD1106AReleasedLabValuePrintsWithTheReadersDecimalSeparator() throws Exception {
        // Round 19: record.pdf printed "Kaliémie (K) - 2.5 mmol/L" in a French export.
        echoKeys();
        ChartReviewDTO.ResultEntryDTO r = new ChartReviewDTO.ResultEntryDTO();
        r.setTestName("Kaliemie");
        r.setTestCode("K");
        r.setResultValue("2.5");
        r.setResultUnit("mmol/L");
        r.setReleased(true);
        ChartReviewDTO chart = ChartReviewDTO.builder().results(List.of(r)).build();
        PatientStoryboardDTO board = PatientStoryboardDTO.builder().allergies(List.of()).build();
        assertThat(textOf(PatientRecordPdfService.write(board, chart, null, PdfLabels.of(messageSource, Locale.FRENCH))))
            .contains("2,5 mmol/L").doesNotContain("2.5");
        assertThat(textOf(PatientRecordPdfService.write(board, chart, null, PdfLabels.of(messageSource, Locale.ENGLISH))))
            .contains("2.5 mmol/L");
    }
}
