package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Resolves observable JVM names and lexical scopes, without overload, inheritance or compiler claims. */
internal class PhoneJvmSymbolResolver(private val shards: Map<String, JsonObject>) {
    data class Symbol(val path: String, val key: String, val name: String, val qualified: String, val definition: JsonObject, val packageName: String)
    data class Resolution(val symbols: List<Symbol>, val basis: String, val uncertainReceiver: Boolean = false)

    private val types = setOf("class", "interface", "object", "enum", "typealias")
    private val jvmPaths = shards.filterValues { it.text("language") in setOf("kt", "kts", "java") }.keys
    private val definitions = jvmPaths.associateWith { path -> shards.getValue(path).objects("definitions").associateBy { it.text("key") } }
    private val symbols = definitions.flatMap { (path, local) ->
        val packageName = shards.getValue(path).text("package_name")
        local.values.map { definition ->
            val names = mutableListOf(definition.text("name"))
            val seen = mutableSetOf(definition.text("key"))
            var parent = definition.text("parent")
            while (parent.isNotBlank() && seen.add(parent) && seen.size <= 64) {
                val enclosing = local[parent] ?: break
                names += enclosing.text("name")
                parent = enclosing.text("parent")
            }
            val qualified = (listOf(packageName).filter(String::isNotBlank) + names.reversed()).joinToString(".")
            Symbol(path, definition.text("key"), definition.text("name"), qualified, definition, packageName)
        }
    }
    private val byName = symbols.groupBy { it.name }
    private val byQualified = symbols.groupBy { it.qualified }
    private val byPathKey = symbols.associateBy { it.path to it.key }
    private val topLevelByPackage = symbols.filter { it.definition.text("parent").isBlank() }.groupBy { it.packageName }
    private val byContainer = symbols.groupBy { it.qualified.substringBeforeLast('.', "") }
    private val importCache = mutableMapOf<String, List<Pair<JsonObject, Resolution>>>()

    fun applies(path: String) = path in jvmPaths
    fun qualified(path: String, key: String): String? = byPathKey[path to key]?.qualified

    fun imports(path: String): List<Pair<JsonObject, Resolution>> = importCache.getOrPut(path) {
        shards[path]?.objects("jvm_imports").orEmpty().map { imported ->
            val name = imported.text("name")
            val matches = if (imported["wildcard"] == JsonPrimitive(true)) {
                val prefix = name.removeSuffix(".*")
                (topLevelByPackage[prefix].orEmpty() + byContainer[prefix].orEmpty()).distinctBy { it.path to it.key }.filter { it.visible(path) }
            } else {
                byQualified[name].orEmpty().filter { it.visible(path) }
            }
            imported to Resolution(
                matches,
                if (imported.text("alias").isNotBlank()) {
                    "EXPLICIT_IMPORT_ALIAS"
                } else if (name.endsWith(".*")) {
                    "WILDCARD_IMPORT"
                } else {
                    "EXPLICIT_IMPORT"
                }
            )
        }
    }

    fun call(path: String, call: JsonObject): Resolution {
        val name = call.text("name")
        val named = byName[name].orEmpty().filter { it.visible(path) }
        val imported = imports(path)
        val explicit = imported.filter { (source, _) ->
            source["wildcard"] != JsonPrimitive(true) && source.text("alias").ifBlank { source.text("name").substringAfterLast('.') } == name
        }.flatMap { it.second.symbols }
        val wildcard = imported.filter { it.first["wildcard"] == JsonPrimitive(true) }.flatMap { it.second.symbols }.filter { it.name == name }
        val packageName = shards.getValue(path).text("package_name")
        val samePackage = named.filter { it.packageName == packageName && it.definition.text("parent").isBlank() }
        val ownerAncestors = ancestors(path, call.text("owner"))
        val local = named.filter { it.path == path && (it.definition.text("parent").isBlank() || it.definition.text("parent") in ownerAncestors || it.key in ownerAncestors) }
        if (call["qualified_receiver"] != JsonPrimitive(true)) {
            return when {
                local.isNotEmpty() -> Resolution(local, "LEXICAL_SCOPE")
                explicit.isNotEmpty() -> Resolution(explicit, if (imported.any { it.first.text("alias") == name }) "EXPLICIT_IMPORT_ALIAS" else "EXPLICIT_IMPORT")
                samePackage.isNotEmpty() -> Resolution(samePackage, "SAME_PACKAGE")
                wildcard.isNotEmpty() -> Resolution(wildcard, "WILDCARD_IMPORT")
                else -> Resolution(named.filter { it.notLocal() }, "NAME_ONLY", uncertainReceiver = true)
            }
        }
        val receiver = call.text("receiver")
        val receiverType = call.text("receiver_type")
        val receiverTypes = if (receiverType.isNotBlank()) typeNames(path, receiverType) else typeNames(path, receiver)
        val members = named.filter { candidate ->
            val parent = byPathKey[candidate.path to candidate.definition.text("parent")]
            parent != null &&
                parent.qualified in receiverTypes &&
                (receiverType.isNotBlank() || parent.definition.text("kind") == "object" || candidate.definition["static"] == JsonPrimitive(true))
        }
        if (members.isNotEmpty()) return Resolution(members, "EXPLICIT_RECEIVER_TYPE")
        if (receiver == "this") {
            val sameScope = local.filter { it.definition.text("parent") in ownerAncestors }
            if (sameScope.isNotEmpty()) return Resolution(sameScope, "LEXICAL_RECEIVER")
        }
        val qualified = byQualified["$receiver.$name"].orEmpty().filter { it.visible(path) && it.definition.text("parent").isBlank() }
        if (qualified.isNotEmpty()) return Resolution(qualified, "QUALIFIED_NAME")
        val extensions = (explicit + samePackage + wildcard).distinctBy { it.path to it.key }.filter { candidate ->
            val declared = candidate.definition.text("receiver_type")
            declared.isNotBlank() && (receiverType.isBlank() || typeNames(candidate.path, declared).intersect(receiverTypes).isNotEmpty())
        }
        if (extensions.isNotEmpty()) return Resolution(extensions, "EXTENSION_SCOPE", uncertainReceiver = receiverType.isBlank())
        // Known annotated receivers do not acquire unrelated same-spelled methods.
        return Resolution(if (receiverType.isBlank()) named.filter { it.notLocal() } else emptyList(), "NAME_ONLY", uncertainReceiver = true)
    }

    private fun typeNames(path: String, raw: String): Set<String> {
        val name = raw.trim().substringBefore('<').removeSuffix("?").removeSuffix("[]").trim()
        if (!name.matches(Regex("[A-Za-z_$][A-Za-z_0-9$]*(?:\\.[A-Za-z_$][A-Za-z_0-9$]*)*"))) return emptySet()
        if ('.' in name) return setOf(name)
        val exact = shards.getValue(path).objects("jvm_imports").filter {
            it["wildcard"] != JsonPrimitive(true) && it.text("alias").ifBlank { it.text("name").substringAfterLast('.') } == name
        }.map { it.text("name") }
        if (exact.isNotEmpty()) return exact.toSet()
        val packageName = shards.getValue(path).text("package_name")
        val local = listOf(packageName, name).filter(String::isNotBlank).joinToString(".")
        val visibleTypes = byQualified[local].orEmpty().filter { it.definition.text("kind") in types && it.visible(path) }
        if (visibleTypes.isNotEmpty()) return setOf(local)
        val wildcard = shards.getValue(path).objects("jvm_imports").filter { it["wildcard"] == JsonPrimitive(true) }.map { it.text("name").removeSuffix("*") + name }
        val indexed = wildcard.filter { candidate -> byQualified[candidate].orEmpty().any { it.definition.text("kind") in types } }
        if (indexed.isNotEmpty()) return indexed.toSet()
        // Built-in type spelling is useful for explicitly typed extensions, not a compiler proof.
        return setOf(if (name in setOf("String", "CharSequence", "Int", "Long", "Boolean", "Double", "Float", "Byte", "Short", "Char", "Any", "Unit", "List", "Set", "Map", "Collection", "Iterable")) "kotlin.$name" else local)
    }

    private fun ancestors(path: String, owner: String): Set<String> {
        val result = mutableSetOf<String>()
        var key = owner
        while (key.isNotBlank() && result.add(key) && result.size <= 64) key = definitions[path]?.get(key)?.text("parent").orEmpty()
        return result
    }

    private fun Symbol.notLocal(): Boolean {
        var parent = definition.text("parent")
        val seen = mutableSetOf<String>()
        while (parent.isNotBlank() && seen.add(parent) && seen.size <= 64) {
            val enclosing = definitions[path]?.get(parent) ?: return false
            if (enclosing.text("kind") !in types) return false
            parent = enclosing.text("parent")
        }
        return parent.isBlank()
    }

    private fun Symbol.visible(from: String): Boolean {
        if (path == from) return true
        if (!notLocal() || definition["private"] == JsonPrimitive(true)) return false
        return ancestors(path, definition.text("parent")).none { definitions[path]?.get(it)?.get("private") == JsonPrimitive(true) }
    }
    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
}
