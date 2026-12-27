package dev.chungjungsoo.gptmobile.data.conversation

import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.effectiveRunId
import dev.chungjungsoo.gptmobile.data.database.entity.hasHistoricalRevisionSelected

/**
 * Manual edits prepend a snapshot without changing the run ID. Count older versions
 * of this run so new edits and retries cannot change a previously saved identifier.
 * Use a fully loaded reply, since search snippets do not contain the history.
 */
internal fun MessageV2.highlightEditIndex(): Int {
    val run = effectiveRunId()?.takeUnless { it.isBlank() }
    val firstOlder = if (hasHistoricalRevisionSelected()) activeRevisionIndex + 1 else 0
    var edits = 0
    for (index in firstOlder until revisions.size) {
        if (revisions[index].runId?.takeUnless { it.isBlank() } == run) edits++
    }
    return edits
}
