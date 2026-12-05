package dev.chungjungsoo.gptmobile.data.github

import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Stable preparation order; inventory membership and immutable blob reuse are unchanged. */
internal object RepositorySourcePriority {
    const val VERSION = 7
    const val MAX_FOCUSED_PATHS = 256
    const val BOUNDED_SAMPLE = "BOUNDED_SOURCE_SAMPLE"
    const val SAMPLE_FILES = 4

    fun ordered(entries: List<JsonObject>, focusedPaths: Collection<String> = emptyList()): List<JsonObject> {
        val paths = if (focusedPaths.isEmpty()) emptyList() else entries.map { it.path() }
        val focused = resolve(paths, focusedPaths).toSet()
        val related = companions(paths, focused).toSet()
        // Exact task/PR paths precede general architecture entries. The
        // priority version protects persisted frontiers when this order changes.
        return entries.sortedWith(
            compareByDescending<JsonObject> { it.path() in focused }
                .thenByDescending { it.path() in related }
                .thenBy { tier(it.path(), focused) }
                .thenBy { it.path().lowercase(Locale.ROOT) }
                .thenBy { it.path() }
        )
    }

    fun focused(paths: Collection<String>): List<String> = paths.asSequence().filter { path ->
        path.isNotBlank() &&
            path.length <= 2048 &&
            !path.startsWith('/') &&
            '\\' !in path &&
            path.none { it.isISOControl() } &&
            path.split('/').none { it.isBlank() || it in setOf(".", "..", ".git") }
    }.distinct().take(MAX_FOCUSED_PATHS).sorted().toList()

    fun requestPaths(request: String): List<String> {
        val bounded = request.take(16_000)
        val paths = Regex("""[\w.-]+(?:/[\w.-]+)+""").findAll(bounded).map { it.value.removePrefix("./") }
        val files = Regex("""\b[\w$.-]+\.(?:kt|kts|java|py|js|jsx|ts|tsx|rs|go|cpp|h|swift)\b""").findAll(bounded).map { it.value }
        val frames = Regex("""\b([\w$]+(?:\.[\w$]+)+)\.[\w$<>]+\(([\w$.-]+\.(?:kt|java))(?::\d+)?\)""").findAll(bounded).map {
            it.groupValues[1].substringBeforeLast('.').replace('.', '/') + "/" + it.groupValues[2]
        }
        return focused((paths + frames + files).toList())
    }

    /** Stack filenames and package suffixes are candidates only when this tree resolves them uniquely. */
    fun resolve(paths: Collection<String>, requested: Collection<String>, treeComplete: Boolean = true): List<String> {
        if (requested.isEmpty()) return emptyList()
        val inventory = paths.toSet()
        val result = linkedSetOf<String>()
        for (hint in focused(requested)) {
            if (hint in inventory) {
                result += hint
            } else if (treeComplete) {
                val suffix = "/$hint"
                inventory.asSequence().filter { it.endsWith(suffix) }.take(2).toList().singleOrNull()?.let(result::add)
            }
        }
        return focused(result)
    }

    /** Reuse the existing lexical companion matcher; these paths never imply executed tests. */
    fun companions(paths: Collection<String>, focused: Collection<String>): List<String> {
        if (focused.isEmpty()) return emptyList()
        val candidates = paths.filter { tier(it) < 5 && PhoneRepositorySourceIndex.supports(it) }.sorted().groupBy(GitHubSearchContext::relatedStem)
        return focused(
            focused.flatMap { path ->
                val module = path.substringBefore("/src/", "")
                val sameModule = candidates[GitHubSearchContext.relatedStem(path)].orEmpty().filter { module.isEmpty() || it.substringBefore("/src/", "") == module }
                GitHubSearchContext.related(path, sameModule).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            }.filter { it !in focused }
        )
    }

    fun pullRequestPaths(context: GitHubConversationContext, packet: JsonObject?): List<String> {
        if (packet?.get("expected_head") != JsonPrimitive(context.commitSha)) return emptyList()
        val head = (packet["pull_request"] as? JsonObject)?.get("head") as? JsonObject ?: return emptyList()
        val repository = (head["repo"] as? JsonObject)?.get("full_name") as? JsonPrimitive ?: return emptyList()
        if (!repository.content.equals(context.repository.fullName, true)) return emptyList()
        return focused((packet["files"] as? JsonArray).orEmpty().mapNotNull { ((it as? JsonObject)?.get("filename") as? JsonPrimitive)?.contentOrNull })
    }

    data class Selection(val paths: List<String>, val identity: String)

    suspend fun selection(store: GitHubRepositoryStateStore, identity: String, owner: String, repo: String, revision: String): Selection {
        val record = store.read("$identity:${owner.lowercase()}/${repo.lowercase()}", "phone-map-priority:$revision")
        val paths = (record?.get("paths") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.let(::focused)
        return Selection(paths, GitHubRepositoryStateStore.digest(JsonArray(paths.map(::JsonPrimitive)).toString() + record?.get("generation")))
    }

    suspend fun hints(store: GitHubRepositoryStateStore, identity: String, owner: String, repo: String, revision: String): List<String> = selection(store, identity, owner, repo, revision).paths

    suspend fun prioritize(store: GitHubRepositoryStateStore, identity: String, context: GitHubConversationContext, paths: Collection<String>, restart: Boolean = false): Boolean {
        val admitted = focused(paths)
        if (admitted.isEmpty()) return false
        var changed = false
        store.update("$identity:${context.owner.lowercase()}/${context.repo.lowercase()}", "phone-map-priority:${context.commitSha}") { previous ->
            val retained = (previous?.get("paths") as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
            val next = focused(admitted + retained)
            changed = next != retained || restart
            if (!changed && previous != null) {
                previous
            } else {
                buildJsonObject {
                    put("paths", JsonArray(next.map(::JsonPrimitive)))
                    put("generation", UUID.randomUUID().toString())
                }
            }
        }
        return changed
    }

    fun sample(entries: List<JsonObject>): List<String> = ordered(entries)
        .asSequence()
        .filter { PhoneRepositorySourceIndex.supports(it.path()) && it["mode"] !in setOf(JsonPrimitive("120000"), JsonPrimitive("160000")) }
        .map { it.path() }
        .take(SAMPLE_FILES)
        .toList()

    fun tier(path: String, focusedPaths: Set<String> = emptySet()): Int {
        if (path in focusedPaths) return 1
        val parts = path.lowercase(Locale.ROOT).split('/')
        val name = parts.last()
        // Vendored/generated source is still discoverable and explicitly readable.
        // Its size and alphabetical position must not delay the app's own source.
        if (generatedOrVendored(path)) return 5
        // Establish architecture/build entry points before broad source parsing.
        // This is a preparation order, never evidence that a build was executed.
        if (name in setOf("readme", "readme.md", "agents.md", "build.gradle", "build.gradle.kts", "settings.gradle", "settings.gradle.kts", "package.json", "pyproject.toml", "cargo.toml", "go.mod", "cmakelists.txt", "androidmanifest.xml", "mainactivity.kt", "mainactivity.java", "mainapplication.kt", "mainapplication.java", "application.kt", "application.java", "main.java", "app.tsx", "main.py", "main.kt", "feature-map.json", "feature-map.source.json", "repository-index.json")) return 1
        if (PhoneRepositorySourceIndex.supports(path) && (parts.any { it == "di" || it == "injection" } || name.endsWith("module.kt") || name.endsWith("module.java"))) return 1
        val test = parts.any { it in setOf("test", "tests", "androidtest", "jvmtest", "commontest", "testfixtures") } ||
            name.endsWith("test.kt") ||
            name.endsWith("test.java") ||
            name.startsWith("test_")
        if (test) return 3
        if (parts.any { it in setOf("docs", "doc", "documentation", ".github") }) return 3
        if (PhoneRepositorySourceIndex.supports(path)) return 2
        if (name == "agents.md" ||
            name == "readme.md" ||
            parts.any { it in setOf(".github", "gradle") } ||
            name.substringAfterLast('.') in setOf("kts", "gradle", "toml", "properties", "yaml", "yml", "xml")
        ) {
            return 3
        }
        if (name.endsWith(".md")) return 3
        return 4
    }

    fun generatedOrVendored(path: String): Boolean {
        val parts = path.lowercase(Locale.ROOT).split('/')
        val name = parts.last()
        return parts.any { it in setOf("vendor", "vendors", "third_party", "third-party", "node_modules", "generated", "dist", "mathjax") } ||
            name in setOf("appauditsourceinventory.kt", "app-code-inventory.json") ||
            name.endsWith(".min.js") ||
            name.endsWith(".min.css")
    }

    private fun JsonObject.path() = (get("path") as? JsonPrimitive)?.contentOrNull.orEmpty()
}
