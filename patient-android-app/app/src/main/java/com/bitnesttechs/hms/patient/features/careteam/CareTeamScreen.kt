package com.bitnesttechs.hms.patient.features.careteam

import android.content.Intent
import com.bitnesttechs.hms.patient.core.time.PatientDates
import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.locale.LocaleHelper
import com.bitnesttechs.hms.patient.core.models.CareTeamMemberDto
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary
import com.bitnesttechs.hms.patient.ui.theme.BrandSoft

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CareTeamScreen(onBack: () -> Unit = {}, viewModel: CareTeamViewModel = hiltViewModel()) {
    val careTeam by viewModel.careTeam.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val context = LocalContext.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.care_team)) },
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
        if (isLoading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = BrandPrimary)
            }
            return@Scaffold
        }

        LazyColumn(
            Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Primary physician
            careTeam?.primaryPhysician?.let { primary ->
                val primaryName = primary.displayName(context)
                item {
                    Text(stringResource(R.string.primary_physician), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                }
                item {
                    Card(
                        shape = RoundedCornerShape(16.dp),
                        elevation = CardDefaults.cardElevation(2.dp),
                        // The container and its content colour as a pair: the fixed light
                        // tint under the theme's text was white on pale in the dark theme.
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    ) {
                        Row(
                            Modifier.padding(16.dp).fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Surface(
                                shape = CircleShape,
                                color = BrandPrimary,
                                modifier = Modifier.size(52.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Text(
                                        primaryName.take(1).uppercase(),
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            }
                            Column(Modifier.weight(1f)) {
                                Text(primaryName, fontWeight = FontWeight.Bold)
                                Text(primary.subtitle(context),
                                    style = MaterialTheme.typography.bodySmall)
                                primary.startDate?.let {
                                    Text(stringResource(R.string.since_date, PatientDates.date(it)), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                            primary.phone?.let { phone ->
                                IconButton(onClick = {
                                    context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                                }) {
                                    Icon(Icons.Default.Phone, stringResource(R.string.call), tint = MaterialTheme.colorScheme.onPrimaryContainer)
                                }
                            }
                        }
                    }
                }
            }

            // Other members
            val members = careTeam?.members?.filter { it.id != careTeam?.primaryPhysician?.id }
            if (!members.isNullOrEmpty()) {
                item {
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(R.string.care_team_members), style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold)
                }
                items(members) { member ->
                    CareTeamMemberRow(member) { phone ->
                        context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$phone")))
                    }
                }
            }

            val hasCareTeam = careTeam?.primaryPhysician != null || !members.isNullOrEmpty()
            if (!hasCareTeam && !isLoading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Groups, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.height(8.dp))
                            Text(error ?: context.getString(R.string.no_primary_care_provider),
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun CareTeamMemberRow(member: CareTeamMemberDto, onCallPhone: (String) -> Unit) {
    val context = LocalContext.current
    val name = member.displayName(context)
    Card(shape = RoundedCornerShape(12.dp), elevation = CardDefaults.cardElevation(1.dp)) {
        Row(
            Modifier.padding(12.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                modifier = Modifier.size(44.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(name.take(1).uppercase(), fontWeight = FontWeight.Bold,
                        color = BrandPrimary)
                }
            }
            Column(Modifier.weight(1f)) {
                Text(name, fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium)
                Text(member.subtitle(context),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LocaleHelper.translateProviderDescriptor(context, member.department)?.let {
                    Text(it, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            member.phone?.let { phone ->
                IconButton(onClick = { onCallPhone(phone) }) {
                    Icon(Icons.Default.Phone, stringResource(R.string.call), tint = BrandPrimary, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

private fun CareTeamMemberDto.displayName(context: Context): String =
    name.takeIf { it.isNotBlank() } ?: doctorDisplay?.takeIf { it.isNotBlank() } ?: context.getString(R.string.provider_fallback)

private fun CareTeamMemberDto.subtitle(context: Context): String =
    listOfNotNull(
        LocaleHelper.translateProviderDescriptor(context, role),
        LocaleHelper.translateProviderDescriptor(context, specialty),
        LocaleHelper.translateProviderDescriptor(context, department),
        hospitalName
    ).filter { it.isNotBlank() }.joinToString(" · ")
        .ifBlank { context.getString(R.string.care_team_member) }
