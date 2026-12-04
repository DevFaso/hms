package com.bitnesttechs.hms.patient.features.profile

import com.bitnesttechs.hms.patient.core.network.FailureText
import com.bitnesttechs.hms.patient.core.network.AppText
import com.bitnesttechs.hms.patient.R
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitnesttechs.hms.patient.core.auth.AuthRepository
import com.bitnesttechs.hms.patient.core.models.PatientProfileDto
import com.bitnesttechs.hms.patient.core.models.PatientProfileUpdateDto
import com.bitnesttechs.hms.patient.core.network.ApiService
import com.bitnesttechs.hms.patient.core.push.PushRegistrar
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import javax.inject.Inject

@HiltViewModel
class ProfileViewModel @Inject constructor(
    private val api: ApiService,
    private val authRepository: AuthRepository,
    private val pushRegistrar: PushRegistrar
) : ViewModel() {

    private val _profile = MutableStateFlow<PatientProfileDto?>(null)
    val profile: StateFlow<PatientProfileDto?> = _profile

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading

    private val _loggedOut = MutableStateFlow(false)
    val loggedOut: StateFlow<Boolean> = _loggedOut

    private val _saveResult = MutableStateFlow<String?>(null)
    val saveResult: StateFlow<String?> = _saveResult

    private val _profileImageUrl = MutableStateFlow<String?>(null)
    val profileImageUrl: StateFlow<String?> = _profileImageUrl

    /** Only a password (HMS) session can change its password here; SSO passwords live in Keycloak. */
    val canChangePassword: Boolean get() = !authRepository.isSsoSession

    val photoBusy = MutableStateFlow(false)
    private var photoRevision = 0

    init { load() }

    fun load() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val revision = photoRevision
                val resp = api.getProfile()
                if (resp.isSuccessful) {
                    val p = resp.body()?.data
                    if (revision == photoRevision) _profileImageUrl.value = p?.profileImageUrl
                    _profile.value = p?.copy(profileImageUrl = _profileImageUrl.value)
                }
            } catch (_: Exception) {
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun updateProfile(update: PatientProfileUpdateDto) {
        viewModelScope.launch {
            try {
                val resp = api.updateProfile(update)
                if (resp.isSuccessful) {
                    _saveResult.value = AppText.get(R.string.profile_updated)
                    // Re-fetch the full profile to ensure all fields are in sync
                    load()
                } else {
                    _saveResult.value = AppText.get(R.string.profile_update_failed, FailureText.http(resp.code()))
                }
            } catch (e: Exception) {
                _saveResult.value = AppText.get(R.string.profile_update_failed, FailureText.of(e))
            }
        }
    }

    fun removePhoto() {
        if (photoBusy.value || _profileImageUrl.value.isNullOrBlank()) return
        photoBusy.value = true
        viewModelScope.launch {
            try {
                val response = api.removeProfileImage()
                if (response.isSuccessful) {
                    photoRevision++
                    _profileImageUrl.value = null
                    _profile.value = _profile.value?.copy(profileImageUrl = null)
                    _saveResult.value = AppText.get(R.string.avatar_removed)
                } else {
                    _saveResult.value = AppText.get(R.string.avatar_remove_failed)
                }
            } catch (e: java.io.IOException) {
                _saveResult.value = AppText.get(R.string.avatar_remove_failed)
            } finally { photoBusy.value = false }
        }
    }

    fun uploadPhoto(context: Context, uri: Uri) {
        if (photoBusy.value) return
        photoBusy.value = true
        viewModelScope.launch {
            try {
                val inputStream = context.contentResolver.openInputStream(uri) ?: return@launch
                val bytes = inputStream.readBytes()
                inputStream.close()

                val mimeType = context.contentResolver.getType(uri) ?: "image/jpeg"
                val requestBody = bytes.toRequestBody(mimeType.toMediaTypeOrNull())
                val fileName = "profile_photo.${if (mimeType.contains("png")) "png" else "jpg"}"
                val filePart = MultipartBody.Part.createFormData("file", fileName, requestBody)

                val resp = api.uploadProfileImage(filePart)
                if (resp.isSuccessful) {
                    val imageUrl = resp.body()?.imageUrl
                    photoRevision++
                    _profileImageUrl.value = imageUrl
                    _profile.value = _profile.value?.copy(profileImageUrl = imageUrl)
                    _saveResult.value = AppText.get(R.string.profile_photo_updated)
                } else {
                    _saveResult.value = AppText.get(R.string.profile_photo_failed, FailureText.http(resp.code()))
                }
            } catch (e: Exception) {
                _saveResult.value = AppText.get(R.string.profile_photo_failed, FailureText.of(e))
            } finally { photoBusy.value = false }
        }
    }

    fun clearSaveResult() { _saveResult.value = null }

    /** The backend composes notifications in the registered locale, so a language change re-registers. */
    fun onLanguageChanged() = pushRegistrar.registerAsync()

    /** Set with [loggedOut] for an SSO session: the Keycloak end-session page to open first. */
    private val _keycloakEndSession = MutableStateFlow<android.content.Intent?>(null)
    val keycloakEndSession: StateFlow<android.content.Intent?> = _keycloakEndSession

    fun logout() {
        viewModelScope.launch {
            _keycloakEndSession.value = authRepository.logout().keycloakEndSession
            _loggedOut.value = true
        }
    }
}
