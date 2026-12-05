package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.models.AccountActivityDto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AccountActivityTest {
    @Test fun laterActivityPagesKeepTheServerTotal() = kotlinx.coroutines.test.runTest {
        val requests = mutableListOf<Int>()
        val (rows, total) = com.bitnesttechs.hms.patient.core.network.allRecordPages { index ->
            requests.add(index)
            com.bitnesttechs.hms.patient.core.network.PageDto(content = listOf("row-$index"),
                totalElements = 31, totalPages = 2, last = index == 1)
        }
        assertEquals(listOf(0, 1), requests)
        assertEquals(listOf("row-0", "row-1"), rows)
        assertEquals(31L, total)
    }

    @Test fun internalAddressesAreOmittedFromAccountActivity() {
        for (address in listOf("10.0.0.2", "127.0.0.1", "::ffff:192.168.1.2", "172.31.5.2",
            "169.254.1.2", "::1", "fd00::1", "fe80::a")) {
            assertNull(address, AccountActivityDto("row", ipAddress = address).visibleAddress)
        }
        assertEquals("203.0.113.9", AccountActivityDto("row", ipAddress = "203.0.113.9").visibleAddress)
    }

    @Test fun onlyDeviceDetailsAreDisplayed() {
        assertNull(AccountActivityDto("row", details = "internal audit details").device)
        assertEquals("Chrome, Windows", AccountActivityDto("row", details = "device=Chrome, Windows").device)
    }
}
