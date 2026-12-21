package dev.chungjungsoo.gptmobile.data.agent

/** Conservative relevance signals. These never grant network access or diagnose a user. */
internal object SafetyCriticalIntent {
    private val subject = Regex("""(?i)\b(?:medical|medicine|medication|pregnan\w*|induction of labo[u]?r|blood pressure|antibiotics?|dosage|vaccine|chest pain|stroke|heart attack|infection)\b""")
    private val decision = Regex("""(?i)\b(?:risks?|benefits?|safe|safety|side effects?|complications?|should I|when should|how much|dosage|emergency|symptoms?|treat(?:ment)?)\b""")
    private val nonClinicalTask = Regex("""(?i)^\s*(?:please\s+)?(?:write|compose|translate|rewrite|summari[sz]e|fictional|define)\b""")
    private val urgent = Regex("""(?i)\b(?:I (?:have|am having)|I['’]m having|my (?:mother|father|partner|child) (?:has|is having))\s+(?:severe\s+|sudden\s+)?(?:chest pain|signs of a stroke|trouble breathing|difficulty breathing)\b""")

    fun needsEvidence(task: String): Boolean = task.length <= 1400 &&
        !nonClinicalTask.containsMatchIn(task) &&
        subject.containsMatchIn(task) &&
        decision.containsMatchIn(task)

    fun urgentGuidance(task: String): String? = if (urgent.containsMatchIn(task)) {
        "If this is happening now, call emergency services immediately. Do not drive yourself."
    } else {
        null
    }
}
