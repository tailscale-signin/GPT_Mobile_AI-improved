package dev.chungjungsoo.gptmobile.data.voice

import java.io.File
import java.util.Base64

/** Host-only oracle bridge; compiles the actual production tokenizer, without Android stubs. */
fun main(args: Array<String>) {
    require(args.size == 2)
    val tokenizer = SoproTokenizer.open(File(args[0]))
    val decoder = Base64.getDecoder()
    val encoder = Base64.getEncoder()
    File(args[1]).forEachLine(Charsets.UTF_8) { line ->
        val fields = line.split('\t')
        require(fields.size == 2 && fields[0].matches(Regex("[a-z0-9_-]+")))
        val source = decoder.decode(fields[1]).toString(Charsets.UTF_8)
        val prepared = SoproTokenizer.prepareText(source)
        val tokenIds = try {
            tokenizer.encode(source).joinToString(",")
        } catch (_: SoproTextTokenLimit) {
            "LIMIT"
        }
        println(fields[0] + "\t" + encoder.encodeToString(prepared.toByteArray(Charsets.UTF_8)) + "\t" + tokenIds)
    }
}
