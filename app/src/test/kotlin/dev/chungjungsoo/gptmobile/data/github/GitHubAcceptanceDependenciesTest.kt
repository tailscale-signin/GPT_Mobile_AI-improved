package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAcceptanceDependenciesTest {
    @Test fun onlyExplicitPendingDependenciesAcquireCountsAndRawIdentitiesNeverLeaveProjection() {
        val source = JsonObject(mapOf("pending_dependencies" to JsonArray(listOf(JsonPrimitive("private-source-name"), JsonPrimitive("private-source-name")))))
        val projected = GitHubAcceptanceDependencies.project(source)
        val observed = requireNotNull(GitHubAcceptanceDependencies.read(projected))
        assertEquals(1, observed.count)
        assertEquals(1, observed.hashes.size)
        assertTrue(observed.complete)
        assertFalse(projected.toString().contains("private-source-name"))
    }

    @Test fun absentMalformedAndExplicitlyEmptyDependenciesRemainDifferent() {
        val absent = GitHubAcceptanceDependencies.project(JsonObject(emptyMap()))
        assertTrue(GitHubAcceptanceDependencies.valid(absent))
        assertNull(GitHubAcceptanceDependencies.read(absent))
        val malformed = JsonObject(mapOf("pending_dependencies" to JsonArray(listOf(JsonPrimitive(42)))))
        assertNull(GitHubAcceptanceDependencies.read(GitHubAcceptanceDependencies.project(malformed)))
        val empty = JsonObject(mapOf("pending_dependencies" to JsonArray(emptyList())))
        assertEquals(GitHubAcceptanceDependencies.Observation(0, emptySet(), true), GitHubAcceptanceDependencies.read(GitHubAcceptanceDependencies.project(empty)))
    }

    @Test fun partialProjectionRetainsFullDistinctCountAndRejectsForgedCompleteness() {
        val source = JsonObject(mapOf("pending_dependencies" to JsonArray((1..40).map { JsonPrimitive("dependency-" + it) })))
        val projected = GitHubAcceptanceDependencies.project(source)
        val observed = requireNotNull(GitHubAcceptanceDependencies.read(projected))
        assertEquals(40, observed.count)
        assertEquals(32, observed.hashes.size)
        assertFalse(observed.complete)
        assertFalse(GitHubAcceptanceDependencies.valid(JsonObject(projected + ("pending_dependency_coverage" to JsonPrimitive("COMPLETE")))))
    }

    @Test fun orphanFieldsAndDuplicateHashesCannotPassValidation() {
        assertFalse(GitHubAcceptanceDependencies.valid(JsonObject(mapOf("pending_dependency_count" to JsonPrimitive(0)))))
        val source = JsonObject(mapOf("pending_dependencies" to JsonArray(listOf(JsonPrimitive("tool")))))
        val projected = GitHubAcceptanceDependencies.project(source)
        val hashes = projected["pending_dependency_hashes"] as JsonArray
        val duplicate = JsonObject(projected + mapOf("pending_dependency_count" to JsonPrimitive(2), "pending_dependency_hashes" to JsonArray(hashes + hashes)))
        assertFalse(GitHubAcceptanceDependencies.valid(duplicate))
    }
}
