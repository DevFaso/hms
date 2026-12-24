package com.example.hms.controller;

import com.example.hms.enums.PrescriptionStatus;
import com.example.hms.payload.dto.identifiersearch.SearchTermRequestDTO;
import com.example.hms.payload.dto.ApiResponseWrapper;
import com.example.hms.payload.dto.PrescriptionRequestDTO;
import com.example.hms.payload.dto.PrescriptionResponseDTO;
import com.example.hms.payload.dto.prescription.PrescriptionSmsDispatchRequestDTO;
import com.example.hms.payload.dto.prescription.PrescriptionSmsDispatchResponseDTO;
import com.example.hms.service.PrescriptionReaderRoles;
import com.example.hms.service.PrescriptionService;
import com.example.hms.service.PrescriptionSmsDispatchService;
import org.springframework.security.core.Authentication;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.context.MessageSource;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.util.HtmlUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import com.example.hms.payload.dto.PharmacistVerificationRequestDTO;
import com.example.hms.payload.dto.PrescriptionClarificationRequestDTO;
import com.example.hms.payload.dto.PrescriptionClarificationResolutionDTO;
import com.example.hms.service.pharmacy.PharmacistVerificationService;
import com.example.hms.service.pharmacy.PrescriptionClarificationService;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

@RestController
@RequestMapping("/prescriptions")
@Tag(name = "Prescription Management", description = "APIs for managing prescriptions")
@SecurityRequirement(name = "bearerAuth")
@RequiredArgsConstructor
public class PrescriptionController {

    private final PrescriptionService prescriptionService;
    private final PharmacistVerificationService pharmacistVerificationService;
    private final PrescriptionClarificationService clarificationService;
    private final PrescriptionSmsDispatchService smsDispatchService;
    private final MessageSource messageSource;
    /** QA D3054 (r68): the prescriber's ordonnance. */
    private final com.example.hms.service.pharmacy.OrdonnancePdfService ordonnancePdfService;

    @PostMapping
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Create Prescription", description = "Creates a new prescription (doctor, nurse or midwife).")
    public ResponseEntity<PrescriptionResponseDTO> create(
        @org.springframework.validation.annotation.Validated({jakarta.validation.groups.Default.class,
            com.example.hms.validation.OnCreate.class}) @RequestBody PrescriptionRequestDTO request,
        Locale locale) {
        // QA D706: a new prescription from the prescribing form states the
        // quantity to hand over; the dispense is capped at it (OnCreate on the
        // body: QA D1318, named with the other missing fields). Order sets and
        // legacy rows without one are handled in the service and the dispense:
        // a controlled substance is refused without it.
        PrescriptionResponseDTO created = prescriptionService.createPrescription(request, locale);
        return new ResponseEntity<>(created, HttpStatus.CREATED);
    }

    /**
     * The signing ceremony (P2 #16).
     *
     * <p>SIGNED used to be a status a client could simply assert, with nothing
     * on the row to contradict it. This is now the only path that sets it, and
     * it records who signed, when, and a SHA-256 digest of what they signed.
     *
     * <p>Roles are narrower than create on purpose: nurses and hospital admins
     * may draft a prescription, but signing is the prescriber's own act and the
     * service additionally requires the caller to BE the prescription's
     * prescriber. The annotation is the coarse filter; the service is the real
     * check.
     */
    @PostMapping("/{id}/sign")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Sign a prescription",
        description = "Records the prescriber's signature: signer, timestamp and a digest of the "
            + "signed content. Only the prescribing clinician can sign, and only a DRAFT or "
            + "PENDING_SIGNATURE prescription can be signed.")
    public ResponseEntity<PrescriptionResponseDTO> sign(
        @PathVariable UUID id,
        // Round 18: the re-authentication a controlled-drug signature needs.
        @org.springframework.web.bind.annotation.RequestBody(required = false)
        @jakarta.validation.Valid com.example.hms.payload.dto.SignPrescriptionRequestDTO reauthentication,
        Locale locale) {
        return ResponseEntity.ok(prescriptionService.signPrescription(id, reauthentication, locale));
    }

    /**
     * The co-sign ceremony (P2 #15). Same role note as sign: the annotation is
     * the coarse filter, and the service additionally requires the caller to be
     * a prescriber OTHER than the prescription's own. Only doctors can
     * co-sign: E9 #68 took the never-seeded nurse-practitioner role off
     * every guard, so the annotation now says what always held.
     */
    @PostMapping("/{id}/cosign")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Co-sign a prescription that requires it",
        description = "Records a second prescriber's co-signature on a prescription flagged "
            + "requiresCosign. The co-signer must not be the prescribing clinician, and only a "
            + "DRAFT or PENDING_SIGNATURE prescription can be co-signed.")
    public ResponseEntity<PrescriptionResponseDTO> cosign(
        @PathVariable UUID id,
        Locale locale) {
        return ResponseEntity.ok(prescriptionService.cosignPrescription(id, locale));
    }

    /**
     * Tier 2 item 33 — the pharmacist-verification ceremony.
     *
     * <p>Pharmacist roles only, and deliberately NOT the prescriber roles:
     * the service refuses self-verification, but keeping doctors off the
     * endpoint entirely means the refusal is never the first thing they
     * learn about the rule.
     */
    @PostMapping("/{id}/pharmacist-verify")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Verify a prescription as a pharmacist",
        description = "Records the pharmacist check that a controlled or co-sign-required "
            + "prescription needs before a nurse may administer it. Server identity and server "
            + "clock; the prescribing clinician cannot verify their own prescription; only a "
            + "SIGNED or TRANSMITTED prescription can be verified. Any later edit to the "
            + "prescription clears the verification and it must be repeated.")
    public ResponseEntity<PrescriptionResponseDTO> pharmacistVerify(
        @PathVariable UUID id,
        @Valid @RequestBody(required = false) PharmacistVerificationRequestDTO request,
        Locale locale) {
        String note = request != null ? request.getNote() : null;
        // QA D1555 / Policy 4: an allergy conflict is held for the prescriber's review; nothing sent here releases it.
        pharmacistVerificationService.verify(id, note);
        return ResponseEntity.ok(prescriptionService.getPrescriptionAfterWrite(id, locale));
    }

    /**
     * Round 19 (QA D1096): the paediatric dose review the decision support
     * asked for ("a pharmacist or physician must review the dose"). A
     * pharmacist, or a signing physician of the order's hospital who is not
     * its prescriber, records it with a reason; the order is not signed until
     * then. The service checks the hospital role and the prescriber.
     */
    @PostMapping("/{id}/pediatric-dose-review")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER','DOCTOR')")
    @Operation(summary = "Record the paediatric dose review an order needs before it is signed",
        description = "For a child under the medication's manual-review age, or outside every weight band, "
            + "the dose check gives no automatic verdict. A pharmacist or a physician other than the "
            + "prescriber records the review with a mandatory reason; the signer cannot be the reviewer. "
            + "Any later edit of the order clears the review.")
    public ResponseEntity<PrescriptionResponseDTO> pediatricDoseReview(
        @PathVariable UUID id,
        @Valid @RequestBody(required = false) com.example.hms.payload.dto.PediatricDoseReviewRequestDTO request,
        Locale locale) {
        String reason = request != null ? request.getReason() : null;
        return ResponseEntity.ok(prescriptionService.recordPediatricDoseReview(id, reason, locale));
    }

    /**
     * Policy 4 (user recommendation 2026-11-10, pending clinical approval): the allergy conflict a signed
     * order meets now, for the prescriber who reviews it. The signing authority, as for /sign; the
     * service requires a signing physician of the order's hospital, or its own prescriber.
     */
    @GetMapping("/{id}/allergy-conflict")
    @PreAuthorize("hasAuthority('ROLE_DOCTOR')")
    @Operation(summary = "Read the allergy conflict a signed prescription meets",
        description = "The allergy card, the token the review sends back, and the prescriber's review on record.")
    public ResponseEntity<com.example.hms.payload.dto.prescription.AllergyConflictDTO> allergyConflict(@PathVariable UUID id) {
        return ResponseEntity.ok(prescriptionService.getAllergyConflict(id));
    }

    /**
     * Policy 4 (pending clinical approval): an authorized prescriber reviews the allergy conflict that
     * holds a signed order at the eMAR and the pharmacy. A nurse's or a pharmacist's reason never
     * releases it. Only at the order's own hospital (a shared patient's order elsewhere is read-only).
     */
    @PostMapping("/{id}/allergy-review")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Review the allergy conflict of a signed prescription",
        description = "CONTINUE (with a plan) or STOP, with a mandatory rationale and the token of the conflict "
            + "shown. Recorded on the order with the reviewer and the time, and audited. The eMAR and pharmacy "
            + "gates honour a CONTINUE while the allergy and the order stay as reviewed; STOP refuses them.")
    public ResponseEntity<com.example.hms.payload.dto.prescription.AllergyConflictDTO> allergyReview(
        @PathVariable UUID id,
        @Valid @RequestBody com.example.hms.payload.dto.prescription.AllergyConflictReviewRequestDTO request) {
        return ResponseEntity.ok(prescriptionService.reviewAllergyConflict(id, request));
    }

    /**
     * Gap G5 — the pharmacist sends an order back with a question.
     *
     * <p>Pharmacist roles, mirroring {@link #pharmacistVerify}. No
     * {@code SecurityConfig} matcher covers {@code /prescriptions/**}: the
     * path rides {@code anyRequest().authenticated()} and this annotation is
     * the gate, so the two cannot disagree (PrescriptionControllerTest pins
     * the absence of a matcher).
     */
    @PostMapping("/{id}/request-clarification")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'PHARMACIST','PHARMACY_VERIFIER')")
    @Operation(summary = "Send a prescription back to its prescriber for clarification",
        description = "Moves a prescription awaiting a fill to PENDING_CLARIFICATION with the "
            + "pharmacist's reason, takes it off the work queue, and notifies the prescriber. "
            + "Only a SIGNED, TRANSMITTED, PARTIALLY_FILLED, PENDING_STOCK or PARTNER_REJECTED "
            + "prescription can be sent back.")
    public ResponseEntity<PrescriptionResponseDTO> requestClarification(
        @PathVariable UUID id,
        @Valid @RequestBody PrescriptionClarificationRequestDTO request,
        Locale locale) {
        clarificationService.requestClarification(id, request.getReason());
        return ResponseEntity.ok(prescriptionService.getPrescriptionAfterWrite(id, locale));
    }

    /**
     * Gap G5 — a doctor at the prescribing hospital answers and the order
     * returns to SIGNED. Doctors only, as for sign and co-sign; the service
     * additionally requires a staff profile at the prescription's hospital.
     */
    @PostMapping("/{id}/resolve-clarification")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    @Operation(summary = "Resolve a pharmacist's clarification request",
        description = "Records the prescriber's answer and returns a PENDING_CLARIFICATION "
            + "prescription to SIGNED so the pharmacy can fill or route it. Any doctor with a "
            + "staff profile at the prescribing hospital may answer; the answer is optional when "
            + "the order itself was edited.")
    public ResponseEntity<PrescriptionResponseDTO> resolveClarification(
        @PathVariable UUID id,
        @Valid @RequestBody(required = false) PrescriptionClarificationResolutionDTO request,
        Locale locale) {
        clarificationService.resolveClarification(id, request != null ? request.getResponse() : null);
        // The guarded read on purpose: this endpoint is ROLE_DOCTOR-only, so the
        // ownership guard is a no-op for every caller that can reach it, and
        // routing it through the unguarded read would widen that surface for
        // nothing.
        return ResponseEntity.ok(prescriptionService.getPrescriptionById(id, locale));
    }

    /**
     * QA D3054 (r68): the ordonnance a prescriber hands the patient, as a PDF (inline, never cached).
     * The prescribing roles that sign an order to take home: doctor and midwife. The active hospital's
     * prescriptions only, in force and not waiting on a prescriber's review.
     */
    @GetMapping(value = "/{id}/ordonnance", produces = MediaType.APPLICATION_PDF_VALUE)
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','MIDWIFE')")
    @Operation(summary = "Prescription (ordonnance) PDF",
        description = "The printable ordonnance for the patient: every in-force medicine of the same visit, "
            + "with the prescriber and a signature line.")
    public ResponseEntity<byte[]> ordonnance(@PathVariable UUID id) {
        return com.example.hms.controller.pharmacy.StockOutRoutingController
            .printedCopyResponse(ordonnancePdfService.forPrescriber(id));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_PHARMACIST',"
        + "'ROLE_PHARMACY_VERIFIER','ROLE_PATIENT')")
    @Operation(summary = "Get Prescription by ID", description = "Fetch a prescription by ID. A patient "
        + "receives their copy without the pharmacist-to-prescriber clarification exchange.")
    public ResponseEntity<PrescriptionResponseDTO> getById(
        @PathVariable UUID id,
        Authentication auth,
        Locale locale) {
        PrescriptionResponseDTO dto = prescriptionService.getPrescriptionById(id, locale);
        if (isPatientOnly(auth)) {
            dto = com.example.hms.service.support.PatientSafeView.prescription(dto);
        }
        return ResponseEntity.ok(dto);
    }

    /**
     * The same patient-copy rule as {@code /me/patient/prescriptions} (gap
     * G7): a principal that holds ROLE_PATIENT and no clinical reader role
     * gets the copy without the clarification exchange.
     *
     * <p>The rule itself now lives in {@link PrescriptionReaderRoles} because
     * {@code PrescriptionServiceImpl.getPrescriptionById} decides the same
     * question — whether this caller may read anyone's prescription or only
     * their own — and the two must not drift apart.
     */
    static boolean isPatientOnly(Authentication auth) {
        return PrescriptionReaderRoles.isPatientOnly(auth);
    }

    /**
     * Gap G9 — {@code ROLE_PHARMACY_VERIFIER} reads prescriptions.
     *
     * <p>The role's job IS the drug and the dose: it holds
     * {@code /pharmacist-verify} and {@code /request-clarification}, both of
     * which are judgments about the order as written. It could make neither
     * without reading the order, and could not read the prescriber's answer to
     * its own question. A narrower "verification projection" was considered and
     * rejected: every field on the response — dose, route, frequency,
     * duration, the co-sign and controlled-substance flags, the clarification
     * exchange — is material to the check, and a second DTO would be a second
     * place for the redaction rules to drift. The patient copy is untouched:
     * {@link #isPatientOnly} still strips the clarification exchange for a
     * principal holding only {@code ROLE_PATIENT}.
     *
     * <p>Gap G12 — the {@code status} filter. Without it the page is a slice
     * of the tenant, so the clinical inbox could count N orders awaiting
     * clarification while the list showed none of them. Absent, behaviour is
     * exactly as before.
     */
    @GetMapping
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_PHARMACIST',"
        + "'ROLE_PHARMACY_VERIFIER','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Search/List Prescriptions",
        description = "List prescriptions with optional filters + pagination. Repeat or "
            + "comma-separate `status` to restrict the page to those PrescriptionStatus values; "
            + "omit it for every status. SUPER_ADMIN sees results across all hospitals.")
    public ResponseEntity<Page<PrescriptionResponseDTO>> list(
        @RequestParam(required = false) UUID patientId,
        @RequestParam(required = false) UUID staffId,
        @RequestParam(required = false) UUID encounterId,
        @RequestParam(required = false) List<PrescriptionStatus> status,
        @ParameterObject Pageable pageable,
        Locale locale) {
        return ResponseEntity.ok(
            prescriptionService.list(patientId, staffId, encounterId, status, pageable, locale)
        );
    }

    /**
     * QA D1314: the prescriptions page's search box searches the hospital's list, so a term with
     * an id filter is refused: never silently a different list. The term (a drug, a patient's or a
     * prescriber's name) travels in the body, never in the URL (proxy and access logs, browser
     * history, front-end tracing); the status filter and the paging stay in the query.
     */
    @com.example.hms.security.ReadsOnly("the prescriptions page's search box, under POST so the typed term stays"
        + " out of the URL")
    @PostMapping("/term-search")
    @PreAuthorize("hasAnyAuthority('ROLE_DOCTOR','ROLE_NURSE','ROLE_MIDWIFE','ROLE_PHARMACIST',"
        + "'ROLE_PHARMACY_VERIFIER','ROLE_SUPER_ADMIN')")
    @Operation(summary = "Search Prescriptions",
        description = "One page of the hospital's list narrowed to a drug, patient or prescriber name, "
            + "accents ignored; the term is in the body. `status` as on the list. Does not combine with "
            + "patientId, staffId or encounterId.")
    public ResponseEntity<Page<PrescriptionResponseDTO>> search(
        @jakarta.validation.Valid @RequestBody SearchTermRequestDTO body,
        @RequestParam(required = false) UUID patientId,
        @RequestParam(required = false) UUID staffId,
        @RequestParam(required = false) UUID encounterId,
        @RequestParam(required = false) List<PrescriptionStatus> status,
        @ParameterObject Pageable pageable,
        Locale locale) {
        if (patientId != null || staffId != null || encounterId != null) {
            throw new com.example.hms.exception.FieldBusinessException("search", "prescription.list.searchWithFilter");
        }
        return ResponseEntity.ok(prescriptionService.search(body.term(), status, pageable, locale));
    }

    @PutMapping("/{id}")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
    @Operation(summary = "Update Prescription", description = "Updates an existing prescription.")
    public ResponseEntity<PrescriptionResponseDTO> update(
        @PathVariable UUID id,
        @Valid @RequestBody PrescriptionRequestDTO request,
        Locale locale) {
        return ResponseEntity.ok(prescriptionService.updatePrescription(id, request, locale));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('ROLE_SUPER_ADMIN')")
    @Operation(summary = "Hard Delete (Super Admin only)", description = "Physically deletes a prescription.")
    public ResponseEntity<String> delete(
        @PathVariable UUID id,
        Locale locale) {
        prescriptionService.deletePrescription(id, locale);
        String rawMessage = messageSource.getMessage("prescription.deleted", new Object[]{id}, locale);
        String safeMessage = HtmlUtils.htmlEscape(rawMessage, "UTF-8"); // QA D646: accents stay letters, not entities
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(MediaType.TEXT_PLAIN_VALUE + ";charset=UTF-8"))
                .body(safeMessage);
    }

    @GetMapping("/{id}/sms-eligible")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE','PHARMACIST')")
    public ResponseEntity<Boolean> smsEligible(Authentication auth, @PathVariable UUID id) {
        return ResponseEntity.ok(smsDispatchService.mayOffer(auth, id));
    }

    @PostMapping("/{id}/sms-sensitive")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
    public ResponseEntity<Void> markSmsSensitive(@PathVariable UUID id) {
        prescriptionService.markSmsSensitive(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/dispatch-sms")
    @PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE','PHARMACIST')")
    @Operation(summary = "Hand a prescription to a community or partner pharmacy by SMS",
        description = """
            Sends the pharmacy the prescription summary together with a reference token and the \
            reply to send back ("« 1 <REF> » pour accepter, « 2 <REF> » pour refuser"), records a \
            PrescriptionTransmission, creates a PENDING PARTNER PrescriptionRoutingDecision and \
            moves the prescription to SENT_TO_PARTNER — so it leaves the in-house dispense queue \
            and cannot be filled twice. The pharmacy's reply arrives on POST /webhooks/partner-sms \
            and is matched on the reference AND the sending number; the 2 h reminder and 4 h \
            auto-reject sweep then apply.

            The pharmacy must be active, at the prescription's hospital, have a phone number on \
            file and not be of type HOSPITAL_DISPENSARY. The prescription must be SIGNED, \
            TRANSMITTED, PARTNER_REJECTED, PENDING_STOCK, SENT_TO_PARTNER or TRANSMISSION_FAILED: \
            a refusal, a back order or a failed send can be sent to another pharmacy, and doing so \
            supersedes the offer the previous pharmacy held (its reference stops working and it \
            is told).

            If the SMS provider refuses the message the call fails with 400, but the failure is \
            recorded and kept: a FAILED transmission, the new offer cancelled and, unless another \
            pharmacy still holds an open offer, the prescription in TRANSMISSION_FAILED (on the \
            pharmacy work queue, and dispatchable again).""")
    public ResponseEntity<ApiResponseWrapper<PrescriptionSmsDispatchResponseDTO>> dispatchSms(
        Authentication auth,
        @PathVariable UUID id,
        @Valid @RequestBody PrescriptionSmsDispatchRequestDTO request) {
        PrescriptionSmsDispatchResponseDTO result = smsDispatchService.dispatch(auth, id, request);
        return ResponseEntity.ok(ApiResponseWrapper.success(result));
    }
}
