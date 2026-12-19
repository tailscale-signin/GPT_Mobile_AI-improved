package dev.chungjungsoo.gptmobile.data.retrieval

import dev.chungjungsoo.gptmobile.data.model.RetrievalIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileMode
import dev.chungjungsoo.gptmobile.data.model.RetrievalProfileSelection
import java.time.Instant
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetrievalTrialReceiptTest {
    private fun trial(id: String = "invocation", policy: JsonObject = buildJsonObject { put("pages", 100) }): RetrievalTrialReceipt {
        var nanos = 0L
        return RetrievalTrialReceipt(
            "fixture",
            buildJsonObject { put("query", "exact task") },
            policy,
            now = { Instant.parse("2026-12-13T12:00:00Z") },
            nanoTime = { nanos.also { nanos += 7_000_000 } },
            trialId = id
        )
    }
    private fun measured(id: String, local: Boolean = false) = RetrievalAttemptReservation(
        id, local, 100, 50, if (local) 0 else 500,
        status = RetrievalAttemptStatus.MEASURED, measuredInputTokens = 30, measuredOutputTokens = 10, measuredCostMicros = if (local) 0 else 17, usageSource = RetrievalUsageSource.PROVIDER_REPORTED
    )
    private fun result(model: String = "observed-model") = RetrievalModelOutput("{}", "profile", "configured-helper", runtimeIdentity = "observed-runtime", observedModelIdentity = model)

    @Test fun onlyScopeOwnedMeasuredAttemptsContributeUsageAndPrice() {
        val first = trial("first")
        val second = trial("second")
        first.model("cloud_multiagent", result(), listOf(measured("one")))
        second.model("gateway_multiagent", result(), listOf(measured("two", local = true)))
        val a = first.finish("REVIEWED_WITH_CITATION_CHECKS")
        val b = second.finish("DISABLED")
        assertEquals(JsonPrimitive(17), a["cloudCostMicros"])
        assertEquals(JsonPrimitive(0), b["cloudCostMicros"])
        assertEquals(JsonPrimitive(30), a["inputTokens"])
        assertEquals(JsonPrimitive(1), a["workerCalls"])
        assertEquals(JsonArray(listOf(JsonPrimitive("one"))), a["physicalAttemptIds"])
        assertEquals(JsonPrimitive("passed"), a["verification"])
        assertEquals(JsonPrimitive("disabled"), b["verification"])
        assertEquals(JsonPrimitive(7), a["wallMillis"])
    }

    @Test fun unknownRetryUsageStaysUnknownAndReservationsRemainSeparate() {
        val observed = trial()
        val unknown = measured("retry").copy(status = RetrievalAttemptStatus.UNKNOWN, measuredInputTokens = null, measuredOutputTokens = null, measuredCostMicros = null)
        observed.model("cloud_multiagent", result(), listOf(measured("first"), unknown))
        val receipt = observed.finish("PARTIAL_REVIEW")
        assertEquals(JsonPrimitive(2), receipt["workerCalls"])
        assertEquals(JsonNull, receipt["inputTokens"])
        assertEquals(JsonNull, receipt["outputTokens"])
        assertEquals(JsonNull, receipt["cloudCostMicros"])
        assertEquals(JsonPrimitive(500), receipt["cloudReservedMicros"])
        assertEquals(JsonPrimitive("unavailable"), receipt["verification"])
    }

    @Test fun noCompletedHelperDoesNotClaimGatewayInferenceAndFallbackIsVisible() {
        val observed = trial()
        observed.model("gateway_multiagent", null, emptyList())
        assertEquals(JsonPrimitive("baseline"), observed.finish("unavailable")["route"])
        observed.model("cloud_multiagent", result(), listOf(measured("cloud")))
        val receipt = observed.finish("unavailable")
        assertEquals(JsonPrimitive("cloud_multiagent"), receipt["route"])
        assertEquals(JsonArray(listOf(JsonPrimitive("cloud_multiagent"), JsonPrimitive("gateway_multiagent"))), receipt["attemptedRoutes"])
        assertEquals(JsonPrimitive(1), receipt["successfulHelperCalls"])
    }

    @Test fun anUnknownPaidAttemptIsStillACloudRouteWithoutClaimingAnObservedModel() {
        val observed = trial()
        observed.model("cloud_multiagent", null, listOf(measured("cloud").copy(status = RetrievalAttemptStatus.UNKNOWN, measuredInputTokens = null, measuredOutputTokens = null, measuredCostMicros = null)), configuredModelIdentity = "configured-cloud-model")
        observed.model("gateway_multiagent", result(), listOf(measured("local", local = true)))
        val receipt = observed.finish("unavailable")
        assertEquals(JsonPrimitive("cloud_multiagent"), receipt["route"])
        assertEquals(JsonArray(listOf(JsonPrimitive("cloud_multiagent"), JsonPrimitive("gateway_multiagent"))), receipt["routesUsed"])
        assertEquals(JsonArray(listOf(JsonPrimitive("configured-cloud-model"), JsonPrimitive("configured-helper"))), receipt["configuredModelIdentities"])
        assertEquals(JsonPrimitive("observed-model"), receipt["modelIdentity"])
        assertEquals(JsonNull, receipt["cloudCostMicros"])
    }

    @Test fun configuredModelNameAloneNeverBecomesAnObservedModelIdentity() {
        val observed = trial()
        observed.model("gateway_multiagent", RetrievalModelOutput("{}", "profile", "configured-only"), listOf(measured("local", local = true)))
        val receipt = observed.finish("disabled")
        assertEquals(JsonNull, receipt["modelIdentity"])
        assertEquals(JsonPrimitive("CONFIGURED_NOT_OBSERVED"), receipt["modelIdentityBasis"])
        assertEquals(JsonArray(listOf(JsonPrimitive("configured-only"))), receipt["configuredModelIdentities"])
    }

    @Test fun deviceCompletionWithNoPhysicalReceiptDoesNotInventAFreeTokenMeasurement() {
        val observed = trial()
        observed.model("device_multiagent", result(), emptyList())
        val receipt = observed.finish("disabled")
        assertEquals(JsonPrimitive("device_multiagent"), receipt["route"])
        assertEquals(JsonNull, receipt["cloudCostMicros"])
        assertEquals(JsonNull, receipt["inputTokens"])
        assertEquals(JsonPrimitive(1), receipt["unobservedPhysicalScopes"])
    }

    @Test fun acquisitionCountsOnlySuccessfulAdmittedEvidenceAndSnapshotIdentityIsOrderIndependent() {
        fun page(url: String, status: String, content: String) = buildJsonObject {
            put("url", url)
            put("status", status)
            put("content", content)
        }
        val observed = trial()
        val allowed = setOf("https://example.org/a", "https://example.org/b")
        observed.pageResults(
            buildJsonObject {
                put(
                    "results",
                    JsonArray(
                        listOf(
                            page("https://example.org/a", "completed", "Article"),
                            page("https://example.org/b", "failed", "Failure"),
                            page("https://other.example/unknown", "completed", "Unexpected"),
                            page("https://example.org/b", "completed", "")
                        )
                    )
                )
            },
            allowed
        )
        val first = observed.finish("unavailable")
        assertEquals(JsonPrimitive(1), first["acquiredPages"])
        assertEquals(JsonPrimitive(1), first["uniqueSources"])
        val repeated = trial("repeat")
        repeated.source("https://example.org/a", JsonPrimitive("Article"), capturedPage = true)
        assertEquals(first["sourceIdentity"], repeated.finish("unavailable")["sourceIdentity"])
        repeated.source("https://example.org/a", JsonPrimitive("Changed"), capturedPage = true)
        assertNotEquals(first["sourceIdentity"], repeated.finish("unavailable")["sourceIdentity"])
    }

    @Test fun taskAndPolicyHashesAreStableButDifferentEffectivePoliciesCannotBePooled() {
        val first = trial(
            policy = buildJsonObject {
                put("pages", 100)
                put("workers", 8)
            }
        ).finish("disabled")
        val reordered = trial(
            policy = buildJsonObject {
                put("workers", 8)
                put("pages", 100)
            }
        ).finish("disabled")
        val changed = trial(
            policy = buildJsonObject {
                put("workers", 2)
                put("pages", 100)
            }
        ).finish("disabled")
        assertEquals(first["policyHash"], reordered["policyHash"])
        assertNotEquals(first["policyHash"], changed["policyHash"])
        assertEquals(first["taskHash"], changed["taskHash"])
    }

    @Test fun routeSelectionsChangeConfigurationButNotTheCommonComparisonPolicy() {
        val limits = RetrievalLimits(6, 25, 6, 3, 2)
        val gateway = RetrievalIntelligenceSettings(defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.GATEWAY))
        val cloud = gateway.copy(enabled = false, defaultProfile = RetrievalProfileSelection(RetrievalProfileMode.SAVED_PROFILE, "explicit-cloud"))
        val authority = buildJsonObject {
            put("grantRevision", "source-authority")
            put("private", false)
        }
        fun observed(settings: RetrievalIntelligenceSettings) = RetrievalTrialReceipt(
            "fixture",
            buildJsonObject { put("task", "same") },
            RetrievalTrialReceipt.comparisonPolicy(settings, limits, authority),
            configuration = Json.encodeToJsonElement(settings) as JsonObject,
            requestedRoutes = JsonArray(listOf(Json.encodeToJsonElement(settings.defaultProfile)))
        ).finish("disabled")
        val a = observed(gateway)
        val b = observed(cloud)
        assertEquals(a["policyHash"], b["policyHash"])
        assertEquals(a["authorityIdentity"], b["authorityIdentity"])
        assertNotEquals(a["configurationHash"], b["configurationHash"])
        assertNotEquals(a["requestedRoutes"], b["requestedRoutes"])
        assertEquals(JsonPrimitive("baseline"), a["route"])
    }

    @Test fun changedAuthorityPrivacyBudgetOrEffectiveLimitCannotShareComparisonPolicy() {
        val settings = RetrievalIntelligenceSettings()
        val limits = RetrievalLimits(6, 25, 6, 3, 2)
        val authority = buildJsonObject {
            put("grantRevision", "one")
            put("private", false)
        }
        fun policy(config: RetrievalIntelligenceSettings = settings, cap: RetrievalLimits = limits, grant: JsonObject? = authority) =
            trial(policy = RetrievalTrialReceipt.comparisonPolicy(config, cap, grant)).finish("disabled")
        val original = policy()
        assertNotEquals(original["policyHash"], policy(config = settings.copy(cloudBudgetMicros = 10))["policyHash"])
        assertNotEquals(original["policyHash"], policy(cap = limits.copy(pages = 3))["policyHash"])
        assertNotEquals(
            original["policyHash"],
            policy(
                grant = buildJsonObject {
                    put("grantRevision", "two")
                    put("private", false)
                }
            )["policyHash"]
        )
        assertNotEquals(
            original["policyHash"],
            policy(
                grant = buildJsonObject {
                    put("grantRevision", "one")
                    put("private", true)
                }
            )["policyHash"]
        )
        assertEquals(JsonNull, policy(grant = null)["authorityIdentity"])
    }

    @Test fun observedCacheReuseDoesNotInventAColdOrMatchedBackendCacheState() {
        val observed = trial()
        assertEquals(JsonPrimitive("UNKNOWN"), observed.finish("disabled")["cachePhase"])
        observed.workerCacheHit()
        observed.acquisitionCacheHits(2)
        val receipt = observed.finish("disabled")
        assertEquals(JsonPrimitive(1), receipt["observedWorkerCacheHits"])
        assertEquals(JsonPrimitive(2), receipt["observedAcquisitionCacheHits"])
        assertEquals(JsonPrimitive("OBSERVED_REUSE"), receipt["cachePhase"])
        assertEquals(JsonPrimitive("APP_REPORTED_REUSE_ONLY_BACKEND_CACHE_STATE_UNKNOWN"), receipt["cacheObservationBasis"])
    }

    @Test fun cancellationAndBudgetStopsAreRetainedWithoutClaimingAnswerQuality() {
        val observed = trial()
        observed.model("cloud_multiagent", null, emptyList(), RetrievalBudgetRejected("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED"))
        observed.stopped(wasCancelled = true)
        val receipt = observed.finish("UNAVAILABLE")
        assertEquals(JsonPrimitive(true), receipt["cancelled"])
        assertEquals(JsonPrimitive("RETRIEVAL_CLOUD_BUDGET_EXHAUSTED"), receipt["budgetStop"])
        assertEquals(JsonPrimitive("unavailable"), receipt["verification"])
        assertTrue(receipt.keys.containsAll(setOf("schemaVersion", "trialId", "scenarioId", "taskHash", "policyHash", "route", "sourceIdentity", "modelIdentity", "runtimeIdentity", "startedAtUtc", "completedAtUtc", "acquiredPages", "uniqueSources", "workerCalls", "inputTokens", "outputTokens", "cloudCostMicros", "wallMillis", "verification", "cancelled", "budgetStop")))
    }
}
