package com.bitnesttechs.hms.patient.features.messages

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaRecorder
import android.os.Build
import android.media.MediaMetadataRetriever
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitnesttechs.hms.patient.R
import java.io.File
import kotlin.math.ceil

private class VoiceCapture(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    @Suppress("DEPRECATION")
    fun start(onLimit: () -> Unit) {
        val target = File.createTempFile("chat-memo-", ".m4a", context.cacheDir)
        file = target
        val mic = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else MediaRecorder()
        recorder = mic
        mic.setAudioSource(MediaRecorder.AudioSource.MIC)
        mic.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        mic.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
        mic.setAudioSamplingRate(22050)
        mic.setAudioEncodingBitRate(32000)
        mic.setOutputFile(target.absolutePath)
        mic.setMaxDuration(90_000)
        mic.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) onLimit()
        }
        mic.prepare()
        mic.start()
    }

    fun finish(): Pair<ByteArray, Int> {
        val mic = checkNotNull(recorder)
        val target = checkNotNull(file)
        try {
            mic.setOnInfoListener(null)
            runCatching { mic.stop() }
            require(target.length() in 1L..5L * 1024 * 1024)
            val reader = MediaMetadataRetriever()
            val milliseconds = try {
                reader.setDataSource(target.absolutePath)
                checkNotNull(reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)).toLong()
            } finally { reader.release() }
            val duration = ceil(milliseconds / 1000.0).toInt().coerceIn(1, 90)
            return target.readBytes() to duration
        } finally { discard() }
    }

    fun discard() {
        recorder?.let { mic ->
            runCatching { mic.setOnInfoListener(null) }
            runCatching { mic.release() }
        }
        recorder = null
        file?.delete()
        file = null
    }
}

@Composable
internal fun ChatVoiceButton(enabled: Boolean, onRecording: (Boolean) -> Unit,
                             onMemo: (ByteArray, Int) -> Unit, onFailure: () -> Unit) {
    val context = LocalContext.current
    val capture = remember { VoiceCapture(context.applicationContext) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var active by remember { mutableStateOf(false) }
    fun stop() {
        if (!active) return
        active = false
        onRecording(false)
        runCatching { capture.finish() }.onSuccess { (bytes, duration) -> onMemo(bytes, duration) }
            .onFailure { onFailure() }
    }
    fun start() {
        if (!enabled || active) return
        runCatching { capture.start { stop() } }.onSuccess {
            active = true
            onRecording(true)
        }.onFailure { capture.discard(); onFailure() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) start() else onFailure()
    }
    DisposableEffect(capture, lifecycle) {
        fun cancel() { capture.discard(); active = false; onRecording(false) }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); cancel() }
    }
    TextButton(enabled = enabled || active, onClick = {
        if (active) stop()
        else if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) start()
        else permission.launch(Manifest.permission.RECORD_AUDIO)
    }) {
        Text(stringResource(if (active) R.string.chat_stop_memo else R.string.chat_record_memo))
    }
}
