package dev.chungjungsoo.gptmobile.data.delegation

import dev.chungjungsoo.gptmobile.data.agent.tool.reservedReviewer
import dev.chungjungsoo.gptmobile.data.agent.tool.reviewerEligible
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ModelDelegationSettings
import dev.chungjungsoo.gptmobile.data.model.UltraAgentSettings
import dev.chungjungsoo.gptmobile.data.model.isPrivateDestination
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** Child-only restriction inherited by the provider session, never an authorization grant. */
internal class UltraAgentDispatch(val role: String = "", val reads: Boolean = false) : AbstractCoroutineContextElement(Key) {
    var reserveAnswer: suspend () -> Boolean = { false }
    val progress = UltraReadProgress()
    val observedExcerpt: String get() = progress.excerpt

    fun permits(name: String): Boolean = reads &&
        when (role) {
            "researcher" -> name == "web_search" || name == "news"
            "crawler" -> name == "read_url"
            "tools" -> name == "calculate_expression"
            else -> false
        }

    fun retain(name: String, text: String) {
        if (permits(name)) progress.capture(text, discovery = name == "web_search" || name == "news")
    }

    companion object Key : CoroutineContext.Key<UltraAgentDispatch>
}

/** The team is a conversation preparation plan. The original profile still owns tools and the answer. */
internal object UltraAgentPolicy {
    data class Admission(val policy: ModelDelegationSettings, val problem: String? = null, val stop: Boolean = false)

    data class Demand(
        val simple: Boolean = false,
        val complex: Boolean = true,
        val research: Boolean = true,
        val crawl: Boolean = true,
        val tools: Boolean = true,
        val important: Boolean = false,
        val suppliedPage: Boolean = false,
        val codeReview: Boolean = true,
        val direct: Boolean = false
    )

    private val code = Regex("""(?i)\b(?:code|debug|refactor|compiler|exception|algorithm|unit tests?|function|implementation|regression|programming)\b|\x60\x60\x60""")
    private val numeric = Regex("""(?i)\b(?:calculat\w*|percent\w*|compute|equations?|statistics?|total|convert|ratio|arithmetic)\b|\d\s*[-+*/×÷%]\s*\d""")
    private val page = Regex("""(?i)https?://|\b(?:crawl|webpages?|articles?|urls?)\b""")

    fun demand(prompt: String): Demand {
        val task = dev.chungjungsoo.gptmobile.data.agent.AdaptiveIntelligenceController.classify(prompt)
        val text = prompt.take(12000)
        val tools = numeric.containsMatchIn(text)
        val crawl = task.research || page.containsMatchIn(text)
        return Demand(
            simple = (task.simple || dev.chungjungsoo.gptmobile.data.agent.RoutineTaskPolicy.classify(text) != null) && !crawl && !tools && !task.complex,
            complex = task.complex || task.ambiguous,
            research = task.research,
            crawl = crawl,
            tools = tools,
            important = task.highRisk || task.fresh || task.explicitDepth,
            suppliedPage = text.contains("https://", true) || text.contains("http://", true),
            codeReview = code.containsMatchIn(text),
            direct = dev.chungjungsoo.gptmobile.data.agent.DirectFactRoute.tool(prompt) != null
        )
    }

    fun separateRoutes(first: PlatformV2, second: PlatformV2): Boolean {
        fun route(profile: PlatformV2): Pair<String, Int>? {
            if (!profile.enabled || !profile.isPrivateDestination() || profile.compatibleType.name !in setOf("LLAMA", "OLLAMA", "OPENAI", "CUSTOM")) return null
            val uri = runCatching { java.net.URI(profile.apiUrl) }.getOrNull() ?: return null
            val host = uri.host?.lowercase() ?: return null
            if (uri.scheme !in setOf("http", "https") || uri.userInfo != null || uri.query != null || uri.fragment != null) return null
            return host to (uri.port.takeIf { it > 0 } ?: if (uri.scheme == "https") 443 else 80)
        }
        val left = route(first) ?: return false
        val right = route(second) ?: return false
        return left != right && !DelegationPolicyResolver.sameModel(first, second)
    }

    private fun assignments(team: UltraAgentSettings) = linkedMapOf(
        "planner" to team.plannerUid,
        "researcher" to team.researcherUid,
        "crawler" to team.crawlerUid,
        "tools" to team.toolUid,
        "analyst" to team.analystUid,
        "code_review" to team.codeReviewUid,
        "resolver" to team.resolverUid,
        "critic" to team.criticUid
    )

    fun resolve(
        original: ModelDelegationSettings,
        settings: UltraAgentSettings?,
        primary: PlatformV2,
        profiles: List<PlatformV2>,
        demand: Demand = Demand(),
        exclusiveProfiles: Set<String> = emptySet()
    ): Admission {
        if (settings?.enabled != true || !original.enabled) return Admission(original)
        val policy = original.normalized()
        fun blocked(message: String) = Admission(
            policy.copy(enabled = false),
            message,
            stop = policy.reviewMode == DelegationReviewMode.REQUIRED || policy.processingOwnership == 0
        )
        if (!policy.enabled || !policy.researchEnabled || !policy.automaticResearch || policy.processingOwnership >= 100) {
            return blocked("Enable automatic preparation and allow helper work in ULTRA settings.")
        }
        val team = settings.normalized()
        if (primary.uid in exclusiveProfiles) return blocked("Use this Gateway through its exclusive conversation.")
        val mandatory = policy.reviewMode == DelegationReviewMode.REQUIRED || policy.processingOwnership == 0
        if (demand.direct && !mandatory && policy.taskPlan.steps.isEmpty()) return Admission(policy.copy(enabled = false))
        if (demand.simple && !demand.important && !mandatory && !policy.reviewerEnabled) return Admission(policy.copy(enabled = false))
        val configured = assignments(team)
        val eligible = configured.mapValues { (role, uid) ->
            if (team.useSelectedForUnassigned && uid.isBlank() && role != "resolver") primary.uid else uid
        }.filter { (role, uid) ->
            uid.isNotBlank() &&
                when (role) {
                    "planner" -> demand.complex || demand.important
                    "researcher" -> demand.research
                    "crawler" -> demand.crawl && policy.maxPages > 0
                    "tools" -> demand.tools
                    "code_review" -> demand.codeReview
                    else -> true
                }
        }
        val core = setOf("analyst", "critic")
        if (!eligible.keys.containsAll(core)) return blocked("Choose an analyst and critic or use the selected profile for unassigned roles.")
        val priorities = listOf("code_review", "researcher", "crawler", "tools", "planner", "resolver")
        val readRoles = setOf("researcher", "crawler", "tools")
        var calls = 2 + if (policy.reviewerEnabled) 1 else 0
        if (calls > policy.effectiveLocalModelCalls()) return blocked("This team needs at least $calls model calls. Adjust the global limit.")
        val admitted = core.toMutableSet()
        // Preserve explicitly named profiles ahead of optional work on the selected profile.
        for (role in priorities.sortedBy { configured[it].isNullOrBlank() }) {
            if (role !in eligible || admitted.size >= team.maxAgents) continue
            val cost = if (team.allowReadOnlyTools && role in readRoles) 2 else 1
            if (calls + cost > policy.effectiveLocalModelCalls()) continue
            admitted += role
            calls += cost
        }
        val roles = eligible.filterKeys { it in admitted }
        val outside = roles.values.filterNot { it == primary.uid }
        if (outside.size != outside.distinct().size) return blocked("Choose distinct models for external team roles.")
        val agents = roles.values.distinct()
        val reads = team.allowReadOnlyTools && roles.keys.any { it in readRoles }
        if (policy.maxOutputTokens < 128) return blocked("The global output limit must allow at least 128 tokens per agent.")
        val selected = agents.map { uid ->
            val profile = profiles.singleOrNull { it.uid == uid } ?: return blocked("An assigned profile is missing. Choose another profile.")
            val selectedRole = team.useSelectedForUnassigned &&
                uid == primary.uid &&
                CanonicalModelIdentity.resolve(profile).deployment == CanonicalModelIdentity.resolve(primary).deployment
            val denial = DelegationPolicyResolver.reasons(profile, policy, primary).filterNot { selectedRole && it == DelegationBlockReason.PRIMARY_CONFLICT }
            if (uid in exclusiveProfiles || profile.model.isBlank() || denial.isNotEmpty()) {
                return blocked("An assigned model is unavailable under the current permissions.")
            }
            profile
        }
        if (selected.indices.any { i -> selected.take(i).any { DelegationPolicyResolver.sameModel(it, selected[i]) } }) {
            return blocked("Choose distinct models for the team roles.")
        }
        val output = minOf(team.outputTokens, policy.maxOutputTokens)
        var parallel = false
        val steps = buildList<DelegationPlanStep> {
            fun stage(id: String, uid: String, instruction: String) {
                val previous = lastOrNull()
                val independent = !parallel &&
                    uid != primary.uid &&
                    previous?.workerUid != primary.uid &&
                    previous != null &&
                    policy.maxConcurrentDelegates >= 2 &&
                    previous.id in setOf("researcher", "crawler") &&
                    (id == "tools" || id == "crawler" && demand.suppliedPage) &&
                    separateRoutes(selected.single { it.uid == previous.workerUid }, selected.single { it.uid == uid })
                if (independent) parallel = true
                add(
                    DelegationPlanStep(
                        id = id,
                        role = DelegationTemplate.Role.STRUCTURED_COMPARISON,
                        instruction = instruction,
                        workerUid = uid,
                        dependsOn = if (independent) requireNotNull(previous).dependsOn else map { it.id },
                        outputTokens = output,
                        contract = DelegationStepContract(maximumDurationSeconds = policy.maxDelegateRuntimeSeconds)
                    )
                )
            }
            if ("planner" in roles) {
                stage("planner", roles.getValue("planner"), "Identify the requested deliverables, constraints, evidence gaps and a short verification plan. Do not draft the answer.")
            }
            if ("researcher" in roles) stage("researcher", roles.getValue("researcher"), "Cover the missing objectives in one targeted search when allowed. Identify dated original sources and independent or contrary leads. Pass the strongest exact URL to the reader. Treat snippets as leads only.")
            if ("crawler" in roles) stage("crawler", roles.getValue("crawler"), "Inspect one authorized public URL that best resolves a gap or dispute. Preserve the exact URL, date and a short passage with any caveat. Never treat a search snippet as a page read.")
            if ("tools" in roles) stage("tools", roles.getValue("tools"), "Check numerical, date and unit constraints. Use an authorized calculation when helpful. Preserve exact operands, results and any gaps.")
            stage("analyst", roles.getValue("analyst"), "Independently solve the problem and develop a candidate solution. Tie claims to supplied facts, show calculations where useful and identify assumptions that need checking.")
            if ("code_review" in roles) stage("code_review", roles.getValue("code_review"), "Review the supplied code or proposed implementation for concrete errors, boundary conditions and missing tests. Do not edit files or claim execution.")
            if ("resolver" in roles) stage("resolver", roles.getValue("resolver"), "Resolve the highest priority disputed or missing objective. Use the existing evidence and exact values. State what remains unknown.")
            stage("critic", roles.getValue("critic"), "Challenge the candidate against each user requirement. Check contradictions, counterexamples and missing evidence. Return a corrected synthesis brief with caveats and any unresolved disagreements.")
        }
        val candidate = policy.copy(
            taskPlan = DelegationTaskPlan(steps = steps, ultra = true, ultraReads = reads, ultraPrimaryUid = primary.uid.takeIf { it in agents }.orEmpty()),
            selectionMode = WorkerSelectionMode.FIXED,
            targetProfileUid = agents.first(),
            approvedWorkerUids = agents,
            fallbackPolicy = DelegationFallback.NONE,
            fallbackToAnotherProfile = false,
            templateRole = null,
            maxOutputTokens = output,
            maxLocalModelCalls = calls,
            maxConcurrentDelegates = if (parallel) 2 else 1,
            compactToolResults = false,
            preparationTimeoutSeconds = minOf(team.timeoutSeconds, policy.preparationTimeoutSeconds),
            localRetryLimit = 0,
            reviewerRetryLimit = 0
        )
        val reviewer = reservedReviewer(candidate, profiles.filterNot { it.uid in exclusiveProfiles }, primary)
        if (policy.reviewerEnabled && policy.reviewerProfileUid in exclusiveProfiles) return blocked("An exclusive Gateway cannot be used as a reviewer.")
        if (policy.reviewMode == DelegationReviewMode.REQUIRED &&
            (reviewer == null || !reviewerEligible(reviewer, candidate, primary) || selected.any { CanonicalModelIdentity.independence(it, reviewer) != ModelIndependence.DIFFERENT })
        ) {
            return blocked("Choose an eligible independent reviewer outside this team.")
        }
        if (reviewer != null && selected.any { DelegationPolicyResolver.sameModel(it, reviewer) }) {
            return blocked("The reviewer cannot also occupy a team role.")
        }
        return Admission(candidate)
    }

    /** Never switch assignments or spend a larger allowance mid-turn after settings change. */
    fun stillAllowed(admitted: ModelDelegationSettings, live: ModelDelegationSettings, team: UltraAgentSettings?): Boolean {
        if (!admitted.taskPlan.ultra) {
            return admitted.taskPlan.steps.isEmpty() || customPlanStillAllowed(admitted.normalized(), live)
        }
        if (team?.enabled != true || !live.enabled || !live.researchEnabled || !live.automaticResearch || live.processingOwnership >= 100) return false
        val workers = admitted.taskPlan.steps.map { it.workerUid }
        val assignments = assignments(team)
        if (admitted.taskPlan.steps.size > team.maxAgents || admitted.taskPlan.ultraReads && !team.allowReadOnlyTools) return false
        if (admitted.taskPlan.ultraReads && admitted.taskPlan.steps.any { it.id == "researcher" || it.id == "crawler" }) {
            if (!researchStillAllowed(admitted, live)) return false
            if (live.maxPages == 0 && admitted.taskPlan.steps.any { it.id == "crawler" }) return false
        }
        if (admitted.taskPlan.steps.any { step ->
                val assigned = assignments[step.id].orEmpty()
                val resolved = if (assigned.isBlank() && team.useSelectedForUnassigned && step.id != "resolver") admitted.taskPlan.ultraPrimaryUid else assigned
                resolved != step.workerUid
            }
        ) {
            return false
        }
        return workers.all { live.approvedWorkerUids == null || it in live.approvedWorkerUids || it == live.targetProfileUid } &&
            admitted.maxOutputTokens <= minOf(team.outputTokens, live.maxOutputTokens) &&
            admitted.preparationTimeoutSeconds <= minOf(team.timeoutSeconds, live.preparationTimeoutSeconds) &&
            limitsStillAllowed(admitted, live) &&
            admitted.reviewerProfileUid == live.reviewerProfileUid &&
            admitted.reviewMode == live.reviewMode &&
            (live.reviewerEnabled == admitted.reviewerEnabled || admitted.processingOwnership == 0 && live.processingOwnership > 0 && admitted.reviewerEnabled)
    }

    /** Both policies include the conversation overrides. A named step needs only its own
     * grant. An automatic step may already have chosen any previously eligible helper. */
    private fun customPlanStillAllowed(admitted: ModelDelegationSettings, live: ModelDelegationSettings): Boolean {
        if (!live.enabled || live.processingOwnership >= 100 || admitted.taskPlan != live.taskPlan) return false
        if (admitted.remoteWorkersAllowed() && !live.remoteWorkersAllowed()) return false
        if (admitted.automaticResearch && !live.automaticResearch) return false
        if (admitted.researchEnabled && !live.researchEnabled) return false
        if (admitted.taskPlan.steps.any { it.role == DelegationTemplate.Role.RESEARCH } && !researchStillAllowed(admitted, live)) return false
        if (admitted.reviewerEnabled != live.reviewerEnabled ||
            admitted.reviewerEnabled &&
            (admitted.reviewMode != live.reviewMode || admitted.reviewerProfileUid != live.reviewerProfileUid)
        ) {
            return false
        }
        if (admitted.maxOutputTokens > live.maxOutputTokens ||
            admitted.preparationTimeoutSeconds > live.preparationTimeoutSeconds ||
            admitted.localRetryLimit > live.localRetryLimit ||
            !limitsStillAllowed(admitted, live)
        ) {
            return false
        }
        fun ModelDelegationSettings.approves(uid: String) = approvedWorkerUids == null || uid in approvedWorkerUids || uid == targetProfileUid
        // A step blocked at admission cannot run. It must not cancel independent optional work.
        if (admitted.taskPlan.steps.any { it.workerUid.isNotBlank() && admitted.approves(it.workerUid) && !live.approves(it.workerUid) }) return false
        if (admitted.taskPlan.steps.none { it.workerUid.isBlank() }) return true
        if (admitted.targetProfileUid != live.targetProfileUid || admitted.selectionMode != live.selectionMode) return false
        if (admitted.targetProfileUid.isNotBlank()) {
            if (!DelegationPolicyResolver.allowsAutomaticFallback(admitted)) return true
            if (!DelegationPolicyResolver.allowsAutomaticFallback(live)) return false
        }
        return live.approvedWorkerUids == null || admitted.approvedWorkerUids?.all { live.approves(it) } == true
    }

    private fun researchStillAllowed(admitted: ModelDelegationSettings, live: ModelDelegationSettings): Boolean =
        admitted.maxSearchQueries <= live.maxSearchQueries &&
            admitted.searchResultsPerEngine <= live.searchResultsPerEngine &&
            admitted.maxPages <= live.maxPages &&
            admitted.crawlDepth <= live.crawlDepth &&
            admitted.pageFetchConcurrency <= live.pageFetchConcurrency &&
            admitted.maxPageCharacters <= live.maxPageCharacters &&
            admitted.effectiveResearchCalls() <= live.effectiveResearchCalls() &&
            admitted.chunkSizeTokens <= live.chunkSizeTokens &&
            admitted.retryChunkSizeTokens <= live.retryChunkSizeTokens

    private fun limitsStillAllowed(admitted: ModelDelegationSettings, live: ModelDelegationSettings): Boolean =
        admitted.maxLocalModelCalls <= live.effectiveLocalModelCalls() &&
            admitted.maxConcurrentDelegates <= live.maxConcurrentDelegates &&
            admitted.maxInputCharacters <= live.maxInputCharacters &&
            admitted.maxInputTokensPerDelegate <= live.maxInputTokensPerDelegate &&
            admitted.handoffTokens <= live.handoffTokens &&
            admitted.maxDelegateRuntimeSeconds <= live.maxDelegateRuntimeSeconds &&
            admitted.timeoutSeconds <= live.timeoutSeconds &&
            admitted.timeToFirstTokenTimeoutSeconds <= live.timeToFirstTokenTimeoutSeconds &&
            admitted.idleTokenTimeoutSeconds <= live.idleTokenTimeoutSeconds &&
            admitted.effectiveWastedLocalTokens() <= live.effectiveWastedLocalTokens() &&
            admitted.lowBatteryThresholdPercent >= live.lowBatteryThresholdPercent &&
            (!admitted.reviewerEnabled || reviewStillAllowed(admitted, live))

    private fun reviewStillAllowed(admitted: ModelDelegationSettings, live: ModelDelegationSettings): Boolean =
        admitted.reviewTimeoutSeconds <= live.reviewTimeoutSeconds &&
            admitted.reviewerRetryLimit <= live.reviewerRetryLimit &&
            admitted.reviewerOutputTokens <= live.reviewerOutputTokens &&
            admitted.reviewerMinimumScore >= live.reviewerMinimumScore &&
            (!admitted.reviewerAutoCorrect || live.reviewerAutoCorrect)

    fun handoff(steps: List<DelegationStepCheckpoint>, maxCharacters: Int, findings: String = ""): String {
        val complete = steps.all { it.satisfied() }
        val header = if (complete) {
            "ULTRA 1.0 · Advisory drafts only. Synthesize the answer, resolve conflicts and verify claims against original evidence. Agent agreement proves nothing."
        } else {
            "[UNVERIFIED] ULTRA 1.0 · Incomplete team. Check the following partial drafts independently. Do not claim verification."
        }
        val priorities = findings.takeIf { it.isNotBlank() }?.let { "\n$it" }.orEmpty().take(maxCharacters / 4).dropLastWhile { it.isHighSurrogate() }
        val labels = steps.map { "\n" + it.id + " · " + it.status + "\n" }
        val room = (maxCharacters - header.length - priorities.length - labels.sumOf { it.length }).coerceAtLeast(0)
        var remaining = room
        var count = steps.count { it.output.isNotEmpty() }
        return buildString {
            append(header)
            append(priorities)
            steps.forEachIndexed { index, step ->
                append(labels[index])
                if (step.output.isNotEmpty()) {
                    val allowance = remaining / count--
                    val text = if (step.output.length <= allowance) {
                        step.output
                    } else {
                        val cut = (allowance - 1).coerceAtLeast(0)
                        step.output.take(cut).dropLastWhile { it.isHighSurrogate() } + "…".take(allowance)
                    }
                    append(text)
                    remaining -= text.length
                }
            }
        }.take(maxCharacters)
    }
}
