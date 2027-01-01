package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** The complete plan is durable; each independently retained extraction window stays bounded. */
internal object GitHubClaimWindows {
    private const val SCHEMA = "github.claim-extraction.v2"
    private const val WINDOW_SCHEMA = "github.claim-extraction-window.v1"
    private val bindingFields = setOf("binding", "context", "plan", "authorization")

    /** Ambiguous or empty requirement sets cannot identify a retained batch. */
    fun uniqueRequirementIndexes(requirements: List<Set<String>>): Map<Set<String>, Int> {
        val indexes = mutableMapOf<Set<String>, Int>()
        val ambiguous = mutableSetOf<Set<String>>()
        for ((index, ids) in requirements.withIndex()) {
            if (ids.isEmpty() || ids in ambiguous) continue
            if (indexes.put(ids, index) != null) {
                indexes.remove(ids)
                ambiguous.add(ids)
            }
        }
        return indexes
    }

    /** Resolve a retained batch without granting proof or trusting position after a replan. */
    fun reusableBatch(
        index: Int,
        requirementIds: Set<String>,
        intent: String,
        samePlan: Boolean,
        savedRequirementIds: List<Set<String>>,
        savedIndexes: Map<Set<String>, Int>,
        savedBatches: JsonArray
    ): JsonObject? {
        if (index < 0 || requirementIds.isEmpty() || intent.isBlank()) return null
        val priorIndex = if (samePlan) index else savedIndexes[requirementIds] ?: return null
        // Legacy exact-plan checkpoints may lack criterion metadata. A present
        // manifest must match even on the exact-plan path.
        if (savedRequirementIds.isNotEmpty() && savedRequirementIds.getOrNull(priorIndex) != requirementIds) return null
        val prior = savedBatches.getOrNull(priorIndex) as? JsonObject ?: return null
        val retainedIntent = prior["extraction_intent"]
        if ((!samePlan || retainedIntent != null) && retainedIntent != JsonPrimitive(intent)) return null
        return prior
    }

    /** A recorded absence can save a formatting call, but can never establish a fact. */
    fun retainUnmeasuredBatch(
        saved: JsonObject?,
        samePlan: Boolean,
        resumeAcceptance: Boolean,
        draft: String,
        intent: String,
        prior: JsonObject,
        validated: JsonObject
    ): Boolean {
        if (!samePlan || saved == null || draft.isBlank() || intent.isBlank()) return false
        if (saved["pending"] != JsonPrimitive(true) && !(resumeAcceptance && saved["pending"] == JsonPrimitive(false))) return false
        if (saved["draft"] != JsonPrimitive(draft) || prior["extraction_intent"] != JsonPrimitive(intent)) return false
        val rows = validated["claims"] as? JsonArray ?: return false
        return rows.isNotEmpty() && rows.all { (it as? JsonObject)?.get("kind") == JsonPrimitive("not_measured") }
    }

    private const val RECOVERY_BYTES = 24_000
    private const val RECOVERY_ROWS = 32

    /** Small optional recovery projection; never counted as completed batches. */
    fun recoveryRows(candidates: Map<Int, JsonObject>, requirements: List<Set<String>>, intents: List<String>): JsonArray {
        val rows = mutableListOf<JsonObject>()
        for ((index, batch) in candidates.toSortedMap()) {
            if (rows.size >= RECOVERY_ROWS) break
            val ids = requirements.getOrNull(index) ?: continue
            val intent = intents.getOrNull(index) ?: continue
            val claims = batch["claims"] as? JsonArray ?: continue
            if (ids.isEmpty() || intent.isBlank() || claims.isEmpty() || claims.size > GitHubClaimBatches.MAX_RETAINED_CLAIMS) continue
            fun row(selected: List<JsonElement>) = buildJsonObject {
                put("batch", index + 1)
                put("requirements", JsonArray(ids.sorted().map(::JsonPrimitive)))
                put("intent", intent)
                put("claims", JsonArray(selected))
            }
            // A single large excerpt must not evict every smaller observation
            // in its batch. Admit complete claims only, never truncate values.
            val selected = mutableListOf<JsonElement>()
            for (claim in claims) {
                if (claim !is JsonObject) continue
                val next = row(selected + claim)
                if (dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes.countUpTo(JsonArray(rows + next), RECOVERY_BYTES) <= RECOVERY_BYTES) {
                    selected += claim
                }
            }
            if (selected.isNotEmpty()) rows += row(selected)
        }
        return JsonArray(rows)
    }

    /** Restore proposals only; the caller must independently reverify every source. */
    fun recoveryCandidate(saved: JsonObject?, priorIndex: Int, requirementIds: Set<String>, intent: String): JsonObject? {
        if (saved == null || saved["pending"] != JsonPrimitive(true) || priorIndex < 0 || requirementIds.isEmpty() || intent.isBlank()) return null
        val batches = saved["batches"] as? JsonArray ?: return null
        if (batches.getOrNull(priorIndex) != JsonNull) return null
        val requirements = saved["batch_requirement_ids"] as? JsonArray ?: return null
        val expected = JsonArray(requirementIds.sorted().map(::JsonPrimitive))
        if (requirements.getOrNull(priorIndex) != expected) return null
        val rows = saved["recovery_observations"] as? JsonArray ?: return null
        if (rows.size > RECOVERY_ROWS || dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes.countUpTo(rows, RECOVERY_BYTES) > RECOVERY_BYTES) return null
        val row = rows.filterIsInstance<JsonObject>().singleOrNull { it["batch"] == JsonPrimitive(priorIndex + 1) } ?: return null
        if (row["requirements"] != expected || row["intent"] != JsonPrimitive(intent)) return null
        val claims = row["claims"] as? JsonArray ?: return null
        if (claims.isEmpty() || claims.size > GitHubClaimBatches.MAX_RETAINED_CLAIMS || claims.any { it !is JsonObject }) return null
        return buildJsonObject { put("claims", claims) }
    }

    /** Scoped to one evidence store. Entries are installed only after their write succeeds. */
    class WindowCache {
        internal data class Entry(val binding: JsonObject, val batches: List<JsonObject?>, val requirements: List<Set<String>>, val reference: JsonObject)
        internal val entries = mutableMapOf<Int, Entry>()
    }

    suspend fun retain(
        metadata: JsonObject,
        batches: List<JsonObject?>,
        requirementIds: List<Set<String>>,
        cache: WindowCache? = null,
        save: suspend (String, JsonObject) -> Unit
    ): JsonObject {
        require(batches.size == requirementIds.size)
        require(requirementIds.all { it.size in 1..GitHubClaimBatches.REQUIREMENTS_PER_BATCH })
        require(requirementIds.flatten().distinct().size == requirementIds.sumOf { it.size })
        val next = batches.indexOfFirst { it == null }.takeIf { it >= 0 } ?: batches.size
        val common = JsonObject(
            metadata + buildJsonObject {
                put("batch_requirement_ids", JsonArray(requirementIds.map { JsonArray(it.sorted().map(::JsonPrimitive)) }))
                put("total_batches", batches.size)
                put("completed_batches", batches.count { it != null })
                put("next_batch", next + 1)
                put("window_size", GitHubClaimBatches.MAX_BATCHES)
            }
        )
        // Existing bounded checkpoints remain readable without a migration or extra reads.
        if (batches.size <= GitHubClaimBatches.MAX_BATCHES) {
            return JsonObject(common + mapOf("schema" to JsonPrimitive("github.claim-extraction.v1"), "batches" to JsonArray(batches.map { it ?: JsonNull })))
        }
        val windows = batches.indices.chunked(GitHubClaimBatches.MAX_BATCHES).mapIndexed { ordinal, indexes ->
            val binding = JsonObject(metadata.filterKeys { it in bindingFields })
            val values = indexes.map { batches[it] }
            val requirements = indexes.map { requirementIds[it].toSet() }
            val cached = cache?.entries?.get(ordinal)
            if (cached != null && cached.binding == binding && cached.batches == values && cached.requirements == requirements) {
                return@mapIndexed cached.reference
            }
            val window = JsonObject(
                binding + buildJsonObject {
                    put("schema", WINDOW_SCHEMA)
                    put("window", ordinal + 1)
                    put("first_batch", indexes.first() + 1)
                    put("batches", JsonArray(indexes.map { batches[it] ?: JsonNull }))
                    put("batch_requirement_ids", JsonArray(indexes.map { JsonArray(requirementIds[it].sorted().map(::JsonPrimitive)) }))
                }
            )
            val digest = GitHubEvidenceBook.digest(window.toString())
            val id = "claim_extraction_window_" + digest.take(24)
            // Immutable window records precede the mutable manifest. An interrupted save
            // leaves the old cursor and all of its referenced evidence intact.
            save(id, window)
            val reference = buildJsonObject {
                put("id", id)
                put("sha256", digest)
                put("first_batch", indexes.first() + 1)
                put("batch_count", indexes.size)
            }
            cache?.entries?.set(ordinal, WindowCache.Entry(binding, values, requirements, reference))
            reference
        }
        return JsonObject(common + mapOf("schema" to JsonPrimitive(SCHEMA), "windows" to JsonArray(windows)))
    }

    suspend fun restore(saved: JsonObject, load: suspend (String) -> JsonObject?): JsonObject? {
        if (saved["schema"] == JsonPrimitive("github.claim-extraction.v1")) return saved
        if (saved["schema"] != JsonPrimitive(SCHEMA)) return null
        val requirements = saved["batch_requirement_ids"] as? JsonArray ?: return null
        val total = (saved["total_batches"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        if (total <= GitHubClaimBatches.MAX_BATCHES || total != requirements.size) return null
        val references = saved["windows"] as? JsonArray ?: return null
        if (references.size != (total + GitHubClaimBatches.MAX_BATCHES - 1) / GitHubClaimBatches.MAX_BATCHES) return null
        val batches = mutableListOf<JsonElement>()
        val unavailable = mutableSetOf<Int>()
        for ((ordinal, value) in references.withIndex()) {
            val reference = value as? JsonObject ?: return null
            val digest = (reference["sha256"] as? JsonPrimitive)?.takeIf { it.isString && it.content.matches(Regex("[a-f0-9]{64}")) }?.content ?: return null
            val id = "claim_extraction_window_" + digest.take(24)
            if (reference["id"] != JsonPrimitive(id)) return null
            val first = batches.size
            val count = minOf(GitHubClaimBatches.MAX_BATCHES, total - first)
            if (reference["first_batch"] != JsonPrimitive(first + 1) ||
                reference["batch_count"] != JsonPrimitive(count)
            ) {
                return null
            }
            val window = load(id)
            if (window == null) {
                // A missing immutable window cannot establish any of its claims.
                // Other windows remain independently bound to this manifest.
                repeat(count) {
                    unavailable += batches.size
                    batches += JsonNull
                }
                continue
            }
            if (GitHubEvidenceBook.digest(window.toString()) != digest ||
                window["schema"] != JsonPrimitive(WINDOW_SCHEMA) ||
                bindingFields.any { window[it] != saved[it] } ||
                window["window"] != JsonPrimitive(ordinal + 1)
            ) {
                return null
            }
            val values = window["batches"] as? JsonArray ?: return null
            if (window["first_batch"] != JsonPrimitive(first + 1) ||
                values.size != count ||
                values.any { it != JsonNull && it !is JsonObject } ||
                window["batch_requirement_ids"] != JsonArray(requirements.subList(first, first + count))
            ) {
                return null
            }
            batches.addAll(values)
        }
        val next = batches.indexOfFirst { it == JsonNull }.takeIf { it >= 0 } ?: batches.size
        val savedNext = (saved["next_batch"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        val savedCount = (saved["completed_batches"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull ?: return null
        if (savedNext !in 1..total + 1 || savedCount !in 0..total) return null
        // Validate the original cursor against every available window before
        // deriving a new cursor. Missing entries remain unfinished.
        if (batches.indices.any { index ->
                index !in unavailable &&
                    (
                        index < savedNext - 1 &&
                            batches[index] == JsonNull ||
                            index == savedNext - 1 &&
                            batches[index] != JsonNull
                        )
            }
        ) {
            return null
        }
        val count = batches.count { it is JsonObject }
        if (savedCount !in count..count + unavailable.size) return null
        if (unavailable.size == total) return null
        if (unavailable.isEmpty() && (savedNext != next + 1 || savedCount != count)) return null
        return JsonObject(
            saved + buildJsonObject {
                put("batches", JsonArray(batches))
                put("next_batch", next + 1)
                put("completed_batches", count)
                if (unavailable.isNotEmpty()) {
                    put("pending", true)
                    put("unavailable_batch_count", unavailable.size)
                }
            }
        )
    }
}
