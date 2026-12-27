package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class GatewayBackupPinsTest {
    private fun root(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private val empty = root("{}")
    private val saved = root("""{"gatewayExclusiveChats":{"7":"original","8":"orphan"}}""")

    @Test fun settingsOnlyDoesNotClaimFirstNewChatOrExistingUnrelatedChat() {
        val result = restoreGatewayPins(empty, saved, false, setOf(7), mapOf("7" to "old"), mapOf("new" to "7"))
        assertEquals(empty, result)
    }

    @Test fun fullRestoreDropsFutureIdsButKeepsOriginalTranscriptPinned() {
        assertEquals(root("""{"7":"original"}"""), restoreGatewayPins(empty, saved, true, setOf(7), emptyMap(), emptyMap()))
    }

    @Test fun chatReplacementDoesNotInheritPreviousDatabaseOwner() {
        assertEquals(empty, restoreGatewayPins(saved, empty, true, setOf(7), emptyMap(), mapOf("new" to "7")))
    }

    @Test fun settingsFollowStableIdentityAndCannotReplaceExistingOwner() {
        val ids = setOf(7, 9)
        val sources = mapOf("7" to "same", "8" to "other")
        val targets = mapOf<String?, String>("same" to "9", "other" to "7")
        val result = restoreGatewayPins(saved, saved, false, ids, sources, targets)
        assertEquals(root("""{"7":"original","9":"original"}"""), result)
    }

    @Test fun chatOnlyRestoreRetainsKnownRestrictionByIdentity() {
        val local = root("""{"conversationIdentities":{"7":"same"},"gatewayExclusiveChats":{"7":"original"}}""")
        val result = restoreGatewayPins(local, empty, true, setOf(9), emptyMap(), mapOf("same" to "9"))
        assertEquals(root("""{"9":"original"}"""), result)
    }
}
