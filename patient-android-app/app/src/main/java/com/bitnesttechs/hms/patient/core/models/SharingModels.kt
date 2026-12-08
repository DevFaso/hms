package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * What the backend sends on `/me/patient/disclosures` (DisclosureAccountingDTO):
 * per-category counts across the whole window, not just the returned page,
 * plus one page of events, newest first. The web's "Who accessed my record".
 */
@JsonClass(generateAdapter = true)
data class DisclosureAccountingDto(
    @Json(name = "from") val from: String? = null,
    @Json(name = "to") val to: String? = null,
    /** Keyed by DisclosureCategory name; kept as text so a new category never breaks parsing. */
    @Json(name = "countsByCategory") val countsByCategory: Map<String, Long> = emptyMap(),
    @Json(name = "totalEvents") val totalEvents: Long = 0,
    /** Events that left the treating team: another hospital, an insurer, or out as a file. */
    @Json(name = "externalDisclosures") val externalDisclosures: Long = 0,
    @Json(name = "entries") val entries: List<DisclosureEntryDto> = emptyList(),
    @Json(name = "totalPages") val totalPages: Int = 0,
    @Json(name = "page") val page: Int = 0
)

/** One access or disclosure event (AccessLogEntryDTO). */
@JsonClass(generateAdapter = true)
data class DisclosureEntryDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "actor") val actor: String? = null,
    /** May arrive as `ROLE_DOCTOR` or `Doctor`; the screen strips the prefix like the web's bareRole. */
    @Json(name = "actorRole") val actorRole: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    @Json(name = "eventType") val eventType: String? = null,
    @Json(name = "entityType") val entityType: String? = null,
    @Json(name = "resourceId") val resourceId: String? = null,
    @Json(name = "description") val description: String? = null,
    @Json(name = "status") val status: String? = null,
    @Json(name = "timestamp") val timestamp: String? = null,
    /**
     * EMERGENCY_ACCESS, TREATMENT_ACCESS, SHARED_WITH_PROVIDER, INSURANCE, COPY_RELEASED, IDENTITY_CHANGE,
     * RELEASED_TO_FAMILY, FAMILY_ACCESS, or null.
     */
    @Json(name = "category") val category: String? = null,
    @Json(name = "externalDisclosure") val externalDisclosure: Boolean = false,
    /** On a result released to the family, who received it; absent on other rows. */
    @Json(name = "recipientName") val recipientName: String? = null,
    /** How the recipient is related to the patient (PARENT, LEGAL_GUARDIAN). */
    @Json(name = "recipientRelationship") val recipientRelationship: String? = null,
    /** The category of the released result (HIV), never its value. */
    @Json(name = "resultCategory") val resultCategory: String? = null,
    /** On a family-access read, the part of the record opened (MEDICATIONS, RECORDS, …). */
    @Json(name = "accessedSection") val accessedSection: String? = null,
    /** On a family-access read, the state today of the grant it was made under: ACTIVE, EXPIRED or REVOKED. */
    @Json(name = "grantStatus") val grantStatus: String? = null,
    @Json(name = "grantGivenAt") val grantGivenAt: String? = null,
    /** When the grant was withdrawn or ended; null while it is active. */
    @Json(name = "grantEndedAt") val grantEndedAt: String? = null,
    @Json(name = "grantVerifiedParentOrGuardian") val grantVerifiedParentOrGuardian: Boolean? = null,
    @Json(name = "grantGivenAtDesk") val grantGivenAtDesk: Boolean? = null
)

/** The patient's cross-hospital record-sharing opt-out (RecordSharingOptOutDTO, bare on the wire). */
@JsonClass(generateAdapter = true)
data class RecordSharingOptOutDto(
    @Json(name = "patientId") val patientId: String? = null,
    @Json(name = "inForce") val inForce: Boolean = false,
    @Json(name = "optedOutAt") val optedOutAt: String? = null,
    @Json(name = "reason") val reason: String? = null,
    @Json(name = "revokedAt") val revokedAt: String? = null
)

/** Body of the opt-out; the reason is optional and at most 1000 characters (server `@Size`). A null reason is omitted, so the body is `{}` as on the web. */
@JsonClass(generateAdapter = true)
data class OptOutRequest(
    @Json(name = "reason") val reason: String? = null
)

@JsonClass(generateAdapter = true)
data class SharingProfile(val id: String?, val patientId: String?, val portalRights: SharingRights?)

@JsonClass(generateAdapter = true)
data class SharingRights(
    val closeSharing: Boolean,
    val reopenSharing: Boolean,
    /** UNDER_13, AGE_13_14, AGE_15_17 or ADULT, as the server decides it; null from an older server. */
    val band: String? = null
) {
    fun canChange(optedOut: Boolean) = if (optedOut) reopenSharing else closeSharing
}
