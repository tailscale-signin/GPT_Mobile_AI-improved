package dev.chungjungsoo.gptmobile.data.database.entity

import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin

/** Authorship survives exact replay; replay itself remains RETAINED_CONTENT in diagnostics. */
internal fun AssistantTimelineItem.authorshipOrigin(): OutputOrigin? =
    if (outputLineage?.origin == OutputOrigin.RETAINED_CONTENT) retainedOutputLineage?.origin ?: OutputOrigin.RETAINED_CONTENT else outputLineage?.origin

/** Authorship describes displayed bytes; transport describes the request that participated. */
internal fun List<AssistantTimelineItem>.responseAuthorshipLabel(): String? {
    val text = filter { it.type == AssistantTimelineItemType.TEXT && it.content.isNotEmpty() }
    if (text.isEmpty()) return null
    val origins = text.map { it.authorshipOrigin() ?: OutputOrigin.UNKNOWN }.toSet()
    val author = when {
        origins == setOf(OutputOrigin.MODEL_TEXT) -> "AI response"
        origins == setOf(OutputOrigin.APPLICATION_REPORT) -> "Application report"
        origins == setOf(OutputOrigin.RETAINED_CONTENT) -> "Saved response"
        origins.size > 1 -> "Mixed response"
        else -> "Response"
    }
    val gateway = any { item ->
        val source = item.responseSource ?: item.generation?.responseSource
        source?.let { it.transport == ResponseTransport.GATEWAY && it.gatewayVerified } == true || item.gatewayRoute?.let { it.jobId != null && it.dispatched == true } == true
    }
    return if (gateway) "$author · Gateway used" else author.takeUnless { it == "Response" }
}

internal fun List<AssistantTimelineItem>.uniformOutputOrigin(): OutputOrigin? {
    val origins = filter { it.type == AssistantTimelineItemType.TEXT && it.content.isNotEmpty() }.map { it.authorshipOrigin() ?: OutputOrigin.UNKNOWN }.toSet()
    return origins.singleOrNull()
}
