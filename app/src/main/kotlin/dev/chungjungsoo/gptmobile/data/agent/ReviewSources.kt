package dev.chungjungsoo.gptmobile.data.agent

/** A correction may introduce only identifiers from complete source headers in its packet. */
internal object ReviewSources {
    private val reference = Regex("""\[S(\d+)]""")
    private val header = Regex("""(?m)^\[S([1-9]\d{0,3})] [^\r\n]+""")

    fun supported(original: String, revision: String, evidence: String, admitted: Set<String>): Boolean {
        val known = reference.findAll(original).mapTo(hashSetOf()) { it.groupValues[1] }
        header.findAll(evidence).map { it.groupValues[1] }.filterTo(known) { "S$it" in admitted }
        return reference.findAll(revision).all { it.groupValues[1] in known }
    }
}
