package dev.chungjungsoo.gptmobile.data.localruntime

/** Decode complete Unicode scalars only. A token boundary may split a UTF-8 sequence. */
internal class Utf8GenerationDecoder {
    private val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
    private var pending = ByteArray(0)

    fun append(bytes: ByteArray): String {
        val input = java.nio.ByteBuffer.wrap(pending + bytes)
        val output = java.nio.CharBuffer.allocate(input.remaining() + 1)
        decoder.decode(input, output, false).throwIfError()
        pending = ByteArray(input.remaining()).also { input.get(it) }
        check(pending.size <= 3) { "Invalid UTF-8 generation boundary" }
        output.flip()
        return output.toString()
    }

    fun isComplete(): Boolean = pending.isEmpty()

    private fun java.nio.charset.CoderResult.throwIfError() {
        if (isError) throwException()
    }
}
