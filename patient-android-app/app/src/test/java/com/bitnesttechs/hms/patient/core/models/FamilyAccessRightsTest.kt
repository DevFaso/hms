package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class FamilyAccessRightsTest {
    @Test
    fun familyActionsUseTheProfileRightsAndVerifiedParentFlag() {
        val moshi = Moshi.Builder().build()
        val profile = moshi.adapter(PatientProfileDto::class.java)
        val proxy = requireNotNull(moshi.adapter(ProxyResponse::class.java).fromJson(
            """{"id":"fixture","verifiedParentOrGuardian":true}"""
        ))
        for (band in listOf("UNDER_13", "AGE_13_14", "AGE_15_17", "ADULT")) {
            val grant = band == "ADULT"
            val revoke = grant || band == "AGE_15_17"
            val body = """{"portalRights":{"band":"$band","grantFamilyAccess":$grant,"revokeFamilyAccess":$revoke}}"""
            val rights = requireNotNull(profile.fromJson(body)?.portalRights)
            assertEquals(grant, rights.grantFamilyAccess)
            assertEquals(revoke, rights.mayRevoke(false))
            assertEquals(grant, rights.mayRevoke(proxy.verifiedParentOrGuardian))
        }
        assertNull(profile.fromJson("{}")?.portalRights)
    }
}
