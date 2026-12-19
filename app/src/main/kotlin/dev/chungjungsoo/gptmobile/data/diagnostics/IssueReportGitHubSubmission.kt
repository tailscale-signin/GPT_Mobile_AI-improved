package dev.chungjungsoo.gptmobile.data.diagnostics

import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/** Public GitHub is fixed. A durable dispatch marker permits only read-only reconciliation after an uncertain write. */
internal class IssueReportGitHubSubmission(
    private val client: OkHttpClient = defaultClient,
    private val now: () -> Long = System::currentTimeMillis
) {
    fun send(entry: IssueReportOutbox.Entry, token: String, beforeDispatch: () -> Unit): IssueReportSubmission.Outcome =
        sendGrouped(entry, token, null) { beforeDispatch() }

    fun sendGrouped(
        entry: IssueReportOutbox.Entry,
        token: String,
        candidate: IssueReportOutbox.GroupTarget?,
        beforeDispatch: (IssueReportOutbox.GroupTarget?) -> Unit
    ): IssueReportSubmission.Outcome {
        val route = entry.route?.takeIf { it.kind == IssueReportRoute.Kind.GITHUB && it.valid() }
            ?: return IssueReportSubmission.Failure("REPORT_DESTINATION_REQUIRED", retryable = true, automaticRetry = false)
        val report = runCatching { IssueReport.json.decodeFromString(IssueReport.serializer(), entry.payload) }.getOrNull()
            ?: return IssueReportSubmission.Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        if (runCatching { report.approvedPayload() }.isFailure) return IssueReportSubmission.Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        if (report.reportId != entry.reportId || entry.payload.encodeToByteArray().size > IssueReport.MAX_PAYLOAD_BYTES) return IssueReportSubmission.Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        val context = (IssueReport.json.parseToJsonElement(entry.payload) as? JsonObject)?.get("context")
        if (!IssueReportContext.validDiagnosticsIn(context)) return IssueReportSubmission.Failure("REPORT_PAYLOAD_INVALID", retryable = false)
        val expected = render(report, entry.payload)
        if (entry.mayHaveBeenSubmitted) {
            val group = entry.groupTarget
            return if (group == null) reconcile(entry.reportId, route, expected, token) else reconcileComment(entry, group, route, expected, token)
        }
        val target = if (candidate == null) {
            null
        } else {
            try {
                if (isOpenGroup(candidate, route, token)) candidate else null
            } catch (_: IOException) {
                return IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
            } catch (_: SerializationException) {
                return IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
            }
        }
        val url = if (target == null) "$API_REPOSITORY/issues" else "$API_REPOSITORY/issues/${target.number}/comments"
        val payload = if (target == null) expected else buildJsonObject { put("body", expected.getValue("body")) }
        val request = request(url, token).post(payload.toString().toRequestBody(JSON_MEDIA_TYPE)).build()
        // Persist first. A crash between this point and socket dispatch is deliberately
        // conservative: a later attempt searches, and never guesses that POST is safe.
        beforeDispatch(target)
        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    val rejected = response.code in setOf(400, 401, 403, 404, 410, 422, 429)
                    return@use IssueReportSubmission.Failure(
                        code = when (response.code) {
                            401 -> "REPORT_GITHUB_SIGN_IN_REQUIRED"
                            403, 404 -> "REPORT_GITHUB_PERMISSION_REQUIRED"
                            429 -> "REPORT_GITHUB_RATE_LIMITED"
                            in 400..499 -> if (rejected) "REPORT_GITHUB_REJECTED" else "REPORT_GITHUB_CONFIRMATION_PENDING"
                            else -> "REPORT_GITHUB_CONFIRMATION_PENDING"
                        },
                        retryable = response.code !in setOf(400, 410, 422),
                        httpStatus = response.code,
                        retryNotBeforeMillis = IssueReportSubmission.retryAfter(response.header("Retry-After"), now()),
                        automaticRetry = !rejected || response.code == 429,
                        creationRejected = rejected
                    )
                }
                val value = readBounded(response.body) as? JsonObject
                val confirmed = if (target == null) receipt(value, route, expected) else target.number.takeIf { commentMatches(value, route, expected, it) }
                confirmed?.let { IssueReportSubmission.Confirmed(it) }
                    ?: IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true, httpStatus = response.code)
            }
        } catch (_: IOException) {
            IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
        } catch (_: SerializationException) {
            IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
        }
    }

    /** Search only approved app reports in the fixed destination and verify their author and payload. */
    fun discoverGroup(report: IssueReport, route: IssueReportRoute, token: String): IssueReportOutbox.GroupTarget? {
        val terms = IssueReportGrouping.searchTerms(report)
        if (terms.isEmpty()) return null
        val url = "https://api.github.com/search/issues".toHttpUrl().newBuilder()
            .addQueryParameter("q", "repo:$REPOSITORY is:issue is:open in:body \"gpt-mobile-report\" " + terms.joinToString(" "))
            .addQueryParameter("per_page", "100").build()
        client.newCall(request(url.toString(), token).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Report search unavailable")
            val result = readBounded(response.body) as? JsonObject ?: throw IOException("Invalid report search")
            val items = result["items"] as? JsonArray ?: throw IOException("Invalid report search")
            for (item in items) {
                val issue = item as? JsonObject ?: continue
                if ("pull_request" in issue || issue["state"] != JsonPrimitive("open") || !sameAuthor(issue, route)) continue
                val number = (issue["number"] as? JsonPrimitive)?.intOrNull ?: continue
                if (issue["url"] != JsonPrimitive("$API_REPOSITORY/issues/$number")) continue
                val body = (issue["body"] as? JsonPrimitive)?.contentOrNull ?: continue
                val marker = body.lineSequence().firstOrNull { it.startsWith("<!-- gpt-mobile-report:") && it.endsWith(" -->") } ?: continue
                val id = marker.removePrefix("<!-- gpt-mobile-report:").removeSuffix(" -->")
                val target = IssueReportOutbox.GroupTarget(number, id)
                if (!target.valid()) continue
                val payload = body.substringAfter("### Approved app report\n\n", "").substringBefore("\n\n<!-- gpt-mobile-report:")
                    .lineSequence().mapNotNull { it.takeIf { line -> line.startsWith("    ") }?.removePrefix("    ") }.joinToString("\n")
                val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
                if ("<!-- approved-payload-sha256:$digest -->" !in body.lineSequence()) continue
                val previous = runCatching { IssueReport.json.decodeFromString(IssueReport.serializer(), payload) }.getOrNull() ?: continue
                if (previous.reportId == id &&
                    runCatching { previous.approvedPayload() }.isSuccess &&
                    IssueReportGrouping.sameTopic(report, previous)
                ) {
                    return target
                }
            }
        }
        return null
    }

    private fun isOpenGroup(target: IssueReportOutbox.GroupTarget, route: IssueReportRoute, token: String): Boolean {
        require(target.valid())
        client.newCall(request("$API_REPOSITORY/issues/${target.number}", token).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("Could not verify report group")
            val value = readBounded(response.body) as? JsonObject ?: throw IOException("Invalid report group")
            if ("pull_request" in value || value["url"] != JsonPrimitive("$API_REPOSITORY/issues/${target.number}") || (value["number"] as? JsonPrimitive)?.intOrNull != target.number) return false
            if (!sameAuthor(value, route)) return false
            val body = (value["body"] as? JsonPrimitive)?.contentOrNull ?: return false
            if (body.lines().none { it == "<!-- gpt-mobile-report:${target.ownerReportId} -->" }) return false
            return value["state"] == JsonPrimitive("open")
        }
    }

    private fun sameAuthor(value: JsonObject, route: IssueReportRoute): Boolean {
        val author = value["user"] as? JsonObject ?: return false
        return (author["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull == route.accountId
    }

    private fun commentMatches(value: JsonObject?, route: IssueReportRoute, expected: JsonObject, number: Int): Boolean =
        value != null &&
            value["body"] == expected["body"] &&
            sameAuthor(value, route) &&
            value["issue_url"] == JsonPrimitive("$API_REPOSITORY/issues/$number")

    private fun reconcileComment(
        entry: IssueReportOutbox.Entry,
        target: IssueReportOutbox.GroupTarget,
        route: IssueReportRoute,
        expected: JsonObject,
        token: String
    ): IssueReportSubmission.Outcome {
        try {
            for (page in 1..10) {
                val url = "$API_REPOSITORY/issues/${target.number}/comments".toHttpUrl().newBuilder()
                    .addQueryParameter("since", Instant.ofEpochMilli((entry.storedAtMillis - 300_000).coerceAtLeast(0)).toString())
                    .addQueryParameter("per_page", "30").addQueryParameter("page", page.toString()).build()
                client.newCall(request(url.toString(), token).get().build()).execute().use { response ->
                    if (!response.isSuccessful) {
                        return IssueReportSubmission.Failure(
                            if (response.code == 401) "REPORT_GITHUB_SIGN_IN_REQUIRED" else "REPORT_GITHUB_CONFIRMATION_PENDING",
                            retryable = true,
                            httpStatus = response.code,
                            retryNotBeforeMillis = IssueReportSubmission.retryAfter(response.header("Retry-After"), now()),
                            automaticRetry = response.code !in setOf(401, 403, 404)
                        )
                    }
                    val items = readBounded(response.body) as? JsonArray ?: throw IOException("Invalid comment receipt")
                    if (items.any { commentMatches(it as? JsonObject, route, expected, target.number) }) return IssueReportSubmission.Confirmed(target.number)
                    if (items.size < 30) return IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
                }
            }
        } catch (_: IOException) {
            // An absent or incomplete comment receipt cannot authorize another write.
        } catch (_: SerializationException) {
            // Preserve the exact target and dispatch fence.
        }
        return IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
    }

    private fun reconcile(reportId: String, route: IssueReportRoute, expected: JsonObject, token: String): IssueReportSubmission.Outcome = try {
        val url = "https://api.github.com/search/issues".toHttpUrl().newBuilder()
            .addQueryParameter("q", "repo:$REPOSITORY is:issue in:body \"$reportId\"")
            .addQueryParameter("per_page", "100").build()
        client.newCall(request(url.toString(), token).get().build()).execute().use { response ->
            if (!response.isSuccessful) {
                return@use IssueReportSubmission.Failure(
                    if (response.code == 401) "REPORT_GITHUB_SIGN_IN_REQUIRED" else "REPORT_GITHUB_CONFIRMATION_PENDING",
                    retryable = true,
                    httpStatus = response.code,
                    retryNotBeforeMillis = IssueReportSubmission.retryAfter(response.header("Retry-After"), now()),
                    automaticRetry = response.code !in setOf(401, 403, 404)
                )
            }
            val result = readBounded(response.body) as? JsonObject
            val items = result?.get("items") as? JsonArray
            val matches = items.orEmpty().mapNotNull { receipt(it as? JsonObject, route, expected) }.distinct()
            when (matches.size) {
                1 -> IssueReportSubmission.Confirmed(matches.single())
                0 -> IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
                else -> IssueReportSubmission.Failure("REPORT_GITHUB_RECEIPT_CONFLICT", retryable = false)
            }
            // Search is eventually consistent. Empty, incomplete and failed results
            // never authorize another create request, including after manual Retry.
        }
    } catch (_: IOException) {
        IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
    } catch (_: SerializationException) {
        IssueReportSubmission.Failure("REPORT_GITHUB_CONFIRMATION_PENDING", retryable = true)
    }

    private fun request(url: String, token: String) = Request.Builder().url(url)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")

    private fun readBounded(body: okhttp3.ResponseBody?): kotlinx.serialization.json.JsonElement? {
        if (body == null || body.source().request(MAX_RESPONSE_BYTES + 1)) return null
        return IssueReport.json.parseToJsonElement(body.string())
    }

    private fun receipt(value: JsonObject?, route: IssueReportRoute, expected: JsonObject): Int? {
        value ?: return null
        if ("pull_request" in value || value["body"] != expected["body"]) return null
        val author = value["user"] as? JsonObject ?: return null
        val authorId = (author["id"] as? JsonPrimitive)?.takeUnless { it.isString }?.contentOrNull
        if (authorId != route.accountId) return null
        // Search cannot redirect confirmation to another repository or issue.
        val number = (value["number"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 } ?: return null
        if (value["url"] != JsonPrimitive("$API_REPOSITORY/issues/$number")) return null
        return number
    }

    companion object {
        internal const val REPOSITORY = "tailscale-signin/GPT_Mobile_AI-improved"
        private const val API_REPOSITORY = "https://api.github.com/repos/$REPOSITORY"
        private const val MAX_RESPONSE_BYTES = 512 * 1024L
        private val JSON_MEDIA_TYPE = "application/json".toMediaType()
        private val defaultClient = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(40, TimeUnit.SECONDS).build()

        internal fun render(report: IssueReport, approvedPayload: String): JsonObject {
            val digest = MessageDigest.getInstance("SHA-256").digest(approvedPayload.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
            val observations = report.context?.diagnostics?.values.orEmpty()
            val detail = listOf(
                "gateway_capability_failure_kind", "read_handle_kind", "acceptance_mismatch",
                "review_comparison_state", "pending_tool_receipt_state", "tool_budget_kind",
                "tool_protocol_recovery_outcome", "catalog_selector_state", "tool_reason_code", "incident_phase"
            ).firstNotNullOfOrNull { key -> (observations[key] as? JsonPrimitive)?.contentOrNull }
            val debugTitle = report.batch?.let { "[Debug] ${it.incidents.size} incidents · ${it.occurrenceCount} occurrences" }
                ?: listOfNotNull("[Debug] ${report.feature}", report.errorCode, detail).joinToString(" · ")
            val title = (report.title?.takeIf(String::isNotBlank) ?: debugTitle)
                .replace(Regex("\\s+"), " ").replace('@', '＠').take(160)
            // Indented JSON makes all user text, HTML, mentions and forged markers inert.
            // Its exact bytes are the approved report; the marker is added outside it.
            val summary = report.batch?.let { batch ->
                "### Incident batch\n\n${batch.incidents.size} incidents · ${batch.occurrenceCount} occurrences.\n\n" +
                    batch.incidents.groupBy { it.feature to it.errorCode }.entries.joinToString("\n") { (cause, members) ->
                        "- ${cause.first} · `${cause.second}` · ${members.sumOf { it.occurrences }} occurrences"
                    } + "\n\nOriginal incident IDs and evidence hashes are retained below. Omitted detail remains in the app's local diagnostic export.\n\n"
            }.orEmpty()
            val body = summary + "### Approved app report\n\n" + approvedPayload.lines().joinToString("\n") { "    $it" } +
                "\n\n<!-- gpt-mobile-report:${report.reportId} -->\n<!-- approved-payload-sha256:$digest -->"
            return buildJsonObject {
                put("title", title)
                put("body", body)
            }
        }
    }
}
