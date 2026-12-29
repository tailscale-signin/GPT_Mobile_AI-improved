package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentTool
import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.AgentToolExecutionOwner
import dev.chungjungsoo.gptmobile.data.agent.AgentToolResult
import dev.chungjungsoo.gptmobile.data.agent.GitHubTaskSourceRejected
import dev.chungjungsoo.gptmobile.data.agent.OwnedAgentTool
import dev.chungjungsoo.gptmobile.data.agent.PreparableAgentTool
import dev.chungjungsoo.gptmobile.data.agent.ToolReceiptObserver
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Keep repository dispatch inside the target for which this task can retain acceptance evidence. */
internal class GitHubBoundRepositoryTool(
    private val delegate: AgentTool,
    repository: GitHubRepositoryContext,
    private val connectionMatches: Boolean = true,
    private val readSources: Set<String> = emptySet(),
    private val readOnly: Boolean = false,
    private val readReference: GitHubReadReference? = null,
    private val sourceArguments: (suspend (AgentToolDefinition, JsonObject) -> JsonObject)? = null
) : PreparableAgentTool,
    OwnedAgentTool {
    private val repository = normalizeGitHubRepository(repository.owner, repository.repo).let { (owner, repo) ->
        repository.copy(owner = requireNotNull(owner), repo = requireNotNull(repo))
    }
    override val definition get() = delegate.definition
    override val searchValidationOwner get() = delegate.searchValidationOwner
    override val managesExecutionBudget get() = delegate.managesExecutionBudget
    override val coordinatesChildWork get() = delegate.coordinatesChildWork
    override val executionOwner get() = (delegate as? OwnedAgentTool)?.executionOwner ?: AgentToolExecutionOwner.CLIENT

    override fun withChildBudget(bind: (AgentTool) -> AgentTool): AgentTool =
        GitHubBoundRepositoryTool(
            delegate.withChildBudget { child -> bind(GitHubBoundRepositoryTool(child, repository, connectionMatches, readSources, readOnly, readReference, sourceArguments)) },
            repository,
            connectionMatches,
            readSources,
            readOnly,
            readReference,
            sourceArguments
        )

    override suspend fun execute(callId: String, arguments: JsonObject): AgentToolResult = try {
        val bounded = boundSourceArguments(arguments)
        withReadScope(bounded) { observeBoundCall(callId, arguments, bounded) { retainBinding(delegate.execute(callId, bounded), arguments, bounded) } }
    } catch (rejected: Rejected) {
        rejected.result(callId)
    } catch (rejected: GitHubTaskSourceRejected) {
        Rejected(rejected.errorCode, rejected.message.orEmpty(), null, rejected.correction).result(callId)
    }

    override suspend fun prepareExecution(callId: String, arguments: JsonObject): suspend () -> AgentToolResult {
        val bounded = try {
            boundSourceArguments(arguments)
        } catch (rejected: Rejected) {
            return { rejected.result(callId) }
        } catch (rejected: GitHubTaskSourceRejected) {
            return { Rejected(rejected.errorCode, rejected.message.orEmpty(), null, rejected.correction).result(callId) }
        }
        val prepared = withReadScope(bounded) {
            (delegate as? PreparableAgentTool)?.prepareExecution(callId, bounded)
                ?: { delegate.execute(callId, bounded) }
        }
        return {
            try {
                if (sourceArguments != null && boundSourceArguments(arguments) != bounded) {
                    throw Rejected("GITHUB_TASK_SOURCE_MISMATCH", "The accepted PR source changed after preparation. Reconcile its current head before preparing the operation again. No operation was dispatched.", null)
                }
                withReadScope(bounded) { observeBoundCall(callId, arguments, bounded) { retainBinding(prepared(), arguments, bounded) } }
            } catch (rejected: Rejected) {
                rejected.result(callId)
            } catch (rejected: GitHubTaskSourceRejected) {
                Rejected(rejected.errorCode, rejected.message.orEmpty(), null, rejected.correction).result(callId)
            }
        }
    }

    private suspend fun <T> withReadScope(arguments: JsonObject, block: suspend () -> T): T = withContext(
        GitHubRepositoryReadScope(repository, readSources.takeIf { readReference == null }.orEmpty(), definition.name, definition.inputSchema, arguments, native = true, connectionMatches = connectionMatches)
    ) { block() }

    private suspend fun boundSourceArguments(arguments: JsonObject): JsonObject {
        val bounded = boundArguments(arguments)
        // Explicit upstream reads retain their own source revision. The task's PR
        // selector applies only to its already-authorized destination repository.
        val owner = (bounded["owner"] as? JsonPrimitive)?.content
        val repo = (bounded["repo"] as? JsonPrimitive)?.content
        if (!owner.equals(repository.owner, true) || !repo.equals(repository.repo, true)) return bounded
        return sourceArguments?.invoke(definition, bounded) ?: bounded
    }

    /** Bind the raw receipt back to the authorized call before replay retention bounds it. */
    private suspend fun observeBoundCall(callId: String, original: JsonObject, bounded: JsonObject, execute: suspend () -> AgentToolResult): AgentToolResult {
        val observer = currentCoroutineContext()[ToolReceiptObserver]
        if (observer == null || original == bounded) return execute()
        return withContext(
            ToolReceiptObserver { call, result ->
                if (call.callId == callId && call.name == definition.name && call.arguments == bounded) {
                    observer.observe(call.copy(arguments = original), retainBinding(result, original, bounded))
                } else {
                    observer.observe(call, result)
                }
            }
        ) { execute() }
    }

    /** Verification must see the exact normalized target supplied to the executor. */
    private fun retainBinding(result: AgentToolResult, original: JsonObject, bounded: JsonObject): AgentToolResult {
        val observed = dev.chungjungsoo.gptmobile.data.agent.GitHubSearchValidationEvidence.rebindRepositoryArguments(result, definition.name, bounded, original)
        if (bounded == original) return observed
        return dev.chungjungsoo.gptmobile.data.agent.ToolArgumentNormalization.retain(observed, bounded, dev.chungjungsoo.gptmobile.data.agent.ToolArgumentNormalization.Kind.REPOSITORY_BINDING)
    }

    private fun boundArguments(arguments: JsonObject): JsonObject {
        if (readReference != null && !readReference.permits(GitHubOperationTool.operationName(definition.name), arguments)) {
            throw Rejected("PERMISSION_DENIED", "Use the requested issue or pull request number with a context or headers read.", null)
        }
        // Saved views are authorized local evidence, with their own exact cursor contract.
        // Graph operations already carry an immutable workspace scope and reject target overrides.
        if (GitHubOperationTool.operationName(definition.name) != null && "view_cursor" in arguments) return arguments
        val native = if (definition.name.substringBefore("__") == "github") {
            arguments
        } else {
            GitHubOperationTool.nativeArguments(definition.name, arguments) ?: return arguments
        }
        val action = (native["action"] as? JsonPrimitive)?.content.orEmpty()
        if (readOnly && !GitHubTargetPolicy.isReadAction(action) && action != "read_saved_result") {
            throw Rejected("PERMISSION_DENIED", "This session audit permits read-only GitHub observations.", null)
        }
        if (action in GitHubRepositoryLifecycle.actions) {
            if (!connectionMatches) throw Rejected("GITHUB_REPOSITORY_TARGET_MISMATCH", "Select the intended GitHub account before creating or importing a repository.", null)
            return arguments // Exact administrative approval binds the explicit destination fields.
        }
        if (GitHubTargetPolicy.isAccountAction(action) || action == "read_saved_result") return arguments
        val requested = try {
            normalizeGitHubRepository(stringField(arguments, "owner"), stringField(arguments, "repo"))
        } catch (invalid: IllegalArgumentException) {
            throw Rejected("INVALID_ARGUMENTS", invalid.message.orEmpty(), null)
        }
        val owner = requested.first ?: repository.owner
        val repo = requested.second ?: repository.repo
        val sourceRead = readReference == null &&
            connectionMatches &&
            GitHubTargetPolicy.isReadAction(action) &&
            "$owner/$repo".lowercase(java.util.Locale.ROOT) in readSources
        if (sourceRead) return GitHubActionIdentity.bind(arguments, GitHubRepositoryContext(owner, repo, ""))
        if (!connectionMatches || !owner.equals(repository.owner, true) || !repo.equals(repository.repo, true)) {
            throw Rejected(
                "GITHUB_REPOSITORY_TARGET_MISMATCH",
                "This task's evidence is bound to ${repository.fullName} and its selected connection. Use Change repository to select the verified intended destination and connection, then resume the saved request. Creation receipts and unfinished requirements remain retained; resolve_context cannot switch this task's destination. No repository operation was dispatched.",
                "$owner/$repo"
            )
        }
        // Explicitly pin both fields so a restored or discovered context cannot silently retarget omissions.
        // Branches, refs, paths and operation aliases retain their original meaning.
        return GitHubActionIdentity.bind(arguments, repository)
    }

    private fun stringField(arguments: JsonObject, key: String): String? {
        val value = arguments[key] ?: return null
        if (value == JsonNull) return null
        require(value is JsonPrimitive && value.isString) { "$key must be a repository name string." }
        return value.content
    }

    private inner class Rejected(val code: String, message: String, val requested: String?, val correction: JsonObject? = null) : IllegalArgumentException(message) {
        fun result(callId: String) = AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "github.bound-target.v1")
                    put("error_code", code)
                    put("dispatched", false)
                    put("failed_stage", "tool_precheck")
                    put("dispatch_state", "PRECHECK_REJECTED")
                    if (code == "GITHUB_REPOSITORY_TARGET_MISMATCH") put("recovery_actions", kotlinx.serialization.json.JsonArray(listOf(JsonPrimitive("CHANGE_REPOSITORY"))))
                    put("selected_repository", repository.fullName)
                    requested?.let { put("requested_repository", it) }
                    put("message", message.orEmpty())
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
            isError = true,
            errorCode = code,
            dispatched = false
        )
    }
}
