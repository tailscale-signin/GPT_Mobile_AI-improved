package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProgressiveToolCatalog
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReadFrontierTest {
    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
    private fun call(tool: String, arguments: String) = ProviderEvent.ToolCall("call", tool, json(arguments))
    private val read = call("github_context", """{"action":"branches"}""")

    @Test fun onlyAReadCanBePinnedWithoutALookup() {
        assertTrue(GitHubReadFrontier.observation(read))
        assertTrue(GitHubReadFrontier.observation(call("github_watch_checks", """{"run_id":1,"wait_timeout_seconds":5}""")))
        assertFalse(GitHubReadFrontier.observation(call("repository_graph", """{"action":"index","map_source":"phone"}""")))
        assertFalse(GitHubReadFrontier.observation(call("github_commit", """{"action":"branch"}""")))
        assertFalse(GitHubReadFrontier.observation(call("github_context", """{"action":"resolve","ref":"another-branch"}""")))
    }

    @Test fun aReadRunsOnceWhateverItsOutcomeWas() {
        val failed = json("""{"tool":"github_context","success":false,"arguments":{"action":"branches"}}""")
        assertTrue(GitHubReadFrontier.alreadyRun(read, listOf(failed)))
        assertFalse(GitHubReadFrontier.alreadyRun(call("github_context", """{"action":"branches","page":2}"""), listOf(failed)))
        assertFalse(GitHubReadFrontier.alreadyRun(call("github_ci", """{"action":"branches"}"""), listOf(failed)))
    }

    @Test fun aLocalPageSpendsASampleButARefusedRequestDoesNot() {
        assertTrue(GitHubReadFrontier.samplesPage(json("""{"dispatched":false,"success":true}""")))
        assertTrue(GitHubReadFrontier.samplesPage(json("""{"dispatched":true,"success":false}""")))
        assertFalse(GitHubReadFrontier.samplesPage(json("""{"dispatched":false,"success":false}""")))
    }

    @Test fun everyRepeatedGrantCostsANewRead() {
        val grants = GitHubReadFrontier.Grants()
        assertTrue(grants.claim(read, 7))
        assertFalse(grants.claim(read, 7))
        assertTrue(grants.claim(read, 8))
        assertFalse(grants.claim(read, 8))
        assertTrue(grants.claim(call("github_context", """{"action":"commits"}"""), 8))
    }

    @Test fun aContractWithOneOperationIsItsOwnProjection() {
        val watch = GitHubOperationTool.definition("github_watch_checks")
        assertEquals(watch, GitHubActionSchema.project(watch, ""))
        assertNull(GitHubActionSchema.project(watch, "runs"))
        assertNull(GitHubActionSchema.project(GitHubOperationTool.definition("github_ci"), ""))
        val definitions = listOf(watch, GitHubOperationTool.definition("github_commit"))
        val directory = requireNotNull(ProgressiveToolCatalog.create(definitions, "test github tools", githubMode = true, contextCeilingTokens = 32_768))
        assertNotNull(directory.admitRecoveryAction(watch, ""))
        assertNull(directory.admitRecoveryAction(definitions.last(), "branch"))
    }

    @Test fun aRequestKeepsItsMaskedTextApartFromAnEqualLengthRequest() {
        val quoted = "test all tools\n> not read only"
        val first = GitHubRequestMaterial.prose(quoted)
        assertEquals(first, GitHubRequestMaterial.prose(quoted))
        assertFalse("read only" in first)
        assertEquals("test github tools", GitHubRequestMaterial.prose("test github tools"))
        assertEquals("test github tools", GitHubRequestMaterial.prose("test github tools"))
    }

    @Test fun oneEvaluationServesAFullSuiteCheckpoint() = kotlinx.coroutines.runBlocking {
        val cache = GitHubEvidenceEpochCache(maximumCharacters = 3 * 1024 * 1024)
        val key = json("""{"receipts":"a"}""")
        val checkpoint = JsonObject(mapOf("capabilities" to JsonPrimitive("x".repeat(1_100_000))))
        var evaluations = 0
        repeat(3) {
            cache.resolve(key) {
                evaluations++
                checkpoint
            }
        }
        assertEquals(1, evaluations)
        cache.resolve(json("""{"receipts":"b"}""")) {
            evaluations++
            checkpoint
        }
        assertEquals(2, evaluations)
        assertTrue(cache.releaseOptionalMemory() > 0)
    }
}
