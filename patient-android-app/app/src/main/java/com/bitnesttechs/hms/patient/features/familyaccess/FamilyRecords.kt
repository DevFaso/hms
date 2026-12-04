package com.bitnesttechs.hms.patient.features.familyaccess

import com.bitnesttechs.hms.patient.core.network.FailureText
import com.bitnesttechs.hms.patient.core.network.ServerMessage
import retrofit2.HttpException
import retrofit2.Response
import java.util.WeakHashMap

interface FamilyRecordHolder {
    fun clearFamilyRecords()
}

object FamilyRecords {
    private val holders = WeakHashMap<FamilyRecordHolder, Unit>()

    @Synchronized fun register(holder: FamilyRecordHolder) {
        holders[holder] = Unit
    }

    @Synchronized fun clear() {
        holders.keys.toList().forEach { it.clearFamilyRecords() }
    }

    fun failure(error: Exception): String {
        val response = (error as? HttpException)?.response() ?: return FailureText.of(error)
        if (response.code() == 403) clear()
        return ServerMessage.parse(response.errorBody()?.string(), includeStatusText = response.code() != 403) ?: FailureText.http(response.code())
    }
}

internal fun <T> Response<T>.checked(): Response<T> {
    if (!isSuccessful) throw HttpException(this)
    return this
}
