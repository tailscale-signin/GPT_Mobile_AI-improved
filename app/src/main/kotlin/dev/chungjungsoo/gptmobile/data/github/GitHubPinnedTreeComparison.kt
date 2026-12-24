package dev.chungjungsoo.gptmobile.data.github

import dev.chungjungsoo.gptmobile.data.agent.ReplayJsonBytes
import java.io.IOException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** A direct comparison of immutable Git trees. A PR merge base or commit
 * ancestry cannot substitute for either requested endpoint. */
internal object GitHubPinnedTreeComparison {
    private const val MAX_PATHS = 20_000
    private const val MAX_PAIRS = 4
    private const val RECENT_FILES = 20
    private const val MAX_STATE_BYTES = 4 * 1024 * 1024
    private val objectId = Regex("[a-fA-F0-9]{40}|[a-fA-F0-9]{64}")

    data class Checkpoints(
        val scope: String,
        val load: suspend (String) -> JsonObject?,
        val save: suspend (String, JsonObject) -> Unit,
        val checkAuthority: suspend () -> Unit
    )

    /** [recent] holds the last confirmed changes of an unfinished walk, in the order the walk found them. */
    data class Inventory(val files: List<JsonObject>, val progress: JsonObject, val recent: List<JsonObject> = emptyList()) {
        val complete: Boolean get() = progress["status"] == JsonPrimitive("COMPLETE")
    }

    private fun JsonObject.text(field: String) = (get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
    private fun String.validName() = isNotBlank() && this != ".." && this != "." && none { it == '/' || it == '\\' || it.isISOControl() }
    private fun directory(path: String, before: String, after: String) = buildJsonObject {
        put("path", path)
        put("before", before)
        put("after", after)
    }

    private fun treeId(node: JsonObject?) = node?.takeIf { it.text("type") == "tree" }?.text("sha").orEmpty()

    fun changedFile(path: String, before: JsonObject?, after: JsonObject?) = buildJsonObject {
        put("filename", path)
        put(
            "status",
            if (before == null) {
                "added"
            } else if (after == null) {
                "removed"
            } else {
                "modified"
            }
        )
        put("sha", after?.get("sha") ?: JsonNull)
        put("previous_sha", before?.get("sha") ?: JsonNull)
        for (field in listOf("type", "mode")) {
            after?.get(field)?.let { put(field, it) }
            before?.get(field)?.let { put("previous_$field", it) }
        }
    }

    private class Incomplete(val reason: String) : Exception()

    private fun validNode(child: JsonObject, hashLength: Int): Boolean {
        val id = child.text("sha")
        if (id.length != hashLength || !objectId.matches(id)) return false
        return when (child.text("type")) {
            "blob" -> child.text("mode") in setOf("100644", "100755", "120000")
            "tree" -> child.text("mode") == "040000"
            "commit" -> child.text("mode") == "160000"
            else -> false
        }
    }

    fun completeRecursive(tree: JsonObject, sha: String): Boolean {
        if (tree["truncated"] != JsonPrimitive(false) || tree.text("tree_sha") != sha) return false
        val paths = mutableSetOf<String>()
        val rows = tree["tree"] as? JsonArray ?: return false
        return rows.size <= MAX_PATHS &&
            rows.all { row ->
                val item = row as? JsonObject ?: return@all false
                val path = item.text("path")
                path.length <= 4096 && path.split('/').all { it.validName() } && paths.add(path) && validNode(item, sha.length)
            }
    }

    private suspend fun children(sha: String, fetch: suspend (String) -> JsonElement): Map<String, JsonObject> {
        if (sha.isEmpty()) return emptyMap()
        require(objectId.matches(sha))
        val listing = GitHubRepositoryIndex.checkedPinnedTree(fetch(sha), sha)
        if (listing.text("sha").isEmpty() || listing["truncated"] != JsonPrimitive(false)) throw Incomplete("DIRECTORY_INCOMPLETE")
        val entries = listing["tree"] as JsonArray
        if (entries.size > MAX_PATHS) throw Incomplete("DIRECTORY_CAPACITY_REACHED")
        val result = mutableMapOf<String, JsonObject>()
        for (row in entries) {
            val child = row as? JsonObject ?: throw Incomplete("INVALID_DIRECTORY_ENTRY")
            val name = child.text("path")
            if (!name.validName() || name.length > 4096 || !validNode(child, sha.length) || name in result) throw Incomplete("INVALID_DIRECTORY_ENTRY")
            result[name] = child
        }
        return result
    }

    /** Null lets the caller use its complete recursive inventories. Otherwise
     * descend only changed directories, resuming before another recursive GET. */
    suspend fun collect(
        checkpoints: Checkpoints,
        repository: String,
        base: String,
        head: String,
        baseTree: String,
        headTree: String,
        recursiveComplete: suspend () -> Boolean,
        fetch: suspend (String) -> JsonElement
    ): Inventory? {
        require(listOf(base, head, baseTree, headTree).all { objectId.matches(it) && it.length == base.length })
        val key = GitHubRepositoryStateStore.digest("tree-pair-v1|${checkpoints.scope}|$repository|$base|$head|$baseTree|$headTree")
        return GitHubReviewInventory.withCollectionLock(key) {
            checkpoints.checkAuthority()
            val saved = checkpoints.load(key)
            val body = saved?.get("body") as? JsonObject
            val state = body?.takeIf { it.text("scope") == key && saved["digest"] == JsonPrimitive(GitHubRepositoryStateStore.digest(it.toString())) }
            if (state == null && baseTree != headTree) {
                try {
                    if (recursiveComplete()) return@withCollectionLock null
                } catch (_: GitHubResponseTooLarge) {
                    // The oversized response contributes no rows and proves no absence.
                }
            }
            val queue = ArrayDeque<JsonObject>()
            val files = mutableListOf<JsonObject>()
            var compared = 0
            var reason = ""
            if (state != null) {
                compared = requireNotNull((state["compared"] as? JsonPrimitive)?.intOrNull)
                reason = state.text("reason")
                (state["pending"] as JsonArray).forEach { queue.addLast(it as JsonObject) }
                (state["files"] as JsonArray).forEach { files.add(it as JsonObject) }
            } else if (baseTree != headTree) {
                queue.add(directory("", baseTree, headTree))
            }
            val initialCount = compared
            var interrupted: Exception? = null
            // Keep each directory atomic. A missing or truncated listing can
            // never turn an unknown sibling into an addition or deletion.
            while (queue.isNotEmpty() && reason.isEmpty() && compared - initialCount < MAX_PAIRS) {
                currentCoroutineContext().ensureActive()
                checkpoints.checkAuthority()
                val next = queue.first()
                try {
                    val before = children(next.text("before"), fetch)
                    val after = children(next.text("after"), fetch)
                    val pending = mutableListOf<JsonObject>()
                    val changes = mutableListOf<JsonObject>()
                    val prefix = next.text("path").let { if (it.isEmpty()) "" else "$it/" }
                    for (name in (before.keys + after.keys).sorted()) {
                        val a = before[name]
                        val b = after[name]
                        if (a != null && b != null && a["sha"] == b["sha"] && a["mode"] == b["mode"]) continue
                        val path = prefix + name
                        if (path.length > 4096) throw Incomplete("PATH_LENGTH_EXCEEDED")
                        val left = treeId(a)
                        val right = treeId(b)
                        if (left != right) pending += directory(path, left, right)
                        val oldFile = a?.takeIf { left.isEmpty() }
                        val newFile = b?.takeIf { right.isEmpty() }
                        if (oldFile != null || newFile != null) changes += changedFile(path, oldFile, newFile)
                        if (compared + files.size + queue.size + changes.size + pending.size > MAX_PATHS) throw Incomplete("TREE_CAPACITY_REACHED")
                    }
                    val projected = JsonArray(files + changes + queue.drop(1) + pending)
                    if (ReplayJsonBytes.countUpTo(projected, MAX_STATE_BYTES) > MAX_STATE_BYTES) throw Incomplete("TREE_CHECKPOINT_LIMIT")
                    queue.removeFirst()
                    queue.addAll(pending)
                    files.addAll(changes)
                    compared++
                } catch (blocked: Incomplete) {
                    reason = blocked.reason
                } catch (_: GitHubResponseTooLarge) {
                    reason = "GITHUB_RESPONSE_TOO_LARGE"
                } catch (failure: Exception) {
                    if (compared == initialCount || failure !is IOException && failure !is GitHubReadRequestBudgetExceeded) throw failure
                    // Preserve completed pairs before propagating the transport
                    // or budget failure. The interrupted pair stays first in the
                    // queue and contributes no partial rows or coverage.
                    currentCoroutineContext().ensureActive()
                    interrupted = failure
                    break
                }
            }
            checkpoints.checkAuthority()
            if (state == null || compared != initialCount || reason != state.text("reason")) {
                val updated = buildJsonObject {
                    put("scope", key)
                    put("compared", compared)
                    put("pending", JsonArray(queue.toList()))
                    put("files", JsonArray(files))
                    if (reason.isNotEmpty()) put("reason", reason)
                }
                checkpoints.save(
                    key,
                    buildJsonObject {
                        put("body", updated)
                        put("digest", GitHubRepositoryStateStore.digest(updated.toString()))
                    }
                )
            }
            checkpoints.checkAuthority()
            interrupted?.let { throw it }
            Inventory(
                files.sortedBy { it.text("filename") },
                buildJsonObject {
                    put(
                        "status",
                        if (reason.isNotEmpty()) {
                            "BLOCKED"
                        } else if (queue.isEmpty()) {
                            "COMPLETE"
                        } else {
                            "IN_PROGRESS"
                        }
                    )
                    put("directories_compared", compared)
                    put("pending_directories", queue.size)
                    if (reason.isNotEmpty()) put("reason", reason)
                },
                files.takeLast(RECENT_FILES)
            )
        }
    }
}
