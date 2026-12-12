package dev.chungjungsoo.gptmobile.data.github

import java.net.URLEncoder
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull

/** The transport implements only authenticated, bounded reads on the selected GitHub origin. */
internal interface GitHubProgressSource {
    suspend fun request(path: String): String
    suspend fun file(owner: String, repo: String, path: String, revision: String): String
}

internal class GitHubProgressSourceFailure(val status: Int, val retryAtEpochMs: Long? = null) : IllegalStateException("Progress source is unavailable")
internal class GitHubProgressRevisionMoved : IllegalStateException("The inspected revision changed")

internal data class GitHubProgressTarget(
    val owner: String,
    val repo: String,
    val ref: String,
    val headSha: String,
    val pullRequest: GitHubProgressPullRequest?,
    val notes: List<String> = emptyList()
) {
    val repository: String get() = "$owner/$repo"
    val sourceRepository: String get() = pullRequest?.headRepository ?: repository
    val historyKey: String get() = "progress-v1:${pullRequest?.number ?: "branch"}:$sourceRepository:$ref"
}

/** Resolve mutable metadata once, then read all report content from that immutable head. */
internal class GitHubProgressLoader(private val source: GitHubProgressSource) {
    suspend fun resolve(owner: String, repo: String, ref: String): GitHubProgressTarget {
        val root = root(owner, repo)
        require(ref.isNotBlank() && ref.length <= 512)
        val matching = array("$root/pulls?state=all&head=${segment("$owner:$ref")}&sort=updated&direction=desc&per_page=1")
            .firstOrNull { it.obj("head")?.string("ref") == ref && it.obj("head")?.obj("repo")?.string("full_name")?.equals("$owner/$repo", true) == true }
        val latest = matching ?: array("$root/pulls?state=open&sort=updated&direction=desc&per_page=1").firstOrNull()
        if (latest != null) {
            val number = latest.number("number")?.takeIf { it > 0 } ?: error("Missing pull request identity")
            val pull = readPull(owner, repo, number)
            return GitHubProgressTarget(
                owner,
                repo,
                pull.headRef,
                pull.headSha,
                pull,
                if (matching == null) listOf("Showing the latest open pull request. Its branch is ${pull.headRef}; the selected workspace branch is $ref.") else emptyList()
            )
        }
        val sha = objectAt("$root/commits/${segment(ref)}").string("sha")
        require(validSha(sha))
        return GitHubProgressTarget(owner, repo, ref, sha, null, listOf("No open pull request was found. Showing the selected branch."))
    }

    suspend fun load(target: GitHubProgressTarget, retained: GitHubRepositoryProgressSnapshot? = null, now: () -> Long = System::currentTimeMillis): GitHubRepositoryProgressSnapshot = coroutineScope {
        val started = System.nanoTime()
        val sameHead = retained?.takeIf {
            it.repository.equals(target.repository, true) &&
                it.ref == target.ref &&
                it.headSha == target.headSha &&
                it.pullRequest?.number == target.pullRequest?.number &&
                it.pullRequest?.headRepository == target.pullRequest?.headRepository
        }
        if (sameHead != null) {
            // PR metadata can remain readable after Contents access is removed,
            // especially for forks. Revalidate that permission before cache reuse.
            val sourceCommit = objectAt("${sourceRoot(target)}/git/commits/${target.headSha}")
            if (sourceCommit.string("sha") != target.headSha) throw GitHubProgressSourceFailure(404)
        }
        val notes = target.notes.toMutableList()
        // Each independent read owns its notes, so concurrent fetches never share mutation.
        val architectureRead = async { architecture(target, sameHead) }
        val ciRead = async { optional("Current-head workflow results", { ci(target) }) }
        val commitsRead = async { changes(target, retained, sameHead) }
        val architecture = architectureRead.await()
        val ci = ciRead.await()
        val commits = commitsRead.await()
        notes += architecture.second
        notes += ci.second
        notes += commits.second
        val benchmarkRead = benchmarks(target, architecture.first, sameHead)
        notes += benchmarkRead.second
        // Do not publish a report that silently combines different branch revisions.
        val pull = target.pullRequest?.let {
            readPull(target.owner, target.repo, it.number).also { current ->
                if (current.headSha != target.headSha || current.headRef != target.ref || current.headRepository != target.sourceRepository) throw GitHubProgressRevisionMoved()
            }
        }
        if (pull == null) {
            val sha = objectAt("${root(target.owner, target.repo)}/commits/${segment(target.ref)}").string("sha")
            if (sha != target.headSha) throw GitHubProgressRevisionMoved()
        }
        GitHubRepositoryProgressSnapshot(
            repository = target.repository,
            ref = target.ref,
            headSha = target.headSha,
            checkedAt = now(),
            elapsedMs = (System.nanoTime() - started) / 1_000_000,
            pullRequest = pull,
            architecture = architecture.first,
            ci = ci.first,
            commits = commits.first.orEmpty(),
            benchmarks = benchmarkRead.first,
            notes = notes.distinct()
        )
    }

    private suspend fun readPull(owner: String, repo: String, number: Long): GitHubProgressPullRequest {
        val payload = objectAt("${root(owner, repo)}/pulls/$number")
        require(payload.number("number") == number)
        require(payload.obj("base")?.obj("repo")?.string("full_name")?.equals("$owner/$repo", true) == true)
        return GitHubProgressParser.pullRequest(payload).also { pull ->
            require(validSha(pull.headSha) && pull.headRef.isNotBlank())
            val parts = pull.headRepository.split('/')
            require(parts.size == 2)
            root(parts[0], parts[1])
        }
    }

    private suspend fun architecture(target: GitHubProgressTarget, retained: GitHubRepositoryProgressSnapshot?): Pair<GitHubProgressArchitecture?, List<String>> {
        retained?.architecture?.let { return it to emptyList() }
        return optional("Architecture ledger", {
            GitHubProgressParser.architecture(readFile(target, LEDGER_PATH))
        }, "This repository has no readable architecture ledger at the inspected revision. Repository and CI status remain available.")
    }

    private suspend fun ci(target: GitHubProgressTarget): GitHubProgressCi {
        val rows = mutableListOf<JsonObject>()
        val ids = mutableSetOf<String>()
        var expected: Int? = null
        var stable = true
        var complete = false
        for (page in 1..MAX_WORKFLOW_PAGES) {
            val payload = objectAt("${root(target.owner, target.repo)}/actions/runs?head_sha=${target.headSha}&per_page=100&page=$page")
            val total = payload.int("total_count")?.takeIf { it >= 0 }
            if (page == 1) {
                expected = total
            } else if (total != expected) {
                stable = false
            }
            val batch = (payload["workflow_runs"] as? JsonArray)?.map { it as? JsonObject ?: error("Malformed workflow row") } ?: error("Missing workflow inventory")
            require(batch.size <= 100)
            for (run in batch) {
                val id = run.string("id")
                if (id.isBlank() || !ids.add(id) || run.string("head_sha") != target.headSha) stable = false
                rows += run
            }
            if (batch.size < 100 || expected != null && rows.size >= expected) {
                complete = stable && expected != null && rows.size == expected
                break
            }
        }
        return GitHubProgressParser.ci(rows, target.headSha, complete, expected)
    }

    private suspend fun changes(target: GitHubProgressTarget, retained: GitHubRepositoryProgressSnapshot?, sameHead: GitHubRepositoryProgressSnapshot?): Pair<List<GitHubProgressCommit>?, List<String>> {
        if (sameHead != null && sameHead.commits.isNotEmpty()) {
            return sameHead.commits to sameHead.notes.filter { it.startsWith("Commit list:") }
        }
        val comparable = retained?.takeIf {
            it.repository.equals(target.repository, true) &&
                it.ref == target.ref &&
                it.pullRequest?.number == target.pullRequest?.number &&
                it.pullRequest?.headRepository == target.pullRequest?.headRepository &&
                validSha(it.headSha) &&
                it.headSha != target.headSha
        }
        var comparisonStatus: String? = null
        var comparisonTotal: Int? = null
        return optional("Commit changes", {
            if (comparable != null) {
                val root = sourceRoot(target)
                val result = objectAt("$root/compare/${comparable.headSha}...${target.headSha}?per_page=100&page=1")
                comparisonStatus = result.string("status")
                comparisonTotal = result.int("total_commits")?.takeIf { it >= 0 }
                val rows = (result["commits"] as? JsonArray)?.map { it as? JsonObject ?: error("Malformed commit") } ?: error("Missing comparison")
                GitHubProgressParser.commits(rows)
            } else {
                GitHubProgressParser.commits(array("${sourceRoot(target)}/commits?sha=${target.headSha}&per_page=8"))
            }
        }).let { (commits, errors) ->
            val label = when {
                commits == null -> emptyList()
                comparable == null -> listOf("Commit list: recent commits at the inspected revision; a previous observed revision is not available.")
                comparisonStatus == "diverged" -> listOf("Commit list: branch history diverged from ${comparable.headSha.take(12)}. These are loaded commits on the current side of the comparison; they are not a net count of added work.")
                comparisonStatus == "behind" -> listOf("Commit list: the branch moved behind observed revision ${comparable.headSha.take(12)}. Open the comparison to inspect the removed history.")
                comparisonStatus == "identical" -> listOf("Commit list: the compared revisions have identical commit history.")
                comparisonStatus != "ahead" -> listOf("Commit list: available comparison records; the relationship to the previous revision was not returned.")
                comparisonTotal == null || comparisonTotal!! > commits.size -> listOf("Commit list: ${commits.size} of ${comparisonTotal?.toString() ?: "an unknown number of"} comparison commits loaded. Open the comparison for the full change history.")
                else -> listOf("Commit list: changes since observed revision ${comparable.headSha.take(12)}.")
            }
            commits to (errors + label)
        }
    }

    private suspend fun benchmarks(target: GitHubProgressTarget, architecture: GitHubProgressArchitecture?, retained: GitHubRepositoryProgressSnapshot?): Pair<List<GitHubProgressBenchmark>, List<String>> {
        if (architecture == null) return emptyList<GitHubProgressBenchmark>() to emptyList()
        val rows = mutableListOf<GitHubProgressBenchmark>()
        val notes = mutableListOf<String>()
        val receipts = architecture.scenarios.filter {
            it.name.contains("index", true) || it.name.contains("changed files", true)
        }.mapNotNull { it.receipt }.distinctBy { it.path }.take(MAX_BENCHMARKS)
        for (receipt in receipts) {
            val cached = retained?.takeIf { it.architecture == architecture }?.benchmarks?.firstOrNull {
                it.receiptPath == receipt.path && it.sourceRevision.equals(receipt.revision, true)
            }
            if (cached != null) {
                rows += cached
                continue
            }
            val result = optional("Performance receipt: ${receipt.path}", {
                val text = readFile(target, receipt.path)
                require(sha256(text) == receipt.sha256.lowercase()) { "Receipt bytes do not match the ledger" }
                GitHubProgressParser.qualification(text, receipt)
            })
            result.first?.let(rows::add)
            notes += result.second
        }
        return rows to notes
    }

    private suspend fun readFile(target: GitHubProgressTarget, path: String): String {
        require(safePath(path))
        val parts = target.sourceRepository.split('/')
        return source.file(parts[0], parts[1], path, target.headSha)
    }

    private suspend fun <T> optional(label: String, read: suspend () -> T, missing: String? = null): Pair<T?, List<String>> = try {
        read() to emptyList()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: GitHubProgressSourceFailure) {
        if (failure.status in setOf(401, 403, 429) || failure.retryAtEpochMs != null) throw failure
        null to listOf(if (failure.status == 404 && missing != null) missing else "$label could not be read at this revision.")
    } catch (_: Exception) {
        null to listOf("$label is unavailable or failed validation. Refresh to try again.")
    }

    private suspend fun objectAt(path: String): JsonObject = Json.parseToJsonElement(source.request(path)) as? JsonObject ?: error("Expected a GitHub object")
    private suspend fun array(path: String): List<JsonObject> = (Json.parseToJsonElement(source.request(path)) as? JsonArray)?.map {
        it as? JsonObject ?: error("Expected a GitHub row")
    } ?: error("Expected a GitHub list")

    private fun sourceRoot(target: GitHubProgressTarget): String {
        val parts = target.sourceRepository.split('/')
        return root(parts[0], parts[1])
    }

    companion object {
        const val LEDGER_PATH = "docs/architecture/gateway-20-intelligence-10.json"
        private const val MAX_WORKFLOW_PAGES = 10
        private const val MAX_BENCHMARKS = 4
        fun segment(value: String): String = URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        fun root(owner: String, repo: String): String {
            require(owner.matches(Regex("[A-Za-z0-9-]+")) && repo.matches(Regex("[A-Za-z0-9._-]+")) && repo !in setOf(".", ".."))
            return "/repos/$owner/$repo"
        }
        fun safePath(path: String): Boolean = path.length in 1..1024 &&
            !path.startsWith('/') &&
            '\\' !in path &&
            path.none { it.code < 32 || it.code == 127 } &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." }
        fun validSha(value: String): Boolean = value.matches(Regex("[a-fA-F0-9]{40}"))
        private fun sha256(value: String): String = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}

private fun JsonObject.string(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
private fun JsonObject.number(key: String): Long? = (this[key] as? JsonPrimitive)?.longOrNull
private fun JsonObject.int(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull
private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
