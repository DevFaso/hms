package com.example.hms.controller;

import com.example.hms.enums.ImagingModality;
import com.example.hms.enums.ImagingOrderStatus;
import com.example.hms.payload.dto.imaging.ImagingOrderDuplicateMatchDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderResponseDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderSignatureRequestDTO;
import com.example.hms.payload.dto.imaging.ImagingOrderStatusUpdateRequestDTO;
import com.example.hms.service.ImagingOrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/imaging")
@Validated
@RequiredArgsConstructor
@Tag(name = "Imaging Orders", description = "Order intake and duplicate checking for radiology studies")
public class ImagingOrderController {

	/**
	 * Who runs an exam: the imaging technician, a radiologist or a doctor, in a role of their own.
	 * QA D2915: a gate reads the token, which names a role wherever it is held, so every imaging
	 * service asks again what the caller is at the order's hospital ({@code ImagingRoleScope}).
	 */
	static final String EXAM_ROLES =
		"T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'IMAGING_TECHNICIAN','RADIOLOGIST','DOCTOR')";
	/**
	 * The worklist's readers. Policy rule 3: the imaging technician reads the orders of their
	 * hospital (indication and safety flags are on the order), never a patient's chart list.
	 */
	static final String WORKLIST_ROLES =
		"hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RADIOLOGIST','IMAGING_TECHNICIAN')";

	private final ImagingOrderService imagingOrderService;
	private final com.example.hms.controller.support.RecordsWithheldHeaders recordsWithheld;

	@PostMapping("/orders")
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
	@Operation(summary = "Create a new imaging order")
	@com.example.hms.security.audit.WriteAudited(skip = true, reason = "Service records committed creations once, excluding retries")
	public ResponseEntity<ImagingOrderResponseDTO> createOrder(
		@Valid @RequestBody ImagingOrderRequestDTO request,
		Authentication authentication
	) {
		UUID userId = com.example.hms.security.PrincipalUserIds.of(authentication).orElse(null);
		ImagingOrderResponseDTO responseDTO = imagingOrderService.createOrder(request, userId);
		return ResponseEntity.status(HttpStatus.CREATED).body(responseDTO);
	}

	@PutMapping("/orders/{orderId}")
	@com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.ORDER,
		eventType = com.example.hms.enums.AuditEventType.IMAGING_ORDER_UPDATED)
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
	@Operation(summary = "Update imaging order details")
	public ResponseEntity<ImagingOrderResponseDTO> updateOrder(
		@PathVariable UUID orderId,
		@Valid @RequestBody ImagingOrderRequestDTO request,
		Authentication authentication
	) {
		UUID callerUserId = com.example.hms.security.PrincipalUserIds.of(authentication).orElse(null);
		ImagingOrderResponseDTO responseDTO = imagingOrderService.updateOrder(orderId, request, callerUserId);
		com.example.hms.security.audit.ImagingWriteAudit.wrote(responseDTO);
		return ResponseEntity.ok(responseDTO);
	}

	/**
	 * Policy rule 3 (2026-11-20, provisional): the imaging technician starts, completes or
	 * discontinues the exam here; the service refuses a technician any other status write
	 * ({@code ImagingExamRecord.requireTechnicianStep}).
	 */
	@PutMapping("/orders/{orderId}/status")
	// QA R115: the row is named for the step the order took (scheduled, started, completed, cancelled) by the
	// service, which knows the status it had before (ImagingWriteAudit.wroteStatus).
	@com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.ORDER,
		eventType = com.example.hms.enums.AuditEventType.IMAGING_ORDER_STATUS_UPDATED)
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','RADIOLOGIST','IMAGING_TECHNICIAN')")
	@Operation(summary = "Update imaging order status, scheduling, or cancellation details")
	public ResponseEntity<ImagingOrderResponseDTO> updateStatus(
		@PathVariable UUID orderId,
		@Valid @RequestBody ImagingOrderStatusUpdateRequestDTO request
	) {
		ImagingOrderResponseDTO responseDTO = imagingOrderService.updateOrderStatus(orderId, request);
		return ResponseEntity.ok(responseDTO);
	}

	/**
	 * QA D4140: a request placed by a nurse or a midwife waits for a physician of the hospital. Whoever
	 * placed it withdraws it here, with a reason, while it still waits; the service refuses anybody else
	 * and any order that is not such a request. (A physician declines it through the status endpoint.)
	 */
	@PostMapping("/orders/{orderId}/withdrawal")
	@com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.ORDER,
		eventType = com.example.hms.enums.AuditEventType.IMAGING_ORDER_WITHDRAWN)
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
	@Operation(summary = "Withdraw one's own imaging request that still waits for a physician")
	public ResponseEntity<ImagingOrderResponseDTO> withdrawPendingRequest(
		@PathVariable UUID orderId,
		@Valid @RequestBody com.example.hms.payload.dto.imaging.ImagingOrderWithdrawalRequestDTO request
	) {
		ImagingOrderResponseDTO withdrawn = imagingOrderService.withdrawPendingRequest(orderId, request.getCancellationReason());
		com.example.hms.security.audit.ImagingWriteAudit.wrote(withdrawn);
		return ResponseEntity.ok(withdrawn);
	}

	/**
	 * Provisional rule 1 (2026-11-15): the pre-authorisation number obtained
	 * after an urgent study, at any status the study reached. The status
	 * endpoint's roles: whoever may start a study records its number.
	 */
	@PutMapping("/orders/{orderId}/authorization")
	@com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.ORDER,
		eventType = com.example.hms.enums.AuditEventType.IMAGING_AUTHORIZATION_RECORDED)
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','RADIOLOGIST')")
	@Operation(summary = "Record the pre-authorisation number of an imaging order")
	public ResponseEntity<ImagingOrderResponseDTO> recordAuthorization(
		@PathVariable UUID orderId,
		@Valid @RequestBody com.example.hms.payload.dto.imaging.ImagingOrderAuthorizationRequestDTO request
	) {
		ImagingOrderResponseDTO recorded = imagingOrderService.recordAuthorization(orderId, request);
		com.example.hms.security.audit.ImagingWriteAudit.wrote(recorded);
		return ResponseEntity.ok(recorded);
	}

	/** Policy rule 3 (provisional): whoever runs the exam checks the patient in; recorded once, from the session. */
	@PostMapping("/orders/{orderId}/check-in")
	@com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.ORDER,
		eventType = com.example.hms.enums.AuditEventType.IMAGING_PATIENT_CHECKED_IN)
	@PreAuthorize(EXAM_ROLES)
	@Operation(summary = "Check the patient in for an imaging exam")
	public ResponseEntity<ImagingOrderResponseDTO> checkIn(@PathVariable UUID orderId) {
		ImagingOrderResponseDTO checkedIn = imagingOrderService.checkInPatient(orderId);
		com.example.hms.security.audit.ImagingWriteAudit.wrote(checkedIn);
		return ResponseEntity.ok(checkedIn);
	}

	/** Policy rule 3 (provisional): how the exam went, on the order; it pre-fills the report's own fields. */
	@PutMapping("/orders/{orderId}/exam-record")
	@com.example.hms.security.audit.WriteAudited(skip = true,
		reason = "ImagingOrderServiceImpl.recordExam audits the write with what changed (the dose and the contrast flag before and after)")
	@PreAuthorize(EXAM_ROLES)
	@Operation(summary = "Record how an imaging exam went",
		description = "Technical note, contrast given and radiation dose. Open from the start of the exam "
			+ "until a report is signed. Replaces the record as sent; a record with nothing in it is refused.")
	public ResponseEntity<ImagingOrderResponseDTO> recordExam(
		@PathVariable UUID orderId,
		@Valid @RequestBody com.example.hms.payload.dto.imaging.ImagingExamRecordRequestDTO request
	) {
		return ResponseEntity.ok(imagingOrderService.recordExam(orderId, request));
	}

	@PostMapping("/orders/{orderId}/signature")
	@com.example.hms.security.audit.WriteAudited(entity = com.example.hms.security.audit.ImagingWriteAudit.ORDER,
		eventType = com.example.hms.enums.AuditEventType.IMAGING_ORDER_SIGNED)
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR')")
	@Operation(summary = "Attach ordering provider signature/attestation")
	public ResponseEntity<ImagingOrderResponseDTO> captureSignature(
		@PathVariable UUID orderId,
		@Valid @RequestBody ImagingOrderSignatureRequestDTO request,
		Authentication authentication
	) {
		UUID signerUserId = com.example.hms.security.PrincipalUserIds.of(authentication).orElse(null);
		ImagingOrderResponseDTO responseDTO = imagingOrderService.captureProviderSignature(orderId, request, signerUserId);
		com.example.hms.security.audit.ImagingWriteAudit.wrote(responseDTO);
		return ResponseEntity.ok(responseDTO);
	}

	@GetMapping("/orders/{orderId}")
	@PreAuthorize(WORKLIST_ROLES)
	@Operation(summary = "Retrieve imaging order by ID")
	public ResponseEntity<ImagingOrderResponseDTO> getOrder(@PathVariable UUID orderId) {
		ImagingOrderResponseDTO responseDTO = imagingOrderService.getOrder(orderId);
		return ResponseEntity.ok(responseDTO);
	}

	@GetMapping("/orders/patient/{patientId}")
	@PreAuthorize("hasAnyRole('SUPER_ADMIN','HOSPITAL_ADMIN','DOCTOR','NURSE','MIDWIFE','RADIOLOGIST','PATIENT')")
	@Operation(summary = "List imaging orders for a patient")
	public ResponseEntity<List<ImagingOrderResponseDTO>> getOrdersByPatient(
		@PathVariable UUID patientId,
		@RequestParam(required = false) ImagingOrderStatus status,
		Authentication auth
	) {
		List<ImagingOrderResponseDTO> results = imagingOrderService.getOrdersByPatient(patientId, status);
		// QA D610 (D504): a list narrowed by the patient's opt-out says so.
		return org.springframework.http.ResponseEntity.ok().headers(recordsWithheld.forRead(auth, patientId,
			com.example.hms.security.tenant.ActingScopeResolver.pinnedHospitalIdOrNull())).body(results);
	}

	/**
	 * QA D1841: the radiologist's worklist (dashboard counts and the /imaging page) — the
	 * service scopes it to the caller's active hospital. The same readers as every other
	 * imaging order read ({@code ImagingReadRoleGuardTest}).
	 */
	@GetMapping("/orders")
	@PreAuthorize(WORKLIST_ROLES)
	@Operation(summary = "List all imaging orders")
	public ResponseEntity<List<ImagingOrderResponseDTO>> getAllOrders(
		@RequestParam(required = false) ImagingOrderStatus status
	) {
		List<ImagingOrderResponseDTO> results = imagingOrderService.getAllOrders(status);
		return ResponseEntity.ok(results);
	}

	@GetMapping("/orders/hospital/{hospitalId}")
	@PreAuthorize(WORKLIST_ROLES)
	@Operation(summary = "List imaging orders for a hospital")
	public ResponseEntity<List<ImagingOrderResponseDTO>> getOrdersByHospital(
		@PathVariable UUID hospitalId,
		@RequestParam(required = false) ImagingOrderStatus status
	) {
		List<ImagingOrderResponseDTO> results = imagingOrderService.getOrdersByHospital(hospitalId, status);
		return ResponseEntity.ok(results);
	}

	@GetMapping("/orders/patient/{patientId}/duplicates")
	@PreAuthorize("T(com.example.hms.security.ClinicalActor).holdsOwnRole(authentication, 'DOCTOR','NURSE','MIDWIFE')")
	@Operation(summary = "Preview potential duplicate imaging orders before submission",
		description = "The patient's non-cancelled orders of the same modality (and region) at the caller's hospital "
			+ "only, within lookbackDays (default 30, capped at 90). Without a region on either order, the same "
			+ "exam (catalogueItemId, else studyType) decides. A patient not registered at that hospital "
			+ "answers 404. hospitalId is read only for a super-admin in global view. editedOrderId names the "
			+ "order being edited, whose exam is kept when the edit names none.")
	public ResponseEntity<List<ImagingOrderDuplicateMatchDTO>> getDuplicatePreview(
		@PathVariable UUID patientId,
		@RequestParam ImagingModality modality,
		@RequestParam(required = false) String bodyRegion,
		@RequestParam(required = false, defaultValue = "30") Integer lookbackDays,
		@RequestParam(required = false) UUID hospitalId,
		@RequestParam(required = false) String studyType,
		@RequestParam(required = false) UUID catalogueItemId,
		@RequestParam(required = false) UUID editedOrderId
	) {
		// Rex #1776: an edit keeps an exam withdrawn since; the preview compares with it, as the edit will.
		UUID exam = catalogueItemId != null ? catalogueItemId
			: imagingOrderService.examKeptByEdit(editedOrderId, studyType);
		// QA D1920: scoped to the caller's hospital, the window capped server-side.
		// QA R116 RT1-L1: with no region, the exam ordered (catalogue item, else name) tells the studies apart.
		List<ImagingOrderDuplicateMatchDTO> duplicates = imagingOrderService.previewDuplicatesOfExam(patientId, hospitalId,
			modality, bodyRegion, studyType, exam, lookbackDays);
		return ResponseEntity.ok(duplicates);
	}
}
