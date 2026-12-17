package dev.chungjungsoo.gptmobile.data.context

import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlin.math.abs
import kotlin.math.ceil
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Content-free provenance for an estimate, never a tokenizer count or provider usage receipt. */
@Serializable
data class ProviderTokenCalibrationEvidence(
    val revision: String,
    val keySha256: String,
    val runtimeIdentity: String,
    val requestSha256: String,
    val uncalibratedPromptTokens: Long,
    val observations: Int,
    val ratePartsPerMillion: Long,
    val maximumResidualTokens: Long,
    val applied: Boolean
)

/**
 * A small, expiring cache of final, single-attempt provider observations. No prompt text is retained.
 * A frozen estimator is used throughout output planning and final admission. Unknown shapes and
 * process restarts retain the byte heuristic; actual serving-tokenizer measurements take precedence.
 */
internal class ProviderTokenCalibration(private val now: () -> Long = System::currentTimeMillis) {
    companion object {
        const val REVISION = "provider_residual_v1"
        const val MIN_OBSERVATIONS = 6
        const val MAX_OBSERVATIONS = 24
        const val MAX_KEYS = 64
        const val MAX_AGE_MILLIS = 30 * 60_000L
        val shared = ProviderTokenCalibration()

        fun runtimeIdentity(runtime: RuntimeFingerprint, serializer: String): String = researchHash(
            listOf(runtime.connectionId, runtime.route, runtime.credentialRevision, runtime.requestedModel, runtime.resolvedModel, runtime.runtimeRevision, runtime.templateRevision, runtime.allocationRevision, serializer)
                .joinToString("|") { "${it.length}:$it" }
        )

        private fun shape(payload: String): String? {
            if (payload.length > 256 * 1024) return null
            val root = runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull() ?: return null
            if (listOf("messages", "input", "contents").none(root::containsKey)) return null
            // Multimodal provider accounting is not explained by serialized text bytes.
            val pending = ArrayDeque<Pair<JsonElement, Int>>()
            pending += root to 0
            var nodes = 0
            while (pending.isNotEmpty()) {
                val (element, depth) = pending.removeLast()
                if (++nodes > 16_384 || depth > 32) return null
                when (element) {
                    is JsonObject -> {
                        if (element.keys.any { it in setOf("image_url", "inline_data", "inlineData", "input_audio", "file_data", "fileData", "file_id", "attachments") }) return null
                        if ((element["type"] as? JsonPrimitive)?.content in setOf("image", "input_image", "audio", "input_audio", "file", "input_file", "document")) return null
                        element.values.forEach { pending += it to depth + 1 }
                    }
                    is JsonArray -> element.forEach { pending += it to depth + 1 }
                    is JsonPrimitive -> Unit
                }
            }
            val bytes = payload.toByteArray(Charsets.UTF_8).size
            val lengthBand = Integer.highestOneBit(bytes.coerceAtLeast(1))
            fun band(count: Int): Int = when (100L * count / payload.length.coerceAtLeast(1)) {
                0L -> 0
                in 1L..10L -> 1
                in 11L..35L -> 2
                in 36L..70L -> 3
                else -> 4
            }
            val nonAscii = band(payload.count { it.code > 127 })
            val framing = band(payload.count { it in "{}[]():;,\\\"`=<>" })
            val schema = researchHash(root["tools"]?.toString().orEmpty())
            val framingOptions = JsonObject(root.filterKeys { it !in setOf("messages", "input", "contents", "system", "systemInstruction", "instructions", "tools", "max_tokens", "max_completion_tokens", "max_output_tokens", "generationConfig") })
            val generation = (root["generationConfig"] as? JsonObject)?.let { JsonObject(it - "maxOutputTokens") }
            val messageRoles = ((root["messages"] ?: root["input"] ?: root["contents"]) as? JsonArray).orEmpty()
                .filterIsInstance<JsonObject>().groupingBy { (it["role"] ?: it["type"])?.toString().orEmpty() }.eachCount()
                .toSortedMap().map { (role, count) -> "$role:${Integer.highestOneBit(count)}" }
            val protocol = researchHash("$framingOptions:$generation:$messageRoles")
            return "${root.keys.sorted().joinToString(",")}:$lengthBand:$nonAscii:$framing:$schema:$protocol"
        }
    }

    internal data class Observation(val attempt: String, val baseline: Long, val actual: Long, val at: Long, val exceededReserve: Boolean = false)
    private val entries = LinkedHashMap<String, ArrayDeque<Observation>>(MAX_KEYS, 0.75f, true)
    private val seen = LinkedHashMap<String, Long>()
    private var lastTime = Long.MIN_VALUE

    private fun expire(at: Long) {
        if (at < lastTime) {
            entries.clear()
            seen.clear()
        }
        lastTime = at
        entries.values.forEach { observations -> observations.removeAll { at - it.at > MAX_AGE_MILLIS } }
        entries.entries.removeAll { it.value.isEmpty() }
        seen.entries.removeAll { at - it.value > MAX_AGE_MILLIS }
    }

    @Synchronized
    fun estimator(runtime: RuntimeFingerprint, serializer: String, allowReductions: Boolean = true): Estimator {
        expire(now())
        return Estimator(runtimeIdentity(runtime, serializer), entries.mapValues { it.value.toList() }, allowReductions)
    }

    internal class Estimator(private val runtime: String, private val snapshot: Map<String, List<Observation>>, private val allowReductions: Boolean = true) {
        fun estimate(payload: String): RequestMeasurement {
            val raw = RequestAdmission.estimate(payload)
            if (raw.promptTokens < 256) return raw
            val shape = shape(payload) ?: return raw
            val key = researchHash("$REVISION:$runtime:$shape")
            val samples = snapshot[key].orEmpty()
            val rates = samples.map { it.actual.toDouble() / it.baseline }.sorted()
            // One observed underestimate raises admission immediately. Reductions need six
            // distinct completed requests and can never reduce the byte estimate by over 25%.
            val maximum = rates.lastOrNull() ?: 1.0
            // Roll back a discount that exceeded its entire estimate plus
            // uncertainty. Require a fresh clean window on this exact route
            // and payload shape. Upward corrections always remain active.
            val cleanWindow = samples.size >= MIN_OBSERVATIONS && samples.takeLast(MIN_OBSERVATIONS).none { it.exceededReserve }
            val applied = maximum > 1.0 || allowReductions && cleanWindow
            val rate = if (applied) maxOf(0.75, maximum * 1.05) else 1.0
            val ratePpm = ceil(rate * 1_000_000).toLong()
            val prompt = ceil(raw.promptTokens.toDouble() * ratePpm / 1_000_000).toLong()
            val median = rates.getOrNull(rates.size / 2) ?: 1.0
            val residual = samples.maxOfOrNull { ceil(abs(it.actual - it.baseline * median)).toLong() } ?: 0
            return RequestMeasurement(
                prompt,
                maxOf(RequestAdmission.estimateSafety(prompt), residual),
                TokenMeasurementKind.UTF8_ESTIMATE,
                ProviderTokenCalibrationEvidence(REVISION, key, runtime, researchHash(payload), raw.promptTokens, samples.size, ratePpm, residual, applied)
            )
        }
    }

    /** Ambiguous retries, cached jobs, estimates and interim observations cannot train this cache. */
    @Synchronized
    fun observeCompleted(
        receipts: List<RequestAdmissionReceipt>,
        inputTokens: Long?,
        inputSource: String,
        finalUsage: Boolean,
        completed: Boolean,
        reusedOrMixed: Boolean
    ): Boolean {
        if (!completed || !finalUsage || reusedOrMixed || inputSource !in setOf("provider_reported", "runtime_reported") || inputTokens == null || inputTokens !in 1..Int.MAX_VALUE.toLong()) return false
        val request = receipts.singleOrNull() ?: return false
        if (request.measurement != TokenMeasurementKind.UTF8_ESTIMATE) return false
        val evidence = request.tokenEstimateCalibration ?: return false
        val attempt = request.physicalAttemptId?.takeIf { it.isNotBlank() } ?: return false
        if (evidence.revision != REVISION ||
            evidence.uncalibratedPromptTokens < 256 ||
            evidence.runtimeIdentity != runtimeIdentity(request.runtime, request.serializerRevision) ||
            evidence.requestSha256 != request.preparedTurn?.wireSha256
        ) {
            return false
        }
        val at = now()
        expire(at)
        if (attempt in seen) return false
        // Stop accepting new observations at this bounded deduplication limit until they expire.
        // Eviction must not let a repeated physical attempt become a new training sample.
        if (seen.size >= MAX_KEYS * MAX_OBSERVATIONS * 2) return false
        seen[attempt] = at
        val samples = entries.getOrPut(evidence.keySha256) { ArrayDeque() }
        val exceededReserve = evidence.applied &&
            evidence.ratePartsPerMillion < 1_000_000L &&
            inputTokens > request.promptTokens &&
            inputTokens - request.promptTokens > maxOf(RequestAdmission.estimateSafety(request.promptTokens), evidence.maximumResidualTokens)
        samples += Observation(attempt, evidence.uncalibratedPromptTokens, inputTokens, at, exceededReserve)
        while (samples.size > MAX_OBSERVATIONS) samples.removeFirst()
        while (entries.size > MAX_KEYS) entries.remove(entries.keys.first())
        return true
    }
}
