package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SourceDiagnosticsRegressionTest {
    private val request = "Can you test websearch and then crawler deeply and report all errors and offer solutions"

    @Test fun explicitSearchAndCrawlerDiagnosticsRequireAcquisition() {
        val intent = SourceAcquisitionIntent.from(request)
        assertTrue(intent.required)
        assertTrue(intent.search)
        assertTrue(intent.crawl)
        assertTrue(intent.diagnostics)
        assertTrue(intent.selfContainedDiagnostic(request))
    }

    @Test fun operationalSpellingsShareReadinessWithoutRequiringDiagnosticMode() {
        for (text in listOf("Use websearch for this question", "Run web_search now", "Please web-search recent events", "Search for current sources")) {
            assertTrue(text, SourceAcquisitionIntent.from(text).search)
        }
        for (text in listOf("Crawl https://example.org", "Use the crawler on this page", "Call read_url on https://example.org")) {
            assertTrue(text, SourceAcquisitionIntent.from(text).crawl)
        }
        assertFalse(SourceAcquisitionIntent.from("Search for current sources").diagnostics)
    }

    @Test fun explanationsImplementationAndOfflineInstructionsDoNotAuthorizeAcquisition() {
        for (text in listOf("Explain websearch and crawlers", "How to test a crawler", "Implement a crawler", "Write a test for crawler", "Do not search", "Never use the crawler", "Test websearch without using the internet")) {
            assertFalse(text, SourceAcquisitionIntent.from(text).required)
        }
    }

    @Test fun explicitHistoryReferencesPreserveRelevantContext() {
        val request = "Test the same search and crawler settings as above"
        assertTrue(SourceAcquisitionIntent.from(request).diagnostics)
        assertFalse(SourceAcquisitionIntent.from(request).selfContainedDiagnostic(request))
    }

    @Test fun currentDiagnosticInstructionRequiresObservedProbes() {
        val instruction = SourceAcquisitionIntent.from(request).instruction()
        assertTrue(instruction.contains("not an earlier factual question"))
        assertTrue(instruction.contains("catalog lookup is readiness evidence"))
        assertTrue(instruction.contains("actual tool receipts"))
        assertTrue(instruction.contains("seed URL"))
    }

    @Test fun onlyExplicitConnectorNamesEarnLivePreflight() {
        assertTrue(explicitlyRequestedCatalog("Test websearch using Firecrawl", "Firecrawl", "firecrawl", setOf("firecrawl_search")))
        assertTrue(explicitlyRequestedCatalog("Test websearch with firecrawl_search", "Selected crawler", "firecrawl", setOf("firecrawl_search")))
        assertFalse(explicitlyRequestedCatalog(request, "Firecrawl", "firecrawl", setOf("firecrawl_search")))
        assertFalse(explicitlyRequestedCatalog("Explain Firecrawl search", "Firecrawl", "firecrawl", setOf("firecrawl_search")))
        assertFalse(explicitlyRequestedCatalog("Do not use Firecrawl. Test websearch", "Firecrawl", "firecrawl", setOf("firecrawl_search")))
    }

    @Test fun passiveDiscoveryIsNotAnExecutedSearchOrCrawlerTest() {
        val observed = SourceDiagnosticObservation(SourceAcquisitionIntent.from(request))
        observed.observe("directory", "discover_available_tools", false, false, false, null)
        val receipt = observed.receipt(responseDelivered = true)
        assertEquals(JsonPrimitive(true), receipt["response_delivered"])
        assertEquals(JsonPrimitive("NOT_EXECUTED"), receipt["task_outcome"])
        assertEquals(JsonPrimitive("NOT_MEASURED"), receipt["task_verification"])
        assertTrue(observed.summary().contains("Search: not executed"))
    }

    @Test fun blockedAndReusedResultsNeverMasqueradeAsFreshTests() {
        val observed = SourceDiagnosticObservation(SourceAcquisitionIntent.from(request))
        observed.observe("blocked", "web_search", false, true, false, "CAPABILITY_UNAVAILABLE")
        observed.observe("reused", "crawler", true, false, true, null)
        val receipt = observed.receipt(responseDelivered = true)
        assertEquals(JsonPrimitive("NOT_EXECUTED"), receipt["task_outcome"])
        assertEquals(JsonPrimitive(1), receipt.getValue("search").jsonObject["blocked"])
        assertEquals(JsonPrimitive(1), receipt.getValue("crawl").jsonObject["reused"])
    }

    @Test fun partialProbeExecutionRetainsActualFailuresAndDeduplicatesReceipts() {
        val observed = SourceDiagnosticObservation(SourceAcquisitionIntent.from(request))
        repeat(2) { observed.observe("search-1", "web_search", true, true, false, "TOOL_TIMEOUT") }
        val receipt = observed.receipt(responseDelivered = true)
        assertEquals(JsonPrimitive("PARTIAL"), receipt["task_outcome"])
        assertEquals(JsonPrimitive("OBSERVED_ERRORS"), receipt["task_verification"])
        assertEquals(JsonPrimitive(1), receipt.getValue("search").jsonObject["executed"])
    }

    @Test fun successfulProbesDoNotCertifyExhaustiveOrIndependentVerification() {
        val observed = SourceDiagnosticObservation(SourceAcquisitionIntent.from(request))
        observed.observe("search-1", "web_search", true, false, false, null)
        observed.observe("crawl-1", "crawler", true, false, false, null)
        val receipt = observed.receipt(responseDelivered = true)
        assertEquals(JsonPrimitive("PROBES_EXECUTED"), receipt["task_outcome"])
        assertEquals(JsonPrimitive("LIMITED_PROBE_EVIDENCE"), receipt["task_verification"])
        assertEquals(JsonPrimitive(false), receipt["exhaustive_coverage_verified"])
        assertEquals(JsonPrimitive(false), receipt["independent_verification"])
        assertNotNull(SourceDiagnosticObservation.acceptedReceipt(receipt))
    }

    @Test fun aSinglePageReadDoesNotCertifyAnExplicitCrawlerTest() {
        val intent = SourceAcquisitionIntent.from(request)
        val observed = SourceDiagnosticObservation(intent)
        observed.observe("search-1", "web_search", true, false, false, null)
        observed.observe("page-1", "read_url", true, false, false, null)
        val receipt = observed.receipt(responseDelivered = true)
        assertEquals(JsonPrimitive("PARTIAL"), receipt["task_outcome"])
        assertEquals(JsonPrimitive(0), receipt.getValue("crawl").jsonObject["executed"])
        assertEquals(JsonPrimitive(1), receipt.getValue("auxiliary_page_reads").jsonObject["executed"])
        assertEquals(setOf("crawl"), SourceDiagnosticObservation.readinessMissing(intent, listOf("web_search", "read_url")))
        assertEquals(emptySet<String>(), SourceDiagnosticObservation.readinessMissing(SourceAcquisitionIntent.from("Test read_url on https://example.org"), listOf("read_url")))
    }

    @Test fun unrelatedSearchToolsAndUnsupportedReceiptsCannotCertifyWebTests() {
        assertNull(SourceDiagnosticObservation.category("calendar_search"))
        assertNull(SourceDiagnosticObservation.category("github_search"))
        assertNull(SourceDiagnosticObservation.acceptedReceipt(buildJsonObject { put("task_outcome", "PROBES_EXECUTED") }))
    }

    @Test fun readinessIdentifiesOnlyTheMissingRequestedCapability() {
        val intent = SourceAcquisitionIntent.from(request)
        assertEquals(setOf("crawl"), SourceDiagnosticObservation.readinessMissing(intent, listOf("web_search", "calculator")))
        assertEquals(emptySet<String>(), SourceDiagnosticObservation.readinessMissing(intent, listOf("web_search", "crawler")))
        assertTrue(SourceDiagnosticObservation.blockedReport(setOf("search", "crawl")).contains("not executed"))
    }

    @Test fun progressReadsTheVersionedNestedReceiptWithActualMetrics() {
        val envelope = buildJsonObject {
            put(
                "retrieval",
                buildJsonObject {
                    put("stage", "ACQUISITION")
                    put("queries", 2)
                    put("uniqueSources", 7)
                    put("workerCalls", 3)
                    put("observedPeakInference", 1)
                    put("inferencePeakBasis", "CLIENT_INFLIGHT_REQUESTS_NOT_BACKEND_SLOTS")
                }
            )
        }
        val text = SourceRetrievalProgress.text(envelope)
        assertTrue(text.contains("acquiring evidence · 2 queries · 7 sources · 3 worker calls"))
        assertTrue(text.contains("observed peak 1 requests in flight"))
        assertFalse(text.contains(" ·  · "))
    }

    @Test fun absentMalformedAndUnmeasuredProgressNeverInventsNumbers() {
        val text = SourceRetrievalProgress.text(
            buildJsonObject {
                put("queries", -1)
                put("workerCalls", "2")
                put("uniqueSources", Long.MAX_VALUE)
                put("observedPeakInference", 8)
            }
        )
        assertTrue(text.contains("activity reported · unknown queries · unknown sources · unknown worker calls"))
        assertTrue(text.endsWith("inference peak not measured"))
    }

    @Test fun effectivePolicyRetainsDefaultsOverridesAndBoundsWithoutPrivateValues() {
        val policy = policy()
        val text = policy.toString()
        assertEquals(JsonPrimitive("MODERATE"), policy.getValue("search").jsonObject["searchSafeSearch"])
        assertEquals(JsonPrimitive("APPLICATION_DEFAULT"), policy.getValue("search").jsonObject["settings_origin"])
        assertEquals(JsonPrimitive("PROFILE_OVERRIDE"), policy.getValue("crawler").jsonObject["profile_origin"])
        assertEquals(JsonPrimitive(64), policy.getValue("execution").jsonObject["effective_tool_calls"])
        assertEquals(JsonPrimitive(24576), policy.getValue("execution").jsonObject["effective_result_bytes"])
        assertTrue(text.contains("CURRENT_SELECTED_AUTHORIZED_SOURCE_SET"))
        for (secret in listOf("secret-token", "private.example", "private-profile", "raw-query")) assertFalse(secret, text.contains(secret))
    }

    @Test fun unlimitedSentinelIsRepresentedAsAnExplicitScope() {
        val execution = policy(Int.MAX_VALUE).getValue("execution").jsonObject
        assertEquals(JsonNull, execution["effective_tool_calls"])
        assertEquals(JsonPrimitive("UNLIMITED"), execution["tool_call_limit_kind"])
        assertFalse(execution.toString().contains("2147483647"))
    }

    @Test fun effectiveAuthorizationHonorsChatDisableAndTranslationWithoutWideningProfileGates() {
        for ((disabled, translation) in listOf(true to false, false to true, true to true)) {
            val authorization = EffectiveSourcePolicy.transportAuthorization(true, true, disabled, translation)
            assertEquals(JsonPrimitive(false), authorization["allToolsAllowed"])
            assertEquals(JsonPrimitive(false), authorization["remoteToolsAllowed"])
        }
        val allowed = EffectiveSourcePolicy.transportAuthorization(true, true, false, false)
        assertEquals(JsonPrimitive(true), allowed["allToolsAllowed"])
        assertEquals(JsonPrimitive(true), allowed["remoteToolsAllowed"])
        val localOnly = EffectiveSourcePolicy.transportAuthorization(true, false, false, false)
        assertEquals(JsonPrimitive(true), localOnly["allToolsAllowed"])
        assertEquals(JsonPrimitive(false), localOnly["remoteToolsAllowed"])
        val profileDisabled = EffectiveSourcePolicy.transportAuthorization(false, true, false, false)
        assertEquals(JsonPrimitive(false), profileDisabled["allToolsAllowed"])
        assertEquals(JsonPrimitive(false), profileDisabled["remoteToolsAllowed"])
    }

    private fun policy(calls: Int = 64): JsonObject = EffectiveSourcePolicy.capture(
        "test-run", "OPENAI",
        buildJsonObject {
            put("searchSafeSearch", "MODERATE")
            put("searchResults", 5)
            put("token", "secret-token")
            put("endpoint", "https://private.example")
            put("query", "raw-query")
            put(
                "retrievalIntelligence",
                buildJsonObject {
                    put("enabled", false)
                    put(
                        "defaultProfile",
                        buildJsonObject {
                            put("mode", "SAVED_PROFILE")
                            put("profileUid", "private-profile")
                        }
                    )
                }
            )
        },
        buildJsonObject { put("crawlerMaxPages", 10) },
        buildJsonObject {
            put("allowCloudProcessing", false)
            put("defaultProfileUid", "private-profile")
            put("cloudBudgetMicros", "secret-token")
            put("strategy", "https://private.example")
        },
        buildJsonObject {
            put("crawlersEnabled", false)
            put("crawlerToolIds", "private-profile")
        },
        buildJsonObject {
            put("allToolsAllowed", false)
            put("token", "secret-token")
        },
        false, true, listOf("web_search", "crawler"), calls, 24576
    )
}
