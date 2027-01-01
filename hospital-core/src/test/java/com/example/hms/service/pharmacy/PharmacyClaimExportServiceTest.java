package com.example.hms.service.pharmacy;

import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.Hospital;
import com.example.hms.model.Patient;
import com.example.hms.model.pharmacy.Dispense;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.utility.RoleValidator;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * T-52: export service tests — CSV formatting & minimal FHIR Claim bundle.
 */
@ExtendWith(MockitoExtension.class)
@ExtendWith(com.example.hms.i18n.EnglishMessageBundles.class)
@DisplayName("PharmacyClaimExportService")
class PharmacyClaimExportServiceTest {

    @Mock private PharmacyClaimRepository claimRepository;
    @Mock private RoleValidator roleValidator;
    @InjectMocks private PharmacyClaimExportService service;

    private UUID hospitalId;
    private PharmacyClaim claim;

    @BeforeEach
    void setUp() {
        hospitalId = UUID.randomUUID();
        Hospital h = new Hospital();
        h.setId(hospitalId);
        Patient p = new Patient();
        p.setId(UUID.randomUUID());
        p.setFirstName("Adama");
        p.setLastName("Traoré");
        Dispense d = new Dispense();
        d.setId(UUID.randomUUID());
        d.setMedicationName("Métronidazole 500 mg");
        d.setDispensedAt(java.time.LocalDateTime.of(2026, 11, 28, 10, 0));
        claim = PharmacyClaim.builder()
                .dispense(d)
                .patient(p)
                .hospital(h)
                .amount(new BigDecimal("2500"))
                .currency("XOF")
                .claimStatus(PharmacyClaimStatus.SUBMITTED)
                .notes("Prescription #12, comma in text")
                .build();
        claim.setId(UUID.randomUUID());
    }

    @Test
    @DisplayName("CSV export: includes header + one row per claim and escapes commas")
    void exportCsv() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.SUBMITTED)))
                .thenReturn(List.of(claim));

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8);

        assertThat(csv)
                .startsWith("Patient,Record number,Medication,Fill date,")
                .contains("2500,XOF")
                // The note contains a comma so must be quoted.
                .contains("\"Prescription #12, comma in text\"");
    }

    @Test
    @DisplayName("review of #1482: a claim a return took something off exports the amount asked, the amount taken off and the net, apart")
    void aReturnAdjustmentIsExportedApart() {
        claim.setAmount(new BigDecimal("180"));
        claim.setReturnedAmount(new BigDecimal("60"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.SUBMITTED)))
                .thenReturn(List.of(claim));

        String[] csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8).split("\n");
        assertThat(csv[0]).contains(",Amount claimed,Currency,Taken off by patient returns,Still owed by the payer,");
        assertThat(csv[1]).contains(",180,XOF,60,120,");

        String json = new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8);
        assertThat(json)
                .contains("{\"url\":\"" + PharmacyClaimExportService.EXT_ORIGINAL_AMOUNT
                        + "\",\"valueMoney\":{\"value\":180,\"currency\":\"XOF\"}}")
                .contains("{\"url\":\"" + PharmacyClaimExportService.EXT_RETURNED_AMOUNT
                        + "\",\"valueMoney\":{\"value\":60,\"currency\":\"XOF\"}}")
                .contains("\"total\":{\"value\":120,");

        // No return: no adjustment carried.
        claim.setReturnedAmount(BigDecimal.ZERO);
        assertThat(new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.SUBMITTED)), StandardCharsets.UTF_8))
                .doesNotContain("extension");
    }

    @Test
    @DisplayName("QA r125 (M-04): a claim the payer paid or refused is owed nothing more; one still awaited is owed its net")
    void aPaidOrRefusedClaimIsOwedNothing() {
        claim.setAmount(new BigDecimal("270"));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(any(), any())).thenReturn(List.of(claim));

        for (PharmacyClaimStatus settled : List.of(PharmacyClaimStatus.PAID, PharmacyClaimStatus.REJECTED)) {
            claim.setClaimStatus(settled);
            String[] csv = new String(service.exportCsv(List.of(settled)), StandardCharsets.UTF_8).split("\n");
            // Asked 270, nothing returned, nothing still owed.
            assertThat(csv[1]).as(settled.name()).contains(",270,XOF,0,0,");
        }
        for (PharmacyClaimStatus awaited : List.of(PharmacyClaimStatus.DRAFT, PharmacyClaimStatus.SUBMITTED,
                PharmacyClaimStatus.ACCEPTED)) {
            claim.setClaimStatus(awaited);
            String[] csv = new String(service.exportCsv(List.of(awaited)), StandardCharsets.UTF_8).split("\n");
            assertThat(csv[1]).as(awaited.name()).contains(",270,XOF,0,270,");
        }

        // A return after the payer paid: still nothing owed by the payer (the credit due back is the hospital's).
        claim.setClaimStatus(PharmacyClaimStatus.PAID);
        claim.setReturnedAmount(new BigDecimal("70"));
        assertThat(new String(service.exportCsv(List.of(PharmacyClaimStatus.PAID)), StandardCharsets.UTF_8)
            .split("\n")[1]).contains(",270,XOF,70,0,");
        assertThat(claim.outstandingAmount()).isEqualByComparingTo("0");
        assertThat(claim.netAmount()).isEqualByComparingTo("200");
        // The FHIR Claim's total is the cost claimed, not a balance.
        assertThat(new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.PAID)), StandardCharsets.UTF_8))
            .contains("\"total\":{\"value\":200,");
    }

    @Test
    @DisplayName("FHIR export: produces a well-formed Claim bundle with currency + reference")
    void exportFhir() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.SUBMITTED)))
                .thenReturn(List.of(claim));

        String json = new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8);

        assertThat(json)
                .startsWith("{\"resourceType\":\"Bundle\"")
                .contains("\"resourceType\":\"Claim\"")
                .contains("\"status\":\"active\"")
                .contains("\"currency\":\"XOF\"")
                .contains("\"value\":2500");
    }

    @Test
    @DisplayName("Rejects export when no statuses requested")
    void rejectsEmptyStatusList() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        List<PharmacyClaimStatus> empty = List.of();

        assertThatThrownBy(() -> service.exportCsv(empty))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("status");
    }

    @Test
    @DisplayName("Rejects export when statuses list is null")
    void rejectsNullStatusList() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);

        assertThatThrownBy(() -> service.exportCsv(null))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("status");
    }

    @Test
    @DisplayName("QA D4757 (r82): the CSV names the patient, the medicine, the fill day and the status in words")
    void d4757_theCsvIsAStatementAPersonCanRead() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId, List.of(PharmacyClaimStatus.SUBMITTED)))
                .thenReturn(List.of(claim));

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.SUBMITTED)), StandardCharsets.UTF_8);

        String row = csv.split("\n")[1];
        assertThat(row).startsWith("Adama Traoré,")
                .contains(",Métronidazole 500 mg,\"Nov 28, 2026\",")
                .contains(",Submitted,2500,XOF,")
                .endsWith(claim.getId().toString())
                .doesNotContain(hospitalId.toString());
        assertThat(csv).doesNotContain("patient_id");
    }

    @Test
    @DisplayName("QA r127 B-04: a refused claim carries its reason in the CSV, in its own column before the id")
    void r127_theCsvSaysWhyAClaimWasRefused() {
        claim.setClaimStatus(PharmacyClaimStatus.REJECTED);
        claim.setRejectionReason("Policy lapsed, see letter");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId, List.of(PharmacyClaimStatus.REJECTED)))
                .thenReturn(List.of(claim));

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.REJECTED)), StandardCharsets.UTF_8);

        String[] lines = csv.split("\n");
        assertThat(lines[0]).endsWith(",Notes,Rejection reason,Claim id");
        assertThat(lines[1]).endsWith(",\"Policy lapsed, see letter\"," + claim.getId());
    }

    @Test
    @DisplayName("QA r127 B-04: the file names a claim's status with the screen's own word, in French, English and Spanish")
    void r127_theFileAndTheScreenNameAStatusAlike() throws java.io.IOException {
        org.springframework.context.MessageSource server = com.example.hms.i18n.TestMessageSources.bundles();
        for (String language : List.of("fr", "en", "es")) {
            com.fasterxml.jackson.databind.JsonNode screen = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(java.nio.file.Paths.get("../hospital-portal/src/assets/i18n/" + language + ".json").toFile())
                .path("PHARMACY_CLAIMS").path("STATUS");
            for (PharmacyClaimStatus status : PharmacyClaimStatus.values()) {
                assertThat(server.getMessage("pharmacy.claim.status." + status.name(), null,
                        java.util.Locale.forLanguageTag(language)))
                    .as("%s in %s: the CSV's word against the screen's", status, language)
                    .isEqualTo(screen.path(status.name()).asText());
            }
        }
    }

    @Test
    @DisplayName("CSV export: emits header only when no claims are returned")
    void csvHeaderOnlyWhenEmpty() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.DRAFT))).thenReturn(List.of());

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.DRAFT)),
                StandardCharsets.UTF_8);

        assertThat(csv).startsWith("Patient,Record number,Medication,Fill date,");
        // Only the header row, nothing else.
        assertThat(csv.split("\n")).hasSize(1);
    }

    @Test
    @DisplayName("CSV export: handles null dispense, patient, hospital, amount, currency, submittedAt")
    void csvHandlesNullFields() {
        PharmacyClaim bare = PharmacyClaim.builder()
                .claimStatus(PharmacyClaimStatus.DRAFT)
                .build();
        bare.setId(UUID.randomUUID());
        // Ensure all nullable fields are explicitly null.
        bare.setDispense(null);
        bare.setPatient(null);
        bare.setHospital(null);
        bare.setAmount(null);
        bare.setCurrency(null);
        bare.setSubmittedAt(null);
        bare.setNotes(null);
        bare.setCoverageReference(null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.DRAFT))).thenReturn(List.of(bare));

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.DRAFT)),
                StandardCharsets.UTF_8);

        // Should not throw, and should contain the claim id plus many empty fields.
        assertThat(csv)
                .contains(bare.getId().toString())
                .contains(",,,,");
    }

    @Test
    @DisplayName("CSV export: escapes embedded double-quotes in text fields")
    void csvEscapesEmbeddedQuotes() {
        claim.setNotes("contains \"quoted\" text");
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.SUBMITTED))).thenReturn(List.of(claim));

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8);

        // Double-quote escaping doubles up internal quotes inside the quoted field.
        assertThat(csv).contains("\"contains \"\"quoted\"\" text\"");
    }

    @Test
    @DisplayName("CSV export: emits formatted submittedAt when present")
    void csvIncludesSubmittedAt() {
        claim.setSubmittedAt(java.time.LocalDateTime.of(2026, 4, 1, 10, 0));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.SUBMITTED))).thenReturn(List.of(claim));

        String csv = new String(service.exportCsv(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8);

        assertThat(csv).contains("2026-04-01T10:00");
    }

    @Test
    @DisplayName("FHIR export: empty bundle when no claims match")
    void fhirBundleEmpty() {
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId,
                List.of(PharmacyClaimStatus.DRAFT))).thenReturn(List.of());

        String json = new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.DRAFT)),
                StandardCharsets.UTF_8);

        assertThat(json).isEqualTo("{\"resourceType\":\"Bundle\",\"type\":\"collection\",\"entry\":[]}");
    }

    @Test
    @DisplayName("FHIR export: maps DRAFT -> draft, REJECTED -> cancelled")
    void fhirMapsStatuses() {
        PharmacyClaim draft = PharmacyClaim.builder()
                .claimStatus(PharmacyClaimStatus.DRAFT)
                .currency("XOF")
                .amount(new BigDecimal("10"))
                .build();
        draft.setId(UUID.randomUUID());
        PharmacyClaim rejected = PharmacyClaim.builder()
                .claimStatus(PharmacyClaimStatus.REJECTED)
                .currency("XOF")
                .amount(new BigDecimal("20"))
                .build();
        rejected.setId(UUID.randomUUID());
        PharmacyClaim paid = PharmacyClaim.builder()
                .claimStatus(PharmacyClaimStatus.PAID)
                .currency("XOF")
                .amount(new BigDecimal("30"))
                .build();
        paid.setId(UUID.randomUUID());

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(
                any(), any()))
                .thenReturn(List.of(draft, rejected, paid));

        String json = new String(service.exportFhirBundle(
                List.of(PharmacyClaimStatus.DRAFT,
                        PharmacyClaimStatus.REJECTED,
                        PharmacyClaimStatus.PAID)),
                StandardCharsets.UTF_8);

        assertThat(json)
                .contains("\"status\":\"draft\"")
                .contains("\"status\":\"cancelled\"")
                .contains("\"status\":\"active\"");
        // Multiple entries separated by comma
        assertThat(json.split("\"resourceType\":\"Claim\"")).hasSizeGreaterThan(2);
    }

    @Test
    @DisplayName("FHIR export: defaults null status to 'draft', null amount to 0, null currency to XOF")
    void fhirDefaultsForNullFields() {
        PharmacyClaim bare = PharmacyClaim.builder()
                .claimStatus(null)
                .amount(null)
                .currency(null)
                .build();
        bare.setId(UUID.randomUUID());
        bare.setPatient(null);
        bare.setHospital(null);

        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(any(), any()))
                .thenReturn(List.of(bare));

        String json = new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.DRAFT)),
                StandardCharsets.UTF_8);

        assertThat(json)
                .contains("\"status\":\"draft\"")
                .contains("\"value\":0")
                .contains("\"currency\":\"XOF\"")
                // References still emitted (with empty ids)
                .contains("\"Patient/\"")
                .contains("\"Organization/\"");
    }

    @Test
    @DisplayName("FHIR export: includes createdAt when present")
    void fhirIncludesCreatedAt() {
        claim.setCreatedAt(java.time.LocalDateTime.of(2026, 4, 1, 9, 30));
        when(roleValidator.requireActiveHospitalId()).thenReturn(hospitalId);
        when(claimRepository.findByHospitalIdAndClaimStatusIn(any(), any()))
                .thenReturn(List.of(claim));

        String json = new String(service.exportFhirBundle(List.of(PharmacyClaimStatus.SUBMITTED)),
                StandardCharsets.UTF_8);

        assertThat(json).contains("2026-04-01T09:30");
    }
}
