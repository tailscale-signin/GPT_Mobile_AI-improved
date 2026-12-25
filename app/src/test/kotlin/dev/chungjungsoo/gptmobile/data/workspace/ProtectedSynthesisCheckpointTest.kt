package dev.chungjungsoo.gptmobile.data.workspace

import android.app.Application
import androidx.room.Room
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.database.ChatDatabaseV2
import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.ChatRoomV2
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.github.GitHubAuthorizedCatalog
import dev.chungjungsoo.gptmobile.data.github.GitHubDecisionMode
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubTaskContractJournal
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class ProtectedSynthesisCheckpointTest {
    private lateinit var database: ChatDatabaseV2
    private val secrets = mutableMapOf<String, ByteArray>()
    private var beforePut: (suspend () -> Unit)? = null
    private val vault = object : SecretVault {
        override suspend fun put(secretRef: String, secret: ByteArray) {
            require(secret.size <= 65_536)
            beforePut?.let { action ->
                beforePut = null
                action()
            }
            secrets[secretRef] = secret.copyOf()
        }
        override suspend fun read(secretRef: String) = secrets[secretRef]?.copyOf()
        override suspend fun delete(secretRef: String) {
            secrets.remove(secretRef)
        }
    }

    @Before fun setup() {
        database = Room.inMemoryDatabaseBuilder(RuntimeEnvironment.getApplication(), ChatDatabaseV2::class.java).build()
    }

    @After fun close() {
        database.close()
    }

    @Test fun normalizedBodiesRemainReadableWhenAnotherCurrentWrapperIsReplaced() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Bound checkpoint")).toInt()
        val store = WorkspaceRepository(database, vault)
        val body = buildJsonObject { put("rows", "protected proof ".repeat(12_000)) }
        val verdict = buildJsonObject {
            put("test_checklist", body)
            put("state", "PARTIAL")
        }
        val answer = buildJsonObject {
            put("verdict", verdict)
            put("text", "Report")
        }
        assertTrue(store.saveProtectedSynthesisCheckpoint("github-evidence:task:verification_current", chat, "run", verdict))
        val first = secrets.keys.toSet()
        assertTrue(store.saveProtectedSynthesisCheckpoint("github-evidence:task:answer_current", chat, "run", answer))
        assertTrue(first.intersect(secrets.keys).isNotEmpty())
        assertTrue(store.saveProtectedSynthesisCheckpoint("github-evidence:task:verification_current", chat, "run", buildJsonObject { put("state", "BLOCKED") }))
        assertEquals(answer, WorkspaceRepository(database, vault).protectedSynthesisCheckpoint("github-evidence:task:answer_current"))
    }

    @Test fun unreadableTaskRefinementPointerCannotResetProtectedDecisionTiming() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Accepted task")).toInt()
        val store = WorkspaceRepository(database, vault)
        val prefix = "github-evidence:task:"
        var clock = 1000L
        fun book() = GitHubEvidenceBook("task", "owner/repo", "main", emptySet(), now = { clock }, load = { store.protectedSynthesisCheckpoint(prefix + it) }, retainedRecordExists = { store.dao.get(prefix + it) != null }, save = { id, value ->
            assertTrue(store.saveProtectedSynthesisCheckpoint(prefix + id, chat, "run", value, appendOnly = !GitHubEvidenceBook.currentSnapshot(id)))
        })
        val active = book()
        active.retainTaskContract("Implement the change. Budget: 10 minutes and 17 tool calls.", 2, emptyList(), 17)
        val frozen = store.dao.get(prefix + "task_contract")
        val originalChunks = secrets.mapValues { (_, value) -> value.copyOf() }
        val context = dev.chungjungsoo.gptmobile.data.github.GitHubConversationContext("connection", "owner", "repo", "main", "a".repeat(40), "profile")
        val decision = dev.chungjungsoo.gptmobile.data.github.GitHubChatDecision(
            "choice", chat, 2, "profile", dev.chungjungsoo.gptmobile.data.github.GitHubChatDecisions.workspaceKey(context), "Which layout?", "",
            listOf(dev.chungjungsoo.gptmobile.data.github.GitHubDecisionOption("Compact"), dev.chungjungsoo.gptmobile.data.github.GitHubDecisionOption("Spacious")), persistent = true, offeredAtMillis = 11000L, answeredAtMillis = 21000L
        )
        clock = 31000L
        active.retainDecisionWaits(listOf(decision), chat, context)
        assertEquals(580000L, book().remainingTaskMillis())
        assertEquals(frozen, store.dao.get(prefix + "task_contract"))
        originalChunks.forEach { (reference, bytes) -> assertTrue(bytes.contentEquals(secrets[reference])) }
        val pointer = prefix + "task_refinement_current_" + GitHubEvidenceBook.digest("task").take(24)
        val pointerRecord = requireNotNull(store.dao.get(pointer))
        val metadata = kotlinx.serialization.json.Json.parseToJsonElement(pointerRecord.payload) as JsonObject
        ((metadata["protectedBodyChunks"] ?: metadata["protectedChunks"]) as JsonArray).forEach { reference -> secrets.remove((reference as JsonPrimitive).content) }
        val remainingChunks = secrets.mapValues { (_, value) -> value.toList() }
        val failure = runCatching { book().remainingTaskMillis() }.exceptionOrNull() as WorkspaceEvidenceConflict
        assertEquals(JsonPrimitive("RETAINED_PAYLOAD_UNAVAILABLE"), failure.event().failureDetails?.get("evidence_conflict_reason"))
        assertTrue(runCatching { active.retainDecisionWaits(listOf(decision.copy(answeredAtMillis = null)), chat, context) }.exceptionOrNull() is WorkspaceEvidenceConflict)
        assertEquals(pointerRecord, store.dao.get(pointer))
        assertEquals(frozen, store.dao.get(prefix + "task_contract"))
        assertEquals(remainingChunks, secrets.mapValues { (_, value) -> value.toList() })
    }

    @Test fun fixtureApprovalClassificationAndRestartPreserveOriginalEncryptedApproval() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Fixture approval")).toInt()
        val store = WorkspaceRepository(database, vault)
        val binding = "b".repeat(64)
        val prefix = "github-evidence:$binding:"
        val tools = listOf(
            AgentToolDefinition("github_context", "Read context", kotlinx.serialization.json.Json.parseToJsonElement("""{"properties":{"action":{"enum":["status"]}}}""") as JsonObject),
            AgentToolDefinition(GitHubAuthorizedCatalog.TOOL, "Discover tools", JsonObject(emptyMap()))
        )
        fun book(mode: GitHubDecisionMode?, revision: String?) = GitHubEvidenceBook(
            binding, "owner/repo", "main", tools.map { it.name }.toSet(),
            fixtureDecisionMode = mode,
            authorizationRevision = revision,
            runtimeIdentity = { JsonObject(emptyMap()) },
            load = { store.protectedSynthesisCheckpoint(prefix + it) },
            save = { id, value -> store.saveProtectedSynthesisCheckpoint(prefix + id, chat, "run", value, appendOnly = !GitHubEvidenceBook.currentSnapshot(id)) }
        )
        val original = book(null, null).fixtureApprovalPreflight()
        val accepted = book(GitHubDecisionMode.ASK, "approved-task")
        val approval = accepted.fixtureApprovalPreflight()
        val catalog = buildJsonObject {
            put("receipt_id", "catalog")
            put("binding", binding)
            put("repository", "owner/repo")
            put("tool", GitHubAuthorizedCatalog.TOOL)
            put("trusted", true)
            put("success", true)
            put(
                "result",
                buildJsonObject {
                    put("inventory_version", "catalog-v1")
                    put("authorized_tool_count", tools.size)
                    put("inventory_offset", 0)
                    put("returned", tools.size)
                    put("has_more", false)
                    put(
                        "authorized_inventory",
                        JsonArray(
                            tools.map { tool ->
                                buildJsonObject {
                                    put("name", tool.name)
                                    put("schema_fingerprint", GitHubEvidenceBook.digest(tool.inputSchema.toString()))
                                }
                            }
                        )
                    )
                }
            )
        }
        val classified = accepted.classifyBeforeAcquisition("Test all authorized GitHub integration tools. Classify each capability before bulk execution. [github-workflow-preset:test_integration]", tools, mapOf("catalog" to catalog), approval)
        assertTrue(classified.containsKey("capability_classification"))
        assertEquals(JsonPrimitive("ASK"), classified["decision_mode"])
        assertEquals(classified, book(GitHubDecisionMode.AUTO_APPROVE, "different-revision").fixtureApprovalPreflight())
        val suffix = GitHubEvidenceBook.digest(binding).take(24)
        assertEquals(original, store.protectedSynthesisCheckpoint(prefix + "fixture_preflight_$suffix"))
        assertEquals(approval, store.protectedSynthesisCheckpoint(prefix + "fixture_preflight_known_$suffix"))
        assertEquals("github_evidence", store.dao.get(prefix + "fixture_preflight_$suffix")?.kind)
        assertEquals("synthesis_checkpoint", store.dao.get(prefix + "fixture_classification_current_$suffix")?.kind)
    }

    @Test fun conflictingImmutableWriteReportsApplicationFailureAndRetainsOriginalChunks() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Immutable evidence")).toInt()
        val store = WorkspaceRepository(database, vault)
        val original = buildJsonObject { put("private_source", "First saved evidence") }
        val changed = buildJsonObject { put("private_source", "Changed evidence") }
        store.saveProtectedSynthesisCheckpoint("private-record-identity", chat, "run", original, appendOnly = true)
        val references = secrets.keys.toSet()
        val failure = runCatching { store.saveProtectedSynthesisCheckpoint("private-record-identity", chat, "run", changed, appendOnly = true) }.exceptionOrNull() as WorkspaceEvidenceConflict
        assertEquals("WORKSPACE_EVIDENCE_CONFLICT", failure.event().errorCode)
        assertEquals(JsonPrimitive("application_persistence"), failure.event().failureDetails?.get("failed_stage"))
        assertEquals(JsonPrimitive(false), failure.event().failureDetails?.get("retryable"))
        assertFalse(failure.event().failureDetails.toString().contains("private-record-identity"))
        assertFalse(failure.event().failureDetails.toString().contains("Changed evidence"))
        assertEquals(original, store.protectedSynthesisCheckpoint("private-record-identity"))
        assertEquals(references, secrets.keys)
    }

    @Test fun taskRefinementsKeepEncryptedAcceptedContractImmutableAndPublishOnlyVersionPointers() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Task refinements")).toInt()
        val store = WorkspaceRepository(database, vault)
        val binding = "b".repeat(64)
        val prefix = "github-evidence:$binding:"
        val original = buildJsonObject {
            put("binding", binding)
            put("repository", "owner/repo")
            put("requested_actions", "Review the implementation")
            put("deadline_at_ms", 601000)
            put("tool_call_limit", 17)
            put("acceptance_criteria", JsonArray(listOf(JsonPrimitive("Review the implementation"))))
        }
        store.saveProtectedSynthesisCheckpoint(prefix + "task_contract", chat, "run", original, appendOnly = true)
        val metadata = store.dao.get(prefix + "task_contract")
        val originalChunks = secrets.mapValues { it.value.toList() }
        fun journal() = GitHubTaskContractJournal(
            binding,
            "owner/repo",
            load = { store.protectedSynthesisCheckpoint(prefix + it) },
            save = { key, value ->
                check(store.saveProtectedSynthesisCheckpoint(prefix + key, chat, "run", value, appendOnly = !GitHubEvidenceBook.currentSnapshot(key)))
            }
        )
        val updated = JsonObject(original + ("acceptance_contract" to buildJsonObject { put("original_request", original.getValue("requested_actions")) }))
        journal().retain(updated)
        assertEquals(updated, journal().read())
        assertEquals(original, store.protectedSynthesisCheckpoint(prefix + "task_contract"))
        assertEquals(metadata, store.dao.get(prefix + "task_contract"))
        originalChunks.forEach { (key, bytes) -> assertEquals(bytes, secrets[key]?.toList()) }
        val pointerKey = "task_refinement_current_" + GitHubEvidenceBook.digest(binding).take(24)
        val pointer = requireNotNull(store.protectedSynthesisCheckpoint(prefix + pointerKey))
        val version = (pointer.getValue("version_id") as JsonPrimitive).content
        assertEquals("github_evidence", store.dao.get(prefix + version)?.kind)
        assertEquals("synthesis_checkpoint", store.dao.get(prefix + pointerKey)?.kind)
    }

    @Test fun identicalConcurrentAppendKeepsFirstChunksAndDiscardsUnpublishedDuplicate() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Concurrent evidence")).toInt()
        val store = WorkspaceRepository(database, vault)
        val payload = buildJsonObject { put("decision", "ASK") }
        beforePut = { assertTrue(store.saveProtectedSynthesisCheckpoint("approval", chat, "first-run", payload, appendOnly = true)) }
        assertTrue(store.saveProtectedSynthesisCheckpoint("approval", chat, "second-run", payload, appendOnly = true))
        assertEquals(payload, store.protectedSynthesisCheckpoint("approval"))
        assertEquals("first-run", store.dao.get("approval")?.runId)
        assertEquals(1, secrets.size)
    }

    @Test fun immutableWriteResultsSurviveRestartAndRejectChangedContentWithoutReplacingEvidence() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Immutable results")).toInt()
        val store = WorkspaceRepository(database, vault)
        val original = buildJsonObject { put("receipt", "first") }
        assertEquals(ProtectedCheckpointWriteResult.Stored, store.saveProtectedCheckpointResult("receipt", chat, "run", original, appendOnly = true))
        val references = secrets.keys.toSet()
        val reopened = WorkspaceRepository(database, vault)
        assertEquals(ProtectedCheckpointWriteResult.AlreadySaved, reopened.saveProtectedCheckpointResult("receipt", chat, "later-run", original, appendOnly = true))
        val conflict = reopened.saveProtectedCheckpointResult("receipt", chat, "later-run", buildJsonObject { put("receipt", "changed") }, appendOnly = true)
        assertTrue(conflict is ProtectedCheckpointWriteResult.Conflict)
        assertEquals(original, reopened.protectedSynthesisCheckpoint("receipt"))
        assertEquals(references, secrets.keys)
        assertEquals("run", reopened.dao.get("receipt")?.runId)
    }

    @Test fun identicalAppendCannotBypassChatOrOwnershipChecks() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Owned evidence")).toInt()
        val otherChat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Other conversation")).toInt()
        val run = terminalOwner(chat)
        val store = WorkspaceRepository(database, vault)
        val payload = buildJsonObject { put("receipt", "retained") }
        assertEquals(ProtectedCheckpointWriteResult.Stored, store.saveProtectedCheckpointResult("receipt", chat, run.runId, payload, appendOnly = true, expectedRunFence = 7))
        val references = secrets.keys.toSet()
        assertEquals(ProtectedCheckpointWriteResult.Rejected, store.saveProtectedCheckpointResult("receipt", otherChat, run.runId, payload, appendOnly = true))
        assertEquals(ProtectedCheckpointWriteResult.Rejected, store.saveProtectedCheckpointResult("receipt", chat, run.runId, payload, appendOnly = true, expectedRunFence = 6))
        val owner = requireNotNull(database.agentPersistenceDao().rawRecoveryMessage(2))
        database.agentPersistenceDao().rawUpdateMessage(owner.copy(currentRunId = "new-run", ownershipFence = 8))
        assertEquals(ProtectedCheckpointWriteResult.Rejected, store.saveProtectedCheckpointResult("receipt", chat, run.runId, payload, appendOnly = true, expectedRunFence = 7))
        assertEquals(references, secrets.keys)
        assertEquals(payload, store.protectedSynthesisCheckpoint("receipt"))
    }

    @Test fun missingRetainedChunksAreRestoredByTheSamePayloadAndNeverMaskAChangedOne() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Missing evidence")).toInt()
        val store = WorkspaceRepository(database, vault)
        val payload = buildJsonObject { put("receipt", "retained") }
        store.saveProtectedSynthesisCheckpoint("receipt", chat, "run", payload, appendOnly = true)
        val metadata = store.dao.get("receipt")
        secrets.clear()
        val changed = buildJsonObject { put("receipt", "changed") }
        val result = store.saveProtectedCheckpointResult("receipt", chat, "run", changed, appendOnly = true) as ProtectedCheckpointWriteResult.Conflict
        assertEquals(JsonPrimitive("RETAINED_PAYLOAD_UNAVAILABLE"), result.failure.event().failureDetails?.get("evidence_conflict_reason"))
        assertEquals(metadata, store.dao.get("receipt"))
        assertTrue(secrets.isEmpty())
        assertEquals(null, store.protectedSynthesisCheckpoint("receipt"))
        // Chunks are addressed by content, so the accepted payload replaces its own missing
        // bytes. The save is idempotent only because the record is readable again.
        assertEquals(ProtectedCheckpointWriteResult.AlreadySaved, store.saveProtectedCheckpointResult("receipt", chat, "run", payload, appendOnly = true))
        assertEquals(metadata, store.dao.get("receipt"))
        assertEquals(payload, store.protectedSynthesisCheckpoint("receipt"))
    }

    @Test fun mutableCheckpointWriterCannotReplaceAnImmutableReceipt() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Immutable kind")).toInt()
        val store = WorkspaceRepository(database, vault)
        val payload = buildJsonObject { put("receipt", "retained") }
        store.saveProtectedSynthesisCheckpoint("receipt", chat, "run", payload, appendOnly = true)
        val result = store.saveProtectedCheckpointResult("receipt", chat, "run", buildJsonObject { put("receipt", "changed") }) as ProtectedCheckpointWriteResult.Conflict
        assertEquals(JsonPrimitive("CHECKPOINT_REPLACE"), result.failure.event().failureDetails?.get("evidence_writer_phase"))
        assertEquals(JsonPrimitive("github_evidence"), result.failure.event().failureDetails?.get("evidence_record_kind"))
        assertEquals(payload, store.protectedSynthesisCheckpoint("receipt"))
        assertEquals(1, secrets.size)
    }

    @Test fun reopenedReceiptsCountOneContractAcrossMultipleAttempts() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Task progress")).toInt()
        val store = WorkspaceRepository(database, vault)
        val binding = "b".repeat(64)
        val key = "github-evidence:$binding:"
        store.saveProtectedSynthesisCheckpoint(key + "task_contract", chat, "first-run", buildJsonObject { put("binding", binding) }, appendOnly = true)
        val current = key + "verification_current_" + dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook.digest(binding).take(24)
        store.saveProtectedSynthesisCheckpoint(
            current,
            chat,
            "first-run",
            buildJsonObject {
                put("binding", binding)
                put("phase", "IN_PROGRESS")
            }
        )
        store.saveProtectedSynthesisCheckpoint(
            current,
            chat,
            "next-run",
            buildJsonObject {
                put("binding", binding)
                put("task_state", "PARTIAL")
            }
        )
        val restored = WorkspaceRepository(database, vault).conversationWork(chat)
        assertEquals(1, restored.tasks.size)
        assertEquals("PARTIAL", restored.tasks.single().state)
        assertFalse(restored.tasks.single().completed)
        assertFalse(restored.olderTasks)
        assertTrue(store.conversationWork(chat + 1).tasks.isEmpty())
    }

    @Test fun outcomeSearchOpensTheRetainedTurnAndAvoidsNewerUnrelatedAnswers() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Builds")).toInt()
        val dao = database.agentPersistenceDao()
        val user = dao.insertMessage(MessageV2(chatId = chat, content = "Build this", platformType = null)).toInt()
        val answer = dao.insertMessage(MessageV2(chatId = chat, content = "Built", platformType = "p", currentRunId = "first")).toInt()
        fun attempt(id: String, at: Long) = AgentRun(id, chat, user, answer, "p", "provider", "model", status = "COMPLETED", createdAt = at, displayRole = "DIRECT_REPLY")
        database.agentRunDao().upsert(attempt("first", 1))
        assertEquals(answer, database.agentRunDao().chatsWithRecordedOutcome("COMPLETED").single().messageId)
        database.agentRunDao().upsert(attempt("second", 2))
        assertEquals(user, database.agentRunDao().chatsWithRecordedOutcome("COMPLETED").single().messageId)
        val store = WorkspaceRepository(database, vault)
        store.saveProtectedSynthesisCheckpoint(
            "engineering:scope:decision:1",
            chat,
            "scope",
            buildJsonObject {
                put("kind", "decision")
                put("confidence", "USER_DECISION_NOT_EXECUTION_AUTHORITY")
                put("source_message_id", user)
            },
            engineeringMemory = true
        )
        assertEquals(mapOf(chat to user), store.chatsByOutcome("decision", setOf(chat)))
        assertTrue(store.chatsByOutcome("build", setOf(chat)).isEmpty())
        assertTrue(database.agentRunDao().chatsWithRecordedOutcome("INTERRUPTED").isEmpty())
    }

    @Test fun competingWorkersShareOneDurableTimeGrantAcrossRepositoryRestarts() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Window")).toInt()
        val user = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "Continue", platformType = null)).toInt()
        suspend fun worker(id: String): AgentRun {
            val answer = database.agentPersistenceDao().insertMessage(MessageV2(chatId = chat, content = "", platformType = "p", currentRunId = id, ownershipFence = 3)).toInt()
            return AgentRun(id, chat, user, answer, "p", "CUSTOM", "model", "RUNNING", ownershipFence = 3).also { database.agentRunDao().upsert(it) }
        }
        val first = worker("first")
        val second = worker("second")
        val binding = "a".repeat(64)
        val claims = listOf(first, second).map { owner ->
            async(kotlinx.coroutines.Dispatchers.IO) { WorkspaceRepository(database, vault).claimGitHubWindow(binding, 11, 11, chat, owner.runId) }
        }.map { it.await() }
        assertEquals(1, claims.count { it })
        val winner = if (claims.first()) first else second
        val other = if (claims.first()) second else first
        database.agentRunDao().upsert(winner.copy(status = "COMPLETED"))
        val reopened = WorkspaceRepository(database, vault)
        assertFalse(reopened.claimGitHubWindow(binding, 11, 11, chat, other.runId))
        assertTrue(reopened.claimGitHubWindow(binding, 11, 12, chat, other.runId))
    }

    @Test fun conditionalRecoveryCheckpointCannotReplaceChangedEvidenceOrASupersededOwner() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Recovery")).toInt()
        val user = database.agentPersistenceDao().insertMessage(dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(chatId = chat, content = "Task", platformType = null)).toInt()
        val answer = database.agentPersistenceDao().insertMessage(dev.chungjungsoo.gptmobile.data.database.entity.MessageV2(chatId = chat, content = "", platformType = "profile", currentRunId = "run", ownershipFence = 3)).toInt()
        database.agentRunDao().upsert(dev.chungjungsoo.gptmobile.data.database.entity.AgentRun("run", chat, user, answer, "profile", "CUSTOM", "model", "RUNNING", ownershipFence = 3))
        val repository = WorkspaceRepository(database, vault)
        val first = buildJsonObject { put("state", "WAITING_PROVIDER_LIMIT") }
        val newer = buildJsonObject { put("state", "COMPLETED") }
        val blocked = buildJsonObject { put("state", "BLOCKED_RECOVERY") }
        repository.saveProtectedSynthesisCheckpoint("boundary", chat, "run", first)
        val firstDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(first.toString())
        repository.saveProtectedSynthesisCheckpoint("boundary", chat, "run", newer)
        assertFalse(repository.saveProtectedSynthesisCheckpoint("boundary", chat, "run", blocked, expectedDigest = firstDigest, expectedRunFence = 3))
        assertEquals(newer, repository.protectedSynthesisCheckpoint("boundary"))
        val currentDigest = dev.chungjungsoo.gptmobile.data.research.researchHash(newer.toString())
        assertFalse(repository.saveProtectedSynthesisCheckpoint("boundary", chat, "run", blocked, expectedDigest = currentDigest, expectedRunFence = 2))
        assertEquals(newer, repository.protectedSynthesisCheckpoint("boundary"))
        assertTrue(repository.saveProtectedSynthesisCheckpoint("boundary", chat, "run", blocked, expectedDigest = currentDigest, expectedRunFence = 3))
        assertEquals(blocked, repository.protectedSynthesisCheckpoint("boundary"))
        assertEquals(1, secrets.size)
    }

    @Test fun largeUnicodeReportSurvivesReopenWithoutPlaintextInMetadata() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Checkpoint")).toInt()
        val report = "Private 🌍 evidence ".repeat(5000)
        val payload = buildJsonObject { put("report", report) }
        WorkspaceRepository(database, vault).saveProtectedSynthesisCheckpoint("pass", chat, "run", payload)
        assertTrue(secrets.size > 1)
        assertTrue(secrets.values.all { it.size <= 65_536 })
        assertFalse(database.workspaceDao().get("pass")!!.payload.contains("Private"))
        assertEquals(payload, WorkspaceRepository(database, vault).protectedSynthesisCheckpoint("pass"))
    }

    @Test fun missingOrCorruptChunksAreNeverReturnedAsCompletedEvidence() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Checkpoint")).toInt()
        val repository = WorkspaceRepository(database, vault)
        repository.saveProtectedSynthesisCheckpoint("pass", chat, "run", buildJsonObject { put("report", "Private evidence") })
        val key = secrets.keys.single()
        secrets[key] = "altered".encodeToByteArray()
        assertNull(repository.protectedSynthesisCheckpoint("pass"))
        secrets.clear()
        assertNull(repository.protectedSynthesisCheckpoint("pass"))
    }

    @Test fun replacingCheckpointReleasesPriorChunksAndTemporaryChatsStoreNothing() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Checkpoint")).toInt()
        val temporary = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Temporary", isTemporary = true)).toInt()
        val repository = WorkspaceRepository(database, vault)
        repository.saveProtectedSynthesisCheckpoint("pass", chat, "run", buildJsonObject { put("report", "First") })
        val previous = secrets.keys.toSet()
        repository.saveProtectedSynthesisCheckpoint("pass", chat, "run", buildJsonObject { put("report", "Second") })
        assertTrue(secrets.keys.intersect(previous).isEmpty())
        assertEquals(JsonPrimitive("Second"), repository.protectedSynthesisCheckpoint("pass")?.get("report"))
        val count = secrets.size
        repository.saveProtectedSynthesisCheckpoint("private", temporary, "run", buildJsonObject { put("report", "Do not retain") })
        assertNull(database.workspaceDao().get("private"))
        assertEquals(count, secrets.size)
    }

    private suspend fun terminalOwner(chatId: Int): AgentRun {
        database.messageDao().addMessages(
            MessageV2(id = 1, chatId = chatId, content = "Task", platformType = null),
            MessageV2(id = 2, chatId = chatId, content = "", platformType = "p", linkedMessageId = 1, currentRunId = "run", ownershipFence = 7)
        )
        return AgentRun("run", chatId, 1, 2, "p", "CUSTOM", "model", "FAILED", startedAt = 5, ownershipFence = 7).also { database.agentRunDao().upsert(it) }
    }

    @Test fun terminalCheckpointCompareAndSetRequiresTheExactBytesAndCurrentOwner() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Checkpoint")).toInt()
        val run = terminalOwner(chat)
        val repository = WorkspaceRepository(database, vault)
        val saved = buildJsonObject {
            put("state", "WAITING_PROVIDER_LIMIT")
            put("resume_allowed", true)
            put("draft", "Retained")
        }
        val terminal = buildJsonObject {
            put("state", "FAILED")
            put("resume_allowed", false)
            put("draft", "Retained")
        }
        repository.saveProtectedSynthesisCheckpoint("pass", chat, run.runId, saved)
        val originalRefs = secrets.keys.toSet()
        val digest = WorkspaceRepository.digest(saved.toString())
        assertFalse(repository.finishProviderCheckpoint("pass", chat, run.runId, 8, digest, "FAILED", terminal))
        assertFalse(repository.finishProviderCheckpoint("pass", chat, run.runId, 7, "0".repeat(64), "FAILED", terminal))
        assertFalse(repository.finishProviderCheckpoint("pass", chat, run.runId, 7, digest, "CANCELED", terminal))
        assertEquals(originalRefs, secrets.keys)
        assertEquals(saved, repository.protectedSynthesisCheckpoint("pass"))
        assertTrue(repository.finishProviderCheckpoint("pass", chat, run.runId, 7, digest, "FAILED", terminal))
        assertEquals(terminal, repository.protectedSynthesisCheckpoint("pass"))
        assertTrue(secrets.keys.intersect(originalRefs).isEmpty())
    }

    @Test fun checkpointChangedWhileEncryptingIsRetainedAndUnpublishedChunksAreRemoved() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Checkpoint")).toInt()
        val run = terminalOwner(chat)
        val repository = WorkspaceRepository(database, vault)
        val saved = buildJsonObject {
            put("state", "WAITING_PROVIDER_LIMIT")
            put("resume_allowed", true)
        }
        val newer = buildJsonObject {
            put("state", "WAITING_PROVIDER_LIMIT")
            put("resume_allowed", true)
            put("draft", "New evidence")
        }
        repository.saveProtectedSynthesisCheckpoint("pass", chat, run.runId, saved)
        beforePut = { repository.saveProtectedSynthesisCheckpoint("pass", chat, run.runId, newer) }
        assertFalse(repository.finishProviderCheckpoint("pass", chat, run.runId, 7, WorkspaceRepository.digest(saved.toString()), "FAILED", buildJsonObject { put("state", "FAILED") }))
        assertEquals(newer, repository.protectedSynthesisCheckpoint("pass"))
        assertEquals(1, secrets.size)
    }

    @Test fun supersededOwnerCannotTerminalizeAStillReadableCheckpoint() = runBlocking {
        val chat = database.chatRoomDao().addChatRoom(ChatRoomV2(title = "Checkpoint")).toInt()
        val run = terminalOwner(chat)
        val repository = WorkspaceRepository(database, vault)
        val saved = buildJsonObject {
            put("state", "WAITING_PROVIDER_LIMIT")
            put("resume_allowed", true)
        }
        repository.saveProtectedSynthesisCheckpoint("pass", chat, run.runId, saved)
        beforePut = {
            val message = requireNotNull(database.agentPersistenceDao().rawRecoveryMessage(2))
            database.agentPersistenceDao().rawUpdateMessage(message.copy(currentRunId = "new-run", ownershipFence = 8))
        }
        assertFalse(repository.finishProviderCheckpoint("pass", chat, run.runId, 7, WorkspaceRepository.digest(saved.toString()), "FAILED", buildJsonObject { put("state", "FAILED") }))
        assertEquals(saved, repository.protectedSynthesisCheckpoint("pass"))
        assertEquals(1, secrets.size)
    }
}
