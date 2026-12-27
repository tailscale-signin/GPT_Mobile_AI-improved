package dev.chungjungsoo.gptmobile.data.rag

import java.util.Locale

/** Similarity alone cannot distinguish “I like X” from “I dislike X”. */
internal object MemoryConsolidation {
    private val word = Regex("""[+−-]?[\p{L}\p{N}]+(?:[.'’,:][\p{L}\p{N}]+)*%?""")
    private val qualifiers = setOf("no", "not", "never", "without", "except", "only", "sometimes", "always", "before", "after", "cannot", "avoid", "dislike", "não", "nunca", "sem", "sin")

    private fun terms(text: String) = word.findAll(text.lowercase(Locale.ROOT).replace('’', '\'')).map { it.value }.toList()

    // Keep the order and the next word so "2 metres and 3 feet" differs from "2 feet and 3 metres".
    private fun constraints(words: List<String>) = words.mapIndexedNotNull { index, token ->
        if (token.any(Char::isDigit) || token in qualifiers || token.endsWith("n't")) token to words.getOrNull(index + 1) else null
    }

    fun canMerge(existing: VaultFact, incoming: KnowledgeFact, scope: String, similarity: Double): Boolean {
        if (!similarity.isFinite() || similarity !in 0.96..1.0 || !existing.enabled || existing.awaitingReview || existing.supersededBy != null || existing.scope != scope) return false
        if (existing.fact.entity.id != incoming.entity.id || existing.fact.relation.relationType != incoming.relation.relationType) return false
        val old = terms(existing.fact.target.name)
        val new = terms(incoming.target.name)
        if (constraints(old) != constraints(new)) return false
        return old.intersect(new.toSet()).size.toDouble() / old.union(new).size.coerceAtLeast(1) >= 0.75
    }
}
