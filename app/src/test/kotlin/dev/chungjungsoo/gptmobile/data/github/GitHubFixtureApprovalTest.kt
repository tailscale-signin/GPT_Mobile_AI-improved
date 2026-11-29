package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFixtureApprovalTest {
    private val sha = "a".repeat(40)
    private val task = "Test all GitHub tools\n${GitHubIntegrationTestMode.MUTATION.marker}"
    private val context = GitHubConversationContext("account", "owner", "repo", "main", sha, "profile")
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject
    private fun tool(name: String, vararg actions: String) = AgentToolDefinition(name, name, json("""{"properties":{"action":{"enum":${JsonArray(actions.map(::JsonPrimitive))}}}}"""))
    private val tools = listOf(tool("github_context", "status"), tool("github_commit", "branch", "delete_branch"))
    private val source get() = json("""{"receipt_id":"source","binding":"task","repository":"owner/repo","trusted":true,"success":true,"dispatched":true,"evidence_origin":"LIVE","tool":"github_context","arguments":{"action":"status"},"result":{"branch":"main","commit_sha":"$sha","repository":{"full_name":"owner/repo","default_branch":"main","private":true,"topics":["gpt-mobile-integration-fixtures"]}}}""")
    private val receipts get() = mapOf("source" to source)
    private val policy get() = GitHubTestChecklist.fixtureApprovalPreflight(GitHubDecisionMode.AUTO_APPROVE, "task", "owner/repo", "main", json("{}"))
    private fun plan() = requireNotNull(GitHubIntegrationPreflight.approvalPlan(task, receipts, tools, policy))
    private suspend fun resolve(decisions: GitHubChatDecisions, request: Boolean, value: JsonObject = plan(), run: String = "run") =
        GitHubFixtureApproval.resolve(decisions, value, context, 7, 11, run, "conversation", request)

    @Test fun exactConsentSurvivesRestartAndUnlocksOnlyTheDisplayedFixtureRecipe() = runBlocking {
        val directory = Files.createTempDirectory("github-fixture-consent").toFile()
        try {
            val originalPolicy = policy.toString()
            val pending = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            assertNull(resolve(pending, request = false))
            assertEquals(JsonPrimitive("PENDING"), requireNotNull(resolve(pending, request = true))["state"])
            val card = pending.decisions.value.single()
            assertNotNull(card.fixturePlan)
            assertTrue(card.notificationActions().isEmpty())
            assertTrue(GitHubFixtureApproval.render(requireNotNull(card.fixturePlan)).contains(sha))
            assertTrue(GitHubFixtureApproval.render(requireNotNull(card.fixturePlan)).contains("delete_branch"))
            assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, 100, policy))

            val answering = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            answering.load()
            assertTrue(answering.respond(card.id, 7, card.workspace, option = 0).accepted)
            val resumed = GitHubChatDecisions(GitHubRepositoryStateStore(directory))
            val consent = requireNotNull(resolve(resumed, request = false, run = "resumed-run"))
            assertEquals(JsonPrimitive("APPROVED"), consent["state"])
            val approved = JsonObject(policy + ("exact_fixture_consent" to consent))
            assertTrue(GitHubFixtureApproval.approved(plan(), approved))
            val next = requireNotNull(GitHubTestChecklist.nextCall(task, tools, receipts, 100, approved))
            assertEquals(JsonPrimitive("branch"), next.arguments["action"])
            assertEquals(plan()["target_branch"], next.arguments["branch"])
            assertEquals(originalPolicy, policy.toString())
            assertEquals(JsonPrimitive("EXACT_PLAN_APPROVED"), GitHubTestChecklist.checkpoint(task, receipts, tools, 100, approved).getValue("preparation").jsonObject.getValue("fixture_approval_plan").jsonObject["approval_state"])
            assertFalse(GitHubIntegrationTestMode.automaticFixturePolicyAllowed(task))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun decliningThePlanLeavesReadsInScopeAndWritesUnexecuted() = runBlocking {
        val decisions = GitHubChatDecisions(GitHubRepositoryStateStore())
        resolve(decisions, request = true)
        val card = decisions.decisions.value.single()
        decisions.respond(card.id, 7, card.workspace, option = 1)
        val declined = JsonObject(policy + ("exact_fixture_consent" to requireNotNull(resolve(decisions, request = false))))
        assertNull(GitHubTestChecklist.nextCall(task, tools, receipts, 100, declined))
        val rows = GitHubTestChecklist.rows(receipts, tools, task, declined).map { it.jsonObject }
        assertTrue(rows.single { it["id"] == JsonPrimitive("github_context:status") }["required"] == JsonPrimitive(true))
        assertTrue(rows.filter { it["test_lane"] == JsonPrimitive("FIXTURE") }.all { it["required"] == JsonPrimitive(false) && it["exclusion_reason"] == JsonPrimitive("EXCLUDED_BY_DECLINED_FIXTURE_PLAN") })
    }

    @Test fun suggestionAndCustomAnswersCannotApproveFixturePlans() = runBlocking {
        val decisions = GitHubChatDecisions(GitHubRepositoryStateStore())
        resolve(decisions, request = true)
        val original = decisions.decisions.value.single()
        val separate = decisions.request(original.copy(id = "suggestion", recommended = 0), useSuggestion = true, waitForAnswer = false)
        assertNull(separate.answer)
        assertFalse(separate.automatic)
        assertTrue(runCatching { decisions.respond(original.id, 7, original.workspace, customAnswer = "Approve this fixture plan") }.isFailure)
        assertNull(decisions.decisions.value.first { it.id == original.id }.answer)
    }

    @Test fun consentCannotBeReusedForChangedSourceTargetOrRepository() = runBlocking {
        val decisions = GitHubChatDecisions(GitHubRepositoryStateStore())
        resolve(decisions, request = true)
        val card = decisions.decisions.value.single()
        decisions.respond(card.id, 7, card.workspace, option = 0)
        val approved = JsonObject(policy + ("exact_fixture_consent" to requireNotNull(resolve(decisions, request = false))))
        for ((field, value) in listOf("source_revision" to "b".repeat(40), "target_branch" to "codex-self-test/${"c".repeat(20)}", "repository" to "other/repo")) {
            val changed = JsonObject(GitHubFixtureApproval.canonical(plan()) + (field to JsonPrimitive(value)))
            val signed = JsonObject(changed + ("plan_id" to JsonPrimitive("fixture_plan_" + GitHubEvidenceBook.digest(changed.toString()).take(24))))
            assertFalse(GitHubFixtureApproval.approved(signed, approved))
            if (field != "repository") assertNull(resolve(decisions, request = false, value = signed))
        }
    }
}
