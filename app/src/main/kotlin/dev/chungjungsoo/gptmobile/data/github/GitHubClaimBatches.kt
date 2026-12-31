package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Each extraction is scoped to a small group of acceptance requirements. */
internal object GitHubClaimBatches {
    const val REQUIREMENTS_PER_BATCH = 4
    const val MAX_BATCHES = 8 // per durable window, never a limit on accepted task criteria
    const val MAX_CLAIMS = 8
    const val MAX_RETAINED_CLAIMS = MAX_CLAIMS * 2
    private const val MAX_ACCEPTANCE_RECEIPTS = 32

    data class Request(val payload: String, val requirementIds: Set<String>, val maxClaims: Int = MAX_CLAIMS)

    /** Bind reusable model work to its task, candidate and criterion contract.
     * Receipt freshness is checked separately before a saved batch is reused.
     * Catalog size and window position can change as unrelated evidence arrives.
     */
    fun intentDigest(request: Request): String {
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as? JsonObject
            ?: error("Invalid claim extraction request")
        val intentFields = setOf(
            "task", "requirements", "candidate", "candidate_role", "candidate_policy",
            "review_state", "review_state_policy", "claim_selection", "claim_limit", "specialist_advice"
        )
        val intent = JsonObject(payload.filterKeys { it in intentFields }.toSortedMap())
        val ids = JsonArray(request.requirementIds.sorted().map(::JsonPrimitive))
        return GitHubEvidenceBook.digest("github.claim-intent.v1|" + request.maxClaims + "|" + ids + "|" + intent)
    }

    internal val validationStages = setOf("CLAIM_LIST", "CLAIM_COUNT", "CLAIM_RECORD", "REQUIREMENT_MAP", "REQUIREMENT_IDS", "CLAIM_INDEXES", "CRITERION_MAPPING", "RECOMMENDATION_MAPPING", "ACCEPTANCE_MAP", "ACCEPTANCE_RECEIPTS", "QUESTIONS")
    internal val invalidKinds = setOf("INVALID_JSON", "NON_OBJECT", "SCHEMA_REJECTED")

    /** Encode arbitrary GitHub values as JSON text so strict providers can constrain every field. */
    fun responseSchemaJson(maxClaims: Int = MAX_CLAIMS, cardinalitySupported: Boolean = true): String {
        require(maxClaims in 1..MAX_CLAIMS)
        return wireSchema(maxClaims, cardinalitySupported)
    }

    fun responseSchemaForRequest(payload: String, cardinalitySupported: Boolean = true): String {
        val request = kotlinx.serialization.json.Json.parseToJsonElement(payload) as JsonObject
        val limit = if ("claim_limit" in request) requireNotNull((request["claim_limit"] as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull) else MAX_CLAIMS
        return responseSchemaJson(limit, cardinalitySupported)
    }

    data class ProviderRequest(val payload: String, val responseSchemaJson: String)

    /** Unknown/custom provider schemas keep the portable subset. Local cardinality is always enforced. */
    fun providerRequest(payload: String, arrayCardinalitySupported: Boolean? = null): ProviderRequest =
        ProviderRequest(payload, responseSchemaForRequest(payload, cardinalitySupported = arrayCardinalitySupported == true))

    private fun wireSchema(maxClaims: Int, cardinalitySupported: Boolean): String {
        val string = schemaType("string")
        val nullableString = buildJsonObject { put("type", JsonArray(listOf(JsonPrimitive("string"), JsonPrimitive("null")))) }
        val source = record("receipt_id" to string, "pointer" to string, "value_json" to string)
        val kinds = listOf("fact", "excerpt", "inferred", "calculation", "recommendation", "not_measured", "ci_observation", "hypothesis", "source_correctness", "executed_repair")
        val claim = record(
            "kind" to JsonObject(string + ("enum" to JsonArray(kinds.map(::JsonPrimitive)))),
            "receipt_id" to nullableString,
            "pointer" to nullableString,
            "value_json" to nullableString,
            "text" to nullableString,
            "sources" to arrayOfItems(source),
            "subject" to nullableString,
            "operation" to nullableString
        )
        // Never offer indexes outside this batch, especially after a smaller
        // repair request. The actual returned count is still validated locally.
        val index = if (cardinalitySupported) {
            JsonObject(schemaType("integer") + ("enum" to JsonArray((0 until maxClaims).map(::JsonPrimitive))))
        } else {
            schemaType("integer")
        }
        val coverage = record("requirement_id" to string, "claim_indexes" to arrayOfItems(index))
        val group = record("role" to string, "receipt_ids" to arrayOfItems(string))
        val acceptance = record("requirement_id" to string, "groups" to arrayOfItems(group))
        return buildJsonObject {
            put("type", "json_schema")
            put(
                "json_schema",
                buildJsonObject {
                    put("name", "github_evidence_claims_v2")
                    put("strict", true)
                    val claims = arrayOfItems(claim)
                    put("schema", record("claims" to if (cardinalitySupported) JsonObject(claims + mapOf("minItems" to JsonPrimitive(1), "maxItems" to JsonPrimitive(maxClaims))) else claims, "requirement_claims" to arrayOfItems(coverage), "acceptance" to arrayOfItems(acceptance), "questions" to arrayOfItems(string)))
                }
            )
        }.toString()
    }

    private fun schemaType(type: String) = buildJsonObject { put("type", type) }
    private fun arrayOfItems(item: JsonObject) = buildJsonObject {
        put("type", "array")
        put("items", item)
    }

    private fun record(vararg fields: Pair<String, JsonObject>) = buildJsonObject {
        put("type", "object")
        put("properties", JsonObject(fields.toMap()))
        put("required", JsonArray(fields.map { JsonPrimitive(it.first) }))
        put("additionalProperties", false)
    }

    private val jsonNumber = Regex("-?(0|[1-9][0-9]*)([.][0-9]+)?([eE][+-]?[0-9]+)?")

    // The JSON tree reader can preserve bare, unquoted tokens. A source value must be valid JSON.
    private fun validLiterals(value: JsonElement): Boolean = when (value) {
        is JsonObject -> value.values.all(::validLiterals)
        is JsonArray -> value.all(::validLiterals)
        is JsonPrimitive -> value.isString || value == JsonNull || value.content in setOf("true", "false") || jsonNumber.matches(value.content)
    }

    private fun normalizeSource(source: JsonObject): JsonObject {
        if ("value_json" !in source) return source
        require("value" !in source)
        val encoded = source["value_json"]
        val rest = source - "value_json"
        if (encoded == JsonNull) return JsonObject(rest)
        val value = requireNotNull((encoded as? JsonPrimitive)?.takeIf(JsonPrimitive::isString))
        val decoded = kotlinx.serialization.json.Json.parseToJsonElement(value.content)
        require(validLiterals(decoded))
        return JsonObject(rest + ("value" to decoded))
    }

    private fun normalizeClaim(entry: JsonElement): JsonObject {
        val claim = normalizeSource(requireNotNull(entry as? JsonObject))
        val sources = claim["sources"] as? JsonArray ?: return claim
        return JsonObject(claim + ("sources" to JsonArray(sources.map { normalizeSource(requireNotNull(it as? JsonObject)) })))
    }

    private fun entryMap(rows: JsonArray, key: String, value: (JsonObject) -> JsonElement): JsonObject {
        val result = linkedMapOf<String, JsonElement>()
        for (element in rows) {
            val row = requireNotNull(element as? JsonObject)
            val id = row.string(key)
            require(id.isNotBlank() && id !in result)
            result[id] = value(row)
        }
        return JsonObject(result)
    }

    fun withClaimLimit(request: Request, limit: Int, invalidResponse: Boolean = false): Request {
        require(limit in 1 until request.maxClaims)
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as JsonObject
        val reduced = JsonObject(
            (parsed - "format_correction") + buildJsonObject {
                put("claim_limit", limit)
                if (limit == 1 && !invalidResponse) {
                    if ("claim_selection" in parsed) put("claim_selection", "Return one short supported claim. Map only the criteria it answers. Leave other criteria open.")
                    (parsed["candidate"] as? JsonPrimitive)?.takeIf { it.isString }?.let {
                        val requirements = (parsed["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().map { row -> row.string("text") }
                        put("candidate", GitHubCandidateBlocks.selectUtf8(it.content, requirements, 768))
                    }
                }
                if (invalidResponse) put("format_correction", "Return 1 to $limit claims in total. Use only the supplied requirement IDs and zero-based indexes into this smaller claims array. Omit mappings without a supported claim. Encode source values in value_json and give each not_measured claim a subject.")
            }
        )
        return request.copy(payload = reduced.toString(), maxClaims = limit)
    }

    /** Repair syntax and mapping shape using closed diagnostics, never a guessed claim or source value. */
    fun withSchemaCorrection(request: Request, kind: String?, stage: String?): Request {
        val parsed = kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as JsonObject
        val reason = when (stage?.takeIf(validationStages::contains)) {
            "CLAIM_LIST", "CLAIM_COUNT" -> "The claims field must be a nonempty array with at most ${request.maxClaims} records."
            "CLAIM_RECORD" -> "For fact, excerpt or ci_observation copy the receipt_id, a pointer beginning with / and value_json containing the exact JSON literal as text. Use 1 to 8 source records for an inference. For missing evidence use not_measured with a subject of 1 to 160 characters."
            "REQUIREMENT_MAP", "REQUIREMENT_IDS" -> "Use only the supplied requirement IDs, once per mapping. requirement_claims contains requirement_id and claim_indexes records."
            "CLAIM_INDEXES" -> "claim_indexes contains zero-based JSON integers within this response's claims array. Renumber after removing claims. For one claim the only valid index is 0. With three claims the only valid indexes are 0, 1 and 2. Map only a claim that answers that requirement."
            "RECOMMENDATION_MAPPING" -> "The original findings are retained. Return only a kind=recommendation claim with actionable text and exact sources, mapped to the recommendation requirement. If unsupported, map a not_measured claim instead."
            "ACCEPTANCE_MAP", "ACCEPTANCE_RECEIPTS" -> "acceptance contains requirement_id and groups records; each group has a role and an array of exact receipt IDs. Omit unsupported mappings."
            "QUESTIONS" -> "questions must be an array of strings; use an empty array when no question is needed."
            else -> if (kind == "NON_OBJECT") "Return one JSON object, not an array or scalar." else "Return one complete JSON object without surrounding prose or additional JSON values."
        }
        val correction = "The preceding completed response failed local schema validation. $reason Return 1 to ${request.maxClaims} claims under the supplied strict schema. Preserve exact receipt IDs, pointers and source values from the catalog. Do not invent requirement mappings or treat the candidate draft as verified evidence. Leave unsupported requirements open."
        return request.copy(payload = JsonObject(parsed + ("format_correction" to JsonPrimitive(correction))).toString())
    }

    fun validate(answer: JsonObject, request: Request, onValidationStage: (String) -> Unit = {}): JsonObject {
        onValidationStage("CLAIM_LIST")
        val entries = requireNotNull(answer["claims"] as? JsonArray)
        onValidationStage("CLAIM_COUNT")
        require(request.maxClaims in 1..MAX_CLAIMS && entries.size in 1..minOf(MAX_RETAINED_CLAIMS, request.maxClaims * 2))
        val overflow = entries.size > request.maxClaims
        val lastAttempt = isCorrection(request)
        onValidationStage("CLAIM_RECORD")
        val kept = linkedMapOf<Int, JsonObject>()
        entries.forEachIndexed { index, entry ->
            try {
                val claim = validateClaim(entry)
                if (overflow) validateOverflowSources(claim, request)
                kept[index] = claim
            } catch (failure: IllegalArgumentException) {
                // Before the correction a long answer is split only when it is fully valid. Afterwards nobody
                // can repair it, so one unusable record no longer discards the others.
                if (entries.size == 1 || overflow && !lastAttempt) throw failure
            }
        }
        require(kept.isNotEmpty()) { "No valid claim records" }
        val claims = JsonArray(kept.values.toList())
        val newIndexes = kept.keys.withIndex().associate { it.value to it.index }
        onValidationStage("REQUIREMENT_MAP")
        // The claims passed on their own. After the correction, wrong mappings leave their criteria open, even when
        // every row is wrong. The answer then shows its checked facts instead of losing all of them.
        val coverage = usableCoverage(answer["requirement_claims"], request, entries.indices).takeIf { lastAttempt }
            ?: (answer["requirement_claims"] as? JsonArray)?.let { rows ->
                entryMap(rows, "requirement_id") { it.getValue("claim_indexes") }
            }
            ?: objectField(answer, "requirement_claims")
        onValidationStage("REQUIREMENT_IDS")
        require(request.requirementIds.containsAll(coverage.keys))
        onValidationStage("CLAIM_INDEXES")
        coverage.values.forEach { value ->
            val indexes = requireNotNull(value as? JsonArray)
            require(indexes.all { entry -> (entry as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull?.let { it in entries.indices } == true })
        }
        onValidationStage("ACCEPTANCE_MAP")
        val acceptance = if (lastAttempt) {
            usableAcceptance(answer["acceptance"], request)
        } else {
            (answer["acceptance"] as? JsonArray)?.let { rows ->
                GitHubAcceptanceRows.normalize(rows, request.requirementIds, MAX_ACCEPTANCE_RECEIPTS)
            } ?: objectField(answer, "acceptance")
        }
        require(request.requirementIds.containsAll(acceptance.keys))
        onValidationStage("ACCEPTANCE_RECEIPTS")
        acceptance.values.forEach { value ->
            val mapping = requireNotNull(value as? JsonObject)
            require(mapping.values.all { ids -> ids is JsonArray && ids.size <= MAX_ACCEPTANCE_RECEIPTS && ids.all { it is JsonPrimitive && it.isString } })
        }
        onValidationStage("QUESTIONS")
        val questions = when (val value = answer["questions"]) {
            null, JsonNull -> emptyList()
            is JsonArray -> value.map { requireNotNull((it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)).content.take(240) }.take(2)
            else -> error("Invalid extraction questions")
        }
        val validated = buildJsonObject {
            put("claims", claims)
            put(
                "requirement_claims",
                JsonObject(
                    coverage.mapValues { (_, indexes) ->
                        // A valid neighbour cannot satisfy a criterion that also
                        // relied on a malformed claim. Keep independent mappings.
                        val mapped = (indexes as JsonArray).mapNotNull { old -> newIndexes[(old as JsonPrimitive).intOrNull]?.let(::JsonPrimitive) }
                        JsonArray(if (mapped.size == indexes.size) mapped else emptyList())
                    }
                )
            )
            put("acceptance", acceptance)
            put("questions", JsonArray(questions.map(::JsonPrimitive)))
        }
        if (!overflow) return validated
        // All records and mappings were validated before splitting. Never silently
        // truncate a goal or ask another model to repeat this already valid work.
        val split = claims.chunked(request.maxClaims).mapIndexed { index, chunk ->
            val first = index * request.maxClaims
            val last = first + chunk.size
            buildJsonObject {
                put("claims", JsonArray(chunk))
                put(
                    "requirement_claims",
                    JsonObject(
                        (validated.getValue("requirement_claims") as JsonObject).mapValues { (_, values) ->
                            JsonArray(
                                (values as JsonArray).mapNotNull { value ->
                                    (value as JsonPrimitive).intOrNull?.takeIf { it in first until last }?.let { JsonPrimitive(it - first) }
                                }
                            )
                        }
                    )
                )
                put("acceptance", validated.getValue("acceptance"))
                put("questions", validated.getValue("questions"))
            }
        }
        return JsonObject(combine(split) + mapOf("local_split_batches" to JsonPrimitive(split.size), "local_split_reason" to JsonPrimitive("VALID_CLAIM_OVERFLOW")))
    }

    private fun isCorrection(request: Request): Boolean = "format_correction" in request.payload &&
        (runCatching { kotlinx.serialization.json.Json.parseToJsonElement(request.payload) }.getOrNull() as? JsonObject)?.containsKey("format_correction") == true

    /**
     * The mappings only connect claims that already passed. After the one format correction, a malformed or
     * unknown row counts as a row the model left out: its criterion stays open and the valid claims are kept.
     */
    private fun mappingRows(value: JsonElement?, request: Request, field: String): Map<String, List<JsonElement?>> {
        val rows = when (value) {
            is JsonArray -> value.filterIsInstance<JsonObject>().map { it.string("requirement_id") to it[field] }
            is JsonObject -> value.map { (id, mapped) -> id to mapped }
            else -> emptyList()
        }
        return rows.filter { it.first in request.requirementIds }.groupBy({ it.first }, { it.second })
    }

    private fun usableCoverage(value: JsonElement?, request: Request, claims: IntRange): JsonObject = JsonObject(
        mappingRows(value, request, "claim_indexes").mapValues { (_, rows) ->
            val indexes = rows.map { row -> (row as? JsonArray)?.map { (it as? JsonPrimitive)?.takeUnless(JsonPrimitive::isString)?.intOrNull?.takeIf(claims::contains) } }
            // One bad index makes the whole mapping doubtful, so this criterion stays open.
            if (indexes.any { it == null || null in it }) JsonArray(emptyList()) else JsonArray(indexes.flatMap { it.orEmpty() }.distinct().map(::JsonPrimitive))
        }
    )

    private fun usableAcceptance(value: JsonElement?, request: Request): JsonObject = JsonObject(
        mappingRows(value, request, "groups").mapNotNull { (id, rows) ->
            val groups = rows.map { row ->
                when (row) {
                    is JsonObject -> row.map { (role, ids) -> role to receiptIds(ids) }
                    is JsonArray -> row.map { group -> (group as? JsonObject)?.string("role").orEmpty() to receiptIds((group as? JsonObject)?.get("receipt_ids")) }
                    else -> listOf("" to null)
                }
            }.flatten()
            if (groups.isEmpty() || groups.any { (role, ids) -> role.isBlank() || ids == null }) return@mapNotNull null
            val merged = groups.groupBy({ it.first }, { it.second.orEmpty() }).mapValues { (_, ids) -> ids.flatten().distinct() }
            if (merged.values.any { it.size > MAX_ACCEPTANCE_RECEIPTS }) return@mapNotNull null
            id to JsonObject(merged.mapValues { (_, ids) -> JsonArray(ids.map(::JsonPrimitive)) })
        }.toMap()
    )

    private fun receiptIds(value: JsonElement?): List<String>? {
        val ids = value as? JsonArray ?: return null
        return ids.map { (it as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content ?: return null }
    }

    /**
     * A valid batch with an omitted criterion can receive one focused correction
     * only when the original catalog reserved actual evidence for that criterion.
     * Explicit not-measured mappings are not omissions and never trigger a retry.
     */
    fun missingCriterionTarget(validated: JsonObject, request: Request): String? {
        // A schema-valid batch may contain useful facts but no mappings at all.
        // Even an isolated criterion gets the same single bounded repair when
        // the catalog reserved evidence for it; never infer its mapping locally.
        if (request.maxClaims < 2 || request.requirementIds.isEmpty()) return null
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as? JsonObject ?: return null
        if ("format_correction" in payload) return null
        val claims = validated["claims"] as? JsonArray ?: return null
        if (claims.isEmpty() || claims.size + 2 > minOf(MAX_RETAINED_CLAIMS, request.maxClaims * 2)) return null
        val coverage = validated["requirement_claims"] as? JsonObject ?: return null
        val catalog = (payload["catalog"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().associateBy { it["receipt_id"] }
        val reservations = (payload["criterion_evidence"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        return (payload["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().firstOrNull { requirement ->
            val id = requirement.string("id")
            if (id !in request.requirementIds || (coverage[id] as? JsonArray)?.isNotEmpty() == true) return@firstOrNull false
            reservations.filter { it["requirement_id"] == JsonPrimitive(id) }
                .flatMap { (it["evidence_slots"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>() }
                .any { slot ->
                    val row = catalog[slot["receipt_id"]]
                    slot["availability"] == JsonPrimitive("SELECTED_OBSERVATION_NOT_VERIFIED") &&
                        row != null &&
                        row["trusted"] == JsonPrimitive(true) &&
                        row["success"] != JsonPrimitive(false) &&
                        ((row["facts"] as? JsonObject)?.isNotEmpty() == true || (row["excerpts"] as? JsonObject)?.isNotEmpty() == true)
                }
        }?.string("id")
    }

    /** Narrow the existing, durably reserved correction to exactly one omitted criterion. */
    fun withMissingCriterionCorrection(request: Request, findings: JsonObject): Request {
        val target = requireNotNull(missingCriterionTarget(findings, request))
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as JsonObject
        val requirements = (payload.getValue("requirements") as JsonArray).filterIsInstance<JsonObject>()
            .filter { it.string("id") == target }
        val text = requirements.map { it.string("text") }
        val remaining = minOf(MAX_RETAINED_CLAIMS, request.maxClaims * 2) - (findings.getValue("claims") as JsonArray).size
        val limit = minOf(2, request.maxClaims, remaining / 2)
        val narrowed = buildJsonObject {
            payload.forEach { (key, value) -> put(key, value) }
            put("requirements", JsonArray(requirements))
            put(
                "criterion_evidence",
                JsonArray(
                    (payload["criterion_evidence"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        .filter { it["requirement_id"] == JsonPrimitive(target) }
                )
            )
            (payload["candidate"] as? JsonPrimitive)?.takeIf { it.isString }?.let {
                put("candidate", GitHubCandidateBlocks.select(it.content, text, 1200))
            }
            put("claim_limit", limit)
            put("claim_selection", GitHubVerificationCatalog.claimSelection(text))
            put("format_correction", "The other criterion findings are retained. Address only the supplied missing criterion using exact catalog observations; map only its claims and acceptance groups. If evidence is insufficient, return an explicit not_measured claim. Do not repeat the entire report.")
        }
        return Request(narrowed.toString(), setOf(target), limit)
    }

    /** Preserve the original mappings and add only the targeted criterion's exact new observations. */
    fun supplementMissingCriterion(original: JsonObject, correction: JsonObject, request: Request): JsonObject {
        val target = missingCriterionTarget(original, request) ?: return original
        val mappings = correction["requirement_claims"] as? JsonObject ?: return original
        val indexes = mappings[target] as? JsonArray ?: return original
        if (indexes.isEmpty()) return original
        val newClaims = correction["claims"] as? JsonArray ?: return original
        val additions = indexes.distinct().map { index ->
            val position = (index as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return original
            newClaims.getOrNull(position) as? JsonObject ?: return original
        }
        // Validate exact catalog values before attaching any newly proposed source.
        // The final renderer still independently determines acceptance.
        return runCatching {
            additions.forEach { validateOverflowSources(it, request) }
            val retained = original.getValue("claims") as JsonArray
            val combined = retained + additions.filterNot { it in retained }.distinct()
            val originalMappings = original.getValue("requirement_claims") as JsonObject
            val originalAcceptance = original.getValue("acceptance") as JsonObject
            val proposedAcceptance = (correction["acceptance"] as? JsonObject)?.get(target) as? JsonObject
            val catalog = (kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as JsonObject)["catalog"] as? JsonArray
            val offeredIds = catalog.orEmpty().filterIsInstance<JsonObject>().mapNotNull { it["receipt_id"] }.toSet()
            val accepted = proposedAcceptance?.takeIf { groups ->
                groups.values.all { ids -> ids is JsonArray && ids.all { it in offeredIds } }
            }
            val previous = originalAcceptance[target] as? JsonObject
            val mergedAcceptance = if (accepted == null) {
                originalAcceptance
            } else {
                JsonObject(originalAcceptance + (target to JsonObject(accepted + previous.orEmpty())))
            }
            val result = JsonObject(
                original + mapOf(
                    "claims" to JsonArray(combined),
                    "requirement_claims" to JsonObject(originalMappings + (target to JsonArray(additions.map { JsonPrimitive(combined.indexOf(it)) }.distinct()))),
                    "acceptance" to mergedAcceptance
                )
            )
            validate(result, request)
        }.getOrDefault(original)
    }

    /** A valid fact about a file is not itself advice. Never synthesize a claim locally. */
    fun needsRecommendationCorrection(validated: JsonObject, request: Request): Boolean = recommendationTarget(validated, request) != null

    private fun recommendationTarget(validated: JsonObject, request: Request): String? {
        val coverage = validated["requirement_claims"] as? JsonObject ?: return null
        val claims = validated["claims"] as? JsonArray ?: return null
        if (coverage.isEmpty() || "Recommendations are clearly labeled" !in request.payload) return null
        val payload = kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as? JsonObject ?: return null
        // One semantic correction at most. Keep partial findings if the model still has no advice.
        if ("format_correction" in payload) return null
        return (payload["requirements"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>().singleOrNull { requirement ->
            if (!requirement.string("text").startsWith("Recommendations are clearly labeled", true)) return@singleOrNull false
            val indexes = coverage[requirement.string("id")] as? JsonArray ?: return@singleOrNull false
            if (indexes.isEmpty()) return@singleOrNull false
            indexes.all { index ->
                val position = (index as? JsonPrimitive)?.intOrNull ?: return@all false
                val claim = claims.getOrNull(position) as? JsonObject ?: return@all false
                claim.string("kind") !in setOf("recommendation", "not_measured")
            }
        }?.string("id")
    }

    /** Only the mapped advice may supplement this batch. The original findings,
     * questions, gaps and acceptance records keep their exact indexes and roles.
     * The normal evidence policy still verifies every source at publication.
     */
    fun supplementRecommendation(original: JsonObject, correction: JsonObject, request: Request): JsonObject {
        val target = recommendationTarget(original, request) ?: return original
        val indexes = (correction["requirement_claims"] as? JsonObject)?.get(target) as? JsonArray ?: return original
        val claims = correction["claims"] as? JsonArray ?: return original
        val advice = indexes.distinct().mapNotNull { index ->
            val position = (index as? JsonPrimitive)?.intOrNull ?: return@mapNotNull null
            claims.getOrNull(position) as? JsonObject
        }
        if (advice.isEmpty() || advice.any { it.string("kind") !in setOf("recommendation", "not_measured") }) return original
        val retained = original.getValue("claims") as JsonArray
        val combined = retained + advice.filterNot { it in retained }.distinct()
        val mapping = original.getValue("requirement_claims") as JsonObject
        val supplemental = JsonArray(advice.map { JsonPrimitive(combined.indexOf(it)) }.distinct())
        val result = JsonObject(
            original + mapOf(
                "claims" to JsonArray(combined),
                "requirement_claims" to JsonObject(mapping + (target to supplemental))
            )
        )
        // In particular, an eight-claim response plus advice must pass the same
        // catalog and overflow limits as any other saved batch.
        return try {
            validate(result, request)
        } catch (_: IllegalArgumentException) {
            original
        }
    }

    private fun validateOverflowSources(claim: JsonObject, request: Request) {
        val payload = runCatching { kotlinx.serialization.json.Json.parseToJsonElement(request.payload) as? JsonObject }.getOrNull()
        val catalog = (payload?.get("catalog") as? JsonArray)?.filterIsInstance<JsonObject>() ?: return
        val rows = catalog.associateBy { it.string("receipt_id") }
        val sources = if (claim.string("kind") in setOf("fact", "excerpt", "ci_observation")) listOf(claim) else (claim["sources"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        for (source in sources) {
            val row = requireNotNull(rows[source.string("receipt_id")]) { "Overflow references unavailable receipt" }
            val pointer = source.string("pointer")
            val observed = (row["facts"] as? JsonObject)?.get(pointer) ?: ((row["excerpts"] as? JsonObject)?.get(pointer) as? JsonObject)?.get("value")
            require(observed != null && observed == source["value"]) { "Overflow source is not an exact catalog observation" }
        }
    }

    /**
     * A schema-valid extraction may still have open criteria. After the evidence
     * context changes, revisit those batches instead of retaining their previous
     * lack of proof. This is only a scheduling hint; acceptance remains separate.
     */
    fun hasCriterionGaps(batch: JsonObject, requirementIds: Set<String>): Boolean {
        val claims = batch["claims"] as? JsonArray ?: return true
        if (claims.isEmpty() || claims.any { (it as? JsonObject)?.get("kind") == JsonPrimitive("not_measured") }) return true
        val mappings = batch["requirement_claims"] as? JsonObject ?: return true
        val acceptance = batch["acceptance"] as? JsonObject
        return requirementIds.any { id ->
            val indexes = mappings[id] as? JsonArray
            val mappedClaim = !indexes.isNullOrEmpty() &&
                indexes.all { raw ->
                    (raw as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.let { it in claims.indices } == true
                }
            val groups = acceptance?.get(id) as? JsonObject
            val mappedReceipts = groups?.values?.any { it is JsonArray && it.isNotEmpty() } == true
            !mappedClaim && !mappedReceipts
        }
    }

    /** Convert batch-local indexes to the final answer's deduplicated claim indexes. */
    fun combine(batches: List<JsonObject>): JsonObject {
        val claims = linkedMapOf<JsonElement, Int>()
        val coverage = linkedMapOf<String, JsonElement>()
        val acceptance = linkedMapOf<String, JsonElement>()
        val questions = linkedSetOf<JsonElement>()
        batches.forEach { batch ->
            val indexes = (batch.getValue("claims") as JsonArray).map { claim -> claims.getOrPut(claim) { claims.size } }
            (batch.getValue("requirement_claims") as JsonObject).forEach { (id, local) ->
                coverage[id] = JsonArray(((coverage[id] as? JsonArray).orEmpty() + (local as JsonArray).map { JsonPrimitive(indexes[(it as JsonPrimitive).intOrNull!!]) }).distinct())
            }
            (batch.getValue("acceptance") as JsonObject).forEach { (id, value) ->
                val previous = (acceptance[id] as? JsonObject).orEmpty()
                val next = value as JsonObject
                acceptance[id] = JsonObject((previous.keys + next.keys).associateWith { role -> JsonArray(((previous[role] as? JsonArray).orEmpty() + (next[role] as? JsonArray).orEmpty()).distinct()) })
            }
            questions.addAll(batch.getValue("questions") as JsonArray)
        }
        return buildJsonObject {
            put("claims", JsonArray(claims.keys.toList()))
            put("requirement_claims", JsonObject(coverage))
            put("acceptance", JsonObject(acceptance))
            put("questions", JsonArray(questions.take(2)))
        }
    }

    private fun validateClaim(entry: JsonElement): JsonObject {
        val claim = normalizeClaim(entry)
        when (claim.string("kind")) {
            "fact", "excerpt", "ci_observation" -> validateSource(claim)
            "inferred", "calculation", "recommendation", "hypothesis", "source_correctness", "executed_repair" -> {
                if (claim.string("kind") in setOf("inferred", "recommendation", "hypothesis", "source_correctness")) require(claim.string("text").length in 1..1200)
                val sources = requireNotNull(claim["sources"] as? JsonArray)
                require(sources.size in 1..8)
                sources.forEach { validateSource(requireNotNull(it as? JsonObject)) }
            }
            "not_measured" -> require(claim.string("subject").length in 1..160)
            else -> throw IllegalArgumentException("Unsupported claim kind")
        }
        return claim
    }

    private fun validateSource(source: JsonObject) {
        require(source.string("receipt_id").isNotBlank() && source.string("pointer").startsWith('/') && "value" in source)
    }

    private fun objectField(answer: JsonObject, name: String): JsonObject = when (val value = answer[name]) {
        null, JsonNull -> JsonObject(emptyMap())
        is JsonObject -> value
        else -> error("Invalid extraction mapping")
    }

    private fun JsonObject.string(name: String): String = (get(name) as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content.orEmpty()
}
