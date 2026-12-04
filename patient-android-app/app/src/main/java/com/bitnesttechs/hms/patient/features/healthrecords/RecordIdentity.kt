package com.bitnesttechs.hms.patient.features.healthrecords

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.PatientProfileDto

@Composable
internal fun RecordIdentity(profile: PatientProfileDto) {
    Column {
        profile.numberedRecords.forEach { record ->
            Text(listOf(record.hospitalName ?: stringResource(R.string.record_unknown_hospital), record.mrn).joinToString(" · "))
        }
        val confirmed = profile.confirmedGroup
        if (confirmed != null) {
            Text(listOfNotNull(stringResource(R.string.blood_type), confirmed, stringResource(R.string.record_blood_confirmed),
                profile.bloodGroup?.confirmedHospitalName, profile.bloodGroup?.confirmedAt).joinToString(" · "))
            profile.conflictingGroup?.let {
                Text(stringResource(R.string.record_blood_conflict, it), color = MaterialTheme.colorScheme.error)
            }
        } else {
            profile.declaredGroup?.let {
                Text(listOf(stringResource(R.string.blood_type), it, stringResource(R.string.record_blood_declared)).joinToString(" · "))
            }
        }
    }
}
