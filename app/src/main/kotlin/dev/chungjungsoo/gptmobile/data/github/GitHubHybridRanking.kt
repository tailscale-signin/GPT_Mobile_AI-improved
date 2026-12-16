package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import kotlin.math.ln

/** Bounded BM25F over retained metadata. Ranking never establishes source or access evidence. */
internal object GitHubHybridRanking {
    // Semantic rankers return cosine similarity. Reject impossible values before
    // rank fusion so a corrupt or mismatched vector cannot win solely by scale.
    private const val MAX_COSINE_ROUNDING_DRIFT = 1e-6
    private val words = Regex("[\\p{L}\\p{N}]+")
    private val camel = Regex("([a-z0-9])([A-Z])")
    private val acronym = Regex("([A-Z])([A-Z][a-z])")
    private val weights = doubleArrayOf(4.0, 6.0, 1.5)
    private val normalization = doubleArrayOf(0.35, 0.6, 0.75)
    private val structuralTerms = setOf("app", "src", "main", "test", "tests", "kotlin", "java", "kt", "kts", "com", "dev", "org")

    private data class Field(val length: Int, val frequencies: Map<String, Int>)
    private data class Record(val file: GitHubContextFile, val fields: List<Field>)

    fun score(
        query: String,
        files: Collection<GitHubContextFile>,
        featurePaths: Set<String> = emptySet(),
        featureEntries: Set<String> = emptySet(),
        featureTests: Set<String> = emptySet()
    ): Map<String, Double> {
        val boundedQuery = query.take(6000)
        val terms = GitHubContextTerms.terms(boundedQuery, 48) - structuralTerms
        val records = files.asSequence().take(20_000).distinctBy { it.path }.map { file ->
            Record(
                file,
                listOf(
                    field(file.path.take(2048), terms, 256),
                    field(file.symbols.take(4096), terms, 512),
                    field(file.documentation.take(4096), terms, 512)
                )
            )
        }.toList()
        if (records.isEmpty()) return emptyMap()
        val average = DoubleArray(3) { i -> records.sumOf { it.fields[i].length }.toDouble().div(records.size).coerceAtLeast(1.0) }
        val idf = terms.associateWith { term ->
            val count = records.count { record -> record.fields.any { term in it.frequencies } }
            ln(1.0 + (records.size - count + 0.5) / (count + 0.5))
        }
        return records.associate { record ->
            var score = terms.sumOf { term ->
                // Aggregate weighted, length-normalized field frequencies before saturation.
                val frequency = record.fields.mapIndexed { index, field ->
                    weights[index] * (field.frequencies[term] ?: 0) /
                        (1.0 - normalization[index] + normalization[index] * field.length / average[index])
                }.sum()
                idf.getValue(term) * (2.2 * frequency / (1.2 + frequency))
            }
            if (record.file.path in boundedQuery) score += 200.0
            if (record.file.path in featurePaths) score += 12.0
            if (record.file.path in featureEntries) score += 4.0
            if (record.file.path in featureTests) score += 6.0
            record.file.path to score
        }
    }

    /** Keep lexical leaders and diverse summaries so embeddings can discover nonlexical files. */
    fun semanticCandidates(files: Collection<GitHubContextFile>, lexicalScores: Map<String, Double>): List<GitHubContextFile> {
        val eligible = files.asSequence().take(20_000).distinctBy { it.path }
            .filter { it.symbols.isNotBlank() || it.documentation.isNotBlank() || it.references.isNotBlank() }.toList()
        val lexical = eligible.filter { lexicalScores[it.path]?.let { score -> score.isFinite() && score > 0 } == true }
            .sortedWith(compareByDescending<GitHubContextFile> { lexicalScores[it.path] ?: 0.0 }.thenBy { it.path }).take(24)
        val used = lexical.mapTo(hashSetOf()) { it.path }
        // Retained references add bounded dependency candidates before alphabetical
        // directory sampling. These are lexical candidates, never compiler proof.
        val symbols = lexical.asSequence().flatMap { it.declaredNames.asSequence().take(256) }
            .filter { it.length in 3..160 }.distinct().take(256).toSet()
        val related = eligible.asSequence().filter { it.path !in used && it.references.isNotBlank() }
            .map { file -> file to file.references.lineSequence().take(2048).distinct().count(symbols::contains) }
            .filter { it.second > 0 }.sortedWith(compareByDescending<Pair<GitHubContextFile, Int>> { it.second }.thenBy { it.first.path })
            .take(12).map { it.first }.toList()
        used += related.map { it.path }
        val diverse = eligible.filter { it.path !in used }
            .groupBy { it.path.substringBeforeLast('/', "") }
            .toSortedMap().values.map { group ->
                group.sortedWith(compareByDescending<GitHubContextFile> { it.documentation.isNotBlank() }.thenBy { it.path }).toMutableList()
            }
        val selected = (lexical + related).toMutableList()
        var depth = 0
        while (selected.size < 48 && diverse.any { depth < it.size }) {
            for (group in diverse) {
                group.getOrNull(depth)?.let(selected::add)
                if (selected.size == 48) break
            }
            depth++
        }
        return selected
    }

    fun summary(file: GitHubContextFile): String = buildString {
        append(file.path.take(1024))
        if (file.symbols.isNotBlank()) append("\nDeclarations: ").append(file.symbols.take(1400))
        if (file.documentation.isNotBlank()) append("\nDocumentation: ").append(file.documentation.take(900))
        if (file.references.isNotBlank()) append("\nReference candidates: ").append(file.references.take(500))
    }

    /** Keep only valid cosine results; tolerate harmless floating-point drift at 1. */
    fun validatedSemanticScores(semantic: Map<String, Double>, allowedPaths: Set<String>): Map<String, Double> =
        semantic.entries.asSequence()
            .filter {
                it.key in allowedPaths &&
                    it.value.isFinite() &&
                    it.value > 0.0 &&
                    it.value <= 1.0 + MAX_COSINE_ROUNDING_DRIFT
            }
            .associate { it.key to it.value.coerceAtMost(1.0) }

    /** Reciprocal-rank fusion avoids treating cosine similarity as a calibrated BM25F score. */
    fun fuse(lexical: Map<String, Double>, semantic: Map<String, Double>, allowedPaths: Set<String>): Map<String, Double> {
        val lexicalOrder = lexical.entries.filter { it.key in allowedPaths && it.value.isFinite() && it.value > 0 }
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        val semanticOrder = validatedSemanticScores(semantic, allowedPaths).entries
            .sortedWith(compareByDescending<Map.Entry<String, Double>> { it.value }.thenBy { it.key })
        val result = linkedMapOf<String, Double>()
        lexicalOrder.forEachIndexed { rank, entry -> result[entry.key] = 1.0 / (60 + rank + 1) }
        semanticOrder.forEachIndexed { rank, entry -> result[entry.key] = (result[entry.key] ?: 0.0) + 1.0 / (60 + rank + 1) }
        return result
    }

    private fun field(text: String, terms: Set<String>, limit: Int): Field {
        val tokens = words.findAll(text.replace(acronym, "$1 $2").replace(camel, "$1 $2").lowercase(Locale.ROOT)).take(limit)
        var length = 0
        val frequency = mutableMapOf<String, Int>()
        for (match in tokens) {
            length++
            if (match.value in terms) frequency[match.value] = (frequency[match.value] ?: 0) + 1
        }
        return Field(length, frequency)
    }
}
