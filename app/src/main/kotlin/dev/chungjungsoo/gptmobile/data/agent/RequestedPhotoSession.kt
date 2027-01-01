package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.ShowPhotosTool
import dev.chungjungsoo.gptmobile.data.photos.PhotoIntent
import dev.chungjungsoo.gptmobile.data.photos.PhotoLinks
import java.util.UUID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Keeps a request to see photos from ending in links nobody can see. The caller has already read the request.
 * The runner still owns execution, permissions, budgets and tracing for every call made here.
 */
internal fun AgentProviderSession.withRequestedPhotos(intent: PhotoIntent): AgentProviderSession =
    if (intent != PhotoIntent.REQUESTED || handlesToolsInternally || isSourceTranslation) this else RequestedPhotoSession(this)

private class RequestedPhotoSession(private val delegate: AgentProviderSession) : AgentProviderSession by delegate {
    private var directoryAsked = false
    private var corrected = false

    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>): Flow<ProviderEvent> = flow {
        val context = currentCoroutineContext()
        val controlled = context[IntelligenceRunRequestScope] != null || context[AnswerOnlySynthesisScope] != null
        val available = tools.any { it.name == ShowPhotosTool.NAME }
        val attempted = exchanges.any { exchange -> exchange.calls.any { it.name == ShowPhotosTool.NAME } }
        if (!controlled && !available && !directoryAsked && exchanges.isEmpty() && tools.any { it.name == ProgressiveToolCatalog.NAME }) {
            // The tools were still loading when this turn began. Ask for the one that is needed
            // instead of paying for a model round that can only guess.
            directoryAsked = true
            call(ProgressiveToolCatalog.NAME, "names", listOf(ShowPhotosTool.NAME))
            return@flow
        }
        if (controlled || !available || attempted || corrected) {
            emitAll(delegate.streamRound(tools, exchanges))
            return@flow
        }
        val held = mutableListOf<ProviderEvent.TextDelta>()
        var usedTool = false
        var failed = false
        suspend fun release() {
            held.forEach { emit(it) }
            held.clear()
        }
        delegate.streamRound(tools, exchanges).collect { event ->
            when (event) {
                is ProviderEvent.TextDelta -> if (usedTool) emit(event) else held += event
                is ProviderEvent.ToolCall, is ProviderEvent.ToolResult -> {
                    usedTool = true
                    release()
                    emit(event)
                }
                is ProviderEvent.Failed -> {
                    failed = true
                    release()
                    emit(event)
                }
                ProviderEvent.Completed -> {
                    val subjects = if (usedTool || failed) emptyList() else PhotoLinks.subjects(held.joinToString("") { it.text })
                    if (subjects.isEmpty()) {
                        release()
                        emit(event)
                    } else {
                        // The draft points at pictures the chat cannot load. Show real ones, then let the model write around them.
                        corrected = true
                        held.clear()
                        call(ShowPhotosTool.NAME, "subjects", subjects)
                    }
                }
                else -> emit(event)
            }
        }
        release()
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<ProviderEvent>.call(tool: String, argument: String, values: List<String>) {
        emit(ProviderEvent.ToolCall("requested_photos_${UUID.randomUUID()}", tool, JsonObject(mapOf(argument to JsonArray(values.map(::JsonPrimitive))))))
        emit(ProviderEvent.Completed)
    }
}
