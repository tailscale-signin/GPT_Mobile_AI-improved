package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.CrawlerIntelligenceSettings
import dev.chungjungsoo.gptmobile.data.model.CrawlerProcessingStrategy
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCrawlerCapabilities
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayCrawlerTransport
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerIntelligenceTest {
    private val scope = CrawlScope("primary", 42, "42:9:100", "policy-v1", true)
    private val worker = PlatformV2(uid = "gateway", name = "Gateway", compatibleType = ClientType.LLAMA, apiUrl = "http://192.168.1.2:8090/v1", model = "local-test")
    private val selection = CrawlerProfileSelection(worker, worker, null)
    private val settings = CrawlerIntelligenceSettings(strategy = CrawlerProcessingStrategy.DEEP)
    private fun page(url: String = "https://example.org/source") = CrawlPage(url, content = "Crawler research retains exact supporting source passages. ".repeat(70), engine = "native")

    private class FakeGateway : GatewayCrawlerTransport {
        var posts = 0
        var observations = 0
        var capability = true
        var loseResponse = false
        var withholdObservation = false
        var rejectBudget = false
        var corrupt = false
        var spent = 0L
        var saved: JsonObject? = null
        var lastRequest: JsonObject? = null
        val observedOperations = mutableListOf<String>()
        override suspend fun capabilities(config: ProviderRequestConfig) = if (capability) GatewayCrawlerCapabilities(1, "crawler-intelligence-v1", 8, 2, true, listOf("fast", "adaptive", "deep")) else null
        override suspend fun observe(config: ProviderRequestConfig, operationId: String): JsonObject? {
            observations++
            observedOperations += operationId
            return if (withholdObservation) null else saved
        }
        override suspend fun cancel(config: ProviderRequestConfig, operationId: String): JsonObject? = null
        override suspend fun infer(config: ProviderRequestConfig, request: JsonObject): JsonObject {
            posts++
            lastRequest = request
            if (rejectBudget) {
                return buildJsonObject {
                    put(
                        "error",
                        buildJsonObject {
                            put("code", "CRAWLER_BUDGET_EXHAUSTED")
                            put("dispatchState", "not_dispatched")
                        }
                    )
                }
            }
            val source = request.getValue("source").jsonObject
            val text = source.getValue("text").jsonPrimitive.content
            val passage = text.take(48)
            val response = buildJsonObject {
                put("schemaVersion", 1)
                for (key in listOf("operationId", "profileUid", "model")) put(key, request.getValue(key))
                put("sourceId", source.getValue("sourceId"))
                put("contentHash", source.getValue("contentHash"))
                put("spentCloudMicrousd", spent)
                put("reservedCloudMicrousd", 0)
                put("accountingRevision", posts.toLong())
                put("inputTokens", 900)
                put("outputTokens", 120)
                put("relevant", true)
                put(
                    "claims",
                    JsonArray(
                        listOf(
                            buildJsonObject {
                                put("claim", passage.trim())
                                put("passage", if (corrupt) "Invented evidence" else passage)
                                put("startOffset", 0)
                                put("endOffset", passage.codePointCount(0, passage.length))
                                put("offsetUnit", "UNICODE_CODE_POINT_V1")
                                put("kind", "observed")
                            }
                        )
                    )
                )
            }
            saved = response
            if (loseResponse) error("Connection lost after acceptance")
            return response
        }
    }

    @Test fun configuredCloudProfileNeverBecomesAnImplicitFallback() {
        val cloud = worker.copy(uid = "cloud", compatibleType = ClientType.OPENAI, apiUrl = "https://api.openai.com/v1")
        val selected = CrawlerProfileResolver.resolve(settings, listOf(cloud))
        assertNull(selected.worker)
        assertTrue(selected.reason!!.contains("Gateway"))
        assertFalse(CrawlerProfileResolver.eligible(cloud, settings))
        assertTrue(CrawlerProfileResolver.eligible(cloud, settings.copy(allowCloudProcessing = true)))
    }

    @Test fun multipleGatewaysRequireSelectionAndPinnedMissingProfileDoesNotSwitch() {
        val second = worker.copy(uid = "second", model = "other")
        assertNull(CrawlerProfileResolver.resolve(settings, listOf(worker, second)).worker)
        assertEquals(worker, CrawlerProfileResolver.resolve(settings, listOf(worker, second), worker).worker)
        assertNull(CrawlerProfileResolver.resolve(settings.copy(defaultProfileUid = "deleted"), listOf(worker)).worker)
    }

    @Test fun passageVerificationRejectsInventedTextAndWrongSource() {
        val source = page()
        val result = CrawlerEvidenceVerifier.deterministic(source, "research source", true)
        assertTrue(result.findings.all { CrawlerEvidenceVerifier.validate(source, it) })
        assertFalse(CrawlerEvidenceVerifier.validate(source, result.findings.first().copy(passage = "Invented claim")))
        assertFalse(CrawlerEvidenceVerifier.validate(source, result.findings.first().copy(sourceUrl = "https://other.example/")))
    }

    @Test fun relevantPassagesRemainLinkedToLateDocumentOffsets() {
        val source = page().copy(content = "Unrelated introductory content. ".repeat(200) + "The Snapdragon device uses eight inference cores.")
        val result = CrawlerEvidenceVerifier.deterministic(source, "Snapdragon inference cores", true)
        assertTrue(result.findings.first().passage.contains("Snapdragon"))
        assertTrue(result.findings.first().startOffset > 5000)
        assertTrue(CrawlerEvidenceVerifier.validate(source, result.findings.first()))
    }

    @Test fun fastModeCanCompleteWithoutAnyInference() = runBlocking {
        val directory = Files.createTempDirectory("crawler-fast").toFile()
        try {
            val fake = FakeGateway()
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings.copy(strategy = CrawlerProcessingStrategy.FAST), selection, fake, { true })
            assertEquals("DETERMINISTIC_PASSAGES", controller.process(page(), "research").analysis!!.method)
            assertEquals(0, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun missingGatewayNeverDispatchesCloudOrAnotherModel() = runBlocking {
        val directory = Files.createTempDirectory("crawler-offline").toFile()
        try {
            val fake = FakeGateway().apply { capability = false }
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true })
            assertTrue(controller.process(page(), "research").analysis!!.notice.contains("No AI request"))
            assertEquals(0, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun committedSemanticEvidenceReusesAcrossUrlsWithinSameAuthority() = runBlocking {
        val directory = Files.createTempDirectory("crawler-semantic-cache").toFile()
        try {
            val fake = FakeGateway()
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true })
            val first = controller.process(page(), "research")
            val second = controller.process(page("https://example.net/mirror"), "research")
            assertEquals(1, fake.posts)
            assertTrue(second.analysis!!.cacheHit)
            assertNotEquals(first.sourceId, second.sourceId)
            assertTrue(second.analysis!!.findings.all { CrawlerEvidenceVerifier.validate(second, it) })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun unknownInferenceIsObservedAfterRestartWithoutAnotherSubmission() = runBlocking {
        val directory = Files.createTempDirectory("crawler-reconcile").toFile()
        try {
            val fake = FakeGateway().apply { loseResponse = true }
            val first = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true }).process(page(), "research")
            assertEquals("INFERENCE_PENDING", first.analysis!!.method)
            val resumed = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true }).process(page(), "research")
            assertEquals("GATEWAY_SEMANTIC_EXTRACTION", resumed.analysis!!.method)
            assertEquals(1, fake.posts)
            assertEquals(1, fake.observations)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun budgetRejectionStopsPaidWorkAndRetainsSourcePassages() = runBlocking {
        val directory = Files.createTempDirectory("crawler-budget-stop").toFile()
        try {
            val fake = FakeGateway().apply { rejectBudget = true }
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true })
            val result = controller.process(page(), "research").analysis!!
            assertEquals("AI_NOT_DISPATCHED", result.method)
            assertTrue(result.findings.isNotEmpty())
            assertTrue(result.notice.contains("BUDGET"))
            controller.process(page(), "research")
            assertEquals(1, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun corruptSemanticEvidenceDoesNotBecomeVerifiedOrTriggerReplay() = runBlocking {
        val directory = Files.createTempDirectory("crawler-corrupt").toFile()
        try {
            val fake = FakeGateway().apply { corrupt = true }
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true })
            assertEquals("INFERENCE_PENDING", controller.process(page(), "research").analysis!!.method)
            assertEquals("INFERENCE_PENDING", controller.process(page(), "research").analysis!!.method)
            assertEquals(1, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun revokedAuthorityCannotReuseCachedModelEvidence() = runBlocking {
        val directory = Files.createTempDirectory("crawler-authority").toFile()
        try {
            val fake = FakeGateway()
            var authorized = true
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { authorized })
            controller.process(page(), "research")
            authorized = false
            assertTrue(runCatching { controller.process(page(), "research") }.isFailure)
            assertEquals(1, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun sourceCoverageNeedsDistinctHostsAndRetainedPassages() {
        val base = CrawlerEvidenceVerifier.deterministic(page(), "research source", true).findings.first()
        assertFalse(CrawlerEvidenceVerifier.enoughEvidence("research source", List(5) { base }, CrawlerProcessingStrategy.ADAPTIVE))
        val distinct = (1..3).map { base.copy(sourceUrl = "https://source$it.example/page") }
        assertTrue(CrawlerEvidenceVerifier.enoughEvidence("research source", distinct, CrawlerProcessingStrategy.ADAPTIVE))
        assertFalse(CrawlerEvidenceVerifier.enoughEvidence("research source", distinct.map { it.copy(verification = "UNVERIFIED") }, CrawlerProcessingStrategy.ADAPTIVE))
    }

    @Test fun deepProcessingCanFindSemanticEvidenceWithoutLexicalOverlap() = runBlocking {
        val directory = Files.createTempDirectory("crawler-semantic-relevance").toFile()
        try {
            val fake = FakeGateway()
            val controller = CrawlerIntelligenceController(CrawlStore(directory), scope, settings, selection, fake, { true })
            val source = page().copy(content = "The wearable lasts twelve hours on a full charge.")
            val result = controller.process(source, "battery duration headset")
            assertEquals(1, fake.posts)
            assertEquals("GATEWAY_SEMANTIC_EXTRACTION", result.analysis!!.method)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun sharedAcquisitionAndInferenceCapsApplyAcrossConcurrentJobs() = runBlocking {
        suspend fun peak(inference: Boolean): Int = coroutineScope {
            val active = AtomicInteger()
            val maximum = AtomicInteger()
            (1..32).map { index ->
                async {
                    suspend fun work() {
                        val count = active.incrementAndGet()
                        maximum.updateAndGet { maxOf(it, count) }
                        delay(10)
                        active.decrementAndGet()
                    }
                    if (inference) CrawlerResourcePool.infer { work() } else CrawlerResourcePool.acquire("source$index.example") { work() }
                }
            }.awaitAll()
            maximum.get()
        }
        assertTrue(peak(false) in 2..8)
        assertEquals(2, peak(true))
        assertEquals(0, CrawlerResourcePool.acquisitionActive)
        assertEquals(0, CrawlerResourcePool.inferenceActive)
    }

    @Test fun sameDomainNeverUsesMoreThanTwoAcquisitionPermits() = runBlocking {
        val active = AtomicInteger()
        val maximum = AtomicInteger()
        coroutineScope {
            (1..12).map {
                async {
                    CrawlerResourcePool.acquire("one.example") {
                        val count = active.incrementAndGet()
                        maximum.updateAndGet { maxOf(it, count) }
                        delay(10)
                        active.decrementAndGet()
                    }
                }
            }.awaitAll()
        }
        assertEquals(2, maximum.get())
    }

    @Test fun pauseCannotReviveCancelledOrCompletedJobs() = runBlocking {
        val directory = Files.createTempDirectory("crawler-terminal-pause").toFile()
        try {
            val store = CrawlStore(directory)
            for (state in listOf("CANCELLED", "COMPLETED", "PARTIAL")) {
                val id = crawlHash(state)
                store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 5, 0, setOf("example.org"), emptyList(), state = state) }
                assertEquals(state, MultiCrawlerTool.pause(store, id).state)
                assertEquals(state, store.read(id)!!.state)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun oneInferenceSlotIsSharedAcrossJobsWithLowerSavedLimit() = runBlocking {
        val active = AtomicInteger()
        val peak = AtomicInteger()
        coroutineScope {
            (1..12).map {
                async {
                    CrawlerResourcePool.infer(1) {
                        val count = active.incrementAndGet()
                        peak.updateAndGet { maxOf(it, count) }
                        delay(10)
                        active.decrementAndGet()
                    }
                }
            }.awaitAll()
        }
        assertEquals(1, peak.get())
        assertEquals(0, CrawlerResourcePool.inferenceActive)
    }

    @Test fun cachedEvidenceDoesNotAttributeEarlierRequestSpendingToANewTurn() = runBlocking {
        val directory = Files.createTempDirectory("crawler-cache-cost").toFile()
        try {
            val fake = FakeGateway().apply { spent = 120_000 }
            val store = CrawlStore(directory)
            val first = CrawlerIntelligenceController(store, scope, settings, selection, fake, { true }).process(page(), "research")
            assertEquals(120_000L, first.analysis!!.spentCloudMicros)
            assertEquals(1L, first.analysis!!.accountingRevision)
            val next = CrawlerIntelligenceController(store, scope.copy(turnId = "42:10:200"), settings, selection, fake, { true }).process(page(), "research")
            assertTrue(next.analysis!!.cacheHit)
            assertEquals(0L, next.analysis!!.spentCloudMicros)
            assertEquals(0L, next.analysis!!.reservedCloudMicros)
            assertEquals(0L, next.analysis!!.accountingRevision)
            assertNull(next.analysis!!.cloudReceipt)
            assertEquals(1, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun changingRetainedComparisonSourcesInvalidatesSemanticCacheContext() = runBlocking {
        val directory = Files.createTempDirectory("crawler-comparison-cache").toFile()
        try {
            val fake = FakeGateway()
            val store = CrawlStore(directory)
            val controller = CrawlerIntelligenceController(store, scope, settings, selection, fake, { true })
            val a = controller.process(page(), "research")
            val idA = crawlHash("source-a")
            store.update(idA) { CrawlJob(idA, scope, listOf("native"), "smart", 5, 0, setOf("example.org"), emptyList()) }
            store.commitPage(idA, a) { it.copy(pageIds = listOf(a.sourceId), state = "COMPLETED") }
            assertTrue(controller.process(page(), "research").analysis!!.cacheHit)
            val other = CrawlPage("https://second.example/page", content = "Different retained research evidence describes a conflicting result. ".repeat(60), engine = "native")
            val b = controller.process(other, "research")
            val idB = crawlHash("source-b")
            store.update(idB) { CrawlJob(idB, scope, listOf("native"), "smart", 5, 0, setOf("second.example"), emptyList()) }
            store.commitPage(idB, b) { it.copy(pageIds = listOf(b.sourceId), state = "COMPLETED") }
            assertFalse(controller.process(page(), "research").analysis!!.cacheHit)
            assertEquals(3, fake.posts)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun deletedConversationCannotRecreateAnInferenceCheckpoint() = runBlocking {
        val directory = Files.createTempDirectory("crawler-deletion-fence").toFile()
        try {
            val store = CrawlStore(directory)
            store.forgetChat(scope.chatId)
            val id = crawlHash("after-delete")
            val record = CrawlerAnalysisCheckpoint(scope.evidenceScope, scope.chatId, id, "UNKNOWN")
            assertTrue(runCatching { store.saveAnalysis(id, scope, record) }.isFailure)
            assertNull(store.analysis(id, scope))
            val later = scope.copy(turnId = "42:10:${System.currentTimeMillis() / 1000 + 1}")
            val laterId = crawlHash("new-accepted-turn")
            store.update(laterId) { CrawlJob(laterId, later, listOf("native"), "smart", 1, 0, setOf("example.org"), emptyList()) }
            store.saveAnalysis(laterId, later, record.copy(operationId = laterId))
            assertEquals(later, store.read(laterId)!!.scope)
            assertEquals(laterId, store.analysis(laterId, later)!!.operationId)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun httpPolicyBoundsRawAndSemanticReuse() = runBlocking {
        val directory = Files.createTempDirectory("crawler-http-policy").toFile()
        try {
            val store = CrawlStore(directory)
            val now = System.currentTimeMillis()
            val noStore = page().copy(retrievedAt = now, httpCache = CrawlHttpCache.capture(mapOf("cache-control" to "no-store"), now))
            val id = crawlHash("no-store-source")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 5, 0, setOf("example.org"), emptyList()) }
            store.commitPage(id, noStore) { it.copy(pageIds = listOf(noStore.sourceId), state = "COMPLETED") }
            assertNull(store.cached(scope, noStore.url))
            assertEquals(noStore.content, store.page(scope, noStore.sourceId)!!.content)
            val fake = FakeGateway()
            val controller = CrawlerIntelligenceController(store, scope, settings, selection, fake, { true })
            controller.process(noStore, "research")
            controller.process(noStore.copy(retrievedAt = now + 1), "research")
            assertEquals(2, fake.posts)
            assertEquals(kotlinx.serialization.json.JsonPrimitive(false), fake.lastRequest!!["caching"])
            assertEquals(kotlinx.serialization.json.JsonPrimitive(0), fake.lastRequest!!["freshnessSeconds"])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun httpFreshnessIncludesOriginAgeAndRejectsUnsafeVariants() {
        val now = java.time.Instant.parse("2026-12-13T12:00:00Z").toEpochMilli()
        val headers = mapOf("date" to "Sun, 13 Dec 2026 11:59:20 GMT", "cache-control" to "public, max-age=120", "age" to "30")
        val fresh = page().copy(retrievedAt = now, httpCache = CrawlHttpCache.capture(headers, now))
        assertEquals(80, CrawlHttpCache.freshnessSeconds(fresh))
        assertTrue(CrawlHttpCache.reusable(fresh, now + 79_999))
        assertFalse(CrawlHttpCache.reusable(fresh, now + 80_000))
        for (restriction in listOf(mapOf("cache-control" to "no-cache"), mapOf("cache-control" to "private"), mapOf("set-cookie" to "present"), mapOf("vary" to "Cookie"), mapOf("age" to "invalid"))) {
            assertFalse(CrawlHttpCache.reusable(fresh.copy(httpCache = CrawlHttpCache.capture(headers + restriction, now)), now))
        }
    }

    @Test fun managedReaderDelegatesAcquisitionWithoutDuplicateCompanionInference() = runBlocking {
        var observedAcquisition = false
        val reader = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
            override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition(
                "fetch",
                "Read source",
                buildJsonObject {
                    put("type", "object")
                    put("properties", buildJsonObject { put("url", crawlerPolicyUrlFixture()) })
                }
            )
            override suspend fun execute(callId: String, arguments: JsonObject): dev.chungjungsoo.gptmobile.data.agent.AgentToolResult {
                observedAcquisition = kotlinx.coroutines.currentCoroutineContext()[CrawlerAcquisitionOnly] != null
                val policy = CrawlerCompanionGrant.intelligence(settings, selection, acquisitionOnly = observedAcquisition)
                assertEquals(kotlinx.serialization.json.JsonPrimitive(true), policy["deterministicOnly"])
                return crawlerFixtureResult("https://example.org/source", dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(buildJsonObject { put("content", "Retained source evidence.") }), false))
            }
        }
        assertEquals("Retained source evidence.", CrawlEngine("companion", "Companion", reader).read("read", "https://example.org/source").content)
        assertTrue(observedAcquisition)
        assertEquals(kotlinx.serialization.json.JsonPrimitive(false), CrawlerCompanionGrant.intelligence(settings, selection)["deterministicOnly"])
        assertNull(kotlinx.coroutines.currentCoroutineContext()[CrawlerAcquisitionOnly])
    }

    @Test fun laterTurnResumeKeepsOriginalInferenceAndCompanionRootsWhileNewJobsGetNewRoots() = runBlocking {
        val directory = Files.createTempDirectory("crawler-resume-root").toFile()
        try {
            val store = CrawlStore(directory)
            val later = scope.copy(turnId = "42:10:200")
            val fake = FakeGateway()
            val policy = settings.copy(caching = false, adaptiveEarlyStopping = false)
            val controller = CrawlerIntelligenceController(store, later, policy, selection, fake, { true })
            val observedRoots = mutableListOf<String>()
            val reader = callbackReader { callId, arguments ->
                observedRoots += CrawlerCompanionGrant.researchIdentity(later).root
                dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                    callId,
                    dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(
                        buildJsonObject {
                            put("content", page().content)
                            put("url", arguments.getValue("url"))
                        }
                    ),
                    false
                )
            }
            val robots = callbackReader { callId, _ -> dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text(""), false) }
            val tool = MultiCrawlerTool(store, later, listOf(CrawlEngine("native", "Reader", reader)), robots, 2, 0, { true }, intelligence = controller).withChildBudget { it }
            val id = crawlHash("original-research-job")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 1, 0, setOf("resume.example"), listOf(CrawlTarget("https://resume.example/source")), query = "research", intelligencePolicy = controller.policyIdentity) }
            val resumed = tool.execute(
                "resume",
                buildJsonObject {
                    put("action", "resume")
                    put("jobId", id)
                }
            )
            assertFalse(resumed.isError)
            assertEquals(crawlHash("${scope.profileUid}:${scope.turnId}"), fake.lastRequest!!.getValue("rootRunId").jsonPrimitive.content)
            assertEquals("COMPLETED", store.read(id)!!.state)
            val fresh = tool.execute(
                "fresh",
                buildJsonObject {
                    put("action", "fetch")
                    put("url", "https://fresh.example/source")
                    put("query", "research")
                }
            )
            assertFalse(fresh.isError)
            assertEquals(crawlHash("${later.profileUid}:${later.turnId}"), fake.lastRequest!!.getValue("rootRunId").jsonPrimitive.content)
            assertEquals(listOf(crawlHash("${scope.profileUid}:${scope.turnId}"), crawlHash("${later.profileUid}:${later.turnId}")), observedRoots)
            assertEquals(2, fake.posts)
            assertNull(kotlinx.coroutines.currentCoroutineContext()[CrawlerRunContext])
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun laterTurnResumeObservesOnlyTheOriginalUnknownOperation() = runBlocking {
        val directory = Files.createTempDirectory("crawler-resume-unknown").toFile()
        try {
            val store = CrawlStore(directory)
            val fake = FakeGateway().apply { loseResponse = true }
            val original = CrawlerIntelligenceController(store, scope, settings, selection, fake, { true })
            val pending = original.process(page(), "research")
            val operation = fake.lastRequest!!.getValue("operationId").jsonPrimitive.content
            val id = crawlHash("pending-original-job")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 1, 0, setOf("example.org"), emptyList(), visited = setOf(pending.url), query = "research", intelligencePolicy = original.policyIdentity) }
            store.commitPage(id, pending) { it.copy(pageIds = listOf(pending.sourceId), pendingAnalysis = setOf(pending.sourceId)) }
            val later = scope.copy(turnId = "42:10:200")
            val restarted = CrawlerIntelligenceController(store, later, settings, selection, fake, { true })
            val unused = callbackReader { _, _ -> error("Pending inference must not acquire another source") }
            val tool = MultiCrawlerTool(store, later, listOf(CrawlEngine("native", "Reader", unused)), unused, 1, 0, { true }, intelligence = restarted).withChildBudget { it }
            assertFalse(
                tool.execute(
                    "resume",
                    buildJsonObject {
                        put("action", "resume")
                        put("jobId", id)
                    }
                ).isError
            )
            assertEquals(1, fake.posts)
            assertEquals(listOf(operation), fake.observedOperations)
            assertEquals("COMPLETED", store.read(id)!!.state)
            assertTrue(store.read(id)!!.pendingAnalysis.isEmpty())
            assertEquals(scope, store.read(id)!!.scope)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun resumedInferenceRejectsChangedConversationPolicyAndLivePermission() = runBlocking {
        val directory = Files.createTempDirectory("crawler-resume-scope").toFile()
        try {
            val store = CrawlStore(directory)
            val fake = FakeGateway()
            val later = scope.copy(turnId = "42:10:200")
            for (changed in listOf(later.copy(chatId = 43), later.copy(profileUid = "other"), later.copy(revision = "policy-v2"), later.copy(persistent = false))) {
                val controller = CrawlerIntelligenceController(store, changed, settings, selection, fake, { true })
                assertTrue(runCatching { withContext(CrawlerRunContext(scope)) { controller.process(page(), "research") } }.isFailure)
            }
            val revoked = CrawlerIntelligenceController(store, later, settings, selection, fake, { false })
            assertTrue(runCatching { withContext(CrawlerRunContext(scope)) { revoked.process(page(), "research") } }.isFailure)
            assertEquals(0, fake.posts)
            assertEquals(0, fake.observations)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun newerRootReceiptClearsHistoricalReservationsAndCannotBeOverwrittenByLatePages() = runBlocking {
        val directory = Files.createTempDirectory("crawler-accounting-order").toFile()
        try {
            val store = CrawlStore(directory)
            val controller = CrawlerIntelligenceController(store, scope, settings, selection, FakeGateway(), { true })
            val root = crawlHash("${scope.profileUid}:${scope.turnId}")
            val held = CrawlerCloudReceipt("gateway-ledger", root, 3, 100_000, 400_000, false)
            val settled = held.copy(accountingRevision = 4, spentCloudMicros = 250_000, reservedCloudMicros = 0, cloudUsageKnown = true)
            val oldPage = page("https://older.example/source").let { it.copy(analysis = CrawlerEvidenceVerifier.deterministic(it, "research", true).copy(cloudReceipt = held, spentCloudMicros = held.spentCloudMicros, reservedCloudMicros = held.reservedCloudMicros, cloudUsageKnown = false)) }
            val newPage = page("https://newer.example/source").let { it.copy(analysis = CrawlerEvidenceVerifier.deterministic(it, "research", true).copy(cloudReceipt = settled, spentCloudMicros = settled.spentCloudMicros)) }
            val id = crawlHash("receipt-order-job")
            store.update(id) { CrawlJob(id, scope, listOf("native"), "smart", 3, 0, setOf("example.org"), emptyList(), query = "research", intelligencePolicy = controller.policyIdentity) }
            for (source in listOf(newPage, oldPage)) store.commitPage(id, source) { it.copy(pageIds = it.pageIds + source.sourceId) }
            val unused = callbackReader { _, _ -> error("Retained receipts must not trigger acquisition") }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Reader", unused)), unused, 3, 0, { true }, intelligence = controller).withChildBudget { it }
            suspend fun refresh() {
                assertFalse(
                    tool.execute(
                        "refresh",
                        buildJsonObject {
                            put("action", "resume")
                            put("jobId", id)
                        }
                    ).isError
                )
                val progress = store.read(id)!!.intelligence
                assertEquals(250_000L, progress.spentCloudMicros)
                assertEquals(0L, progress.reservedCloudMicros)
                assertTrue(progress.cloudUsageKnown)
                assertEquals(listOf(settled), progress.cloudReceipts)
            }
            refresh()
            // A later page/status delivery with an older revision cannot reinstate a released hold.
            store.update(id) { it!!.copy(state = "PAUSED", pageIds = listOf(oldPage.sourceId)) }
            refresh()
            // Receipts for another research root never participate in this root's accounting.
            val otherRoot = oldPage.copy(analysis = oldPage.analysis!!.copy(cloudReceipt = held.copy(rootRunId = "other-root", accountingRevision = 999)))
            store.commitPage(id, otherRoot) { it.copy(state = "PAUSED") }
            refresh()
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun acquisitionOnlyOwnerDoesNotDispatchOrCompleteADedicatedInferenceJob() = runBlocking {
        val directory = Files.createTempDirectory("crawler-processing-owner").toFile()
        try {
            val store = CrawlStore(directory)
            val fake = FakeGateway()
            val controller = CrawlerIntelligenceController(store, scope, settings, selection, fake, { true })
            var reads = 0
            val reader = callbackReader { callId, arguments ->
                reads++
                dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                    callId,
                    dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(
                        buildJsonObject {
                            put("url", arguments.getValue("url"))
                            put("content", page().content)
                        }
                    ),
                    false
                )
            }
            val robots = callbackReader { callId, _ -> dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text(""), false) }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", reader)), robots, 1, 0, { true }, intelligence = controller).withChildBudget { it }
            val arguments = buildJsonObject {
                put("action", "fetch")
                put("url", "https://processing-owner.example/source")
                put("query", "research")
            }
            val raw = withContext(CrawlerAcquisitionOnly()) { tool.execute("raw", arguments) }
            assertFalse(raw.content.toString(), raw.isError)
            assertEquals(0, fake.posts)
            assertEquals(0, fake.observations)
            val rawJob = store.list(scope).single()
            assertEquals("COMPLETED", rawJob.state)
            assertTrue(rawJob.pendingAnalysis.isEmpty())
            assertNull(store.page(scope, rawJob.pageIds.single())!!.analysis)
            val wrongOwner = tool.execute(
                "wrong-owner",
                buildJsonObject {
                    put("action", "resume")
                    put("jobId", rawJob.id)
                }
            )
            assertTrue(wrongOwner.isError)
            assertEquals(0, fake.posts)

            val enriched = tool.execute("dedicated", arguments)
            assertFalse(enriched.content.toString(), enriched.isError)
            assertEquals(1, fake.posts)
            assertEquals(1, reads)
            val dedicated = store.list(scope).single { it.id != rawJob.id }
            assertNotEquals(rawJob.id, dedicated.id)
            assertEquals("COMPLETED", dedicated.state)
            assertTrue(dedicated.pendingAnalysis.isEmpty())
            assertEquals(1, dedicated.cacheHits)
            assertEquals("GATEWAY_SEMANTIC_EXTRACTION", store.page(scope, dedicated.pageIds.single())!!.analysis!!.method)
            assertNull(store.page(scope, rawJob.pageIds.single())!!.analysis)
            assertNotEquals(rawJob.pageIds.single(), dedicated.pageIds.single())
            assertEquals(store.page(scope, rawJob.pageIds.single())!!.captureId, store.page(scope, dedicated.pageIds.single())!!.captureId)
            val reverseOwner = withContext(CrawlerAcquisitionOnly()) {
                tool.execute(
                    "wrong-raw-owner",
                    buildJsonObject {
                        put("action", "resume")
                        put("jobId", dedicated.id)
                    }
                )
            }
            assertTrue(reverseOwner.isError)
            assertEquals(1, fake.posts)
            assertEquals(1, reads)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun aNewCallReconcilesTheOriginalPendingInferenceWithoutAnotherSubmission() = runBlocking {
        val directory = Files.createTempDirectory("crawler-new-call-pending").toFile()
        try {
            val store = CrawlStore(directory)
            val fake = FakeGateway().also {
                it.loseResponse = true
                it.withholdObservation = true
            }
            val controller = CrawlerIntelligenceController(store, scope, settings, selection, fake, { true })
            var reads = 0
            val reader = callbackReader { callId, arguments ->
                reads++
                dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(
                    callId,
                    dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Json(
                        buildJsonObject {
                            put("url", arguments.getValue("url"))
                            put("content", page().content)
                        }
                    ),
                    false
                )
            }
            val robots = callbackReader { callId, _ -> dev.chungjungsoo.gptmobile.data.agent.AgentToolResult(callId, dev.chungjungsoo.gptmobile.data.agent.ToolResultContent.Text(""), false) }
            val tool = MultiCrawlerTool(store, scope, listOf(CrawlEngine("native", "Native", reader)), robots, 1, 0, { true }, intelligence = controller).withChildBudget { it }
            val arguments = buildJsonObject {
                put("action", "fetch")
                put("url", "https://pending-request.example/source")
                put("query", "research")
            }
            val first = tool.execute("first-request", arguments)
            assertFalse(first.content.toString(), first.isError)
            val original = store.list(scope).single()
            assertEquals("PAUSED", original.state)
            assertFalse(original.pendingAnalysis.isEmpty())
            assertEquals(1, fake.posts)
            val operationId = fake.lastRequest!!.getValue("operationId").jsonPrimitive.content
            fake.withholdObservation = false
            val next = tool.execute("new-request", arguments)
            assertFalse(next.content.toString(), next.isError)
            val resumed = store.list(scope).single()
            assertEquals(original.id, resumed.id)
            assertEquals(original.pageIds, resumed.pageIds)
            assertEquals("COMPLETED", resumed.state)
            assertTrue(resumed.pendingAnalysis.isEmpty())
            assertEquals(1, reads)
            assertEquals(1, fake.posts)
            assertEquals(operationId, fake.observedOperations.last())
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun callbackReader(read: suspend (String, JsonObject) -> dev.chungjungsoo.gptmobile.data.agent.AgentToolResult) = object : dev.chungjungsoo.gptmobile.data.agent.AgentTool {
        override val definition = dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition(
            "reader",
            "Retained test source",
            buildJsonObject {
                put("type", "object")
                put("properties", buildJsonObject { put("url", crawlerPolicyUrlFixture()) })
            }
        )
        override suspend fun execute(callId: String, arguments: JsonObject) = crawlerFixtureResult((arguments.getValue("url") as kotlinx.serialization.json.JsonPrimitive).content, read(callId, arguments))
    }
}
