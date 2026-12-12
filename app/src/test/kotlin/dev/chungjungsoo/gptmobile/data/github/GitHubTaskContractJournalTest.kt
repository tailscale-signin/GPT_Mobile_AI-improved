package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.workspace.WorkspaceEvidenceConflict
import java.security.MessageDigest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTaskContractJournalTest {
    private val binding = "b".repeat(64)
    private val pointerKey = "task_refinement_current_" + digest(binding).take(24)
    private val unreadable = mutableSetOf<String>()
    private val original = buildJsonObject {
        put("schema", "github.task-contract.v1")
        put("binding", binding)
        put("repository", "owner/repo")
        put("requested_actions", "Review parsing and report the result")
        put("request_digest", digest("Review parsing and report the result"))
        put("source_message_id", 2)
        put("accepted_branch", "main")
        put("accepted_head_sha", "a".repeat(40))
        put("accepted_at_ms", 1000)
        put("deadline_at_ms", 601000)
        put("tool_call_limit", 17)
        put("effective_tool_call_limit", 13)
        put("required_tool_names", JsonArray(listOf(JsonPrimitive("github_read"))))
        put("future_authority_constraint", "ASK")
        put("final_output_contract", dev.chungjungsoo.gptmobile.data.agent.RequestedFinalOutput.fromRequest("Return only the value of confirmation_code from the verified receipt.").json())
        put("acceptance_criteria", JsonArray(listOf(JsonPrimitive("Review parsing and report the result"))))
    }

    private fun updated(answered: Long? = null) = JsonObject(
        original + mapOf(
            "acceptance_criteria" to JsonArray(listOf(JsonPrimitive("Review parsing"), JsonPrimitive("report the result"))),
            "acceptance_contract" to buildJsonObject { put("original_request", original.getValue("requested_actions")) },
            "semantic_criteria" to buildJsonObject { put("request_digest", original.getValue("request_digest")) },
            "decision_waits" to buildJsonObject {
                put(
                    "choice",
                    buildJsonObject {
                        put("offered_at_ms", 11000)
                        answered?.let { put("answered_at_ms", it) }
                    }
                )
            }
        )
    )

    private fun journal(store: MutableMap<String, JsonObject>, beforeSave: (String) -> Unit = {}) = GitHubTaskContractJournal(
        binding,
        "owner/repo",
        load = { key -> store[key].takeUnless { key in unreadable } },
        exists = { store.containsKey(it) },
        save = { key, value ->
            beforeSave(key)
            check(key == pointerKey || store[key] == null || store[key] == value) { "Immutable record changed" }
            store[key] = value
        }
    )

    @Test fun derivedVersionsRestoreWithoutReplacingOriginalRequestOrItsAuthority() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        val writes = mutableListOf<String>()
        val journal = journal(store, writes::add)
        assertEquals(original, journal.read())
        journal.retain(updated())
        val firstPointer = requireNotNull(store[pointerKey])
        val firstVersion = firstPointer.getValue("version_id").jsonPrimitive.content
        assertEquals(listOf(firstVersion, pointerKey), writes)
        assertEquals(JsonPrimitive(digest(original.toString())), firstPointer["accepted_contract_sha256"])
        assertEquals(JsonPrimitive(digest(requireNotNull(store[firstVersion]).toString())), firstPointer["version_sha256"])
        assertEquals(updated(), journal(store).read())
        journal.retain(updated(12000))
        assertNotEquals(firstPointer, store[pointerKey])
        assertTrue(store.containsKey(firstVersion))
        assertEquals(original, store["task_contract"])
        assertEquals(updated(12000), journal(store).read())
    }

    @Test fun everyNonDerivedFieldIncludingFutureAuthorityIsImmutable() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        for (key in original.keys - "acceptance_criteria") {
            for (candidate in listOf(JsonObject(updated() + (key to JsonPrimitive("changed"))), JsonObject(updated() - key))) {
                val error = runCatching { journal(store).retain(candidate) }.exceptionOrNull()
                assertTrue("Expected identity rejection for $key", error?.message?.startsWith("GITHUB_TASK_IDENTITY_CHANGED") == true)
                assertEquals(mapOf("task_contract" to original), store)
            }
        }
        val withPermission = JsonObject(updated() + ("permission_grant" to JsonPrimitive("AUTO_APPROVE")))
        assertTrue(runCatching { journal(store).retain(withPermission) }.isFailure)
        assertEquals(mapOf("task_contract" to original), store)
    }

    @Test fun failedVersionOrPointerPublicationLeavesTheLastCompleteCheckpointUsable() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        journal(store).retain(updated())
        val oldPointer = requireNotNull(store[pointerKey])
        val oldVersionCount = store.size
        assertTrue(runCatching { journal(store) { if (it != pointerKey) error("Version save failed") }.retain(updated(12000)) }.isFailure)
        assertEquals(oldVersionCount, store.size)
        assertEquals(updated(), journal(store).read())
        assertTrue(runCatching { journal(store) { if (it == pointerKey) error("Pointer save failed") }.retain(updated(12000)) }.isFailure)
        assertEquals(oldVersionCount + 1, store.size)
        assertEquals(oldPointer, store[pointerKey])
        assertEquals(original, store["task_contract"])
        assertEquals(updated(), journal(store).read())
        journal(store).retain(updated(12000))
        assertEquals(updated(12000), journal(store).read())
    }

    @Test fun originalDigestAndScopeBindEvenSameShapedForeignCheckpoints() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        journal(store).retain(updated())
        for (field in listOf("requested_actions", "source_message_id", "accepted_head_sha", "binding", "repository")) {
            val foreign = store.toMutableMap().apply { put("task_contract", JsonObject(original + (field to JsonPrimitive("foreign")))) }
            assertTrue("Foreign $field must not restore", runCatching { journal(foreign).read() }.isFailure)
        }
        val foreignPointer = store.toMutableMap().apply { put(pointerKey, JsonObject(getValue(pointerKey) + ("binding" to JsonPrimitive("other")))) }
        assertTrue(runCatching { journal(foreignPointer).read() }.isFailure)
    }

    @Test fun aMatchingTruncatedLocatorCannotReplaceTheFullVersionDigest() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        journal(store).retain(updated())
        val pointer = store.getValue(pointerKey)
        val hash = pointer.getValue("version_sha256").jsonPrimitive.content
        val changedHash = hash.take(24) + if (hash.drop(24) == "0".repeat(40)) "1".repeat(40) else "0".repeat(40)
        store[pointerKey] = JsonObject(pointer + ("version_sha256" to JsonPrimitive(changedHash)))
        assertTrue(runCatching { journal(store).read() }.isFailure)
        store[pointerKey] = pointer
        val versionId = pointer.getValue("version_id").jsonPrimitive.content
        val version = store.getValue(versionId)
        store[versionId] = JsonObject(version + ("derived" to JsonObject(updated().filterKeys { it == "decision_waits" })))
        assertTrue(runCatching { journal(store).read() }.isFailure)
        store.remove(versionId)
        assertTrue(runCatching { journal(store).read() }.isFailure)
    }

    @Test fun correctlyHashedVersionsStillCannotImportUnknownOrAuthorityFields() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        journal(store).retain(updated())
        val pointer = store.getValue(pointerKey)
        val version = store.getValue(pointer.getValue("version_id").jsonPrimitive.content)
        for (key in listOf("deadline_at_ms", "tool_call_limit", "required_tool_names", "final_output_contract", "permission_grant", "unexpected")) {
            val poisoned = JsonObject(version + ("derived" to JsonObject(version.getValue("derived").jsonObject + (key to JsonPrimitive("changed")))))
            publishForRestore(store, pointer, poisoned)
            assertTrue("Derived $key must not be imported", runCatching { journal(store).read() }.isFailure)
        }
        val wrongShape = JsonObject(version + ("derived" to buildJsonObject { put("acceptance_criteria", "changed") }))
        publishForRestore(store, pointer, wrongShape)
        assertTrue(runCatching { journal(store).read() }.isFailure)
        assertEquals(original, store["task_contract"])
    }

    @Test fun rememberedTemporaryIdentityCannotBeReplacedByARefinementOrStorageReload() = runBlocking {
        val transient = journal(mutableMapOf())
        transient.rememberAccepted(original)
        transient.retain(updated())
        assertTrue(runCatching { transient.rememberAccepted(updated()) }.isFailure)
        val store = mutableMapOf("task_contract" to original)
        val retained = journal(store)
        assertEquals(original, retained.read())
        store["task_contract"] = JsonObject(original + ("source_message_id" to JsonPrimitive(9)))
        assertTrue(runCatching { retained.read() }.isFailure)
        assertFalse(store.containsKey(pointerKey))
    }

    @Test fun unreadableExistingPointersBlockReadsAndPublicationWithoutLookingLikeLegacyAbsence() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        assertEquals(original, journal(store).read())
        journal(store).retain(updated())
        val before = store.toMap()
        unreadable += pointerKey
        for (operation in listOf<suspend () -> Unit>({ journal(store).read() }, { journal(store).retain(updated(12000)) })) {
            val failure = runCatching { operation() }.exceptionOrNull() as WorkspaceEvidenceConflict
            assertEquals(JsonPrimitive("RETAINED_PAYLOAD_UNAVAILABLE"), failure.event().failureDetails?.get("evidence_conflict_reason"))
            assertEquals(before, store)
        }
    }

    @Test fun unreadableOriginalCannotFallBackToRememberedIdentityOrCreateReplacementEvidence() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        val cached = journal(store)
        assertEquals(original, cached.read())
        unreadable += "task_contract"
        for (reader in listOf(cached, journal(store))) {
            assertTrue(runCatching { reader.read() }.exceptionOrNull() is WorkspaceEvidenceConflict)
            assertTrue(runCatching { reader.retain(updated()) }.exceptionOrNull() is WorkspaceEvidenceConflict)
        }
        assertEquals(mapOf("task_contract" to original), store)
        val transient = GitHubTaskContractJournal(binding, "owner/repo", { null }, { _, _ -> })
        transient.rememberAccepted(original)
        assertEquals(updated(), transient.retain(updated()))
    }

    @Test fun missingOriginalWithRetainedRefinementsCannotBeMistakenForANewTask() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        val cached = journal(store)
        cached.retain(updated())
        store.remove("task_contract")
        val before = store.toMap()
        for (reader in listOf(cached, journal(store))) {
            assertTrue(runCatching { reader.read() }.exceptionOrNull() is WorkspaceEvidenceConflict)
            assertTrue(runCatching { reader.retain(updated(12000)) }.exceptionOrNull() is WorkspaceEvidenceConflict)
            assertEquals(before, store)
        }
    }

    @Test fun staleInterpretationsCannotDropSemanticsReopenAnsweredWaitsOrChangeTheirTiming() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        journal(store).retain(updated(12000))
        val stale = JsonObject(original + ("decision_waits" to updated().getValue("decision_waits")))
        val before = store.toMap()
        assertEquals(updated(12000), journal(store).retain(stale))
        assertEquals(before, store)
        val changedOffer = JsonObject(updated() + ("decision_waits" to buildJsonObject { put("choice", buildJsonObject { put("offered_at_ms", 11001) }) }))
        for (conflicting in listOf(changedOffer, updated(12001))) {
            assertTrue(runCatching { journal(store).retain(conflicting) }.exceptionOrNull() is WorkspaceEvidenceConflict)
            assertEquals(before, store)
        }
        assertEquals(updated(12000), journal(store).read())
    }

    @Test fun separateWritersMergeTheirWaitsAfterVersionBeforePointerPublication() = runBlocking {
        val store = mutableMapOf("task_contract" to original)
        val versionStarted = CompletableDeferred<Unit>()
        val finishVersion = CompletableDeferred<Unit>()
        val first = GitHubTaskContractJournal(
            binding,
            "owner/repo",
            load = { store[it] },
            save = { key, value ->
                if (key != pointerKey) {
                    versionStarted.complete(Unit)
                    finishVersion.await()
                }
                store[key] = value
            }
        )
        val firstWrite = async { first.retain(updated(12000)) }
        versionStarted.await()
        val secondWait = buildJsonObject { put("another", buildJsonObject { put("offered_at_ms", 13000) }) }
        val secondWrite = async { journal(store).retain(JsonObject(original + ("decision_waits" to secondWait))) }
        yield()
        finishVersion.complete(Unit)
        firstWrite.await()
        val final = secondWrite.await()
        assertEquals(setOf("choice", "another"), final.getValue("decision_waits").jsonObject.keys)
        assertEquals(updated(12000).getValue("semantic_criteria"), final["semantic_criteria"])
        assertEquals(final, journal(store).read())
        assertEquals(original, store["task_contract"])
    }

    private fun publishForRestore(store: MutableMap<String, JsonObject>, pointer: JsonObject, version: JsonObject) {
        val hash = digest(version.toString())
        val id = "task_refinement_" + hash.take(24)
        store[id] = version
        store[pointerKey] = JsonObject(pointer + mapOf("version_id" to JsonPrimitive(id), "version_sha256" to JsonPrimitive(hash)))
    }

    private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
