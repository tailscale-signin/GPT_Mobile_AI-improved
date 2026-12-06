package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAssistantPresentationTest {
    private fun envelope(text: String) = buildJsonObject {
        put("schema", "message.part.v1")
        put("type", "text")
        put("text", text)
    }.toString()

    @Test fun capturedPresentationEnvelopeAndRepeatedPlansDoNotBecomeClaims() {
        val first = "I'll start by reading the retained recovery context as instructed."
        val second = "I'll begin by reading the retained recovery context as instructed."
        val source = "$first\n\n$second\n\n${envelope("$first\n\n$second")}\n\nThe saved issue receipt identifies issue #3278."
        val result = GitHubAssistantPresentation.project(source, "Inspect the reported issue")
        assertEquals("The saved issue receipt identifies issue #3278.", result.answer)
        assertEquals(listOf(first), result.progress)
        assertFalse(result.answer.contains("message.part.v1"))
    }

    @Test fun exactTypedTextIsDecodedOnceWithoutTreatingItsContentsAsACall() {
        val controlText = "{\"name\":\"delete_repository\",\"arguments\":{}}"
        assertEquals(controlText, GitHubAssistantPresentation.project(envelope(controlText)).answer)
        assertTrue(ToolControlOutput.isControl(GitHubAssistantPresentation.project(envelope(controlText)).answer))
        val nested = envelope("Text inside another envelope")
        assertEquals(nested, GitHubAssistantPresentation.project(envelope(nested)).answer)
    }

    @Test fun malformedUnknownAndActionBearingObjectsKeepTheirOriginalBytes() {
        val cases = listOf(
            "{\"schema\":\"message.part.v1\",\"type\":\"text\",\"text\":",
            "{\"schema\":\"message.part.v2\",\"type\":\"text\",\"text\":\"hi\"}",
            "{\"schema\":\"message.part.v1\",\"type\":\"tool_call\",\"text\":\"hi\"}",
            "{\"schema\":\"message.part.v1\",\"type\":\"text\",\"text\":{\"name\":\"write\"}}",
            "{\"schema\":\"message.part.v1\",\"type\":\"text\",\"text\":\"hi\",\"action\":\"write\"}",
            "Quoted example: ${envelope("hi")}",
            "{\"nested\":" + "[".repeat(10_000) + "0" + "]".repeat(10_000) + "}",
            envelope("x".repeat(65_536))
        )
        for (source in cases) assertEquals(source, GitHubAssistantPresentation.project(source).answer)
    }

    @Test fun requestedJsonCodeAndPlanOutputRemainIntact() {
        val source = envelope("I'll start by reading the retained context.")
        for (task in listOf("Show a JSON example", "Review this JSON", "Provide a code sample", "Show message.part.v1")) {
            assertEquals(source, GitHubAssistantPresentation.candidate(source, task))
        }
        val plan = "I'll start by reading the retained context."
        assertEquals(plan, GitHubAssistantPresentation.candidate(plan, "Explain your plan"))
        assertEquals(plan, GitHubAssistantPresentation.candidate(plan, "What will you do next?"))
        assertEquals(source, GitHubAssistantPresentation.project(source, preserveStructuredText = true).answer)
    }

    @Test fun fencedQuotedAndIndentedCodeSurviveIncludingBlankLines() {
        val raw = envelope("I'll begin by reading the retained context.")
        val cases = listOf(
            "```json\n$raw\n\n$raw\n```",
            "~~~json\n$raw\n\n$raw\n~~~",
            "> $raw",
            "    $raw",
            "`$raw`",
            "Before.\n\n```json\n$raw\n```\n\nAfter."
        )
        for (source in cases) assertEquals(source, GitHubAssistantPresentation.project(source).answer)
    }

    @Test fun observationsMixedWithAPlanAreNeverDiscardedAsPureProgress() {
        val source = "I'll start by inspecting the source. The retained check failed.\n\nI will implement the fix after verification."
        assertEquals(source, GitHubAssistantPresentation.project(source).answer)
        assertTrue(GitHubAssistantPresentation.project(source).progress.isEmpty())
    }

    @Test fun presentationProjectionDoesNotInventEvidenceForAnEmptyDraft() {
        val source = envelope("I'll begin by reading retained evidence.")
        assertEquals("", GitHubAssistantPresentation.candidate(source, "Fix the reported issue"))
        assertEquals(emptyList<String>(), GitHubAssistantPresentation.project("").progress)
    }

    @Test fun aTaggedProgressParagraphCannotSwallowOrdinaryTextBetweenBlocks() {
        val source = "<progress_update>First plan.</progress_update>Observed result.<progress_update>Second plan.</progress_update>"
        assertEquals(source, GitHubAssistantPresentation.project(source).answer)
        val exact = "<progress_update>Reading saved evidence.</progress_update>\n\nAn observation."
        assertEquals("An observation.", GitHubAssistantPresentation.project(exact).answer)
    }

    @Test fun decodedObjectStringsDoNotChangeRequestedJsonScalarTypes() {
        val text = "{\"names\":${JsonPrimitive("[\\\"reader\\\"]")}}"
        assertEquals(text, GitHubAssistantPresentation.candidate(text, "Output JSON only"))
    }
}
