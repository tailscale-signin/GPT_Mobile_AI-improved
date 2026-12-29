package dev.chungjungsoo.gptmobile.data.backup

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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

    @Test fun alreadyRestoredDraftRepairPreservesRoutesHistoryAndUnknownFields() = runBlocking {
        val raw = """{"gatewayExclusiveChats":{"7":"history","8":"stale","9":"route","10":"job","11":"local"},"conversationGateway":{"9":{}},"gatewayEngineeringJobs":[{"request":{"chat_id":10}},{"localChatId":11,"request":{"chat_id":8}}],"future":42}"""
        val repaired = requireNotNull(
            repairedGatewayDraftSettings(raw) { ids ->
                assertEquals(setOf(7, 8), ids.toSet())
                listOf(8)
            }
        )
        assertEquals(root("""{"7":"history","9":"route","10":"job","11":"local"}"""), root(repaired)["gatewayExclusiveChats"])
        assertEquals(root(raw) - "gatewayExclusiveChats", root(repaired) - "gatewayExclusiveChats")
        assertNull(repairedGatewayDraftSettings(repaired) { emptyList() })
    }

    @Test fun unknownJobOwnershipAndEmptyPinsSkipRepair() = runBlocking {
        for (raw in listOf("{}", """{"gatewayExclusiveChats":{}}""", """{"gatewayExclusiveChats":{"7":"keep"},"gatewayEngineeringJobs":[{}]}""")) {
            assertNull(repairedGatewayDraftSettings(raw) { error("No database lookup expected") })
        }
    }

    @Test fun largeRestoresBoundQueriesAndRetainEveryOtherPin() = runBlocking {
        val raw = """{"gatewayExclusiveChats":{""" + (1..1001).joinToString { "\"$it\":\"owner\"" } + "}}"
        val batches = mutableListOf<Int>()
        val repaired = requireNotNull(
            repairedGatewayDraftSettings(raw) { ids ->
                batches.add(ids.size)
                ids.filter { it % 2 == 0 }
            }
        )
        assertEquals(listOf(400, 400, 201), batches)
        assertEquals((1..1001 step 2).map { it.toString() }.toSet(), root(repaired).getValue("gatewayExclusiveChats").jsonObject.keys)
    }
}
