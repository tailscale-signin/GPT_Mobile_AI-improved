package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubFailureSummaryTest {
    @Test fun responseFailuresAndUnansweredRequestsHaveDistinctTransportEvidence() {
        val receipt = Json.parseToJsonElement(
            """
            {
              "trusted":true,"success":false,"dispatched":true,"error_code":"GITHUB_TRANSIENT_NETWORK",
              "execution":{
                "http_status":200,"unobserved_read_requests":1,
                "failed_requests":[{"http_status":503,"endpoint_class":"COMMITS"}],
                "unanswered_requests":[{"state":"NO_RESPONSE_OBSERVED","endpoint_class":"ACTIONS","path":"private-token-value"}]
              }
            }
            """.trimIndent()
        ).jsonObject
        val report = GitHubFailureSummary.render(mapOf("transport" to receipt))
        assertTrue(report.contains("HTTP 503 (COMMITS)"))
        assertTrue(report.contains("No HTTP response (ACTIONS)"))
        assertTrue(report.contains("Check DNS and connectivity"))
        assertFalse(report.contains("HTTP 200"))
        assertFalse(report.contains("private-token-value"))
    }

    @Test fun untrustedTransportDetailsAndMalformedEndpointLabelsAreNotReported() {
        val untrusted = Json.parseToJsonElement(
            """{"success":false,"dispatched":false,"error_code":"AUTH_REQUIRED","execution":{"http_status":401}}"""
        ).jsonObject
        val invalidLabel = Json.parseToJsonElement(
            """{"trusted":true,"success":false,"error_code":"AUTH_REQUIRED","execution":{"failed_requests":[{"http_status":401,"endpoint_class":"private-token-value"}]}}"""
        ).jsonObject
        val preflight = GitHubFailureSummary.render(mapOf("preflight" to untrusted))
        assertTrue(preflight.contains("Not dispatched"))
        assertFalse(preflight.contains("HTTP 401"))
        val report = GitHubFailureSummary.render(mapOf("trusted" to invalidLabel))
        assertTrue(report.contains("HTTP 401"))
        assertFalse(report.contains("private-token-value"))
    }

    @Test fun release404PointsToTheReleaseRecord() {
        val receipt = Json.parseToJsonElement("""{"trusted":true,"success":false,"tool":"github_release__api","error_code":"GITHUB_NOT_FOUND_OR_INACCESSIBLE"}""").jsonObject
        val report = GitHubFailureSummary.render(mapOf("release" to receipt))
        assertTrue(report.contains("release ID"))
        assertFalse(report.contains("job logs"))
    }

    @Test fun policyFailureReportNamesRecordedFieldsAndPreservesTheHistoricalRejection() {
        val receipt = Json.parseToJsonElement("""{"trusted":true,"success":false,"dispatched":false,"call_id":"comments","error_code":"DISPATCH_POLICY_CHANGED","execution":{"changed_policy_fields":["tools","private-token-value"]}}""").jsonObject
        val report = GitHubFailureSummary.render(mapOf("comments" to receipt))
        assertTrue(report.contains("DISPATCH_POLICY_CHANGED | 1"))
        assertTrue(report.contains("Recorded fields: tools"))
        assertTrue(report.contains("resume the saved task"))
        assertFalse(report.contains("private-token-value"))
    }

    @Test fun reportPreservesObservedFailuresWithoutClaimingARootCauseOrExposingRawPayloads() {
        val receipt = buildJsonObject {
            put("trusted", true)
            put("success", false)
            put("call_id", "one")
            put("error_code", "SAVED_VIEW_UNAVAILABLE")
            put("result", "private source")
        }
        val report = GitHubFailureSummary.render(
            mapOf(
                "one" to receipt,
                "duplicate" to receipt,
                "untrusted" to buildJsonObject {
                    put("success", false)
                    put("error_code", "OTHER")
                }
            )
        )
        assertTrue(report.contains("SAVED_VIEW_UNAVAILABLE | 1"))
        assertTrue(report.contains("do not establish the cause"))
        assertFalse(report.contains("private source"))
        assertFalse(report.contains("OTHER"))
    }

    @Test fun missingCallIdsPreserveIndependentFailuresAndDeduplicateReceiptIds() {
        fun failure(receiptId: String? = null) = buildJsonObject {
            put("trusted", true)
            put("success", false)
            put("call_id", "")
            receiptId?.let { put("receipt_id", it) }
            put("error_code", "INVALID_ARGUMENTS")
        }
        val report = GitHubFailureSummary.render(mapOf("one" to failure(), "two" to failure(), "three" to failure("same"), "four" to failure("same")))
        assertTrue(report.contains("INVALID_ARGUMENTS | 3"))
    }

    @Test fun observedPreflightRejectionIsIncludedWithoutClaimingDispatch() {
        val report = GitHubFailureSummary.render(
            mapOf(
                "blocked" to buildJsonObject {
                    put("success", false)
                    put("dispatched", false)
                    put("error_code", "BUDGET_EXHAUSTED")
                }
            )
        )
        assertTrue(report.contains("BUDGET_EXHAUSTED | 1"))
    }

    @Test fun authenticationAndGraphFailuresGetDistinctActionableRecoveryWithoutInventedExecution() {
        fun report(code: String) = GitHubFailureSummary.render(
            mapOf(
                code to buildJsonObject {
                    put("success", false)
                    put("dispatched", false)
                    put("error_code", code)
                    put("result", "private credential payload")
                }
            )
        )
        val authentication = report("AUTH_REQUIRED")
        assertTrue(authentication.contains("Reconnect the same GitHub account"))
        assertFalse(authentication.contains("private credential"))
        assertFalse(authentication.contains("reconcile an uncertain write"))
        val graph = report("REPOSITORY_GRAPH_UNAVAILABLE")
        assertTrue(graph.contains("authorized ordinary repository reads"))
        assertTrue(graph.contains("graph-only analysis remains unavailable"))
        assertFalse(graph.contains("private credential"))
    }

    @Test fun graphSharingPrecheckReportsOnlyItsOwnBlockedSourceRead() {
        val receipt = Json.parseToJsonElement(
            """{"trusted":true,"success":false,"dispatched":false,"error_code":"GRAPH_SOURCE_SHARING_REQUIRED","result":"private configuration"}"""
        ).jsonObject
        val report = GitHubFailureSummary.render(mapOf("graph" to receipt))
        assertTrue(report.contains("Repository inspection precheck"))
        assertTrue(report.contains("not dispatched"))
        assertTrue(report.contains("no graph source was read by those operations"))
        assertTrue(report.contains("not evidence of a repository or CI defect"))
        assertTrue(report.contains("separately authorized GitHub"))
        assertFalse(report.contains("private configuration"))
    }

    @Test fun checklistRecoveryDoesNotPresentAuthenticationAsAnUnknownWrite() {
        assertTrue(GitHubTestChecklist.recoveryAdvice(setOf("AUTH_REQUIRED")).contains("credential expiry"))
        assertTrue(GitHubTestChecklist.recoveryAdvice(setOf("REPOSITORY_GRAPH_UNAVAILABLE")).contains("Do not switch AI profiles"))
        assertTrue(GitHubTestChecklist.recoveryAdvice(setOf("GITHUB_VALIDATION_FAILED")).contains("required fields"))
        assertTrue(GitHubTestChecklist.recoveryAdvice(setOf("GITHUB_SECONDARY_RATE_LIMITED")).contains("Retry-After"))
    }

    @Test fun recoveryGuidancePreservesRetryAndSelectedResourceBoundaries() {
        assertTrue(GitHubFailurePolicy.recoveryHint("GITHUB_REF_UNAVAILABLE").contains("Do not silently switch"))
        assertTrue(GitHubFailurePolicy.recoveryHint("UNKNOWN_OUTCOME").contains("do not blindly repeat"))
        assertTrue(GitHubFailurePolicy.recoveryHint("GATEWAY_CAPABILITY_UNAVAILABLE").contains("selected gateway and model"))
        assertTrue(GitHubFailurePolicy.recoveryHint("GITHUB_CIRCUIT_OPEN").contains("one bounded health probe"))
    }
}
