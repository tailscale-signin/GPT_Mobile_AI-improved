package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubRoundPolicyTest {
    private fun parse(raw: String) = Json.parseToJsonElement(raw).jsonObject

    @Test fun schemaOrderIsIndependentOfPriorEvidenceAndDiscoveryRemainsAvailable() {
        val all = (1..32).map { "github_op_$it" }
        val expected = (all + "discover_tools").sorted()
        for (order in listOf(all, all.reversed(), all.drop(1) + all.first())) {
            assertEquals(expected, GitHubRoundPolicy.stable(order, listOf("discover_tools"), 330, { it }) { 10L })
        }
        assertNull(GitHubRoundPolicy.stable(all, listOf("discover_tools"), 329, { it }) { 10L })
        assertNull(GitHubRoundPolicy.stable(emptyList(), listOf("discover_tools"), 330, { it }) { 10L })
    }

    @Test fun unknownNamesNeverBecomeCallableOrTriggerAcquisition() {
        val known = setOf("github_issue", "github_read__selected")
        val selection = parse("""{"action":"acquire","names":["github_issue","github_read","github_read__selected","github_missing"]}""")
        assertEquals(
            parse("""{"catalog_only":true,"names":["github_issue","github_read__selected"]}"""),
            GitHubRoundPolicy.localSelection(selection, known)
        )
        assertEquals(parse("""{"catalog_only":true}"""), GitHubRoundPolicy.localSelection(selection, emptySet()))
        assertNull(GitHubRoundPolicy.localSelection(JsonObject(selection + ("catalog_only" to JsonPrimitive(false))), known))
        assertNull(GitHubRoundPolicy.localSelection(JsonObject(selection + ("action" to JsonPrimitive("delete"))), known))
        assertNull(GitHubRoundPolicy.localSelection(parse("""{"action":"acquire","names":["github_issue"]}"""), known))
        assertNull(GitHubRoundPolicy.localSelection(parse("""{"action":"acquire","names":["github_issue",false]}"""), known))
    }

    @Test fun everySuggestedCallMustStillMatchTheAdmittedContract() {
        val payload = parse(
            """{
                "continuation_call":{"tool":"discover_tools","arguments":{"inventory_cursor":12}},
                "acquisition_call":{"tool":"discover_tools","arguments":{"catalog_only":false}},
                "repository_context_call":{"name":"repository_graph__selected","arguments":{"action":"task_context_bundle"}}
            }"""
        )
        val visited = mutableListOf<String>()
        assertTrue(GitHubRoundPolicy.invalidSuggestions(payload, "discover_tools") { name, _ -> visited.add(name) }.isEmpty())
        assertEquals(3, visited.size)
        assertEquals(payload.keys, GitHubRoundPolicy.invalidSuggestions(payload, "discover_tools") { _, _ -> false })
        assertEquals(setOf("acquisition_call"), GitHubRoundPolicy.invalidSuggestions(payload, "discover_tools") { _, args -> "catalog_only" !in args })
        val replaced = parse(
            """{
                "continuation_call":{"tool":"github_commit","arguments":{}},
                "acquisition_call":{"tool":"discover_tools","arguments":false},
                "repository_context_call":{"name":"repository_graph__selected","arguments":{"action":"delete"}}
            }"""
        )
        assertEquals(replaced.keys, GitHubRoundPolicy.invalidSuggestions(replaced, "discover_tools") { _, _ -> true })
    }

    @Test fun issueLaneIsBoundedByProfileAndOtherLanesRetainTheirWindow() {
        val lane = "github:account:github_issue"
        assertEquals(8, GitHubRoundPolicy.initialLaneWidth(lane, 12, 8))
        assertEquals(6, GitHubRoundPolicy.initialLaneWidth(lane, 8, 6))
        assertEquals(3, GitHubRoundPolicy.initialLaneWidth(lane, 3, 8))
        assertEquals(5, GitHubRoundPolicy.initialLaneWidth("github:account:github_ci", 8, 8))
        assertEquals(5, GitHubRoundPolicy.initialLaneWidth("unknown", 8, 8))
    }

    @Test fun sourceReplayIsPreservedUntilWithinTenPercentOfItsMeasuredLimit() {
        assertTrue(GitHubRoundPolicy.keepReplay(900, 1000))
        assertFalse(GitHubRoundPolicy.keepReplay(901, 1000))
        assertFalse(GitHubRoundPolicy.keepReplay(0, 0))
        assertTrue(GitHubRoundPolicy.keepReplay(1_800_000_000, 2_000_000_000))
        assertFalse(GitHubRoundPolicy.keepReplay(Int.MAX_VALUE, Int.MAX_VALUE))
    }
}
