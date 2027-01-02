package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Test

class GitHubVerificationCatalogTest {
    @Test fun equallyRelevantReceiptsWithLegacyTimestampsCanBeRankedTogether() {
        val catalog = Json.parseToJsonElement(
            """[
                {"tool":"a","id":"absent","facts":{"/name":"same"}},
                {"tool":"a","id":"recent","facts":{"/name":"same"},"observed_at_ms":1795350030546},
                {"tool":"a","id":"null","facts":{"/name":"same"},"observed_at_ms":null},
                {"tool":"a","id":"invalid","facts":{"/name":"same"},"observed_at_ms":{}},
                {"tool":"a","id":"older","facts":{"/name":"same"},"observed_at_ms":1},
                {"tool":"b","id":"distinct","facts":{},"observed_at_ms":1795350030547}
            ]"""
        ) as JsonArray
        val rows = GitHubVerificationCatalog.select(catalog, "inspect names")
        assertEquals(listOf("recent", "distinct", "older", "absent", "null", "invalid").map(::JsonPrimitive), rows.map { it["id"] })
    }

    @Test fun distinctPinnedResourcesPrecedeRepeatedRangesWithoutLosingAnyReceipt() {
        val catalog = Json.parseToJsonElement(
            """[
                {"tool":"github_read","receipt_id":"a-latest","repository":"o/r","source_head_sha":"aaa","arguments":{"action":"read","path":"A.kt","start_line":1},"facts":{"/name":"source"},"observed_at_ms":60},
                {"tool":"github_read","receipt_id":"a-range","repository":"o/r","source_head_sha":"aaa","arguments":{"action":"read","path":"A.kt","start_line":50},"facts":{"/name":"source"},"observed_at_ms":50},
                {"tool":"github_read","receipt_id":"a-another-range","repository":"o/r","source_head_sha":"aaa","arguments":{"action":"read","path":"A.kt","start_line":100},"facts":{"/name":"source"},"observed_at_ms":40},
                {"tool":"github_read","receipt_id":"b","repository":"o/r","source_head_sha":"aaa","arguments":{"action":"read","path":"B.kt"},"facts":{"/name":"source"},"observed_at_ms":30},
                {"tool":"github_read","receipt_id":"a-other-revision","repository":"o/r","source_head_sha":"bbb","arguments":{"action":"read","path":"A.kt"},"facts":{"/name":"source"},"observed_at_ms":20},
                {"tool":"github_read","receipt_id":"a-other-repository","repository":"o/other","source_head_sha":"aaa","arguments":{"action":"read","path":"A.kt"},"facts":{"/name":"source"},"observed_at_ms":10},
                {"tool":"github_ci","receipt_id":"ci","arguments":{"action":"runs"},"facts":{"/name":"source"},"observed_at_ms":5}
            ]"""
        ) as JsonArray
        val selected = GitHubVerificationCatalog.select(catalog, "inspect source")
        assertEquals(
            listOf("a-latest", "ci", "b", "a-other-revision", "a-other-repository", "a-range", "a-another-range").map(::JsonPrimitive),
            selected.map { it["receipt_id"] }
        )
        assertEquals(catalog.size, selected.size)
        assertEquals(catalog.map { (it as JsonObject)["receipt_id"] }.toSet(), selected.map { it["receipt_id"] }.toSet())
    }

    @Test fun rankingPreservesHighestScoredFactsAndStableTiesWithinEachReceipt() {
        val facts = linkedMapOf<String, kotlinx.serialization.json.JsonElement>()
        for (index in 1..40) facts["/field_$index"] = JsonPrimitive("ordinary")
        facts["/head_sha"] = JsonPrimitive("pinned")
        facts["/conclusion"] = JsonPrimitive("failure")
        val receipt = JsonObject(
            mapOf(
                "receipt_id" to JsonPrimitive("ci"),
                "tool" to JsonPrimitive("github_ci"),
                "facts" to JsonObject(facts)
            )
        )
        val selected = GitHubVerificationCatalog.select(JsonArray(listOf(receipt)), "inspect run").single()
        val keys = (selected["facts"] as JsonObject).keys.toList()
        assertEquals(listOf("/conclusion", "/head_sha") + (1..30).map { "/field_$it" }, keys)
        assertEquals(JsonPrimitive(10), selected["omitted_fact_count"])
    }

    private fun receipt(time: Long, refresh: Boolean = false): JsonObject {
        val previous = if (refresh) ""","repeat_reason":"MUTABLE_OBSERVATION_REFRESH","previous_attempt_ids":["old"]""" else ""
        return Json.parseToJsonElement(
            """{
                "tool":"github_pr__github_api","binding":"session","repository":"o/r","repository_role":"WRITE_DESTINATION","epoch":0,
                "arguments":{"action":"list","verify_live":true,"page":1},"observed_at_ms":$time,
                "trusted":true,"success":true,"verification_eligible":true,"immutable":false,
                "result":{"complete":true,"has_more":false,"pull_requests":[{"number":2651,"head":{"sha":"abc"}}]}$previous
            }"""
        ) as JsonObject
    }

    @Test fun explicitRefreshReplacesExpiredListOnlyInExtraction() {
        val ledger = mapOf("fresh" to receipt(208000, true), "old" to receipt(1000))
        assertEquals(setOf("fresh"), GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000).keys)
        assertEquals(2, ledger.size)
        assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 207999))
        assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 400000))
    }

    @Test fun latestRefreshRetiresTheWholeUnchangedPredecessorChainWithoutRewritingHistory() {
        val old = receipt(1000)
        val middle = receipt(208000, true)
        val fresh = JsonObject(receipt(410000, true) + ("previous_attempt_ids" to JsonArray(listOf(JsonPrimitive("middle")))))
        val ledger = mapOf("old" to old, "middle" to middle, "fresh" to fresh)
        assertEquals(setOf("fresh"), GitHubVerificationCatalog.currentReviewReceipts(ledger, 420000).keys)
        assertEquals(3, ledger.size)
        val changed = Json.parseToJsonElement(middle.toString().replace("abc", "other")) as JsonObject
        val interrupted = ledger + ("middle" to changed)
        assertEquals(interrupted, GitHubVerificationCatalog.currentReviewReceipts(interrupted, 420000))
    }

    @Test fun changedOrIneligibleRefreshCannotDisplaceEvidence() {
        val fresh = receipt(208000, true)
        val variants = listOf(
            receipt(208000),
            JsonObject(fresh + ("epoch" to JsonPrimitive(1))),
            JsonObject(fresh + ("binding" to JsonPrimitive("other"))),
            JsonObject(fresh + ("repository" to JsonPrimitive("o/other"))),
            JsonObject(fresh + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(fresh + ("trusted" to JsonPrimitive(false))),
            JsonObject(fresh + ("success" to JsonPrimitive(false))),
            JsonObject(fresh + ("dispatched" to JsonPrimitive(false))),
            JsonObject(fresh + ("shared_result" to JsonPrimitive(true))),
            JsonObject(fresh + ("evidence_origin" to JsonPrimitive("CACHED"))),
            Json.parseToJsonElement(fresh.toString().replace("abc", "def")) as JsonObject,
            Json.parseToJsonElement(fresh.toString().replace("\"page\":1", "\"page\":2")) as JsonObject,
            Json.parseToJsonElement(fresh.toString().replace("\"complete\":true", "\"complete\":false")) as JsonObject
        )
        for (row in variants) {
            val ledger = mapOf("old" to receipt(1000), "new" to row)
            assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000))
        }
    }

    @Test fun savedExtractionInvalidatesOnlyAffectedClaims() {
        fun affected(claim: String): Boolean {
            val batch = Json.parseToJsonElement("""{"claims":[$claim]}""") as JsonObject
            return GitHubVerificationCatalog.citesSuperseded(batch, setOf("old"))
        }
        assertEquals(true, affected("""{"kind":"fact","receipt_id":"old"}"""))
        assertEquals(true, affected("""{"kind":"recommendation","sources":[{"receipt_id":"old"}]}"""))
        assertEquals(false, affected("""{"kind":"fact","receipt_id":"fresh"}"""))
        assertEquals(false, affected("""{"kind":"not_measured","subject":"old"}"""))
    }

    @Test fun smallOperationEnvelopesAndFullRetainedInventoriesUseTheSameRefreshRule() {
        val old = receipt(1000)
        val live = receipt(208000, true)
        val data = live.getValue("result")
        val envelope = Json.parseToJsonElement(
            """{"schema":"github.operation.v1","operation":"github_pr","local_page_complete":true,"data":$data}"""
        ) as JsonObject
        fun withResult(result: JsonObject) = JsonObject(live + ("result" to result))
        fun selected(result: JsonObject) = GitHubVerificationCatalog.currentReviewReceipts(mapOf("old" to old, "live" to withResult(result)), 222000)
        assertEquals(setOf("live"), selected(envelope).keys)
        val items = Json.parseToJsonElement(data.toString().replace("pull_requests", "items")) as JsonObject
        assertEquals(setOf("live"), selected(items).keys)
        for (invalid in listOf(
            JsonObject(envelope + ("operation" to JsonPrimitive("github_issue"))),
            JsonObject(envelope + ("local_page_complete" to JsonPrimitive(false))),
            JsonObject(envelope + ("observationTruncated" to JsonPrimitive(true))),
            JsonObject(envelope + ("replay_compacted" to JsonPrimitive(true))),
            JsonObject(items + ("total_count" to JsonPrimitive(2))),
            JsonObject(items + ("pull_requests" to JsonArray(emptyList())))
        )) {
            assertEquals(setOf("old", "live"), selected(invalid).keys)
        }
    }

    @Test fun extractingTheFreshPointerDoesNotMakeThePreviousObservationCurrent() {
        val fresh = receipt(208000, true)
        val result = Json.parseToJsonElement(
            """{"schema":"github.operation.v1","operation":"github_pr","local_page_complete":true,"data":${fresh.getValue("result")}}"""
        )
        val ledger = mapOf("old" to receipt(1000), "live" to JsonObject(fresh + ("result" to result)))
        val selected = GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000)
        val row = GitHubEvidencePolicy.catalog(selected).single() as JsonObject
        val pointer = "/data/pull_requests/0/head/sha"
        assertEquals(JsonPrimitive("live"), row["receipt_id"])
        assertEquals(JsonPrimitive("abc"), (row["facts"] as JsonObject)[pointer])
        fun status(id: String, path: String) = GitHubEvidencePolicy.verify(
            Json.parseToJsonElement("""{"receipt_id":"$id","pointer":"$path","value":"abc"}""") as JsonObject,
            ledger,
            222000,
            0
        )["status"]
        assertEquals(JsonPrimitive("VERIFIED"), status("live", pointer))
        assertEquals(JsonPrimitive("STALE"), status("old", pointer.removePrefix("/data")))
        assertEquals(JsonPrimitive("NOT_MEASURED"), status("live", "/data/pull_requests/1/head/sha"))
    }

    @Test fun metadataRefreshRequiresAnIdenticalRevisionPairAndNoFileOrCheckPages() {
        val args = Json.parseToJsonElement("""{"action":"context","pull_number":2651,"verify_live":true,"include_files":false,"include_checks":false}""")
        val head = "a".repeat(40)
        val base = "b".repeat(40)
        val data = Json.parseToJsonElement(
            """{"pull_request":{"number":2651,"head":{"sha":"$head"},"base":{"sha":"$base"}},"head_sha":"$head","base_sha":"$base","files_included":false,"checks_included":false}"""
        )
        fun metadata(row: JsonObject) = JsonObject(row + mapOf("arguments" to args, "result" to data))
        val old = metadata(receipt(1000))
        val fresh = metadata(receipt(208000, true))
        val ledger = mapOf("old" to old, "live" to fresh)
        assertEquals(setOf("live"), GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000).keys)
        for ((before, after) in listOf(
            head to "c".repeat(40),
            base to "d".repeat(40),
            "\"checks_included\":false" to "\"checks_included\":true",
            "\"files_included\":false" to "\"files_included\":true",
            "\"number\":2651" to "\"number\":2652"
        )) {
            val changed = Json.parseToJsonElement(fresh.toString().replace(before, after)) as JsonObject
            val differing = ledger + ("live" to changed)
            assertEquals(differing, GitHubVerificationCatalog.currentReviewReceipts(differing, 222000))
            if (before != head && before != base) {
                val invalid = differing + ("old" to (Json.parseToJsonElement(old.toString().replace(before, after)) as JsonObject))
                assertEquals(invalid, GitHubVerificationCatalog.currentReviewReceipts(invalid, 222000))
            }
        }
    }

    @Test fun matchingRowsCannotCrossAnAuthorizationOrBranchChange() {
        for (key in listOf("authorization_revision_sha256", "github_authorization_identity_sha256", "branch", "workspace_branch")) {
            val old = JsonObject(receipt(1000) + (key to JsonPrimitive("before")))
            val fresh = JsonObject(receipt(208000, true) + (key to JsonPrimitive("after")))
            val ledger = mapOf("old" to old, "live" to fresh)
            assertEquals(ledger, GitHubVerificationCatalog.currentReviewReceipts(ledger, 222000))
        }
    }

    @Test fun savedAcceptanceGroupsAlsoInvalidateOnlyTheirOwnSupersededReceipts() {
        val answer = Json.parseToJsonElement(
            """{"claims":[{"kind":"fact","receipt_id":"current","pointer":"/number","value_json":"2651"}],
                "acceptance":[{"requirement_id":"review","groups":[{"role":"verification_receipts","receipt_ids":["current","old"]}]}]}"""
        ) as JsonObject
        val validated = GitHubClaimBatches.validate(answer, GitHubClaimBatches.Request("{}", setOf("review")))
        assertEquals(true, GitHubVerificationCatalog.citesSuperseded(validated, setOf("old")))
        assertEquals(false, GitHubVerificationCatalog.citesSuperseded(validated, setOf("other", "review", "verification_receipts")))
    }

    @Test fun enrichingReservedReceiptRetainsMandatoryPointersAndCorrectOmissionCounts() {
        val reserved = Json.parseToJsonElement(
            """{"receipt_id":"source","tool":"github_read","source_head_sha":"abc",
                "facts":{"/commit_sha":"abc","/path":"src/Reader.kt"},
                "excerpts":{},"omitted_fact_count":2,"omitted_excerpt_count":2}"""
        ) as JsonObject
        val ranked = Json.parseToJsonElement(
            """{"receipt_id":"source","tool":"github_read","source_head_sha":"abc",
                "facts":{"/path":"src/Reader.kt","/line":42},
                "excerpts":{"/content":"fun read() = pinned()"},"omitted_fact_count":2,"omitted_excerpt_count":1}"""
        ) as JsonObject
        val merged = GitHubVerificationCatalog.enrichReserved(reserved, ranked)
        assertEquals(JsonPrimitive("abc"), (merged["facts"] as JsonObject)["/commit_sha"])
        assertEquals(JsonPrimitive(42), (merged["facts"] as JsonObject)["/line"])
        assertEquals(JsonPrimitive("fun read() = pinned()"), (merged["excerpts"] as JsonObject)["/content"])
        assertEquals(JsonPrimitive(1), merged["omitted_fact_count"])
        assertEquals(JsonPrimitive(1), merged["omitted_excerpt_count"])
        assertEquals(merged, GitHubVerificationCatalog.enrichReserved(merged, ranked))
        assertEquals(reserved, GitHubVerificationCatalog.enrichReserved(reserved, JsonObject(ranked + ("receipt_id" to JsonPrimitive("other")))))
        assertEquals(reserved, GitHubVerificationCatalog.enrichReserved(reserved, JsonObject(ranked + ("source_head_sha" to JsonPrimitive("different")))))
        val conflicting = JsonObject(ranked + ("facts" to JsonObject(mapOf("/path" to JsonPrimitive("other.kt")))))
        assertEquals(reserved, GitHubVerificationCatalog.enrichReserved(reserved, conflicting))
    }

    @Test fun compactCriterionReservationCanRecoverItsOwnRankedEvidence() {
        val facts = (1..40).associate { "/file_$it" to JsonPrimitive("value $it") }
        val row = JsonObject(
            mapOf(
                "receipt_id" to JsonPrimitive("reader"),
                "tool" to JsonPrimitive("github_read"),
                "trusted" to JsonPrimitive(true),
                "success" to JsonPrimitive(true),
                "facts" to JsonObject(facts),
                "excerpts" to JsonObject(mapOf("/content" to JsonPrimitive("reader source")))
            )
        )
        val catalog = JsonArray(listOf(row))
        val reserved = GitHubVerificationCatalog.reserve(catalog, listOf("Inspect source correctness")).entries.single()
        val ranked = GitHubVerificationCatalog.select(catalog, "Inspect source correctness").single()
        val expanded = GitHubVerificationCatalog.enrichReserved(reserved, ranked)
        val before = reserved["facts"] as JsonObject
        val after = expanded["facts"] as JsonObject
        assertEquals(true, after.size > before.size)
        assertEquals(true, before.all { (pointer, value) -> after[pointer] == value })
        assertEquals(JsonPrimitive(facts.size - after.size), expanded["omitted_fact_count"])
        assertEquals(JsonPrimitive("reader"), expanded["receipt_id"])
    }

    @Test fun recommendationGuidanceIsScopedToItsBatch() {
        val recommendation = GitHubVerificationCatalog.claimSelection(listOf("Recommendations are clearly labeled and distinguish evidence from inference"))
        assertEquals(true, "kind=recommendation" in recommendation)
        val ordinary = GitHubVerificationCatalog.claimSelection(listOf("List pull requests"))
        assertEquals(false, "kind=recommendation" in ordinary)
        for (selection in listOf(ordinary, recommendation)) {
            assertEquals(true, "requirement_claims" in selection)
            assertEquals(true, "not_measured" in selection)
        }
    }
}
