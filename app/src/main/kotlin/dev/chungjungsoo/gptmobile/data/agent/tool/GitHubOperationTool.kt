package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.AgentToolWorkflowLink
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentRepairScope
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.github.GitHubArgumentProvenance
import dev.chungjungsoo.gptmobile.data.github.GitHubReviewSourceHints
import dev.chungjungsoo.gptmobile.data.github.GitHubSearchOptions
import dev.chungjungsoo.gptmobile.data.github.GitHubSourceReadRecovery
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Small model-facing contracts backed by the same authorized native integration as the UI. */
internal class GitHubOperationTool(
    val operation: String,
    private val backend: AgentTool,
    private val scope: String,
    modelName: String = operation,
    private val views: GitHubResultViews = GitHubResultViews.shared,
    private val loadSavedView: suspend (String) -> JsonObject? = { null },
    private val saveSavedView: (suspend (String, JsonObject) -> Unit)? = null,
    private val restorePinnedSource: (suspend (String, JsonObject, JsonObject, (JsonArray?, Int) -> JsonObject?) -> Boolean)? = null,
    private val validateSavedViewAccess: suspend () -> Unit = {},
    private val loadPaginationCheckpoint: (suspend (String) -> JsonObject?)? = null,
    private val savePaginationCheckpoint: (suspend (String, JsonObject) -> Unit)? = null
) : AgentTool {
    internal val supportsRetainedIntentTargets: Boolean get() = backend is GitHubTool
    override val managesExecutionBudget get() = backend.managesExecutionBudget
    override val definition = definition(if (modelName.substringBefore("__").endsWith("_inspect")) operation + "_inspect" else operation, modelName).let { definition ->
        (backend as? GitHubTool)?.let {
            definition.copy(
                description = definition.description + it.planningDescription(),
                githubSelectedRepository = it.planningRepository?.fullName,
                githubSelectedRef = it.planningRepository?.ref
            )
        } ?: definition
    }
    override val searchValidationOwner = if (operation == "github_search" && backend is GitHubTool) {
        dev.chungjungsoo.gptmobile.data.agent.GitHubSearchValidationEvidence.Owner.nativeDefinition(definition)
    } else {
        null
    }
    private val connectionSuffix = modelName.indexOf("__").let { if (it < 0) "" else modelName.substring(it) }
    private fun relatedToolName(name: String) = if (name == operation) definition.name else name + connectionSuffix
    private val pagination = GitHubPaginationBoundary()
    private val rejectedCalls = linkedMapOf<JsonObject, AgentToolResult>()

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult {
        val canonicalArguments = dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.canonicalArguments(operation, arguments)
        // Direct callbacks and restored batches share the same schema-safe read
        // normalization. Authorization, operation rules and budgets still run below.
        // A native search must first record schema-invalid arguments at their exact
        // call identity. Silent correction would erase the original rejection and
        // prevent diagnostic evidence from being tied to the persisted model call.
        // Explicit bounded repair remains available through GitHubRecoveryCalls.
        val arguments = if (operation == "github_search" && backend is GitHubTool) {
            canonicalArguments
        } else {
            dev.chungjungsoo.gptmobile.data.agent.GitHubRecoveryCalls.repairSourceRead(
                dev.chungjungsoo.gptmobile.data.agent.ProviderEvent.ToolCall(callId, definition.name, canonicalArguments),
                this
            ).arguments
        }
        val started = System.nanoTime()
        val repairScope = currentCoroutineContext()[ToolArgumentRepairScope]
        val previous = synchronized(rejectedCalls) { rejectedCalls[arguments] }
            ?.takeUnless { repairScope != null && it.executionReceipt?.containsKey("argument_repair_attempt") == true }
        // Reuse an identical pre-dispatch rejection so a provider cannot spin on
        // the same invalid call. Never execute the suggested correction on its
        // behalf: saved-view selectors are an authorization boundary, and only
        // the caller can submit the exact cursor-only correction.
        val observed = dev.chungjungsoo.gptmobile.data.agent.currentGitHubInvocationReceipt(
            previous?.copy(callId = callId, sharedResult = true, searchValidationEvidence = null) ?: executeOperation(callId, arguments)
        )
        // Some legacy prechecks return plain INVALID_ARGUMENTS without a typed
        // reason. Preserve their existing evidence and add a closed, value-free
        // category so the next app report can distinguish the offending path.
        val result = if (
            observed.isError &&
            !observed.dispatched &&
            observed.errorCode == "INVALID_ARGUMENTS" &&
            observed.executionReceipt?.containsKey("reason_code") != true
        ) {
            val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val selectorIncomplete = ("owner" in arguments) != ("repo" in arguments)
            val reason = when {
                selectorIncomplete -> "GITHUB_REPOSITORY_SELECTOR_INCOMPLETE"
                operation == "github_search" && query.isNullOrBlank() -> "GITHUB_SEARCH_QUERY_EMPTY"
                operation == "github_search" && (query?.length ?: 0) > 200 -> "GITHUB_SEARCH_QUERY_TOO_LONG"
                operation == "github_search" && arguments["fuzzy_match"] == JsonPrimitive(true) && !GitHubSearchOptions.supportsFuzzyQuery(query.orEmpty()) -> "GITHUB_SEARCH_FUZZY_QUERY_INVALID"
                else -> "GITHUB_ARGUMENT_PRECHECK_UNCLASSIFIED"
            }
            val correction = arguments.takeIf {
                reason == "GITHUB_SEARCH_FUZZY_QUERY_INVALID" &&
                    it.keys.none { key -> key in setOf("view_cursor", "search_id") } &&
                    it["index_cursor"] in setOf(null, JsonPrimitive(0)) &&
                    it["page"] in setOf(null, JsonPrimitive(1))
            }?.let { JsonObject((it - "fuzzy_threshold") + ("fuzzy_match" to JsonPrimitive(false))) }
            observed.copy(
                content = if (reason == "GITHUB_SEARCH_FUZZY_QUERY_INVALID") {
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "github.argument-rejection.v1")
                            put("operation", operation)
                            put("error_code", "INVALID_ARGUMENTS")
                            put("reason_code", reason)
                            put("message", "Fuzzy search accepts one identifier of 2–80 characters. Retain the phrase and use fuzzy_match=false for a literal search.")
                            correction?.let { corrected ->
                                put(
                                    "correction_call",
                                    buildJsonObject {
                                        put("tool", definition.name)
                                        put("arguments", corrected)
                                    }
                                )
                            }
                        }
                    )
                } else {
                    observed.content
                },
                executionReceipt = JsonObject(
                    observed.executionReceipt.orEmpty() + buildJsonObject {
                        put("reason_code", reason)
                        put("phase", "PREFLIGHT_REJECTED")
                        put("diagnostic_contract", "github.argument-rejection.v1")
                    }
                )
            )
        } else {
            observed
        }
        if (result.isError && !result.dispatched && result.errorCode in setOf("INVALID_ARGUMENTS", "SAVED_VIEW_WRONG_OPERATION", "SAVED_VIEW_CURSOR_ALTERED")) {
            synchronized(rejectedCalls) {
                rejectedCalls[arguments] = result
                if (rejectedCalls.size > 128) rejectedCalls.remove(rejectedCalls.keys.first())
            }
        }
        val trace = buildJsonObject {
            put("schema", "github.trace.v1")
            put("call_id", callId)
            put("tool", operation)
            put("action", (arguments["action"] as? JsonPrimitive)?.content.orEmpty())
            put("response_time_ms", ((System.nanoTime() - started) / 1_000_000).coerceAtLeast(0))
            put("success", !result.isError)
            put("dispatched", result.dispatched)
            put("reused_receipt", result.sharedResult)
            put("pages_returned", if (result.isError) 0 else 1)
            put(
                "page_kind",
                if ("view_query" in arguments) {
                    "LOCAL_QUERY"
                } else if ("view_cursor" in arguments) {
                    "LOCAL_FRAGMENT"
                } else {
                    "OPERATION_RESULT"
                }
            )
            put("remote_read_requests", result.executionReceipt?.get("read_requests") ?: JsonPrimitive(0))
            put("arguments_fingerprint", dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(scope + "|" + JsonObject(arguments.toSortedMap())))
            put("result_fingerprint", dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(scope + "|" + result.content.toString()))
            put("fingerprint_scope", "AUTHORIZED_CONVERSATION")
            result.errorCode?.let { put("error_code", it) }
        }
        dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GitHubToolTrace", "GITHUB_TOOL_COMPLETED · trace=$trace")
        val incident = result.executionReceipt?.get("incident_id") ?: JsonPrimitive("github:" + dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest(scope + "|" + callId).take(24))
        return result.copy(
            executionReceipt = JsonObject(
                result.executionReceipt.orEmpty() + buildJsonObject {
                    put("tool_trace", trace)
                    put("incident_id", incident)
                    put("model_tool_name", definition.name)
                    put("original_arguments", dev.chungjungsoo.gptmobile.data.github.GitHubArgumentProvenance.sanitize(arguments))
                    put("argument_provenance", "SANITIZED_BOUNDED_PROJECTION")
                    if ("resolved_arguments" !in result.executionReceipt.orEmpty()) put("resolved_arguments", kotlinx.serialization.json.JsonNull)
                }
            )
        )
    }

    private suspend fun executeOperation(callId: String, arguments: JsonObject): AgentToolResult {
        // Schema-invalid input is rejected against the caller's exact arguments.
        // Repository normalization is for dispatch and must not rewrite the public
        // correction proposal or the call-bound diagnostic observation.
        if (operation in names && ToolArgumentValidator.errors(arguments, definition.inputSchema).isNotEmpty()) {
            return executeNormalized(callId, arguments)
        }
        if (operation == "github_search" &&
            backend is GitHubTool &&
            "view_cursor" !in arguments &&
            nativeArguments(operation, arguments)?.get("action") == JsonPrimitive("search_repository")
        ) {
            dev.chungjungsoo.gptmobile.data.github.GitHubSearchArguments.failure(arguments)?.let { failure ->
                return searchArgumentRejection(callId, arguments, failure)
            }
        }
        val normalized = try {
            val accountDiscovery = operation == "github_context" && arguments["action"] == JsonPrimitive("organization_repositories")
            if ("view_cursor" in arguments || operation == "github_repository" || accountDiscovery) arguments else (backend as? GitHubTool)?.normalizeOperationRepository(arguments) ?: arguments
        } catch (invalid: IllegalArgumentException) {
            return argumentPrecheck(callId, invalid.message.orEmpty(), "GITHUB_REPOSITORY_INPUT_REJECTED")
        }
        return dev.chungjungsoo.gptmobile.data.agent.GitHubSearchValidationEvidence.rebindRepositoryArguments(executeNormalized(callId, normalized), definition.name, normalized, arguments)
    }

    private suspend fun searchArgumentRejection(callId: String, arguments: JsonObject, failure: dev.chungjungsoo.gptmobile.data.github.GitHubSearchArgumentFailure): AgentToolResult {
        val errors = listOf(requireNotNull(failure.message))
        val rejected = currentCoroutineContext()[ToolArgumentRepairScope]?.budget?.rejection(callId, definition, arguments, errors)
            ?: ToolArgumentValidator.rejection(callId, definition.name, arguments, definition.inputSchema, errors)
        val correction = dev.chungjungsoo.gptmobile.data.github.GitHubSearchArguments.pathQualifierCorrection(arguments)
            .takeIf { failure.rule == dev.chungjungsoo.gptmobile.data.github.GitHubSearchArgumentFailure.Rule.QUERY_QUALIFIER }
            ?: arguments.takeIf {
                failure.rule == dev.chungjungsoo.gptmobile.data.github.GitHubSearchArgumentFailure.Rule.FUZZY_IDENTIFIER &&
                    it.keys.none { key -> key in setOf("view_cursor", "search_id") } &&
                    it["index_cursor"] in setOf(null, JsonPrimitive(0)) &&
                    it["page"] in setOf(null, JsonPrimitive(1))
            }?.let { JsonObject((it - "fuzzy_threshold") + ("fuzzy_match" to JsonPrimitive(false))) }
        val result = rejected.copy(
            content = ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.argument-rejection.v1")
                    put("operation", operation)
                    put("error_code", "INVALID_ARGUMENTS")
                    put("message", requireNotNull(failure.message))
                    correction?.let { corrected ->
                        put(
                            "correction_call",
                            buildJsonObject {
                                put("tool", definition.name)
                                put("arguments", corrected)
                            }
                        )
                    }
                }
            ),
            executionReceipt = JsonObject(
                rejected.executionReceipt.orEmpty() + buildJsonObject {
                    put("reason_code", "TOOL_ARGUMENT_CONSTRAINT_REJECTED")
                    put("native_action", "search_repository")
                    put("validation_rule", failure.rule.name)
                    put("validation_expected", failure.expected.name)
                    put("invalid_field_count", 1)
                    put("invalid_fields", JsonArray(listOf(JsonPrimitive(failure.field))))
                    put("validation_field_names", JsonArray(listOf(JsonPrimitive(failure.field))))
                }
            )
        )
        return searchValidationOwner?.capture(result, definition.name, arguments, definition.inputSchema) ?: result
    }

    private fun runnerTempRejection(callId: String, arguments: JsonObject): AgentToolResult? {
        val ranges = arguments["ranges"] as? JsonArray ?: return null
        val (temporary, source) = ranges.partition { range ->
            val path = ((range as? JsonObject)?.get("path") as? JsonPrimitive)?.content.orEmpty()
            GitHubReviewSourceHints.runnerTempPath(path)
        }
        if (temporary.isEmpty()) return null
        // Absolute runner locators would otherwise fail the relative-path rule. Check
        // every other constraint, including the original line windows and commit.
        // This validation-only copy can never become a proposal or a dispatched read.
        val checkRanges = source + temporary.map { JsonObject((it as JsonObject) + ("path" to JsonPrimitive("runner-file"))) }
        val validation = JsonObject(arguments + ("ranges" to JsonArray(checkRanges)))
        if (GitHubOperationArguments.errors(operation, validation).isNotEmpty()) return null
        // Preserve the rejected attempt. A mixed request gets a new, separately authorized proposal.
        return AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("error_code", RUNNER_TEMP_PATH)
                    put("message", "Runner temporary files exist only during the job. Use the CI logs and the workflow or script that created the file. No ranges were read.")
                    if (source.isNotEmpty()) {
                        put(
                            "correction_call",
                            buildJsonObject {
                                put("tool", definition.name)
                                put("arguments", JsonObject(arguments + ("ranges" to JsonArray(source))))
                            }
                        )
                    }
                }
            ),
            isError = true,
            errorCode = RUNNER_TEMP_PATH,
            dispatched = false,
            executionReceipt = buildJsonObject {
                put("reason_code", RUNNER_TEMP_PATH)
                put("phase", "PREFLIGHT_REJECTED")
                put("requires_reconciliation", false)
                put("retryable", false)
            }
        )
    }

    private suspend fun executeNormalized(callId: String, arguments: JsonObject): AgentToolResult {
        if (operation == "github_ci" && arguments["action"] == JsonPrimitive("status") && arguments["workflow_id"] != null && arguments["run_id"] == null && arguments["job_id"] == null && arguments["view_cursor"] == null) {
            return argumentPrecheck(callId, "Workflow status requires an observed run_id. Use action=runs with workflow_id first; commit status cannot be filtered by workflow_id. Nothing was dispatched.", "GITHUB_CI_RUN_SELECTOR_REQUIRED")
        }
        val wrongHandles = arguments.keys.intersect(setOf("cursor", "next_cursor", "evidence_id", "tracking_id")) - if (operation == "github_read" && "view_cursor" !in arguments) setOf("evidence_id") else emptySet()
        if (wrongHandles.isNotEmpty() && "view_cursor" !in arguments) {
            val rejection = ToolArgumentValidator.rejection(
                callId,
                definition.name,
                arguments,
                definition.inputSchema,
                listOf("${wrongHandles.sorted().joinToString()} cannot paginate this operation. Use the exact continuation_call returned by this tool. evidence_id only reopens source through github_read; it is never a pagination cursor. Nothing was dispatched.")
            )
            return rejection.copy(
                executionReceipt = JsonObject(
                    rejection.executionReceipt.orEmpty() + buildJsonObject {
                        put("reason_code", "SAVED_VIEW_CURSOR_MALFORMED")
                        put("invalid_field_count", wrongHandles.size)
                        put("invalid_fields", JsonArray(wrongHandles.sorted().map(::JsonPrimitive)))
                        put("validation_field_names", JsonArray(wrongHandles.sorted().map(::JsonPrimitive)))
                    }
                )
            )
        }
        if ("view_cursor" in arguments) {
            savedViewAuthorizationFailure(callId)?.let { return it }
            // Providers often carry repository/action defaults into a saved-page call.
            // Validate those against the retained read instead of forcing a model repair loop.
            if (arguments.keys.any { it !in setOf("view_cursor", "view_query") && it !in GitHubResultViews.SAVED_CONTEXT_KEYS }) {
                val evidence = (arguments["evidence_id"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
                val restoreEvidence = operation == "github_read" && evidence != null && (arguments["view_cursor"] as? JsonPrimitive)?.content?.contains(':') != true
                val corrected = if (restoreEvidence) {
                    buildJsonObject {
                        put("evidence_id", requireNotNull(evidence))
                        listOf("owner", "repo").forEach { key -> arguments[key]?.let { put(key, it) } }
                    }
                } else {
                    buildJsonObject { put("view_cursor", arguments.getValue("view_cursor")) }
                }
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "github.arguments.v1")
                            put("operation", operation)
                            put("message", if (restoreEvidence) "evidence_id and view_cursor are different handles. Reopen source evidence with evidence_id alone, without an invented cursor. Nothing was dispatched." else "Use the issued view_cursor, with only the optional view_query where the tool declares it. Repository, commit and range fields belong to a new read. Nothing was dispatched.")
                            // A proposed repair must satisfy the same schema as a new call.
                            // Never echo a malformed cursor as an actionable correction.
                            val validSelector = if (restoreEvidence) {
                                ("owner" in corrected) == ("repo" in corrected)
                            } else {
                                (corrected["view_cursor"] as? JsonPrimitive)?.let { it.isString && it.content.contains(':') } == true
                            }
                            if (validSelector && ToolArgumentValidator.errors(corrected, definition.inputSchema).isEmpty()) {
                                put(
                                    "correction_call",
                                    buildJsonObject {
                                        put("tool", definition.name)
                                        put("arguments", corrected)
                                    }
                                )
                            }
                        }
                    ),
                    true,
                    errorCode = "INVALID_ARGUMENTS",
                    dispatched = false,
                    executionReceipt = buildJsonObject {
                        put("reason_code", if (restoreEvidence) "SAVED_VIEW_CONTEXT_MISMATCH" else "SAVED_VIEW_CURSOR_ALTERED")
                        put("phase", "PREFLIGHT_REJECTED")
                    }
                )
            }
            val cursor = (arguments["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?: return argumentPrecheck(callId, "view_cursor must be the exact saved cursor string.", "SAVED_VIEW_CURSOR_MALFORMED")
            if (!cursor.contains(':')) {
                return argumentPrecheck(callId, "Invalid saved-view cursor. Use the exact continuation_call arguments returned by the previous result. To read an evidence_id, omit view_cursor and provide evidence_id alone with the repository context.", "SAVED_VIEW_CURSOR_MALFORMED")
            }
            val query = if ("view_query" in arguments) {
                if ("view_query" !in (definition.inputSchema["properties"] as JsonObject)) return argumentPrecheck(callId, "This tool does not expose saved evidence queries.", "SAVED_QUERY_UNAVAILABLE")
                arguments["view_query"] as? JsonObject ?: return argumentPrecheck(callId, "view_query must be a structured query object.", "SAVED_QUERY_FIELDS_INVALID")
            } else {
                null
            }
            if (query != null && arguments.keys != setOf("view_cursor", "view_query")) return argumentPrecheck(callId, "A saved evidence query uses only view_cursor and view_query, without remote selectors.", "SAVED_VIEW_CONTEXT_MISMATCH")
            val context = JsonObject(arguments - setOf("view_cursor", "view_query"))
            var checkpoint: Pair<String, JsonObject>? = null
            val queryAllowance = currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance]?.bytes ?: 8 * 1024
            fun readPage() = views.read(scope, operation, definition.name, cursor, callId, context, query, queryAllowance).also { checkpoint = views.checkpoint(scope, it) }
            var saved = synchronized(views) { readPage() }
            if (saved.errorCode == "SAVED_VIEW_UNAVAILABLE") {
                var restoreState = "NOT_FOUND"
                var restoreErrorHash: String? = null
                val snapshot = try {
                    loadSavedView(cursor.substringBefore(':'))
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (missing: dev.chungjungsoo.gptmobile.data.github.GitHubSavedViewStore.MissingSavedView) {
                    restoreState = missing.reason
                    // Reopening an immutable source is a separate authorized read. A lost
                    // page from a mutation or a live issue/CI observation offers no replay.
                    val pin = if (operation == "github_read" && context.isEmpty()) missing.pinnedSource(scope, definition.name, cursor) else null
                    val args = pin?.recipe?.get("arguments") as? JsonObject
                    if (pin != null &&
                        args != null &&
                        ToolArgumentValidator.errors(args, definition.inputSchema).isEmpty() &&
                        GitHubOperationArguments.errors(operation, args).isEmpty()
                    ) {
                        val original = (saved.content as? ToolResultContent.Json)?.value as? JsonObject ?: JsonObject(emptyMap())
                        val correction = buildJsonObject {
                            put("recovery_action", "REOPEN_ORIGINAL_SOURCE")
                            put("source_recovery_call", pin.recipe)
                            put("recovery_call", pin.recipe)
                            put("message", "The saved page is unavailable. Read the recorded file ranges at their original commit with source_recovery_call.")
                        }
                        saved = saved.copy(
                            content = ToolResultContent.Json(JsonObject(original + correction)),
                            executionReceipt = JsonObject(
                                saved.executionReceipt.orEmpty() + buildJsonObject {
                                    put("saved_view_owner_operation", operation)
                                    put("saved_view_cursor_issued", true)
                                    put("saved_view_source_hash", pin.sourceDigest)
                                    put("source_recovery_call", pin.recipe)
                                }
                            )
                        )
                    }
                    val unavailableContext = (saved.content as? ToolResultContent.Json)?.value as? JsonObject
                    if (operation == "github_context" &&
                        context.isEmpty() &&
                        query == null &&
                        missing.reason in setOf("BODY_MISSING", "BODY_MISSING_INDEX_PRESENT", "BODY_UNREADABLE") &&
                        unavailableContext != null &&
                        unavailableContext["reason"] == JsonPrimitive("UNAVAILABLE_IN_AUTHORIZED_SCOPE") &&
                        unavailableContext["recovery_identity"] == null &&
                        unavailableContext["scoped_recovery_call"] == null
                    ) {
                        val original = unavailableContext
                        saved = saved.copy(
                            content = ToolResultContent.Json(
                                JsonObject(
                                    original + buildJsonObject {
                                        put("recovery_action", "READ_CURRENT_STATE")
                                        put("mutation_replay_allowed", false)
                                        put("message", "The saved repository context is unavailable. Make a separate authorized github_context read with the original known action and selectors, or resolve the current repository and revision first. Do not retry or invent the old cursor; new observations do not restore historical evidence.")
                                    }
                                )
                            )
                        )
                    }
                    if (operation in setOf("github_pr", "github_issue", "github_ci", "github_release", "github_watch_checks") && context.isEmpty()) {
                        val original = (saved.content as? ToolResultContent.Json)?.value as? JsonObject ?: JsonObject(emptyMap())
                        saved = saved.copy(
                            content = ToolResultContent.Json(
                                JsonObject(
                                    original + buildJsonObject {
                                        put("recovery_action", "READ_CURRENT_STATE")
                                        put("mutation_replay_allowed", false)
                                        put("message", "The original GitHub observation is unavailable. A separately authorized read can report current state. A previously submitted change must be reconciled without repeating it.")
                                    }
                                )
                            )
                        )
                    }
                    null
                } catch (error: Exception) {
                    restoreState = "LOAD_FAILED"
                    restoreErrorHash = dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest("github.saved-view.restore-error.v1\u0000${error.javaClass.name}")
                    null
                }
                if (snapshot != null) {
                    synchronized(views) {
                        if (views.restore(scope, operation, definition.name, cursor, snapshot)) {
                            restoreState = "RESTORED"
                            saved = readPage()
                        } else {
                            restoreState = "IDENTITY_REJECTED"
                        }
                    }
                }
                saved = saved.copy(
                    executionReceipt = JsonObject(
                        saved.executionReceipt.orEmpty() + buildJsonObject {
                            put("saved_view_restore_state", restoreState)
                            restoreErrorHash?.let { put("saved_view_restore_error_hash", it) }
                        }
                    )
                )
            }
            if (saved.executionReceipt?.let(dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery::isSavedSource) == true) {
                savedViewAuthorizationFailure(callId, saved.executionReceipt)?.let { return it }
            }
            val retained = retainSavedView(saved, checkpoint, cursor)
            savedViewAuthorizationFailure(callId, retained.executionReceipt)?.let { return it }
            return retained
        }
        // Explicit repository overrides must be complete; both absent uses the pinned task context.
        val explicitOwner = (arguments["owner"] as? JsonPrimitive)?.content?.trim()
        val explicitRepo = (arguments["repo"] as? JsonPrimitive)?.content?.trim()
        if ((explicitOwner != null || explicitRepo != null) &&
            (explicitOwner.isNullOrBlank() || explicitRepo.isNullOrBlank())
        ) {
            return AgentToolResult(
                callId,
                ToolResultContent.Text("Specify both owner and repo, or omit both to use the selected GitHub repository."),
                true,
                errorCode = "INVALID_ARGUMENTS",
                dispatched = false
            )
        }
        if (operation in names) {
            val readRules = linkedSetOf<GitHubOperationArguments.ReadRule>()
            val ciRejections = linkedSetOf<GitHubOperationArguments.CiRejection>()
            val schemaErrors = ToolArgumentValidator.errors(arguments, definition.inputSchema)
            if (operation == "github_read" && schemaErrors.isEmpty()) runnerTempRejection(callId, arguments)?.let { return it }
            val errors = schemaErrors.ifEmpty { GitHubOperationArguments.errors(operation, arguments, readRules, ciRejections) }
            if (errors.isNotEmpty()) {
                val budget = currentCoroutineContext()[ToolArgumentRepairScope]?.budget
                return budget?.rejection(callId, definition, arguments, errors, readRules, ciRejections, searchValidationOwner)
                    ?: ToolArgumentValidator.rejection(callId, definition.name, arguments, definition.inputSchema, errors, readRules, ciRejections, searchValidationOwner)
            }
        }
        if (operation == "github_write") {
            val paths = mutableSetOf<String>()
            val invalid = (arguments["files"] as? JsonArray).orEmpty().mapIndexedNotNull { index, raw ->
                val path = ((raw as? JsonObject)?.get("path") as? JsonPrimitive)?.content.orEmpty()
                val failure = runCatching { dev.chungjungsoo.gptmobile.data.github.GitHubWorkspaceClient.filePath(path) }.exceptionOrNull()
                when {
                    failure != null -> "files[$index].path: ${failure.message}"
                    !paths.add(path) -> "files[$index].path duplicates another change: $path"
                    else -> null
                }
            }
            if (invalid.isNotEmpty()) return AgentToolResult(callId, ToolResultContent.Text(invalid.joinToString("; ") + ". No files were staged."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
        }
        if (operation == "github_context" && (arguments["action"] as? JsonPrimitive)?.content == "changes") {
            val base = (arguments["base_sha"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (base.isNullOrBlank()) {
                return AgentToolResult(
                    callId,
                    ToolResultContent.Text("github_context action=changes requires a non-blank base_sha (commit SHA or ref). Resolve the intended comparison base first; for PR files use github_pr action=context with include_files=true. Nothing was dispatched."),
                    true,
                    errorCode = "INVALID_ARGUMENTS",
                    dispatched = false
                )
            }
        }
        if (operation == "github_search") {
            val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (query.isNullOrBlank() || query.length > 200) {
                return AgentToolResult(
                    callId,
                    ToolResultContent.Text("github_search requires a non-blank query of at most 200 characters. Use mode=paths to find file names; use index_cursor to continue a previous search with the same query."),
                    true,
                    errorCode = "INVALID_ARGUMENTS",
                    dispatched = false
                )
            }
        }
        if (operation == "github_pr") {
            val action = (arguments["action"] as? JsonPrimitive)?.content.orEmpty().ifBlank { "context" }
            val requiredFields = when (action) {
                "headers", "context", "comments", "reviews", "threads", "agent_merge_status" -> listOf("pull_number")
                "agent_merge_enable", "agent_merge_update", "agent_merge_disable" -> listOf("pull_number", "expected_head_sha")
                "copilot_create_task" -> listOf("request_id", "prompt", "base_ref", "expected_base_sha")
                "create" -> listOf("title", "head", "base")
                in dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.prActions -> listOf("pull_number", "expected_head_sha")
                "update", "merge", "ready", "draft" -> listOf("pull_number", "expected_head_sha")
                "comment" -> listOf("pull_number", "body", "expected_head_sha")
                "review" -> listOf("pull_number", "expected_head_sha")
                "reply" -> listOf("pull_number", "comment_id", "body", "expected_head_sha")
                else -> emptyList()
            }
            val shaActions = dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.prActions +
                setOf("update", "merge", "comment", "reply", "review", "ready", "draft", "agent_merge_enable", "agent_merge_update", "agent_merge_disable")
            if (action in shaActions) {
                val expected = (arguments["expected_head_sha"] as? JsonPrimitive)?.content.orEmpty()
                if (!expected.matches(Regex("[a-fA-F0-9]{40}"))) {
                    return AgentToolResult(
                        callId,
                        ToolResultContent.Text("GitHub PR $action requires a current 40-character expected_head_sha. Refresh the PR head before retrying."),
                        true,
                        errorCode = "INVALID_ARGUMENTS",
                        dispatched = false
                    )
                }
            }
            val missing = requiredFields.filter { key ->
                val value = arguments[key]
                value == null || (value is JsonPrimitive && value.content.isBlank())
            }
            if (missing.isNotEmpty()) {
                return AgentToolResult(
                    callId,
                    ToolResultContent.Text("GitHub PR $action requires: " + missing.joinToString(", ") + ". For an unknown PR number, use github_pr action=list to discover pull requests, then retry with the observed pull_number. Nothing was dispatched."),
                    true,
                    errorCode = "INVALID_ARGUMENTS",
                    dispatched = false
                )
            }
        }
        if (arguments["verify_live"] == JsonPrimitive(true) && !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(definition.name, arguments)) {
            return AgentToolResult(callId, ToolResultContent.Text("Live verification is available only for read-only operations."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
        }
        val native = nativeArguments(operation, JsonObject(arguments - "response_detail"))
            ?: return AgentToolResult(callId, ToolResultContent.Text("Unsupported GitHub operation."), true, errorCode = "INVALID_ARGUMENTS", dispatched = false)
        // A rejected numbered read must offer a scoped restart, not an unchanged blocked page.
        // Cursor-bound reads require their original cursor; never replace it with page one.
        val pageRestart = if (pagination.expectsNumberedRemotePage(operation, native) &&
            ((arguments["page"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1) > 1 &&
            listOf("view_cursor", "index_cursor", "after", "cursor", "next_cursor").none { it in arguments }
        ) {
            JsonObject(arguments + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
                .takeIf {
                    dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(definition.name, it) &&
                        ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() &&
                        GitHubOperationArguments.errors(operation, it).isEmpty()
                }
        } else {
            null
        }
        fun issueRestartProposal(): JsonObject? {
            if (operation != "github_issue" ||
                native["action"] != JsonPrimitive("list_issues") ||
                "after" !in arguments ||
                listOf("view_cursor", "index_cursor", "cursor", "next_cursor").any { it in arguments }
            ) {
                return null
            }
            return JsonObject((arguments - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
                .takeIf {
                    dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(definition.name, it) &&
                        ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() &&
                        GitHubOperationArguments.errors(operation, it).isEmpty()
                }
        }
        fun restartReceipt(candidate: JsonObject, issuedIssueCursor: Boolean = false): JsonObject = buildJsonObject {
            put("schema", if (issuedIssueCursor) "github.pagination-restart.v2" else "github.pagination-restart.v1")
            put("call_id", callId)
            put("tool", definition.name)
            put("reason", "PAGINATION_CHECKPOINT_EXPIRED")
            put("dispatched", false)
            put("source_arguments", arguments)
            put("restart_arguments", candidate)
            if (issuedIssueCursor) {
                put("issued_cursor_sha256", dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryStateStore.digest((arguments.getValue("after") as JsonPrimitive).content))
            }
        }
        if (loadPaginationCheckpoint != null && pagination.needsRestore(operation, native)) {
            savedViewAuthorizationFailure(callId)?.let { return it }
            val restore = try {
                loadPaginationCheckpoint.invoke(pagination.checkpointKey(operation, native))?.let { pagination.restore(operation, native, it) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                "UNAVAILABLE"
            }
            if (restore != null && restore !in setOf("RESTORED", "NOT_NEEDED")) {
                val issuedIssueCursor = restore == "EXPIRED_ISSUED_ISSUE_CURSOR"
                val expired = restore == "EXPIRED" || issuedIssueCursor
                // A corrupt or unavailable checkpoint cannot authorize replay.
                // Offer a fresh page-one query with the original filters, never
                // the opaque cursor. Automatic recovery still requires the
                // exact native issuance proof in the execution receipt below.
                val candidate = pageRestart ?: issueRestartProposal()
                if (issuedIssueCursor || candidate != null) savedViewAuthorizationFailure(callId)?.let { return it }
                return AgentToolResult(
                    callId,
                    ToolResultContent.Json(
                        buildJsonObject {
                            put("schema", "github.pagination-recovery.v1")
                            put("reason", if (expired) "PAGINATION_CHECKPOINT_EXPIRED" else "PAGINATION_CHECKPOINT_$restore")
                            if (candidate != null && "after" in arguments) put("cursor_issuance_verified", issuedIssueCursor)
                            put("complete", false)
                            put("has_more", false)
                            put("traversal_state", "INCOMPLETE")
                            candidate?.let { candidate ->
                                put(
                                    if ("after" in arguments && !expired) "fresh_query_proposal" else "correction_call",
                                    buildJsonObject {
                                        put("tool", definition.name)
                                        put("arguments", candidate)
                                    }
                                )
                            }
                            put("message", "The retained traversal cannot be resumed at this query and observation. Retain its earlier receipts and refresh page 1 with verify_live=true; no remote request was sent.")
                        }
                    ),
                    true,
                    errorCode = "GITHUB_PAGINATION_INCOMPLETE",
                    dispatched = false,
                    executionReceipt = if (expired && candidate != null && (pageRestart != null || issuedIssueCursor)) {
                        restartReceipt(candidate, issuedIssueCursor)
                    } else {
                        null
                    }
                )
            }
        }
        val paginationDispatch = pagination.preparePage(operation, native)
        paginationDispatch.completedPage?.let { lastPage ->
            val error = paginationDispatch.errorCode
            val issueProposal = if (error == "GITHUB_PAGINATION_INCOMPLETE") issueRestartProposal() else null
            val expiredRestart = issueProposal?.takeIf { paginationDispatch.checkpointExpired }
            if (paginationDispatch.issuedExpiredIssueCursor) savedViewAuthorizationFailure(callId)?.let { return it }
            return AgentToolResult(
                callId,
                ToolResultContent.Json(
                    buildJsonObject {
                        put("pagination_complete", error == null)
                        put("last_remote_page", lastPage)
                        put("complete", error == null)
                        if (paginationDispatch.checkpointExpired) {
                            if (expiredRestart != null) put("cursor_issuance_verified", paginationDispatch.issuedExpiredIssueCursor)
                            put("reason", "PAGINATION_CHECKPOINT_EXPIRED")
                            put("has_more", false)
                        }
                        put(
                            "traversal_state",
                            if (error == "GITHUB_PAGINATION_LIMIT") {
                                "PAGE_LIMIT_REACHED"
                            } else if (error == "GITHUB_PAGINATION_STALLED") {
                                "STALLED"
                            } else if (error != null) {
                                "INCOMPLETE"
                            } else {
                                "COMPLETE"
                            }
                        )
                        put("maximum_pages", dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.MAX_COVERAGE_PAGES)
                        if (error == "GITHUB_PAGINATION_INCOMPLETE") {
                            (issueProposal ?: pageRestart)?.let { candidate ->
                                put(
                                    if (issueProposal != null && expiredRestart == null) "fresh_query_proposal" else "correction_call",
                                    buildJsonObject {
                                        put("tool", definition.name)
                                        put("arguments", candidate)
                                    }
                                )
                            }
                        }
                        put(
                            "message",
                            if (paginationDispatch.checkpointExpired) {
                                "The first pages of this issue inventory expired. Earlier observations remain available. Restart with the same filters or use a narrower authorized list; no remote request was sent."
                            } else if (error == "GITHUB_PAGINATION_LIMIT") {
                                "Remote traversal reached its page bound. Retain the observed records and explicit partial status; an intentional larger page size can start a new traversal within the accepted task budget."
                            } else if (error != null) {
                                "Remote pagination stopped with incomplete coverage. Use retained results or deliberately refresh page 1 with verify_live=true."
                            } else {
                                "The retained response ended remote pagination. Read its saved view_cursor for local fragments, or refresh page 1 with verify_live=true for a new remote observation."
                            }
                        )
                    }
                ),
                error != null,
                errorCode = error,
                dispatched = false,
                executionReceipt = expiredRestart?.takeIf { paginationDispatch.issuedExpiredIssueCursor }?.let { restartReceipt(it, true) }
            )
        }
        val paginationObservation = paginationDispatch.observation
        var resolved = native
        var effectiveArguments = arguments
        var executed = try {
            val shared = currentCoroutineContext()[SharedGitHubRead]
            val evidenceId = (arguments["evidence_id"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (backend is GitHubTool &&
                operation == "github_read" &&
                "view_cursor" !in arguments &&
                evidenceId != null &&
                !isIssuedReadHandle(evidenceId)
            ) {
                AgentToolResult(
                    callId,
                    ToolResultContent.Text("Noncanonical source handle. Recover an exact source handle from the authorized repository or read pinned ranges."),
                    true,
                    errorCode = "EVIDENCE_UNAVAILABLE",
                    dispatched = false,
                    executionReceipt = buildJsonObject {
                        put("reason_code", "EVIDENCE_UNAVAILABLE")
                        put("phase", "PREFLIGHT_REJECTED")
                    }
                )
            } else if (shared == null || backend !is GitHubTool) {
                backend.execute(callId, native)
            } else {
                shared.read(definition.name, callId, arguments, native) { backend.execute(callId, native) }
            }
        } catch (failure: Throwable) {
            pagination.cancelPage(paginationObservation)
            throw failure
        }
        if (executed.isError) pagination.cancelPage(paginationObservation)
        if (operation == "github_issue" &&
            executed.isError &&
            !executed.dispatched &&
            executed.errorCode == "INVALID_ARGUMENTS" &&
            executed.executionReceipt?.get("issue_continuation_rejected") == JsonPrimitive(true)
        ) {
            // The authenticated issue connection requires its bound cursor. Keep
            // a rejected hand-written page local and expose the exact missing rule.
            val rejection = ToolArgumentValidator.rejection(
                callId,
                definition.name,
                arguments,
                definition.inputSchema,
                listOf("Use the exact continuation_call with its original filters, page size and after cursor")
            )
            executed = rejection.copy(executionReceipt = JsonObject(rejection.executionReceipt.orEmpty() + executed.executionReceipt.orEmpty()))
        }
        val rejectedRead = (executed.content as? ToolResultContent.Json)?.value as? JsonObject
        val initialReceipt = executed.executionReceipt
        if (backend is GitHubTool &&
            executed.isError &&
            rejectedRead != null &&
            initialReceipt != null &&
            listOf("mutation_requests", "accepted_mutations", "unknown_mutations", "unobserved_read_requests", "read_http_failures", "observation_mismatches")
                .all { initialReceipt[it] == JsonPrimitive(0) } &&
            initialReceipt["requires_reconciliation"] == JsonPrimitive(false)
        ) {
            val corrected = GitHubSourceReadRecovery.correctedArguments(operation, native, rejectedRead)
            if (corrected != null) {
                // Keep the provider's call identity and re-enter the authorized native
                // backend exactly once. Saved-view selectors and writes are ineligible.
                val modelArguments = JsonObject(arguments + (corrected - "action"))
                if (ToolArgumentValidator.errors(modelArguments, definition.inputSchema).isEmpty() &&
                    GitHubOperationArguments.errors(operation, modelArguments).isEmpty() &&
                    nativeArguments(operation, JsonObject(modelArguments - "response_detail")) == corrected
                ) {
                    val rejected = executed
                    resolved = corrected
                    effectiveArguments = modelArguments
                    val recovered = try {
                        backend.execute(callId, corrected)
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        dev.chungjungsoo.gptmobile.data.agent.ToolFailureMetadata.authorityPrecheck(callId, definition.name, failure)
                            ?: AgentToolResult(callId, ToolResultContent.Text("GitHub authorization could not be revalidated for the corrected source read. Restore the original authorized workspace before resuming."), true, errorCode = "GITHUB_AUTHORIZATION_UNVERIFIED", dispatched = false)
                    }
                    executed = recovered.copy(
                        dispatched = rejected.dispatched || recovered.dispatched,
                        executionReceipt = sourceReadRecoveryReceipt(rejected, recovered, native, corrected, modelArguments)
                    )
                }
            }
        }
        val original = executed.copy(
            executionReceipt = JsonObject(
                executed.executionReceipt.orEmpty() + buildJsonObject {
                    put("resolved_arguments", GitHubArgumentProvenance.sanitize(resolved))
                    put("resolved_argument_type_evidence", dev.chungjungsoo.gptmobile.data.diagnostics.ToolReportDiagnostics.resolvedArgumentEvidence(callId, definition.name, resolved))
                }
            )
        )
        val validation = ((original.content as? ToolResultContent.Json)?.value as? JsonObject)
            ?.takeIf { original.isError && it["schema"] in setOf(JsonPrimitive("github.read_validation.v1"), JsonPrimitive("github.ref-admission.v1"), JsonPrimitive("github.repository-admission.v1")) }
        var result = if (validation != null) {
            fun scopedCorrection(correction: JsonObject): JsonObject {
                val name = (correction["tool"] as? JsonPrimitive)?.content.orEmpty()
                return if (name in setOf("github_search", "github_read", "github_context")) {
                    JsonObject(correction + ("tool" to JsonPrimitive(relatedToolName(name))))
                } else {
                    correction
                }
            }
            val scoped = buildJsonObject {
                validation.forEach { (name, value) -> put(name, value) }
                (validation["corrective_actions"] as? JsonArray)?.let { actions -> put("corrective_actions", JsonArray(actions.map { raw -> (raw as? JsonObject)?.let(::scopedCorrection) ?: raw })) }
                listOf("recovery_call", "correction_call", "source_recovery_call").forEach { key ->
                    (validation[key] as? JsonObject)?.let { put(key, scopedCorrection(it)) }
                }
            }
            original.copy(content = ToolResultContent.Json(scoped))
        } else if (operation == "github_read" && original.errorCode == "EVIDENCE_UNAVAILABLE") {
            val pinnedRead = JsonObject(arguments - "evidence_id").takeIf {
                (it["commit_sha"] as? JsonPrimitive)?.content?.matches(Regex("[a-fA-F0-9]{40}")) == true &&
                    !(it["ranges"] as? JsonArray).isNullOrEmpty() &&
                    dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() &&
                    GitHubOperationArguments.errors(operation, it).isEmpty()
            }
            original.copy(
                content = ToolResultContent.Json(
                    buildJsonObject {
                        put("schema", "github.arguments.v1")
                        put("error_code", "EVIDENCE_UNAVAILABLE")
                        put("message", if (pinnedRead != null) "The saved source handle was unavailable. The correction_call reads the requested ranges at the specified commit." else "Source evidence is unavailable in this authorized scope. Use the exact recovery_call to find retained sources, or source_recovery_call from the original receipt to reopen the pinned ranges.")
                        pinnedRead?.let {
                            put(
                                "correction_call",
                                buildJsonObject {
                                    put("tool", definition.name)
                                    put("arguments", it)
                                }
                            )
                        }
                        put(
                            "recovery_call",
                            buildJsonObject {
                                put("tool", relatedToolName("github_context"))
                                put(
                                    "arguments",
                                    buildJsonObject {
                                        put("action", "recovery")
                                        listOf("owner", "repo").forEach { key -> arguments[key]?.let { put(key, it) } }
                                    }
                                )
                            }
                        )
                    }
                )
            )
        } else if (operation == "github_read" && original.isError && original.errorCode == "INVALID_ARGUMENTS" && original.content.toString().contains("Path is not in the pinned tree")) {
            val requestedRanges = (arguments["ranges"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
            val failureText = (original.content as? ToolResultContent.Text)?.text.orEmpty()
            val rejectedPath = failureText.substringAfter("Path is not in the pinned tree:", "").lineSequence().firstOrNull()?.trim().orEmpty()
            val range = requestedRanges.firstOrNull { (it["path"] as? JsonPrimitive)?.content == rejectedPath } ?: requestedRanges.firstOrNull()
            val path = (range?.get("path") as? JsonPrimitive)?.content.orEmpty()
            val searchName = relatedToolName("github_search")
            original.copy(
                content = ToolResultContent.Json(
                    buildJsonObject {
                        put("error_code", "INVALID_ARGUMENTS")
                        put("message", "Requested path is absent from the pinned tree. Discover existing paths before reading; no write was dispatched.")
                        put(
                            "correction_call",
                            buildJsonObject {
                                put("tool", searchName)
                                put(
                                    "arguments",
                                    buildJsonObject {
                                        listOf("owner", "repo", "commit_sha").forEach { key -> arguments[key]?.let { put(key, it) } }
                                        put("mode", "paths")
                                        put("query", "*")
                                        path.substringBeforeLast('/', "").takeIf(String::isNotBlank)?.let { put("path_prefix", it) }
                                    }
                                )
                            }
                        )
                    }
                ),
                retainedContent = original.retainedContent ?: original.content
            )
        } else {
            original
        }
        var data = when (val content = result.content) {
            is ToolResultContent.Json -> content.value as? JsonObject
            is ToolResultContent.Text -> runCatching { kotlinx.serialization.json.Json.parseToJsonElement(content.text) as? JsonObject }.getOrNull()
            else -> null
        }
        result = result.copy(executionReceipt = dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.withGeneration(result.executionReceipt, null))
        if (operation == "github_search" && !result.isError && data != null) {
            val recipe = dev.chungjungsoo.gptmobile.data.github.GitHubSearchSourceRead.recipe(relatedToolName("github_read"), resolved, data)
            if (recipe != null) {
                data = JsonObject(data + ("source_read_call" to recipe))
                result = result.copy(content = ToolResultContent.Json(data))
            }
        }
        if (!result.isError && data != null && !SharedGitHubRead.follower(result)) {
            var assessment = pagination.assessPage(operation, resolved, data, paginationObservation)
            if (savePaginationCheckpoint != null) {
                val checkpoint = pagination.checkpoint(operation, resolved, assessment.data)
                if (checkpoint != null) {
                    val retained = try {
                        savePaginationCheckpoint.invoke(checkpoint.first, checkpoint.second)
                        true
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        false
                    }
                    assessment = assessment.copy(
                        data = JsonObject(
                            assessment.data + buildJsonObject {
                                put("pagination_checkpoint_state", if (retained) "RETAINED" else "SAVE_FAILED")
                            }
                        )
                    )
                }
            }
            result = result.copy(executionReceipt = dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.withGeneration(result.executionReceipt, assessment.generation))
            if (assessment.errorCode != null) {
                val progress = assessment.data["pagination_progress"] as? JsonObject
                val gap = progress?.get("first_unobserved_page")
                val changedCheckHead = if (operation == "github_context" && assessment.errorCode == "GITHUB_PAGINATION_INCOMPLETE") {
                    dev.chungjungsoo.gptmobile.data.github.GitHubStatusEvidence.changedCheckHead(effectiveArguments, assessment.data)
                } else {
                    null
                }
                val expiredIssueCoverage = assessment.data["reason"] == JsonPrimitive("PAGINATION_CHECKPOINT_EXPIRED")
                val repairArguments = if (expiredIssueCoverage) {
                    issueRestartProposal()
                } else if (operation == "github_issue" && resolved["action"] == JsonPrimitive("list_issues") && gap == JsonPrimitive(1)) {
                    // A cursor belongs to the page it was issued for. Restart
                    // the inventory without it when the first page is missing.
                    JsonObject((effectiveArguments - "after") + mapOf("page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
                        .takeIf { candidate ->
                            ToolArgumentValidator.errors(candidate, definition.inputSchema).isEmpty() &&
                                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(definition.name, candidate)
                        }
                } else if (gap == null) {
                    if (changedCheckHead != null) {
                        JsonObject(effectiveArguments + mapOf("commit_sha" to JsonPrimitive(changedCheckHead), "page" to JsonPrimitive(1), "verify_live" to JsonPrimitive(true)))
                            .takeIf { ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() }
                    } else if (assessment.errorCode == "GITHUB_PAGINATION_INCOMPLETE") {
                        singlePageRunRefresh(effectiveArguments, progress)
                    } else {
                        null
                    }
                } else if (operation == "github_context" && effectiveArguments["action"] == JsonPrimitive("changes")) {
                    dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.gapArguments(effectiveArguments, assessment.data, gap)
                        ?.takeIf { candidate -> ToolArgumentValidator.errors(candidate, definition.inputSchema).isEmpty() }
                } else if (operation == "github_pr" && resolved["action"] == JsonPrimitive("pr_context")) {
                    dev.chungjungsoo.gptmobile.data.github.GitHubPullFileInventory.recoveryArguments(effectiveArguments, assessment.data, gap)
                        ?.takeIf { candidate -> ToolArgumentValidator.errors(candidate, definition.inputSchema).isEmpty() }
                } else {
                    val pinned = if (operation == "github_context" && effectiveArguments["action"] == JsonPrimitive("commits")) {
                        (assessment.data["commit_sha"] as? JsonPrimitive)?.content?.takeIf { sha -> sha.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) }
                    } else {
                        null
                    }
                    JsonObject(
                        effectiveArguments + buildJsonObject {
                            put("page", gap)
                            if (pinned != null) {
                                put("ref", pinned)
                                put("commit_sha", pinned)
                            }
                        }
                    ).takeIf { candidate -> ToolArgumentValidator.errors(candidate, definition.inputSchema).isEmpty() }
                }
                val recovery = if (repairArguments == null) {
                    assessment.data
                } else {
                    JsonObject(
                        assessment.data + buildJsonObject {
                            put(
                                "correction_call",
                                buildJsonObject {
                                    put("tool", definition.name)
                                    put("arguments", repairArguments)
                                }
                            )
                            val message = if (expiredIssueCoverage) {
                                "Earlier issue pages expired while this read was in flight. Restart at page one with the same filters before using the records as inventory coverage."
                            } else if (gap != null) {
                                if (operation == "github_pr" && ((assessment.data["changed_file_coverage"] as? JsonObject)?.get("outside_rest_limit") as? JsonPrimitive)?.content?.toIntOrNull()?.let { it > 0 } == true) {
                                    "Other REST-accessible PR pages are missing. Use the pinned correction call to recover them. Full file coverage still requires the authorized Gateway mirror beyond the REST ceiling."
                                } else {
                                    "The requested page was observed. Other pages are missing. For a complete inventory, use the supplied correction call and follow its returned continuations. For a sample, keep the observed rows."
                                }
                            } else if (changedCheckHead != null) {
                                "The check inventory changed between pages. Refresh page one at the same commit and follow the new traversal before grading CI."
                            } else {
                                "The workflow run pages overlap. The reported count fits on one page. Use the supplied fresh read with the same filters to verify the inventory."
                            }
                            put("message", message)
                        }
                    )
                }
                val boundedRecovery = if (operation == "github_context" && progress?.get("coverage_limit_reached") == JsonPrimitive(true)) {
                    dev.chungjungsoo.gptmobile.data.github.GitHubComparisonPage.failureEnvelope(effectiveArguments, recovery, definition.name)
                } else {
                    recovery
                }
                return withPaginationState(result, boundedRecovery).copy(
                    executionReceipt = JsonObject(result.executionReceipt.orEmpty() + mapOf("traversal_state" to assessment.data.getValue("traversal_state"), "has_more" to JsonPrimitive(false), "pagination_progress" to assessment.data.getValue("pagination_progress"))),
                    isError = true,
                    errorCode = assessment.errorCode
                )
            }
            if (assessment.data != data) {
                result = withPaginationState(result, assessment.data).copy(
                    executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("pagination_progress" to assessment.data.getValue("pagination_progress")))
                )
                data = assessment.data
            } else {
                pagination.observe(operation, resolved, data)
            }
        } else {
            pagination.cancelPage(paginationObservation)
        }
        val paged = if (!result.isError && pagination.expectsNumberedRemotePage(operation, resolved) && data?.get("has_more") == JsonPrimitive(true) && "continuation" !in data && operation != "github_search") {
            withPaginationState(result, JsonObject(data + ("continuation" to JsonObject(resolved + ("page" to JsonPrimitive(((effectiveArguments["page"] as? JsonPrimitive)?.content?.toIntOrNull() ?: 1) + 1))))))
        } else {
            result
        }
        val allowance = kotlinx.coroutines.currentCoroutineContext()[dev.chungjungsoo.gptmobile.data.agent.ToolOutputAllowance]
        val outputAllowance = allowance?.bytes ?: 8 * 1024
        val firstPageAllowance = maxOf(outputAllowance, allowance?.githubFirstPageBytes ?: 0)
        val body = (paged.content as? ToolResultContent.Json)?.value as? JsonObject ?: data
        val retainedSource = (paged.retainedContent as? ToolResultContent.Json)?.value
        val projected = body?.let {
            issueView(effectiveArguments, it)
                ?: dev.chungjungsoo.gptmobile.data.github.GitHubResultProjection.project(operation, effectiveArguments, it, retainedSource ?: it)
        }
        val presented = if (projected != null && projected != body && !paged.isError) {
            paged.copy(content = ToolResultContent.Json(projected), retainedContent = paged.retainedContent ?: paged.content)
        } else {
            paged
        }
        // A saved page of a missing-source error can only replay the same error.
        // Expose the scoped recipe built above so it also survives model replay compaction.
        val sourceCorrection = if (operation == "github_read" && presented.isError && !presented.dispatched && presented.errorCode == "EVIDENCE_UNAVAILABLE") {
            (body?.get("correction_call") ?: body?.get("recovery_call")) as? JsonObject
        } else {
            null
        }
        // Capture the body and its issued handles while the view is inserted. Other
        // concurrent tool calls may evict it before this coroutine reaches storage.
        var checkpoint: Pair<String, JsonObject>? = null
        val originalSource = if (operation == "github_read") dev.chungjungsoo.gptmobile.data.agent.ToolResultEnvelope.element(presented.retainedContent ?: presented.content) as? JsonObject else null
        val coverage = (originalSource?.get("source_coverage") as? JsonArray)?.takeIf { it.toString().encodeToByteArray().size <= 64 * 1024 }
        val savedPage = views.present(scope, operation, definition.name, presented, effectiveArguments, maxPageBytes = outputAllowance, firstPageBytes = allowance?.githubFirstPageBytes, sourceCorrection = sourceCorrection) { captured ->
            checkpoint = if (coverage == null) captured else captured.first to JsonObject(captured.second + ("captured_source_coverage" to coverage))
        }
        val pageBody = (savedPage.content as? ToolResultContent.Json)?.value as? JsonObject
        val sourceRead = body?.get("source_read_call") as? JsonObject
        val pageWithRead = if (!savedPage.isError && pageBody != null && sourceRead != null) JsonObject(pageBody + ("source_read_call" to sourceRead)) else null
        val saved = if (pageWithRead != null && pageWithRead.toString().encodeToByteArray().size <= firstPageAllowance) {
            savedPage.copy(content = ToolResultContent.Json(pageWithRead))
        } else {
            savedPage
        }
        val frontier = if (operation == "github_search" && backend is GitHubTool && !saved.isError && body != null) {
            val source = (saved.content as? ToolResultContent.Json)?.value as? JsonObject
            dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier.capture(definition.name, effectiveArguments, body, dev.chungjungsoo.gptmobile.data.github.GitHubSearchFrontier.recipes(source, saved.executionReceipt))
        } else {
            null
        }
        val retained = retainSavedView(if (frontier == null) saved else saved.copy(executionReceipt = JsonObject(saved.executionReceipt.orEmpty() + ("search_frontier" to frontier))), checkpoint)
        if (retained.executionReceipt?.let(dev.chungjungsoo.gptmobile.data.github.GitHubOrganizationDiscovery::isSavedSource) == true) {
            savedViewAuthorizationFailure(callId, retained.executionReceipt)?.let { return it.copy(dispatched = retained.dispatched, executionReceipt = retained.executionReceipt) }
        }
        val cursor = dev.chungjungsoo.gptmobile.data.agent.GitHubReplayRecovery.sourceRestoreCursor(callId)
        val captured = checkpoint?.second
        if (cursor == null || captured == null || retained.isError || !immutableRead(definition.name, arguments) || restorePinnedSource == null) return retained
        savedViewAuthorizationFailure(callId)?.let { return it.copy(dispatched = retained.dispatched, executionReceipt = retained.executionReceipt) }
        val restored = try {
            restorePinnedSource.invoke(cursor, arguments, captured) { previous, size ->
                originalSource?.takeIf { previous == null || it["source_coverage"] is JsonArray }?.let {
                    val historical = if (previous == null) it else JsonObject(it + ("source_coverage" to previous))
                    val display = dev.chungjungsoo.gptmobile.data.github.GitHubResultProjection.project(operation, effectiveArguments, historical, historical)
                    val history = presented.copy(content = ToolResultContent.Json(display), retainedContent = ToolResultContent.Json(historical))
                    var snapshot: JsonObject? = null
                    views.present(scope, operation, definition.name, history, effectiveArguments, maxPageBytes = size) { (_, old) ->
                        snapshot = if (previous == null) old else JsonObject(old + ("captured_source_coverage" to previous))
                    }
                    snapshot
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
        return retained.copy(executionReceipt = JsonObject(retained.executionReceipt.orEmpty() + ("recovered_saved_view" to JsonPrimitive(restored))))
    }

    /** List observations are identifiers for follow-up reads, never proof of a body read. */
    private fun issueView(request: JsonObject, source: JsonObject): JsonObject? {
        if (operation != "github_issue") return null
        val action = nativeArguments(operation, request)?.get("action")
        if (action == JsonPrimitive("issue_context")) {
            val issue = source["issue"] as? JsonObject ?: return null
            if ("pull_request" in issue || issue["number"] != request["issue_number"] || "body" !in issue) return null
            if (issue["body_truncated"] == JsonPrimitive(true) || source["body_truncated"] == JsonPrimitive(true)) return null
            val fields = setOf("number", "title", "state", "updated_at", "body", "id", "html_url", "comments", "state_reason")
            return JsonObject(
                source - setOf("triage", "issue_intelligence") + buildJsonObject {
                    put("issue", JsonObject(issue.filterKeys { it in fields }))
                    put("body_truncated", false)
                }
            )
        }
        if (action != JsonPrimitive("list_issues")) return null
        val rows = source["items"] as? JsonArray ?: return null
        if (rows.size !in 1..100) return null
        val numbers = rows.map {
            val row = it as? JsonObject ?: return null
            if ("pull_request" in row || row["resource_type"]?.let { type -> type != JsonPrimitive("issue") } == true) return null
            (row["number"] as? JsonPrimitive)?.takeUnless { number -> number.isString }?.intOrNull?.takeIf { number -> number > 0 } ?: return null
        }
        if (numbers.distinct().size != numbers.size) return null
        val selectors = request.filterKeys { it in setOf("owner", "repo") }
        val calls = numbers.map { number ->
            val args = JsonObject(
                selectors + buildJsonObject {
                    put("action", "context")
                    put("issue_number", number)
                    put("verify_live", true)
                }
            )
            if (ToolArgumentValidator.errors(args, definition.inputSchema).isNotEmpty() ||
                GitHubOperationArguments.errors(operation, args).isNotEmpty() ||
                !dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(definition.name, args)
            ) {
                return null
            }
            buildJsonObject {
                put("tool", definition.name)
                put("arguments", args)
            }
        }
        val plain = rows.map { JsonObject((it as JsonObject).filterKeys { key -> key in setOf("number", "title", "state", "updated_at") }) }
        return JsonObject(
            source - setOf("triage_queue", "potential_duplicates", "upstream_record_ids", "retained_issue_inventory") + buildJsonObject {
                put("items", JsonArray(plain))
                put("list_body_count", 0)
                put("context_required_for_body", true)
                put("issue_context_calls", JsonArray(calls))
            }
        )
    }

    private fun argumentPrecheck(callId: String, message: String, reason: String) = AgentToolResult(
        callId,
        ToolResultContent.Text(message),
        true,
        errorCode = "INVALID_ARGUMENTS",
        dispatched = false,
        executionReceipt = buildJsonObject {
            put("reason_code", reason)
            put("phase", "PREFLIGHT_REJECTED")
        }
    )

    private fun singlePageRunRefresh(arguments: JsonObject, progress: JsonObject?): JsonObject? {
        if (operation != "github_ci" || arguments["action"] != JsonPrimitive("runs") || progress == null) return null
        val total = (progress["reported_total"] as? JsonPrimitive)?.intOrNull ?: return null
        val unique = (progress["unique_records_observed"] as? JsonPrimitive)?.intOrNull ?: return null
        val duplicates = (progress["duplicate_records_on_page"] as? JsonPrimitive)?.intOrNull ?: return null
        val currentSize = (arguments["per_page"] as? JsonPrimitive)?.intOrNull ?: 30
        val page = (progress["remote_page"] as? JsonPrimitive)?.intOrNull ?: return null
        if (page < 2 ||
            currentSize !in 1..99 ||
            total !in 1..100 ||
            unique !in 0 until total ||
            duplicates < 1 ||
            progress["contiguous_from_first_page"] != JsonPrimitive(true)
        ) {
            return null
        }
        val fresh = JsonObject(
            arguments + buildJsonObject {
                put("page", 1)
                put("per_page", 100)
                put("verify_live", true)
            }
        )
        return fresh.takeIf { ToolArgumentValidator.errors(it, definition.inputSchema).isEmpty() }
    }

    /** Original rows stay intact, but every consumer must see the same traversal state and exact recipe. */
    private fun withPaginationState(result: AgentToolResult, data: JsonObject): AgentToolResult {
        val retained = result.retainedContent ?: result.content
        val source = when (retained) {
            is ToolResultContent.Json -> retained.value as? JsonObject
            is ToolResultContent.Text -> runCatching { kotlinx.serialization.json.Json.parseToJsonElement(retained.text) as? JsonObject }.getOrNull()
            else -> null
        }
        val stateFields = setOf("pagination_progress", "pagination_checkpoint_state", "has_more", "complete", "continuation", "continuation_call", "remote_continuations", "next_page", "traversal_state", "upstream_has_more", "reason", "message")
        val evidence = source?.let { JsonObject(it.filterKeys { key -> key !in stateFields } + data.filterKeys { key -> key in stateFields || key == "correction_call" }) }
        return result.copy(content = ToolResultContent.Json(data), retainedContent = evidence?.let { ToolResultContent.Json(it) } ?: retained)
    }

    private suspend fun retainSavedView(result: AgentToolResult, captured: Pair<String, JsonObject>?, requestedCursor: String? = null): AgentToolResult {
        val (id, checkpoint) = captured ?: return result
        val body = (result.content as? ToolResultContent.Json)?.value as? JsonObject
        fun cursor(key: String): JsonPrimitive? = (((body?.get(key) as? JsonObject)?.get("arguments") as? JsonObject)?.get("view_cursor") as? JsonPrimitive)
        val issued = (checkpoint["issued_cursors"] as? JsonArray).orEmpty().toSet()
        // Every newly emitted handle is included, along with the handle consumed
        // by this call. Recovery proves exact handles without quadratic copies of
        // the entire grant set in every primary evidence receipt.
        val proofs = listOfNotNull(requestedCursor?.let(::JsonPrimitive), cursor("recovery_call"), cursor("continuation_call")).distinct().filter { it in issued }
        val status = try {
            if (saveSavedView == null) {
                "SESSION_ONLY"
            } else {
                saveSavedView.invoke(id, checkpoint)
                "RETAINED"
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Returning an accepted write is essential even if optional page retention fails.
            // Its mutation journal and primary evidence receipt remain authoritative.
            "UNAVAILABLE"
        }
        if (status == "UNAVAILABLE") views.markPersistenceUnavailable(scope, id, proofs)
        // Failed handles remain in the captured snapshot even if the process
        // stops after saving it but before the primary receipt is recorded.
        val retainedProofs = if (status == "RETAINED") {
            (proofs + (checkpoint["failed_persistence_cursors"] as? JsonArray).orEmpty()).distinct().filter { it in issued }
        } else {
            proofs
        }
        return result.copy(
            executionReceipt = JsonObject(
                result.executionReceipt.orEmpty() + mapOf(
                    "saved_view_id" to JsonPrimitive(id),
                    "saved_view_issued_cursors" to JsonPrimitive((checkpoint["issued_cursors"] as? JsonArray).orEmpty().size),
                    "saved_view_cursor_ids" to JsonArray(retainedProofs),
                    "saved_view_persistence" to JsonPrimitive(status)
                )
            )
        )
    }

    private fun sourceReadRecoveryReceipt(rejected: AgentToolResult, recovered: AgentToolResult, original: JsonObject, corrected: JsonObject, modelArguments: JsonObject): JsonObject {
        val before = rejected.executionReceipt.orEmpty()
        val after = recovered.executionReceipt.orEmpty()
        fun count(key: String) = ((before[key] as? JsonPrimitive)?.intOrNull ?: 0) + ((after[key] as? JsonPrimitive)?.intOrNull ?: 0)
        val observed = count("read_requests") > 0 && count("read_response_observations") + count("recovered_read_requests") == count("read_requests") && count("observation_mismatches") == 0
        return JsonObject(
            after + buildJsonObject {
                put("schema", "github.dispatch.v1")
                listOf("read_requests", "read_response_observations", "recovered_read_requests", "read_http_failures", "omitted_failed_requests", "expected_absence_responses", "unobserved_read_requests", "observation_mismatches", "cached_read_observations").forEach { put(it, count(it)) }
                listOf("mutation_requests", "accepted_mutations", "rejected_mutations", "unknown_mutations").forEach { put(it, count(it)) }
                put("requires_reconciliation", false)
                put("parent_result_successful", !recovered.isError)
                recovered.errorCode?.let { put("error_code", it) }
                put("failed_requests", JsonArray((before["failed_requests"] as? JsonArray).orEmpty() + (after["failed_requests"] as? JsonArray).orEmpty()))
                put("live_read_performed", observed)
                put(
                    "live_read_status",
                    if (observed) {
                        "PERFORMED"
                    } else if (count("read_requests") > 0) {
                        "RESPONSE_NOT_FULLY_OBSERVED"
                    } else {
                        after["live_read_status"]?.let { (it as? JsonPrimitive)?.content }.orEmpty().ifBlank { "NOT_REQUESTED" }
                    }
                )
                put(
                    "read_source",
                    if (observed) if (count("cached_read_observations") > 0) "MIXED" else "LIVE" else if (count("cached_read_observations") > 0) {
                        "RETAINED"
                    } else {
                        "UNVERIFIED"
                    }
                )
                if (!recovered.isError && observed) put("phase", "OBSERVED")
                if ("phase" !in after) put("phase", if (count("read_requests") > 0) "READ_FAILED" else "PREFLIGHT_REJECTED")
                put("corrected_arguments", modelArguments)
                put(
                    "source_read_recovery",
                    buildJsonObject {
                        put("schema", "github.source-read-recovery.v1")
                        put("attempts", 1)
                        put("call_id", recovered.callId)
                        put("original_error_code", rejected.errorCode.orEmpty())
                        put("original_arguments", GitHubArgumentProvenance.sanitize(original))
                        put("corrected_arguments", GitHubArgumentProvenance.sanitize(corrected))
                        put("precheck_receipt", JsonObject(before))
                        put("corrected_receipt", JsonObject(after))
                        put("successful", !recovered.isError)
                    }
                )
            }
        )
    }

    private suspend fun savedViewAuthorizationFailure(callId: String, sourceIdentity: JsonObject? = null): AgentToolResult? = try {
        validateSavedViewAccess()
        sourceIdentity?.let { (backend as? GitHubTool)?.validateSavedResultSource(it) }
        null
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        AgentToolResult(
            callId,
            ToolResultContent.Text("The current GitHub account or repository authorization could not be verified for this saved result. Reconnect or restore the original authorized workspace. No saved content was disclosed and no operation was repeated."),
            true,
            errorCode = "SAVED_VIEW_AUTHORIZATION_CHANGED",
            dispatched = false
        )
    }

    companion object {
        const val RUNNER_TEMP_PATH = "GITHUB_RUNNER_TEMP_PATH"
        val names = setOf("github_context_inspect", "github_pr_inspect", "github_context", "github_search", "github_read", "github_pr", "github_ci", "github_watch_checks", "github_stage_patch", "github_commit", "github_write", "github_release", "github_issue", "github_repository")
        fun operationName(name: String): String? = name.substringBefore("__").takeIf { it in names }?.githubOperationFamily()
        private fun searchAction(arguments: JsonObject): String {
            val query = (arguments["query"] as? JsonPrimitive)?.content.orEmpty()
            return if (dev.chungjungsoo.gptmobile.data.github.GitHubInspection.issueSearchQualifier.containsMatchIn(query)) "search_issues" else "search_repository"
        }

        fun immutableRead(name: String, arguments: JsonObject): Boolean {
            if ("view_cursor" in arguments) return false
            fun pinned(key: String) = (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.matches(Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")) == true
            return when (operationName(name)) {
                "github_read" -> pinned("commit_sha")
                // A selected revision binds source blobs. Issue and PR search use the live search index.
                "github_search" -> pinned("commit_sha") &&
                    !(arguments["query"] as? JsonPrimitive)?.content.isNullOrBlank() &&
                    searchAction(arguments) == "search_repository"
                // Only the comparison's exact pair is immutable. Context status,
                // PR metadata and checks may change even when their head is pinned.
                "github_context" -> arguments["action"] == JsonPrimitive("changes") && pinned("base_sha") && pinned("commit_sha")
                else -> false
            }
        }

        /** Source digests and typed search receipts have distinct issued formats. */
        internal fun isIssuedReadHandle(value: String): Boolean =
            value.matches(Regex("[a-f0-9]{64}")) || value.matches(Regex("ev_[a-f0-9]{24}"))

        fun nativeArguments(name: String, args: JsonObject): JsonObject? {
            val op = operationName(name) ?: return null
            if ("view_cursor" in args) return JsonObject(args + ("action" to JsonPrimitive("read_saved_result")))
            val canonical = if (op == "github_pr") dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity.canonicalArguments(name, args) else args
            val requested = (canonical["action"] as? JsonPrimitive)?.content.orEmpty()
            val action = when (op) {
                "github_repository" -> when (requested) {
                    "create" -> "create_repository"
                    "fork" -> "fork_repository"
                    "import" -> "import_repository"
                    "clone" -> "clone_repository"
                    "status" -> "repository_lifecycle_status"
                    "", "capabilities" -> "repository_lifecycle_capabilities"
                    else -> return null
                }
                "github_context" -> when (requested) {
                    "", "resolve" -> "resolve_context"
                    "status" -> "repo_status"
                    "index" -> "index_status"
                    "changes" -> "changed_since"
                    "efficiency" -> "efficiency"
                    "capabilities" -> "write_capabilities"
                    "branches" -> "list_branches"
                    "branch" -> "branch_context"
                    "branch_dependencies" -> "branch_dependencies"
                    "commits" -> "list_commits"
                    "commit" -> "get_commit_detail"
                    "commit_search" -> "search_commits"
                    "checks" -> "get_commit_status_summary"
                    "repository" -> "repository_details"
                    "repositories" -> "search_repositories"
                    "organization_repositories" -> "list_organization_repositories"
                    "recovery" -> "recovery_context"
                    else -> return null
                }
                "github_search" -> searchAction(args)
                "github_read" -> "read_ranges"
                "github_stage_patch" -> "stage_patch"
                "github_watch_checks" -> "watch_checks"
                "github_commit" -> when (requested) {
                    "", "commit", "commit_staged_patch" -> "commit_staged_patch"
                    "branch" -> "create_branch"
                    "delete_branch" -> "delete_branch"
                    "delete_fixture_branch" -> "delete_fixture_branch"
                    else -> return null
                }
                "github_write" -> when (requested) {
                    "", "commit" -> "commit_files"
                    else -> return null
                }
                "github_pr" -> when (requested) {
                    "headers" -> "pr_headers"
                    "", "context" -> "pr_context"
                    "list" -> "list_pull_requests"
                    "comments" -> "get_pull_request_comments"
                    "reviews" -> "pull_request_reviews"
                    "agent_merge_status" -> "agent_merge_status"
                    "agent_merge_enable" -> "agent_merge_enable"
                    "agent_merge_update" -> "agent_merge_update"
                    "agent_merge_disable" -> "agent_merge_disable"
                    "copilot_create_task", "copilot_task_status", "copilot_tasks" -> requested
                    "threads" -> "pr_threads"
                    in dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.prActions -> "pr_$requested"
                    "create" -> "create_pull_request"
                    "update" -> "update_pull_request"
                    "ready" -> "mark_ready_for_review"
                    "draft" -> "convert_pull_request_to_draft"
                    "comment" -> "create_issue_comment"
                    "reply" -> "reply_pull_request_comment"
                    "review" -> if ((args["comments"] as? JsonArray).isNullOrEmpty()) "submit_pull_request_review" else "create_pull_request_review"
                    "merge" -> "merge_pull_request"
                    else -> return null
                }
                "github_ci" -> when (requested) {
                    "" -> "list_workflows"
                    "failure" -> "ci_failure_digest"
                    "workflows" -> "list_workflows"
                    "definitions" -> "workflow_catalog"
                    "runs" -> "list_workflow_runs"
                    "run" -> "get_workflow_run"
                    "status" -> when {
                        args["job_id"] != null -> "get_workflow_job"
                        args["run_id"] != null -> "get_workflow_run"
                        else -> "get_commit_status_summary"
                    }
                    "jobs" -> if (args["job_id"] != null && args["run_id"] == null) "get_workflow_job" else "list_workflow_jobs"
                    "job" -> "get_workflow_job"
                    "logs" -> "get_job_logs"
                    "artifacts" -> "list_workflow_artifacts"
                    "dispatch" -> "dispatch_workflow"
                    "rerun", "rerun_failed_jobs" -> "rerun_failed_jobs"
                    "rerun_all" -> "rerun_workflow"
                    "cancel" -> "cancel_workflow"
                    else -> return null
                }
                "github_release" -> when (requested) {
                    "", "status" -> "release_status"
                    "publish" -> "publish_release"
                    "tags" -> "list_tags"
                    "tag" -> "tag_context"
                    "create_tag" -> "create_tag"
                    "list" -> "list_releases"
                    "detail" -> if ("release_id" in args) "get_release" else "get_release_by_tag"
                    else -> return null
                }
                "github_issue" -> when (requested) {
                    "headers" -> "issue_headers"
                    "" -> if (args["issue_number"] == null) "list_issues" else "issue_context"
                    "list" -> "list_issues"
                    "context" -> "issue_context"
                    "comments" -> "issue_comments"
                    "history" -> "issue_events"
                    in dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.nativeActions ->
                        dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.nativeActions.getValue(requested)
                    in dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.issueActions -> "issue_$requested"
                    "create" -> "create_issue"
                    "update" -> "update_issue"
                    else -> return null
                }
                else -> return null
            }
            val translated = args.toMutableMap()
            if (action == "create_branch") args["from_branch"]?.let { translated["base"] = it }
            if (action == "changed_since") args["base_sha"]?.let { translated["base"] = it }
            if (action == "pr_context") args["expected_head_sha"]?.let { translated["expected_head"] = it }
            if (action == "get_commit_status_summary" && args["ref"] == null) args["branch"]?.let { translated["ref"] = it }
            translated["action"] = JsonPrimitive(action)
            return JsonObject(translated)
        }

        fun taskTools(task: String): Set<String> {
            if (dev.chungjungsoo.gptmobile.data.github.GitHubCodeResearch.matches(task)) return dev.chungjungsoo.gptmobile.data.agent.RepositoryToolHint.readOperations
            if (dev.chungjungsoo.gptmobile.data.github.GitHubTestChecklist.integration(task)) return linkedSetOf("github_context", "github_pr", "github_ci", "github_search", "github_read", "github_watch_checks")
            if (dev.chungjungsoo.gptmobile.data.github.GitHubStatusRequest.matches(task)) return dev.chungjungsoo.gptmobile.data.github.GitHubStatusRequest.requiredOperations(task)
            val text = task.lowercase(java.util.Locale.ROOT).replace("github_pull_request", "github_pr")
            val explicitlyNamed = names.filter { name ->
                Regex("(?<![a-z0-9_])" + Regex.escape(name) + "(?:__[a-z0-9_-]+)?(?![a-z0-9_])").containsMatchIn(text)
            }
            val issueRequest = Regex("\\b(?:list|show|inspect|read|create|update|close|reopen|triage)\\s+(?:(?:the|all|open|closed|github|repository)\\s+)*issues?\\b|\\bissue\\s*#?\\d+\\b").containsMatchIn(text)
            val milestoneRequest = Regex("\\bmilestones?\\b").containsMatchIn(text)
            if (explicitlyNamed.isEmpty() && !isGitHubTask(text) && !issueRequest && !milestoneRequest && !Regex("\\b(code|source|ci|pr)\\b").containsMatchIn(text)) return emptySet()
            val selected = linkedSetOf("github_context", "github_search", "github_read")
            if (dev.chungjungsoo.gptmobile.data.github.GitHubRepositoryLifecycle.intent(task) != null) selected += "github_repository"
            selected += explicitlyNamed
            if (Regex("\\b(pr|pull request|review|merge)\\b").containsMatchIn(text)) selected += "github_pr"
            if (Regex("\\b(ci|build|test failure|workflow|pipeline)\\b").containsMatchIn(text)) selected += "github_ci"
            if (Regex("\\b(fix(?:es|ed|ing)?|repair(?:s|ed|ing)?|correct(?:ions?|ed|ing)?|patch(?:es|ed|ing)?|edit(?:s|ed|ing)?|changes?|implement(?:ation|ed|ing)?|rebuild|redesign|rewrite|upgrade)\\b").containsMatchIn(text)) selected += "github_stage_patch"
            if (Regex("\\b(commit|committing|push|pushing|branch)\\b").containsMatchIn(text)) selected += "github_commit"
            if (Regex("\\b(write|writing|create files?|edit(?:s|ed|ing)?|modify|changes?|fix(?:es|ed|ing)?|repair(?:s|ed|ing)?|correct(?:ions?|ed|ing)?|add(?:ed|ing)?|updat(?:e|ed|ing)|delet(?:e|ed|ing)|remove files?|commit|committing|push|pushing|patch(?:es|ed|ing)?|implement(?:ation|ed|ing)?|rebuild|redesign|rewrite|upgrade|apply changes)\\b").containsMatchIn(text)) selected += "github_write"
            if (Regex("\\bissues?\\b").containsMatchIn(text) || issueRequest || milestoneRequest) selected += "github_issue"
            if (Regex("""\b(?:(?:pre-?)?releases?|tags?|tagging|tagged)\b""").containsMatchIn(text)) selected += "github_release"
            if (Regex("\\b(watch|monitor|subscribe|ci|checks)\\b").containsMatchIn(text)) selected += "github_watch_checks"
            return selected
        }

        fun definition(operation: String, modelName: String = operation): AgentToolDefinition {
            if (operation.endsWith("_inspect")) {
                val canonical = operation.removeSuffix("_inspect")
                val full = definition(canonical, modelName)
                val fields = if (canonical == "github_pr") {
                    setOf("owner", "repo", "action", "pull_number", "state", "head", "base", "sort", "direction", "page", "per_page", "include_health", "expected_head_sha", "expected_base_sha", "include_files", "include_checks", "include_patches", "review_inventory", "inventory_after_page", "check_page", "verify_live", "view_cursor", "view_query", "response_detail")
                } else {
                    setOf("owner", "repo", "action", "ref", "branch", "base_sha", "commit_sha", "page", "per_page", "include_patches", "verify_live", "view_cursor", "view_query", "response_detail")
                }
                val actions = if (canonical == "github_pr") listOf("list", "headers", "context") else listOf("resolve", "status", "branches", "branch", "commits", "commit", "checks", "repository", "changes")
                val properties = (full.inputSchema["properties"] as JsonObject).filterKeys { it in fields }.mapValues { (field, value) ->
                    JsonObject((value as JsonObject).filterKeys { it != "description" || field == "view_cursor" })
                }.toMutableMap()
                properties["action"] = buildJsonObject {
                    put("type", "string")
                    put("enum", JsonArray(actions.map(::JsonPrimitive)))
                }
                return full.copy(
                    description = if (canonical == "github_pr") "Read PRs: list discovers pull_number; headers/context require it. Ordinary context include_health checks readiness. ${dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.PR_INVENTORY_GUIDANCE} Discover github_pr for other actions. Follow exact continuation_call." else "Read pinned repository context. Changes requires base_sha. Follow continuation_call.",
                    inputSchema = buildJsonObject {
                        put("type", "object")
                        put("properties", JsonObject(properties))
                        put("additionalProperties", false)
                        GitHubOperationArguments.schemaAlternatives(canonical, actions)?.let { put("anyOf", it) }
                        put("oneOf", GitHubOperationArguments.exclusiveSavedViewAlternatives(JsonObject(properties)))
                    }
                )
            }
            require(operation in names)
            fun sourceName(source: String): String = if (source == operation) {
                modelName
            } else if ("__" in modelName) {
                source + "__" + modelName.substringAfter("__")
            } else {
                source
            }
            fun link(action: String, source: String, sourceAction: String, purpose: String) = AgentToolWorkflowLink(action, sourceName(source), sourceAction, purpose)
            val workflowLinks = when (operation) {
                "github_write" -> listOf(link("commit", "github_read", "ranges", "Inspect existing file content and blob SHA before preparing a replacement."))
                "github_stage_patch" -> listOf(link("default", "github_read", "ranges", "Inspect the pinned file before selecting an exact patch anchor."))
                "github_commit" -> listOf(link("commit_staged_patch", "github_stage_patch", "default", "A staged or restored patch can provide the stage ID."))
                "github_pr" -> listOf(link("review", "github_pr", "context", "Read the current PR head before submitting a review."), link("merge", "github_pr", "context", "Inspect current PR merge health before requesting a merge."), link("merge", "github_ci", "status", "Inspect current checks before requesting a merge."))
                "github_ci" -> listOf(link("logs", "github_ci", "jobs", "Job listings can provide the job ID required for logs."))
                "github_watch_checks" -> listOf(link("default", "github_pr", "context", "A PR context can identify the pull request and current head."), link("default", "github_ci", "runs", "Workflow runs can provide a run ID for a run-specific watch."))
                else -> emptyList()
            }
            fun field(type: String) = buildJsonObject { put("type", type) }
            fun integer(
                min: Int = 1,
                max: Int = Int.MAX_VALUE,
                description: String = "",
                default: Int? = null
            ) = buildJsonObject {
                put("type", "integer")
                put("minimum", min)
                put("maximum", max)
                if (description.isNotBlank()) put("description", description)
                default?.let { put("default", it) }
            }
            fun choice(vararg names: String) = buildJsonObject {
                put("type", "string")
                put("enum", JsonArray(names.map(::JsonPrimitive)))
            }
            val supportsSavedQuery = operation in GitHubResultViews.QUERY_OPERATIONS
            val properties = linkedMapOf(
                "owner" to field("string"),
                "repo" to field("string"),
                "commit_sha" to field("string"),
                "view_cursor" to buildJsonObject {
                    put("type", "string")
                    put(
                        "description",
                        if (supportsSavedQuery) {
                            "Copy exact issued cursor as the ONLY field, or add view_query for captured records."
                        } else {
                            "Copy exact issued cursor as the ONLY field."
                        }
                    )
                }
            )
            if (supportsSavedQuery) {
                properties["view_query"] = GitHubSavedEvidenceQuery.schema()
            }
            // Snapshot-backed search/read do not qualify remote transport. Keep
            // the cache-bypass control on remote facades without repeated prose.
            if (operation in setOf("github_context", "github_pr", "github_ci", "github_issue", "github_release")) {
                properties["verify_live"] = field("boolean")
            }
            when (operation) {
                "github_repository" -> {
                    listOf("owner", "repo", "commit_sha").forEach(properties::remove)
                    properties["action"] = choice("capabilities", "create", "fork", "import", "clone", "status")
                    listOf("destination_owner", "destination_repo", "source_owner", "source_repo", "source_ref", "source_commit_sha", "description", "expected_head_sha", "operation_id").forEach { properties[it] = field("string") }
                    properties["owner_type"] = choice("user", "organization")
                    properties["visibility"] = choice("public", "private")
                    properties["copy_mode"] = choice("snapshot", "history")
                    properties["operation"] = choice("create_repository", "fork_repository", "import_repository", "clone_repository")
                    properties["expected_repository_id"] = buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                    }
                    properties["auto_init"] = field("boolean")
                    properties["default_branch_only"] = field("boolean")
                }
                "github_context" -> {
                    properties["action"] = choice(*GitHubOperationArguments.contextActions.toTypedArray())
                    properties["organization"] = buildJsonObject {
                        put("type", "string")
                        // Keep the exact login constraint inside the shared bounded regex dialect.
                        put("pattern", "^[A-Za-z0-9-]{1,39}$")
                        put(
                            "allOf",
                            JsonArray(
                                listOf(
                                    buildJsonObject { put("pattern", "^[A-Za-z0-9]") },
                                    buildJsonObject { put("pattern", "[A-Za-z0-9]$") }
                                )
                            )
                        )
                        put("description", "Exact organization login for account repository discovery; preserve the returned account and organization IDs on subsequent pages.")
                    }
                    for (identity in listOf("expected_account_id", "expected_organization_id")) {
                        properties[identity] = buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                        }
                    }
                    properties["ref"] = field("string")
                    properties["expected_account_binding"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[a-f0-9]{64}$")
                    }
                    properties["branch"] = field("string")
                    properties["query"] = field("string")
                    properties["base_sha"] = field("string")
                    properties["stage_id"] = field("string")
                    properties["fixture_plan"] = buildJsonObject { put("enum", JsonArray(listOf(JsonPrimitive(dev.chungjungsoo.gptmobile.data.github.GitHubOwnedFixtures.PLAN)))) }
                    properties["engineering_task_id"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[A-Za-z0-9_-]{1,128}$")
                    }
                    properties["refresh"] = field("boolean")
                    properties["page"] = field("integer")
                    properties["per_page"] = integer(1, 100, "Changes default to 100 files; other lists default to 30.")
                    properties["include_patches"] = field("boolean")
                }
                "github_search" -> {
                    properties["action"] = choice("search", "search_repository", "search_code")
                    properties["path_prefix"] = field("string")
                    properties["query"] = buildJsonObject {
                        put("type", "string")
                        put("minLength", 1)
                        put("maxLength", 200)
                    }
                    properties["mode"] = choice("literal", "definitions", "references", "paths", "tests", "patterns")
                    properties["index_cursor"] = field("integer")
                    properties["search_id"] = buildJsonObject {
                        put("type", "string")
                        put("description", "Keep search_id, index_cursor, revision, query and filters. Budgets may vary.")
                    }
                    properties["file_extension"] = field("string")
                    properties["path_suffix"] = field("string")
                    properties["case_sensitive"] = field("boolean")
                    properties["fuzzy_match"] = buildJsonObject {
                        put("type", "boolean")
                        put("description", "True only for one [A-Za-z_][A-Za-z_0-9]{1,79} identifier.")
                    }
                    properties["fuzzy_threshold"] = buildJsonObject {
                        put("type", "number")
                        put("minimum", 0.5)
                        put("maximum", 1.0)
                    }
                    listOf("min_lines", "max_lines").forEach { properties[it] = field("integer") }
                    properties["context_lines"] = integer(0, 100)
                    properties["max_new_blobs"] = integer(1, 100, "Blob downloads per call.", default = dev.chungjungsoo.gptmobile.data.github.GitHubSearchArguments.DEFAULT_NEW_BLOBS)
                    properties["batch_size"] = integer(1, 1000, "Candidates per call.", default = 1000)
                    properties["page"] = field("integer")
                }
                "github_read" -> {
                    properties["action"] = choice("ranges")
                    properties["evidence_id"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "\\S")
                    }
                    properties["ranges"] = buildJsonObject {
                        put("type", "array")
                        put("minItems", 1)
                        put("maxItems", 8)
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "object")
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("path", field("string"))
                                        put("start_line", integer())
                                        put("end_line", integer(-1))
                                        put("max_lines", integer(1, 2000))
                                        put("start_offset", integer(0))
                                    }
                                )
                                put("required", JsonArray(listOf("path").map(::JsonPrimitive)))
                                put("additionalProperties", false)
                                // Some providers drop oneOf. Each portable shape allows just one
                                // limit, or neither. Shared field types and ranges are checked above.
                                put(
                                    "anyOf",
                                    JsonArray(
                                        listOf("end_line", "max_lines").map { limit ->
                                            buildJsonObject {
                                                put(
                                                    "properties",
                                                    buildJsonObject {
                                                        listOf("path", "start_line", "start_offset", limit).forEach { put(it, buildJsonObject {}) }
                                                    }
                                                )
                                                put("additionalProperties", false)
                                            }
                                        }
                                    )
                                )
                            }
                        )
                    }
                }
                "github_stage_patch" -> {
                    listOf("target_file", "search_snippet", "replacement_snippet").forEach { properties[it] = field("string") }
                    properties["commit_immediately"] = buildJsonObject {
                        put("type", "boolean")
                        put("description", "Persist the exact stage, then submit its guarded commit in the same invocation. Requires branch, expected_head_sha and message. Recovery reuses the durable stage/publication fence; this is not a cross-endpoint GitHub transaction.")
                    }
                    properties["message"] = field("string")
                    properties["restore_stage_id"] = field("string")
                    properties["expected_head_sha"] = field("string")
                    properties["branch"] = field("string")
                    properties["edits"] = buildJsonObject {
                        put("type", "array")
                        put("maxItems", 20)
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "object")
                                put(
                                    "properties",
                                    buildJsonObject {
                                        listOf("path", "expected_blob_sha", "old_text", "new_text").forEach { put(it, field("string")) }
                                        put("occurrence", field("integer"))
                                    }
                                )
                                put("required", JsonArray(listOf("path", "expected_blob_sha", "old_text", "new_text").map(::JsonPrimitive)))
                            }
                        )
                    }
                }
                "github_commit" -> {
                    properties["action"] = choice("commit", "commit_staged_patch", "branch", "delete_branch", "delete_fixture_branch")
                    listOf("stage_id", "branch", "message", "expected_head_sha", "from_branch", "origin_head_sha").forEach { properties[it] = field("string") }
                    properties["fixture_plan"] = choice(dev.chungjungsoo.gptmobile.data.github.GitHubOwnedFixtures.PLAN)
                    properties["fixture_resources"] = buildJsonObject {
                        put("type", "array")
                        put("minItems", 1)
                        put("maxItems", 3)
                        put("uniqueItems", true)
                        put("items", choice("pull_request", "issue", "workflow"))
                        put("description", "For an approved content fixture branch only: bind the child resource lifecycles before creation. Each resource reaches its independently verified cleanup state; GitHub retains PR/issue/run audit records.")
                    }
                    properties["fixture_workflow"] = dev.chungjungsoo.gptmobile.data.github.GitHubCiFixture.planSchema()
                    properties["select_created_branch"] = buildJsonObject {
                        put("type", "boolean")
                        put("description", "For action=branch only. Defaults to true. Use false for an explicitly authorized disposable fixture; read back its ref without changing the selected workspace.")
                    }
                    properties["expected_head_sha"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[a-fA-F0-9]{40}$")
                        put("description", "Required safety lease. For action=branch use the observed source branch head; commit_sha is not a substitute. For commit/delete_branch use the current target branch head.")
                    }
                }
                "github_write" -> {
                    properties["action"] = choice("commit")
                    listOf("branch", "message").forEach { properties[it] = field("string") }
                    properties["expected_head_sha"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[a-fA-F0-9]{40}$")
                    }
                    properties["files"] = buildJsonObject {
                        put("type", "array")
                        put("minItems", 1)
                        put("maxItems", 20)
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "object")
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put(
                                            "path",
                                            buildJsonObject {
                                                put("type", "string")
                                                put("minLength", 1)
                                                put("description", "Required for every file: an observed repository-relative file path, never a directory or an inferred path.")
                                            }
                                        )
                                        listOf("content", "expected_blob_sha").forEach { put(it, field("string")) }
                                        put("delete", field("boolean"))
                                    }
                                )
                                put("required", JsonArray(listOf("path").map(::JsonPrimitive)))
                                put(
                                    "oneOf",
                                    JsonArray(
                                        listOf(
                                            buildJsonObject {
                                                put("required", JsonArray(listOf(JsonPrimitive("content"))))
                                                put("properties", buildJsonObject { put("delete", buildJsonObject { put("const", false) }) })
                                            },
                                            buildJsonObject {
                                                put("required", JsonArray(listOf("delete", "expected_blob_sha").map(::JsonPrimitive)))
                                                put(
                                                    "properties",
                                                    buildJsonObject {
                                                        put("delete", buildJsonObject { put("const", true) })
                                                        put("content", buildJsonObject { put("const", "") })
                                                    }
                                                )
                                            }
                                        )
                                    )
                                )
                            }
                        )
                    }
                }
                "github_pr" -> {
                    properties["action"] = JsonObject(
                        choice("list", "headers", "context", "comments", "reviews", "create", "update", "comment", "reply", "review", "merge", "ready", "draft", "threads", "agent_merge_status", "agent_merge_enable", "agent_merge_update", "agent_merge_disable", "copilot_create_task", "copilot_task_status", "copilot_tasks", *dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.prActions.toTypedArray()) + mapOf(
                            "description" to JsonPrimitive("Omit action for list when no PR selector is supplied, or for context when an observed pull_number is supplied. Explicit single-PR reads require pull_number.")
                        )
                    )
                    properties["pull_number"] = buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                        put("description", "Required for headers/context/comments/reviews and updates. Discover an existing pull_number with action=list first; never invent one.")
                    }
                    properties["state"] = choice("open", "closed", "all")
                    properties["sort"] = choice("created", "updated", "popularity", "long-running")
                    properties["direction"] = choice("asc", "desc")
                    properties["allowed_actions"] = buildJsonObject {
                        put("type", "array")
                        put("minItems", 1)
                        put("maxItems", 2)
                        put("uniqueItems", true)
                        put("items", choice("fix_ci", "resolve_merge_conflicts"))
                        put("description", "Explicit Copilot repair permissions; never enables automatic PR merging. Optional on enable (uses locally configured allowances), required on update.")
                    }
                    listOf("title", "body", "head", "base", "expected_head_sha", "expected_base_sha", "expected_updated_at").forEach { properties[it] = field("string") }
                    properties["request_id"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[A-Za-z0-9_.:-]{1,80}$")
                        put("description", "Stable Copilot creation identity. Resume with this same request_id; changing it never authorizes retrying an uncertain creation or switching execution owners.")
                    }
                    listOf("task_id", "gateway_job_id").forEach { key ->
                        properties[key] = buildJsonObject {
                            put("type", "string")
                            put("minLength", 1)
                            put("maxLength", 256)
                            put("description", "Exact opaque identifier from the saved Copilot receipt. Status takes exactly one task_id, request_id or gateway_job_id; Gateway jobs stay with their original Gateway.")
                        }
                    }
                    properties["prompt"] = buildJsonObject {
                        put("type", "string")
                        put("minLength", 1)
                        put("maxLength", 30_000)
                        put("description", "Explicit Copilot work instructions. Task creation uses the preview Agent tasks API for Copilot Business or Enterprise and can incur separate Copilot usage.")
                    }
                    listOf("base_ref", "head_ref", "model", "custom_agent").forEach { key ->
                        properties[key] = buildJsonObject {
                            put("type", "string")
                            put("minLength", 1)
                            put("maxLength", 256)
                            put(
                                "description",
                                when (key) {
                                    "base_ref" -> "Discovered base branch; creation also requires its current expected_base_sha. The API cannot atomically pin a SHA."
                                    "head_ref" -> "Optional existing work branch; requires current expected_head_sha. GitHub adds commits to this branch/PR instead of creating a new branch."
                                    "custom_agent" -> "Optional existing custom-agent filename without its .md extension."
                                    else -> "Optional GitHub-supported Copilot model identifier; do not guess unsupported identifiers."
                                }
                            )
                        }
                    }
                    properties["create_pull_request"] = buildJsonObject {
                        put("type", "boolean")
                        put("description", "Explicitly request a new pull request from the cloud task. Defaults false; omit or use false when head_ref targets existing work.")
                    }
                    properties["comment_id"] = field("integer")
                    properties["event"] = choice("APPROVE", "REQUEST_CHANGES", "COMMENT")
                    properties["comments"] = buildJsonObject {
                        put("type", "array")
                        put("maxItems", 30)
                        put(
                            "items",
                            buildJsonObject {
                                put("type", "object")
                                put(
                                    "properties",
                                    buildJsonObject {
                                        put("path", field("string"))
                                        put("line", field("integer"))
                                        put("side", choice("LEFT", "RIGHT"))
                                        put("body", field("string"))
                                        put("start_line", field("integer"))
                                        put("start_side", choice("LEFT", "RIGHT"))
                                    }
                                )
                                put("required", JsonArray(listOf("path", "line", "body").map(::JsonPrimitive)))
                                put("additionalProperties", false)
                            }
                        )
                    }
                    properties["draft"] = field("boolean")
                    properties["per_page"] = integer(1, 100, "Pull requests per page; default 20.")
                    properties["page"] = integer(1, 1000)
                    properties["check_page"] = field("integer")
                    properties["include_patches"] = field("boolean")
                    properties["review_inventory"] = JsonObject(field("boolean") + ("description" to JsonPrimitive(dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.PR_INVENTORY_GUIDANCE)))
                    properties["inventory_after_page"] = field("integer")
                    properties["include_files"] = field("boolean")
                    properties["include_checks"] = field("boolean")
                    properties["include_health"] = field("boolean")
                }
                "github_ci" -> {
                    properties["action"] = choice("failure", "workflows", "definitions", "runs", "run", "status", "jobs", "job", "logs", "artifacts", "dispatch", "rerun", "rerun_failed_jobs", "rerun_all", "cancel")
                    properties["execution_id"] = buildJsonObject {
                        put("type", "string")
                        put("maxLength", 80)
                        put("description", "Reuse for recovery. Supply a new ID only for a separately requested execution after reconciling the previous receipt; never change it to retry a lost response.")
                    }
                    listOf("run_id", "job_id", "run_attempt").forEach { key ->
                        properties[key] = buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put(
                                "description",
                                when (key) {
                                    "run_id" -> "Run ID from action=runs; different from workflow_id."
                                    "run_attempt" -> "Positive workflow run attempt observed in run metadata; never a job ID."
                                    else -> "Job ID from action=jobs; never a step number."
                                }
                            )
                        }
                    }
                    properties["page"] = integer(1, 1000)
                    properties["index_cursor"] = integer(0)
                    properties["per_page"] = integer(1, 100)
                    properties["start_line"] = integer(1, description = "First job log line (one-based).")
                    properties["end_line"] = integer(1, description = "Inclusive last job log line. A request can span at most 2,000 lines. Omit for the default bounded window.")
                    properties["start_offset"] = integer(0)
                    properties["expected_source_sha256"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[a-f0-9]{64}$")
                        put("description", "Exact captured job log digest from source_sha256. Keep it on later slices; a changed source is rejected.")
                    }
                    properties["expected_head_sha"] = field("string")
                    listOf("workflow_id", "branch", "ref", "actor", "event", "created", "head_sha").forEach { properties[it] = field("string") }
                    properties["status"] = buildJsonObject {
                        put("type", "string")
                        put("description", "Workflow run status or conclusion. For failed runs use status=failure alone.")
                    }
                    properties["workflow_id"] = buildJsonObject {
                        put("type", JsonArray(listOf("string", "integer").map(::JsonPrimitive)))
                        put("minimum", 1)
                        put("minLength", 1)
                        put("description", "Workflow ID or YAML filename from workflows; never a run ID.")
                    }
                    properties["inputs"] = field("object")
                }
                "github_watch_checks" -> {
                    properties["follow_pr"] = field("boolean")
                    properties["all_checks"] = field("boolean")
                    properties["pr_number"] = field("integer")
                    properties["run_id"] = field("integer")
                    properties["run_attempt"] = integer(1, Int.MAX_VALUE, "Expected workflow attempt for a fixed run_id.")
                    properties["commit_sha"] = buildJsonObject {
                        put("type", "string")
                        put("pattern", "^[a-fA-F0-9]{40}$")
                    }
                    properties["wait_timeout_seconds"] = integer(1, 30, "Bound initial reads and inline polling to this interval; returns observed outcomes without creating a background subscription. Omit for background watching.")
                }
                "github_release" -> {
                    properties["execution_id"] = buildJsonObject {
                        put("type", "string")
                        put("maxLength", 80)
                        put("description", "Reuse for recovery; a separately requested publication needs a new ID after reconciling the earlier receipt.")
                    }
                    properties["action"] = choice("status", "publish", "tags", "tag", "create_tag", "list", "detail")
                    properties["release_id"] = buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", Long.MAX_VALUE)
                        put("description", "For detail, use the release ID returned by list or status. Select either release_id or tag_name.")
                    }
                    listOf("tag_name", "target_commitish", "name", "body", "workflow_id", "expected_head_sha", "ref").forEach { properties[it] = field("string") }
                    properties["workflow_run_id"] = buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                        put("maximum", Long.MAX_VALUE)
                        put("description", "Exact 64-bit run ID from the accepted release dispatch receipt; never a workflow ID.")
                    }
                    properties["inputs"] = field("object")
                    properties["release_strategy"] = choice("auto", "workflow", "direct")
                    properties["draft"] = field("boolean")
                    properties["prerelease"] = field("boolean")
                    properties["page"] = field("integer")
                    properties["per_page"] = integer(1, 100, default = 30)
                }
                "github_issue" -> {
                    properties["action"] = JsonObject(choice("list", "headers", "context", "comments", "history", "create", "update", *dev.chungjungsoo.gptmobile.data.github.GitHubCollaboration.issueActions.toTypedArray(), *dev.chungjungsoo.gptmobile.data.github.GitHubIssueManagement.nativeActions.keys.toTypedArray()) + ("description" to JsonPrimitive("Use list to discover issues, milestones for milestone IDs, and dependencies/dependents for both relationship directions. Management writes require observed identity and revision guards.")))
                    properties["issue_number"] = buildJsonObject {
                        put("type", "integer")
                        put("minimum", 1)
                        put("description", "Required for headers/context/comments/history/update. Discover an existing issue_number with action=list first; never invent one.")
                    }
                    properties["page"] = field("integer")
                    listOf("title", "body", "expected_updated_at").forEach { properties[it] = field("string") }
                    properties["per_page"] = integer(1, 100, default = 30)
                    properties["sort"] = choice("created", "updated", "comments")
                    properties["direction"] = choice("asc", "desc")
                    properties["state"] = choice("open", "closed", "all")
                    listOf("milestone_number", "expected_repository_id", "expected_milestone_id", "expected_issue_id", "blocking_issue_number", "expected_blocking_issue_id").forEach {
                        properties[it] = buildJsonObject {
                            put("type", "integer")
                            put("minimum", 1)
                            put("maximum", Long.MAX_VALUE)
                        }
                    }
                    listOf("description", "due_on", "expected_blocking_updated_at", "expected_dependencies_sha256").forEach { properties[it] = field("string") }
                }
            }
            if (operation in setOf("github_pr", "github_issue")) {
                listOf("thread_id", "after", "label", "expected_comment_updated_at").forEach { properties[it] = field("string") }
                listOf("review_id", "reaction_id", "comment_id").forEach { properties[it] = integer(1) }
                listOf("reviewers", "team_reviewers", "labels", "assignees").forEach { key ->
                    properties[key] = buildJsonObject {
                        put("type", "array")
                        put("maxItems", 30)
                        put("items", field("string"))
                    }
                }
                properties["reaction"] = choice("+1", "-1", "laugh", "confused", "heart", "hooray", "rocket", "eyes")
                properties["lock_reason"] = choice("off-topic", "too heated", "resolved", "spam")
                properties["merge_method"] = choice("squash", "merge", "rebase")
            }
            if (operation in setOf("github_context", "github_ci", "github_pr", "github_read", "github_issue")) properties["response_detail"] = choice("compact", "full")
            val description = when (operation) {
                "github_repository" -> "Create a repository, fork upstream, import an independent snapshot/history, or clone on the gateway. Explicit destination_owner, destination_repo, owner_type and visibility are required for remote creation; source_owner/source_repo stay separate. Import requires source_ref and copy_mode. Snapshot copies the exact file tree without history; history, Git LFS and local clone require a qualified Git gateway. Status uses expected_repository_id for native creation or operation_id for a gateway transfer, plus operation from the retained receipt. Asynchronous acceptance alone is not completion. Creation never changes the selected workspace."
                "github_context" -> "Changes:base_sha. repositories and commit_search require query. Use status for a known owner/repo and ref. Fixture recovery:base_sha=origin,commit_sha=head. organization_repositories takes an exact organization login outside a repository-bound job; copy returned continuation IDs and paging."
                "github_search" -> "Search pinned code, paths (mode=paths), or live is:issue/is:pr. Follow source_read_call."
                "github_read" -> "Read ranges or evidence_id. Each range takes end_line or max_lines, never both. For paths follow source_read_call, then source_coverage.next_action."
                "github_stage_patch" -> "Stage an exact replacement with target_file, search_snippet and replacement_snippet, or SHA-checked edits. Reads the pinned blob and rejects ambiguous anchors. Returns immutable version/stage_id and preserves publication receipts. Supply restore_stage_id alone to select its saved version. If the branch advanced, use restore_stage_id, branch and the new expected_head_sha to revalidate unchanged files without publishing. Review the returned stage ID before committing."
                "github_commit" -> "Create a working branch, commit a validated stage_id, or delete_branch with expected_head_sha after dependency inspection. Ordinary deletion blocks selected/default/protected branches, unmerged commits, open PRs and active runs. delete_fixture_branch additionally requires durable same-task ownership from fixture_plan=content_v1, origin_head_sha and a verified chain containing only its exact synthetic file; it never grants generic unmerged-branch deletion. GitHub deletion is not an atomic SHA lease."
                "github_write" -> "Every files item requires a repository-relative path (for example app/src/main/kotlin/.../MainActivity.kt), never an absolute path or directory. Stage up to 20 UTF-8 file creations, replacements or deletions for exact user approval and one atomic commit on a working branch. Supply expected_head_sha and expected_blob_sha for existing files. Replacements require content; deletions require delete=true and no content. Never write to the default branch."
                "github_pr" -> "Canonical pull-request tool (also known as github_pull_request). Copilot is enabled by default in saved, bound GitHub conversations unless a current plugin or conversation preference disables it. Availability alone never starts cloud work. copilot_create_task requires request_id,prompt,base_ref,expected_base_sha; the preview Agent tasks API requires an eligible Copilot account and Agent tasks write permission. Explain the delegated task before submission and report observed acceptance, execution state and returned artifacts without claiming unverified results. Native direct mode needs no Gateway; the selected Gateway can manage standalone continuation. copilot_task_status resumes by task_id/request_id or gateway_job_id on the original Gateway; copilot_tasks discovers remote tasks read-only. Never replay uncertain creation or switch owners. GitHub cloud work continues when the app closes; remote completion does not prove CI, exact-head acceptance or merge authority. Copilot Agent Merge: agent_merge_status reads enrollment; agent_merge_enable/update require current expected_head_sha and permitted allowed_actions; agent_merge_disable stops watching. Copilot credits are billed separately. No Agent Merge tool automatically merges a PR. Start with {\"action\":\"list\"} when the PR number is unknown. For one known PR use {\"action\":\"context\",\"pull_number\":<observed positive number>}. Prefer headers for title/state/head/base only; ordinary context for files/checks and include_health=true for merge readiness. ${dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema.PR_INVENTORY_GUIDANCE} Use github_watch_checks once for ongoing CI; do not repeatedly poll from the model. Writes require the current expected head SHA. Use ready/draft for explicit draft transitions. threads returns observed thread IDs for resolve_thread/reopen_thread; follow pageInfo using after. edit_comment and edit_review_comment require expected_comment_updated_at. enable_auto_merge queues GitHub auto-merge under repository rules and does not prove a completed merge."
                "github_ci" -> "For repository summaries, inspect the selected branch/head and recent relevant runs; traverse full history only when requested. For CI diagnosis, resolve and pin the selected head, then inspect completed failed runs at each run's latest attempt. Skipped notification workflows are not failed builds; a complete empty failure query is a valid finding. Discover workflows, then runs (100/page), then jobs using run_id. Runs filters use status; returned runs include conclusion. job/logs require job_id; artifacts requires run_id. status inspects run_id/job_id or selected commit/ref checks. Empty collections are valid. definitions reads pinned YAML outlines. Logs use start_line/end_line/start_offset continuations, with positive ordered line bounds spanning at most 2000 lines. dispatch requires a discovered workflow_id and explicit ref; a run_id is not a workflow_id. rerun/rerun_failed_jobs with job_id retries the selected failed or timed-out job and its dependents. Omit job_id only to retry all failed jobs; rerun_all retries the full completed run. Never cancel an active run to force a retry. Follow continuation_call exactly."
                "github_watch_checks" -> "Watch a PR by pr_number, a run by run_id, or all checks by all_checks=true with an exact commit_sha. Omit wait_timeout_seconds for background updates in a saved chat; supply 1..30 for bounded inline reads and polling, returning an observed outcome or pending timeout without creating a subscription. Optional follow_pr=true follows new PR revisions."
                "github_issue" -> "Discover issues with action=list (PRs excluded). Use issue_context_calls to read bodies. headers/context/comments/history require an observed issue_number. Milestones: use milestones/milestone, then create_milestone/update_milestone with expected_repository_id; update also requires milestone_number, expected_milestone_id and expected_updated_at. Optional fields: title, description, state=open/closed, due_on=UTC YYYY-MM-DDTHH:MM:SSZ. Dependencies: dependencies reads blocked-by, dependents reads blocking. add_dependency/remove_dependency require same-repository issue_number and blocking_issue_number, their expected_issue_id/expected_blocking_issue_id and expected_updated_at/expected_blocking_updated_at, plus expected_repository_id and expected_dependencies_sha256 from the complete dependencies inventory. Management writes require exact approval. Unknown writes stay fenced; a saved successful HTTP receipt can be checked with fresh readback without sending again. Timeline is not a full body-edit history."
                else -> "Inspect release notes (detail), tags/annotations (tag), paginated tags/list, create_tag or explicitly publish the selected release."
            } + when (operation) {
                "github_read", "github_search" ->
                    " Pair owner and repo or omit both."
                "github_context", "github_ci", "github_pr", "github_issue" ->
                    " Pair owner and repo or omit both."
                else -> " Follow the exact continuation_call. For new calls, supply owner and repo together."
            } + if (operation in setOf("github_read", "github_search", "github_context", "github_ci", "github_pr", "github_issue")) {
                " Follow continuation_call. recovery_call is for missed pages or rereads."
            } else {
                ""
            }
            return AgentToolDefinition(
                modelName,
                description,
                buildJsonObject {
                    put("type", "object")
                    put("properties", JsonObject(properties))
                    put("additionalProperties", false)
                    GitHubOperationArguments.schemaAlternatives(operation)?.let { put("anyOf", it) }
                    // Prevent the provider from producing a local cursor mixed with
                    // fresh-read filters. The old anyOf still describes action prerequisites.
                    if ("view_cursor" in properties) {
                        put("oneOf", GitHubOperationArguments.exclusiveSavedViewAlternatives(JsonObject(properties)))
                    }
                },
                workflowLinks = workflowLinks
            )
        }
    }
}
