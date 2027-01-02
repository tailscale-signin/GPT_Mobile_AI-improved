package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Answer truth, request coverage and engineering acceptance are independent dimensions. */
internal object GitHubRequestCompletion {
    private val question = Regex("(?i)^(?:please\\s+)?(?:what|where|which|who|why|how|when|is|are|does|do|can|could|would|should|will|has|have|explain|describe|show|list|summarize|compare|review|assess|evaluate|diagnose|inspect|examine|analy[sz]e|find|read|look\\s+at|tell\\s+me)\\b")
    private const val ACTION = "(?:add|implement|fix|patch|refactor|repair|rebuild|redesign|rewrite|upgrade|build|create|make|merge|publish|push|commit|delete|remove|change|update|run|test|deploy|install|cancel|rerun|continue|resume|apply|close|reopen)"
    private const val POLITE = "(?:please\\s+)?(?:(?:can|could|would|will)\\s+you\\s+(?:please\\s+)?)?"
    private val advisoryReview = Regex("(?i)^${POLITE}make\\s+(?:a|an)\\s+(?:(?:exhaustive|thorough|comprehensive|full|detailed)\\s+){0,2}review(?=$|[.!?,;:]|\\s+(?:of|on|about|for|based|compared|and|then|also)\\b)(?:\\s+of\\b)?")
    private val mutation = Regex("(?im)^(?:\\s*[-*\\d.)]+\\s*)?(?:(?:and|then|also|now|next|additionally)[, ]+)?$POLITE$ACTION\\b")
    private val inspection = Regex("(?i)^$POLITE(?:review|inspect|examine|analy[sz]e|find|read|check|look at|compare|investigate|explain|describe|summarize|list|show)\\b")
    private val knowledge = Regex("(?i)^$POLITE(?:explain|describe|show(?: me)?)\\s+(?:how|why|what|whether)\\b")
    private val compoundMutation = Regex("(?i)(?:\\band(?:\\s+then)?|\\bthen|\\balso|\\bafterwards|,)\\s+$POLITE$ACTION\\b")
    private val conditionalMutation = Regex("(?i)\\b(?:if not|if needed|if necessary|if so|when ready)\\s*,?\\s+$POLITE$ACTION\\b")
    private val repositoryInspection = Regex("(?i)^$POLITE(?:inspect|examine|review|read|look at)\\s+(?:(?:the|this|our|my|selected|current)\\s+)+(?:repo(?:sitory)?|codebase|branch|pull request)\\b")
    private val repositorySubject = Regex("(?i)\\b(?:repo(?:sitory)?|repositories|codebase|branches|branch|pull requests?|ci|workflows?|tests?|build|files?|features?|bugs?|fixes|patch(?:es)?|implementation|commits?)\\b|\\b[A-Za-z0-9_.-]+\\.(?:kt|java|md|py|js|ts|tsx|yml|yaml|json|xml)\\b")
    private val sessionReviewIntent = Regex("(?i)\\b(?:review|audit|diagnose|investigate|inspect|analy[sz]e|analysis|examine|summarize|read)\\b")
    private val sessionReviewSource = Regex("(?i)\\b(?:sessions?|captures?|diagnostic exports?|(?:this|current|github)\\s+interactions?|(?:app|diagnostic|saved|retained|attached|this|these)\\s+(?:logs?|traces?))\\b")

    /** Shared routing view; the original request remains unchanged in the acceptance contract. */
    fun intentText(task: String): String {
        val request = GitHubTaskContinuity.request(task)
        // A recognized interface question must retain its modality. Stripping
        // "can you" first turns a capability inquiry into an execution command.
        if (GitHubCapabilityRequest.from(request) != null) return request
        return GitHubRequestMaterial.project(request).intent
            .lineSequence().filterNot(GitHubIntegrationTestMode::metadataLine).joinToString("\n")
            .replaceFirst(Regex("(?i)^(?:please[, ]+|i (?:want|need|would like) you to |can you |could you )+"), "").trim()
            .let(::reviewIntent)
    }

    // Normalize only a bounded review noun phrase. "Make changes", "make a
    // review commit" and subsequent explicit actions retain execution intent.
    private fun reviewIntent(clause: String): String = clause.replaceFirst(advisoryReview, "review")

    /** A design request creates a concept, not a change. It needs neither execution authority nor proof of one. */
    fun requestsExecution(task: String): Boolean = !GitHubDesignRequest.matches(task) && requestsAction(intentText(task))

    /** Verifying implemented coverage is a source review; a written plan alone remains advisory. */
    fun implementationCoverageReview(task: String): Boolean {
        val request = intentText(task)
        if (requestsAction(request) || Regex("(?i)\\b(?:written|proposed)\\s+(?:plan|design|proposal)|\\b(?:wording|grammar)\\b").containsMatchIn(request)) return false
        return Regex("(?i)\\b(?:implemented changes|changes (?:were|are|have been|actually) implemented|implementation (?:coverage|completeness)|whether.{0,60}implemented|(?:verify|check|assess|review).{0,60}(?:implemented|implementation coverage))\\b").containsMatchIn(request)
    }

    private fun requestsAction(request: String): Boolean = request.split(Regex("(?<=[.!?;])\\s+|\\r?\\n")).any { clause ->
        val text = reviewIntent(clause.trim())
        mutation.containsMatchIn(text) ||
            !knowledge.containsMatchIn(text) &&
            (inspection.containsMatchIn(text) && compoundMutation.containsMatchIn(text) || conditionalMutation.containsMatchIn(text))
    }

    /** Only explicit work on repository subjects requires tool evidence before review. */
    fun requiresRepositoryEvidence(task: String): Boolean {
        val request = intentText(task)
        if (GitHubDesignRequest.matchesIntent(request)) return false
        if (GitHubRepositoryLifecycle.intent(request) != null || GitHubIssueRemediation.requested(request) || implementationCoverageReview(task) || GitHubReviewComparison.latestPullRequested(task)) return true
        return repositoryInspection.containsMatchIn(request) || requestsAction(request) && repositorySubject.containsMatchIn(request)
    }

    fun informational(task: String): Boolean {
        val request = intentText(task)
        if (GitHubIssueRemediation.requested(request)) return false
        return !requestsAction(request) &&
            (
                GitHubStatusRequest.matches(request) ||
                    GitHubReviewComparison.latestPullRequested(task) ||
                    implementationCoverageReview(task) ||
                    Regex("(?i)^(?:please\\s+)?(?:review|audit|inspect|investigate|diagnose|analy[sz]e|summari[sz]e)\\b").containsMatchIn(request) ||
                    !GitHubTaskCoverage.matches(request) &&
                    (question.containsMatchIn(request) || Regex("(?i)^(?:give|provide|offer|perform|conduct) (?:me |a |an |the )*(?:full |detailed |in-depth )*(?:analysis|review|explanation|solutions|recommendations|report)\\b").containsMatchIn(request))
                )
    }

    fun interactionReview(task: String): Boolean = sessionReview(intentText(task))

    private fun sessionReview(request: String): Boolean = sessionReviewIntent.containsMatchIn(request) && sessionReviewSource.containsMatchIn(request)

    /** A saved-session review may ask for current mutable facts alongside historical findings. */
    fun requiresLiveSessionReviewRefresh(task: String): Boolean {
        val request = intentText(task)
        val asksForCurrent = Regex("(?i)\\b(?:current|latest|live|refresh|right now|today)\\b").containsMatchIn(request)
        val namesMutableGitHubFacts = Regex("(?i)\\b(?:pull requests?|prs?|workflows?|ci|checks?|conclusions?|status|state)\\b").containsMatchIn(request)
        return informational(task) && sessionReview(request) && asksForCurrent && namesMutableGitHubFacts
    }

    fun requirements(task: String): List<String> = requirements(task, null)

    fun requirements(task: String, issueWork: GitHubIssueRemediation.Context?, semantic: JsonObject? = null): List<String> {
        if (GitHubStatusRequest.matches(task)) {
            return GitHubStatusRequest.requirements(task)
        }
        val lines = GitHubRequestMaterial.project(GitHubTaskContinuity.request(task)).lines.filterNot(GitHubIntegrationTestMode::metadataLine)
        val header = lines.indexOfFirst { sectionTitle(it) == "acceptance criteria" }
        val criteria = if (header < 0 || !GitHubTestChecklist.integration(task)) {
            emptyList()
        } else {
            val body = lines.drop(header + 1)
            val detailsStart = body.indexOfFirst { sectionTitle(it) == "request details" || it.startsWith("[github-workflow-preset:") }
            val criteriaLines = if (detailsStart < 0) body else body.take(detailsStart)
            val additions = if (detailsStart < 0) emptyList() else body.drop(detailsStart + 1)
            val bullets = criteriaLines.filter { it.startsWith("- ") }
            if (bullets.isEmpty()) {
                emptyList()
            } else {
                val details = additions.filter {
                    it.isNotBlank() && sectionTitle(it) == null && !it.startsWith("Budget:") && !it.startsWith("[github-workflow-preset:")
                }
                (bullets + details).map(GitHubRequestMaterial::item).filter(String::isNotBlank).distinct()
            }
        }
        val requestedLines = criteria.ifEmpty {
            lines
                .filter { it.isNotBlank() && sectionTitle(it) == null && !it.startsWith("Budget:") && !it.startsWith("[github-workflow-preset:") }
                .map(GitHubRequestMaterial::item).toList().ifEmpty { listOf("Requested answer") }
        }
        val requested = if (informational(task) || GitHubTestChecklist.integration(task)) requestedLines else requestedLines.flatMap(GitHubAcceptanceContract::split).distinct()
        // Reviews have two distinct evidence obligations: findings must cite retained
        // observations, while recommendations must be explicitly marked as inference.
        val refined = GitHubAcceptanceContract.applySemanticSteps(task, requested, semantic)
        return if (informational(task) && sessionReview(intentText(task)) && requested.none { it.startsWith("Evidence-backed findings", true) }) {
            refined + listOf(
                "Evidence-backed findings link each material observation to its trusted receipt and preserve its observation time",
                "Recommendations are clearly labeled and distinguish evidence from inference"
            )
        } else {
            refined + GitHubIssueRemediation.requirements(intentText(task), issueWork)
        }
    }
    private val sectionHeading = Regex("""(?i)^(?:#{1,6}\s+)?(?:\*\*|__)?(acceptance criteria|request details):?(?:\*\*|__)?:?$""")
    internal fun sectionTitle(line: String): String? = sectionHeading.matchEntire(line)?.groupValues?.get(1)?.lowercase(java.util.Locale.ROOT)

    fun id(requirement: String): String = GitHubEvidenceBook.digest(requirement).take(24)

    private fun latestAttempts(receipts: Map<String, JsonObject>): Map<Long, Int> = buildMap {
        fun observe(data: JsonObject) {
            val run = ((data["run_id"] ?: data["id"]?.takeIf { data.containsKey("run_attempt") }) as? JsonPrimitive)
                ?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 } ?: return
            val attempt = listOf("run_attempt", "expected_run_attempt").mapNotNull {
                (data[it] as? JsonPrimitive)?.takeUnless { value -> value.isString }?.intOrNull?.takeIf { value -> value > 0 }
            }.maxOrNull() ?: return
            put(run, maxOf(get(run) ?: 0, attempt))
        }
        // Inspect every trusted observation, including accepted reruns, rather than
        // letting an answer select only the receipts from a superseded success.
        receipts.values.filter { it["trusted"] == JsonPrimitive(true) && it["success"] == JsonPrimitive(true) && (it["tool"] as? JsonPrimitive)?.contentOrNull?.substringBefore("__") == "github_ci" }.forEach { receipt ->
            val result = receipt["result"] as? JsonObject ?: return@forEach
            val data = (result["data"] as? JsonObject) ?: result
            // Canonical inventory metadata can retain newer run selectors even
            // when the visible result was truncated. Use it to invalidate old
            // proof, never to certify a successful job inventory.
            for (observation in listOfNotNull(data, GitHubInventoryObservation.planningRoot(receipt)).distinct()) {
                observe(observation)
                (observation["workflow_runs"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach(::observe)
            }
        }
    }

    internal data class Assessment(val state: GitHubAcceptanceLedger.State, val reason: String)

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

    internal fun engineeringAcceptance(acceptance: JsonObject, receipts: Map<String, JsonObject>, expectedRepository: String? = null, requireLatestHead: Boolean = true, expectedHeadSha: String? = null): Assessment {
        fun selected(key: String) = (acceptance[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.let(receipts::get) }
        fun root(receipt: JsonObject): JsonObject? = (receipt["result"] as? JsonObject)?.let { (it["data"] as? JsonObject) ?: it }
        fun eligible(receipt: JsonObject) = receipt["trusted"] == JsonPrimitive(true) &&
            receipt["verification_eligible"] != JsonPrimitive(false) &&
            receipt["success"] == JsonPrimitive(true) &&
            receipt["repository_role"] != JsonPrimitive("READ_SOURCE") &&
            !GitHubEvidenceOrigin.unsettled(receipt, root(receipt)) &&
            (expectedRepository == null || receipt.text("repository").equals(expectedRepository, true))
        // A successful tool invocation named "commit" can still be a staged
        // proposal, an approval wait, or an unresolved mutation. Require the
        // same native publication proof used by the remediation and reserve paths.
        val implementations = selected("implementation_receipts").filter { receipt ->
            eligible(receipt) && GitHubIssueRemediation.publishedRevision(receipt) != null
        }
        if (implementations.isEmpty()) return Assessment(GitHubAcceptanceLedger.State.NOT_TESTED, "No authorized published implementation receipt is linked to this requirement")
        val assessments = implementations.map implementation@{ implementation ->
            // Never borrow test or supersession observations from another task or repository.
            // Legacy receipts with both scope fields absent remain comparable only to each other.
            fun sameScope(receipt: JsonObject): Boolean =
                receipt["binding"] == implementation["binding"] &&
                    receipt.text("tool").substringAfter("__", "") == implementation.text("tool").substringAfter("__", "") &&
                    receipt.text("repository").equals(implementation.text("repository"), true)
            fun sameCiRoute(receipt: JsonObject): Boolean =
                sameScope(receipt) && receipt.text("tool").substringBefore("__") == "github_ci"
            val latestHead = receipts.values.lastOrNull {
                eligible(it) &&
                    sameScope(it) &&
                    it["head_observation"] == JsonPrimitive(true) &&
                    it.text("source_head_sha").matches(Regex("[a-fA-F0-9]{40}"))
            }?.get("source_head_sha")
            // Completed issue work records the tested fix revision independently.
            val requiredHead = expectedHeadSha?.let(::JsonPrimitive) ?: latestHead
            if (requireLatestHead && requiredHead != null && requiredHead != implementation["source_head_sha"]) {
                return@implementation Assessment(GitHubAcceptanceLedger.State.BLOCKED, "Implementation or test evidence belongs to a superseded repository revision")
            }
            fun matching(test: JsonObject): Boolean = eligible(test) &&
                sameCiRoute(test) &&
                (test["arguments"] as? JsonObject)?.text("action") == "jobs" &&
                root(test)?.get("head_sha") == implementation["source_head_sha"]
            val selectedPages = selected("test_receipts").filter(::matching)
            val runs = selectedPages.groupBy { Triple(it.text("tool"), root(it)?.get("run_id"), root(it)?.get("run_attempt")) }
            if (runs.isEmpty()) return@implementation Assessment(GitHubAcceptanceLedger.State.NOT_TESTED, "No test jobs are linked to the published implementation revision")
            val runStates = runs.map run@{ (identity, _) ->
                val (route, runId, runAttempt) = identity
                val run = (runId as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }
                val attempt = (runAttempt as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                val attempts = latestAttempts(receipts.filterValues { eligible(it) && sameCiRoute(it) && it.text("tool") == route })
                if (run == null || attempt == null || attempt <= 0 || attempt != attempts[run]) {
                    return@run Assessment(GitHubAcceptanceLedger.State.BLOCKED, "A newer workflow attempt exists or the selected attempt is not identified")
                }
                // A selected old page cannot hide a subsequently observed failure in
                // the same run/attempt. The latest observation of every page wins.
                val pages = receipts.values.filter { matching(it) && it.text("tool") == route && root(it)?.get("run_id") == runId && root(it)?.get("run_attempt") == runAttempt }
                val jobs = GitHubWorkflowJobEvidence.completeReceipts(pages)
                    ?: return@run Assessment(GitHubAcceptanceLedger.State.BLOCKED, "Workflow job inventory is incomplete; every page is required")
                if (jobs.any { it.text("conclusion") in setOf("failure", "cancelled", "timed_out", "action_required", "startup_failure", "stale") }) {
                    return@run Assessment(GitHubAcceptanceLedger.State.FAIL, "The selected workflow has a failed, cancelled or otherwise unsuccessful job at this revision and attempt")
                }
                val tests = jobs.filter { Regex("(?i)\\b(?:tests?|unit|instrumentation)\\b").containsMatchIn(it.text("name")) }
                if (tests.isEmpty()) return@run Assessment(GitHubAcceptanceLedger.State.NOT_TESTED, "No executed test job was identified in the workflow")
                if (jobs.any { it.text("status") != "completed" || it.text("conclusion") !in setOf("success", "neutral", "skipped") } ||
                    tests.any { it.text("conclusion") != "success" }
                ) {
                    return@run Assessment(GitHubAcceptanceLedger.State.BLOCKED, "Test execution or another workflow job remains incomplete; skipped tests are not passing tests")
                }
                Assessment(GitHubAcceptanceLedger.State.PASS, "Published implementation and successful test jobs at the exact revision and latest attempt")
            }
            runStates.firstOrNull { it.state == GitHubAcceptanceLedger.State.FAIL }
                ?: runStates.firstOrNull { it.state != GitHubAcceptanceLedger.State.PASS }
                ?: runStates.first()
        }
        return assessments.firstOrNull { it.state == GitHubAcceptanceLedger.State.FAIL }
            ?: assessments.firstOrNull { it.state != GitHubAcceptanceLedger.State.PASS }
            ?: assessments.first()
    }

    private val gapReport = Regex("""(?i)^\s*(?:report|state|list|identify|name|describe)\b[^.!?]*\b(?:uncertaint(?:y|ies)|unverified|unresolved|untested|missing|gaps?|limitations?|limits|remaining work|not (?:yet )?(?:measured|verified|tested))\b""")

    /** The requested content is what could not be established, so naming it is the deliverable. */
    internal fun reportsRemainingGaps(requirement: String): Boolean = gapReport.containsMatchIn(requirement)

    fun evaluate(task: String, claims: List<JsonObject>, answer: JsonObject, receipts: Map<String, JsonObject>, now: Long = System.currentTimeMillis(), omittedOptionalClaimIndexes: Set<Int> = emptySet(), issueWork: GitHubIssueRemediation.Context? = null, semantic: JsonObject? = null): JsonObject {
        val informational = informational(task)
        val sessionReview = informational && sessionReview(intentText(task))
        val acceptedClaimStatuses = if (sessionReview) setOf("VERIFIED", "INFERRED", "HISTORICAL") else setOf("VERIFIED", "INFERRED")
        // An explicit unmeasured scope is a limitation, not an unsupported factual
        // claim. It still prevents that requirement from being counted as covered.
        val factualClaims = claims.filterIndexed { index, claim -> index !in omittedOptionalClaimIndexes && !GitHubEvidencePolicy.explicitlyUnmeasured(claim) }
        val verified = factualClaims.isNotEmpty() && factualClaims.all { (it["status"] as? JsonPrimitive)?.contentOrNull in acceptedClaimStatuses }
        val requirements = requirements(task, issueWork, semantic)
        val criteria = GitHubAcceptanceContract.criteria(task, requirements).associateBy { it.id }
        val completedCriteria = mutableSetOf<String>()
        val coverage = (answer["requirement_claims"] as? JsonObject).orEmpty()
        val pendingApprovals = GitHubPendingApproval.snapshot(receipts).isNotEmpty()
        val pendingDecision = receipts.values.any { receipt ->
            receipt["trusted"] == JsonPrimitive(true) &&
                receipt["verification_eligible"] != JsonPrimitive(false) &&
                receipt.text("tool").substringBefore("__") == "github_decide" &&
                receipt.text("error_code") in setOf("GITHUB_DECISION_REQUIRED", "USER_INPUT_REQUIRED")
        }
        val unanswered = pendingApprovals || pendingDecision
        val comparisonMissing = GitHubReviewComparison.incompleteReason(task, receipts)
        val comparisonPrerequisiteMissing = GitHubReviewComparison.comparisonIncompleteReason(task, receipts)
        val unreadReviewRanges by lazy { GitHubReviewComparison.unreadRanges(task, receipts) }
        val taskSourceRequired = GitHubReviewComparison.latestPullRequested(task)
        val taskSource = GitHubReviewComparison.taskSourceBinding(task, receipts)
        val acceptedReceipts = GitHubCriterionAcceptance.scoped(receipts, taskSource)
        fun claimReceiptIds(claim: JsonObject): Set<String> = buildSet {
            (claim["receipt_id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)?.let(::add)
            (claim["sources"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().forEach { source ->
                (source["receipt_id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)?.let(::add)
            }
        }

        // Never drop a malformed index silently and use the remaining subset
        // as if it covered the complete finding.
        fun mappedClaims(key: String): List<JsonObject>? {
            val references = coverage[key] as? JsonArray ?: return null
            return references.map { reference ->
                val index = (reference as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
                claims.getOrNull(index) ?: return null
            }
        }
        val issueResults = issueWork?.let { context ->
            context.groups.associate { group ->
                val requirement = GitHubIssueRemediation.requirement(group, context)
                val key = id(requirement)
                val selected = mappedClaims(key).orEmpty()
                val accepted = (answer["acceptance"] as? JsonObject)?.get(key) as? JsonObject
                requirement to GitHubIssueRemediation.assess(
                    group,
                    context,
                    accepted,
                    selected.flatMapTo(linkedSetOf(), ::claimReceiptIds),
                    selected.isNotEmpty() && selected.all { it.text("status") in acceptedClaimStatuses },
                    receipts,
                    now
                )
            }
        }.orEmpty()
        val rows = requirements.map { requirement ->
            val criterion = criteria.getValue(id(requirement))
            if (requirement == GitHubIssueRemediation.INVENTORY_REQUIREMENT && GitHubIssueRemediation.requested(task)) {
                return@map GitHubIssueRemediation.inventory(issueWork)
            }
            issueResults[requirement]?.let { return@map it }
            val mapped = mappedClaims(criterion.id)
            val validMapping = criterion.id !in coverage || mapped != null
            val selectedClaims = when {
                criterion.id in coverage -> mapped.orEmpty()
                requirement.startsWith("Evidence-backed findings", true) -> claims.filter { it["kind"] in setOf(JsonPrimitive("fact"), JsonPrimitive("excerpt"), JsonPrimitive("inferred"), JsonPrimitive("calculation")) }
                requirement.startsWith("Recommendations are clearly labeled", true) -> claims.filter { it["kind"] == JsonPrimitive("recommendation") }
                sessionReview && requirement == requirements.first() -> claims
                requirements.size == 1 -> claims
                else -> emptyList()
            }
            val acceptance = if (informational) null else (answer["acceptance"] as? JsonObject)?.get(id(requirement)) as? JsonObject
            val citedReceiptIds = selectedClaims.flatMapTo(linkedSetOf(), ::claimReceiptIds)
            val acceptanceReceiptIds = acceptance?.let { mapping ->
                listOf("implementation_receipts", "test_receipts", "operation_receipts", "verification_receipts")
                    .flatMap { key -> (mapping[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } }
                    .toSet()
            }.orEmpty()
            val allLinkedReceiptIds = citedReceiptIds + acceptanceReceiptIds
            val linkedReceiptIds = allLinkedReceiptIds.filterTo(linkedSetOf()) { receiptId ->
                acceptedReceipts[receiptId]?.let {
                    it["trusted"] == JsonPrimitive(true) &&
                        it["success"] == JsonPrimitive(true) &&
                        it["verification_eligible"] != JsonPrimitive(false) &&
                        GitHubExecutionLedger.receiptState(it) != GitHubExecutionLedger.ReceiptState.UNKNOWN_OUTCOME
                } == true
            }
            val missingReceiptIds = allLinkedReceiptIds - linkedReceiptIds
            // "Report validation observed and remaining uncertainty" asks for the gap itself. An answer that
            // names the gap beside a verified observation has delivered it. Unread source that the app can
            // still read is unfinished work, not a gap.
            val unreadRanges = if (informational && reportsRemainingGaps(requirement)) unreadReviewRanges else 0
            val namesRequestedGap = informational &&
                unreadRanges == 0 &&
                reportsRemainingGaps(requirement) &&
                selectedClaims.any(GitHubEvidencePolicy::explicitlyUnmeasured) &&
                selectedClaims.any { it.text("status") in acceptedClaimStatuses }
            val claimsCovered = selectedClaims.isNotEmpty() &&
                selectedClaims.all { it.text("status") in acceptedClaimStatuses || namesRequestedGap && GitHubEvidencePolicy.explicitlyUnmeasured(it) }
            val recommendationRequirement = requirement.startsWith("Recommendations are clearly labeled", true)
            val recommendationClaimed = selectedClaims.any { it["kind"] == JsonPrimitive("recommendation") && it["status"] == JsonPrimitive("INFERRED") }
            val covered = claimsCovered && missingReceiptIds.isEmpty() && (!sessionReview || linkedReceiptIds.isNotEmpty()) && (!recommendationRequirement || recommendationClaimed)
            var acceptanceBranch = "ACCEPTANCE_MAPPING_REQUIRED"
            val issueAssessment = GitHubIssueRemediation.obligationAssessment(requirement, task, issueWork, issueResults, citedReceiptIds, receipts)
            val sourceInspection = criterion.producer == GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION
            val reviewEvidenceRequired = informational &&
                (sourceInspection || implementationCoverageReview(requirement) || GitHubReviewComparison.matches(task)) &&
                criterion.producer in setOf(
                    GitHubAcceptanceContract.Producer.COMPARISON_OBSERVATION,
                    GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION,
                    GitHubAcceptanceContract.Producer.DEFECT_ANALYSIS,
                    GitHubAcceptanceContract.Producer.DIFF_REVIEW
                )
            val proof = if (informational || issueAssessment != null) JsonArray(emptyList()) else GitHubCriterionAcceptance.subordinateProof(criterion, acceptance, linkedReceiptIds, receipts, now, taskSource)
            val criterionAssessment = if (informational && !reviewEvidenceRequired) null else GitHubCriterionAcceptance.evaluate(criterion, acceptance, linkedReceiptIds, receipts, now, taskSource)
            val proofAssessment = proof.takeIf { it.isNotEmpty() }?.let { rows ->
                val obligations = rows.filterIsInstance<JsonObject>()
                // A failed validation remains a failure at its parent criterion.
                // Unfinished sibling proof must not erase that observed outcome.
                val missing = obligations.firstOrNull { it["acceptance_state"] == JsonPrimitive("FAIL") }
                    ?: obligations.firstOrNull { it["acceptance_state"] != JsonPrimitive("PASS") }
                if (missing == null) {
                    Assessment(GitHubAcceptanceLedger.State.PASS, "Every subordinate proof is verified under the complete original criterion")
                } else {
                    val state = GitHubAcceptanceLedger.State.entries.firstOrNull { it.name == missing.text("acceptance_state") } ?: GitHubAcceptanceLedger.State.NOT_TESTED
                    Assessment(state, missing.text("acceptance"))
                }
            }
            val assessment = criterionAssessment?.takeIf { it.state != GitHubAcceptanceLedger.State.PASS }?.also { acceptanceBranch = "CRITERION_SPECIFIC_ACCEPTANCE" }
                ?: proofAssessment?.also { acceptanceBranch = "SUBORDINATE_PROOF_ACCEPTANCE" } ?: criterionAssessment?.also { acceptanceBranch = "CRITERION_SPECIFIC_ACCEPTANCE" } ?: issueAssessment?.also { acceptanceBranch = "OPERATION_ACCEPTANCE" } ?: acceptance?.let {
                GitHubOperationAcceptance.evaluate(requirement, it, acceptedReceipts, now)?.let { operation ->
                    if (operation.state == GitHubAcceptanceLedger.State.PASS && GitHubRepositoryLifecycle.intent(requirement) != null && GitHubRepositoryAcceptance.requiresAdditionalEvidence(requirement)) {
                        acceptanceBranch = "REVISION_TEST_ACCEPTANCE"
                        engineeringAcceptance(it, acceptedReceipts, operation.repository)
                    } else {
                        acceptanceBranch = "OPERATION_ACCEPTANCE"
                        Assessment(operation.state, operation.reason)
                    }
                }
                    ?: if (criterion.producer.predicate != null) {
                        acceptanceBranch = "REVISION_TEST_ACCEPTANCE"
                        engineeringAcceptance(it, acceptedReceipts, expectedRepository = taskSource?.text("repository"), expectedHeadSha = taskSource?.text("head_sha"))
                    } else {
                        null
                    }
            }
            val implementedAndTested = assessment?.state == GitHubAcceptanceLedger.State.PASS
            // A complete comparison can be linked to a claim list that still contains an
            // explicit limitation. Repair the mapping without accepting the limitation as proof.
            val remapComparison = reviewEvidenceRequired &&
                criterion.producer == GitHubAcceptanceContract.Producer.COMPARISON_OBSERVATION &&
                implementedAndTested &&
                !claimsCovered &&
                missingReceiptIds.isEmpty() &&
                selectedClaims.any(GitHubEvidencePolicy::explicitlyUnmeasured) &&
                selectedClaims.all { it.text("status") in acceptedClaimStatuses || GitHubEvidencePolicy.explicitlyUnmeasured(it) }
            val reviewBlocker = if (taskSourceRequired && taskSource == null) {
                "The accepted latest-PR source is unresolved or invalidated; source and implementation evidence cannot fall back to the saved workspace revision"
            } else {
                (if (GitHubReviewComparison.comparisonOnly(requirement)) comparisonPrerequisiteMissing else comparisonMissing)
                    ?.takeIf { GitHubReviewComparison.requiresComparison(requirement) }
            }
            // A pending write still fences the whole task. It cannot erase independently
            // proven read-only work, or authorize a dependent operation or report.
            val independentObservation = criterion.producer in setOf(
                GitHubAcceptanceContract.Producer.COMPARISON_OBSERVATION,
                GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION
            )
            val decisionBlocksCriterion = unanswered && !independentObservation
            val pendingDependencies = criterion.dependencies.filter { it !in completedCriteria }
            val passed = covered && !decisionBlocksCriterion && reviewBlocker == null && pendingDependencies.isEmpty() && (informational && !reviewEvidenceRequired || implementedAndTested)
            if (passed) completedCriteria += criterion.id
            val state = when {
                passed -> GitHubAcceptanceLedger.State.PASS
                assessment?.state == GitHubAcceptanceLedger.State.FAIL -> GitHubAcceptanceLedger.State.FAIL
                decisionBlocksCriterion || reviewBlocker != null || pendingDependencies.isNotEmpty() -> GitHubAcceptanceLedger.State.BLOCKED
                informational -> if (receipts.isEmpty() || selectedClaims.isEmpty() && allLinkedReceiptIds.isEmpty()) GitHubAcceptanceLedger.State.NOT_TESTED else GitHubAcceptanceLedger.State.BLOCKED
                assessment?.state == GitHubAcceptanceLedger.State.PASS -> GitHubAcceptanceLedger.State.BLOCKED
                else -> assessment?.state ?: GitHubAcceptanceLedger.State.NOT_TESTED
            }
            buildJsonObject {
                put("id", id(requirement))
                put("requirement", requirement)
                put("criterion_contract", criterion.json())
                if (proof.isNotEmpty()) put("proof_obligations", proof)
                taskSource?.let { put("task_source_binding", it) }
                put("pending_dependencies", JsonArray(pendingDependencies.map(::JsonPrimitive)))
                put("receipt_ids", JsonArray(linkedReceiptIds.sorted().map(::JsonPrimitive)))
                put("missing_evidence_ids", JsonArray(missingReceiptIds.sorted().map(::JsonPrimitive)))
                if (sessionReview && linkedReceiptIds.isEmpty()) put("missing_evidence", "No trusted successful source receipt is linked to this finding")
                if (recommendationRequirement && !recommendationClaimed) put("missing_evidence", "A clearly labeled recommendation with verified source receipts is required")
                put(
                    "status",
                    when (state) {
                        GitHubAcceptanceLedger.State.PASS -> "PASSED"
                        GitHubAcceptanceLedger.State.FAIL -> "FAILED"
                        GitHubAcceptanceLedger.State.BLOCKED -> "BLOCKED"
                        GitHubAcceptanceLedger.State.NOT_TESTED -> if (receipts.isEmpty()) "PENDING" else "UNTESTED"
                    }
                )
                put("acceptance_state", state.name)
                put("acceptance_evaluator_branch", if (informational && !reviewEvidenceRequired) "INFORMATIONAL_CLAIMS" else acceptanceBranch)
                put("eligible_receipt_count", linkedReceiptIds.size)
                put("excluded_receipt_count", missingReceiptIds.size)
                put("receipt_count_scope", "LINKED_CRITERION_EVIDENCE")
                put(
                    "receipt_exclusion_reasons",
                    JsonArray(
                        missingReceiptIds.map { receiptId ->
                            when {
                                receipts[receiptId] == null -> "MISSING_IDENTITY"
                                receipts[receiptId]?.get("trusted") != JsonPrimitive(true) || receipts[receiptId]?.get("verification_eligible") == JsonPrimitive(false) -> "UNVERIFIED"
                                receipts[receiptId]?.get("success") != JsonPrimitive(true) -> "NOT_SUCCESSFUL"
                                else -> "UNVERIFIED"
                            }
                        }.distinct().sorted().map(::JsonPrimitive)
                    )
                )
                if (!passed) {
                    put(
                        "acceptance_mismatch",
                        when {
                            decisionBlocksCriterion -> "UNRESOLVED_USER_DECISION"
                            reviewBlocker != null -> "COMPARISON_REQUIRED"
                            proofAssessment?.state != null && proofAssessment.state != GitHubAcceptanceLedger.State.PASS -> "SUBORDINATE_PROOF_REQUIRED"
                            pendingDependencies.isNotEmpty() -> "DEPENDENCIES_INCOMPLETE"
                            selectedClaims.isEmpty() -> "NO_MATCHING_CLAIMS"
                            missingReceiptIds.isNotEmpty() -> "LINKED_RECEIPT_INELIGIBLE"
                            informational && receipts.isEmpty() -> "ACCEPTANCE_EVIDENCE_MISSING"
                            remapComparison -> "ACCEPTANCE_MAPPING_REQUIRED"
                            !claimsCovered -> "UNSUPPORTED_CLAIMS"
                            reviewEvidenceRequired && !implementedAndTested -> "PINNED_SOURCE_ASSESSMENT_REQUIRED"
                            !covered -> "ACCEPTANCE_EVIDENCE_MISSING"
                            !informational && acceptance == null -> "ACCEPTANCE_MAPPING_REQUIRED"
                            !informational && !implementedAndTested -> "NO_EXECUTION_PROOF"
                            else -> "ACCEPTANCE_EVIDENCE_MISSING"
                        }
                    )
                }
                put(
                    "acceptance",
                    if (decisionBlocksCriterion) {
                        "A user decision remains unresolved"
                    } else if (reviewBlocker != null) {
                        reviewBlocker
                    } else if (pendingDependencies.isNotEmpty()) {
                        "Earlier required deliverables remain unverified: ${pendingDependencies.joinToString(", ")}"
                    } else if (!validMapping) {
                        "Link this criterion to valid checked claim indexes. A missing claim cannot be silently discarded."
                    } else if (missingReceiptIds.isNotEmpty() && (implementedAndTested || informational)) {
                        "One or more linked observations are missing, unresolved or outside the accepted task. Verify those references before completing this criterion."
                    } else if (remapComparison) {
                        "Link the checked base, head and changed files to this criterion. Keep unmeasured findings separate and verify them against source lines."
                    } else if (reviewEvidenceRequired && implementedAndTested && !covered) {
                        "Check every claim linked to this requirement against its source observations before marking it complete."
                    } else if (reviewEvidenceRequired && assessment != null) {
                        assessment.reason
                    } else if (informational && passed) {
                        if (linkedReceiptIds.isEmpty()) "Verified answer coverage" else "Receipt-supported answer coverage"
                    } else if (informational) {
                        when {
                            receipts.isEmpty() -> "No repository observations were collected for this answer. Use an authorized source read for the request, then verify its claims; the answer and task remain unverified."
                            selectedClaims.isEmpty() -> "Link this requirement to a checked claim from the retained observations"
                            !claimsCovered && unreadRanges > 0 -> "$unreadRanges changed line ranges have not been read yet. Continue reads the next ones"
                            !claimsCovered -> "Check the claims mapped to this requirement against their cited observations"
                            recommendationRequirement && !recommendationClaimed -> "Link a labeled recommendation to verified source observations"
                            else -> "Link this finding to a trusted successful source observation"
                        }
                    } else if (!covered && implementedAndTested) {
                        "Matching test evidence is present, but answer coverage for this requirement remains unverified"
                    } else {
                        assessment?.reason ?: "Requires explicit acceptance evidence for this requirement"
                    }
                )
                acceptance?.get("implementation_receipts")?.let { put("implementation_receipts", it) }
                acceptance?.get("test_receipts")?.let { put("test_receipts", it) }
                acceptance?.get("operation_receipts")?.let { put("operation_receipts", it) }
                acceptance?.get("verification_receipts")?.let { put("verification_receipts", it) }
            }
        }
        val complete = !unanswered && rows.isNotEmpty() && rows.all { it["status"] == JsonPrimitive("PASSED") }
        return buildJsonObject {
            put("acceptance_contract", GitHubAcceptanceContract.json(task, requirements))
            put("task_kind", if (informational) "READ_ONLY" else "GENERAL")
            put("answer_verified", verified)
            put("completion_verified", complete)
            put("task_outcome", if (complete) "COMPLETED" else "PARTIAL")
            issueWork?.let { put("issue_cohort", it.cohort) }
            put("requirements", JsonArray(rows))
            put("remaining_requirements", JsonArray(rows.filter { it["status"] != JsonPrimitive("PASSED") }))
            put("completion_scope", if (informational) "Answer coverage" else "Operation-specific remote state or implementation and revision-bound test evidence, as required by the request")
        }
    }
}
