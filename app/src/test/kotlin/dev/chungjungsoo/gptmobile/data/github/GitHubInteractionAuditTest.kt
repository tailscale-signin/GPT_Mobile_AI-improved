package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubInteractionAuditTest {
    private fun json(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    @Test fun auditPromptSelectsPrReviewAndExplicitConformanceSelectsCatalog() {
        val audit = "Do a very deep analysis Of this current interaction with GitHub and see what can be improved, especially compared to the repo's latest PR branch. maximum stability and smartness"
        assertTrue(GitHubRequestCompletion.interactionReview(audit))
        assertTrue(GitHubReviewComparison.latestPullRequested(audit))
        assertFalse(GitHubTestChecklist.integration(audit))
        assertTrue(GitHubTestChecklist.integration("Test all GitHub tools and integrations for full conformance."))
    }

    @Test fun correctedReviewRetainsSevenObservationsAndKeepsAnExplicitCiGapInItsOwnScope() {
        val task = "Review this saved GitHub session and give recommendations."
        val requirements = GitHubRequestCompletion.requirements(task)
        val ids = requirements.map(GitHubRequestCompletion::id)
        val (primary, findings, advice) = ids
        val values = (1..7).associate { "observation$it" to JsonPrimitive("observed-$it") }
        val catalog = JsonObject(values.mapKeys { "/${it.key}" })
        val definitions = requirements.zip(ids).joinToString { (text, id) -> """{"id":"$id","text":"$text"}""" }
        val request = GitHubClaimBatches.Request(
            """{"requirements":[$definitions],"catalog":[{"receipt_id":"live","facts":$catalog}]}""",
            ids.toSet()
        )
        val facts = catalog.map { (pointer, value) -> """{"kind":"fact","receipt_id":"live","pointer":"$pointer","value":$value}""" }
        val receipt = json("""{"trusted":true,"success":true,"verification_eligible":true,"observed_at_ms":208000,"epoch":0,"tool":"github_pr","result":${JsonObject(values)}}""")
        fun check(primaryClaims: String, adviceSource: String = facts.first()): JsonObject {
            val first = json(
                """{"claims":[${facts.joinToString()},{"kind":"not_measured","subject":"CI result"}],"requirement_claims":{"$primary":[$primaryClaims],"$findings":[0,1,2,3,4,5,6],"$advice":[0,1]}}"""
            )
            val second = json(
                """{"claims":[{"kind":"recommendation","text":"Inspect the observed changes.","sources":[$adviceSource]}],"requirement_claims":{"$advice":[0]}}"""
            )
            val corrected = GitHubClaimBatches.supplementRecommendation(
                GitHubClaimBatches.validate(first, request),
                GitHubClaimBatches.validate(second, request),
                request
            )
            return GitHubEvidencePolicy.render(corrected, mapOf("live" to receipt), 222000, 0, task).second
        }
        val requiredGap = check("0,7")
        assertEquals(JsonPrimitive(false), requiredGap["completion_verified"])
        val rows = (requiredGap["requirements"] as JsonArray).filterIsInstance<JsonObject>()
        assertEquals(listOf("BLOCKED", "PASSED", "PASSED"), rows.map { (it.getValue("status") as JsonPrimitive).content })
        assertEquals(JsonPrimitive(7), requiredGap["verified_claim_count"])
        val optionalGap = check("0")
        assertEquals(JsonPrimitive(true), optionalGap["completion_verified"])
        assertEquals(1, (optionalGap.getValue("unmeasured_scope") as JsonArray).size)
        val missingSource = check("0", facts.first().replace("live", "unknown"))
        assertEquals(JsonPrimitive(false), missingSource["completion_verified"])
        assertEquals(JsonPrimitive(7), missingSource["verified_claim_count"])
    }

    @Test fun preflightUsesTheSameClockAcrossExpiredGrantsAndPendingChoices() {
        val contract = json("""{"schema":"github.task-contract.v1","binding":"abc","repository":"o/r","source_message_id":1,"accepted_at_ms":1000,"deadline_at_ms":61000,"deadline_source":"EXPLICIT_USER_REQUEST","requested_actions":"analyze the current interaction"}""")
        val grant = json("""{"schema":"github.deadline-grant.v1","binding":"abc","repository":"o/r","source_message_id":1,"grant_message_id":2,"accepted_at_ms":62000,"previous_deadline_at_ms":61000,"deadline_at_ms":122000,"authorization_source":"EXPLICIT_USER_MESSAGE","authorized_duration_ms":60000,"deadline_source":"EXPLICIT_USER_CONTINUATION"}""")
        assertTrue(GitHubExecutionLimits.validDeadlineGrant(grant, contract, 63000))
        assertFalse(GitHubExecutionLimits.validDeadlineGrant(grant, JsonObject(contract + ("binding" to JsonPrimitive("other"))), 63000))
        assertEquals("WINDOW_EXPIRED", GitHubExecutionLimits.withDecisionWaits(contract, null, 63000, true).observation)
        assertEquals("WINDOW_OPEN", GitHubExecutionLimits.withDecisionWaits(contract, grant, 63000, true).observation)
        val waiting = JsonObject(contract + ("decision_waits" to json("""{"choice":{"offered_at_ms":2000}}""")))
        assertEquals("WINDOW_OPEN", GitHubExecutionLimits.withDecisionWaits(waiting, null, 63000, true).observation)
    }

    @Test fun comparisonUsesBuildAndPreviousHeadOnlyWithinTheVerifiedRepository() {
        val installed = "a".repeat(40)
        val previous = "b".repeat(40)
        val head = "c".repeat(40)
        val base = "d".repeat(40)
        fun receipt(sha: String, sourceRepo: String) = json("""{"success":true,"runtime_identity":{"identity_source":"RUNNING_PROCESS_BUILD_CONFIG","app_source_sha":"$installed","app_source_repository":"$sourceRepo"},"result":{"pull_request":{"head":{"sha":"$sha","repo":{"full_name":"o/r"}},"base":{"sha":"$base","repo":{"full_name":"o/r"}}}}}""")
        val old = receipt(previous, "o/r")
        fun plan(sourceRepo: String, acquire: Boolean): GitHubInteractionComparison.Result {
            val current = receipt(head, sourceRepo)
            return GitHubInteractionComparison.plan("Audit this GitHub interaction", listOf(old, current), current, head, base, "o/r", "binding", emptyMap(), acquire, { true }) { name, arguments, _ ->
                dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall("next", name, arguments)
            }
        }
        assertEquals(JsonPrimitive(installed), plan("o/r", true).next?.arguments?.get("base_sha"))
        assertEquals(JsonPrimitive(previous), plan("other/repo", true).next?.arguments?.get("base_sha"))
        val historical = plan("o/r", false)
        assertEquals(listOf(JsonPrimitive(installed), JsonPrimitive(previous)), historical.observations.map { it["base_sha"] })
        assertEquals(null, historical.next)
    }

    @Test fun aChangedDependencyRechecksOnlyThePriorObservedCallerAtTheNewHead() {
        val old = "a".repeat(40)
        val head = "b".repeat(40)
        val base = "c".repeat(40)
        val blob = "d".repeat(40)
        fun metadata(sha: String) = json("""{"success":true,"result":{"pull_request":{"head":{"sha":"$sha","repo":{"full_name":"o/r"}},"base":{"sha":"$base","repo":{"full_name":"o/r"}}}}}""")
        fun source(sha: String) = json("""{"trusted":true,"success":true,"tool":"github_read","arguments":{"ranges":[]},"source_head_sha":"$sha","result":{"commit_sha":"$sha","items":[{"path":"Caller.kt","commit_sha":"$sha","sha":"$blob","expected_blob_sha":"$blob","start_line":19,"end_line":27,"total_lines":90,"content":"actual range","range_complete":true}]}}""")
        fun graph(sha: String) = json("""{"trusted":true,"success":true,"tool":"repository_graph","result":{"graph":{"repository":"o/r","commit_sha":"$sha","relationship_evidence_schema":"github.relationship-evidence.v1"},"nodes":[{"id":"a","path":"Caller.kt"},{"id":"b","path":"Middle.kt"},{"id":"c","path":"Dependency.kt"}],"edges":[{"source":"a","target":"b","relation":"call_candidate","evidence_kind":"LEXICAL","source_sha":"$sha"},{"source":"b","target":"c","relation":"import_candidate","evidence_kind":"LEXICAL","source_sha":"$sha"},{"source":"b","target":"a","relation":"call_candidate","evidence_kind":"LEXICAL","source_sha":"$sha"}]}}""")
        val delta = json("""{"trusted":true,"success":true,"tool":"github_context","receipt_id":"delta","arguments":{"action":"changes","base_sha":"$old","commit_sha":"$head"},"result":{"base_sha":"$old","head_sha":"$head","files":[{"filename":"Dependency.kt","status":"modified"}]}}""")
        val current = metadata(head)
        fun plan(edges: JsonObject, alreadyRead: Boolean = false, allowGraph: Boolean = true): GitHubInteractionComparison.Result {
            val rows = mutableMapOf("delta" to delta, "earlier" to source(old), "graph" to edges)
            if (alreadyRead) rows["fresh"] = source(head)
            return GitHubInteractionComparison.plan("Audit this GitHub interaction", listOf(metadata(old), current), current, head, base, "o/r", "binding", rows, true, { allowGraph || it !== edges }) { name, args, _ ->
                dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall("next", name, args)
            }
        }
        val comparison = plan(graph(old))
        assertEquals("github_read", comparison.next?.name)
        val args = requireNotNull(comparison.next).arguments
        assertEquals(JsonPrimitive(head), args["commit_sha"])
        assertEquals(Json.parseToJsonElement("""[{"path":"Caller.kt","start_line":19,"max_lines":9}]"""), args["ranges"])
        assertEquals(JsonPrimitive(false), comparison.observations.last()["dependency_completeness_verified"])
        assertEquals(null, plan(graph(head)).next)
        assertEquals(null, plan(graph(old), alreadyRead = true).next)
        assertEquals(null, plan(graph(old), allowGraph = false).next)
    }

    @Test fun expiredProgressAndRenewalActionAreStableUntilTheGrantChanges() {
        val contract = json("""{"binding":"binding","request_digest":"request","source_message_id":1,"deadline_at_ms":61000}""")
        val id = GitHubExecutionLimits.expiredCheckpointKey(contract, null)
        assertEquals(id, GitHubExecutionLimits.expiredCheckpointKey(JsonObject(contract.toMap()), null))
        assertFalse(id == GitHubExecutionLimits.expiredCheckpointKey(contract, json("""{"grant_message_id":8,"deadline_at_ms":121000}""")))
        assertTrue(GitHubExecutionLimits.isExpiredFailure(GitHubExecutionLimits.expiredTaskFailure().message))
    }

    @Test fun compactIncidentJoinsOnlyItsRunAndOmitsFreeformContent() {
        val rows = listOf(
            json("""{"source_run_id":"r","trusted":true,"success":true,"receipt_id":"first"}"""),
            json("""{"source_run_id":"r","success":false,"tool":"github_pr","call_id":"call","receipt_id":"last","arguments":{"action":"context","body":"private input"},"error_code":"APP_ERROR","execution":{"pr_read_stage":"FILES","http_status":200,"observed_pr_head_sha":"${"a".repeat(40)}"}}"""),
            json("""{"source_run_id":"other","success":false,"error_code":"WRONG_RUN"}""")
        )
        val summary = GitHubRunIncident.project("r", 100, rows, json("""{"task_outcome":"PARTIAL","stop_reason":{"code":"RECORDED_OPERATION_BLOCKERS","blocking_capabilities":[{"receipt_ids":["last"]}]}}"""))
        assertEquals(JsonPrimitive("FILES"), summary["pr_read_stage"])
        assertEquals(JsonPrimitive(200), summary["http_status"])
        assertNotNull(summary["last_successful_receipt_sha256"])
        assertFalse("private input" in summary.toString())
        assertFalse("WRONG_RUN" in summary.toString())
    }
}
