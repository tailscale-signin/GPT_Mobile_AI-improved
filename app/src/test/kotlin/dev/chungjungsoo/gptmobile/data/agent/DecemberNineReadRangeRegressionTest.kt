package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationArguments
import dev.chungjungsoo.gptmobile.data.agent.tool.GitHubOperationTool
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Content-free fixtures for the repeated multi-range CONFLICTING_LIMITS reports. */
class DecemberNineReadRangeRegressionTest {
    @Test fun multiRangeProposalPreservesRepositoryAndEveryRequestedPath() {
        val request = Json.parseToJsonElement(
            """{"owner":"fixture","repo":"repository","ranges":[{"path":"a.kt","start_line":1,"end_line":10,"max_lines":20},{"path":"b.kt","start_line":10,"end_line":99,"max_lines":15},{"path":"c.kt","start_line":3,"end_line":-1,"max_lines":50},{"path":"d.kt","start_line":20,"max_lines":30}]}"""
        ).jsonObject
        val schema = GitHubOperationTool.definition("github_read").inputSchema
        assertTrue(ToolArgumentValidator.errors(request, schema).isNotEmpty())
        val originalRanges = request.getValue("ranges") as JsonArray
        assertEquals(3, originalRanges.count { "CONFLICTING_LIMITS" in GitHubOperationArguments.readWindowFailures(it.jsonObject) })
        val correction = requireNotNull(ToolArgumentValidator.boundedReadCorrection("github_read", request))
        val expected = Json.parseToJsonElement(
            """{"owner":"fixture","repo":"repository","ranges":[{"path":"a.kt","start_line":1,"end_line":10},{"path":"b.kt","start_line":10,"end_line":24},{"path":"c.kt","start_line":3,"max_lines":50},{"path":"d.kt","start_line":20,"max_lines":30}]}"""
        ).jsonObject
        assertEquals(expected, correction)
        assertTrue(ToolArgumentValidator.errors(correction, schema).isEmpty())
        assertTrue(GitHubOperationArguments.errors("github_read", correction).isEmpty())
        assertEquals(request["owner"], correction["owner"])
        assertEquals(request["repo"], correction["repo"])
        val proposedRanges = correction.getValue("ranges") as JsonArray
        assertEquals(originalRanges.map { it.jsonObject["path"] }, proposedRanges.map { it.jsonObject["path"] })
        // Explicit finite intersections must not be applied by the automatic normalization path.
        val automatic = requireNotNull(ToolArgumentValidator.boundedReadCorrection("github_read", request, proposeFiniteIntersection = false))
        val automaticRanges = automatic.getValue("ranges") as JsonArray
        assertEquals(originalRanges[0], automaticRanges[0])
        assertEquals(originalRanges[1], automaticRanges[1])
        assertTrue(ToolArgumentValidator.errors(automatic, schema).isNotEmpty())
    }

    @Test fun oversizedRangeExpansionCannotSilentlyDiscardRequestedFiles() {
        val ranges = (1..8).joinToString(",") { """{"path":"file-$it.kt","start_line":1,"end_line":4000}""" }
        val request = Json.parseToJsonElement("""{"ranges":[$ranges]}""").jsonObject
        assertNull(ToolArgumentValidator.boundedReadCorrection("github_read", request))
    }
}
