package com.bitnesttechs.hms.patient.features.messages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.ui.theme.OnBrandMuted
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary
import com.bitnesttechs.hms.patient.ui.theme.BrandSoft
import androidx.compose.ui.platform.LocalConfiguration
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.os.ConfigurationCompat
import com.bitnesttechs.hms.patient.core.time.PatientDates
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessagesScreen(
    onThreadClick: (String) -> Unit,
    openUnread: Boolean = false,
    viewModel: MessagesViewModel = hiltViewModel()
) {
    var query by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    val conversations by viewModel.conversations.collectAsState()
    val careTeamMembers by viewModel.careTeamMembers.collectAsState()
    val loadFailed by viewModel.loadFailed.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val isLoadingCareTeam by viewModel.isLoadingCareTeam.collectAsState()
    var showProviderPicker by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val locale = currentLocale()
    val yesterday = stringResource(R.string.chat_yesterday)

    // Every time the inbox is shown, not once per ViewModel: coming back from
    // a thread must clear the badge that opening it marked read.
    LaunchedEffect(Unit) { viewModel.load() }

    var pendingUnread by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(openUnread) }
    LaunchedEffect(isLoading, conversations) {
        if (pendingUnread && !isLoading) {
            pendingUnread = false
            conversations.firstOrNull { it.unreadCount > 0 }?.let { onThreadClick(it.conversationUserId) }
        }
    }

    // Android 13+: the notification permission is asked for once, on the first
    // visit to Messages (not at cold start), and only when push is configured.
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            viewModel.shouldAskNotificationPermission() &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            viewModel.markNotificationPermissionAsked()
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.messages)) },
                actions = {
                    IconButton(onClick = viewModel::load, enabled = !isLoading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.refresh), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BrandPrimary,
                    titleContentColor = Color.White)
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = {
                    viewModel.loadCareTeam()
                    showProviderPicker = true
                },
                containerColor = BrandPrimary
            ) {
                Icon(Icons.Default.Edit, stringResource(R.string.new_message), tint = Color.White)
            }
        }
    ) { padding ->
        if (loadFailed) {
            Column(Modifier.padding(padding).padding(16.dp)) {
                Text(stringResource(R.string.error_generic))
                TextButton(onClick = viewModel::load) { Text(stringResource(R.string.retry)) }
            }
            return@Scaffold
        }
        if (isLoading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = BrandPrimary)
            }
            return@Scaffold
        }
        if (conversations.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Message, null, Modifier.size(64.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.no_messages), style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(12.dp))
                    FilledTonalButton(onClick = {
                        viewModel.loadCareTeam()
                        showProviderPicker = true
                    }) {
                        Icon(Icons.Default.Edit, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.message_provider))
                    }
                }
            }
        } else {
            LazyColumn(Modifier.fillMaxSize().padding(padding)) {
                item {
                    OutlinedTextField(
                        value = query, onValueChange = { query = it }, singleLine = true,
                        label = { Text(stringResource(R.string.search_conversations)) },
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    )
                }
                items(conversations.filter { it.matchesQuery(query) }) { convo ->
                    ListItem(
                        headlineContent = {
                            Text(convo.conversationUserName, fontWeight = FontWeight.Medium)
                        },
                        supportingContent = convo.lastMessageContent?.let {
                            { Text(it, maxLines = 1) }
                        },
                        leadingContent = {
                            Box(
                                Modifier.size(44.dp).clip(CircleShape).background(BrandSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(Icons.Default.Person, null, tint = BrandPrimary)
                            }
                        },
                        trailingContent = {
                            Column(horizontalAlignment = Alignment.End) {
                                ChatTime.inboxLabel(convo.lastMessageTimestamp, PatientDates.now(), locale, yesterday)?.let {
                                    Text(it, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (convo.unreadCount > 0) {
                                    Spacer(Modifier.height(4.dp))
                                    Badge { Text(convo.unreadCount.toString()) }
                                }
                            }
                        },
                        modifier = Modifier.clickable {
                            onThreadClick(convo.conversationUserId)
                        }
                    )
                    HorizontalDivider()
                }
            }
        }
    }

    if (showProviderPicker) {
        ModalBottomSheet(onDismissRequest = { showProviderPicker = false }) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    stringResource(R.string.select_provider),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(bottom = 12.dp)
                )
                if (careTeamMembers.isEmpty()) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        if (isLoadingCareTeam) {
                            CircularProgressIndicator(color = BrandPrimary)
                        } else {
                            Text(stringResource(R.string.no_providers_found), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    careTeamMembers.forEach { member ->
                        ListItem(
                            headlineContent = {
                                Text(member.name.ifBlank { stringResource(R.string.provider_fallback) }, fontWeight = FontWeight.Medium)
                            },
                            supportingContent = member.hospitalName?.takeIf { it.isNotBlank() }?.let { { Text(it) } },
                            leadingContent = {
                                Box(
                                    Modifier.size(40.dp).clip(CircleShape).background(BrandSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Default.Person, null, tint = BrandPrimary)
                                }
                            },
                            modifier = Modifier.clickable {
                                showProviderPicker = false
                                onThreadClick(member.userId)
                            }
                        )
                        HorizontalDivider()
                    }
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MessageThreadScreen(
    threadId: String,
    onBack: () -> Unit,
    viewModel: MessageThreadViewModel = hiltViewModel()
) {
    val messages by viewModel.messages.collectAsState()
    val loadFailed by viewModel.loadFailed.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val pending by viewModel.pending.collectAsState()
    val uploading by viewModel.uploading.collectAsState()
    val failed by viewModel.sendFailed.collectAsState()
    val isSending by viewModel.isSending.collectAsState()
    var recording by remember(threadId) { mutableStateOf(false) }
    var inputText by remember { mutableStateOf("") }
    val listState = rememberLazyListState()
    val locale = currentLocale()
    val context = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.attachPhoto(context.contentResolver, uri)
    }
    val attachmentFiles by viewModel.attachmentFiles.collectAsState()
    val failedAttachments by viewModel.failedAttachments.collectAsState()
    val playingAudioId by viewModel.playingAudioId.collectAsState()
    var fullScreenPhoto by remember { mutableStateOf<java.io.File?>(null) }

    fullScreenPhoto?.let { photo -> FullScreenPhoto(photo) { fullScreenPhoto = null } }
    // A voice note stops when the thread is left, not when it ends on its own.
    DisposableEffect(Unit) { onDispose { viewModel.stopAudio() } }

    LaunchedEffect(threadId) { viewModel.loadThread(threadId) }
    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.size - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.messages)) },
                actions = {
                    IconButton(onClick = { viewModel.loadThread(threadId) }, enabled = !isLoading) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.refresh), tint = Color.White)
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Default.ArrowBack, stringResource(R.string.back), tint = Color.White)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = BrandPrimary,
                    titleContentColor = Color.White)
            )
        },
        bottomBar = {
            Surface(
                modifier = Modifier.imePadding(),
                shadowElevation = 4.dp
            ) {
                Column {
                    if (failed) Text(stringResource(R.string.chat_attachment_failed))
                    pending.forEachIndexed { index, item ->
                        TextButton(onClick = { viewModel.removeAttachment(item) }, enabled = !isSending) {
                            Text(stringResource(R.string.chat_remove_attachment, index + 1))
                        }
                    }
                    TextButton(onClick = { picker.launch(arrayOf("image/jpeg", "image/png", "image/webp")) },
                        enabled = !recording && !uploading && !isSending && pending.size < 4) {
                        Text(stringResource(R.string.chat_attach_photo))
                    }
                    ChatVoiceButton(enabled = !uploading && !isSending && pending.size < 4,
                        onRecording = { recording = it }, onMemo = viewModel::attachVoice,
                        onFailure = { viewModel.sendFailed.value = true })
                    if (uploading) LinearProgressIndicator()
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedTextField(
                            value = inputText,
                            enabled = !isSending,
                            onValueChange = { inputText = it },
                            placeholder = { Text(stringResource(R.string.type_message)) },
                            modifier = Modifier.weight(1f),
                            maxLines = 4,
                            shape = RoundedCornerShape(24.dp)
                        )
                        Spacer(Modifier.width(8.dp))
                        IconButton(
                            onClick = {
                                viewModel.sendMessage(inputText) { inputText = "" }
                            },
                            enabled = (inputText.isNotBlank() || pending.isNotEmpty()) && !isSending && !uploading && !recording
                        ) {
                            if (isSending) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Send, null, tint = BrandPrimary)
                        }
                    }
                }
            }
        }
    ) { padding ->
        if (loadFailed) {
            Column(Modifier.padding(padding).padding(16.dp)) {
                Text(stringResource(R.string.error_generic))
                TextButton(onClick = { viewModel.loadThread(threadId) }) { Text(stringResource(R.string.retry)) }
            }
            return@Scaffold
        }
        if (isLoading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = BrandPrimary)
            }
            return@Scaffold
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages) { msg ->
                val isMine = msg.senderId == viewModel.currentUserId
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isMine) Arrangement.End else Arrangement.Start
                ) {
                    Surface(
                        shape = RoundedCornerShape(
                            topStart = 16.dp, topEnd = 16.dp,
                            bottomStart = if (isMine) 16.dp else 4.dp,
                            bottomEnd = if (isMine) 4.dp else 16.dp
                        ),
                        color = if (isMine) BrandPrimary else MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.widthIn(max = 280.dp)
                    ) {
                        Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            // Attachment-only messages are legal: a wound photo or a
                            // voice note may come with no text at all.
                            msg.attachmentList.forEach { attachment ->
                                ChatAttachmentView(
                                    attachment = attachment,
                                    isMine = isMine,
                                    file = attachmentFiles[attachment.id],
                                    failed = attachment.id in failedAttachments,
                                    playing = playingAudioId == attachment.id,
                                    onFetch = { viewModel.fetchAttachment(attachment) },
                                    onToggleAudio = { viewModel.toggleAudio(attachment) },
                                    onOpenPhoto = { fullScreenPhoto = it },
                                    onOpenFile = { viewModel.fetchAttachment(attachment) { file -> openAttachmentFile(context, file, attachment) } }
                                )
                            }
                            msg.text?.let { text ->
                                Text(
                                    text,
                                    color = if (isMine) Color.White else MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            ChatTime.bubbleLabel(msg.timestamp, PatientDates.now(), locale)?.let { sentAt -> Text(
                                sentAt,
                                color = if (isMine) OnBrandMuted
                                       else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.align(Alignment.End)
                            ) }
                        }
                    }
                }
            }
        }
    }
}

/** The app language's locale, as applied to this activity's configuration. */
@Composable
private fun currentLocale(): Locale =
    ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()

private fun com.bitnesttechs.hms.patient.core.models.ChatConversationDto.matchesQuery(query: String): Boolean {
    val term = query.trim()
    val normalizedName = java.text.Normalizer.normalize(conversationUserName, java.text.Normalizer.Form.NFD)
    val normalizedTerm = java.text.Normalizer.normalize(term, java.text.Normalizer.Form.NFD)
    val marks = Regex("\\p{M}+")
    return normalizedName.replace(marks, "").contains(normalizedTerm.replace(marks, ""), ignoreCase = true) ||
        lastMessageContent.orEmpty().contains(term, ignoreCase = true)
}
