package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubOrganizationDiscoveryTest {
    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun arguments(page: Int = 1, size: Int = 30) = buildJsonObject {
        put("organization", "example")
        put("per_page", size)
        put("page", page)
        if (page > 1) {
            put("expected_account_id", 10)
            put("expected_organization_id", 20)
            put("expected_account_binding", "a".repeat(64))
        }
    }
    private fun repository(id: Int, permissions: Boolean = true) = json("""{"id":$id,"name":"repo$id","full_name":"example/repo$id","private":true,"default_branch":"main","owner":{"id":20,"login":"example","private_note":"PRIVATE_OWNER"},"private_note":"PRIVATE_REPO"${if (permissions) ",\"permissions\":{\"pull\":true,\"push\":false,\"admin\":false,\"private_note\":\"PRIVATE_PERMISSION\"}" else ""}}""")

    private suspend fun inspect(
        args: JsonObject = arguments(),
        records: List<JsonElement> = listOf(repository(1)),
        account: JsonObject = json("""{"id":10,"login":"reader","email":"PRIVATE_EMAIL"}"""),
        organization: JsonObject = json("""{"id":20,"login":"example","type":"Organization","billing_email":"PRIVATE_BILLING"}"""),
        link: String? = null,
        binding: String = "a".repeat(64),
        calls: MutableList<String> = mutableListOf(),
        live: suspend () -> Unit = {},
        afterRead: (String) -> Unit = {}
    ): JsonObject {
        val pagination = GitHubRestPagination()
        return GitHubOrganizationDiscovery.inspect(args, accountBinding = binding, read = { path ->
            calls += path
            val body = when {
                path == "/user" -> account
                path == "/orgs/example" -> organization
                path.startsWith("/orgs/example/repos?") -> JsonArray(records).also { pagination.observe(it, "https://api.github.com", path, link, "test-authority") }
                else -> error("Unexpected account discovery path")
            }
            afterRead(path)
            body
        }, pagination = pagination::fields, requireCurrent = live)
    }

    @Test fun accountAndOrganizationAreVerifiedBeforeOnlyTheirRepositoriesAreProjected() = runBlocking {
        val calls = mutableListOf<String>()
        val result = inspect(calls = calls)
        assertEquals(listOf("/user", "/orgs/example", "/orgs/example/repos?type=all&sort=full_name&direction=asc&per_page=30&page=1"), calls)
        assertEquals(JsonPrimitive(10), result["account_id"])
        assertEquals(JsonPrimitive(20), result["organization_id"])
        val row = result.getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive(false), row.getValue("permissions").jsonObject["push"])
        assertEquals(JsonPrimitive("REPORTED_BY_GITHUB"), row["permission_observation"])
        assertEquals(JsonPrimitive(false), result["grants_write_authority"])
        assertEquals(JsonPrimitive(true), result["inventory_complete"])
        assertFalse(result.toString().contains("PRIVATE_"))
    }

    @Test fun continuationRetainsOriginalAccountOrganizationAndExactPageSize() = runBlocking {
        val link = "<https://api.github.com/orgs/example/repos?type=all&sort=full_name&direction=asc&per_page=2&page=2>; rel=\"next\""
        val first = inspect(arguments(size = 2), listOf(repository(1), repository(2)), link = link)
        val next = first.getValue("continuation").jsonObject
        assertEquals(JsonPrimitive(10), next["expected_account_id"])
        assertEquals(JsonPrimitive(20), next["expected_organization_id"])
        assertEquals(JsonPrimitive(2), next["page"])
        assertEquals(JsonPrimitive(2), next["per_page"])
        val last = inspect(next, listOf(repository(3)))
        assertEquals(JsonPrimitive(false), last["has_more"])
        assertEquals(JsonPrimitive(true), last["terminal_page_observed"])
        // The shared traversal layer establishes coverage of preceding pages.
        assertEquals(JsonPrimitive(false), last["inventory_complete"])
        assertEquals(GitHubOrganizationDiscovery.queryIdentity(arguments(size = 2), first), GitHubOrganizationDiscovery.queryIdentity(next))
        assertNotEquals(GitHubOrganizationDiscovery.queryIdentity(next), GitHubOrganizationDiscovery.queryIdentity(JsonObject(next + ("expected_account_id" to JsonPrimitive(11)))))
    }

    @Test fun changedAccountOrOrganizationStopsBeforeRepositoryDiscovery() = runBlocking {
        val accountCalls = mutableListOf<String>()
        assertTrue(runCatching { inspect(arguments(page = 2), account = json("""{"id":11}"""), calls = accountCalls) }.isFailure)
        assertEquals(listOf("/user"), accountCalls)
        val orgCalls = mutableListOf<String>()
        assertTrue(runCatching { inspect(arguments(page = 2), organization = json("""{"id":21,"login":"example","type":"Organization"}"""), calls = orgCalls) }.isFailure)
        assertEquals(listOf("/user", "/orgs/example"), orgCalls)
        assertTrue(runCatching { inspect(JsonObject(arguments(page = 2) - "expected_account_id")) }.isFailure)
    }

    @Test fun credentialRotationAfterAResponseCannotDeliverTheInventory() = runBlocking {
        var current = true
        val calls = mutableListOf<String>()
        val failure = runCatching {
            inspect(calls = calls, live = { check(current) { "Connection changed" } }, afterRead = { path -> if ("/repos?" in path) current = false })
        }
        assertTrue(failure.isFailure)
        assertEquals(3, calls.size)
    }

    @Test fun changedCredentialForTheSameAccountCannotResumeOrCombinePages() = runBlocking {
        val first = inspect(arguments(size = 1))
        val continuation = first.getValue("continuation").jsonObject
        val calls = mutableListOf<String>()
        assertTrue(runCatching { inspect(continuation, binding = "b".repeat(64), calls = calls) }.isFailure)
        assertTrue(calls.isEmpty())
        val changed = JsonObject(continuation + ("expected_account_binding" to JsonPrimitive("b".repeat(64))))
        assertNotEquals(GitHubOrganizationDiscovery.queryIdentity(continuation), GitHubOrganizationDiscovery.queryIdentity(changed))
    }

    @Test fun savedOrganizationBindingRejectsChangedOrMissingAuthorityWithoutAdoptingIt() {
        val source = json("""{"saved_view_source_action":"list_organization_repositories","saved_view_account_binding":"${"a".repeat(64)}"}""")
        GitHubOrganizationDiscovery.requireSavedBinding(source, "a".repeat(64))
        assertTrue(runCatching { GitHubOrganizationDiscovery.requireSavedBinding(source, "b".repeat(64)) }.isFailure)
        assertTrue(runCatching { GitHubOrganizationDiscovery.requireSavedBinding(JsonObject(source - "saved_view_account_binding"), "a".repeat(64)) }.isFailure)
        assertTrue(runCatching { GitHubOrganizationDiscovery.requireSavedBinding(JsonObject(source + ("saved_view_account_binding" to JsonPrimitive("invalid"))), "invalid") }.isFailure)
        // Other retained operations retain their existing owner authorization.
        GitHubOrganizationDiscovery.requireSavedBinding(json("""{"saved_view_source_action":"read_code"}"""), "a".repeat(64))
    }

    @Test fun crossOrganizationRecordsDuplicateIdsAndMalformedPermissionsAreRejected() = runBlocking {
        val original = repository(1)
        val invalid = listOf(
            listOf(JsonObject(original + ("full_name" to JsonPrimitive("other/repo1")))),
            listOf(JsonObject(original + ("owner" to json("""{"id":99,"login":"example"}""")))),
            listOf(original, original),
            listOf(JsonObject(original + ("private" to JsonPrimitive("true")))),
            listOf(JsonObject(original + ("permissions" to json("""{"admin":"true"}"""))))
        )
        for (rows in invalid) assertTrue(runCatching { inspect(records = rows) }.isFailure)
        val unknown = inspect(records = listOf(repository(1, permissions = false))).getValue("items").jsonArray.single().jsonObject
        assertEquals(JsonPrimitive("NOT_REPORTED"), unknown["permission_observation"])
        assertFalse("permissions" in unknown)
    }

    @Test fun continuationCannotChangeItsOriginOrganizationFiltersOrPageSize() = runBlocking {
        val prefix = "https://api.github.com/orgs/example/repos?type=all&sort=full_name&direction=asc&per_page=2&page=2"
        for (url in listOf(prefix.replace("api.github.com", "other.example"), prefix.replace("orgs/example", "orgs/other"), prefix.replace("type=all", "type=private"), prefix.replace("per_page=2", "per_page=1"), prefix.replace("page=2", "page=8"))) {
            assertTrue(runCatching { inspect(arguments(size = 2), listOf(repository(1), repository(2)), link = "<$url>; rel=\"next\"") }.isFailure)
        }
    }

    @Test fun privateAccessDenialIsNeverConvertedToAnEmptyRepositoryPage() = runBlocking {
        var reads = 0
        val result = runCatching {
            GitHubOrganizationDiscovery.inspect(arguments(), accountBinding = "a".repeat(64), read = {
                reads++
                error("HTTP permission rejection")
            }, pagination = { _, _, _ -> null }, requireCurrent = {})
        }
        assertTrue(result.isFailure)
        assertEquals(1, reads)
        val empty = inspect(records = emptyList())
        assertEquals(JsonPrimitive(true), empty["inventory_complete"])
        assertEquals(JsonPrimitive(0), empty["returned"])
    }

    @Test fun thousandsOfRepositoriesRemainReadableThroughExplicitBoundedPages() = runBlocking {
        var args = arguments(size = 100)
        val seen = mutableSetOf<Int>()
        var page = 1
        while (true) {
            val rows = ((page - 1) * 100 + 1..minOf(1501, page * 100)).map { repository(it) }
            val result = inspect(args, rows)
            assertTrue(result.toString().encodeToByteArray().size <= 256 * 1024)
            result.getValue("items").jsonArray.forEach { seen += it.jsonObject.getValue("id").toString().toInt() }
            if (result["has_more"] == JsonPrimitive(false)) break
            args = result.getValue("continuation").jsonObject
            assertEquals(JsonPrimitive(++page), args["page"])
        }
        assertEquals((1..1501).toSet(), seen)
        assertEquals(16, page)
    }

    @Test fun invalidOrganizationAndExhaustedPageLimitCannotDispatchOrClaimCompleteness() = runBlocking {
        val calls = mutableListOf<String>()
        for (name in listOf("../escape", "example?type=public", "example/repo", "example\n")) {
            assertTrue(runCatching { inspect(JsonObject(arguments() + ("organization" to JsonPrimitive(name))), calls = calls) }.isFailure)
        }
        assertTrue(calls.isEmpty())
        assertTrue(runCatching { inspect(arguments(page = 1000, size = 1)) }.isFailure)
    }
}
