package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import kotlin.math.ln
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Immutable per-field tokens are retained alongside each authorized blob catalog. */
internal data class GitHubRankingField(val length: Int, val frequencies: Map<String, Int>) {
    fun json() = buildJsonObject {
        put("length", length)
        put("terms", buildJsonObject { frequencies.forEach { (term, count) -> put(term, count) } })
    }

    companion object {
        private val words = Regex("[\\p{L}\\p{N}]+")
        private val camel = Regex("([a-z0-9])([A-Z])")
        private val acronym = Regex("([A-Z])([A-Z][a-z])")
        fun build(text: String, limit: Int): GitHubRankingField {
            val frequencies = linkedMapOf<String, Int>()
            var length = 0
            for (match in words.findAll(text.replace(acronym, "$1 $2").replace(camel, "$1 $2").lowercase(Locale.ROOT)).take(limit)) {
                length++
                frequencies[match.value] = (frequencies[match.value] ?: 0) + 1
            }
            return GitHubRankingField(length, frequencies)
        }
        fun read(value: JsonObject?, limit: Int): GitHubRankingField? {
            val length = (value?.get("length") as? JsonPrimitive)?.intOrNull?.takeIf { it in 0..limit } ?: return null
            val terms = value["terms"] as? JsonObject ?: return null
            if (terms.size > limit) return null
            val frequencies = linkedMapOf<String, Int>()
            for ((term, count) in terms) {
                if (term.length !in 1..4096 || words.matchEntire(term)?.value != term) return null
                frequencies[term] = (count as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..limit } ?: return null
            }
            if (frequencies.values.sum() != length) return null
            return GitHubRankingField(length, frequencies)
        }
        fun metadata(symbols: String, documentation: String, previous: JsonObject? = null): JsonObject {
            val fingerprint = metadataFingerprint(symbols, documentation)
            if (previous?.get("version") == JsonPrimitive(1) && previous["source_hash"] == JsonPrimitive(fingerprint)) return previous
            return buildJsonObject {
                put("version", 1)
                put("source_hash", fingerprint)
                put("symbols", build(symbols.take(4096), 512).json())
                put("documentation", build(documentation.take(4096), 512).json())
            }
        }
        fun metadataFingerprint(symbols: String, documentation: String): String = GitHubRepositoryStateStore.digest("${symbols.take(4096)}|${documentation.take(4096)}")
    }
}

/** Posting and corpus changes are proportional to changed metadata. Query scoring
 * visits only matching postings and explicit feature/path boosts. No source read
 * or ranking result confers access or source-completeness authority. */
internal class GitHubRankingIndex {
    internal data class Record(val fingerprint: String, val fields: List<GitHubRankingField>)
    private val records = linkedMapOf<String, Record>()
    private val postings = hashMapOf<String, MutableSet<String>>()
    private val lengths = LongArray(3)
    private var postingCount = 0
    var changedFiles = 0
        private set
    var scoredFiles = 0
        private set
    val size get() = records.size

    @Volatile var estimatedBytes = 0L
        private set

    private fun charge(path: String, record: Record): Long =
        256L + path.length * 2L + record.fields.sumOf { field -> field.frequencies.keys.sumOf { 144L + it.length * 2L } }

    fun reconcile(files: Collection<GitHubContextFile>, checkCurrent: () -> Unit = {}) {
        val selected = files.asSequence().take(20_000).distinctBy { it.path }.associateBy { it.path }
        changedFiles = 0
        records.keys.filter { it !in selected }.forEach {
            remove(it)
            changedFiles++
        }
        for ((path, file) in selected) {
            checkCurrent()
            val fingerprint = GitHubRepositoryStateStore.digest("ranking-v1|${file.blobSha}|${file.symbols.take(4096)}|${file.documentation.take(4096)}")
            if (records[path]?.fingerprint == fingerprint) continue
            val retained = file.rankingFields?.takeIf { it["version"] == JsonPrimitive(1) && it["source_hash"] == JsonPrimitive(GitHubRankingField.metadataFingerprint(file.symbols, file.documentation)) }
            val fields = listOf(
                GitHubRankingField.build(path.take(2048), 256),
                GitHubRankingField.read(retained?.get("symbols") as? JsonObject, 512) ?: GitHubRankingField.build(file.symbols.take(4096), 512),
                GitHubRankingField.read(retained?.get("documentation") as? JsonObject, 512) ?: GitHubRankingField.build(file.documentation.take(4096), 512)
            )
            val next = Record(fingerprint, fields)
            remove(path)
            add(path, next)
            changedFiles++
        }
    }

    private fun add(path: String, record: Record) {
        val terms = record.fields.flatMap { it.frequencies.keys }.toSet()
        if (postingCount + terms.size > MAX_POSTINGS || estimatedBytes + charge(path, record) > MAX_INDEX_BYTES) throw RankingIndexCapacity()
        records[path] = record
        estimatedBytes += charge(path, record)
        record.fields.forEachIndexed { index, field -> lengths[index] += field.length }
        for (term in terms) postings.getOrPut(term) { linkedSetOf() }.add(path)
        postingCount += terms.size
    }

    private fun remove(path: String) {
        val previous = records.remove(path) ?: return
        estimatedBytes -= charge(path, previous)
        previous.fields.forEachIndexed { index, field -> lengths[index] -= field.length }
        for (term in previous.fields.flatMap { it.frequencies.keys }.toSet()) {
            val paths = postings.getValue(term)
            paths.remove(path)
            postingCount--
            if (paths.isEmpty()) postings.remove(term)
        }
    }

    fun score(query: String, featurePaths: Set<String> = emptySet(), featureEntries: Set<String> = emptySet(), featureTests: Set<String> = emptySet()): Map<String, Double> {
        scoredFiles = 0
        if (records.isEmpty()) return emptyMap()
        val bounded = query.take(6000)
        val terms = GitHubContextTerms.terms(bounded, 48) - STRUCTURAL_TERMS
        val selected = linkedSetOf<String>()
        terms.forEach { selected += postings[it].orEmpty() }
        selected += (featurePaths + featureEntries + featureTests).filter { it in records }
        selected += records.keys.filter { it in bounded }
        val average = DoubleArray(3) { (lengths[it].toDouble() / records.size).coerceAtLeast(1.0) }
        val idf = terms.associateWith { term ->
            val count = postings[term]?.size ?: 0
            ln(1.0 + (records.size - count + 0.5) / (count + 0.5))
        }
        scoredFiles = selected.size
        return selected.associateWith { path ->
            val record = records.getValue(path)
            var score = terms.sumOf { term ->
                val frequency = record.fields.mapIndexed { index, field ->
                    WEIGHTS[index] * (field.frequencies[term] ?: 0) / (1.0 - NORMALIZATION[index] + NORMALIZATION[index] * field.length / average[index])
                }.sum()
                idf.getValue(term) * (2.2 * frequency / (1.2 + frequency))
            }
            if (path in bounded) score += 200.0
            if (path in featurePaths) score += 12.0
            if (path in featureEntries) score += 4.0
            if (path in featureTests) score += 6.0
            score
        }
    }

    fun explanation(query: String, scores: Map<String, Double>, featurePaths: Set<String>): JsonArray {
        val terms = GitHubContextTerms.terms(query.take(6000), 48) - STRUCTURAL_TERMS
        return JsonArray(
            scores.entries.sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key }).take(12).map { (path, score) ->
                buildJsonObject {
                    put("path", path)
                    put("score", score)
                    put("matched_terms", JsonArray(terms.filter { path in postings[it].orEmpty() }.take(8).map(::JsonPrimitive)))
                    put("explicit_path", path in query.take(6000))
                    put("feature_mapping", path in featurePaths)
                    put("source_loaded", false)
                    put("execution_authority", false)
                }
            }
        )
    }

    fun snapshot(): JsonObject = buildJsonObject {
        put("version", 1)
        put("document_count", records.size)
        put("field_lengths", JsonArray(lengths.map(::JsonPrimitive)))
        val ordinals = records.keys.withIndex().associate { it.value to it.index }
        put("paths", JsonArray(records.keys.map(::JsonPrimitive)))
        put("postings", buildJsonObject { postings.forEach { (term, paths) -> put(term, JsonArray(paths.map { JsonPrimitive(ordinals.getValue(it)) })) } })
        put(
            "documents",
            buildJsonObject {
                records.forEach { (path, record) ->
                    put(
                        path,
                        buildJsonObject {
                            put("fingerprint", record.fingerprint)
                            put("fields", JsonArray(record.fields.map { it.json() }))
                        }
                    )
                }
            }
        )
    }

    companion object {
        private const val MAX_POSTINGS = 160_000
        private const val MAX_INDEX_BYTES = 16L * 1024 * 1024
        private val WEIGHTS = doubleArrayOf(4.0, 6.0, 1.5)
        private val NORMALIZATION = doubleArrayOf(0.35, 0.6, 0.75)
        private val STRUCTURAL_TERMS = setOf("app", "src", "main", "test", "tests", "kotlin", "java", "kt", "kts", "com", "dev", "org")
        fun restore(value: JsonObject?): GitHubRankingIndex? {
            if (value?.get("version") != JsonPrimitive(1)) return null
            val documents = value["documents"] as? JsonObject ?: return null
            if (documents.size > 20_000) return null
            val index = GitHubRankingIndex()
            try {
                for ((path, raw) in documents) {
                    if (path.length !in 1..2048) return null
                    val row = raw as? JsonObject ?: return null
                    val fingerprint = (row["fingerprint"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.matches(Regex("[a-f0-9]{64}")) } ?: return null
                    val fields = row["fields"] as? JsonArray ?: return null
                    if (fields.size != 3) return null
                    val parsed = fields.mapIndexed { at, field -> GitHubRankingField.read(field as? JsonObject, if (at == 0) 256 else 512) ?: return null }
                    index.add(path, Record(fingerprint, parsed))
                }
            } catch (_: RankingIndexCapacity) {
                return null
            }
            if (value["document_count"] != JsonPrimitive(index.size) || value["field_lengths"] != JsonArray(index.lengths.map(::JsonPrimitive))) return null
            val paths = value["paths"] as? JsonArray ?: return null
            if (paths != JsonArray(index.records.keys.map(::JsonPrimitive))) return null
            val savedPostings = value["postings"] as? JsonObject ?: return null
            if (savedPostings.size != index.postings.size) return null
            for ((term, raw) in savedPostings) {
                val rows = raw as? JsonArray ?: return null
                val decoded = rows.map { row ->
                    val ordinal = (row as? JsonPrimitive)?.intOrNull?.takeIf { it in paths.indices } ?: return null
                    (paths[ordinal] as JsonPrimitive).content
                }
                if (decoded.size != decoded.toSet().size || decoded.toSet() != index.postings[term]) return null
            }
            return index
        }
    }
}

internal class RankingIndexCapacity : RuntimeException()
