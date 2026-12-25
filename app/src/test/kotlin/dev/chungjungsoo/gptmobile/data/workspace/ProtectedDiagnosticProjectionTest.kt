package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticRecordChunks
import dev.chungjungsoo.gptmobile.data.diagnostics.JavaHeapWorkDeferred
import dev.chungjungsoo.gptmobile.data.github.GitHubAcceptanceDiagnostics
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtectedDiagnosticProjectionTest {
    @Test fun verifiedEmptyCriterionIndexIsCompleteButAnUnprovenEmptyArrayIsNot() {
        val ledger = buildJsonObject { put("requirements", JsonArray(emptyList())) }
        val indexed = JsonObject(ledger + ("diagnostic_projection" to GitHubAcceptanceDiagnostics.snapshot(ledger)) + ("diagnostic_pages" to JsonArray(emptyList())))
        val empty = requireNotNull(WorkspaceDiagnosticCriteria.from("a".repeat(64), indexed))
        assertNull(empty.omissionReason)
        assertEquals(0, empty.expectedCount)
        assertEquals(JsonPrimitive(true), empty.summary()["complete"])
        val unproven = requireNotNull(WorkspaceDiagnosticCriteria.from("a".repeat(64), JsonObject(indexed - "diagnostic_projection")))
        assertEquals("PROTECTED_CRITERIA_PAGES_INCOMPLETE", unproven.omissionReason)
    }

    @Test(timeout = 10000)
    fun checkpointAboveThirteenHundredKilobytesExportsAll133AuthenticatedCriteriaIndependently() = runBlocking {
        val source = criteriaFixture()
        assertTrue(source.length in 1_300_000..1_500_000)
        val issued = mutableListOf<ByteArray>()
        val omissions = mutableListOf<String>()
        val result = capture(source, issued = issued, omitted = omissions::add)
        assertNull(result.omissionReason)
        val criteria = requireNotNull(result.criteria)
        assertNull(criteria.omissionReason)
        assertEquals(133, criteria.expectedCount)
        assertEquals((1..133).toList(), criteria.rows.map { (it["ordinal"] as JsonPrimitive).intOrNull })
        assertEquals(hash(source), criteria.sourceSha256)
        val records = criteria.records(14, "a".repeat(64)).toList()
        assertEquals(133, records.count { it["kind"] == JsonPrimitive("protected_criterion") })
        assertEquals(133, records.count { it["kind"] == JsonPrimitive("protected_criterion_references") })
        assertEquals(JsonPrimitive(true), records.last().getValue("fields").jsonObject["complete"])
        assertTrue(records.all { it["parent_source_sha256"] == JsonPrimitive(hash(source)) && it["parent_row_id"] == JsonPrimitive(14L) })
        assertTrue(records.all { it.toString().length < 4096 })
        assertFalse(records.toString().contains("private-criterion-canary"))
        assertFalse(result.payload.toString().contains("private-history-canary"))
        assertTrue("PROTECTED_PAYLOAD_BYTE_LIMIT" in omissions)
        assertEquals(JsonPrimitive(false), requireNotNull(result.payload).jsonObject.getValue("diagnostic_partial_payload").jsonObject["complete"])
        assertTrue(issued.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test(timeout = 10000)
    fun everyReferenceAndRecoveryCursorReconstructsAcrossBoundedRecordsWithoutPublishingPrivateTokens() = runBlocking {
        val source = criteriaFixture(count = 137, receiptsPerCriterion = 12, firstCriterionDependencies = 40, recovery = true)
        val result = capture(source)
        val index = requireNotNull(result.criteria)
        val records = index.records(14, "a".repeat(64)).toList()
        assertEquals(137, index.rows.size)
        assertEquals(JsonPrimitive("COMPLETE_WITH_AUTHENTICATED_CONTINUATIONS"), index.summary()["receipt_reference_coverage"])
        assertEquals(JsonPrimitive(true), records.last().getValue("fields").jsonObject["reference_coverage_complete"])
        val pages = records.filter { it["kind"] == JsonPrimitive("protected_criterion_reference_page") }.map { it.getValue("fields").jsonObject }
        val manifests = records.filter { it["kind"] == JsonPrimitive("protected_criterion_references") }.map { it.getValue("fields").jsonObject }
        for (manifest in manifests) {
            for (type in listOf("RECEIPT", "DEPENDENCY")) {
                val retained = pages.filter { it["id_sha256"] == manifest["id_sha256"] && it["reference_type"] == JsonPrimitive(type) }.sortedBy { (it["offset"] as JsonPrimitive).intOrNull }
                val digests = JsonArray(retained.flatMap { it["digests"] as JsonArray })
                val prefix = type.lowercase()
                assertEquals(manifest["${prefix}_count"], JsonPrimitive(digests.size))
                assertEquals(manifest["${prefix}_set_sha256"], JsonPrimitive(hash(digests.toString())))
            }
        }
        val continuation = records.single { it["kind"] == JsonPrimitive("protected_continuation_reference") }
        val parsed = Json.parseToJsonElement(source).jsonObject
        val semantic = semanticRows(parsed, hash(source), continuation)
        val cursor = semantic.single { it["pointer"] == JsonPrimitive("/task_recovery_checkpoint/next_arguments/view_cursor") }
        assertEquals(JsonPrimitive("EXACT_VALUE_REQUIRES_TEXT_CONTINUATION"), cursor["state"])
        assertEquals(JsonPrimitive(hash(parsed.getValue("task_recovery_checkpoint").jsonObject.getValue("next_arguments").jsonObject.getValue("view_cursor").toString())), cursor["value_sha256"])
        assertFalse(semantic.toString().contains("private-cursor-canary"))
        assertEquals(JsonPrimitive(3), semantic.single { it["pointer"] == JsonPrimitive("/task_recovery_checkpoint/next_arguments/page") }["value"])
        // The semantic page retains the oversized scalar's authenticated text
        // continuation; explicitly selecting text still reconstructs every byte.
        val textContinuation = JsonObject(continuation + ("fields" to JsonObject(continuation.getValue("fields").jsonObject - "page_format")))
        var offset = 0
        var valueDigest: String? = null
        val restored = StringBuilder()
        do {
            val page = requireNotNull(WorkspaceDiagnosticReferences.resolvePage(parsed, hash(source), textContinuation, offset, valueDigest))
            val content = (page["content"] as JsonPrimitive).content
            assertTrue(content.length <= 4096)
            assertEquals(JsonPrimitive(hash(content)), page["page_sha256"])
            restored.append(content)
            valueDigest = (page["value_sha256"] as JsonPrimitive).content
            offset = (page["next_offset"] as JsonPrimitive).intOrNull!!
        } while (page["complete"] != JsonPrimitive(true))
        assertEquals(parsed["task_recovery_checkpoint"], Json.parseToJsonElement(restored.toString()))
        assertFalse(records.toString().contains("private-cursor-canary"))
        assertTrue(records.all { it.toString().length < 4096 })
        assertNull(WorkspaceDiagnosticReferences.resolvePage(parsed, "0".repeat(64), continuation))
        assertNull(WorkspaceDiagnosticReferences.resolvePage(JsonObject(parsed + ("task_state" to JsonPrimitive("CHANGED"))), hash(source), continuation))
        val forged = JsonObject(continuation + ("fields" to buildJsonObject { put("source_pointer", "/history/0") }))
        assertNull(WorkspaceDiagnosticReferences.resolvePage(parsed, hash(source), forged))
    }

    @Test(timeout = 10000)
    fun referenceBudgetOverflowKeepsTypedSourceContinuationsInsteadOfACompleteTruncatedPrefix() = runBlocking {
        val source = criteriaFixture(count = 137, receiptsPerCriterion = 40)
        val index = requireNotNull(capture(source).criteria)
        val references = requireNotNull(index.references)
        assertTrue(references.completeFor(index.rows))
        val records = index.records(7, "b".repeat(64)).toList()
        val overflow = records.first { it["kind"] == JsonPrimitive("protected_criterion_references") && it.getValue("fields").jsonObject["availability"] == JsonPrimitive("AUTHENTICATED_SOURCE_CONTINUATION") }
        val restored = requireNotNull(WorkspaceDiagnosticReferences.resolve(Json.parseToJsonElement(source).jsonObject, hash(source), overflow)).jsonObject
        assertEquals(40, (restored["receipt_ids"] as JsonArray).size)
        assertEquals(JsonPrimitive("WORKSPACE_DIAGNOSTIC_CONTINUATION_V1"), overflow.getValue("fields").jsonObject["resolver"])
        assertTrue(references.criteria.sumOf { ((it["receipt_digests"] as? JsonArray)?.toString()?.length ?: 0) } <= WorkspaceDiagnosticReferences.MAXIMUM_CHARACTERS)
        val document = Json.parseToJsonElement(source).jsonObject
        val ledger = document.getValue("acceptance_ledger").jsonObject
        val rows = ledger.getValue("requirements") as JsonArray
        val invalidRows = JsonArray(rows.dropLast(1) + JsonObject(rows.last().jsonObject + ("pending_dependencies" to JsonPrimitive("invalid dependency shape"))))
        val invalid = JsonObject(document + ("acceptance_ledger" to JsonObject(ledger + ("requirements" to invalidRows))))
        val invalidIndex = requireNotNull(capture(invalid.toString()).criteria)
        assertFalse(requireNotNull(invalidIndex.references).completeFor(invalidIndex.rows))
        assertEquals(JsonPrimitive("SOURCE_REFERENCE_SHAPE_INVALID"), invalidIndex.references.criteria.last()["availability"])
        assertTrue(invalidIndex.records(7, "b".repeat(64)).any { it["kind"] == JsonPrimitive("protected_continuation_reference") && it.getValue("fields").jsonObject["source_pointer"] == JsonPrimitive("") })
    }

    @Test(timeout = 10000)
    fun aLargeDependencyArrayIsHashedIncrementallyWithoutLosingItsTail() = runBlocking {
        val source = criteriaFixture(count = 137, receiptsPerCriterion = 12, firstCriterionDependencies = 100, dependencyCharacters = 1024)
        val index = requireNotNull(capture(source).criteria)
        val references = requireNotNull(index.references)
        assertTrue(references.completeFor(index.rows))
        val first = references.criteria.first()
        assertEquals(JsonPrimitive(100), first["dependency_count"])
        assertEquals(100, (first["dependency_digests"] as JsonArray).size)
        val original = Json.parseToJsonElement(source).jsonObject.getValue("acceptance_ledger").jsonObject.getValue("requirements") as JsonArray
        val expected = (original.first().jsonObject.getValue("pending_dependencies") as JsonArray).map { JsonPrimitive(hash("gptmobile.acceptance-dependency.v1:" + (it as JsonPrimitive).content)) }
        assertEquals(JsonArray(expected), first["dependency_digests"])
        val forged = references.copy(criteria = listOf(JsonObject(first + ("dependency_count" to JsonPrimitive(63)))) + references.criteria.drop(1))
        assertFalse(forged.completeFor(index.rows))
    }

    @Test fun activeCredentialsAreRedactedBeforePagingAndChangedPoliciesCannotSpliceRepresentations() {
        val credential = "opaque-configured-credential-with-no-standard-prefix"
        val source = buildJsonObject { put("task_recovery_checkpoint", buildJsonObject { put("note", "x".repeat(4070) + credential + "y".repeat(5000)) }) }
        val sourceHash = hash(source.toString())
        val reference = buildJsonObject {
            put("parent_source_sha256", sourceHash)
            put("fields", buildJsonObject { put("source_pointer", "/task_recovery_checkpoint") })
        }
        val redact = { value: kotlinx.serialization.json.JsonElement -> dev.chungjungsoo.gptmobile.data.diagnostics.redactChatDebugData(value, listOf(credential)) }
        val first = requireNotNull(WorkspaceDiagnosticReferences.resolvePage(source, sourceHash, reference, redact = redact))
        val next = (first["next_offset"] as JsonPrimitive).intOrNull!!
        val valueHash = (first["value_sha256"] as JsonPrimitive).content
        assertEquals(JsonPrimitive(sourceHash), first["parent_source_sha256"])
        assertNull(WorkspaceDiagnosticReferences.resolvePage(source, sourceHash, reference, next, valueHash))
        assertNull(WorkspaceDiagnosticReferences.resolvePage(source, sourceHash, reference, next, redact = redact))
        val pages = mutableListOf(first)
        while (pages.last()["complete"] != JsonPrimitive(true)) {
            val start = (pages.last()["next_offset"] as JsonPrimitive).intOrNull!!
            pages += requireNotNull(WorkspaceDiagnosticReferences.resolvePage(source, sourceHash, reference, start, valueHash, redact))
        }
        val reconstructed = pages.joinToString("") { (it["content"] as JsonPrimitive).content }
        assertFalse(reconstructed.contains(credential))
        assertTrue(reconstructed.contains("[redacted]"))
        assertEquals(valueHash, hash(reconstructed))
        assertEquals(redact(source.getValue("task_recovery_checkpoint")), Json.parseToJsonElement(reconstructed))
    }

    @Test(timeout = 10000)
    fun indexAndRecoveryRootLimitsAlwaysRetainOneGenericSourceContinuation() = runBlocking {
        val sourceObject = Json.parseToJsonElement(criteriaFixture(count = 333, receiptsPerCriterion = 12)).jsonObject
        val roots = (0..256).associate { index ->
            val suffix = "${'a' + index / 26}${'a' + index % 26}"
            "recovery_$suffix" to buildJsonObject { put("next_page", index + 1) }
        }
        val parsed = JsonObject(sourceObject + roots + ("unrelated_private_root" to JsonPrimitive("unrelated-private-canary")))
        val source = parsed.toString()
        assertTrue(source.length in 1_300_000..1_500_000)
        val index = requireNotNull(capture(source).criteria)
        assertTrue(index.omissionReason != null)
        assertFalse(requireNotNull(index.references).sourceComplete)
        val records = index.records(14, "a".repeat(64)).toList()
        val root = records.single { it["kind"] == JsonPrimitive("protected_continuation_reference") && it.getValue("fields").jsonObject["source_pointer"] == JsonPrimitive("") }
        assertEquals(JsonPrimitive("ROOT_SOURCE_CONTINUATION"), index.summary()["recovery_cursor_coverage"])
        val diagnostic = requireNotNull(WorkspaceDiagnosticReferences.resolve(parsed, hash(source), root)).jsonObject
        assertFalse(diagnostic.toString().contains("private-history-canary"))
        assertFalse(diagnostic.toString().contains("private-criterion-canary"))
        assertFalse(diagnostic.toString().contains("unrelated-private-canary"))
        val criteria = diagnostic.getValue("acceptance_ledger").jsonObject.getValue("requirements") as JsonArray
        assertEquals(333, criteria.size)
        assertEquals(JsonPrimitive("criterion-332"), criteria.last().jsonObject["id"])
        assertEquals(12, (criteria.last().jsonObject["receipt_ids"] as JsonArray).size)
        val rows = semanticRows(parsed, hash(source), root).associateBy { (it.getValue("pointer") as JsonPrimitive).content }
        for ((ordinal, criterion) in criteria.withIndex()) {
            val row = requireNotNull(rows["/acceptance_ledger/requirements/$ordinal"])
            assertEquals(JsonPrimitive("EXACT_VALUE"), row["state"])
            assertEquals(criterion, row["value"])
        }
        for ((name, value) in roots) {
            val row = requireNotNull(rows["/$name"])
            assertEquals(JsonPrimitive("EXACT_VALUE"), row["state"])
            assertEquals(value, row["value"])
        }
        assertFalse(rows.toString().contains("private-history-canary"))
        assertFalse(rows.toString().contains("private-criterion-canary"))
        assertFalse(rows.toString().contains("unrelated-private-canary"))
        assertNull(WorkspaceDiagnosticReferences.resolvePage(JsonObject(parsed - "recovery_jw"), hash(source), root))
    }

    @Test(timeout = 10000)
    fun forgedOrMissingPagesNeverBecomeACompleteCompactIndex() = runBlocking {
        for ((source, reason) in listOf(
            criteriaFixture { pages -> pages.dropLast(1) } to "PROTECTED_CRITERIA_PAGES_INCOMPLETE",
            criteriaFixture { pages -> pages.mapIndexed { index, page -> if (index == 0) JsonObject(page + ("included_sha256" to JsonPrimitive("0".repeat(64)))) else page } } to "PROTECTED_CRITERIA_PAGE_INVALID"
        )) {
            val result = capture(source)
            val index = requireNotNull(result.criteria)
            assertEquals(reason, index.omissionReason)
            assertTrue(index.rows.isEmpty())
            assertEquals(JsonPrimitive(false), index.summary()["complete"])
        }
    }

    @Test(timeout = 10000)
    fun sourceChangeOrRevokedOwnershipCannotPublishAnyDetachedCriteria() = runBlocking {
        val source = criteriaFixture()
        val changed = capture(source.replace("private-history-canary", "changed-history-canary"), expectedDigest = hash(source))
        assertEquals("PROTECTED_DIGEST_MISMATCH", changed.omissionReason)
        assertNull(changed.criteria)
        var checks = 0
        val revoked = capture(source, authorized = { ++checks == 1 })
        assertEquals("PROTECTED_SOURCE_CHANGED", revoked.omissionReason)
        assertNull(revoked.criteria)
    }

    @Test(timeout = 10000)
    fun oversizedCheckpointKeepsBoundedAuthenticatedSummaryWithoutMaterializingItsHistory() = runBlocking {
        val source = fixture()
        val issued = mutableListOf<ByteArray>()
        val omissions = mutableListOf<String>()
        var authorizations = 0
        val result = capture(source, issued = issued, omitted = omissions::add, authorized = {
            authorizations++
            true
        })
        assertNull(result.omissionReason)
        val payload = requireNotNull(result.payload).jsonObject
        assertEquals(JsonPrimitive("BLOCKED"), payload["task_state"])
        assertEquals(JsonPrimitive("REQUIRED_TOOL_CAPABILITY_UNAVAILABLE"), payload["stop_code"])
        assertEquals(JsonPrimitive(0), payload["verified_criteria"])
        assertEquals(JsonPrimitive("[redacted]"), payload.getValue("acceptance_explanation").jsonObject["token"])
        val projection = payload.getValue("diagnostic_partial_payload").jsonObject
        assertEquals(JsonPrimitive(false), projection["complete"])
        assertEquals(JsonPrimitive(source.encodeToByteArray().size), projection["source_bytes"])
        assertEquals(JsonPrimitive(hash(source)), projection["source_sha256"])
        assertEquals(listOf("PROTECTED_PAYLOAD_BYTE_LIMIT"), omissions)
        assertTrue(payload.toString().length < 4096)
        assertFalse(payload.toString().contains("private-history-canary"))
        assertTrue(issued.isNotEmpty())
        assertTrue(issued.all { bytes -> bytes.all { it == 0.toByte() } })
        assertEquals(3, authorizations)
    }

    @Test(timeout = 10000)
    fun changedDigestCannotAuthenticateAnOtherwiseValidCompactSummary() = runBlocking {
        val source = fixture()
        val result = capture(source.replace("BLOCKED", "UNKNOWN"), expectedDigest = hash(source))
        assertEquals("PROTECTED_DIGEST_MISMATCH", result.omissionReason)
        assertNull(result.payload)
    }

    @Test(timeout = 10000)
    fun revokedOwnershipAfterReadingDiscardsTheSummary() = runBlocking {
        var checks = 0
        val result = capture(fixture(), authorized = { ++checks == 1 })
        assertEquals("PROTECTED_SOURCE_CHANGED", result.omissionReason)
        assertNull(result.payload)
    }

    @Test(timeout = 10000)
    fun malformedSkippedHistoryCannotProduceTrustedDiagnosticEvidence() = runBlocking {
        val source = fixture().dropLast(1) + ",\"invalid_history\":[1,]}"
        val result = capture(source)
        assertEquals("PROTECTED_PAYLOAD_INVALID_JSON", result.omissionReason)
        assertNull(result.payload)
    }

    @Test(timeout = 10000)
    fun capacityDeferralInsideStreamingReadRemainsResumableInsteadOfBecomingMissingSource() {
        val issued = mutableListOf<ByteArray>()
        val expected = JavaHeapWorkDeferred()
        val observed = assertThrows(JavaHeapWorkDeferred::class.java) {
            runBlocking {
                capture(fixture(), issued = issued, beforeRead = { if (issued.isNotEmpty()) throw expected })
            }
        }
        // Coroutine stacktrace recovery may copy the exception when JVM assertions
        // are enabled. The typed deferral and its original cause must survive.
        assertEquals(expected.message, observed.message)
        assertTrue(generateSequence<Throwable>(observed) { it.cause }.take(8).any { it === expected })
        assertEquals(1, issued.size)
        assertTrue(issued.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test(timeout = 10000)
    fun capacityDeferralFromTheVaultReadRemainsResumableInsteadOfBecomingStorageFailure() {
        val issued = mutableListOf<ByteArray>()
        val expected = JavaHeapWorkDeferred("Vault read capacity is temporarily unavailable.")
        val observed = assertThrows(JavaHeapWorkDeferred::class.java) {
            runBlocking {
                capture(fixture(), issued = issued, beforeChunkRead = { if (issued.isNotEmpty()) throw expected })
            }
        }
        assertEquals(expected.message, observed.message)
        assertTrue(generateSequence<Throwable>(observed) { it.cause }.take(8).any { it === expected })
        assertEquals(1, issued.size)
        assertTrue(issued.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test(timeout = 10000)
    fun oversizedSingleTokenFailsClosedWithinTheStreamingProjectionBound() = runBlocking {
        val source = fixture().dropLast(1) + ",\"failure_code\":\"" + "x".repeat(70 * 1024) + "\"}"
        val result = capture(source)
        assertEquals("PROTECTED_PAYLOAD_BYTE_LIMIT", result.omissionReason)
        assertNull(result.payload)
    }

    @Test(timeout = 10000)
    fun oversizedSkippedTokenRetainsByteLimitReasonWithoutPublishingAnUnverifiedSummary() = runBlocking {
        val source = buildJsonObject {
            put("failure_code", "conversation_conflict")
            put("large_checklist", "x".repeat(364_489))
        }.toString()
        val issued = mutableListOf<ByteArray>()
        val omissions = mutableListOf<String>()
        var authorizations = 0
        val result = capture(source, issued = issued, omitted = omissions::add, authorized = {
            authorizations++
            true
        })
        assertEquals("PROTECTED_PAYLOAD_BYTE_LIMIT", result.omissionReason)
        assertNull(result.payload)
        assertEquals(0, result.decodedBytes)
        assertEquals(1, authorizations)
        assertTrue(omissions.isEmpty())
        assertTrue(issued.isNotEmpty())
        assertTrue(issued.size < (source.length + 59_999) / 60_000)
        assertTrue(issued.all { bytes -> bytes.all { it == 0.toByte() } })
    }

    @Test(timeout = 10000)
    fun skippedHistoryShapeLimitsRetainTheirResourceClassification() = runBlocking {
        val histories = listOf(
            "[".repeat(25) + "0" + "]".repeat(25) to "NESTED_DIAGNOSTIC_DEPTH_LIMIT",
            List(65_536) { "0" }.joinToString(",", "[", "]") to "DIAGNOSTIC_NODE_LIMIT"
        )
        for ((history, reason) in histories) {
            val source = fixture().dropLast(1) + ",\"bounded_history\":" + history + "}"
            val result = capture(source)
            assertEquals(reason, result.omissionReason)
            assertNull(result.payload)
        }
    }

    private fun semanticRows(source: JsonObject, sourceDigest: String, reference: JsonObject): List<JsonObject> {
        val rows = mutableListOf<JsonObject>()
        var offset = 0
        var valueDigest: String? = null
        do {
            val page = requireNotNull(WorkspaceDiagnosticReferences.resolvePage(source, sourceDigest, reference, offset, valueDigest))
            assertEquals(JsonPrimitive("gptmobile.protected-semantic-page.v1"), page["schema"])
            assertEquals(JsonPrimitive(false), page["execution_authority"])
            assertTrue(page.toString().encodeToByteArray().size <= 16 * 1024)
            val selected = page.getValue("rows") as JsonArray
            assertTrue(selected.size in 1..32)
            assertEquals(JsonPrimitive(hash(selected.toString())), page["page_sha256"])
            val digest = (page.getValue("value_sha256") as JsonPrimitive).content
            if (valueDigest != null) assertEquals(valueDigest, digest)
            valueDigest = digest
            rows += selected.map { it.jsonObject }
            val next = (page.getValue("next_offset") as JsonPrimitive).intOrNull!!
            assertEquals(offset + selected.size, next)
            offset = next
        } while (page["complete"] != JsonPrimitive(true))
        assertEquals(rows.size, rows.map { it["pointer"] }.distinct().size)
        return rows
    }

    private fun fixture() = buildJsonObject {
        put("schema", "github.verification.v1")
        put("task_state", "BLOCKED")
        put("stop_code", "REQUIRED_TOOL_CAPABILITY_UNAVAILABLE")
        put("required_criteria", 1)
        put("verified_criteria", 0)
        put(
            "acceptance_explanation",
            buildJsonObject {
                put("state", "BLOCKED")
                put("token", "sensitive-value")
            }
        )
        put("history", JsonArray(List(5000) { JsonObject(mapOf("raw" to JsonPrimitive("private-history-canary-" + "x".repeat(60)))) }))
    }.toString()

    private fun criteriaFixture(count: Int = 133, receiptsPerCriterion: Int = 1, firstCriterionDependencies: Int = 0, dependencyCharacters: Int = 0, recovery: Boolean = false, changePages: (List<JsonObject>) -> List<JsonObject> = { it }): String {
        val ledger = buildJsonObject {
            put(
                "requirements",
                JsonArray(
                    List(count) { index ->
                        buildJsonObject {
                            put("id", "criterion-$index")
                            put("kind", "REQUIREMENT")
                            put("criterion", "private-criterion-canary-$index")
                            put("state", if (index % 2 == 0) "PASS" else "NOT_TESTED")
                            put("receipt_ids", JsonArray(List(receiptsPerCriterion) { JsonPrimitive("receipt-$index-$it") }))
                            if (index == 0 && firstCriterionDependencies > 0) put("pending_dependencies", JsonArray(List(firstCriterionDependencies) { JsonPrimitive("dependency-$it".padEnd(dependencyCharacters, 'x')) }))
                        }
                    }
                )
            )
        }
        val indexed = JsonObject(ledger + ("diagnostic_projection" to GitHubAcceptanceDiagnostics.snapshot(ledger)) + ("diagnostic_pages" to JsonArray(changePages(GitHubAcceptanceDiagnostics.pages(ledger)))))
        val padding = (1_340_000 - indexed.toString().length).coerceAtLeast(0) / 1000
        return buildJsonObject {
            put("task_state", "BLOCKED")
            put("acceptance_ledger", indexed)
            if (recovery) {
                put(
                    "task_recovery_checkpoint",
                    buildJsonObject {
                        put(
                            "next_arguments",
                            buildJsonObject {
                                put("view_cursor", "private-cursor-canary" + "x".repeat(9000))
                                put("page", 3)
                                put("pageSize", 4)
                            }
                        )
                    }
                )
            }
            put("history", JsonArray(List(padding) { JsonPrimitive("private-history-canary" + "x".repeat(978)) }))
        }.toString()
    }

    private suspend fun capture(
        source: String,
        expectedDigest: String = hash(source),
        issued: MutableList<ByteArray> = mutableListOf(),
        omitted: (String) -> Unit = {},
        authorized: suspend () -> Boolean = { true },
        beforeRead: suspend () -> Unit = {},
        beforeChunkRead: suspend () -> Unit = {}
    ): WorkspaceDiagnosticPayload {
        val bytes = source.encodeToByteArray()
        val chunks = bytes.indices.step(60_000).mapIndexed { index, offset ->
            "workspace-memory-7-$index" to bytes.copyOfRange(offset, minOf(bytes.size, offset + 60_000))
        }.toMap()
        return try {
            readWorkspaceDiagnosticPayload(
                7,
                buildJsonObject {
                    put("protectedChunks", JsonArray(chunks.keys.map(::JsonPrimitive)))
                    put("digest", expectedDigest)
                },
                256 * 1024,
                beforeRead,
                authorized,
                { chunks.getValue(it).size + 38L },
                {
                    beforeChunkRead()
                    chunks.getValue(it).copyOf().also(issued::add)
                },
                omitted,
                compactOnOversize = true
            )
        } finally {
            bytes.fill(0)
            chunks.values.forEach { it.fill(0) }
        }
    }

    private fun hash(value: String) = DiagnosticRecordChunks.hex(MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()))
}
