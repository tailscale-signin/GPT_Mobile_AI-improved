package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubResultViews
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubArgumentAdmissionTest {
    @Test fun comparisonSchemaRequiresABaseAndOffersOnlyLocalDiscoveryForADisplacedAction() {
        val missing = args("""{"action":"changes","owner":"team","repo":"project"}""")
        val supplied = JsonObject(missing + ("base_sha" to JsonPrimitive("main")))
        for (operation in listOf("github_context", "github_context_inspect")) {
            val full = GitHubOperationTool.definition(operation, "${operation}__selected")
            val projected = requireNotNull(GitHubActionSchema.project(full, "changes"))
            for (definition in listOf(full, projected)) {
                assertTrue(ToolArgumentValidator.errors(missing, definition.inputSchema).isNotEmpty())
                assertTrue(ToolArgumentValidator.errors(supplied, definition.inputSchema).isEmpty())
                assertTrue(ToolArgumentValidator.errors(args("""{"view_cursor":"issued"}"""), definition.inputSchema).isEmpty())
                val failure = ToolArgumentValidator.rejection("no-base", definition.name, missing, definition.inputSchema)
                assertFalse(failure.dispatched)
                assertEquals(JsonArray(listOf(JsonPrimitive("base_sha"))), failure.executionReceipt?.get("missing_fields"))
                assertNull(((failure.content as ToolResultContent.Json).value as JsonObject)["correction_call"])
            }
            for (allowed in listOf("{}", """{"action":"status"}""", """{"action":"resolve","owner":"team","repo":"project"}""")) {
                assertTrue(ToolArgumentValidator.errors(args(allowed), full.inputSchema).isEmpty())
            }
            val displaced = requireNotNull(GitHubActionSchema.project(full, "status"))
            fun correction(input: JsonObject): JsonObject? {
                val failure = ToolArgumentValidator.rejection("wrong-action", displaced.name, input, displaced.inputSchema)
                assertFalse(failure.dispatched)
                return ((failure.content as ToolResultContent.Json).value as JsonObject)["correction_call"] as? JsonObject
            }
            val lookup = requireNotNull(correction(missing))
            assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), lookup["tool"])
            assertEquals(args("""{"action":"changes","names":["${full.name}"],"catalog_only":true}"""), lookup["arguments"])
            assertEquals(lookup, correction(supplied))
            assertNull(correction(JsonObject(missing - "owner")))
            assertNull(correction(JsonObject(missing + ("view_cursor" to JsonPrimitive("issued")))))
            assertNull(correction(JsonObject(missing + ("action" to JsonPrimitive("commit")))))
        }
    }

    @Test fun staleRefPatternRequestsOnlyTheOriginalLocalContract() {
        val full = GitHubOperationTool.definition("github_context", "github_context__selected")
        val input = args("""{"action":"checks","owner":"team","repo":"project","ref":"feature/topic"}""")
        val projected = requireNotNull(GitHubActionSchema.project(full, "checks")).inputSchema
        val fields = projected.getValue("properties") as JsonObject
        val stale = JsonObject(projected + ("properties" to JsonObject(fields + ("ref" to args("""{"type":"string","pattern":"^[a-f0-9]{40}$"}""")))))
        assertTrue(ToolArgumentValidator.errors(input, projected).isEmpty())
        assertTrue(ToolArgumentValidator.errors(input, stale).isNotEmpty())
        val failure = ToolArgumentValidator.rejection("wrong-pattern", full.name, input, stale)
        assertFalse(failure.dispatched)
        val lookup = ((failure.content as ToolResultContent.Json).value as JsonObject)["correction_call"] as JsonObject
        assertEquals(JsonPrimitive(ProgressiveToolCatalog.NAME), lookup["tool"])
        assertEquals(args("""{"action":"checks","names":["github_context__selected"],"catalog_only":true}"""), lookup["arguments"])
        val incomplete = ToolArgumentValidator.rejection("unknown-owner", full.name, JsonObject(input - "owner"), stale)
        assertNull(((incomplete.content as ToolResultContent.Json).value as JsonObject)["correction_call"])
    }

    @Test fun refRecoveryNeverOffersAnActionMissingFromTheSelectedFacade() {
        val tool = GitHubOperationTool.definition("github_context_inspect", "github_context_inspect__selected")
        val input = args("""{"action":"index","owner":"team","repo":"project","ref":"feature/topic"}""")
        assertTrue(ToolArgumentValidator.errors(input, tool.inputSchema).isNotEmpty())
        val rejected = ToolArgumentValidator.rejection("compact-index", tool.name, input, tool.inputSchema)
        assertFalse(rejected.dispatched)
        assertNull(((rejected.content as ToolResultContent.Json).value as JsonObject)["correction_call"])
    }

    @Test fun commitChecksPreserveStringRefsInBothAdvertisedSchemas() = runBlocking {
        for (projected in listOf(false, true)) {
            val backend = RecordingBackend()
            val native = GitHubOperationTool("github_context", backend, "check-ref", "github_context__selected")
            val definition = if (projected) requireNotNull(GitHubActionSchema.project(native.definition, "checks")) else native.definition
            val tool = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bindPresented(native, definition)
            val input = args("""{"action":"checks","owner":"test","repo":"project","ref":"12345"}""")
            val invalid = JsonObject(input + ("ref" to JsonPrimitive(12345)))
            assertTrue(ToolArgumentValidator.errors(invalid, definition.inputSchema).isNotEmpty())
            assertTrue(ToolArgumentValidator.errors(input, definition.inputSchema).isEmpty())
            assertFalse(tool.execute("check-ref", input).isError)
            assertEquals(input["ref"], backend.calls.single()["ref"])
            assertEquals(JsonPrimitive("get_commit_status_summary"), backend.calls.single()["action"])
        }
    }

    @Test fun fullAndProjectedRangesRejectConflictingFiniteLimitsAndNormalizeBoundedEof() = runBlocking {
        for (projected in listOf(false, true)) {
            val backend = RecordingBackend()
            val native = GitHubOperationTool("github_read", backend, "range-contract", "github_read__selected")
            val definition = if (projected) requireNotNull(GitHubActionSchema.project(native.definition, "ranges")) else native.definition
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1))
            val tool = budget.bindPresented(native, definition)
            for (end in listOf(-2, 10, 21)) {
                val invalid = args("""{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":$end,"max_lines":20}]}""")
                assertTrue(ToolArgumentValidator.errors(invalid, definition.inputSchema).isNotEmpty())
                val result = tool.execute("invalid-$end", invalid)
                assertEquals("INVALID_ARGUMENTS", result.errorCode)
                if (end > 0) {
                    val body = (result.content as ToolResultContent.Json).value as JsonObject
                    val correction = body.getValue("correction_call") as JsonObject
                    val intended = args("""{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":${minOf(end, 20)}}]}""")
                    assertEquals(intended, correction["arguments"])
                }
                assertFalse(result.dispatched)
                assertFalse(result.toolCallBudgetExhausted)
                assertEquals(0, budget.usedCalls())
                assertTrue(backend.calls.isEmpty())
            }
            val corrected = args("""{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"max_lines":20}]}""")
            val boundedEof = args("""{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":-1,"max_lines":20}]}""")
            assertTrue(ToolArgumentValidator.errors(boundedEof, definition.inputSchema).isNotEmpty())
            val result = tool.execute("bounded-eof", boundedEof)
            assertFalse(result.isError)
            assertTrue(result.dispatched)
            assertEquals(1, budget.usedCalls())
            assertEquals(corrected["ranges"], backend.calls.single()["ranges"])

            // The inclusive range 1..20 and max_lines=20 describe the same
            // read. Preserve its exact end, and charge the one real dispatch.
            val same = args("""{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":20,"max_lines":20}]}""")
            val equivalent = args("""{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"end_line":20}]}""")
            val fresh = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1))
            val accepted = fresh.bindPresented(native, definition).execute("equivalent", same)
            assertFalse(accepted.isError)
            assertTrue(accepted.dispatched)
            assertEquals(1, fresh.usedCalls())
            assertEquals(2, backend.calls.size)
            assertEquals(equivalent["ranges"], backend.calls.last()["ranges"])
        }
    }

    @Test fun fullAndProjectedRangesPreserveDefaultsEofAndInclusiveLimits() = runBlocking {
        val ranges = listOf(
            """{"path":"README.md"}""",
            """{"path":"README.md","start_line":20,"end_line":-1}""",
            """{"path":"README.md","start_line":2001,"end_line":4000}""",
            """{"path":"README.md","start_line":20,"max_lines":2000,"start_offset":3}"""
        )
        for (projected in listOf(false, true)) {
            for (range in ranges) {
                val backend = RecordingBackend()
                val native = GitHubOperationTool("github_read", backend, "range-defaults", "github_read__selected")
                val definition = if (projected) requireNotNull(GitHubActionSchema.project(native.definition, "ranges")) else native.definition
                val input = args("""{"action":"ranges","ranges":[$range]}""")
                assertTrue(ToolArgumentValidator.errors(input, definition.inputSchema).isEmpty())
                assertTrue(GitHubOperationArguments.errors("github_read", input).isEmpty())
                val result = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bindPresented(native, definition).execute("read", input)
                assertFalse(result.isError)
                assertEquals(input["ranges"], backend.calls.single()["ranges"])
            }
            val definition = GitHubOperationTool.definition("github_read")
            val presented = if (projected) requireNotNull(GitHubActionSchema.project(definition, "ranges")) else definition
            for (range in listOf("""{"path":"README.md","max_lines":0}""", """{"path":"README.md","max_lines":2001}""", """{"path":"README.md","end_line":-2}""", """{"path":"README.md","start_offset":-1}""")) {
                assertTrue(range, ToolArgumentValidator.errors(args("""{"action":"ranges","ranges":[$range]}"""), presented.inputSchema).isNotEmpty())
            }
        }
    }

    @Test fun ciSemanticRulesIdentifyOnlyTheActualFailedFieldsWithoutValues() {
        data class Case(val input: String, val rule: GitHubOperationArguments.CiRule, val fields: Set<String>)
        val cases = listOf(
            Case("""{"action":"runs","branch":"refs/tags/private-release"}""", GitHubOperationArguments.CiRule.BRANCH_NAME, setOf("branch")),
            Case("""{"action":"runs","head_sha":"private-head"}""", GitHubOperationArguments.CiRule.COMMIT_SHA, setOf("head_sha")),
            Case("""{"action":"logs","job_id":0}""", GitHubOperationArguments.CiRule.POSITIVE_ID, setOf("job_id")),
            Case("""{"action":"definitions","workflow_id":"../private.yml"}""", GitHubOperationArguments.CiRule.WORKFLOW_SELECTOR, setOf("workflow_id")),
            Case("""{"action":"logs"}""", GitHubOperationArguments.CiRule.MISSING_SELECTOR, setOf("job_id")),
            Case("""{"action":"runs","inputs":{"private-key":"private-value"}}""", GitHubOperationArguments.CiRule.UNUSED_FIELD, setOf("inputs")),
            Case("""{"action":"logs","job_id":7,"start_line":0}""", GitHubOperationArguments.CiRule.LOG_START, setOf("start_line")),
            Case("""{"action":"logs","job_id":7,"start_line":20,"end_line":10}""", GitHubOperationArguments.CiRule.LOG_ORDER, setOf("start_line", "end_line")),
            Case("""{"action":"logs","job_id":7,"start_line":20,"end_line":2020}""", GitHubOperationArguments.CiRule.LOG_SPAN, setOf("start_line", "end_line"))
        )
        for (case in cases) {
            val input = args(case.input)
            val ci = linkedSetOf<GitHubOperationArguments.CiRejection>()
            val errors = GitHubOperationArguments.errors("github_ci", input, ciRejections = ci)
            assertEquals(1, errors.size)
            assertEquals(setOf(GitHubOperationArguments.CiRejection(case.rule, case.fields)), ci)
            val definition = GitHubOperationTool.definition("github_ci", "github_ci__selected")
            val result = ToolArgumentValidator.rejection("ci-rule", definition.name, input, definition.inputSchema, errors, ciRejections = ci)
            assertEquals(JsonArray(listOf(JsonPrimitive(case.rule.name))), result.executionReceipt?.get("semantic_ci_rules"))
            assertEquals(JsonArray(case.fields.sorted().map(::JsonPrimitive)), result.executionReceipt?.get("validation_field_names"))
            assertFalse(result.executionReceipt.toString().contains("private"))
            assertFalse(result.dispatched)
        }
        val ci = linkedSetOf<GitHubOperationArguments.CiRejection>()
        assertTrue(GitHubOperationArguments.errors("github_ci", args("""{"action":"logs","job_id":7,"start_line":20,"end_line":2019}"""), ciRejections = ci).isEmpty())
        assertTrue(ci.isEmpty())
        GitHubOperationArguments.errors("github_context", args("""{"branch":"refs/tags/private-release"}"""), ciRejections = ci)
        assertTrue(ci.isEmpty())
    }

    @Test fun actualCiSemanticRepairKeepsItsTypedRuleAndWaitsForANewValidProposal() = runBlocking {
        val backend = RecordingBackend()
        val native = GitHubOperationTool("github_ci", backend, "ci-repair", "github_ci__selected")
        val invalid = args("""{"action":"logs","job_id":7,"start_line":20,"end_line":10}""")
        val scope = ToolArgumentRepairScope()
        withContext(scope) {
            repeat(2) { index ->
                val result = native.execute("invalid-$index", invalid)
                assertFalse(result.dispatched)
                assertEquals("INVALID_ARGUMENTS", result.errorCode)
                assertEquals(JsonArray(listOf(JsonPrimitive("LOG_ORDER"))), result.executionReceipt?.get("semantic_ci_rules"))
                assertEquals(JsonPrimitive(index + 1), result.executionReceipt?.get("argument_repair_attempt"))
                assertEquals(JsonPrimitive(index == 1), result.executionReceipt?.get("argument_repair_exhausted"))
                assertTrue(backend.calls.isEmpty())
            }
            val corrected = args("""{"action":"logs","job_id":7,"start_line":20,"end_line":30}""")
            assertFalse(native.execute("corrected", corrected).isError)
            assertEquals(1, backend.calls.size)
            assertEquals(corrected["job_id"], backend.calls.single()["job_id"])
            assertEquals(corrected["start_line"], backend.calls.single()["start_line"])
            assertEquals(corrected["end_line"], backend.calls.single()["end_line"])
        }
    }

    @Test fun unknownConclusionValuesStayRejectedWithoutSemanticOrAutomaticCorrectionClaims() = runBlocking {
        val backend = RecordingBackend()
        val native = GitHubOperationTool("github_ci", backend, "ci-schema", "github_ci__selected")
        val input = args("""{"action":"runs","branch":"main","conclusion":"private-result","status":"private-state","per_page":30}""")
        val result = native.execute("unknown-field", input)
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertFalse(result.dispatched)
        assertEquals(JsonPrimitive(1), result.executionReceipt?.get("unknown_field_count"))
        assertNull(result.executionReceipt?.get("semantic_ci_rules"))
        assertNull(((result.content as ToolResultContent.Json).value as JsonObject)["correction_call"])
        assertTrue(backend.calls.isEmpty())
        for (definition in listOf(native.definition, requireNotNull(GitHubActionSchema.project(native.definition, "runs")))) {
            assertTrue(definition.description.contains("status"))
            assertFalse("conclusion" in (definition.inputSchema["properties"] as JsonObject))
        }
    }

    @Test fun lastAdmittedSemanticFailureRetainsBudgetSnapshotAndTheNextCallStillStops() = runBlocking {
        val backend = RecordingBackend()
        val native = GitHubOperationTool("github_ci", backend, "ci-final-admission", "github_ci__selected")
        val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 32), initialCalls = 31)
        val tool = budget.bind(native)
        val result = tool.execute("last-admitted", args("""{"action":"logs","job_id":7,"start_line":20,"end_line":10}"""))
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertFalse(result.dispatched)
        assertTrue(result.toolCallBudgetExhausted)
        assertEquals(32, result.toolCallBudgetUsed)
        assertEquals(32, result.toolCallBudgetLimit)
        assertEquals(JsonArray(listOf(JsonPrimitive("LOG_ORDER"))), result.executionReceipt?.get("semantic_ci_rules"))
        val denied = tool.execute("denied", args("""{"action":"logs","job_id":7,"start_line":20,"end_line":30}"""))
        assertEquals("BUDGET_EXHAUSTED", denied.errorCode)
        assertFalse(denied.dispatched)
        assertTrue(denied.toolCallBudgetExhausted)
        assertNull(denied.executionReceipt?.get("semantic_ci_rules"))
        assertEquals(32, budget.usedCalls())
        assertTrue(backend.calls.isEmpty())

        val separate = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1)).bind(native)
        val success = separate.execute("successful-last-call", args("""{"action":"logs","job_id":7,"start_line":20,"end_line":30}"""))
        assertFalse(success.isError)
        assertTrue(success.dispatched)
        assertTrue(success.toolCallBudgetExhausted)
        assertEquals(1, backend.calls.size)
    }

    @Test fun listPageSizeCorrectionPreservesFiltersAndRequiresAValidBoundedRead() {
        val definition = GitHubOperationTool.definition("github_pr", "github_pr__selected")
        val good = args("""{"action":"list","state":"open","per_page":30}""")
        for (presented in listOf(definition, requireNotNull(GitHubActionSchema.project(definition, "list")))) {
            fun correction(arguments: JsonObject): JsonObject? {
                val result = ToolArgumentValidator.rejection("bad", presented.name, arguments, presented.inputSchema)
                assertFalse(result.dispatched)
                return ((result.content as ToolResultContent.Json).value as JsonObject)["correction_call"] as? JsonObject
            }
            val quoted = JsonObject(good + ("per_page" to JsonPrimitive("30")))
            assertEquals(good, correction(quoted)?.get("arguments"))
            for (literal in listOf("0", "101", "+3", "ten")) {
                assertNull(correction(JsonObject(quoted + ("per_page" to JsonPrimitive(literal)))))
            }
            assertNull(correction(JsonObject(quoted + ("view_cursor" to JsonPrimitive("cursor")))))
            assertNull(correction(JsonObject(quoted + ("unexpected" to JsonPrimitive("value")))))
        }
    }

    @Test fun missingIssueSelectorPreservesExplicitInventoryFiltersWithoutSkippingEarlierPages() {
        val definition = GitHubOperationTool.definition("github_issue", "github_issue__selected")
        val invalid = args("""{"action":"context","owner":"team","repo":"project","state":"open","page":4,"per_page":100,"response_detail":"compact","verify_live":true}""")
        val expected = args("""{"action":"list","owner":"team","repo":"project","state":"open","page":1,"per_page":100,"response_detail":"compact","verify_live":true}""")
        assertTrue(ToolArgumentValidator.errors(invalid, definition.inputSchema).isNotEmpty())
        val result = ToolArgumentValidator.rejection("missing-issue", definition.name, invalid, definition.inputSchema)
        assertEquals("INVALID_ARGUMENTS", result.errorCode)
        assertFalse(result.dispatched)
        val body = (result.content as ToolResultContent.Json).value as JsonObject
        val correction = body.getValue("correction_call") as JsonObject
        assertEquals(JsonPrimitive(definition.name), correction["tool"])
        assertEquals(expected, correction["arguments"])
        assertTrue(ToolArgumentValidator.errors(expected, definition.inputSchema).isEmpty())
        assertTrue(GitHubOperationArguments.errors("github_issue", expected).isEmpty())

        val incomplete = JsonObject(invalid - "repo")
        val refused = ToolArgumentValidator.rejection("incomplete-repo", definition.name, incomplete, definition.inputSchema)
        assertFalse(refused.dispatched)
        assertNull(((refused.content as ToolResultContent.Json).value as JsonObject)["correction_call"])
    }

    @Test fun savedViewCursorIsExclusiveInFullProjectedAndInspectSchemas() {
        val cases = listOf(
            Triple("github_context", "branches", """{"action":"branches","page":1}"""),
            Triple("github_pr", "list", """{"action":"list","state":"open"}"""),
            Triple("github_issue", "list", """{"action":"list","state":"open"}"""),
            Triple("github_ci", "runs", """{"action":"runs","page":1}"""),
            Triple("github_read", "ranges", """{"action":"ranges","ranges":[{"path":"README.md","start_line":1,"max_lines":10}]}"""),
            Triple("github_search", "search", """{"action":"search","query":"README"}""")
        )
        for ((operation, action, freshSource) in cases) {
            val full = GitHubOperationTool.definition(operation, "${operation}__selected")
            val projected = requireNotNull(GitHubActionSchema.project(full, action))
            val variants = if (operation in setOf("github_context", "github_pr")) {
                listOf(full, projected, GitHubOperationTool.definition("${operation}_inspect", "${operation}_inspect__selected"))
            } else {
                listOf(full, projected)
            }
            val cursor = args("""{"view_cursor":"saved:1:2048"}""")
            val fresh = args(freshSource)
            for (definition in variants) {
                val schema = definition.inputSchema
                // Both a field-presence projection and an absence predicate can
                // express exclusivity. Validate behavior rather than duplicating
                // the entire inventory in each alternate schema branch.
                assertTrue(ToolArgumentValidator.errors(args("""{"view_cursor":42}"""), schema).isNotEmpty())
                if (operation == "github_read") {
                    assertTrue(ToolArgumentValidator.errors(args("""{"action":"ranges"}"""), schema).isNotEmpty())
                    assertTrue(ToolArgumentValidator.errors(args("""{"evidence_id":" "}"""), schema).isNotEmpty())
                    assertTrue(ToolArgumentValidator.errors(args("""{"evidence_id":"saved-source"}"""), schema).isEmpty())
                }
                if (definition.name.startsWith("github_pr_inspect")) {
                    assertTrue(ToolArgumentValidator.errors(args("""{"action":"headers"}"""), schema).isNotEmpty())
                    assertTrue(ToolArgumentValidator.errors(args("""{"action":"context","pull_number":2}"""), schema).isEmpty())
                    assertTrue(ToolArgumentValidator.errors(args("""{"state":"open","page":1}"""), schema).isEmpty())
                }
                val cursorField = ((schema["properties"] as JsonObject)["view_cursor"] as JsonObject)
                val guidance = (cursorField["description"] as? JsonPrimitive)?.content.orEmpty()
                assertTrue("${definition.name} documents exact issued cursors", guidance.contains("exact issued"))
                assertTrue("${definition.name} documents exclusive continuation", guidance.contains("ONLY field"))
                assertTrue("${definition.name} accepts issued cursor", ToolArgumentValidator.errors(cursor, schema).isEmpty())
                assertTrue("${definition.name} rejects mixed cursor", ToolArgumentValidator.errors(JsonObject(fresh + cursor), schema).isNotEmpty())
                assertTrue("${definition.name} rejects cursor with repository", ToolArgumentValidator.errors(args("""{"view_cursor":"saved:1:2048","owner":"team","repo":"project"}"""), schema).isNotEmpty())
                if (!definition.name.contains("_inspect") || action == "branches" || action == "list") {
                    assertTrue("${definition.name} accepts ordinary action", ToolArgumentValidator.errors(fresh, schema).isEmpty())
                }
            }
        }
    }

    private fun args(value: String) = Json.parseToJsonElement(value) as JsonObject

    @Test fun mixedJobsCallUsesOnlyThePageIssuedByTheSameRunAndAlias() = runBlocking {
        val backend = RecordingBackend(buildJsonObject { put("detail", "job detail ".repeat(1500)) })
        val native = GitHubOperationTool("github_ci", backend, "jobs-page", "github_ci__selected", views = GitHubResultViews(pageBytes = 2048))
        val tool = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 4)).bind(native)
        val name = tool.definition.name
        val jobs = args("""{"action":"jobs","run_id":4500000000}""")
        val original = ProviderEvent.ToolCall("list", name, jobs)
        val listed = tool.execute(original.callId, jobs)
        val envelope = (listed.content as ToolResultContent.Json).value as JsonObject
        val page = (envelope.getValue("continuation_call") as JsonObject).getValue("arguments") as JsonObject
        val mixed = ProviderEvent.ToolCall("page", name, JsonObject(jobs + page)).captureProviderInvocation()
        val history = listOf(AgentToolExchange(listOf(original), listOf(listed)))
        val registered = mapOf(name to tool)
        val resolved = GitHubRecoveryCalls.resolve(mixed, history, registered)
        assertEquals(mixed.providerInvocation(), resolved.providerInvocation())
        assertEquals(page, resolved.arguments)
        val saved = tool.execute(resolved.callId, resolved.arguments)
        assertFalse(saved.isError)
        assertFalse(saved.dispatched)
        val next = ((saved.content as ToolResultContent.Json).value as JsonObject).getValue("continuation_call") as JsonObject
        val nextPage = next.getValue("arguments") as JsonObject
        val nextMixed = ProviderEvent.ToolCall("next", name, JsonObject(jobs + nextPage))
        assertEquals(nextMixed, GitHubRecoveryCalls.resolve(nextMixed, history, registered))
        val nextCall = GitHubRecoveryCalls.resolve(nextMixed, history + AgentToolExchange(listOf(resolved), listOf(saved)), registered)
        assertEquals(nextPage, nextCall.arguments)
        val nextResult = tool.execute(nextCall.callId, nextCall.arguments)
        assertFalse(nextResult.isError)
        assertFalse(nextResult.dispatched)
        assertEquals(1, backend.calls.size)
        for (unproven in listOf(
            mixed.copy(arguments = JsonObject(mixed.arguments + ("run_id" to JsonPrimitive(9)))),
            mixed.copy(arguments = JsonObject(mixed.arguments + ("view_cursor" to JsonPrimitive("invented:0:1536")))),
            mixed.copy(arguments = JsonObject(mixed.arguments + ("repo" to JsonPrimitive("other")))),
            mixed.copy(arguments = JsonObject(mixed.arguments + ("action" to JsonPrimitive("cancel"))))
        )) {
            assertEquals(unproven, GitHubRecoveryCalls.resolve(unproven, history, registered))
        }
        for (unproven in listOf(
            AgentToolExchange(listOf(original.copy(name = "github_ci__other")), listOf(listed)),
            AgentToolExchange(listOf(original), listOf(listed.copy(callId = "unrelated"))),
            AgentToolExchange(listOf(original), listOf(listed.copy(isError = true)))
        )) {
            assertEquals(mixed, GitHubRecoveryCalls.resolve(mixed, listOf(unproven), registered))
        }
    }

    @Test fun mixedJobsPrecheckOffersTheSameFreshReadEvenAfterRepairExhaustion() = runBlocking {
        for (projected in listOf(false, true)) {
            val backend = RecordingBackend()
            val native = GitHubOperationTool("github_ci", backend, "jobs-repair", "github_ci__selected")
            val definition = if (projected) requireNotNull(GitHubActionSchema.project(native.definition, "jobs")) else native.definition
            val budget = ToolExecutionBudget(AgentRunLimits(maxToolCalls = 1))
            val tool = budget.bindPresented(native, definition)
            val jobs = args("""{"action":"jobs","run_id":4500000000}""")
            val mixed = JsonObject(jobs + ("view_cursor" to JsonPrimitive("unknown:0:1536")))
            repeat(2) { index ->
                val rejected = tool.execute("reject-$index", mixed)
                assertEquals("INVALID_ARGUMENTS", rejected.errorCode)
                assertFalse(rejected.dispatched)
                assertEquals(JsonPrimitive(index + 1), rejected.executionReceipt?.get("argument_repair_attempt"))
                assertEquals(JsonPrimitive(index == 1), rejected.executionReceipt?.get("argument_repair_exhausted"))
                val body = (rejected.content as ToolResultContent.Json).value as JsonObject
                val correction = body.getValue("correction_call") as JsonObject
                assertEquals(JsonPrimitive(definition.name), correction["tool"])
                assertEquals(jobs, correction["arguments"])
            }
            assertEquals(0, budget.usedCalls())
            assertTrue(backend.calls.isEmpty())
            assertFalse(tool.execute("corrected", jobs).isError)
            assertEquals(1, backend.calls.size)
            assertEquals(jobs["run_id"], backend.calls.single()["run_id"])
        }
    }

    private class RecordingBackend(private val response: JsonObject = buildJsonObject { put("ok", true) }) : AgentTool {
        val calls = mutableListOf<JsonObject>()
        override val definition = AgentToolDefinition("github", "Fixture backend", buildJsonObject {})
        override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
            calls += arguments
            return AgentToolResult(callId, ToolResultContent.Json(response), false)
        }
    }
}
