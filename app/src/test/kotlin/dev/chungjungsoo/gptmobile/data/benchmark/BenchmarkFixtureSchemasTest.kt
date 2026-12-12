package dev.chungjungsoo.gptmobile.data.benchmark

import dev.chungjungsoo.gptmobile.data.agent.AgentProviderSession
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExchange
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BenchmarkFixtureSchemasTest {
    private fun basic() = BenchmarkSuiteRegistry.cases(BenchmarkMode.STANDARD, 0).single { it.id == "json" }

    @Test fun everyCurrentManifestAndRotationHasValidOwnedResponseContracts() {
        assertEquals(18, BenchmarkSuiteRegistry.VERSION)
        for (mode in BenchmarkMode.entries) {
            for (rotation in 0L until BenchmarkIntelligenceFixtures.ROTATIONS.toLong()) {
                val manifest = BenchmarkSuiteRegistry.cases(mode, rotation)
                assertNull("$mode/$rotation", benchmarkManifestIssue(manifest))
                for (test in manifest.filter { it.responseSchemaJson != null }) {
                    assertNull("$mode/${test.id}", benchmarkFixtureSchemaIssue(test))
                }
            }
        }
        for (mode in listOf(BenchmarkMode.STANDARD, BenchmarkMode.QUICK)) {
            assertEquals(BenchmarkFixtureSchemas.basicJson, BenchmarkSuiteRegistry.cases(mode, 0).single { it.id == "json" }.responseSchemaJson)
        }
        for (mode in listOf(BenchmarkMode.FULL, BenchmarkMode.AGENT)) {
            val json = BenchmarkSuiteRegistry.cases(mode, 0).filter { it.category == "json" }
            assertEquals((0..5).map { "json-$it" }.toSet(), json.map { it.id }.toSet())
            assertEquals(6, json.map { it.responseSchemaJson }.distinct().size)
            assertTrue(json.all { benchmarkJsonMatchesSchema(requireNotNull(it.expected), it.responseSchemaJson) })
            assertTrue(json.all { !benchmarkJsonMatchesSchema("{}", it.responseSchemaJson) })
            assertTrue(json.filter { it.id in setOf("json-1", "json-5") }.all { it.responseSchemaJson.orEmpty().contains("[\"string\",\"null\"]") })
        }
    }

    @Test fun versionFifteenRetainsStrictExecutionAndCurrentCasesUseTheVersionedRecoveryPolicy() {
        for (mode in listOf(BenchmarkMode.STANDARD, BenchmarkMode.GITHUB_INTEGRATION, BenchmarkMode.QUICK)) {
            val historical = benchmarkSuiteForVersion(15, mode, 0)
            val current = benchmarkSuiteForVersion(16, mode, 0)
            assertTrue(historical.isNotEmpty())
            assertTrue(historical.all { it.fixtureExecutionPolicy == "fixture-execution-v2" })
            assertTrue(current.all { it.fixtureExecutionPolicy == "fixture-execution-v3" })
            assertEquals(historical.map { it.id }, current.map { it.id })
        }
    }

    @Test fun versionFourteenAndEarlierRetainTheirOriginalJsonAndOtherFixtureBytes() {
        for (version in 10..14) {
            val modes = listOf(BenchmarkMode.QUICK, BenchmarkMode.FULL, BenchmarkMode.AGENT) + if (version == 14) listOf(BenchmarkMode.STANDARD) else emptyList()
            for (mode in modes) {
                val historical = benchmarkSuiteForVersion(version, mode, 2)
                val current = benchmarkSuiteForVersion(15, mode, 2)
                assertEquals(current.map { it.id }, historical.map { it.id })
                for ((old, revised) in historical.zip(current)) {
                    assertEquals(old, if (old.category == "json") revised.copy(responseSchemaJson = BenchmarkFixtureSchemas.LEGACY_BASIC_JSON) else revised)
                }
                assertTrue(historical.filter { it.category == "json" }.all { it.responseSchemaJson == BenchmarkFixtureSchemas.LEGACY_BASIC_JSON })
            }
        }
        assertTrue(benchmarkSuiteForVersion(13, BenchmarkMode.STANDARD).isEmpty())
    }

    @Test fun retainedHistoricalManifestIsNeverRewrittenDuringReadback() {
        val historical = benchmarkSuiteForVersion(14, BenchmarkMode.STANDARD, 2)
        val run = BenchmarkRun("old", "profile", "Profile", "OPENROUTER", "model", "key", false, BenchmarkMode.STANDARD, 1, suiteVersion = 14, caseManifest = historical, fixtureRotationSeed = 2)
        assertSame(historical, benchmarkSuiteForRun(run))
        assertEquals(BenchmarkFixtureSchemas.LEGACY_BASIC_JSON, benchmarkSuiteForRun(run).single { it.id == "json" }.responseSchemaJson)
        assertNotNull(benchmarkManifestIssue(historical))
        assertNull(benchmarkManifestIssue(benchmarkSuiteForVersion(15, BenchmarkMode.STANDARD, 2)))
    }

    @Test fun fullDiagnosticNullableFieldsAcceptNullAndRejectWrongTypedExpectedValues() {
        val plan = BenchmarkSuiteRegistry.cases(BenchmarkMode.FULL, 0)
        for ((id, field) in listOf("json-1" to "next", "json-5" to "optional")) {
            val test = plan.single { it.id == id }
            assertNull(benchmarkFixtureSchemaIssue(test))
            val invalid = requireNotNull(test.expected).replace("\"$field\":null", "\"$field\":42")
            assertFalse(benchmarkJsonMatchesSchema(invalid, test.responseSchemaJson))
            assertNotNull(benchmarkFixtureSchemaIssue(test.copy(expected = invalid)))
        }
    }

    @Test fun malformedOwnedSchemasAndMismatchedExpectedDataNeverOpenAProviderSession() = runTest {
        val malformed = listOf(
            "{broken",
            "[]",
            BenchmarkFixtureSchemas.LEGACY_BASIC_JSON,
            """{"type":"object","properties":{"status":{"type":"string"}},"required":[],"additionalProperties":false}""",
            """{"type":"object","properties":{"status":{"type":"string"}},"required":["status"],"additionalProperties":true}""",
            """{"type":"object","properties":{"items":{"type":"array"}},"required":["items"],"additionalProperties":false}""",
            """{"type":"object","properties":{"nested":{"type":"object"}},"required":["nested"],"additionalProperties":false}""",
            BenchmarkFixtureSchemas.basicJson.replace("\"type\":\"string\"", "\"type\":[]"),
            BenchmarkFixtureSchemas.basicJson.replace("\"type\":\"string\"", "\"type\":[\"string\",\"string\"]"),
            BenchmarkFixtureSchemas.basicJson.replace("\"type\":\"string\"", "\"type\":[\"string\",\"integer\"]")
        ).map { basic().copy(responseSchemaJson = it) } + basic().copy(expected = """{"status":"ready","count":"3","items":["red","green","blue"]}""")
        var opened = 0
        val runner = BenchmarkRunner({ _, _ ->
            opened++
            error("Invalid fixtures must not reach a provider")
        })
        for (test in malformed) {
            assertNotNull(benchmarkManifestIssue(listOf(test)))
            val sample = runner.run(test, supportsTools = true)
            assertEquals(BenchmarkOutcome.ERROR, sample.outcome)
            assertEquals("FIXTURE_INVALID", sample.failureCategory)
            assertEquals("benchmark", sample.failure?.owner)
            assertEquals(false, sample.requestDispatched)
            assertEquals(false, sample.requestAdmitted)
            assertNull(sample.canonicalAnswer)
        }
        assertEquals(0, opened)
    }

    @Test fun malformedEnumAlternativesAndWrongTypeKeywordsAreRejectedBeforeCanariesOrDispatch() = runTest {
        fun withStatus(fieldSchema: String) = BenchmarkFixtureSchemas.basicJson.replace(
            "\"status\":{\"type\":\"string\"}",
            "\"status\":$fieldSchema"
        )
        val invalid = listOf(
            """{"type":"string","enum":["ready",7]}""",
            """{"type":"string","enum":["ready",null]}""",
            """{"type":"string","enum":["ready","ready"]}""",
            """{"type":"string","enum":["ready",{"nested":true}]}""",
            """{"type":"string","items":{"type":"integer"}}""",
            """{"type":"string","description":false}""",
            """{"type":"string","required":[]}"""
        )
        var opened = 0
        val runner = BenchmarkRunner({ _, _ ->
            opened++
            error("Malformed alternatives must never reach a provider")
        })
        for (fieldSchema in invalid) {
            val schema = withStatus(fieldSchema)
            val test = basic().copy(responseSchemaJson = schema)
            assertNotNull(schema, benchmarkFixtureSchemaIssue(test))
            assertNotNull(schema, benchmarkManifestIssue(listOf(test)))
            assertTrue(schema, runCatching { benchmarkSchemaCanary(schema, 0) }.isFailure)
            val sample = runner.run(test, supportsTools = true)
            assertEquals("FIXTURE_INVALID", sample.failureCategory)
            assertEquals(false, sample.requestDispatched)
        }
        assertEquals(0, opened)
        val valid = withStatus("""{"type":["string","null"],"enum":["ready",null,"waiting"]}""")
        assertNull(benchmarkFixtureSchemaIssue(basic().copy(responseSchemaJson = valid)))
        for (index in 0..2) {
            assertTrue(benchmarkJsonMatchesSchema(benchmarkSchemaCanary(valid, index), valid))
        }
    }

    @Test fun invalidManifestFailsBeforeTheReadinessOrCaseCallbackCanDispatch() = runTest {
        var callbacks = 0
        val old = benchmarkSuiteForVersion(14, BenchmarkMode.STANDARD)
        val issue = runBenchmarkSuite(old, { _, _ ->
            callbacks++
            error("No request is authorized by an invalid manifest")
        }, {})
        assertTrue(issue.orEmpty().contains("missing properties"))
        assertEquals(0, callbacks)
    }

    @Test fun explicitShapeStillRequiresTheCorrectAnswer() = runTest {
        val test = basic()
        val contract = Json.parseToJsonElement(requireNotNull(test.responseSchemaJson)) as JsonObject
        assertFalse(contract.containsKey("enum"))
        for ((answer, expected) in listOf(
            BenchmarkFixtureSchemas.expectedBasicJson to BenchmarkOutcome.PASSED,
            BenchmarkFixtureSchemas.expectedBasicJson.replace("\"count\":3", "\"count\":4") to BenchmarkOutcome.FAILED,
            "{}" to BenchmarkOutcome.FAILED,
            """{"status":"ready","count":"3","items":["red","green","blue"]}""" to BenchmarkOutcome.FAILED
        )) {
            val runner = BenchmarkRunner({ _, _ ->
                object : AgentProviderSession {
                    override fun streamRound(tools: List<AgentToolDefinition>, exchanges: List<AgentToolExchange>) =
                        kotlinx.coroutines.flow.flowOf(ProviderEvent.TextDelta(answer), ProviderEvent.Completed)
                }
            })
            val sample = runner.run(test, true)
            assertEquals(answer, expected, sample.outcome)
        }
    }
}
