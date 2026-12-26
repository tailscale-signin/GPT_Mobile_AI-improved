package dev.chungjungsoo.gptmobile.data.agent

import java.lang.ref.WeakReference
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.IdentityHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull

/** The same bounded dialect as Gateway contracts.py; presentation is never execution authority. */
internal object CompiledToolContracts {
    data class Plan(val schema: JsonObject, val patterns: Map<String, Regex>)
    private const val MAX_CACHE_ENTRIES = 256
    private const val MAX_CACHE_WEIGHT = 4L * 1024 * 1024

    private data class CachedPlan(
        val source: WeakReference<JsonElement>,
        val plan: Plan,
        val weight: Long
    )

    private val cache = ArrayList<CachedPlan>()
    private var cachedWeight = 0L
    private val types = setOf("object", "array", "string", "number", "integer", "boolean", "null")
    private val annotations = setOf("title", "description", "default", "examples", "\$schema", "\$id", "\$comment", "deprecated", "readOnly", "writeOnly", "format", "contentEncoding", "contentMediaType", "x-mcp-header", "enumNames")
    private val assertions = setOf("type", "properties", "required", "additionalProperties", "items", "enum", "const", "minLength", "maxLength", "pattern", "minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf", "minItems", "maxItems", "uniqueItems", "minProperties", "maxProperties", "allOf", "anyOf", "oneOf", "not")

    // Exact, anchored exceptions to the general syntax filter, mirrored in Gateway.
    // The MCP cases use a single character class or one optional fixed-width suffix.
    private val reviewedPatterns = setOf(
        "^(0|[1-9][0-9]*)$",
        "^[0-9]{1,9}(\\.[0-9]{1,2})?$",
        "^[a-z]{2}(-[A-Z]{2})?$",
        "^[A-Za-z0-9_+\\-/]+$",
        "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}(:\\d{2})?$",
        "^[^\\x00-\\x1f\\x7f]{1,120}$",
        "^#[0-9A-Fa-f]{3}([0-9A-Fa-f]{3})?$"
    )

    @Synchronized fun compile(schema: JsonElement): Plan {
        var existing: Plan? = null
        val iterator = cache.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val source = entry.source.get()
            if (source == null) {
                cachedWeight -= entry.weight
                iterator.remove()
            } else if (source === schema) {
                existing = entry.plan
            }
        }
        existing?.let { return it }
        // Do not pin caller-owned schemas or failed compilations and their exceptions.
        val plan = compileUncached(schema)
        val weight = estimatedCacheWeight(plan)
        if (weight <= MAX_CACHE_WEIGHT) {
            while (cache.size >= MAX_CACHE_ENTRIES || cachedWeight + weight > MAX_CACHE_WEIGHT) {
                cachedWeight -= cache.removeAt(0).weight
            }
            cache += CachedPlan(WeakReference(schema), plan, weight)
            cachedWeight += weight
        }
        return plan
    }

    /**
     * Conservative accounting, not a measured JVM heap size. Charge repeated
     * references independently; do not render JSON or retain the source graph.
     * Overweight valid contracts still execute using an uncached owned plan.
     */
    private fun estimatedCacheWeight(plan: Plan): Long {
        var weight = 256L

        fun text(value: String) {
            weight += 64L + 2L * value.length
        }

        fun visit(value: JsonElement, depth: Int) {
            if (weight > MAX_CACHE_WEIGHT) return
            if (depth > 128) {
                weight = MAX_CACHE_WEIGHT + 1
                return
            }
            weight += 128
            when (value) {
                is JsonObject -> {
                    for ((key, child) in value) {
                        if (weight > MAX_CACHE_WEIGHT) break
                        text(key)
                        visit(child, depth + 1)
                    }
                }
                is JsonArray -> {
                    for (child in value) {
                        if (weight > MAX_CACHE_WEIGHT) break
                        visit(child, depth + 1)
                    }
                }
                is JsonPrimitive -> text(value.content)
            }
        }

        visit(plan.schema, 0)
        for (pattern in plan.patterns.keys) {
            if (weight > MAX_CACHE_WEIGHT) break
            weight += 256L + 16L * pattern.length
        }
        return weight
    }

    private fun safePattern(pattern: String): Boolean {
        if (pattern.codePointCount(0, pattern.length) > 256) return false
        if (pattern in reviewedPatterns) return true
        if (Regex("[()|]|\\\\(?![Ssdw.\\\\])").containsMatchIn(pattern) || Regex("(?:\\*|\\+|\\?){2}").containsMatchIn(pattern)) return false
        val atoms = Regex("\\[(?:\\\\.|[^]\\\\])*\\]|\\\\.").replace(pattern, "X")
        val variable = Regex("[*+?]|\\{\\d+,\\d*\\}").findAll(atoms).count()
        if (variable > 1 || variable > 0 && (!pattern.startsWith("^") || !pattern.endsWith("$"))) return false
        return Regex("\\{(\\d+)(?:,(\\d*))?\\}").findAll(pattern).all {
            (it.groupValues[1].toIntOrNull() ?: Int.MAX_VALUE) <= 1000 && (it.groupValues[2].takeIf(String::isNotEmpty)?.toIntOrNull() ?: 0) <= 1000
        }
    }

    private fun ownedSchema(input: JsonElement): JsonElement {
        var visited = 0
        val active = IdentityHashMap<JsonElement, Boolean>()
        fun copy(value: JsonElement, depth: Int): JsonElement {
            require(++visited <= 20000 && depth <= 32 && active.put(value, true) == null) { "Schema value exceeds the ownership bound" }
            return try {
                when (value) {
                    is JsonObject -> JsonObject(value.entries.associate { it.key to copy(it.value, depth + 1) })
                    is JsonArray -> JsonArray(value.map { copy(it, depth + 1) })
                    is JsonPrimitive -> if (value.isString) value else Json.parseToJsonElement(value.toString())
                }
            } finally {
                active.remove(value)
            }
        }
        return copy(input, 0)
    }

    private fun compileUncached(input: JsonElement): Plan {
        val root = ownedSchema(input)
        var nodes = 0
        val patterns = linkedMapOf<String, Regex>()
        fun visit(raw: JsonElement, depth: Int, refs: Set<String>): JsonObject {
            require(++nodes <= 2000 && depth <= 16) { "Schema expansion exceeds the bound" }
            (raw as? JsonPrimitive)?.takeUnless { it.isString }?.booleanOrNull?.let {
                return if (it) JsonObject(emptyMap()) else JsonObject(mapOf("not" to JsonObject(emptyMap())))
            }
            val spec = raw as? JsonObject ?: error("Schema node must be an object or boolean")
            val unknown = spec.keys - annotations - assertions - setOf("\$ref", "\$defs", "definitions", "nullable")
            require(unknown.isEmpty()) { "Unsupported schema assertion: ${unknown.sorted().joinToString()}" }
            spec["\$ref"]?.let { value ->
                val ref = (value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: error("Invalid reference")
                require(ref.startsWith("#/") && ref !in refs) { "Only acyclic local schema references are supported" }
                var target = root
                ref.drop(2).split('/').forEach { part ->
                    target = (target as? JsonObject)?.get(part.replace("~1", "/").replace("~0", "~")) ?: error("Unresolved local schema reference")
                }
                val resolved = visit(target, depth + 1, refs + ref)
                val siblings = JsonObject(spec - setOf("\$ref", "\$defs", "definitions"))
                return if (siblings.isEmpty()) resolved else JsonObject(mapOf("allOf" to JsonArray(listOf(resolved, visit(siblings, depth + 1, refs)))))
            }
            val out = linkedMapOf<String, JsonElement>()
            spec.forEach { (key, value) ->
                when (key) {
                    "properties" -> {
                        val properties = value as? JsonObject ?: error("Invalid properties")
                        require(properties.size <= 512 && properties.keys.all { it.codePointCount(0, it.length) in 1..128 }) { "Invalid properties" }
                        out[key] = JsonObject(properties.mapValues { visit(it.value, depth + 1, refs) })
                    }
                    "items", "not" -> out[key] = visit(value, depth + 1, refs)
                    "additionalProperties" -> out[key] = if (value is JsonPrimitive && !value.isString && value.booleanOrNull != null) value else visit(value, depth + 1, refs)
                    "allOf", "anyOf", "oneOf" -> {
                        val options = value as? JsonArray ?: error("Invalid composition")
                        require(options.size in 1..32) { "Invalid composition" }
                        out[key] = JsonArray(options.map { visit(it, depth + 1, refs) })
                    }
                    in annotations, in assertions -> out[key] = value
                }
            }
            out["type"]?.let { value ->
                val values = if (value is JsonArray) value else listOf(value)
                require(values.isNotEmpty() && values.distinct().size == values.size && values.all { it is JsonPrimitive && it.isString && it.content in types }) { "Invalid schema type" }
            }
            for (key in listOf("required", "enum")) {
                out[key]?.let { value ->
                    val values = value as? JsonArray ?: error("Invalid $key")
                    require(values.size <= if (key == "enum") 1024 else 100) { "Invalid $key" }
                    require(key != "enum" || values.isNotEmpty()) { "Invalid $key" }
                    if (key == "required") require(values.distinct().size == values.size && values.all { it is JsonPrimitive && it.isString }) { "Invalid required properties" }
                }
            }
            for (key in listOf("minLength", "maxLength", "minItems", "maxItems", "minProperties", "maxProperties")) {
                out[key]?.let {
                    require(it is JsonPrimitive && !it.isString && it.intOrNull?.let { value -> value in 0..100000 } == true) { "Invalid bound $key" }
                }
            }
            for (key in listOf("minimum", "maximum", "exclusiveMinimum", "exclusiveMaximum", "multipleOf")) {
                out[key]?.let {
                    require(it is JsonPrimitive && !it.isString && it.doubleOrNull?.let { value -> value.isFinite() && (key != "multipleOf" || value > 0) } == true) { "Invalid numeric bound" }
                }
            }
            for ((low, high) in listOf("minLength" to "maxLength", "minItems" to "maxItems", "minProperties" to "maxProperties", "minimum" to "maximum")) {
                val left = (out[low] as? JsonPrimitive)?.content?.toBigDecimalOrNull()
                val right = (out[high] as? JsonPrimitive)?.content?.toBigDecimalOrNull()
                require(left == null || right == null || left <= right) { "Inverted schema range" }
            }
            for (key in listOf("uniqueItems", "nullable")) {
                spec[key]?.let {
                    require(it is JsonPrimitive && !it.isString && it.booleanOrNull != null) { "$key must be boolean" }
                }
            }
            out["pattern"]?.let {
                require(it is JsonPrimitive && it.isString && safePattern(it.content)) { "Pattern exceeds the safe subset" }
                patterns[it.content] = Regex(it.content)
            }
            val normalized = JsonObject(out)
            return if (spec["nullable"] == JsonPrimitive(true)) JsonObject(mapOf("anyOf" to JsonArray(listOf(normalized, JsonObject(mapOf("type" to JsonPrimitive("null"))))))) else normalized
        }
        return Plan(visit(root, 0, emptySet()), patterns)
    }
}

internal class ToolValidationBudget(private var remaining: Int = 2000) {
    fun visit(depth: Int) {
        require(--remaining >= 0 && depth <= 32) { "Schema execution exceeds validation limit" }
    }
    fun input(value: JsonElement, depth: Int = 0) {
        visit(depth)
        require(depth <= 16) { "Tool arguments exceed validation limit" }
        when (value) {
            is JsonObject -> {
                require(value.size <= 100 && value.keys.all { it.codePointCount(0, it.length) <= 128 }) { "Too many or invalid properties" }
                value.values.forEach { input(it, depth + 1) }
            }
            is JsonArray -> value.forEach { input(it, depth + 1) }
            is JsonPrimitive -> {
                require(value.content.codePointCount(0, value.content.length) <= if (value.isString) 100000 else 256) { "Tool value exceeds validation limit" }
                if (!value.isString && value.content !in setOf("null", "true", "false")) require(value.doubleOrNull?.isFinite() == true) { "Non-finite number" }
            }
        }
    }
}

internal fun toolJsonIdentity(value: JsonElement): String = when (value) {
    is JsonObject -> value.entries.sortedBy { it.key }.joinToString(",", "{", "}") { JsonPrimitive(it.key).toString() + ":" + toolJsonIdentity(it.value) }
    is JsonArray -> value.joinToString(",", "[", "]", transform = ::toolJsonIdentity)
    is JsonPrimitive -> if (!value.isString) value.content.toBigDecimalOrNull()?.stripTrailingZeros()?.toString() ?: value.toString() else value.toString()
}

/** Compare the existing canonical JSON identity without serializing either tree. */
internal fun toolJsonEquivalent(left: JsonElement, right: JsonElement): Boolean {
    if (left === right) return true
    return when (left) {
        is JsonObject ->
            right is JsonObject &&
                left.size == right.size &&
                left.all { (key, value) -> right[key]?.let { toolJsonEquivalent(value, it) } == true }
        is JsonArray ->
            right is JsonArray &&
                left.size == right.size &&
                left.indices.all { toolJsonEquivalent(left[it], right[it]) }
        is JsonPrimitive ->
            right is JsonPrimitive &&
                left.isString == right.isString &&
                (left.content == right.content || !left.isString && toolJsonIdentity(left) == toolJsonIdentity(right))
    }
}

/**
 * Values have already passed ToolValidationBudget.input. Retain bounded digests
 * instead of an additional serialized copy of every potentially large item.
 * A digest is only a bucket key: exact equality still decides duplication.
 */
internal fun toolJsonHasDuplicates(values: JsonArray): Boolean {
    val digest = MessageDigest.getInstance("SHA-256")
    val scratch = ByteArray(8192)
    val seen = HashMap<ByteBuffer, MutableList<JsonElement>>()

    fun writeSize(size: Int) {
        digest.update((size ushr 24).toByte())
        digest.update((size ushr 16).toByte())
        digest.update((size ushr 8).toByte())
        digest.update(size.toByte())
    }

    fun writeText(text: String) {
        // Encode raw UTF-16 units with a length prefix. No replacement of
        // malformed surrogate units and no ambiguity between adjacent fields.
        writeSize(text.length)
        var offset = 0
        while (offset < text.length) {
            val count = minOf(scratch.size / 2, text.length - offset)
            for (index in 0 until count) {
                val code = text[offset + index].code
                scratch[index * 2] = (code ushr 8).toByte()
                scratch[index * 2 + 1] = code.toByte()
            }
            digest.update(scratch, 0, count * 2)
            offset += count
        }
    }

    fun visit(value: JsonElement) {
        when (value) {
            is JsonObject -> {
                digest.update(1.toByte())
                writeSize(value.size)
                for (key in value.keys.sorted()) {
                    writeText(key)
                    visit(value.getValue(key))
                }
            }
            is JsonArray -> {
                digest.update(2.toByte())
                writeSize(value.size)
                value.forEach(::visit)
            }
            is JsonPrimitive -> {
                digest.update((if (value.isString) 3 else 4).toByte())
                writeText(if (value.isString) value.content else toolJsonIdentity(value))
            }
        }
    }

    for (value in values) {
        visit(value)
        val key = ByteBuffer.wrap(digest.digest())
        val bucket = seen.getOrPut(key) { mutableListOf() }
        if (bucket.any { toolJsonEquivalent(it, value) }) return true
        bucket += value
    }
    return false
}

/** Do not render a potentially body-sized enum merely to truncate its error message. */
private fun boundedEnumDescription(allowed: JsonArray): String = buildString {
    for (index in 0 until minOf(20, allowed.size)) {
        if (index > 0) append(", ".take(500 - length))
        val remaining = 500 - length
        if (remaining == 0) break
        val value = allowed[index]
        if (ReplayJsonBytes.countCharactersUpTo(value, remaining) > remaining) {
            append("[large value omitted]".take(remaining))
            break
        }
        append(value.toString())
    }
}

/** Full execution validation is shared by admission and diagnostic projection. */
internal object ToolContractValidation {
    private fun discriminatorScore(value: JsonElement, option: JsonObject): Int {
        if (value !is JsonObject) return 0
        val properties = option["properties"] as? JsonObject ?: return 0
        var score = 0
        for ((key, raw) in properties) {
            val constraint = raw as? JsonObject ?: continue
            val actual = value[key] ?: continue
            val expected = constraint["const"]
            val choices = constraint["enum"] as? JsonArray
            if (expected != null && actual != expected || choices != null && actual !in choices) return -1
            if (expected != null || choices != null) score++
        }
        // With no action, prefer the advertised default branch over cursor-only discovery.
        if ("action" !in value &&
            "action" in properties &&
            (option["required"] as? JsonArray)?.contains(JsonPrimitive("action")) != true
        ) {
            score++
        }
        return score
    }

    fun errors(value: JsonElement, schema: JsonObject, path: String = "$", depth: Int = 0, classes: MutableSet<String>? = null): List<String> = try {
        val plan = CompiledToolContracts.compile(schema)
        val budget = ToolValidationBudget()
        budget.input(value)
        validateCompiled(value, plan.schema, path, depth, classes, plan, budget)
    } catch (failure: IllegalArgumentException) {
        classes?.add("COMPOSITE_CONSTRAINT")
        listOf("$path: ${failure.message ?: "Unsupported tool contract"}")
    } catch (failure: IllegalStateException) {
        classes?.add("COMPOSITE_CONSTRAINT")
        listOf("$path: ${failure.message ?: "Unsupported tool contract"}")
    }

    private fun validateCompiled(value: JsonElement, schema: JsonObject, path: String, depth: Int, classes: MutableSet<String>?, plan: CompiledToolContracts.Plan, budget: ToolValidationBudget): List<String> {
        budget.visit(depth)
        if (depth > 32) {
            classes?.add("COMPOSITE_CONSTRAINT")
            return listOf("$path: schema nesting exceeds validation limit")
        }
        val errors = mutableListOf<String>()
        fun invalid(message: String, kind: String) {
            errors += message
            classes?.add(kind)
        }
        fun matches(type: String): Boolean = when (type) {
            "object" -> value is JsonObject
            "array" -> value is JsonArray
            "string" -> value is JsonPrimitive && value.isString
            "integer" -> value is JsonPrimitive && !value.isString && value.content.toBigDecimalOrNull()?.let { it.stripTrailingZeros().scale() <= 0 } == true
            "number" -> value is JsonPrimitive && !value.isString && value.content.toBigDecimalOrNull() != null
            "boolean" -> value is JsonPrimitive && !value.isString && value.booleanOrNull != null
            "null" -> value == JsonNull
            else -> false
        }
        val types = when (val type = schema["type"]) {
            is JsonPrimitive -> listOf(type.content)
            is JsonArray -> type.filterIsInstance<JsonPrimitive>().map { it.content }
            else -> emptyList()
        }
        if (types.isNotEmpty() && types.none(::matches)) {
            classes?.add("WRONG_TYPE")
            return listOf("$path: expected ${types.joinToString(" or ")}")
        }
        (schema["enum"] as? JsonArray)?.let { allowed ->
            if (allowed.none { toolJsonEquivalent(it, value) }) {
                invalid("$path: unsupported value; allowed: ${boundedEnumDescription(allowed)}", "INVALID_ENUM")
            }
        }
        schema["const"]?.let { if (!toolJsonEquivalent(value, it)) invalid("$path: must equal the declared constant", "INVALID_ENUM") }
        for (kind in listOf("allOf", "anyOf", "oneOf")) {
            (schema[kind] as? JsonArray)?.filterIsInstance<JsonObject>()?.let { options ->
                val optionClasses = options.map { linkedSetOf<String>() }
                val failures = options.mapIndexed { index, option -> validateCompiled(value, option, path, depth + 1, optionClasses[index], plan, budget) }
                val matching = failures.count { it.isEmpty() }
                when {
                    kind == "allOf" -> failures.forEachIndexed { index, failure ->
                        failure.take(4).forEach { errors += "$path: allOf[$index]: $it" }
                        if (failure.isNotEmpty()) classes?.addAll(optionClasses[index])
                    }
                    matching == 0 -> {
                        classes?.add("COMPOSITE_CONSTRAINT")
                        val scores = options.map { discriminatorScore(value, it) }
                        val bestScore = scores.maxOrNull() ?: 0
                        val nearest = options.indices.filter { scores[it] == bestScore }
                            .sortedBy { failures[it].size }.take(2)
                        if (nearest.isEmpty()) errors += "$path: $kind has no declared alternatives"
                        nearest.forEach { index ->
                            failures[index].take(4).forEach { errors += "$path: $kind[$index]: $it" }
                            classes?.addAll(optionClasses[index])
                        }
                    }
                    kind == "oneOf" && matching != 1 -> invalid("$path: oneOf matches $matching branches; supply exactly one allowed argument form", "COMPOSITE_CONSTRAINT")
                }
            }
        }
        (schema["not"] as? JsonObject)?.let { forbidden ->
            if (validateCompiled(value, forbidden, path, depth + 1, null, plan, budget).isEmpty()) invalid("$path: forbidden argument form", "COMPOSITE_CONSTRAINT")
        }
        if (value is JsonObject) {
            (schema["minProperties"] as? JsonPrimitive)?.intOrNull?.let { if (value.size < it) invalid("$path: too few properties", "OUT_OF_RANGE") }
            (schema["maxProperties"] as? JsonPrimitive)?.intOrNull?.let { if (value.size > it) invalid("$path: too many properties", "OUT_OF_RANGE") }
            val properties = schema["properties"] as? JsonObject ?: JsonObject(emptyMap())
            (schema["required"] as? JsonArray)?.filterIsInstance<JsonPrimitive>()?.forEach { if (it.content !in value) invalid("$path.${it.content}: required field missing", "MISSING_REQUIRED") }
            value.forEach { (key, child) ->
                val childSchema = properties[key] as? JsonObject ?: schema["additionalProperties"] as? JsonObject
                if (childSchema != null) {
                    errors += validateCompiled(child, childSchema, "$path.$key", depth + 1, classes, plan, budget)
                } else if (schema["additionalProperties"] == JsonPrimitive(false) && key !in properties) {
                    invalid("$path.$key: undeclared field", "UNKNOWN_FIELD")
                }
            }
        }
        if (value is JsonArray) {
            if (schema["uniqueItems"] == JsonPrimitive(true) && toolJsonHasDuplicates(value)) invalid("$path: duplicate items", "OUT_OF_RANGE")
            (schema["minItems"] as? JsonPrimitive)?.intOrNull?.let { if (value.size < it) invalid("$path: too few items", "OUT_OF_RANGE") }
            (schema["maxItems"] as? JsonPrimitive)?.intOrNull?.let { if (value.size > it) invalid("$path: too many items", "OUT_OF_RANGE") }
            (schema["items"] as? JsonObject)?.let { item -> value.forEachIndexed { index, child -> errors += validateCompiled(child, item, "$path[$index]", depth + 1, classes, plan, budget) } }
        }
        if (value is JsonPrimitive && value.isString) {
            val length = value.content.codePointCount(0, value.content.length)
            (schema["minLength"] as? JsonPrimitive)?.intOrNull?.let { if (length < it) invalid("$path: too short", if (value.content.isEmpty()) "EMPTY_STRING" else "OUT_OF_RANGE") }
            (schema["maxLength"] as? JsonPrimitive)?.intOrNull?.let { if (length > it) invalid("$path: too long", "OUT_OF_RANGE") }
            (schema["pattern"] as? JsonPrimitive)?.contentOrNull?.let { pattern ->
                if ((length.toLong() * maxOf(1, pattern.codePointCount(0, pattern.length)) <= 200000 && plan.patterns[pattern]?.containsMatchIn(value.content) == true).not()) invalid("$path: pattern mismatch", "PATTERN_MISMATCH")
            }
        }
        if (value is JsonPrimitive && !value.isString) {
            value.content.toBigDecimalOrNull()?.let { number ->
                (schema["minimum"] as? JsonPrimitive)?.content?.toBigDecimalOrNull()?.let { if (number < it) invalid("$path: below minimum", "OUT_OF_RANGE") }
                (schema["maximum"] as? JsonPrimitive)?.content?.toBigDecimalOrNull()?.let { if (number > it) invalid("$path: above maximum", "OUT_OF_RANGE") }
                (schema["exclusiveMinimum"] as? JsonPrimitive)?.content?.toBigDecimalOrNull()?.let { if (number <= it) invalid("$path: below exclusive minimum", "OUT_OF_RANGE") }
                (schema["exclusiveMaximum"] as? JsonPrimitive)?.content?.toBigDecimalOrNull()?.let { if (number >= it) invalid("$path: above exclusive maximum", "OUT_OF_RANGE") }
                (schema["multipleOf"] as? JsonPrimitive)?.content?.toBigDecimalOrNull()?.let { if (number.remainder(it).compareTo(java.math.BigDecimal.ZERO) != 0) invalid("$path: not a declared multiple", "OUT_OF_RANGE") }
            }
        }
        return errors
    }
}
