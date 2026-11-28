package dev.chungjungsoo.gptmobile.data.diagnostics

/** Choose bounded work before temporary JSON/redaction copies consume the remaining ART heap. */
internal object DiagnosticCaptureMemoryPolicy {
    private const val MIB = 1024L * 1024

    fun reduced(requested: Boolean, memory: DiagnosticExportMemory): Boolean {
        val reserve = minOf(96L * MIB, maxOf(48L * MIB, memory.javaMaxBytes / 4))
        return requested || memory.javaHeadroomBytes < reserve
    }

    /** A small but currently quiet heap still benefits from one hydrated database row at a time. */
    fun cooperative(memory: DiagnosticExportMemory, reduced: Boolean): Boolean =
        reduced || memory.javaMaxBytes <= 384L * MIB
}
