package com.bitnesttechs.hms.patient.features.sharingprivacy

import androidx.annotation.StringRes
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.DisclosureEntryDto
import com.bitnesttechs.hms.patient.core.models.SharingRights
import java.util.Locale

/**
 * The wording of one row of "Who accessed my record", as the web page writes
 * it (my-sharing.component, r95-m item 5). Free of Compose so the mapping can
 * be tested; an unknown code is never printed as a code.
 */
internal object SharingLabels {

    const val CATEGORY_EMERGENCY = "EMERGENCY_ACCESS"
    const val CATEGORY_RELEASED_TO_FAMILY = "RELEASED_TO_FAMILY"
    const val CATEGORY_FAMILY_ACCESS = "FAMILY_ACCESS"

    /** An unknown or absent category gets the neutral label, never the raw enum name. */
    @StringRes
    fun category(category: String?): Int = when (category) {
        CATEGORY_EMERGENCY -> R.string.sharing_category_emergency_access
        "TREATMENT_ACCESS" -> R.string.sharing_category_treatment_access
        "SHARED_WITH_PROVIDER" -> R.string.sharing_category_shared_with_provider
        "INSURANCE" -> R.string.sharing_category_insurance
        "COPY_RELEASED" -> R.string.sharing_category_copy_released
        "IDENTITY_CHANGE" -> R.string.sharing_category_identity_change
        CATEGORY_RELEASED_TO_FAMILY -> R.string.sharing_category_released_to_family
        CATEGORY_FAMILY_ACCESS -> R.string.sharing_category_family_access
        else -> R.string.sharing_category_unknown
    }

    /**
     * Every access says under which role it was made, or that none was
     * recorded. A relative is named by their relationship instead, so a
     * family-access row carries no role at all.
     */
    fun showsRole(entry: DisclosureEntryDto): Boolean = entry.category != CATEGORY_FAMILY_ACCESS

    /** The role without its `ROLE_` prefix; null when none was recorded. */
    fun bareRole(raw: String?): String? =
        raw?.trim()?.removePrefix("ROLE_")?.takeIf { it.isNotBlank() && it != "UNKNOWN" }

    /** PARENT, LEGAL_GUARDIAN…: null for a relationship this build has no word for. */
    @StringRes
    fun relationship(raw: String?): Int? = when (raw?.trim()?.uppercase(Locale.ROOT)) {
        "PARENT" -> R.string.sharing_relationship_parent
        "SPOUSE" -> R.string.sharing_relationship_spouse
        "CHILD" -> R.string.sharing_relationship_child
        "CAREGIVER" -> R.string.sharing_relationship_caregiver
        "LEGAL_GUARDIAN" -> R.string.sharing_relationship_legal_guardian
        "SIBLING" -> R.string.sharing_relationship_sibling
        "OTHER" -> R.string.sharing_relationship_other
        else -> null
    }

    /** The category of a released result (« VIH »), never its value: the server sends none. */
    @StringRes
    fun resultCategory(raw: String?): Int? = when (raw?.trim()?.uppercase(Locale.ROOT)) {
        "SUBSTANCE_USE" -> R.string.sensitivity_substance_use
        "BEHAVIOURAL_HEALTH" -> R.string.sensitivity_behavioural_health
        "HIV" -> R.string.sensitivity_hiv
        "REPRODUCTIVE_HEALTH" -> R.string.sensitivity_reproductive_health
        "STI" -> R.string.sensitivity_sti
        "VIRAL_HEPATITIS" -> R.string.sensitivity_viral_hepatitis
        "PREGNANCY" -> R.string.sensitivity_pregnancy
        "SEXUAL_DOMESTIC_VIOLENCE" -> R.string.sensitivity_sexual_domestic_violence
        "GENETIC" -> R.string.sensitivity_genetic
        "SICKLE_CELL" -> R.string.sensitivity_sickle_cell
        "TUBERCULOSIS" -> R.string.sensitivity_tuberculosis
        else -> null
    }

    /** The part of the record a relative opened, in words; an unknown part is not shown rather than shown as a code. */
    @StringRes
    fun familySection(raw: String?): Int? = when (raw) {
        "APPOINTMENTS" -> R.string.sharing_family_section_appointments
        "MEDICATIONS" -> R.string.sharing_family_section_medications
        "LAB_RESULTS" -> R.string.sharing_family_section_lab_results
        "BILLING" -> R.string.sharing_family_section_billing
        "RECORDS" -> R.string.sharing_family_section_records
        else -> null
    }

    /**
     * The sentence naming the access a relative read under (given on, still
     * open, withdrawn or ended on), or null when the server did not describe
     * one.
     */
    @StringRes
    fun familyGrant(entry: DisclosureEntryDto): Int? {
        if (entry.grantGivenAt.isNullOrBlank()) return null
        return when (entry.grantStatus) {
            "ACTIVE" -> R.string.sharing_family_grant_active
            "REVOKED" -> R.string.sharing_family_grant_revoked
            "EXPIRED" -> R.string.sharing_family_grant_expired
            else -> null
        }
    }

    /**
     * Why a minor's account does not offer the action, and who does it; null
     * for an adult and while the rights are unknown.
     */
    @StringRes
    fun minorNotice(rights: SharingRights?): Int? = when (rights?.band) {
        "UNDER_13" -> R.string.sharing_minor_under_13
        "AGE_13_14" -> R.string.sharing_minor_13_14
        "AGE_15_17" -> R.string.sharing_minor_15_17
        else -> null
    }
}
