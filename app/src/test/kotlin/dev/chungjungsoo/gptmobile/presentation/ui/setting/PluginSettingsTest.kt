package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkMode
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkOutcome
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkRun
import dev.chungjungsoo.gptmobile.data.benchmark.BenchmarkSample
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import dev.chungjungsoo.gptmobile.data.model.ReadingTextSize
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginSettingsTest {
    @Test
    fun pluginSwitchesApplyAcrossProfiles() {
        val on = AppFeatureSettings().withProfileToolPluginEnabled("first", ToolPluginId.WEB_SEARCH, true)
        assertTrue(on.isToolPluginEnabledForProfile("first", ToolPluginId.WEB_SEARCH))
        assertTrue(on.isToolPluginEnabledForProfile("second", ToolPluginId.WEB_SEARCH))
        val off = on.withProfileToolPluginEnabled("second", ToolPluginId.WEB_SEARCH, false)
        assertFalse(off.isToolPluginEnabledForProfile("first", ToolPluginId.WEB_SEARCH))
        assertFalse(off.isToolPluginEnabledForProfile("second", ToolPluginId.WEB_SEARCH))
    }

    @Test
    fun readingPreviewScrollsWithControlsWhenTextNeedsMoreRoom() {
        assertTrue(scrollReadingPreview(480, 1f, ReadingTextSize.COMPACT))
        assertFalse(scrollReadingPreview(760, 1f, ReadingTextSize.COMFORTABLE))
        assertTrue(scrollReadingPreview(760, 1f, ReadingTextSize.LARGE))
        assertTrue(scrollReadingPreview(900, 1.3f, ReadingTextSize.LARGE))
        assertFalse(scrollReadingPreview(1024, 1f, ReadingTextSize.LARGE))
    }

    @Test
    fun workspaceSearchIncludesEngineAliasesAndHonorsFilters() {
        fun find(query: String, filter: ToolkitFilter) = sortedWorkspacePlugins(AppFeatureSettings(), false, query, filter, ToolkitSort.NAME)
        for (term in listOf("qnn", "LiteRT-LM", " offline  models ", "Local AI Engine")) {
            assertEquals(listOf(WorkspacePlugin.LOCAL), find(term, ToolkitFilter.PLUGINS))
            assertTrue(find(term, ToolkitFilter.ENABLED).isEmpty())
        }
        assertEquals(listOf(WorkspacePlugin.GATEWAY), find("windows pc", ToolkitFilter.ENABLED))
        assertEquals(listOf(WorkspacePlugin.ULTRA), find("multi-agent", ToolkitFilter.ALL))
        assertTrue(find("", ToolkitFilter.MCP).isEmpty())
    }

    @Test
    fun workspaceSortPrioritizesOnlyOutstandingSetupAndEnabledPlugins() {
        val features = AppFeatureSettings(localModelsEnabled = true, gatewayVerifiedConnections = mapOf("pc" to "verified"))
        fun sorted(settings: AppFeatureSettings, available: Boolean, sort: ToolkitSort) = sortedWorkspacePlugins(settings, available, "", ToolkitFilter.ALL, sort)
        assertEquals(WorkspacePlugin.LOCAL, sorted(features, false, ToolkitSort.SETUP).first())
        assertEquals(WorkspacePlugin.GATEWAY, sorted(features, true, ToolkitSort.SETUP).first())
        val ultra = features.copy(gatewayPluginEnabled = false, ultraIntelligenceEnabled = true)
        assertEquals(WorkspacePlugin.GATEWAY, sorted(ultra, false, ToolkitSort.ENABLED).last())
        assertEquals(WorkspacePlugin.GATEWAY, sorted(ultra, false, ToolkitSort.NAME).first())
    }

    @Test
    fun switchesRemainDiscoverableWhenTheirContentIsHidden() {
        val entries = SettingsSearchRegistry.entries
        assertTrue(entries.single { it.key == "debug.switch" }.visibleForDebug(false))
        for (key in listOf("debug.logs", "debug.live", "statistics", "benchmarks")) {
            val entry = entries.single { it.key == key }
            assertFalse(entry.visibleForDebug(false))
            assertTrue(entry.visibleForDebug(true))
        }
        val recall = entries.single { it.key == "debug.MEMORY_RECALL" }
        assertFalse(recall.visibleForDebug(debugEnabled = true, memoryEnabled = false))
        assertFalse(recall.visibleForDebug(debugEnabled = false, memoryEnabled = true))
        assertTrue(recall.visibleForDebug(debugEnabled = true, memoryEnabled = true))
        assertTrue(matchesOverview(entries.single { it.key == "overview" }.title))
        assertTrue(matchesOverview("settings   summary"))
        assertFalse(matchesOverview("notifications"))
    }

    @Test
    fun benchmarkMatchesTrialsByIdentityAndIgnoresSingleSidedSuccess() {
        val passing = BenchmarkSample("a", "Shared label", "test", BenchmarkOutcome.PASSED, durationMs = 300L)
        val failed = passing.copy(testId = "b", outcome = BenchmarkOutcome.FAILED)
        val latest = BenchmarkRun("new", "profile", "Profile", "provider", "model", "config", false, BenchmarkMode.QUICK, 2L, listOf(passing, failed))
        val previous = latest.copy(id = "old", startedAt = 1L, samples = listOf(passing, passing.copy(testId = "b")))
        assertTrue(comparableBenchmark(latest, previous))
        assertFalse(comparableBenchmark(latest, previous.copy(profileUid = "other")))
        assertFalse(comparableBenchmark(latest, previous.copy(samples = previous.samples.reversed())))
        assertEquals(listOf(0), matchedBenchmarkTrials(latest.samples, previous.samples))
        assertEquals(emptyList<Int>(), matchedBenchmarkTrials(latest.samples, previous.samples.reversed()))
    }

    @Test
    fun benchmarkHistoryDropsWarmupsAndPartialRunsBeforeChoosingBaselines() {
        val trial = BenchmarkSample("case", "Case", "test", BenchmarkOutcome.PASSED, durationMs = 200L)
        val warmup = trial.copy(warmup = true, durationMs = 9000L)
        val old = BenchmarkRun("old", "profile", "Profile", "provider", "model", "config", false, BenchmarkMode.QUICK, 1L, listOf(trial))
        val latest = old.copy(id = "new", startedAt = 2L, samples = listOf(warmup, trial))
        val history = measuredBenchmarkHistory(
            listOf(
                old,
                latest.copy(id = "retest", targetedRetestOfRunId = "old"),
                latest.copy(id = "warming", samples = listOf(warmup)),
                latest.copy(id = "aborted", canceled = true),
                latest.copy(id = "pending", finished = false),
                latest.copy(id = "stopped", stoppedReason = "offline"),
                latest
            )
        )
        assertEquals(listOf("new", "old"), history.map { it.id })
        assertEquals(listOf(trial), history.first().samples)
        assertEquals(2, latest.samples.size)
        val current = history.first()
        assertTrue(comparableBenchmark(current, old))
        assertFalse(comparableBenchmark(current, old.copy(device = "another device")))
        assertFalse(comparableBenchmark(current, old.copy(networkPolicy = "different")))
        assertFalse(comparableBenchmark(current, old.copy(samples = listOf(trial.copy(requestedReasoningEffort = "high")))))
        assertFalse(comparableBenchmark(current, old.copy(samples = listOf(trial.copy(requestedOutputTokens = 128)))))
    }

    @Test
    fun defaultsAndAdvancedDestinations() {
        val defaults = AppFeatureSettings()
        assertTrue(defaults.gatewayPluginEnabled)
        assertFalse(defaults.localModelsEnabled)
        assertFalse(defaults.showSettingsOverview)
        assertFalse(defaults.ultraIntelligenceEnabled)
        val keys = visibleAdvancedKeys(defaults)
        assertTrue(keys.size + 1 in 10..20)
        assertTrue(keys.all { key -> advancedTargets.any { it.key == key } })
        assertFalse("ultra" in keys)
        assertEquals(keys + "ultra", visibleAdvancedKeys(defaults.copy(ultraIntelligenceEnabled = true)))
        assertFalse(SettingsSearchRegistry.entries.any { it.key == "debug.runs" })
    }

    @Test
    fun portablePreferencesSurviveChangesToOtherFields() {
        val defaults = AppFeatureSettings()
        val changed = defaults.copy(
            gatewayPluginEnabled = false,
            localModelsEnabled = true,
            ultraIntelligenceEnabled = true,
            showSettingsOverview = true
        )
        val raw = FeatureSettingsJson.merge(null, defaults, changed)
        val restored = FeatureSettingsJson.decode(FeatureSettingsJson.merge(raw, changed, changed.copy(compactChatList = true)))
        assertFalse(restored.gatewayPluginEnabled)
        assertTrue(restored.localModelsEnabled)
        assertTrue(restored.ultraIntelligenceEnabled)
        assertTrue(restored.showSettingsOverview)
        assertTrue(restored.compactChatList)
    }
}
