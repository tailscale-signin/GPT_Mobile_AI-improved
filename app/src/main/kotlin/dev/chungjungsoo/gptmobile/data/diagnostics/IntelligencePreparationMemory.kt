package dev.chungjungsoo.gptmobile.data.diagnostics

/** Optional source parsing leaves room for a foreground capture and avoids heap oscillation. */
internal class IntelligencePreparationMemory {
    private var paused = false

    @Synchronized
    fun available(memory: DiagnosticExportMemory): Boolean {
        val reserve = (memory.javaMaxBytes / 8).coerceIn(16 * MIB, 64 * MIB)
        val recovery = reserve + (memory.javaMaxBytes / 16).coerceIn(8 * MIB, 32 * MIB)
        paused = memory.javaMaxBytes <= 0 || memory.javaHeadroomBytes < if (paused) recovery else reserve
        return !paused
    }

    companion object {
        private const val MIB = 1024L * 1024
    }
}
