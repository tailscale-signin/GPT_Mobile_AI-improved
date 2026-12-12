package dev.chungjungsoo.gptmobile.data.github

import io.ktor.http.HttpMethod
import java.net.URI
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Named issue operations. Writes use the native client's existing approval and HTTP journal. */
internal object GitHubIssueManagement {
    val nativeActions = linkedMapOf(
        "milestones" to "list_milestones",
        "milestone" to "get_milestone",
        "dependencies" to "list_issue_dependencies",
        "dependents" to "list_issue_dependents",
        "create_milestone" to "create_milestone",
        "update_milestone" to "update_milestone",
        "add_dependency" to "add_issue_dependency",
        "remove_dependency" to "remove_issue_dependency"
    )
    val writes = setOf("create_milestone", "update_milestone", "add_issue_dependency", "remove_issue_dependency")
    val reads = nativeActions.values.toSet() - writes
    val requiredFields = mapOf(
        "milestones" to emptyList(),
        "milestone" to listOf("milestone_number"),
        "dependencies" to listOf("issue_number"),
        "dependents" to listOf("issue_number"),
        "create_milestone" to listOf("expected_repository_id", "title"),
        "update_milestone" to listOf("expected_repository_id", "milestone_number", "expected_milestone_id", "expected_updated_at"),
        "add_dependency" to dependencyGuards(),
        "remove_dependency" to dependencyGuards()
    )
    private const val PAGE_SIZE = 100
    private const val MAX_PAGES = 10
    private val milestoneFields = setOf("title", "description", "state", "due_on")

    private fun dependencyGuards() = listOf(
        "expected_repository_id",
        "issue_number",
        "expected_issue_id",
        "expected_updated_at",
        "blocking_issue_number",
        "expected_blocking_issue_id",
        "expected_blocking_updated_at",
        "expected_dependencies_sha256"
    )

    fun validate(action: String, args: JsonObject) {
        val facade = nativeActions.entries.singleOrNull { it.value == action }?.key
            ?: error("Unsupported issue management action.")
        for (key in requiredFields.getValue(facade)) {
            if (key.endsWith("_id") || key.endsWith("_number")) args.positive(key) else args.text(key)
        }
        if ("expected_repository_id" in args) args.positive("expected_repository_id")
        if (action in setOf("list_milestones", "get_milestone", "create_milestone", "update_milestone")) {
            args["state"]?.let {
                require(args.text("state") in if (action == "list_milestones") setOf("all", "open", "closed") else setOf("open", "closed")) {
                    "Milestone state must be open or closed; all is a list filter."
                }
            }
        }
        if (action == "list_milestones") {
            for ((key, maximum) in listOf("page" to 1000, "per_page" to PAGE_SIZE)) {
                if (key in args) require(args.positive(key) <= maximum) { "Invalid $key." }
            }
            if ((args["page"] as? JsonPrimitive)?.longOrNull?.let { it > 1 } == true) args.positive("expected_repository_id")
        }
        if (action in setOf("create_milestone", "update_milestone")) {
            require(milestoneFields.any { it in args }) { "Specify a milestone field to update." }
            if ("title" in args) require(args.text("title").length <= 256) { "Milestone title exceeds 256 characters." }
            if ("description" in args) require(args.text("description", allowEmpty = true).length <= 10_000) { "Milestone description exceeds 10000 characters." }
            if ("due_on" in args) {
                val date = args.text("due_on")
                require(date.matches(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z"))) { "due_on requires a UTC YYYY-MM-DDTHH:MM:SSZ value." }
                require(runCatching { Instant.parse(date) }.isSuccess) { "due_on must be a valid UTC date." }
            }
        }
        if (action in writes && action != "create_milestone") args.timestamp("expected_updated_at")
        if (action in setOf("add_issue_dependency", "remove_issue_dependency")) {
            require(
                args.positive("issue_number") != args.positive("blocking_issue_number") &&
                    args.positive("expected_issue_id") != args.positive("expected_blocking_issue_id")
            ) { "An issue cannot depend on itself." }
            args.timestamp("expected_blocking_updated_at")
            require(args.text("expected_dependencies_sha256").matches(Regex("[a-f0-9]{64}"))) { "Read the complete dependency inventory and copy its guard." }
        }
    }

    suspend fun execute(
        root: String,
        action: String,
        args: JsonObject,
        origin: String,
        read: suspend (String) -> JsonElement,
        write: suspend (String, HttpMethod, JsonObject?, Boolean) -> JsonObject,
        retained: suspend (String, HttpMethod, JsonObject?) -> Boolean,
        pagination: (JsonElement, Int, Int) -> JsonObject?,
        requireCurrent: suspend () -> Unit
    ): JsonObject {
        validate(action, args)
        require(root.matches(Regex("/repos/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+"))) { "Select one repository." }
        val service = Service(root, origin, read, pagination, requireCurrent)
        requireCurrent()
        if (action in reads) return service.inspect(action, args)

        val milestone = action.endsWith("_milestone")
        val create = action == "create_milestone"
        val add = action == "add_issue_dependency"
        val body = when {
            milestone -> JsonObject(args.filterKeys { it in milestoneFields })
            add -> buildJsonObject { put("issue_id", args.positive("expected_blocking_issue_id")) }
            else -> null
        }
        val path = when {
            create -> "$root/milestones"
            milestone -> "$root/milestones/${args.positive("milestone_number")}"
            add -> "$root/issues/${args.positive("issue_number")}/dependencies/blocked_by"
            else -> "$root/issues/${args.positive("issue_number")}/dependencies/blocked_by/${args.positive("expected_blocking_issue_id")}"
        }
        val method = if (create || add) {
            HttpMethod.Post
        } else if (milestone) {
            HttpMethod.Patch
        } else {
            HttpMethod.Delete
        }
        val replayOnly = retained(path, method, body)
        // A retained unknown outcome must reach the existing fence even when the
        // current remote state looks right. Readback cannot establish causality
        // or the original repository ID from a method/path/body hash alone.
        if (!replayOnly) {
            val repository = service.repository(args.positive("expected_repository_id"))
            if (!create && milestone) {
                val before = service.milestone(args.positive("milestone_number"), args.positive("expected_milestone_id"))
                require(before["updated_at"] == args["expected_updated_at"]) { "The milestone changed. Refresh before approving an update." }
            } else if (!milestone) {
                val issue = service.issue(args.positive("issue_number"), args.positive("expected_issue_id"))
                val blocker = service.issue(args.positive("blocking_issue_number"), args.positive("expected_blocking_issue_id"))
                require(issue["updated_at"] == args["expected_updated_at"] && blocker["updated_at"] == args["expected_blocking_updated_at"]) {
                    "An issue changed. Refresh both issues before approving a dependency change."
                }
                val inventory = service.dependencies(repository, issue, "blocked_by")
                require(inventory.complete && inventory.guard == args.text("expected_dependencies_sha256")) {
                    "The dependency inventory changed or is incomplete. Refresh before approving a dependency change."
                }
                val present = inventory.items.any { it["id"] == blocker["id"] }
                if (present == add) return service.receipt(action, repository, issue, blocker, changed = false)
            }
        }
        requireCurrent()
        // replayOnly also forbids dispatch inside the scheduler: a concurrent
        // definitive rejection must not turn receipt lookup into a fresh write.
        val outcome = write(path, method, body, replayOnly)
        try {
            requireCurrent()
            val repository = service.repository(args.positive("expected_repository_id"))
            if (milestone) {
                val number = if (create) outcome.positive("number") else args.positive("milestone_number")
                val id = if (create) outcome.positive("id") else args.positive("expected_milestone_id")
                require(outcome.positive("id") == id && outcome.positive("number") == number) { "The returned milestone identity changed." }
                val observed = service.milestone(number, id)
                require(body.orEmpty().all { (key, value) -> observed[key] == value }) { "The milestone readback does not match the requested fields." }
                return service.receipt(action, repository, observed, outcome = outcome)
            }
            val issue = service.issue(args.positive("issue_number"), args.positive("expected_issue_id"))
            val blocker = service.issue(args.positive("blocking_issue_number"), args.positive("expected_blocking_issue_id"))
            require(
                outcome["id"] == blocker["id"] &&
                    outcome["number"] == blocker["number"] &&
                    outcome["repository_url"] == blocker["repository_url"]
            ) { "The returned dependency identity changed." }
            val inventory = service.dependencies(repository, issue, "blocked_by")
            require(inventory.complete && inventory.items.any { it["id"] == blocker["id"] } == add) { "The dependency readback is incomplete or does not match the requested relationship." }
            return service.receipt(action, repository, issue, blocker, outcome = outcome)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            throw GitHubExecutionBlocked(
                buildJsonObject {
                    put("status", "RECONCILE_REQUIRED")
                    put("code", "GITHUB_ISSUE_MANAGEMENT_READBACK_REQUIRED")
                    put("upstream_completed", true)
                    put("verified", false)
                    put("message", "The saved HTTP receipt is retained, but fresh readback could not verify this exact target. Inspect the selected repository and retry this same operation to read its receipt; do not create a replacement write.")
                    outcome["execution"]?.let { put("execution", it) }
                }
            )
        }
    }

    private data class Inventory(val items: List<JsonObject>, val complete: Boolean, val guard: String?)

    private class Service(
        val root: String,
        val origin: String,
        val read: suspend (String) -> JsonElement,
        val pagination: (JsonElement, Int, Int) -> JsonObject?,
        val requireCurrent: suspend () -> Unit
    ) {
        suspend fun fresh(path: String): JsonElement {
            requireCurrent()
            val result = read(path)
            requireCurrent()
            return result
        }

        suspend fun repository(expected: Long? = null): JsonObject {
            val value = fresh(root) as? JsonObject ?: error("Repository metadata is unavailable.")
            require(value.text("full_name").equals(root.removePrefix("/repos/"), true)) { "The repository identity changed." }
            val id = value.positive("id")
            require(expected == null || id == expected) { "The repository was replaced or the expected repository ID is stale." }
            return value
        }

        suspend fun milestone(number: Long, id: Long? = null): JsonObject =
            validateMilestone(fresh("$root/milestones/$number"), number, id)

        private fun validateMilestone(raw: JsonElement, number: Long? = null, id: Long? = null): JsonObject {
            val value = raw as? JsonObject ?: error("Milestone metadata is unavailable.")
            val observedNumber = value.positive("number")
            val observedId = value.positive("id")
            require(
                (number == null || number == observedNumber) &&
                    (id == null || id == observedId) &&
                    value.text("url").equals("$origin$root/milestones/$observedNumber", true)
            ) { "Milestone identity does not match the selected repository." }
            value.timestamp("updated_at")
            return value
        }

        suspend fun issue(number: Long, id: Long? = null): JsonObject {
            val value = validateIssue(fresh("$root/issues/$number"))
            require(
                value.positive("number") == number &&
                    (id == null || value.positive("id") == id) &&
                    value.text("repository_url").equals("$origin$root", true)
            ) { "The issue does not match the selected repository and ID." }
            return value
        }

        private fun validateIssue(raw: JsonElement): JsonObject {
            val value = raw as? JsonObject ?: error("Issue metadata is unavailable.")
            value.positive("id")
            val number = value.positive("number")
            val repositoryUrl = value.text("repository_url")
            val uri = URI(repositoryUrl)
            val trusted = URI(origin)
            require(
                uri.scheme == trusted.scheme &&
                    uri.rawAuthority == trusted.rawAuthority &&
                    uri.rawUserInfo == null &&
                    uri.rawQuery == null &&
                    uri.rawFragment == null &&
                    uri.rawPath.removePrefix(trusted.rawPath).matches(Regex("/repos/[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) &&
                    value.text("url").equals("$repositoryUrl/issues/$number", true) &&
                    "pull_request" !in value
            ) {
                "The response does not identify an issue on this GitHub host."
            }
            value.timestamp("updated_at")
            return value
        }

        suspend fun dependencies(repository: JsonObject, issue: JsonObject, direction: String): Inventory {
            val rows = linkedMapOf<Long, JsonObject>()
            for (page in 1..MAX_PAGES) {
                val raw = fresh("$root/issues/${issue.positive("number")}/dependencies/$direction?per_page=$PAGE_SIZE&page=$page")
                val items = raw as? JsonArray ?: error("The dependency inventory is unavailable.")
                require(items.size <= PAGE_SIZE) { "Dependency page exceeds its budget." }
                for (item in items) {
                    val row = validateIssue(item)
                    val id = row.positive("id")
                    require(id != issue.positive("id") && rows.put(id, compact(row)) == null) { "Dependency pages overlap or contain a self dependency." }
                }
                val hasMore = next(raw, page, PAGE_SIZE, items.size)
                if (!hasMore) {
                    val guard = GitHubRepositoryStateStore.digest(
                        "${repository.positive("id")}|${issue.positive("id")}|$direction|${rows.keys.sorted().joinToString(",")}"
                    )
                    return Inventory(rows.values.toList(), true, guard)
                }
            }
            return Inventory(rows.values.toList(), false, null)
        }

        private fun next(raw: JsonElement, page: Int, size: Int, count: Int): Boolean {
            val observed = pagination(raw, page, size) ?: return count == size
            require(observed["pagination_inconsistent"] != JsonPrimitive(true)) { "GitHub pagination changed or is not bound to this inventory." }
            val more = (observed["has_more"] as? JsonPrimitive)?.booleanOrNull ?: error("Pagination completeness is unavailable.")
            if (more) require((observed["next_page"] as? JsonPrimitive)?.intOrNull == page + 1) { "Dependency pagination must be sequential." }
            return more
        }

        suspend fun inspect(action: String, args: JsonObject): JsonObject {
            val repository = repository(args["expected_repository_id"]?.let { args.positive("expected_repository_id") })
            if (action == "get_milestone") {
                val value = milestone(args.positive("milestone_number"))
                return buildJsonObject {
                    put("schema", "github.issue_management.v1")
                    put("repository_id", repository.getValue("id"))
                    put("milestone", compact(value, milestone = true))
                }
            }
            if (action == "list_milestones") {
                val page = (args["page"] as? JsonPrimitive)?.intOrNull ?: 1
                val size = (args["per_page"] as? JsonPrimitive)?.intOrNull ?: 30
                val state = if ("state" in args) args.text("state") else "all"
                val raw = fresh("$root/milestones?state=$state&per_page=$size&page=$page")
                val items = raw as? JsonArray ?: error("The milestone inventory is unavailable.")
                require(items.size <= size) { "Milestone page exceeds its budget." }
                val rows = items.map { compact(validateMilestone(it), milestone = true) }
                require(rows.map { it["id"] }.distinct().size == rows.size) { "Milestone page contains duplicate identities." }
                val more = next(raw, page, size, rows.size)
                return buildJsonObject {
                    put("schema", "github.issue_management.v1")
                    put("repository_id", repository.getValue("id"))
                    put("items", JsonArray(rows))
                    put("page", page)
                    put("has_more", more)
                    put("complete", page == 1 && !more)
                    if (more) {
                        put(
                            "continuation",
                            buildJsonObject {
                                put("action", "list_milestones")
                                put("owner", root.removePrefix("/repos/").substringBefore('/'))
                                put("repo", root.substringAfterLast('/'))
                                put("expected_repository_id", repository.getValue("id"))
                                if ("state" in args) put("state", state)
                                put("page", page + 1)
                                if ("per_page" in args) put("per_page", size)
                            }
                        )
                    }
                }
            }
            val issue = issue(args.positive("issue_number"))
            val direction = if (action == "list_issue_dependencies") "blocked_by" else "blocking"
            val inventory = dependencies(repository, issue, direction)
            return buildJsonObject {
                put("schema", "github.issue_management.v1")
                put("repository_id", repository.getValue("id"))
                put("issue", compact(issue))
                put("direction", direction)
                put("dependencies", JsonArray(inventory.items))
                put("complete", inventory.complete)
                put("item_limit", PAGE_SIZE * MAX_PAGES)
                inventory.guard?.let { put("dependencies_sha256", it) }
                if (!inventory.complete) put("message", "The bounded inventory is incomplete. Dependency mutation is unavailable without a complete fresh inventory.")
            }
        }

        suspend fun receipt(action: String, repository: JsonObject, target: JsonObject, blocker: JsonObject? = null, changed: Boolean = true, outcome: JsonObject? = null): JsonObject {
            requireCurrent()
            return buildJsonObject {
                put("schema", "github.issue_management.v1")
                put("status", "COMPLETED")
                put("action", action)
                put("repository_id", repository.getValue("id"))
                put("verified", true)
                put("changed", changed)
                put(
                    "mutation_dispatched",
                    outcome != null &&
                        (outcome["execution"] as? JsonObject)?.get("replayed_receipt") == JsonPrimitive(false)
                )
                put("atomic_precondition", false)
                put("verification_scope", "Fresh identity and requested-field or relationship readback; GitHub does not provide an atomic revision lease for these mutations.")
                put(if (blocker == null) "milestone" else "issue", compact(target, milestone = blocker == null))
                blocker?.let { put("blocking_issue", compact(it)) }
                outcome?.get("execution")?.let { put("execution", it) }
                put("upstream_completed", outcome != null)
            }
        }

        private fun compact(value: JsonObject, milestone: Boolean = false): JsonObject {
            val keys = setOf("id", "number", "title", "state", "updated_at", "url", "repository_url") +
                if (milestone) setOf("description", "due_on", "open_issues", "closed_issues") else emptySet()
            return JsonObject(
                value.filterKeys { it in keys }.mapValues { (key, value) ->
                    if (key in setOf("title", "description") && value is JsonPrimitive && value.isString) JsonPrimitive(value.content.take(if (key == "title") 256 else 10_000)) else value
                }
            )
        }
    }

    private fun JsonObject.positive(key: String): Long =
        (get(key) as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.takeIf { it > 0 }
            ?: throw IllegalArgumentException("An observed positive integer $key is required.")

    private fun JsonObject.timestamp(key: String) {
        val value = text(key)
        require(value.length in 20..30 && value.endsWith('Z') && runCatching { Instant.parse(value) }.isSuccess) {
            "$key must be a valid observed UTC timestamp."
        }
    }

    private fun JsonObject.text(key: String, allowEmpty: Boolean = false): String {
        val value = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
            ?: throw IllegalArgumentException("$key must be a string.")
        require((allowEmpty || value.isNotBlank()) && '\u0000' !in value) { "$key must contain valid text." }
        return value
    }
}
