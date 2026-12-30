package dev.chungjungsoo.gptmobile.data.agent

/** New citations must match the actual source record supplied to the reviewer. */
internal object ReviewSources {
    private val reference = Regex("""\[(S\d+)]""", RegexOption.IGNORE_CASE)

    fun supported(original: String, revision: String, evidence: String, admitted: Map<String, String>): Boolean {
        val added = reference.findAll(revision).mapTo(hashSetOf()) { it.groupValues[1].uppercase() }
        if (added.isEmpty()) return true
        reference.findAll(original).forEach { added.remove(it.groupValues[1].uppercase()) }
        if (added.size > admitted.size) return false
        return added.all { id ->
            val record = admitted[id]?.trimEnd() ?: return false
            if (!record.startsWith("[$id] ") || !record.contains('\n')) return false
            var start = evidence.indexOf(record)
            while (start >= 0) {
                val end = start + record.length
                if ((start == 0 || evidence[start - 1] == '\n') && (end == evidence.length || evidence[end] == '\n')) return@all true
                start = evidence.indexOf(record, start + 1)
            }
            false
        }
    }
}
