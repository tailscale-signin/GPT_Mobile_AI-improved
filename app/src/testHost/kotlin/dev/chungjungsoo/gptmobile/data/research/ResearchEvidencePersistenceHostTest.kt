package dev.chungjungsoo.gptmobile.data.research

import dev.chungjungsoo.gptmobile.data.backup.CompleteBackupResearchFiles
import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Actual TaskStore and backup pages; the host runner declares its AtomicFile API adapter. */
class ResearchEvidencePersistenceHostTest {
    private val codec = Json { encodeDefaults = true }
    private val task = AcceptedResearchTask(taskId = researchHash("task:7:10"), rootWorkId = "7:10", chatId = 7, originatingUserMessageId = 10, taskText = "Compare retained study findings", intent = "REQUIRED", participantUids = listOf("owner"), primaryUid = "owner", settingsRevision = "policy", sourceAuthorityRevision = "permission", acceptedAt = 1000)

    private fun snapshot(claims: Int = 201) = ResearchSnapshot(
        task.taskText,
        sources = listOf(ResearchSource("S1", "https://example.org/study", "Retained study", "Read", "A measured finding with substantial uncertainty. The controlled trial compared materials under a specified load and reported differences in stiffness. The investigators described the limitations of the experiment and called for independent replication before broader conclusions.", versionId = "v1", bodyChunks = listOf(researchHash("body") + ".chunk"))),
        claims = (1..claims).map { ResearchClaim("Finding $it", "S1", "A measured finding with substantial uncertainty.", verdict = "Supported", exactQuoteVerified = true) },
        phase = "Analyzing",
        updatedAt = 2000
    )

    private suspend fun directory(action: suspend (File) -> Unit) {
        val directory = kotlin.io.path.createTempDirectory("research-evidence-pages").toFile()
        try {
            File(directory, researchHash("body") + ".chunk").writeText("body")
            action(directory)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun checkpointSeparatesLocalDistinctSourcesFromSharedTurnProgressAcrossRestart() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            val accepted = task.copy(targetSources = 5)
            store.accept(accepted, true)
            val first = snapshot(1)
            val duplicate = first.sources.single().copy(id = "S2")
            val captured = first.copy(sources = first.sources + duplicate)
            store.checkpoint(accepted, "run", "allowed", 1, captured, true)
            assertEquals(1, store.execution(accepted.rootWorkId, true)?.attempt?.readableSources)
            val attempt = requireNotNull(store.execution(accepted.rootWorkId, true)).attempt
            store.checkpoint(accepted, "run", "allowed", 1, captured.copy(updatedAt = 3000), true, attempt.attemptId, attempt.generation) { 3 }
            store.checkpoint(accepted, "stale", "other", 1, captured, true, "stale", attempt.generation) {
                error("A stale attempt must not update shared progress")
            }
            val reopened = ResearchTaskStore(directory)
            assertEquals(3, reopened.execution(accepted.rootWorkId, true)?.attempt?.readableSources)
            assertEquals(1, reopened.manifest(accepted.rootWorkId, true)?.revisions?.last()?.readableSources)
        }
    }

    @Test fun stageOnlySaveWritesZeroCorpusPagesAndOneNewClaimWritesOnlyThree() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            store.accept(task, true)
            val first = snapshot()
            store.checkpoint(task, "run", "allowed", 1, first, true)
            val firstWork = store.storageWork()
            val stageOnly = first.copy(phase = "Reviewing", updatedAt = 3000)
            store.checkpoint(task, "run", "allowed", 1, stageOnly, true)
            assertEquals(firstWork["evidence_pages_written"], store.storageWork()["evidence_pages_written"])
            assertEquals(firstWork["evidence_bytes_written"], store.storageWork()["evidence_bytes_written"])
            val added = snapshot(202).copy(updatedAt = 4000)
            store.checkpoint(task, "run", "allowed", 1, added, true)
            assertEquals(3L, store.storageWork().getValue("evidence_pages_written") - firstWork.getValue("evidence_pages_written"))
            assertTrue(directory.listFiles()!!.filter { it.extension == "evidence" }.all { it.length() < 16 * 1024 })
            val reopened = ResearchTaskStore(directory)
            val retained = reopened.retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot
            assertEquals(added, retained)
            assertEquals(3, reopened.manifest(task.rootWorkId, true)?.revisions?.size)
            assertEquals(first.sources.single().bodyChunks.toSet(), reopened.retainedBodyChunks())
        }
    }

    @Test fun legacyEmbeddedRevisionRemainsReadableAfterIncrementalAppend() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            store.accept(task, true)
            val original = snapshot(1)
            val retainedJson = original.copy(updatedAt = 0).json()
            val legacy = RetainedResearchEvidence(task.taskId, task.rootWorkId, task.chatId, researchHash(task.taskText), "legacy-run", "allowed", 1, retainedJson, ResearchReplayManifest.capture(task, "allowed", retainedJson))
            val body = codec.encodeToString(legacy)
            val id = researchHash(body)
            val legacyFile = File(directory, researchHash("evidence:$id") + ".evidence").apply { writeText(body) }
            val index = ResearchEvidenceManifest(taskId = task.taskId, rootWorkId = task.rootWorkId, chatId = task.chatId, originatingUserMessageId = task.originatingUserMessageId, originalRequestDigest = researchHash(task.taskText), revisions = listOf(ResearchEvidenceRevision(id, "legacy-run", "allowed", 1, original.evidenceRevisionDigest(), original.phase, 1, 1, 1, original.updatedAt)))
            File(directory, researchHash("manifest:${task.rootWorkId}") + ".manifest").writeText(codec.encodeToString(index))
            assertEquals(original, store.retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot)
            store.checkpoint(task, "new-run", "allowed", 2, snapshot(2).copy(updatedAt = 3000), true)
            assertEquals(body, legacyFile.readText())
            assertEquals(2, ResearchTaskStore(directory).retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot.claims.size)
        }
    }

    @Test fun rawBackupCarriesEveryPageAndRestoresTheSameScopedEvidence() = runBlocking {
        directory { base ->
            val source = File(base, "source")
            val store = ResearchTaskStore(source)
            store.accept(task, true)
            val original = snapshot()
            File(source, original.sources.single().bodyChunks.single()).writeText("body")
            store.checkpoint(task, "run", "allowed", 1, original, true)
            val files = CompleteBackupResearchFiles.snapshot(source, File(base, "export"))
            for (extension in listOf("evidence-source", "evidence-claim", "evidence-index", "evidence-chunk", "evidence", "manifest")) assertTrue(files.keys.any { it.endsWith(".$extension") })
            val staging = File(base, "staging")
            files.forEach { (relative, file) ->
                File(staging, relative).apply {
                    parentFile!!.mkdirs()
                    file.copyTo(this)
                }
            }
            val recovery = CompleteBackupResearchFiles.recovery(staging, files.keys)
            val destination = File(base, "restored")
            val paths = CompleteBackupResearchFiles.preservablePaths(staging, destination, files.keys)
            paths.forEach { relative ->
                File(destination, relative.substringAfterLast('/')).apply {
                    parentFile!!.mkdirs()
                    File(staging, relative).copyTo(this)
                }
            }
            val restored = ResearchTaskStore(destination)
            restored.restoreRecovery(recovery.tasks, recovery.recovery)
            assertEquals(original, restored.retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot)
            assertTrue(restored.retainedEvidence(task.rootWorkId, setOf("other-authority"), true).isEmpty())
            assertEquals(store.retainedPageNames(), restored.retainedPageNames())
            assertTrue(restored.retainedPageNames().all { File(destination, it).isFile })
            assertEquals("body", File(destination, restored.retainedBodyChunks().single()).readText())
        }
    }

    @Test fun missingReferencedClaimFailsClosedWithoutReplacingTheSavedManifest() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            store.accept(task, true)
            store.checkpoint(task, "run", "allowed", 1, snapshot(1), true)
            val manifest = requireNotNull(store.manifest(task.rootWorkId, true))
            directory.listFiles()!!.single { it.extension == "evidence-claim" }.delete()
            assertTrue(runCatching { store.retainedEvidence(task.rootWorkId, setOf("allowed"), true) }.isFailure)
            assertEquals(manifest, store.manifest(task.rootWorkId, true))
        }
    }

    @Test fun scopeIsCheckedBeforeAnyMissingForeignPageIsMaterialized() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            store.accept(task, true)
            store.checkpoint(task, "run", "allowed", 1, snapshot(1), true)
            val manifest = requireNotNull(store.manifest(task.rootWorkId, true))
            val evidence = directory.listFiles()!!.single { it.extension == "evidence" }
            val captured = codec.decodeFromString<RetainedResearchEvidence>(evidence.readText())
            val foreign = captured.copy(chatId = 99, pages = captured.pages!!.copy(sources = "0".repeat(64) + ".index"))
            val body = codec.encodeToString(foreign)
            val id = researchHash(body)
            File(directory, researchHash("evidence:$id") + ".evidence").writeText(body)
            File(directory, researchHash("manifest:${task.rootWorkId}") + ".manifest").writeText(codec.encodeToString(manifest.copy(revisions = listOf(manifest.revisions.single().copy(id = id)))))
            assertEquals("RESEARCH_MANIFEST_SCOPE_CHANGED", runCatching { store.retainedEvidence(task.rootWorkId, setOf("allowed"), true) }.exceptionOrNull()?.message)
        }
    }

    @Test fun reachabilityRetainsPriorRevisionsAndDeletionDropsOnlyTheirOwnedRoots() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            val other = task.copy(taskId = researchHash("task:8:20"), rootWorkId = "8:20", chatId = 8, originatingUserMessageId = 20)
            store.accept(task, true)
            store.accept(other, true)
            store.checkpoint(task, "run", "allowed", 1, snapshot(1), true)
            val firstNames = store.retainedPageNames()
            store.checkpoint(task, "run", "allowed", 1, snapshot(2).copy(updatedAt = 3000), true)
            assertTrue(store.retainedPageNames().containsAll(firstNames))
            store.checkpoint(other, "other-run", "other-authority", 1, snapshot(1), true)
            store.clearChat(task.chatId)
            assertEquals(firstNames, store.retainedPageNames())
            assertEquals(1, store.retainedEvidence(other.rootWorkId, setOf("other-authority"), true).size)
            assertFalse(store.retainedEvidence(task.rootWorkId, setOf("allowed"), true).isNotEmpty())
        }
    }

    @Test fun priorGarbageCollectorCannotEraseNewEvidenceAndProtectedBodiesSurviveBackupRestore() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            store.accept(task, true)
            val original = snapshot(2)
            store.checkpoint(task, "run", "allowed", 1, original, true)
            // A live journal can have ordinary projections alongside the protected revision.
            ResearchEvidencePages(read = { name, _ -> File(directory, name).takeIf { it.isFile }?.readText() }, write = { name, body -> File(directory, name).writeText(body) }).retain(original.json())
            val logicalBody = original.sources.single().bodyChunks.single()
            val protectedBody = ResearchEvidenceBodyFiles.protectedName(logicalBody)
            assertEquals("body", File(directory, protectedBody).readText())
            val preserved = store.retainedPageNames() + protectedBody
            val digests = preserved.associateWith { researchHash(File(directory, it).readText()) }
            // Exact old collector suffixes when no live .json session retains a page.
            // It knows neither task page roots nor the new protected namespace.
            assertTrue(directory.listFiles()!!.none { it.extension == "json" })
            val oldCollectible = directory.listFiles()!!.filter { it.extension in setOf("source", "claim", "index", "chunk") }
            assertTrue(oldCollectible.isNotEmpty())
            oldCollectible.forEach { android.util.AtomicFile(it).delete() }
            assertFalse(File(directory, logicalBody).exists())
            assertTrue(digests.all { (name, digest) -> File(directory, name).isFile && researchHash(File(directory, name).readText()) == digest })
            val reopened = ResearchTaskStore(directory)
            assertEquals(original, reopened.retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot)
            assertEquals("body", ResearchEvidenceBodyFiles.read(directory, logicalBody))
            val compact = codec.decodeFromString<RetainedResearchEvidence>(directory.listFiles()!!.single { it.extension == "evidence" }.readText())
            assertEquals(ResearchReplayComparisonKind.INPUTS_CHANGED, compact.replay!!.compare(ResearchReplayManifest.capture(task, "allowed", compact.snapshot)).kind)
            val exported = CompleteBackupResearchFiles.snapshot(directory, File(directory, "export"))
            assertTrue(exported.keys.any { it.endsWith(".evidence-chunk") })
            val staging = File(directory, "staging")
            exported.forEach { (relative, file) ->
                File(staging, relative).apply {
                    parentFile!!.mkdirs()
                    file.copyTo(this)
                }
            }
            val incoming = CompleteBackupResearchFiles.recovery(staging, exported.keys)
            val target = File(directory, "restored")
            CompleteBackupResearchFiles.preservablePaths(staging, target, exported.keys).forEach { relative ->
                File(target, relative.substringAfterLast('/')).apply {
                    parentFile!!.mkdirs()
                    File(staging, relative).copyTo(this)
                }
            }
            val restored = ResearchTaskStore(target)
            restored.restoreRecovery(incoming.tasks, incoming.recovery)
            assertEquals(original, restored.retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot)
            assertEquals("body", ResearchEvidenceBodyFiles.read(target, logicalBody))
            assertTrue(digests.all { (name, digest) -> researchHash(File(target, name).readText()) == digest })
            File(target, protectedBody).writeText("changed")
            assertEquals(null, ResearchEvidenceBodyFiles.read(target, logicalBody))
        }
    }

    @Test fun olderRawBackupCannotReplaceTheNavigationToNewerLocalEvidence() = runBlocking {
        directory { directory ->
            val store = ResearchTaskStore(directory)
            store.accept(task, true)
            store.checkpoint(task, "run", "allowed", 1, snapshot(1), true)
            val exported = CompleteBackupResearchFiles.snapshot(directory, File(directory, "older-export"))
            store.checkpoint(task, "run", "allowed", 1, snapshot(2).copy(updatedAt = 3000), true)
            val manifestFile = File(directory, researchHash("manifest:${task.rootWorkId}") + ".manifest")
            val currentManifest = manifestFile.readText()
            val currentPages = store.retainedPageNames()
            val staging = File(directory, "older-staging")
            exported.forEach { (relative, file) ->
                File(staging, relative).apply {
                    parentFile!!.mkdirs()
                    file.copyTo(this)
                }
            }
            val failure = runCatching { CompleteBackupResearchFiles.preservablePaths(staging, directory, exported.keys) }.exceptionOrNull()
            assertTrue(failure?.message.orEmpty().contains("RESEARCH_RECOVERY_RESTORE_CONFLICT"))
            assertEquals(currentManifest, manifestFile.readText())
            assertEquals(currentPages, store.retainedPageNames())
            val reopened = ResearchTaskStore(directory)
            assertEquals(2, reopened.retainedEvidence(task.rootWorkId, setOf("allowed"), true).single().snapshot.claims.size)
            assertEquals(2, reopened.manifest(task.rootWorkId, true)?.revisions?.size)
            // These identities can outlive one archive: partial text may advance,
            // a resume may migrate its policy digest, and a plan is accepted once.
            for (kind in listOf("partial", "resume", "plan")) {
                val name = researchHash("navigation:$kind:${task.rootWorkId}") + ".$kind"
                val relative = "internal/research-history/$name"
                val prefix = if (kind == "plan") task.taskId + "\n" else ""
                val current = prefix + "{\"retainedRevision\":2}"
                val file = File(directory, name).apply { writeText(current) }
                File(staging, relative).writeText(prefix + "{\"retainedRevision\":1}")
                assertTrue(runCatching { CompleteBackupResearchFiles.preservablePaths(staging, directory, setOf(relative)) }.isFailure)
                assertEquals(current, file.readText())
                File(staging, relative).writeText(current)
                assertTrue(CompleteBackupResearchFiles.preservablePaths(staging, directory, setOf(relative)).isEmpty())
            }
        }
    }
}
