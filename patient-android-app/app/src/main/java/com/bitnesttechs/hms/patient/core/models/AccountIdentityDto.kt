package com.bitnesttechs.hms.patient.core.models

import com.squareup.moshi.JsonClass

@JsonClass(generateAdapter = true)
data class AccountIdentityDto(
    val id: String,
    val username: String?,
    val firstName: String?,
    val lastName: String?
)

@JsonClass(generateAdapter = true)
data class AccountNames(val firstName: String?, val lastName: String?)
