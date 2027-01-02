package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportContext
import dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule
import dev.chungjungsoo.gptmobile.data.github.githubOperationFamily
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** Host validation shared by native callbacks and ordinary tools. Never guesses identifiers. */
internal object ToolArgumentValidator {
    /** Legacy receipts continue through the existing schema and no-effect checks. */
    fun compatibleSource(receipt: JsonObject): Boolean =
        receipt["argument_validator_source"]?.let { it == JsonPrimitive(dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.VALIDATOR_SOURCE_DIGEST) } ?: true

    fun admission(arguments: JsonObject, presented: AgentToolDefinition, executor: AgentToolDefinition): Pair<AgentToolDefinition, List<String>> {
        val presentedErrors = errors(arguments, presented.inputSchema)
        if (presentedErrors.isNotEmpty() || presented.inputSchema == executor.inputSchema) return presented to presentedErrors
        val underlying = presented.copy(inputSchema = executor.inputSchema, schemaProjection = null)
        return underlying to errors(arguments, underlying.inputSchema)
    }

    fun errors(arguments: JsonObject, schema: JsonObject): List<String> = validate(arguments, schema, "$", 0).take(12)

    /** Give the model the failed constraint, never a second copy of the whole tool catalog. */
    fun repairMessage(toolName: String, errors: List<String>, schema: JsonObject, arguments: JsonObject? = null): String {
        val guidance = when (toolName.githubOperationFamily()) {
            ProgressiveToolCatalog.NAME -> if (arguments?.get("action") == JsonPrimitive(GitHubSavedQuerySelection.ACTION) &&
                GitHubSavedQuerySelection.alternative in (schema["anyOf"] as? JsonArray).orEmpty()
            ) {
                "Use saved_query with an array of exact visible tool names from one connection. Each must support captured records. " +
                    "Inspect local contracts with catalog_only=true and no action. Each query still requires its own issued view_cursor. "
            } else {
                "Search with {\"query\":\"GitHub pull requests\",\"catalog_only\":true} or use {} for the first inventory page. " +
                    "Only inspect an action with names:[one exact returned tool name] and a string action. A names string or action by itself is invalid. " +
                    "For later pages copy continuation_call exactly, including its inventory version. "
            }
            "read_url" ->
                "For a fresh web page, send the URL and preserve any domain filters. Omit document selectors on web pages. " +
                    "For document continuation copy nextReadArguments exactly from the previous result. Never guess an offset or digest. " +
                    "A PDF page starts at 1 and documentPageLimit must be 1 to 100. "
            "github_write" ->
                "Each files item must contain its own non-empty repository-relative path. " +
                    "For a replacement supply path and complete content; for a deletion supply path, delete=true and the observed expected_blob_sha. " +
                    "Use the observed expected_head_sha and the observed blob SHA for existing files. Find missing paths and SHAs with GitHub read/search; do not guess them. "
            "github_pr" -> when {
                arguments?.get("review_inventory") == JsonPrimitive(true) ->
                    GitHubActionSchema.PR_INVENTORY_GUIDANCE + " A corrected headers read only discovers pins; a corrected inventory read does not inspect separately requested health, checks or patch bodies. " +
                        "If the observed count exceeds the REST file limit, retain incomplete inventory coverage and use an authorized pinned comparison/source route instead of repeating this request. "
                arguments?.get("action") != JsonPrimitive("list") && errors.any { "pull_number" in it } ->
                    "Use action=list to discover an existing pull_number before headers, context, comments or reviews. " +
                        "Use the exact field name pull_number, not number or pr_number. Writes need the observed expected_head_sha. "
                else -> ""
            }
            "github_read" ->
                "Supply a retained evidence_id or one to eight ranges with an observed repository-relative path and start_line>=1. " +
                    "If the path is unknown, search the selected repository and copy the returned source_read_call. " +
                    "Choose either max_lines (1..2000) or end_line, never both; omit both for a bounded default read. end_line=-1 means bounded EOF. " +
                    "Use commit_sha for an immutable revision; resolve a symbolic ref through github_context before reading. Do not discard the requested ref. "
            "github_ci" ->
                "Use only the declared fields for the selected action. Runs filters use status; returned runs include conclusion. " +
                    "For failed runs set status=failure. For logs, use the job_id from action=jobs for the matching run and attempt. Find the run_id with action=runs on the requested head. " +
                    "Use positive ordered start_line/end_line spanning at most 2000 lines; read longer logs in successive windows. "
            "github_watch_checks" ->
                "Use github_ci action=runs with head_sha to discover a run_id, or github_pr action=list to discover a pr_number. " +
                    "For all checks on an observed commit, pass all_checks=true and its exact commit_sha. "
            "github_decide" ->
                "Supply question and 2-4 options. Each option must contain label and may include detail (text) and enter_value (boolean). " +
                    "Use recommended only as a zero-based index. Keep the original question, choices and order. "
            "github_context" ->
                "For action=changes, provide the observed base_sha and pin commit_sha to the intended head. Discover the changes action if the current schema omits it. " +
                    "For repositories or commit_search, a non-blank query is required. For a known owner, repo and ref, use status to inspect that exact target. " +
                    "For saved content use the exact view_cursor from continuation_call, optionally with the declared view_query to query captured records. " +
                    "For a fresh page use per_page=1..100. Do not copy an action from a different request. "
            "github_issue" ->
                "For issue inventory continuations, copy the exact continuation_call including its after cursor, filters and page size. " +
                    "A correction to page=1 with verify_live=true starts a new inventory; retain earlier partial results without claiming complete coverage. "
            "github_search" ->
                "Use action=search, search_repository or search_code with query. Do not send per_page: " +
                    "github_search does not accept it. max_new_blobs must be 1..100 (omit for the default); it is not a remote page size. " +
                    "Use commit_sha to pin source searches. For a symbolic ref, first inspect github_context action=status with the same ref. " +
                    "pattern_match is not a supported field. Select a declared mode explicitly; unsupported search semantics are never silently discarded. " +
                    "For another page, use the last result's exact continuation_call. "
            "repository_graph" -> if (arguments?.get("action") == JsonPrimitive("diff")) {
                "Diff requires options.base_sha with the exact observed 40-character lowercase commit SHA. " +
                    "Resolve the intended comparison base first; both revisions must be indexed on the selected Gateway. Do not guess a base or replace the selected head. "
            } else {
                ""
            }
            else -> ""
        }
        val declared = (schema["properties"] as? JsonObject).orEmpty().keys.sorted().joinToString(", ").take(1000)
        val choices = (schema["properties"] as? JsonObject).orEmpty().filterKeys { it in setOf("action", "mode") }
            .mapNotNull { (field, value) ->
                val options = ((value as? JsonObject)?.get("enum") as? JsonArray)?.filterIsInstance<JsonPrimitive>() ?: return@mapNotNull null
                "$field=" + options.take(24).joinToString("|") { it.content }
            }.joinToString("; ").take(1000)
        val cursorGuidance = if (arguments != null && jobsReadWithoutCursor(toolName, arguments) != null) {
            "For a fresh jobs list, use action=jobs and the observed run_id. For a saved page, copy the exact cursor-only call from that run's jobs result. "
        } else if (arguments?.containsKey("view_cursor") == true) {
            "A saved view accepts the issued view_cursor by itself, or with the declared view_query for a local captured-record query. Copy the exact continuation_call.arguments; never invent a cursor or combine it with remote selectors such as action, owner, repo, page, branch or query. "
        } else {
            ""
        }
        return "Invalid arguments. " + errors.joinToString("; ").take(3000) +
            ". No action was dispatched. " + cursorGuidance + guidance + "Submit one corrected proposal with a new call ID. " +
            "Declared fields: " + declared + if (choices.isBlank()) "" else ". Allowed choices: $choices"
    }

    private fun watchSelectorRecovery(toolName: String, arguments: JsonObject): JsonObject? {
        if (toolName.githubOperationFamily() != "github_watch_checks" ||
            GitHubOperationArguments.wholeCommitWatch(arguments) ||
            arguments.keys.any { it !in setOf("owner", "repo", "commit_sha", "wait_timeout_seconds", "follow_pr", "all_checks") } ||
            ("owner" in arguments) != ("repo" in arguments) ||
            listOf("owner", "repo").any { key -> key in arguments && (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content.isNullOrBlank() }
        ) {
            return null
        }
        val sha = arguments["commit_sha"]
        if (sha != null && (sha as? JsonPrimitive)?.takeIf { it.isString }?.content?.matches(Regex("[a-fA-F0-9]{40}")) != true) return null
        val operation = if (sha == null) "github_context" else "github_ci"
        val related = operation + toolName.removePrefix("github_watch_checks")
        val discovery = buildJsonObject {
            arguments.filterKeys { it in setOf("owner", "repo", "commit_sha") }.forEach { (key, value) -> put(key, value) }
            if (sha == null) {
                put("action", "status")
            } else {
                put("action", "runs")
                put("page", 1)
                put("per_page", 100)
            }
        }
        if (errors(discovery, GitHubOperationTool.definition(operation, related).inputSchema).isNotEmpty()) return null
        return buildJsonObject {
            put("tool", related)
            put("arguments", discovery)
        }
    }

    /** A safe read recipe is constructed from the actual registered schema; no ID is inferred. */
    fun rejection(callId: String, toolName: String, arguments: JsonObject, schema: JsonObject, validationErrors: List<String> = errors(arguments, schema), readRules: Set<dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.ReadRule> = emptySet(), ciRejections: Set<dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.CiRejection> = emptySet(), searchValidationOwner: GitHubSearchValidationEvidence.Owner? = null, catalog: ProgressiveToolCatalog? = null): AgentToolResult {
        val selectors = catalog?.singleActionSelectors(arguments).orEmpty()
        val localSelection = if (toolName == ProgressiveToolCatalog.NAME) catalog?.localAcquisitionCorrection(arguments) else null
        val operation = toolName.githubOperationFamily()
        val selector = selectorProblem(operation, arguments, schema)
        val prConstraints = ciRejections.takeIf { operation == "github_pr" }.orEmpty()
        val receipt = rejectionReceipt(operation, arguments, schema, validationErrors, selector, prConstraints)
        val jobRead = if (selector?.field == "job_id") ciJobDiscovery(arguments) else null
        val selectJobRead = jobRead != null && errors(jobRead, schema).isNotEmpty()
        val selectComparison = operation == "github_context" &&
            arguments["action"] == JsonPrimitive("changes") &&
            arguments.keys.all { it in setOf("owner", "repo", "action", "base_sha", "commit_sha", "include_patches", "verify_live") } &&
            ("owner" in arguments) == ("repo" in arguments) &&
            toolName.length in 1..160 &&
            (((schema["properties"] as? JsonObject)?.get("action") as? JsonObject)?.get("enum") as? JsonArray)
                ?.let { it.isNotEmpty() && JsonPrimitive("changes") !in it } == true
        // A projected or stale contract may reject a valid symbolic ref. Reacquire
        // the requested action locally without rewriting the owner, repo or ref.
        val refAction = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        val selectRefRead = operation == "github_context" &&
            refAction in setOf("status", "resolve", "branch", "branches", "commits", "commit", "checks", "repository", "index") &&
            toolName.length in 1..160 &&
            arguments.keys == setOf("action", "owner", "repo", "ref") &&
            arguments.values.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() } &&
            (receipt["invalid_field_classes"] as? JsonArray).orEmpty().any { it in setOf(JsonPrimitive("PATTERN_MISMATCH"), JsonPrimitive("INVALID_ENUM")) } &&
            GitHubActionSchema.project(GitHubOperationTool.definition(toolName.substringBefore("__"), toolName), requireNotNull(refAction))
                ?.let { errors(arguments, it.inputSchema).isEmpty() } == true
        val savedView = canonicalSavedViewCorrection(toolName, arguments, schema)
        val correction = when {
            selectors.isNotEmpty() -> null
            localSelection != null -> localSelection
            savedView != null -> savedView
            // Reacquire only the same local action schema. The new proposal
            // must still provide the requested baseline on the same connection.
            selectJobRead || selectComparison || selectRefRead -> buildJsonObject {
                put("names", JsonArray(listOf(JsonPrimitive(toolName))))
                put("action", if (selectJobRead) requireNotNull(jobRead).getValue("action") else arguments.getValue("action"))
                put("catalog_only", true)
            }
            selector?.field == "job_id" -> jobRead
            else -> discoveryCorrection(toolName, arguments, schema)
        }
        val watchRecovery = watchSelectorRecovery(toolName, arguments)
        val rejected = AgentToolResult(
            callId,
            ToolResultContent.Json(
                buildJsonObject {
                    put("schema", "gptmobile.arguments.v2")
                    put("operation", toolName)
                    val message = repairMessage(toolName, validationErrors, schema, arguments)
                    put(
                        "message",
                        when {
                            selectors.isNotEmpty() -> "$message Use each correction_calls entry once with a fresh call ID to inspect its local action schema. These lookups do not execute repository operations; reuse selected contracts instead of rediscovering them."
                            watchRecovery != null -> "$message Use recovery_call to discover the watch target in the selected repository."
                            correction != null -> "$message Copy correction_call.tool and correction_call.arguments exactly with a fresh call ID; do not invent fields."
                            else -> message
                        }
                    )
                    put("validation_errors", JsonArray(validationErrors.map(::JsonPrimitive)))
                    put("state", "PRECHECK_REJECTED")
                    put("dispatched", false)
                    put("retryable", false)
                    put("corrected_proposal_limit", selectors.size.coerceAtLeast(1))
                    if (localSelection != null) {
                        val unknown = (arguments["names"] as JsonArray) - (localSelection["names"] as? JsonArray).orEmpty().toSet()
                        if (unknown.isNotEmpty()) put("unknown_names", JsonArray(unknown))
                    }
                    if (selectors.isNotEmpty()) {
                        put(
                            "correction_calls",
                            JsonArray(
                                selectors.map { selectorArguments ->
                                    buildJsonObject {
                                        put("tool", toolName)
                                        put("arguments", selectorArguments)
                                    }
                                }
                            )
                        )
                    }
                    watchRecovery?.let { put("recovery_call", it) }
                    if (selector != null) {
                        put("reason", receipt.getValue("reason_code"))
                        put(
                            if (selector.missing) "missing_fields" else "invalid_fields",
                            JsonArray(listOf(JsonPrimitive(selector.field)))
                        )
                        put(
                            "required_selector",
                            buildJsonObject {
                                put("field", selector.field)
                                put("type", "positive_integer")
                                put("source", selector.source)
                                put("discovery_action", selector.discoveryAction)
                            }
                        )
                    }
                    if (correction != null) {
                        put(
                            "correction_call",
                            buildJsonObject {
                                put("tool", if (selectJobRead || selectComparison || selectRefRead) ProgressiveToolCatalog.NAME else toolName)
                                put("arguments", correction)
                            }
                        )
                    }
                }
            ),
            true,
            errorCode = "INVALID_ARGUMENTS",
            dispatched = false,
            executionReceipt = JsonObject(
                receipt + buildJsonObject {
                    val nestedUnknown = if (operation == "github_read") {
                        (arguments["ranges"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                            .flatMap { it.keys - GitHubOperationArguments.readRangeFields }.toSet()
                    } else {
                        emptySet()
                    }
                    val missingSourceSelector = operation == "github_read" && listOf("ranges", "evidence_id", "view_cursor").none(arguments::containsKey)
                    val effectiveReadRules = readRules +
                        (if (nestedUnknown.isEmpty()) emptySet() else setOf(GitHubOperationArguments.ReadRule.RANGE_FIELDS)) +
                        (if (missingSourceSelector) setOf(GitHubOperationArguments.ReadRule.SOURCE_REQUIRED) else emptySet())
                    if (operation == "github_read") {
                        (arguments["ranges"] as? JsonArray)?.let { ranges ->
                            put("read_range_count", ranges.size)
                            val failures = ranges.filterIsInstance<JsonObject>().map(GitHubOperationArguments::readWindowFailures).filter { it.isNotEmpty() }
                            put("read_invalid_window_count", failures.size)
                            if (failures.isNotEmpty()) put("read_window_rejections", JsonArray(failures.flatten().distinct().map(::JsonPrimitive)))
                        } ?: put("read_invalid_window_count", 0)
                    }
                    if (effectiveReadRules.isNotEmpty()) {
                        put("semantic_read_rules", JsonArray(effectiveReadRules.map { JsonPrimitive(it.name) }))
                    }
                    val declaredFields = (schema["properties"] as? JsonObject).orEmpty().keys
                    put("argument_validation_call_id", callId)
                    put("argument_validation_tool", toolName)
                    put("argument_validator_source", dev.chungjungsoo.gptmobile.data.audit.AppAuditSourceInventory.VALIDATOR_SOURCE_DIGEST)
                    put("argument_validation_schema_fingerprint", ToolContractFingerprint.schema(schema))
                    put(
                        "argument_validation_types",
                        buildJsonObject {
                            for (field in arguments.keys.asSequence().filter(declaredFields::contains).sorted().take(16)) {
                                val value = arguments[field] ?: continue
                                put(
                                    field,
                                    when (value) {
                                        JsonNull -> "null"
                                        is JsonArray -> "array"
                                        is JsonObject -> "object"
                                        is JsonPrimitive -> if (value.isString) {
                                            "string"
                                        } else if (value.booleanOrNull != null) {
                                            "boolean"
                                        } else {
                                            "number"
                                        }
                                    }
                                )
                            }
                        }
                    )
                    if (schema["additionalProperties"] == JsonPrimitive(false)) {
                        val hashes = arguments.keys.asSequence().filterNot(declaredFields::contains).sorted().take(8)
                            .mapNotNull { IssueReportContext.identifierHash("undeclared-tool-field", it) }.map(::JsonPrimitive).toList()
                        if (hashes.isNotEmpty()) put("unknown_field_hashes", JsonArray(hashes))
                    }
                    val unknownFields = if (schema["additionalProperties"] == JsonPrimitive(false)) {
                        arguments.keys.filter { it !in declaredFields && it in dev.chungjungsoo.gptmobile.data.diagnostics.IssueReportIncidentCapsule.fieldNames }
                    } else {
                        emptyList()
                    }
                    val ci = ciRejections.takeIf { toolName.githubOperationFamily() == "github_ci" }.orEmpty()
                        .filter { it.fields.isNotEmpty() && it.fields.all(declaredFields::contains) }
                    if (ci.isNotEmpty()) put("semantic_ci_rules", JsonArray(ci.map { it.rule.name }.distinct().sorted().map(::JsonPrimitive)))
                    val prFields = prConstraints.flatMap { it.fields }.filter { it in declaredFields && it in IssueReportIncidentCapsule.fieldNames }
                    val missingWatchSelector = operation == "github_watch_checks" && "view_cursor" !in arguments && GitHubOperationArguments.watchSelectors.none(arguments::containsKey) && !GitHubOperationArguments.wholeCommitWatch(arguments)
                    val watchFields = if (missingWatchSelector) GitHubOperationArguments.watchSelectors else emptyList()
                    val fields = (
                        unknownFields + nestedUnknown.filter { it in IssueReportIncidentCapsule.fieldNames } +
                            effectiveReadRules.flatMap { it.fields.asList() } + ci.flatMap { it.fields } + prFields + watchFields
                        ).distinct().sorted()
                    if (fields.isNotEmpty()) put("validation_field_names", JsonArray(fields.take(12).map(::JsonPrimitive)))
                }
            )
        )
        return searchValidationOwner?.capture(rejected, toolName, arguments, schema) ?: rejected
    }

    /** Typed cause and constraint classes; no argument values enter public diagnostic fields. */
    private fun rejectionReceipt(operation: String, arguments: JsonObject, schema: JsonObject, validationErrors: List<String>, selector: SelectorProblem?, prConstraints: Set<GitHubOperationArguments.CiRejection>): JsonObject {
        val properties = (schema["properties"] as? JsonObject).orEmpty()
        val missing = (schema["required"] as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>()
            .filter { it.isString && it.content !in arguments }.map { it.content }.toMutableSet()
        val invalid = properties.mapNotNull { (field, raw) ->
            val value = arguments[field] ?: return@mapNotNull null
            val constraint = raw as? JsonObject ?: return@mapNotNull null
            field.takeIf { validate(value, constraint, "$", 0).isNotEmpty() }
        }.toMutableSet()
        selector?.let { if (it.missing) missing += it.field else invalid += it.field }
        val classes = linkedSetOf<String>()
        validate(arguments, schema, "$", 0, classes)
        for (constraint in prConstraints) {
            for (field in constraint.fields) {
                if (field !in properties) continue
                if (field !in arguments) {
                    missing += field
                    classes += "MISSING_REQUIRED"
                } else {
                    invalid += field
                    classes += when (constraint.rule) {
                        GitHubOperationArguments.CiRule.MISSING_SELECTOR -> "EMPTY_STRING"
                        GitHubOperationArguments.CiRule.POSITIVE_ID -> "OUT_OF_RANGE"
                        else -> "COMPOSITE_CONSTRAINT"
                    }
                }
            }
        }
        val requiredContextField = GitHubOperationArguments.contextPrerequisites[(arguments["action"] as? JsonPrimitive)?.content]
        if (operation == "github_context" && requiredContextField != null && "view_cursor" !in arguments && requiredContextField in properties) {
            when (val value = arguments[requiredContextField]) {
                null -> {
                    missing += requiredContextField
                    // Prefer the exact missing prerequisite to a generic failed anyOf
                    // when no other constraint failed.
                    if (classes == setOf("COMPOSITE_CONSTRAINT", "MISSING_REQUIRED")) classes.remove("COMPOSITE_CONSTRAINT")
                    classes += "MISSING_REQUIRED"
                }
                else -> when {
                    value !is JsonPrimitive || !value.isString -> {
                        invalid += requiredContextField
                        classes += "WRONG_TYPE"
                    }
                    value.content.isBlank() -> {
                        invalid += requiredContextField
                        classes += "EMPTY_STRING"
                    }
                }
            }
        }
        selector?.let {
            val value = arguments[it.field] as? JsonPrimitive
            classes += when {
                it.missing -> "MISSING_REQUIRED"
                value != null && !value.isString && value.content.toBigDecimalOrNull() != null -> "OUT_OF_RANGE"
                else -> "WRONG_TYPE"
            }
        }
        fun fieldNames(fields: Set<String>) = JsonArray(
            fields.filter { it.matches(Regex("[A-Za-z_][A-Za-z0-9_]{0,63}")) }.sorted().take(12).map(::JsonPrimitive)
        )
        return buildJsonObject {
            put("failed_stage", "tool_precheck")
            put("dispatched", false)
            put("retryable", false)
            put("requires_reconciliation", false)
            put("reason_code", selector?.reason ?: if (errors(arguments, schema).isEmpty()) "TOOL_ARGUMENT_CONSTRAINT_REJECTED" else "TOOL_ARGUMENT_SCHEMA_REJECTED")
            put("validation_error_count", validationErrors.size)
            put("tool_schema_hash", ToolContractFingerprint.schema(schema))
            put("missing_field_count", missing.size)
            put("invalid_field_count", invalid.size)
            if (classes.isNotEmpty()) put("invalid_field_classes", JsonArray(classes.sorted().map(::JsonPrimitive)))
            put("validation_field_scope", "TOP_LEVEL_AND_KNOWN_SELECTOR")
            if (missing.isNotEmpty()) put("missing_fields", fieldNames(missing))
            if (invalid.isNotEmpty()) put("invalid_fields", fieldNames(invalid))
            if (schema["additionalProperties"] == JsonPrimitive(false)) put("unknown_field_count", arguments.keys.count { it !in properties })
        }
    }

    private fun readUrlCorrection(arguments: JsonObject, schema: JsonObject): JsonObject? {
        val declared = schema["properties"] as? JsonObject ?: return null
        val corrected = mutableMapOf<String, JsonElement>()
        for ((key, value) in arguments) {
            // The server publishes camelCase fields. A snake_case spelling can be mapped only
            // when every field still has one unique destination in the actual reader schema.
            val name = if (key in declared) {
                key
            } else {
                declared.keys.singleOrNull {
                    key.contains('_') && key.replace("_", "").equals(it, ignoreCase = true)
                } ?: return null
            }
            if (name in corrected) return null
            val type = ((declared[name] as? JsonObject)?.get("type") as? JsonPrimitive)?.content
            val literal = (value as? JsonPrimitive)?.takeIf { it.isString }?.content
            if (name == "expectedDocumentSha256" && literal != null && literal.matches(Regex("[a-fA-F0-9]{64}"))) {
                corrected[name] = JsonPrimitive(literal.lowercase())
                continue
            }
            corrected[name] = when (type) {
                "boolean" -> literal?.toBooleanStrictOrNull()?.let(::JsonPrimitive) ?: value
                "integer" -> literal?.toLongOrNull()?.takeIf { it.toString() == literal }?.let(::JsonPrimitive) ?: value
                else -> value
            }
        }
        return JsonObject(corrected).takeIf { it != arguments && errors(it, schema).isEmpty() }
    }

    /** Remove incompatible remote selectors while preserving the exact opaque saved handle. */
    internal fun canonicalSavedViewCorrection(toolName: String, arguments: JsonObject, schema: JsonObject): JsonObject? {
        val cursor = (arguments["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (GitHubSavedReadProgress.cursor(cursor) == null) return null
        // A model may fill a missing handle with an explicit placeholder.
        // Never promote that marker into a saved-page proposal. The separate
        // CI recipe still requires a pinned SHA or an observed positive run ID.
        if (cursor.substringBefore(':').lowercase(java.util.Locale.ROOT) in setOf("unknown", "unissued", "unverified", "missing", "null", "undefined", "none")) return null
        val properties = schema["properties"] as? JsonObject ?: return null
        if ("view_cursor" !in properties || arguments.keys.all { it in setOf("view_cursor", "view_query") }) return null
        // No decoding, casing, numeric coercion or newly invented cursor. The
        // executor must still resolve the retained handle under current authority.
        val corrected = JsonObject(arguments.filterKeys { it == "view_cursor" || it == "view_query" && "view_query" in properties })
        return corrected.takeIf {
            it != arguments &&
                errors(it, schema).isEmpty() &&
                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(toolName, it)
        }
    }

    /** Decode only one bounded, flat, distinct list. A JSON-shaped scalar is never a tool name. */
    internal fun encodedDiscoveryNames(value: JsonElement?): JsonArray? {
        val literal = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (literal.length !in 2..2048 || !literal.trimStart().startsWith("[")) return null
        val decoded = runCatching { Json.parseToJsonElement(literal) }.getOrNull() as? JsonArray ?: return null
        if (decoded.size !in 1..12 || decoded.distinct().size != decoded.size) return null
        return decoded.takeIf { names ->
            names.all { name -> name is JsonPrimitive && name.isString && name.content.isNotBlank() && name.content.length <= 160 }
        }
    }

    /** Only the initial, fully pinned inventory can lose redundant first-page controls.
     * Header discovery, separate check/file requests and continued scans require a new proposal. */
    internal fun pinnedInventoryRead(definition: AgentToolDefinition, arguments: JsonObject): JsonObject? {
        if (arguments["review_inventory"] != JsonPrimitive(true) ||
            definition.name.githubOperationFamily() != "github_pr" ||
            "page" !in arguments &&
            "per_page" !in arguments
        ) {
            return null
        }
        val selected = definition.githubSelectedRepository?.takeIf { it.isNotBlank() } ?: return null
        fun string(key: String) = (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
        if ("owner" in arguments || "repo" in arguments) {
            val owner = string("owner") ?: return null
            val repo = string("repo") ?: return null
            if (!selected.equals("$owner/$repo", ignoreCase = true)) return null
        }
        for (key in listOf("expected_head_sha", "expected_base_sha")) {
            val pin = string(key) ?: return null
            if (pin.length != 40 || pin.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        }
        val corrected = reviewInventoryCorrection(definition.name, arguments, definition.inputSchema) ?: return null
        return corrected.takeIf { it == arguments - "page" - "per_page" }
    }

    /** Propose a read without inventing revision pins. Only pinnedInventoryRead can apply it automatically. */
    private fun reviewInventoryCorrection(toolName: String, arguments: JsonObject, schema: JsonObject): JsonObject? {
        if (arguments["action"] != JsonPrimitive("context") || arguments["review_inventory"] != JsonPrimitive(true)) return null
        val displayFields = setOf("include_health", "include_checks", "include_files", "include_patches")
        val pagingFields = setOf("page", "per_page", "check_page")
        val scopeFields = setOf("action", "owner", "repo", "pull_number", "verify_live", "response_detail")
        val pinFields = setOf("expected_head_sha", "expected_base_sha")
        if (arguments.keys.any { it !in scopeFields + pinFields + displayFields + pagingFields + "review_inventory" }) return null
        if (("owner" in arguments) != ("repo" in arguments)) return null
        if (listOf("owner", "repo").any { key ->
                key in arguments && (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() != true
            }
        ) {
            return null
        }
        if ((arguments["pull_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 0 } != true) return null
        // Do not silently reset an advanced or opaque continuation.
        if (listOf("page", "check_page").any { key -> arguments[key] !in setOf(null, JsonPrimitive(1)) }) return null
        if ("per_page" in arguments && (arguments["per_page"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it in 1..100 } != true) return null
        if (displayFields.any { field -> arguments[field] !in setOf(null, JsonPrimitive(true), JsonPrimitive(false)) }) return null
        val pins = pinFields.count { it in arguments }
        val corrected = when (pins) {
            0 -> JsonObject(arguments.filterKeys { it in scopeFields } + ("action" to JsonPrimitive("headers")))
            2 -> JsonObject(arguments - (displayFields + pagingFields))
            else -> return null // A partial explicit pin must not be discarded or guessed.
        }
        return corrected.takeIf {
            it != arguments &&
                errors(it, schema).isEmpty() &&
                GitHubOperationArguments.errors("github_pr", it).isEmpty() &&
                dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(toolName, it)
        }
    }

    private fun discoveryCorrection(toolName: String, arguments: JsonObject, schema: JsonObject): JsonObject? {
        // A choice is never submitted on the user's behalf. Offer only an
        // unambiguous description-to-detail rename as a new proposal.
        if (toolName == "github_decide") {
            val options = arguments["options"] as? JsonArray ?: return null
            if (options.size !in 2..4) return null
            val corrected = options.map { item ->
                val option = item as? JsonObject ?: return null
                val description = option["description"] ?: return@map option
                if ("detail" in option) return null
                JsonObject(option - "description" + ("detail" to description))
            }
            val candidate = JsonObject(arguments + ("options" to JsonArray(corrected)))
            return candidate.takeIf { it != arguments && errors(it, schema).isEmpty() }
        }
        if (toolName == ProgressiveToolCatalog.NAME &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only", "repository_hint") } &&
            arguments["catalog_only"] in setOf(null, JsonPrimitive(true)) &&
            ("repository_hint" !in arguments || arguments["action"] == JsonPrimitive(GitHubSavedQuerySelection.ACTION) && RepositoryToolHint.parse(arguments) != null)
        ) {
            val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 160 }
            val names = arguments["names"] as? JsonArray
            if (action != null &&
                names != null &&
                names.size in 2..12 &&
                names.distinct().size == names.size &&
                names.all { it is JsonPrimitive && it.isString && it.content.isNotBlank() && it.content.length <= 160 }
            ) {
                // Mixed tool families need their own declared actions. Offer an
                // explicit contract lookup that preserves every requested name;
                // never silently select one name or execute the requested action.
                val discovery = JsonObject(arguments - "action" + ("catalog_only" to JsonPrimitive(true)))
                return discovery.takeIf { errors(it, schema).isEmpty() }
            }
        }
        if (toolName == ProgressiveToolCatalog.NAME &&
            arguments.keys.all { it in setOf("query", "names", "action", "catalog_only") } &&
            arguments["catalog_only"] in setOf(null, JsonPrimitive(true)) &&
            arguments["names"] in setOf(null, JsonNull)
        ) {
            val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 160 }?.content
            val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }?.content
            if (action != null && (arguments["query"] in setOf(null, JsonNull) || query != null)) {
                val discovery = buildJsonObject {
                    put("query", query ?: action)
                    put("catalog_only", true)
                }
                return discovery.takeIf { errors(it, schema).isEmpty() }
            }
        }
        if (toolName == ProgressiveToolCatalog.NAME &&
            arguments.keys.all { it in setOf("query", "names", "catalog_only") } &&
            arguments["catalog_only"] in setOf(null, JsonPrimitive(true))
        ) {
            val name = (arguments["names"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() && it.content.length <= 2048 }
            val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() }
            if (name != null && (query != null || arguments["query"] in setOf(null, JsonNull))) {
                // This is a new local discovery proposal, not automatic scalar-name authorization.
                // Apply the array envelope limit independently of the individual-name limit.
                // Preserve a plain literal as one name; never split it or infer a replacement.
                val discoveryNames = if (name.content.trimStart().startsWith("[")) {
                    encodedDiscoveryNames(name) ?: return null
                } else {
                    if (name.content.length > 160) return null
                    JsonArray(listOf(name))
                }
                val discovery = buildJsonObject {
                    put("names", discoveryNames)
                    query?.let { put("query", it) }
                    put("catalog_only", true)
                }
                return discovery.takeIf { errors(it, schema).isEmpty() }
            }
        }
        if (toolName == ProgressiveToolCatalog.NAME && arguments.keys.all { it in setOf("query", "names") }) {
            val selectors = JsonObject(arguments.filterValues { it != JsonNull })
            return selectors.takeIf { it != arguments && errors(it, schema).isEmpty() }
        }
        if (toolName == "read_url") return readUrlCorrection(arguments, schema)
        val operation = toolName.githubOperationFamily()
        if (operation == "github_context" &&
            arguments["action"] == JsonPrimitive("repositories") &&
            arguments.keys == setOf("action", "owner", "repo", "ref") &&
            listOf("owner", "repo", "ref").all { (arguments[it] as? JsonPrimitive)?.takeIf { value -> value.isString }?.content?.isNotBlank() == true }
        ) {
            // An exact repository/ref cannot substitute for free-text discovery.
            // Offer a new read on this connection without selecting another branch.
            val status = JsonObject(arguments + ("action" to JsonPrimitive("status")))
            return status.takeIf {
                errors(it, schema).isEmpty() &&
                    GitHubOperationArguments.errors(operation, it).isEmpty() &&
                    dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(toolName, it)
            }
        }
        if (operation == "github_pr") {
            reviewInventoryCorrection(toolName, arguments, schema)?.let { return it }
        }
        if (operation == "github_issue") {
            GitHubIssuePageRestart.proposal(arguments)?.let { proposal ->
                return proposal.takeIf {
                    errors(it, schema).isEmpty() &&
                        GitHubOperationArguments.errors(operation, it).isEmpty() &&
                        dev.chungjungsoo.gptmobile.data.permissions.GitHubAuthorizationBoundary.isReplayableRead(toolName, it)
                }
            }
        }
        if (operation == "github_issue" &&
            arguments["action"] == JsonPrimitive("get") &&
            arguments.keys.all { it in setOf("action", "owner", "repo", "issue_number") } &&
            ("owner" in arguments) == ("repo" in arguments) &&
            listOf("owner", "repo").all { key ->
                key !in arguments || (arguments[key] as? JsonPrimitive)?.takeIf { it.isString }?.content?.isNotBlank() == true
            } &&
            (arguments["issue_number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 0 } == true
        ) {
            // An explicit issue lookup has a single read-only context equivalent.
            // Offer a new schema-validated proposal; never dispatch the rejected call.
            val corrected = JsonObject(arguments + ("action" to JsonPrimitive("context")))
            return corrected.takeIf {
                errors(it, schema).isEmpty() && GitHubOperationArguments.errors(operation, it).isEmpty()
            }
        }
        pinnedRunsReadWithoutCursor(toolName, arguments)?.let { fresh ->
            return fresh.takeIf { errors(it, schema).isEmpty() && GitHubOperationArguments.errors(operation, it).isEmpty() }
        }
        if (operation == "github_pr" &&
            arguments["action"] == JsonPrimitive("list") ||
            operation == "github_ci" &&
            arguments["action"] == JsonPrimitive("runs")
        ) {
            val properties = schema["properties"] as? JsonObject
            val pageSchema = properties?.get("per_page") as? JsonObject
            if (pageSchema?.get("type") != JsonPrimitive("integer") || "view_cursor" in arguments) return null
            val supplied = (arguments["per_page"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val pageSize = supplied?.takeIf { it.length in 1..3 && it.all { ch -> ch in '0'..'9' } }?.toIntOrNull()
            if (pageSize != null && pageSize in 1..100) {
                val corrected = JsonObject(arguments + ("per_page" to JsonPrimitive(pageSize)))
                return corrected.takeIf { errors(it, schema).isEmpty() && GitHubOperationArguments.errors(operation, it).isEmpty() }
            }
        }
        jobsReadWithoutCursor(toolName, arguments)?.let { fresh ->
            return fresh.takeIf { errors(it, schema).isEmpty() }
        }
        if (operation == "github_search") {
            searchModeActionCorrection(arguments, schema)?.let { return it }
        }
        if (operation == "github_search" &&
            arguments.keys.none { it in setOf("view_cursor", "search_id") } &&
            arguments["index_cursor"] in setOf(null, JsonPrimitive(0)) &&
            arguments["page"] in setOf(null, JsonPrimitive(1))
        ) {
            val declared = schema["properties"] as? JsonObject
            val properties = declared?.get("max_new_blobs") as? JsonObject
            val requested = integer(arguments["max_new_blobs"])
            val minimum = integer(properties?.get("minimum"))
            val maximum = integer(properties?.get("maximum"))
            val corrected = arguments.toMutableMap()
            if ("ref" in arguments && declared?.containsKey("ref") == false && "commit_sha" in declared) {
                val revision = dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(arguments["ref"]) ?: return null
                val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
                val conflicting = "commit_sha" in arguments && dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(arguments["commit_sha"]) != revision
                if (query.isBlank() ||
                    conflicting ||
                    dev.chungjungsoo.gptmobile.data.github.GitHubInspection.issueSearchQualifier.containsMatchIn(query)
                ) {
                    return null
                }
                corrected.remove("ref")
                corrected["commit_sha"] = revision
            }
            if (declared?.containsKey("per_page") == false) corrected.remove("per_page")
            if (declared?.containsKey("response_detail") == false) corrected.remove("response_detail")
            if (requested != null && minimum != null && maximum != null && minimum <= maximum) {
                corrected["max_new_blobs"] = JsonPrimitive(requested.coerceIn(minimum, maximum))
            }
            val proposal = JsonObject(corrected)
            return proposal.takeIf {
                it != arguments &&
                    errors(it, schema).isEmpty() &&
                    dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.errors(operation, it).isEmpty()
            }
        }
        boundedReadCorrection(operation, arguments)?.let { proposal ->
            if (errors(proposal, schema).isEmpty() && dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments.errors(operation, proposal).isEmpty()) return proposal
        }
        if (operation !in setOf("github_pr", "github_issue") || "view_cursor" in arguments) return null
        val issue = operation == "github_issue"
        val numberKey = if (issue) "issue_number" else "pull_number"
        val action = (arguments["action"] as? JsonPrimitive)?.content ?: "context"
        val readActions = if (issue) setOf("headers", "context", "comments", "history") else setOf("headers", "context", "comments", "reviews", "threads")
        if (action !in readActions) return null
        val selector = arguments[numberKey]
        if ((selector as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 0 } == true) return null
        val aliases = (if (issue) listOf("number") else listOf("pr_number", "number", "pull_request_number")).filter { it in arguments }
        if (selector == null && aliases.size == 1) {
            val alias = aliases.single()
            val proposal = JsonObject(arguments - alias + (numberKey to arguments.getValue(alias)))
            if (errors(proposal, schema).isEmpty()) return proposal
        }
        // Preserve an explicit complete repository. An incomplete selector must be repaired first.
        val owner = arguments["owner"]
        val repo = arguments["repo"]
        if ((owner == null) != (repo == null)) return null
        val proposal = buildJsonObject {
            put("action", "list")
            if (issue) {
                // This is a fresh inventory, not a continuation of an issue detail.
                // Keep explicitly requested list filters and output preferences, but
                // restart at the first page instead of skipping undiscovered issues.
                for (field in listOf("state", "sort", "direction", "per_page", "response_detail", "verify_live")) {
                    arguments[field]?.let { put(field, it) }
                }
                if ("page" in arguments) put("page", 1)
            }
            if (owner != null && repo != null) {
                put("owner", owner)
                put("repo", repo)
            }
        }
        return proposal.takeIf { errors(it, schema).isEmpty() }
    }

    /**
     * A declared search mode accidentally placed in action is an exact local
     * alias, not permission to change the query or the repository selection.
     * Only normalize a fresh source search using the admitted action schema.
     */
    internal fun searchModeActionCorrection(arguments: JsonObject, schema: JsonObject): JsonObject? {
        val action = (arguments["action"] as? JsonPrimitive)?.takeIf { it.isString } ?: return null
        val query = (arguments["query"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        if (query.isBlank() ||
            query.length > 200 ||
            dev.chungjungsoo.gptmobile.data.github.GitHubInspection.issueSearchQualifier.containsMatchIn(query) ||
            arguments.keys.any { it in setOf("view_cursor", "search_id") } ||
            arguments["index_cursor"] !in setOf(null, JsonPrimitive(0)) ||
            arguments["page"] !in setOf(null, JsonPrimitive(1)) ||
            arguments["mode"] !in setOf(null, action)
        ) {
            return null
        }
        val properties = schema["properties"] as? JsonObject ?: return null
        val modes = (properties["mode"] as? JsonObject)?.get("enum") as? JsonArray ?: return null
        val actions = (properties["action"] as? JsonObject)?.get("enum") as? JsonArray ?: return null
        if (action !in modes || action in actions) return null
        val canonical = listOf("search", "search_repository", "search_code").map(::JsonPrimitive).firstOrNull { it in actions }
            ?: return null
        // Compose only the first-page corrections already supported for source searches.
        // An unknown semantic field or advanced cursor still invalidates the entire proposal.
        val corrected = (arguments + mapOf("action" to canonical, "mode" to action)).toMutableMap()
        for (field in listOf("per_page", "response_detail")) {
            if (field !in properties) corrected.remove(field)
        }
        val blobRules = properties["max_new_blobs"] as? JsonObject
        val requested = integer(corrected["max_new_blobs"])
        val minimum = integer(blobRules?.get("minimum"))
        val maximum = integer(blobRules?.get("maximum"))
        if (requested != null && minimum != null && maximum != null && minimum <= maximum) {
            corrected["max_new_blobs"] = JsonPrimitive(requested.coerceIn(minimum, maximum))
        }
        return JsonObject(corrected).takeIf {
            errors(it, schema).isEmpty() &&
                GitHubOperationArguments.errors("github_search", it).isEmpty()
        }
    }

    /** A new read proposal preserves explicit immutable filters; it is not permission to consume a saved cursor. */
    internal fun pinnedRunsReadWithoutCursor(toolName: String, arguments: JsonObject): JsonObject? {
        if (toolName.githubOperationFamily() != "github_ci" ||
            arguments["action"] != JsonPrimitive("runs") ||
            arguments.keys.any { it !in setOf("action", "owner", "repo", "head_sha", "status", "per_page", "page", "view_cursor") } ||
            ("owner" in arguments) != ("repo" in arguments)
        ) {
            return null
        }
        val cursor = (arguments["view_cursor"] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } ?: return null
        if (cursor.content.length > 512 || dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(arguments["head_sha"]) == null) return null
        if (listOf("owner", "repo").any { key -> key in arguments && (arguments[key] as? JsonPrimitive)?.takeIf { it.isString && it.content.isNotBlank() } == null }) return null
        return JsonObject(arguments - "view_cursor")
    }

    /** A fresh jobs proposal keeps the supplied run ID. A cursor alone needs separate proof of issuance. */
    internal fun jobsReadWithoutCursor(toolName: String, arguments: JsonObject): JsonObject? {
        if (arguments["action"] != JsonPrimitive("jobs") || toolName.githubOperationFamily() != "github_ci") return null
        if (arguments.keys != setOf("action", "run_id", "view_cursor")) return null
        val cursor = arguments["view_cursor"] as? JsonPrimitive ?: return null
        val runId = arguments["run_id"] as? JsonPrimitive ?: return null
        if (!cursor.isString || runId.isString || (runId.longOrNull ?: 0L) <= 0L) return null
        return JsonObject(arguments - "view_cursor")
    }

    internal fun sourceReadArgumentCorrection(arguments: JsonObject): JsonObject? {
        val argumentFields = setOf("owner", "repo", "commit_sha", "ref", "action", "response_detail", "path", "start_line", "end_line", "max_lines")
        val readActions = setOf(null, JsonPrimitive("ranges"), JsonPrimitive("read"), JsonPrimitive("file"), JsonPrimitive("read_file"))
        if (arguments["action"] !in readActions || arguments.keys.any { it !in argumentFields }) return null
        // A full ref SHA is an immutable alias, not permission to change the selected repository revision.
        // Symbolic or conflicting refs require explicit context resolution before any correction.
        val ref = arguments["ref"]?.let {
            dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(it) ?: return null
        }
        val suppliedCommit = arguments["commit_sha"]
        if (ref != null && suppliedCommit != null && dev.chungjungsoo.gptmobile.data.github.GitHubInventoryQuery.commitSha(suppliedCommit) != ref) return null
        val rawPath = arguments["path"] as? JsonPrimitive
        val path = rawPath?.takeIf { it.isString }?.content
        if (path.isNullOrBlank() || path.startsWith("/") || path.contains('\\') || path.split('/').any { it == "." || it == ".." }) {
            return null
        }
        val window = setOf("path", "start_line", "end_line", "max_lines")
        val range = JsonObject(arguments.filterKeys { it in window })
        return JsonObject(
            arguments.filterKeys { it !in window && it != "ref" } +
                (ref?.let { mapOf("commit_sha" to it) } ?: emptyMap()) +
                ("action" to JsonPrimitive("ranges")) +
                ("ranges" to JsonArray(listOf(range)))
        )
    }

    internal fun boundedReadCorrection(operation: String, arguments: JsonObject, proposeFiniteIntersection: Boolean = true): JsonObject? {
        if (arguments.keys.any { it in setOf("view_cursor", "index_cursor", "evidence_id", "start_offset") }) return null
        if (operation == "github_read") {
            sourceReadArgumentCorrection(arguments)?.let {
                return boundedReadCorrection(operation, it, proposeFiniteIntersection) ?: it
            }
        }
        val action = arguments["action"] ?: JsonPrimitive("ranges").takeIf { operation == "github_read" && "ranges" in arguments }
        return when (operation to action) {
            "github_ci" to JsonPrimitive("runs") -> {
                val conclusion = arguments["conclusion"]?.takeIf { it == JsonPrimitive("failure") } ?: return null
                if (arguments["status"] !in setOf(null, JsonPrimitive("completed"), conclusion)) return null
                JsonObject(arguments - "conclusion" + ("status" to conclusion))
            }
            "github_ci" to JsonPrimitive("logs") -> {
                val start = if ("start_line" in arguments) integer(arguments["start_line"]) ?: return null else 1
                val end = integer(arguments["end_line"]) ?: return null
                if (start < 1 || end.toLong() - start < 2000) return null
                JsonObject(arguments + ("end_line" to JsonPrimitive(start + 1999)))
            }
            "github_read" to JsonPrimitive("ranges") -> {
                val ranges = arguments["ranges"] as? JsonArray ?: return null
                val corrected = ranges.flatMap { value ->
                    val range = value as? JsonObject ?: return null
                    val end = integer(range["end_line"])
                    val count = integer(range["max_lines"])
                    val start = if ("start_line" in range) integer(range["start_line"]) else 1
                    val normalized = when {
                        end == -1 && count != null && count in 1..2000 -> JsonObject(range - "end_line")
                        start != null &&
                            start >= 1 &&
                            end != null &&
                            count != null &&
                            count in 1..2000 &&
                            end.toLong() - start + 1 == count.toLong() -> JsonObject(range - "max_lines")
                        // A finite intersection is offered with the rejection. Only the caller
                        // can accept a narrower explicit window on a subsequent invocation.
                        proposeFiniteIntersection && start != null && start >= 1 && end != null && end >= start && count != null && count in 1..2000 ->
                            JsonObject(range - "max_lines" + ("end_line" to JsonPrimitive(minOf(end.toLong(), start.toLong() + count - 1).toInt())))
                        else -> range
                    }
                    splitReadRange(normalized) ?: listOf(normalized)
                }
                // Never drop a requested tail merely to satisfy the eight-range
                // contract. A larger request still needs a new bounded proposal.
                if (corrected.size > 8) return null
                val correctedRanges = JsonArray(corrected)
                if (correctedRanges == ranges) return null
                JsonObject(arguments + ("ranges" to correctedRanges))
            }
            else -> null
        }
    }

    /** Split one finite window without changing its path, first line or final line. */
    private fun splitReadRange(range: JsonObject): List<JsonObject>? {
        if ("start_offset" in range || "end_line" in range && "max_lines" in range) return null
        val start = if ("start_line" in range) integer(range["start_line"]) ?: return null else 1
        if (start < 1) return null
        val count = if ("max_lines" in range) integer(range["max_lines"]) ?: return null else null
        val end = if ("end_line" in range) integer(range["end_line"])?.toLong() ?: return null else count?.let { start.toLong() + it - 1 }
        if (count != null && count < 1 || end == null || end < start || end > Int.MAX_VALUE) return null
        val length = end - start + 1
        if (length <= 2000 || length > 8 * 2000) return null
        val result = mutableListOf<JsonObject>()
        var next = start.toLong()
        while (next <= end) {
            val last = minOf(end, next + 1999)
            result += JsonObject(
                range - setOf("max_lines", "end_line", "start_line") + mapOf(
                    "start_line" to JsonPrimitive(next.toInt()),
                    "end_line" to JsonPrimitive(last.toInt())
                )
            )
            next = last + 1
        }
        return result
    }

    private fun integer(value: JsonElement?): Int? = (value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull

    private data class SelectorProblem(val field: String, val missing: Boolean, val reason: String?, val source: String, val discoveryAction: String = "list")

    internal fun ciJobDiscovery(arguments: JsonObject): JsonObject? {
        val action = arguments["action"]
        if (action !in setOf(JsonPrimitive("logs"), JsonPrimitive("job"), JsonPrimitive("jobs"))) return null
        if (action == JsonPrimitive("jobs") && "job_id" !in arguments) return null
        val suppliedJob = arguments["job_id"] as? JsonPrimitive
        if (suppliedJob != null && !suppliedJob.isString && (suppliedJob.longOrNull ?: 0L) > 0) return null
        val repositoryFields = setOf("owner", "repo")
        if (repositoryFields.any(arguments::containsKey)) {
            for (field in repositoryFields) {
                val value = arguments[field] as? JsonPrimitive ?: return null
                if (!value.isString || value.content.isBlank()) return null
            }
        }
        val run = arguments["run_id"]
        if (run != null && (run !is JsonPrimitive || run.isString || (run.longOrNull ?: 0L) <= 0L)) return null
        val fullSchema = GitHubOperationTool.definition("github_ci", "github_ci").inputSchema
        if (action == JsonPrimitive("jobs")) {
            // A known run can supply its actual jobs. Preserve its attempt, head,
            // repository and paging constraints in this explicit new proposal.
            val discovery = JsonObject(arguments - "job_id")
            return discovery.takeIf { run != null && errors(it, fullSchema).isEmpty() && GitHubOperationArguments.errors("github_ci", it).isEmpty() }
        }
        val filters = if (run == null) setOf("head_sha", "branch", "workflow_id") else setOf("run_id", "run_attempt")
        val preserved = filters + repositoryFields + "verify_live"
        val supported = preserved + setOf("action", "job_id", "start_line", "end_line", "start_offset", "expected_head_sha")
        if (!supported.containsAll(arguments.keys)) return null
        val expectedHead = arguments["expected_head_sha"]
        if (expectedHead != null &&
            (expectedHead !is JsonPrimitive || !expectedHead.isString || !expectedHead.content.matches(Regex("[a-fA-F0-9]{40}")) || expectedHead.content.all { it == '0' })
        ) {
            return null
        }
        // An exact log/job head is a run-list filter until a run is known.
        // Keep it as an assertion on the subsequent jobs read; never broaden
        // the lookup to another revision or discard an explicit live-read flag.
        if (run == null && expectedHead != null && "head_sha" in arguments && arguments["head_sha"] != expectedHead) return null
        val discovery = buildJsonObject {
            put("action", if (run == null) "runs" else "jobs")
            arguments.filterKeys { it in preserved }.forEach { (field, value) -> put(field, value) }
            expectedHead?.let { put(if (run == null) "head_sha" else "expected_head_sha", it) }
        }
        return discovery.takeIf { errors(it, fullSchema).isEmpty() && GitHubOperationArguments.errors("github_ci", it).isEmpty() }
    }

    /** Missing and malformed read selectors need a typed discovery path, not prose parsing. */
    private fun selectorProblem(operation: String, arguments: JsonObject, schema: JsonObject): SelectorProblem? {
        if ("view_cursor" in arguments) return null
        if (operation == "github_ci" &&
            (arguments["action"] in setOf(JsonPrimitive("logs"), JsonPrimitive("job")) || arguments["action"] == JsonPrimitive("jobs") && "job_id" in arguments)
        ) {
            val field = (schema["properties"] as? JsonObject)?.get("job_id") as? JsonObject
            if (field?.get("type") != JsonPrimitive("integer")) return null
            val job = arguments["job_id"]
            if (job is JsonPrimitive && !job.isString && (job.longOrNull ?: 0L) > 0L) return null
            return SelectorProblem("job_id", job == null, null, "OBSERVED_GITHUB_JOB", "jobs")
        }
        if (operation !in setOf("github_pr", "github_issue")) return null
        val issue = operation == "github_issue"
        val action = (arguments["action"] as? JsonPrimitive)?.content ?: if (issue) "list" else "context"
        val readActions = if (issue) setOf("headers", "context", "comments", "history") else setOf("headers", "context", "comments", "reviews", "threads")
        if (action !in readActions) return null
        val field = if (issue) "issue_number" else "pull_number"
        val value = arguments[field]
        if ((value as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it > 0 } == true) return null
        return SelectorProblem(field, value == null, if (issue) "ISSUE_SELECTOR_REQUIRED" else "PR_SELECTOR_REQUIRED", if (issue) "OBSERVED_GITHUB_ISSUE" else "OBSERVED_GITHUB_PR")
    }

    private fun validate(value: JsonElement, schema: JsonObject, path: String, depth: Int, classes: MutableSet<String>? = null): List<String> =
        ToolContractValidation.errors(value, schema, path, depth, classes)
}
