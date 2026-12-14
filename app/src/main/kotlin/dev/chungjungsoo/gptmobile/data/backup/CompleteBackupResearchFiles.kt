package dev.chungjungsoo.gptmobile.data.backup

import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.data.research.AcceptedResearchTask
import dev.chungjungsoo.gptmobile.data.research.ResearchAtomicFiles
import dev.chungjungsoo.gptmobile.data.research.ResearchExecutionRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchIntelligencePolicy
import dev.chungjungsoo.gptmobile.data.research.ResearchReportPublication
import dev.chungjungsoo.gptmobile.data.research.ResearchRootRecord
import dev.chungjungsoo.gptmobile.data.research.ResearchTaskRecoverySnapshot
import dev.chungjungsoo.gptmobile.data.research.researchHash
import java.io.File
import kotlinx.serialization.json.Json

internal data class ResearchConversationRecovery(val tasks: List<AcceptedResearchTask>, val recovery: ResearchTaskRecoverySnapshot)

/** Capture atomic committed files, including the authority records that older filters omitted. */
internal object CompleteBackupResearchFiles {
    private const val PREFIX = "internal/research-history/"
    private val filename = Regex("[a-f0-9]{64}\\.(json|source|budget|ledger|index|chunk|cursor|claim|evidence-source|evidence-claim|evidence-index|evidence-chunk|fence|task|resume|checkpoint|execution|manifest|evidence|plan|plan-selection|delivery|report-publication|research-root|partial|deleted-chat)")
    private val authorityKinds = setOf("task", "execution", "research-root", "report-publication")
    private val immutableKinds = setOf("evidence-source", "evidence-claim", "evidence-index", "evidence-chunk")
    private val protectedKinds = setOf("budget", "ledger", "fence", "manifest", "partial", "resume", "plan", "plan-selection", "deleted-chat") + immutableKinds
    private val codec = Json { ignoreUnknownKeys = true }

    fun isAuthorityPath(path: String): Boolean = path.startsWith(PREFIX) && path.removePrefix(PREFIX).matches(filename) && path.substringAfterLast('.') in authorityKinds

    fun snapshot(directory: File, destination: File): Map<String, File> = buildMap {
        directory.listFiles().orEmpty().map { File(directory, it.name.removeSuffix(".bak")) }.distinctBy { it.name }
            .filter { it.name.matches(filename) }.forEach { path ->
                ResearchAtomicFiles.locked(path) {
                    val backup = File(path.path + ".bak")
                    require(path.canonicalFile == path.absoluteFile && backup.canonicalFile == backup.absoluteFile) { "Cannot back up a symbolic link." }
                    require(maxOf(path.length(), backup.length()) in 1..limit(path.extension)) { "Research recovery record exceeds the backup limit." }
                    val target = File(destination, path.name)
                    check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
                    AtomicFile(path).openRead().use { input -> target.outputStream().use { output -> input.copyTo(output) } }
                    require(target.length() in 1..limit(path.extension))
                    if (path.extension in immutableKinds) validateImmutable(target)
                    put(PREFIX + path.name, target)
                }
            }
    }

    fun recovery(staging: File, paths: Set<String>): ResearchConversationRecovery {
        val accepted = linkedMapOf<String, AcceptedResearchTask>()
        val executions = mutableListOf<ResearchExecutionRecord>()
        val records = mutableListOf<String>()
        val publications = mutableListOf<ResearchReportPublication>()
        paths.filter(::isAuthorityPath).sorted().forEach { relative ->
            val file = File(staging, relative)
            require(file.length() in 1..limit(file.extension))
            val body = file.readText()
            when (file.extension) {
                "task" -> {
                    val task = codec.decodeFromString<AcceptedResearchTask>(body)
                    require(file.name == researchHash("task:${task.rootWorkId}") + ".task")
                    val old = accepted.put(task.rootWorkId, task)
                    require(old == null || old == task) { "RESEARCH_BACKUP_ACCEPTANCE_CHANGED" }
                }
                "execution" -> {
                    val execution = codec.decodeFromString<ResearchExecutionRecord>(body).validated()
                    val task = execution.accepted
                    require(file.name == researchHash("execution:${task.rootWorkId}") + ".execution")
                    val old = accepted.put(task.rootWorkId, task)
                    require(old == null || old == task) { "RESEARCH_BACKUP_ACCEPTANCE_CHANGED" }
                    executions += execution
                }
                "research-root" -> {
                    val record = codec.decodeFromString<ResearchRootRecord>(body)
                    require(file.name == researchHash("root-runtime:${record.chatId}:${record.rootWorkId}") + ".research-root")
                    records += body
                }
                "report-publication" -> {
                    val publication = codec.decodeFromString<ResearchReportPublication>(body)
                    require(file.name == researchHash("report-publication:${publication.rootWorkId}") + ".report-publication")
                    publications += publication
                }
            }
        }
        val tasks = accepted.values.toList()
        val ledgerRoots = records.map { codec.decodeFromString<ResearchRootRecord>(it).rootWorkId }.toSet()
        val missing = tasks.filter { it.researchIntelligencePolicyJson?.let(ResearchIntelligencePolicy::decode)?.enabled == true && it.rootWorkId !in ledgerRoots }.map { it.rootWorkId }.toSet()
        return ResearchConversationRecovery(tasks, ResearchTaskRecoverySnapshot(executions = executions, rootRecords = records, publications = publications, missingRootLedgers = missing).validated(tasks))
    }

    /** Local durable counts and fences cannot be rolled back by a conversation snapshot. */
    fun preservablePaths(staging: File, directory: File, paths: Set<String>): Set<String> = paths.filterTo(linkedSetOf()) { relative ->
        if (isAuthorityPath(relative)) return@filterTo false
        if (!relative.startsWith(PREFIX) || relative.removePrefix(PREFIX).contains('/')) return@filterTo true
        val incoming = File(staging, relative)
        if (incoming.extension !in protectedKinds) return@filterTo true
        if (incoming.extension in immutableKinds) validateImmutable(incoming)
        val target = File(directory, incoming.name)
        ResearchAtomicFiles.locked(target) {
            if (!target.isFile && !File(target.path + ".bak").isFile) {
                true
            } else {
                require(incoming.length() in 1..limit(incoming.extension) && maxOf(target.length(), File(target.path + ".bak").length()) in 1..limit(target.extension))
                val current = AtomicFile(target).openRead().bufferedReader().use { it.readText() }
                val next = incoming.readText()
                require(current == next || incoming.extension !in immutableKinds && runCatching { codec.parseToJsonElement(current) == codec.parseToJsonElement(next) }.getOrDefault(false)) { "RESEARCH_RECOVERY_RESTORE_CONFLICT: Existing allowance and recovery fences were preserved." }
                false
            }
        }
    }

    private fun validateImmutable(file: File) {
        require(file.name.matches(filename) && file.length() in 1..limit(file.extension)) { "RESEARCH_EVIDENCE_BACKUP_PAGE_INVALID" }
        val body = file.readBytes().decodeToString(throwOnInvalidSequence = true)
        require(researchHash(body) == file.name.substringBefore('.')) { "RESEARCH_EVIDENCE_PAGE_INTEGRITY_FAILED" }
    }

    private fun limit(extension: String): Long = when (extension) {
        "research-root" -> 4L * 1024 * 1024
        "execution", "task", "manifest", "evidence", "plan", "plan-selection" -> 32L * 1024 * 1024
        "report-publication", "partial" -> 2L * 1024 * 1024
        "evidence-claim" -> 16L * 1024
        "evidence-source", "evidence-index" -> 64L * 1024
        "evidence-chunk" -> 128L * 1024
        else -> 512L * 1024
    }
}
