package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.database.entity.AgentRun
import dev.chungjungsoo.gptmobile.data.database.entity.AssistantRevision
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.ToolEvent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResponseRecoveryContextTest {
    @Test fun unknownRecordReturnsScopedIndexAndExecutableCorrection() = runTest {
        val recovery = ResponseRecoveryContext(listOf(run), emptyList(), emptyList())
        val response = recovery.tool().execute("bad", buildJsonObject { put("evidence_id", "invented") })
        assertTrue(response.isError)
        assertFalse(response.dispatched)
        val body = (response.content as ToolResultContent.Json).value.jsonObject
        val correction = body.getValue("correction_call").jsonObject
        assertEquals("read_recovery_context", correction.getValue("tool").jsonPrimitive.content)
        val corrected = recovery.tool().execute("corrected", correction.getValue("arguments").jsonObject)
        assertFalse(corrected.isError)
    }

    @Test fun typedAnswerContinuationAvoidsEmbeddingTheSameDraftInTheRequiredCurrentTask() = runTest {
        var allowed = true
        val answer = "Saved answer paragraph. ".repeat(2000)
        val message = MessageV2(id = 2, chatId = 1, content = answer, platformType = run.profileUid, currentRunId = run.runId)
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), emptyList(), authorization = { allowed })
        val prefix = recovery.authorizedPrefix(384, pagingAvailable = false, answerContinuation = true) as RecoveryPrefix.Allowed
        assertTrue(prefix.text.length <= 384)
        assertFalse(prefix.text.contains("Saved answer paragraph."))
        assertEquals(answer, recovery.authorizedAnswer())
        allowed = false
        assertTrue(recovery.authorizedPrefix(384, pagingAvailable = false, answerContinuation = true) is RecoveryPrefix.Blocked)
    }

    @Test fun compactAnswerContinuationDoesNotReplaceSavedToolReceiptsWithAnAnswerOnlyPrefix() = runTest {
        val message = MessageV2(id = 2, chatId = 1, content = "Saved answer.", platformType = run.profileUid, currentRunId = run.runId)
        val event = ToolEvent("receipt", run.runId, 0, "old-call", null, "Tool", "lookup", "lookup", "{}", "Saved evidence", "TEXT", "COMPLETED")
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), listOf(event))
        val prefix = recovery.authorizedPrefix(384, pagingAvailable = false, answerContinuation = true) as RecoveryPrefix.Allowed
        assertEquals(recovery.prefix(384, pagingAvailable = false), prefix.text)
    }

    @Test fun explicitContinueRestoresAnsweredChoicesBeforeItsFirstToolRoundEvenWithATinyOptionalPrefix() = runTest {
        var allowed = true
        val result = buildJsonObject {
            put("question", "Which failures should be repaired?")
            put("user_answer", "Repair context recovery and saved-page delivery.")
            put("cancelled", false)
        }
        val decision = ToolEvent("decision", run.runId, 0, "choice", null, "Decision", "github_decide", "github_decide", "{}", result.toString(), "JSON", "COMPLETED")
        val recovery = ResponseRecoveryContext(listOf(run), emptyList(), listOf(decision), rootWorkId = "same-task", authorization = { allowed })
        val prefix = recovery.authorizedPrefix(128, pagingAvailable = false) as RecoveryPrefix.Allowed
        assertTrue(prefix.text.contains("Which failures should be repaired?"))
        assertTrue(prefix.text.contains("Repair context recovery and saved-page delivery."))
        assertTrue(prefix.text.contains("not write approval or current verification"))
        allowed = false
        assertTrue(recovery.authorizedPrefix(128) is RecoveryPrefix.Blocked)
    }

    @Test fun aContinuationDraftRetainsExactWhitespaceForItsSavedPrefixIdentity() = runTest {
        val retained = "  Retained paragraph.\n\n"
        val message = MessageV2(id = 2, chatId = 1, content = retained, platformType = run.profileUid, currentRunId = run.runId)
        assertEquals(retained, ResponseRecoveryContext(listOf(run), listOf(message), emptyList()).authorizedAnswer())
        val stopped = message.copy(content = dev.chungjungsoo.gptmobile.util.buildAssistantErrorContent(retained, "Network failure"))
        assertEquals(retained, ResponseRecoveryContext(listOf(run), listOf(stopped), emptyList()).authorizedAnswer())
    }

    @Test fun authorizedAnswerRetainsTheLatestUsableDraftAcrossAnEmptyRetryAndRechecksAccess() = runTest {
        var allowed = true
        val old = AgentRun("retained", 1, 1, 2, "profile", "FREE", "model", status = "FAILED")
        val latest = old.copy(runId = "empty-retry", createdAt = old.createdAt + 1)
        val message = MessageV2(
            id = 2,
            chatId = 1,
            content = "",
            platformType = old.profileUid,
            currentRunId = latest.runId,
            revisions = listOf(AssistantRevision("Saved partial answer.", createdAt = 1, runId = old.runId))
        )
        val recovery = ResponseRecoveryContext(listOf(old, latest), listOf(message), emptyList(), authorization = { allowed })
        assertEquals("Saved partial answer.", recovery.authorizedAnswer())
        assertFalse(recovery.answerCompleted)
        val completed = ResponseRecoveryContext(listOf(old.copy(status = "COMPLETED"), latest), listOf(message), emptyList())
        assertEquals("Saved partial answer.", completed.authorizedAnswer())
        assertTrue(completed.answerCompleted)
        allowed = false
        assertTrue(runCatching { recovery.authorizedAnswer() }.exceptionOrNull() is SavedEvidenceAccessDenied)
    }

    @Test fun recoveryReaderAcceptsDecimalStringOffsetsThroughTheRealToolValidationBoundary() = runTest {
        val message = MessageV2(id = 2, chatId = 1, content = "Retained Portugal history paragraph.", platformType = "old-profile", currentRunId = run.runId)
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), emptyList())
        val tool = ToolExecutionBudget(AgentRunLimits()).bind(recovery.tool())
        val result = tool.execute(
            "string-offset",
            buildJsonObject {
                put("offset", "0")
                put("length", "16000")
            }
        )
        assertFalse(result.isError)
        assertTrue(result.content.toString().contains(message.content))
        val numeric = tool.execute(
            "numeric-offset",
            buildJsonObject {
                put("offset", 0)
                put("length", 16000)
            }
        )
        assertFalse(numeric.isError)
        assertEquals(result.content, numeric.content)
    }

    @Test fun recoveryReaderRejectsInvalidRangesInsteadOfFallingBackToTheStartOfTheCorpus() = runTest {
        val recovery = ResponseRecoveryContext(emptyList(), emptyList(), emptyList())
        val reader = recovery.tool()
        for (value in listOf("-1", "1.5", "1e3", "2147483648", " ", "null")) {
            val result = reader.execute("bad-offset", buildJsonObject { put("offset", value) })
            assertTrue("Accepted invalid offset $value", result.isError)
            assertFalse(result.dispatched)
            assertEquals("INVALID_ARGUMENTS", result.errorCode)
        }
        for (value in listOf("0", "16001", "100000", "-1")) {
            assertTrue(reader.execute("bad-length", buildJsonObject { put("length", value) }).isError)
        }
    }

    @Test fun healthToolsAlwaysPerformAFreshPermissionCheckedReadOnRecovery() = runTest {
        var calls = 0
        val tool = object : AgentTool {
            override val definition = AgentToolDefinition("health_connect_summary", "health", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                calls++
                return AgentToolResult(callId, ToolResultContent.Text("Fresh read with current consent"), false)
            }
        }
        val event = ToolEvent("health-event", "old-run", 0, "old-call", null, "Health", tool.definition.name, tool.definition.name, "{}", "stale data", "TEXT", "COMPLETED")
        val result = ResponseRecoveryContext(emptyList(), emptyList(), listOf(event)).reuseCompletedTool(tool, tool.definition.name, null).execute("new-call", buildJsonObject {})
        assertEquals(1, calls)
        assertFalse(result.sharedResult)
    }

    @Test fun deniedPrefixReturnsTypedFailureWithoutSavedContentOrException() = runTest {
        val context = ResponseRecoveryContext(emptyList(), emptyList(), emptyList(), authorization = { false })
        assertTrue(context.authorizedPrefix(1000) is RecoveryPrefix.Blocked)
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(name = "Primary", apiUrl = "https://provider.example", token = "a", model = "m")
        assertTrue(sameRecoveryDestination(profile, profile.copy(name = "Renamed", isFavorite = true, labels = "new")))
        assertFalse(sameRecoveryDestination(profile, profile.copy(apiUrl = "https://other.example")))
        assertFalse(sameRecoveryDestination(profile, profile.copy(token = "b")))
        assertFalse(sameRecoveryDestination(profile, profile.copy(model = "other")))
        assertTrue(sameRecoveryDestination(profile, profile.copy(temperature = 0.2f, maxTokens = 8000, reasoning = true)))
        assertEquals("", eligibleRecoveryDraft("Error: Saved evidence needs permission"))
        assertEquals("An error in the paper was corrected.", eligibleRecoveryDraft("An error in the paper was corrected."))
    }

    @Test fun researchDeliveryUsesOnlyAuthorizedRetainedSnapshots() = runTest {
        var allowed = true
        val snapshot = dev.chungjungsoo.gptmobile.data.research.ResearchSnapshot("retained research", sources = listOf(dev.chungjungsoo.gptmobile.data.research.ResearchSource("S1", "https://example.org/paper", "Saved paper")))
        val recovery = ResponseRecoveryContext(emptyList(), emptyList(), emptyList(), research = listOf(snapshot), authorization = { allowed })
        assertEquals(snapshot, recovery.researchSnapshotForDelivery())
        allowed = false
        assertTrue(runCatching { recovery.researchSnapshotForDelivery() }.exceptionOrNull() is SavedEvidenceAccessDenied)
    }

    @Test fun mutableGithubContextAndCiReadsRemainFreshDuringMutationRecovery() = runTest {
        for ((name, action) in listOf("github_context" to "repository", "github_ci" to "runs", "github_pr" to "headers")) {
            val arguments = buildJsonObject {
                put("action", action)
                if (name == "github_pr") put("pull_number", 1)
            }
            var reads = 0
            val original = object : AgentTool {
                override val definition = AgentToolDefinition(name, "read", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                    reads++
                    return AgentToolResult(callId, ToolResultContent.Text("fresh"), false)
                }
            }
            val event = ToolEvent("read", run.runId, 0, "old", "connection", "GitHub", name, name, arguments.toString(), "stale", "TEXT", "COMPLETED")
            val wrapper = ResponseRecoveryContext(listOf(run), emptyList(), listOf(event), rootWorkId = "root").reuseCompletedTool(original, name, "connection")
            assertFalse(wrapper.execute("new", arguments).isError)
            assertEquals(1, reads)
        }
    }

    @Test fun unchangedNativeReadRejectionSurvivesContinueWhileANewContractRemainsEligible() = runTest {
        val originalDefinition = AgentToolDefinition("github_read", "Read", buildJsonObject { put("type", "object") })
        val receipt = buildJsonObject {
            put("call_id", "old")
            put("error_code", "INVALID_ARGUMENTS")
            put("phase", "PREFLIGHT_REJECTED")
            put("dispatched", false)
            put("requires_reconciliation", false)
            put("tool_schema_hash", ToolContractFingerprint.schema(originalDefinition.inputSchema))
            put("argument_repair_signature_hash", "a".repeat(64))
            put("argument_repair_attempt", 1)
        }
        val event = ToolEvent("rejected-read", run.runId, 0, "old", "connection", "GitHub", "github_read", "github_read", "{}", ToolResultCheckpoint.encode("Supply ranges or evidence_id.", "TEXT", "Read rejected", executionReceipt = receipt), "CHECKPOINT_V1", "FAILED", isError = true)
        val recovery = ResponseRecoveryContext(listOf(run), emptyList(), listOf(event), rootWorkId = "root")
        var reads = 0
        fun reader(changed: Boolean) = object : AgentTool {
            override val definition = if (changed) {
                originalDefinition.copy(
                    inputSchema = buildJsonObject {
                        put("type", "object")
                        put("additionalProperties", false)
                    }
                )
            } else {
                originalDefinition
            }
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                reads++
                return AgentToolResult(callId, ToolResultContent.Text("Revalidated under the changed contract."), false)
            }
        }
        val restored = recovery.reuseCompletedTool(reader(false), "github_read", "connection").execute("continued", buildJsonObject {})
        assertEquals("INVALID_ARGUMENTS", restored.errorCode)
        assertFalse(restored.dispatched)
        assertEquals(0, reads)
        assertEquals(listOf(receipt), recovery.argumentRepairReceipts())
        assertEquals("continued", restored.callId)
        assertEquals(receipt, restored.executionReceipt)

        val changed = recovery.reuseCompletedTool(reader(true), "github_read", "connection").execute("new-contract", buildJsonObject {})
        assertFalse(changed.isError)
        assertEquals(1, reads)
        val denied = ResponseRecoveryContext(listOf(run), emptyList(), listOf(event), rootWorkId = "root", authorization = { false })
        assertTrue(runCatching { denied.argumentRepairReceipts() }.exceptionOrNull() is SavedEvidenceAccessDenied)
        assertTrue(runCatching { denied.investigationExchanges() }.exceptionOrNull() is SavedEvidenceAccessDenied)
    }

    @Test fun historicalCheckpointIdentityCannotBeBorrowedByAnotherToolEvent() = runTest {
        val receipt = buildJsonObject {
            put("schema", "github.dispatch.v1")
            put("event_id", "ci-event")
            put("run_id", run.runId)
            put("checkpoint_call_id", "saved-jobs")
            put("checkpoint_tool", "github_ci__selected")
            put("checkpoint_shared_result", false)
            put("checkpoint_dispatched", true)
        }
        val event = ToolEvent(
            "ci-event", run.runId, 0, "saved-jobs", "connection", "GitHub", "github_ci", "github_ci__selected",
            """{"action":"jobs","run_id":42}""",
            ToolResultCheckpoint.encode("""{"jobs":[]}""", "JSON", "Saved jobs", executionReceipt = receipt),
            "CHECKPOINT_V1", "COMPLETED"
        )
        suspend fun restored(row: ToolEvent): AgentToolResult =
            ResponseRecoveryContext(listOf(run), emptyList(), listOf(row), rootWorkId = "root")
                .investigationExchanges().single().results.single()
        assertEquals(receipt, restored(event).executionReceipt)
        for (changed in listOf(event.copy(callId = "other"), event.copy(eventId = "other"), event.copy(modelToolName = "github_ci__other"))) {
            val observed = requireNotNull(restored(changed).executionReceipt)
            assertFalse(observed.containsKey("checkpoint_dispatched"))
            assertFalse(observed.containsKey("checkpoint_shared_result"))
            assertFalse(observed.containsKey("checkpoint_call_id"))
        }
    }

    @Test fun blockedSavedMutationIsTypedAndNeverDispatched() = runTest {
        val arguments = buildJsonObject {
            put("action", "commit")
            put("branch", "work")
        }
        val original = object : AgentTool {
            override val definition = AgentToolDefinition("github_commit", "write", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult = error("Unknown mutation cannot be repeated")
        }
        val event = ToolEvent("write", run.runId, 0, "old", "connection", "GitHub", "github_commit", "github_commit", arguments.toString(), null, "TEXT", "CANCELED")
        val result = ResponseRecoveryContext(listOf(run), emptyList(), listOf(event), rootWorkId = "root").reuseCompletedTool(original, "github_commit", "connection").execute("new", arguments)
        assertTrue(result.isError)
        assertFalse(result.dispatched)
        assertEquals("RECONCILIATION_REQUIRED", result.errorCode)
    }

    @Test fun mcpUnknownToolReceiptRequiresLocalCatalogueEvidenceBeforeRepeatingAWrite() = runTest {
        for (localPrecheck in listOf(false, true)) {
            var writes = 0
            val name = "mcp__fixture__create_ticket"
            val original = object : AgentTool {
                override val definition = AgentToolDefinition(name, "Create a ticket", buildJsonObject {})
                override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                    writes++
                    return AgentToolResult(callId, ToolResultContent.Text("Created after local catalogue repair"), false)
                }
            }
            val receipt = buildJsonObject {
                put("schema", if (localPrecheck) "gptmobile.mcp-operation.v1" else "gptmobile.tool-execution.v1")
                put("call_id", "old")
                put("error_code", "UNKNOWN_TOOL")
                put("execution_state", "PRECHECK_REJECTED")
                put("dispatched", false)
                put("requires_reconciliation", false)
                if (localPrecheck) put("dispatch_evidence", "LOCAL_CATALOGUE_PRECHECK")
            }
            val event = ToolEvent(
                "prior", run.runId, 0, "old", "connection", "MCP", "create_ticket", name, "{}",
                ToolResultCheckpoint.encode("Unknown tool", "TEXT", "Unknown tool", executionReceipt = receipt), "CHECKPOINT_V1", "FAILED", isError = true
            )
            val recovered = ResponseRecoveryContext(listOf(run), emptyList(), listOf(event), rootWorkId = "root")
                .reuseCompletedTool(original, "create_ticket", "connection").execute("new", buildJsonObject {})
            assertEquals(localPrecheck, ToolResultCheckpoint.confirmsNoEffect(event))
            assertEquals(if (localPrecheck) 1 else 0, writes)
            assertEquals(!localPrecheck, recovered.isError)
            if (!localPrecheck) assertEquals("RECONCILIATION_REQUIRED", recovered.errorCode)
        }
    }

    private val run = AgentRun("old-run", 1, 1, 2, "old-profile", "LLAMA", "qwen", status = "FAILED")

    @Test fun failedStageRetryUsesAnIndexWithoutInliningTheFailedAnswer() = runTest {
        val failedAnswer = "UNVERIFIED_FAILED_RESPONSE ".repeat(500)
        val message = MessageV2(id = 2, chatId = 1, content = failedAnswer, platformType = "old-profile", currentRunId = run.runId)
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), emptyList())
        val prefix = (recovery.authorizedPrefix(6000, minimalRetry = true) as RecoveryPrefix.Allowed).text
        assertTrue(prefix.length <= 1536)
        assertFalse(prefix.contains("UNVERIFIED_FAILED_RESPONSE"))
        assertTrue(prefix.contains("read_recovery_context"))
        assertTrue(recovery.content.contains(failedAnswer.trimEnd()))
        assertTrue(prefix.contains("Do not repeat completed actions"))
    }

    @Test
    fun completedActionsReuseTheirSavedResultWithoutRunningAgain() = runTest {
        var calls = 0
        val original = object : AgentTool {
            override val definition = AgentToolDefinition("write_file", "Write a file", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                calls++
                return AgentToolResult(callId, ToolResultContent.Text("new result"), false)
            }
        }
        val saved = ToolEvent("e", "old-run", 0, "old-call", "connection", "Workspace", "write_file", "write_file", "{\"path\":\"a.txt\"}", ToolResultCheckpoint.encode("saved result", "TEXT", "Short display"), "CHECKPOINT_V1", "COMPLETED")
        val wrapper = ResponseRecoveryContext(listOf(run), emptyList(), listOf(saved), rootWorkId = "1:1")
            .reuseCompletedTool(original, "write_file", "connection")
        val reused = wrapper.execute(
            "new-call",
            buildJsonObject {
                put("path", "a.txt")
                put("_recovery_effect_id", "e")
            }
        )
        assertEquals(0, calls)
        assertTrue(reused.sharedResult)
        assertEquals("new-call", reused.callId)
        assertEquals("saved result", (reused.content as ToolResultContent.Text).text)
        wrapper.execute("other-call", buildJsonObject { put("path", "b.txt") })
        assertEquals(1, calls)
    }

    @Test
    fun oneCharacterUnicodePageAlwaysAdvances() = runTest {
        val message = MessageV2(id = 2, chatId = 1, content = "😀", platformType = "p", currentRunId = "old-run")
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), emptyList())
        val offset = recovery.content.indexOf("😀")
        val result = recovery.tool().execute(
            "read",
            buildJsonObject {
                put("offset", offset)
                put("length", 1)
            }
        )
        val page = (result.content as ToolResultContent.Json).value.jsonObject
        assertEquals(offset + 2, page.getValue("next_offset").jsonPrimitive.int)
        assertEquals("😀", page.getValue("saved_work").jsonPrimitive.content)
    }

    @Test
    fun retriesUseOriginalRevisionAndFullToolResearch() = runTest {
        val original = "Partial answer with https://example.org/source."
        val payload = "Evidence " + "x".repeat(70000) + " unique final evidence"
        val messages = listOf(
            MessageV2(id = 1, chatId = 1, content = "Research question", platformType = null),
            MessageV2(id = 2, chatId = 1, content = "New draft", platformType = "other-profile", currentRunId = "new-run", revisions = listOf(AssistantRevision(original, createdAt = 1, runId = "old-run")))
        )
        val event = ToolEvent("e", "old-run", 0, "call", null, "Search", "web_search", "web_search", "{\"query\":\"subject\"}", ToolResultCheckpoint.encode(payload, "TEXT", "Shortened excerpt"), "CHECKPOINT_V1", "COMPLETED")
        val recovery = ResponseRecoveryContext(listOf(run), messages, listOf(event))
        assertTrue(recovery.prefix(1000).contains(original))
        assertFalse(recovery.content.contains("New draft"))
        val recovered = StringBuilder()
        var offset = 0
        do {
            val result = recovery.tool().execute(
                "read",
                buildJsonObject {
                    put("offset", offset)
                    put("length", 8000)
                }
            )
            val value = (result.content as ToolResultContent.Json).value.jsonObject
            recovered.append(value.getValue("saved_work").jsonPrimitive.content)
            offset = value.getValue("next_offset").jsonPrimitive.int
        } while (offset < recovery.content.length)
        assertEquals(recovery.content, recovered.toString())
        assertTrue(recovered.contains(payload))
    }

    @Test
    fun unicodePaginationAndPendingActionsRetainTheirStatus() = runTest {
        val message = MessageV2(id = 2, chatId = 1, content = "😀".repeat(40000), platformType = "p", currentRunId = "old-run")
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), emptyList())
        var offset = 0
        val restored = StringBuilder()
        while (offset < recovery.content.length) {
            val result = recovery.tool().execute(
                "read",
                buildJsonObject {
                    put("offset", offset)
                    put("length", 7999)
                }
            )
            val page = (result.content as ToolResultContent.Json).value.jsonObject
            val text = page.getValue("saved_work").jsonPrimitive.content
            assertFalse(text.lastOrNull()?.isHighSurrogate() == true)
            restored.append(text)
            offset = page.getValue("next_offset").jsonPrimitive.int
        }
        assertEquals(recovery.content, restored.toString())
        assertTrue(recovery.prefix(500).contains("unknown outcome"))
    }

    @Test fun sameArgumentsInANewTaskDoNotSuppressNewIntentAndUnknownEffectsAreBlocked() = runTest {
        var calls = 0
        val original = object : AgentTool {
            override val definition = AgentToolDefinition("write_file", "Write", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                calls++
                return AgentToolResult(callId, ToolResultContent.Text("new"), false)
            }
        }
        val saved = ToolEvent("effect", run.runId, 0, "old", "connection", "Workspace", "write_file", "write_file", "{}", null, "TEXT", "CANCELED")
        ResponseRecoveryContext(listOf(run), emptyList(), listOf(saved)).reuseCompletedTool(original, "write_file", "connection").execute("new", buildJsonObject {})
        assertEquals(1, calls)
        val resumed = ResponseRecoveryContext(listOf(run), emptyList(), listOf(saved), rootWorkId = "1:1").reuseCompletedTool(original, "write_file", "connection")
        assertTrue(resumed.execute("resume", buildJsonObject { put("_recovery_effect_id", "effect") }).isError)
        assertEquals(1, calls)
    }

    @Test fun chatOnlyRecoveryUsesBoundedViewAndReportsOmissionWithoutAdvertisingUnavailableTool() {
        val message = MessageV2(id = 2, chatId = 1, content = "evidence ".repeat(10000), platformType = "p", currentRunId = run.runId)
        val view = ResponseRecoveryContext(listOf(run), listOf(message), emptyList()).prefix(1000, pagingAvailable = false)
        assertTrue(view.length < 2000)
        assertTrue(view.contains("Omitted"))
        assertFalse(view.contains("with read_recovery_context"))
    }

    @Test fun revocationBlocksLaterPagesAndSavedReceiptReuseWithoutExecutingMutation() = runTest {
        var allowed = true
        var writes = 0
        val message = MessageV2(id = 2, chatId = 1, content = "sensitive fixture", platformType = "p", currentRunId = "old-run")
        val recovery = ResponseRecoveryContext(listOf(run), listOf(message), emptyList(), rootWorkId = "1:1", authorization = { allowed })
        val reader = recovery.tool()
        assertFalse(reader.execute("before", buildJsonObject {}).isError)
        val mutation = object : AgentTool {
            override val definition = AgentToolDefinition("write_file", "write", buildJsonObject {})
            override suspend fun execute(callId: String, arguments: kotlinx.serialization.json.JsonObject): AgentToolResult {
                writes++
                return AgentToolResult(callId, ToolResultContent.Text("written"), false)
            }
        }
        val wrapper = recovery.reuseCompletedTool(mutation, "write_file", "connection")
        allowed = false
        assertFalse(recovery.isAuthorized())
        val blocked = reader.execute("after", buildJsonObject {})
        assertTrue(blocked.isError)
        assertFalse(blocked.content.toString().contains("sensitive fixture"))
        assertTrue(wrapper.execute("write", buildJsonObject {}).isError)
        assertEquals(0, writes)
    }
}
