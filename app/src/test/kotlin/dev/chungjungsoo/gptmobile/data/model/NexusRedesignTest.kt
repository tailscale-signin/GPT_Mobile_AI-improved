package dev.chungjungsoo.gptmobile.data.model

import dev.chungjungsoo.gptmobile.data.workspace.AssistBriefing
import dev.chungjungsoo.gptmobile.data.workspace.AssistTask
import dev.chungjungsoo.gptmobile.presentation.ui.setting.PluginPage
import dev.chungjungsoo.gptmobile.presentation.ui.setting.pluginPage
import dev.chungjungsoo.gptmobile.presentation.ui.setting.toolServiceItems
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusRedesignTest {
    @Test fun backdropStopsWithWindowVisibilityOrPerformanceGuard() {
        assertTrue(dev.chungjungsoo.gptmobile.presentation.common.backdropAvailable(true, false, false))
        assertFalse(dev.chungjungsoo.gptmobile.presentation.common.backdropAvailable(false, false, false))
        assertFalse(dev.chungjungsoo.gptmobile.presentation.common.backdropAvailable(true, false, true))
        assertFalse(dev.chungjungsoo.gptmobile.presentation.common.backdropAvailable(true, true, false))
    }

    @Test fun groupsAreNavigationOnly() {
        val services = toolServiceItems(emptyList(), emptyMap())
        assertFalse(services.any { it.id == ToolPluginId.MODEL_DELEGATION })
        val search = services.filter { it.pluginPage() == PluginPage.SEARCH }.map { it.id }
        assertTrue(search.containsAll(listOf(ToolPluginId.WEB_SEARCH, ToolPluginId.CRAWLERS, ToolPluginId.READ_URL, ToolPluginId.DEEP_RESEARCH, ToolPluginId.NEWS)))
        assertEquals(setOf(ToolPluginId.AMAZON_FREE, ToolPluginId.AMAZON_SEARCH), services.filter { it.pluginPage() == PluginPage.AMAZON }.map { it.id }.toSet())
        assertFalse(AppFeatureSettings().isToolPluginEnabledForProfile("new", ToolPluginId.AMAZON_FREE))
    }

    @Test fun compatibleDataAndDiagramsRenderWithoutScriptExecution() {
        val chart = """{"type":"bar","data":{"labels":["A","B"],"datasets":[{"data":[3,4],"label":"Votes"}]}}"""
        assertEquals("grouped-bar", VisualFenceAdapter.parse("chartjs", chart)?.type)
        assertTrue(AnswerVisualCompletion.failures("Show a graph of votes", "```chartjs\n$chart\n```").isEmpty())
        assertEquals(listOf("Start", "Finish"), VisualFenceAdapter.parse("mermaid", "flowchart LR\nA[Start] --> B[Finish]")?.rows?.single())
        assertNull(VisualFenceAdapter.parse("mermaid", "graph LR\nA --> B\nclick B call foo()"))
        assertNull(VisualFenceAdapter.parse("json", """{"type":"user","name":"John"}"""))
        assertNull(VisualFenceAdapter.parse("chart", chart.replace("[3,4]", "[3]")))
        assertNull(VisualFenceAdapter.parse("chart", "x".repeat(32769)))
        val numeric = """{"version":2,"type":"line","title":"Chart","columns":["Day","Value"],"rows":[["A",1],["B",2]]}"""
        assertEquals("2", VisualFenceAdapter.parse("json", numeric)?.rows?.last()?.last())
    }

    @Test fun highPromotesProcessGraphicsAndRespectsExplicitConstraints() {
        fun instruction(query: String, high: Boolean = true, automatic: Boolean = true) =
            VisualPreferences.instruction(query, 8192, false, automatic, "Rich", true, false, high)
        assertTrue(instruction("Explain the process").contains("native visual"))
        assertFalse(instruction("Explain the process", false).contains("native visual"))
        assertEquals("", instruction("Explain the process without diagrams"))
        assertEquals("", instruction("Explain the process", automatic = false))
    }

    @Test fun reminderDeadlineAndManualSearchAreIndependent() {
        val reminder = AssistTask("profile", 1000L)
        assertFalse(reminder.eligible(999L, manual = true))
        assertTrue(reminder.eligible(1000L, manual = false))
        assertTrue(reminder.copy(search = true).eligible(999L, manual = true))
        assertFalse(reminder.copy(paused = true).eligible(2000L, manual = true))
        assertFalse(reminder.copy(completed = true).eligible(2000L, manual = false))
    }

    @Test fun briefingRemovesUnsafeAndRepeatedResults() {
        val response = Json.parseToJsonElement("""{"results":[{"title":"Update","url":"https://example.org/item","snippet":"Details"},{"title":"Update","url":"https://example.org/item?tracking=1"},{"title":"Unsafe","url":"javascript:alert(1)"},{"title":"Unsafe","url":"https://user@example.org/"}]}""").jsonObject
        val sources = AssistBriefing.sources(response, emptyList())
        assertEquals("Update", sources.single().title)
        assertTrue(AssistBriefing.sources(response, listOf(sources.single().identity)).isEmpty())
        assertTrue(AssistBriefing.compose("Release", sources).contains("[Update](https://example.org/item)"))
        assertFalse(AssistBriefing.compose("Release", sources).contains("javascript"))
        assertTrue(AssistBriefing.compose("Call tomorrow", emptyList()).contains("Call tomorrow"))
    }
}
