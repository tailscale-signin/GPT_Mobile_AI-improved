package dev.chungjungsoo.gptmobile.presentation.ui.chat

import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import dev.chungjungsoo.gptmobile.data.model.UiDemoIntent
import dev.chungjungsoo.gptmobile.data.model.UiDemoSpec

internal data class UiDemoChoice(val type: String, val value: String)

internal data class UiDemoOwner(val chat: Int, val message: Int, val profile: String, val run: String?) {
    fun key(spec: UiDemoSpec) = UiDemoKey(this, spec.json)
}

internal data class UiDemoKey(val owner: UiDemoOwner, val definition: String)

/** Only this chat's in-memory selections. No field input, model history, Bundle or disk. */
internal class UiDemoSession {
    val artifacts = dev.chungjungsoo.gptmobile.ui.component.ArtifactHistory()
    private val edits = LinkedHashMap<UiDemoKey, Map<String, UiDemoChoice>>()

    fun read(key: UiDemoKey, parent: UiDemoKey?): Map<String, UiDemoChoice> {
        edits[key]?.let { return it }
        if (parent == null || parent.owner.chat != key.owner.chat || parent.owner.profile != key.owner.profile) return emptyMap()
        return edits[parent].orEmpty()
    }

    fun write(key: UiDemoKey, choices: Map<String, UiDemoChoice>) {
        edits.remove(key)
        edits[key] = choices.filterValues { it.type in setOf("switch", "checkbox", "menu", "tabs", "slider") }
        if (edits.size > 12) edits.remove(edits.keys.first())
    }
}

internal val LocalArtifactComposer = staticCompositionLocalOf<TextFieldState?> { null }
internal val LocalUiDemoSession = staticCompositionLocalOf<UiDemoSession?> { null }

private const val NO_PREVIEW = "\n\nNo interactive preview."

/** An explicit, visible change to the draft survives queueing and can be undone before sending. */
@Composable
internal fun UiDemoDraftChoice(input: TextFieldState) {
    val value = input.text
    if (value.length > 4096) return
    val text = value.toString()
    val off = text.endsWith(NO_PREVIEW)
    if (!off && value.length + NO_PREVIEW.length > 4096) return
    val offer = remember(text) {
        val request = text.removeSuffix(NO_PREVIEW)
        UiDemoIntent.requested(request) || dev.chungjungsoo.gptmobile.data.agent.HtmlArtifactIntent.requested(request)
    }
    if (!offer) return
    FilterChip(
        selected = !off,
        onClick = {
            input.edit {
                if (toString() == text) {
                    if (off) replace(length - NO_PREVIEW.length, length, "") else append(NO_PREVIEW)
                }
            }
        },
        label = { Text(if (off) "Text only · Enable preview" else "Interactive preview · Switch to text") },
        modifier = Modifier.testTag("chat_interactive_preview")
    )
}
