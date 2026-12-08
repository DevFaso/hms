package com.bitnesttechs.hms.patient.features.visits

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.models.EncounterDto
import com.bitnesttechs.hms.patient.core.models.EncounterStatus
import com.bitnesttechs.hms.patient.core.models.EncounterType
import com.bitnesttechs.hms.patient.core.time.PatientDates
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary
import com.bitnesttechs.hms.patient.ui.theme.BrandSoft

/**
 * What the web patient page "Visit history" shows for one visit, field for
 * field (my-visits.component.html, r95-m item 4). Kept out of the composables
 * so a test can hold the two against each other.
 *
 * A [VisitField] with a null [VisitField.value] and no [VisitField.fallback]
 * is not shown, exactly as the web leaves the row out.
 */
internal data class VisitField(@StringRes val label: Int, val value: String?, @StringRes val fallback: Int? = null)

internal object VisitHistoryFields {

    /** The detail panel, in the web's order. Type and status are labels of an enum, added by the screen. */
    fun detail(visit: EncounterDto): List<VisitField> = listOfNotNull(
        VisitField(R.string.date, PatientDates.dateOrNull(visit.encounterDate)),
        VisitField(R.string.visit_provider, visit.providerName, R.string.visit_not_assigned),
        visit.hospital?.let { VisitField(R.string.visit_hospital, it) },
        VisitField(R.string.department, visit.department, R.string.visit_general),
        visit.displayComplaint?.let { VisitField(R.string.visit_reason, it) },
        visit.signedAssessment?.let { VisitField(R.string.patient_visit_assessment, it) },
        // The note waits for its author's signature: the patient reads that it
        // is not finalised, never the draft (the server sends none).
        if (visit.notePendingSignature) VisitField(R.string.patient_visit_assessment, null, R.string.patient_note_pending) else null
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisitHistoryScreen(onBack: () -> Unit = {}, viewModel: VisitHistoryViewModel = hiltViewModel()) {
    val encounters by viewModel.encounters.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    var selectedEncounter by remember { mutableStateOf<EncounterDto?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.visit_history)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BrandPrimary, titleContentColor = Color.White
                )
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            when {
                isLoading -> CircularProgressIndicator(color = BrandPrimary, modifier = Modifier.align(Alignment.Center))
                encounters.isEmpty() -> Text(stringResource(R.string.no_visits_on_record),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.align(Alignment.Center))
                else -> LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(encounters) { encounter ->
                        EncounterRow(encounter) { selectedEncounter = encounter }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    selectedEncounter?.let { enc ->
        EncounterDetailSheet(enc) { selectedEncounter = null }
    }
}

/** The web's list row: type · department, practitioner · hospital, date · reason, and the status. */
@Composable
private fun EncounterRow(encounter: EncounterDto, onClick: () -> Unit) {
    Card(
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(1.dp),
        modifier = Modifier.fillMaxWidth().clickable { onClick() }
    ) {
        Row(
            Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(shape = RoundedCornerShape(10.dp), color = BrandSoft,
                modifier = Modifier.size(44.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.LocalHospital, null, tint = BrandPrimary, modifier = Modifier.size(22.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(EncounterType.fromWire(encounter.encounterType).labelRes) + " · " +
                        (encounter.department ?: stringResource(R.string.visit_general)),
                    fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium
                )
                Text(
                    listOfNotNull(encounter.providerName ?: stringResource(R.string.visit_provider), encounter.hospital)
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    listOfNotNull(PatientDates.dateOrNull(encounter.encounterDate), encounter.displayComplaint)
                        .joinToString(" · "),
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2
                )
            }
            Column(horizontalAlignment = Alignment.End) {
                EncounterStatusChip(encounter.status)
                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun EncounterStatusChip(status: String) {
    val (bg, fg) = when (status.uppercase()) {
        "COMPLETED" -> Pair(Color(0xFFDCFCE7), Color(0xFF166534))
        "IN_PROGRESS" -> Pair(Color(0xFFDBEAFE), BrandPrimary)
        "CANCELLED" -> Pair(Color(0xFFFEE2E2), Color(0xFFDC2626))
        else -> Pair(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Surface(shape = RoundedCornerShape(20.dp), color = bg) {
        Text(stringResource(EncounterStatus.fromWire(status).labelRes), modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

/** The web's detail panel: [VisitHistoryFields.detail] between the visit type and the status. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EncounterDetailSheet(encounter: EncounterDto, onDismiss: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            Modifier.padding(horizontal = 20.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(stringResource(R.string.visit_details), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            HorizontalDivider()
            DetailRow(stringResource(R.string.visit_type), stringResource(EncounterType.fromWire(encounter.encounterType).labelRes))
            VisitHistoryFields.detail(encounter).forEach { field ->
                val value = field.value ?: field.fallback?.let { stringResource(it) }
                if (value != null) DetailRow(stringResource(field.label), value)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.status), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                EncounterStatusChip(encounter.status)
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
        Text(value, style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Medium, modifier = Modifier.weight(0.6f))
    }
}
