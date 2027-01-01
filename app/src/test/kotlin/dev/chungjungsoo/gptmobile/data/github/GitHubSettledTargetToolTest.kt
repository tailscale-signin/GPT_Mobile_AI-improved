package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSettledTargetToolTest {
    private val head = "a".repeat(40)
    private val binding = json("""{"repository":"owner/repo","branch":"feature","head_sha":"$head","pull_number":7}""")
    private val asked = json("""{"question":"Which PR branch should I use for the fixes?","options":[{"label":"PR #7"},{"label":"PR #9"}],"recommended":0}""")

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject

    private class Asked : AgentTool {
        var calls = 0
        override val definition = AgentToolDefinition("github_decide", "Ask the person", JsonObject(emptyMap()))
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            calls++
            return AgentToolResult(callId, ToolResultContent.Text("asked"), isError = true, errorCode = "GITHUB_CHOICE_PENDING")
        }
    }

    @Test fun theBranchThatTheRequestNamesIsAnsweredWithoutAskingThePerson() = runBlocking {
        val person = Asked()
        val result = GitHubSettledTargetTool(person) { binding }.execute("call", asked)
        val answer = (result.content as ToolResultContent.Json).value.jsonObject
        assertFalse(result.isError)
        assertEquals(0, person.calls)
        assertEquals(JsonPrimitive("feature"), answer["branch"])
        assertEquals(JsonPrimitive(7), answer["pull_number"])
        assertEquals("The answer is never an approval", JsonPrimitive(false), answer["authority_granted"])
    }

    @Test fun everyOtherChoiceStillGoesToThePerson() = runBlocking {
        for (arguments in listOf(
            json("""{"question":"Should I close issue #7 now?","options":[{"label":"Close it"},{"label":"Keep it open"}]}"""),
            json("""{"question":"Should I merge the PR?","options":[{"label":"Merge PR #7"},{"label":"Wait"}]}"""),
            JsonObject(asked + ("resolution" to JsonObject(emptyMap())))
        )) {
            val person = Asked()
            GitHubSettledTargetTool(person) { binding }.execute("call", arguments)
            assertEquals(arguments.toString(), 1, person.calls)
        }
        // Without an accepted target the person decides.
        for (target in listOf(null, JsonObject(binding - "head_sha"))) {
            val person = Asked()
            GitHubSettledTargetTool(person) { target }.execute("call", asked)
            assertEquals(1, person.calls)
        }
    }

    @Test fun aQuestionThatOffersAnActionPerPullRequestIsNotABranchQuestion() {
        fun question(text: String) = GitHubSettledTargetTool.asksForTarget(JsonObject(asked + ("question" to JsonPrimitive(text))))
        assertTrue(question("Which open pull request should receive the change?"))
        assertTrue(question("What branch do you mean?"))
        for (text in listOf("Which PR should I merge?", "Which branch should I delete?", "Should I close or update the PR?")) assertFalse(text, question(text))
    }

    @Test fun acceptedIssuePolicySettlesTheQuestionWithoutSelectingAnOptionOrApprovingAnything() = runBlocking {
        val request = "Examine all issues, fix them all, and then start closing them. As long as there was action taken, it should be considered resolved. Base it off the latest PR branch if available."
        val args = json("""{"question":"How should I handle open reports that are provider/infrastructure symptoms or lack enough evidence to map to a code defect before changing and closing issues?","options":[{"label":"Verified fixes only"},{"label":"Mitigate each report"},{"label":"Close after any action"}],"recommended":1}""")
        val person = Asked()
        val handler = GitHubSettledTargetTool(person, request) { null }
        val result = handler.execute("policy", args)
        val fact = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(0, person.calls)
        assertEquals(JsonPrimitive("ACTION_TAKEN"), fact["closure_policy"])
        assertEquals(JsonPrimitive(false), fact["authority_granted"])
        assertFalse("user_answer" in fact)
        assertFalse(result.dispatched)
        assertFalse(result.isError)
        for (question in listOf("Should I close issue #7 now?", "How should I handle reports requesting a release before closing issues?", "Should I approve the commit?")) {
            handler.execute("unsettled", JsonObject(args + ("question" to JsonPrimitive(question))))
        }
        handler.execute("typed", JsonObject(args + ("resolution" to JsonObject(emptyMap()))))
        GitHubSettledTargetTool(person, "Fix all issues. Close them only after tests pass.") { null }.execute("restricted", args)
        GitHubSettledTargetTool(person, "Review this example: \"$request\"") { null }.execute("quoted", args)
        assertEquals(6, person.calls)
    }
}
