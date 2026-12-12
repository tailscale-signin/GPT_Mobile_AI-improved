package dev.chungjungsoo.gptmobile.data.benchmark

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Public field constraints depend only on the owned question family. Answer keys stay in the grader. */
internal enum class BenchmarkAnswerContract(val instruction: String, val jsonType: String = "string", vararg val choices: String) {
    INTEGER("Return a whole number in digits, without a unit or other text.", "integer"),
    FRACTION("Return a reduced fraction in numerator/denominator form, without units."),
    KILOGRAMS("Return the numeric magnitude followed by a space and kg."),
    BOOLEAN("Return true or false.", "boolean"),
    YES_NO("Return YES or NO.", "string", "YES", "NO"),
    JA_NEIN("Return JA or NEIN.", "string", "JA", "NEIN"),
    SIM_NAO("Return SIM or NÃO.", "string", "SIM", "NÃO"),
    STRUCTURE("Return STACK or QUEUE.", "string", "STACK", "QUEUE"),
    BOX_LABEL("Return exactly one uppercase letter: A, B, or C.", "string", "A", "B", "C"),
    TEXT("Return only the requested text.");

    fun schema() = buildJsonObject {
        put("type", jsonType)
        put("description", instruction)
        if (choices.isNotEmpty()) put("enum", JsonArray(choices.map(::JsonPrimitive)))
    }

    fun expectedJson(value: String): JsonPrimitive = when (this) {
        INTEGER -> JsonPrimitive(value.toLong())
        BOOLEAN -> JsonPrimitive(value.lowercase().toBooleanStrict())
        else -> JsonPrimitive(value)
    }

    companion object {
        const val LEGACY_VERSION = 5
        const val VERSION = 6
        fun forFamily(family: String, version: Int = LEGACY_VERSION): BenchmarkAnswerContract = when (family) {
            "logic-6" -> if (version >= VERSION) BOX_LABEL else TEXT
            "math-2" -> FRACTION
            "grounded-reasoning-1" -> KILOGRAMS
            "logic-3" -> BOOLEAN
            "logic-1", "logic-4", "logic-5", "reading-1", "reading-3", "grounded-reasoning-5" -> YES_NO
            "multilingual-3" -> JA_NEIN
            "multilingual-4" -> SIM_NAO
            "knowledge-6" -> STRUCTURE
            "math-1", "math-3", "math-4", "math-5", "math-6", "planning-1", "planning-2", "planning-3",
            "planning-4", "planning-5", "planning-6", "code-reasoning-1", "code-reasoning-2", "code-reasoning-3",
            "code-reasoning-5", "code-reasoning-6", "knowledge-4", "multilingual-1", "multilingual-2",
            "multilingual-6", "reading-4", "grounded-reasoning-2", "grounded-reasoning-4", "grounded-reasoning-6" -> INTEGER
            else -> TEXT
        }
    }
}

internal fun BenchmarkCase.withTypedIntelligenceFields(version: Int = BenchmarkAnswerContract.LEGACY_VERSION): BenchmarkCase {
    require(version in BenchmarkAnswerContract.LEGACY_VERSION..BenchmarkAnswerContract.VERSION)
    if (intelligenceQuestions.isEmpty()) return this
    val questions = intelligenceQuestions.map { question ->
        val contract = BenchmarkAnswerContract.forFamily(question.familyId, version)
        question.copy(id = question.id.replaceFirst("v4:", "v$version:"), prompt = "${question.prompt} ${contract.instruction}")
    }
    val batch = id.startsWith("intelligence-batch-")
    val fields = questions.associate { it.domain to BenchmarkAnswerContract.forFamily(it.familyId, version) }
    val schema = if (batch) {
        buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject { fields.forEach { (key, contract) -> put(key, contract.schema()) } })
            put("required", JsonArray(fields.keys.map(::JsonPrimitive)))
            put("additionalProperties", false)
        }.toString()
    } else {
        null
    }
    return copy(
        prompt = if (batch) {
            questions.joinToString("\n") { "${it.domain}: ${it.prompt}" } +
                "\nReturn only a raw JSON object. Use exactly the named fields, JSON numbers for whole numbers, JSON booleans for true/false, and strings for all other answers."
        } else {
            questions.single().prompt
        },
        fixtureSetVersion = version,
        intelligenceQuestions = questions,
        responseSchemaJson = schema,
        expected = if (batch) {
            buildJsonObject {
                questions.forEach { put(it.domain, fields.getValue(it.domain).expectedJson(it.expected)) }
            }.toString()
        } else {
            expected
        }
    )
}
