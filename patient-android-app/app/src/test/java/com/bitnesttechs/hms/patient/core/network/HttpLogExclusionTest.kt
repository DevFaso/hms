package com.bitnesttechs.hms.patient.core.network

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The debug HTTP log records bodies. One list keeps the account and record
 * routes out of it; every family that list must cover is named here, so a
 * route that falls off the list fails the build.
 */
class HttpLogExclusionTest {

    private val id = "0b0f6f0e-0000-4000-8000-000000000001"

    private val neverLogged = mapOf(
        "sign-in" to "/api/auth/login",
        "activation by link" to "/api/auth/verify-email",
        "activation by phone" to "/api/assignments/public/activate-by-phone",
        "resend" to "/api/auth/resend-verification",
        "password reset request" to "/api/auth/password/request",
        "password reset confirm" to "/api/auth/password/confirm",
        "change password" to "/api/auth/me/change-password",
        "username reminder" to "/api/auth/username/reminder",
        "MFA status" to "/api/auth/mfa/status",
        "MFA enrol" to "/api/auth/mfa/enroll",
        "MFA confirm" to "/api/auth/mfa/verify-enrollment",
        "MFA challenge" to "/api/auth/mfa/verify",
        "MFA removal" to "/api/auth/mfa",
        "own imaging" to "/api/me/patient/imaging/$id/report",
        "proxy imaging" to "/api/me/patient/proxy-access/$id/imaging",
        "proxy imaging report" to "/api/me/patient/proxy-access/$id/imaging/$id/report",
        "proxy PDF" to "/api/me/patient/proxy-access/$id/records/pdf",
        "proxy imaging image" to "/api/me/patient/proxy-access/$id/imaging/images/$id/content",
        "own imaging image" to "/api/me/patient/imaging/images/$id/content",
        "own PDF" to "/api/me/patient/billing/invoices/$id/pdf",
        "approved record copy PDF" to "/api/me/patient/roi-requests/$id/record.pdf",
        "printed prescription" to "/api/me/patient/prescriptions/$id/printed-copy",
        "document download" to "/api/me/patient/documents/$id/download"
    )

    @Test
    fun everySensitiveRouteIsKeptOutOfTheHttpLog() {
        for ((name, path) in neverLogged) {
            assertTrue("$name ($path) must not be logged", excludeFromHttpLog(path))
        }
    }

    @Test
    fun theMatchIgnoresCase() {
        assertTrue(excludeFromHttpLog("/API/Assignments/Public/Activate-By-Phone"))
    }

    @Test
    fun anOrdinaryRouteIsStillLogged() {
        assertFalse(excludeFromHttpLog("/api/me/patient/appointments"))
        assertFalse(excludeFromHttpLog("/api/feature-flags"))
    }
}
