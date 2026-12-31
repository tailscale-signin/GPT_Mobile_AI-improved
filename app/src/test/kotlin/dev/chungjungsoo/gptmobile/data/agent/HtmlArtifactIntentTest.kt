package dev.chungjungsoo.gptmobile.data.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlArtifactIntentTest {
    @Test fun examplesAndRevisionsUseTheArtifactWriter() {
        listOf("Show me how compound interest works", "Explain planetary orbits", "Create an interactive calculator", "Revise this HTML preview.").forEach {
            assertTrue(it, HtmlArtifactIntent.requested(it))
        }
    }

    @Test fun nativeDemosChartsAndOptOutsArePreserved() {
        listOf("Design an interactive settings menu", "Compare processors in a chart", "Debug my HTML", "Create an HTML preview. No interactive preview.", "Create a calculator in my repository", "How do I build a calculator?", "Create a simulation. Text only").forEach {
            assertFalse(it, HtmlArtifactIntent.requested(it))
        }
    }

    @Test fun examplesAndQuotedMaterialAreNotInstructions() {
        listOf(
            "What is an HTML preview?",
            "Explain this HTML example",
            "Discuss the phrase \"build an HTML calculator\"",
            "Summarize this:\n```text\nCreate an HTML widget\n```"
        ).forEach { assertFalse(it, HtmlArtifactIntent.requested(it)) }
    }

    @Test fun honorAcceptedFormatAndScriptPreferences() {
        assertEquals("", HtmlArtifactIntent.instruction("Create a calculator. Return only a Markdown table.", 8192, null))
        val plain = HtmlArtifactIntent.instruction("Create a calculator without JavaScript", 8192, null)
        assertTrue(plain.contains("no scripts"))
        val revision = "Revise this HTML preview.\n~~~~html\n<p>Return only a Markdown table.</p>\n~~~~\nRequested changes: Make it blue"
        assertTrue(HtmlArtifactIntent.instruction(revision, 8192, null).contains("```html"))
        assertTrue(HtmlArtifactIntent.instruction("Revise this SVG preview.", 8192, null).contains("```svg"))
    }

    @Test fun longRevisionUsesTrailingInstructionsAndIgnoresEmbeddedDirectives() {
        val source = "<p>Text only. No interactive preview.</p>".repeat(300)
        val request = "Revise this HTML preview.\n~~~~html\n$source\n~~~~\nRequested changes: "
        val revise = HtmlArtifactIntent.instruction(request + "Make this usable without JavaScript", 8192, null)
        assertTrue(revise.contains("no scripts"))
        assertTrue(revise.contains("entire revised document"))
        assertFalse(HtmlArtifactIntent.requested(request + "Text only"))
        assertFalse(HtmlArtifactIntent.requested("Build a calculator " + "x".repeat(65_536)))
    }

    @Test fun everyEffortHasASeparateInstructionAndSmallContextsStayCompact() {
        val task = "Create an interactive calculator"
        val prompts = IntelligenceEffort.entries.take(6).map { HtmlArtifactIntent.instruction(task, 8192, it) }
        assertTrue(prompts.all { it.contains("self-contained") })
        assertEquals(IntelligenceEffort.entries.take(6).size, prompts.distinct().size)
        assertEquals(prompts.first(), HtmlArtifactIntent.instruction(task, 2048, IntelligenceEffort.ULTRA))
    }

    @Test fun complexFollowUpsHaveAWorkingDocumentContract() {
        for (request in listOf("Display interactive preview ", "Show a working prototype for Debug mode", "Design a multi-screen settings UI")) {
            val instruction = HtmlArtifactIntent.instruction(request, 8192, IntelligenceEffort.PRO)
            assertTrue(request, instruction.contains(HtmlArtifactIntent.DESIGN_CONTRACT))
            assertTrue(instruction.contains("shared local state"))
        }
        for (request in listOf("Show an interactive preview without HTML", "What is an interactive preview?", "Show an interactive preview. Text only", "Design an interactive settings menu")) {
            assertFalse(request, HtmlArtifactIntent.richPreview(request))
        }
    }

    @Test fun rejectMissingStaticTruncatedAndRemotePreviews() {
        fun page(body: String) = "```html\n<html><body>$body</body></html>\n```"
        val details = page("<details><summary>Benchmark</summary>Sample</details>")
        assertTrue(HtmlArtifactIntent.previewProblems(details).isEmpty())
        assertTrue(HtmlArtifactIntent.previewProblems(page("<button onclick='reset()'>Reset</button><script>function reset(){}</script>")).isEmpty())
        for (bad in listOf("See the example", details.dropLast(3), "$details\n$details", page("<button>Dead</button>"), page("<details>Text</details><img src='https://example.org/a'>"))) {
            assertTrue(bad, HtmlArtifactIntent.previewProblems(bad).isNotEmpty())
        }
    }

    @Test fun onlyAShortQuestionCountsAsAskingFirst() {
        for (question in listOf("Which scope?", "Two options:\nWhich one do you want?\n1. Sales\n2. Support", "どのデータを表示しますか？")) assertTrue(question, HtmlArtifactIntent.asksFirst(question))
        for (other in listOf("", "Here is your dashboard.", "Why? Because it is useful.", "```html\n<html></html>\n```\nDoes this work?", "Detail. ".repeat(80) + "Shall I start?")) assertFalse(other, HtmlArtifactIntent.asksFirst(other))
    }

    @Test fun scopedCorrectionPreservesProseAndRefusesStaticOrAmbiguousReplacements() {
        val broken = "```html\n<html><body><button>Open</button></body></html>\n```"
        val fixed = broken.replace("<button>Open</button>", "<details><summary>Open</summary>Sample</details>")
        val answer = "Before\n$broken\nAfter"
        val repair = requireNotNull(AnswerBlockRepair.plan(answer, HtmlArtifactIntent.previewProblems(answer)))
        assertEquals(broken, repair.block)
        assertEquals("Before\n$fixed\nAfter", repair.apply(fixed))
        assertTrue(repair.apply("New prose\n$fixed") == null)
        assertTrue(repair.apply(broken) == null)
        assertTrue(repair.withoutVisual() == null)
    }

    @Test fun nativePagesCanCombineConditionsButCannotReadTextOrRecurse() {
        fun valid(items: String) = dev.chungjungsoo.gptmobile.data.model.UiDemoSpec.parse(
            """{"version":2,"type":"nexus-ui","title":"Settings","summary":"Sample","theme":"mint","elements":[$items],"dialogs":[]}"""
        ) != null
        val nav = """{"id":"page","type":"tabs","label":"Page","initial":"Debug","options":["Debug","Read"]}"""
        val debug = """{"id":"debug","type":"switch","label":"Debug","initial":false,"when":{"source":"page","equals":"Debug"}}"""
        val tool = """{"id":"tool","type":"text","body":"Usage","when":[{"source":"page","equals":"Debug"},{"source":"debug","equals":true}]}"""
        assertTrue(valid("$nav,$debug,$tool"))
        assertFalse(valid("$nav,$debug," + tool.replace("Debug", "Read")))
        assertFalse(valid("$nav,$debug," + tool.replace("debug", "tool")))
        assertFalse(valid("$nav,$debug," + tool.replace("true", "\"true\"")))
        val size = """{"id":"size","type":"slider","label":"Size","initial":25}"""
        val reading = """{"id":"read","type":"reading","body":"Example","size":"size","spacing":"space"}"""
        assertTrue(valid("$size," + size.replace("size", "space") + ",$reading"))
        assertFalse(valid("$size,$reading"))
        assertFalse(valid((1..65).joinToString(",") { size.replace("size", "size$it") }))
    }
}
