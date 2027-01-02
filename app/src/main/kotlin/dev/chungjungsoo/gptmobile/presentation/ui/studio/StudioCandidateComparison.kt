package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.studio.StudioDeviceVision
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioJob
import dev.chungjungsoo.gptmobile.studio.StudioSemanticReview
import dev.chungjungsoo.gptmobile.studio.StudioTechnicalReview
import dev.chungjungsoo.gptmobile.studio.reviewStudioPixels
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Compare only actual results of this job. No extra requests or inferred aesthetic scores. */
@Composable
internal fun StudioCandidateComparison(
    job: StudioJob,
    privateMode: Boolean,
    onOpen: (StudioImage) -> Unit,
    onUpdate: (StudioImage) -> Unit,
    onDismiss: () -> Unit
) {
    val colours = MaterialTheme.colorScheme
    val candidates = job.images.distinctBy { it.id }.take(4)
    val context = LocalContext.current.applicationContext
    val sources = candidates.map { it.id to it.path }
    val reviews by produceState<Map<String, StudioTechnicalReview?>?>(null, sources, privateMode) {
        value = withContext(Dispatchers.IO) {
            sources.associate { (id, path) ->
                ensureActive()
                val review = try {
                    val bitmap = decodeStudioPhoto(context, path, 128)
                    try {
                        val pixels = IntArray(bitmap.width * bitmap.height)
                        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                        reviewStudioPixels(pixels, bitmap.width, bitmap.height)
                    } finally {
                        bitmap.recycle()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                id to review
            }
        }
    }
    var semanticRequested by remember(job.id, sources, privateMode) { mutableStateOf(false) }
    val sceneAvailable by produceState<Boolean?>(null, job.id, privateMode) {
        value = withContext(Dispatchers.IO) { StudioDeviceVision.installed(context) }
    }
    val semantic by produceState<Map<String, StudioSemanticReview.Observation?>?>(null, semanticRequested, sources, job.request.prompt, privateMode, sceneAvailable) {
        value = null
        if (semanticRequested && sceneAvailable == true) {
            value = withContext(Dispatchers.IO) {
                sources.associate { (id, path) ->
                    ensureActive()
                    val result = try {
                        val bitmap = decodeStudioPhoto(context, path, 512)
                        try {
                            StudioSemanticReview.compare(job.request.prompt, StudioDeviceVision.objects(context, bitmap))
                        } finally {
                            bitmap.recycle()
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                    id to result
                }
            }
        }
    }
    StudioPanel(if (candidates.size > 1) "Compare images" else "Review image", onDismiss, privateMode) {
        Text(
            "${candidates.size} of ${job.request.count} requested images returned. Review the saved results.",
            style = MaterialTheme.typography.bodySmall,
            color = colours.onSurfaceVariant,
            modifier = Modifier.padding(bottom = 12.dp)
        )
        job.requestCostUsd?.takeIf { job.request.count > 1 }?.let { total ->
            Text(
                "Total recorded request charge: US$" + java.math.BigDecimal.valueOf(total).stripTrailingZeros().toPlainString(),
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant
            )
            Text(
                "This charge covers the request, not each candidate.",
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant
            )
        }
        if (sceneAvailable == true) {
            TextButton(
                onClick = { semanticRequested = !semanticRequested },
                modifier = Modifier.testTag("studio.semanticReview")
            ) { Text(if (semanticRequested) "Hide subject observations" else "Check subjects on device") }
            if (semanticRequested) {
                Text(
                    "Limited scene model · 20 subject categories · no upload",
                    style = MaterialTheme.typography.bodySmall,
                    color = colours.onSurfaceVariant
                )
                val mentions = StudioSemanticReview.mentions(job.request.prompt)
                Text(
                    if (mentions.isEmpty()) {
                        "No supported subject words mentioned in the prompt."
                    } else {
                        "Prompt mentions: " + mentions.joinToString(", ")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colours.onSurfaceVariant
                )
            }
        } else if (sceneAvailable == false) {
            Text(
                "Optional subject observations require the installed Image Studio subject tools.",
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant
            )
        }
        val preferred = if (job.request.quality >= dev.chungjungsoo.gptmobile.studio.StudioQuality.PRO) {
            reviews?.takeIf { it.keys == sources.map { source -> source.first }.toSet() }
                ?.let { dev.chungjungsoo.gptmobile.studio.preferredStudioCandidate(it) }
        } else {
            null
        }
        candidates.chunked(2).forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEachIndexed { index, image ->
                    key(image.id) {
                        val ordinal = rowIndex * 2 + index + 1
                        Column(Modifier.weight(1f).padding(bottom = 12.dp)) {
                            StudioPreview(
                                image.path,
                                "Candidate $ordinal",
                                Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(12.dp))
                                    .background(colours.surfaceVariant)
                                    .testTag("studio.candidate.$ordinal")
                                    .clickable(role = Role.Button) {
                                        onDismiss()
                                        onOpen(image)
                                    },
                                edge = 512
                            )
                            Row(
                                Modifier.fillMaxWidth().heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text("Candidate $ordinal", style = MaterialTheme.typography.labelLarge)
                                    Text("${image.width} × ${image.height}", style = MaterialTheme.typography.bodySmall)
                                }
                                StudioFavourite(image, onUpdate = onUpdate)
                            }
                            val review = reviews?.get(image.id)
                            val sameSample = review != null &&
                                candidates.any { other ->
                                    other.id != image.id &&
                                        other.width == image.width &&
                                        other.height == image.height &&
                                        reviews?.get(other.id)?.sampleFingerprint == review.sampleFingerprint
                                }
                            if (image.id == preferred) {
                                Text("Only sample without technical warnings", style = MaterialTheme.typography.labelMedium, color = colours.primary)
                            }
                            TechnicalReviewLabel(review, reviews != null, sameSample)
                            if (semanticRequested) {
                                val observation = semantic?.get(image.id)
                                Text(
                                    when {
                                        semantic == null -> "Checking subjects locally…"
                                        observation == null -> "Subject check unavailable"
                                        observation.detected.isEmpty() -> "No supported subjects detected"
                                        else -> "Detected: " + observation.detected.joinToString(", ")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colours.onSurfaceVariant
                                )
                                if (observation != null && observation.mentioned.isNotEmpty()) {
                                    Text(
                                        "Mentioned and detected: " + observation.overlapping.joinToString(", ").ifBlank { "None" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = colours.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (semanticRequested) {
            Text(
                "Subject detections are approximate and do not verify negation, counts, style, text or overall prompt adherence.",
                style = MaterialTheme.typography.bodySmall,
                color = colours.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }
        Text(
            "Technical checks use a small local pixel sample. Dark, bright, transparent or low-variation areas may be intentional. Matching samples are not proof of identical files. No aesthetic score or extra generation is performed.",
            color = colours.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall
        )
    }
}

@Composable
private fun TechnicalReviewLabel(review: StudioTechnicalReview?, finished: Boolean, sameSample: Boolean) {
    val labels = when {
        !finished -> listOf("Checking locally…")
        review == null -> listOf("Technical check unavailable")
        else -> buildList {
            if (review.largelyTransparent) add("Mostly transparent")
            if (review.largelyDark) add("Mostly dark")
            if (review.largelyBright) add("Mostly bright")
            if (review.lowLumaVariation) add("Low luminance variation")
            if (sameSample) add("Matching sample")
            if (isEmpty()) add("No sample warnings")
        }
    }
    Text(
        labels.joinToString(" · "),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}
