package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubChangeImpactTest {
    private val sha = "a".repeat(40)
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
    private fun result(extra: String = "", nodes: String = "[]") = json("""{"graph":{"repository":"owner/repo","commit_sha":"$sha","coverage_complete":true},"paths":[{"path":"src/Store.kt","distance":0}],"nodes":$nodes$extra}""")
    private fun project(value: JsonObject) = GitHubChangeImpact.project(value, "owner/repo", sha, listOf("src/Store.kt"))

    @Test fun unindexedSeedNeverBecomesCompleteJustBecauseItAppearsInPaths() {
        val impact = project(result(nodes = """[{"path":"src/Store.kt","indexed":false}]"""))
        assertEquals(listOf("src/Store.kt"), impact.missingPaths)
        assertFalse(impact.coverageComplete)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEvidenceFromAnotherRepositoryBeforeDisplayingIt() {
        project(result().let { JsonObject(it + ("graph" to json("""{"repository":"fork/repo","commit_sha":"$sha"}"""))) })
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEvidenceFromAnotherRevisionBeforeDisplayingIt() {
        GitHubChangeImpact.project(result(), "owner/repo", "b".repeat(40), listOf("src/Store.kt"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun branchMovementRequiresARefreshedProposal() {
        project(result(",\"stale\":true"))
    }

    @Test fun compilerEvidenceMustMatchSourceAndCannotClaimTestExecution() {
        val compiler = """, "compiler_impact":{"source_sha":"$sha","status":"COMPILER_BACKED","confidence":"JVM_INVOKE_INSTRUCTION","test_execution":"NOT_RUN","tests":[{"path":"src/test/StoreTest.kt","chain":["testMethod","write"]}]}"""
        val impact = project(result(compiler))
        assertTrue(impact.compilerAvailable)
        assertTrue(impact.paths.first().test)
        assertTrue(impact.paths.first().compilerBacked)
        assertTrue(impact.limitation.contains("still need to run"))
        assertFalse(project(result(compiler.replace(sha, "b".repeat(40)))).compilerAvailable)
        assertFalse(project(result(compiler.replace("NOT_RUN", "PASSED"))).compilerAvailable)
    }

    @Test fun truncatedRelationshipSearchRemainsPartialEvenWithCompleteSourceCollection() {
        val impact = project(result(",\"impact_search_complete\":false"))
        assertTrue(impact.truncated)
        assertFalse(impact.coverageComplete)
    }

    @Test fun retainsTestCandidatesUnderTheResultCapAndDropsUnsafePaths() {
        val rows = (0..80).map { json("""{"path":"src/Impl$it.kt","distance":1}""") } + listOf(
            json("""{"path":"src/test/StoreTest.kt","distance":3}"""),
            json("""{"path":"../private","distance":0}""")
        )
        val value = JsonObject(result() + mapOf("paths" to JsonArray(rows), "unindexed_paths" to JsonArray(listOf(JsonPrimitive("src/Store.kt")))))
        val impact = project(value)
        assertEquals(60, impact.paths.size)
        assertEquals("src/test/StoreTest.kt", impact.paths.first().path)
        assertTrue(impact.truncated)
        assertFalse(impact.paths.any { it.path == "../private" })
        assertFalse(impact.coverageComplete)
    }
}
