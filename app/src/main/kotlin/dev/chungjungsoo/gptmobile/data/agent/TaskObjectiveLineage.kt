package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial
import java.security.MessageDigest
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Content-free attribution. The existing accepted task, permissions and journals remain authoritative. */
data class TaskObjectiveLineage(
    val rootId: String,
    val objectiveVersion: String,
    val requestDigest: String,
    val attemptId: String,
    val trigger: String,
    val parentAttemptId: String? = null
) {
    init {
        require(listOf(rootId, objectiveVersion, requestDigest, attemptId).all { it.matches(Regex("[a-f0-9]{64}")) })
        require(parentAttemptId == null || parentAttemptId.matches(Regex("[a-f0-9]{64}")))
        require(trigger.matches(Regex("[A-Za-z][A-Za-z0-9_-]{0,79}")))
    }

    fun receipt(): JsonObject = buildJsonObject {
        put("schema", "task.objective-lineage.v1")
        put("root_id", rootId)
        put("objective_version", objectiveVersion)
        put("request_sha256", requestDigest)
        put("attempt_id", attemptId)
        put("trigger", trigger)
        parentAttemptId?.let { put("parent_attempt_id", it) }
        put("execution_authority", false)
    }

    fun child(request: String, attempt: String, role: String): TaskObjectiveLineage = copy(
        requestDigest = digest(request),
        attemptId = digest("attempt:$attempt"),
        parentAttemptId = attemptId,
        trigger = safeRole(role)
    )

    /** Fresh results acquire attribution before their existing checkpoint and evidence writes. */
    fun attach(result: AgentToolResult): AgentToolResult = result.copy(
        executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("task_objective" to receipt()))
    )

    companion object {
        fun accepted(rootWorkId: String, request: String, attempt: String, role: String = "PRIMARY"): TaskObjectiveLineage {
            require(rootWorkId.isNotBlank() && attempt.isNotBlank())
            val requestDigest = digest(request)
            return TaskObjectiveLineage(
                rootId = digest("task:$rootWorkId"),
                objectiveVersion = digest("objective.v1:$requestDigest"),
                requestDigest = requestDigest,
                attemptId = digest("attempt:$attempt"),
                trigger = safeRole(role)
            )
        }

        private fun safeRole(role: String) = role.takeIf { it.matches(Regex("[A-Za-z][A-Za-z0-9_-]{0,79}")) } ?: "UNSPECIFIED"
        private fun digest(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

/** Inherits only explicit accepted exclusions; source quotations cannot add parent instructions. */
internal class TaskObjectiveScope(
    val lineage: TaskObjectiveLineage,
    val exclusions: List<String>,
    private val toolsDisabled: Boolean = false,
    private val blockedCapabilities: Set<AgentToolCapability> = emptySet()
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<TaskObjectiveScope> {
        private val exclusion = Regex("(?iu)\\b(?:do not|don['’]t|never|without|exclude|avoid|no (?:tools|search|browsing|web research)|não|nao|no utilices|sin usar|ne pas|sans|nicht|ohne)\\b")
        private val noTools = Regex("(?iu)\\b(?:no tools|(?:do not|don['’]t|never) use (?:any )?tools|without (?:using )?tools)\\b")
        private val noSearch = Regex("(?iu)\\b(?:no search|(?:do not|don['’]t|never) search|without searching)\\b")
        private val noBrowsing = Regex("(?iu)\\b(?:no browsing|(?:do not|don['’]t|never) browse|without browsing)\\b")
        private val noWebResearch = Regex("(?iu)\\b(?:no web research|(?:do not|don['’]t|never) (?:use|research (?:on|using)) the (?:web|internet)|without (?:using )?the (?:web|internet))\\b")
        private val researchCapabilities = setOf(AgentToolCapability.WEB_SEARCH, AgentToolCapability.PAGE_READER)

        fun accepted(lineage: TaskObjectiveLineage, request: String): TaskObjectiveScope {
            val intent = GitHubRequestMaterial.project(request).intent
            val clauses = intent.split(Regex("(?<=[.!?;])\\s+|\\r?\\n"))
                .map(String::trim).filter { it.isNotEmpty() && exclusion.containsMatchIn(it) }.distinct()
            // Do not silently lose an accepted constraint to make a child prompt fit.
            val blocked = buildSet {
                if (noSearch.containsMatchIn(intent)) add(AgentToolCapability.WEB_SEARCH)
                if (noBrowsing.containsMatchIn(intent)) add(AgentToolCapability.PAGE_READER)
                if (noWebResearch.containsMatchIn(intent)) addAll(researchCapabilities)
            }
            return TaskObjectiveScope(lineage, clauses, noTools.containsMatchIn(intent), blocked)
        }
    }

    fun child(request: String, attempt: String, role: String): TaskObjectiveScope =
        TaskObjectiveScope(lineage.child(request, attempt, role), exclusions, toolsDisabled, blockedCapabilities)

    fun forObjective(objective: TaskObjectiveLineage, request: String): TaskObjectiveScope {
        val accepted = accepted(objective, request)
        return if (lineage.rootId == objective.rootId && lineage.objectiveVersion == objective.objectiveVersion) {
            TaskObjectiveScope(objective, (exclusions + accepted.exclusions).distinct(), toolsDisabled || accepted.toolsDisabled, blockedCapabilities + accepted.blockedCapabilities)
        } else {
            accepted
        }
    }

    val hasToolExclusions: Boolean get() = toolsDisabled || blockedCapabilities.isNotEmpty()
    val permitsAnyTools: Boolean get() = !toolsDisabled

    /** An opaque Gateway cannot advertise a capability-specific subset of its internal tools. */
    val permitsOpaqueTools: Boolean get() = !hasToolExclusions

    fun permits(definition: AgentToolDefinition): Boolean = !toolsDisabled && definition.capabilities.none { it in blockedCapabilities }

    /** Native capability labels enforce clear exclusions before local dispatch; prompts cannot lift them. */
    fun rejection(callId: String, definition: AgentToolDefinition): AgentToolResult? {
        val reason = when {
            toolsDisabled -> "NO_TOOLS"
            definition.capabilities.any { it in blockedCapabilities } -> "EXCLUDED_RESEARCH_CAPABILITY"
            else -> return null
        }
        return AgentToolResult(
            callId,
            ToolResultContent.Text("The accepted task excludes ${if (reason == "NO_TOOLS") "tool use" else "this research capability"}. No operation was dispatched. Continue from permitted retained evidence; a child instruction cannot lift a parent exclusion."),
            true,
            executionReceipt = buildJsonObject { put("task_exclusion", reason) },
            errorCode = "TASK_EXCLUSION_BLOCKED",
            dispatched = false
        )
    }

    fun observePolicy(definition: AgentToolDefinition, result: AgentToolResult): AgentToolResult {
        val selected = if (toolsDisabled || definition.capabilities.any { it in blockedCapabilities }) PolicyShadowObservation.Decision.BLOCK else PolicyShadowObservation.Decision.ALLOW
        // Compare a deliberately stricter research candidate without applying it: it conflates
        // search and page reading. Other domains have no candidate, rather than a fabricated match.
        val candidate = definition.capabilities.takeIf { it.any(researchCapabilities::contains) }?.let {
            PolicyShadowObservation.Candidate(
                "task-exclusions.preview-broad-web.v1",
                if (toolsDisabled || blockedCapabilities.any(researchCapabilities::contains)) PolicyShadowObservation.Decision.BLOCK else PolicyShadowObservation.Decision.ALLOW
            )
        }
        val input = buildJsonObject {
            put("objective_version", lineage.objectiveVersion)
            put("request_sha256", lineage.requestDigest)
            put("tool", definition.name)
            put("capabilities", JsonArray(definition.capabilities.map { it.name }.sorted().map(::JsonPrimitive)))
            put("tools_disabled", toolsDisabled)
            put("blocked_capabilities", JsonArray(blockedCapabilities.map { it.name }.sorted().map(::JsonPrimitive)))
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        val observation = PolicyShadowObservation.record(digest, "task-exclusions.v1", selected, candidate)
        return lineage.attach(result.copy(executionReceipt = JsonObject(result.executionReceipt.orEmpty() + ("policy_shadow" to observation))))
    }

    fun delegatedRequest(request: String): String {
        if (exclusions.isEmpty()) return request
        // JSON strings preserve boundaries if an exclusion itself contains markup or newlines.
        val constraints = JsonArray(exclusions.map(::JsonPrimitive))
        return "Accepted parent exclusions (inherit these within the existing tool and privacy permissions):\n$constraints\n\nDelegated subtask:\n$request"
    }
}
