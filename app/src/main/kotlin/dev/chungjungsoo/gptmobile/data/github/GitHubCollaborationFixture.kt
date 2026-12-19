package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.AgentToolDefinition
import dev.chungjungsoo.gptmobile.data.agent.ProviderEvent
import dev.chungjungsoo.gptmobile.data.agent.ToolArgumentValidator
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Child resources are selected in the original approved branch proposal, never inferred later. */
internal object GitHubCollaborationFixture {
    val kinds = setOf("pull_request", "issue")
    data class Step(val call: ProviderEvent.ToolCall?, val settled: Boolean)
    private data class Recipe(val tool: String, val phase: String, val arguments: JsonObject)
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun JsonObject.number(key: String) = (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }
    private fun args(receipt: JsonObject) = receipt["arguments"] as? JsonObject ?: JsonObject(emptyMap())
    private fun root(receipt: JsonObject): JsonObject = (receipt["result"] as? JsonObject)?.let { it["data"] as? JsonObject ?: it } ?: JsonObject(emptyMap())
    private fun successful(receipt: JsonObject) = receipt["trusted"] == JsonPrimitive(true) && receipt["verification_eligible"] != JsonPrimitive(false) && receipt["success"] == JsonPrimitive(true)
    private fun family(kind: String) = if (kind == "pull_request") "github_pr" else "github_issue"
    private fun selector(kind: String) = if (kind == "pull_request") "pull_number" else "issue_number"
    fun selected(creation: JsonObject): List<String> = (args(creation)["fixture_resources"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(kinds::contains) }.distinct()
    fun title(kind: String, branch: String) = "GPT Mobile disposable $kind ${branch.substringAfterLast('/')}"
    fun body(kind: String, branch: String, head: String) = "Disposable GitHub integration fixture\nfixture: $branch\nresource: $kind\ncommit: $head\nRetain the closed record as an audit of this test.\n"

    private fun createRecipe(kind: String, branch: String, source: String, origin: String, head: String) = Recipe(
        family(kind),
        "CREATE_$kind",
        buildJsonObject {
            put("action", "create")
            put("title", title(kind, branch))
            put("body", body(kind, branch, head))
            if (kind == "pull_request") {
                put("head", branch)
                put("base", source)
                put("expected_head_sha", head)
                put("expected_base_sha", origin)
                put("draft", true)
            }
        }
    )

    private fun inspection(kind: String, number: Long, closed: Boolean) = Recipe(
        family(kind),
        if (closed) "VERIFY_CLOSED_$kind" else "VERIFY_OWNERSHIP_$kind",
        buildJsonObject {
            put("action", if (closed) "headers" else "context")
            put(selector(kind), number)
            put("verify_live", true)
            if (kind == "pull_request" && !closed) {
                put("include_files", true)
                put("include_checks", false)
                put("include_health", false)
                put("per_page", 10)
            }
        }
    )

    private fun closing(kind: String, number: Long, head: String, updatedAt: String) = Recipe(
        family(kind),
        "CLOSE_$kind",
        buildJsonObject {
            put("action", "update")
            put(selector(kind), number)
            put("state", "closed")
            put("expected_updated_at", updatedAt)
            if (kind == "pull_request") put("expected_head_sha", head)
        }
    )

    private fun tool(recipe: Recipe, tools: List<AgentToolDefinition>): AgentToolDefinition? = githubFamilyTools(tools, recipe.tool).firstOrNull {
        it.modelVisible && ToolArgumentValidator.errors(recipe.arguments, it.inputSchema).isEmpty()
    }
    fun available(tools: List<AgentToolDefinition>, branch: String, source: String, sha: String): List<String> = kinds.filter { kind ->
        listOf(createRecipe(kind, branch, source, sha, sha), inspection(kind, 1, false), closing(kind, 1, sha, "2000-01-01T00:00:00Z"), inspection(kind, 1, true)).all { tool(it, tools) != null }
    }

    private fun prior(recipe: Recipe, observations: List<JsonObject>): JsonObject? = observations.lastOrNull { GitHubActionIdentity.matches(recipe.tool, recipe.arguments, it) }
    private fun after(receipt: JsonObject, observations: List<JsonObject>): List<JsonObject> = observations.dropWhile { it !== receipt && it != receipt }.drop(1)
    private fun call(recipe: Recipe, tools: List<AgentToolDefinition>): ProviderEvent.ToolCall? = tool(recipe, tools)?.let {
        ProviderEvent.ToolCall("fixture-resource-" + GitHubEvidenceBook.digest("${recipe.phase}|${it.name}|${recipe.arguments}").take(24), it.name, recipe.arguments)
    }
    private fun item(kind: String, receipt: JsonObject): JsonObject = (root(receipt)[kind] as? JsonObject) ?: root(receipt)
    private fun owned(kind: String, value: JsonObject, branch: String, source: String, head: String): Boolean =
        value.number("number") != null &&
            value.text("title") == title(kind, branch) &&
            value.text("body") == body(kind, branch, head) &&
            if (kind == "pull_request") {
                (value["head"] as? JsonObject)?.text("sha") == head &&
                    (value["head"] as? JsonObject)?.text("ref") == branch &&
                    (value["base"] as? JsonObject)?.text("ref") == source &&
                    value["draft"] == JsonPrimitive(true) &&
                    value["merged"] != JsonPrimitive(true)
            } else {
                "pull_request" !in value
            }

    private fun state(kind: String, branch: String, source: String, origin: String, head: String, observations: List<JsonObject>): JsonObject {
        val create = prior(createRecipe(kind, branch, source, origin, head), observations)
        val notDispatched = create?.let(GitHubTransportRecovery::provenNoMutation) == true
        val created = create?.takeIf(::successful)?.let { item(kind, it) }
        val ownership = created != null && owned(kind, created, branch, source, head) && created.text("state") == "open"
        val number = created?.number("number")
        val reads = if (create == null) emptyList() else after(create, observations)
        val inspect = number?.let { prior(inspection(kind, it, false), reads) }
        val inspected = inspect?.takeIf(::successful)?.let { item(kind, it) }
        val inspectedBody = if (kind == "pull_request") root(inspect ?: JsonObject(emptyMap())).text("body_sha256") == GitHubEvidenceBook.digest(body(kind, branch, head)) else inspected?.text("body") == body(kind, branch, head)
        val unchanged = ownership &&
            inspected != null &&
            inspected.number("number") == number &&
            inspected.text("title") == title(kind, branch) &&
            inspectedBody &&
            inspected.text("state") == "open" &&
            inspected.text("updated_at").isNotBlank() &&
            (kind != "pull_request" || (inspected["head"] as? JsonObject)?.text("sha") == head && (inspected["head"] as? JsonObject)?.text("ref") == branch && (inspected["base"] as? JsonObject)?.text("ref") == source && inspected["merged"] != JsonPrimitive(true))
        val close = if (unchanged) prior(closing(kind, requireNotNull(number), head, requireNotNull(inspected).text("updated_at")), after(requireNotNull(inspect), observations)) else null
        val verified = if (close == null || number == null) null else prior(inspection(kind, number, true), after(close, observations))
        val final = verified?.takeIf(::successful)?.let(::root)
        // A failed/uncertain close is never repeated. A separate fresh read may
        // establish its final state using the already acknowledged creation ID.
        val closed = ownership &&
            close != null &&
            final != null &&
            final.number("number") == number &&
            final.text("title") == title(kind, branch) &&
            final.text("state") == "closed" &&
            (kind != "pull_request" || final.text("head_sha") == head && final["merged"] == JsonPrimitive(false))
        return buildJsonObject {
            put("kind", kind)
            put("branch", branch)
            put("ownership_verified", ownership)
            put("creation_attempted", create != null)
            put("creation_not_dispatched", notDispatched)
            put("ownership_read_verified", unchanged)
            put("final_state_verified", create == null || notDispatched || closed)
            put("exercised", closed)
            put(
                "cleanup_status",
                if (closed) {
                    "CLOSED_RETAINED"
                } else if (notDispatched) {
                    "NOT_CREATED_VERIFIED"
                } else if (create == null) {
                    "NOT_CREATED"
                } else if (!ownership) {
                    "OWNERSHIP_NOT_ESTABLISHED"
                } else {
                    "PENDING_OR_BLOCKED"
                }
            )
            put("cleanup_call_reserve", if (create == null || notDispatched || closed) 0 else 4)
            number?.let { put("number", it) }
            created?.get("id")?.let { put("id", it) }
            create?.get("receipt_id")?.let { put("creation_receipt", it) }
            inspect?.get("receipt_id")?.let { put("ownership_receipt", it) }
            inspected?.get("updated_at")?.let { put("expected_updated_at", it) }
            close?.get("receipt_id")?.let { put("cleanup_receipt", it) }
            verified?.get("receipt_id")?.let { put("verification_receipt", it) }
            put("mutation_receipts", JsonArray(if (closed) listOfNotNull(create?.get("receipt_id"), close?.get("receipt_id")) else emptyList()))
            put("reconciled_mutation_receipts", JsonArray(if (closed && close?.let(::successful) == false) listOfNotNull(close["receipt_id"]) else emptyList()))
            put("retention", "GitHub retains the closed issue or pull request as an audit record; closure is not deletion.")
            if (create != null && !ownership) put("blocker_code", if (notDispatched) "FIXTURE_CREATION_NOT_DISPATCHED" else "FIXTURE_CREATION_OWNERSHIP_UNVERIFIED")
        }
    }

    fun checkpoint(creation: JsonObject, head: String, observations: List<JsonObject>): JsonArray {
        val arguments = args(creation)
        val scoped = scoped(creation, observations)
        return JsonArray(selected(creation).map { state(it, arguments.text("branch"), arguments.text("from_branch"), arguments.text("expected_head_sha"), head, scoped) })
    }

    private fun scoped(creation: JsonObject, observations: List<JsonObject>) = observations.filter {
        it["trusted"] == JsonPrimitive(true) && it["verification_eligible"] != JsonPrimitive(false) && it["binding"] == creation["binding"] && it["repository"] == creation["repository"]
    }

    fun next(creation: JsonObject, head: String, tools: List<AgentToolDefinition>, observations: List<JsonObject>, allowCreate: Boolean, cleanupOnly: Boolean): Step {
        val arguments = args(creation)
        val branch = arguments.text("branch")
        val source = arguments.text("from_branch")
        val origin = arguments.text("expected_head_sha")
        val scoped = scoped(creation, observations)
        for (kind in selected(creation)) {
            val status = state(kind, branch, source, origin, head, scoped)
            if (status["exercised"] == JsonPrimitive(true) || status["creation_not_dispatched"] == JsonPrimitive(true)) continue
            if (status["creation_attempted"] != JsonPrimitive(true)) {
                if (cleanupOnly) continue
                return Step(if (allowCreate) call(createRecipe(kind, branch, source, origin, head), tools) else null, false)
            }
            if (status["ownership_verified"] != JsonPrimitive(true)) return Step(null, false)
            val number = requireNotNull(status.number("number"))
            if (status["ownership_receipt"] == null) return Step(call(inspection(kind, number, false), tools), false)
            if (status["ownership_read_verified"] != JsonPrimitive(true)) return Step(null, false)
            if (status["cleanup_receipt"] == null) return Step(call(closing(kind, number, head, status.text("expected_updated_at")), tools), false)
            if (status["verification_receipt"] == null) return Step(call(inspection(kind, number, true), tools), false)
            return Step(null, false)
        }
        return Step(null, true)
    }

    fun plan(resources: List<String>, branch: String): List<JsonObject> = resources.filter(kinds::contains).map { kind ->
        buildJsonObject {
            put("phase", "CREATE_VERIFY_AND_CLOSE_OWNED_${kind.uppercase()}")
            put("tool", family(kind))
            put("title", title(kind, branch))
            put("body_template", body(kind, branch, "<last verified owned commit SHA>"))
            put("operations", JsonArray(listOf("create", "context", "update(state=closed)", "headers(verify_live=true)").map(::JsonPrimitive)))
            put("identity_source", "Acknowledged creation in this task, repository and disposable branch; never an unrelated existing resource")
            put("cleanup", "Close under the current updated_at lease${if (kind == "pull_request") " and exact head SHA" else ""}; independently verify CLOSED_RETAINED. The audit record remains on GitHub.")
            put("unknown_create_policy", "Retain the original mutation identity and ownership blocker; never create a replacement or close an unowned matching resource")
        }
    }
}
