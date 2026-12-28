package dev.chungjungsoo.gptmobile.data.research.feature

import dev.chungjungsoo.gptmobile.data.security.DiagnosticRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Accept a single fenced JSON artifact, never prose containing an embedded object. */
internal fun examinationJson(reply: String): String {
    val trimmed = reply.trim().removePrefix("\uFEFF").trim()
    val lines = trimmed.lines()
    return if (lines.size >= 3 && lines.first().lowercase() in setOf("```json", "```") && lines.last() == "```") {
        lines.drop(1).dropLast(1).joinToString("\n").trim()
    } else {
        trimmed
    }
}

/** Map exact or normalization-equivalent quotations back to original source bytes. All grounding gates still run. */
internal fun locateExaminationQuotes(reply: String, offset: Int, chunk: String): String {
    val root = Json.parseToJsonElement(examinationJson(reply)) as? JsonObject ?: error("Appraisal requires an object")
    val passages = root["passages"] as? JsonArray ?: error("Passages missing")
    require(passages.size <= 24) { "Too many appraisal passages" }
    val locator = ExaminationQuoteLocator(chunk)
    val issues = mutableListOf<ExaminationFieldIssue>()
    val located = examinationRows("passages", passages, issues) { element ->
        val row = element as? JsonObject ?: error("Malformed passage object")
        val quote = (row["quote"] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val given = (row["start"] as? JsonPrimitive)?.intOrNull?.let { it - offset }
        val found = locator.locate(quote, given)
        JsonObject(row + mapOf("start" to JsonPrimitive(offset + found.start), "quote" to JsonPrimitive(found.quote)))
    }
    if (issues.isNotEmpty()) throw ExaminationFieldValidationException(issues)
    return JsonObject(root + ("passages" to JsonArray(located))).toString()
}

/**
 * Leaves out quotations that are not in the source, and everything that rested only on them.
 * Null when no quotation survives. The result still has to pass the full validation.
 */
internal fun withoutUnlocatedQuotes(reply: String, offset: Int, chunk: String): String? {
    val root = runCatching { Json.parseToJsonElement(examinationJson(reply)) as? JsonObject }.getOrNull() ?: return null
    val passages = root["passages"] as? JsonArray ?: return null
    val locator = ExaminationQuoteLocator(chunk)
    fun text(row: JsonObject, key: String) = (row[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
    val (found, missing) = passages.partition { element ->
        val row = element as? JsonObject
        val quote = row?.let { text(it, "quote") }.orEmpty()
        val start = (row?.get("start") as? JsonPrimitive)?.intOrNull?.let { it - offset }
        runCatching { locator.locate(quote, start) }.isSuccess
    }
    if (found.isEmpty() || missing.isEmpty()) return null
    val ids = found.mapNotNullTo(hashSetOf()) { text(it as JsonObject, "id") }
    fun citing(section: String, withoutEvidence: (JsonObject) -> JsonObject?): JsonArray = JsonArray(
        (root[section] as? JsonArray).orEmpty().mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val cited = (row["passageIds"] as? JsonArray).orEmpty()
            val kept = cited.filter { (it as? JsonPrimitive)?.content in ids }
            if (kept.size == cited.size) return@mapNotNull row
            val updated = JsonObject(row + ("passageIds" to JsonArray(kept)))
            if (kept.isEmpty()) withoutEvidence(updated) else updated
        }
    )
    val note = "${missing.size} of ${passages.size} quotations did not match the saved article and were left out."
    val limitations = (root["limitations"] as? JsonArray).orEmpty().take(11) + JsonPrimitive(note)
    return JsonObject(
        root + mapOf(
            "passages" to JsonArray(found),
            "fields" to citing("fields") { null },
            "judgments" to citing("judgments") { JsonObject(it + ("concern" to JsonPrimitive("UNKNOWN"))) },
            "limitations" to JsonArray(limitations)
        )
    ).toString()
}

internal enum class ExaminationFieldIssueCode { INVALID_FIELD, DUPLICATE_DOMAIN_CONFLICT }
internal data class ExaminationFieldIssue(val path: String, val detail: String, val code: ExaminationFieldIssueCode = ExaminationFieldIssueCode.INVALID_FIELD)
internal class ExaminationFieldValidationException(val issues: List<ExaminationFieldIssue>) :
    IllegalArgumentException(
        issues.joinToString("; ") { "${it.code.name}:${it.path}: ${it.detail}" }
    )
internal inline fun <T> examinationField(path: String, validate: () -> T): T = try {
    validate()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (known: ExaminationFieldValidationException) {
    throw known
} catch (failure: Exception) {
    throw ExaminationFieldValidationException(listOf(ExaminationFieldIssue(path, failure.message ?: "Invalid field")))
}

internal fun <T : Any> examinationRows(section: String, rows: JsonArray, issues: MutableList<ExaminationFieldIssue>, validate: (JsonElement) -> T): List<T> =
    rows.mapIndexedNotNull { index, row ->
        try {
            examinationField("$section[$index]") { validate(row) }
        } catch (failure: ExaminationFieldValidationException) {
            issues += failure.issues
            null
        }
    }

internal fun examinationFailureDetail(failure: Throwable, includeFrames: Boolean = true): String = generateSequence(failure) { it.cause }
    .take(5).joinToString(" <- ") { "${it.javaClass.simpleName}: ${DiagnosticRedactor.redact(it.message.orEmpty().substringBefore("JSON input:")).replace('\n', ' ').take(500)}${if (includeFrames) " at " + it.stackTrace.firstOrNull { frame -> frame.className.startsWith("dev.chungjungsoo.gptmobile") } else ""}" }

/** Retry invalid structure once with concrete validation feedback; transport and cancellation keep their own semantics. */
internal suspend fun <T> validatedExaminationOutput(
    prompt: String,
    generate: suspend (String, Int) -> String,
    invalid: (Int, String, Exception) -> Unit,
    salvage: (String) -> String? = { null },
    validate: (String) -> T
): T {
    var feedback = ""
    var repairBase: String? = null
    var repairIssues = emptyList<ExaminationFieldIssue>()
    for (attempt in 1..2) {
        val reply = generate(prompt + feedback, attempt)
        try {
            val candidate = repairBase?.let { applyExaminationFieldRepair(it, repairIssues, reply) } ?: examinationJson(reply)
            return validate(candidate)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            invalid(attempt, reply, failure)
            if (attempt == 2) {
                // The model had its chance to correct the bad rows. Keep the rows that hold up on their own.
                val repaired = repairBase?.let { base -> runCatching { applyExaminationFieldRepair(base, repairIssues, reply) }.getOrNull() }
                for (artifact in listOfNotNull(repaired, reply.takeIf { repairBase == null }, repairBase)) {
                    val kept = salvage(artifact) ?: continue
                    runCatching { validate(kept) }.onSuccess { return it }
                }
            }
            if (attempt == 2) throw IllegalStateException("${if (reply.isBlank()) "EXAMINATION_OUTPUT_EMPTY" else "EXAMINATION_OUTPUT_INVALID"}: ${examinationFailureDetail(failure, includeFrames = false)}; failed stage stopped after two attempts; change source, settings or Examiner before retrying", failure)
            val issues = (failure as? ExaminationFieldValidationException)?.issues.orEmpty()
            val targeted = examinationRepairFeedback(reply, issues)
            if (targeted != null) {
                repairBase = examinationJson(reply)
                repairIssues = issues
                feedback = targeted
                continue
            }
            feedback = "\nYour previous artifact failed validation: ${examinationFailureDetail(failure, includeFrames = false)}. Return a corrected complete JSON object using only the supplied source. Quotes must be exact, fields extractive, unknown values null, and every cited ID must exist. Do not add commentary or change the source evidence."
        }
    }
    error("Examination validation did not execute")
}
