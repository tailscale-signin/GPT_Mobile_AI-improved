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

    internal val admission = Admission(IntelligenceMemoryPressure::diagnosticBand, IntelligenceMemoryPressure::enterDiagnosticEmergency, IntelligenceMemoryPressure::admittedDiagnosticWork)

    /** One additional producer may publish only a fixed-size critical metadata projection. */
    internal val criticalMetadataAdmission = Admission(IntelligenceMemoryPressure::diagnosticBand, IntelligenceMemoryPressure::enterDiagnosticEmergency, maximumProducers = 1)

    /** Closed, content-free reasons. A diagnostic budget is independent of a model's context budget. */
    enum class Reason {
        PRESSURE_CONSTRAINED,
        PRESSURE_EMERGENCY,
        PRODUCER_BUSY,
        INPUT_CHARACTERS,
        INPUT_BYTES,
        TRAVERSAL_CHARACTERS,
        TRAVERSAL_BYTES,
        NODE_LIMIT,
        DEPTH_LIMIT,
        OUTPUT_CHARACTERS,
        OUTPUT_BYTES,
        JSON_INCOMPLETE,
        JSON_INVALID,
        SERIALIZATION_UNAVAILABLE,
        PROCESSING_EXCEPTION,
        LINKAGE_UNAVAILABLE,
        SOURCE_CONTENT_OMITTED,
        SOURCE_TRUNCATED,
        RECORDING_RESERVE
    }

    data class Counters(val remainingNodes: Int, val remainingCharacters: Int, val remainingBytes: Int)

    internal class Allowance(val constrained: Boolean) {
        private var nodes = MAXIMUM_NODES
        private var characters = 64 * 1024
        private var bytes = 128 * 1024
        var exhausted = false
            private set
        var reason: Reason? = null
            private set

        fun reject(value: Reason): Boolean {
            if (reason == null) reason = value
            return false
        }

        private fun exhaust(value: Reason): Boolean {
            reject(value)
            exhausted = true
            return false
        }

        fun counters() = Counters(nodes.coerceAtLeast(0), characters.coerceAtLeast(0), bytes.coerceAtLeast(0))

        fun node(depth: Int): Boolean {
            if (exhausted) return false
            if (depth > MAXIMUM_DEPTH) return exhaust(Reason.DEPTH_LIMIT)
            if (--nodes < 0) return exhaust(Reason.NODE_LIMIT)
            return true
        }

        fun text(value: String): Boolean {
            if (exhausted) return false
            if (value.length > MAXIMUM_INPUT_CHARACTERS) return exhaust(Reason.INPUT_CHARACTERS)
            if (value.length > characters) return exhaust(Reason.TRAVERSAL_CHARACTERS)
            val count = diagnosticUtf8Length(value, minOf(bytes, MAXIMUM_INPUT_BYTES))
            if (count < 0) return exhaust(if (bytes < MAXIMUM_INPUT_BYTES) Reason.TRAVERSAL_BYTES else Reason.INPUT_BYTES)
            characters -= value.length
            bytes -= count
            return true
        }
    }

    /** Nested sanitizers share one allowance and one producer slot. No caller waits on logging. */
    fun <T> optional(block: (Allowance) -> T): T? = admission.optional(block)

    internal fun reject(reason: Reason): Boolean = admission.reject(reason)

    /** The production instance above is the only runtime owner; injected observations enable fault tests. */
    internal class Admission(
        private val pressure: () -> DiagnosticCaptureMemoryPolicy.Pressure,
        private val emergency: () -> Unit,
        private val admitted: (DiagnosticCaptureMemoryPolicy.Pressure) -> Unit = {},
        private val maximumProducers: Int = 2
    ) {
        init {
            require(maximumProducers > 0)
        }
        private val active = AtomicInteger()
        private val rejectionCounts = java.util.concurrent.atomic.AtomicLongArray(Reason.entries.size)
        private val current = ThreadLocal<Allowance?>()

        /** Process-lifetime gate refusals; nested calls are separate observations, never source-record counts. */
        fun rejectionCounts(): Map<String, Long> = Reason.entries.mapNotNull { reason ->
            rejectionCounts.get(reason.ordinal).takeIf { it > 0 }?.let { reason.name to it }
        }.toMap()

        fun <T> optional(block: (Allowance) -> T): T? = observed(null, block)

        fun reject(reason: Reason): Boolean = current.get()?.reject(reason) ?: false

        /** Reports only a closed reason and counters; exception messages and source text never escape. */
        fun <T> observed(unavailable: ((Reason, Counters?) -> Unit)?, block: (Allowance) -> T): T? {
            var acquired = false
            var installed = false
            var allowance: Allowance? = null
            var rejection: Reason? = null
            var completed = false
            try {
                current.get()?.let {
                    allowance = it
                    if (it.exhausted) {
                        rejection = it.reason ?: Reason.SERIALIZATION_UNAVAILABLE
                        return null
                    }
                    return block(it).also { value -> completed = value != null }
                }
                val observedPressure = pressure()
                if (observedPressure == DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY) {
                    rejection = Reason.PRESSURE_EMERGENCY
                    return null
                }
                val maximum = if (observedPressure == DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED) 1 else maximumProducers
                while (true) {
                    val before = active.get()
                    if (before >= maximum) {
                        rejection = Reason.PRODUCER_BUSY
                        return null
                    }
                    if (active.compareAndSet(before, before + 1)) break
                }
                acquired = true
                val activeAllowance = Allowance(observedPressure == DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED)
                allowance = activeAllowance
                current.set(activeAllowance)
                installed = true
                admitted(observedPressure)
                return block(activeAllowance).also { value -> completed = value != null }
            } catch (failure: VirtualMachineError) {
                // Do not allocate an observation or attempt a fallback while propagating a fatal error.
                completed = true
                try {
                    emergency()
                } finally {
                    throw failure
                }
            } catch (failure: ThreadDeath) {
                completed = true
                throw failure
            } catch (failure: Exception) {
                if (failure is java.util.concurrent.CancellationException) {
                    completed = true
                    throw failure
                }
                rejection = Reason.PROCESSING_EXCEPTION
                return null
            } catch (_: LinkageError) {
                rejection = Reason.LINKAGE_UNAVAILABLE
                return null
            } finally {
                // Keep the ThreadLocal entry; repeatedly removing it allocates a replacement on resume.
                try {
                    if (installed) current.set(null)
                } finally {
                    if (acquired) active.decrementAndGet()
                }
                if (!completed) {
                    val reason = rejection ?: allowance?.reason ?: Reason.SERIALIZATION_UNAVAILABLE
                    rejectionCounts.incrementAndGet(reason.ordinal)
                    unavailable?.invoke(reason, allowance?.counters())
                }
            }
        }
    }

    fun text(value: String, block: (Allowance) -> String): String = optional { allowance ->
        if (allowance.constrained) {
            allowance.reject(Reason.PRESSURE_CONSTRAINED)
            OMITTED
        } else if (!allowance.text(value)) {
            OMITTED
        } else {
            block(allowance)
        }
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
            DiagnosticProcessingBudget.reject(DiagnosticProcessingBudget.Reason.OUTPUT_CHARACTERS)
            return false
        }
        val count = diagnosticUtf8Length(value, maximumBytes - bytes, start, end)
        if (count < 0) {
            overflow = true
            DiagnosticProcessingBudget.reject(DiagnosticProcessingBudget.Reason.OUTPUT_BYTES)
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
