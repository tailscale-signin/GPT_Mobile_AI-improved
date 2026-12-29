package dev.chungjungsoo.gptmobile.data.research

import android.util.AtomicFile
import dev.chungjungsoo.gptmobile.data.diagnostics.DiagnosticCaptureMemoryPolicy
import dev.chungjungsoo.gptmobile.data.diagnostics.IntelligenceMemoryPressure
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalBudgetSnapshot
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** A content-free child record of ResearchTaskStore, not another task dispatcher. */
internal class ResearchRootRuntimeStore(private val directory: File) {
    private val gate = Mutex()
    private val live = java.util.concurrent.ConcurrentHashMap<String, Pair<Boolean, ResearchRootRuntime>>()
    private val codec = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }
    private val mutableControls = kotlinx.coroutines.flow.MutableStateFlow<Map<String, ResearchRootControl>>(emptyMap())
    val controls: kotlinx.coroutines.flow.StateFlow<Map<String, ResearchRootControl>> get() = mutableControls

    // Different roots persist under different locks. Never overwrite another run's control.
    private fun publishControl(key: String, control: ResearchRootControl) {
        mutableControls.update { current -> if (current[key] == control) current else current + (key to control) }
    }

    suspend fun open(task: AcceptedResearchTask, persistent: Boolean, allowCreate: Boolean = false): ResearchRootRuntime? = gate.withLock {
        val policy = task.researchIntelligencePolicyJson?.let(ResearchIntelligencePolicy::decode)?.takeIf { it.enabled } ?: return@withLock null
        val key = task.rootWorkId
        live[key]?.let {
            check(it.first == persistent && it.second.policy.digest() == policy.digest()) { "RESEARCH_ROOT_AUTHORITY_CHANGED" }
            return@withLock it.second
        }
        check(live.size < 4096) { "RESEARCH_ROOT_CAPACITY" }
        val path = File(directory, researchHash("root-runtime:${task.chatId}:$key") + ".research-root")
        val existing = if (persistent) {
            withContext(Dispatchers.IO) {
                ResearchAtomicFiles.locked(path) {
                    if (path.isFile || File(path.path + ".bak").isFile) {
                        require(maxOf(path.length(), File(path.path + ".bak").length()) <= 4 * 1024 * 1024) { "RESEARCH_ROOT_RECORD_TOO_LARGE" }
                        AtomicFile(path).openRead().use { input ->
                            val bytes = input.readBytes()
                            require(bytes.size <= 4 * 1024 * 1024) { "RESEARCH_ROOT_RECORD_TOO_LARGE" }
                            codec.decodeFromString<ResearchRootRecord>(bytes.decodeToString())
                        }
                    } else {
                        null
                    }
                }
            }
        } else {
            null
        }
        check(existing != null || allowCreate) { "RESEARCH_ROOT_LEDGER_MISSING: Reconcile the saved task; prior charges cannot be reset." }
        val initial = existing ?: ResearchRootRecord(
            chatId = task.chatId,
            rootWorkId = key,
            policyDigest = policy.digest(),
            acceptedAtMillis = policy.acceptedAtMillis,
            deadlineAtMillis = policy.deadlineAtMillis,
            budget = RetrievalBudgetSnapshot(cloudLimitMicros = policy.cloudBudgetMicros, pageLimit = policy.pageAttemptLimit, queryLimit = 256, inferenceLimit = 512)
        )
        require(initial.chatId == task.chatId && initial.rootWorkId == key) { "RESEARCH_ROOT_IDENTITY_CHANGED" }
        suspend fun persist(value: ResearchRootRecord) {
            if (persistent) {
                withContext(Dispatchers.IO + NonCancellable) {
                    ResearchAtomicFiles.locked(path) {
                        check(directory.isDirectory || directory.mkdirs())
                        val atomic = AtomicFile(path)
                        val output = atomic.startWrite()
                        try {
                            output.write(codec.encodeToString(value).toByteArray())
                            atomic.finishWrite(output)
                        } catch (failure: Throwable) {
                            atomic.failWrite(output)
                            throw failure
                        }
                    }
                }
            }
            publishControl(key, value.control)
        }
        val runtime = ResearchRootRuntime(
            policy,
            initial,
            ::persist,
            onTerminal = ResearchSemanticStageCache.shared::clear,
            workPressure = {
                when (IntelligenceMemoryPressure.diagnosticBand()) {
                    DiagnosticCaptureMemoryPolicy.Pressure.NORMAL -> ResearchWorkScheduler.Pressure.NORMAL
                    DiagnosticCaptureMemoryPolicy.Pressure.CONSTRAINED -> ResearchWorkScheduler.Pressure.CONSTRAINED
                    DiagnosticCaptureMemoryPolicy.Pressure.EMERGENCY -> ResearchWorkScheduler.Pressure.EMERGENCY
                }
            }
        )
        if (existing == null) persist(initial) else runtime.reconcileRestoredAttempts()
        live[key] = persistent to runtime
        publishControl(key, runtime.control)
        runtime
    }

    fun known(root: String): ResearchRootRuntime? = live[root]?.second

    suspend fun exportRecords(tasks: List<AcceptedResearchTask>): Pair<List<String>, Set<String>> = gate.withLock {
        val records = mutableListOf<String>()
        val missing = mutableSetOf<String>()
        tasks.filter { it.researchIntelligencePolicyJson?.let(ResearchIntelligencePolicy::decode)?.enabled == true }.forEach { task ->
            val record = live[task.rootWorkId]?.takeIf { it.first }?.second?.snapshot() ?: readRecord(task)
            if (record == null) {
                missing += task.rootWorkId
            } else {
                validateResearchRootRecord(record, task)
                records += codec.encodeToString(record)
            }
        }
        records to missing
    }

    suspend fun restoreRecords(tasks: List<AcceptedResearchTask>, snapshot: ResearchTaskRecoverySnapshot, validateOnly: Boolean = false) = gate.withLock {
        snapshot.validated(tasks)
        val accepted = tasks.associateBy { it.rootWorkId }
        val pending = snapshot.decodedRoots().mapNotNull { incoming ->
            val task = accepted.getValue(incoming.rootWorkId)
            val existing = live[task.rootWorkId]?.also { check(it.first) { "RESEARCH_ROOT_AUTHORITY_CHANGED" } }?.second?.snapshot() ?: readRecord(task)
            if (existing != null) {
                validateResearchRootRecord(existing, task)
                require(researchRootRestorePreservesExisting(existing, incoming)) { "RESEARCH_ROOT_RESTORE_CONFLICT: Existing charges and controls were preserved." }
                null
            } else {
                task to incoming
            }
        }
        if (!validateOnly) {
            pending.forEach { (task, value) ->
                val path = recordPath(task)
                withContext(Dispatchers.IO + NonCancellable) {
                    ResearchAtomicFiles.locked(path) {
                        check(!path.exists() && !File(path.path + ".bak").exists()) { "RESEARCH_ROOT_RESTORE_CONFLICT" }
                        check(directory.isDirectory || directory.mkdirs())
                        val atomic = AtomicFile(path)
                        val output = atomic.startWrite()
                        try {
                            output.write(codec.encodeToString(value).toByteArray())
                            atomic.finishWrite(output)
                        } catch (failure: Throwable) {
                            atomic.failWrite(output)
                            throw failure
                        }
                    }
                }
            }
        }
        // Missing ledgers remain missing and therefore blocked by open(). No default allowance.
    }

    private fun recordPath(task: AcceptedResearchTask) = File(directory, researchHash("root-runtime:${task.chatId}:${task.rootWorkId}") + ".research-root")

    private suspend fun readRecord(task: AcceptedResearchTask): ResearchRootRecord? = withContext(Dispatchers.IO) {
        val path = recordPath(task)
        ResearchAtomicFiles.locked(path) {
            val backup = File(path.path + ".bak")
            if (!path.isFile && !backup.isFile) {
                null
            } else {
                require(maxOf(path.length(), backup.length()) <= 4 * 1024 * 1024) { "RESEARCH_ROOT_RECORD_TOO_LARGE" }
                AtomicFile(path).openRead().use { codec.decodeFromString<ResearchRootRecord>(it.readBytes().decodeToString()) }
            }
        }
    }

    suspend fun deleteChat(chatId: Int) = gate.withLock {
        val roots = live.filterValues { it.second.snapshot().chatId == chatId }.keys
        roots.forEach { root ->
            ResearchSemanticStageCache.shared.clear(root)
            live.remove(root)?.second?.let { runtime ->
                runtime.control(runtime.revision, "delete:$chatId", ResearchRootControl.REVOKED)
            }
        }
        mutableControls.update { it - roots }
        withContext(Dispatchers.IO) {
            directory.listFiles().orEmpty().map { File(directory, it.name.removeSuffix(".bak")) }.filter { it.extension == "research-root" }.distinctBy { it.name }.forEach { file ->
                ResearchAtomicFiles.locked(file) {
                    require(maxOf(file.length(), File(file.path + ".bak").length()) <= 4 * 1024 * 1024) { "RESEARCH_ROOT_RECORD_TOO_LARGE" }
                    val record = AtomicFile(file).openRead().use { codec.decodeFromString<ResearchRootRecord>(it.readBytes().decodeToString()) }
                    if (record.chatId == chatId) AtomicFile(file).delete()
                }
            }
        }
    }
}
