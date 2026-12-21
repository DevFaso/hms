package com.example.hms.controller;

import com.example.hms.enums.integration.IntegrationMessageDirection;
import com.example.hms.enums.integration.IntegrationMessageStatus;
import com.example.hms.hl7.mllp.Hl7MessageHeader;
import com.example.hms.service.integration.message.IntegrationMessageRecorder;
import com.example.hms.exception.ResourceNotFoundException;
import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.LabResultRequestDTO;
import com.example.hms.payload.dto.LabResultResponseDTO;
import com.example.hms.service.LabResultService;
import com.example.hms.service.integration.message.MllpRecordingContext;
import com.example.hms.service.platform.MllpAllowedSenderService;
import com.example.hms.utility.Hl7v2MessageBuilder;
import com.example.hms.utility.Hl7v2MessageBuilder.ParsedObservation;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.UUID;
import com.example.hms.security.ClinicalActor;
import com.example.hms.service.support.LabResultAdministrativeView;

/**
 * Inbound HL7v2 adapter endpoint.
 * Accepts raw HL7v2 text messages from analyzers/middleware and parses
 * ORU^R01 observation segments into {@code LabResult} records.
 *
 * <p>In production this endpoint would also be secured with network-level
 * controls (IP allowlist, mTLS) and a dedicated service/LLP listener. Here it
 * is exposed as a REST endpoint.
 *
 * <p><strong>RBAC is not the tenant boundary here.</strong> The roles on the
 * handler say the caller may ingest results somewhere; they say nothing about
 * whose order this is, and the order id arrives in a request header the caller
 * chooses. The boundary is the MLLP allowlist: the message's own sending pair
 * (MSH-3 application, MSH-4 facility) must resolve to an active allowlist
 * entry, and the order must belong to the hospital that entry points at - the
 * same rule the MLLP transport applies to the same messages, so an analyzer
 * cannot reach through one door what the other refuses it.
 */
@Slf4j
@RestController
@RequestMapping("/lab/hl7/adapter")
@Tag(name = "HL7v2 Inbound Adapter", description = "Accepts inbound HL7v2 ORU^R01 messages from lab analyzers")
@RequiredArgsConstructor
public class Hl7InboundController {

    private final Hl7v2MessageBuilder hl7v2MessageBuilder;
    private final LabResultService labResultService;
    private final IntegrationMessageRecorder recorder;
    private final MllpAllowedSenderService mllpAllowedSenderService;

    /**
     * POST /lab/hl7/inbound
     * Accepts a raw HL7v2 message body (Content-Type: text/plain or text/hl7-v2)
     * and creates a {@code LabResult} record from the FIRST observation.
     *
     * <p>Single-result by design: this REST adapter returns one DTO and takes
     * its order linkage from headers, so it deliberately keeps first-OBX
     * semantics even though the parser now returns every OBX. Multi-OBX
     * fan-out lives on the MLLP path ({@code MllpInboundLabService}), which
     * persists one row per observation.
     *
     * <p>The caller must supply {@code X-Lab-Order-Id} and {@code X-Assignment-Id}
     * headers because HL7v2 PIDs in this environment are UUIDs, not MRNs, and
     * the order linkage must be explicit.
     *
     * <p>Those headers are the caller's own claim about which order this is,
     * which is why they are not trusted on their own: the message must also
     * identify a sender the receiving hospital has allowlisted, and the order
     * must be one that hospital handles. X-Assignment-Id must be the caller's
     * own live assignment. A caller with no hospital scope of their own must
     * also hold a lab or clinical role at the sender's hospital and name an
     * assignment there; that is checked before the order is read, so it
     * cannot tell an existing order from a missing one. An unknown sender, a
     * caller without that standing and an order belonging to somebody else
     * all get the same 404.
     */
    @PostMapping(value = "/inbound",
                 consumes = {MediaType.TEXT_PLAIN_VALUE, "text/hl7-v2", MediaType.APPLICATION_OCTET_STREAM_VALUE})
    @PreAuthorize("hasAnyRole('LAB_TECHNICIAN', 'LAB_SCIENTIST', 'LAB_MANAGER', 'HOSPITAL_ADMIN', 'SUPER_ADMIN')")
    @Operation(summary = "HL7v2 ORU^R01 Inbound",
               description = "Parses an inbound HL7v2 ORU^R01 message and creates a LabResult. "
                           + "Requires X-Lab-Order-Id (UUID) and X-Assignment-Id (UUID) request headers. "
                           + "The message's sending pair (MSH-3, MSH-4) must resolve to an active MLLP "
                           + "allowlist entry, and the lab order must belong to that entry's hospital.")
    @ApiResponse(responseCode = "201", description = "LabResult created from HL7 message")
    @ApiResponse(responseCode = "400",
                 description = "Unparseable HL7v2 message, or an MSH field wider than its column "
                             + "(the answer names the field and the limit)")
    @ApiResponse(responseCode = "404",
                 description = "The sending pair is not allowlisted; X-Assignment-Id is not the caller's "
                             + "own live assignment; a caller with no hospital scope holds no lab or "
                             + "clinical role, or no assignment, at the sender's hospital; or the order is "
                             + "not one that hospital handles. Deliberately the same answer for all of them.")
    public ResponseEntity<ApiResponseWrapper<LabResultResponseDTO>> inbound(
        @RequestBody String hl7Message,
        @RequestHeader("X-Lab-Order-Id")    UUID labOrderId,
        @RequestHeader("X-Assignment-Id")   UUID assignmentId,
        @RequestHeader(name = "Accept-Language", required = false) Locale locale) {
        Hl7MessageHeader header = null;
        try {
            header = readHeaderOrNull(hl7Message);
            var response = process(hl7Message, labOrderId, assignmentId, locale, header);
            var body = response.getBody();
            String result = body == null || body.getData() == null ? null : body.getData().getId();
            recordRest(header, result, null);
            return response;
        } catch (RuntimeException refused) {
            recordRest(header, null, refused instanceof com.example.hms.exception.BusinessException business
                ? business.getMessageKey() : "hl7.inbound.refused");
            throw refused;
        }
    }

    private void recordRest(Hl7MessageHeader header, String result, String error) {
        try {
            String app = header == null ? null : header.sendingApplication();
            String facility = header == null ? null : header.sendingFacility();
            String sender = MllpRecordingContext.integrationId(app, facility);
            UUID organization = header == null ? null : mllpAllowedSenderService.resolveHospital(app, facility)
                .map(MllpRecordingContext::organizationId).orElse(null);
            recorder.recordMessage(sender, organization, IntegrationMessageDirection.INBOUND, "ORU^R01 (REST)",
                null, error == null ? IntegrationMessageStatus.RECEIVED : IntegrationMessageStatus.FAILED,
                error, result == null ? null : "lab-result:" + result);
        } catch (RuntimeException failure) {
            log.warn("HL7 REST journal unavailable ({})", failure.getClass().getSimpleName());
        }
    }

    private ResponseEntity<ApiResponseWrapper<LabResultResponseDTO>> process(
        String hl7Message, UUID labOrderId, UUID assignmentId, Locale locale, Hl7MessageHeader header) {

        // The MSH line, for the replay guard. Parsed here because the
        // observation records carry OBX/OBR only — and defensively, because
        // Hl7MessageInspector is written for the MLLP transport, where a
        // malformed frame is answered with an AR rather than an HTTP status:
        // it throws MllpProtocolException (which no @ExceptionHandler maps,
        // so it would surface as a 500) for a body that does not start with
        // MSH, and a StringIndexOutOfBoundsException for a body of exactly
        // "MSH". Running it ahead of the parse guard therefore turned this
        // endpoint's documented 400 into a 500. A body we cannot read an MSH
        // from simply has no replay identity; the guard below still rejects
        // it as unparseable, which is the 400 the contract promises.

        java.util.List<ParsedObservation> observations = hl7v2MessageBuilder.parseOruR01(hl7Message);
        if (observations == null || observations.isEmpty()) {
            throw new com.example.hms.exception.BusinessException(
                "hl7.message.unreadable");
        }
        ParsedObservation obs = observations.get(0);
        // OBX-5 is stored as sent into lab_results.result_value (2048), so it
        // is held to that width here: refused with a 400 naming the field and
        // the limit, not truncated (a cut result is a different result) and
        // not left to fail at flush as a server error. Decided on the message
        // alone, before the sender is resolved, so it reveals nothing.
        if (!com.example.hms.utility.Hl7FieldBounds.fits(
                obs.resultValue(), com.example.hms.utility.Hl7FieldBounds.RESULT_VALUE_MAX)) {
            throw new com.example.hms.exception.BusinessException(
                "hl7.field.tooLong", "OBX-5", com.example.hms.utility.Hl7FieldBounds.RESULT_VALUE_MAX);
        }

        // Who is sending, resolved the way the MLLP transport resolves it.
        // Runs after the parse guard so an unreadable body still gets the 400
        // the contract documents, and before anything is logged or written so
        // an unknown sender learns nothing about the order it named.
        UUID senderHospitalId = resolveSenderHospital(header);

        LabResultRequestDTO dto = LabResultRequestDTO.builder()
            .labOrderId(labOrderId)
            .assignmentId(assignmentId)
            .patientId(resolvePatientId(obs.patientId()))
            // Truncated to the columns they land in, exactly as the MLLP
            // path does with trimToNull(..., 255). Persisting them verbatim
            // meant a long analyte code or facility name failed an ingest
            // that worked before these fields were carried at all.
            .testCode(trimToColumn(obs.testCode()))
            // MSH-3/4/10: what makes a retransmission recognisable as one.
            // The same key the MLLP ingest writes to these columns: the pair
            // as the allowlist matches it (so it fits: it equals an allowlist
            // entry), MSH-10 exactly as bounded at parse, spaces aside.
            .sourceSendingApplication(MllpRecordingContext.senderKey(header == null ? null : header.sendingApplication()))
            .sourceSendingFacility(MllpRecordingContext.senderKey(header == null ? null : header.sendingFacility()))
            .sourceMessageControlId(MllpRecordingContext.messageControlIdKey(
                header == null ? null : header.messageControlId()))
            .resultValue(obs.resultValue())
            .resultUnit(obs.resultUnit())
            .resultDate(obs.resultDate() != null ? obs.resultDate() : LocalDateTime.now())
            .notes("Imported via HL7v2 ORU^R01 inbound adapter.")
            .build();

        LabResultResponseDTO created =
            labResultService.createIngestedLabResult(dto, senderHospitalId, locale);

        // After the service, not before. An allowlisted sender still has to
        // clear the order-belongs-to-its-hospital check inside, so a line
        // written before the call says "accepted" for every order id a sender
        // walks, including the ones it is then refused.
        //
        // None of the message's own fields appear here. They are the caller's
        // text: a value with an embedded newline forges log entries, and a test
        // code is the analyte being run on a named patient's specimen. The
        // order id is a UUID we parsed, and identifies the ingest just as well.
        log.info("Inbound HL7v2 ORU^R01 recorded against lab order {} ({} observation(s) parsed, first recorded)",
            labOrderId, observations.size());
        // QA D5020 (class of D4152): the stored result answers with its trend and read-back values; an administrator
        // sending a message gets the routing facts of what was recorded, not the patient's values.
        if (ClinicalActor.isAdministrativeLabReader()) {
            created = LabResultAdministrativeView.criticalResult(created);
        }
        return ResponseEntity.status(201).body(ApiResponseWrapper.success(created));
    }

    /** The longest any of these source columns is. */
    private static final int SOURCE_COLUMN_LENGTH = 255;

    /**
     * The MSH line, or null when this body has none.
     *
     * <p>{@code Hl7MessageInspector} belongs to the MLLP transport and
     * signals a malformed frame by throwing; here a malformed body is just a
     * body with no replay identity, and the parse guard that follows answers
     * it with the documented 400.
     *
     * <p>A <b>refused</b> MSH - a field wider than its column - is a 400 of
     * its own, naming the field and the limit: it was answered 404
     * {@code laborder.notfound} (an MSH we could not read identifies no
     * sender), which sent an integrator looking for a missing order that was
     * never the problem. Safe to say, and before the allowlist: a width check
     * is decided on the message alone and reveals nothing about any tenant.
     * The text never carries the value.
     */
    private com.example.hms.hl7.mllp.Hl7MessageHeader readHeaderOrNull(String hl7Message) {
        try {
            return com.example.hms.hl7.mllp.Hl7MessageInspector.parseHeader(hl7Message);
        } catch (com.example.hms.hl7.mllp.MllpFieldWidthException refused) {
            // A refused MSH, not an unreadable one: a field wider than its
            // column. WARN, because DEBUG is off in production. Safe to log and
            // to answer: the message names the field and the limit, never a
            // value. An empty or non-MSH body is a different exception and
            // still falls through to the DEBUG line below.
            log.warn("Inbound HL7v2 ORU^R01 MSH refused: {}", refused.getMessage());
            if (refused.fieldName() != null && refused.maximum() != null) {
                throw new com.example.hms.exception.BusinessException(
                    "hl7.field.tooLong", refused.fieldName(), refused.maximum());
            }
            throw new com.example.hms.exception.BusinessException(
                "hl7.header.invalid");
        } catch (RuntimeException notReadable) {
            log.debug("Inbound HL7v2 body carries no readable MSH; no replay identity: {}",
                notReadable.getMessage());
            return null;
        }
    }

    /**
     * The hospital this message's sending pair is allowlisted for.
     *
     * <p>Refused as a missing lab order, not as a forbidden sender. The two
     * answers have to be indistinguishable: told apart, a caller could walk
     * order ids with a sending pair it knows is unknown and learn which ids
     * exist, which is the accession oracle this codebase already closed once on
     * the ORU path. A message with no readable MSH is refused the same way - a
     * sender that does not identify itself is not a known sender.
     */
    private UUID resolveSenderHospital(com.example.hms.hl7.mllp.Hl7MessageHeader header) {
        // The two causes are distinguished in the log and only in the log. The
        // caller is told nothing either way, so this is the only place an
        // integration engineer can tell a malformed frame from a missing
        // /mllp-allowed-senders row - and without it the first cause left only a
        // DEBUG line, which is off in production.
        //
        // Neither line carries the sender fields. They are the caller's own
        // text and would forge log entries; that the refusal happened is the
        // operational fact, and which pair was offered belongs in the allowlist
        // administration screens.
        if (header == null) {
            log.warn("Inbound HL7v2 ORU^R01 refused: no readable MSH, so the message identifies no sender");
            throw new ResourceNotFoundException("laborder.notfound");
        }
        return mllpAllowedSenderService
            .resolveHospitalId(header.sendingApplication(), header.sendingFacility())
            .orElseThrow(() -> {
                log.warn("Inbound HL7v2 ORU^R01 refused: the sending pair is not on the active MLLP allowlist");
                return new ResourceNotFoundException("laborder.notfound");
            });
    }

    /** Trim to the column, as the MLLP path does; blank becomes null. */
    private static String trimToColumn(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        return trimmed.length() <= SOURCE_COLUMN_LENGTH
            ? trimmed : trimmed.substring(0, SOURCE_COLUMN_LENGTH);
    }

    /** HL7v2 PID may contain a UUID string or an MRN. Parse if it looks like a UUID. */
    private UUID resolvePatientId(String rawPid) {
        if (rawPid == null || rawPid.isBlank()) return null;
        try {
            return UUID.fromString(rawPid);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
