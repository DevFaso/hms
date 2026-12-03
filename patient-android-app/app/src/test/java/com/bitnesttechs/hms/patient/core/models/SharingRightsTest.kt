package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.Moshi
import org.junit.Assert.*
import org.junit.Test

class SharingRightsTest {
    @Test
    fun closingAndReopeningRequireSeparateServerPermissions() {
        val profiles = Moshi.Builder().build().adapter(SharingProfile::class.java)
        for ((close, reopen) in listOf(false to false, true to false, true to true)) {
            val json = """{"id":"fixture","portalRights":{"closeSharing":$close,"reopenSharing":$reopen}}"""
            val rights = requireNotNull(profiles.fromJson(json)?.portalRights)
            assertEquals(close, rights.canChange(optedOut = false))
            assertEquals(reopen, rights.canChange(optedOut = true))
        }
        assertNull(profiles.fromJson("""{"id":"fixture"}""")?.portalRights)
    }
}
