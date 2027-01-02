package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubReviewSourceHintsTest {
    private val base = "a".repeat(40)
    private val head = "b".repeat(40)
    private val blob = "c".repeat(40)
    private val path = "src/GitHubVerifiedSession.kt"
    private val task = "Review runRepositoryWorkflow in GitHubVerifiedSession.kt"

    private fun json(text: String) = Json.parseToJsonElement(text).jsonObject
    private fun receipt(tool: String, arguments: JsonObject, result: JsonObject, success: Boolean = true) = buildJsonObject {
        put("tool", tool)
        put("binding", "selected")
        put("repository", "owner/repo")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", success)
        put("arguments", arguments)
        put("result", result)
    }
    private fun file(name: String = path, status: String = "modified", patch: String? = null) = buildJsonObject {
        put("filename", name)
        put("status", status)
        patch?.let { put("patch", it) }
    }
    private fun search(line: Int = 1800, declaration: Int? = 1770, revision: String = head, name: String = path, symbol: String = "runRepositoryWorkflow", sha: String = blob) = receipt(
        "github_search",
        json("""{"mode":"definitions","commit_sha":"$revision","query":"$symbol"}"""),
        buildJsonObject {
            put("commit_sha", revision)
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", name)
                            put("sha", sha)
                            put(
                                "matches",
                                JsonArray(
                                    listOf(
                                        buildJsonObject {
                                            put("line", line)
                                            put(
                                                "context",
                                                buildJsonObject {
                                                    put("nearby_declaration", symbol)
                                                    declaration?.let { put("declaration_line", it) }
                                                }
                                            )
                                        }
                                    )
                                )
                            )
                        }
                    )
                )
            )
        }
    )
    private fun plan(
        rows: Map<String, JsonObject> = emptyMap(),
        files: List<JsonObject> = listOf(file()),
        request: String = task,
        preview: Boolean = false
    ): GitHubReviewSourceQueue.Work {
        val comparison = receipt(
            "github_context",
            json("""{"action":"changes","base_sha":"$base","commit_sha":"$head"}"""),
            buildJsonObject {
                put("base_sha", base)
                put("head_sha", head)
                put("files", JsonArray(files))
            }
        )
        return GitHubReviewSourceQueue.plan(request, mapOf("compare" to comparison), rows, base, head, "owner/repo", "selected", preview)
    }
    private fun ranges(work: GitHubReviewSourceQueue.Work, revision: String = head): List<JsonObject> = work.recipes.flatMap { recipe ->
        val args = recipe.getValue("arguments").jsonObject
        if (args["commit_sha"] == JsonPrimitive(revision)) (args["ranges"] as JsonArray).map { it.jsonObject } else emptyList()
    }

    @Test fun missingPatchesUseRetainedDeclarationLinesAndKeepBaseIndependent() {
        val work = plan(mapOf("search" to search()))
        assertEquals(json("""{"path":"$path","start_line":1750,"max_lines":160}"""), ranges(work).single())
        assertEquals(json("""{"path":"$path","start_line":1,"max_lines":48}"""), ranges(work, base).single())
        assertEquals(JsonPrimitive(1), work.checkpoint["hinted_windows"])
        assertEquals(JsonPrimitive(1), work.checkpoint["header_fallback_windows"])
        assertEquals(JsonPrimitive(0), work.checkpoint["attempted_windows"])
        assertFalse(work.checkpoint.containsKey("source_review_verified"))
    }

    @Test fun generatedInventoryDoesNotDisplaceChangedBehaviorUnlessExplicitlyRequested() {
        val generated = "app/src/main/kotlin/audit/AppAuditSourceInventory.kt"
        val source = "app/src/main/kotlin/runtime/ZRuntime.kt"
        val files = listOf(file(generated, patch = "@@ -1 +1 @@"), file(source, patch = "@@ -900 +910 @@"))
        val behavior = plan(files = files, request = "Review changed runtime behavior", preview = true)
        assertEquals(JsonPrimitive(source), ranges(behavior).single()["path"])
        assertEquals(JsonPrimitive(890), ranges(behavior).single()["start_line"])
        val requested = plan(files = files, request = "Review AppAuditSourceInventory.kt", preview = true)
        assertEquals(JsonPrimitive(generated), ranges(requested).single()["path"])
        assertFalse(behavior.checkpoint.containsKey("source_review_verified"))
    }

    @Test fun metadataFreeHeadersHaveASmallExplicitAllowance() {
        val work = plan()
        assertEquals(JsonPrimitive(2), work.checkpoint["header_fallback_windows"])
        assertEquals(JsonPrimitive(0), work.checkpoint["hinted_windows"])
        assertTrue(
            work.recipes.flatMap { (it.getValue("arguments").jsonObject["ranges"] as JsonArray) }.all {
                it.jsonObject["start_line"] == JsonPrimitive(1) && it.jsonObject["max_lines"] == JsonPrimitive(48)
            }
        )
    }

    @Test fun incidentReviewStopsSpeculativeHeadersButRetainsEveryOutstandingWindowAndIssuedCursor() {
        val request = "Analyze this current GitHub interaction against the latest PR branch."
        val incident = "app/src/main/data/repository/ChatRepositoryImpl.kt"
        val files = (1..63).map { file("app/src/main/data/Background$it.kt") } +
            (1..9).map { file("app/src/main/data/ZAdded$it.kt", "added") } + file(incident)
        val first = plan(files = files, request = request)
        assertEquals(JsonPrimitive(137), first.checkpoint["header_fallback_windows"])
        assertEquals(JsonPrimitive(incident), ranges(first).first()["path"])
        val rows = first.recipes.mapIndexed { index, recipe ->
            "read-$index" to receipt("github_read", recipe.getValue("arguments").jsonObject, json("{}"))
        }.toMap()
        val next = plan(rows, files, request)
        assertTrue(next.recipes.isEmpty())
        assertEquals(JsonPrimitive(129), next.checkpoint["remaining_windows"])
        assertEquals(JsonPrimitive(129), next.checkpoint["deferred_header_windows"])
        assertEquals(JsonPrimitive(0), next.checkpoint["pending_windows"])
        assertFalse(next.checkpoint["source_review_verified"] == JsonPrimitive(true))
        val cursor = json("""{"tool":"github_read","arguments":{"view_cursor":"saved:20:8192"}}""")
        val saved = JsonObject(rows.getValue("read-0") + ("view" to buildJsonObject { put("continuation_call", cursor) }))
        assertEquals(cursor, plan(rows + ("read-0" to saved), files, request).recipes.single())
        for (full in listOf("$request Review every changed file.", "$request Make an exhaustive review.", "$request Make a complete review.", "$request Review each changed file.", "Review the whole PR.")) {
            val resumed = plan(rows, files, full)
            assertTrue(resumed.recipes.isNotEmpty())
            assertEquals(JsonPrimitive(0), resumed.checkpoint["deferred_header_windows"])
            assertEquals(JsonPrimitive(129), resumed.checkpoint["remaining_windows"])
        }
    }

    @Test fun incidentReviewKeepsNamedPathsAndNewLocationsBeyondTheHeaderSample() {
        val request = "Analyze this current GitHub interaction against the latest PR branch."
        val files = (1..6).map { file("app/src/main/Part$it.kt") } + file()
        val rows = plan(files = files, request = request).recipes.mapIndexed { index, recipe ->
            "read-$index" to receipt("github_read", recipe.getValue("arguments").jsonObject, json("{}"))
        }.toMap()
        val located = plan(rows + ("search" to search()), files, request)
        assertEquals(JsonPrimitive(1750), ranges(located).single { it["path"] == JsonPrimitive(path) }["start_line"])
        val named = plan(rows, files, "$request Inspect app/src/main/Part6.kt.")
        assertTrue(ranges(named).any { it["path"] == JsonPrimitive("app/src/main/Part6.kt") })
    }

    @Test fun targetedLocationUsesTheRecordedHeadLineWithoutInventingABaseHunk() {
        val request = "Inspect $path:1830 against the latest PR branch."
        val work = GitHubReviewSourceQueue.targeted(request, emptyMap(), base, head, "owner/repo", "selected")
        assertEquals(json("""{"path":"$path","start_line":1822,"max_lines":160}"""), ranges(work).single())
        assertEquals(json("""{"path":"$path","start_line":1,"max_lines":48}"""), ranges(work, base).single())
        assertEquals(JsonPrimitive(false), work.checkpoint["changed_file_membership_verified"])
        assertEquals(JsonPrimitive(false), work.checkpoint["inventory_complete"])
    }

    @Test fun runnerTempLocationsAreNeverScheduledAsSourceButRepositoryFilesSurvive() {
        val temporary = "RUNNER_TEMP/step/inputs.json"
        val observed = buildJsonObject {
            put("message", "read \$$temporary:23 and scripts/check.py:45")
            put("path", temporary)
            put("source_path", "\${RUNNER_TEMP}/step/inputs.json")
            put("filename", "src/RUNNER_TEMP/inputs.json")
            put("start_line", 18)
        }
        val paths = GitHubReviewSourceHints.exactSourceLocations(observed, ciObservation = true).map { it["path"] }
        assertEquals(listOf(JsonPrimitive("src/RUNNER_TEMP/inputs.json"), JsonPrimitive("scripts/check.py")), paths)
        assertTrue(GitHubReviewSourceHints.exactSourceLocations(buildJsonObject { put("text", "See $temporary") }).isEmpty())
        for (root in listOf(
            "RUNNER_TEMP", "\$RUNNER_TEMP", "\${RUNNER_TEMP}", "%RUNNER_TEMP%", "\$env:RUNNER_TEMP", "\$Env:RUNNER_TEMP",
            "\${{ runner.temp }}", "\${{runner.temp}}", "\${{  runner.temp  }}", "\${{ env.RUNNER_TEMP }}",
            "/home/runner/work/_temp", "/Users/runner/work/_temp", "/__w/_temp", "D:\\a\\_temp"
        )) {
            val locator = "$root/step/inputs.json"
            assertTrue(root, GitHubReviewSourceHints.runnerTempPath(locator))
            val log = buildJsonObject {
                put("script", "python scripts/check.py --input \"$locator\"")
                put("source_path", locator)
                put("line", 20)
            }
            val candidates = GitHubReviewSourceHints.exactSourceLocations(log, ciObservation = true)
            assertEquals(root, listOf(JsonPrimitive("scripts/check.py")), candidates.map { it["path"] })
        }
        for (input in listOf(
            "RUNNER_TEMPORARY/inputs.json",
            "tmp/inputs.json",
            "runner_temp/inputs.json",
            "src/RUNNER_TEMP/inputs.json",
            ".github/workflows/build.yml",
            "RUNNER_TEMP/../src/file.kt",
            "RUNNER_TEMP//file.kt",
            "\${{ runner.workspace }}/src/file.kt"
        )) {
            assertFalse(input, GitHubReviewSourceHints.runnerTempPath(input))
        }
    }

    @Test fun targetedCiLocationCannotBeReissuedFromItsOwnReadOrTransferredToAnotherRevision() {
        val observation = receipt("github_ci", json("""{"action":"logs"}"""), json("""{"head_sha":"$head","excerpt":"$path:1830 failed"}"""))
        fun targeted(rows: Map<String, JsonObject>) = GitHubReviewSourceQueue.targeted("Review the latest PR", rows, base, head, "owner/repo", "selected")
        val work = targeted(mapOf("ci" to observation))
        assertEquals(JsonPrimitive(1822), ranges(work).single()["start_line"])
        val call = work.recipes.first { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }
        val read = receipt("github_read", call.getValue("arguments").jsonObject, json("""{"commit_sha":"$head","items":[{"path":"$path","start_line":1822}]}"""))
        assertTrue(ranges(targeted(mapOf("source" to read, "ci" to observation))).isEmpty())
        val foreign = JsonObject(observation + ("source_head_sha" to JsonPrimitive(base)))
        assertTrue(targeted(mapOf("source" to read, "other" to foreign)).recipes.isEmpty())
    }

    @Test fun unrelatedOrUntrustedReceiptCannotSteerTheSourceWindow() {
        val original = search()
        val bad = listOf(
            JsonObject(original + ("binding" to JsonPrimitive("other"))),
            JsonObject(original + ("repository" to JsonPrimitive("owner/foreign"))),
            JsonObject(original + ("trusted" to JsonPrimitive(false))),
            JsonObject(original + ("success" to JsonPrimitive(false))),
            JsonObject(original + ("verification_eligible" to JsonPrimitive(false))),
            JsonObject(original + ("repository_role" to JsonPrimitive("READ_SOURCE"))),
            JsonObject(original + ("source_head_sha" to JsonPrimitive(base))),
            JsonObject(original + ("arguments" to json("""{"mode":"definitions","commit_sha":"$base"}"""))),
            JsonObject(original + ("arguments" to json("""{"mode":"definitions","commit_sha":"$head","owner":"owner","repo":"foreign"}"""))),
            JsonObject(original + ("arguments" to json("""{"query":"is:issue runRepositoryWorkflow","commit_sha":"$head"}"""))),
            search(revision = "d".repeat(40)),
            search(sha = "main"),
            search(name = "src/Unchanged.kt")
        )
        for (row in bad) {
            val work = plan(mapOf("bad" to row))
            assertEquals(row.toString(), JsonPrimitive(1), ranges(work).single()["start_line"])
            assertEquals(JsonPrimitive(0), work.checkpoint["hinted_windows"])
        }
    }

    @Test fun knownChangedBlobAndConflictingRetainedBlobsAreChecked() {
        val known = JsonObject(file() + ("sha" to JsonPrimitive(blob)))
        assertEquals(JsonPrimitive(1), ranges(plan(mapOf("bad" to search(sha = "d".repeat(40))), listOf(known))).single()["start_line"])
        val conflict = plan(mapOf("first" to search(), "second" to search(sha = "d".repeat(40))))
        assertEquals(JsonPrimitive(1), ranges(conflict).single()["start_line"])
        val caseOnly = plan(mapOf("first" to search(), "second" to search(sha = blob.uppercase())))
        assertEquals(JsonPrimitive(1750), ranges(caseOnly).single()["start_line"])
    }

    @Test fun taskNamedSymbolAndItsPatchHunkLeadTheWaveWithoutDroppingOtherHunks() {
        val rows = mapOf(
            "early" to search(line = 510, declaration = 500, symbol = "unrelatedHelper"),
            "incident" to search(line = 1810, declaration = 1800)
        )
        val work = plan(rows, listOf(file(patch = "@@ -300,4 +500,4 @@\n@@ -1500,4 +1800,4 @@\n@@ -2500,4 +2800,4 @@")))
        assertEquals(listOf(1780, 480, 2780).map(::JsonPrimitive), ranges(work).map { it["start_line"] })
        assertEquals(listOf(1480, 280, 2480).map(::JsonPrimitive), ranges(work, base).map { it["start_line"] })
        assertEquals(JsonPrimitive(6), work.checkpoint["total_windows"])
        val preview = plan(rows, listOf(file(patch = "@@ -300,4 +500,4 @@\n@@ -1500,4 +1800,4 @@")), preview = true)
        assertEquals(JsonPrimitive(1780), ranges(preview).single()["start_line"])
        assertEquals(JsonPrimitive(1480), ranges(preview, base).single()["start_line"])
        assertEquals(JsonPrimitive(48), ranges(preview).single()["max_lines"])
    }

    @Test fun overlappingRetainedLocationsShareOneWindow() {
        val work = plan(mapOf("a" to search(), "b" to search(line = 1820, declaration = 1800)))
        assertEquals(1, ranges(work).size)
        assertEquals(JsonPrimitive(1750), ranges(work).single()["start_line"])
    }

    @Test fun unrelatedLexicalDeclarationCannotMoveAHitOutOfItsObservedRegion() {
        for (declaration in listOf(-1, 100, 1900)) {
            val work = plan(mapOf("search" to search(declaration = declaration)))
            assertEquals(JsonPrimitive(1780), ranges(work).single()["start_line"])
        }
        assertEquals(JsonPrimitive(1), ranges(plan(mapOf("invalid" to search(line = Int.MAX_VALUE, declaration = null)))).single()["start_line"])
    }

    @Test fun graphSymbolLocationsRequireTheSameRepositoryRevisionAndBlob() {
        val graph = receipt(
            "repository_graph",
            json("""{"action":"query","options":{"query":"runRepositoryWorkflow"}}"""),
            json(
                """{
            "graph":{"repository":"owner/repo","commit_sha":"$head","compiler_resolution":false},
            "nodes":[{"name":"runRepositoryWorkflow","path":"$path","kind":"function","line":2100,"end_line":2140,"blob_sha":"$blob","indexed":true}]
        }"""
            )
        )
        assertEquals(JsonPrimitive(2080), ranges(plan(mapOf("graph" to graph))).single()["start_line"])
        for (identity in listOf(
            json("""{"repository":"owner/repo","commit_sha":"$base"}"""),
            json("""{"repository":"owner/foreign","commit_sha":"$head"}"""),
            json("""{"repository":"owner/repo","commit_sha":"main"}""")
        )) {
            val changed = JsonObject(graph + ("result" to JsonObject(graph.getValue("result").jsonObject + ("graph" to identity))))
            assertEquals(JsonPrimitive(1), ranges(plan(mapOf("graph" to changed))).single()["start_line"])
        }
    }

    @Test fun renamedSourceUsesEachRevisionsObservedPath() {
        val renamed = JsonObject(file() + ("status" to JsonPrimitive("renamed")) + ("previous_filename" to JsonPrimitive("src/OldSession.kt")))
        val work = plan(mapOf("old" to search(line = 1200, declaration = 1180, revision = base, name = "src/OldSession.kt"), "new" to search()), listOf(renamed))
        assertEquals(json("""{"path":"src/OldSession.kt","start_line":1160,"max_lines":160}"""), ranges(work, base).single())
        assertEquals(JsonPrimitive(1750), ranges(work).single()["start_line"])
    }

    @Test fun incidentSourceGetsItsMatchingTestBeforeAnAlphabeticalUnrelatedTest() {
        val files = listOf(file(), file("src/A.kt"), file("src/B.kt"), file("tests/AardvarkTest.kt"), file("tests/GitHubVerifiedSessionTest.kt"))
        val work = plan(files = files)
        val selected = ranges(work).map { it["path"] }
        assertTrue(JsonPrimitive("tests/GitHubVerifiedSessionTest.kt") in selected.take(3))
        assertFalse(JsonPrimitive("tests/AardvarkTest.kt") in selected.take(3))
    }

    @Test fun compactReviewCountsOnlyVerifiedOriginalPathsWithoutRestoringProofFromAnIndex() {
        val args = json("""{"commit_sha":"$head","ranges":[{"path":"$path","start_line":1,"max_lines":2}]}""")
        val page = json("""{"commit_sha":"$head","items":[{"path":"$path","commit_sha":"$head","sha":"$blob","expected_blob_sha":"$blob","range_complete":true,"start_line":1,"end_line":2,"total_lines":2,"content":"${"a".repeat(70000)}"}]}""")
        fun projected(result: JsonObject): JsonObject = GitHubEvidenceProjection.receipt(
            JsonObject(
                receipt("github_read", args, result) + buildJsonObject {
                    put("immutable", true)
                    put("receipt_id", "ev_${"1".repeat(24)}")
                    put("source_head_sha", head)
                    put("result_sha256", GitHubRepositoryStateStore.digest(result.toString()))
                }
            )
        )
        val row = projected(page)
        assertTrue(GitHubCriterionAcceptance.observedSourcePaths(row).isEmpty())
        assertEquals(setOf(path), GitHubEvidenceProjection.reviewPaths(row))
        for (field in listOf("source_head_sha", "verified_source_digest", "original_receipt_id", "original_result_sha256")) {
            assertTrue(GitHubEvidenceProjection.reviewPaths(JsonObject(row - field)).isEmpty())
        }
        val incomplete = json(page.toString().replace("true", "false"))
        assertTrue(GitHubEvidenceProjection.reviewPaths(projected(incomplete)).isEmpty())
    }

    @Test fun offsetCoverageRequiresAnUnbrokenChainAtOneRepositoryRevisionAndBlob() {
        fun part(offset: Int, sha: String = blob): JsonObject {
            val args = json("""{"commit_sha":"$head","ranges":[{"path":"$path","start_line":1,"end_line":2,"start_offset":$offset}]}""")
            val next = if (offset == 0) ""","continuation":{"path":"$path","commit_sha":"$head","start_line":1,"end_line":2,"start_offset":3}""" else ""
            val result = json("""{"commit_sha":"$head","items":[{"path":"$path","commit_sha":"$head","sha":"$sha","expected_blob_sha":"$sha","range_complete":false,"start_line":1,"end_line":2,"total_lines":2,"start_offset":$offset,"content":"abc","has_more":${offset == 0}$next}]}""")
            return JsonObject(receipt("github_read", args, result) + mapOf("source_head_sha" to JsonPrimitive(head), "immutable" to JsonPrimitive(true)))
        }
        assertEquals(setOf(path), GitHubEvidenceProjection.reviewCoverage(listOf(part(3), part(0))))
        for (invalid in listOf(part(4), part(2), part(3, base), JsonObject(part(3) + ("binding" to JsonPrimitive("foreign"))))) {
            assertTrue(GitHubEvidenceProjection.reviewCoverage(listOf(part(0), invalid)).isEmpty())
        }
        assertTrue(GitHubEvidenceProjection.reviewCoverage(listOf(part(3))).isEmpty())
    }

    @Test fun issuedOffsetMustAdvanceTheOriginalWindowAndNeverRepeatAnAttempt() {
        val args = json("""{"owner":"owner","repo":"repo","commit_sha":"$head","ranges":[{"path":"$path","start_line":11,"max_lines":160}]}""")
        val range = json("""{"path":"$path","start_line":11,"end_line":170,"start_offset":8192}""")
        val native = JsonObject(range + ("commit_sha" to JsonPrimitive(head)))
        val call = json("""{"tool":"github_read__selected","arguments":{"owner":"owner","repo":"repo","commit_sha":"$head","ranges":[$range]}}""")
        val result = json("""{"commit_sha":"$head","items":[{"path":"$path","commit_sha":"$head","sha":"$blob","expected_blob_sha":"$blob","range_complete":false,"start_line":11,"end_line":170,"start_offset":0,"continuation":$native}]}""")
        val row = JsonObject(
            receipt("github_read__selected", args, result) + buildJsonObject {
                put("immutable", true)
                put("source_head_sha", head)
                put("retained_result_complete", true)
                put("retained_remote_continuations", Json.parseToJsonElement("""[{"pointer":"/items/0/continuation","native":$native,"call":$call}]"""))
            }
        )
        fun ready(source: JsonObject, pages: List<JsonObject> = listOf(call), extra: Map<String, JsonObject> = emptyMap()) =
            GitHubReviewSourceQueue.issuedSuffixes(mapOf("source" to source) + extra, pages, "owner/repo", "selected", base, head)
        assertEquals(listOf(call), ready(row))
        assertTrue(ready(row, emptyList()).isEmpty())
        assertTrue(ready(row, extra = mapOf("failed" to call)).isEmpty())
        assertTrue(ready(JsonObject(row + ("repository_role" to JsonPrimitive("READ_SOURCE")))).isEmpty())
        assertTrue(ready(JsonObject(row + ("binding" to JsonPrimitive("other")))).isEmpty())
        assertTrue(ready(JsonObject(row + ("source_head_sha" to JsonPrimitive(base)))).isEmpty())
        assertTrue(ready(json(row.toString().replace("8192", "0")), listOf(json(call.toString().replace("8192", "0")))).isEmpty())
        assertTrue(ready(json(row.toString().replace("false", "true"))).isEmpty())
        assertTrue(ready(row, listOf(json(call.toString().replace("selected", "other")))).isEmpty())
    }

    @Test fun attemptedWindowDoesNotClaimCaptureOrDeliveryAndDoesNotReplay() {
        val first = plan(mapOf("search" to search()))
        val call = first.recipes.first { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }
        val failed = receipt("github_read", call.getValue("arguments").jsonObject, json("{}"), success = false)
        val next = plan(mapOf("search" to search(), "failed" to failed))
        assertTrue(ranges(next).isEmpty())
        assertEquals(JsonPrimitive(1), next.checkpoint["attempted_windows"])
        assertEquals(JsonPrimitive(1), next.checkpoint["remaining_windows"])
        assertFalse(next.checkpoint.containsKey("captured_windows"))
        assertFalse(next.checkpoint.containsKey("delivered_windows"))
    }

    @Test fun anEarlierHeaderReadCannotRetireANewlyLocatedIncidentFunction() {
        val original = plan().recipes.first { it.getValue("arguments").jsonObject["commit_sha"] == JsonPrimitive(head) }
        val header = receipt("github_read", original.getValue("arguments").jsonObject, json("{}"))
        val work = plan(mapOf("header" to header, "search" to search()))
        assertEquals(JsonPrimitive(1750), ranges(work).single()["start_line"])
        assertEquals(JsonPrimitive(0), work.checkpoint["attempted_windows"])
    }

    @Test fun boundedHintIndexRetainsItsLimitWithoutClaimingExhaustiveSourceCoverage() {
        val rows = (0..8).associate { index -> "hint-$index" to search(line = 1000 + index * 400, declaration = null, symbol = "function$index") }
        val work = plan(rows)
        assertEquals(JsonPrimitive(true), work.checkpoint["source_hint_index_bounded"])
        assertEquals(JsonPrimitive(8), work.checkpoint["hinted_windows"])
        assertEquals(JsonPrimitive(9), work.checkpoint["total_windows"])
        assertEquals(JsonPrimitive(0), work.checkpoint["attempted_windows"])
        assertTrue(work.checkpoint.getValue("window_coverage_scope").toString().contains("not full changed-line"))
    }

    @Test fun failedExactSavedCursorStaysUnverifiedWithoutRepeatedAutomaticCalls() {
        val files = listOf(file(status = "added"))
        val first = plan(files = files)
        val cursor = json("""{"tool":"github_read","arguments":{"view_cursor":"saved:20:8192"}}""")
        val root = JsonObject(receipt("github_read", first.recipes.single().getValue("arguments").jsonObject, json("{}")) + ("view" to buildJsonObject { put("continuation_call", cursor) }))
        val failed = receipt("github_read", cursor.getValue("arguments").jsonObject, json("{}"), success = false)
        assertEquals(cursor, plan(mapOf("root" to root), files).recipes.single())
        val stopped = plan(mapOf("root" to root, "failed" to failed), files)
        assertTrue(stopped.recipes.isEmpty())
        assertEquals(JsonPrimitive(1), stopped.checkpoint["issued_local_pages_pending"])
        assertEquals(JsonPrimitive(1), stopped.checkpoint["local_page_calls_already_attempted"])
        assertEquals(JsonPrimitive(0), stopped.checkpoint["local_page_views_ready"])
    }
}
