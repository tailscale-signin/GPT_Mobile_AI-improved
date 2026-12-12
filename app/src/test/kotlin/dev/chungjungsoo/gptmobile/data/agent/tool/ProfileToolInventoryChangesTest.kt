package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfileToolInventoryChangesTest {
    private fun tool(name: String, schema: String = """{"type":"object","properties":{"path":{"type":"string"}},"required":["path"]}""") = ProfileToolEntry(
        name,
        "source__$name",
        "Read source",
        "repository",
        Json.parseToJsonElement(schema) as JsonObject,
        permission = "READ",
        assigned = true
    )

    @Test fun contractChangesAreDistinctFromDescriptionsAndAssignments() {
        val before = listOf(tool("removed"), tool("read"), tool("metadata"))
        val after = listOf(tool("added"), tool("read", """{"type":"object","properties":{"path":{"type":"string"},"line":{"type":"integer"}},"required":["path","line"]}"""), tool("metadata").copy(assigned = false))
        val result = ProfileToolInventoryChanges.compare(before, after, 1, 2)
        assertEquals(listOf("added"), result.added)
        assertEquals(listOf("removed"), result.removed)
        assertEquals(listOf("read"), result.contractsChanged)
        assertEquals(listOf("metadata"), result.descriptionsChanged)
        assertEquals(4, result.count)
    }

    @Test fun documentationDoesNotInvalidateCompatibleExecutionHistory() {
        val original = tool("read")
        val documentation = tool("read", """{"description":"Clearer help","required":["path"],"properties":{"path":{"description":"A file","type":"string"}},"type":"object"}""")
        val changes = ProfileToolInventoryChanges.compare(listOf(original), listOf(documentation), 1, 2)
        assertEquals(original.fingerprint, documentation.fingerprint)
        assertEquals(emptyList<String>(), changes.contractsChanged)
        assertEquals(listOf("read"), changes.descriptionsChanged)
    }

    @Test fun successEndsTheFailureStreakWithoutErasingEarlierFailureEvidence() {
        val first = ProfileToolHealth.observe(null, "INVALID_ARGUMENTS", 10)
        val second = ProfileToolHealth.observe(first, "TIMEOUT", 20)
        assertEquals(2, second.consecutiveFailures)
        assertNull(second.lastSuccessAt)
        val recovered = ProfileToolHealth.observe(second, null, 30)
        assertEquals(0, recovered.consecutiveFailures)
        assertEquals(30L, recovered.lastSuccessAt)
        assertEquals(20L, recovered.lastFailureAt)
        assertEquals("TIMEOUT", recovered.lastError)
        assertEquals(1, recovered.successes)
        assertEquals(2, recovered.failures)
    }

    @Test fun newSchemaStartsWithoutBorrowedSuccesses() {
        val old = tool("read")
        val replacement = tool("read", """{"type":"object","properties":{"number":{"type":"integer"}},"required":["number"]}""")
        val history = mapOf(old.fingerprint to ProfileToolHealth.observe(null, null, 10))
        assertNull(history[replacement.fingerprint])
        val changes = ProfileToolInventoryChanges.compare(listOf(old), listOf(replacement), 1, 2)
        assertEquals(listOf("read"), changes.contractsChanged)
    }
}
