package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubActionIdentity
import dev.chungjungsoo.gptmobile.data.github.GitHubCiLogPage
import dev.chungjungsoo.gptmobile.data.github.GitHubCiObservationReport
import dev.chungjungsoo.gptmobile.data.github.GitHubEvidenceBook
import dev.chungjungsoo.gptmobile.data.github.GitHubSemanticSummary
import dev.chungjungsoo.gptmobile.data.github.normalizeGitHubRepository
import java.util.Locale
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** A small read plan for a stalled CI diagnosis, using authorized contracts and observed identities. */
internal class GitHubCiInvestigationRecovery(task: String?) {
    private val diagnosisOnly = task != null && GitHubCiObservationReport.matches(task)
    private val enabled = diagnosisOnly || task != null && GitHubCiReadProgress.requiresValidation(task)
    private var active = false
    val isActive get() = active

    // Ordinary tasks must not acquire dynamic contracts for an inactive CI planner.
    val needsCatalog get() = active || diagnosisOnly
    private val observations = linkedMapOf<String, Observation>()
    private val historicalObservations = linkedMapOf<String, Observation>()
    private val automaticCalls = linkedSetOf<String>()
    private val savedSources = GitHubSavedEvidence.Reconstruction()
    private data class BootstrapTarget(val ciName: String, val scope: JsonObject)
    private var bootstrapTarget: BootstrapTarget? = null

    private data class Observation(
        val call: ProviderEvent.ToolCall,
        val successful: Boolean,
        val scope: JsonObject,
        val data: JsonObject,
        val requestedRepository: Pair<String?, String?>?,
        val boundResource: Boolean,
        val liveRead: Boolean,
        val sourceSha: String? = null,
        val completedLogSource: Boolean = false
    )

    /** Historical exchanges are authorized by the same-task recovery loader.
     * They are planning hints, never new provider messages or current status.
     */
    fun restoreAuthorizedHistory(exchanges: List<AgentToolExchange>) {
        if (!diagnosisOnly) return
        exchanges.takeLast(64).forEach { capture(it, historical = true) }
    }

    /** Capture bounded identities before the runner discards full retained payloads for replay. */
    fun observe(exchange: AgentToolExchange) = capture(exchange, historical = false)

    private fun capture(exchange: AgentToolExchange, historical: Boolean) {
        if (!enabled) return
        for (call in exchange.calls) {
            val operation = operationIdentity(call.name) ?: continue
            val result = exchange.results.firstOrNull { it.callId == call.callId } ?: continue
            if (!historical && call.callId.startsWith(PREFIX)) automaticCalls += call.callId
            val savedPage = if ("view_cursor" in call.arguments) GitHubSavedEvidence.page(call, result) ?: continue else null
            val original = savedPage?.let { page ->
                val id = (result.executionReceipt?.get("saved_view_source_call_id") as? JsonPrimitive)?.contentOrNull
                (observations[id] ?: historicalObservations[id])?.takeIf { it.sourceSha == page.source && it.call.name == operation && it.call.arguments.text("action") == page.arguments.text("action") }
            }
            // A local page can enrich its observed source, but cannot create a
            // fresh live pin or adopt another result's run/job selectors.
            if (savedPage != null && original == null) continue
            val arguments = GitHubActionIdentity.canonicalArguments(operation, original?.call?.arguments ?: call.arguments)
            if (historical && !historicalRead(operation, arguments, result)) continue
            val source = if (savedPage == null) ToolResultEnvelope.element(result.retainedContent ?: result.content) as? JsonObject else savedSources.observe(savedPage)
            // Reused receipts cannot replace the original source with an empty display wrapper.
            if (source?.get("schema") == JsonPrimitive("github.repeat.v1")) continue
            val data = source?.let(GitHubSemanticSummary::data).orEmpty()
            val summary = result.executionReceipt?.get("semantic_summary") as? JsonObject
            val scope = original?.scope ?: result.executionReceipt?.get("resource_context") as? JsonObject
            val resolved = (result.executionReceipt?.get("corrected_arguments") ?: result.executionReceipt?.get("canonical_arguments") ?: result.executionReceipt?.get("resolved_arguments")) as? JsonObject
            val bounded = buildJsonObject {
                for (key in listOf("commit_sha", "head_sha", "branch", "run_id", "run_attempt", "job_id", "status", "conclusion", "total_lines", "page", "per_page", "has_more", "pagination_inconsistent", "total_count", "returned")) {
                    (data[key] ?: summary?.get(key)?.takeUnless { historical })?.let { put(key, it) }
                }
                if (operation.substringBefore("__") == "github_context" && arguments.text("action") == "status") {
                    val latest = data["latest_workflow"] as? JsonObject
                    if (latest != null &&
                        latest.text("status") == "completed" &&
                        latest.text("conclusion") == "skipped" &&
                        latest["head_sha"] == data["commit_sha"] &&
                        GitHubCiReadProgress.utility(latest)
                    ) {
                        put("skipped_utility_at_head", true)
                    }
                }
                if (arguments.text("action") == "checks" && operation.substringBefore("__") == "github_context") {
                    val locators = failedCheckRunIds(arguments, JsonObject(data), scope)
                    if (locators.isNotEmpty()) put("failed_check_run_ids", JsonArray(locators.map { JsonPrimitive(it) }))
                }
                if (arguments.text("action") == "run") {
                    put("direct_run", JsonObject(data.filterKeys { it in setOf("id", "head_sha", "run_attempt", "status", "conclusion", "name", "path", "workflow_name") }))
                }
                if (historical) {
                    put("retained_jobs_page_complete", completeJobPage(arguments, JsonObject(data)))
                    put("retained_log_window_complete", completeLogWindow(arguments, JsonObject(data)))
                }
                if (arguments.text("action") in setOf("logs", "failure")) {
                    data["source_sha256"]?.let { put("source_sha256", it) }
                    if (data["failure_signal_scope"] == JsonPrimitive("CAPTURED_LOG_ONLY")) {
                        (data["failure_signal_locations"] as? JsonArray)?.let { locations ->
                            put("failure_signal_locations", JsonArray(locations.filterIsInstance<JsonObject>().take(GitHubCiLogPage.signalCategories.size)))
                        }
                    }
                    (summary?.get("apk_size_failure") as? JsonObject ?: dev.chungjungsoo.gptmobile.data.github.GitHubCiSizeGate.observation(arguments, JsonObject(data)))?.let { put("apk_size_failure", it) }
                }
                if (arguments.text("action") in setOf("logs", "failure", "jobs", "job")) {
                    val hintData = if (arguments.text("action") == "jobs") JsonObject(data + ("jobs" to JsonArray((data["jobs"] as? JsonArray).orEmpty().filter { (it as? JsonObject)?.text("conclusion") in FAILED_CONCLUSIONS }))) else JsonObject(data)
                    val hints = dev.chungjungsoo.gptmobile.data.github.GitHubReviewSourceHints.exactSourceLocations(hintData, ciObservation = true)
                    if (hints.isNotEmpty()) put("exact_source_locations", JsonArray(hints))
                }
                for (collection in listOf("workflow_runs", "jobs", "workflows")) {
                    (data[collection] as? JsonArray)?.let { rows ->
                        put(
                            collection,
                            JsonArray(
                                rows.take(100).filterIsInstance<JsonObject>().map { row ->
                                    JsonObject(row.filterKeys { it in setOf("id", "head_sha", "run_id", "run_attempt", "status", "conclusion", "name", "path", "workflow_name") })
                                }
                            )
                        )
                    }
                }
            }
            val destination = if (historical) historicalObservations else observations
            destination.remove(call.callId)
            destination[call.callId] = Observation(
                call.copy(name = operation, arguments = arguments),
                !result.isError && result.errorCode !in ToolResultEnvelope.unknownOutcomeCodes,
                buildJsonObject {
                    for (key in listOf("owner", "repo", "ref", "branch", "selected_ref", "commit_sha", "head_sha", "expected_head_sha")) {
                        (scope?.get(key) ?: resolved?.get(key) ?: arguments[key])?.let { put(key, it) }
                    }
                },
                bounded,
                repository(arguments)?.let { requested ->
                    val bound = resolved?.let(::repository)
                    (requested.first ?: bound?.first) to (requested.second ?: bound?.second)
                },
                scope?.text("owner").orEmpty().isNotBlank() && scope?.text("repo").orEmpty().isNotBlank(),
                original?.liveRead ?: (
                    result.dispatched &&
                        !result.sharedResult &&
                        result.executionReceipt?.get("live_read_status") == JsonPrimitive("PERFORMED") &&
                        result.executionReceipt?.get("live_read_performed") == JsonPrimitive(true)
                    ),
                savedPage?.source ?: (result.executionReceipt?.get("saved_view_source_sha256") as? JsonPrimitive)?.contentOrNull ?: source?.let { GitHubEvidenceBook.digest(it.toString()) },
                !historical &&
                    savedPage == null &&
                    !result.isError &&
                    result.dispatched &&
                    !result.sharedResult &&
                    !result.toolCallBudgetExhausted &&
                    !result.outputBudgetExhausted &&
                    !result.combinedWorkBudgetExhausted &&
                    result.executionReceipt?.get("schema") == JsonPrimitive("github.dispatch.v1") &&
                    result.executionReceipt["parent_result_successful"] == JsonPrimitive(true) &&
                    result.executionReceipt["mutation_requests"] == JsonPrimitive(0) &&
                    result.executionReceipt["requires_reconciliation"] == JsonPrimitive(false) &&
                    dev.chungjungsoo.gptmobile.data.github.GitHubCiLogIdentity.captured(arguments, JsonObject(data))
            )
            while (destination.size > 128) destination.remove(destination.keys.first())
        }
    }

    private fun historicalRead(operation: String, arguments: JsonObject, result: AgentToolResult): Boolean {
        val execution = result.executionReceipt ?: return false
        val action = arguments.text("action")
        if (operation.substringBefore("__") != "github_ci" || action !in setOf("jobs", "logs")) return false
        if (result.isError || result.errorCode != null || !result.dispatched || result.sharedResult) return false
        if (execution["schema"] != JsonPrimitive("github.dispatch.v1") ||
            execution["live_read_performed"] != JsonPrimitive(true) ||
            execution["live_read_status"] != JsonPrimitive("PERFORMED") ||
            execution["read_source"] != JsonPrimitive("LIVE") ||
            execution["requires_reconciliation"] != JsonPrimitive(false) ||
            execution.positiveInt("read_requests") == null ||
            execution["mutation_requests"] != JsonPrimitive(0) ||
            execution["checkpoint_shared_result"] != JsonPrimitive(false) ||
            execution["checkpoint_dispatched"] != JsonPrimitive(true) ||
            execution["checkpoint_call_id"] != JsonPrimitive(result.callId) ||
            execution.text("checkpoint_tool").let { operationIdentity(it) } != operation
        ) {
            return false
        }
        val scope = execution["resource_context"] as? JsonObject ?: return false
        val requested = repository(arguments) ?: return false
        val observed = repository(scope) ?: return false
        if (observed.first.isNullOrBlank() || observed.second.isNullOrBlank()) return false
        if ((requested.first ?: observed.first) != observed.first || (requested.second ?: observed.second) != observed.second) return false
        val selectors = listOf("run_id", "run_attempt", "expected_head_sha") + if (action == "logs") listOf("job_id") else emptyList()
        if (selectors.any { scope[it] != arguments[it] }) return false
        return SHA.matches(arguments.text("expected_head_sha")) &&
            arguments.positiveLong("run_id") != null &&
            arguments.positiveInt("run_attempt") != null &&
            (action != "logs" || arguments.positiveLong("job_id") != null)
    }

    private fun completeJobPage(arguments: JsonObject, data: JsonObject): Boolean {
        if (arguments.text("action") != "jobs") return false
        val rows = data["jobs"] as? JsonArray ?: return false
        val ids = rows.map { (it as? JsonObject)?.positiveLong("id") }
        return (arguments["page"] ?: JsonPrimitive(1)) == JsonPrimitive(1) &&
            data["page"] == JsonPrimitive(1) &&
            data["has_more"] == JsonPrimitive(false) &&
            data["pagination_inconsistent"] != JsonPrimitive(true) &&
            data["complete"] != JsonPrimitive(false) &&
            data["total_count"] == JsonPrimitive(rows.size) &&
            rows.size <= 100 &&
            ids.all { it != null } &&
            ids.toSet().size == ids.size &&
            rows.all { (it as? JsonObject)?.text("status") == "completed" }
    }

    private fun completeLogWindow(arguments: JsonObject, data: JsonObject): Boolean {
        if (arguments.text("action") != "logs") return false
        val first = arguments.positiveInt("start_line") ?: return false
        val end = arguments.positiveInt("end_line") ?: return false
        val total = data.positiveInt("total_lines") ?: return false
        if (first > end || end.toLong() - first >= 2000 || first > total) return false
        if ((arguments["start_offset"] ?: JsonPrimitive(0)) != JsonPrimitive(0) ||
            data["log_complete"] != JsonPrimitive(true) ||
            data["truncated"] != JsonPrimitive(false) ||
            data["has_more"] != JsonPrimitive(false)
        ) {
            return false
        }
        val excerpts = data["excerpts"] as? JsonArray ?: return false
        return excerpts.size == minOf(end, total) - first + 1 &&
            excerpts.withIndex().all { (index, element) ->
                val row = element as? JsonObject
                row?.get("line") == JsonPrimitive(first + index) &&
                    row["start_offset"] == JsonPrimitive(0) &&
                    (row["text"] as? JsonPrimitive)?.isString == true
            }
    }

    fun activate(tools: Collection<AgentToolDefinition>, admit: (ProviderEvent.ToolCall) -> Boolean = { true }): Boolean {
        if (tools.none { it.modelVisible && operationIdentity(it.name)?.substringBefore("__") == "github_ci" }) return false
        val proposed = if (enabled) next(tools) else null
        if (proposed == null || !admit(proposed)) return false
        active = true
        return true
    }

    /**
     * Fresh or restored CI diagnosis must not depend on a model-generated call
     * to start. The native selection is not evidence. A complete task checkpoint
     * can resume its already observed live status and exact run/job identities,
     * subject to current admission. Earlier-turn history is never a live pin.
     */
    fun bootstrap(tools: Collection<AgentToolDefinition>, admit: (ProviderEvent.ToolCall) -> Boolean = { true }): Boolean {
        if (!diagnosisOnly || active) return false
        val candidates = tools.filter { it.modelVisible && operationIdentity(it.name)?.substringBefore("__") == "github_ci" }
            .mapNotNull { ci ->
                val name = operationIdentity(ci.name) ?: return@mapNotNull null
                val target = ci.githubSelectedRepository?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) } ?: return@mapNotNull null
                val ref = ci.githubSelectedRef?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                val matchingContext = tools.any {
                    it.modelVisible &&
                        operationIdentity(it.name) == "github_context" + name.removePrefix("github_ci") &&
                        it.githubSelectedRepository == target &&
                        it.githubSelectedRef == ref
                }
                if (!matchingContext) return@mapNotNull null
                BootstrapTarget(
                    name,
                    buildJsonObject {
                        put("owner", target.substringBefore('/'))
                        put("repo", target.substringAfter('/'))
                        put("ref", ref)
                    }
                )
            }.distinct()
        val target = candidates.singleOrNull() ?: return false
        bootstrapTarget = target
        val proposed = next(tools)
        if (proposed == null || !admit(proposed)) {
            bootstrapTarget = null
            return false
        }
        active = true
        return true
    }

    fun nextCall(tools: Collection<AgentToolDefinition>): ProviderEvent.ToolCall? = if (active) next(tools) else null

    private fun next(tools: Collection<AgentToolDefinition>): ProviderEvent.ToolCall? {
        if (!enabled || automaticCalls.size >= MAX_AUTOMATIC_READS) return null
        val seed = observations.values.firstOrNull { it.successful && it.call.name.substringBefore("__") == "github_ci" && it.call.arguments.text("action") == "workflows" }
            ?: observations.values.firstOrNull { observation ->
                observation.call.name.substringBefore("__") == "github_ci" &&
                    observation.call.arguments.text("action") in setOf("runs", "run", "jobs", "job", "logs", "status") &&
                    observation.requestedRepository?.let { requested ->
                        listOf("owner" to requested.first, "repo" to requested.second).all { (key, expected) ->
                            expected == null || observation.scope.text(key).equals(expected, ignoreCase = true)
                        }
                    } == true
            }
        val bootstrap = bootstrapTarget
        val ciName = bootstrap?.ciName ?: seed?.call?.name ?: return null
        val seedScope = bootstrap?.scope ?: seed?.scope ?: return null
        val contextName = "github_context" + ciName.removePrefix("github_ci")
        // A failed ID lookup is enough to start bounded discovery, but never supplies
        // a run/job identity. An explicitly requested commit remains the target.
        val selectedRef = if (bootstrap != null || seed == null || seed.call.arguments.text("action") == "workflows") {
            seedScope.reference()
        } else {
            listOf("commit_sha", "head_sha", "expected_head_sha").firstNotNullOfOrNull { key -> seed.call.arguments.text(key).takeIf(SHA::matches) }
                ?: seedScope.reference()
        }
        val scoped = observations.values.filter { observation ->
            observation.call.name in setOf(ciName, contextName, "github_read" + ciName.removePrefix("github_ci")) &&
                listOf("owner", "repo").all { key ->
                    val expected = seedScope.text(key)
                    val actual = observation.scope.text(key)
                    if (bootstrap != null) {
                        observation.boundResource && expected.equals(actual, ignoreCase = true)
                    } else {
                        expected.isBlank() || actual.isBlank() || expected.equals(actual, ignoreCase = true)
                    }
                } &&
                (
                    selectedRef.isBlank() ||
                        observation.scope.reference().let { it.isBlank() || it == selectedRef } ||
                        SHA.matches(selectedRef) &&
                        (
                            observation.data.text("commit_sha").equals(selectedRef, ignoreCase = true) ||
                                listOf("commit_sha", "head_sha", "expected_head_sha").any { observation.call.arguments.text(it).equals(selectedRef, ignoreCase = true) }
                            )
                    ) &&
                (observation.call.name != contextName || selectedRef.isBlank() || SHA.matches(selectedRef) || observation.data.text("branch").let { it.isBlank() || it == selectedRef })
        }
        fun call(name: String, values: JsonObject, reuseCompletedLog: Boolean = false): ProviderEvent.ToolCall? {
            val action = values.text("action")
            val selectedValues = if (bootstrap != null && !reuseCompletedLog && action in setOf("runs", "run", "jobs", "logs", "checks", "workflows")) {
                JsonObject(values + ("verify_live" to JsonPrimitive(true)))
            } else {
                values
            }
            val arguments = JsonObject(seedScope.filterKeys { it in setOf("owner", "repo") } + selectedValues)
            val selectedRepository = repository(arguments) ?: return null
            // A rejected, failed or previously completed read is not retried automatically.
            // Compare the request's target, not its response target: a mismatched
            // receipt must not reopen the same request or suppress another repository.
            if (observations.values.any { observation ->
                    observation.call.name == name &&
                        observation.requestedRepository?.let { requested ->
                            (requested.first ?: selectedRepository.first) == selectedRepository.first &&
                                (requested.second ?: selectedRepository.second) == selectedRepository.second
                        } == true &&
                        observation.call.arguments.text("action") == action &&
                        (
                            action != "runs" ||
                                listOf("status", "workflow_id", "event", "ref", "branch").all { key ->
                                    selectedValues[key] == observation.call.arguments[key]
                                }
                            ) &&
                        (selectedValues["page"] ?: JsonPrimitive(1)) == (observation.call.arguments["page"] ?: JsonPrimitive(1)) &&
                        (selectedValues["page"] == null || selectedValues["page"] == JsonPrimitive(1) || selectedValues["per_page"] == observation.call.arguments["per_page"]) &&
                        selectedValues.filterKeys { it !in setOf("per_page", "page") }.all { (key, value) ->
                            val actual = observation.call.arguments[key]
                            actual == value || key == "commit_sha" && observation.call.arguments["head_sha"] == value
                        }
                }
            ) {
                return null
            }
            val tool = tools.firstOrNull {
                it.modelVisible && operationIdentity(it.name) == name && ToolArgumentValidator.errors(arguments, it.inputSchema).isEmpty()
            } ?: return null
            return ProviderEvent.ToolCall(PREFIX + GitHubEvidenceBook.digest(name + arguments.toString()).take(24), tool.name, arguments)
        }
        // Workflow discovery ignores SHA filters; echoed request fields are not a
        // revision observation. Only a matching successful status supplies the head.
        val status = if (bootstrap == null) {
            scoped.lastOrNull {
                it.successful &&
                    it.call.name == contextName &&
                    it.call.arguments.text("action") == "status" &&
                    (!SHA.matches(selectedRef) || it.data.text("commit_sha").equals(selectedRef, ignoreCase = true))
            }
        } else {
            val target = repository(seedScope)
            // Select the latest matching request before checking its outcome.
            // A newer denial or mismatched resource must not expose the older
            // successful status as current, even if that older receipt is intact.
            observations.values.lastOrNull { observation ->
                val request = observation.call.arguments
                val requested = observation.requestedRepository
                val sameRepository = requested != null &&
                    target != null &&
                    (requested.first ?: target.first) == target.first &&
                    (requested.second ?: target.second) == target.second
                val requestRef = request.reference().ifBlank { request.text("commit_sha") }
                observation.call.name == contextName &&
                    request.text("action") == "status" &&
                    request["verify_live"] == JsonPrimitive(true) &&
                    sameRepository &&
                    (requestRef == selectedRef || requestRef.isBlank() && observation.scope.reference() == selectedRef)
            }?.takeIf {
                it in scoped &&
                    it.successful &&
                    it.boundResource &&
                    it.liveRead &&
                    (!SHA.matches(selectedRef) || it.data.text("commit_sha").equals(selectedRef, ignoreCase = true))
            }
        }
        val head = status?.data?.text("commit_sha")?.takeIf(SHA::matches)
        if (head == null) {
            return call(
                contextName,
                buildJsonObject {
                    put("action", "status")
                    selectedRef.takeIf(String::isNotBlank)?.let { put("ref", it) }
                    if (bootstrap != null) put("verify_live", true)
                }
            )
        }
        fun runInventory(failuresOnly: Boolean = false) = call(
            ciName,
            buildJsonObject {
                put("action", "runs")
                put("commit_sha", head)
                if (failuresOnly) put("status", "failure")
                put("per_page", 100)
                put("page", 1)
            }
        )
        fun checkInventory() = call(
            contextName,
            buildJsonObject {
                put("action", "checks")
                put("commit_sha", head)
            }
        )
        val preferFailures = bootstrap != null && diagnosisOnly && status.data["skipped_utility_at_head"] == JsonPrimitive(true)
        if (!preferFailures) runInventory()?.let { return it }
        // Only a positively observed page can authorize the next inventory page.
        fun nextRunPage(): ProviderEvent.ToolCall? {
            for (page in 1..3) {
                val receipt = scoped.lastOrNull {
                    val args = it.call.arguments
                    it.call.name == ciName &&
                        args.text("action") == "runs" &&
                        args.text("commit_sha").ifBlank { args.text("head_sha") }.equals(head, ignoreCase = true) &&
                        (args["page"] ?: JsonPrimitive(1)) == JsonPrimitive(page) &&
                        args["per_page"] == JsonPrimitive(100) &&
                        listOf("status", "workflow_id", "event", "ref", "branch").none { key -> key in args }
                } ?: break
                if (!receipt.successful ||
                    bootstrap != null &&
                    !receipt.liveRead ||
                    receipt.data["page"] != JsonPrimitive(page) ||
                    receipt.data["per_page"] != JsonPrimitive(100) ||
                    receipt.data["has_more"] != JsonPrimitive(true) ||
                    receipt.data["pagination_inconsistent"] == JsonPrimitive(true)
                ) {
                    break
                }
                call(
                    ciName,
                    buildJsonObject {
                        put("action", "runs")
                        put("commit_sha", head)
                        put("per_page", 100)
                        put("page", page + 1)
                    }
                )?.let { return it }
            }
            return null
        }
        // Check URLs are bounded locators, not run/attempt evidence.
        val targetRepository = repository(seedScope)
        val checkRunIds = if (bootstrap != null && diagnosisOnly && targetRepository != null) {
            val latest = observations.values.lastOrNull { observation ->
                val requested = observation.requestedRepository
                observation.call.name == contextName &&
                    observation.call.arguments.text("action") == "checks" &&
                    observation.call.arguments.text("commit_sha").equals(head, ignoreCase = true) &&
                    observation.call.arguments["verify_live"] == JsonPrimitive(true) &&
                    requested != null &&
                    (requested.first ?: targetRepository.first) == targetRepository.first &&
                    (requested.second ?: targetRepository.second) == targetRepository.second
            }?.takeIf { it in scoped && it.successful && it.liveRead && it.boundResource }
            (latest?.data?.get("failed_check_run_ids") as? JsonArray).orEmpty()
                .mapNotNull { (it as? JsonPrimitive)?.longOrNull?.takeIf { id -> id > 0 } }.distinct().take(2)
        } else {
            emptyList()
        }
        val observedRuns = scoped.filter { it.successful && it.call.name == ciName }
            .flatMap { observation ->
                val args = observation.call.arguments
                when (args.text("action")) {
                    "runs" -> {
                        if (bootstrap != null &&
                            (!observation.liveRead || !args.text("commit_sha").ifBlank { args.text("head_sha") }.equals(head, ignoreCase = true))
                        ) {
                            emptyList()
                        } else {
                            (observation.data["workflow_runs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        }
                    }
                    "run" -> {
                        val run = observation.data["direct_run"] as? JsonObject
                        if (run != null &&
                            observation.liveRead &&
                            observation.boundResource &&
                            args.text("expected_head_sha").equals(head, ignoreCase = true) &&
                            args.positiveLong("run_id") != null &&
                            args.positiveLong("run_id") == run.positiveLong("id") &&
                            (args["run_attempt"] == null || args.positiveInt("run_attempt") == run.positiveInt("run_attempt"))
                        ) {
                            listOf(run)
                        } else {
                            emptyList()
                        }
                    }
                    else -> emptyList()
                }
            }
            .filter { it.text("head_sha").equals(head, ignoreCase = true) && it.positiveLong("id") != null && it.positiveInt("run_attempt") != null }
            .groupBy { it.positiveLong("id") }
            .values.mapNotNull { attempts ->
                val latestAttempt = attempts.maxOf { requireNotNull(it.positiveInt("run_attempt")) }
                attempts.lastOrNull { it.positiveInt("run_attempt") == latestAttempt }
            }
        fun nextCheckRun(): ProviderEvent.ToolCall? {
            for (runId in checkRunIds) {
                if (observedRuns.any { it.positiveLong("id") == runId }) continue
                call(
                    ciName,
                    buildJsonObject {
                        put("action", "run")
                        put("run_id", runId)
                        put("expected_head_sha", head)
                    }
                )?.let { return it }
            }
            return null
        }
        val runs = observedRuns.filter {
            !GitHubCiReadProgress.utility(it) &&
                (
                    it.text("status") == "completed" &&
                        (!diagnosisOnly || it.text("conclusion") in FAILED_CONCLUSIONS) ||
                        diagnosisOnly &&
                        it.text("status") == "in_progress" &&
                        it.positiveLong("id") in checkRunIds
                    )
        }.sortedBy { it.text("conclusion") !in FAILED_CONCLUSIONS }
        // Diagnosis and inventory are distinct. Use a known failing attempt first,
        // or probe exact-head failures when utility runs obscure useful evidence.
        // Continue the unfiltered inventory once targeted work has drained.
        if (runs.isEmpty()) {
            nextCheckRun()?.let { return it }
            if (preferFailures) {
                // A skipped notification is a routing hint. A separately observed
                // failed run and attempt are still required before selecting jobs.
                runInventory(failuresOnly = true)?.let { return it }
                checkInventory()?.let { return it }
                runInventory()?.let { return it }
            }
        }
        if (!diagnosisOnly || runs.isEmpty() && observedRuns.none(GitHubCiReadProgress::utility)) {
            nextRunPage()?.let { return it }
        }
        if (runs.isEmpty() && observedRuns.any(GitHubCiReadProgress::utility)) {
            // High-volume notification history can hide the relevant validation.
            // Use exact-head filters and observed workflow IDs before traversing
            // further history. These probes never establish complete inventory.
            runInventory(failuresOnly = true)?.let { return it }
            if (bootstrap != null) checkInventory()?.let { return it }
            val workflows = scoped.filter { it.successful && it.call.name == ciName && it.call.arguments.text("action") == "workflows" }
                .flatMap { (it.data["workflows"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                .filter { it.positiveLong("id") != null && !GitHubCiReadProgress.utility(it) }
                .distinctBy { it["id"] }
                .sortedBy { !Regex("(?i)verification|validation|test|build|\\bci\\b").containsMatchIn(it.text("name") + " " + it.text("path")) }
            for (workflow in workflows.take(2)) {
                call(
                    ciName,
                    buildJsonObject {
                        put("action", "runs")
                        put("commit_sha", head)
                        put("workflow_id", requireNotNull(workflow.positiveLong("id")))
                        put("per_page", 100)
                        put("page", 1)
                    }
                )?.let { return it }
            }
            if (workflows.isEmpty()) {
                call(ciName, buildJsonObject { put("action", "workflows") })?.let { return it }
            }
            return checkInventory() ?: nextRunPage()
        }
        // An empty or unsuccessful run inventory does not establish green CI.
        // Bootstrap can still read the independent exact-head check endpoint.
        if (bootstrap != null && runs.isEmpty()) {
            checkInventory()?.let { return it }
            // A repository-wide run listing and the independent check endpoint can
            // disagree. An explicitly empty live first page permits one targeted
            // failure probe, not a green verdict or speculative run/job IDs.
            val initialInventory = scoped.lastOrNull {
                val args = it.call.arguments
                it.call.name == ciName &&
                    args.text("action") == "runs" &&
                    args.text("commit_sha").ifBlank { args.text("head_sha") }.equals(head, ignoreCase = true) &&
                    args["verify_live"] == JsonPrimitive(true) &&
                    (args["page"] ?: JsonPrimitive(1)) == JsonPrimitive(1) &&
                    args["per_page"] == JsonPrimitive(100) &&
                    listOf("status", "workflow_id", "event", "ref", "branch").none { key -> key in args }
            }
            if (observedRuns.isEmpty() &&
                initialInventory?.successful == true &&
                initialInventory.liveRead &&
                initialInventory.data["workflow_runs"] == JsonArray(emptyList()) &&
                initialInventory.data["has_more"] != JsonPrimitive(true) &&
                initialInventory.data["pagination_inconsistent"] != JsonPrimitive(true)
            ) {
                return runInventory(failuresOnly = true)
            }
            return null
        }
        // Only after a current live status and a current exact-attempt run
        // observation can earlier-turn immutable job/log results guide reads.
        val historical = if (bootstrap == null) {
            emptyList()
        } else {
            historicalObservations.values.filter { observation ->
                observation.successful &&
                    observation.boundResource &&
                    observation.liveRead &&
                    observation.call.name == ciName &&
                    repository(observation.scope) == repository(seedScope) &&
                    observation.scope.reference() == selectedRef &&
                    observation.call.arguments.text("expected_head_sha").equals(head, ignoreCase = true) &&
                    observation.data.text("head_sha").equals(head, ignoreCase = true)
            }
        }
        for (run in runs.take(2)) {
            val runId = requireNotNull(run.positiveLong("id"))
            val attempt = requireNotNull(run.positiveInt("run_attempt"))
            val identity = buildJsonObject {
                put("run_id", runId)
                put("run_attempt", attempt)
                put("expected_head_sha", head)
            }
            fun matchesAttempt(observation: Observation, action: String): Boolean =
                observation.call.name == ciName &&
                    observation.call.arguments.text("action") == action &&
                    identity.all { (key, value) -> observation.call.arguments[key] == value } &&
                    observation.data.positiveLong("run_id") == runId &&
                    observation.data.positiveInt("run_attempt") == attempt

            // GitHub logs name a workflow as owner/repository/.github/workflows/file.yml. That is the same file.
            fun withoutRepositoryPrefix(location: JsonObject): JsonObject {
                val owner = targetRepository?.first ?: return location
                val repo = targetRepository.second ?: return location
                val prefix = "$owner/$repo/"
                val path = location.text("path")
                return if (path.startsWith(prefix, ignoreCase = true)) JsonObject(location + ("path" to JsonPrimitive(path.drop(prefix.length)))) else location
            }
            fun readKnownSource(): ProviderEvent.ToolCall? {
                val locations = scoped.filter { observation ->
                    observation.successful &&
                        observation.call.name == ciName &&
                        observation.data.text("head_sha").equals(head, true) &&
                        observation.data.positiveLong("run_id") == runId &&
                        observation.data.positiveInt("run_attempt") == attempt &&
                        observation.call.arguments.text("action") in setOf("jobs", "job", "logs", "failure")
                }.flatMap { (it.data["exact_source_locations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                    .map(::withoutRepositoryPrefix).distinctBy { it["path"] to it["start_line"] }.take(4)
                for (location in locations) {
                    call(
                        "github_read" + ciName.removePrefix("github_ci"),
                        buildJsonObject {
                            put("commit_sha", head)
                            put("ranges", JsonArray(listOf(location)))
                        }
                    )?.let { return it }
                }
                return null
            }
            val retainedJobPages = historical.filter {
                matchesAttempt(it, "jobs") && it.data["retained_jobs_page_complete"] == JsonPrimitive(true)
            }
            val currentJobAttempt = scoped.any { observation ->
                observation.call.name == ciName &&
                    observation.call.arguments.text("action") == "jobs" &&
                    identity.all { (key, value) -> observation.call.arguments[key] == value }
            }
            if (retainedJobPages.isEmpty() || currentJobAttempt) {
                call(
                    ciName,
                    JsonObject(
                        identity + buildJsonObject {
                            put("action", "jobs")
                            put("per_page", 100)
                            put("page", 1)
                        }
                    )
                )?.let { return it }
            }
            // The first jobs page may omit a failed matrix shard. Only an
            // exact current-attempt page can establish a next-page obligation.
            // A denied or inconsistent page does not authorize a further read.
            fun nextJobPage(): ProviderEvent.ToolCall? {
                for (page in 1..2) {
                    val receipt = scoped.lastOrNull {
                        it.call.name == ciName &&
                            it.call.arguments.text("action") == "jobs" &&
                            identity.all { (key, value) -> it.call.arguments[key] == value } &&
                            (it.call.arguments["page"] ?: JsonPrimitive(1)) == JsonPrimitive(page) &&
                            it.call.arguments["per_page"] == JsonPrimitive(100)
                    } ?: break
                    if (!receipt.successful ||
                        bootstrap != null &&
                        !receipt.liveRead ||
                        !matchesAttempt(receipt, "jobs") ||
                        !receipt.data.text("head_sha").equals(head, ignoreCase = true) ||
                        receipt.data["page"] != JsonPrimitive(page) ||
                        receipt.data["per_page"] != JsonPrimitive(100) ||
                        receipt.data["has_more"] != JsonPrimitive(true) ||
                        receipt.data["pagination_inconsistent"] == JsonPrimitive(true)
                    ) {
                        break
                    }
                    call(
                        ciName,
                        JsonObject(
                            identity + buildJsonObject {
                                put("action", "jobs")
                                put("per_page", 100)
                                put("page", page + 1)
                            }
                        )
                    )?.let { return it }
                }
                return null
            }
            val jobObservations = if (currentJobAttempt) scoped else scoped + retainedJobPages.takeLast(1)
            val jobs = jobObservations.filter {
                it.successful &&
                    (bootstrap == null || it.liveRead && matchesAttempt(it, "jobs")) &&
                    it.call.name == ciName &&
                    it.call.arguments.text("action") == "jobs" &&
                    it.data.positiveLong("run_id") == runId &&
                    it.data.positiveInt("run_attempt") == attempt &&
                    it.data.text("head_sha").equals(head, ignoreCase = true)
            }.flatMap { (it.data["jobs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                .filter {
                    it.positiveLong("id") != null &&
                        it.text("status") == "completed" &&
                        it.text("conclusion") in FAILED_CONCLUSIONS &&
                        (it["run_id"] == null || it.positiveLong("run_id") == runId) &&
                        (it["run_attempt"] == null || it.positiveInt("run_attempt") == attempt) &&
                        (it["head_sha"] == null || it.text("head_sha").equals(head, ignoreCase = true))
                }.distinctBy { it.positiveLong("id") }
            // A diagnosis should use an already observed failed job before spending
            // its bounded read allowance on more inventory. Full validation keeps
            // the existing inventory-first ordering.
            if (!diagnosisOnly || jobs.isEmpty()) nextJobPage()?.let { return it }
            for (job in jobs.take(2)) {
                val jobId = requireNotNull(job.positiveLong("id"))
                val retainedLogs = historical.filter {
                    matchesAttempt(it, "logs") &&
                        it.data.positiveLong("job_id") == jobId &&
                        it.call.arguments.positiveLong("job_id") == jobId &&
                        it.data["retained_log_window_complete"] == JsonPrimitive(true)
                }
                val logObservations = scoped + retainedLogs
                if (logObservations.any { observation ->
                        val gate = observation.data["apk_size_failure"] as? JsonObject
                        observation.successful &&
                            observation.call.name == ciName &&
                            (
                                bootstrap == null ||
                                    observation.liveRead &&
                                    matchesAttempt(observation, "logs") &&
                                    observation.call.arguments.positiveLong("job_id") == jobId &&
                                    observation.data.positiveLong("job_id") == jobId &&
                                    observation.data.text("head_sha").equals(head, ignoreCase = true)
                                ) &&
                            gate?.get("run_id") == JsonPrimitive(runId) &&
                            gate["run_attempt"] == JsonPrimitive(attempt) &&
                            gate["job_id"] == JsonPrimitive(jobId) &&
                            gate.text("head_sha") == head
                    }
                ) {
                    continue
                }
                val logIdentity = JsonObject(
                    identity + buildJsonObject {
                        put("action", "logs")
                        put("job_id", jobId)
                    }
                )
                fun readWindow(first: Int, end: Int): ProviderEvent.ToolCall? {
                    val currentAttempt = scoped.any {
                        it.call.name == ciName &&
                            logIdentity.all { (key, value) -> it.call.arguments[key] == value } &&
                            it.call.arguments["start_line"] == JsonPrimitive(first) &&
                            it.call.arguments["end_line"] == JsonPrimitive(end)
                    }
                    val saved = retainedLogs.any {
                        it.call.arguments["start_line"] == JsonPrimitive(first) &&
                            it.call.arguments["end_line"] == JsonPrimitive(end)
                    }
                    if (saved || currentAttempt) return null
                    val captured = scoped.lastOrNull {
                        it.successful &&
                            it.liveRead &&
                            it.boundResource &&
                            it.completedLogSource &&
                            matchesAttempt(it, "logs") &&
                            it.data.positiveLong("job_id") == jobId &&
                            logIdentity.all { (key, value) -> it.call.arguments[key] == value }
                    }
                    return call(
                        ciName,
                        JsonObject(
                            logIdentity + buildJsonObject {
                                put("start_line", first)
                                put("end_line", end)
                                captured?.data?.get("source_sha256")?.let { put("expected_source_sha256", it) }
                            }
                        ),
                        // Only this execution's live, complete source may supply
                        // additional windows. The backend still checks current
                        // authority and expires its bounded metadata observation.
                        reuseCompletedLog = captured != null
                    )
                }
                readWindow(1, 200)?.let { return it }
                val log = logObservations.lastOrNull {
                    it.successful &&
                        it.call.name == ciName &&
                        logIdentity.all { (key, value) -> it.call.arguments[key] == value } &&
                        (
                            bootstrap == null ||
                                it.liveRead &&
                                matchesAttempt(it, "logs") &&
                                it.data.positiveLong("job_id") == jobId &&
                                it.data.text("head_sha").equals(head, ignoreCase = true)
                            )
                }
                val lines = log?.data?.positiveInt("total_lines")
                if (lines == null) {
                    readKnownSource()?.let { return it }
                    continue
                }
                // Follow only locators attached to a successful exact-job observation.
                // Do not treat a marker as a diagnosis or expose unrequested log text.
                val signals = logObservations.filter {
                    it.successful &&
                        (bootstrap == null || it.liveRead) &&
                        matchesAttempt(it, "logs") &&
                        it.data.positiveLong("job_id") == jobId &&
                        it.data.text("head_sha").equals(head, ignoreCase = true) &&
                        logIdentity.all { (key, value) -> it.call.arguments[key] == value }
                }.flatMap { (it.data["failure_signal_locations"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                    .filter { it.text("category") in GitHubCiLogPage.signalCategories }
                    .mapNotNull { it.positiveInt("line")?.takeIf { line -> line in 201..lines } }
                    .distinct()
                for (line in signals.take(2)) {
                    readWindow(maxOf(201, line - 15), minOf(lines.toLong(), line.toLong() + 15).toInt())?.let { return it }
                }
                if (lines > 200) {
                    readWindow(maxOf(201, lines - 199), lines)?.let { return it }
                }
                readKnownSource()?.let { return it }
            }
            if (diagnosisOnly && jobs.isNotEmpty()) nextJobPage()?.let { return it }
        }
        if (diagnosisOnly) nextCheckRun()?.let { return it }
        return if (diagnosisOnly && runs.isNotEmpty()) nextRunPage() else null
    }

    private fun failedCheckRunIds(arguments: JsonObject, data: JsonObject, scope: JsonObject?): List<Long> {
        val head = arguments.text("commit_sha").takeIf(SHA::matches) ?: return emptyList()
        if (!data.text("commit_sha").equals(head, ignoreCase = true)) return emptyList()
        val observedRepository = scope?.let(::repository) ?: return emptyList()
        val owner = observedRepository.first ?: return emptyList()
        val repo = observedRepository.second ?: return emptyList()
        val checks = data["check_details"] as? JsonObject ?: data
        val rows = checks["check_runs"] as? JsonArray ?: return emptyList()
        return rows.take(100).filterIsInstance<JsonObject>().mapNotNull { row ->
            if (row.text("status") != "completed" ||
                row.text("conclusion") !in FAILED_CONCLUSIONS ||
                !row.text("head_sha").equals(head, ignoreCase = true) ||
                (row["app"] as? JsonObject)?.text("slug") != "github-actions"
            ) {
                return@mapNotNull null
            }
            val match = CHECK_JOB_URL.matchEntire(row.text("details_url")) ?: return@mapNotNull null
            val jobId = row.positiveLong("id") ?: return@mapNotNull null
            if (!match.groupValues[1].equals(owner, ignoreCase = true) ||
                !match.groupValues[2].equals(repo, ignoreCase = true) ||
                jobId != match.groupValues[4].toLongOrNull()
            ) {
                return@mapNotNull null
            }
            match.groupValues[3].toLongOrNull()?.takeIf { it > 0 }
        }.distinct().take(2)
    }

    private fun operationIdentity(name: String): String? {
        val facade = name.substringBefore("__")
        val operation = when (facade) {
            "github_context", "github_context_inspect" -> "github_context"
            "github_ci" -> "github_ci"
            "github_read" -> "github_read"
            else -> return null
        }
        // The facade can change, but the complete connection suffix remains part
        // of read identity so aliases cannot reopen a consumed request.
        return operation + name.removePrefix(facade)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun repository(arguments: JsonObject): Pair<String?, String?>? = runCatching {
        val (owner, repo) = normalizeGitHubRepository(arguments.text("owner").takeIf(String::isNotBlank), arguments.text("repo").takeIf(String::isNotBlank))
        owner?.lowercase(Locale.ROOT) to repo?.lowercase(Locale.ROOT)
    }.getOrNull()
    private fun JsonObject.reference() = text("ref").ifBlank { text("branch") }.ifBlank { text("selected_ref") }
    private fun JsonObject.positiveLong(key: String) = (get(key) as? JsonPrimitive)?.longOrNull?.takeIf { it > 0 }
    private fun JsonObject.positiveInt(key: String) = (get(key) as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }

    companion object {
        private const val PREFIX = "ci-investigation-read-"
        fun isAutomaticRead(call: ProviderEvent.ToolCall): Boolean = call.callId.startsWith(PREFIX)

        private const val MAX_AUTOMATIC_READS = 12
        private val SHA = Regex("[a-fA-F0-9]{40}")
        private val CHECK_JOB_URL = Regex("""https://github\.com/([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)/actions/runs/([1-9][0-9]{0,18})/job/([1-9][0-9]{0,18})""")
        private val FAILED_CONCLUSIONS = setOf("failure", "timed_out", "action_required", "startup_failure")
    }
}
