package dev.chungjungsoo.gptmobile.data.model

import java.text.Normalizer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/** Only this validated, capability-free object crosses from assistant text to the renderer. */
internal class UiDemoSpec private constructor(
    val title: String,
    val summary: String,
    val theme: String,
    val elements: List<JsonObject>,
    val dialogs: List<JsonObject>,
    val json: String
) {
    companion object {
        const val MAX_BYTES = 96 * 1024
        private val identifier = Regex("[a-z][a-z0-9_]{0,31}")
        private val choices = setOf("tabs", "menu")
        private val triggers = setOf("button", "sheet")
        private val controls = choices + triggers + setOf("slider", "switch", "checkbox", "field")
        private val sensitive = Regex("""(?i)\b(password|passcode|passphrase|pin|cvv|cvc|otp|credit card|card number|api key|secret|token|recovery key|verification code|security code|credential|one.time code|social security|senha|contraseña|mot de passe|kennwort|passwort|hasło|şifre|kata sandi|kunci api)\b|密码|密碼|パスワード|暗証番号|비밀번호|암호|пароль|كلمة المرور|رمز عبور|סיסמה|கடவுச்சொல்""")

        private val separators = Regex("""[\p{Z}\p{Pd}_]+""")
        private val invisible = Regex("""\p{Cf}""")

        private fun JsonObject.restricted(): Boolean {
            if (this["type"] != JsonPrimitive("field")) return false
            val label = Normalizer.normalize(text("label", 44), Normalizer.Form.NFKC).replace(invisible, "")
            return sensitive.containsMatchIn(label.replace(separators, " ")) ||
                sensitive.containsMatchIn(id("id").replace('_', ' '))
        }

        // The preview may recover a restricted field, but never its initial value or edit capability.
        fun parse(payload: String, allowPlaceholders: Boolean = false): UiDemoSpec? {
            if (payload.length !in 2..MAX_BYTES || payload.toByteArray().size > MAX_BYTES) return null
            return try {
                val keys = countKeys(payload)
                val root = Json.parseToJsonElement(payload) as? JsonObject ?: return null
                // An overwritten key, including one spelled with Unicode escapes, decreases the parsed count.
                require(keys == root.keyCount())
                require(root.keys == setOf("version", "type", "title", "summary", "theme", "elements", "dialogs"))
                val extended = root["version"] == JsonPrimitive(2)
                require(extended || payload.toByteArray().size <= 16 * 1024)
                require((extended || root["version"] == JsonPrimitive(1)) && root["type"] == JsonPrimitive("nexus-ui"))
                val title = root.text("title", 48)
                val summary = root.text("summary", 145)
                val theme = root.text("theme", 12)
                require(theme in setOf("mint", "lilac", "amber", "paper", "ink"))
                val elements = root.objects("elements", 1..(if (extended) 300 else 16))
                val dialogs = root.objects("dialogs", 0..(if (extended) 24 else 4))
                val ids = (elements + dialogs).map { it.id("id") }
                require(ids.distinct().size == ids.size)
                val byId = elements.associateBy { it.id("id") }
                val used = mutableSetOf<String>()
                dialogs.forEach {
                    require(it.keys == setOf("id", "title", "body", "confirm", "result"))
                    it.text("title", 52)
                    it.text("body", 180)
                    it.text("confirm", 36)
                    it.text("result", 90)
                }
                elements.forEach { validate(it, byId, used) }
                if (extended) {
                    // Cap the cost of the visible composition independently of page count.
                    val tabs = elements.firstOrNull { it["type"] == JsonPrimitive("tabs") && "when" !in it }
                    val pages = tabs?.options() ?: listOf("")
                    for (page in pages) {
                        require(
                            elements.count { element ->
                                tabs == null ||
                                    conditions(element).none {
                                        it["source"] == tabs["id"] && it["equals"] != JsonPrimitive(page)
                                    }
                            } <= 64
                        )
                    }
                }
                require(used == dialogs.map { it.id("id") }.toSet())
                require(elements.any { "when" !in it && it.text("type", 16) in controls })
                val rendered = elements.map { item ->
                    if (!item.restricted()) return@map item
                    require(allowPlaceholders)
                    JsonObject(item + ("initial" to JsonPrimitive("")) + ("type" to JsonPrimitive("placeholder")))
                }
                // Only this local renderer can mint a placeholder. Unknown wire types are still rejected.
                val exported = JsonObject(root + ("elements" to JsonArray(rendered)))
                UiDemoSpec(title, summary, theme, rendered, dialogs, exported.toString())
            } catch (_: IllegalArgumentException) {
                null
            }
        }

        fun conditions(item: JsonObject): List<JsonObject> = when (val condition = item["when"]) {
            null -> emptyList()
            is JsonObject -> listOf(condition)
            is JsonArray -> {
                require(condition.size in 1..6)
                condition.map { requireNotNull(it as? JsonObject) }
            }
            else -> throw IllegalArgumentException("Invalid visibility rule")
        }

        private fun validate(item: JsonObject, byId: Map<String, JsonObject>, used: MutableSet<String>) {
            fun target(id: String, types: Set<String>): JsonObject {
                val target = requireNotNull(byId[id])
                require("when" !in target && target.text("type", 16) in types)
                return target
            }
            val rules = conditions(item)
            require(rules.map { it.id("source") }.distinct().size == rules.size)
            for (condition in rules) {
                require(condition.keys == setOf("source", "equals"))
                val selector = requireNotNull(byId[condition.id("source")])
                val type = selector.text("type", 16)
                if (type in choices) {
                    require("when" !in selector && condition.text("equals", 40) in selector.options())
                } else {
                    require(type == "switch" || type == "checkbox")
                    require(condition.primitive("equals").let { !it.isString && it.booleanOrNull != null })
                    // A conditional switch may only gate peers on its own page.
                    require(conditions(selector).all { it in rules && byId[it.id("source")]?.get("type") == JsonPrimitive("tabs") })
                }
            }
            val kind = item.text("type", 16)
            val fields = item.keys - setOf("id", "type", "when")
            if (kind in controls) item.text("label", if (kind in triggers) 40 else 44)
            when (kind) {
                "switch", "checkbox" -> {
                    require(fields == setOf("label", "initial"))
                    require(item.primitive("initial").let { !it.isString && it.booleanOrNull != null })
                }
                "slider" -> {
                    require(fields == setOf("label", "initial"))
                    require(item.primitive("initial").let { !it.isString && it.intOrNull in 0..100 })
                }
                "field" -> {
                    require(fields == setOf("label", "initial"))
                    item.text("initial", 80, empty = true)
                }
                "menu", "tabs" -> {
                    require(fields == setOf("label", "initial", "options"))
                    require(item.text("initial", 40) in item.options())
                }
                "button", "sheet" -> {
                    require(fields == setOf("label", "dialog"))
                    used.add(item.id("dialog"))
                }
                "reading" -> {
                    require(fields == setOf("body", "size", "spacing"))
                    item.text("body", 400)
                    for (key in listOf("size", "spacing")) {
                        val slider = requireNotNull(byId[item.id(key)])
                        require(slider["type"] == JsonPrimitive("slider") && rules.containsAll(conditions(slider)))
                    }
                }
                "waveform" -> {
                    require(fields == setOf("level", "enabled"))
                    target(item.id("level"), setOf("slider"))
                    target(item.id("enabled"), setOf("switch"))
                }
                "hero", "section" -> {
                    require(fields == if (kind == "hero") setOf("heading", "body", "art") else setOf("heading", "body"))
                    item.text("heading", 50)
                    item.text("body", 150)
                    if (kind == "hero") require(item.text("art", 10) in setOf("orbit", "spiral", "prism"))
                }
                "text" -> {
                    require(fields == setOf("body"))
                    item.text("body", 180)
                }
                "divider" -> require(fields.isEmpty())
                else -> throw IllegalArgumentException("Unknown preview component")
            }
        }

        private fun JsonObject.primitive(key: String) = requireNotNull(this[key] as? JsonPrimitive)
        private fun JsonObject.id(key: String) = text(key, 32).also { require(identifier.matches(it)) }
        private fun JsonObject.text(key: String, limit: Int, empty: Boolean = false): String =
            primitive(key).checkedString(limit, empty)

        private fun JsonPrimitive.checkedString(limit: Int, empty: Boolean = false): String {
            require(isString && (empty || content.isNotBlank()) && content.codePointCount(0, content.length) <= limit)
            require(content.none { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' })
            require(content.toByteArray().toString(Charsets.UTF_8) == content)
            return content
        }

        private fun JsonObject.options(): List<String> {
            val values = requireNotNull(this["options"] as? JsonArray)
            require(values.size in 2..5)
            val options = values.map { requireNotNull(it as? JsonPrimitive).checkedString(40) }
            require(options.distinct().size == options.size)
            return options
        }

        private fun JsonObject.objects(key: String, sizes: IntRange): List<JsonObject> {
            val list = requireNotNull(this[key] as? JsonArray)
            require(list.size in sizes)
            return list.map { requireNotNull(it as? JsonObject) }
        }

        private fun JsonElement.keyCount(): Int = when (this) {
            is JsonArray -> sumOf { it.keyCount() }
            is JsonObject -> size + values.sumOf { it.keyCount() }
            else -> 0
        }

        private fun countKeys(raw: String): Int {
            var depth = 0
            var keys = 0
            var quoted = false
            var escape = false
            for (ch in raw) {
                when {
                    escape -> escape = false
                    quoted && ch == '\\' -> escape = true
                    ch == '"' -> quoted = !quoted
                    quoted -> require(ch >= ' ')
                    ch == '{' || ch == '[' -> require(++depth <= 16)
                    ch == '}' || ch == ']' -> require(--depth >= 0)
                    ch == ':' -> keys++
                }
            }
            require(!quoted && depth == 0)
            return keys
        }
    }
}
