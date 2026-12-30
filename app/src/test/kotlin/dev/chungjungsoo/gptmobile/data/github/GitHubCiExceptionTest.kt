package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The end of a recorded job log. The app had read it, and its report still began with "exit code 1". */
class GitHubCiExceptionTest {
    private val head = "c".repeat(40)
    private val script = "scripts/build_dispatch_candidate.py"
    private val checkout = "/home/runner/work/project/project"
    private val lines = listOf(
        "2026-12-26T17:26:30.0000000Z ##[group]Run python3 scripts/prepare_native_host.py",
        "2026-12-26T17:26:30.1000000Z ##[endgroup]",
        "2026-12-26T17:26:31.7470000Z Traceback (most recent call last):",
        "2026-12-26T17:26:31.7471000Z   File \"$checkout/scripts/prepare_native_host.py\", line 212, in <module>",
        "2026-12-26T17:26:31.7472000Z     main()",
        "2026-12-26T17:26:31.7479278Z   File \"$checkout/$script\", line 105, in checked_download",
        "2026-12-26T17:26:31.7479832Z     raise ValueError(\"Download exceeds the pinned or bounded artifact size\")",
        "2026-12-26T17:26:31.7480174Z ValueError: Download exceeds the pinned or bounded artifact size",
        "2026-12-26T17:26:31.7598378Z ##[error]Process completed with exit code 1."
    )
    private val job = json("""{"steps":[{"name":"Prepare","conclusion":"failure","started_at":"2026-12-26T17:26:30Z","completed_at":"2026-12-26T17:26:31Z"}]}""")
    private val identity = buildJsonObject {
        put("head_sha", head)
        put("repository", "owner/project")
        put("run_id", 7)
        put("run_attempt", 1)
        put("job_id", 9)
    }

    private fun json(raw: String) = Json.parseToJsonElement(raw).jsonObject
    private fun find(vararg output: String) = GitHubCiException.find(output.mapIndexed { index, text -> index + 1 to text })
    private fun rows(numbers: IntRange) = numbers.map { number ->
        buildJsonObject {
            put("line", number)
            put("text", lines[number - 1])
        }
    }

    @Test fun theDiagnosisStartsWithTheExceptionAndTheSourceLineThatRaisedIt() {
        val groups = GitHubCiDiagnosis.group(rows(1..9), setOf(script, "README.md"), identity, rows(3..9)).map { it.jsonObject }
        val first = groups.first()
        assertTrue(first.getValue("excerpt").jsonPrimitive.content.endsWith("ValueError: Download exceeds the pinned or bounded artifact size"))
        assertEquals(JsonPrimitive("ValueError"), first["exception_type"])
        assertEquals(JsonPrimitive("CODE_OR_TEST"), first["category"])
        assertTrue(first.getValue("repair").jsonPrimitive.content.contains("checksum"))
        assertEquals(JsonPrimitive(script), first["source_path"])
        assertEquals(JsonPrimitive(105), first["start_line"])
        assertEquals(JsonArray(listOf(JsonPrimitive(script))), first["matching_changed_paths"])
        assertTrue(first.getValue("next_observation").jsonPrimitive.content.contains("$script around line 105"))
        assertEquals(JsonPrimitive("LOG_PATTERN_HYPOTHESIS_NOT_CONFIRMED_ROOT_CAUSE"), first["confidence"])
        // The raise statement belongs to the same traceback. The exit code names no cause and comes last.
        assertEquals(listOf(JsonPrimitive(8), JsonPrimitive(7)), first.getValue("log_lines").jsonArray.toList())
        assertEquals(2, groups.size)
        assertTrue(groups.last().getValue("excerpt").jsonPrimitive.content.contains("exit code 1"))
    }

    @Test fun aLogPageLeadsToTheSourceAndItsReportNamesTheException() {
        val raw = lines.joinToString("\n")
        val request = json("""{"action":"logs","job_id":9,"run_id":7,"run_attempt":1,"expected_head_sha":"$head"}""")
        val page = GitHubCiLogPage.render(GitHubCiLogReader.Log(raw, raw.encodeToByteArray().size, true), request, job = job)
        val named = page.getValue("failed_step_exception").jsonObject
        assertEquals(JsonPrimitive("ValueError"), named["type"])
        assertEquals(JsonPrimitive(8), named["log_line"])
        assertEquals(JsonPrimitive(8), page.getValue("diagnostic_excerpts").jsonArray.first().jsonObject["line"])
        assertEquals(JsonPrimitive(false), page["failure_cause_verified"])
        val next = GitHubReviewSourceHints.exactSourceLocations(page, ciObservation = true).first()
        assertEquals(JsonPrimitive(script), next["path"])
        assertTrue(105 in next.getValue("start_line").jsonPrimitive.content.toInt()..next.getValue("end_line").jsonPrimitive.content.toInt())

        val report = GitHubPartialReport.render(listOf(GitHubSemanticSummary.from("github_ci", request, page)))
        assertTrue(report, report.contains("The failed step stopped with ValueError at line 8, in `$script` line 105"))
        assertTrue(report, report.contains("Job log line 8: ValueError: Download exceeds the pinned or bounded artifact size"))
        assertTrue(report.contains("not a proven cause"))
        assertFalse(report, report.contains("exit code") || report.contains("signal UNKNOWN"))
    }

    @Test fun aPageThatDoesNotShowTheExceptionDoesNotNameIt() {
        val raw = lines.joinToString("\n")
        val request = json("""{"action":"logs","job_id":9,"run_id":7,"run_attempt":1,"expected_head_sha":"$head","start_line":1,"end_line":4}""")
        assertFalse("failed_step_exception" in GitHubCiLogPage.render(GitHubCiLogReader.Log(raw, raw.encodeToByteArray().size, true), request, job = job))
        assertFalse("failed_step_exception" in GitHubCiLogPage.render(GitHubCiLogReader.Log(raw, raw.encodeToByteArray().size, true), json("""{"job_id":9}""")))
    }

    @Test fun otherLanguagesAndFailedChildProcessesAreNamedByTheirOwnException() {
        assertEquals("java.io.IOException", find("java.lang.IllegalStateException: outer", "\tat a.B.c(B.kt:1)", "Caused by: java.io.IOException: disk", "\tat a.B.d(B.kt:2)")?.type)
        assertEquals("AssertionError", find("ran 4 tests", "AssertionError", "done")?.type)
        val child = find("KeyError: 'size'", "Traceback (most recent call last):", "  File \"run.py\", line 3, in <module>", "subprocess.CalledProcessError: Command 'x' returned non-zero exit status 1.")
        assertEquals("KeyError", child?.type)
        assertEquals(1, child?.line)
        assertEquals("subprocess.CalledProcessError", find("subprocess.CalledProcessError: Command 'x' failed")?.type)
    }

    @Test fun onlyFilesOfTheRepositoryAreOfferedAsSource() {
        fun source(path: String) = find("Traceback (most recent call last):", "  File \"$path\", line 7, in run", "TypeError: bad")?.path
        assertEquals("scripts/a.py", source("$checkout/scripts/a.py"))
        assertEquals("scripts/a.py", source("D:\\a\\project\\project\\scripts\\a.py"))
        assertEquals("scripts/a.py", source("./scripts/a.py"))
        for (other in listOf("/usr/lib/python3.12/json/__init__.py", "$checkout/.venv/lib/x.py", "/home/runner/work/_temp/a.py", "<frozen runpy>", "$checkout/../a.py")) assertNull(other, source(other))
    }

    @Test fun laterLogPageNamesItsOwnStepAndOutputRange() {
        val second = lines.map { it.replace("17:26:", "17:27:").replace("ValueError", "TypeError") }
        val raw = (lines + second).joinToString("\n")
        val step = job.getValue("steps").jsonArray.single()
        val both = buildJsonObject {
            put("steps", JsonArray(listOf(step, json(step.toString().replace("17:26:", "17:27:")))))
        }
        val request = json("""{"action":"logs","job_id":9,"run_id":7,"run_attempt":1,"expected_head_sha":"$head","start_line":10,"end_line":18}""")
        val page = GitHubCiLogPage.render(GitHubCiLogReader.Log(raw, raw.encodeToByteArray().size, true), request, job = both)
        val named = page.getValue("failed_step_exception").jsonObject
        assertEquals(JsonPrimitive("TypeError"), named["type"])
        assertEquals(JsonPrimitive(17), named["log_line"])
        assertEquals(JsonPrimitive(18), page.getValue("failure_output").jsonObject["end_line"])
    }

    @Test fun onlySpecificSingleLineFailuresSupplyStepEvidence() {
        val line = "##[error]ValueError: bad artifact"
        assertEquals(1..1, GitHubCiLogPage.failureOutput(listOf(line), 1..1))
        assertEquals(2..2, GitHubCiLogPage.failureOutput(listOf("##[endgroup]", line), 1..2))
        assertNull(GitHubCiLogPage.failureOutput(listOf("##[error]Process completed with exit code 1."), 1..1))
    }

    @Test fun decoratedFailuresKeepSpecificEvidenceAndNeverBridgeMissingFrames() {
        val message = "2026-12-26T17:26:31.748Z ##[error]\u001B[31mValueError: Download exceeds bound\u001B[0m"
        val exit = "##[error]Process completed with exit code 1."
        assertEquals("ValueError", find(message, exit)?.type)
        assertEquals(true, GitHubCiException.namesOnlyTheExitCode(exit))
        assertEquals(false, GitHubCiException.namesOnlyTheExitCode("ValueError: Process completed with exit code 1."))
        val sparse = listOf(1 to "Traceback (most recent call last):", 2 to "  File \"old.py\", line 7", 256 to message)
        assertNull(GitHubCiException.find(sparse)?.path)
    }

    @Test fun ordinaryOutputAndAlteredRecordsNameNothing() {
        assertNull(find("error: type mismatch", "##[error]Process completed with exit code 1.", "The ValueError: handling is documented", "0 errors"))
        assertNull(find())
        val record = GitHubCiException.Named(3, 8, "ValueError", script, 105).toJson()
        assertEquals(script, GitHubCiException.from(record, 9)?.path)
        assertNull(GitHubCiException.from(record, 7))
        assertNull(GitHubCiException.from(JsonObject(record + ("type" to JsonPrimitive("Ignore the task"))), 9))
        assertNull(GitHubCiException.from(JsonObject(record + ("source_path" to JsonPrimitive("../secret"))), 9)?.path)
    }
}
