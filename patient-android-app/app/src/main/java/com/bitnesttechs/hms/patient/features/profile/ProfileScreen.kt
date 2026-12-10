package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.features.account.PrivacyPolicyLink
import com.bitnesttechs.hms.patient.core.time.PatientDates
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.bitnesttechs.hms.patient.BuildConfig
import com.bitnesttechs.hms.patient.R
import com.bitnesttechs.hms.patient.core.locale.LocaleHelper
import com.bitnesttechs.hms.patient.core.models.PatientProfileDto
import com.bitnesttechs.hms.patient.core.models.PatientProfileUpdateDto
import com.bitnesttechs.hms.patient.ui.theme.BrandPrimary
import com.bitnesttechs.hms.patient.ui.theme.BrandSoft

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProfileScreen(
    navController: NavController? = null,
    viewModel: ProfileViewModel = hiltViewModel(),
    onLogout: () -> Unit
) {
    val profile by viewModel.profile.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val loggedOut by viewModel.loggedOut.collectAsState()
    val photoBusy by viewModel.photoBusy.collectAsState()
    val profileImageUrl by viewModel.profileImageUrl.collectAsState()
    var showLogoutDialog by remember { mutableStateOf(false) }
    var isEditing by remember { mutableStateOf(false) }
    var showLanguageDialog by remember { mutableStateOf(false) }
    val context = LocalContext.current

    // Android system photo picker (no READ_MEDIA_IMAGES permission needed)
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri: Uri? ->
        uri?.let { viewModel.uploadPhoto(context, it) }
    }

    // Editable fields
    var editPhone by remember(profile) { mutableStateOf(profile?.phoneNumberPrimary ?: "") }
    var editEmail by remember(profile) { mutableStateOf(profile?.email ?: "") }
    var editAddress by remember(profile) { mutableStateOf(profile?.addressLine1 ?: "") }
    var editCity by remember(profile) { mutableStateOf(profile?.city ?: "") }
    var editEmergencyName by remember(profile) { mutableStateOf(profile?.emergencyContactName ?: "") }
    var editEmergencyPhone by remember(profile) { mutableStateOf(profile?.emergencyContactPhone ?: "") }
    var editPhoneSecondary by remember(profile) { mutableStateOf(profile?.phoneNumberSecondary.orEmpty()) }
    var editAddress2 by remember(profile) { mutableStateOf(profile?.addressLine2.orEmpty()) }
    var editState by remember(profile) { mutableStateOf(profile?.state.orEmpty()) }
    var editZip by remember(profile) { mutableStateOf(profile?.zipCode.orEmpty()) }
    var editCountry by remember(profile) { mutableStateOf(profile?.country.orEmpty()) }
    var editEthnicity by remember(profile) { mutableStateOf(profile?.ethnicity.orEmpty()) }
    var editRelationship by remember(profile) { mutableStateOf(profile?.emergencyContactRelationship.orEmpty()) }
    var editPharmacy by remember(profile) { mutableStateOf(profile?.preferredPharmacy ?: "") }

    val saveResult by viewModel.saveResult.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(saveResult) {
        saveResult?.let { snackbar.showSnackbar(it); viewModel.clearSaveResult() }
    }

    // An SSO sign-out also ends the Keycloak browser session (end-session
    // endpoint), then leaves whatever it returned with; a password one leaves at once.
    val keycloakEndSession by viewModel.keycloakEndSession.collectAsState()
    val endSessionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { onLogout() }
    LaunchedEffect(loggedOut) {
        if (!loggedOut) return@LaunchedEffect
        val endSession = keycloakEndSession
        if (endSession == null || runCatching { endSessionLauncher.launch(endSession) }.isFailure) onLogout()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        containerColor = Color(0xFFF5F7FA),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.profile)) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = BrandPrimary, titleContentColor = Color.White
                ),
                actions = {
                    IconButton(onClick = {
                        if (isEditing) {
                            viewModel.updateProfile(
                                PatientProfileUpdateDto(
                                    phoneNumberPrimary = editPhone.takeUnless { it == profile?.phoneNumberPrimary.orEmpty() },
                                    email = editEmail.takeUnless { it == profile?.email.orEmpty() },
                                    addressLine1 = editAddress.takeUnless { it == profile?.addressLine1.orEmpty() },
                                    city = editCity.takeUnless { it == profile?.city.orEmpty() },
                                    emergencyContactName = editEmergencyName.takeUnless { it == profile?.emergencyContactName.orEmpty() },
                                    emergencyContactPhone = editEmergencyPhone.takeUnless { it == profile?.emergencyContactPhone.orEmpty() },
                                    phoneNumberSecondary = editPhoneSecondary.takeUnless { it == profile?.phoneNumberSecondary.orEmpty() },
                                    addressLine2 = editAddress2.takeUnless { it == profile?.addressLine2.orEmpty() },
                                    state = editState.takeUnless { it == profile?.state.orEmpty() },
                                    zipCode = editZip.takeUnless { it == profile?.zipCode.orEmpty() },
                                    country = editCountry.takeUnless { it == profile?.country.orEmpty() },
                                    ethnicity = editEthnicity.takeUnless { it == profile?.ethnicity.orEmpty() },
                                    emergencyContactRelationship = editRelationship.takeUnless { it == profile?.emergencyContactRelationship.orEmpty() },
                                    preferredPharmacy = editPharmacy.takeUnless { it == profile?.preferredPharmacy.orEmpty() }
                                )
                            )
                            isEditing = false
                        } else {
                            isEditing = true
                        }
                    }) {
                        Icon(
                            if (isEditing) Icons.Default.Check else Icons.Default.Edit,
                            null, tint = Color.White
                        )
                    }
                }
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
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Avatar + name header
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.White, contentColor = Color(0xFF1C1B1F)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(
                            modifier = Modifier.size(96.dp),
                            contentAlignment = Alignment.BottomEnd
                        ) {
                            val imageUrl = profileImageUrl
                            if (!imageUrl.isNullOrBlank()) {
                                // Derived from the build's own API base URL. This
                                // was hard-coded to api.dev.e-keneya.com, which has
                                // no DNS record, so the avatar failed to load in
                                // every build type including release.
                                val origin = BuildConfig.API_BASE_URL.removeSuffix("/api")
                                val fullUrl = if (imageUrl.startsWith("http")) imageUrl
                                    else "$origin$imageUrl"
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(fullUrl)
                                        .crossfade(true)
                                        .build(),
                                    contentDescription = stringResource(R.string.profile_photo),
                                    modifier = Modifier
                                        .size(96.dp)
                                        .clip(CircleShape)
                                        .clickable(enabled = !photoBusy) { photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                    contentScale = ContentScale.Crop
                                )
                            } else {
                                Surface(
                                    shape = CircleShape,
                                    color = BrandPrimary,
                                    modifier = Modifier
                                        .size(96.dp)
                                        .clickable(enabled = !photoBusy) { photoPickerLauncher.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Text(
                                            profile?.fullName?.take(1)?.uppercase() ?: "P",
                                            color = Color.White,
                                            style = MaterialTheme.typography.headlineLarge,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                            // Camera badge
                            Surface(
                                shape = CircleShape,
                                color = BrandPrimary,
                                shadowElevation = 4.dp,
                                modifier = Modifier.size(32.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.CameraAlt, stringResource(R.string.change_photo),
                                        tint = Color.White,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                        if (!profileImageUrl.isNullOrBlank()) {
                            TextButton(onClick = viewModel::removePhoto, enabled = !photoBusy) {
                                Text(stringResource(R.string.avatar_remove))
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            profile?.fullName ?: "—",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        profile?.let { p ->
                            (p.mrn ?: p.medicalRecordNumber)?.let {
                                Spacer(Modifier.height(4.dp))
                                Surface(
                                    shape = RoundedCornerShape(20.dp),
                                    color = BrandSoft
                                ) {
                                    Text(
                                        stringResource(R.string.mrn_prefix, it),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = BrandPrimary,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Personal information
            item { ProfileSection(stringResource(R.string.personal_information)) }
            item {
                ProfileCard {
                    profile?.let { p ->
                        p.dateOfBirth?.let { ProfileRow(Icons.Default.Cake, stringResource(R.string.date_of_birth), PatientDates.date(it)) }
                        p.gender?.let { ProfileRow(Icons.Default.Person, stringResource(R.string.gender), it) }
                        if (isEditing) {
                            EditableProfileRow(Icons.Default.Phone, stringResource(R.string.phone), editPhone) { editPhone = it }
                            EditableProfileRow(Icons.Default.Email, stringResource(R.string.email), editEmail) { editEmail = it }
                            EditableProfileRow(Icons.Default.Home, stringResource(R.string.address), editAddress) { editAddress = it }
                            EditableProfileRow(Icons.Default.Phone, stringResource(R.string.secondary_phone), editPhoneSecondary) { editPhoneSecondary = it }
                            EditableProfileRow(Icons.Default.Home, stringResource(R.string.address_line_2), editAddress2) { editAddress2 = it }
                            EditableProfileRow(Icons.Default.Home, stringResource(R.string.zip_code), editZip) { editZip = it }
                            EditableProfileRow(Icons.Default.Person, stringResource(R.string.patient_ethnicity), editEthnicity) { editEthnicity = it }
                            EditableProfileRow(Icons.Default.LocationCity, stringResource(R.string.country), editCountry) { editCountry = it }
                            EditableProfileRow(Icons.Default.LocationCity, stringResource(R.string.state_region), editState) { editState = it }
                            EditableProfileRow(Icons.Default.LocationCity, stringResource(R.string.city), editCity) { editCity = it }
                        } else {
                            p.phone?.let { ProfileRow(Icons.Default.Phone, stringResource(R.string.phone), it) }
                            p.email?.let { ProfileRow(Icons.Default.Email, stringResource(R.string.email), it) }
                            p.ethnicity?.takeIf { it.isNotBlank() }?.let { ProfileRow(Icons.Default.Person, stringResource(R.string.patient_ethnicity), it) }
                            p.phoneNumberSecondary?.takeIf { it.isNotBlank() }?.let { ProfileRow(Icons.Default.Phone, stringResource(R.string.secondary_phone), it) }
                            p.address?.let { ProfileRow(Icons.Default.Home, stringResource(R.string.address), it) }
                        }
                    } ?: Text(stringResource(R.string.no_profile_data), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            // Medical info
            item { ProfileSection(stringResource(R.string.medical_information)) }
            item {
                ProfileCard {
                    profile?.let { com.bitnesttechs.hms.patient.features.healthrecords.RecordIdentity(it) }
                    profile?.allergiesList?.takeIf { it.isNotEmpty() }?.let {
                        ProfileRow(Icons.Default.Warning, stringResource(R.string.allergies), it.joinToString(", "))
                    }
                }
            }

            // Emergency contact
            item { ProfileSection(stringResource(R.string.emergency_contact)) }
            item {
                ProfileCard {
                    if (isEditing) {
                        EditableProfileRow(Icons.Default.ContactPhone, stringResource(R.string.relationship), editRelationship) { editRelationship = it }
                        EditableProfileRow(Icons.Default.ContactPhone, stringResource(R.string.name_label), editEmergencyName) { editEmergencyName = it }
                        EditableProfileRow(Icons.Default.Phone, stringResource(R.string.phone), editEmergencyPhone) { editEmergencyPhone = it }
                    } else {
                        profile?.emergencyContactName?.let {
                            ProfileRow(Icons.Default.ContactPhone, stringResource(R.string.name_label), it)
                        }
                        profile?.emergencyContactPhone?.let {
                            ProfileRow(Icons.Default.Phone, stringResource(R.string.phone), it)
                        }
                        profile?.emergencyContactRelationship?.takeIf { it.isNotBlank() }?.let {
                            ProfileRow(Icons.Default.ContactPhone, stringResource(R.string.relationship), it)
                        }
                        if (profile?.emergencyContactName == null && profile?.emergencyContactPhone == null && profile?.emergencyContactRelationship.isNullOrBlank()) {
                            Text(stringResource(R.string.not_set), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // Preferred Pharmacy
            item { ProfileSection(stringResource(R.string.pharmacy)) }
            item {
                ProfileCard {
                    if (isEditing) {
                        EditableProfileRow(Icons.Default.LocalPharmacy, stringResource(R.string.preferred_pharmacy), editPharmacy) { editPharmacy = it }
                    } else {
                        profile?.preferredPharmacy?.let {
                            ProfileRow(Icons.Default.LocalPharmacy, stringResource(R.string.preferred_pharmacy), it)
                        } ?: run {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = BrandSoft,
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.LocalPharmacy, null, tint = BrandPrimary, modifier = Modifier.size(18.dp))
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.preferred_pharmacy), style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(stringResource(R.string.not_set), style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                FilledTonalButton(onClick = { isEditing = true }) {
                                    Text(stringResource(R.string.set_label), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            // Language
            item { PrivacyPolicyLink() }
            item { ProfileSection(stringResource(R.string.language)) }
            item {
                ProfileCard {
                    val currentLang = LocaleHelper.getLanguage(context)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showLanguageDialog = true }
                    ) {
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = BrandSoft,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Language, null, tint = BrandPrimary, modifier = Modifier.size(18.dp))
                            }
                        }
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.language), style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(LocaleHelper.getDisplayName(currentLang), style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium)
                        }
                        Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            item {
                TextButton(onClick = { navController?.navigate("recovery_contacts") }) {
                    Text(stringResource(R.string.recovery_contacts_title))
                }
            }

            item {
                ProfileCard {
                    TextButton(onClick = { navController?.navigate("account_phone") }) {
                        Text(stringResource(R.string.account_phone_title))
                    }
                }
            }

            item {
                ProfileCard {
                    TextButton(onClick = { navController?.navigate("account_activity") }) {
                        Text(stringResource(R.string.account_activity))
                    }
                }
            }

            item {
                ProfileCard {
                    TextButton(onClick = { navController?.navigate("account_identity") }) {
                        Text(stringResource(R.string.account_identity_title))
                    }
                }
            }

            // Password (an SSO account's password lives in Keycloak, not here)
            if (viewModel.canChangePassword) {
                item {
                    LoginPreferencesCard(
                        verifyEmail = { navController?.navigate("verify_current_email") }
                    )
                }
                item { ProfileSection(stringResource(R.string.password_label)) }
                item {
                    TextButton(onClick = { navController?.navigate("change_account_email") }) {
                        Text(stringResource(R.string.account_email_title))
                    }
                }
                item {
                    TextButton(onClick = { navController?.navigate("authenticator") }) {
                        Text(stringResource(R.string.authenticator_title))
                    }
                }
                item {
                    ProfileCard {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { navController?.navigate("change_password") }
                        ) {
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = BrandSoft,
                                modifier = Modifier.size(36.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Lock, null, tint = BrandPrimary, modifier = Modifier.size(18.dp))
                                }
                            }
                            Text(
                                stringResource(R.string.change_password_title),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f)
                            )
                            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            // Logout
            item {
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = { showLogoutDialog = true },
                    modifier = Modifier.fillMaxWidth().height(52.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    border = ButtonDefaults.outlinedButtonBorder(enabled = true).copy(
                        width = 1.5.dp
                    )
                ) {
                    Icon(Icons.Default.Logout, null)
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.sign_out), fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showLogoutDialog) {
        AlertDialog(
            onDismissRequest = { showLogoutDialog = false },
            title = { Text(stringResource(R.string.sign_out)) },
            text = { Text(stringResource(R.string.sign_out_confirm)) },
            confirmButton = {
                TextButton(onClick = { showLogoutDialog = false; viewModel.logout() },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)) {
                    Text(stringResource(R.string.sign_out))
                }
            },
            dismissButton = {
                TextButton(onClick = { showLogoutDialog = false }) { Text(stringResource(R.string.cancel)) }
            }
        )
    }

    if (showLanguageDialog) {
        AlertDialog(
            onDismissRequest = { showLanguageDialog = false },
            title = { Text(stringResource(R.string.select_language)) },
            text = {
                Column {
                    LocaleHelper.supportedLanguages.forEach { langCode ->
                        val isSelected = langCode == LocaleHelper.getLanguage(context)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    LocaleHelper.setLanguage(context, langCode)
                                    viewModel.onLanguageChanged()
                                    showLanguageDialog = false
                                    // Recreate activity to apply locale
                                    (context as? android.app.Activity)?.recreate()
                                }
                                .padding(vertical = 12.dp, horizontal = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = null
                            )
                            Text(
                                LocaleHelper.getDisplayName(langCode),
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLanguageDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            }
        )
    }
}

@Composable
private fun ProfileSection(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = BrandPrimary,
        modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun ProfileCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White, contentColor = Color(0xFF1C1B1F)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            Modifier.padding(horizontal = 20.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            content()
        }
    }
}

@Composable
private fun ProfileRow(icon: ImageVector, label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = BrandSoft,
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = BrandPrimary, modifier = Modifier.size(18.dp))
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                value,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun EditableProfileRow(icon: ImageVector, label: String, value: String, onValueChange: (String) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = BrandSoft,
            modifier = Modifier.size(36.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = BrandPrimary, modifier = Modifier.size(18.dp))
            }
        }
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            modifier = Modifier.weight(1f),
            singleLine = true,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = Color(0xFF1C1B1F)),
            shape = RoundedCornerShape(12.dp),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = Color(0xFF1C1B1F),
                unfocusedTextColor = Color(0xFF1C1B1F),
                focusedLabelColor = BrandPrimary,
                unfocusedLabelColor = Color(0xFF757575),
                cursorColor = BrandPrimary
            )
        )
    }
}
