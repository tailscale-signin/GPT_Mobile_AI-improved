package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.LocalVoiceModelStatus
import dev.chungjungsoo.gptmobile.data.voice.SoproAudition
import dev.chungjungsoo.gptmobile.data.voice.SoproAuditionWav
import dev.chungjungsoo.gptmobile.data.voice.SoproCandidateModelStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** No automatic downloads, saved references, conversation input, or production route changes. */
@Composable
internal fun SoproAuditionCard(enabled: Boolean) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val store = remember(context) { SoproCandidateModelStore(context) }
    val model by store.state.collectAsState()
    var reference by remember { mutableStateOf<FloatArray?>(null) }
    var authorized by remember { mutableStateOf(false) }
    var referenceLabel by remember { mutableStateOf("mainland") }
    var phrase by remember { mutableStateOf("regional") }
    var result by remember { mutableStateOf<SoproAudition.Result?>(null) }
    var work by remember { mutableStateOf<Job?>(null) }
    var download by remember { mutableStateOf<Job?>(null) }
    var working by remember { mutableStateOf(false) }
    var pickerPending by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val available = enabled && !working && !pickerPending
    val regions = listOf("mainland" to "Mainland Portuguese", "sao-miguel" to "São Miguel reference", "terceira" to "Terceira reference", "other" to "Other Portuguese reference")

    fun clearReference() {
        reference?.fill(0f)
        reference = null
        result = null
        authorized = false
    }

    LaunchedEffect(store) { store.refresh(forceVerification = false) }
    LaunchedEffect(enabled) {
        if (!enabled) work?.cancel()
    }
    DisposableEffect(Unit) {
        onDispose {
            work?.cancel()
            download?.cancel()
            reference?.fill(0f)
        }
    }

    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerPending = false
        if (uri != null && enabled) {
            clearReference()
            working = true
            work = scope.launch {
                try {
                    val pcm = withContext(Dispatchers.IO) {
                        val owner = currentCoroutineContext()
                        requireNotNull(context.contentResolver.openInputStream(uri)).use {
                            SoproAuditionWav.readReference(it) { owner.ensureActive() }
                        }
                    }
                    reference = pcm
                    message = "Reference loaded into memory. Confirm permission before generating."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    message = "Reference must be a valid 10–20 second, mono, 24 kHz PCM16 WAV."
                } finally {
                    working = false
                }
            }
        }
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("audio/wav")) { uri ->
        pickerPending = false
        val captured = result
        if (uri != null && captured != null && enabled) {
            working = true
            work = scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        requireNotNull(context.contentResolver.openOutputStream(uri)).use { it.write(captured.wav) }
                    }
                    message = "Audition saved. Open the WAV in your preferred audio player."
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    message = "Unable to save the audition WAV."
                } finally {
                    working = false
                }
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth().testTag("sopro_audition_card"),
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.secondaryContainer
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sopro V2 Turbo · Experimental audition", style = MaterialTheme.typography.titleMedium)
            Text("Test the candidate CPU engine separately. Your reply voice and translation settings stay unchanged. Accent labels describe the supplied reference, not verified pronunciation.", style = MaterialTheme.typography.bodySmall)
            when (model.status) {
                LocalVoiceModelStatus.READY -> {
                    Text("Candidate assets installed and verified. Synthesis quality is not verified.")
                    TextButton(
                        onClick = {
                            download = scope.launch { store.remove() }
                        },
                        enabled = available
                    ) { Text("Remove Sopro models") }
                }
                LocalVoiceModelStatus.CHECKING -> Text("Checking candidate model files…")
                LocalVoiceModelStatus.DOWNLOADING -> {
                    VoiceTransferProgress(model.transferStage, model.downloadedBytes, model.totalBytes)
                    TextButton(onClick = { store.cancelInstall() }) { Text("Cancel Sopro download") }
                }
                else -> {
                    Button(
                        onClick = {
                            download = scope.launch { store.install() }
                        },
                        enabled = available
                    ) { Text("Download Sopro candidate · 452 MiB") }
                }
            }
            model.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            VoiceChoice("Reference region", referenceLabel, regions, { value ->
                referenceLabel = value
                result = null
            }, available)
            TextButton(
                onClick = {
                    pickerPending = true
                    open.launch(arrayOf("audio/wav", "audio/x-wav", "audio/wave", "application/octet-stream"))
                },
                enabled = available
            ) { Text(if (reference == null) "Choose authorized reference WAV" else "Replace reference WAV") }
            if (reference != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(authorized, {
                        authorized = it
                        if (!it) result = null
                    }, enabled = available)
                    Text("This is my own voice or I have permission to use this recording.")
                }
                TextButton(onClick = { clearReference() }, enabled = available) { Text("Forget reference") }
            }
            VoiceChoice("Fixed audition phrase", phrase, SoproAudition.phraseOptions, {
                phrase = it
                result = null
            }, available)
            Button(
                onClick = {
                    val captured = reference?.copyOf() ?: return@Button
                    val selected = phrase
                    result = null
                    message = "Generating local audition. Native graph calls may take time to stop."
                    working = true
                    work = scope.launch {
                        try {
                            result = withContext(Dispatchers.IO) {
                                val owner = currentCoroutineContext()
                                SoproAudition.run(context, store, captured, selected) { owner.ensureActive() }
                            }
                            message = "PCM generated and validated. Listen to evaluate pronunciation and naturalness."
                        } catch (cancelled: CancellationException) {
                            message = "Audition cancelled."
                            throw cancelled
                        } catch (failure: Exception) {
                            val code = failure.message?.takeIf { it.matches(Regex("SOPRO_[A-Z0-9_]+")) }
                            message = "Sopro audition failed" + (code?.let { ": $it" } ?: ".")
                        } finally {
                            captured.fill(0f)
                            working = false
                        }
                    }
                },
                enabled = available && model.status == LocalVoiceModelStatus.READY && reference != null && authorized,
                modifier = Modifier.testTag("sopro_generate_audition")
            ) { Text("Generate local audition") }
            if (working) TextButton(onClick = { work?.cancel() }) { Text("Cancel audition") }
            result?.let { audio ->
                Text("Audio: ${audio.metrics.durationMs} ms · Generation: ${audio.elapsedMs} ms · First PCM: ${audio.firstPcmMs} ms", style = MaterialTheme.typography.bodySmall)
                Text("Longest internal quiet interval: ${audio.metrics.longestInternalQuietFrames * 1_000L / 24_000} ms · Near-clipped samples: ${audio.metrics.nearClippedFrames}", style = MaterialTheme.typography.bodySmall)
                Text(
                    audio.segmentTrace.joinToString(" · ") { trace ->
                        "${trace.generatedTokenCount} tokens · ${trace.vocoderPath.lowercase()} vocoder"
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                Text("These are signal measurements, not a pronunciation or naturalness score. First PCM is not speaker presentation.", style = MaterialTheme.typography.bodySmall)
                TextButton(
                    onClick = {
                        pickerPending = true
                        save.launch("sopro-$referenceLabel-$phrase.wav")
                    },
                    enabled = available
                ) { Text("Save audition WAV") }
            }
            message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}
