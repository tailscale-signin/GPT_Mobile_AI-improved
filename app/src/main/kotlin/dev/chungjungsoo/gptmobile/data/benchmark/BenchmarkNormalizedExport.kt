package dev.chungjungsoo.gptmobile.data.benchmark

import java.io.OutputStream
import java.security.MessageDigest
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.put

private const val CANONICAL_ID = "benchmarkCanonicalId"
private const val SAMPLE_REFERENCE = "benchmarkSampleRef"
private const val ORIGINAL_FIELDS = "benchmarkOriginalFields"
private const val NORMALIZATION_POLICY = "benchmark-canonical-records-v2"
private const val MAX_CANONICAL_SAMPLE_INDEX = 8192
private val REQUEST_RECEIPT_FIELDS = setOf("benchmarkReceiptId", "benchmarkRequestId")

/** Metadata owns only these explicit fields; colliding original fields remain evidence. */
private fun benchmarkAttachMetadata(record: JsonObject, metadata: Map<String, JsonElement>, reserved: Set<String>): JsonObject {
    val originals = record.filterKeys { it in reserved || it == ORIGINAL_FIELDS }
    return JsonObject(
        record.filterKeys { it !in reserved && it != ORIGINAL_FIELDS } + metadata +
            if (originals.isEmpty()) emptyMap() else mapOf(ORIGINAL_FIELDS to JsonObject(originals))
    )
}

/** Bounded IDs/digests only. Full sample bodies stay in their owning run, never in this index. */
internal class BenchmarkNormalizedExportOutput(private val output: BenchmarkExportOutput) : BenchmarkExportOutput {
    private val samplesByDigest = linkedMapOf<String, String>()
    private var referencedSamples = 0
    private var canonicalSamples = 0
    private var unindexedSamples = 0

    override fun put(name: String, value: JsonElement) {
        if (name in setOf("runs", "attempts") && value is JsonArray) {
            put(name, benchmarkExportRecords(value.asSequence()))
        } else {
            output.put(name, value)
        }
    }

    override fun put(name: String, records: BenchmarkExportRecords) {
        output.put(
            name,
            BenchmarkExportRecords { emit ->
                records.writeTo { original ->
                    emit(
                        when (name) {
                            "runs" -> normalizeRun(original)
                            "attempts" -> normalizeAttempt(original)
                            else -> original
                        }
                    )
                }
            }
        )
    }

    private fun normalizeRun(element: JsonElement): JsonElement {
        val run = element as? JsonObject ?: return element
        val runId = run.string("id") ?: return element
        val fields = run.toMutableMap()
        (run["samples"] as? JsonArray)?.let { samples ->
            fields["samples"] = JsonArray(samples.mapIndexed { ordinal, sample -> canonicalSample(sample, "run:$runId:sample:$ordinal") })
        }
        (run["readiness"] as? JsonObject)?.let { readiness ->
            val normalized = readiness.toMutableMap()
            // Probe records own readiness samples; checks reference the same exact observation.
            (readiness["probes"] as? JsonArray)?.let { probes ->
                normalized["probes"] = JsonArray(probes.mapIndexed { ordinal, probe -> normalizeSampleOwner(probe, "run:$runId:probe:$ordinal", false) })
            }
            (readiness["checks"] as? JsonArray)?.let { checks ->
                normalized["checks"] = JsonArray(checks.mapIndexed { ordinal, check -> normalizeSampleOwner(check, "run:$runId:check:$ordinal", true) })
            }
            fields["readiness"] = JsonObject(normalized)
        }
        return benchmarkAttachMetadata(JsonObject(fields), mapOf(CANONICAL_ID to JsonPrimitive("run:$runId")), setOf(CANONICAL_ID))
    }

    private fun normalizeAttempt(element: JsonElement): JsonElement {
        val attempt = element as? JsonObject ?: return element
        return normalizeSampleOwner(attempt, "attempt:${attempt.string("id") ?: return element}", true)
    }

    private fun normalizeSampleOwner(element: JsonElement, owner: String, mayReference: Boolean): JsonElement {
        val record = element as? JsonObject ?: return element
        val sample = record["sample"] as? JsonObject ?: return benchmarkAttachMetadata(record, emptyMap(), setOf(SAMPLE_REFERENCE))
        val reference = if (mayReference) samplesByDigest[benchmarkJsonDigest(sample)] else null
        return if (reference == null) {
            benchmarkAttachMetadata(JsonObject(record + ("sample" to canonicalSample(sample, owner))), emptyMap(), setOf(SAMPLE_REFERENCE))
        } else {
            referencedSamples++
            benchmarkAttachMetadata(JsonObject(record + ("sample" to JsonNull)), mapOf(SAMPLE_REFERENCE to JsonPrimitive(reference)), setOf(SAMPLE_REFERENCE))
        }
    }

    private fun canonicalSample(element: JsonElement, fallback: String): JsonElement {
        val sample = element as? JsonObject ?: return element
        val id = "sample:" + benchmarkHash(sample.string("attemptId")?.let { "$fallback:$it" } ?: fallback)
        canonicalSamples++
        if (samplesByDigest.size < MAX_CANONICAL_SAMPLE_INDEX) {
            samplesByDigest.putIfAbsent(benchmarkJsonDigest(sample), id)
        } else {
            // A large export remains complete when the deduplication index is full.
            unindexedSamples++
        }
        val fields = sample.toMutableMap()
        (sample["rounds"] as? JsonArray)?.let { rounds ->
            fields["rounds"] = JsonArray(
                rounds.mapIndexed { ordinal, element ->
                    val round = element as? JsonObject ?: return@mapIndexed element
                    val values = round.toMutableMap()
                    for (key in listOf("providerTimingObservations", "cacheObservations", "reasoningControls")) {
                        (round[key] as? JsonArray)?.let { receipts ->
                            values[key] = JsonArray(
                                receipts.mapIndexed receiptMap@{ index, value ->
                                    val receipt = value as? JsonObject ?: return@receiptMap value
                                    val request = receipt.string("invocationIdHash")?.let { "invocation:$it" } ?: receipt.string("requestIdHash")?.let { "provider:$it" }
                                    benchmarkAttachMetadata(
                                        receipt,
                                        buildMap {
                                            put("benchmarkReceiptId", JsonPrimitive("receipt:" + benchmarkHash("$id:$ordinal:$key:$index")))
                                            // No synthetic request identity is substituted for missing dispatch evidence.
                                            request?.let { put("benchmarkRequestId", JsonPrimitive("request:$it")) }
                                        },
                                        REQUEST_RECEIPT_FIELDS
                                    )
                                }
                            )
                        }
                    }
                    JsonObject(values)
                }
            )
        }
        for (key in listOf("fixtureCallReceipts", "fixtureReplayReceipts")) {
            (sample[key] as? JsonArray)?.let { receipts ->
                fields[key] = JsonArray(
                    receipts.mapIndexed { index, value ->
                        val receipt = value as? JsonObject ?: return@mapIndexed value
                        benchmarkAttachMetadata(receipt, mapOf("benchmarkReceiptId" to JsonPrimitive("receipt:" + benchmarkHash("$id:$key:$index"))), setOf("benchmarkReceiptId"))
                    }
                )
            }
        }
        return benchmarkAttachMetadata(JsonObject(fields), mapOf(CANONICAL_ID to JsonPrimitive(id)), setOf(CANONICAL_ID))
    }

    fun descriptor(): JsonObject = buildJsonObject {
        put("policy", NORMALIZATION_POLICY)
        put("canonicalSamples", canonicalSamples)
        put("referencedSamples", referencedSamples)
        put("unindexedSamples", unindexedSamples)
        put("maximumIndexedSamples", MAX_CANONICAL_SAMPLE_INDEX)
        put("sampleReference", "benchmarkSampleRef resolves only to an exact retained canonical sample; readers must resolve references before decoding attempts or readiness checks")
        put("requestIdentity", "benchmarkRequestId joins an observed invocation/request hash only; an absent request identity remains unknown")
        put("originalFields", "benchmarkOriginalFields preserves original fields that collide with metadata at its defined record location; arbitrary nested JSON is never interpreted as normalization metadata")
    }
}

/** v1/v2/storage backups are unchanged; v3 references are verified before decoding domain types. */
internal fun restoreBenchmarkNormalizedExport(root: JsonObject): JsonObject {
    if (root.string("format") != "gptmobile.benchmarks.v3") return root
    val preservesOriginals = (root["normalization"] as? JsonObject)?.string("policy") == NORMALIZATION_POLICY
    val samples = linkedMapOf<String, JsonObject>()
    fun collectSample(element: JsonElement?) {
        val sample = element as? JsonObject ?: return
        sample.string(CANONICAL_ID)?.takeIf { it.startsWith("sample:") }?.let { id ->
            val previous = samples.putIfAbsent(id, sample)
            require(previous == null || previous == sample) { "Conflicting canonical benchmark sample identity." }
        }
    }
    for (element in (root["runs"] as? JsonArray).orEmpty()) {
        val run = element as? JsonObject ?: continue
        (run["samples"] as? JsonArray).orEmpty().forEach(::collectSample)
        val readiness = run["readiness"] as? JsonObject
        for (key in listOf("probes", "checks")) {
            (readiness?.get(key) as? JsonArray).orEmpty().forEach { collectSample((it as? JsonObject)?.get("sample")) }
        }
    }
    (root["attempts"] as? JsonArray).orEmpty().forEach { collectSample((it as? JsonObject)?.get("sample")) }

    fun restoreMetadata(record: JsonObject, reserved: Set<String>): JsonObject {
        val originals = if (preservesOriginals && ORIGINAL_FIELDS in record) {
            requireNotNull(record[ORIGINAL_FIELDS] as? JsonObject) { "Invalid original benchmark metadata fields." }.also { fields ->
                require(fields.keys.all { it in reserved || it == ORIGINAL_FIELDS }) { "Unexpected original benchmark metadata field." }
            }
        } else {
            null
        }
        return JsonObject(record.filterKeys { it !in reserved && (originals == null || it != ORIGINAL_FIELDS) } + originals.orEmpty())
    }
    fun restoreSample(element: JsonElement): JsonElement {
        val sample = element as? JsonObject ?: return element
        val fields = sample.toMutableMap()
        (sample["rounds"] as? JsonArray)?.let { rounds ->
            fields["rounds"] = JsonArray(
                rounds.map { value ->
                    val round = value as? JsonObject ?: return@map value
                    val values = round.toMutableMap()
                    for (key in listOf("providerTimingObservations", "cacheObservations", "reasoningControls")) {
                        (round[key] as? JsonArray)?.let { receipts ->
                            values[key] = JsonArray(receipts.map { if (it is JsonObject) restoreMetadata(it, REQUEST_RECEIPT_FIELDS) else it })
                        }
                    }
                    JsonObject(values)
                }
            )
        }
        for (key in listOf("fixtureCallReceipts", "fixtureReplayReceipts")) {
            (sample[key] as? JsonArray)?.let { receipts ->
                fields[key] = JsonArray(receipts.map { if (it is JsonObject) restoreMetadata(it, setOf("benchmarkReceiptId")) else it })
            }
        }
        return restoreMetadata(JsonObject(fields), setOf(CANONICAL_ID))
    }
    fun restoreSampleOwner(element: JsonElement): JsonElement {
        val owner = element as? JsonObject ?: return element
        val fields = owner.toMutableMap()
        val reference = if (SAMPLE_REFERENCE in owner) requireNotNull(owner.string(SAMPLE_REFERENCE)) { "Invalid canonical benchmark sample reference." } else null
        if (reference != null) {
            require(owner["sample"] == null || owner["sample"] == JsonNull) { "A benchmark sample cannot have both a body and a reference." }
            fields["sample"] = restoreSample(requireNotNull(samples[reference]) { "Missing canonical benchmark sample reference." })
        } else {
            owner["sample"]?.let { fields["sample"] = restoreSample(it) }
        }
        return restoreMetadata(JsonObject(fields), setOf(SAMPLE_REFERENCE))
    }
    val fields = root.toMutableMap()
    (root["runs"] as? JsonArray)?.let { runs ->
        fields["runs"] = JsonArray(
            runs.map { value ->
                val run = value as? JsonObject ?: return@map value
                val values = run.toMutableMap()
                (run["samples"] as? JsonArray)?.let { values["samples"] = JsonArray(it.map(::restoreSample)) }
                (run["readiness"] as? JsonObject)?.let { readiness ->
                    val restored = readiness.toMutableMap()
                    for (key in listOf("probes", "checks")) {
                        (readiness[key] as? JsonArray)?.let { restored[key] = JsonArray(it.map(::restoreSampleOwner)) }
                    }
                    values["readiness"] = JsonObject(restored)
                }
                restoreMetadata(JsonObject(values), setOf(CANONICAL_ID))
            }
        )
    }
    (root["attempts"] as? JsonArray)?.let { fields["attempts"] = JsonArray(it.map(::restoreSampleOwner)) }
    return JsonObject(fields)
}

/** Reject conflicting reused identities instead of silently replacing forensic evidence. */
internal fun benchmarkDeduplicateBackupRecords(root: JsonObject): JsonObject {
    val fields = root.toMutableMap()
    for (name in listOf("runs", "attempts", "batches")) {
        val records = root[name] as? JsonArray ?: continue
        val unique = linkedMapOf<String, JsonElement>()
        records.forEach { record ->
            val id = (record as? JsonObject)?.string("id") ?: throw IllegalArgumentException("Missing benchmark record identity.")
            val previous = unique.putIfAbsent(id, record)
            require(previous == null || previous == record) { "Conflicting overlapping benchmark records." }
        }
        fields[name] = JsonArray(unique.values.toList())
    }
    return JsonObject(fields)
}

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

/** Hash the canonical JSON byte stream without allocating a second full sample string. */
@OptIn(ExperimentalSerializationApi::class)
private fun benchmarkJsonDigest(element: JsonElement): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val sink = object : OutputStream() {
        override fun write(value: Int) = digest.update(value.toByte())
        override fun write(bytes: ByteArray, offset: Int, length: Int) = digest.update(bytes, offset, length)
    }
    fun write(value: JsonElement) {
        when (value) {
            is JsonObject -> {
                sink.write('{'.code)
                value.entries.sortedBy { it.key }.forEachIndexed { index, (key, item) ->
                    if (index > 0) sink.write(','.code)
                    benchmarkExportJson.encodeToStream(JsonElement.serializer(), JsonPrimitive(key), sink)
                    sink.write(':'.code)
                    write(item)
                }
                sink.write('}'.code)
            }
            is JsonArray -> {
                sink.write('['.code)
                value.forEachIndexed { index, item ->
                    if (index > 0) sink.write(','.code)
                    write(item)
                }
                sink.write(']'.code)
            }
            else -> benchmarkExportJson.encodeToStream(JsonElement.serializer(), value, sink)
        }
    }
    write(element)
    return digest.digest().joinToString("") { "%02x".format(it) }
}
