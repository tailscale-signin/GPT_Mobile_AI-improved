package dev.chungjungsoo.gptmobile.data.github

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Bounded, explicit follow-ups. A failed policy read is unknown, never permission. */
internal class GitHubInspection(
    private val pageMetadata: (JsonElement, Int, Int) -> JsonObject? = { _, _, _ -> null },
    private val get: suspend (String) -> JsonElement
) {
    class InvalidIssueContinuation(val state: State) :
        IllegalArgumentException(
            "Follow the exact issue continuation with the original repository, filters and page size."
        ) {
        enum class State {
            MISSING_AFTER,
            MALFORMED_AFTER,
            FILTER_MISMATCH,
            PAGE_MISMATCH,
            INITIAL_PAGE_WITH_AFTER,
            AUTHENTICATED_CONNECTION_REQUIRED
        }

        val missing get() = state == State.MISSING_AFTER
        val fields get() = when (state) {
            State.FILTER_MISMATCH -> listOf("after", "owner", "repo", "state", "per_page", "sort", "direction")
            State.PAGE_MISMATCH, State.INITIAL_PAGE_WITH_AFTER -> listOf("after", "page")
            else -> listOf("after")
        }
    }

    companion object {
        val actions = setOf("branch_context", "branch_dependencies", "repository_details", "list_issues", "search_issues", "issue_context", "issue_comments", "issue_events", "search_commits", "tag_context", "pull_request_reviews")
        val issueSearchQualifier = Regex("(?i)(?:^|\\s)(?:is|type):(?:issue|pr)(?:\\s|$)")
    }

    private fun JsonObject.s(key: String) = (get(key) as? JsonPrimitive)?.content.orEmpty()
    private fun segment(value: String) = GitHubWorkspaceClient.segment(value)
    private suspend fun observed(path: String): JsonObject = try {
        buildJsonObject {
            put("available", true)
            put("data", get(path))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        buildJsonObject {
            put("available", false)
            put("state", "unknown")
            put("http_status", (failure as? GitHubRequestRejected)?.status?.takeIf { it in 100..599 })
            (failure as? GitHubRequestRejected)?.policyObservationFor(path)?.let { put("policy_response_observation", it) }
            put("reason", "Endpoint unavailable or access denied; no permission or absence inferred.")
        }
    }

    suspend fun execute(action: String, root: String, args: JsonObject, page: Int, graphQl: (suspend (String, JsonObject) -> JsonObject)? = null): JsonObject {
        fun required(key: String) = args.s(key).also { require(it.isNotBlank()) { "$key is required." } }
        fun number(key: String) = required(key).toInt().also { require(it > 0) }
        return when (action) {
            "list_issues" -> {
                val state = args.s("state").ifBlank { "open" }
                require(state in setOf("open", "closed", "all")) { "Issue state must be open, closed or all." }
                val perPage = args.s("per_page").ifBlank { "30" }.toInt().also { require(it in 1..100) }
                val sort = args.s("sort").ifBlank { "created" }.also { require(it in setOf("created", "updated", "comments")) }
                val direction = args.s("direction").ifBlank { "asc" }.also { require(it in setOf("asc", "desc")) }
                if (graphQl != null) return issueConnection(root, args, page, state, perPage, sort, direction, graphQl)
                if (args.s("after").isNotBlank()) throw InvalidIssueContinuation(InvalidIssueContinuation.State.AUTHENTICATED_CONNECTION_REQUIRED)
                val raw = get("$root/issues?state=$state&sort=$sort&direction=$direction&per_page=$perPage&page=$page").jsonArray
                val issues = raw.filter { "pull_request" !in it.jsonObject }
                val link = pageMetadata(raw, page, perPage)
                val more = link?.get("has_more") == JsonPrimitive(true) || link == null && raw.size == perPage
                buildJsonObject {
                    put("items", JsonArray(issues))
                    put("potential_duplicates", GitHubIssueTriage.duplicateCandidates(issues))
                    put("triage_queue", GitHubIssueIntelligence.inventory(issues, root.removePrefix("/repos/")))
                    put("page", page)
                    put("per_page", perPage)
                    put("returned", issues.size)
                    put("upstream_returned", raw.size)
                    put("upstream_record_ids", JsonArray(raw.mapNotNull { (it as? JsonObject)?.get("id") }))
                    put("resource_type", "issue")
                    put("pull_requests_excluded", raw.size - issues.size)
                    put("has_more", more)
                    put(
                        "traversal_state",
                        if (more) {
                            "MORE"
                        } else if (link?.get("complete") == JsonPrimitive(false)) {
                            "INCOMPLETE"
                        } else {
                            "COMPLETE"
                        }
                    )
                    link?.forEach { (key, field) -> put(key, field) }
                    put("empty", issues.isEmpty())
                    if (more) put("continuation", JsonObject(args + mapOf("action" to JsonPrimitive(action), "page" to JsonPrimitive(page + 1), "per_page" to JsonPrimitive(perPage), "sort" to JsonPrimitive(sort), "direction" to JsonPrimitive(direction))))
                }
            }
            "search_issues" -> {
                val repository = root.removePrefix("/repos/")
                val query = normalizeGitHubIssueQuery(required("query"))
                val scopes = Regex("(?i)(?:^|\\s)(-?(?:repo|org|user):[^\\s]+)").findAll(query).map { it.groupValues[1] }.toList()
                require(issueSearchQualifier.containsMatchIn(query) && query.length <= 512 && scopes.all { it.equals("repo:$repository", true) }) { "Use an issue or PR qualifier in the selected repository." }
                val perPage = args.s("per_page").ifBlank { "30" }.toInt().also { require(it in 1..100) }
                val scopedQuery = if (scopes.isEmpty()) "$query repo:$repository" else query
                val response = get("/search/issues?q=${segment(scopedQuery)}&per_page=$perPage&page=$page").jsonObject
                val items = (response["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                val more = items.size == perPage && page * perPage < minOf(1000, response.s("total_count").toIntOrNull() ?: 1000)
                buildJsonObject {
                    put("items", JsonArray(items.map { JsonObject(it + ("resource_type" to JsonPrimitive(if ("pull_request" in it) "pull_request" else "issue"))) }))
                    put("total_count", response["total_count"] ?: JsonNull)
                    put("incomplete_results", response["incomplete_results"] ?: JsonNull)
                    put("page", page)
                    put("per_page", perPage)
                    put("has_more", more)
                    if (more) put("continuation", JsonObject(args + ("page" to JsonPrimitive(page + 1))))
                }
            }
            "repository_details" -> buildJsonObject {
                put("repository", get(root))
                put("languages", observed("$root/languages"))
                put("observed_at", System.currentTimeMillis())
                put("languages_unit", "bytes")
            }
            "branch_context" -> branchContext(root, required("branch"), graphQl)
            "branch_dependencies" -> {
                val branch = required("branch")
                // Resolve first: a missing branch must not fan out into unrelated PR/CI reads.
                val branchDetails = get("$root/branches/${segment(branch)}")
                val owner = root.removePrefix("/repos/").substringBefore('/')
                val headPrs = get("$root/pulls?state=open&head=${segment("$owner:$branch")}&per_page=30&page=$page").jsonArray
                val basePrs = get("$root/pulls?state=open&base=${segment(branch)}&per_page=30&page=$page").jsonArray
                val runs = get("$root/actions/runs?branch=${segment(branch)}&per_page=30&page=$page").jsonObject
                val more = headPrs.size == 30 || basePrs.size == 30 || (runs.s("total_count").toIntOrNull() ?: Int.MAX_VALUE) > page * 30
                buildJsonObject {
                    put("branch", branchDetails)
                    put("head_pull_requests", headPrs)
                    put("base_pull_requests", basePrs)
                    put("workflow_runs", runs)
                    put("page", page)
                    put("has_more", more)
                    put("deletion_authorized", false)
                    put("note", "Advisory mutable observations. GitHub ref deletion has no atomic expected-SHA precondition. Inspect every page before deletion.")
                    if (more) put("continuation", JsonObject(args + mapOf("action" to JsonPrimitive(action), "page" to JsonPrimitive(page + 1))))
                }
            }
            "issue_context" -> buildJsonObject {
                val id = number("issue_number")
                val issue = get("$root/issues/$id").jsonObject
                put("issue", GitHubIssueRecord.compact(issue))
                if ("pull_request" !in issue) {
                    put("triage", GitHubIssueTriage.detail(issue))
                    put("issue_intelligence", GitHubIssueIntelligence.detail(issue, root.removePrefix("/repos/")))
                }
                put("comments_continuation", JsonObject(args + ("action" to JsonPrimitive("issue_comments"))))
                put("history_continuation", JsonObject(args + ("action" to JsonPrimitive("issue_events"))))
                put("history_scope", "GitHub timeline events; not a complete revision history of edited issue bodies.")
            }
            "issue_comments", "issue_events" -> {
                val endpoint = if (action == "issue_comments") "comments" else "timeline"
                page(get("$root/issues/${number("issue_number")}/$endpoint?per_page=30&page=$page"), action, args, page)
            }
            "pull_request_reviews" -> page(get("$root/pulls/${number("pull_number")}/reviews?per_page=30&page=$page"), action, args, page)
            "search_commits" -> {
                val query = required("query")
                require(query.length <= 200)
                // Repo qualifiers supplied by the model cannot widen the selected repository.
                require(!Regex("(?i)(repo|org|user):").containsMatchIn(query)) { "Omit repository qualifiers; the selected repository is always enforced." }
                val result = get("/search/commits?q=${segment(query + " repo:" + root.removePrefix("/repos/"))}&per_page=30&page=$page").jsonObject
                val total = result["total_count"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
                val more = page * 30 < minOf(total, 1000)
                buildJsonObject {
                    result.forEach { (key, value) -> put(key, value) }
                    put("page", page)
                    put("has_more", more)
                    put("complete", !more && total <= 1000 && result.s("incomplete_results") == "false")
                    put("search_limit", 1000)
                    if (more) put("continuation", JsonObject(args + mapOf("action" to JsonPrimitive(action), "page" to JsonPrimitive(page + 1))))
                }
            }
            "tag_context" -> {
                val tag = segment(required("tag_name"))
                val ref = get("$root/git/ref/tags/$tag").jsonObject
                val target = ref["object"]!!.jsonObject
                var resolved = target
                var annotation: JsonElement = JsonNull
                val visited = mutableSetOf<String>()
                while (resolved.s("type") == "tag") {
                    require(visited.size < 16 && visited.add(resolved.s("sha"))) { "Tag chain is too deep or cyclic." }
                    val objectData = get("$root/git/tags/${segment(resolved.s("sha"))}").jsonObject
                    if (annotation == JsonNull) annotation = objectData
                    resolved = objectData["object"]!!.jsonObject
                }
                buildJsonObject {
                    put("ref", ref)
                    put("annotation", annotation)
                    put("resolved_target", resolved)
                    put(
                        "commit",
                        if (resolved.s("type") == "commit") {
                            GitHubCommitDetail.present(
                                get("$root/commits/${segment(resolved.s("sha"))}?per_page=30&page=1").jsonObject,
                                page = 1,
                                perPage = 30,
                                includePatches = false
                            )
                        } else {
                            JsonNull
                        }
                    )
                    put("release", observed("$root/releases/tags/$tag"))
                }
            }
            else -> error("Unsupported inspection action")
        }
    }

    private suspend fun issueConnection(
        root: String,
        args: JsonObject,
        page: Int,
        state: String,
        perPage: Int,
        sort: String,
        direction: String,
        graphQl: suspend (String, JsonObject) -> JsonObject
    ): JsonObject {
        val scope = GitHubRepositoryStateStore.digest("$root|$state|$perPage|$sort|$direction")
        val cursor = args.s("after").takeIf(String::isNotBlank)
        val parts = cursor?.split(':', limit = 3)
        val rejection = when {
            page > 1 && cursor == null -> InvalidIssueContinuation.State.MISSING_AFTER
            page == 1 && cursor != null -> InvalidIssueContinuation.State.INITIAL_PAGE_WITH_AFTER
            cursor == null -> null
            parts?.size != 3 || parts[1].toIntOrNull() == null || parts[2].length !in 1..512 || parts[2].any(Char::isISOControl) -> InvalidIssueContinuation.State.MALFORMED_AFTER
            parts[0] != scope -> InvalidIssueContinuation.State.FILTER_MISMATCH
            parts[1].toIntOrNull() != page -> InvalidIssueContinuation.State.PAGE_MISMATCH
            else -> null
        }
        if (rejection != null) throw InvalidIssueContinuation(rejection)
        val after = parts?.get(2)
        val response = graphQl(
            "query(\$owner:String!,\$repo:String!,\$first:Int!,\$after:String,\$states:[IssueState!],\$order:IssueOrder!){repository(owner:\$owner,name:\$repo){issues(first:\$first,after:\$after,states:\$states,orderBy:\$order){totalCount pageInfo{hasNextPage endCursor} nodes{id databaseId number title state url createdAt updatedAt labels(first:32){nodes{name} pageInfo{hasNextPage}}}}}}",
            buildJsonObject {
                val repository = root.removePrefix("/repos/")
                put("owner", repository.substringBefore('/'))
                put("repo", repository.substringAfter('/'))
                put("first", perPage)
                put("after", after)
                put("states", JsonArray((if (state == "all") listOf("OPEN", "CLOSED") else listOf(state.uppercase())).map(::JsonPrimitive)))
                put(
                    "order",
                    buildJsonObject {
                        put(
                            "field",
                            when (sort) {
                                "updated" -> "UPDATED_AT"
                                "comments" -> "COMMENTS"
                                else -> "CREATED_AT"
                            }
                        )
                        put("direction", direction.uppercase())
                    }
                )
            }
        )
        check((response["errors"] as? JsonArray).isNullOrEmpty()) { "GitHub issue discovery could not verify the selected repository or cursor." }
        fun contractFailure(): Nothing = throw GitHubApiContractFailure(
            buildJsonObject {
                put("schema", "github.api-contract.v1")
                put("status", "FAILED")
                put("scope", "GRAPHQL_ISSUE_CONNECTION")
                put("breaking_change_cause", "UNDETERMINED")
                put("missing_or_invalid_fields", JsonArray(listOf(JsonPrimitive("issues.pageInfo_or_nodes_or_totalCount"))))
            }
        )
        val repository = (response["data"] as? JsonObject)?.get("repository") as? JsonObject ?: contractFailure()
        val result = repository["issues"] as? JsonObject ?: contractFailure()
        val info = result["pageInfo"] as? JsonObject ?: contractFailure()
        val rawNodes = result["nodes"] as? JsonArray
        val valid = info["hasNextPage"] in setOf(JsonPrimitive(true), JsonPrimitive(false)) &&
            rawNodes != null &&
            rawNodes.all { node ->
                val row = node as? JsonObject
                (row?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() == true &&
                    (row?.get("number") as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.let { it > 0 } == true
            } &&
            (result["totalCount"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull?.let { it >= 0 } == true
        if (!valid) contractFailure()
        val more = info["hasNextPage"] == JsonPrimitive(true)
        val end = info.s("endCursor")
        val nodes = requireNotNull(rawNodes).filterIsInstance<JsonObject>()
        require(!more || nodes.isNotEmpty() && end.length in 1..512 && end != after) { "GitHub issue discovery did not advance its cursor." }
        val issues = nodes.map { node ->
            buildJsonObject {
                listOf("number", "title").forEach { key -> node[key]?.let { put(key, it) } }
                put("id", node["databaseId"] ?: node.getValue("id"))
                put("node_id", node.getValue("id"))
                put("state", node.s("state").lowercase())
                put("html_url", node["url"] ?: JsonNull)
                put("updated_at", node["updatedAt"] ?: JsonNull)
                put("created_at", node["createdAt"] ?: JsonNull)
                put("resource_type", "issue")
                (node["labels"] as? JsonObject)?.let { labels ->
                    (labels["nodes"] as? JsonArray)?.let { put("labels", it) }
                    put("labels_truncated", (labels["pageInfo"] as? JsonObject)?.get("hasNextPage") != JsonPrimitive(false))
                }
            }
        }
        return buildJsonObject {
            put("items", JsonArray(issues))
            put("potential_duplicates", GitHubIssueTriage.duplicateCandidates(issues))
            put("triage_queue", GitHubIssueIntelligence.inventory(issues, root.removePrefix("/repos/")))
            put("upstream_record_ids", JsonArray(nodes.mapNotNull { it["id"] }))
            put("upstream_returned", issues.size)
            put("returned", issues.size)
            put("page", page)
            put("per_page", perPage)
            put("resource_type", "issue")
            put("total_count", result["totalCount"] ?: JsonNull)
            put("has_more", more)
            put("traversal_state", if (more) "MORE" else "COMPLETE")
            put("empty", issues.isEmpty())
            if (more) {
                put(
                    "continuation",
                    JsonObject(
                        args + mapOf(
                            "action" to JsonPrimitive("list_issues"),
                            "page" to JsonPrimitive(page + 1),
                            "after" to JsonPrimitive("$scope:${page + 1}:$end"),
                            "state" to JsonPrimitive(state),
                            "per_page" to JsonPrimitive(perPage),
                            "sort" to JsonPrimitive(sort),
                            "direction" to JsonPrimitive(direction)
                        )
                    )
                )
            }
        }
    }

    private suspend fun branchContext(root: String, branch: String, graphQl: (suspend (String, JsonObject) -> JsonObject)?): JsonObject {
        val encoded = segment(branch)
        val path = "$root/branches/$encoded"
        fun revision(details: JsonObject?): String? = (details?.get("commit") as? JsonObject)?.s("sha")
            ?.takeIf { it.matches(Regex("[a-fA-F0-9]{40}")) && details?.s("name") == branch }
        var details = get(path) as? JsonObject
        repeat(2) {
            val head = revision(details)
            if (head == null) {
                return buildJsonObject {
                    details?.let { put("branch", it) }
                    put(
                        "policy",
                        buildJsonObject {
                            put("required_checks_state", "UNKNOWN")
                            put("required_checks_complete", false)
                        }
                    )
                    put("revision_state", "UNVERIFIED")
                }
            }
            val protection = observed("$path/protection")
            val rules = observedRules("$root/rules/branches/$encoded")
            val classicAbsent = if (graphQl != null &&
                GitHubStatusPolicyEvidence.completeRuleRows(rules) &&
                (protection["policy_response_observation"] as? JsonObject)?.s("kind") == "EXPLICIT_BRANCH_NOT_PROTECTED"
            ) {
                confirmClassicAbsence(root.removePrefix("/repos/"), branch, details, graphQl)
            } else {
                false
            }
            val after = get(path) as? JsonObject
            if (revision(after) == head) {
                return buildJsonObject {
                    put("branch", requireNotNull(after))
                    put("observed_head_sha", head)
                    put("revision_state", "MATCHED")
                    put("protection", protection)
                    put("rules", rules)
                    put("policy", branchPolicy(protection, rules, classicAbsent))
                    put("observed_at", System.currentTimeMillis())
                }
            }
            details = after
        }
        return buildJsonObject {
            details?.let { put("branch", it) }
            put("revision_state", "CHANGED_DURING_COLLECTION")
            put(
                "policy",
                buildJsonObject {
                    put("required_checks_state", "UNKNOWN")
                    put("required_checks_complete", false)
                }
            )
        }
    }

    private suspend fun observedRules(path: String): JsonObject {
        val first = observed(path)
        val initial = first["data"] as? JsonArray ?: return first
        if (initial.size > 30 || initial.distinct().size != initial.size) return JsonObject(first + ("complete" to JsonPrimitive(false)))
        val rows = initial.toMutableList()
        var page = initial
        for (number in 2..50) {
            if (page.size < 30) return JsonObject(first + ("data" to JsonArray(rows)))
            val next = observed("$path?per_page=30&page=$number")
            val nextRows = next["data"] as? JsonArray
            if (nextRows == null || nextRows.size > 30 || nextRows.distinct().size != nextRows.size || nextRows.any { it in rows }) {
                return JsonObject(first + mapOf("data" to JsonArray(rows), "complete" to JsonPrimitive(false)))
            }
            rows.addAll(nextRows)
            if (nextRows.size < 30) return JsonObject(first + ("data" to JsonArray(rows)))
            page = nextRows
        }
        return JsonObject(first + mapOf("data" to JsonArray(rows), "complete" to JsonPrimitive(false)))
    }

    private suspend fun confirmClassicAbsence(
        repository: String,
        branch: String,
        details: JsonObject?,
        graphQl: suspend (String, JsonObject) -> JsonObject
    ): Boolean {
        if (details?.s("name") != branch) return false
        val head = (details["commit"] as? JsonObject)?.s("sha") ?: return false
        if (!head.matches(Regex("[a-fA-F0-9]{40}"))) return false
        val response = try {
            graphQl(
                "query(\$owner:String!,\$repo:String!,\$ref:String!){repository(owner:\$owner,name:\$repo){nameWithOwner viewerPermission ref(qualifiedName:\$ref){name prefix target{oid} branchProtectionRule{id}}}}",
                buildJsonObject {
                    put("owner", repository.substringBefore('/'))
                    put("repo", repository.substringAfter('/'))
                    put("ref", "refs/heads/$branch")
                }
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return false
        }
        if ("errors" in response && response["errors"] != JsonArray(emptyList())) return false
        val repo = (response["data"] as? JsonObject)?.get("repository") as? JsonObject ?: return false
        val ref = repo["ref"] as? JsonObject ?: return false
        return repo.s("nameWithOwner").equals(repository, ignoreCase = true) &&
            repo.s("viewerPermission") == "ADMIN" &&
            ref.s("prefix") == "refs/heads/" &&
            ref.s("name") == branch &&
            (ref["target"] as? JsonObject)?.s("oid").equals(head, ignoreCase = true) &&
            ref["branchProtectionRule"] == JsonNull
    }

    private fun branchPolicy(protection: JsonObject, rules: JsonObject, classicAbsent: Boolean): JsonObject {
        val protectionAvailable = GitHubStatusPolicyEvidence.completeClassicProtection(protection)
        val rulesAvailable = GitHubStatusPolicyEvidence.completeRuleRows(rules)
        val required = mutableListOf<JsonElement>()
        val classic = ((protection["data"] as? JsonObject)?.get("required_status_checks") as? JsonObject)
        (classic?.get("contexts") as? JsonArray)?.let { required.addAll(it) }
        (classic?.get("checks") as? JsonArray)?.mapNotNull { (it as? JsonObject)?.get("context") }?.let { required.addAll(it) }
        (rules["data"] as? JsonArray)?.filterIsInstance<JsonObject>()?.filter { it.s("type") == "required_status_checks" }?.forEach { rule ->
            (((rule["parameters"] as? JsonObject)?.get("required_status_checks")) as? JsonArray)?.mapNotNull { (it as? JsonObject)?.get("context") }?.let { required.addAll(it) }
        }
        val complete = (protectionAvailable || classicAbsent) && rulesAvailable
        val checkDetails = (classic?.get("checks") as? JsonArray).orEmpty() +
            (rules["data"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                .filter { it.s("type") == "required_status_checks" }
                .flatMap { ((it["parameters"] as? JsonObject)?.get("required_status_checks") as? JsonArray).orEmpty() }
        return buildJsonObject {
            put("protection_available", protectionAvailable)
            if (classicAbsent) put("classic_absence_verified_at_branch_head", true)
            put("rules_available", rulesAvailable)
            put(
                "required_checks_state",
                if (!complete) {
                    "UNKNOWN"
                } else if (required.isEmpty()) {
                    "VERIFIED_NONE"
                } else {
                    "VERIFIED_PRESENT"
                }
            )
            put("observed_required_checks", JsonArray(required.distinct()))
            put("required_check_details", JsonArray(checkDetails.filterIsInstance<JsonObject>().distinct()))
            (protection["data"] as? JsonObject)?.get("required_pull_request_reviews")?.let { put("required_pull_request_reviews", it) }
            (protection["data"] as? JsonObject)?.get("required_conversation_resolution")?.let { put("required_conversation_resolution", it) }
            val activeRules = (rules["data"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
            val pullRules = activeRules.filter { it.s("type") == "pull_request" }
                .mapNotNull { it["parameters"] as? JsonObject }
            put("pull_request_rules", JsonArray(pullRules.distinct()))
            put("active_rule_types", JsonArray(activeRules.mapNotNull { it["type"] }.distinct()))
            put(
                "strict_update_observed",
                classic?.get("strict") == JsonPrimitive(true) ||
                    activeRules.any {
                        it.s("type") == "required_status_checks" &&
                            (it["parameters"] as? JsonObject)?.get("strict_required_status_checks_policy") == JsonPrimitive(true)
                    }
            )
            put("required_checks_complete", complete)
            put("interpretation", if (complete) "Classic protection and applicable rules were verified. Observed check results are independent of this requirement policy." else "One or more policy endpoints were unavailable. Branch metadata protected=false or an empty available rules list cannot establish that no checks are required.")
        }
    }

    private fun page(value: JsonElement, action: String, args: JsonObject, page: Int): JsonObject = buildJsonObject {
        val items = value.jsonArray
        put("items", items)
        put("page", page)
        put("returned", items.size)
        val link = pageMetadata(value, page, 30)
        val more = link?.get("has_more") == JsonPrimitive(true) || link == null && items.size == 30
        put("has_more", more)
        put("complete", !more && link?.get("complete") != JsonPrimitive(false))
        link?.forEach { (key, field) -> put(key, field) }
        if (more) put("continuation", JsonObject(args + mapOf("action" to JsonPrimitive(action), "page" to JsonPrimitive(page + 1))))
    }
}
