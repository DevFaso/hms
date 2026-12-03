package com.bitnesttechs.hms.patient.features.visitsummaries

import com.bitnesttechs.hms.patient.core.models.DischargeDisposition
import com.bitnesttechs.hms.patient.core.models.EncounterType
import com.bitnesttechs.hms.patient.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Description
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.core.models.DischargeSummaryDto
import com.bitnesttechs.hms.patient.core.models.MedicationReconciliationDto
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary
import com.bitnesttechs.hms.patient.ui.theme.BrandSoft
import com.bitnesttechs.hms.patient.ui.theme.WarningOrange
import com.bitnesttechs.hms.patient.ui.theme.SuccessGreen

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VisitSummariesScreen(
    onBack: () -> Unit = {},
    viewModel: VisitSummariesViewModel = hiltViewModel()
) {
    val summaries by viewModel.summaries.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()

    var documentId by remember { mutableStateOf<String?>(null) }
    documentId?.let { id -> key(id) { VisitDocumentSheet(id, viewModel) { documentId = null } } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.after_visit_summaries)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BrandPrimary,
                    titleContentColor = Color.White
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
    ) { padding ->
        when {
            isLoading -> {
                Box(
                    Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = BrandPrimary)
                }
            }
            error != null -> {
                Box(
                    Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(stringResource(R.string.visit_summaries_load_failed),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(onClick = { viewModel.load() }) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                }
            }
            summaries.isEmpty() -> {
                Box(
                    Modifier.fillMaxSize().padding(padding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.Description,
                            contentDescription = null,
                            modifier = Modifier.size(64.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.no_visit_summaries_yet),
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            stringResource(R.string.visit_summaries_empty_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                        )
                    }
                }
            }
            else -> {
                LazyColumn(
                    Modifier.fillMaxSize().padding(padding),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(summaries) { summary ->
                        VisitSummaryCard(summary) { documentId = it }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }
}

@Composable
private fun VisitSummaryCard(summary: DischargeSummaryDto, openDocument: (String) -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column {
            // ── Header ──
            CardHeader(summary)
            summary.encounterId?.takeIf { it.isNotBlank() }?.let { id ->
                TextButton(onClick = { openDocument(id) }) { Text(stringResource(R.string.visit_document)) }
            }
            if (summary.pendingSignature) Text(stringResource(R.string.patient_summary_pending), modifier = Modifier.padding(horizontal = 16.dp))

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))

            // ── Body ──
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                // Encounter type badge
                summary.encounterType?.let { type ->
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = BrandPrimary.copy(alpha = 0.1f)
                    ) {
                        Text(
                            stringResource(EncounterType.fromWire(type).labelRes),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelSmall.copy(
                                letterSpacing = 0.5.sp,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = BrandPrimary
                        )
                    }
                }

                summary.dischargeDiagnosis?.let {
                    IconSection(icon = "", title = stringResource(R.string.visit_diagnosis), body = it, accentColor = Color(0xFFE53935))
                }

                summary.hospitalCourse?.let {
                    IconSection(icon = "", title = stringResource(R.string.visit_hospital_course), body = it, accentColor = Color(0xFF7B1FA2))
                }

                // Disposition + Condition pills
                if (summary.disposition != null || summary.dischargeCondition != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        summary.disposition?.let { disposition ->
                            InfoPill(
                                label = stringResource(R.string.visit_disposition),
                                value = stringResource(DischargeDisposition.fromWire(disposition).labelRes),
                                color = Color(0xFF3949AB),
                                modifier = Modifier.weight(1f)
                            )
                        }
                        summary.dischargeCondition?.let { condition ->
                            InfoPill(
                                label = stringResource(R.string.visit_condition),
                                value = condition.replaceFirstChar { c -> c.uppercase() },
                                color = Color(0xFF00897B),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                summary.medicationReconciliation?.takeIf { it.isNotEmpty() }?.let { meds ->
                    MedicationsSection(meds)
                }

                summary.followUpInstructions?.let {
                    IconSection(icon = "", title = stringResource(R.string.treatment_plan_follow_up), body = it, accentColor = WarningOrange)
                }

                summary.activityRestrictions?.let {
                    IconSection(icon = "", title = stringResource(R.string.visit_activity_restrictions), body = it, accentColor = Color(0xFF0097A7))
                }

                summary.dietInstructions?.let {
                    IconSection(icon = "", title = stringResource(R.string.visit_diet), body = it, accentColor = Color(0xFF43A047))
                }

                summary.woundCareInstructions?.let {
                    IconSection(icon = "", title = stringResource(R.string.visit_wound_care), body = it, accentColor = Color(0xFFE91E63))
                }

                // Warning signs
                summary.warningSigns?.let { warnings ->
                    WarningSection(warnings)
                }

                summary.patientEducationProvided?.let {
                    IconSection(icon = "", title = stringResource(R.string.visit_patient_education), body = it, accentColor = BrandPrimary)
                }

                summary.additionalNotes?.let {
                    IconSection(icon = "", title = stringResource(R.string.additional_notes), body = it, accentColor = Color(0xFF757575))
                }
            }
        }
    }
}

@Composable
private fun CardHeader(summary: DischargeSummaryDto) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalAlignment = Alignment.Top
    ) {
        // Provider avatar
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(BrandPrimary.copy(alpha = 0.12f)),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = (summary.dischargingProviderName?.firstOrNull()?.uppercase() ?: "P"),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = BrandPrimary
            )
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            summary.dischargingProviderName?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            summary.hospitalName?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Column(horizontalAlignment = Alignment.End) {
            summary.dischargeDate?.let {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = BrandSoft
                ) {
                    Text(
                        formatDateShort(it.take(10)),
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = BrandPrimary,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            Spacer(Modifier.height(6.dp))
            val isFinalized = summary.isFinalized == true
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = if (isFinalized) SuccessGreen.copy(alpha = 0.12f) else WarningOrange.copy(alpha = 0.12f)
            ) {
                Text(
                    if (isFinalized) stringResource(R.string.visit_summary_finalized) else stringResource(R.string.visit_summary_draft),
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.5.sp
                    ),
                    color = if (isFinalized) SuccessGreen else WarningOrange
                )
            }
        }
    }
}

@Composable
private fun IconSection(
    @Suppress("UNUSED_PARAMETER") icon: String,
    title: String,
    body: String,
    accentColor: Color
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(
                Modifier
                    .width(4.dp)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(accentColor)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelMedium,
                    color = accentColor,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

@Composable
private fun InfoPill(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(10.dp),
        color = color.copy(alpha = 0.07f)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                text = label.uppercase(),
                style = MaterialTheme.typography.labelSmall.copy(
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp
                ),
                color = color.copy(alpha = 0.7f)
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = color
            )
        }
    }
}

@Composable
private fun MedicationsSection(meds: List<MedicationReconciliationDto>) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text(
                stringResource(R.string.medications),
                style = MaterialTheme.typography.labelMedium,
                color = BrandPrimary,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.weight(1f))
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = BrandPrimary.copy(alpha = 0.12f)
            ) {
                Text(
                    "${meds.size}",
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        fontSize = 10.sp
                    ),
                    color = BrandPrimary
                )
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
        ) {
            Column {
                meds.forEachIndexed { index, med ->
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                med.medicationName ?: stringResource(R.string.medication),
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium)
                            )
                            val details = listOfNotNull(med.dosage, med.frequency)
                                .joinToString(" | ")
                            if (details.isNotEmpty()) {
                                Text(
                                    details,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    if (index < meds.size - 1) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 54.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun WarningSection(warnings: String) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = WarningOrange.copy(alpha = 0.08f),
        border = androidx.compose.foundation.BorderStroke(1.dp, WarningOrange.copy(alpha = 0.2f))
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                Modifier
                    .width(4.dp)
                    .heightIn(min = 44.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(WarningOrange)
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.visit_warning_signs),
                    style = MaterialTheme.typography.labelMedium,
                    color = WarningOrange
                )
                Text(
                    warnings,
                    style = MaterialTheme.typography.bodySmall.copy(lineHeight = 18.sp),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

/** The date, in the app language (it was an English month array). */
private fun formatDateShort(iso: String): String =
    runCatching {
        java.time.LocalDate.parse(iso.take(10)).format(
            java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                .withLocale(java.util.Locale.getDefault())
        )
    }.getOrDefault(iso)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VisitDocumentSheet(id: String, vm: VisitSummariesViewModel, dismiss: () -> Unit) {
    var attempt by remember { mutableIntStateOf(0) }
    var document by remember { mutableStateOf<com.bitnesttechs.hms.patient.core.models.VisitDocumentDto?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(id, attempt) {
        failed = false
        try {
            document = vm.document(id)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
    }
    ModalBottomSheet(onDismissRequest = dismiss) {
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text(stringResource(R.string.visit_document), style = MaterialTheme.typography.titleLarge) }
            if (failed) {
                item {
                    Text(stringResource(R.string.visit_document_error))
                    TextButton(onClick = { attempt++ }) { Text(stringResource(R.string.retry)) }
                }
            } else if (document == null) {
                item { CircularProgressIndicator() }
            }
            document?.let { doc ->
                if (doc.pendingSignature == true) item { Text(stringResource(R.string.patient_summary_pending)) }
                fun section(label: Int, value: String?) {
                    if (!value.isNullOrBlank()) item {
                        Column {
                            Text(stringResource(label), style = MaterialTheme.typography.titleMedium)
                            Text(value)
                        }
                    }
                }
                section(R.string.visit_document_patient, doc.patientName)
                section(R.string.visit_document_birth, doc.patientDateOfBirth)
                section(R.string.visit_document_mrn, doc.patientMrn)
                if (doc.confirmedGroup != null || doc.declaredGroup != null) item {
                    Column {
                        Text(stringResource(R.string.visit_document_blood), style = MaterialTheme.typography.titleMedium)
                        val confirmed = doc.confirmedGroup
                        if (confirmed != null) {
                            Text(confirmed, fontWeight = FontWeight.Bold)
                            Text(listOfNotNull(stringResource(R.string.visit_document_confirmed),
                                doc.patientBloodGroup?.confirmedHospitalName, doc.patientBloodGroup?.confirmedAt).joinToString(" · "))
                            doc.conflictingGroup?.let {
                                Text(stringResource(R.string.visit_document_discrepancy, it), color = MaterialTheme.colorScheme.error)
                            }
                        } else {
                            Text(listOfNotNull(doc.declaredGroup, stringResource(R.string.visit_document_declared)).joinToString(" · "))
                        }
                    }
                }
                section(R.string.visit_document_date, doc.visitDate)
                doc.socialHistory?.let { social ->
                    if (social.tobaccoUse != null || social.alcoholUse != null || !social.occupation.isNullOrBlank()) item {
                        Column {
                            Text(stringResource(R.string.visit_document_social_history), style = MaterialTheme.typography.titleMedium)
                            social.tobaccoUse?.let { Text(stringResource(R.string.visit_document_tobacco) + " · " +
                                stringResource(if (it) R.string.visit_document_yes else R.string.visit_document_no)) }
                            social.alcoholUse?.let { Text(stringResource(R.string.visit_document_alcohol) + " · " +
                                stringResource(if (it) R.string.visit_document_yes else R.string.visit_document_no)) }
                            social.occupation?.let { Text(stringResource(R.string.visit_document_occupation) + " · " + it) }
                        }
                    }
                }
                doc.vitalSigns?.let { vitals -> item { VisitVitalSigns(vitals) } }
                val orders = doc.orderedTests.orEmpty().filter { it.kind == "LAB" || it.kind == "IMAGING" }
                if (orders.isNotEmpty()) {
                    item { Text(stringResource(R.string.visit_document_tests), style = MaterialTheme.typography.titleMedium) }
                    items(orders) { VisitOrderRow(it) }
                    item { Text(stringResource(R.string.visit_document_tests_release_note)) }
                }
                section(R.string.visit_document_hospital, doc.hospitalName)
                section(R.string.visit_document_department, doc.departmentName)
                section(R.string.visit_document_provider, doc.providerName)
                section(R.string.visit_document_signature, listOfNotNull(doc.signedByName, doc.signedAt).joinToString(" · "))
                section(R.string.visit_document_follow_up, listOfNotNull(doc.followUpAppointmentDate, doc.followUpAppointmentTime, doc.followUpDepartmentName, doc.followUpClinicianName).joinToString(" · "))
                section(R.string.visit_document_contact, listOfNotNull(doc.departmentPhone, doc.hospitalPhone).joinToString(" · "))
                section(R.string.visit_document_allergy, doc.allergies?.joinToString("\n") { row ->
                    listOfNotNull(row.allergen, row.reaction, row.severity).joinToString(" · ")
                })
                section(R.string.visit_document_medical, doc.medicalHistory?.joinToString("\n") { row ->
                    listOfNotNull(row.condition, row.status).joinToString(" · ")
                })
                section(R.string.visit_document_surgical, doc.surgicalHistory?.joinToString("\n") { row ->
                    listOfNotNull(row.procedure, row.date).joinToString(" · ")
                })
                section(R.string.visit_document_family, doc.familyHistory?.joinToString("\n") { row ->
                    listOfNotNull(row.relationship, row.condition).joinToString(" · ")
                })
                section(R.string.visit_document_addenda, doc.noteAddenda?.filter { !it.signedAt.isNullOrBlank() }?.joinToString("\n") { row ->
                    listOfNotNull(row.content, row.authorName, row.authorCredentials, row.signedAt).joinToString(" · ")
                })
                section(R.string.visit_document_diagnoses, doc.dischargeDiagnoses?.joinToString("\n"))
                section(R.string.visit_document_chief_complaint, doc.chiefComplaint)
                section(R.string.visit_document_clinical_assessment, doc.clinicalAssessment)
                section(R.string.visit_document_clinical_plan, doc.clinicalPlan)
                section(R.string.visit_document_prescription_summary, doc.prescriptionSummary)
                val groups = doc.medicationGroups()
                if (groups.isNotEmpty()) {
                    item { Text(stringResource(R.string.visit_document_current_medications), style = MaterialTheme.typography.titleMedium) }
                    items(groups) { lines ->
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            for (line in lines) {
                                Text(listOfNotNull(line.name, line.dosage, line.frequency).joinToString(" · "))
                                line.startDate?.let { Text(stringResource(R.string.visit_document_since, it)) }
                                line.prescriberName?.let { Text(stringResource(R.string.visit_document_prescribed_by, it)) }
                            }
                            if (lines.size > 1) Text(stringResource(R.string.visit_document_duplicate_medicine_patient),
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                section(R.string.visit_document_referral_summary, doc.referralSummary)
                section(R.string.visit_document_follow_up_instructions, doc.followUpInstructions)
                section(R.string.visit_document_patient_education_materials, doc.patientEducationMaterials)
            }
        }
    }
}

@Composable
private fun VisitVitalSigns(vitals: com.bitnesttechs.hms.patient.core.models.VisitVitals) {
    val numbers = java.text.NumberFormat.getNumberInstance()
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.visit_document_vitals), style = MaterialTheme.typography.titleMedium)
        if (vitals.flagged == true) Text(stringResource(R.string.visit_document_vitals_flagged))
        vitals.recordedAt?.let { Text(stringResource(R.string.visit_document_recorded_at) + " " + it) }
        if (vitals.systolicBpMmHg != null || vitals.diastolicBpMmHg != null) {
            val pressure = "${vitals.systolicBpMmHg ?: "—"}/${vitals.diastolicBpMmHg ?: "—"} mmHg"
            VisitMeasurement(R.string.visit_document_blood_pressure, pressure,
                vitals.valueFlags?.get("systolicBpMmHg") ?: vitals.valueFlags?.get("diastolicBpMmHg"))
        }
        vitals.heartRateBpm?.let { VisitMeasurement(R.string.visit_document_heart_rate, numbers.format(it) + " /min", vitals.valueFlags?.get("heartRateBpm")) }
        vitals.respiratoryRateBpm?.let { VisitMeasurement(R.string.visit_document_respiratory_rate, numbers.format(it) + " /min", vitals.valueFlags?.get("respiratoryRateBpm")) }
        vitals.temperatureCelsius?.let { VisitMeasurement(R.string.visit_document_temperature, numbers.format(it) + " °C", vitals.valueFlags?.get("temperatureCelsius")) }
        vitals.spo2Percent?.let { VisitMeasurement(R.string.visit_document_spo2, numbers.format(it) + " %", vitals.valueFlags?.get("spo2Percent")) }
        vitals.bloodGlucoseMgDl?.let { VisitMeasurement(R.string.visit_document_glucose, numbers.format(it) + " mg/dL", vitals.valueFlags?.get("bloodGlucoseMgDl")) }
        vitals.weightKg?.let { VisitMeasurement(R.string.visit_document_weight, numbers.format(it) + " kg", vitals.valueFlags?.get("weightKg")) }
        vitals.heightCm?.let { VisitMeasurement(R.string.visit_document_height, numbers.format(it) + " cm", vitals.valueFlags?.get("heightCm")) }
        vitals.bmi?.let { VisitMeasurement(R.string.visit_document_bmi, numbers.format(it) + " kg/m²", vitals.valueFlags?.get("bmi")) }
        vitals.painScore?.let { VisitMeasurement(R.string.visit_document_pain, numbers.format(it) + " /10", vitals.valueFlags?.get("painScore")) }
    }
}

@Composable
private fun VisitMeasurement(label: Int, value: String, flag: String?) {
    val verdict = when (flag) {
        "LOW" -> stringResource(R.string.visit_document_flag_low)
        "HIGH" -> stringResource(R.string.visit_document_flag_high)
        "ABNORMAL" -> stringResource(R.string.visit_document_flag_abnormal)
        else -> null
    }
    Text(listOfNotNull(stringResource(label), value, verdict).joinToString(" · "))
}

private val visitOrderStatuses = mapOf(
    "IMAGING/CANCELLED" to R.string.visit_document_imaging_cancelled,
    "IMAGING/COMPLETED" to R.string.visit_document_imaging_completed,
    "IMAGING/DRAFT" to R.string.visit_document_imaging_draft,
    "IMAGING/IN_PROGRESS" to R.string.visit_document_imaging_in_progress,
    "IMAGING/ORDERED" to R.string.visit_document_imaging_ordered,
    "IMAGING/PENDING_AUTHORIZATION" to R.string.visit_document_imaging_pending_authorization,
    "IMAGING/RESULTS_AVAILABLE" to R.string.visit_document_imaging_results_available,
    "IMAGING/SCHEDULED" to R.string.visit_document_imaging_scheduled,
    "LAB/AWAITING_RELEASE" to R.string.visit_document_lab_awaiting_release,
    "LAB/CANCELLED" to R.string.visit_document_lab_cancelled,
    "LAB/COLLECTED" to R.string.visit_document_lab_collected,
    "LAB/COMPLETED" to R.string.visit_document_lab_completed,
    "LAB/ENTERED_IN_ERROR" to R.string.visit_document_lab_entered_in_error,
    "LAB/IN_PROGRESS" to R.string.visit_document_lab_in_progress,
    "LAB/ORDERED" to R.string.visit_document_lab_ordered,
    "LAB/PENDING" to R.string.visit_document_lab_pending,
    "LAB/RECEIVED" to R.string.visit_document_lab_received,
    "LAB/RESULTED" to R.string.visit_document_lab_resulted,
    "LAB/VERIFIED" to R.string.visit_document_lab_verified,
)

@Composable
private fun VisitOrderRow(order: com.bitnesttechs.hms.patient.core.models.VisitOrder) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(order.name ?: stringResource(R.string.visit_document_not_provided), fontWeight = FontWeight.Bold)
        visitOrderStatuses["${order.kind}/${order.status}"]?.let { Text(stringResource(it)) }
        if (order.kind == "IMAGING") {
            order.impression?.let { Text(it) }
        } else {
            for (result in order.results.orEmpty()) {
                Text(listOfNotNull(result.value, result.unit).joinToString(" "))
                result.referenceRange?.let { Text(stringResource(R.string.visit_document_reference) + " " + it) }
                val flag = when (result.abnormalFlag) {
                    "ABNORMAL_LOW" -> R.string.visit_document_flag_low
                    "ABNORMAL_HIGH" -> R.string.visit_document_flag_high
                    "ABNORMAL" -> R.string.visit_document_flag_abnormal
                    "CRITICAL" -> R.string.visit_document_flag_critical
                    else -> null
                }
                flag?.let { Text(stringResource(it)) }
                if (result.corrected == true) Text(stringResource(R.string.visit_document_corrected))
            }
        }
    }
}
