package dev.chungjungsoo.gptmobile.data.research

import java.util.Locale

/** A busy work lease cannot consume a reader slot or prevent another page on that host. */
internal class ResearchReaderWave(private val limit: Int) {
    private val hosts = hashSetOf<String>()
    private val attempted = hashSetOf<String>()
    val full: Boolean get() = hosts.size >= limit

    fun admit(host: String, work: String, claim: (String) -> Boolean): Boolean {
        val normalized = host.lowercase(Locale.ROOT).trimEnd('.').removePrefix("www.")
        if (full || normalized in hosts || !attempted.add(work) || !claim(work)) return false
        hosts += normalized
        return true
    }
}
