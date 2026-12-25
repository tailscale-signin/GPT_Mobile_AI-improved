package dev.chungjungsoo.gptmobile.data.agent

/** Conservative relevance signals. These never grant network access or diagnose a user. */
internal object SafetyCriticalIntent {
    private val subject = Regex("""(?i)\b(?:medical|hydrogen\s+inhalation|inhaled\s+hydrogen|medicine|medication|pregnan\w*|labo[u]?r|giving birth|contractions?|blood pressure|antibiotics?|dosage|vaccine|chest pain|stroke|heart attack|infection)\b""")
    private val decision = Regex("""(?i)\b(?:risks?|benefits?|safe|safety|side effects?|complications?|should I|when should|how much|dosage|emergency|symptoms?|treat(?:ment)?)\b""")
    private val nonClinicalTask = Regex("""(?i)^\s*(?:please\s+)?(?:write|compose|translate|rewrite|summari[sz]e|fictional|define)\b""")
    private val urgent = Regex("""(?i)\b(?:I (?:have|am having)|I['’]m having|my (?:mother|father|partner|child) (?:has|is having))\s+(?:severe\s+|sudden\s+)?(?:chest pain|signs of a stroke|trouble breathing|difficulty breathing)\b""")
    private val maternity = Regex("""(?i)\b(?:pregnan\w*|labo[u]?r|giving birth|contractions?|\d{1,2}\s*weeks?\s*(?:and\s*\d+\s*days?)?)\b""")
    private val severePain = Regex("""(?i)\b(?:severe|unbearable|extreme|intense|constant|sudden)\s+(?:abdominal\s+|back\s+|stomach\s+|pelvic\s+|labo[u]?r\s+)?pain\b|\bpain\s+(?:is|feels)\s+(?:severe|unbearable|extreme|intense)\b""")
    private val hypothetical = Regex("""(?i)^\s*(?:write|translate|summari[sz]e|define|in a (?:novel|story))\b""")

    fun needsEvidence(task: String): Boolean = task.length <= 1400 &&
        !nonClinicalTask.containsMatchIn(task) &&
        subject.containsMatchIn(task) &&
        decision.containsMatchIn(task)

    fun urgentGuidance(task: String): String? = when {
        hypothetical.containsMatchIn(task) -> null
        maternity.containsMatchIn(task) && severePain.containsMatchIn(task) ->
            "If this is happening now, contact your maternity unit immediately. For severe constant pain, heavy bleeding, fainting or trouble breathing, call emergency services. Do not drive yourself."
        urgent.containsMatchIn(task) -> "If this is happening now, call emergency services immediately. Do not drive yourself."
        else -> null
    }
}
