package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSpecialistWorkTest {
    private val case = fixture()
    private val limits = GitHubSpecialistWork.Limits(4096, 4000, 512, 384, 3, 1, 10_000)

    @Test fun ultraNotebooksArePrivateAndBoundToTheDispatchedEvidence() = runBlocking {
        val ultra = case.copy(ultra = true)
        val calls = mutableListOf<GitHubSpecialistWork.Request>()
        val result = requireNotNull(
            GitHubSpecialistWork.run(ultra, limits, "worker", "reviewer", { request ->
                calls += request
                response(request)
            }, {})
        )
        val records = result.getValue("agent_notebooks").jsonArray.map { it.jsonObject }
        assertEquals(3, records.map { it.getValue("agent_id") }.distinct().size)
        for ((index, request) in calls.withIndex()) {
            val record = records[index]
            val packet = Json.parseToJsonElement(request.prompt).jsonObject
            assertEquals(record.getValue("agent_id"), packet.getValue("agent_id"))
            assertEquals(3, record.getValue("tasks").jsonArray.size)
            assertEquals(request.sourceIds, record.getValue("source_ids").jsonArray.map { it.jsonPrimitive.content }.toSet())
            assertFalse("agent_notebooks" in packet)
        }
        assertFalse("agent_notebooks" in GitHubSpecialistWork.synthesisAdvice(result))
        assertFalse("agent_notebooks" in GitHubSpecialistWork.diagnostic(result))
        assertNull(GitHubSpecialistWork.reusable(result, case))
        assertEquals(result, GitHubSpecialistWork.reusable(result, ultra))
    }

    @Test fun samePinnedCaseGainsTwoEvidenceDomainsWithoutDuplicateReadsOrUnboundedTokens() = runBlocking {
        suspend fun execute(strategy: GitHubSpecialistWork.Strategy): Pair<JsonObject, List<GitHubSpecialistWork.Request>> {
            val calls = mutableListOf<GitHubSpecialistWork.Request>()
            val result = GitHubSpecialistWork.run(case, limits, "approved-worker", "independent-verifier", { request ->
                calls += request
                response(request)
            }, {}, strategy)
            return requireNotNull(result) to calls
        }
        val (baseline, baselineCalls) = execute(GitHubSpecialistWork.Strategy.SINGLE_WORKER_BASELINE)
        val (specialists, specialistCalls) = execute(GitHubSpecialistWork.Strategy.SPECIALISTS)
        assertEquals(case.id, baseline.getValue("case_id").jsonPrimitive.content)
        assertEquals(baseline["case_id"], specialists["case_id"])
        assertEquals(1, baseline.getValue("metrics").jsonObject.getValue("supported_domains").jsonPrimitive.int)
        assertEquals(2, specialists.getValue("metrics").jsonObject.getValue("supported_domains").jsonPrimitive.int)
        assertEquals(2, baselineCalls.size)
        assertEquals(listOf(GitHubSpecialistWork.INCIDENT_ROLE, GitHubSpecialistWork.SOURCE_ROLE, GitHubSpecialistWork.VERIFIER_ROLE), specialistCalls.map { it.role })
        for ((review, calls) in listOf(baseline to baselineCalls, specialists to specialistCalls)) {
            val metrics = review.getValue("metrics").jsonObject
            assertEquals(JsonPrimitive(0), metrics["source_fetches"])
            assertEquals(JsonPrimitive(0), metrics["duplicate_worker_sources"])
            assertTrue(calls.sumOf { it.inputTokens } <= limits.inputTokens)
            assertTrue(calls.sumOf { it.outputTokens } <= limits.workerOutputTokens + limits.verifierOutputTokens)
            assertTrue(calls.all { it.prompt.length <= limits.inputCharactersPerRequest })
            assertEquals(JsonPrimitive(false), review["completion_verified"])
            assertEquals(JsonPrimitive(false), review["execution_authority"])
            assertFalse(calls.any { "unrelated historical conversation" in it.prompt })
        }
        val workers = specialistCalls.filter { it.role != GitHubSpecialistWork.VERIFIER_ROLE }
        assertTrue(workers[0].sourceIds.intersect(workers[1].sourceIds).isEmpty())
        assertEquals(workers.flatMap { it.sourceIds }.toSet(), specialistCalls.last().sourceIds)
    }

    @Test fun adaptivePlanningRetainsIndependentVerificationWhenOnlyTwoCallsFit() = runBlocking {
        val calls = mutableListOf<GitHubSpecialistWork.Request>()
        val reservations = mutableListOf<Int>()
        val adaptiveCase = case.copy(taskExcerpt = "Inspect pinnedCursor readPage")
        val limited = limits.copy(calls = 2)
        val result = requireNotNull(
            GitHubSpecialistWork.run(
                adaptiveCase,
                limited,
                "worker",
                "verifier",
                generate = { request ->
                    calls += request
                    response(request)
                },
                validate = {},
                strategy = GitHubSpecialistWork.Strategy.ADAPTIVE_SPECIALISTS,
                admit = {
                    reservations += it
                    true
                }
            )
        )
        assertEquals(listOf(1), reservations)
        assertEquals(listOf(GitHubSpecialistWork.SOURCE_ROLE, GitHubSpecialistWork.VERIFIER_ROLE), calls.map { it.role })
        assertTrue(calls.sumOf { it.inputTokens } <= limited.inputTokens)
        assertTrue(calls.sumOf { it.outputTokens } <= limited.workerOutputTokens + limited.verifierOutputTokens)
        val metrics = result.getValue("metrics").jsonObject
        assertEquals(JsonPrimitive(2), metrics["eligible_worker_domains"])
        assertEquals(JsonPrimitive(1), metrics["worker_domains_omitted_for_capacity"])
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        val domains = result.getValue("advisory_coverage").jsonObject.getValue("domains").jsonArray
        assertEquals(2, domains.size)
        assertTrue(domains.any { it.jsonObject["sources_without_supported_advice"] == JsonPrimitive(1) })
        assertEquals(result, GitHubSpecialistWork.reusable(result, adaptiveCase))
    }

    @Test fun adaptivePlanningNeverRenewsAnAlreadyRejectedAdmission() = runBlocking {
        var admissions = 0
        val result = GitHubSpecialistWork.run(
            case,
            limits,
            "worker",
            "verifier",
            generate = { error("No generation after rejected reservation") },
            validate = {},
            strategy = GitHubSpecialistWork.Strategy.ADAPTIVE_SPECIALISTS,
            admit = {
                admissions++
                false
            }
        )
        assertNull(result)
        assertEquals(1, admissions)
        val insufficient = GitHubSpecialistWork.run(
            case,
            limits.copy(calls = 1),
            "worker",
            "verifier",
            generate = { error("Verifier reservation cannot fit") },
            validate = {},
            strategy = GitHubSpecialistWork.Strategy.ADAPTIVE_SPECIALISTS,
            admit = { error("Impossible plan must not reserve capacity") }
        )
        assertNull(insufficient)
    }

    @Test fun malformedSourcesQuotesAndRevisionClaimsCannotReachTheVerifier() = runBlocking {
        for (change in listOf("source_id" to "f".repeat(64), "revision" to "b".repeat(40), "quote" to "The tests all passed")) {
            val roles = mutableListOf<String>()
            val result = GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                roles += request.role
                val original = Json.parseToJsonElement(response(request)).jsonObject
                val claim = original.getValue("claim").jsonObject
                JsonObject(original + ("claim" to JsonObject(claim + (change.first to JsonPrimitive(change.second))))).toString()
            }, {})
            assertNull(result)
            assertEquals(2, roles.size)
            assertFalse(GitHubSpecialistWork.VERIFIER_ROLE in roles)
        }
    }

    @Test fun oversizedWorkerAndVerifierResponsesAreRejectedBeforeParsing() = runBlocking {
        for (oversized in listOf("x".repeat(2_000_000), "界".repeat(1000))) {
            for (rejectVerifier in listOf(false, true)) {
                val roles = mutableListOf<String>()
                val result = GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                    roles += request.role
                    if ((request.role == GitHubSpecialistWork.VERIFIER_ROLE) == rejectVerifier) oversized else response(request)
                }, {})
                assertNull(result)
                assertEquals(rejectVerifier, GitHubSpecialistWork.VERIFIER_ROLE in roles)
            }
        }
    }

    @Test fun anIndependentVerifierCanRejectEveryInterpretationWithoutPublishingItAsProof() = runBlocking {
        val result = requireNotNull(
            GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                response(request, verifierVerdict = "CONTRADICTED")
            }, {})
        )
        assertTrue(result.getValue("claims").jsonArray.isEmpty())
        assertEquals(2, result.getValue("challenges").jsonArray.size)
        assertEquals(JsonPrimitive(0), result.getValue("metrics").jsonObject["supported_domains"])
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        val invalid = GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
            if (request.role == GitHubSpecialistWork.VERIFIER_ROLE) """{"decisions":[]}""" else response(request)
        }, {})
        assertNull(invalid)
    }

    @Test fun independentIdentityAndLiveAuthorityAreRequiredBeforeEveryDispatch() = runBlocking {
        var calls = 0
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking {
                GitHubSpecialistWork.run(case, limits, "same", "same", {
                    calls++
                    response(it)
                }, {})
            }
        }
        assertEquals(0, calls)
        assertTrue(
            runCatching {
                GitHubSpecialistWork.run(case, limits, "worker", "verifier", {
                    calls++
                    response(it)
                }, { error("permission revoked") })
            }.isFailure
        )
        assertEquals(0, calls)
        var current = true
        val roles = mutableListOf<String>()
        assertTrue(
            runCatching {
                GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                    roles += request.role
                    current = false
                    response(request)
                }, { check(current) { "source revision changed" } })
            }.isFailure
        )
        assertFalse(GitHubSpecialistWork.VERIFIER_ROLE in roles)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun exhaustedAggregateBudgetsAndTimeoutCannotRenewWorkerAttempts() = runTest(UnconfinedTestDispatcher()) {
        var calls = 0
        for (limited in listOf(limits.copy(calls = 2), limits.copy(inputTokens = 256), limits.copy(workerOutputTokens = 128), limits.copy(inputCharactersPerRequest = 100))) {
            assertNull(
                GitHubSpecialistWork.run(case, limited, "worker", "verifier", {
                    calls++
                    response(it)
                }, {})
            )
        }
        assertEquals(0, calls)
        val roles = mutableListOf<String>()
        val result = GitHubSpecialistWork.run(case, limits.copy(runtimeMillis = 20), "worker", "verifier", { request ->
            calls++
            roles += request.role
            awaitCancellation()
        }, {})
        assertNull(result)
        assertEquals(1, calls)
        assertEquals(listOf(GitHubSpecialistWork.INCIDENT_ROLE), roles)
        assertEquals(20L, testScheduler.currentTime)
    }

    @Test fun slowSpecialistCannotConsumeTheReservedVerifierWindow() = runTest {
        val roles = mutableListOf<String>()
        val result = requireNotNull(
            GitHubSpecialistWork.run(case, limits.copy(runtimeMillis = 9_000, concurrentWorkers = 2), "worker", "verifier", { request ->
                roles += request.role
                when (request.role) {
                    GitHubSpecialistWork.INCIDENT_ROLE -> awaitCancellation()
                    GitHubSpecialistWork.SOURCE_ROLE -> delay(100)
                    GitHubSpecialistWork.VERIFIER_ROLE -> {
                        assertEquals(6_000L, testScheduler.currentTime)
                        assertEquals(1, request.sourceIds.size)
                        delay(500)
                    }
                }
                response(request)
            }, {})
        )
        assertEquals(6_500L, testScheduler.currentTime)
        assertEquals(3, roles.size)
        assertEquals(GitHubSpecialistWork.VERIFIER_ROLE, roles.last())
        assertEquals(1, result.getValue("claims").jsonArray.size)
        val metrics = result.getValue("metrics").jsonObject
        assertEquals(JsonPrimitive(true), metrics["worker_phase_timed_out"])
        assertEquals(JsonPrimitive(1), metrics["valid_worker_packets"])
        assertEquals(JsonPrimitive(1), metrics["worker_packages_without_valid_packet"])
        assertEquals(JsonPrimitive(3_000), metrics["verifier_time_reserve_ms"])
        assertEquals(JsonPrimitive(false), result["completion_verified"])
        assertEquals(result, GitHubSpecialistWork.reusable(result, case))
    }

    @Test fun expiredWorkerWindowNeverDispatchesQueuedWorkersOrUnverifiedAdvice() = runTest {
        val roles = mutableListOf<String>()
        val result = GitHubSpecialistWork.run(case, limits.copy(runtimeMillis = 9_000, concurrentWorkers = 1), "worker", "verifier", { request ->
            roles += request.role
            awaitCancellation()
        }, {})
        assertNull(result)
        assertEquals(listOf(GitHubSpecialistWork.INCIDENT_ROLE), roles)
        assertEquals(6_000L, testScheduler.currentTime)
    }

    @Test fun partialWorkerSuccessStillRequiresIndependentVerification() = runTest {
        val roles = mutableListOf<String>()
        val result = GitHubSpecialistWork.run(case, limits.copy(runtimeMillis = 9_000, concurrentWorkers = 2), "worker", "verifier", { request ->
            roles += request.role
            when (request.role) {
                GitHubSpecialistWork.INCIDENT_ROLE, GitHubSpecialistWork.VERIFIER_ROLE -> awaitCancellation()
            }
            response(request)
        }, {})
        assertNull(result)
        assertEquals(GitHubSpecialistWork.VERIFIER_ROLE, roles.last())
        assertEquals(9_000L, testScheduler.currentTime)
    }

    @Test fun cancellationDuringValidationCannotDispatchWorkersOrVerifier() = runTest {
        for (cancelAt in listOf(2, 6)) {
            var validations = 0
            val roles = mutableListOf<String>()
            val execution = launch {
                val ownerContext = currentCoroutineContext()
                GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                    roles += request.role
                    response(request)
                }, {
                    if (++validations == cancelAt) ownerContext.cancel()
                })
            }
            execution.join()
            assertTrue(execution.isCancelled)
            assertEquals(
                if (cancelAt == 2) emptyList() else listOf(GitHubSpecialistWork.INCIDENT_ROLE, GitHubSpecialistWork.SOURCE_ROLE),
                roles
            )
        }
    }

    @Test fun configuredConcurrencyBoundsWorkersAndVerificationRunsAfterTheySettle() = runBlocking {
        for (parallel in listOf(1, 2)) {
            val active = AtomicInteger()
            val maximum = AtomicInteger()
            val started = CompletableDeferred<Unit>()
            val result = GitHubSpecialistWork.run(case, limits.copy(concurrentWorkers = parallel), "worker", "verifier", { request ->
                if (request.role == GitHubSpecialistWork.VERIFIER_ROLE) {
                    assertEquals(0, active.get())
                } else {
                    val count = active.incrementAndGet()
                    maximum.accumulateAndGet(count) { previous, value -> maxOf(previous, value) }
                    if (count == parallel) started.complete(Unit)
                    started.await()
                    delay(5)
                    active.decrementAndGet()
                }
                response(request)
            }, {})
            assertTrue(result != null)
            assertEquals(parallel, maximum.get())
        }
    }

    @Test fun missingSpecialistCoverageRemainsExplicitInSynthesisAndRestoredAdvice() = runBlocking {
        val result = requireNotNull(
            GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                if (request.role == GitHubSpecialistWork.INCIDENT_ROLE) "{}" else response(request)
            }, {})
        )
        val coverage = result.getValue("advisory_coverage").jsonObject
        val domains = coverage.getValue("domains").jsonArray.map { it.jsonObject }.associateBy { it.getValue("domain").jsonPrimitive.content }
        assertEquals(JsonPrimitive(1), domains.getValue("INCIDENT")["sources_without_supported_advice"])
        assertEquals(JsonPrimitive(0), domains.getValue("INCIDENT")["sources_with_supported_advice"])
        assertEquals(JsonPrimitive(1), domains.getValue("SOURCE")["sources_with_supported_advice"])
        assertEquals(JsonPrimitive(0), domains.getValue("SOURCE")["sources_without_supported_advice"])
        assertEquals(JsonPrimitive(false), coverage["task_coverage_verified"])
        assertEquals(coverage, GitHubSpecialistWork.synthesisAdvice(result)["advisory_coverage"])
        assertEquals(coverage, GitHubSpecialistWork.diagnostic(result)["advisory_coverage"])
        assertEquals(result, GitHubSpecialistWork.reusable(result, case))
        assertEquals(result, GitHubSpecialistWork.reusable(JsonObject(result - "advisory_coverage"), case))
        val falseCoverage = JsonObject(coverage + ("task_coverage_verified" to JsonPrimitive(true)))
        assertNull(GitHubSpecialistWork.reusable(JsonObject(result + ("advisory_coverage" to falseCoverage)), case))
    }

    @Test fun rejectedSpecialistClaimsDoNotCountAsCoveredSourceObservations() = runBlocking {
        val result = requireNotNull(
            GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                response(request, verifierVerdict = "CONTRADICTED")
            }, {})
        )
        assertTrue(result.getValue("claims").jsonArray.isEmpty())
        val domains = result.getValue("advisory_coverage").jsonObject.getValue("domains").jsonArray
        assertTrue(
            domains.all {
                val row = it.jsonObject
                row["sources_with_supported_advice"] == JsonPrimitive(0) &&
                    row["sources_without_supported_advice"] == row["available_sources"]
            }
        )
    }

    @Test fun restoredAdviceRequiresTheExactSourceSetAndCannotChangeClaimBindings() = runBlocking {
        val result = requireNotNull(GitHubSpecialistWork.run(case, limits, "worker", "verifier", { response(it) }, {}))
        assertEquals(result, GitHubSpecialistWork.reusable(result, case))
        assertNull(GitHubSpecialistWork.reusable(JsonObject(result + ("oversized" to JsonPrimitive("界".repeat(5000)))), case))
        for (changed in listOf(case.copy(epoch = 1), case.copy(taskSha256 = "f".repeat(64)), case.copy(sources = case.sources.map { it.copy(resultSha256 = "e".repeat(64)) }))) {
            assertNull(GitHubSpecialistWork.reusable(result, changed))
        }
        val claims = result.getValue("claims").jsonArray
        val altered = JsonObject(claims.first().jsonObject + ("source_receipt_id" to JsonPrimitive("foreign")))
        assertNull(GitHubSpecialistWork.reusable(JsonObject(result + ("claims" to JsonArray(listOf(altered) + claims.drop(1)))), case))
        assertNull(GitHubSpecialistWork.reusable(JsonObject(result - "challenges"), case))
        assertFalse(GitHubSpecialistWork.synthesisAdvice(result).toString().contains("unrelated historical conversation"))
    }

    @Test fun maximumSourceAndClaimPacketsFitTheDefaultVerifierEnvelopeBeforeWorkersAreAdmitted() = runBlocking {
        val maximum = case.copy(taskExcerpt = "t".repeat(300), sources = case.sources.map { it.copy(receipt = "r".repeat(160), pointer = "/" + "p".repeat(239), excerpt = "x".repeat(500)) })
        val requests = mutableListOf<GitHubSpecialistWork.Request>()
        var admitted = 0
        val result = GitHubSpecialistWork.run(maximum, limits, "worker", "verifier", { request ->
            requests += request
            if (request.role == GitHubSpecialistWork.VERIFIER_ROLE) {
                response(request)
            } else {
                val source = Json.parseToJsonElement(request.prompt).jsonObject.getValue("sources").jsonArray.first().jsonObject
                buildJsonObject {
                    put(
                        "claim",
                        buildJsonObject {
                            put("source_id", source.getValue("source_id"))
                            put("revision", source.getValue("revision"))
                            put("claim", "\\".repeat(120))
                            put("quote", "x".repeat(80))
                            put("uncertainty", "\\".repeat(60))
                            put("next_action", "\\".repeat(80))
                        }
                    )
                }.toString()
            }
        }, {}, admit = {
            admitted++
            true
        })
        assertTrue(result != null)
        assertEquals(1, admitted)
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.prompt.length <= 4000 })
        assertEquals(2, requireNotNull(result).getValue("claims").jsonArray.size)
        assertTrue(requests.last().sourceIds.containsAll(maximum.sources.map { it.id }))

        var calls = 0
        val escapedSources = maximum.copy(sources = maximum.sources.map { it.copy(excerpt = "\\".repeat(500)) })
        assertNull(
            GitHubSpecialistWork.run(escapedSources, limits, "worker", "verifier", {
                calls++
                response(it)
            }, {}, admit = {
                admitted++
                true
            })
        )
        assertEquals(0, calls)
        assertEquals(1, admitted)
    }

    @Test fun aRefinedAcceptedTaskInvalidatesAdviceBeforeVerificationEvenWhenSourcesStayPinned() = runBlocking {
        var current = case
        val calls = mutableListOf<String>()
        assertTrue(
            runCatching {
                GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                    calls += request.role
                    current = case.copy(taskSha256 = researchHash("Explain only the security impact"))
                    response(request)
                }, { check(current.id == case.id) })
            }.isFailure
        )
        assertEquals(1, calls.size)
        assertFalse(GitHubSpecialistWork.VERIFIER_ROLE in calls)
    }

    @Test fun unicodePacketsReserveUtf8TokensAndEscapedControlFieldsAreRejected() = runBlocking {
        val unicode = case.copy(taskExcerpt = "t".repeat(300), sources = case.sources.map { it.copy(excerpt = "界".repeat(166) + "AB") })
        val requests = mutableListOf<GitHubSpecialistWork.Request>()
        fun maximum(request: GitHubSpecialistWork.Request): String {
            if (request.role == GitHubSpecialistWork.VERIFIER_ROLE) return response(request)
            val source = Json.parseToJsonElement(request.prompt).jsonObject.getValue("sources").jsonArray.first().jsonObject
            return buildJsonObject {
                put(
                    "claim",
                    buildJsonObject {
                        put("source_id", source.getValue("source_id"))
                        put("revision", source.getValue("revision"))
                        put("claim", "界".repeat(120))
                        put("quote", "界".repeat(80))
                        put("uncertainty", "界".repeat(60))
                        put("next_action", "界".repeat(80))
                    }
                )
            }.toString()
        }
        assertTrue(
            GitHubSpecialistWork.run(unicode, limits, "worker", "verifier", {
                requests += it
                maximum(it)
            }, {}) != null
        )
        assertEquals(3, requests.size)
        assertTrue(requests.all { it.prompt.length <= 4000 })
        var admitted = false
        var calls = 0
        assertNull(
            GitHubSpecialistWork.run(unicode, limits.copy(inputTokens = requests.sumOf { it.inputTokens } - 1), "worker", "verifier", {
                calls++
                maximum(it)
            }, {}, admit = {
                admitted = true
                true
            })
        )
        assertFalse(admitted)
        assertEquals(0, calls)
        val roles = mutableListOf<String>()
        assertNull(
            GitHubSpecialistWork.run(case, limits, "worker", "verifier", { request ->
                roles += request.role
                val raw = Json.parseToJsonElement(response(request)).jsonObject
                val invalid = JsonObject(raw.getValue("claim").jsonObject + ("claim" to JsonPrimitive("x" + "\u000b".repeat(119))))
                JsonObject(mapOf("claim" to invalid)).toString()
            }, {})
        )
        assertEquals(2, roles.size)
        assertFalse(GitHubSpecialistWork.VERIFIER_ROLE in roles)
    }

    companion object {
        internal fun fixture(): GitHubSpecialistWork.Case {
            val head = "a".repeat(40)
            return GitHubSpecialistWork.Case(
                "accepted-task",
                "owner/repo",
                head,
                0,
                researchHash("Explain a saved page failure and its source path"),
                "Explain a saved page failure and its source path",
                listOf(
                    GitHubSpecialistWork.Source("incident", "1".repeat(64), head, "/@receipt", "READ_DEADLINE: the saved page was not delivered.", GitHubSpecialistWork.Domain.INCIDENT, 1000),
                    GitHubSpecialistWork.Source("source", "2".repeat(64), head, "/items/0/content#L42-L43", "fun readPage() = pinnedCursor.read()\n// Verified range needed before synthesis.", GitHubSpecialistWork.Domain.SOURCE, 1000)
                )
            )
        }

        internal fun response(request: GitHubSpecialistWork.Request, verifierVerdict: String = "SUPPORTED"): String {
            val root = Json.parseToJsonElement(request.prompt).jsonObject
            return if (request.role == GitHubSpecialistWork.VERIFIER_ROLE) {
                buildJsonObject {
                    put(
                        "decisions",
                        JsonArray(
                            root.getValue("claims").jsonArray.map { claim ->
                                buildJsonObject {
                                    put("claim_id", claim.jsonObject.getValue("claim_id"))
                                    put("verdict", verifierVerdict)
                                    put("reason", "The cited observation bounds this interpretation.")
                                }
                            }
                        )
                    )
                }.toString()
            } else {
                val source = root.getValue("sources").jsonArray.first().jsonObject
                buildJsonObject {
                    put(
                        "claim",
                        buildJsonObject {
                            put("source_id", source.getValue("source_id"))
                            put("revision", source.getValue("revision"))
                            put("claim", "The recorded evidence identifies a remaining delivery check.")
                            put("quote", source.getValue("excerpt").jsonPrimitive.content.take(60))
                            put("uncertainty", "This does not prove runtime success.")
                            put("next_action", "Inspect the pinned range and its delivery receipt.")
                        }
                    )
                }.toString()
            }
        }
    }
}
