package com.bitnesttechs.hms.patient.core.models

data class LoginPreferences(
    val loginByEmail: Boolean, val loginByPhone: Boolean,
    val emailUnavailableReason: String? = null, val phoneUnavailableReason: String? = null
)
data class LoginChoicesUpdate(val loginByEmail: Boolean, val loginByPhone: Boolean)
