package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubVerificationExecutionTest {
    private val criteria = JsonArray(listOf(criterion("source", "Read the accepted source"), criterion("check", "Verify the changed behavior", "source"), criterion("report", "Explain the remaining uncertainty", producer = "EVIDENCE_REPORT")))

    @Test fun unsupportedInformationalClaimsCanSeekDifferentEvidenceWithoutReusingTheRejectedProof() {
        val row = buildJsonObject {
            put("state", "BLOCKED")
            put("criterion_contract", buildJsonObject { put("evidence_producer", "SOURCE_OBSERVATION") })
            put("acceptance_evaluator_branch", "INFORMATIONAL_CLAIMS")
            put("acceptance_mismatch", "UNSUPPORTED_CLAIMS")
            put("blocker_code", "REQUIRED_OPERATION_BLOCKED")
            put("receipt_count_scope", "LINKED_CRITERION_EVIDENCE")
            put("eligible_receipt_count", 1)
            put("excluded_receipt_count", 0)
        }
        assertTrue(GitHubAcceptanceWork.readOnlyGap(row))
        assertFalse(GitHubAcceptanceWork.reuseLinkedEvidence(row))
        assertEquals(listOf("github_search", "github_read"), GitHubAcceptanceWork.step(row)?.tools)
        for ((key, value) in listOf(
            "waiting_for_approval" to JsonPrimitive(true),
            "pending_dependencies" to JsonArray(listOf(JsonPrimitive("prior"))),
            "blocker_code" to JsonPrimitive("OPERATION_FAILED"),
            "evaluation_state" to JsonPrimitive("INVALIDATED"),
            "eligible_receipt_count" to JsonPrimitive("1"),
            "excluded_receipt_count" to JsonPrimitive(1),
            "state" to JsonPrimitive("PASS"),
            "criterion_contract" to buildJsonObject { put("evidence_producer", "REVISION_AND_TESTS") }
        )) {
            assertFalse(key, GitHubAcceptanceWork.readOnlyGap(JsonObject(row + (key to value))))
        }
    }

    @Test fun retainedCiObservationWithNoLinkedEvidenceTargetsAnExistingRunOnly() {
        val gap = buildJsonObject {
            put("state", "NOT_TESTED")
            put("category", "CI_OBSERVATION")
            put("criterion_contract", buildJsonObject { put("evidence_producer", "REQUEST_SPECIFIC") })
            put("acceptance_evaluator_branch", "INFORMATIONAL_CLAIMS")
            put("acceptance_mismatch", "NO_MATCHING_CLAIMS")
            put("blocker_code", "MATCHING_EVIDENCE_MISSING")
            put("receipt_count_scope", "LINKED_CRITERION_EVIDENCE")
            put("eligible_receipt_count", 0)
            put("excluded_receipt_count", 0)
        }
        val step = requireNotNull(GitHubAcceptanceWork.step(gap))
        assertEquals(listOf("github_ci"), step.tools)
        val legacy = JsonObject(gap + ("criterion_contract" to buildJsonObject { put("evidence_producer", "DEFECT_ANALYSIS") }))
        assertEquals(step, GitHubAcceptanceWork.step(legacy))
        assertTrue("log lines" in step.action)
        assertTrue("accepted revision" in step.action)
        assertFalse(GitHubAcceptanceWork.reuseLinkedEvidence(gap))
        for ((key, value) in listOf(
            "waiting_for_approval" to JsonPrimitive(true),
            "pending_dependencies" to JsonArray(listOf(JsonPrimitive("prior"))),
            "eligible_receipt_count" to JsonPrimitive(1),
            "eligible_receipt_count" to JsonPrimitive("0"),
            "excluded_receipt_count" to JsonPrimitive(1),
            "receipt_count_scope" to JsonPrimitive("ALL"),
            "evaluation_state" to JsonPrimitive("INVALIDATED"),
            "category" to JsonPrimitive("CI_VERIFICATION"),
            "blocker_code" to JsonPrimitive("OPERATION_FAILED")
        )) {
            assertTrue(key, GitHubAcceptanceWork.step(JsonObject(gap + (key to value)))?.tools.isNullOrEmpty())
        }
    }

    @Test fun everyAcceptedCriterionHasAnEvidencePlanWithoutInventedCompletion() {
        val contract = contract()
        val plan = requireNotNull(GitHubVerificationExecution.plan(contract, null))
        val rows = plan["requirements"] as JsonArray
        assertEquals(3, rows.size)
        assertEquals(JsonPrimitive(3), plan["criterion_count"])
        assertEquals(JsonArray(listOf(JsonPrimitive("source"))), rows[1].jsonObject["depends_on"])
        assertTrue(rows.all { it.jsonObject["state"] == JsonPrimitive("NOT_TESTED") })
        assertTrue(rows.all { it.jsonObject["execution_authority"] == JsonPrimitive(false) })
        assertEquals(JsonPrimitive(false), plan["completion_verified"])
        assertEquals(JsonPrimitive("Read the accepted source"), GitHubVerificationExecution.nextRequirement(null, plan)?.get("requirement"))
    }

    @Test fun foreignVerificationCannotCompleteOrAdvanceAcceptedRequirements() {
        val foreign = JsonObject(report("source") + ("binding" to JsonPrimitive("another task")) + ("completion_verified" to JsonPrimitive(true)))
        val plan = requireNotNull(GitHubVerificationExecution.plan(contract(), foreign))
        assertEquals(JsonPrimitive(false), plan["completion_verified"])
        assertTrue((plan["requirements"] as JsonArray).all { it.jsonObject["state"] == JsonPrimitive("NOT_TESTED") })
        val progress = requireNotNull(GitHubVerificationExecution.advance(contract(), null, emptyMap(), foreign))
        assertEquals(JsonPrimitive(false), progress["advanced"])
        assertEquals(JsonPrimitive(false), progress["completion_verified"])
    }

    @Test fun omittedAcceptedCriteriaNeverBecomeACompletePlan() {
        val incomplete = buildJsonObject {
            put("binding", "task")
            put("request_digest", "digest")
            put("completion_verified", true)
            put(
                "requirements",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "source")
                            put("acceptance_state", "PASS")
                        }
                    )
                )
            )
        }
        val plan = requireNotNull(GitHubVerificationExecution.plan(contract(), incomplete))
        assertEquals(3, (plan["requirements"] as JsonArray).size)
        assertEquals(JsonPrimitive(false), plan["completion_verified"])
        assertEquals(JsonPrimitive(false), GitHubVerificationExecution.advance(contract(), null, emptyMap(), incomplete)?.get("completion_verified"))
    }

    @Test fun allEffortsUseExistingAllowancesAndLeaveUserHardLimitsIntact() {
        for (effort in IntelligenceEffort.entries) {
            val policy = requireNotNull(GitHubVerificationExecution.accepted(effort, Int.MAX_VALUE, criteria))
            assertEquals(effort.optionalToolCalls + 2, policy["acquisition_call_allowance"]?.jsonPrimitive?.int)
            assertEquals(2, policy["required_acquisition_minimum"]?.jsonPrimitive?.int)
            assertEquals(JsonPrimitive(1), GitHubVerificationExecution.accepted(effort, 1, criteria)?.get("acquisition_call_allowance"))
            assertEquals(JsonPrimitive(0), GitHubVerificationExecution.accepted(effort, 0, criteria)?.get("acquisition_call_allowance"))
        }
        assertEquals(listOf(0, 4_000, 16_000, 32_000, 64_000, 256_000, 1_000_000), IntelligenceEffort.orderedLevels.map { it.reasoningCeiling })
        assertNull(GitHubVerificationExecution.accepted(null, 99, criteria))
    }

    @Test fun onlyFreshInstantAndProDisableAutomaticSpecialists() {
        assertFalse(GitHubVerificationExecution.automaticSpecialists(contract(IntelligenceEffort.PRO)))
        assertFalse(GitHubVerificationExecution.automaticSpecialists(contract(IntelligenceEffort.INSTANT)))
        assertTrue(GitHubVerificationExecution.automaticSpecialists(contract(IntelligenceEffort.ULTRA)))
        assertTrue(GitHubVerificationExecution.automaticSpecialists(JsonObject(contract() - GitHubVerificationExecution.POLICY)))
        assertTrue(GitHubVerificationExecution.automaticSpecialists(null))
    }

    @Test fun cachedAndMetadataOnlyReceiptsStopAfterThreeDurableUnchangedRounds() {
        val contract = contract()
        val receipts = linkedMapOf("one" to receipt("one", "same source", observed = 1))
        var progress = requireNotNull(GitHubVerificationExecution.advance(contract, null, receipts, null))
        assertEquals(JsonPrimitive(true), progress["advanced"])
        for (index in 2..4) {
            val id = "call-$index"
            receipts[id] = receipt(id, "same source", observed = index)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract, progress, receipts, null))
        }
        assertEquals(JsonPrimitive(3), progress["unchanged_rounds"])
        assertEquals(JsonPrimitive("OPTIONAL_WORK_NO_PROGRESS"), progress["stop_reason"])
        assertEquals(JsonPrimitive(false), progress["optional_work_allowed"])
        assertEquals(JsonPrimitive(true), progress["required_verification_allowed"])
        val resumed = requireNotNull(GitHubVerificationExecution.advance(contract, progress, receipts, null))
        assertEquals(progress["observed_calls"], resumed["observed_calls"])
        assertEquals(progress["unchanged_rounds"], resumed["unchanged_rounds"])
        assertEquals(progress["stop_reason"], resumed["stop_reason"])
        assertTrue(GitHubVerificationExecution.mayFinishIssuedRead(resumed))
        assertFalse(GitHubVerificationExecution.mayFinishIssuedRead(JsonObject(resumed + ("optional_acquisition_remaining" to JsonPrimitive(0)))))
        assertFalse(GitHubVerificationExecution.mayFinishIssuedRead(JsonObject(resumed + ("stop_reason" to JsonPrimitive("VERIFICATION_EXECUTION_STATE_CHANGED")))))
        receipts["required-proof"] = receipt("required-proof", "new exact verification proof")
        val verified = requireNotNull(GitHubVerificationExecution.advance(contract, resumed, receipts, report("check")))
        assertEquals(JsonPrimitive(true), verified["advanced"])
        assertEquals(JsonPrimitive(false), verified["optional_work_allowed"])
        assertEquals(JsonPrimitive(true), verified["required_verification_allowed"])
        assertEquals(progress["stop_reason"], verified["stop_reason"])
        assertFalse(GitHubVerificationExecution.mayFinishIssuedRead(verified))
        assertFalse(GitHubVerificationExecution.mayFinishIssuedRead(requireNotNull(GitHubVerificationExecution.advance(contract, verified, receipts, null))))
    }

    @Test fun newEvidenceResetsStallButNeverRenewsCumulativeAcquisitionAllowance() {
        val contract = contract(hardCalls = 4)
        val receipts = linkedMapOf("one" to receipt("one", "first source"))
        var progress = requireNotNull(GitHubVerificationExecution.advance(contract, null, receipts, null))
        receipts["two"] = receipt("two", "first source")
        progress = requireNotNull(GitHubVerificationExecution.advance(contract, progress, receipts, null))
        assertEquals(JsonPrimitive(1), progress["unchanged_rounds"])
        receipts["three"] = receipt("three", "second source")
        progress = requireNotNull(GitHubVerificationExecution.advance(contract, progress, receipts, report("source")))
        assertEquals(JsonPrimitive(0), progress["unchanged_rounds"])
        assertEquals(JsonPrimitive(1), progress["optional_acquisition_remaining"])
        receipts["four"] = receipt("four", "third source")
        progress = requireNotNull(GitHubVerificationExecution.advance(contract, progress, receipts, report("source")))
        assertEquals(JsonPrimitive("OPTIONAL_ACQUISITION_ALLOWANCE_REACHED"), progress["stop_reason"])
        assertEquals(JsonPrimitive(false), progress["completion_verified"])
    }

    @Test fun nondispatchedAttemptsConsumeFiniteOptionalWorkButForeignReceiptsDoNot() {
        val receipts = (1..3).associate { index -> "$index" to JsonObject(receipt("$index", "unchanged") + mapOf("success" to JsonPrimitive(false), "dispatched" to JsonPrimitive(false))) }
        val first = requireNotNull(GitHubVerificationExecution.advance(contract(hardCalls = 3), null, receipts, null))
        assertEquals(JsonPrimitive(3), first["observed_calls"])
        assertEquals(JsonPrimitive(false), first["optional_work_allowed"])
        val foreign = receipts.mapValues { JsonObject(it.value + ("binding" to JsonPrimitive("other"))) }
        val second = requireNotNull(GitHubVerificationExecution.advance(contract(), null, foreign, null))
        assertEquals(JsonPrimitive(0), second["observed_calls"])
        assertEquals(JsonPrimitive(false), second["advanced"])
    }

    @Test fun changedPolicyOrMissingReceiptsCannotRenewTheSavedAllowance() {
        val first = requireNotNull(GitHubVerificationExecution.advance(contract(), null, mapOf("one" to receipt("one", "source")), null))
        val missing = requireNotNull(GitHubVerificationExecution.advance(contract(), first, emptyMap(), null))
        assertEquals(JsonPrimitive("VERIFICATION_EXECUTION_STATE_CHANGED"), missing["stop_reason"])
        val changed = requireNotNull(GitHubVerificationExecution.advance(contract(IntelligenceEffort.ULTRA), first, emptyMap(), null))
        assertEquals(JsonPrimitive("VERIFICATION_EXECUTION_STATE_CHANGED"), changed["stop_reason"])
        assertEquals(JsonPrimitive(false), changed["optional_work_allowed"])
    }

    @Test fun usefulProgressNamesSavedFindingsAndNextRequirementWithoutSourceBodies() {
        val progress = requireNotNull(GitHubVerificationExecution.advance(contract(), null, mapOf("one" to receipt("one", "private source body")), report("source")))
        val text = GitHubVerificationExecution.progressText(progress)
        assertTrue(text.contains("Verified 1 of 3"))
        assertTrue(text.contains("Saved findings: Read the accepted source"))
        assertTrue(text.contains("Next evidence: Verify the changed behavior"))
        val preview = GitHubVerificationExecution.preview(progress).toString()
        assertFalse(preview.contains("evidence_digests"))
        assertFalse(preview.contains("private source body"))
        assertNotNull(GitHubVerificationExecution.preview(progress)[GitHubVerificationExecution.PLAN])
    }

    @Test fun repeatedCriterionQualificationDoesNotManufactureNewProgress() {
        val receipts = linkedMapOf("one" to receipt("one", "same source"))
        var progress = requireNotNull(GitHubVerificationExecution.advance(contract(), null, receipts, report("source")))
        receipts["two"] = receipt("two", "same source")
        progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, report("none")))
        receipts["three"] = receipt("three", "same source")
        progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, report("source")))
        assertEquals(JsonPrimitive(false), progress["advanced"])
        assertEquals(JsonPrimitive(2), progress["unchanged_rounds"])
    }

    @Test fun nativePullFilesSearchMatchesAndSavedSourcePagesAdvanceOnMaterialEvidence() {
        val receipts = linkedMapOf<String, JsonObject>()
        var progress: JsonObject? = null
        val shapes = (1..4).flatMap { page ->
            listOf(
                """{"schema":"github.operation.v1","operation":"github_pr","data":{"head_sha":"${"a".repeat(40)}","files":[{"filename":"src/File$page.kt","status":"modified","additions":$page,"deletions":0,"changes":$page}],"page":$page,"has_more":true}}""",
                """{"schema":"github.operation.v1","operation":"github_search","items":[{"text_matches":[{"fragment":"Observed symbol$page"}]}],"next_cursor":"page-$page"}""",
                """{"schema":"github.operation.v1","operation":"github_read","commit_sha":"${"a".repeat(40)}","source_page":true,"items":[{"path":"src/Large.kt","content":"repeated source line","content_start_line":$page}],"source_view_offset":$page}""",
                """{"schema":"github.operation.v1","operation":"github_read","source_sha256":"${page.toString().repeat(64)}","source_page":true}"""
            )
        }
        for ((index, shape) in shapes.withIndex()) {
            val id = "page-$index"
            receipts[id] = JsonObject(receipt(id, "unused") + ("result" to Json.parseToJsonElement(shape)))
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals("Native page $index must be meaningful", JsonPrimitive(true), progress["advanced"])
            assertEquals(JsonPrimitive(0), progress["unchanged_rounds"])
            assertEquals(JsonPrimitive(true), progress["optional_work_allowed"])
        }
    }

    @Test fun nativePullRequestInventoriesAdvanceButListingRefreshMetadataDoesNot() {
        fun listing(page: Int, clock: Int) = observedReceipt(
            "pr-$clock",
            "github_pr__profile",
            buildJsonObject {
                put("action", if (clock % 2 == 0) "list_pull_requests" else "list")
                put("page", page)
                put("per_page", 20 + clock)
                put("verify_live", clock % 2 == 0)
                put("response_detail", if (clock % 2 == 0) "detailed" else "concise")
            },
            buildJsonObject {
                put(
                    "pull_requests",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("number", page + 6)
                                put("title", "Change $page")
                            }
                        )
                    )
                )
                put("per_page", 20 + clock)
                put(
                    "pagination_progress",
                    buildJsonObject {
                        put("operation_id", "operation-$clock")
                        put("query_id", "query-$clock")
                        put("continuation_expiry", clock)
                        put("continuation_expiry_scope", "scope-$clock")
                    }
                )
            }
        )
        val receipts = linkedMapOf<String, JsonObject>()
        var progress: JsonObject? = null
        for (page in 1..4) {
            receipts["pr-$page"] = listing(page, page)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals("A distinct native PR listing must advance", JsonPrimitive(true), progress["advanced"])
            assertEquals(JsonPrimitive(0), progress["unchanged_rounds"])
        }
        for (clock in 5..7) {
            receipts["pr-$clock"] = listing(4, clock)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals(JsonPrimitive(false), progress["advanced"])
        }
        assertEquals(JsonPrimitive("OPTIONAL_WORK_NO_PROGRESS"), progress?.get("stop_reason"))
        assertEquals(JsonPrimitive(false), progress?.get("completion_verified"))
    }

    @Test fun nativeIssueCommentChangesAdvanceButLiveFlagsAndInventoryRefreshesDoNot() {
        fun issue(comments: Int, clock: Int) = observedReceipt(
            "issue-$clock",
            "github_issue__profile",
            buildJsonObject {
                put("action", "context")
                put("issue_number", 7)
                put("verify_live", clock % 2 == 0)
                put("response_detail", if (clock % 2 == 0) "detailed" else "concise")
            },
            buildJsonObject {
                put(
                    "issue",
                    buildJsonObject {
                        put("number", 7)
                        put("title", "Bug")
                        put("comments", comments)
                    }
                )
                put("comments_continuation", buildJsonObject { put("verify_live", clock % 2 == 0) })
                put("history_continuation", buildJsonObject { put("verify_live", clock % 2 == 0) })
                put(
                    "retained_issue_inventory",
                    buildJsonObject {
                        put("last_complete_scan_received_at_ms", clock)
                        put("added_issue_numbers", JsonArray(listOf(JsonPrimitive(7))))
                        put("changed_issue_numbers", JsonArray(listOf(JsonPrimitive(7))))
                    }
                )
            }
        )
        val receipts = linkedMapOf<String, JsonObject>()
        var progress: JsonObject? = null
        for (comments in 1..4) {
            receipts["issue-$comments"] = issue(comments, comments)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals("A changed issue comment count must advance", JsonPrimitive(true), progress["advanced"])
            assertEquals(JsonPrimitive(0), progress["unchanged_rounds"])
        }
        for (clock in 5..7) {
            receipts["issue-$clock"] = issue(4, clock)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals(JsonPrimitive(false), progress["advanced"])
        }
        assertEquals(JsonPrimitive("OPTIONAL_WORK_NO_PROGRESS"), progress?.get("stop_reason"))
        assertEquals(JsonPrimitive(true), progress?.get("required_verification_allowed"))
    }

    @Test fun nativeBranchHeadAndProtectionChangesAdvanceButObservationClocksDoNot() {
        fun branch(head: String, protected: Boolean, clock: Int) = observedReceipt(
            "branch-$clock",
            if (clock % 2 == 0) "github_context_inspect__profile" else "github_context__profile",
            buildJsonObject {
                put("action", "branch")
                put("branch", "topic")
                put("verify_live", clock % 2 == 0)
            },
            buildJsonObject {
                put("branch", "topic")
                put("observed_head_sha", head.repeat(40))
                put("protection", protected)
                put("observed_at", clock)
            }
        )
        val receipts = linkedMapOf<String, JsonObject>()
        var progress: JsonObject? = null
        for ((index, state) in listOf("a" to true, "a" to false, "b" to false, "b" to true).withIndex()) {
            receipts["branch-$index"] = branch(state.first, state.second, index)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals("A changed branch head or protection state must advance", JsonPrimitive(true), progress["advanced"])
            assertEquals(JsonPrimitive(0), progress["unchanged_rounds"])
        }
        for (clock in 4..6) {
            receipts["branch-$clock"] = branch("b", true, clock)
            progress = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, receipts, null))
            assertEquals(JsonPrimitive(false), progress["advanced"])
        }
        assertEquals(JsonPrimitive("OPTIONAL_WORK_NO_PROGRESS"), progress?.get("stop_reason"))
        assertEquals(JsonPrimitive(false), progress?.get("completion_verified"))
    }

    @Test fun partialAndDuplicateAssessmentsCannotHideTheNextAcceptedRequirement() {
        val first = report("source").getValue("requirements").let { (it as JsonArray).first() }
        for (rows in listOf(listOf(first), listOf(first, first))) {
            val partial = JsonObject(report("none") + ("requirements" to JsonArray(rows)))
            val progress = requireNotNull(GitHubVerificationExecution.advance(contract(), null, emptyMap(), partial))
            val next = progress.getValue("next_requirement").jsonObject
            assertEquals(JsonPrimitive(if (rows.size == 1) "check" else "source"), next["id"])
            assertEquals(JsonPrimitive("NOT_TESTED"), next["status"])
            assertEquals(JsonPrimitive(false), progress["completion_verified"])
        }
    }

    @Test fun progressRetainsAConcreteStepAndHonorsReconciliationBeforeAcquisition() {
        val row = buildJsonObject {
            put("id", "source")
            put("requirement", "Read the accepted source")
            put("criterion_contract", buildJsonObject { put("evidence_producer", "SOURCE_OBSERVATION") })
            put("acceptance_state", "NOT_TESTED")
        }
        val current = JsonObject(report("none") + ("requirements" to JsonArray(listOf(row))))
        val progress = requireNotNull(GitHubVerificationExecution.advance(contract(), null, emptyMap(), current))
        assertTrue(GitHubVerificationExecution.progressText(progress).contains("inspect the source range"))
        val decision = buildJsonObject {
            put("mode", "ACTIVE")
            put("action", "RECONCILE")
        }
        val waiting = JsonObject(current + ("next_action_decision" to decision))
        val blocked = requireNotNull(GitHubVerificationExecution.advance(contract(), progress, emptyMap(), waiting))
        val text = GitHubVerificationExecution.progressText(blocked)
        assertTrue(text.contains("Reconcile"))
        assertFalse(text.contains("inspect the source range"))
        assertEquals(JsonPrimitive(false), blocked["completion_verified"])
    }

    @Test fun aBlockedFirstCriterionDoesNotObscureIndependentWorkOrCompleteItsDependents() {
        val blocked = JsonObject(criterion("first", "Read source") + ("acceptance_state" to JsonPrimitive("BLOCKED")))
        val dependent = criterion("second", "Verify change", "first")
        val other = criterion("third", "Read an independent issue")
        val report = buildJsonObject { put("requirements", JsonArray(listOf(blocked, dependent, other))) }
        val next = requireNotNull(GitHubVerificationExecution.nextRequirement(report, null))
        assertEquals(JsonPrimitive("third"), next["id"])
        assertEquals(JsonPrimitive(false), next["execution_authority"])
        val partial = buildJsonObject {
            put("requirements", JsonArray(listOf(blocked, JsonObject(dependent - "depends_on"), other)))
        }
        assertEquals(JsonPrimitive("third"), GitHubVerificationExecution.nextRequirement(partial, report)?.get("id"))
        val awaitingApproval = JsonObject(blocked + ("acceptance_state" to JsonPrimitive("NOT_TESTED")) + ("waiting_for_approval" to JsonPrimitive(true)))
        val gated = buildJsonObject { put("requirements", JsonArray(listOf(awaitingApproval, dependent, other))) }
        assertEquals(JsonPrimitive("third"), GitHubVerificationExecution.nextRequirement(gated, null)?.get("id"))
        val waiting = buildJsonObject { put("requirements", JsonArray(listOf(blocked, dependent))) }
        assertEquals(JsonPrimitive("first"), GitHubVerificationExecution.nextRequirement(waiting, null)?.get("id"))
    }

    @Test fun activeCriterionIdTakesPriorityOverAnotherRowsText() {
        val decoy = criterion("earlier", "report")
        val selected = criterion("report", "Check the retained observations")
        val report = buildJsonObject {
            put("requirements", JsonArray(listOf(decoy, selected)))
            put(
                "next_action_decision",
                buildJsonObject {
                    put("mode", "ACTIVE")
                    put("criterion_digest", GitHubEvidenceBook.digest("report"))
                }
            )
        }
        assertEquals(JsonPrimitive("report"), GitHubVerificationExecution.nextRequirement(report, null)?.get("id"))
    }

    @Test fun nextRequirementFollowsTheNativeActiveDecisionDigest() {
        val report = JsonObject(
            report("none") + (
                "next_action_decision" to buildJsonObject {
                    put("mode", "ACTIVE")
                    put("criterion_digest", GitHubEvidenceBook.digest("Verify the changed behavior"))
                }
                )
        )
        assertEquals(JsonPrimitive("check"), GitHubVerificationExecution.nextRequirement(report, GitHubVerificationExecution.plan(contract(), report))?.get("id"))
        val shadow = JsonObject(
            report + (
                "next_action_decision" to buildJsonObject {
                    put("mode", "SHADOW")
                    put("criterion_digest", GitHubEvidenceBook.digest("Verify the changed behavior"))
                }
                )
        )
        assertEquals(JsonPrimitive("source"), GitHubVerificationExecution.nextRequirement(shadow, GitHubVerificationExecution.plan(contract(), shadow))?.get("id"))
    }

    @Test fun reservationProtectsVerificationAndDeliveryWithoutChangingUnlimitedOrLegacyContracts() {
        val contract = contract()
        assertEquals(700, GitHubVerificationExecution.accountingCeiling(1000, contract, "primary", 300))
        assertEquals(0, GitHubVerificationExecution.accountingCeiling(100, contract, "primary", 300))
        for (role in listOf("github-claim-extraction", "github-final-explanation", "github-review", "github-review-repair", "github-review-output-retry", "github-evidence-repair")) {
            assertEquals(1000, GitHubVerificationExecution.accountingCeiling(1000, contract, role, 300))
        }
        assertEquals(Int.MAX_VALUE, GitHubVerificationExecution.accountingCeiling(Int.MAX_VALUE, contract, "primary", 300))
        assertEquals(1000, GitHubVerificationExecution.accountingCeiling(1000, JsonObject(contract - GitHubVerificationExecution.POLICY), "primary", 300))
        assertEquals(1000, GitHubVerificationExecution.finalizationReserve(100, 400, 200, 300))
        assertEquals(Int.MAX_VALUE, GitHubVerificationExecution.finalizationReserve(Int.MAX_VALUE, Int.MAX_VALUE, 0, -1))
    }

    private fun contract(effort: IntelligenceEffort = IntelligenceEffort.PRO, hardCalls: Int = Int.MAX_VALUE): JsonObject = buildJsonObject {
        put("binding", "task")
        put("request_digest", "digest")
        put("acceptance_contract", buildJsonObject { put("criteria", criteria) })
        put(GitHubVerificationExecution.POLICY, requireNotNull(GitHubVerificationExecution.accepted(effort, hardCalls, criteria)))
    }

    private fun criterion(id: String, text: String, dependency: String? = null, producer: String = "SOURCE_OBSERVATIONS"): JsonObject = buildJsonObject {
        put("id", id)
        put("text", text)
        put("required", true)
        put("evidence_producer", producer)
        put("proof_route", "EXACT_ACCEPTED_SOURCE")
        put("depends_on", JsonArray(listOfNotNull(dependency?.let(::JsonPrimitive))))
    }

    private fun report(passed: String): JsonObject = buildJsonObject {
        put("binding", "task")
        put("request_digest", "digest")
        put("completion_verified", false)
        put("requirements", JsonArray(criteria.map { value -> JsonObject(value.jsonObject + ("acceptance_state" to JsonPrimitive(if (value.jsonObject["id"] == JsonPrimitive(passed)) "PASS" else "NOT_TESTED"))) }))
    }

    private fun observedReceipt(call: String, tool: String, arguments: JsonObject, data: JsonObject): JsonObject = JsonObject(
        receipt(call, "unused") + buildJsonObject {
            put("tool", tool)
            put("arguments", arguments)
            put("remote_mutation", false)
            put(
                "execution",
                buildJsonObject {
                    put("schema", "github.dispatch.v1")
                    put("phase", "OBSERVED")
                    put(
                        "resource_context",
                        buildJsonObject {
                            put("owner", "owner")
                            put("repo", "repo")
                            for (selector in listOf("pull_number", "issue_number")) arguments[selector]?.let { put(selector, it) }
                        }
                    )
                }
            )
            put(
                "result",
                buildJsonObject {
                    put("schema", "github.operation.v1")
                    put("data", data)
                }
            )
        }
    )

    private fun receipt(call: String, content: String, observed: Int = 0): JsonObject = buildJsonObject {
        put("binding", "task")
        put("repository", "owner/repo")
        put("source_head_sha", "a".repeat(40))
        put("call_id", call)
        put("tool", "github_read")
        put("trusted", true)
        put("verification_eligible", true)
        put("success", true)
        put("observed_at_ms", observed)
        put(
            "result",
            buildJsonObject {
                put("path", "source.kt")
                put("content", content)
                put("cached", observed > 0)
                put("next_cursor", "cursor-$observed")
            }
        )
    }
}
