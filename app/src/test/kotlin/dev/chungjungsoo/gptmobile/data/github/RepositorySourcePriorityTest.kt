package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RepositorySourcePriorityTest {
    private fun entry(path: String) = buildJsonObject {
        put("path", path)
        put("type", "blob")
        put("mode", "100644")
    }

    @Test fun firstPartySourceAndTestsPrecedeAlphabeticallyEarlierVendorAssets() {
        val paths = listOf(
            "app/src/main/assets/MathJax/braille-d.js",
            "app/src/main/kotlin/example/Chat.kt",
            "app/src/test/kotlin/example/ChatTest.kt",
            "docs/architecture/repository-guide.md",
            "vendor/aa.ts",
            ".github/workflows/check.yml"
        )
        val ordered = RepositorySourcePriority.ordered(paths.reversed().map(::entry)).map { it.getValue("path").jsonPrimitive.content }
        assertEquals(paths.toSet(), ordered.toSet())
        assertEquals("app/src/main/kotlin/example/Chat.kt", ordered.first())
        assertTrue(ordered.indexOf("app/src/test/kotlin/example/ChatTest.kt") < ordered.indexOf(paths.first()))
        assertTrue(ordered.indexOf("docs/architecture/repository-guide.md") < ordered.indexOf("vendor/aa.ts"))
        assertEquals(ordered, RepositorySourcePriority.ordered(paths.map(::entry)).map { it.getValue("path").jsonPrimitive.content })
    }

    @Test fun qualificationUsesOnlyNamedSupportedSourceFilesAndSkipsSymlinks() {
        val entries = listOf(entry("README.md"), entry("src/a.kt"), entry("src/b.kt"), entry("src/c.kt"), entry("src/d.kt"), entry("src/e.kt")) +
            buildJsonObject {
                put("path", "src/0.kt")
                put("mode", "120000")
            }
        assertEquals(listOf("src/a.kt", "src/b.kt", "src/c.kt", "src/d.kt"), RepositorySourcePriority.sample(entries))
        assertTrue(RepositorySourcePriority.sample(listOf(entry("README.md"))).isEmpty())
        assertEquals(JsonPrimitive("100644"), entries.first()["mode"])
    }

    @Test fun generatedAuditInventoryIsDeferredWithoutLosingExplicitTaskFocus() {
        val generated = "app/src/main/kotlin/audit/AppAuditSourceInventory.kt"
        val implementation = "app/src/main/kotlin/runtime/ZRuntime.kt"
        val entries = listOf(generated, implementation).map(::entry)
        assertEquals(implementation, RepositorySourcePriority.ordered(entries).first().getValue("path").jsonPrimitive.content)
        assertEquals(generated, RepositorySourcePriority.ordered(entries, listOf(generated)).first().getValue("path").jsonPrimitive.content)
        assertEquals(5, RepositorySourcePriority.tier(generated))
    }

    @Test fun architectureAndBuildEntryPointsAreReadyBeforeBroadSourceEnrichment() {
        val paths = listOf("src/Alpha.kt", "README.md", "app/build.gradle.kts", "app/src/main/AndroidManifest.xml", "app/src/main/MainActivity.kt", "vendor/README.md")
        val ordered = RepositorySourcePriority.ordered(paths.map(::entry)).map { it.getValue("path").jsonPrimitive.content }
        assertTrue(ordered.indexOf("README.md") < ordered.indexOf("src/Alpha.kt"))
        assertTrue(ordered.indexOf("app/build.gradle.kts") < ordered.indexOf("src/Alpha.kt"))
        assertTrue(ordered.indexOf("app/src/main/AndroidManifest.xml") < ordered.indexOf("src/Alpha.kt"))
        assertEquals("vendor/README.md", ordered.last())
    }

    @Test fun tieredPreparationIncludesDiAndFeatureMapsBeforeProductionThenTestsAndDocs() {
        val paths = listOf("app/src/main/di/NetworkModule.kt", "docs/architecture/feature-map.json", "core-domain/src/main/kotlin/Model.kt", "app/src/test/kotlin/ModelTest.kt", ".github/workflows/test.yml", "docs/usage.md", "vendor/model.js")
        assertEquals(listOf(1, 1, 2, 3, 3, 3, 5), paths.map { RepositorySourcePriority.tier(it) })
        assertEquals(1, RepositorySourcePriority.tier("app/src/test/kotlin/ModelTest.kt", setOf("app/src/test/kotlin/ModelTest.kt")))
        val ordered = RepositorySourcePriority.ordered(paths.reversed().map(::entry), listOf("vendor/model.js")).map { it.getValue("path").jsonPrimitive.content }
        assertTrue(ordered.indexOf("vendor/model.js") < ordered.indexOf("core-domain/src/main/kotlin/Model.kt"))
    }

    @Test fun exactTaskPathsPrecedeGeneralArchitectureAndKeepInventoryMembership() {
        val paths = listOf("README.md", "app/build.gradle.kts", "app/src/main/kotlin/example/ZGitHubTool.kt", "src/A.kt")
        val focused = paths[2]
        val ordered = RepositorySourcePriority.ordered(paths.map(::entry), listOf(focused)).map { it.getValue("path").jsonPrimitive.content }
        assertEquals(focused, ordered.first())
        assertEquals(paths.toSet(), ordered.toSet())
        assertEquals(ordered, RepositorySourcePriority.ordered(paths.reversed().map(::entry), listOf(focused)).map { it.getValue("path").jsonPrimitive.content })
    }

    @Test fun focusedPathsAreBoundedAndPrHintsRequireTheSelectedHeadAndRepository() {
        assertEquals(listOf("src/Task.kt"), RepositorySourcePriority.focused(listOf("src/Task.kt", "../secret", "/absolute", "src\\other.kt", "src/.git/config", "src/Task.kt")))
        assertEquals(RepositorySourcePriority.MAX_FOCUSED_PATHS, RepositorySourcePriority.focused((1..500).map { "src/File$it.kt" }).size)
        val selected = GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
        fun packet(revision: String, repository: String) = buildJsonObject {
            put("expected_head", revision)
            put("pull_request", buildJsonObject { put("head", buildJsonObject { put("repo", buildJsonObject { put("full_name", repository) }) }) })
            put("files", kotlinx.serialization.json.JsonArray(listOf(buildJsonObject { put("filename", "src/Task.kt") })))
        }
        assertEquals(listOf("src/Task.kt"), RepositorySourcePriority.pullRequestPaths(selected, packet(selected.commitSha, "owner/repo")))
        assertTrue(RepositorySourcePriority.pullRequestPaths(selected, packet("b".repeat(40), "owner/repo")).isEmpty())
        assertTrue(RepositorySourcePriority.pullRequestPaths(selected, packet(selected.commitSha, "fork/repo")).isEmpty())
    }

    @Test fun stackFrameSelectsCurrentPackageAndRelatedTestsBeforeGeneralIndexing() {
        val implementation = "app/src/main/kotlin/example/AgentRunner.kt"
        val test = "app/src/test/kotlin/example/AgentRunnerTest.kt"
        val paths = listOf("README.md", "src/A.kt", "other/src/main/kotlin/unrelated/AgentRunner.kt", implementation, test, "vendor/AgentRunnerTest.kt")
        val hints = RepositorySourcePriority.requestPaths("Transport failure at example.AgentRunner.resume(AgentRunner.kt:43)")
        val resolved = RepositorySourcePriority.resolve(paths, hints)
        assertEquals(listOf(implementation), resolved)
        val ordered = RepositorySourcePriority.ordered(paths.reversed().map(::entry), resolved).map { it.getValue("path").jsonPrimitive.content }
        assertEquals(listOf(implementation, test), ordered.take(2))
        assertEquals(paths.toSet(), ordered.toSet())
        assertEquals("vendor/AgentRunnerTest.kt", ordered.last())
    }

    @Test fun ambiguousOrIncompleteTreeNeverInventsAnIncidentPath() {
        val paths = listOf("app/src/Worker.kt", "tools/src/Worker.kt", "app/src/Unique.kt")
        assertTrue(RepositorySourcePriority.resolve(paths, RepositorySourcePriority.requestPaths("Worker.kt:12")).isEmpty())
        assertTrue(RepositorySourcePriority.resolve(paths, listOf("Unique.kt"), treeComplete = false).isEmpty())
        assertEquals(listOf("app/src/Unique.kt"), RepositorySourcePriority.resolve(paths, listOf("app/src/Unique.kt"), treeComplete = false))
        assertTrue(RepositorySourcePriority.resolve(paths, listOf("../Unique.kt", "missing.kt")).isEmpty())
    }
}
