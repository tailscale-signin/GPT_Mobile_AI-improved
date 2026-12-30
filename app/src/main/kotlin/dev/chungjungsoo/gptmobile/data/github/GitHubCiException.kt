package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/**
 * The exception that a failed step printed last, with the nearest line of the repository that led to it.
 *
 * It names what stopped the step, which an exit code does not. Why it happened stays a hypothesis until
 * the source and the inputs of the step were read.
 */
internal object GitHubCiException {
    data class Named(val firstLine: Int, val line: Int, val type: String, val path: String?, val sourceLine: Int?) {
        fun toJson(): JsonObject = buildJsonObject {
            put("type", type)
            put("log_line", line)
            if (path != null && sourceLine != null) {
                put("source_path", path)
                put("start_line", sourceLine)
            }
            put("basis", BASIS)
        }
    }

    const val BASIS = "LAST_EXCEPTION_PRINTED_BY_THE_FAILED_STEP"
    private const val MAX_LINE = 2000
    private val timestamp = Regex("""^\uFEFF?\d{4}-\d{2}-\d{2}T[0-9:.]+Z ?""")
    private const val TYPE = """(?:[A-Za-z_]\w{0,80}\.){0,12}[A-Z]\w{0,80}(?:Error|Exception)|KeyboardInterrupt|SystemExit"""
    private val typeName = Regex(TYPE)
    private val ending = Regex("""^\s{0,8}(?:Caused by: |Exception in thread "[^"]{0,120}" |Uncaught )?($TYPE)(?:: ?.*)?$""")
    private val frame = Regex("""^\s+File "([^"]{1,1024})", line ([1-9]\d{0,8})(?:, in .*)?$""")
    private const val TRACEBACK = "Traceback (most recent call last):"
    private val color = Regex("""\u001B\[[0-9;]{0,48}m""")
    private val exitCode = Regex("""Process completed with exit code -?\d+\.?""")

    private fun diagnosticText(text: String): String =
        withoutTimestamp(text.take(MAX_LINE).replace(color, "")).removePrefix("##[error]")

    /** Where GitHub's own runners check out the repository: twice its name below a fixed directory. */
    private val workspace = Regex("""^(?:/home/runner/work|/Users/runner/work|[A-Za-z]:/a|/[a-z]/a)/([^/]+)/\1/(.+)$""")

    /** Python reports a failed child process this way. The child printed its own exception before. */
    private val wrappers = setOf("subprocess.CalledProcessError", "CalledProcessError")

    fun withoutTimestamp(text: String): String = text.replace(timestamp, "")

    /** GitHub's own message about the exit code. It says that a step failed, never why. */
    fun namesOnlyTheExitCode(text: String): Boolean = exitCode.matches(diagnosticText(text).trim())

    /** [output] holds the lines that the failed step printed, with their one-based numbers in the log. */
    fun find(output: List<Pair<Int, String>>): Named? {
        val lines = output.map { (number, text) -> number to diagnosticText(text) }
        val named = lines.indices.mapNotNull { index -> ending.matchEntire(lines[index].second)?.let { index to it.groupValues[1] } }
        val (at, type) = named.lastOrNull { it.second !in wrappers } ?: named.lastOrNull() ?: return null
        val above = (at - 1 downTo 0).takeWhile { index ->
            lines[index].first + 1 == lines[index + 1].first &&
                (lines[index].second.firstOrNull()?.isWhitespace() == true || lines[index].second == TRACEBACK)
        }
        val start = above.firstOrNull { lines[it].second == TRACEBACK }
        val frames = if (start == null) emptyList() else above.takeWhile { it > start }
        val source = frames.firstNotNullOfOrNull { index ->
            val match = frame.matchEntire(lines[index].second) ?: return@firstNotNullOfOrNull null
            repositoryFile(match.groupValues[1])?.let { it to match.groupValues[2].toInt() }
        }
        return Named(lines[start ?: at].first, lines[at].first, type, source?.first, source?.second)
    }

    /** Read a compact record back. A record that does not fit its log is not evidence. */
    fun from(value: JsonObject?, totalLines: Int): Named? {
        if (value == null || value["basis"] != JsonPrimitive(BASIS)) return null
        val type = (value["type"] as? JsonPrimitive)?.contentOrNull?.takeIf { typeName.matches(it) } ?: return null
        val line = (value["log_line"] as? JsonPrimitive)?.intOrNull?.takeIf { it in 1..totalLines } ?: return null
        val path = (value["source_path"] as? JsonPrimitive)?.contentOrNull?.takeIf(GitHubCiDiagnosis::repositoryPath)
        val sourceLine = (value["start_line"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
        return if (path == null || sourceLine == null) Named(line, line, type, null, null) else Named(line, line, type, path, sourceLine)
    }

    /** A frame of the standard library or of an installed package is not a file of this repository. */
    private fun repositoryFile(path: String): String? {
        val normalized = path.replace('\\', '/')
        val relative = workspace.matchEntire(normalized)?.groupValues?.get(2)
            ?: normalized.removePrefix("./").takeIf { !it.startsWith("/") && ':' !in it && !it.startsWith("<") }
        return relative?.takeIf { file ->
            GitHubCiDiagnosis.repositoryPath(file) && file.split('/').none { it in setOf("site-packages", "dist-packages", ".venv", "venv", "node_modules") }
        }
    }
}
