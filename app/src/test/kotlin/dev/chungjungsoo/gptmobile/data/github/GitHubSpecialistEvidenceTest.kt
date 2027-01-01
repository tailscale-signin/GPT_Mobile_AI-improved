package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.privacy.inPrivateConversation
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubSpecialistEvidenceTest {
    private val head = "a".repeat(40)
    private val task = "Explain the saved incident and the source changes"

    @Test fun anOrdinaryChatGivesSpecialistsTheExactSource() {
        val result = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, task, mapOf("source" to source())))
        assertTrue(result.sources.single().excerpt.contains("ghp_" + "12345678901234567890"))
    }

    @Test fun currentReceiptPacketsKeepPinnedIdentityRedactPrivateSecretsAndBoundUtf8Excerpts() = inPrivateConversation {
        val source = source()
        val failure = receipt("incident", false, buildJsonObject { put("message", "Not copied into the incident metadata") })
        val result = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, task, linkedMapOf("incident" to failure, "source" to source)))
        assertEquals(setOf(GitHubSpecialistWork.Domain.INCIDENT, GitHubSpecialistWork.Domain.SOURCE), result.sources.map { it.domain }.toSet())
        assertEquals(researchHash(task), result.taskSha256)
        assertTrue(result.sources.all { it.excerpt.encodeToByteArray().size <= 500 && !it.excerpt.endsWith('\uD83D') })
        val code = result.sources.single { it.domain == GitHubSpecialistWork.Domain.SOURCE }
        assertEquals("source", code.receipt)
        assertEquals("b".repeat(64), code.resultSha256)
        assertEquals(head, code.revision)
        assertEquals("/items/0/content#L1-L1", code.pointer)
        assertTrue(code.excerpt.contains("[redacted]"))
        assertFalse(code.excerpt.contains("ghp_12345678901234567890"))
        assertTrue(result.sources.single { it.domain == GitHubSpecialistWork.Domain.INCIDENT }.excerpt.contains("READ_DEADLINE"))
        assertFalse(result.sources.toString().contains("Not copied into"))
    }

    @Test fun foreignExcludedStaleAndUnpinnedReceiptsNeverBecomeSpecialistSources() {
        for ((field, changed) in mapOf(
            "receipt_id" to JsonPrimitive("foreign"), "binding" to JsonPrimitive("foreign-task"),
            "repository" to JsonPrimitive("foreign/repo"), "trusted" to JsonPrimitive(false),
            "verification_eligible" to JsonPrimitive(false), "source_head_sha" to JsonPrimitive("c".repeat(40)),
            "epoch" to JsonPrimitive(1), "source_result_sha256" to JsonPrimitive("unknown"), "observed_at_ms" to JsonPrimitive(0)
        )) {
            assertNull(field, GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, task, mapOf("source" to JsonObject(source() + (field to changed)))))
        }
        assertNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", "main", 0, task, mapOf("source" to source())))
    }

    @Test fun changingTheAcceptedTaskOrObservedSourceChangesTheReusableCaseIdentity() {
        fun prepare(request: String, source: JsonObject) = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, request, mapOf("source" to source)))
        val original = prepare(task, source())
        assertNotEquals(original.id, prepare("Explain only the changed security behavior", source()).id)
        assertNotEquals(original.id, prepare(task, JsonObject(source() + ("source_result_sha256" to JsonPrimitive("d".repeat(64))))).id)
        assertNotEquals(original.id, prepare(task, JsonObject(source() + ("observed_at_ms" to JsonPrimitive(2000)))).id)
    }

    @Test fun replayedSourceDoesNotDisplaceADifferentObservation() {
        val original = source()
        val distinct = JsonObject(
            original + mapOf(
                "receipt_id" to JsonPrimitive("distinct"),
                "source_result_sha256" to JsonPrimitive("d".repeat(64))
            )
        )
        val records = linkedMapOf(
            "distinct" to distinct,
            "source" to original,
            "replay" to JsonObject(
                original + mapOf(
                    "receipt_id" to JsonPrimitive("replay"),
                    "observed_at_ms" to JsonPrimitive(2000)
                )
            )
        )
        val result = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, task, records))
        val selected = result.sources.filter { it.domain == GitHubSpecialistWork.Domain.SOURCE }
        assertEquals(listOf("replay", "distinct"), selected.map { it.receipt })
        assertEquals(2, selected.map { it.resultSha256 }.distinct().size)
        assertEquals(3, records.size)
    }

    @Test fun relevantOlderSourceWinsWithinTheAuthorizedWindowWithoutAdmittingForeignEvidence() {
        fun candidate(id: String, path: String, hash: String, epoch: Int = 0) = JsonObject(
            source() + mapOf(
                "receipt_id" to JsonPrimitive(id),
                "source_result_sha256" to JsonPrimitive(hash.repeat(64)),
                "arguments" to buildJsonObject { put("path", path) },
                "epoch" to JsonPrimitive(epoch)
            )
        )
        val receipts = linkedMapOf(
            "relevant" to candidate("relevant", "src/EncryptionVerifier.kt", "c"),
            "routine-old" to candidate("routine-old", "src/Reader.kt", "d"),
            "routine-new" to candidate("routine-new", "src/Other.kt", "e"),
            "foreign" to candidate("foreign", "src/EncryptionVerifier.kt", "f", 1)
        )
        val selected = requireNotNull(
            GitHubSpecialistEvidence.prepare(
                "accepted-task",
                "owner/repo",
                head,
                0,
                "Inspect EncryptionVerifier.kt",
                receipts
            )
        )
        assertEquals(listOf("relevant", "routine-new"), selected.sources.map { it.receipt })
        assertTrue(selected.sources.all { it.revision == head })
        assertEquals(2, selected.sources.size)
    }

    @Test fun specialistWindowPreservesNewestFirstAndNeverRevivesOlderReceipts() {
        val receipts = linkedMapOf("source" to source())
        repeat(64) { index ->
            val id = "incident-$index"
            receipts[id] = receipt(id, false, buildJsonObject {})
        }
        val result = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, task, receipts))
        assertEquals(listOf("incident-63", "incident-62"), result.sources.map { it.receipt })
        receipts["source-new"] = JsonObject(source() + ("receipt_id" to JsonPrimitive("source-new")))
        val updated = requireNotNull(GitHubSpecialistEvidence.prepare("accepted-task", "owner/repo", head, 0, task, receipts))
        assertEquals(listOf("source-new", "incident-63", "incident-62"), updated.sources.map { it.receipt })
    }

    private fun source() = receipt(
        "source",
        true,
        buildJsonObject {
            put("commit_sha", head)
            put(
                "items",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("path", "src/Reader.kt")
                            put("sha", "f".repeat(40))
                            put("content", "val secret = \"ghp_12345678901234567890\"; " + "🧪".repeat(200))
                        }
                    )
                )
            )
        }
    )

    private fun receipt(id: String, success: Boolean, result: JsonObject) = buildJsonObject {
        put("receipt_id", id)
        put("binding", "accepted-task")
        put("repository", "owner/repo")
        put("tool", if (success) "github_read__selected" else "github_context__selected")
        put("trusted", true)
        put("verification_eligible", true)
        put("source_head_sha", head)
        put("epoch", 0)
        put("observed_at_ms", 1000)
        put("source_result_sha256", "b".repeat(64))
        put("success", success)
        if (!success) put("error_code", "READ_DEADLINE")
        put("result", result)
    }
}
