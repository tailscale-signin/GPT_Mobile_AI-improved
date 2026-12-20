package dev.chungjungsoo.gptmobile.presentation.ui.voice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.voice.PocketCaptionStatus
import dev.chungjungsoo.gptmobile.data.voice.PocketCaptionWorkPhase
import dev.chungjungsoo.gptmobile.data.voice.VoiceSynthesisFeedback

@Composable
internal fun VoiceCaptionHealthPanel(sample: VoiceSynthesisFeedback?) {
    val health = sample?.captionHealth
    Column(Modifier.testTag("voice_caption_health"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(health?.timingLabel ?: "Play a reply to check caption timing", style = MaterialTheme.typography.titleSmall)
        if (health != null && sample != null) {
            Text("${if (sample.bufferState == "idle") "Last playback" else "Current playback"} · ${sample.route} · route ${health.routeEpoch}", style = MaterialTheme.typography.bodySmall)
            health.work?.let { work ->
                val status = when (work.phase) {
                    PocketCaptionWorkPhase.QUEUED -> "Timing work is queued; speech has priority."
                    PocketCaptionWorkPhase.CONSTRUCTING -> "Preparing the timing model."
                    PocketCaptionWorkPhase.ALIGNING -> "Refining word timing in the background."
                    PocketCaptionWorkPhase.CANCELLATION_PENDING -> "Timing was cancelled; waiting for its current work to return."
                    PocketCaptionWorkPhase.RETIRING -> "Releasing the previous timing model."
                    PocketCaptionWorkPhase.QUARANTINED -> "Timing cleanup is unconfirmed. Further timing work is paused."
                    else -> null
                }
                status?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("voice_caption_work_state")) }
            }
            if (health.analyzedWords > 0) {
                Text("${health.beforeOnsetWords} of ${health.analyzedWords} analyzed word cues arrived before speech; ${health.duringWordWords} arrived during their word and ${health.expiredWords} arrived after it ended.", style = MaterialTheme.typography.bodySmall)
                Text("${health.presentedAlignedWords} acoustic word cues were still within their audio interval when delivered to captions.", style = MaterialTheme.typography.bodySmall)
            } else {
                Text("No acoustic word-arrival measurements for this output route yet.", style = MaterialTheme.typography.bodySmall)
            }
            if (health.presentedEstimatedSpans > 0 || health.presentedPhraseSpans > 0) {
                Text("Estimated words shown · ${health.presentedEstimatedSpans}    Phrase spans shown · ${health.presentedPhraseSpans}", style = MaterialTheme.typography.bodySmall)
            }
            when (health.alignmentStatus) {
                PocketCaptionStatus.PACK_UNAVAILABLE -> Text("In Setup, check Pocket word timing under Speech & downloaded voices.", style = MaterialTheme.typography.bodySmall)
                PocketCaptionStatus.MEMORY_NOT_ADMITTED, PocketCaptionStatus.BACKLOG -> Text("Speech keeps priority. Close other local model work and replay the reply to check warm timing.", style = MaterialTheme.typography.bodySmall)
                PocketCaptionStatus.UNSUPPORTED_LANGUAGE, PocketCaptionStatus.UNSUPPORTED_TEXT -> Text("This speech selection has no matching acoustic word timing. Phrase timing remains separate.", style = MaterialTheme.typography.bodySmall)
                PocketCaptionStatus.ACOUSTIC_REJECTION, PocketCaptionStatus.TEXT_MISMATCH, PocketCaptionStatus.INVALID_TIMING -> Text("The timing model could not match this window. Replay and compare the retained measurements; increasing the offset cannot repair missing word boundaries.", style = MaterialTheme.typography.bodySmall)
                else -> Unit
            }
            if (health.observationsLimited) Text("This playback reached the bounded observation limit. Counts cover only the retained observations.", style = MaterialTheme.typography.bodySmall)
        }
        Text("These counts measure cue delivery, not acoustic accuracy or every spoken word. Play the same reply once cold and again with Replay, then compare on the same output device. Audio keeps its natural speed.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
