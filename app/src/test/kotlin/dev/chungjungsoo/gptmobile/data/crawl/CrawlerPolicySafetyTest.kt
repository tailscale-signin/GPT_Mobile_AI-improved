package dev.chungjungsoo.gptmobile.data.crawl

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class CrawlerPolicySafetyTest {
    @Test fun completePolicyIncludesRulesBeyond500KiBEvenWithTinyModelOutput() = runBlocking {
        val text = "# ${"x".repeat(520 * 1024)}\nUser-agent: *\nDisallow: /private\n"
        val acquisition = CrawlerRobotsRequest("https://complete-policy.example/robots.txt")
        withContext(dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance(16) + acquisition) {
            acquisition.capture(text.toByteArray(), complete = true)
        }
        assertFalse(requireNotNull(acquisition.policy).allows("https://complete-policy.example/private"))
        assertTrue(requireNotNull(acquisition.policy).allows("https://complete-policy.example/public"))
        assertThrows(IllegalArgumentException::class.java) { CrawlPolicy.parseRobots(text.toByteArray(), complete = false) }
        assertThrows(IllegalArgumentException::class.java) { CrawlPolicy.parseRobots(ByteArray(CrawlPolicy.MAX_ROBOTS_BYTES + 1)) }
        Unit
    }

    @Test fun percentOctetsUnicodeReservedSeparatorsAndSpecificityFollowRobotsRules() {
        val policy = "User-agent: *\nDisallow: /private\nDisallow: /café\nDisallow: /a%2Fb\nDisallow: /downloads/*.pdf$\nAllow: /private/public\n"
        for (url in listOf("https://encoded.example/%70rivate", "https://encoded.example/caf%C3%A9", "https://encoded.example/a%2fb", "https://encoded.example/downloads/paper.pdf")) assertFalse(url, CrawlPolicy.robotsAllows(policy, url))
        for (url in listOf("https://encoded.example/private/public", "https://encoded.example/a/b", "https://encoded.example/downloads/paper.pdf?preview=1")) assertTrue(url, CrawlPolicy.robotsAllows(policy, url))
        assertTrue(CrawlPolicy.robotsAllows("User-agent: *\nDisallow: /a%62\nAllow: /ab\n", "https://encoded.example/ab"))
    }

    @Test fun matchingProductGroupsMergeAndEmptyRulesStartANewGroup() {
        val rules = "User-agent: *\nDisallow: /\nUser-agent: GPTMobileCrawler\nDisallow:\nUser-agent: Other\nDisallow: /allowed\nUser-agent: gptmobilecrawler\nDisallow: /private\n"
        assertTrue(CrawlPolicy.robotsAllows(rules, "https://identity.example/allowed"))
        assertFalse(CrawlPolicy.robotsAllows(rules, "https://identity.example/private"))
        assertEquals("GPTMobileCrawler/1.0", CrawlPolicy.USER_AGENT)
    }

    @Test fun cooldownHonorsDelayDatesAndLongValuesWithoutChangingOtherOrigins() {
        val now = 1_800_000_000_000L
        val url = "https://cooldown-fixture.example/page"
        assertEquals(now + 172_800_000, CrawlerOriginCooldown.defer(url, "172800", now))
        assertEquals(172_800_000, CrawlerOriginCooldown.remainingMillis("https://cooldown-fixture.example/another", now))
        assertEquals(0, CrawlerOriginCooldown.remainingMillis("http://cooldown-fixture.example/page", now))
        val dateUrl = "https://date-cooldown.example/page"
        val date = java.time.Instant.ofEpochMilli(now + 3_600_000).atZone(java.time.ZoneOffset.UTC).format(java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
        assertEquals(now + 3_600_000, CrawlerOriginCooldown.defer(dateUrl, date, now))
        assertEquals(Long.MAX_VALUE, CrawlerOriginCooldown.defer("https://long-cooldown.example/page", "99999999999999999999999999999999", now))
    }

    @Test fun unknownRemotePolicyIsRejectedBeforeDispatchAndOutOfScopeEvidenceIsRejected() = runBlocking {
        var calls = 0
        val unknown = reader(qualified = false) { _, _ ->
            calls++
            error("An unqualified adapter must not run")
        }
        assertTrue(runCatching { CrawlEngine("remote", "Remote", unknown).read("unknown", "https://remote-policy.example/source") }.exceptionOrNull()?.message.orEmpty().contains("CRAWLER_POLICY_UNVERIFIED"))
        assertEquals(0, calls)
        val outside = reader { callId, url ->
            calls++
            evidence(callId, url, finalUrl = "https://elsewhere.example/private")
        }
        assertTrue(runCatching { CrawlEngine("remote", "Remote", outside).read("outside", "https://remote-policy.example/source") }.exceptionOrNull()?.message.orEmpty().contains("outside allowed domain"))
        assertEquals(1, calls)
    }

    @Test fun remotePolicyAnnotationSurvivesSchemaProjectionAndTheStrictExecutionDialect() {
        val schema = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { put("url", crawlerPolicyUrlFixture()) })
            put("required", JsonArray(listOf(JsonPrimitive("url"))))
            put("additionalProperties", false)
        }
        val arguments = buildJsonObject { put("url", "https://contract-policy.example/source") }
        assertTrue(dev.chungjungsoo.gptmobile.data.agent.ToolContractValidation.errors(arguments, schema).isEmpty())
        val projected = buildJsonObject {
            put("type", schema.getValue("type"))
            put("properties", schema.getValue("properties"))
            put("required", schema.getValue("required"))
        }
        assertTrue(CrawlerRemotePolicy.supports(AgentToolDefinition("fetch", "Projected companion declaration", projected)))
    }

    @Test fun remoteReceiptMustBindScopeAndEveryCheckedRedirect() = runBlocking {
        val url = "https://verified-policy.example/source"
        val good = reader { callId, target -> evidence(callId, target) }
        val page = CrawlEngine("remote", "Remote", good).read("good", url)
        assertEquals(JsonPrimitive("REMOTE_PROVIDER_ATTESTED"), (page.metadata[CrawlerRemotePolicy.RECEIPT_KEY] as JsonObject)["assurance"])
        val payload = buildJsonObject { put(CrawlerRemotePolicy.RECEIPT_KEY, JsonObject(crawlerPolicyFixture(url) + ("checkedUrls" to JsonArray(emptyList())))) }
        assertTrue(runCatching { CrawlerRemotePolicy.verify(payload, url, url, setOf("verified-policy.example")) }.isFailure)
    }

    @Test fun nativeHandlesEveryRoutinePageBeforeRemoteFallback() = runBlocking {
        val directory = Files.createTempDirectory("crawler-native-preference").toFile()
        try {
            val requests = mutableListOf<String>()
            val native = reader { callId, url ->
                requests += "native"
                evidence(callId, url)
            }
            val remote = reader { callId, url ->
                requests += "remote"
                evidence(callId, url)
            }
            val store = CrawlStore(directory)
            val crawler = MultiCrawlerTool(store, scope("native-first"), listOf(CrawlEngine("remote", "Remote", remote), CrawlEngine("native", "Native", native)), robots(), 100, 5, { true }, budgetBound = true, acquisitionWorkers = 8)
            val result = crawler.execute(
                "routine",
                buildJsonObject {
                    put("action", "start")
                    put("seeds", JsonArray((1..12).map { JsonPrimitive("https://native-first.example/page-$it") }))
                }
            )
            assertFalse(result.isError)
            assertEquals(List(10) { "native" }, requests)
            assertEquals(10, store.list().single().maxPages)
            assertEquals(2, store.list().single().acquisitionWorkers)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun sourceRetryAfterStopsFallbackAcrossJobsAndReaders() = runBlocking {
        val directory = Files.createTempDirectory("crawler-shared-rate-limit").toFile()
        try {
            var nativeCalls = 0
            var remoteCalls = 0
            val native = reader { callId, url ->
                nativeCalls++
                val status = if ("503" in url) 503 else 429
                AgentToolResult(
                    callId,
                    ToolResultContent.Text("HTTP $status"),
                    true,
                    errorCode = if (status == 429) "RATE_LIMITED" else "SOURCE_SERVER_ERROR",
                    executionReceipt = buildJsonObject {
                        put("httpStatus", status)
                        put("retryAfterAtMillis", System.currentTimeMillis() + 60_000)
                    }
                )
            }
            val remote = reader { callId, url ->
                remoteCalls++
                evidence(callId, url)
            }
            val store = CrawlStore(directory)
            for (status in listOf(429, 503)) {
                for (run in 1..2) {
                    MultiCrawlerTool(store, scope("rate-$status-$run"), listOf(CrawlEngine("native", "Native", native), CrawlEngine("remote", "Remote", remote)), robots(), 2, 0, { true }, budgetBound = true)
                        .execute("run-$status-$run", buildJsonObject { put("url", "https://shared-rate-limit-$status.example/page-$run") })
                }
            }
            assertEquals(2, nativeCalls)
            assertEquals(0, remoteCalls)
            assertTrue(store.list().all { it.pageIds.isEmpty() })
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun successfulChallengeConsentAndScriptResponsesStopBeforeAnyFallback() = runBlocking {
        val cases = listOf(
            "Checking your browser. Enable JavaScript and cookies to continue." to CrawlerContentRefusal.ACCESS_CHALLENGE,
            "Cookie preferences. Accept all cookies to continue." to CrawlerContentRefusal.CONSENT_REQUIRED,
            "Please enable cookies to continue." to CrawlerContentRefusal.ACCESS_BLOCKED,
            "Please turn JavaScript on to view this page." to CrawlerContentRefusal.JAVASCRIPT_REQUIRED,
            "Tag manager loading." to CrawlerContentRefusal.SCRIPT_SHELL
        )
        val directory = Files.createTempDirectory("crawler-content-refusals").toFile()
        try {
            val store = CrawlStore(directory)
            for ((index, entry) in cases.withIndex()) {
                val (text, expected) = entry
                val url = "https://source-gate-$index.example/page"
                var nativeCalls = 0
                var remoteCalls = 0
                val native = reader { callId, target ->
                    nativeCalls++
                    evidence(callId, target, text = text)
                }
                val remote = reader { callId, target ->
                    remoteCalls++
                    evidence(callId, target)
                }
                val typed = runCatching { CrawlEngine("native", "Native", native).read("classify-$index", url) }.exceptionOrNull()
                assertTrue(typed is CrawlerContentRefused)
                assertEquals(expected, (typed as CrawlerContentRefused).refusal)
                assertFalse(typed.message.orEmpty().contains(text))
                nativeCalls = 0
                MultiCrawlerTool(store, scope("source-gate-$index"), listOf(CrawlEngine("native", "Native", native), CrawlEngine("remote", "Remote", remote)), robots(), 1, 0, { true }, budgetBound = true)
                    .execute("blocked-$index", buildJsonObject { put("url", url) })
                val job = store.list(scope("source-gate-$index")).single()
                assertEquals(1, nativeCalls)
                assertEquals(0, remoteCalls)
                assertEquals(1, job.readerAttempts)
                assertTrue(job.pageIds.isEmpty())
                assertTrue(job.failures.single().reason.contains(expected.code))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun explicitConsentAndJavaScriptFailureCodesAlsoStopManagedFallback() = runBlocking {
        val directory = Files.createTempDirectory("crawler-typed-refusals").toFile()
        try {
            val store = CrawlStore(directory)
            for (code in listOf("SOURCE_CONSENT_REQUIRED", "JS_REQUIRED", "SOURCE_SCRIPT_SHELL")) {
                var remoteCalls = 0
                val failed = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text("No source body retained"), true, errorCode = code) }
                val fallback = reader { callId, url ->
                    remoteCalls++
                    evidence(callId, url)
                }
                val accepted = scope("typed-$code")
                MultiCrawlerTool(store, accepted, listOf(CrawlEngine("native", "Native", failed), CrawlEngine("remote", "Remote", fallback)), robots(), 1, 0, { true }, budgetBound = true)
                    .execute("typed-$code", buildJsonObject { put("url", "https://typed-source-gate.example/$code") })
                assertEquals(0, remoteCalls)
                assertTrue(store.list(accepted).single().failures.single().reason.contains(requireNotNull(CrawlerContentRefusal.fromCode(code)).code))
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun typedPaymentPermissionAndScopeFailuresNeverDispatchFallback() = runBlocking {
        val directory = Files.createTempDirectory("crawler-typed-restrictions").toFile()
        try {
            val store = CrawlStore(directory)
            val failures = listOf("SOURCE_PAYMENT_REQUIRED", "PERMISSION_DENIED", "SOURCE_SCOPE_BLOCKED", "SOURCE_CHANGED")
            for (code in failures) {
                var remoteCalls = 0
                val native = reader { callId, _ ->
                    AgentToolResult(callId, ToolResultContent.Text("Source unavailable"), true, errorCode = code)
                }
                val remote = reader { callId, url ->
                    remoteCalls++
                    evidence(callId, url)
                }
                val accepted = scope("typed-restriction-$code")
                val crawler = MultiCrawlerTool(store, accepted, listOf(CrawlEngine("native", "Native", native), CrawlEngine("remote", "Remote", remote)), robots(), 1, 0, { true }, budgetBound = true)
                crawler.execute("restriction-$code", buildJsonObject { put("url", "https://typed-restriction.example/$code") })
                val job = store.list(accepted).single()
                assertEquals(0, remoteCalls)
                assertEquals(1, job.readerAttempts)
                assertEquals(1, job.readerHealth.getValue("native").policyStops)
                assertEquals(0, job.pageIds.size)
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun receiptStatusStopsFallbackEvenWhenErrorCodeAndTextAreGeneric() {
        for (status in listOf(401, 402, 403, 407, 429, 451)) {
            assertTrue(crawlerStopsFallback(CrawlerReaderFailure("READER_FAILED", status, "Unavailable")))
        }
        for (status in listOf(404, 410, 500, 503)) {
            assertFalse(crawlerStopsFallback(CrawlerReaderFailure("READER_FAILED", status, "Unavailable")))
        }
    }

    @Test fun incompatibleAdapterDoesNotDispatchAndAnotherQualifiedReaderCanRecover() = runBlocking {
        val directory = Files.createTempDirectory("crawler-contract-isolation").toFile()
        try {
            val store = CrawlStore(directory)
            var incompatibleCalls = 0
            val native = reader { callId, url -> evidence(callId, url, text = "") }
            val incompatible = reader(qualified = false) { _, _ ->
                incompatibleCalls++
                error("Incompatible reader must never dispatch")
            }
            val qualified = reader { callId, url -> evidence(callId, url) }
            val accepted = scope("contract-isolation")
            val engines = listOf(
                CrawlEngine("native", "Native", native),
                CrawlEngine("incompatible", "Incompatible", incompatible),
                CrawlEngine("qualified", "Qualified", qualified)
            )
            MultiCrawlerTool(store, accepted, engines, robots(), 1, 0, { true }, budgetBound = true)
                .execute("contract-isolation", buildJsonObject { put("url", "https://contract-isolation.example/page") })
            val job = store.list(accepted).single()
            assertEquals(0, incompatibleCalls)
            assertEquals(3, job.readerAttempts)
            assertEquals(1, job.readerHealth.getValue("incompatible").contractRejections)
            assertEquals(0, job.readerHealth.getValue("incompatible").failed)
            assertEquals(1, job.recoveredReads)
            assertEquals("qualified", requireNotNull(store.page(accepted, job.pageIds.single())).engine)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun repeatedIncompatibleReaderIsSkippedWithoutConsumingAnotherReaderAttempt() = runBlocking {
        val directory = Files.createTempDirectory("crawler-contract-skip").toFile()
        try {
            val store = CrawlStore(directory)
            var remoteCalls = 0
            val native = reader { callId, url -> evidence(callId, url, text = "") }
            val incompatible = reader(qualified = false) { _, _ ->
                remoteCalls++
                error("Incompatible reader must never dispatch")
            }
            val accepted = scope("contract-skip").copy(persistent = true)
            val crawler = MultiCrawlerTool(store, accepted, listOf(CrawlEngine("native", "Native", native), CrawlEngine("remote", "Remote", incompatible)), robots(), 2, 0, { true }, budgetBound = true, acquisitionWorkers = 1)
            crawler.execute(
                "contract-skip",
                buildJsonObject {
                    put("action", "start")
                    put("seeds", JsonArray(listOf(JsonPrimitive("https://contract-skip.example/one"), JsonPrimitive("https://contract-skip.example/two"))))
                }
            )
            val job = CrawlStore(directory).list(accepted).single()
            assertEquals(0, remoteCalls)
            assertEquals(3, job.readerAttempts)
            assertEquals(1, job.readerHealth.getValue("remote").contractRejections)
            assertEquals(1, job.readerHealth.getValue("remote").contractSkips)
            assertEquals("PARTIAL", job.state)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun partialCaptureIsRetainedButCannotBecomeCompletedEvidence() = runBlocking {
        val directory = Files.createTempDirectory("crawler-partial-outcome").toFile()
        try {
            val store = CrawlStore(directory)
            val native = reader { callId, url -> evidence(callId, url, text = "Public source excerpt. ".repeat(3000)) }
            val accepted = scope("partial-outcome").copy(persistent = true)
            val crawler = MultiCrawlerTool(store, accepted, listOf(CrawlEngine("native", "Native", native)), robots(), 1, 0, { true }, budgetBound = true)
            crawler.execute("partial-outcome", buildJsonObject { put("url", "https://partial-outcome.example/page") })
            val restored = CrawlStore(directory)
            val job = restored.list(accepted).single()
            assertEquals("PARTIAL", job.state)
            assertEquals(1, job.pageIds.size)
            assertEquals(job.pageIds.toSet(), job.partialSourceIds)
            assertEquals(1, job.readerHealth.getValue("native").partial)
            assertEquals(0, job.readerHealth.getValue("native").complete)
            assertTrue(requireNotNull(restored.page(accepted, job.pageIds.single())).truncated)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun liveContractCheckRecognizesRepairedDeclaration() {
        var qualified = false
        val changingReader = object : AgentTool {
            override val definition: AgentToolDefinition
                get() = reader(qualified = qualified) { callId, url -> evidence(callId, url) }.definition

            override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult =
                error("Contract checks must not dispatch")
        }
        val engine = CrawlEngine("remote", "Remote", changingReader)
        assertFalse(engine.hasCompatibleContract("https://repaired-contract.example/page"))
        qualified = true
        assertTrue(engine.hasCompatibleContract("https://repaired-contract.example/page"))
    }

    @Test fun openTransientCircuitPreservesFrontierAndResumesAfterCooldown() = runBlocking {
        val directory = Files.createTempDirectory("crawler-circuit-resume").toFile()
        try {
            val store = CrawlStore(directory)
            val accepted = scope("circuit-resume").copy(persistent = true)
            var calls = 0
            var recovered = false
            val native = reader { callId, url ->
                calls++
                if (recovered) evidence(callId, url) else AgentToolResult(callId, ToolResultContent.Text("Reader timed out"), true, errorCode = "TIMEOUT")
            }
            val urls = (1..3).map { "https://circuit-resume.example/page-$it" }
            val engines = listOf(CrawlEngine("native", "Native", native))
            val crawler = MultiCrawlerTool(store, accepted, engines, robots(), 3, 0, { true }, budgetBound = true, acquisitionWorkers = 1)
            crawler.execute(
                "circuit-start",
                buildJsonObject {
                    put("action", "start")
                    put("seeds", JsonArray(urls.map(::JsonPrimitive)))
                }
            )
            val paused = store.list(accepted).single()
            assertEquals("PAUSED", paused.state)
            assertEquals(2, calls)
            assertEquals(2, paused.visited.size)
            assertEquals(2, paused.readerAttempts)
            assertEquals(1, paused.readerHealth.getValue("native").circuitSkips)
            assertEquals(2, paused.readerHealth.getValue("native").transientFailures)
            assertEquals(1, paused.readerCircuits.size)
            assertTrue(urls.last() !in paused.visited)
            recovered = true
            // Simulate passage of the retry window without sleeping in a regression test.
            store.update(paused.id) { previous ->
                val job = requireNotNull(previous)
                job.copy(readerCircuits = job.readerCircuits.mapValues { (_, circuit) -> circuit.copy(retryAtMillis = 0, probeUntilMillis = 0) })
            }
            crawler.execute(
                "circuit-resume",
                buildJsonObject {
                    put("action", "resume")
                    put("jobId", paused.id)
                }
            )
            val finished = requireNotNull(store.read(paused.id))
            assertEquals(3, calls)
            assertEquals(3, finished.visited.size)
            assertEquals(1, finished.pageIds.size)
            assertEquals("PARTIAL", finished.state)
            assertTrue(finished.readerCircuits.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun ordinaryEmptyEvidenceStillUsesAnAuthorizedExtractionFallback() = runBlocking {
        val directory = Files.createTempDirectory("crawler-empty-extraction").toFile()
        try {
            var nativeCalls = 0
            var remoteCalls = 0
            val native = reader { callId, url ->
                nativeCalls++
                evidence(callId, url, text = "")
            }
            val remote = reader { callId, url ->
                remoteCalls++
                evidence(callId, url)
            }
            val store = CrawlStore(directory)
            MultiCrawlerTool(store, scope("empty-extraction"), listOf(CrawlEngine("native", "Native", native), CrawlEngine("remote", "Remote", remote)), robots(), 1, 0, { true }, budgetBound = true)
                .execute("empty", buildJsonObject { put("url", "https://empty-extraction.example/page") })
            val job = store.list().single()
            assertEquals(1, nativeCalls)
            assertEquals(1, remoteCalls)
            assertEquals(2, job.readerAttempts)
            assertEquals(1, job.pageIds.size)
            assertEquals("remote", requireNotNull(store.page(job.scope, job.pageIds.single())).engine)
            assertTrue(job.failures.isEmpty())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun substantiveTextMentioningJavaScriptKeepsTheExistingDetectorBoundary() = runBlocking {
        val text = "A guide to accessible public information and document formats. ".repeat(40) + "Some pages ask visitors to enable JavaScript."
        val native = reader { callId, url -> evidence(callId, url, text = text) }
        val page = CrawlEngine("native", "Native", native).read("article", "https://javascript-article.example/guide")
        assertEquals(text, page.content)
    }

    @Test fun resumedDurableJobRestoresItsTypedSourceCooldownBeforeDispatch() = runBlocking {
        val directory = Files.createTempDirectory("crawler-durable-cooldown").toFile()
        try {
            val accepted = scope("durable-rate").copy(persistent = true)
            val url = "https://durable-cooldown.example/source"
            val store = CrawlStore(directory)
            val id = crawlHash("durable-cooldown-job")
            store.update(id) {
                CrawlJob(id, accepted, listOf("native"), "smart", 2, 0, setOf("durable-cooldown.example"), listOf(CrawlTarget(url)), state = "PAUSED", failures = listOf(CrawlFailure(url, "native", "RATE_LIMITED", System.currentTimeMillis() + 60_000)))
            }
            val restored = CrawlStore(directory)
            val noFetch = reader { _, _ -> error("A retained source cooldown must prevent dispatch") }
            MultiCrawlerTool(restored, accepted, listOf(CrawlEngine("native", "Native", noFetch)), noFetch, 2, 0, { true }, budgetBound = true)
                .execute(
                    "resume",
                    buildJsonObject {
                        put("action", "resume")
                        put("jobId", id)
                    }
                )
            assertTrue(CrawlerOriginCooldown.remainingMillis(url) > 0)
            assertEquals(0, requireNotNull(restored.read(id)).readerAttempts)
            assertTrue(requireNotNull(restored.read(id)).failures.last().reason.contains("RATE_LIMITED"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun displayOnlyRobotsSuccessCannotAuthorizeContent() = runBlocking {
        val directory = Files.createTempDirectory("crawler-robots-excerpt").toFile()
        try {
            var contentCalls = 0
            val pageReader = reader { callId, url ->
                contentCalls++
                evidence(callId, url)
            }
            val excerpt = reader { callId, _ -> AgentToolResult(callId, ToolResultContent.Text("User-agent: *\nAllow: /\n[truncated]"), false) }
            val store = CrawlStore(directory)
            MultiCrawlerTool(store, scope("excerpt"), listOf(CrawlEngine("native", "Native", pageReader)), excerpt, 1, 0, { true }, budgetBound = true)
                .execute("excerpt", buildJsonObject { put("url", "https://excerpt-policy.example/private") })
            assertEquals(0, contentCalls)
            assertTrue(store.list().single().failures.single().reason.contains("ROBOTS"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun typedMissingRobotsAllowsIndependentConversationScopes() = runBlocking {
        val directory = Files.createTempDirectory("crawler-robots-absence").toFile()
        try {
            var contentCalls = 0
            var metadataCalls = 0
            val pageReader = reader { callId, url ->
                contentCalls++
                evidence(callId, url)
            }
            val absent = reader { callId, _ ->
                metadataCalls++
                AgentToolResult(callId, ToolResultContent.Text("Known absence"), true, errorCode = "SOURCE_UNAVAILABLE", dispatched = false, executionReceipt = buildJsonObject { put(if (metadataCalls == 1) "httpStatus" else "sourceHttpStatus", 404) })
            }
            val store = CrawlStore(directory)
            for (chat in 1..2) {
                MultiCrawlerTool(store, scope("absent-$chat"), listOf(CrawlEngine("native", "Native", pageReader)), absent, 1, 0, { true }, budgetBound = true)
                    .execute("absent-$chat", buildJsonObject { put("url", "https://absent-policy.example/page-$chat") })
            }
            assertEquals(2, contentCalls)
            assertEquals(2, metadataCalls)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun scope(revision: String) = CrawlScope("profile", 88, "88:1:100", revision, false)

    private fun reader(qualified: Boolean = true, read: suspend (String, String) -> AgentToolResult) = object : AgentTool {
        override val definition = AgentToolDefinition(
            "reader",
            "Fixture",
            buildJsonObject {
                put("properties", buildJsonObject { put("url", if (qualified) crawlerPolicyUrlFixture() else buildJsonObject { put("type", "string") }) })
            }
        )
        override suspend fun execute(callId: String, arguments: JsonObject) = read(callId, (arguments.getValue("url") as JsonPrimitive).content)
    }

    private fun robots() = reader { callId, _ ->
        requireNotNull(kotlinx.coroutines.currentCoroutineContext()[CrawlerRobotsRequest]).capture("User-agent: *\nAllow: /".toByteArray(), true)
        AgentToolResult(callId, ToolResultContent.Text("Robots policy read."), false)
    }

    private fun evidence(callId: String, url: String, finalUrl: String = url, text: String = "A readable captured source.") = AgentToolResult(
        callId,
        ToolResultContent.Json(
            buildJsonObject {
                put("url", finalUrl)
                put("content", text)
                put(CrawlerRemotePolicy.RECEIPT_KEY, crawlerPolicyFixture(url, finalUrl))
            }
        ),
        false
    )
}
