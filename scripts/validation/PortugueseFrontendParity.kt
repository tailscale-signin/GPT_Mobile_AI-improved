package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.util.Base64

/** Compares the production frontend with independent pinned publisher Python expectations. */
internal object PortugueseFrontendParity {
    @JvmStatic fun main(args: Array<String>) {
        require(args.size == 1)
        var compared = 0
        var mismatches = 0
        File(args[0]).forEachLine { line ->
            val fields = line.split('\t')
            val text = String(Base64.getDecoder().decode(fields[0]), Charsets.UTF_8)
            val result = runCatching { PortugueseSpeechFrontend.plan(text, maxTokens = 512) }
            val encoded = result.getOrNull()?.singleOrNull()
            val tokens = encoded?.tokens?.joinToString(",") ?: "null"
            val stress = encoded?.stress?.joinToString(",") ?: "null"
            if (result.isFailure || tokens != fields[1] || stress != fields[2]) mismatches++
            compared++
        }
        println("Compared $compared publisher vectors; token/stress mismatches=$mismatches")
        check(mismatches == 0) { "Portuguese frontend differs from pinned publisher expectations" }
    }
}
