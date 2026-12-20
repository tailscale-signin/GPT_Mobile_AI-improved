package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Transport fixtures only; the generated execute body is copied byte for byte from GitHubWorkspaceClient. */
internal class GitHubCheckSummaryPageFixture {
    val head = "a".repeat(40)
    val requests = mutableListOf<String>()
    private fun segment(value: String): String {
        require(value == "main" || value == head)
        return value
    }

    private suspend fun request(path: String): JsonElement {
        requests += path
        return when {
            path.contains("/check-runs?") -> Json.parseToJsonElement("""{"total_count":20,"check_runs":[]}""")
            path.contains("/status?") -> Json.parseToJsonElement("""{"total_count":0,"statuses":[]}""")
            path == "/repos/o/r/commits/main" || path == "/repos/o/r/commits/$head" -> Json.parseToJsonElement("""{"sha":"$head"}""")
            else -> error("Unexpected fixture request: $path")
        }
    }

    private enum class HttpMethod { Get }

    private object GitHubApiContract {
        fun invalidField(reason: String): Nothing = throw IllegalArgumentException(reason)
    }

    private suspend fun requestUntracked(path: String, method: HttpMethod, body: JsonElement?, authenticated: Boolean, forceLiveRead: Boolean): JsonElement {
        check(method == HttpMethod.Get && body == null && !authenticated && forceLiveRead)
        return request(path)
    }

    suspend fun execute(args: JsonObject): JsonObject {
        val action = "get_commit_status_summary"
        val root = "/repos/o/r"
        val ref = (args["commit_sha"] ?: args["ref"])?.jsonPrimitive?.content.orEmpty()
        fun field(name: String) = args[name]?.jsonPrimitive?.content.orEmpty()
        fun required(name: String) = field(name).also { require(it.isNotBlank()) }
        // VALIDATED_PAGING_FROM_PRODUCTION
        return when (action) {
            // CHECK_SUMMARY_BODY_FROM_PRODUCTION
            else -> error("Unexpected fixture action")
        }
    }
}

class GitHubCheckSummaryPageHostTest {
    private fun json(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test fun bothUpstreamFeedsAndTheNextPageHonorTenAtTheExactCommit() = runBlocking {
        val client = GitHubCheckSummaryPageFixture()
        val first = client.execute(json("""{"ref":"main","page":1,"per_page":10}"""))
        assertEquals(JsonPrimitive(10), first["per_page"])
        assertEquals(JsonPrimitive(true), first["has_more"])
        val next = first.getValue("continuation").jsonObject
        assertEquals(JsonPrimitive(client.head), next["commit_sha"])
        assertEquals(JsonPrimitive(10), next["per_page"])
        val last = client.execute(next)
        assertEquals(JsonPrimitive(false), last["has_more"])
        assertFalse("continuation" in last)
        val feeds = client.requests.filter { '?' in it }
        assertEquals(4, feeds.size)
        assertTrue(feeds.all { client.head in it && "per_page=10" in it })
        assertEquals(2, feeds.count { "page=2" in it })
    }

    @Test fun invalidPagingCannotReachEitherUpstreamFeed() = runBlocking {
        for (arguments in listOf("""{"ref":"main","per_page":0}""", """{"ref":"main","per_page":101}""", """{"ref":"main","page":0}""")) {
            val client = GitHubCheckSummaryPageFixture()
            assertTrue(runCatching { client.execute(json(arguments)) }.exceptionOrNull() is IllegalArgumentException)
            assertTrue(client.requests.isEmpty())
        }
    }
}
