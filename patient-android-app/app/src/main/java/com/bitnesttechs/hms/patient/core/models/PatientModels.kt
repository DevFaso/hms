package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

// ── Auth Models ───────────────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class LoginRequest(
    @Json(name = "username") val username: String,
    @Json(name = "password") val password: String
)

/** `MfaController.MfaLoginVerifyRequest`: the challenge token and a TOTP or backup code (6-8 chars). */
@JsonClass(generateAdapter = true)
data class MfaVerifyRequest(
    @Json(name = "mfaToken") val mfaToken: String,
    @Json(name = "code") val code: String
)

/** `PasswordResetRequestDTO`. */
@JsonClass(generateAdapter = true)
data class PasswordResetRequest(@Json(name = "identifier") val identifier: String)

/** `PasswordResetConfirmDTO`: the raw token from the e-mailed link. */
@JsonClass(generateAdapter = true)
data class PasswordResetConfirm(
    @Json(name = "token") val token: String,
    @Json(name = "newPassword") val newPassword: String
)

/** `AuthController.ChangePasswordRequest`. */
@JsonClass(generateAdapter = true)
data class ChangePasswordRequest(
    @Json(name = "currentPassword") val currentPassword: String,
    @Json(name = "newPassword") val newPassword: String
)

/** Body of PUT /me/push-devices/{installationId}. */
@JsonClass(generateAdapter = true)
data class PushDeviceRequest(
    /** The FCM registration token. */
    @Json(name = "token") val token: String,
    @Json(name = "platform") val platform: String,
    /** en, fr or es: the backend composes the notification text in it. */
    @Json(name = "locale") val locale: String,
    @Json(name = "appVersion") val appVersion: String
)

/** Body of POST /auth/logout; a null token is omitted (Moshi skips nulls). */
@JsonClass(generateAdapter = true)
data class LogoutRequest(
    @Json(name = "refreshToken") val refreshToken: String? = null
)

@JsonClass(generateAdapter = true)
data class RefreshTokenRequest(
    @Json(name = "refreshToken") val refreshToken: String
)

/**
 * Login response is FLAT — user fields are at the top level, not nested under "user".
 */
@JsonClass(generateAdapter = true)
data class LoginResponse(
    /** Absent on an MFA challenge ([mfaRequired]); the tokens come from /auth/mfa/verify then. */
    @Json(name = "accessToken") val accessToken: String? = null,
    @Json(name = "refreshToken") val refreshToken: String? = null,
    @Json(name = "id") val id: String? = null,
    @Json(name = "username") val username: String? = null,
    @Json(name = "email") val email: String? = null,
    @Json(name = "firstName") val firstName: String? = null,
    @Json(name = "lastName") val lastName: String? = null,
    @Json(name = "roles") val roles: List<String>? = null,
    @Json(name = "patientId") val patientId: String? = null,
    @Json(name = "profileType") val profileType: String? = null,
    @Json(name = "primaryHospitalId") val primaryHospitalId: String? = null,
    @Json(name = "primaryHospitalName") val primaryHospitalName: String? = null,
    /** A second factor is required: submit [mfaToken] with a code to /auth/mfa/verify. */
    @Json(name = "forceUsernameChange") val forceUsernameChange: Boolean = false,
    @Json(name = "forcePasswordChange") val forcePasswordChange: Boolean = false,
    @Json(name = "mfaRequired") val mfaRequired: Boolean = false,
    /** False when the account must first enrol a second factor (done on the web portal). */
    @Json(name = "mfaEnrolled") val mfaEnrolled: Boolean = false,
    @Json(name = "mfaToken") val mfaToken: String? = null
) {
    /** Build a UserDto from the flat fields for backward compat. */
    val user: UserDto get() = UserDto(
        id = id ?: "",
        username = username ?: "",
        email = email ?: "",
        firstName = firstName ?: "",
        lastName = lastName ?: "",
        roles = roles ?: emptyList()
    )
}

/**
 * `GET /auth/session/bootstrap` (bare, not wrapped). It resolves the HMS
 * `users.id` for WHATEVER token signed the request — the password JWT or a
 * Keycloak access token, whose `sub` is the Keycloak id and not the HMS one.
 * Chat (`/chat/conversations/{userId}`, `/chat/history/{u1}/{u2}`) and the
 * device-only history notes are keyed by [userId], so both sign-in paths
 * persist it from here.
 */
@JsonClass(generateAdapter = true)
data class SessionBootstrapDto(
    @Json(name = "userId") val userId: String? = null,
    @Json(name = "patientId") val patientId: String? = null,
    @Json(name = "username") val username: String? = null,
    @Json(name = "email") val email: String? = null,
    @Json(name = "firstName") val firstName: String? = null,
    @Json(name = "lastName") val lastName: String? = null,
    @Json(name = "roles") val roles: List<String>? = null
)

// ── User / Patient ────────────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class UserDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "username") val username: String = "",
    @Json(name = "email") val email: String = "",
    @Json(name = "firstName") val firstName: String = "",
    @Json(name = "lastName") val lastName: String = "",
    @Json(name = "roles") val roles: List<String> = emptyList()
) {
    val fullName: String get() = "$firstName $lastName".trim()
}

@JsonClass(generateAdapter = true)
data class PatientProfileDto(
    @Json(name = "portalRights") val portalRights: FamilyAccessRights? = null,
    val hospitalRecords: List<RecordHospital>? = null,
    val bloodGroup: ProfileBloodGroup? = null,
    @Json(name = "id") val id: String = "",
    @Json(name = "firstName") val firstName: String = "",
    @Json(name = "lastName") val lastName: String = "",
    @Json(name = "middleName") val middleName: String? = null,
    @Json(name = "dateOfBirth") val dateOfBirth: String? = null,
    @Json(name = "gender") val gender: String? = null,
    @Json(name = "phoneNumberPrimary") val phoneNumberPrimary: String? = null,
    @Json(name = "phoneNumberSecondary") val phoneNumberSecondary: String? = null,
    @Json(name = "email") val email: String? = null,
    @Json(name = "addressLine1") val addressLine1: String? = null,
    @Json(name = "addressLine2") val addressLine2: String? = null,
    @Json(name = "city") val city: String? = null,
    @Json(name = "state") val state: String? = null,
    @Json(name = "zipCode") val zipCode: String? = null,
    @Json(name = "country") val country: String? = null,
    @Json(name = "bloodType") val bloodType: String? = null,
    @Json(name = "allergies") val allergies: String? = null,
    @Json(name = "emergencyContactName") val emergencyContactName: String? = null,
    @Json(name = "emergencyContactPhone") val emergencyContactPhone: String? = null,
    @Json(name = "emergencyContactRelationship") val emergencyContactRelationship: String? = null,
    @Json(name = "ethnicity") val ethnicity: String? = null,
    @Json(name = "preferredPharmacy") val preferredPharmacy: String? = null,
    @Json(name = "mrn") val mrn: String? = null,
    @Json(name = "medicalRecordNumber") val medicalRecordNumber: String? = null,
    @Json(name = "username") val username: String? = null,
    @Json(name = "profileImageUrl") val profileImageUrl: String? = null,
    @Json(name = "hospitalId") val hospitalId: String? = null,
    @Json(name = "hospitalName") val hospitalName: String? = null,
    @Json(name = "primaryHospitalId") val primaryHospitalId: String? = null,
    @Json(name = "primaryHospitalName") val primaryHospitalName: String? = null
) {
    val fullName: String get() = "$firstName $lastName".trim()
    val declaredGroup get() = bloodGroup?.declared?.takeIf(String::isNotBlank) ?: bloodType?.takeIf(String::isNotBlank)
    val confirmedGroup get() = bloodGroup?.confirmed?.takeIf(String::isNotBlank)
    val conflictingGroup get() = declaredGroup?.takeIf {
        bloodGroup?.discrepancy == true
    }
    val numberedRecords get() = hospitalRecords.orEmpty().filter { !it.mrn.isNullOrBlank() }
    val phone: String? get() = phoneNumberPrimary
    val address: String? get() {
        val parts = listOfNotNull(addressLine1, addressLine2, city, state, zipCode, country)
            .filter { it.isNotBlank() }
        return if (parts.isEmpty()) null else parts.joinToString(", ")
    }
    val allergiesList: List<String>
        get() = allergies?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
}

/**
 * Fields the patient can update via PUT /me/patient/profile.
 */
@JsonClass(generateAdapter = true)
data class PatientProfileUpdateDto(
    @Json(name = "phoneNumberPrimary") val phoneNumberPrimary: String? = null,
    @Json(name = "phoneNumberSecondary") val phoneNumberSecondary: String? = null,
    @Json(name = "email") val email: String? = null,
    @Json(name = "addressLine1") val addressLine1: String? = null,
    @Json(name = "addressLine2") val addressLine2: String? = null,
    @Json(name = "city") val city: String? = null,
    @Json(name = "state") val state: String? = null,
    @Json(name = "zipCode") val zipCode: String? = null,
    @Json(name = "country") val country: String? = null,
    @Json(name = "emergencyContactName") val emergencyContactName: String? = null,
    @Json(name = "emergencyContactPhone") val emergencyContactPhone: String? = null,
    @Json(name = "emergencyContactRelationship") val emergencyContactRelationship: String? = null,
    @Json(name = "ethnicity") val ethnicity: String? = null,
    @Json(name = "preferredPharmacy") val preferredPharmacy: String? = null
)

/**
 * Health summary response from GET /me/patient/health-summary.
 * Top-level keys: profile, recentLabResults, currentMedications, recentVitals,
 * immunizations, activeDiagnoses, allergies, chronicConditions
 */
@JsonClass(generateAdapter = true)
data class HealthSummaryDto(
    @Json(name = "medicationTotal") val medicationCount: Long? = null,
    @Json(name = "labResultTotal") val labResultCount: Long? = null,
    @Json(name = "profile") val profile: PatientProfileDto? = null,
    @Json(name = "recentLabResults") val recentLabResults: List<LabResultDto>? = null,
    @Json(name = "currentMedications") val currentMedications: List<CurrentMedicationDto>? = null,
    @Json(name = "recentVitals") val recentVitals: List<VitalSignDto>? = null,
    @Json(name = "immunizations") val immunizations: List<ImmunizationDto>? = null,
    @Json(name = "activeDiagnoses") val activeDiagnoses: List<String>? = null,
    @Json(name = "allergies") val allergies: List<String>? = null,
    @Json(name = "chronicConditions") val chronicConditions: List<String>? = null
) {
    val conditions: List<String> get() = (activeDiagnoses.orEmpty() + chronicConditions.orEmpty())
        .map(String::trim).filter(String::isNotEmpty).distinctBy { it.lowercase() }
}

@JsonClass(generateAdapter = true)
data class CurrentMedicationDto(
    @Json(name = "id") val id: String = "",
    @Json(name = "medicationName") val medicationName: String = "",
    @Json(name = "dosage") val dosage: String? = null,
    @Json(name = "frequency") val frequency: String? = null,
    @Json(name = "status") val status: String? = null,
    @Json(name = "startDate") val startDate: String? = null,
    @Json(name = "endDate") val endDate: String? = null,
    @Json(name = "prescribedBy") val prescribedBy: String? = null,
    @Json(name = "indication") val indication: String? = null
) {
    /**
     * Same `PatientMedicationServiceImpl.resolveStatus` wire values as
     * [MedicationDto] — this DTO is the health-summary projection of the same
     * rows, so it must not print `ON_HOLD` where the medications tab says
     * "Not yet issued".
     */
    val statusEnum: MedicationStatus get() = MedicationStatus.fromWire(status)
}

// ── Profile Image Upload ──────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ProfileImageResponse(
    @Json(name = "imageUrl") val imageUrl: String? = null,
    @Json(name = "message") val message: String? = null
)

// ── Proxy / Family Access ─────────────────────────────────────────────────────

@JsonClass(generateAdapter = true)
data class ProxyResponse(
    val revocableByMe: Boolean = false,
    @Json(name = "verifiedParentOrGuardian") val verifiedParentOrGuardian: Boolean = false,
    @Json(name = "id") val id: String = "",
    @Json(name = "grantorPatientId") val grantorPatientId: String? = null,
    @Json(name = "grantorName") val grantorName: String? = null,
    @Json(name = "granteePatientId") val granteePatientId: String? = null,
    @Json(name = "granteeName") val granteeName: String? = null,
    @Json(name = "relationship") val relationship: String? = null,
    @Json(name = "permissions") val permissions: String? = null,
    @Json(name = "status") val status: String? = null,
    @Json(name = "grantedAt") val grantedAt: String? = null,
    @Json(name = "expiresAt") val expiresAt: String? = null,
    @Json(name = "revokedAt") val revokedAt: String? = null,
    @Json(name = "notes") val notes: String? = null
) {
    val permissionsList: List<String>
        get() = permissions?.split(",")?.map { it.trim() }?.filter { it.isNotEmpty() } ?: emptyList()
}

@JsonClass(generateAdapter = true)
data class GrantProxyRequest(
    @Json(name = "granteeUsername") val granteeUsername: String,
    @Json(name = "relationship") val relationship: String,
    @Json(name = "permissions") val permissions: String,
    @Json(name = "expiresAt") val expiresAt: String? = null,
    @Json(name = "notes") val notes: String? = null
)

@JsonClass(generateAdapter = true)
data class AccountEmailDispatch(val delivery: List<AccountEmailDelivery> = emptyList())

@JsonClass(generateAdapter = true)
data class AccountEmailDelivery(val outcome: String?)

@JsonClass(generateAdapter = true)
data class CredentialHealth(val email: String?, val username: String?, val phoneRecoveryAvailable: Boolean = false,
    val verifiedMfaCount: Int = 0, val recoveryContacts: List<RecoveryContact>)

@JsonClass(generateAdapter = true)
data class RecoveryContact(val id: String, val contactValue: String, val contactType: String,
    val verified: Boolean, val primaryContact: Boolean, val notes: String? = null) {
    fun input(primary: Boolean = primaryContact) = RecoveryContactInput(contactType, contactValue, primary, notes)
}

@JsonClass(generateAdapter = true)
data class RecoveryContactInput(val contactType: String, val contactValue: String,
    val primaryContact: Boolean, val notes: String? = null)

@JsonClass(generateAdapter = true)
data class AccountPhone(val phoneNumber: String?, val challengeId: String? = null, val code: String? = null) {
    override fun toString(): String = "AccountPhone"
}

@JsonClass(generateAdapter = true)
data class FamilyAccessRights(val band: String, val grantFamilyAccess: Boolean, val revokeFamilyAccess: Boolean)

@JsonClass(generateAdapter = true)
data class ProfileBloodGroup(
    val declared: String?,
    val confirmed: String?,
    val confirmedHospitalName: String?,
    val confirmedAt: String?,
    val discrepancy: Boolean?
)

@JsonClass(generateAdapter = true)
data class AuthenticatorStatus(val mfaEnabled: Boolean)

@JsonClass(generateAdapter = true)
class AuthenticatorEnrollment(val secret: String, val backupCodes: List<String>)

@JsonClass(generateAdapter = true)
data class SetupRequirements(val forceUsernameChange: Boolean, val forcePasswordChange: Boolean)
