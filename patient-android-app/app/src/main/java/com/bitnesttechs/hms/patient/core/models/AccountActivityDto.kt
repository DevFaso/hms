package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class AccountActivityDto(
    val id: String,
    val eventType: String? = null,
    val eventTimestamp: String? = null,
    val eventDescription: String? = null,
    val details: String? = null,
    val ipAddress: String? = null,
    val hospitalName: String? = null,
    val status: String? = null
) {
    val device: String? get() = details?.takeIf { it.startsWith("device=") }
        ?.removePrefix("device=")?.trim()?.takeIf { it.isNotEmpty() }

    val visibleAddress: String? get() = ipAddress?.trim()?.takeUnless { address ->
        val host = address.lowercase()
        val parts = host.removePrefix("::ffff:").split(".").map { it.toIntOrNull() }
        host.isEmpty() || host == "::1" || host.startsWith("fc") || host.startsWith("fd") ||
            host.startsWith("fe80:") || (parts.size == 4 && when (parts[0]) {
                10, 127 -> true
                172 -> parts[1] in 16..31
                192 -> parts[1] == 168
                169 -> parts[1] == 254
                else -> false
            })
    }
}
