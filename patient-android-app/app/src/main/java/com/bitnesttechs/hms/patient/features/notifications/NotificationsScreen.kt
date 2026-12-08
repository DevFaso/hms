package com.bitnesttechs.hms.patient.features.notifications

import com.bitnesttechs.hms.patient.features.messages.ChatTime
import com.bitnesttechs.hms.patient.core.time.PatientDates
import com.bitnesttechs.hms.patient.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.core.models.NotificationDto
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotificationsScreen(onBack: () -> Unit = {}, onNavigate: (String) -> Unit, viewModel: NotificationsViewModel = hiltViewModel()) {
    val notifications by viewModel.notifications.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val unreadCount by viewModel.unreadCount.collectAsState()
    val unreadOnly by viewModel.unreadOnly.collectAsState()
    val loadFailed by viewModel.loadFailed.collectAsState()
    var selectedNotification by remember { mutableStateOf<NotificationDto?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.notifications)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, contentDescription = stringResource(R.string.back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BrandPrimary, titleContentColor = Color.White
                ),
                actions = {
                    if (unreadCount > 0L) {
                        TextButton(onClick = { viewModel.markAllRead() }) {
                            Text(stringResource(R.string.mark_all_read), color = Color.White,
                                style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            FilterChip(
                selected = unreadOnly,
                onClick = { viewModel.selectUnreadOnly(!unreadOnly) },
                label = { Text(stringResource(R.string.notifications_unread_only)) },
                modifier = Modifier.padding(horizontal = 16.dp)
            )
            if (isLoading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = BrandPrimary)
                }
                return@Column
            }

            if (loadFailed) {
                Text(stringResource(R.string.error_generic))
                TextButton(onClick = viewModel::load) { Text(stringResource(R.string.retry)) }
                return@Column
            }

            if (notifications.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Notifications, null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(stringResource(R.string.no_notifications), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                return@Column
            }

            LazyColumn(Modifier.fillMaxSize()) {
                items(notifications) { notif ->
                    NotificationRow(notif, onTap = {
                        if (!notif.isRead) viewModel.markRead(notif.id)
                        val destination = notificationDestination(notif.type)
                        if (destination == null) selectedNotification = notif else onNavigate(destination)
                    })
                    HorizontalDivider()
                }
            }
        }
    }

    // ── Notification detail dialog ────────────────────────────────────────────
    selectedNotification?.let { notif ->
        AlertDialog(
            onDismissRequest = { selectedNotification = null },
            icon = {
                Icon(
                    imageVector = notificationIcon(notif.type),
                    contentDescription = null,
                    tint = BrandPrimary,
                    modifier = Modifier.size(28.dp)
                )
            },
            title = { Text(stringResource(notif.titleRes), fontWeight = FontWeight.SemiBold) },
            text = {
                Column {
                    Text(notif.message, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        ChatTime.bubbleLabel(notif.createdAt, PatientDates.now(), java.util.Locale.getDefault()) ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { selectedNotification = null }) {
                    Text(stringResource(R.string.close))
                }
            }
        )
    }
}

@Composable
private fun NotificationRow(notif: NotificationDto, onTap: () -> Unit) {
    // An unread row is the theme's primary container with ITS content colour.
    // It used to be a fixed light tint under the theme's own text colour:
    // white on pale blue-green in the dark theme, which nobody could read.
    // Roles come in pairs, so the row is legible in both themes.
    val scheme = MaterialTheme.colorScheme
    val background = if (notif.isRead) scheme.surface else scheme.primaryContainer
    val content = if (notif.isRead) scheme.onSurface else scheme.onPrimaryContainer
    val secondary = if (notif.isRead) scheme.onSurfaceVariant else scheme.onPrimaryContainer

    Surface(color = background, contentColor = content) {
        Row(
            Modifier
                .clickable { onTap() }
                .padding(16.dp)
                .fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = if (notif.isRead) scheme.surfaceVariant else scheme.primary,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = notificationIcon(notif.type),
                        contentDescription = null,
                        tint = if (notif.isRead) scheme.onSurfaceVariant else scheme.onPrimary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(notif.titleRes), style = MaterialTheme.typography.bodyMedium, color = content,
                    fontWeight = if (!notif.isRead) FontWeight.SemiBold else FontWeight.Normal)
                Spacer(Modifier.height(2.dp))
                // The whole message: a tap opens the screen the notification is
                // about, not the notification, so a sentence cut at two lines
                // ("… transmise à la") could not be read anywhere.
                Text(notif.message, style = MaterialTheme.typography.bodySmall, color = secondary)
                Spacer(Modifier.height(4.dp))
                Text(PatientDates.dateTime(notif.createdAt), style = MaterialTheme.typography.labelSmall,
                    color = secondary)
            }
            if (!notif.isRead) {
                Box(Modifier.size(8.dp).padding(top = 6.dp)) {
                    Surface(shape = RoundedCornerShape(50), color = scheme.primary,
                        modifier = Modifier.size(8.dp)) {}
                }
            }
        }
    }
}

internal fun notificationDestination(type: String?): String? = when (type) {
    "CHAT_MESSAGE" -> "notification_messages"
    "LAB_RESULT" -> "lab_results"
    "APPOINTMENT_REMINDER", "PRENATAL_REMINDER" -> "tab_appointments"
    "MEDICATION_REFILL", "PHARMACY_EVENT" -> "medications"
    "DISCHARGE_SUMMARY" -> "visit_summaries"
    "BREAK_GLASS_OPT_OUT_OVERRIDE" -> "sharing_privacy"
    else -> null
}

/** By the types the API sends: the old keys ("LAB", "MESSAGE") matched none of them. */
private fun notificationIcon(type: String?) = when (type?.uppercase()) {
    "APPOINTMENT_REMINDER", "PRENATAL_REMINDER" -> Icons.Default.CalendarToday
    "LAB_RESULT" -> Icons.Default.Science
    "MEDICATION_REFILL", "PHARMACY_EVENT" -> Icons.Default.Medication
    "CHAT_MESSAGE", "ADMIN_MESSAGE" -> Icons.Default.Chat
    else -> Icons.Default.Notifications
}
