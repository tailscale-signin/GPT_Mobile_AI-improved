package dev.chungjungsoo.gptmobile.data.diagnostics

import java.util.concurrent.atomic.AtomicInteger

/** Admission for temporary diagnostic work, before formatting, parsing or queue publication. */
internal object DiagnosticProcessingBudget {
    const val OMITTED = "[diagnostic content omitted]"
    const val OMITTED_EVENT = "{\"schema\":\"gptmobile.diagnostic-event.v1\",\"event\":\"DIAGNOSTIC_CONTENT_OMITTED\",\"fields\":{\"contentOmitted\":true}}"
    const val MAXIMUM_INPUT_CHARACTERS = 16 * 1024
    const val MAXIMUM_INPUT_BYTES = 32 * 1024
    const val MAXIMUM_OUTPUT_CHARACTERS = 8192
    const val MAXIMUM_OUTPUT_BYTES = 16 * 1024
    const val MAXIMUM_NODES = 256
    const val MAXIMUM_DEPTH = 32

    private val admission = Admission(IntelligenceMemoryPressure::diagnosticBand, IntelligenceMemoryPressure::enterDiagnosticEmergency, IntelligenceMemoryPressure::admittedDiagnosticWork)

    internal class Allowance(val constrained: Boolean) {
        private var nodes = MAXIMUM_NODES
        private var characters = 64 * 1024
        private var bytes = 128 * 1024
        var exhausted = false
            private set

        fun node(depth: Int): Boolean {
            if (exhausted || depth > MAXIMUM_DEPTH || --nodes < 0) {
                exhausted = true
                return false
            }
            return true
        }

        fun text(value: String): Boolean {
            if (exhausted || value.length > MAXIMUM_INPUT_CHARACTERS || value.length > characters) {
                exhausted = true
                return false
            }
            val count = diagnosticUtf8Length(value, minOf(bytes, MAXIMUM_INPUT_BYTES))
            if (count < 0) {
                exhausted = true
                return false
            }
            characters -= value.length
            bytes -= count
            return true
        }
    }

    /** Nested sanitizers share one allowance and one producer slot. No caller waits on logging. */
    fun <T> optional(block: (Allowance) -> T): T? = admission.optional(block)

    /** The production instance above is the only runtime owner; injected observations enable fault tests. */
    internal class Admission(
        private val pressure: () -> DiagnosticCaptureMemoryPolicy.Pressure,
        private val emergency: () -> Unit,
        private val admitted: (DiagnosticCaptureMemoryPolicy.Pressure) -> Unit = {}
    ) {
        private val active = AtomicInteger()
        private val current = ThreadLocal<Allowance?>()

        fun <T> optional(block: (Allowance) -> T): T? {
            var acquired = false
            var installed = false
            try {
                current.get()?.let { return if (it.exhausted) null else block(it) }
                val observedPressure = pressure()
                if (observedPressure == DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY) return null
                val maximum = if (observedPressure == DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED) 1 else 2
                while (true) {
                    val before = active.get()
                    if (before >= maximum) return null
                    if (active.compareAndSet(before, before + 1)) break
                }
                acquired = true
                val allowance = Allowance(observedPressure == DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED)
                current.set(allowance)
                installed = true
                admitted(observedPressure)
                return block(allowance)
            } catch (failure: VirtualMachineError) {
                try {
                    emergency()
                } finally {
                    throw failure
                }
            } catch (failure: Exception) {
                if (failure is java.util.concurrent.CancellationException) throw failure
                return null
            } catch (_: LinkageError) {
                return null
            } finally {
                // Keep the ThreadLocal entry; repeatedly removing it allocates a replacement on resume.
                try {
                    if (installed) current.set(null)
                } finally {
                    if (acquired) active.decrementAndGet()
                }
            }
        }
    }

    fun text(value: String, block: (Allowance) -> String): String = optional { allowance ->
        if (allowance.constrained || !allowance.text(value)) OMITTED else block(allowance)
    } ?: OMITTED
}

/** Counts UTF-8 without allocating an encoded copy. -1 means the supplied bound was exceeded. */
internal fun diagnosticUtf8Length(value: CharSequence, maximum: Int, start: Int = 0, end: Int = value.length): Int {
    var count = 0
    var index = start
    while (index < end) {
        val character = value[index++]
        count += when {
            character.code < 0x80 -> 1
            character.code < 0x800 -> 2
            character.isHighSurrogate() && index < end && value[index].isLowSurrogate() -> {
                index++
                4
            }
            character.isSurrogate() -> 1 // The JVM UTF-8 encoder replaces an unmatched surrogate with '?'.
            else -> 3
        }
        if (count > maximum) return -1
    }
    return count
}

/** A whole result is discarded on overflow; a partially sanitized prefix is never published. */
internal class DiagnosticTextSink(
    private val maximumCharacters: Int = DiagnosticProcessingBudget.MAXIMUM_OUTPUT_CHARACTERS,
    private val maximumBytes: Int = DiagnosticProcessingBudget.MAXIMUM_OUTPUT_BYTES
) {
    private val output = StringBuilder(maximumCharacters)
    private var bytes = 0
    var overflow = false
        private set

    fun append(value: CharSequence, start: Int = 0, end: Int = value.length): Boolean {
        if (overflow || end - start > maximumCharacters - output.length) {
            overflow = true
            return false
        }
        val count = diagnosticUtf8Length(value, maximumBytes - bytes, start, end)
        if (count < 0) {
            overflow = true
            return false
        }
        output.append(value, start, end)
        bytes += count
        return true
    }

    fun quoted(value: String): Boolean {
        if (!append("\"")) return false
        for (index in value.indices) {
            val character = value[index]
            val escaped = when (character) {
                '\"' -> "\\\""
                '\\' -> "\\\\"
                '\n' -> "\\n"
                '\r' -> "\\r"
                '\t' -> "\\t"
                '\b' -> "\\b"
                '\u000c' -> "\\f"
                else -> null
            }
            if (escaped != null) {
                if (!append(escaped)) return false
            } else if (character.code < 0x20) {
                if (!append("\\u00") || !append(HEX, character.code ushr 4, (character.code ushr 4) + 1) || !append(HEX, character.code and 15, (character.code and 15) + 1)) return false
            } else if (character.isHighSurrogate() && index + 1 < value.length && value[index + 1].isLowSurrogate()) {
                // Both UTF-16 units are appended together so UTF-8 accounting remains exact.
                if (!append(value, index, index + 2)) return false
            } else if (character.isLowSurrogate() && index > 0 && value[index - 1].isHighSurrogate()) {
                continue
            } else if (!append(value, index, index + 1)) {
                return false
            }
        }
        return append("\"")
    }

    fun finish(): String? = if (overflow) null else output.toString()

    private companion object {
        const val HEX = "0123456789abcdef"
    }
}

/** Bounded replacement supports the fixed literal/$1 projections used by credential filters. */
internal fun boundedDiagnosticReplace(value: String, pattern: Regex, replacement: String): String {
    val sink = DiagnosticTextSink()
    val matcher = pattern.toPattern().matcher(value)
    var end = 0
    while (matcher.find()) {
        if (!sink.append(value, end, matcher.start())) return DiagnosticProcessingBudget.OMITTED
        var offset = 0
        while (offset < replacement.length) {
            val group = replacement.indexOf('$', offset)
            if (group < 0) {
                if (!sink.append(replacement, offset)) return DiagnosticProcessingBudget.OMITTED
                break
            }
            if (!sink.append(replacement, offset, group)) return DiagnosticProcessingBudget.OMITTED
            if (group + 1 < replacement.length && replacement[group + 1] in '1'..'9') {
                val index = replacement[group + 1] - '0'
                if (matcher.start(index) >= 0 && !sink.append(value, matcher.start(index), matcher.end(index))) return DiagnosticProcessingBudget.OMITTED
                offset = group + 2
            } else {
                if (!sink.append("$")) return DiagnosticProcessingBudget.OMITTED
                offset = group + 1
            }
        }
        end = matcher.end()
    }
    if (!sink.append(value, end)) return DiagnosticProcessingBudget.OMITTED
    return sink.finish() ?: DiagnosticProcessingBudget.OMITTED
}
