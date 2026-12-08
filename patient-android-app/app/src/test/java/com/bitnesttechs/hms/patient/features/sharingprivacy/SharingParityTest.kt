package com.bitnesttechs.hms.patient.features.sharingprivacy

import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.DisclosureEntryDto
import com.bitnesttechs.hms.patient.core.models.SharingRights
import com.squareup.moshi.Moshi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * r95-m item 5: "Who accessed my record" says what the web page says
 * (my-sharing.component): every category the server can send has its own
 * wording, a family row names the relationship, the part opened and the
 * access it was read under, and no code is ever printed as a code.
 */
class SharingParityTest {

    private fun decode(json: String) =
        requireNotNull(Moshi.Builder().build().adapter(DisclosureEntryDto::class.java).fromJson(json))

    @Test
    fun `every category the web labels has its own label here`() {
        // PORTAL.SHARING.CATEGORY.* in the portal's i18n files.
        val categories = listOf("EMERGENCY_ACCESS", "TREATMENT_ACCESS", "SHARED_WITH_PROVIDER", "INSURANCE",
            "COPY_RELEASED", "IDENTITY_CHANGE", "RELEASED_TO_FAMILY", "FAMILY_ACCESS")
        val labels = categories.map { SharingLabels.category(it) }
        assertEquals(categories.size, labels.toSet().size)
        assertTrue(labels.none { it == R.string.sharing_category_unknown })
        assertEquals(R.string.sharing_category_unknown, SharingLabels.category(null))
        assertEquals(R.string.sharing_category_unknown, SharingLabels.category("SOMETHING_NEW"))
    }

    @Test
    fun `a family-access read decodes the relationship, the part and the grant`() {
        val entry = decode("""
            {"id":"d1","actor":"A relative","category":"FAMILY_ACCESS","recipientRelationship":"PARENT",
             "accessedSection":"LAB_RESULTS","grantStatus":"REVOKED","grantGivenAt":"2026-10-01T09:00:00",
             "grantEndedAt":"2026-11-02T17:30:00","grantVerifiedParentOrGuardian":true,"grantGivenAtDesk":true,
             "timestamp":"2026-10-15T08:00:00"}
        """.trimIndent())
        assertFalse(SharingLabels.showsRole(entry))
        assertEquals(R.string.sharing_relationship_parent, SharingLabels.relationship(entry.recipientRelationship))
        assertEquals(R.string.sharing_family_section_lab_results, SharingLabels.familySection(entry.accessedSection))
        assertEquals(R.string.sharing_family_grant_revoked, SharingLabels.familyGrant(entry))
        assertEquals(true, entry.grantVerifiedParentOrGuardian)
        assertEquals(true, entry.grantGivenAtDesk)
    }

    @Test
    fun `the grant sentence follows its state, and needs the day it was given`() {
        fun grant(status: String?, givenAt: String? = "2026-10-01T09:00:00") =
            SharingLabels.familyGrant(DisclosureEntryDto(id = "d", grantStatus = status, grantGivenAt = givenAt))
        assertEquals(R.string.sharing_family_grant_active, grant("ACTIVE"))
        assertEquals(R.string.sharing_family_grant_expired, grant("EXPIRED"))
        assertEquals(R.string.sharing_family_grant_revoked, grant("REVOKED"))
        assertNull(grant("ACTIVE", givenAt = null))
        assertNull(grant(null))
        assertNull(grant("SOMETHING_NEW"))
    }

    @Test
    fun `a released result names its recipient and its category, never a value`() {
        val entry = decode("""
            {"id":"d2","actor":"Dr A","actorRole":"DOCTOR","category":"RELEASED_TO_FAMILY",
             "recipientName":"A parent","recipientRelationship":"LEGAL_GUARDIAN","resultCategory":"HIV"}
        """.trimIndent())
        assertTrue(SharingLabels.showsRole(entry))
        assertEquals("A parent", entry.recipientName)
        assertEquals(R.string.sharing_relationship_legal_guardian, SharingLabels.relationship(entry.recipientRelationship))
        assertEquals(R.string.sensitivity_hiv, SharingLabels.resultCategory(entry.resultCategory))
        // The model has nowhere to put a result's value.
        assertTrue(DisclosureEntryDto::class.java.declaredFields.none { it.name.contains("value", ignoreCase = true) })
    }

    @Test
    fun `an unknown code is not shown rather than shown as a code`() {
        assertNull(SharingLabels.familySection("SOMETHING_NEW"))
        assertNull(SharingLabels.familySection(null))
        assertNull(SharingLabels.resultCategory("SOMETHING_NEW"))
        assertNull(SharingLabels.relationship(null))
    }

    @Test
    fun `every access says its role or that none was recorded`() {
        assertEquals("DOCTOR", SharingLabels.bareRole("ROLE_DOCTOR"))
        assertEquals("NURSE", SharingLabels.bareRole(" NURSE "))
        // The screen writes "role not recorded" for these, as the web does.
        assertNull(SharingLabels.bareRole(null))
        assertNull(SharingLabels.bareRole("  "))
        assertNull(SharingLabels.bareRole("UNKNOWN"))
    }

    @Test
    fun `a minor reads why the action is not offered, by age band`() {
        fun notice(band: String?) = SharingLabels.minorNotice(SharingRights(closeSharing = true, reopenSharing = false, band = band))
        assertEquals(R.string.sharing_minor_under_13, notice("UNDER_13"))
        assertEquals(R.string.sharing_minor_13_14, notice("AGE_13_14"))
        assertEquals(R.string.sharing_minor_15_17, notice("AGE_15_17"))
        assertNull(notice("ADULT"))
        assertNull(notice(null))
        assertNull(SharingLabels.minorNotice(null))
        assertNotEquals(notice("UNDER_13"), notice("AGE_15_17"))
    }

    @Test
    fun `the age band is read from the profile's portal rights`() {
        val rights = requireNotNull(Moshi.Builder().build().adapter(SharingRights::class.java)
            .fromJson("""{"band":"AGE_15_17","closeSharing":true,"reopenSharing":false,"grantFamilyAccess":false}"""))
        assertEquals("AGE_15_17", rights.band)
        assertTrue(rights.canChange(optedOut = false))
        assertFalse(rights.canChange(optedOut = true))
    }
}
