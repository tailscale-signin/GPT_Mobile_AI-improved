package dev.chungjungsoo.gptmobile.presentation.ui.studio

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.chungjungsoo.gptmobile.studio.StudioImage
import dev.chungjungsoo.gptmobile.studio.StudioOperation
import dev.chungjungsoo.gptmobile.studio.StudioPolicy
import dev.chungjungsoo.gptmobile.studio.StudioQuality
import dev.chungjungsoo.gptmobile.studio.StudioRequest
import dev.chungjungsoo.gptmobile.studio.StudioRoute

private val imageCommand = Regex("""^/image(?=\s|$)""", RegexOption.IGNORE_CASE)

/** Per conversation. Never stash a copy of the text field, selected files or a reference mask. */
internal class StudioChatDraft {
    private var options by mutableStateOf<StudioForm?>(null)
    var editingPrompt by mutableStateOf<String?>(null)
        private set

    fun clear() {
        options = null
        editingPrompt = null
    }

    fun beginRetry(request: StudioRequest) {
        require(request.references.isEmpty() && request.operation == StudioOperation.CREATE)
        editingPrompt = request.model.label
        options = request.retryForm().copy(prompt = "", parent = null)
    }

    fun configure(form: StudioForm) {
        options = form.copy(
            prompt = "",
            localCaption = if (editingPrompt != null) options?.localCaption.orEmpty() else "",
            operation = StudioOperation.CREATE,
            references = emptyList(),
            parent = null,
            mask = null
        )
    }

    /** The text send clears this composer before the user can review the illustration. */
    fun illustrationDraft(): StudioChatDraft {
        val next = StudioChatDraft()
        if (editingPrompt == null) options?.let(next::configure)
        return next
    }

    /**
     * Preview and Send use the same projection of the current draft. Merely opening the
     * popup never promotes an analysis question into an image request.
     */
    fun resolve(
        text: String,
        references: List<String>,
        latest: StudioImage?,
        inheritedQuality: StudioQuality,
        privateMode: Boolean,
        explicit: Boolean,
        defaults: StudioForm? = null
    ): StudioForm? {
        val detected = StudioPolicy.intent(text, references.isNotEmpty())
            ?: if (latest != null && editingPrompt == null) StudioPolicy.intent(text, true) else null
        if (!explicit && detected == null && editingPrompt == null) return null
        val operation = detected ?: if (references.isEmpty()) StudioOperation.CREATE else StudioOperation.EDIT
        val parent = latest?.takeIf { references.isEmpty() && operation != StudioOperation.CREATE }
        val chosen = options ?: defaults ?: parent?.draft(operation)?.copy(quality = inheritedQuality) ?: StudioForm(quality = inheritedQuality)
        val safe = if (privateMode && chosen.route != StudioRoute.DEVICE) chosen.changeModel(StudioRoute.DEVICE) else chosen
        return safe.copy(
            prompt = text.trim().replaceFirst(imageCommand, "").trim(),
            operation = operation,
            references = parent?.let { listOf(it.path) } ?: references,
            parent = parent?.id
        )
    }
}
