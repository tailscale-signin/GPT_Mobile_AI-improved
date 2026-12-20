package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Read, review and delivery obligations cannot borrow unrelated commit or test receipts. */
internal object GitHubCriterionAcceptance {
    /** The review prerequisite uses the same source proof as explicit inspection criteria. */
    fun observedSourcePaths(receipt: JsonObject): Set<String> = sourceObservations(receipt).mapTo(linkedSetOf()) { it.path }

    /** Index once per observation. A sibling's file cannot count as an attempt on a named path. */
    fun sourceSelector(requirement: String): (String) -> Boolean {
        val paths = explicitPath.findAll(requirement).map { it.value }.toSet()
        val instructions = instructionRequest.containsMatchIn(requirement)
        val tests = testRequest.containsMatchIn(requirement)
        return { path ->
            paths.any { matchesPath(it, path) } ||
                instructions &&
                instructionPath(path) ||
                tests &&
                testPath.containsMatchIn(path) ||
                paths.isEmpty() &&
                !instructions &&
                !tests
        }
    }

    private fun matchesPath(requested: String, actual: String) = actual == requested || '/' !in requested && actual.substringAfterLast('/') == requested

    data class ObservedRange(val path: String, val start: Int, val end: Int)

    fun observedSourceRanges(receipt: JsonObject): List<ObservedRange> = sourceObservations(receipt).map { ObservedRange(it.path, it.start, it.end) }

    /** A pinned target is also bound to the connection that resolved it. Never
     * let a complete set of foreign receipts substitute for the accepted task. */
    fun scoped(receipts: Map<String, JsonObject>, source: JsonObject?): Map<String, JsonObject> {
        if (source == null) return receipts
        val connection = (source["tool_connection"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
        if (source.text("binding").isBlank() ||
            source.text("repository").isBlank() ||
            "tool_connection" in source &&
            connection == null ||
            !sha.matches(source.text("head_sha"))
        ) {
            return emptyMap()
        }
        return receipts.filterValues {
            it["repository"] == source["repository"] &&
                it["binding"] == source["binding"] &&
                it["repository_role"] != JsonPrimitive("READ_SOURCE") &&
                it.text("tool").substringAfter("__", "") == connection.orEmpty()
        }
    }

    fun evaluate(
        criterion: GitHubAcceptanceContract.Criterion,
        acceptance: JsonObject?,
        linkedIds: Set<String>,
        receipts: Map<String, JsonObject>,
        now: Long,
        sourceBinding: JsonObject? = null
    ): GitHubRequestCompletion.Assessment? {
        val scopedReceipts = scoped(receipts, sourceBinding)
        val linked = linkedIds.mapNotNull(scopedReceipts::get).filter(::eligible)
        val observations = linked.flatMap(::sourceObservations).filter { sourceBinding == null || it.revision == sourceBinding.text("head_sha") }
        return when (criterion.producer) {
            GitHubAcceptanceContract.Producer.COMPARISON_OBSERVATION -> diffReview(linkedIds, scopedReceipts, comparisonOnly = true, expectedHead = sourceBinding?.text("head_sha"))
            GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION -> inspection(criterion, observations)
            GitHubAcceptanceContract.Producer.DEFECT_ANALYSIS ->
                if (observations.any { !instructionPath(it.path) }) passed("The checked finding cites observed source content") else missing("Link the nonempty source windows supporting this correctness finding; an instruction or search inventory alone does not establish a defect")
            GitHubAcceptanceContract.Producer.EVIDENCE_REPORT ->
                if (linked.isNotEmpty()) passed("The report cites checked observations; every earlier deliverable remains a separate acceptance obligation") else missing("Link the exact changes and validation observations, including any stated limitations")
            GitHubAcceptanceContract.Producer.DIFF_REVIEW -> diffReview(linkedIds, scopedReceipts, expectedHead = sourceBinding?.text("head_sha"))
            GitHubAcceptanceContract.Producer.DRAFT_PULL_REQUEST -> draftPullRequest(criterion.text, acceptance, scopedReceipts, now)
            GitHubAcceptanceContract.Producer.REGRESSION_AND_TESTS -> {
                if (acceptance == null) return null
                val assessment = GitHubRequestCompletion.engineeringAcceptance(acceptance, scopedReceipts, expectedRepository = sourceBinding?.text("repository"), expectedHeadSha = sourceBinding?.text("head_sha"))
                if (assessment.state != GitHubAcceptanceLedger.State.PASS) return assessment
                val implementations = implementations(acceptance, scopedReceipts)
                val changedTests = implementations.flatMap(::changedTestFiles)
                val proven = changedTests.any { change ->
                    observations.any { it.path == change.path && it.blob == change.blob && it.identity.scope == sourceScope(change.receipt, change.revision) } ||
                        (data(change.receipt)["patch_preview"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().any { preview ->
                            preview.text("path") == change.path &&
                                preview.text("expected_blob_sha") == change.previousBlob &&
                                (preview["after"] as? JsonPrimitive)?.let { it.isString && it.content.isNotBlank() } == true &&
                                preview["before"] != preview["after"]
                        }
                }
                if (proven) assessment else missing("Link an added or modified regression in the committed change set and its exact source or retained patch preview at the tested revision; an unchanged test read is not a new regression")
            }
            GitHubAcceptanceContract.Producer.REVISION_AND_TESTS -> {
                if (!Regex("(?i)\\bon a new (?:feature )?branch\\b").containsMatchIn(criterion.text) || acceptance == null) return null
                val assessment = GitHubRequestCompletion.engineeringAcceptance(acceptance, scopedReceipts, expectedRepository = sourceBinding?.text("repository"), expectedHeadSha = sourceBinding?.text("head_sha"))
                if (assessment.state != GitHubAcceptanceLedger.State.PASS) return assessment
                val implementations = implementations(acceptance, scopedReceipts)
                val branches = linked.filter { native(it)?.text("action") == "create_branch" && GitHubEvidenceOrigin.of(it) == "LIVE" }
                val created = implementations.all { implementation ->
                    val branch = data(implementation).text("branch")
                    branch.isNotBlank() &&
                        branches.any { creation ->
                            creation["repository"] == implementation["repository"] &&
                                creation["binding"] == implementation["binding"] &&
                                creation.text("tool").substringAfter("__", "") == implementation.text("tool").substringAfter("__", "") &&
                                creation["shared_result"] != JsonPrimitive(true) &&
                                native(creation)?.text("branch") == branch &&
                                data(creation).text("branch") == branch &&
                                data(creation)["created"] == JsonPrimitive(true) &&
                                data(creation)["receipt_verified"] == JsonPrimitive(true) &&
                                data(creation)["remote_state_verified"] == JsonPrimitive(true)
                        }
                }
                if (created) assessment else missing("Link the verified creation of the feature branch containing this implementation; a commit alone does not prove a new branch was created")
            }
            else -> null
        }
    }

    /** Keep executable proof gaps below their unchanged parent criterion. */
    fun subordinateProof(
        criterion: GitHubAcceptanceContract.Criterion,
        acceptance: JsonObject?,
        linkedIds: Set<String>,
        receipts: Map<String, JsonObject>,
        now: Long,
        sourceBinding: JsonObject? = null
    ): JsonArray {
        if (criterion.proofObligations.isEmpty()) return JsonArray(emptyList())
        val scopedReceipts = scoped(receipts, sourceBinding)
        val support = linkedIds.filterTo(linkedSetOf()) { scopedReceipts[it]?.let(::eligible) == true }
        val completed = mutableSetOf<String>()
        return JsonArray(
            criterion.proofObligations.map { proof ->
                val pending = proof.dependencies.filter { it !in completed }
                val child = GitHubAcceptanceContract.Criterion(proof.text, null, null, proof.producer, emptyList())
                val assessment = (if (proof.phase == "CHANGE" && proof.producer == GitHubAcceptanceContract.Producer.REVISION_AND_TESTS) implementationProof(acceptance, scopedReceipts, sourceBinding) else evaluate(child, acceptance, support, scopedReceipts, now, sourceBinding))
                    ?: if (proof.producer in setOf(GitHubAcceptanceContract.Producer.REVISION_AND_TESTS, GitHubAcceptanceContract.Producer.VALIDATION_JOBS)) {
                        acceptance?.let { GitHubRequestCompletion.engineeringAcceptance(it, scopedReceipts, expectedRepository = sourceBinding?.text("repository"), expectedHeadSha = sourceBinding?.text("head_sha")) }
                    } else {
                        acceptance?.let { GitHubOperationAcceptance.evaluate(proof.text, it, scopedReceipts, now) }
                            ?.let { GitHubRequestCompletion.Assessment(it.state, it.reason) }
                    }
                    ?: missing("Verify the complete accepted clause and its original conditions; a derived proof route cannot authorize or prove the operation")
                val contributing = when (proof.producer) {
                    GitHubAcceptanceContract.Producer.SOURCE_OBSERVATION,
                    GitHubAcceptanceContract.Producer.DEFECT_ANALYSIS -> support.filter { id ->
                        sourceObservations(scopedReceipts.getValue(id)).any { observation ->
                            (sourceBinding == null || sourceBinding.text("head_sha") == observation.revision) &&
                                (proof.producer != GitHubAcceptanceContract.Producer.DEFECT_ANALYSIS || !instructionPath(observation.path))
                        }
                    }
                    GitHubAcceptanceContract.Producer.REVISION_AND_TESTS,
                    GitHubAcceptanceContract.Producer.VALIDATION_JOBS -> {
                        val references = acceptance?.let {
                            ids(it, "implementation_receipts") + if (proof.phase == "CHANGE") emptyList() else ids(it, "test_receipts")
                        }.orEmpty().toSet()
                        support.filter { it in references }
                    }
                    else -> support
                }
                val state = if (pending.isNotEmpty()) GitHubAcceptanceLedger.State.BLOCKED else assessment.state
                if (state == GitHubAcceptanceLedger.State.PASS) completed += proof.id
                JsonObject(
                    proof.json() + buildJsonObject {
                        put("acceptance_state", state.name)
                        put("pending_dependencies", JsonArray(pending.map(::JsonPrimitive)))
                        put("acceptance", if (pending.isEmpty()) assessment.reason else "Verify the preceding subordinate proof before this obligation")
                        put("receipt_ids", JsonArray(contributing.sorted().map(::JsonPrimitive)))
                    }
                )
            }
        )
    }

    private fun implementationProof(acceptance: JsonObject?, receipts: Map<String, JsonObject>, sourceBinding: JsonObject?): GitHubRequestCompletion.Assessment {
        val changes = acceptance?.let { implementations(it, receipts) }.orEmpty().filter {
            GitHubIssueRemediation.publishedRevision(it) != null &&
                (sourceBinding == null || it["source_head_sha"] == sourceBinding["head_sha"] && it["repository"] == sourceBinding["repository"] && it["binding"] == sourceBinding["binding"])
        }
        return if (changes.isEmpty()) missing("Link the verified published implementation at the accepted source revision before checking its tests") else passed("The exact published change is observed; validation remains a separate subordinate proof")
    }

    private fun inspection(criterion: GitHubAcceptanceContract.Criterion, observations: List<SourceObservation>): GitHubRequestCompletion.Assessment {
        val requirement = criterion.text
        if (observations.isEmpty()) return missing("Link nonempty source windows with exact paths, blob identities and the pinned revision")
        // Do not assemble a compound inspection from unrelated tasks, branches
        // or credentials, even when every individual source window is valid.
        val groups = observations.groupBy { it.identity.scope }
        if (groups.size > 1) {
            return groups.values.asSequence().map { inspection(criterion, it) }.firstOrNull { it.state == GitHubAcceptanceLedger.State.PASS }
                ?: missing("Read the required paths and categories together on one repository, connection and pinned revision")
        }
        if (GitHubRequestCompletion.implementationCoverageReview(requirement) && observations.none { !instructionPath(it.path) }) {
            return missing("Link the implementation source supporting this coverage assessment at the pinned revision; repository instructions or workflow inventories alone do not establish implemented behavior")
        }
        if (instructionRequest.containsMatchIn(requirement) && !completeInstructions(observations)) {
            return missing("Read the complete applicable repository instructions; another source file cannot satisfy instruction inspection")
        }
        if (testRequest.containsMatchIn(requirement) && observations.none { testPath.containsMatchIn(it.path) }) {
            return missing("Read the relevant test source as well as the requested instructions")
        }
        val paths = explicitPath.findAll(requirement).map { it.value }.toSet()
        if (paths.any { requested -> observations.none { matchesPath(requested, it.path) } }) {
            return missing("Every explicitly named source path needs its own observed content; unrelated reads cannot satisfy the criterion")
        }
        if (paths.filter(::instructionPath).any { requested ->
                !completeInstructions(observations.filter { matchesPath(requested, it.path) })
            }
        ) {
            return missing("Every explicitly named instruction file needs complete observed source coverage; another instruction file cannot fill a missing window")
        }
        if (criterion.coverage == GitHubAcceptanceContract.Coverage.EXHAUSTIVE) {
            // A named file has a known denominator. An open collection needs an independently
            // established inventory. Neither one complete file nor a list of search hits proves it.
            if (paths.isEmpty() || !closedPathRequest.matches(requirement.trim())) {
                return missing("Establish the complete source inventory at the accepted revision and verify coverage for every member. Observed windows support scoped findings only.")
            }
            if (paths.any { requested ->
                    val matching = observations.filter { matchesPath(requested, it.path) }
                    matching.map { it.identity }.distinct().size != 1 || !completeFile(matching)
                }
            ) {
                return missing("Read every remaining line of each named file at one pinned revision. Preserve already observed ranges.")
            }
        }
        return passed("Observed source content covers the explicitly requested paths and inspection categories")
    }

    private fun draftPullRequest(requirement: String, acceptance: JsonObject?, receipts: Map<String, JsonObject>, now: Long): GitHubRequestCompletion.Assessment {
        if (acceptance == null) return missing("Link the draft pull request operation and its exact-head live readback")
        // Preserve the entire requested suffix. The operation evaluator consumes its
        // complete grammar, so unknown repository/title/branch constraints stay unverified.
        val canonical = requirement.replaceFirst(draftPrefix, "create pull request")
        if (!GitHubOperationAcceptance.supports(canonical)) return missing("The complete draft pull request constraints need explicit operation-specific verification; no requested suffix may be discarded")
        val draftIds = ids(acceptance, "operation_receipts").filter { id ->
            receipts[id]?.let { receipt -> eligible(receipt) && native(receipt)?.let { it.text("action") == "create_pull_request" && it["draft"] == JsonPrimitive(true) } == true } == true
        }
        if (draftIds.isEmpty()) return missing("A created draft pull request receipt is required; a patch or ordinary pull request does not satisfy this deliverable")
        val exact = JsonObject(acceptance + ("operation_receipts" to JsonArray(draftIds.map(::JsonPrimitive))))
        return requireNotNull(GitHubOperationAcceptance.evaluate(canonical, exact, receipts, now)).let { GitHubRequestCompletion.Assessment(it.state, it.reason) }
    }

    private fun diffReview(linkedIds: Set<String>, receipts: Map<String, JsonObject>, comparisonOnly: Boolean = false, expectedHead: String? = null): GitHubRequestCompletion.Assessment {
        fun comparison(row: JsonObject): Boolean {
            val args = native(row) ?: return false
            return args.text("action") in setOf("changed_since", "compare_refs", "get_pull_request_files") ||
                args.text("action") == "pr_context" &&
                args["review_inventory"] == JsonPrimitive(true)
        }
        val coverage = GitHubComparisonCoverage.observe(receipts, ::comparison)
        val head = expectedHead?.takeIf(sha::matches)
            ?: receipts.values.lastOrNull { eligible(it) && it["head_observation"] == JsonPrimitive(true) }?.text("source_head_sha")
        val current = coverage?.receipts?.values?.filter(::comparison).orEmpty()
        return when {
            coverage == null || linkedIds.none { it in coverage.receipts } -> missing("Link the pinned comparison supporting this diff review")
            !coverage.complete -> blocked("Read every remote comparison page and retained fragment before completing the diff review")
            head != null && current.any { data(it).text("head_sha") != head } -> blocked("The diff review belongs to a superseded repository head")
            else -> passed(if (comparisonOnly) "The exact revision pair and complete changed-file inventory are linked; source inspection remains a separate obligation" else "The review cites complete comparison coverage at the observed repository revision")
        }
    }

    private data class SourceScope(val repository: String, val binding: String, val connection: String, val revision: String)
    private fun sourceScope(receipt: JsonObject, revision: String) =
        SourceScope(receipt.text("repository"), receipt.text("binding"), receipt.text("tool").substringAfter("__", ""), revision)
    private data class SourceIdentity(val path: String, val blob: String, val total: Int, val scope: SourceScope)
    private data class SourceObservation(val identity: SourceIdentity, val start: Int, val end: Int) {
        val path get() = identity.path
        val blob get() = identity.blob
        val revision get() = identity.scope.revision
    }

    private fun completeInstructions(observations: List<SourceObservation>): Boolean = completeFile(observations.filter { instructionPath(it.path) })

    private fun completeFile(observations: List<SourceObservation>): Boolean = observations
        .groupBy { it.identity }
        .any { (identity, windows) ->
            var next = 1L
            for (window in windows.sortedBy { it.start }) {
                if (window.start > next) return@any false
                next = maxOf(next, window.end.toLong() + 1)
            }
            next == identity.total.toLong() + 1
        }

    private fun sourceObservations(receipt: JsonObject): List<SourceObservation> {
        val args = native(receipt) ?: return emptyList()
        if (args.text("action") != "read_ranges") return emptyList()
        val result = data(receipt)
        val revision = result.text("commit_sha")
        if (!sha.matches(revision) || receipt.text("source_head_sha") != revision || "commit_sha" in args && args["commit_sha"] != result["commit_sha"]) return emptyList()
        val scope = sourceScope(receipt, revision)
        return (result["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { item ->
            val path = item.text("path")
            val start = (item["start_line"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val end = (item["end_line"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val total = (item["total_lines"] as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            val content = item["content"] as? JsonPrimitive
            if (path.isBlank() ||
                path.startsWith('/') ||
                path.split('/').any { it in setOf("", ".", "..") } ||
                item.text("commit_sha") != revision ||
                !sha.matches(item.text("sha")) ||
                item["expected_blob_sha"] != item["sha"] ||
                start < 1 ||
                end < start ||
                end > total ||
                content?.isString != true ||
                content.content.isBlank() ||
                item["range_complete"] != JsonPrimitive(true)
            ) {
                return@mapNotNull null
            }
            SourceObservation(SourceIdentity(path, item.text("sha"), total, scope), start, end)
        }
    }

    private fun implementations(acceptance: JsonObject, receipts: Map<String, JsonObject>): List<JsonObject> =
        ids(acceptance, "implementation_receipts").mapNotNull(receipts::get).filter { receipt ->
            eligible(receipt) && ((receipt["arguments"] as? JsonObject)?.text("action") in setOf("commit", "commit_staged_patch") || GitHubIssueRemediation.publishedRevision(receipt) != null)
        }

    private data class ChangedTestFile(val path: String, val blob: String, val previousBlob: String, val revision: String, val receipt: JsonObject)
    private fun changedTestFiles(receipt: JsonObject): List<ChangedTestFile> {
        val result = data(receipt)
        if (!sha.matches(receipt.text("source_head_sha")) || result.text("sha") != receipt.text("source_head_sha")) return emptyList()
        return (result["files"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().mapNotNull { file ->
            val path = file.text("path")
            val blob = file.text("blob_sha")
            val previous = file.text("previous_blob_sha")
            ChangedTestFile(path, blob, previous, receipt.text("source_head_sha"), receipt).takeIf {
                testPath.containsMatchIn(path) &&
                    file.text("status") in setOf("added", "modified") &&
                    file["delete"] != JsonPrimitive(true) &&
                    sha.matches(blob) &&
                    (file.text("status") == "added" && previous.isEmpty() || sha.matches(previous) && previous != blob)
            }
        }
    }

    private val sha = Regex("[a-fA-F0-9]{40}")
    private val instructionRequest = Regex("""(?i)\binstructions?\b""")
    private val testRequest = Regex("""(?i)\btests?\b""")
    private const val NAMED_FILE = "\\x60?[A-Za-z0-9_./-]+\\.(?:kt|kts|java|md|py|js|ts|tsx|yml|yaml|json|xml)\\x60?"
    private val closedPathRequest = Regex("""(?i)^(?:please\s+)?(?:read|inspect)\s+(?:the\s+)?(?:entire|whole|full|complete|all)\s+(?:source\s+)?files?\s+$NAMED_FILE(?:\s*(?:,|and)\s+$NAMED_FILE)*[.!]?$""")
    private val testPath = Regex("(?i)(?:^|/)(?:tests?|androidTest|testFixtures)(?:/|$)|(?:Test|Tests|Spec)\\.[a-z]+$|(?:^|/)test_[^/]+\\.[a-z]+$")
    private val explicitPath = Regex("[A-Za-z0-9_./-]+\\.(?:kt|kts|java|md|py|js|ts|tsx|yml|yaml|json|xml)\\b")
    private val draftPrefix = Regex("(?i)^(?:please\\s+)?(?:prepare|create)\\s+(?:a |the )?draft (?:pull request|pr)\\b")
    private fun instructionPath(path: String): Boolean = path.substringAfterLast('/').equals("AGENTS.md", true) || path.substringAfterLast('/').equals("instructions.md", true) || path.endsWith("/copilot-instructions.md", true) || "/instructions/" in "/$path"
    private fun ids(value: JsonObject, key: String) = (value[key] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    private fun native(receipt: JsonObject): JsonObject? {
        val args = receipt["arguments"] as? JsonObject ?: return null
        return if (receipt.text("tool").substringBefore("__") == "github") args else GitHubOperationTool.nativeArguments(receipt.text("tool"), args)
    }
    private fun data(receipt: JsonObject) = (receipt["result"] as? JsonObject)?.let { (it["data"] as? JsonObject) ?: it } ?: JsonObject(emptyMap())
    private fun eligible(receipt: JsonObject) =
        receipt["trusted"] == JsonPrimitive(true) &&
            receipt["success"] == JsonPrimitive(true) &&
            receipt["verification_eligible"] != JsonPrimitive(false) &&
            !GitHubEvidenceOrigin.unsettled(receipt, data(receipt))
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun passed(reason: String) = GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.PASS, reason)
    private fun missing(reason: String) = GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.NOT_TESTED, reason)
    private fun blocked(reason: String) = GitHubRequestCompletion.Assessment(GitHubAcceptanceLedger.State.BLOCKED, reason)
}
