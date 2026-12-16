package com.bitnesttechs.hms.patient.features.healthrecords

import com.bitnesttechs.hms.patient.core.models.regimen
import com.bitnesttechs.hms.patient.core.models.regimenDetails
import androidx.compose.foundation.clickable
import com.bitnesttechs.hms.patient.core.time.PatientDates
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as lazyItems
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Assignment
import androidx.compose.material.icons.filled.Bloodtype
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.Medication
import androidx.compose.material.icons.filled.MedicalInformation
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Scale
import androidx.compose.material.icons.filled.Thermostat
import androidx.compose.material.icons.filled.Vaccines
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.locale.LocaleHelper
import com.bitnesttechs.hms.patient.core.models.CurrentMedicationDto
import com.bitnesttechs.hms.patient.core.models.HealthSummaryDto
import com.bitnesttechs.hms.patient.core.models.ImmunizationDto
import com.bitnesttechs.hms.patient.core.models.LabResultDto
import com.bitnesttechs.hms.patient.core.models.PatientGender
import com.bitnesttechs.hms.patient.core.models.ReferralDto
import com.bitnesttechs.hms.patient.core.models.TreatmentPlanDto
import com.bitnesttechs.hms.patient.core.models.VitalSignDto
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary
import com.bitnesttechs.hms.patient.ui.theme.BrandSoft
import com.bitnesttechs.hms.patient.ui.theme.onBadge

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HealthRecordsScreen(onBack: () -> Unit = {}, viewModel: HealthRecordsViewModel = hiltViewModel()) {
    val summary by viewModel.summary.collectAsState()
    val immunizations by viewModel.immunizations.collectAsState()
    val treatmentPlans by viewModel.treatmentPlans.collectAsState()
    val referrals by viewModel.referrals.collectAsState()
    val plansFailed by viewModel.plansFailed.collectAsState()
    val referralsFailed by viewModel.referralsFailed.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf(
        stringResource(R.string.overview),
        stringResource(R.string.vitals),
        stringResource(R.string.lab_results),
        stringResource(R.string.medications),
        stringResource(R.string.immunizations),
        stringResource(R.string.treatment_plans),
        stringResource(R.string.referrals)
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.health_records)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BrandPrimary, titleContentColor = Color.White)
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            PatientIdentityHeader(summary)
            ScrollableTabRow(selectedTabIndex = selectedTab, edgePadding = 8.dp) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = selectedTab == index,
                        onClick = { selectedTab = index },
                        text = { Text(title, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            if (isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BrandPrimary)
                }
                return@Column
            }

            if ((selectedTab == 5 && plansFailed) || (selectedTab == 6 && referralsFailed)) {
                Column(Modifier.fillMaxWidth().padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(stringResource(R.string.record_history_load_error))
                    androidx.compose.material3.TextButton(onClick = viewModel::load) { Text(stringResource(R.string.retry)) }
                }
                return@Column
            }
            when (selectedTab) {
                0 -> OverviewTab(summary)
                1 -> VitalsTab(summary?.recentVitals ?: emptyList())
                2 -> LabsTab(summary?.recentLabResults ?: emptyList())
                3 -> MedicationsTab(summary?.currentMedications ?: emptyList())
                4 -> ImmunizationsTab(immunizations)
                5 -> TreatmentPlansTab(treatmentPlans)
                6 -> ReferralsTab(referrals)
            }
        }
    }
}

@Composable
private fun PatientIdentityHeader(summary: HealthSummaryDto?) {
    val profile = summary?.profile
    Card(
        modifier = Modifier.fillMaxWidth().padding(16.dp),
        shape = RoundedCornerShape(12.dp),
        // The container and its content colour as a pair (legible in the dark theme too).
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
        )
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                profile?.fullName?.takeIf { it.isNotBlank() } ?: stringResource(R.string.my_chart),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            val mrn = profile?.medicalRecordNumber ?: profile?.mrn
            if (!mrn.isNullOrBlank()) {
                Text(stringResource(R.string.mrn_prefix, mrn), style = MaterialTheme.typography.bodySmall)
            }
            val gender = profile?.gender?.takeIf { it.isNotBlank() }?.let { raw ->
                PatientGender.fromWire(raw)?.let { stringResource(it.labelRes) } ?: raw
            }
            val details = listOfNotNull(profile?.dateOfBirth?.let { stringResource(R.string.dob_prefix, PatientDates.date(it)) }, gender)
            if (details.isNotEmpty()) {
                Text(details.joinToString("  |  "), style = MaterialTheme.typography.bodySmall)
            }
            profile?.let { RecordIdentity(it) }
            val primarySource = profile?.hospitalName
                ?: profile?.primaryHospitalName
                ?: profile?.hospitalId?.let { stringResource(R.string.hospital_id_with_value, it) }
                ?: profile?.primaryHospitalId?.let { stringResource(R.string.hospital_id_with_value, it) }
            primarySource?.takeIf { it.isNotBlank() }?.let {
                SourceText(listOf(stringResource(R.string.primary_hospital_with_value, it)))
            }
        }
    }
}

@Composable
private fun OverviewTab(summary: HealthSummaryDto?) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { StringListCard(stringResource(R.string.allergies), summary?.allergies ?: emptyList(), Icons.Default.Warning, stringResource(R.string.no_known_allergies)) }
        item { StringListCard(stringResource(R.string.active_diagnoses), summary?.conditions.orEmpty(), Icons.Default.MedicalInformation, stringResource(R.string.no_active_diagnoses)) }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun VitalsTab(vitals: List<VitalSignDto>) {
    if (vitals.isEmpty()) {
        EmptyState(stringResource(R.string.no_recent_vitals))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lazyItems(vitals, key = { it.id }) { vital ->
            ExpandableClinicalCard(
                icon = Icons.Default.Favorite,
                sourceParts = listOfNotNull(vital.hospitalName ?: vital.hospitalId?.let { stringResource(R.string.hospital_id_with_value, it) }, vital.recordedByName?.let { stringResource(R.string.recorded_by_with_value, it) }, vital.sourceDisplay),
                details = {
                    DetailGrid(
                        DetailItem(stringResource(R.string.blood_pressure), vital.bloodPressureDisplay, Icons.Default.Favorite),
                        DetailItem(stringResource(R.string.heart_rate), vital.heartRateDisplay, Icons.Default.MonitorHeart),
                        DetailItem(stringResource(R.string.temperature), vital.temperatureDisplay, Icons.Default.Thermostat),
                        DetailItem(stringResource(R.string.oxygen), vital.oxygenDisplay, Icons.Default.MonitorHeart),
                        DetailItem(stringResource(R.string.respiratory_rate), vital.respiratoryRateDisplay, Icons.Default.MonitorHeart),
                        DetailItem(stringResource(R.string.glucose), vital.bloodGlucoseDisplay, Icons.Default.Bloodtype),
                        DetailItem(stringResource(R.string.weight), vital.weightDisplay, Icons.Default.Scale),
                        DetailItem(stringResource(R.string.position), vital.bodyPosition, Icons.Default.Info),
                        DetailItem(stringResource(R.string.clinical_flag), vital.clinicallySignificant?.let { if (it) stringResource(R.string.significant) else stringResource(R.string.not_flagged) }, Icons.Default.Warning)
                    )
                    DetailNote(stringResource(R.string.notes), vital.notes)
                }
            ) {
                Text(vital.recordedDateDisplay, fontWeight = FontWeight.SemiBold)
                FlowText(listOfNotNull(vital.bloodPressureDisplay, vital.heartRateDisplay, vital.temperatureDisplay, vital.oxygenDisplay, vital.respiratoryRateDisplay, vital.bloodGlucoseDisplay, vital.weightDisplay))
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun LabsTab(labs: List<LabResultDto>) {
    if (labs.isEmpty()) {
        EmptyState(stringResource(R.string.no_recent_lab_results))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lazyItems(labs, key = { it.id }) { lab ->
            ExpandableClinicalCard(
                icon = Icons.Default.Science,
                sourceParts = listOfNotNull(lab.hospitalName, lab.orderedBy?.let { stringResource(R.string.ordered_by_with_value, it) }),
                details = {
                    DetailGrid(
                        DetailItem(stringResource(R.string.result), lab.valueWithUnit, Icons.Default.Science),
                        DetailItem(stringResource(R.string.range), lab.displayReferenceRange, Icons.Default.Info),
                        DetailItem(stringResource(R.string.status), stringResource(lab.statusLabelRes), Icons.Default.Warning),
                        DetailItem(stringResource(R.string.collected), lab.collectedAt?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.result_date), lab.resultedAt?.takeUnless { lab.isPending }?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.ordered_by), lab.orderedBy, Icons.Default.Person),
                        DetailItem(stringResource(R.string.laboratory), lab.hospitalName, Icons.Default.LocalHospital)
                    )
                }
            ) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(lab.testName, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                    Text(stringResource(lab.statusLabelRes), color = lab.tone.onBadge())
                }
                if (lab.isPending) {
                    SecondaryText(stringResource(R.string.lab_result_pending))
                } else {
                    lab.valueWithUnit?.let { SecondaryText(it) }
                }
                lab.displayDate?.let { SecondaryText(PatientDates.date(it)) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun MedicationsTab(medications: List<CurrentMedicationDto>) {
    if (medications.isEmpty()) {
        EmptyState(stringResource(R.string.no_active_medications))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lazyItems(medications, key = { it.id }) { med ->
            ExpandableClinicalCard(
                icon = Icons.Default.Medication,
                sourceParts = listOfNotNull(med.prescribedBy?.let { stringResource(R.string.prescribed_by_with_value, it) }, med.indication),
                details = {
                    val details = med.regimenDetails
                    DetailGrid(
                        DetailItem(stringResource(R.string.medication), med.medicationName, Icons.Default.Medication),
                        DetailItem(stringResource(R.string.dosage), details.dose, Icons.Default.Medication),
                        DetailItem(stringResource(R.string.frequency), details.frequency, Icons.Default.Info),
                        DetailItem(stringResource(R.string.status), stringResource(med.statusEnum.labelRes), Icons.Default.Warning),
                        DetailItem(stringResource(R.string.prescriber), med.prescribedBy, Icons.Default.Person),
                        DetailItem(stringResource(R.string.start), med.startDate?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.end), med.endDate?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth)
                    )
                    DetailNote(stringResource(R.string.indication), med.indication)
                }
            ) {
                Text(med.medicationName, fontWeight = FontWeight.SemiBold)
                FlowText(listOfNotNull(med.regimen, stringResource(med.statusEnum.labelRes)))
                med.startDate?.let { SecondaryText(stringResource(R.string.start_date_with_value, PatientDates.date(it))) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ImmunizationsTab(immunizations: List<ImmunizationDto>) {
    if (immunizations.isEmpty()) {
        EmptyState(stringResource(R.string.no_immunization_records))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lazyItems(immunizations, key = { it.id }) { imm ->
            ExpandableClinicalCard(
                icon = Icons.Default.Vaccines,
                sourceParts = listOfNotNull(imm.administeredBy?.let { stringResource(R.string.administered_by_with_value, it) }),
                details = {
                    DetailGrid(
                        DetailItem(stringResource(R.string.vaccine), imm.vaccineName, Icons.Default.Vaccines),
                        DetailItem(stringResource(R.string.given), PatientDates.date(imm.administeredDate), Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.by), imm.administeredBy, Icons.Default.Person),
                        DetailItem(stringResource(R.string.maker), imm.manufacturer, Icons.Default.LocalHospital),
                        DetailItem(stringResource(R.string.lot), imm.lotNumber, Icons.Default.Info),
                        DetailItem(stringResource(R.string.next_dose), imm.nextDoseDate?.let { d -> PatientDates.date(d) } ?: imm.nextDueDate?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth)
                    )
                    DetailNote(stringResource(R.string.notes), imm.notes)
                }
            ) {
                Text(imm.vaccineName, fontWeight = FontWeight.SemiBold)
                FlowText(listOfNotNull(imm.manufacturer, imm.administeredBy))
                SecondaryText(PatientDates.date(imm.administeredDate))
                imm.nextDoseDate?.let { SecondaryText(stringResource(R.string.next_dose_with_value, PatientDates.date(it))) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun TreatmentPlansTab(treatmentPlans: List<TreatmentPlanDto>) {
    if (treatmentPlans.isEmpty()) {
        EmptyState(stringResource(R.string.no_treatment_plans))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lazyItems(treatmentPlans, key = { it.id }) { plan ->
            val status = stringResource(plan.statusEnum.labelRes)
            ExpandableClinicalCard(
                icon = Icons.Default.Assignment,
                sourceParts = listOfNotNull(
                    plan.authorStaffName?.let { stringResource(R.string.created_by_with_value, it) },
                    plan.hospitalName
                ),
                details = {
                    DetailGrid(
                        DetailItem(stringResource(R.string.status), status, Icons.Default.Warning),
                        DetailItem(stringResource(R.string.start), plan.timelineStartDate?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.treatment_plan_review_date), plan.timelineReviewDate?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.created_by), plan.authorStaffName, Icons.Default.Person)
                    )
                    plan.therapeuticGoals?.takeIf { it.isNotEmpty() }?.let { goals ->
                        DetailNote(stringResource(R.string.goals), goals.joinToString("\n"))
                    }
                    DetailNote(stringResource(R.string.treatment_plan_timeline), plan.timelineSummary)
                    DetailNote(stringResource(R.string.treatment_plan_follow_up), plan.followUpSummary)
                }
            ) {
                Text(
                    plan.problemStatement?.takeIf { it.isNotBlank() } ?: stringResource(R.string.treatment_plan),
                    fontWeight = FontWeight.SemiBold
                )
                FlowText(listOfNotNull(status, plan.timelineStartDate?.let { d -> PatientDates.date(d) }, plan.timelineReviewDate?.let { d -> PatientDates.date(d) }))
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun ReferralsTab(referrals: List<ReferralDto>) {
    if (referrals.isEmpty()) {
        EmptyState(stringResource(R.string.no_referrals))
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        lazyItems(referrals, key = { it.id }) { referral ->
            val status = stringResource(referral.statusEnum.labelRes)
            val type = referral.typeEnum?.let { stringResource(it.labelRes) }
            val specialty = referral.specialtyEnum?.let { stringResource(it.labelRes) }
            val urgency = referral.urgencyEnum?.let { stringResource(it.labelRes) }
            ExpandableClinicalCard(
                icon = Icons.Default.Description,
                sourceParts = listOfNotNull(
                    referral.destination?.let { stringResource(R.string.referred_to) + " " + it },
                    referral.referringProviderName?.let { stringResource(R.string.referred_by_with_value, it) }
                ),
                details = {
                    DetailGrid(
                        DetailItem(stringResource(R.string.type_label), type, Icons.Default.Description),
                        DetailItem(stringResource(R.string.status), status, Icons.Default.Warning),
                        DetailItem(stringResource(R.string.referral_urgency), urgency, Icons.Default.Warning),
                        DetailItem(stringResource(R.string.specialist), referral.receivingProviderName, Icons.Default.Person),
                        DetailItem(stringResource(R.string.specialty), specialty, Icons.Default.MedicalInformation),
                        DetailItem(stringResource(R.string.referred_to), referral.destination, Icons.Default.LocalHospital),
                        DetailItem(stringResource(R.string.date_label), referral.submittedAt?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth),
                        DetailItem(stringResource(R.string.referral_appointment), referral.scheduledAppointmentAt?.let { d -> PatientDates.date(d) }, Icons.Default.CalendarMonth)
                    )
                    DetailNote(stringResource(R.string.reason), referral.referralReason)
                    DetailNote(stringResource(R.string.referral_appointment_location), referral.appointmentLocation)
                }
            ) {
                Text(type ?: stringResource(R.string.referral), fontWeight = FontWeight.SemiBold)
                FlowText(listOfNotNull(referral.receivingProviderName, specialty, status))
                referral.referralReason?.let { SecondaryText(it) }
                referral.submittedAt?.let { SecondaryText(PatientDates.date(it)) }
            }
        }
        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun StringListCard(title: String, values: List<String>, icon: ImageVector, emptyText: String) {
    ClinicalCard(icon) {
        Text(title, fontWeight = FontWeight.SemiBold)
        if (values.isEmpty()) {
            SecondaryText(emptyText)
        } else {
            values.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun ClinicalCard(icon: ImageVector, content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(10.dp),
        elevation = CardDefaults.cardElevation(1.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(Modifier.fillMaxWidth().padding(14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Surface(shape = RoundedCornerShape(8.dp), color = BrandSoft, modifier = Modifier.size(40.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(icon, null, tint = BrandPrimary, modifier = Modifier.size(20.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp), content = content)
        }
    }
}

@Composable
private fun ExpandableClinicalCard(
    icon: ImageVector,
    sourceParts: List<String>,
    details: @Composable ColumnScope.() -> Unit,
    summary: @Composable ColumnScope.() -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    Card(
        shape = RoundedCornerShape(10.dp),
        elevation = CardDefaults.cardElevation(1.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top
            ) {
                Surface(shape = RoundedCornerShape(8.dp), color = BrandSoft, modifier = Modifier.size(40.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(icon, null, tint = BrandPrimary, modifier = Modifier.size(20.dp))
                    }
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    summary()
                    SourceText(sourceParts)
                }
                Icon(
                    imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    contentDescription = if (expanded) stringResource(R.string.collapse_details) else stringResource(R.string.read_details),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
            if (expanded) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    details()
                }
            }
        }
    }
}

@Composable
private fun FlowText(values: List<String>) {
    val text = values.filter { it.isNotBlank() }.joinToString("  |  ")
    if (text.isNotBlank()) {
        SecondaryText(text)
    }
}

@Composable
private fun SourceText(values: List<String>) {
    val text = values.filter { it.isNotBlank() }.distinct().joinToString("  |  ")
    if (text.isNotBlank()) {
        Surface(shape = RoundedCornerShape(6.dp), color = BrandSoft) {
            Text(
                stringResource(R.string.source_with_value, text),
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                style = MaterialTheme.typography.labelSmall,
                color = BrandPrimary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

private data class DetailItem(
    val label: String,
    val value: String?,
    val icon: ImageVector
)

@Composable
private fun DetailGrid(vararg items: DetailItem) {
    val visibleItems = items.filter { !it.value.isNullOrBlank() }
    if (visibleItems.isEmpty()) return

    LazyVerticalGrid(
        columns = GridCells.Fixed(2),
        modifier = Modifier
            .fillMaxWidth()
            .height(((visibleItems.size + 1) / 2 * 74).dp),
        state = rememberLazyGridState(),
        userScrollEnabled = false,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items(visibleItems) { item ->
            DetailTile(item)
        }
    }
}

@Composable
private fun DetailTile(item: DetailItem) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(shape = RoundedCornerShape(6.dp), color = MaterialTheme.colorScheme.surface, modifier = Modifier.size(28.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(item.icon, null, tint = BrandPrimary, modifier = Modifier.size(16.dp))
                }
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(item.label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(item.value.orEmpty(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface, maxLines = 2)
            }
        }
    }
}

@Composable
private fun DetailNote(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.Top
        ) {
            Icon(Icons.Default.Description, null, tint = BrandPrimary, modifier = Modifier.size(18.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
private fun SecondaryText(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun EmptyState(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
