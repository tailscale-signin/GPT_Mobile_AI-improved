package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.LocalDelegationCoordinator
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DelegationBenchmarkRunnerTest {
    @Test fun `parcel validation accepts formatting but rejects missing wrong and extra codes`() {
        val code = "PKG-a1b2c3d4"
        assertTrue(hasExpectedParcelCode("The code is **$code**.", code))
        assertEquals(false, hasExpectedParcelCode("No result", code))
        assertEquals(false, hasExpectedParcelCode("PKG-00000000", code))
        assertEquals(false, hasExpectedParcelCode("$code or PKG-00000000", code))
        assertEquals(false, hasExpectedParcelCode("${code}00", code))
    }

    @Test fun `tool benchmark requests are unique and accept formatted tool results`() = runTest {
        val prompts = mutableListOf<String>()
        repeat(2) {
            val runner = DelegationBenchmarkRunner(
                createCoordinator = { tools ->
                    LocalDelegationCoordinator(source, { config }, { listOf(helper) }, { _, prompt, _ ->
                        prompts += prompt
                        val result = tools.single().execute("fixture", buildJsonObject { put("key", "parcel") })
                        "Code: **${(result.content as ToolResultContent.Text).text}**"
                    })
                },
                target = helper,
                config = config,
                openPrimary = { _, _ -> error("Tool test must not call primary") },
                workerTokens = { 0L to 0L },
                workerCalls = { 0 }
            )
            assertEquals(BenchmarkOutcome.PASSED, runner.run(delegationBenchmarkSuite().first { it.id == "delegation-tools" }).outcome)
        }
        assertEquals(2, prompts.distinct().size)
    }

    @Test fun `delegation samples persist diagnostic events for troubleshooting`() = runTest {
        val runner = DelegationBenchmarkRunner(
            createCoordinator = { tools ->
                LocalDelegationCoordinator(source, { config }, { listOf(helper) }, { _, _, _ ->
                    val result = tools.single().execute("fixture", buildJsonObject { put("key", "parcel") })
                    (result.content as ToolResultContent.Text).text
                })
            },
            target = helper,
            config = config,
            openPrimary = { _, _ -> error("Tool test must not call primary") },
            workerTokens = { 100L to 20L },
            workerCalls = { 1 },
            reviewerUsage = { ReviewerBenchmarkUsage(calls = 2, inputTokens = 120, outputTokens = 30, estimated = true) },
            telemetry = {
                WorkerBenchmarkTelemetry(
                    durationMs = 250,
                    firstTextMs = 80,
                    decodeTokensPerSecond = 42.0,
                    speedUsesReportedTokens = true,
                    events = listOf(DelegationBenchmarkEvent(80, "FIRST_TEXT", message = "latencyMs=80"))
                )
            }
        )
        val sample = runner.run(delegationBenchmarkSuite().first { it.id == "delegation-tools" })
        val metrics = sample.delegation!!
        assertTrue(metrics.workerSpeedUsesReportedTokens)
        assertEquals(2, metrics.reviewerCalls)
        assertEquals(120L, metrics.reviewerInputTokens)
        assertEquals(30L, metrics.reviewerOutputTokens)
        assertTrue(metrics.reviewerEstimated)
        assertTrue(metrics.diagnosticEvents.any { it.type == "CASE_START" })
        assertTrue(metrics.diagnosticEvents.any { it.type == "FIXTURE_TOOL" })
        assertTrue(metrics.diagnosticEvents.any { it.type == "FIRST_TEXT" })
        assertTrue(metrics.diagnosticEvents.any { it.type == "CASE_COMPLETE" })
    }

    @Test fun `transport failures retain the root cause instead of failing tool capability validation`() = runTest {
        val runner = DelegationBenchmarkRunner(
            createCoordinator = {
                LocalDelegationCoordinator(source, { config.copy(fallbackToAnotherProfile = false) }, { listOf(helper) }, { _, _, _ ->
                    error("DELEGATION_FAILED: Software caused connection abort")
                })
            },
            target = helper,
            config = config,
            openPrimary = { _, _ -> error("Must not call primary") },
            workerTokens = { 0L to 0L },
            workerCalls = { 1 }
        )
        val result = runner.run(delegationBenchmarkSuite().first { it.id == "delegation-tools" })
        assertEquals(BenchmarkOutcome.ERROR, result.outcome)
        assertTrue(result.error.orEmpty().contains("Software caused connection abort"))
        assertEquals(0, result.delegation!!.fixtureCalls)
    }

    @Test fun `primary DNS errors stay transport errors in the research handoff case`() = runBlocking {
        val runner = DelegationBenchmarkRunner(
            createCoordinator = {
                LocalDelegationCoordinator(source, { config }, { listOf(helper) }, { _, prompt, _ ->
                    researchScript(prompt)
                }, researchMemoryAvailable = { true })
            },
            target = helper,
            config = config,
            openPrimary = { _, _ ->
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                        flowOf(ProviderEvent.Failed("Unable to resolve host openrouter.ai"))
                }
            },
            workerTokens = { 0L to 0L },
            workerCalls = { 0 }
        )
        val result = runner.run(delegationBenchmarkSuite().first { it.id == "delegation-research" })
        assertEquals(result.error + "\n" + result.delegation?.diagnosticEvents?.joinToString("\n"), BenchmarkOutcome.ERROR, result.outcome)
        assertTrue(result.error.orEmpty().contains("Unable to resolve host"))
    }

    @Test fun `new tool fixtures independently review both correct and incorrect delegate output`() = runTest {
        for (correct in listOf(true, false)) {
            val worker = helper.copy(model = "qwen/qwen3-8b")
            val judge = source.copy(uid = "judge", model = "gpt-4o")
            val settings = delegationBenchmarkSettings(judge.uid).copy(targetProfileUid = worker.uid, allowRemoteWorkers = true, localPlatformsOnly = false)
            val reviews = mutableListOf<String>()
            val runner = DelegationBenchmarkRunner(
                createCoordinator = { tools ->
                    LocalDelegationCoordinator(
                        source,
                        { settings },
                        { listOf(worker, judge) },
                        { _, _, _ ->
                            val result = tools.single().execute("fixture", buildJsonObject { put("key", "parcel") })
                            if (correct) (result.content as ToolResultContent.Text).text else "WRONG"
                        },
                        generateReviewerWithProgress = { profile, prompt, _, _, _ ->
                            assertEquals(judge.uid, profile.uid)
                            reviews += prompt
                            """{"review_score":${if (correct) 85 else 30},"verdict":"PASS","issues":[],"corrections":null}"""
                        }
                    )
                },
                target = worker,
                config = settings,
                openPrimary = { _, _ -> error("Tool test must not call primary") },
                workerTokens = { 0L to 0L },
                workerCalls = { 0 },
                reviewerUsage = { ReviewerBenchmarkUsage(calls = reviews.size) }
            )
            val sample = runner.run(delegationBenchmarkSuite(BenchmarkMode.QUICK).first { it.id == "delegation-tools" })
            assertEquals(sample.error, if (correct) BenchmarkOutcome.PASSED else BenchmarkOutcome.FAILED, sample.outcome)
            assertEquals(if (correct) 85 else 30, sample.delegation?.reviewerScore)
            assertTrue(reviews.last().contains("Trusted fixture truth"))
        }
    }

    private fun researchScript(prompt: String): String = when {
        prompt.startsWith("Plan") -> """{"questions":[{"id":"Q1","text":"What is the parcel code?","evidenceNeeded":"Exact fixture passage"}],"queries":["parcel fixture"]}"""
        prompt.startsWith("Extract") -> {
            val code = Regex("PKG-[a-f0-9]{8}").find(prompt)!!.value
            """{"claims":[{"sourceId":"S1","questionId":"Q1","relevance":"Relevant","text":"Parcel code is $code.","quote":"Parcel code is $code."}]}"""
        }
        else -> """{"verdict":"Supported","relevance":"Relevant","questionId":"Q1"}"""
    }

    private val source = PlatformV2(uid = "primary", name = "Primary", compatibleType = ClientType.OPENAI, model = "gpt-4.1", apiUrl = "https://api.openai.com")

    // Worker readiness/auth quarantine is intentionally cached across app turns.
    // Give each JUnit test its own fixture identity so an unrelated failing
    // worker test cannot poison this test's subsequent research acquisition.
    private val helper = PlatformV2(uid = "benchmark-helper-${java.util.UUID.randomUUID()}", name = "Helper", compatibleType = ClientType.OPENROUTER, model = "qwen/qwen3-8b", apiUrl = "https://openrouter.ai/api/v1")
    private val config = ModelDelegationSettings(enabled = true, allowRemoteWorkers = true, localPlatformsOnly = false, targetProfileUid = helper.uid, maxPages = 1, crawlDepth = 0, maxLocalModelCalls = 10)

    @Test fun `pipeline reads fixture then preserves code and source through primary synthesis`() = runBlocking {
        var calls = 0
        var primaryCalls = 0
        val runner = DelegationBenchmarkRunner(
            createCoordinator = {
                LocalDelegationCoordinator(source, { config }, { listOf(helper) }, { _, prompt, _ ->
                    calls++
                    researchScript(prompt)
                }, researchMemoryAvailable = { true })
            },
            target = helper,
            config = config,
            openPrimary = { turns, tools ->
                primaryCalls++
                assertTrue(tools.isEmpty())
                val prompt = turns.single().userMessage.content
                val code = Regex("PKG-[a-f0-9]{8}").find(prompt)!!.value
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) = flowOf(
                        ProviderEvent.TextDelta("Parcel code $code, source https://example.org/parcel."),
                        ProviderEvent.Usage(inputTokens = 100, outputTokens = 20),
                        ProviderEvent.Completed
                    )
                }
            },
            workerTokens = { calls * 100L to calls * 20L },
            workerCalls = { calls }
        )
        val result = runner.run(delegationBenchmarkSuite().first { it.id == "delegation-research" })
        assertEquals(result.error + "\n" + result.delegation?.diagnosticEvents?.joinToString("\n"), BenchmarkOutcome.PASSED, result.outcome)
        assertEquals(1, primaryCalls)
        assertEquals(1, result.delegation!!.pagesRead)
        assertEquals(100L, result.delegation!!.primaryInputTokens)
        assertEquals(20L, result.delegation!!.primaryOutputTokens)
        // The task names its page, so research opens it directly instead of searching first.
        assertEquals(1, result.delegation!!.fixtureCalls)
        assertEquals(1, result.delegation!!.successfulFixtureCalls)
    }

    @Test fun `tool test uses an isolated random fixture and detects invalid arguments`() = runTest {
        for (valid in listOf(true, false)) {
            val runner = DelegationBenchmarkRunner(
                createCoordinator = { tools ->
                    assertEquals(listOf("benchmark_lookup"), tools.map { it.definition.name })
                    LocalDelegationCoordinator(source, { config }, { listOf(helper) }, { _, _, _ ->
                        val result = tools.single().execute("fixture", buildJsonObject { put("key", if (valid) "parcel" else "wrong") })
                        (result.content as ToolResultContent.Text).text
                    })
                },
                target = helper,
                config = config,
                openPrimary = { _, _ -> error("Tool test must not call primary") },
                workerTokens = { 0L to 0L },
                workerCalls = { 0 }
            )
            val result = runner.run(delegationBenchmarkSuite().first { it.id == "delegation-tools" })
            assertEquals(if (valid) BenchmarkOutcome.PASSED else BenchmarkOutcome.FAILED, result.outcome)
            assertEquals(1, result.delegation!!.fixtureCalls)
            assertEquals(if (valid) 1 else 0, result.delegation!!.successfulFixtureCalls)
        }
    }
}
