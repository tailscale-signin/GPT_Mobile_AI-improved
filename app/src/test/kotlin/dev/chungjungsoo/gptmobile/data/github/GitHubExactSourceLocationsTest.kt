package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExactSourceLocationsTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject

    @Test fun failedStepCommandsSupplyExactPinnedReadCandidatesWithoutAnIndex() {
        val locations = GitHubReviewSourceHints.exactSourceLocations(json("""{"steps":[{"name":"Dependency audit","conclusion":"failure","command":"python3 scripts/audit_locked_dependencies.py --locked"}],"annotations":[{"source_path":"app/src/Runner.kt","start_line":120}]}"""))
        assertEquals(listOf("scripts/audit_locked_dependencies.py", "app/src/Runner.kt").map(::JsonPrimitive), locations.map { it["path"] })
    }

    @Test fun directSourceLocationsAreNotRepositoryExistenceOrRootCauseClaims() {
        val locations = GitHubReviewSourceHints.exactSourceLocations(json("""{"excerpt":"scripts/audit_locked_dependencies.py:42 exited with code 1; Failed.kt:8; https://other.example/scripts/remote.py","path":"../outside.py"}"""))
        assertEquals(1, locations.size)
        assertEquals(JsonPrimitive("scripts/audit_locked_dependencies.py"), locations.single()["path"])
        assertEquals(JsonPrimitive(34), locations.single()["start_line"])
        assertEquals(JsonPrimitive(193), locations.single()["end_line"])
        assertFalse("root_cause" in locations.single())
    }

    @Test fun extensionPrefixesCannotFabricateAnImmutableReadTargetOrLoseTheLineNumber() {
        val locations = GitHubReviewSourceHints.exactSourceLocations(
            json("""{"excerpt":"cfg/settings.json:42 ui/App.tsx:15 src/Test.jsx source/main.cpp libs/header.hpp scripts/build.gradle.kts:80 docs/config.json.bak web/src.ts.map a/b.kt/child src/Bad.kt_generated"}""")
        )
        assertEquals(
            listOf("cfg/settings.json", "ui/App.tsx", "src/Test.jsx", "source/main.cpp", "libs/header.hpp", "scripts/build.gradle.kts").map(::JsonPrimitive),
            locations.map { it["path"] }
        )
        assertEquals(listOf(34, 7, 1, 1, 1, 72).map(::JsonPrimitive), locations.map { it["start_line"] })
    }

    @Test fun ciUploadPathsDoNotDisplaceCompilerAndCommandLocations() {
        val logs = json(
            """{"excerpts":[{"text":"path: artifacts/inputs.json"},{"text":"artifacts/capture.json"},{"text":"python3 scripts/prepare.py > artifacts/status.json"},{"text":"src/Compile.kt:80:2"}],"annotations":[{"source_path":"artifacts/tracked.json","start_line":27}]}"""
        )
        val locations = GitHubReviewSourceHints.exactSourceLocations(logs, ciObservation = true)
        assertEquals(listOf("scripts/prepare.py", "src/Compile.kt", "artifacts/tracked.json").map(::JsonPrimitive), locations.map { it["path"] })
        val requested = GitHubReviewSourceHints.exactSourceLocations(json("""{"text":"Inspect artifacts/inputs.json"}"""))
        assertEquals(JsonPrimitive("artifacts/inputs.json"), requested.single()["path"])
    }

    // Report #4381: the app read the --output file of the failed command as if it were in the repository.
    @Test fun ciBuildOutputsAreNotRepositoryFiles() {
        val logs = json("""{"excerpts":[{"text":"Run python scripts/validation/qualify.py --aggregate build/inputs --output build/compatibility-matrix.json"},{"text":"app/build/reports/lint.json written"},{"text":"tools/build/Compile.kt:80:2"}]}""")
        val locations = GitHubReviewSourceHints.exactSourceLocations(logs, ciObservation = true)
        assertEquals(listOf("scripts/validation/qualify.py", "tools/build/Compile.kt").map(::JsonPrimitive), locations.map { it["path"] })
        assertEquals(JsonPrimitive("build/settings.json"), GitHubReviewSourceHints.exactSourceLocations(json("""{"text":"Inspect build/settings.json"}""")).single()["path"])
    }

    @Test fun directSourceReadsStillRequireAnImmutableHeadAndValidatedPath() {
        val location = GitHubReviewSourceHints.exactSourceLocations(json("""{"command":"python3 scripts/audit_locked_dependencies.py"}""")).single()
        val head = "a".repeat(40)
        val candidate = kotlinx.serialization.json.JsonObject(location + ("commit_sha" to JsonPrimitive(head)))
        val read = requireNotNull(GitHubReviewSourceQueue.hydrationRecipe("github_read", "owner", "repo", candidate))
        assertEquals(JsonPrimitive(head), read.getValue("arguments").jsonObject["commit_sha"])
        assertTrue(GitHubReviewSourceQueue.hydrationRecipe("github_read", "owner", "repo", kotlinx.serialization.json.JsonObject(candidate + ("commit_sha" to JsonPrimitive("main")))) == null)
    }
}
