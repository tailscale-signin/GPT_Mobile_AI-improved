package dev.chungjungsoo.gptmobile.data.diagnostics

/** Choose bounded work before temporary JSON/redaction copies consume the remaining ART heap. */
internal object DiagnosticCaptureMemoryPolicy {
    private const val MIB = 1024L * 1024

    enum class Pressure { NORMAL, CONSTRAINED, EMERGENCY }

    /** Shared by live producers and exports; these observations are Java heap headroom, not RSS. */
    fun pressure(javaMaxBytes: Long, javaHeadroomBytes: Long): Pressure {
        val maximum = javaMaxBytes.coerceAtLeast(0)
        val headroom = javaHeadroomBytes.coerceAtLeast(0)
        val emergency = minOf(16L * MIB, maxOf(4L * MIB, maximum / 32))
        val reserve = minOf(96L * MIB, maxOf(48L * MIB, maximum / 4))
        return when {
            headroom < emergency -> Pressure.EMERGENCY
            headroom < reserve -> Pressure.CONSTRAINED
            else -> Pressure.NORMAL
        }
    }

    fun reduced(requested: Boolean, memory: DiagnosticExportMemory): Boolean = requested || pressure(memory.javaMaxBytes, memory.javaHeadroomBytes) != Pressure.NORMAL

    /** A small but currently quiet heap still benefits from one hydrated database row at a time. */
    fun cooperative(memory: DiagnosticExportMemory, reduced: Boolean): Boolean =
        reduced || memory.javaMaxBytes <= 384L * MIB

    /** A softer guard for in-flight capture: shrink work before reaching its hard admission floor. */
    fun constrainSourceReads(memory: DiagnosticExportMemory, minimumHeadroom: Long): Boolean {
        val headroom = memory.javaHeadroomBytes.coerceAtLeast(0)
        val minimum = minimumHeadroom.coerceAtLeast(0)
        val adaptiveReserve = minOf(96L * MIB, memory.javaMaxBytes.coerceAtLeast(0) / 4)
        return headroom < adaptiveReserve || headroom - minimum < maxOf(4L * MIB, minimum / 2)
    }

    /** Preserve large workspace streaming and extend it to other known large rows under pressure. */
    fun streamKnownRow(table: String, sourceBytes: Long, hydratedBytes: Long, maximumCharacters: Int, constrained: Boolean): Boolean =
        maximumCharacters >= 2048 &&
            maxOf(sourceBytes, hydratedBytes) > maximumCharacters / 2 &&
            (table == "workspace_records" || constrained)
}
