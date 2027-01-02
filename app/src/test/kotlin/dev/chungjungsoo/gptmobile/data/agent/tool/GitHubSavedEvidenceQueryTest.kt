package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSavedEvidenceQueryTest {
    @Test fun savedIssueColumnsUseCanonicalPointersWithoutRewritingCursorOrScope() {
        val rows = json("""{"items":[{"number":1,"title":"first","state":"open","updated_at":"today"},{"number":2}]}""")
        fun read(query: JsonObject) = GitHubSavedEvidenceQuery.execute(rows, GitHubRepositoryStateStore.digest(rows.toString()), identity, "github_issue", "github_issue", view, query, 8192)
        val query = json("""{"path":"/items","select":["number","title","state","updated_at"],"limit":1}""")
        val first = read(query)
        assertNull(first.errorCode)
        val result = first.body.getValue("query_result").jsonObject
        val row = (result.getValue("records") as JsonArray).single().jsonObject
        assertEquals(json("""{"/number":1,"/title":"first","/state":"open","/updated_at":"today"}"""), row["fields"])
        val next = first.body.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject.getValue("view_query").jsonObject
        assertNull(read(next).errorCode)
        assertEquals("INVALID_ARGUMENTS", read(JsonObject(next + ("select" to query.getValue("select")))).errorCode)
        assertEquals("INVALID_ARGUMENTS", execute(rows, query).errorCode)
        for (selection in listOf("""["number","/number"]""", """["a/b"]""", """["secret"]""", """["../id"]""")) {
            assertEquals("INVALID_ARGUMENTS", read(json("""{"path":"/items","select":$selection}""")).errorCode)
        }
    }

    private val identity = json("""{"owner":"owner","repo":"repo","scope_sha256":"account-task","revision":{"commit_sha":"${"a".repeat(40)}"}}""")
    private val view = "c344f6d0-0d89-420e-819e-1dbb93b81472:0:8192"

    @Test fun filtersThousandsOfCapturedRecordsInOneBoundedResult() {
        val source = buildJsonObject {
            put("total_count", 10_000)
            put("has_more", true)
            put(
                "check_runs",
                JsonArray(
                    (0 until 6682).map { index ->
                        buildJsonObject {
                            put("id", index)
                            put("name", if (index == 6681) "required-check" else "other-$index")
                            put("conclusion", if (index == 6681) "failure" else "success")
                        }
                    }
                )
            )
        }
        val result = execute(source, json("""{"path":"/check_runs","where":{"/name":"required-check"},"select":["/id","/conclusion"]}"""))
        assertNull(result.errorCode)
        val output = result.body.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(6682), output["captured_records"])
        assertEquals(JsonPrimitive(1), output["matched_records"])
        assertEquals(JsonPrimitive(true), output["match_count_complete"])
        assertEquals(JsonPrimitive("NOT_INFERRED"), output["remote_inventory_completeness"])
        assertEquals(JsonPrimitive(false), output["legacy_fragment_coverage_advanced"])
        val row = (output.getValue("records") as JsonArray).single().jsonObject
        assertEquals(JsonPrimitive("/check_runs/6681"), row["source_pointer"])
        assertEquals(JsonPrimitive(false), row["complete_record"])
        assertEquals(json("""{"/id":6681,"/conclusion":"failure"}"""), row["fields"])
        assertTrue(result.body.toString().encodeToByteArray().size <= 8192)
    }

    @Test fun countCompletenessDoesNotClaimAnyRecordOrRemoteDelivery() {
        val source = JsonArray(List(37) { json("""{"name":"test","payload":"${"x".repeat(4096)}"}""") })
        val result = execute(source, json("""{"path":"","where":{"/name":"test"},"count_only":true}"""), byteLimit = 1536)
        assertNull(result.errorCode)
        val data = result.body.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(37), data["matched_records"])
        assertEquals(JsonPrimitive(0), data["returned_records"])
        assertEquals(JsonPrimitive(false), data["records_requested"])
        assertEquals(JsonPrimitive(false), data["full_match_set_returned"])
        assertEquals(JsonPrimitive(false), data["has_more"])
        assertFalse("continuation_call" in result.body)
        assertTrue(result.body.toString().encodeToByteArray().size <= 1536)
    }

    @Test fun paginationReturnsWholeRecordsWithoutDuplicates() {
        val source = JsonArray(List(13) { index -> json("""{"id":$index,"text":"${"a".repeat(300)}"}""") })
        var query = json("""{"path":"","limit":3}""")
        val seen = mutableListOf<Int>()
        var rounds = 0
        do {
            val result = execute(source, query, byteLimit = 2600)
            assertNull(result.errorCode)
            assertTrue(result.body.toString().encodeToByteArray().size <= 2600)
            val data = result.body.getValue("query_result").jsonObject
            for (item in data.getValue("records") as JsonArray) {
                val row = item.jsonObject
                assertEquals(JsonPrimitive(true), row["complete_record"])
                assertEquals(300, row.getValue("record").jsonObject.getValue("text").jsonPrimitive.content.length)
                seen += row.getValue("record").jsonObject.getValue("id").jsonPrimitive.content.toInt()
            }
            rounds++
            val next = result.body["continuation_call"] as? JsonObject ?: break
            query = next.getValue("arguments").jsonObject.getValue("view_query").jsonObject
        } while (rounds < 20)
        assertEquals((0 until 13).toList(), seen)
        assertTrue(rounds < 20)
    }

    @Test fun oversizedWholeRecordCanBeProjectedOrCountedWithoutSilentTruncation() {
        val source = JsonArray(listOf(json("""{"id":8,"payload":"${"z".repeat(20_000)}"}""")))
        val whole = execute(source, json("""{"path":""}"""), byteLimit = 2048)
        assertEquals("SAVED_VIEW_PAGE_CAPACITY", whole.errorCode)
        assertEquals(JsonPrimitive("SAVED_QUERY_RECORD_TOO_LARGE"), whole.body["query_error"])
        assertEquals(JsonPrimitive(false), whole.body["source_coverage_advanced"])
        val projected = execute(source, json("""{"path":"","select":["/id"]}"""), byteLimit = 2048)
        assertNull(projected.errorCode)
        assertEquals(JsonPrimitive(false), (projected.body.getValue("query_result").jsonObject.getValue("records") as JsonArray).single().jsonObject["complete_record"])
    }

    @Test fun denseCapturedMatchesKeepExactCountAcrossRequestedWindows() {
        val source = JsonArray(List(100_000) { JsonPrimitive(it) })
        val first = execute(source, json("""{"path":"","limit":3}"""))
        assertNull(first.errorCode)
        val firstData = first.body.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(100_000), firstData["matched_records"])
        assertEquals(JsonPrimitive(3), firstData["returned_end"])
        val next = first.body.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject.getValue("view_query").jsonObject
        val second = execute(source, next)
        assertNull(second.errorCode)
        val secondData = second.body.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(100_000), secondData["matched_records"])
        assertEquals(JsonPrimitive(3), secondData["returned_offset"])
        assertEquals(listOf(3, 4, 5).map(::JsonPrimitive), (secondData.getValue("records") as JsonArray).map { it.jsonObject.getValue("record") })
        val count = execute(source, json("""{"path":"","count_only":true}"""))
        assertNull(count.errorCode)
        val counted = count.body.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(100_000), counted["matched_records"])
        assertEquals(JsonArray(emptyList()), counted["records"])
        assertFalse("continuation_call" in count.body)
    }

    @Test fun oversizedMiddleRecordNeverAdvancesPastItsExactOffset() {
        val source = JsonArray(listOf(JsonPrimitive("first"), JsonPrimitive("界".repeat(300_000)), JsonPrimitive("last")))
        val first = execute(source, json("""{"path":"","limit":3}"""), byteLimit = 2048)
        assertNull(first.errorCode)
        val data = first.body.getValue("query_result").jsonObject
        assertEquals(JsonPrimitive(3), data["matched_records"])
        assertEquals(JsonPrimitive(1), data["returned_end"])
        val next = first.body.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject.getValue("view_query").jsonObject
        val blocked = execute(source, next, byteLimit = 2048)
        assertEquals("SAVED_VIEW_PAGE_CAPACITY", blocked.errorCode)
        assertEquals(JsonPrimitive("SAVED_QUERY_RECORD_TOO_LARGE"), blocked.body["query_error"])
        assertFalse("continuation_call" in blocked.body)
        assertEquals(JsonPrimitive(false), blocked.body["source_coverage_advanced"])
    }

    @Test fun oversizedQueryFilterIsRejectedWithoutRenderingTheValue() {
        val query = buildJsonObject {
            put("path", "")
            put("where", buildJsonObject { put("", "界".repeat(300_000)) })
        }
        val rejected = execute(JsonArray(listOf(JsonPrimitive("source"))), query)
        assertEquals("INVALID_ARGUMENTS", rejected.errorCode)
        assertEquals(JsonPrimitive("SAVED_QUERY_FILTER_INVALID"), rejected.body["query_error"])
        assertEquals(JsonPrimitive(false), rejected.body["remote_dispatched"])
    }

    @Test fun scalarComparisonKeepsNullMissingNumbersAndStringsDistinct() {
        val source = Json.parseToJsonElement("""[{"value":null},{},{"value":1},{"value":"1"},{"value":true}]""")
        for ((value, count) in listOf("null" to 1, "1" to 1, "\"1\"" to 1, "true" to 1, "false" to 0)) {
            val result = execute(source, json("""{"path":"","where":{"/value":$value},"count_only":true}"""))
            assertEquals(JsonPrimitive(count), result.body.getValue("query_result").jsonObject["matched_records"])
        }
    }

    @Test fun escapedPointersAndMissingProjectionFieldsRemainUnambiguous() {
        val source = Json.parseToJsonElement("""{"a/b":[{"~value":null,"parts":[9]}]}""")
        val result = execute(source, json("""{"path":"/a~1b","where":{"/parts/0":9},"select":["/~0value","/missing","/parts/01"]}"""))
        assertNull(result.errorCode)
        val record = (result.body.getValue("query_result").jsonObject.getValue("records") as JsonArray).single().jsonObject
        assertEquals(json("""{"/~0value":null}"""), record["fields"])
        assertEquals(Json.parseToJsonElement("""["/missing","/parts/01"]"""), record["missing_fields"])
    }

    @Test fun cursorRejectsChangedSourceScopeRepositoryRevisionAndQuery() {
        val source = Json.parseToJsonElement("""[{"id":1},{"id":2}]""")
        val first = execute(source, json("""{"path":"","limit":1}"""))
        val next = first.body.getValue("continuation_call").jsonObject.getValue("arguments").jsonObject.getValue("view_query").jsonObject
        assertNull(execute(source, next).errorCode)
        val variants = listOf(
            identity + ("scope_sha256" to JsonPrimitive("other-account")),
            identity + ("owner" to JsonPrimitive("other-owner")),
            identity + ("repo" to JsonPrimitive("other-repo")),
            identity + ("revision" to json("""{"commit_sha":"${"b".repeat(40)}"}"""))
        )
        for (changed in variants) assertEquals("INVALID_ARGUMENTS", execute(source, next, sourceIdentity = JsonObject(changed)).errorCode)
        assertEquals("INVALID_ARGUMENTS", execute(Json.parseToJsonElement("""[{"id":1},{"id":3}]"""), next).errorCode)
        assertEquals("INVALID_ARGUMENTS", execute(source, JsonObject(next + ("limit" to JsonPrimitive(2)))).errorCode)
        assertEquals("INVALID_ARGUMENTS", execute(source, next, model = "github_ci__other_connection").errorCode)
        assertEquals("INVALID_ARGUMENTS", execute(source, next, viewCursor = "other-view:0:8192").errorCode)
    }

    @Test fun remoteAndFragmentCursorsCannotReplaceQueryCursor() {
        val source = Json.parseToJsonElement("""[1,2]""")
        for (after in listOf(view, "page:2", "2", "sq1:${"a".repeat(64)}:999999")) {
            val result = execute(
                source,
                buildJsonObject {
                    put("path", "")
                    put("after", after)
                }
            )
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
        }
    }

    @Test fun malformedQueriesFailWithTypedLocalErrors() {
        val source = Json.parseToJsonElement("""[1,2]""")
        val invalid = listOf(
            "{}", """{"path":"missing-slash"}""", """{"path":"/~2"}""", """{"path":"","where":{"":[]}}""",
            """{"path":"","select":["",""]}""", """{"path":"","limit":"1"}""", """{"path":"","limit":0}""",
            """{"path":"","count_only":"true"}""", """{"path":"","count_only":true,"after":"x"}""",
            """{"path":"","count_only":true,"select":["/id"]}""", """{"path":"","owner":"other"}"""
        )
        for (text in invalid) {
            val result = execute(source, json(text))
            assertEquals(text, "INVALID_ARGUMENTS", result.errorCode)
            assertEquals(JsonPrimitive(false), result.body["remote_dispatched"])
            assertEquals(JsonPrimitive(false), result.body["source_coverage_advanced"])
        }
    }

    @Test fun scanningAndSelectedPathHaveExplicitBounds() {
        val tooMany = JsonArray(List(100_001) { JsonPrimitive(0) })
        assertEquals("SAVED_VIEW_PAGE_CAPACITY", execute(tooMany, json("""{"path":"","count_only":true}""")).errorCode)
        assertEquals("INVALID_ARGUMENTS", execute(json("""{"items":1}"""), json("""{"path":"/items"}""")).errorCode)
    }

    private fun execute(
        source: kotlinx.serialization.json.JsonElement,
        query: JsonObject,
        byteLimit: Int = 8192,
        sourceIdentity: JsonObject = identity,
        model: String = "github_ci",
        viewCursor: String = view
    ) = GitHubSavedEvidenceQuery.execute(source, GitHubRepositoryStateStore.digest(source.toString()), sourceIdentity, "github_ci", model, viewCursor, query, byteLimit)

    private fun json(text: String): JsonObject = Json.parseToJsonElement(text).jsonObject
}
