package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.GitHubActionSchema
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Authorized candidates and currently executable schemas are different inventories. */
internal object GitHubChecklistSchedule {
    /** [read] is the best ready observation, also when [next] is a lookup, a preparation step or a wait. */
    data class Plan(val next: ProviderEvent.ToolCall?, val snapshot: JsonObject, val read: ProviderEvent.ToolCall? = null)

    /** A schema lookup that did not lead to its operation is worth one more try, not one before every read. */
    private const val MAX_FRUITLESS_LOOKUPS = 2

    /** The bounded source sample that every other map check of a test depends on. */
    fun mapSample(call: ProviderEvent.ToolCall): Boolean = call.name.githubOperationFamily() == "repository_graph" &&
        GitHubAuthorizationBoundary.isLocalGraphIndexing(call.name, call.arguments) &&
        (call.arguments["options"] as? JsonObject)?.get("qualification_scope") == JsonPrimitive(RepositorySourcePriority.BOUNDED_SAMPLE)

    private val phases = GitHubEvidencePhase(observe = { dev.chungjungsoo.gptmobile.data.diagnostics.AppLogRecorder.record("GitHubEvidencePhase", it.toString()) })

    /** A first-page observation covers only the same tool connection and query. */
    internal fun sameInitialRead(receipt: JsonObject, tool: String, arguments: JsonObject, repository: String? = null): Boolean {
        val observed = receipt["arguments"] as? JsonObject ?: return false
        fun subject(args: JsonObject) = JsonObject(args.filterKeys { it !in setOf("page", "per_page") })
        return receipt["success"] == JsonPrimitive(true) &&
            (repository == null || receipt.text("repository").equals(repository, ignoreCase = true)) &&
            receipt.text("tool") == tool &&
            ((observed["page"] as? JsonPrimitive)?.longOrNull ?: 1L) == 1L &&
            subject(observed) == subject(arguments)
    }

    // Scheduling hints only. The receipt verifier still evaluates every downstream selector.
    private val dependencies = mapOf(
        ("github_pr" to "list") to setOf("headers", "context", "comments", "reviews", "threads", "agent_merge_status"),
        ("github_issue" to "list") to setOf("headers", "context", "comments", "history", "dependencies", "dependents"),
        ("github_issue" to "milestones") to setOf("milestone"),
        ("github_ci" to "runs") to setOf("run", "status", "artifacts", "jobs", "failure"),
        ("github_ci" to "jobs") to setOf("job", "logs"),
        ("github_context" to "branches") to setOf("branch", "branch_dependencies"),
        ("github_release" to "list") to setOf("detail", "status"),
        ("github_release" to "tags") to setOf("tag", "status")
    )

    fun select(
        authorized: List<AgentToolDefinition>,
        advertised: List<AgentToolDefinition>,
        receipts: Map<String, JsonObject>,
        candidates: List<ProviderEvent.ToolCall>,
        planned: ProviderEvent.ToolCall?,
        catalog: ProviderEvent.ToolCall?,
        acquisitionAllowed: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        acquisitionCalls: Int? = null,
        preferBreadth: Boolean = false,
        locallyBound: Boolean = false
    ): Plan = phases.measureBlocking(GitHubEvidencePhase.Kind.SCHEDULER_PLANNING) {
        fun authorizedCall(call: ProviderEvent.ToolCall) = authorized.any { tool ->
            tool.modelVisible &&
                tool.name == call.name &&
                (
                    GitHubSelfTestReads.valid(tool, call.arguments) ||
                        (
                            // An authorized read action can be schema-discovered before its
                            // required selectors are known. Discovery is read-only and does not
                            // dispatch the incomplete candidate.
                            GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments) &&
                                call.arguments.text("action").isNotBlank() &&
                                GitHubActionSchema.project(tool, call.arguments.text("action"))?.let { projected ->
                                    // Schema acquisition precedes selector completion. Validate every
                                    // supplied field and the action enum, but defer selector requirements
                                    // until the discovered action schema is used for execution.
                                    val partialSchema = JsonObject(projected.inputSchema.filterKeys { it !in setOf("required", "anyOf", "oneOf", "allOf") })
                                    ToolArgumentValidator.errors(call.arguments, partialSchema).isEmpty()
                                } == true
                            )
                    )
        }
        fun executable(call: ProviderEvent.ToolCall) = advertised.any { it.modelVisible && it.name == call.name && GitHubSelfTestReads.valid(it, call.arguments) }

        // The graph planner supplies preparation only after its revision/checkpoint
        // gates. Giving an already admitted candidate a turn does not make indexing
        // replayable or authorize another write or an uncertain prior attempt.
        fun graphPreparation(call: ProviderEvent.ToolCall) = call.name.githubOperationFamily() == "repository_graph" &&
            GitHubAuthorizationBoundary.isLocalGraphIndexing(call.name, call.arguments)
        fun samePreparationScope(first: JsonObject, second: JsonObject) =
            first["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                second["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                listOf("binding", "repository", "branch").all { first.text(it).isNotBlank() && first[it] == second[it] }
        fun sameConnection(first: String, second: String) = first.substringAfter("__", "") == second.substringAfter("__", "")
        fun advertisedRead(call: ProviderEvent.ToolCall): ProviderEvent.ToolCall {
            if (executable(call) || !authorizedCall(call) || !GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)) return call
            val facade = advertised.firstOrNull { tool ->
                tool.modelVisible &&
                    call.name.githubReadFacadeMatches(tool.name) &&
                    GitHubSelfTestReads.valid(tool, call.arguments) &&
                    authorizedCall(call.copy(name = tool.name))
            } ?: return call
            return call.copy(name = facade.name)
        }
        val admittedPlanned = planned?.let(::advertisedRead)
        val needsJob = GitHubSelfTestWorkflowJobs.needsJobDependency(authorized, receipts.values.toList())
        fun jobPrerequisite(call: ProviderEvent.ToolCall): Boolean {
            if (!needsJob || call.name.githubOperationFamily() != "github_ci" || !call.arguments.text("expected_head_sha").matches(Regex("[a-fA-F0-9]{40}"))) return false
            val selector = when (call.arguments.text("action")) {
                "jobs" -> "run_id"
                "job", "logs" -> "job_id"
                else -> return false
            }
            return (call.arguments[selector] as? JsonPrimitive)?.longOrNull?.let { it > 0 } == true
        }
        val observedRows = (GitHubSelfTestPrerequisites.selected(receipts.values.toList())?.receipts ?: receipts.values)
            .filter { it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) && it["repository_role"] != JsonPrimitive("READ_SOURCE") && it["success"] == JsonPrimitive(true) }
        val observed = observedRows.mapNotNull { row -> (row["arguments"] as? JsonObject)?.let { row.text("tool") to it.text("action") } }.toSet()

        // Rank and select against the same repository and query. A completed
        // open-issue inventory must not demote a pending closed-issue read.
        fun observedInitial(candidate: ProviderEvent.ToolCall): Boolean {
            val owner = candidate.arguments.text("owner")
            val repo = candidate.arguments.text("repo")
            val repository = if (owner.isNotBlank() && repo.isNotBlank()) {
                "$owner/$repo"
            } else {
                authorized.firstOrNull { it.name == candidate.name }?.githubSelectedRepository
            }
            return observedRows.any { receipt -> sameInitialRead(receipt, candidate.name, candidate.arguments, repository) }
        }
        val actions = authorized.filter { it.modelVisible }.associate { tool ->
            val action = (tool.inputSchema["properties"] as? JsonObject)?.get("action") as? JsonObject
            tool.name to (action?.get("enum") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.toSet()
        }
        val queue = (listOfNotNull(planned) + candidates).map(::advertisedRead).distinctBy { it.name to it.arguments }
        val potential = queue.associateWith { call ->
            val action = call.arguments.text("action")
            val downstream = dependencies[call.name.githubOperationFamily() to action] ?: return@associateWith 0
            if (observedInitial(call) ||
                "view_cursor" in call.arguments ||
                "cursor" in call.arguments ||
                (call.arguments["page"] as? JsonPrimitive)?.longOrNull?.let { it != 1L } == true ||
                !GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)
            ) {
                return@associateWith 0
            }
            downstream.count { it in actions[call.name].orEmpty() && (call.name to it) !in observed }
        }
        val unique = queue.sortedWith(
            compareByDescending<ProviderEvent.ToolCall> { jobPrerequisite(it) }
                .thenByDescending { it == admittedPlanned && (it.name.githubOperationFamily() to it.arguments.text("action")) !in dependencies }
                .thenByDescending { potential.getValue(it) }
        )
        val discovery = advertised.firstOrNull { it.name == GitHubAuthorizedCatalog.TOOL && it.modelVisible }
        val attempts = receipts.filterValues {
            it.text("tool") == GitHubAuthorizedCatalog.TOOL &&
                it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false)
        }
        val attemptsByName = attempts.entries.flatMap { entry ->
            val names = (entry.value["arguments"] as? JsonObject)?.get("names") as? JsonArray
            names.orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.distinct().map { it to entry }
        }.groupBy({ it.first }, { it.second })
        fun attemptsFor(name: String) = attemptsByName[name].orEmpty()
        fun attempted(call: ProviderEvent.ToolCall) = attemptsFor(call.name).lastOrNull { (_, receipt) ->
            val action = (receipt["arguments"] as? JsonObject)?.text("action").orEmpty()
            action.isBlank() || action == call.arguments.text("action")
        }?.value
        val supportsAction = (discovery?.inputSchema?.get("properties") as? JsonObject)?.containsKey("action") == true
        val scopedArguments = unique.associateWith { call ->
            val action = call.arguments.text("action")
            val source = authorized.firstOrNull { it.name == call.name && it.modelVisible }
            buildJsonObject {
                put("names", JsonArray(listOf(JsonPrimitive(call.name))))
                if (supportsAction && action.isNotBlank() && source != null && GitHubActionSchema.project(source, action) != null) put("action", action)
            }
        }
        val lastScoped = unique.associateWith { call -> attemptsFor(call.name).lastOrNull { it.value["arguments"] == scopedArguments.getValue(call) } }
        // A different completed read can displace the schema before another action, page or PR needs it.
        // Bind that reacquisition to the observed progress so the evidence store records a new call exactly once.
        val consumedAt = unique.associateWith { call ->
            val previous = lastScoped[call] ?: return@associateWith null
            if (previous.value["success"] != JsonPrimitive(true) || !GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments) && !graphPreparation(call)) return@associateWith null
            receipts.entries.asSequence().dropWhile { it.key != previous.key }.drop(1).lastOrNull { (_, receipt) ->
                val args = receipt["arguments"] as? JsonObject
                receipt["trusted"] == JsonPrimitive(true) &&
                    receipt["success"] == JsonPrimitive(true) &&
                    receipt["verification_eligible"] != JsonPrimitive(false) &&
                    args != null &&
                    GitHubAuthorizationBoundary.isReplayableRead(receipt.text("tool"), args) &&
                    if (graphPreparation(call)) {
                        samePreparationScope(previous.value, receipt) &&
                            sameConnection(call.name, receipt.text("tool")) &&
                            authorized.any { it.modelVisible && it.name == receipt.text("tool") }
                    } else {
                        (receipt.text("tool") == call.name || call.name.githubReadFacadeMatches(receipt.text("tool"))) &&
                            args != call.arguments &&
                            !GitHubActionIdentity.matches(receipt.text("tool"), call.arguments, receipt)
                    }
            }?.key
        }
        // Other reads may displace a schema that was looked up. Asking again before each of them is a
        // loop, however much those reads progress. Count the lookups since the operation itself last ran.
        val newestFirst = receipts.values.reversed()
        val fruitless = unique.associateWith { call ->
            val scoped = scopedArguments.getValue(call)
            var lookups = 0
            for (receipt in newestFirst) {
                val args = receipt["arguments"] as? JsonObject ?: continue
                if (receipt.text("tool") == call.name && args.text("action") == call.arguments.text("action")) break
                if (receipt.text("tool") == GitHubAuthorizedCatalog.TOOL && args == scoped && receipt["success"] == JsonPrimitive(true)) lookups++
            }
            lookups >= MAX_FRUITLESS_LOOKUPS
        }
        fun scopedAttempted(call: ProviderEvent.ToolCall) = lastScoped[call] != null && (consumedAt[call] == null || fruitless.getValue(call))
        fun budgetExcluded(receipt: JsonObject?, name: String): Boolean {
            if (receipt == null || receipt["success"] != JsonPrimitive(true)) return false
            val result = GitHubInventoryObservation.planningRoot(receipt) ?: return false
            return listOf("schema_budget_excluded", "context_budget_excluded").any { key ->
                (result[key] as? JsonArray)?.contains(JsonPrimitive(name)) == true
            }
        }
        fun allowed(call: ProviderEvent.ToolCall) = acquisitionAllowed || admittedPlanned?.let { it.name == call.name && it.arguments == call.arguments } == true
        val cooldowns = unique.mapNotNull { call ->
            GitHubTransportRecovery.retryNotBefore(receipts.values, call)?.takeIf { it > nowMillis }?.let { call to it }
        }.toMap()
        val reasons = unique.associateWith { call ->
            val prior = attempted(call)
            val priorNames = (prior?.get("arguments") as? JsonObject)?.get("names") as? JsonArray
            val displacedPreparation = graphPreparation(call) &&
                supportsAction &&
                scopedArguments.getValue(call).containsKey("action") &&
                prior?.get("success") == JsonPrimitive(true) &&
                (prior["arguments"] as? JsonObject)?.text("action").orEmpty().isBlank() &&
                attempts.entries.asSequence().dropWhile { it.value !== prior }.drop(1).any { (_, later) ->
                    later["success"] == JsonPrimitive(true) &&
                        samePreparationScope(prior, later) &&
                        ((later["arguments"] as? JsonObject)?.get("names") as? JsonArray).orEmpty().any { name ->
                            val value = (name as? JsonPrimitive)?.contentOrNull.orEmpty()
                            value != call.name && sameConnection(call.name, value) && authorized.any { it.modelVisible && it.name == value }
                        }
                }
            // A successful name-only lookup can still leave the selected action
            // schema off the next request's wire (for example, the schema window
            // changed between discovery and execution). Give that exact action
            // one targeted acquisition before treating the catalog as stale.
            // `scopedAttempted` below makes this a single recovery, not a loop.
            val needsActionScope = !graphPreparation(call) &&
                supportsAction &&
                scopedArguments.getValue(call) != (prior?.get("arguments") as? JsonObject)
            val targetedRecovery = (priorNames?.size ?: 0) > 1 || consumedAt[call] != null || displacedPreparation || needsActionScope
            val projectedElsewhere = attemptsFor(call.name).lastOrNull()?.value?.let { receipt ->
                val action = (receipt["arguments"] as? JsonObject)?.text("action").orEmpty()
                receipt["success"] == JsonPrimitive(true) && action.isNotBlank() && action != call.arguments.text("action")
            } == true
            when {
                authorized.none { it.modelVisible && it.name == call.name } -> "CURRENT_AUTHORIZATION_REQUIRED"
                !authorizedCall(call) -> "ACTION_ARGUMENTS_REJECTED"
                !allowed(call) -> "ACQUISITION_RESERVE_ACTIVE"
                GitHubTransportRecovery.exhaustedRead(receipts.values, call.name, call.arguments) -> "RETRY_ALLOWANCE_EXHAUSTED"
                executable(call) && call in cooldowns -> "TRANSPORT_COOLDOWN"
                executable(call) -> "READY"
                !acquisitionAllowed -> "SCHEMA_ACQUISITION_RESERVE_ACTIVE"
                acquisitionCalls != null && acquisitionCalls < 2 -> "SCHEMA_AND_OPERATION_BUDGET_REQUIRED"
                discovery == null -> "DISCOVERY_TOOL_NOT_ADVERTISED"
                budgetExcluded(prior, call.name) && !scopedAttempted(call) -> "SCHEMA_BUDGET_RECOVERY_REQUIRED"
                prior?.get("success") == JsonPrimitive(true) && targetedRecovery && !scopedAttempted(call) -> "ACTION_SCHEMA_DISCOVERY_REQUIRED"
                projectedElsewhere && supportsAction && !scopedAttempted(call) -> "ACTION_SCHEMA_DISCOVERY_REQUIRED"
                budgetExcluded(prior, call.name) -> "SCHEMA_BUDGET_RECOVERY_EXHAUSTED"
                prior?.get("success") == JsonPrimitive(true) -> "TOOL_NOT_ADVERTISED_AFTER_DISCOVERY"
                prior != null -> "SCHEMA_DISCOVERY_FAILED"
                else -> "EXACT_SCHEMA_DISCOVERY_REQUIRED"
            }
        }
        val ready = unique.filter { reasons[it] == "READY" }
        // The runner can bind any verified read contract before a round without a tool
        // call. While a read is ready, a schema lookup would only spend the allowance.
        // With nothing ready, binding did not fit and ordinary discovery remains.
        val lookupUnneeded = locallyBound && ready.any { GitHubAuthorizationBoundary.isReplayableRead(it.name, it.arguments) }
        // A soft-window exclusion is not a permission denial. Retry only this
        // exact action once, so a large family cannot starve every ready read.
        val scoped = unique.takeUnless { lookupUnneeded }?.firstOrNull {
            reasons[it] in setOf("SCHEMA_BUDGET_RECOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED") ||
                (jobPrerequisite(it) || potential.getValue(it) > 0) &&
                reasons[it] == "EXACT_SCHEMA_DISCOVERY_REQUIRED" &&
                supportsAction &&
                "action" in scopedArguments.getValue(it)
        }
        val names = scoped?.let { listOf(it.name) } ?: unique.filter { reasons[it] == "EXACT_SCHEMA_DISCOVERY_REQUIRED" }.map { it.name }.distinct().take(12)
        val arguments = scoped?.let(scopedArguments::getValue) ?: buildJsonObject { put("names", JsonArray(names.map(::JsonPrimitive))) }
        val discoveryAllowed = !lookupUnneeded && discovery != null && names.isNotEmpty() && ToolArgumentValidator.errors(arguments, discovery.inputSchema).isEmpty()
        val discover = if (discoveryAllowed) {
            val checkpoint = scoped?.let { consumedAt[it] }
            val identity = arguments.toString() + checkpoint?.let { "|after:$it" }.orEmpty()
            ProviderEvent.ToolCall("checklist-discovery-" + GitHubEvidenceBook.digest(identity).take(20), requireNotNull(discovery).name, arguments)
        } else {
            null
        }
        // Waiting is a last resort, not a way to block a different endpoint.
        val cooling = unique.filter { reasons[it] == "TRANSPORT_COOLDOWN" }.sortedBy { cooldowns.getValue(it) }
        val cleanup = ready.firstOrNull {
            it.name.githubOperationFamily() == "github_commit" && it.arguments["action"] in setOf(JsonPrimitive("delete_branch"), JsonPrimitive("delete_fixture_branch"))
        }
        val cleanupPrerequisite = admittedPlanned?.takeIf { it in ready && it.callId.startsWith("fixture-") && GitHubChecklistBudget.cleanupReserve(receipts) > 0 }
        val observations = receipts.values.filter {
            it["trusted"] == JsonPrimitive(true) &&
                it["verification_eligible"] != JsonPrimitive(false) &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE")
        }
        fun schemaAcquisition(receipt: JsonObject): Boolean = receipt.text("tool") == GitHubAuthorizedCatalog.TOOL &&
            ((receipt["arguments"] as? JsonObject)?.get("names") as? JsonArray)?.isNotEmpty() == true
        fun authorizedRead(receipt: JsonObject): Boolean {
            val name = receipt.text("tool")
            val args = receipt["arguments"] as? JsonObject ?: return false
            return authorized.any { it.modelVisible && it.name == name } && GitHubAuthorizationBoundary.isReplayableRead(name, args)
        }
        val readsSinceSchema = observations.asReversed().takeWhile { !schemaAcquisition(it) }.count(::authorizedRead)
        val catalogBurst = observations.asReversed().takeWhile { it.text("tool") == GitHubAuthorizedCatalog.TOOL && !schemaAcquisition(it) }.size
        val discoveryCalls = observations.count { it.text("tool") == GitHubAuthorizedCatalog.TOOL }
        val readCalls = observations.count(::authorizedRead)
        // Target at most one discretionary discovery per four operational reads.
        // A required schema, job prerequisite or first directory page can still make progress.
        val roomForCatalog = discoveryCalls == 0 || (discoveryCalls.toLong() + 1) * 4 <= readCalls
        val catalogReady = catalog?.takeIf { it.name == GitHubAuthorizedCatalog.TOOL && acquisitionAllowed && authorizedCall(it) && executable(it) }
        val firstCatalog = catalogReady?.takeIf { candidate ->
            (candidate.arguments.isEmpty() || candidate.arguments == buildJsonObject { put("catalog_only", true) }) &&
                observations.none { receipt ->
                    receipt.text("tool") == GitHubAuthorizedCatalog.TOOL &&
                        GitHubInventoryObservation.planningRoot(receipt)?.get("authorized_inventory") is JsonArray
                }
        }
        // These exact recipes were issued by trusted retained results. The normal
        // planner already applies task sampling/attempt limits; this is priority,
        // never new authorization or an invented page/selector.
        val primaryReceipts = (receipts as? GitHubReceiptSnapshot)?.withoutReadSources ?: receipts.filterValues { it["repository_role"] != JsonPrimitive("READ_SOURCE") }
        val pendingRecipes = GitHubTestChecklist.pendingPages(primaryReceipts)
        val issuedPages = pendingRecipes.mapNotNull { recipe ->
            (recipe["arguments"] as? JsonObject)?.let { recipe.text("tool") to it }
        }.toSet()
        // Index each issuer once. Scanning the complete ledger separately for every
        // candidate would reintroduce the quadratic allocation pressure this plan avoids.
        val deadlines = mutableMapOf<Pair<String, JsonObject>, Long>()
        val observedPageRecipes = mutableSetOf<Pair<String, JsonObject>>()
        for (issuer in observations) {
            val progress = (GitHubInventoryObservation.planningRoot(issuer)?.get("pagination_progress") ?: (issuer["execution"] as? JsonObject)?.get("pagination_progress")) as? JsonObject
            val expiry = (progress?.get("continuation_expiry") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it >= 0 }
            for (recipe in GitHubTestChecklist.issuedPages(issuer)) {
                val args = recipe["arguments"] as? JsonObject ?: continue
                if ("view_cursor" in args) continue
                val key = recipe.text("tool") to args
                observedPageRecipes += key
                if (expiry != null) deadlines[key] = minOf(deadlines[key] ?: Long.MAX_VALUE, expiry)
            }
        }
        fun expiry(call: ProviderEvent.ToolCall) = deadlines[call.name to call.arguments]
        val pendingReads = ready.filter { candidate ->
            candidate.name to candidate.arguments in issuedPages
        }.sortedBy { expiry(it) ?: Long.MAX_VALUE }
        val urgentPage = pendingReads.firstOrNull { expiry(it)?.let { deadline -> deadline <= nowMillis || deadline - nowMillis <= 60_000L } == true }
        // A retained page can be urgent while its action schema is outside the
        // current window. Admit the two-call schema/read unit before unrelated
        // history. The exact issued arguments and query expiry stay unchanged.
        val hiddenPending = unique.filter { candidate ->
            candidate.name to candidate.arguments in issuedPages &&
                reasons[candidate] in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED")
        }.sortedBy { expiry(it) ?: Long.MAX_VALUE }
        val urgentHidden = hiddenPending.firstOrNull { expiry(it)?.let { deadline -> deadline - nowMillis <= 60_000L } == true }
        val urgentDiscovery = urgentHidden?.takeIf { !lookupUnneeded && supportsAction && discovery != null }?.let { candidate ->
            val args = scopedArguments.getValue(candidate)
            if (ToolArgumentValidator.errors(args, requireNotNull(discovery).inputSchema).isNotEmpty()) return@let null
            ProviderEvent.ToolCall("checklist-discovery-" + GitHubEvidenceBook.digest(args.toString() + "|page:" + candidate.arguments).take(20), discovery.name, args)
        }
        val unconsumedSchema = observations.lastOrNull(::schemaAcquisition)?.takeIf { readsSinceSchema == 0 && it["success"] == JsonPrimitive(true) }
        val acquiredOperation = unconsumedSchema?.let { receipt ->
            val args = receipt["arguments"] as JsonObject
            val acquiredNames = (args["names"] as JsonArray).filterIsInstance<JsonPrimitive>().map { it.content }
            ready.firstOrNull { call ->
                (
                    GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments) ||
                        graphPreparation(call) &&
                        observations.asSequence().dropWhile { it !== receipt }.drop(1).none { used ->
                            used.text("tool") == call.name &&
                                (used["arguments"] as? JsonObject)?.get("action") == JsonPrimitive("index") &&
                                samePreparationScope(receipt, used)
                        }
                    ) &&
                    acquiredNames.any { it.githubReadFacadeMatches(call.name) } &&
                    (args.text("action").isBlank() || args["action"] == call.arguments["action"])
            }
        }
        // If a targeted schema produced no usable read, take an available observation
        // before rotating to another action schema. Job and cleanup dependencies retain priority.
        // If discovery is above its share, use up to two ready reads
        // before another discretionary action lookup. Never defer a live
        // job prerequisite, expiring page or cleanup for this preference.
        val unusedAction = (unconsumedSchema?.get("arguments") as? JsonObject)?.text("action").orEmpty().isNotBlank()
        val aboveDiscoveryTarget = discoveryCalls > 0 && discoveryCalls.toLong() * 4 > readCalls && readsSinceSchema < 2
        // Establish live read context before looking up another inventory.
        // Untrusted receipts and directory lookups do not count toward these reads.
        val readBeforeRediscovery = if ((unusedAction || aboveDiscoveryTarget || readCalls < 2) &&
            discover != null &&
            scoped != null &&
            !jobPrerequisite(scoped) &&
            GitHubAuthorizationBoundary.isReplayableRead(scoped.name, scoped.arguments)
        ) {
            ready.firstOrNull { GitHubAuthorizationBoundary.isReplayableRead(it.name, it.arguments) }
        } else {
            null
        }
        val jobRead = ready.firstOrNull(::jobPrerequisite)
        val localPage = pendingReads.firstOrNull { "view_cursor" in it.arguments }
        val remotePageStreak = observations.asReversed().asSequence().filter(::authorizedRead).takeWhile { receipt ->
            val args = receipt["arguments"] as? JsonObject
            args != null && (receipt.text("tool") to args) in observedPageRecipes
        }.take(2).count()
        val independentAfterPages = if (remotePageStreak >= 2) {
            ready.firstOrNull { call ->
                call !in pendingReads && GitHubAuthorizationBoundary.isReplayableRead(call.name, call.arguments)
            }
        } else {
            null
        }
        val independentSchemaAfterPages = if (remotePageStreak >= 2 && discovery != null && !lookupUnneeded) {
            unique.firstOrNull { candidate ->
                candidate.name to candidate.arguments !in issuedPages &&
                    reasons[candidate] in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED")
            }?.let { candidate ->
                val args = scopedArguments.getValue(candidate)
                if (ToolArgumentValidator.errors(args, discovery.inputSchema).isNotEmpty()) return@let null
                ProviderEvent.ToolCall("checklist-discovery-" + GitHubEvidenceBook.digest(args.toString() + "|fair:" + readCalls).take(20), discovery.name, args)
            }
        } else {
            null
        }
        // Read-only suites establish breadth before spending their
        // remaining allowance on nonurgent remote continuations. The exact page
        // recipes stay retained; neither the denominator nor the scope changes.
        val breadthPending = preferBreadth && acquisitionAllowed && (pendingReads.isNotEmpty() || hiddenPending.isNotEmpty())
        fun unobservedRead(candidate: ProviderEvent.ToolCall): Boolean {
            val action = candidate.arguments.text("action")
            if (action.isBlank() ||
                candidate.name to candidate.arguments in issuedPages ||
                "view_cursor" in candidate.arguments ||
                "cursor" in candidate.arguments ||
                (candidate.arguments["page"] as? JsonPrimitive)?.longOrNull?.let { it != 1L } == true ||
                !GitHubAuthorizationBoundary.isReplayableRead(candidate.name, candidate.arguments)
            ) {
                return false
            }
            return !observedInitial(candidate)
        }
        val breadthRead = if (breadthPending) ready.firstOrNull(::unobservedRead) else null
        val breadthDiscovery = if (breadthPending && breadthRead == null && discovery != null && !lookupUnneeded) {
            unique.firstOrNull { candidate ->
                unobservedRead(candidate) &&
                    reasons[candidate] in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED")
            }?.let { candidate ->
                val args = scopedArguments.getValue(candidate)
                if (ToolArgumentValidator.errors(args, discovery.inputSchema).isNotEmpty()) return@let null
                ProviderEvent.ToolCall("checklist-discovery-" + GitHubEvidenceBook.digest(args.toString() + "|breadth:" + readCalls).take(20), discovery.name, args)
            }
        } else {
            null
        }
        val graphQualification = ready.firstOrNull { candidate ->
            mapSample(candidate) &&
                observations.none { it["tool"] == JsonPrimitive(candidate.name) && it["arguments"] == candidate.arguments }
        }
        // The runner pins the schema of this step when the directory is verified. On other routes
        // an exact lookup gives it a turn. Its result unlocks every dependent graph check.
        val graphSchema = if (graphQualification == null && discovery != null && supportsAction) {
            unique.firstOrNull { candidate ->
                mapSample(candidate) &&
                    observedRows.any { it["tool"] == JsonPrimitive(candidate.name) } &&
                    "action" in scopedArguments.getValue(candidate) &&
                    !scopedAttempted(candidate) &&
                    reasons[candidate] in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED") &&
                    ToolArgumentValidator.errors(scopedArguments.getValue(candidate), discovery.inputSchema).isEmpty()
            }?.let { candidate ->
                val args = scopedArguments.getValue(candidate)
                val checkpoint = consumedAt[candidate]?.let { "|after:$it" }.orEmpty()
                ProviderEvent.ToolCall("checklist-discovery-" + GitHubEvidenceBook.digest("$args|graph$checkpoint").take(20), discovery.name, args)
            }
        } else {
            null
        }
        // A pending action retains its targeted schema. Otherwise give hidden families
        // a turn after two reads, and establish the catalog denominator after the first
        // observed read. At most two directory pages may precede another ready read.
        // Large inventories and CI pagination therefore cannot starve one another.
        val selected = when {
            cleanup != null -> cleanup to "FIXTURE_CLEANUP"
            cleanupPrerequisite != null -> cleanupPrerequisite to "FIXTURE_CLEANUP_PREREQUISITE"
            localPage != null -> localPage to "SAVED_LOCAL_PAGE"
            urgentPage != null -> urgentPage to if (requireNotNull(expiry(urgentPage)) <= nowMillis) "EXPIRED_PAGE_RECOVERY" else "EXPIRING_PENDING_PAGE"
            urgentDiscovery != null -> urgentDiscovery to "EXPIRING_PAGE_SCHEMA_ACQUISITION"
            acquiredOperation != null -> acquiredOperation to if (graphPreparation(acquiredOperation)) "ACQUIRED_SCHEMA_PREPARATION" else "ACQUIRED_SCHEMA_READ"
            jobRead != null -> jobRead to "WORKFLOW_JOB_PREREQUISITE"
            independentAfterPages != null -> independentAfterPages to "INDEPENDENT_READ_AFTER_PAGINATION"
            independentSchemaAfterPages != null -> independentSchemaAfterPages to "INDEPENDENT_SCHEMA_AFTER_PAGINATION"
            graphQualification != null -> graphQualification to "BOUNDED_GRAPH_QUALIFICATION"
            graphSchema != null -> graphSchema to "BOUNDED_GRAPH_SCHEMA"
            breadthRead != null -> breadthRead to "REPRESENTATIVE_FIRST_READ"
            breadthDiscovery != null -> breadthDiscovery to "REPRESENTATIVE_FIRST_SCHEMA"
            pendingReads.isNotEmpty() -> pendingReads.first() to "ISSUED_PENDING_PAGE"
            firstCatalog != null && observations.any { it["success"] == JsonPrimitive(true) && authorizedRead(it) } -> firstCatalog to "FIRST_CATALOG_PAGE"
            readBeforeRediscovery != null -> readBeforeRediscovery to "READY_READ_BEFORE_REDISCOVERY"
            discover != null && scoped != null -> discover to "PENDING_ACTION_SCHEMA"
            discover != null && (ready.isEmpty() || readsSinceSchema >= 2) -> discover to "BOUNDED_SCHEMA_ACQUISITION"
            catalogReady != null && roomForCatalog && catalogBurst < 2 && observations.any { it["success"] == JsonPrimitive(true) && authorizedRead(it) } -> catalogReady to "BOUNDED_CATALOG_TRAVERSAL"
            ready.isNotEmpty() -> ready.first() to "READY_ACTION"
            discover != null -> discover to "SCHEMA_ACQUISITION"
            catalogReady != null -> catalogReady to "CATALOG_TRAVERSAL"
            cooling.isNotEmpty() -> cooling.first() to "TRANSPORT_COOLDOWN_WAIT"
            else -> null
        }
        val next = selected?.first
        val read = (listOf(next, localPage, urgentPage, acquiredOperation, jobRead, independentAfterPages, breadthRead) + pendingReads + ready)
            .firstOrNull { it != null && it in ready && GitHubReadFrontier.observation(it) }
        val pendingQueue = JsonArray(pendingReads.map(::call))
        val snapshot = buildJsonObject {
            put("schema", "github.checklist-schedule.v1")
            put("receipt_set_digest", receiptSetDigest(receipts))
            put("receipt_set_digest_scheme", GitHubReceiptLedger.DIGEST_SCHEME)
            put("authorized_tool_count", authorized.count { it.modelVisible })
            put("advertised_tool_count", advertised.count { it.modelVisible })
            put("candidate_count", unique.size)
            put("admitted_candidate_count", ready.size)
            put("blocked_candidate_count", unique.size - ready.size)
            put("retry_exhausted_candidate_count", reasons.values.count { it == "RETRY_ALLOWANCE_EXHAUSTED" })
            put("cooldown_candidate_count", cooling.size)
            cooling.firstOrNull()?.let { put("next_retry_not_before_ms", cooldowns.getValue(it)) }
            put("acquisition_allowed", acquisitionAllowed)
            acquisitionCalls?.let { put("acquisition_calls_available", it.coerceAtLeast(0)) }
            put("schema_operation_minimum_calls", 2)
            put("budget_deferred_candidates", reasons.values.count { it == "SCHEMA_AND_OPERATION_BUDGET_REQUIRED" })
            put("pending_hidden_count", hiddenPending.size)
            put("observed_discovery_calls", discoveryCalls)
            put("observed_authorized_reads", readCalls)
            put("pending_ready_count", pendingReads.size)
            put("pending_recipe_count", pendingRecipes.size)
            put(
                "pending_retry_exhausted_count",
                pendingRecipes.count { recipe ->
                    val args = recipe["arguments"] as? JsonObject
                    args != null && GitHubTransportRecovery.exhaustedRead(observations, recipe.text("tool"), args)
                }
            )
            put("recent_remote_page_streak", remotePageStreak)
            put("representative_breadth_priority", preferBreadth)
            put("schema_lookup_avoided", lookupUnneeded && unique.any { reasons[it] in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED") })
            put("pending_expired_count", (pendingReads + hiddenPending).count { expiry(it)?.let { deadline -> deadline <= nowMillis } == true })
            (pendingReads + hiddenPending).mapNotNull(::expiry).minOrNull()?.let { put("next_page_expiry_ms", it) }
            put("pending_queue", pendingQueue)
            put("pending_queue_sha256", GitHubEvidenceBook.digest(pendingQueue.toString()))
            put("catalog_denominator_unchanged", true)
            selected?.second?.let { put("selection_reason", it) }
            next?.let { put("next_call", call(it)) }
            put(
                "candidates",
                JsonArray(
                    unique.map { candidate ->
                        val reason = if (reasons[candidate] in setOf("EXACT_SCHEMA_DISCOVERY_REQUIRED", "SCHEMA_BUDGET_RECOVERY_REQUIRED", "ACTION_SCHEMA_DISCOVERY_REQUIRED") && !discoveryAllowed) "DISCOVERY_SCHEMA_REJECTED" else requireNotNull(reasons[candidate])
                        buildJsonObject {
                            put("tool", candidate.name)
                            put("arguments", candidate.arguments)
                            put("admission", reason)
                            put("potential_downstream_actions", potential.getValue(candidate))
                            cooldowns[candidate]?.let { put("retry_not_before_ms", it) }
                            put("selected", next?.let { it.name == candidate.name && it.arguments == candidate.arguments } == true)
                            val selectedNames = (next?.arguments?.get("names") as? JsonArray).orEmpty()
                            put(
                                "discovery_selected",
                                next?.name == discovery?.name &&
                                    JsonPrimitive(candidate.name) in selectedNames &&
                                    (next?.arguments?.get("action") == null || candidate.arguments["action"] == next?.arguments?.get("action"))
                            )
                            put("minimum_calls", if (executable(candidate)) 1 else 2)
                            attempted(candidate)?.let { receipt ->
                                receipt["receipt_id"]?.let { put("discovery_receipt_id", it) }
                                receipt["error_code"]?.let { put("discovery_error_code", it) }
                            }
                        }
                    }
                )
            )
        }
        Plan(next, snapshot, read)
    }

    fun receiptSetDigest(receipts: Map<String, JsonObject>): String = GitHubReceiptLedger.digest(receipts)

    fun current(plan: JsonObject?, receipts: Map<String, JsonObject>): JsonObject? = plan?.takeIf {
        it["schema"] == JsonPrimitive("github.checklist-schedule.v1") && it["receipt_set_digest"] == JsonPrimitive(receiptSetDigest(receipts))
    }

    fun budgetMatches(plan: JsonObject, remaining: Int?, verificationReserve: Int, cleanupReserve: Int): Boolean {
        val selected = plan["selection_budget"] as? JsonObject ?: return true
        return selected["remaining_calls_known"] == JsonPrimitive(remaining != null) &&
            selected["remaining_calls"] == remaining?.let(::JsonPrimitive) &&
            selected["verification_reserve"] == JsonPrimitive(verificationReserve.coerceAtLeast(0)) &&
            selected["cleanup_reserve"] == JsonPrimitive(cleanupReserve.coerceAtLeast(0))
    }

    private fun call(value: ProviderEvent.ToolCall): JsonObject = buildJsonObject {
        put("tool", value.name)
        put("arguments", value.arguments)
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
}
