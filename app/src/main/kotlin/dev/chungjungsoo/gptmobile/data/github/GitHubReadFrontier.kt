package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One frontier for the scheduler, the schema window and the stall guard.
 *
 * A checklist stops when no authorized read remains that it has not already run. A step that
 * needs a schema lookup, a preparation turn or a wait never hides the other reads.
 */
internal object GitHubReadFrontier {
    /** A read the runner can pin from its verified contract, without a schema lookup. */
    fun observation(call: ProviderEvent.ToolCall): Boolean =
        GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments) && !GitHubAuthorizationBoundary.isBranchSelection(call.name, call.arguments)

    /** The app already ran this exact request, whatever its outcome was. */
    fun alreadyRun(call: ProviderEvent.ToolCall, receipts: Collection<JsonObject>): Boolean =
        receipts.any { it["tool"] == JsonPrimitive(call.name) && it["arguments"] == call.arguments }

    /** A page served from the local source index spends a sample. A refused request does not. */
    fun samplesPage(receipt: JsonObject): Boolean = receipt["dispatched"] != JsonPrimitive(false) || receipt["success"] == JsonPrimitive(true)

    /**
     * Continuations that the stall guard granted.
     *
     * The guard may offer one read again only after another read has run since the first offer.
     * Every grant therefore costs a new read, and every read runs once, so the grants end.
     */
    class Grants {
        private val offered = mutableMapOf<Pair<String, JsonObject>, Int>()

        fun claim(call: ProviderEvent.ToolCall, completedReads: Int): Boolean {
            val key = call.name to call.arguments
            val previous = offered[key]
            if (previous != null && completedReads <= previous) return false
            offered[key] = completedReads
            return true
        }
    }
}
