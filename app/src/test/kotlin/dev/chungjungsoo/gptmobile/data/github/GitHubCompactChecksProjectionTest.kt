package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCompactChecksProjectionTest {
    private val head = "a".repeat(40)
    private val request = Json.parseToJsonElement("""{"action":"checks","commit_sha":"$head","response_detail":"compact","page":1,"per_page":100}""").jsonObject
    private val source = Json.parseToJsonElement(
        """{"commit_sha":"$head","page":1,"per_page":100,"has_more":false,"checks":1,"statuses":1,
            "check_details":{"total_count":1,"check_runs":[{"id":1,"name":"build","head_sha":"$head","status":"completed","conclusion":"success","app":{"id":7,"description":"private metadata"},"output":{"summary":"large output"}}]},
            "status_details":{"total_count":1,"statuses":[{"id":2,"context":"legacy","state":"success","description":"ready","creator":{"login":"bot"}}]}}"""
    ).jsonObject

    @Test
    fun compactChecksKeepIdentityAndStateForAcceptance() {
        val projected = GitHubResultProjection.project("github_context", request, source)
        assertFalse(projected.toString().contains("large output"))
        assertFalse(projected.toString().contains("private metadata"))
        assertFalse(projected.toString().contains("creator"))
        val receipt = Json.parseToJsonElement(
            """{"tool":"github_context","arguments":{"action":"checks","commit_sha":"$head","page":1,"per_page":100},"success":true,"trusted":true,"observed_at_ms":1000,"epoch":1}"""
        ).jsonObject
        val withResult = kotlinx.serialization.json.JsonObject(receipt + ("result" to projected))
        val inventory = GitHubStatusEvidence.checks(mapOf("check" to withResult), head, 1001, 1)
        assertTrue(inventory.complete)
        assertEquals(1, inventory.observedChecks)
        assertEquals(1, inventory.observedStatuses)
        assertEquals(1, inventory.outcomes["success"] ?: 0)
    }

    @Test
    fun fullDetailAndMissingEvidenceRemainDistinct() {
        val full = kotlinx.serialization.json.JsonObject(request + ("response_detail" to JsonPrimitive("full")))
        assertEquals(source, GitHubResultProjection.project("github_context", full, source))
        val missing = kotlinx.serialization.json.JsonObject(source - setOf("check_details", "status_details"))
        val receipt = Json.parseToJsonElement(
            """{"tool":"github_context","arguments":{"action":"checks","commit_sha":"$head","page":1,"per_page":100},"success":true,"trusted":true,"observed_at_ms":1000,"epoch":1}"""
        ).jsonObject
        val withResult = kotlinx.serialization.json.JsonObject(receipt + ("result" to missing))
        assertFalse(GitHubStatusEvidence.checks(mapOf("check" to withResult), head, 1001, 1).complete)
    }
}
