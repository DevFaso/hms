package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * One visit, as `GET /me/patient/encounters` sends it (EncounterResponseDTO,
 * the patient's copy). Only what the web patient page "Visit history" reads
 * (r95-m item 4): the model used to decode `doctorName` and `department`,
 * two names the API has never sent, so the practitioner and the department
 * were blank on every row, and it carried the visit's free-text `notes`,
 * which the web page does not show.
 */
@JsonClass(generateAdapter = true)
data class EncounterDto(
    val notePendingSignature: Boolean = false,
    val note: EncounterPatientNote? = null,
    @Json(name = "id") val id: String = "",
    @Json(name = "encounterDate") val encounterDate: String = "",
    @Json(name = "encounterType") val encounterType: String = "",
    @Json(name = "status") val status: String = "",
    @Json(name = "chiefComplaint") val chiefComplaint: String? = null,
    @Json(name = "staffName") val staffName: String? = null,
    @Json(name = "staffFullName") val staffFullName: String? = null,
    @Json(name = "departmentName") val departmentName: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    val appointmentReason: String? = null
) {
    /** The web's `staffName ?? staffFullName`; null when the visit has no practitioner yet. */
    val providerName: String? get() = listOf(staffName, staffFullName).firstOrNull { !it.isNullOrBlank() }
    val department: String? get() = departmentName?.takeIf { it.isNotBlank() }
    val hospital: String? get() = hospitalName?.takeIf { it.isNotBlank() }
    val signedAssessment: String? get() = note?.takeIf { it.isSigned }?.assessment?.takeIf { it.isNotBlank() }
    val displayComplaint: String? get() = listOf(note?.takeIf { it.isSigned }?.chiefComplaint, chiefComplaint,
        appointmentReason).firstOrNull { !it.isNullOrBlank() }
}

@JsonClass(generateAdapter = true)
data class EncounterPatientNote(val signedAt: String?, val assessment: String?, val chiefComplaint: String?) {
    val isSigned: Boolean get() = !signedAt.isNullOrBlank()
}

@JsonClass(generateAdapter = true)
data class DischargeSummaryDto(
    val pendingSignature: Boolean = false,
    @Json(name = "id") val id: String = "",
    @Json(name = "patientId") val patientId: String? = null,
    @Json(name = "patientName") val patientName: String? = null,
    @Json(name = "patientMrn") val patientMrn: String? = null,
    @Json(name = "encounterId") val encounterId: String? = null,
    @Json(name = "encounterType") val encounterType: String? = null,
    @Json(name = "hospitalId") val hospitalId: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    @Json(name = "dischargingProviderId") val dischargingProviderId: String? = null,
    @Json(name = "dischargingProviderName") val dischargingProviderName: String? = null,
    @Json(name = "assignmentId") val assignmentId: String? = null,
    @Json(name = "dischargeDate") val dischargeDate: String? = null,
    @Json(name = "dischargeTime") val dischargeTime: String? = null,
    @Json(name = "disposition") val disposition: String? = null,
    @Json(name = "dischargeDiagnosis") val dischargeDiagnosis: String? = null,
    @Json(name = "hospitalCourse") val hospitalCourse: String? = null,
    @Json(name = "dischargeCondition") val dischargeCondition: String? = null,
    @Json(name = "activityRestrictions") val activityRestrictions: String? = null,
    @Json(name = "dietInstructions") val dietInstructions: String? = null,
    @Json(name = "woundCareInstructions") val woundCareInstructions: String? = null,
    @Json(name = "followUpInstructions") val followUpInstructions: String? = null,
    @Json(name = "warningSigns") val warningSigns: String? = null,
    @Json(name = "patientEducationProvided") val patientEducationProvided: String? = null,
    @Json(name = "medicationReconciliation") val medicationReconciliation: List<MedicationReconciliationDto>? = null,
    @Json(name = "followUpAppointments") val followUpAppointments: List<FollowUpAppointmentDto>? = null,
    @Json(name = "isFinalized") val isFinalized: Boolean? = null,
    @Json(name = "additionalNotes") val additionalNotes: String? = null,
    @Json(name = "createdAt") val createdAt: String? = null,
    @Json(name = "updatedAt") val updatedAt: String? = null
)

@JsonClass(generateAdapter = true)
data class MedicationReconciliationDto(
    @Json(name = "medicationName") val medicationName: String? = null,
    @Json(name = "dosage") val dosage: String? = null,
    @Json(name = "route") val route: String? = null,
    @Json(name = "frequency") val frequency: String? = null,
    @Json(name = "reconciliationAction") val reconciliationAction: String? = null,
    @Json(name = "continueAtDischarge") val continueAtDischarge: Boolean? = null,
    @Json(name = "patientInstructions") val patientInstructions: String? = null
)

@JsonClass(generateAdapter = true)
data class FollowUpAppointmentDto(
    @Json(name = "department") val department: String? = null,
    @Json(name = "providerName") val providerName: String? = null,
    @Json(name = "scheduledDate") val scheduledDate: String? = null,
    @Json(name = "appointmentDate") val appointmentDate: String? = null,
    @Json(name = "reason") val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class CareTeamDto(
    @Json(name = "primaryCare") val primaryPhysician: CareTeamMemberDto? = null,
    @Json(name = "primaryCareHistory") val members: List<CareTeamMemberDto>? = null
)

@JsonClass(generateAdapter = true)
data class CareTeamMemberDto(
    /** `CareTeamDTO.PrimaryCareEntry.id`: the primary-care LINK id, not a user. */
    @Json(name = "id") val id: String = "",
    /** The clinician's HMS user id: the chat recipient. Null for an unlinked entry. */
    @Json(name = "doctorUserId") val doctorUserId: String? = null,
    @Json(name = "name") val name: String = "",
    @Json(name = "doctorDisplay") val doctorDisplay: String? = null,
    @Json(name = "role") val role: String? = null,
    @Json(name = "specialty") val specialty: String? = null,
    @Json(name = "phone") val phone: String? = null,
    @Json(name = "email") val email: String? = null,
    @Json(name = "department") val department: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    @Json(name = "startDate") val startDate: String? = null,
    @Json(name = "endDate") val endDate: String? = null,
    @Json(name = "current") val current: Boolean? = null
)

@JsonClass(generateAdapter = true)
data class DocumentDto(
    @Json(name = "id") val id: String = "",
    // What PatientDocumentResponseDTO actually serialises.
    @Json(name = "displayName") val displayName: String? = null,
    @Json(name = "mimeType") val mimeType: String? = null,
    @Json(name = "documentType") val documentType: String? = null,
    @Json(name = "fileSizeBytes") val fileSizeBytes: Long? = null,
    @Json(name = "collectionDate") val collectionDate: String? = null,
    @Json(name = "notes") val notes: String? = null,
    @Json(name = "uploadedByDisplayName") val uploadedByDisplayName: String? = null,
    @Json(name = "createdAt") val createdAt: String? = null,
    @Json(name = "fileUrl") val fileUrl: String? = null,
    // Scaffold-era names, kept optional so an older payload still decodes.
    @Json(name = "name") val legacyName: String? = null,
    @Json(name = "fileType") val fileType: String? = null,
    @Json(name = "uploadedAt") val legacyUploadedAt: String? = null,
    @Json(name = "fileSize") val legacyFileSize: Long? = null,
    @Json(name = "description") val description: String? = null
) {
    val name: String get() = displayName ?: legacyName ?: ""
    /** ISO date-time of the upload; the screen shows its first 10 chars. */
    val uploadedAt: String get() = createdAt ?: legacyUploadedAt ?: ""
    val sizeBytes: Long? get() = fileSizeBytes ?: legacyFileSize
    /** Kind for the row icon: the server's mimeType wins, then the extension. */
    val kind: String? get() = when {
        mimeType?.startsWith("image/") == true -> "IMAGE"
        mimeType == "application/pdf" -> "PDF"
        fileType != null -> fileType
        else -> name.substringAfterLast('.', "").takeIf { it.isNotEmpty() }
    }
}

@JsonClass(generateAdapter = true)
data class NotificationDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "message") val message: String = "",
    @Json(name = "type") val type: String? = null,
    @Json(name = "read") val isRead: Boolean = false,
    @Json(name = "createdAt") val createdAt: String = ""
) {
    /**
     * The heading of the notification: the name of its type in the app
     * language, in the web portal's words (PORTAL.ENUM.NOTIFICATION_TYPE).
     * The backend sends no title; the type used to be printed as its English
     * constant ("Medication refill") above a French body. A type this build
     * has no word for reads "Notification", never a code.
     */
    @get:androidx.annotation.StringRes
    val titleRes: Int
        get() = when (type?.trim()?.uppercase()) {
            "ADMIN_MESSAGE" -> com.bitnesttechs.hms.patient.R.string.notification_type_admin_message
            "ANNOUNCEMENT" -> com.bitnesttechs.hms.patient.R.string.notification_type_announcement
            "APPOINTMENT_REMINDER" -> com.bitnesttechs.hms.patient.R.string.notification_type_appointment_reminder
            "BREAK_GLASS_OPT_OUT_OVERRIDE" -> com.bitnesttechs.hms.patient.R.string.notification_type_break_glass_opt_out_override
            "CHAT_MESSAGE" -> com.bitnesttechs.hms.patient.R.string.notification_type_chat_message
            "CONSULTATION_UPDATE" -> com.bitnesttechs.hms.patient.R.string.notification_type_consultation_update
            "DISCHARGE_SUMMARY" -> com.bitnesttechs.hms.patient.R.string.notification_type_discharge_summary
            "LAB_RESULT" -> com.bitnesttechs.hms.patient.R.string.notification_type_lab_result
            "MEDICATION_REFILL" -> com.bitnesttechs.hms.patient.R.string.notification_type_medication_refill
            "PHARMACY_EVENT" -> com.bitnesttechs.hms.patient.R.string.notification_type_pharmacy_event
            "PRENATAL_REMINDER" -> com.bitnesttechs.hms.patient.R.string.notification_type_prenatal_reminder
            else -> com.bitnesttechs.hms.patient.R.string.notification_type_other
        }
}

@JsonClass(generateAdapter = true)
data class ChatConversationDto(
    @Json(name = "conversationUserId") val conversationUserId: String = "",
    @Json(name = "conversationUserName") val conversationUserName: String = "",
    @Json(name = "lastMessageContent") val lastMessageContent: String? = null,
    @Json(name = "lastMessageTimestamp") val lastMessageTimestamp: String? = null,
    @Json(name = "hospitalId") val hospitalId: String? = null,
    @Json(name = "lastMessageRead") val lastMessageRead: Boolean = true,
    @Json(name = "unreadCount") val unreadCount: Int = 0
)

@JsonClass(generateAdapter = true)
data class ChatMessageDto(
    @Json(name = "id") val id: String = "",
    /** ISO local date-time, no offset; null on a message with no send time. */
    @Json(name = "timestamp") val timestamp: String? = null,
    @Json(name = "senderId") val senderId: String = "",
    @Json(name = "senderName") val senderName: String? = null,
    @Json(name = "senderRole") val senderRole: String? = null,
    @Json(name = "recipientId") val recipientId: String = "",
    @Json(name = "recipientName") val recipientName: String? = null,
    /** Null (or blank) on an attachment-only message, which the backend allows. */
    @Json(name = "content") val content: String? = null,
    @Json(name = "read") val read: Boolean = false,
    /**
     * `ChatMessageResponseDTO.attachments`. Nullable on the wire so an
     * explicit `null` cannot fail the whole history decode; read through
     * [attachmentList].
     */
    @Json(name = "attachments") val attachments: List<ChatAttachmentDto>? = null
) {
    val attachmentList: List<ChatAttachmentDto> get() = attachments.orEmpty()

    /** The text to draw, or null for a message that is only attachments. */
    val text: String? get() = content?.takeIf { it.isNotBlank() }
}

/**
 * `ChatAttachmentDTO` as the history returns it. The bytes have no public
 * URL: they are streamed to the message's sender or recipient only, by
 * `GET /chat/attachments/{id}/download`.
 */
@JsonClass(generateAdapter = true)
data class ChatAttachmentDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "displayName") val displayName: String? = null,
    @Json(name = "contentType") val contentType: String? = null,
    @Json(name = "sizeBytes") val sizeBytes: Long = 0,
    @Json(name = "kind") val kind: String? = null,
    /** Audio length in seconds (1..90); null for a photo. */
    @Json(name = "durationSeconds") val durationSeconds: Int? = null
) {
    val kindEnum: ChatAttachmentKind get() = ChatAttachmentKind.fromWire(kind)
}

/** `ChatAttachmentKind` (PHOTO, AUDIO); anything newer is [OTHER] and offered as a file. */
enum class ChatAttachmentKind {
    PHOTO,
    AUDIO,
    OTHER;

    companion object {
        fun fromWire(raw: String?): ChatAttachmentKind =
            entries.firstOrNull { it != OTHER && it.name.equals(raw?.trim(), ignoreCase = true) } ?: OTHER
    }
}

@JsonClass(generateAdapter = true)
data class UploadedChatAttachment(
    val storageKey: String,
    val kind: String,
    val durationSeconds: Int? = null
)

@JsonClass(generateAdapter = true)
data class SendChatMessageRequest(
    @Json(name = "recipientId") val recipientId: String,
    @Json(name = "content") val content: String,
    val attachments: List<UploadedChatAttachment>? = null
)

/**
 * `GeneralReferralResponseDTO`, as `GET /me/patient/referrals` returns it. The
 * previous model read `referralDate`, `referredTo`, `specialistName`,
 * `specialty`, `reason` and `notes` — names the API never sent — so every
 * referral showed only its raw type and status.
 */
@JsonClass(generateAdapter = true)
data class ReferralDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "referralType") val referralType: String? = null,
    @Json(name = "status") val status: String = "",
    @Json(name = "urgency") val urgency: String? = null,
    @Json(name = "targetSpecialty") val targetSpecialty: String? = null,
    @Json(name = "referringProviderName") val referringProviderName: String? = null,
    @Json(name = "receivingProviderName") val receivingProviderName: String? = null,
    @Json(name = "targetFacilityName") val targetFacilityName: String? = null,
    @Json(name = "receivingHospitalName") val receivingHospitalName: String? = null,
    @Json(name = "targetDepartmentName") val targetDepartmentName: String? = null,
    @Json(name = "referralReason") val referralReason: String? = null,
    @Json(name = "submittedAt") val submittedAt: String? = null,
    @Json(name = "scheduledAppointmentAt") val scheduledAppointmentAt: String? = null,
    @Json(name = "appointmentLocation") val appointmentLocation: String? = null
) {
    val statusEnum: ReferralStatus get() = ReferralStatus.fromWire(status)
    val typeEnum: ReferralType? get() = referralType?.let { ReferralType.fromWire(it) }
    val urgencyEnum: ReferralUrgency? get() = urgency?.let { ReferralUrgency.fromWire(it) }
    val specialtyEnum: ReferralSpecialty? get() = targetSpecialty?.let { ReferralSpecialty.fromWire(it) }

    /** Where the patient is referred: the named facility, else the receiving hospital, else the department. */
    val destination: String?
        get() = listOf(targetFacilityName, receivingHospitalName, targetDepartmentName)
            .firstOrNull { !it.isNullOrBlank() }
}

/**
 * `TreatmentPlanResponseDTO`, as `GET /me/patient/treatment-plans` returns
 * it. The previous model read `title`, `description`, `startDate`,
 * `endDate`, `goals` and `createdBy`, none of which the API sends, so every
 * plan was a bare "Treatment plan" and a raw status.
 */
@JsonClass(generateAdapter = true)
data class TreatmentPlanDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "status") val status: String = "",
    @Json(name = "problemStatement") val problemStatement: String? = null,
    @Json(name = "therapeuticGoals") val therapeuticGoals: List<String>? = null,
    @Json(name = "timelineSummary") val timelineSummary: String? = null,
    @Json(name = "followUpSummary") val followUpSummary: String? = null,
    @Json(name = "timelineStartDate") val timelineStartDate: String? = null,
    @Json(name = "timelineReviewDate") val timelineReviewDate: String? = null,
    @Json(name = "authorStaffName") val authorStaffName: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null
) {
    val statusEnum: TreatmentPlanStatus get() = TreatmentPlanStatus.fromWire(status)
}

@JsonClass(generateAdapter = true)
data class ImmunizationDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "vaccineName") val vaccineName: String = "",
    @Json(name = "administeredDate") val administeredDate: String = "",
    @Json(name = "administeredBy") val administeredBy: String? = null,
    @Json(name = "manufacturer") val manufacturer: String? = null,
    @Json(name = "lotNumber") val lotNumber: String? = null,
    @Json(name = "nextDoseDate") val nextDoseDate: String? = null,
    @Json(name = "nextDueDate") val nextDueDate: String? = null,
    @Json(name = "notes") val notes: String? = null
)

@JsonClass(generateAdapter = true)
data class VisitDocumentDto(
    val socialHistory: VisitSocialHistory?,
    val orderedTests: List<VisitOrder>?,
    val currentMedications: List<VisitMedication>?,
    val vitalSigns: VisitVitals?,
    val patientBloodType: String?,
    val patientBloodGroup: VisitBloodGroup?,
    val patientName: String?,
    val patientDateOfBirth: String?,
    val patientMrn: String?,
    val visitDate: String?,
    val providerName: String?,
    val departmentName: String?,
    val hospitalName: String?,
    val signedAt: String?,
    val signedByName: String?,
    val followUpAppointmentDate: String?,
    val followUpAppointmentTime: String?,
    val followUpClinicianName: String?,
    val followUpDepartmentName: String?,
    val hospitalPhone: String?,
    val departmentPhone: String?,
    val allergies: List<VisitAllergy>?,
    val medicalHistory: List<VisitMedical>?,
    val surgicalHistory: List<VisitSurgical>?,
    val familyHistory: List<VisitFamily>?,
    val noteAddenda: List<VisitAddendum>?,
    val encounterId: String,
    val pendingSignature: Boolean?,
    val dischargeDiagnoses: List<String>?,
    val chiefComplaint: String?,
    val clinicalAssessment: String?,
    val clinicalPlan: String?,
    val prescriptionSummary: String?,
    val referralSummary: String?,
    val followUpInstructions: String?,
    val patientEducationMaterials: String?,
) {
    fun medicationGroups(): List<List<VisitMedication>> {
        val groups = mutableListOf<MutableList<VisitMedication>>()
        val byDrug = mutableMapOf<String, MutableList<VisitMedication>>()
        for (line in currentMedications.orEmpty()) {
            val key = line.drugKey
            if (key.isNullOrBlank()) groups.add(mutableListOf(line))
            else byDrug.getOrPut(key) { mutableListOf<VisitMedication>().also(groups::add) }.add(line)
        }
        return groups
    }

    val confirmedGroup get() = patientBloodGroup?.confirmed?.takeIf(String::isNotBlank)
    val declaredGroup get() = patientBloodGroup?.declared?.takeIf(String::isNotBlank) ?: patientBloodType?.takeIf(String::isNotBlank)
    val conflictingGroup get() = declaredGroup?.takeIf {
        patientBloodGroup?.discrepancy == true
    }
}

@JsonClass(generateAdapter = true)
data class VisitBloodGroup(
    val declared: String?,
    val confirmed: String?,
    val confirmedAt: String?,
    val confirmedHospitalName: String?,
    val discrepancy: Boolean?,
)

@JsonClass(generateAdapter = true)
data class VisitAllergy(
    val allergen: String?,
    val reaction: String?,
    val severity: String?,
)

@JsonClass(generateAdapter = true)
data class VisitMedical(
    val condition: String?,
    val status: String?,
)

@JsonClass(generateAdapter = true)
data class VisitSurgical(
    val procedure: String?,
    val date: String?,
)

@JsonClass(generateAdapter = true)
data class VisitFamily(
    val relationship: String?,
    val condition: String?,
)

@JsonClass(generateAdapter = true)
data class VisitAddendum(
    val content: String?,
    val authorName: String?,
    val authorCredentials: String?,
    val signedAt: String?,
)

@JsonClass(generateAdapter = true)
data class VisitVitals(
    val recordedAt: String?,
    val systolicBpMmHg: Int?,
    val diastolicBpMmHg: Int?,
    val heartRateBpm: Int?,
    val respiratoryRateBpm: Int?,
    val temperatureCelsius: Double?,
    val spo2Percent: Int?,
    val bloodGlucoseMgDl: Int?,
    val weightKg: Double?,
    val heightCm: Double?,
    val bmi: Double?,
    val painScore: Int?,
    val flagged: Boolean?,
    val valueFlags: Map<String, String>?,
)

@JsonClass(generateAdapter = true)
data class VisitMedication(
    val name: String?,
    val dosage: String?,
    val frequency: String?,
    val startDate: String?,
    val prescriberName: String?,
    val drugKey: String?,
)

@JsonClass(generateAdapter = true)
data class VisitOrder(
    val kind: String?,
    val name: String?,
    val status: String?,
    val impression: String?,
    val results: List<VisitLabValue>?,
)

@JsonClass(generateAdapter = true)
data class VisitLabValue(
    val value: String?,
    val unit: String?,
    val referenceRange: String?,
    val abnormalFlag: String?,
    val corrected: Boolean?,
)

@JsonClass(generateAdapter = true)
data class VisitSocialHistory(val tobaccoUse: Boolean?, val alcoholUse: Boolean?, val occupation: String?)
