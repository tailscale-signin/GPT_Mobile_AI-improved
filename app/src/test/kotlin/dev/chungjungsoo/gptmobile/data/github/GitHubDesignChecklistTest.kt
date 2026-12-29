package dev.chungjungsoo.gptmobile.data.github

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubDesignChecklistTest {
    private val design = GitHubDesign(
        "dashboard",
        "Dashboard",
        features = listOf(
            GitHubDesignFeature("base", "Base", mandatory = true),
            GitHubDesignFeature("chart", "Chart", recommended = true, dependencies = listOf("base")),
            GitHubDesignFeature("compact", "Compact", recommended = true, alternativeGroup = "layout"),
            GitHubDesignFeature("detail", "Detailed", alternativeGroup = "layout"),
            GitHubDesignFeature("export", "Export", dependencies = listOf("chart"), conflicts = listOf("detail"))
        )
    )

    @Test fun onlyExplicitImplementationCommandsNeedTheirOwnTrackedTurn() {
        assertEquals(GitHubDesignChecklist.Implementation.ALL, GitHubDesignChecklist.implementationCommand(" Implement ALL! "))
        assertEquals(GitHubDesignChecklist.Implementation.ALL, GitHubDesignChecklist.implementationCommand("implement everything."))
        assertEquals(GitHubDesignChecklist.Implementation.SELECTED, GitHubDesignChecklist.implementationCommand("implement selected"))
        assertNull(GitHubDesignChecklist.implementationCommand("Do not implement all"))
        assertNull(GitHubDesignChecklist.implementationCommand("Implement all of the requested changes in this answer"))
        assertNull(GitHubDesignChecklist.implementationCommand("select all"))
    }

    @Test fun recommendationsIncludeDependenciesAndKeepOneAlternative() {
        assertEquals(setOf("base", "chart", "compact"), GitHubDesignChecklist.initial(design).selected)
        val all = GitHubDesignChecklist.change(GitHubDesignChecklist.initial(design), design.features.map { it.id })
        assertFalse("detail" in all.selected)
        assertTrue("export" in all.selected)
    }

    @Test fun changingAlternativeAndRemovingDependencyPreserveConstraints() {
        val initial = GitHubDesignChecklist.initial(design)
        val detailed = GitHubDesignChecklist.toggle(initial, "detail")
        assertTrue("detail" in detailed.selected)
        assertFalse("compact" in detailed.selected)
        val withExport = GitHubDesignChecklist.toggle(initial, "export")
        val withoutChart = GitHubDesignChecklist.toggle(withExport, "chart")
        assertFalse("chart" in withoutChart.selected)
        assertFalse("export" in withoutChart.selected)
        assertEquals(withExport.selected, GitHubDesignChecklist.undo(withoutChart).selected)
        assertEquals(withoutChart.selected, GitHubDesignChecklist.redo(GitHubDesignChecklist.undo(withoutChart)).selected)
        assertEquals(withoutChart, GitHubDesignChecklist.toggle(withoutChart, "base"))
    }

    @Test fun cyclesAndMalformedBlocksCannotBecomeExecutableDesigns() {
        val cyclic = design.copy(features = listOf(GitHubDesignFeature("a", "A", mandatory = true, dependencies = listOf("b")), GitHubDesignFeature("b", "B", dependencies = listOf("a"))))
        val block = "EOF"
        assertTrue(GitHubDesignChecklist.compatible(cyclic, listOf("a")).isEmpty())
        assertNull(GitHubDesignChecklist.parse("```github-design\n{broken}\n```"))
        assertNull(GitHubDesignChecklist.parse(block))
    }

    @Test fun revisionsKeepChoicesAndHistoryWithoutSelectingPreviouslyExcludedFeatures() {
        val initial = GitHubDesignChecklist.toggle(GitHubDesignChecklist.initial(design), "chart")
        val revised = GitHubDesignChecklist.revise(initial, design.copy(revision = 2, features = design.features + GitHubDesignFeature("new", "New", recommended = true)))
        assertFalse("chart" in revised.selected)
        assertTrue("new" in revised.selected)
        assertEquals(listOf(design), revised.previous)
        assertEquals(revised, GitHubDesignChecklist.decode(GitHubDesignChecklist.encode(revised)))
    }

    @Test fun commandsAndRequestsRespectExcludedFeatures() {
        val initial = GitHubDesignChecklist.initial(design)
        val removed = requireNotNull(GitHubDesignChecklist.selectionCommand(initial, "Remove feature 2"))
        assertFalse("chart" in removed.selected)
        assertNull(GitHubDesignChecklist.selectionCommand(initial, "What is feature 2?"))
        val request = GitHubDesignChecklist.implementationRequest(removed)
        assertTrue(request.contains("Excluded optional features: chart"))
        assertFalse(request.contains("- chart:"))
    }

    @Test fun largeDesignsAndStreamingFencesAreBounded() {
        val large = design.copy(features = (1..150).map { GitHubDesignFeature("f$it", "Feature $it", recommended = it % 2 == 0) })
        val json = kotlinx.serialization.json.Json.encodeToString(GitHubDesign.serializer(), large)
        val fence = "```github-design\n$json\n```"
        assertNull(GitHubDesignChecklist.parse(fence.dropLast(1)))
        assertEquals(150, GitHubDesignChecklist.parse(fence)?.features?.size)
        assertEquals(75, GitHubDesignChecklist.initial(large).selected.size)
        assertEquals("Before", GitHubDesignChecklist.visibleText("Before\n$fence"))
    }

    @Test fun designIntentAvoidsExecutionAndGeneralQuestions() {
        assertTrue(GitHubDesignChecklist.instruction("Design a dashboard").isNotBlank())
        assertEquals("", GitHubDesignChecklist.instruction("Implement everything"))
        assertEquals("", GitHubDesignChecklist.instruction("What is the time?"))
    }

    @Test fun preferencesAreAppliedOnlyWithConsentAndWithinTheSameDesign() {
        val choices = mapOf("dashboard:chart" to false, "other:export" to true)
        assertTrue("chart" in GitHubDesignChecklist.applyPreferences(design, GitHubDesignPreferences(false, choices)).selected)
        val learned = GitHubDesignChecklist.applyPreferences(design, GitHubDesignPreferences(true, choices))
        assertFalse("chart" in learned.selected)
        assertFalse("export" in learned.selected)
        assertTrue(learned.learnPreferences)
        val saved = GitHubDesignPreferences(true, choices)
        assertEquals(saved, GitHubDesignChecklist.decodePreferences(GitHubDesignChecklist.encodePreferences(saved)))
    }
}
