package dev.chungjungsoo.gptmobile.presentation.ui.chat

import dev.chungjungsoo.gptmobile.data.database.entity.AssistantTimelineItemType
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.authorshipOrigin
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveContent
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveTimeline
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected
import dev.chungjungsoo.gptmobile.data.database.entity.responseAuthorshipLabel
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputFingerprintAccumulator
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal data class AssistantOutputProvenance(val label: String, val metadata: JsonObject, val hasSelectedAttribution: Boolean) {
    fun clipboardMetadata() = mapOf("dev.gptmobile.output_provenance" to metadata.toString())
}

/** Selected-revision ownership accompanies a user export without copying private process text. */
internal fun assistantOutputProvenance(message: MessageV2?, text: String): AssistantOutputProvenance {
    val timeline = message?.effectiveTimeline().orEmpty()
    val parts = timeline.filter { it.type == AssistantTimelineItemType.TEXT && it.content.isNotEmpty() }
    val selected = message?.effectiveContent()?.ifBlank { parts.joinToString("") { it.content } }
    fun visible(value: String) = dev.chungjungsoo.gptmobile.data.conversation.ConversationSubject.withoutMetadata(dev.chungjungsoo.gptmobile.presentation.ui.thinking.ThinkingParser.extractThinking(value).response).trim()
    val timelineMatches = parts.isNotEmpty() && selected != null && visible(parts.joinToString("") { it.content }) == visible(selected)
    val matches = timelineMatches && message != null && (text == selected || selected != null && text == dev.chungjungsoo.gptmobile.data.model.AnswerDatasetProjection.markdown(selected) || text == assistantExportText(message, ChatExportFormat.MARKDOWN) || text == assistantExportText(message, ChatExportFormat.PLAIN_TEXT))
    val runId = message?.effectiveRunId()?.takeIf(::provenanceIdentifier)
    val route = timeline.lastOrNull { it.gatewayRoute?.runId == runId }?.gatewayRoute
    val recordedLabel = timeline.responseAuthorshipLabel().takeIf { matches }
    val label = recordedLabel ?: "Response · origin not recorded"
    val hasSelectedAttribution = matches && (recordedLabel != null || parts.any { it.outputLineage?.origin?.let { origin -> origin != OutputOrigin.UNKNOWN } == true })
    val fingerprint = OutputFingerprintAccumulator().apply {
        var offset = 0
        while (offset < text.length) {
            val end = minOf(text.length, offset + 4096)
            append(text.substring(offset, end))
            offset = end
        }
    }.snapshot()
    return AssistantOutputProvenance(
        label,
        buildJsonObject {
            put("schema", "gptmobile.output-provenance.v1")
            put("authorship", label)
            put("selected_content_verified", matches)
            if (matches) runId?.let { put("run_id", it) }
            // Historical revisions do not retain a fence; never borrow the live one.
            if (matches && message != null && !message.hasHistoricalRevisionSelected()) put("ownership_fence", message.ownershipFence)
            fingerprint?.let {
                put("output_sha256", it.sha256)
                put("output_utf8_bytes", it.utf8Bytes)
            }
            if (matches && route != null) {
                put("route", route.summary())
                if (route.hasAcceptedGatewayJob()) route.jobId?.takeIf(::provenanceIdentifier)?.let { put("gateway_job_id", it) }
            }
            put("total_parts", if (matches) parts.size else 0)
            put("included_parts", if (matches) minOf(parts.size, 32) else 0)
            put("lineage_complete", matches && parts.isNotEmpty() && parts.size <= 32 && parts.all { it.outputLineage?.origin?.let { origin -> origin != OutputOrigin.UNKNOWN } == true })
            put(
                "parts",
                JsonArray(
                    if (!matches) {
                        emptyList()
                    } else {
                        parts.take(32).mapIndexed { index, item ->
                            buildJsonObject {
                                put("part", index)
                                put("origin", (item.outputLineage?.origin ?: OutputOrigin.UNKNOWN).name)
                                put("authorship_origin", (item.authorshipOrigin() ?: OutputOrigin.UNKNOWN).name)
                                item.outputLineage?.invocationId?.takeIf(::provenanceIdentifier)?.let { put("invocation_id", it) }
                                if (item.outputLineage?.origin == OutputOrigin.RETAINED_CONTENT) {
                                    item.retainedOutputLineage?.invocationId?.takeIf(::provenanceIdentifier)?.let { put("retained_invocation_id", it) }
                                }
                            }
                        }
                    }
                )
            )
            put("timing_scope", "No latency or new provider execution is inferred from copying or exporting retained text.")
        },
        hasSelectedAttribution
    )
}

private fun provenanceIdentifier(value: String) = value.length in 1..160 && value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it in "._:-" }

internal fun assistantExportDocument(message: MessageV2, format: ChatExportFormat, debugMode: Boolean = false): String {
    val body = assistantExportText(message, format, debugMode)
    if (body.isBlank()) return body
    val provenance = assistantOutputProvenance(message, body)
    // Legacy or mismatched sources have no attribution to append. Keep their
    // selected answer intact; clipboard diagnostics still retain the unknown state.
    if (!provenance.hasSelectedAttribution) return body
    val metadata = provenance.metadata.toString()
    return if (format == ChatExportFormat.MARKDOWN) {
        "${provenance.label}\n\n$body\n\n<!-- Output provenance: $metadata -->"
    } else {
        "${provenance.label}\n\n$body\n\nOutput provenance: $metadata"
    }
}
