package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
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

class GatewayWorkspaceObservationTest {
    private val fixture = WorkspaceObservationFixture
    private val owner = fixture.owner()
    private val board = fixture.board(owner)

    @Test fun restartRestoresEncryptedGraphWithoutCurrentProgressOrActions() = runBlocking {
        val directory = Files.createTempDirectory("workspace-history-test")
        val path = directory.resolve("observation.aead")
        val key = SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "AES")
        fun journal() = GatewayWorkspaceObservationJournal(
            load = {
                if (!Files.exists(path)) {
                    null
                } else {
                    val bytes = Files.readAllBytes(path)
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes.copyOfRange(0, 12)))
                    Json.parseToJsonElement(cipher.doFinal(bytes.copyOfRange(12, bytes.size)).decodeToString()).jsonObject
                }
            },
            save = { _, _, value ->
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.ENCRYPT_MODE, key)
                Files.write(path, cipher.iv + cipher.doFinal(value.toString().encodeToByteArray()))
                true
            },
            now = { 1234L }
        )
        try {
            assertTrue(journal().retain(owner, board))
            assertFalse(Files.readAllBytes(path).decodeToString().contains(owner.objective))
            val restored = requireNotNull(journal().read(owner, board.headSha, board.revision))
            assertEquals(listOf("first", "second"), fixture.nodes(restored).map { it.workspaceText("id") })
            assertEquals(listOf("first"), fixture.nodes(restored)[1].workspaceStrings("depends_on"))
            assertEquals(listOf("R2"), fixture.nodes(restored)[1].workspaceStrings("requirement_ids"))
            assertEquals(1234L, restored.historicalObservation?.observedAtMillis)
            assertTrue(restored.historicalObservation?.graphComplete == true)
            assertEquals(owner.accepted.map { it.workspaceText("id") }, restored.requirements.map { it.workspaceText("id") })
            assertFalse(restored.toString().contains("live-only-receipt"))
            assertFalse(restored.toString().contains("RELEASED"))
            assertTrue(restored.workers.isEmpty() && restored.commands.isEmpty() && restored.environment.isEmpty() && restored.availableActions.isEmpty())
            assertTrue(fixture.nodes(restored).all { !it.workspaceFlag("ready") && it.workspaceStrings("receipt_ids").isEmpty() && it.workspaceText("state") == "HISTORICAL_UNVERIFIED" })
        } finally {
            Files.deleteIfExists(path)
            Files.deleteIfExists(directory)
        }
    }

    @Test fun everyOwnerIdentityAndAcceptedDefinitionMustStillMatch() {
        val payload = GatewayWorkspaceObservation.capture(owner, board, 1234)
        val changed = listOf(
            owner.copy(chatId = 2), owner.copy(requestId = "other-request"), owner.copy(profileUid = "other-profile"),
            owner.copy(endpoint = "http://other/v1"), owner.copy(gatewayId = "other-gateway"), owner.copy(principalId = "other-principal"),
            owner.copy(jobId = "other-job"), owner.copy(repository = "other/repo"), owner.copy(branch = "other"),
            owner.copy(requestIdentity = "b".repeat(64)), owner.copy(configurationRevision = "c".repeat(64)),
            owner.copy(accepted = owner.accepted.map { it + ("checks" to JsonArray(listOf(JsonPrimitive("different check")))) }.map(::JsonObject))
        )
        changed.forEach { assertNull(it.toString(), GatewayWorkspaceObservation.restore(it, payload, board.headSha, board.revision)) }
        assertNull(GatewayWorkspaceObservation.restore(owner, JsonObject(payload - "owner"), board.headSha, board.revision))
        assertEquals(owner.reference, owner.copy(configurationRevision = "d".repeat(64)).reference)
        assertFalse(owner.reference.contains(owner.principalId))
    }

    @Test fun staleSourceAndRevisionAreHistoricalWithoutCurrentActionAuthority() {
        val payload = GatewayWorkspaceObservation.capture(owner, board, 1234)
        val restored = requireNotNull(GatewayWorkspaceObservation.restore(owner, payload, "b".repeat(40), board.revision + 1))
        assertFalse(restored.historicalObservation!!.sourceMatchesSavedJob)
        assertFalse(restored.historicalObservation!!.revisionMatchesSavedJob)
        val copied = restored.copy(availableActions = listOf("worker_wave", "review_draft"))
        assertFalse(copied.canRun("worker_wave"))
        assertFalse(copied.canRunWithUnresolvedCommands(fixture.binding(), "review_draft"))
        assertTrue(runCatching { copied.requireBinding(fixture.binding()) }.isFailure)
        val encoded = Json.encodeToString(restored)
        assertFalse(encoded.contains("historicalObservation"))
        assertFalse(encoded.contains("observationRetained"))
        val decoded = Json.decodeFromString<GatewayAgentWorkspace>(encoded)
        assertTrue(decoded.availableActions.isEmpty())
        assertEquals("HISTORICAL", decoded.state)
        assertFalse(decoded.copy(availableActions = listOf("worker_wave")).canRun("worker_wave"))
        assertTrue(runCatching { decoded.requireBinding(fixture.binding()) }.isFailure)
    }

    @Test fun maximumTopologyAndAcceptanceIdentitySurviveTheDetailBudget() {
        val accepted = (0 until 256).map { index -> fixture.requirement("R$index", if (index == 0) emptyList() else listOf("R${index - 1}"), large = true) }
        val maximumOwner = fixture.owner(accepted)
        val rows = (0 until 80).map { index ->
            fixture.node(
                "node$index",
                if (index == 0) emptyList() else (0 until index).map { "node$it" },
                (index until 256 step 80).map { "R$it" },
                List(60) { "src/$index/$it/" + "x".repeat(3000) }
            )
        }
        val maximum = fixture.board(maximumOwner, rows)
        val payload = GatewayWorkspaceObservation.capture(maximumOwner, maximum, 1234)
        assertTrue(payload.toString().encodeToByteArray().size <= GatewayWorkspaceObservation.MAX_BYTES)
        val restored = requireNotNull(GatewayWorkspaceObservation.restore(maximumOwner, payload, maximum.headSha, maximum.revision))
        assertTrue(restored.historicalObservation!!.graphComplete)
        assertFalse(restored.historicalObservation!!.detailsComplete)
        assertEquals(256, restored.requirements.size)
        assertEquals(80, fixture.nodes(restored).size)
        assertEquals(79, fixture.nodes(restored).last().workspaceStrings("depends_on").size)
        assertEquals(listOf("R254"), restored.requirements.last().workspaceStrings("depends_on"))
        assertEquals(GatewayWorkspaceObservation.digest(accepted.last()), restored.requirements.last().workspaceText("definition_sha256"))
        assertTrue(fixture.nodes(restored).any { (it.workspaceCount("omitted_paths") ?: 0) > 0 })
        assertTrue(restored.requirements.any { !it.workspaceFlag("details_complete") })
    }

    @Test fun upstreamOmissionsAndUnplannedTasksRemainExplicitlyIncomplete() {
        val partial = board.copy(
            taskPlan = buildJsonObject {
                put("state", "CURRENT")
                put("head_sha", board.headSha)
                put("total", 2)
                put("omitted_items", 2)
                put("items", JsonArray(emptyList()))
            },
            projection = buildJsonObject { put("complete", false) }
        )
        val restored = requireNotNull(GatewayWorkspaceObservation.restore(owner, GatewayWorkspaceObservation.capture(owner, partial, 1234), board.headSha, board.revision))
        assertFalse(restored.historicalObservation!!.graphComplete)
        assertEquals(0, restored.historicalObservation!!.shownTasks)
        assertEquals(2, restored.historicalObservation!!.taskCount)
        assertTrue("UPSTREAM_PROJECTION_INCOMPLETE" in restored.historicalObservation!!.reasons)
        assertEquals(2, restored.requirements.size)
        val unplanned = board.copy(
            taskPlan = buildJsonObject {
                put("state", "NOT_PLANNED")
                put("items", JsonArray(emptyList()))
                put("total", 0)
            }
        )
        val none = requireNotNull(GatewayWorkspaceObservation.restore(owner, GatewayWorkspaceObservation.capture(owner, unplanned, 1234), board.headSha, board.revision))
        assertFalse(none.historicalObservation!!.graphComplete)
        assertTrue("PLAN_NOT_AVAILABLE" in none.historicalObservation!!.reasons)
    }

    @Test fun stalePlanHeadAndObjectiveExcerptAreNeverPresentedAsCompleteDetails() {
        val longObjective = "x".repeat(10_000)
        val stale = board.copy(objective = longObjective, taskPlan = JsonObject(board.taskPlan + ("head_sha" to JsonPrimitive("b".repeat(40)))))
        val restored = requireNotNull(GatewayWorkspaceObservation.restore(owner, GatewayWorkspaceObservation.capture(owner, stale, 1234), board.headSha, board.revision))
        assertEquals(8_192, restored.objective.length)
        assertFalse(restored.historicalObservation!!.detailsComplete)
        assertTrue(restored.historicalObservation!!.reasons.containsAll(listOf("PLAN_WAS_STALE", "OBJECTIVE_EXCERPT")))
        assertEquals("b".repeat(40), restored.taskPlan.workspaceText("head_sha"))
    }

    @Test fun cyclesDanglingEdgesMalformedIndicesAndOversizedEnvelopesAreRejected() {
        val cycle = fixture.board(owner, listOf(fixture.node("first", listOf("second"), listOf("R1")), fixture.node("second", listOf("first"), listOf("R2"))))
        assertTrue(runCatching { GatewayWorkspaceObservation.capture(owner, cycle, 1234) }.isFailure)
        val dangling = fixture.board(owner, listOf(fixture.node("first", listOf("missing"), listOf("R1"))))
        assertTrue(runCatching { GatewayWorkspaceObservation.capture(owner, dangling, 1234) }.isFailure)
        val malformed = fixture.board(owner, listOf(JsonObject(fixture.node("first", emptyList(), listOf("R1", "R2")) + ("depends_on" to JsonPrimitive("second")))))
        assertTrue(runCatching { GatewayWorkspaceObservation.capture(owner, malformed, 1234) }.isFailure)
        val payload = GatewayWorkspaceObservation.capture(owner, board, 1234)
        for (invalid in listOf(JsonPrimitive(-1), JsonPrimitive(999), JsonPrimitive("0"))) {
            val nodes = (payload.getValue("nodes") as JsonArray).map { JsonObject(it.jsonObject + ("dependency_indices" to JsonArray(listOf(invalid)))) }
            assertNull(GatewayWorkspaceObservation.restore(owner, JsonObject(payload + ("nodes" to JsonArray(nodes))), board.headSha, board.revision))
        }
        assertNull(GatewayWorkspaceObservation.restore(owner, JsonObject(payload + ("unbounded" to JsonPrimitive("x".repeat(GatewayWorkspaceObservation.MAX_BYTES)))), board.headSha, board.revision))
        assertNull(GatewayWorkspaceObservation.restore(owner, JsonObject(payload + ("execution_authority" to JsonPrimitive(true))), board.headSha, board.revision))
        assertNull(GatewayWorkspaceObservation.restore(owner, payload, null, board.revision))
    }

    @Test fun incompletePathDetailsCannotBeRelabeledAsComplete() {
        val payload = GatewayWorkspaceObservation.capture(owner, board, 1234)
        val nodes = (payload.getValue("nodes") as JsonArray).map { JsonObject(it.jsonObject + ("path_count" to JsonPrimitive(2))) }
        assertNull(GatewayWorkspaceObservation.restore(owner, JsonObject(payload + ("nodes" to JsonArray(nodes))), board.headSha, board.revision))
    }

    @Test fun changedAcceptedDefinitionCannotBorrowItsPreviousIdentityAndOmissionsStayVisible() {
        val changed = board.copy(requirements = board.requirements.map { JsonObject(it + ("checks" to JsonArray(listOf(JsonPrimitive("different behavior"))))) })
        assertTrue(runCatching { GatewayWorkspaceObservation.capture(owner, changed, 1234) }.isFailure)
        val omitted = board.copy(requirements = emptyList())
        val restored = requireNotNull(GatewayWorkspaceObservation.restore(owner, GatewayWorkspaceObservation.capture(owner, omitted, 1234), board.headSha, board.revision))
        assertEquals(2, restored.requirements.size)
        assertFalse(restored.historicalObservation!!.detailsComplete)
        assertTrue("ACCEPTANCE_PROJECTION_INCOMPLETE" in restored.historicalObservation!!.reasons)
    }

    @Test fun olderLateResponsesAndSameRevisionConflictsCannotReplaceSavedTopology() = runBlocking {
        val retained = mutableMapOf<String, JsonObject>()
        var saves = 0
        val journal = GatewayWorkspaceObservationJournal({ retained[it] }, { _, reference, value ->
            saves++
            retained[reference] = value
            true
        }, { 1234 })
        assertTrue(journal.retain(owner, board.copy(revision = 6)))
        assertFalse(journal.retain(owner, board.copy(revision = 5)))
        assertFalse(journal.retain(owner, board.copy(revision = 6, headSha = "b".repeat(40))))
        assertTrue(journal.retain(owner, board.copy(revision = 6)))
        assertEquals(1, saves)
        assertEquals(6, journal.read(owner, board.headSha, 6)?.revision)
        assertTrue(journal.retain(owner, board.copy(revision = 7)))
        assertEquals(2, saves)
    }

    @Test fun rejectedReplacementAndMissingRecordDoNotInventRecovery() = runBlocking {
        var retained: JsonObject? = null
        var allowWrite = true
        val journal = GatewayWorkspaceObservationJournal({ retained }, { _, _, value ->
            if (allowWrite) retained = value
            allowWrite
        }, { 1234 })
        assertNull(journal.read(owner, board.headSha, board.revision))
        assertTrue(journal.retain(owner, board))
        allowWrite = false
        assertFalse(journal.retain(owner, board.copy(revision = board.revision + 1)))
        assertEquals(board.revision, journal.read(owner, board.headSha, board.revision + 1)?.revision)
        retained = JsonObject(requireNotNull(retained) - "accepted")
        assertNull(journal.read(owner, board.headSha, board.revision))
    }

    @Test fun credentialRotationRequiresARealNewObservationBeforeLocalRecovery() = runBlocking {
        val retained = mutableMapOf<String, JsonObject>()
        val journal = GatewayWorkspaceObservationJournal({ retained[it] }, { _, reference, value ->
            retained[reference] = value
            true
        }, { 1234 })
        assertTrue(journal.retain(owner, board))
        val rotated = owner.copy(configurationRevision = "c".repeat(64))
        assertNull(journal.read(rotated, board.headSha, board.revision))
        assertTrue(journal.retain(rotated, board))
        assertNotNull(journal.read(rotated, board.headSha, board.revision))
        assertNull(journal.read(owner, board.headSha, board.revision))
    }
}

internal object WorkspaceObservationFixture {
    const val SHA = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    fun requirement(id: String, dependencies: List<String> = emptyList(), large: Boolean = false): JsonObject = buildJsonObject {
        put("id", id)
        put("type", "SOURCE_CHANGE")
        put("phase", "PRE_MERGE")
        put("paths", JsonArray(listOf(JsonPrimitive("src/$id.kt"))))
        put("checks", JsonArray(if (large) List(32) { JsonPrimitive("$it " + "x".repeat(390)) } else listOf(JsonPrimitive("behavior $id"))))
        put("evidence", JsonArray(emptyList()))
        put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
    }
    fun owner(accepted: List<JsonObject> = listOf(requirement("R1"), requirement("R2", listOf("R1")))) = GatewayWorkspaceObservationOwner(
        1, "original-request", "original-profile", "http://gateway/v1", "original-gateway", "original-principal", "original-job", "owner/repo", "work",
        "a".repeat(64), "b".repeat(64), accepted, "Private task objective retained only in the encrypted observation"
    )
    fun node(id: String, dependencies: List<String>, requirements: List<String>, paths: List<String> = listOf("src/$id.kt")): JsonObject = buildJsonObject {
        put("id", id)
        put("role", "editor")
        put("paths", JsonArray(paths.map(::JsonPrimitive)))
        put("depends_on", JsonArray(dependencies.map(::JsonPrimitive)))
        put("requirement_ids", JsonArray(requirements.map(::JsonPrimitive)))
        put("state", "COMPLETED")
        put("ready", true)
        put("receipt_ids", JsonArray(listOf(JsonPrimitive("live-only-receipt"))))
    }
    fun board(owner: GatewayWorkspaceObservationOwner = owner(), nodes: List<JsonObject> = listOf(node("first", emptyList(), listOf("R1")), node("second", listOf("first"), listOf("R2")))) = GatewayAgentWorkspace(
        1, owner.jobId, owner.principalId, owner.gatewayId, owner.repository, owner.branch, SHA, 5, "RELEASED", objective = owner.objective,
        taskPlan = buildJsonObject {
            put("items", JsonArray(nodes))
            put("total", nodes.size)
            put("state", "CURRENT")
            put("head_sha", SHA)
            put("plan_revision", 3)
        },
        requirements = owner.accepted.map { JsonObject(it + ("state" to JsonPrimitive("PASSED"))) },
        workers = listOf(buildJsonObject { put("receipt", "live-only-receipt") }),
        commands = listOf(buildJsonObject { put("receipt", "live-only-receipt") }),
        environment = buildJsonObject { put("qualified", true) }, availableActions = listOf("worker_wave", "review_draft")
    )
    fun nodes(board: GatewayAgentWorkspace) = (board.taskPlan.getValue("items") as JsonArray).map { it.jsonObject }
    fun binding(): GatewayEngineeringBinding {
        val owner = owner()
        val request = GatewayEngineeringRequest(owner.repository, owner.branch, "main", owner.objective, "selected", chatId = 1, requestId = owner.requestId)
        val job = GatewayEngineeringJob(owner.jobId, owner.repository, owner.branch, state = "IMPLEMENT", revision = 5, createdAt = 0.0, deadline = 100.0, message = "Working", headSha = SHA, gatewayId = owner.gatewayId, principalId = owner.principalId, commandId = owner.requestId)
        return GatewayEngineeringBinding(owner.profileUid, owner.endpoint, request, job, principalId = owner.principalId, gatewayId = owner.gatewayId)
    }
}
