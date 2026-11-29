package dev.chungjungsoo.gptmobile.data.github

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneGraphQueryResolutionTest {
    private val context = GitHubTaskSnapshot("account", "connection", "chat", "task", "owner", "repo", "main", "a".repeat(40), "b".repeat(40))

    @Test fun queryDefaultsToIndexedVisibleSourceWithoutChangingInventoryCoverage() {
        val source = mapOf("src/Indexed.kt" to "class Indexed {}", ".internal/Hidden.kt" to "class Hidden {}")
        val paths = source.keys + setOf("src/Unindexed.kt", ".github/workflows/test.yml", ".editorconfig")
        val result = graph(source, paths)
        assertEquals(setOf("src/Indexed.kt"), result.objects("nodes").map { it.text("path") }.toSet())
        assertEquals(JsonPrimitive(true), result["indexed_only"])
        assertEquals(JsonPrimitive(false), result["include_dotfiles"])
        assertEquals(JsonPrimitive(false), result.getValue("graph").jsonObject["coverage_complete"])
        val expanded = graph(
            source,
            paths,
            buildJsonObject {
                put("indexed_only", false)
                put("include_dotfiles", true)
            }
        )
        assertTrue(expanded.objects("nodes").map { it.text("path") }.containsAll(paths))
        val architecture = graph(source, paths, buildJsonObject { put("action", "architecture") })
        assertTrue(architecture.objects("nodes").any { it.text("path") == ".editorconfig" })
    }

    @Test fun equalRelevanceUsesObservedEdgeDegreeBeforeStablePathOrder() {
        val source = mapOf(
            "A.kt" to "package one\nfun shared() {}",
            "Z.kt" to "package two\nfun shared() {}",
            "Calls.kt" to "package use\nimport two.shared\nfun first() { shared() }\nfun second() { shared() }"
        )
        val result = graph(source, args = buildJsonObject { put("query", "shared") })
        assertEquals(listOf("Z.kt", "A.kt"), result.objects("nodes").map { it.text("path") })
        assertTrue(result.objects("nodes").all { it["relevance_score"] == JsonPrimitive(100) })
        assertTrue(result.objects("nodes").first().text("edge_degree").toInt() > result.objects("nodes").last().text("edge_degree").toInt())
    }

    @Test fun compactProjectionAndEdgeContinuationsDoNotLoseOrRepeatMatchesOrRelationships() {
        val code = "fun needle() {\n" + (1..100).joinToString("\n") { "leaf$it()" } + "\n}\n" + (1..100).joinToString("\n") { "fun leaf$it() {}" }
        val source = mapOf("Calls.kt" to code)
        val initial = buildJsonObject {
            put("query", "needle")
            put("budget_bytes", 4096)
            put("fields", JsonArray(listOf("path", "kind", "edges").map(::JsonPrimitive)))
        }
        val nodes = mutableListOf<String>()
        val edges = mutableListOf<JsonObject>()
        val cursors = mutableSetOf<String>()
        var cursor = ""
        var pages = 0
        do {
            val args = JsonObject(initial + if (cursor.isBlank()) emptyMap() else mapOf("result_cursor" to JsonPrimitive(cursor)))
            val page = graph(source, args = args)
            assertTrue(page.toString().encodeToByteArray().size <= 4096)
            page.objects("nodes").forEach {
                assertEquals(setOf("id", "path", "kind"), it.keys)
                nodes += it.text("id")
            }
            edges += page.objects("edges")
            cursor = page.text("next_cursor")
            assertEquals(cursor.isNotBlank(), page["has_more"] == JsonPrimitive(true))
            if (cursor.isNotBlank()) assertTrue(cursors.add(cursor))
            assertTrue(++pages < 150)
        } while (cursor.isNotBlank())
        assertEquals(1, nodes.size)
        assertEquals(101, edges.size) // One declaration and one hundred call observations.
        assertEquals(edges.size, edges.toSet().size)
        assertTrue(pages > 1)
    }

    @Test fun queryCursorBindsFiltersAndFieldsWhileByteAllowanceMayShrink() {
        val source = mapOf("Calls.kt" to (1..20).joinToString("\n") { "fun match$it() {}" })
        val args = buildJsonObject {
            put("query", "match")
            put("page_size", 1)
            put("budget_bytes", 8000)
        }
        val cursor = graph(source, args = args).text("next_cursor")
        assertTrue(cursor.isNotBlank())
        val continued = JsonObject(args + mapOf("result_cursor" to JsonPrimitive(cursor), "budget_bytes" to JsonPrimitive(4096), "remaining_tool_bytes" to JsonPrimitive(4096)))
        assertEquals(JsonPrimitive(1), graph(source, args = continued)["result_offset"])
        for (change in listOf(mapOf("indexed_only" to JsonPrimitive(false)), mapOf("include_dotfiles" to JsonPrimitive(true)), mapOf("fields" to JsonArray(listOf(JsonPrimitive("path")))))) {
            val failure = runCatching { graph(source, args = JsonObject(continued + change)) }.exceptionOrNull()
            assertEquals("PHONE_GRAPH_CURSOR_CHANGED", (failure as GatewayGraphResultException).code)
        }
    }

    @Test fun packageTopLevelAliasAndTypedExtensionDoNotDependOnFileNames() {
        val source = mapOf(
            "arbitrary/Utilities.kt" to "package lib.tools\n/** Format a user label. */\nfun String.label() {}\nfun actual() {}",
            "Caller.kt" to "package app\nimport lib.tools.actual as loaded\nimport lib.tools.label\nfun caller(value: String) { loaded(); value.label() }"
        )
        val result = graph(source, args = buildJsonObject { put("action", "architecture") })
        val calls = result.objects("edges").filter { it.text("relation") == "call_candidate" }
        assertEquals(setOf("EXPLICIT_IMPORT_ALIAS", "EXTENSION_SCOPE"), calls.map { it.text("name_resolution") }.toSet())
        assertTrue(calls.all { it["ambiguous"] == JsonPrimitive(false) && it["compiler_resolved"] == JsonPrimitive(false) })
        assertEquals(2, result.objects("edges").count { it.text("relation") == "import_candidate" })
        val extension = result.objects("nodes").single { it.text("name") == "label" }
        assertEquals("lib.tools.label", extension.text("qualified"))
        assertEquals("Format a user label.", extension.text("documentation"))
        assertEquals(JsonPrimitive(0), result.getValue("graph").jsonObject["unresolved_references"])
    }

    @Test fun samePackageAndJavaStaticImportsRetainCandidateConfidence() {
        val source = mapOf(
            "any/Helpers.kt" to "package same\nfun work() {}",
            "Other.kt" to "package same\nfun caller() { work() }",
            "strange/Utilities.java" to "package library;\npublic class Operations {\n public static void run() {}\n}",
            "Use.java" to "package app;\nimport static library.Operations.run;\npublic class Use {\n public void caller() { run(); }\n}"
        )
        val result = graph(source, args = buildJsonObject { put("action", "architecture") })
        val calls = result.objects("edges").filter { it.text("relation") == "call_candidate" }
        assertEquals(setOf("SAME_PACKAGE", "EXPLICIT_IMPORT"), calls.map { it.text("name_resolution") }.toSet())
        assertTrue(calls.all { it["confidence"] == JsonPrimitive("candidate") && it["compiler_resolved"] == JsonPrimitive(false) })
    }

    @Test fun incompatibleTypedExtensionAndPrivateOrNestedDeclarationsStayUnresolved() {
        val source = mapOf(
            "Util.kt" to "package library\nfun String.extension() {}\nprivate fun secret() {}\nfun outer() { fun nested() {} }",
            "Use.kt" to "package app\nimport library.extension\nimport library.secret\nfun caller(value: Int) { value.extension(); secret(); nested() }"
        )
        val result = graph(source, args = buildJsonObject { put("action", "architecture") })
        assertFalse(result.objects("edges").any { it.text("relation") == "call_candidate" })
        assertTrue(result.getValue("graph").jsonObject.text("unresolved_references").toInt() >= 3)
    }

    @Test fun commentsAndStringsCannotInventPackageImportsOrReceiverTypesAndDocumentationIsBounded() {
        val source = "/* package fake; import fake.Other */\npackage real\n/** " + "description ".repeat(500) + "*/\nfun call(value: String) {\n val quoted = \"import fake.Value\"\n value.work()\n}\n"
        val shard = PhoneRepositoryGraph.sourceIndex("Source.kt", source)
        assertEquals("real", shard.text("package_name"))
        assertTrue(shard.objects("jvm_imports").isEmpty())
        assertEquals("String", shard.objects("calls").single().text("receiver_type"))
        assertTrue(shard.text("documentation").length <= 1200)
        assertTrue(shard.objects("definitions").all { it.text("documentation").length <= 320 })
    }

    private fun graph(source: Map<String, String>, paths: Set<String> = source.keys, args: JsonObject = buildJsonObject {}): JsonObject {
        val tree = buildJsonObject {
            put(
                "tree",
                JsonArray(
                    paths.map { path ->
                        buildJsonObject {
                            put("path", path)
                            put("type", "blob")
                            put("sha", "c".repeat(40))
                        }
                    }
                )
            )
            put("truncated", false)
        }
        val cache = source.mapValues { (_, text) ->
            buildJsonObject {
                put("sha", "c".repeat(40))
                put("content", text)
            }
        }
        return PhoneRepositoryGraph.execute(context, tree, cache, buildJsonObject { put("complete", true) }, JsonObject(mapOf("action" to JsonPrimitive("query")) + args))
    }

    private fun JsonObject.text(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
    private fun JsonObject.objects(key: String) = (get(key) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
}
