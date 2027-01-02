package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Build 155 resumed "Fix all issues" with four issue titles and read the same four texts again, one page at a time. */
class GitHubSavedResultsTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun issue(number: Int, body: String, extra: String = "") = json(
        """{"trusted":true,"success":true,"tool":"github_issue__api","arguments":{"action":"context","issue_number":$number$extra},"result":{"issue":{"url":"https://api.github.com/x","number":$number,"title":"Issue $number","state":"open","user":{"login":"owner","avatar_url":"https://a"},"body":"$body"}}}"""
    )

    @Test fun aResumedTaskGetsTheWholeTextOfEveryIssueItHasRead() {
        val receipts = linkedMapOf(
            "ev_1" to issue(4342, "Research price unknown"),
            "ev_2" to issue(4344, "Branch protection refused"),
            // The same issue again: the newest answer is enough.
            "ev_3" to issue(4342, "Research price unknown, updated", ""","verify_live":true"""),
            "ev_4" to json("""{"trusted":true,"success":true,"tool":"github_issue__api","arguments":{"view_cursor":"a:1:1536"},"result":{"fragments":[]}}"""),
            "ev_5" to JsonObject(issue(9, "Refused") + ("success" to JsonPrimitive(false))),
            "ev_6" to JsonObject(issue(10, "Untrusted") + ("trusted" to JsonPrimitive(false)))
        )
        val section = GitHubSavedResults.section(receipts) { true }
        assertTrue("Research price unknown, updated" in section)
        assertTrue("Branch protection refused" in section)
        assertEquals(1, Regex("\"number\":4342").findAll(section).count())
        listOf("view_cursor", "Refused\"", "Untrusted", "avatar_url", "api.github.com").forEach { assertFalse(it, it in section) }
        assertTrue(section.indexOf("4342") < section.indexOf("4344"))
    }

    @Test fun identicalSelectorsAtDifferentRepositoryRevisionsRemainSeparate() {
        val original = issue(42, "Original observation")
        val records = linkedMapOf(
            "first" to JsonObject(
                original + mapOf(
                    "binding" to JsonPrimitive("selected"),
                    "repository" to JsonPrimitive("owner/repo"),
                    "source_head_sha" to JsonPrimitive("a".repeat(40))
                )
            ),
            "second" to JsonObject(
                issue(42, "Second revision") + mapOf(
                    "binding" to JsonPrimitive("selected"),
                    "repository" to JsonPrimitive("owner/repo"),
                    "source_head_sha" to JsonPrimitive("b".repeat(40))
                )
            ),
            "third" to JsonObject(
                issue(42, "Other repository") + mapOf(
                    "binding" to JsonPrimitive("selected"),
                    "repository" to JsonPrimitive("owner/other"),
                    "source_head_sha" to JsonPrimitive("b".repeat(40))
                )
            )
        )
        val section = GitHubSavedResults.section(records) { true }
        for (body in listOf("Original observation", "Second revision", "Other repository")) {
            assertTrue(body, body in section)
        }
    }

    @Test fun selectedOlderEvidenceSurvivesTheWindowAndShowsItsHistoricalScope() {
        val old = JsonObject(
            issue(42, "Linked historical body") + mapOf(
                "repository" to JsonPrimitive("owner/repo"),
                "source_head_sha" to JsonPrimitive("a".repeat(40)),
                "observed_at_ms" to JsonPrimitive(1000)
            )
        )
        val newer = JsonObject(
            issue(42, "Newer observation") + mapOf(
                "repository" to JsonPrimitive("owner/repo"),
                "source_head_sha" to JsonPrimitive("a".repeat(40)),
                "observed_at_ms" to JsonPrimitive(2000)
            )
        )
        val records = linkedMapOf("linked" to old, "latest" to newer)
        (100..140).forEach { number -> records["ev_$number"] = issue(number, "Unrelated body") }
        val section = GitHubSavedResults.section(records, setOf("linked")) { true }
        assertTrue("Linked historical body" in section)
        assertTrue("historical projections, not current proof" in section)
        assertTrue("owner/repo" in section && "a".repeat(40) in section)
        assertTrue(section.indexOf("Linked historical body") < section.indexOf("Unrelated body"))
        val both = GitHubSavedResults.section(linkedMapOf("linked" to old, "latest" to newer), setOf("linked")) { true }
        assertTrue("Linked historical body" in both && "Newer observation" in both)
    }

    @Test fun distinctImmutableResultsArePreservedAndIdenticalPayloadsAreCollapsed() {
        val base = JsonObject(
            issue(42, "First immutable body") + mapOf(
                "immutable" to JsonPrimitive(true),
                "result_sha256" to JsonPrimitive("a".repeat(64))
            )
        )
        val different = JsonObject(
            issue(42, "Distinct immutable body") + mapOf(
                "immutable" to JsonPrimitive(true),
                "result_sha256" to JsonPrimitive("b".repeat(64))
            )
        )
        val records = linkedMapOf("old" to base, "duplicate" to base, "distinct" to different)
        val section = GitHubSavedResults.section(records) { true }
        assertEquals(1, Regex("First immutable body").findAll(section).count())
        assertTrue("Distinct immutable body" in section)
        assertFalse("old ·" in section)
        val linked = GitHubSavedResults.section(records, setOf("old")) { true }
        assertTrue("old ·" in linked)
        assertFalse("duplicate ·" in linked)
        assertTrue("Distinct immutable body" in linked)
    }

    @Test fun aRecordIsCompleteOrAbsent() {
        val receipts = linkedMapOf("ev_1" to issue(1, "small"), "ev_2" to issue(2, "x".repeat(2_000)), "ev_3" to issue(3, "y".repeat(20_000)))
        val tight = GitHubSavedResults.section(receipts) { it.length < 1_000 }
        assertTrue("small" in tight)
        assertFalse("xxx" in tight)
        assertFalse("yyy" in GitHubSavedResults.section(receipts) { true })
        assertEquals("", GitHubSavedResults.section(receipts) { false })
        assertEquals("", GitHubSavedResults.section(emptyMap()) { true })
    }

    @Test fun excludedLatestMutableResultNeverResurrectsAnOlderUnlinkedObservation() {
        val old = issue(42, "Outdated issue body")
        val latest = issue(42, "x".repeat(20_000))
        val records = linkedMapOf("old" to old, "latest" to latest, "other" to issue(43, "Independent evidence"))
        val section = GitHubSavedResults.section(records) { true }
        assertFalse("Outdated issue body" in section)
        assertTrue("Independent evidence" in section)
        val historical = GitHubSavedResults.section(records, setOf("old")) { true }
        assertTrue("Outdated issue body" in historical)
        assertTrue("historical projections, not current proof" in historical)
        val constrained = GitHubSavedResults.section(linkedMapOf("old" to old, "latest" to issue(42, "z".repeat(2_000)))) { it.length < 1_000 }
        assertFalse("Outdated issue body" in constrained)
    }

    @Test fun linkedNewestMutableObservationSuppressesEveryOlderUnlinkedVersion() {
        val records = linkedMapOf(
            "old" to issue(42, "Old unlinked body"),
            "middle" to issue(42, "Linked historical body"),
            "latest" to issue(42, "Current linked body")
        )
        val section = GitHubSavedResults.section(records, setOf("middle", "latest")) { true }
        assertTrue("Linked historical body" in section)
        assertTrue("Current linked body" in section)
        assertFalse("Old unlinked body" in section)
        val oversized = linkedMapOf(
            "old" to issue(42, "Old unlinked body"),
            "latest" to issue(42, "x".repeat(20_000))
        )
        assertFalse("Old unlinked body" in GitHubSavedResults.section(oversized, setOf("latest")) { true })
    }

    @Test fun incompleteLatestRootObservationCannotReviveAnOlderUnlinkedBody() {
        val old = issue(42, "Outdated issue body")
        val latest = JsonObject(old + ("result" to json("""{"fragments":[]}""")))
        val records = linkedMapOf("old" to old, "latest" to latest)
        assertEquals("", GitHubSavedResults.section(records) { true })
        assertTrue("Outdated issue body" in GitHubSavedResults.section(records, setOf("old")) { true })
    }

    @Test fun contextExcludedRecordsDoNotConsumeEveryAvailableReplaySlot() {
        val records = linkedMapOf("small" to issue(1, "Small retained observation"))
        repeat(30) { index ->
            records["large-$index"] = issue(index + 10, "x".repeat(2_000))
        }
        val section = GitHubSavedResults.section(records) { it.length < 1_000 }
        assertTrue("Small retained observation" in section)
        assertFalse("xxx" in section)
    }

    @Test fun malformedImmutableDigestsDoNotCollapseDistinctObservations() {
        val a = JsonObject(issue(42, "First observation") + mapOf("immutable" to JsonPrimitive(true), "result_sha256" to JsonPrimitive("invalid")))
        val b = JsonObject(issue(42, "Second observation") + mapOf("immutable" to JsonPrimitive(true), "result_sha256" to JsonPrimitive("invalid")))
        val section = GitHubSavedResults.section(linkedMapOf("a" to a, "b" to b)) { true }
        assertTrue("First observation" in section)
        assertTrue("Second observation" in section)
    }

    @Test fun onlyAWindowWithRoomReceivesTheSavedTexts() {
        val receipts = linkedMapOf("ev_1" to issue(4342, "Research price unknown"))
        val wide = GitHubContinuationBudget(200_000, 4_096, "System", emptyList(), 8_000)
        val prompt = GitHubExecutionContinuation.prompt("Fix all issues", "Fix all issues", receipts, null, budget = wide)
        assertTrue("Research price unknown" in prompt)
        assertTrue("Saved read results, newest first" in prompt)
        assertFalse("Saved read results" in GitHubExecutionContinuation.prompt("Fix all issues", "Fix all issues", receipts, null))
    }
}
