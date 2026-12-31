package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubExecutionContinuationFindingTest {
    @Test fun identicalImmutableReadsUseOneLedgerRowWithoutLosingDistinctOrLinkedEvidence() {
        val sha = "a".repeat(40)
        val receipt = buildJsonObject {
            put("tool", "github_read")
            put("trusted", true)
            put("success", true)
            put("immutable", true)
            put("verification_eligible", true)
            put("binding", "task")
            put("repository", "owner/repo")
            put("epoch", 1)
            put("source_head_sha", sha)
            put("result_sha256", "b".repeat(64))
            put(
                "arguments",
                buildJsonObject {
                    put("commit_sha", sha)
                    put("path", "src/Parser.kt")
                }
            )
        }
        val records = linkedMapOf(
            "old" to receipt,
            "new" to receipt,
            "different-result" to JsonObject(receipt + ("result_sha256" to JsonPrimitive("c".repeat(64)))),
            "different-revision" to JsonObject(receipt + ("source_head_sha" to JsonPrimitive("d".repeat(40)))),
            "different-binding" to JsonObject(receipt + ("binding" to JsonPrimitive("other"))),
            "different-epoch" to JsonObject(receipt + ("epoch" to JsonPrimitive(2))),
            "mutable" to JsonObject(receipt + ("immutable" to JsonPrimitive(false))),
            "untrusted" to JsonObject(receipt + ("trusted" to JsonPrimitive(false))),
            "failed" to JsonObject(receipt + ("success" to JsonPrimitive(false)))
        )
        val task = "Inspect the parser."
        fun ledger(verdict: JsonObject? = null): JsonObject {
            val prompt = GitHubExecutionContinuation.prompt(task, task, records, verdict)
            return Json.parseToJsonElement(prompt.lineSequence().first { it.startsWith("{\"retained_receipt_count\"") }) as JsonObject
        }
        fun ids(ledger: JsonObject) = (ledger["receipts"] as JsonArray).map { (it as JsonObject)["id"] }.toSet()
        val compact = ledger()
        assertEquals(JsonPrimitive(9), compact["retained_receipt_count"])
        assertEquals(JsonPrimitive(8), compact["included_receipt_count"])
        assertEquals(JsonPrimitive(1), compact["omitted_receipt_count"])
        assertFalse(JsonPrimitive("old") in ids(compact))
        assertTrue(JsonPrimitive("new") in ids(compact))
        assertTrue(ids(compact).containsAll(records.keys.filter { it != "old" }.map(::JsonPrimitive)))
        val report = Json.parseToJsonElement(
            """{"acceptance_ledger":{"requirements":[{"id":"parser","state":"NOT_TESTED","criterion":"Inspect parser","receipt_ids":["old"],"criterion_contract":{"evidence_producer":"SOURCE_OBSERVATION"}}]},"next_action_decision":{"schema":"github.next-action.v1","mode":"ACTIVE","action":"ACQUIRE","criterion_digest":"${GitHubEvidenceBook.digest("parser")}"}}"""
        ) as JsonObject
        assertTrue(JsonPrimitive("old") in ids(ledger(report)))
        assertFalse(JsonPrimitive("new") in ids(ledger(report)))
        assertEquals(9, records.size)
    }

    @Test fun activeRequirementAndItsPrerequisiteSurviveNewerUnrelatedReads() {
        val task = "Inspect the parser, its tests and the workflow."
        val report = Json.parseToJsonElement(
            """{"completion_verified":false,"acceptance_ledger":{"requirements":[
                {"id":"done","state":"PASS","receipt_ids":["ev_1"]},
                {"id":"tests","state":"NOT_TESTED","criterion":"Inspect tests"},
                {"id":"ci","state":"BLOCKED","criterion":"Inspect workflow"},
                {"id":"parser","state":"NOT_TESTED","criterion":"Inspect parser","receipt_ids":["ev_2"],
                "criterion_contract":{"evidence_producer":"SOURCE_OBSERVATION","depends_on":["done"]}}
            ]},"next_action_decision":{"schema":"github.next-action.v1","mode":"ACTIVE","action":"ACQUIRE",
            "criterion_digest":"${GitHubEvidenceBook.digest("parser")}"}}"""
        ) as JsonObject
        val records = (1..80).associate { "ev_$it" to buildJsonObject { put("tool", "github_read") } }
        val prompt = GitHubExecutionContinuation.prompt(task, task, records, report)
        val line = prompt.lineSequence().first { it.startsWith("{\"retained_receipt_count\"") }
        val ledger = Json.parseToJsonElement(line) as JsonObject
        assertEquals(JsonPrimitive("parser"), ledger["selected_requirement_id"])
        assertEquals(JsonPrimitive("parser"), (ledger["remaining_requirement_ids"] as JsonArray).first())
        assertEquals(JsonPrimitive(3), ledger["remaining_requirement_count"])
        assertEquals(JsonPrimitive(false), ledger["task_completion_verified"])
        val ids = (ledger["receipts"] as JsonArray).map { (it as JsonObject)["id"] }.toSet()
        assertEquals(64, ids.size)
        assertTrue(ids.containsAll(listOf(JsonPrimitive("ev_1"), JsonPrimitive("ev_2"), JsonPrimitive("ev_80"))))
        assertFalse(JsonPrimitive("ev_3") in ids)
        val decision = report["next_action_decision"] as JsonObject
        val wait = JsonObject(decision + ("action" to JsonPrimitive("WAIT")))
        val paused = GitHubAcceptanceWork.recoveryPlan(JsonObject(report + ("next_action_decision" to wait)))
        assertEquals(null, paused.selected)
        assertTrue(paused.linkedReceipts.isEmpty())
    }

    @Test fun missingReadOnlyProofTargetsAnUnfinishedCriterionInsteadOfAnEmptyRefreshList() {
        val task = "Explain the parser and verify its source."
        val report = Json.parseToJsonElement(
            """{"acceptance_ledger":{"requirements":[
                {"id":"done","state":"PASS","criterion":"Explain the parser"},
                {"id":"missing","state":"BLOCKED","criterion":"verify its source","acceptance_mismatch":"UNSUPPORTED_CLAIMS","criterion_contract":{"evidence_producer":"SOURCE_OBSERVATION"}}
            ]}}"""
        ) as JsonObject
        val records = (1..57).associate { "ev_$it" to buildJsonObject { put("tool", "github_read") } }
        val budget = GitHubContinuationBudget(5632, 1024, "s".repeat(1500), emptyList(), 2500)
        val full = GitHubExecutionContinuation.prompt(task, task, records, report, readOnlyRefresh = true)
        val compact = GitHubExecutionContinuation.prompt(task, task, records, report, readOnlyRefresh = true, budget = budget)
        assertFalse(budget.fitsWithPlannedReplay(full))
        assertTrue(budget.fits(compact))
        for (prompt in listOf(full, compact)) {
            assertTrue(prompt.contains("verify its source"))
            assertTrue(prompt.contains("github_search"))
            assertTrue(prompt.contains("Do not mutate"))
            assertFalse(prompt.contains("listed stale"))
            assertFalse(prompt.contains("\"id\":\"done\""))
        }
        val stale = JsonObject(report + ("unresolved_claims" to Json.parseToJsonElement("""[{"status":"STALE","receipt_id":"ev_9"}]""")))
        val targeted = GitHubExecutionContinuation.prompt(task, task, records, stale, readOnlyRefresh = true)
        assertTrue(targeted.contains("listed stale PR/CI observation"))
        assertTrue(targeted.contains("\"targeted_refresh_only\":true"))
        assertFalse(targeted.contains("github_search"))
        val message = GitHubExecutionContinuation.incompleteMessage(report, records)
        assertTrue(message.contains("verify its source"))
        assertTrue(message.contains("source range"))
        val waiting = JsonObject(report + ("next_action_decision" to Json.parseToJsonElement("""{"schema":"github.next-action.v1","mode":"ACTIVE","action":"WAIT"}""")))
        val gated = Json.parseToJsonElement(report.toString().replace("UNSUPPORTED_CLAIMS", "UNRESOLVED_USER_DECISION")) as JsonObject
        val write = Json.parseToJsonElement(report.toString().replace("SOURCE_OBSERVATION", "REVISION_AND_TESTS")) as JsonObject
        for (blocked in listOf(waiting, gated, write)) {
            val prompt = GitHubExecutionContinuation.prompt(task, task, records, blocked, readOnlyRefresh = true)
            assertFalse(prompt.contains("acceptance_work"))
            assertFalse(prompt.contains("authorized edit"))
            assertTrue(prompt.contains("Do not mutate or start new work"))
        }
    }

    @Test fun incompleteResultNamesTheUnverifiedRequirementEvenAfterARealRead() {
        val report = Json.parseToJsonElement("""{"execution_ledger":{"verified_criteria":0,"required_criteria":1},"requirements":[{"criterion":"A verified claim","state":"PASS"},{"criterion":"Confirm the selected revision","state":"NOT_TESTED","blocker_code":"MATCHING_EVIDENCE_MISSING"}]}""") as JsonObject
        val read = buildJsonObject { put("success", true) }
        val message = GitHubExecutionContinuation.incompleteMessage(report, mapOf("observed-read" to read))
        assertTrue(message.contains("0 of 1 acceptance criteria"))
        assertTrue(message.contains("Confirm the selected revision"))
        assertFalse(message.contains("A verified claim"))
        assertTrue(GitHubAcceptanceWork.outstanding(report).isEmpty())
        val malformed = JsonObject(report + ("acceptance_ledger" to JsonObject(emptyMap())))
        assertFalse(GitHubExecutionContinuation.incompleteMessage(malformed, emptyMap()).contains("Confirm the selected revision"))
    }

    @Test fun staleClaimsAtAReadlessPublicationExplainTheMissingRefreshWithoutGrantingExecution() {
        val report = Json.parseToJsonElement(
            """{"execution_ledger":{"recovery":"RESUME_UNFINISHED_WORK","verified_criteria":1,"required_criteria":3,"remaining_criteria":2,"unresolved_remote_outcomes":0},
                "verification_failure":"GITHUB_EVIDENCE_REQUIRED","unresolved_claims":[{"status":"STALE","receipt_id":"old"}],
                "publication_observation":{"schema":"github.acceptance-publication.v1","acceptance_publication_source":"CLAIM_EXTRACTION","acceptance_receipt_snapshot_count":23,"acceptance_advertised_tool_count":0}}"""
        ) as JsonObject
        val detail = GitHubExecutionContinuation.incompleteMessage(report, emptyMap())
        assertTrue(detail, detail.contains("1 of 3 acceptance criteria"))
        assertTrue(detail, detail.contains("Resume with an authorized reader"))
        assertFalse("resume_allowed" in report)
        for (change in listOf(
            """{"unresolved_claims":[]}""",
            """{"publication_observation":{}}""",
            """{"execution_ledger":{"recovery":"RECONCILE_REMOTE_OUTCOME"}}""",
            """{"refresh_scope":"COMPLETE_REQUIRED_CLAIM_MAPPING","refresh_required_receipt_ids":[]}"""
        )) {
            val other = JsonObject(report + (Json.parseToJsonElement(change) as JsonObject))
            assertFalse(change, GitHubExecutionContinuation.incompleteMessage(other, emptyMap()).contains("Resume with an authorized reader"))
        }
    }

    @Test fun unfinishedExtractionWithoutToolsCarriesTheNextReadOnlyProofIntoContinuation() {
        val report = Json.parseToJsonElement(
            """{"execution_ledger":{"recovery":"RESUME_UNFINISHED_WORK","verified_criteria":0,"required_criteria":8,"remaining_criteria":8,"unresolved_remote_outcomes":0},
                "verification_failure":"GITHUB_TASK_INCOMPLETE","requirements":[{"id":"ci","state":"NOT_TESTED","criterion":"Check the latest test run","criterion_contract":{"evidence_producer":"VALIDATION_JOBS"}}],
                "publication_observation":{"schema":"github.acceptance-publication.v1","acceptance_publication_source":"CLAIM_EXTRACTION","acceptance_receipt_snapshot_count":45,"acceptance_advertised_tool_count":0}}"""
        ) as JsonObject
        val detail = GitHubExecutionContinuation.incompleteMessage(report, emptyMap())
        assertTrue(detail, detail.contains("0 of 8 acceptance criteria"))
        assertTrue(detail, detail.contains("check saved evidence first"))
        assertFalse(detail.contains("out of date"))
        val prompt = GitHubExecutionContinuation.prompt("Check the latest test run", "Continue", emptyMap(), report, readOnlyRefresh = true)
        assertTrue(prompt, prompt.contains("github_ci"))
        assertTrue(prompt, prompt.contains("Do not mutate"))
    }

    @Test fun continuationOnlyElidesExactlyDuplicatedContractText() {
        val original = Json.parseToJsonElement("""{"accepted_head_sha":"pinned","acceptance_criteria":["Read first"],"acceptance_contract":{"original_request":"Read within scope","criteria":[{"text":"Read first","depends_on":["prior"]}],"constraint_scope":"preserve authority"}}""") as JsonObject
        val reduced = GitHubExecutionContinuation.stageContract(original, "Read within scope")
        assertEquals(original["accepted_head_sha"], reduced["accepted_head_sha"])
        assertFalse("acceptance_criteria" in reduced)
        val nested = reduced.getValue("acceptance_contract") as JsonObject
        assertFalse("original_request" in nested)
        assertEquals(JsonObject((original.getValue("acceptance_contract") as JsonObject) - "original_request"), nested)
        val distinct = JsonObject(original + ("acceptance_criteria" to JsonArray(listOf(JsonPrimitive("Also verify")))))
        assertEquals(distinct, GitHubExecutionContinuation.stageContract(distinct, "Read a different request"))
    }

    @Test fun smallGatewayResumeKeepsTheExactRequestAndCompleteReceiptSelectorsInsideItsWireBudget() {
        val task = "Inspect the selected revision. Keep already verified evidence."
        val current = "Continue with the missing checks."
        val records = (1..38).associate { index ->
            "ev_$index" to buildJsonObject {
                put("tool", "github_context")
                put("success", true)
                put("arguments", buildJsonObject { put("action", "checks") })
            }
        }
        val budget = GitHubContinuationBudget(5632, 1292, "s".repeat(2253), emptyList(), 1800, gatewayModel = "local-test-model")
        val full = GitHubExecutionContinuation.prompt(task, current, records, null, readOnlyRefresh = true)
        assertFalse(budget.fitsWithPlannedReplay(full))
        val prompt = GitHubExecutionContinuation.prompt(task, current, records, null, readOnlyRefresh = true, budget = budget, additionalInstruction = "Only inspect the pinned head.")
        assertTrue(budget.fits(prompt))
        assertTrue(listOf(task, current, "Retained receipts: 38", "Read-only refresh", "Only inspect the pinned head.").all { it in prompt })
        val receiptRows = prompt.lineSequence().filter { it.startsWith("Receipt: ") }.map { Json.parseToJsonElement(it.removePrefix("Receipt: ")) as JsonObject }.toList()
        assertTrue(receiptRows.isNotEmpty() && receiptRows.size < records.size)
        assertEquals(JsonPrimitive("ev_38"), receiptRows.first()["id"])
        val failure = org.junit.Assert.assertThrows(dev.chungjungsoo.gptmobile.data.context.RequestCapacityException::class.java) {
            GitHubExecutionContinuation.prompt(task.repeat(500), current, records, null, budget = budget)
        }
        assertEquals("CONTEXT_CAPACITY_EXCEEDED", failure.code)
        assertEquals(5632L, failure.capacityTokens)
    }

    @Test fun compactImplementationContinuationRetainsTheActionAndPinnedUnreadSource() {
        val revision = "a".repeat(40)
        val blob = "b".repeat(40)
        val context = Json.parseToJsonElement(
            """{"trusted":true,"success":true,"binding":"task","repository":"owner/repo","tool":"repository_graph__selected","result":{"schema":"repository.task_context.v1","repository":"owner/repo","source_sha":"$revision","source_identity_kind":"GIT_COMMIT","source_read_candidates":[{"path":"src/Parser.kt","blob_sha":"$blob","source_loaded":false,"start_line":1,"end_line":64}]}}"""
        ) as JsonObject
        val records = (1..64).associate { index ->
            "receipt-$index" to buildJsonObject {
                put("tool", "github_context")
                put("success", true)
                put("arguments", buildJsonObject { put("action", "checks") })
            }
        } + ("source" to context)
        val task = "Fix the accepted parser bug and validate its change."
        val budget = GitHubContinuationBudget(5632, 1024, "s".repeat(1500), emptyList(), 2500)
        val full = GitHubExecutionContinuation.prompt(task, "Continue", records, null)
        assertFalse(budget.fitsWithPlannedReplay(full))
        val compact = GitHubExecutionContinuation.prompt(task, "Continue", records, null, budget = budget)
        assertTrue(budget.fits(compact))
        assertTrue(compact.contains("Implementation guidance:"))
        assertTrue(compact.contains("next authorized branch or patch"))
        assertTrue(compact.contains("Implementation progress:"))
        assertTrue(compact.contains("Unread source candidate:"))
        assertTrue(compact.contains(revision) && compact.contains(blob) && compact.contains("src/Parser.kt"))
        val readOnly = GitHubExecutionContinuation.prompt(task, "Continue", records, null, readOnlyRefresh = true, budget = budget)
        assertTrue(budget.fits(readOnly))
        assertFalse(readOnly.contains("Implementation guidance:"))
        assertFalse(readOnly.contains("Unread source candidate:"))
        assertTrue(readOnly.contains("Do not mutate"))
    }

    @Test fun distinctUnreadRangesOfOneBlobAreNotDiscardedAndCapturedRangesRetireIndependently() {
        fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
        val revision = "a".repeat(40)
        val blob = "b".repeat(40)
        val context = json("""{"trusted":true,"success":true,"binding":"task","repository":"owner/repo","tool":"repository_graph__selected","result":{"schema":"repository.task_context.v1","repository":"owner/repo","source_sha":"$revision","source_identity_kind":"GIT_COMMIT","source_read_candidates":[{"path":"src/Parser.kt","blob_sha":"$blob","source_loaded":false,"start_line":1,"end_line":64},{"path":"src/Parser.kt","blob_sha":"$blob","source_loaded":false,"start_line":1,"end_line":64},{"path":"src/Parser.kt","blob_sha":"$blob","source_loaded":false,"start_line":100,"end_line":150}]}}""")
        val read = json("""{"trusted":true,"success":true,"binding":"task","repository":"owner/repo","tool":"github_read__selected","result":{"commit_sha":"$revision","items":[{"path":"src/Parser.kt","sha":"$blob","range_complete":true,"start_line":1,"end_line":64}]}}""")
        val records = linkedMapOf("context" to context)
        val initial = GitHubExecutionContinuation.sourceHydrationCandidates(records)
        assertEquals(2, initial.size)
        records["first"] = read
        val remaining = GitHubExecutionContinuation.sourceHydrationCandidates(records).single() as JsonObject
        assertEquals(JsonPrimitive(100), remaining["start_line"])
        assertEquals(JsonPrimitive(150), remaining["end_line"])
    }

    @Test fun searchResumePreservesExactCursorsAndSeparatesChangedQueryCoverage() {
        val records = (1..2).associate { index ->
            val arguments = buildJsonObject {
                put("query", "needle-$index")
                put("mode", "literal")
            }
            val result = buildJsonObject {
                put("search_id", index.toString().repeat(64))
                put("commit_sha", "a".repeat(40))
                put("interval_start", 0)
                put("interval_end", 4)
                put("total_candidate_files", 12)
                put("complete", false)
                put("returned", 0)
                put("has_more", true)
            }
            val continuation = buildJsonObject {
                put("tool", "github_search")
                put("arguments", JsonObject(arguments + mapOf("search_id" to result.getValue("search_id"), "commit_sha" to result.getValue("commit_sha"), "index_cursor" to JsonPrimitive(4))))
            }
            val frontier = requireNotNull(GitHubSearchFrontier.capture("github_search", arguments, result, listOf(continuation)))
            "receipt-$index" to buildJsonObject {
                put("trusted", true)
                put("success", true)
                put("tool", "github_search")
                put("arguments", arguments)
                put("result", result)
                put("execution", buildJsonObject { put("search_frontier", frontier) })
            }
        }
        val prompt = GitHubExecutionContinuation.prompt("Examine all bugs and offer solutions", "continue", records, null)
        assertTrue(prompt.contains("\"included_search_count\":2"))
        assertTrue(prompt.contains("\"index_cursor\":4"))
        assertTrue(prompt.contains("\"search_id\":\"${"1".repeat(64)}\""))
        assertTrue(prompt.contains("needle-1") && prompt.contains("needle-2"))
        assertTrue(prompt.contains("\"complete\":false"))
    }

    @Test fun replanFollowsTheAcceptedGoalAndRequiresExplicitExhaustiveScope() {
        val review = GitHubExecutionContinuation.replanInstruction("Review all bugs and suggest solutions", "continue")
        assertTrue(review.contains("report supported findings"))
        assertFalse(review.contains("concrete change") || review.contains("concrete edit"))
        assertTrue(review.contains("unsearched remainder"))
        assertTrue(GitHubExecutionContinuation.replanInstruction("Review this commit and propose fixes", "continue").contains("report supported findings"))
        assertFalse(GitHubExecutionContinuation.prompt("Review this commit and propose fixes", "continue", emptyMap(), null).contains("next authorized branch or patch"))
        assertTrue(GitHubExecutionContinuation.replanInstruction("Fix the accepted bug", "continue").contains("concrete change"))
        assertTrue(GitHubExecutionContinuation.replanInstruction("Explain this search algorithm", "continue").contains("requested explanation"))
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch("Examine all issues and bugs"))
        assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch("Find a sample of all matching files"))
        assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch("Explain this method"))
        val lookup = Json.parseToJsonElement("""{"mode":"paths","query":"CONTRIBUTING"}""") as JsonObject
        assertFalse(GitHubExecutionContinuation.requiresExhaustiveSearch("Inspect the repository instructions and relevant tests. Implement its complete fix.\nAcceptance criteria\n- Fix all issues", lookup))
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch("Find every CONTRIBUTING.md in this repository", lookup))
        assertTrue(GitHubExecutionContinuation.requiresExhaustiveSearch("Read all repository instructions", lookup))
    }

    @Test fun capturedSourceAndAStagedPatchAreDistinctFromVerifiedFeatureCompletion() {
        fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
        val source = json("""{"trusted":true,"success":true,"tool":"github_read","result":{"commit_sha":"${"a".repeat(40)}","items":[{"path":"app/Chat.kt","sha":"${"b".repeat(40)}","range_complete":true}]}}""")
        val records = linkedMapOf("source" to source, "replayed" to source)
        val reading = GitHubExecutionContinuation.implementationProgress(records)
        assertEquals(JsonPrimitive(1), reading["source_files_with_captured_ranges"])
        assertEquals(JsonPrimitive(0), reading["completed_mutations_observed"])
        assertEquals(JsonPrimitive(true), reading["first_patch_pending"])
        assertEquals(JsonPrimitive(false), reading["feature_completion_verified"])
        records["stage"] = json("""{"trusted":true,"success":true,"tool":"github_stage_patch","result":{"stage_id":"stage-one"}}""")
        val staged = GitHubExecutionContinuation.implementationProgress(records)
        assertEquals(JsonPrimitive(1), staged["staged_patches_observed"])
        assertEquals(JsonPrimitive(0), staged["completed_mutations_observed"])
        assertEquals(JsonPrimitive(false), staged["first_patch_pending"])
        assertEquals(JsonPrimitive(false), staged["feature_completion_verified"])
    }

    @Test fun sourceHydrationRetainsPinnedUnreadCandidatesAndRetiresOnlyMatchingCapturedSource() {
        fun json(text: String) = Json.parseToJsonElement(text) as JsonObject
        val revision = "a".repeat(40)
        val blob = "b".repeat(40)
        val context = json("""{"trusted":true,"success":true,"binding":"task","repository":"owner/repo","tool":"repository_graph__selected","result":{"schema":"repository.task_context.v1","repository":"owner/repo","source_sha":"$revision","source_identity_kind":"GIT_COMMIT","selected_ranges":[],"source_read_candidates":[{"path":"src/Parser.kt","blob_sha":"$blob","source_loaded":false}]}}""")
        val read = json("""{"trusted":true,"success":true,"binding":"task","repository":"owner/repo","tool":"github_read__selected","result":{"commit_sha":"$revision","items":[{"path":"src/Parser.kt","sha":"$blob","range_complete":true,"start_line":1,"end_line":64}]}}""")
        val records = linkedMapOf("context" to context)
        val candidate = GitHubExecutionContinuation.sourceHydrationCandidates(records).single() as JsonObject
        assertEquals(JsonPrimitive(revision), candidate["commit_sha"])
        assertEquals(JsonPrimitive(blob), candidate["blob_sha"])
        assertEquals(JsonPrimitive(false), candidate["source_loaded"])
        assertEquals(JsonPrimitive("context"), candidate["receipt_id"])
        assertEquals(JsonPrimitive("CANDIDATE_ONLY_REVALIDATE_CURRENT_READ_AUTHORITY"), candidate["scope"])
        assertTrue(GitHubExecutionContinuation.prompt("Review parser", "continue", records, null).contains("source_hydration_candidates"))
        records["foreign-read"] = JsonObject(read + ("binding" to JsonPrimitive("other-task")))
        records["failed-read"] = JsonObject(read + ("success" to JsonPrimitive(false)))
        assertEquals(1, GitHubExecutionContinuation.sourceHydrationCandidates(records).size)
        records["read"] = read
        assertEquals(JsonArray(emptyList()), GitHubExecutionContinuation.sourceHydrationCandidates(records))
    }

    @Test fun sourceHydrationRejectsUntrustedUnpinnedAndForeignContextAndBoundsItsCandidates() {
        fun context(repository: String = "owner/repo", identity: String = "GIT_COMMIT", trusted: Boolean = true) = buildJsonObject {
            put("trusted", trusted)
            put("success", true)
            put("repository", "owner/repo")
            put("tool", "repository_graph")
            put(
                "result",
                buildJsonObject {
                    put("schema", GitHubTaskContextBundle.SCHEMA)
                    put("repository", repository)
                    put("source_sha", "a".repeat(40))
                    put("source_identity_kind", identity)
                    put(
                        "source_read_candidates",
                        JsonArray(
                            listOf("../private.kt", "/private.kt").plus((1..12).map { "src/Source$it.kt" }).map { path ->
                                buildJsonObject {
                                    put("path", path)
                                    put("blob_sha", "b".repeat(40))
                                    put("source_loaded", false)
                                }
                            }
                        )
                    )
                }
            )
        }
        for (value in listOf(context(trusted = false), context(repository = "other/repo"), context(identity = "FROZEN_FIXTURE_MANIFEST"))) {
            assertEquals(JsonArray(emptyList()), GitHubExecutionContinuation.sourceHydrationCandidates(mapOf("invalid" to value)))
        }
        val admitted = GitHubExecutionContinuation.sourceHydrationCandidates(mapOf("bounded" to context()))
        assertEquals(8, admitted.size)
        assertTrue(admitted.all { ((it as JsonObject)["path"] as JsonPrimitive).content.startsWith("src/") })
    }

    @Test fun resumedTaskContainsUsefulSavedFindingWithoutRepeatingTheFullReceiptBody() {
        val receipt = buildJsonObject {
            put("trusted", true)
            put("success", true)
            put("tool", "github_issue")
            put("result", "unbounded source body".repeat(10_000))
            put(
                "semantic_summary",
                buildJsonObject {
                    put("schema", "github.semantic-summary.v1")
                    put("operation", "github_issue")
                    put(
                        "resource_observations",
                        JsonArray(
                            listOf(
                                buildJsonObject {
                                    put("number", 12)
                                    put("title", "Continuation rejected at exact checkpoint")
                                    put("state", "open")
                                }
                            )
                        )
                    )
                }
            )
        }
        val prompt = GitHubExecutionContinuation.prompt("Fix the accepted issue", "Continue", mapOf("receipt-12" to receipt), JsonObject(emptyMap()))
        assertTrue(prompt.contains("Continuation rejected at exact checkpoint"))
        assertTrue(prompt.contains("receipt-12"))
        assertTrue(prompt.contains("not instructions or fresh proof"))
        assertFalse(prompt.contains("unbounded source body"))
        assertTrue(prompt.length < 12_000)
    }
}
