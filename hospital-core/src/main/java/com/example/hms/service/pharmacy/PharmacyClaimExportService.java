package com.example.hms.service.pharmacy;

import com.example.hms.utility.CsvCells;
import com.example.hms.enums.PharmacyClaimStatus;
import com.example.hms.exception.BusinessException;
import com.example.hms.model.pharmacy.PharmacyClaim;
import com.example.hms.repository.pharmacy.PharmacyClaimRepository;
import com.example.hms.utility.RoleValidator;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;

/**
 * T-48: batch claim export. Produces:
 *  - CSV for AMU reconciliation workflows (spreadsheet-friendly)
 *  - A minimal FHIR R4 Claim JSON bundle (no HAPI dependency required)
 *
 * Export scope is the caller's active hospital and any status set the caller
 * chooses (defaults to {@code SUBMITTED} + {@code ACCEPTED} for AMU batches).
 */
@Service
@RequiredArgsConstructor
public class PharmacyClaimExportService {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final PharmacyClaimRepository claimRepository;
    private final RoleValidator roleValidator;

    @Transactional(readOnly = true)
    public byte[] exportCsv(List<PharmacyClaimStatus> statuses) {
        List<PharmacyClaim> claims = loadClaims(statuses);
        StringBuilder sb = new StringBuilder();
        // QA D4757 (r82): a statement the insurer can read: the headers in the reader's language, the patient by name
        // and record number, the medicine and the day of the fill, the status in words. The claim id stays last, for
        // reconciliation.
        sb.append(String.join(",", headers().stream().map(PharmacyClaimExportService::csvEscape).toList()))
          .append('\n');
        for (PharmacyClaim c : claims) {
            com.example.hms.model.pharmacy.Dispense fill = c.getDispense();
            UUID hospitalId = c.getHospital() != null ? c.getHospital().getId() : null;
            sb.append(csvEscape(c.getPatient() != null ? c.getPatient().getFullName() : null))
              .append(',').append(csvEscape(com.example.hms.mapper.pharmacy.PatientIdentityLine.mrnOf(c.getPatient(),
                      hospitalId)))
              .append(',').append(csvEscape(fill != null ? fill.getMedicationName() : null))
              .append(',').append(csvEscape(fillDay(fill)))
              .append(',').append(csvEscape(c.getCoverageReference()))
              .append(',').append(csvEscape(c.getClaimStatus() != null
                      ? com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.status." + c.getClaimStatus().name())
                      : null))
              // QA D5041 (review of #1482): what was asked of the payer, then what the patient's returns took off it
              // and what the payer still owes, each in its own column. QA r125 (M-04): a claim the payer paid or
              // refused is owed nothing more, whatever it asked.
              .append(',').append(csv(c.getAmount()))
              .append(',').append(csv(c.getCurrency()))
              .append(',').append(csv(c.getAmount() != null ? nzReturned(c) : null))
              .append(',').append(csv(c.getAmount() != null ? c.outstandingAmount() : null))
              .append(',').append(csv(c.getSubmittedAt() != null ? c.getSubmittedAt().format(ISO) : ""))
              .append(',').append(csvEscape(c.getNotes()))
              // QA r127 B-04: a refused claim says why, as the screen does.
              .append(',').append(csvEscape(c.getRejectionReason()))
              .append(',').append(csv(c.getId()))
              .append('\n');
        }
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    /** QA D4757: the column headers of the claims CSV, in order, in the request's language. */
    static List<String> headers() {
        return List.of(com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.patient"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.mrn"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.medication"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.fillDate"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.coverageReference"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.status"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.amount"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.currency"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.returnedAmount"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.netAmount"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.submittedAt"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.notes"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.rejectionReason"),
                com.example.hms.utility.MessageUtil.resolve("pharmacy.claim.export.col.claimId"));
    }

    /** The day the fill was handed over, else the day it was recorded, the reader's way; empty when unknown. */
    private static String fillDay(com.example.hms.model.pharmacy.Dispense fill) {
        if (fill == null) {
            return "";
        }
        java.time.LocalDateTime at = fill.getDispensedAt() != null ? fill.getDispensedAt() : fill.getCreatedAt();
        return at == null ? "" : com.example.hms.utility.DisplayDates.date(at.toLocalDate());
    }

    @Transactional(readOnly = true)
    public byte[] exportFhirBundle(List<PharmacyClaimStatus> statuses) {
        List<PharmacyClaim> claims = loadClaims(statuses);
        StringBuilder sb = new StringBuilder(256);
        sb.append("{\"resourceType\":\"Bundle\",\"type\":\"collection\",\"entry\":[");
        boolean first = true;
        for (PharmacyClaim c : claims) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"resource\":")
              .append(toFhirClaim(c))
              .append('}');
        }
        sb.append("]}");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }

    private String toFhirClaim(PharmacyClaim c) {
        return "{"
                + "\"resourceType\":\"Claim\","
                + "\"id\":" + quote(String.valueOf(c.getId())) + ","
                + "\"status\":" + quote(fhirStatus(c.getClaimStatus())) + ","
                + "\"use\":\"claim\","
                + "\"created\":" + quote(c.getCreatedAt() != null ? c.getCreatedAt().format(ISO) : "") + ","
                + "\"patient\":{\"reference\":" + quote("Patient/" + id(c.getPatient() != null ? c.getPatient().getId() : null)) + "},"
                + "\"provider\":{\"reference\":" + quote("Organization/" + id(c.getHospital() != null ? c.getHospital().getId() : null)) + "},"
                + returnAdjustment(c)
                // Claim.total is the cost claimed (FHIR R4), not a balance: it stays the net claim once paid.
                + "\"total\":{"
                + "\"value\":" + (c.getAmount() != null ? fhirDecimal(c.netAmount()) : "0")
                + ",\"currency\":" + quote(c.getCurrency() != null ? c.getCurrency() : "XOF")
                + "}"
                + "}";
    }

    /** A FHIR decimal: the wire format (plain digits, a point), never the reader's display. */
    private static String fhirDecimal(java.math.BigDecimal value) {
        return value.toPlainString();
    }

    /** What the patient's returns took off a claim; zero when none. */
    private static java.math.BigDecimal nzReturned(PharmacyClaim c) {
        return c.getReturnedAmount() != null ? c.getReturnedAmount() : java.math.BigDecimal.ZERO;
    }

    /**
     * QA D5041 (review of #1482): a claim that patient returns took something off carries, beside its total (what the
     * payer still owes), the amount first asked and the amount the returns took off, so the payer's system sees an
     * adjustment and not a silently smaller claim. Nothing when no return touched it.
     */
    private static String returnAdjustment(PharmacyClaim c) {
        if (c.getAmount() == null || nzReturned(c).signum() <= 0) {
            return "";
        }
        String currency = quote(c.getCurrency() != null ? c.getCurrency() : "XOF");
        return "\"extension\":["
                + "{\"url\":" + quote(EXT_ORIGINAL_AMOUNT) + ",\"valueMoney\":{\"value\":"
                + fhirDecimal(c.getAmount()) + ",\"currency\":" + currency + "}},"
                + "{\"url\":" + quote(EXT_RETURNED_AMOUNT) + ",\"valueMoney\":{\"value\":"
                + fhirDecimal(nzReturned(c)) + ",\"currency\":" + currency + "}}"
                + "],";
    }

    /** The amount first asked of the payer, before any return. */
    static final String EXT_ORIGINAL_AMOUNT = "urn:e-keneya:fhir:extension:pharmacy-claim-original-amount";
    /** What patient returns took off the claim since (its adjustments, summed). */
    static final String EXT_RETURNED_AMOUNT = "urn:e-keneya:fhir:extension:pharmacy-claim-returned-amount";

    private List<PharmacyClaim> loadClaims(List<PharmacyClaimStatus> statuses) {
        UUID hospitalId = roleValidator.requireActiveHospitalId();
        if (hospitalId == null) {
            throw new BusinessException("pharmacy.claim.export.hospitalRequired");
        }
        if (statuses == null || statuses.isEmpty()) {
            throw new BusinessException("pharmacy.claim.export.statusRequired");
        }
        return claimRepository.findByHospitalIdAndClaimStatusIn(hospitalId, statuses);
    }

    private static String fhirStatus(PharmacyClaimStatus s) {
        if (s == null) {
            return "draft";
        }
        return switch (s) {
            case DRAFT -> "draft";
            case SUBMITTED, ACCEPTED, PAID -> "active";
            case REJECTED -> "cancelled";
        };
    }

    private static String csv(Object v) {
        return v == null ? "" : CsvCells.safe(v.toString());
    }

    private static String id(UUID id) {
        return id == null ? "" : id.toString();
    }

    private static String csvEscape(String v) {
        if (v == null || v.isEmpty()) {
            return "";
        }
        String cleaned = CsvCells.safe(v.replace("\r", " ").replace("\n", " "));
        if (cleaned.contains(",") || cleaned.contains("\"")) {
            return "\"" + cleaned.replace("\"", "\"\"") + "\"";
        }
        return cleaned;
    }

    private static String quote(String v) {
        return "\"" + (v == null ? "" : v.replace("\\", "\\\\").replace("\"", "\\\"")) + "\"";
    }
}
