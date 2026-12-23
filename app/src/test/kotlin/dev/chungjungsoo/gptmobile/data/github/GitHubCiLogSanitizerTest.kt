package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.privacy.inPrivateConversation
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
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubCiLogSanitizerTest {
    private val head = "a".repeat(40)
    private val args = buildJsonObject {
        put("job_id", 11)
        put("run_id", 7)
        put("run_attempt", 2)
        put("expected_head_sha", head)
    }
    private fun log(text: String, complete: Boolean = true) = GitHubCiLogReader.Log(text, text.encodeToByteArray().size, complete)
    private fun text(row: JsonObject) = row.getValue("text").jsonPrimitive.content
    private fun fixture(bytes: Int, worker: Boolean): String {
        val header = "##[group]Set up job\n" + if (worker) "Worker ID: {fixture-worker}\n" else ""
        val failure = "\n##[error]Compilation failed: Unresolved reference: fixtureSymbol\n"
        return header + "x".repeat(bytes - header.length - failure.length) + failure
    }

    @Test fun longWorkerIdAndShortControlsPreserveFailureCommandsAndSourceCoordinates() {
        for ((size, worker) in listOf(17_066 to false, 14_850 to true, 640 to true)) {
            val raw = fixture(size, worker)
            assertEquals(size, raw.encodeToByteArray().size)
            val safe = GitHubCiLogSanitizer.sanitize(log(raw))
            assertEquals(raw, safe.text)
            assertTrue(safe.text.startsWith("##[group]"))
            assertTrue(safe.text.contains("##[error]Compilation failed"))
            val page = GitHubCiLogPage.render(safe, args, byteBudget = 2048)
            val failure = page.getValue("diagnostic_excerpts").jsonArray.map { it.jsonObject }.single { text(it).startsWith("##[error]") }
            assertEquals(raw.indexOf("##[error]"), failure.getValue("source_start_character").jsonPrimitive.content.toInt())
            assertEquals(raw.substring(failure.getValue("source_start_character").jsonPrimitive.content.toInt(), failure.getValue("source_end_character").jsonPrimitive.content.toInt()), text(failure))
            assertFalse(page.toString().contains("diagnostic content omitted"))
        }
    }

    @Test fun maskingPreservesOriginalLineAndCharacterOffsetsAfterPrivateMaterial() {
        val secret = "fixture-credential-private-value"
        val raw = "prefix🙂\nAuthorization: Bearer $secret\nWorker ID: {fixture-worker}\n##[error]AssertionError: expected 4\n"
        val safe = GitHubCiLogSanitizer.sanitize(log(raw), listOf(secret))
        assertFalse(safe.text.contains(secret))
        assertEquals(raw.length, safe.text.length)
        assertEquals(raw.indices.filter { raw[it] == '\n' }, safe.text.indices.filter { safe.text[it] == '\n' })
        assertTrue(safe.text.contains("Worker ID: {fixture-worker}"))
        val page = GitHubCiLogPage.render(safe, args)
        val failure = page.getValue("excerpts").jsonArray.map { it.jsonObject }.single { text(it).startsWith("##[error]") }
        assertEquals(JsonPrimitive(4), failure["line"])
        assertEquals(JsonPrimitive(4), failure["start_line"])
        assertEquals(JsonPrimitive(4), failure["end_line"])
        val delivered = (page["excerpts"]!!.jsonArray + page["diagnostic_excerpts"]!!.jsonArray).sumOf { text(it.jsonObject).encodeToByteArray().size }
        assertEquals(JsonPrimitive(delivered), page["delivered_excerpt_bytes"])
        assertEquals(JsonPrimitive(safe.text.encodeToByteArray().size), page["sanitized_source_bytes"])
        assertEquals(JsonPrimitive(raw.indexOf("##[error]")), failure["source_start_character"])
        assertEquals(JsonPrimitive(true), page["redaction_complete"])
        assertTrue(page.getValue("redacted_ranges").jsonArray.isNotEmpty())
        assertEquals(safe.source.sourceSha256, page.getValue("source_sha256").jsonPrimitive.content)
    }

    @Test fun knownAndRecognizedCredentialsCannotLeakAtAnyAdjacentScanBoundary() = inPrivateConversation {
        val patterns = listOf(
            "Authorization: Bearer fixture-boundary-credential" to "fixture-boundary-credential",
            "{\"password\":\"fixture quoted credential\"}" to "fixture quoted credential",
            "https://service.invalid/log?sig=fixture-query-signature&other=value" to "fixture-query-signature",
            "https://fixture-user:fixture-password@service.invalid/path" to "fixture-password",
            "token=fixture-assigned-credential" to "fixture-assigned-credential",
            "github_pat_fixtureOpaqueCredential123456789" to "github_pat_fixtureOpaqueCredential123456789",
            "opaque direct fixture secret" to "opaque direct fixture secret"
        )
        for ((record, secret) in patterns) {
            for (split in 1 until record.length) {
                val raw = " ".repeat(GitHubCiLogSanitizer.WINDOW_CHARACTERS - split) + record + "\n##[error]retained failure\n"
                val known = if (record.startsWith("opaque")) listOf(secret) else emptyList()
                val safe = GitHubCiLogSanitizer.sanitize(log(raw), known)
                assertFalse("Credential leaked with split $split for ${patterns.indexOf(record to secret)}", safe.text.contains(secret))
                assertEquals(raw.length, safe.text.length)
                assertTrue(safe.text.contains("##[error]retained failure"))
            }
        }
    }

    @Test fun anOrdinaryChatReadsTheWholeLogExceptThisAppsOwnSignIn() {
        val signIn = "ghs_" + "fixtureAppInstallationToken".padEnd(36, '0')
        val content = "password: hunter2\nAPI_KEY=fixture-key\nhttps://user:fixture@service.invalid/a?sig=fixture\n##[error]retained failure\n"
        val untouched = GitHubCiLogSanitizer.sanitize(log(content), listOf(signIn))
        assertEquals(content, untouched.text)
        assertTrue(untouched.redactions.isEmpty())
        val echoed = GitHubCiLogSanitizer.sanitize(log("Authorization: Bearer $signIn\n$content"), listOf(signIn))
        assertEquals("Authorization: Bearer ${"*".repeat(signIn.length)}\n$content", echoed.text)
        assertEquals(1, echoed.redactions.size)
    }

    @Test fun multilinePrivateKeysAreMaskedWithoutRemovingFollowingFailureOrLines() = inPrivateConversation {
        // Assemble the marker so the deliberately invalid fixture is not a stored key.
        val pem = "-----BEGIN " + "PRIVATE KEY-----\nfixture-key-material\n-----END PRIVATE KEY-----"
        for (split in 1 until 28) {
            val raw = " ".repeat(GitHubCiLogSanitizer.WINDOW_CHARACTERS - split) + pem + "\n##[error]retained failure"
            val safe = GitHubCiLogSanitizer.sanitize(log(raw))
            assertFalse(safe.text.contains("fixture-key-material"))
            assertEquals(raw.count { it == '\n' }, safe.text.count { it == '\n' })
            assertTrue(safe.text.endsWith("##[error]retained failure"))
        }
    }

    @Test fun transportCaptureRedactionAndModelViewCoverageHaveSeparateTruthValues() {
        val raw = (1..401).joinToString("\n") { "Line $it" }
        val full = GitHubCiLogPage.render(log(raw), args)
        assertEquals(JsonPrimitive(true), full["transport_complete"])
        assertEquals(JsonPrimitive(true), full["source_capture_complete"])
        assertEquals(JsonPrimitive(true), full["redaction_complete"])
        assertEquals(JsonPrimitive(false), full["model_delivery_complete"])
        assertEquals(JsonPrimitive(true), full["excerpted"])
        assertEquals(JsonPrimitive(false), full["provider_delivery_confirmed"])
        assertEquals(JsonArray(emptyList()), full["omitted_ranges"])
        val incomplete = GitHubCiLogPage.render(log("captured prefix", false), args)
        assertEquals(JsonPrimitive(false), incomplete["source_capture_complete"])
        assertEquals(JsonPrimitive(false), incomplete["model_delivery_complete"])
        assertEquals(JsonPrimitive("SOURCE_CAPTURE_LIMIT"), incomplete["omitted_ranges"]!!.jsonArray.single().jsonObject["reason"])
        val short = GitHubCiLogPage.render(log("complete short log"), args)
        assertEquals(JsonPrimitive(true), short["model_delivery_complete"])
        assertEquals(JsonPrimitive(false), short["provider_delivery_confirmed"])
    }

    @Test fun observedFailedStepSignalsBeyondFirstPageBeatEarlierUnrelatedErrors() {
        val lines = MutableList(1000) { "2026-12-14T10:00:00Z ordinary output $it" }
        lines[20] = "2026-12-14T10:00:00Z ##[error]earlier optional probe"
        lines[899] = "2026-12-14T10:02:00Z ##[error]Compilation failed: Unresolved reference: actualFailure"
        lines[900] = "2026-12-14T10:02:01Z failing step ended"
        val job = Json.parseToJsonElement("""{"steps":[{"number":2,"conclusion":"failure","started_at":"2026-12-14T10:02:00Z","completed_at":"2026-12-14T10:02:01Z"}]}""").jsonObject
        val raw = lines.joinToString("\n")
        val page = GitHubCiLogPage.render(log(raw), args, byteBudget = 768, job = job)
        val excerpts = page.getValue("diagnostic_excerpts").jsonArray.map { it.jsonObject }
        val observed = excerpts.single { text(it).contains("actualFailure") }
        assertEquals(JsonPrimitive(900), observed["line"])
        assertTrue(page.getValue("excerpts").jsonArray.last().jsonObject.getValue("line").jsonPrimitive.content.toInt() < 900)
        assertEquals(JsonPrimitive(2), page["run_attempt"])
        assertEquals(JsonPrimitive(head), page["head_sha"])
        assertEquals(JsonPrimitive("OBSERVED_JOB_STEP_TIMESTAMPS"), page["failed_step_range_basis"])
        assertEquals(JsonPrimitive(false), page["failure_cause_verified"])
        assertEquals(raw.substring(observed["source_start_character"]!!.jsonPrimitive.content.toInt(), observed["source_end_character"]!!.jsonPrimitive.content.toInt()), text(observed))
        val explicit = GitHubCiLogPage.render(log(raw), JsonObject(args + ("end_line" to JsonPrimitive(200))), byteBudget = 768, job = job)
        assertFalse(explicit.toString().contains("actualFailure"))
        val unbound = GitHubCiLogPage.render(log(raw), JsonObject(args - "run_attempt"), byteBudget = 768)
        assertFalse(unbound.toString().contains("actualFailure"))
    }

    @Test fun unicodePaginationReassemblesSanitizedSourceAtOriginalOffsets() {
        val secret = "fixture-secret-value"
        val raw = "🙂é".repeat(1800) + " token=$secret\n##[error]last line"
        val view = GitHubCiLogSanitizer.sanitize(log(raw), listOf(secret))
        var request = JsonObject(args + ("end_line" to JsonPrimitive(2)))
        val rows = mutableListOf<JsonObject>()
        var pageCount = 0
        while (true) {
            val page = GitHubCiLogPage.render(view, request, byteBudget = 1024)
            rows += page.getValue("excerpts").jsonArray.map { it.jsonObject }
            assertTrue(++pageCount < 50)
            request = page["continuation"] as? JsonObject ?: break
        }
        val combined = rows.groupBy { it.getValue("line").jsonPrimitive.content.toInt() }.toSortedMap().values.joinToString("\n") { line -> line.joinToString("") { text(it) } }
        assertEquals(view.text, combined)
        rows.forEach { row ->
            val start = row["source_start_character"]!!.jsonPrimitive.content.toInt()
            val end = row["source_end_character"]!!.jsonPrimitive.content.toInt()
            assertEquals(view.text.substring(start, end), text(row))
        }
        assertFalse(combined.contains(secret))
    }
}
