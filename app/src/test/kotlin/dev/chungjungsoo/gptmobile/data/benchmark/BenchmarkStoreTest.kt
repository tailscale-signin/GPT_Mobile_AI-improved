package dev.chungjungsoo.gptmobile.data.benchmark

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BenchmarkStoreTest {
    private fun rejectSnapshotWrites(context: Context) {
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
            it.execSQL("CREATE TRIGGER reject_score_snapshot BEFORE INSERT ON benchmark_snapshots BEGIN SELECT RAISE(FAIL, 'Injected derived snapshot failure'); END")
        }
    }

    @Before
    fun resetDatabase() {
        ApplicationProvider.getApplicationContext<Context>().deleteDatabase("benchmark_v2.db")
    }

    @Test fun recoveredPreparationCannotRemainRunningOrFabricateAnExecution() = runBlocking {
        val store = BenchmarkStore(ApplicationProvider.getApplicationContext<Context>())
        try {
            val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "preparation-profile", name = "Preparation profile", model = "model")
            val cases = listOf(BenchmarkCase("case", "Case", "task", "Reply READY", "READY"))
            for (userStopped in listOf(false, true)) {
                val id = "preparation-$userStopped"
                val origin = if (userStopped) BenchmarkStopOrigin.USER_STOP else BenchmarkStopOrigin.PROCESS_INTERRUPTION
                val failure = benchmarkTerminationFailure(kotlinx.coroutines.CancellationException(), "admission", origin, "$id:preparation")
                val preparation = BenchmarkPreparationReceipt(failure.eventId!!, "admission", if (userStopped) "CANCELED" else "WAITING", 1, elapsedMs = 100, queueWaitMs = 95, failure = failure.takeIf { userStopped })
                val run = BenchmarkRun(id, profile.uid, profile.name, "OPENAI", profile.model, "config", false, BenchmarkMode.QUICK, 1, finished = false, samples = if (userStopped) cases.map { benchmarkUnattemptedDisposition(it, failure) } else emptyList(), batchId = id, caseManifest = cases, plannedTrials = cases.size, preparation = preparation)
                val item = BenchmarkQueueItem(0, profile, id, "config", state = BenchmarkQueueState.RUNNING, startedAt = 1)
                val batch = BenchmarkBatch(id, BenchmarkMode.QUICK, 1, listOf(item), state = BenchmarkBatchState.RUNNING, activeOrdinal = 0, caseManifest = cases, stopOrigin = BenchmarkStopOrigin.USER_STOP.takeIf { userStopped })
                store.checkpoint(batch, run, event = "PREFLIGHT")
                store.markInterruptedRuns()
                store.recoverBatches()
                val recovered = store.history.value.single { it.id == id }
                assertEquals("INTERRUPTED", recovered.state)
                assertEquals(origin, recovered.cancellationOrigin)
                assertEquals(origin.name, recovered.preparation?.failure?.code)
                assertEquals(userStopped, recovered.canceled)
                assertEquals(BenchmarkQueueState.INTERRUPTED, store.batch(id)?.items?.single()?.state)
                assertEquals(0, benchmarkCoverage(recovered).executed)
                if (!userStopped) {
                    assertEquals(null, recovered.preparation?.elapsedMs)
                    assertEquals(100L, recovered.preparation?.lastObservedElapsedMs)
                    assertEquals(null, recovered.preparation?.endedAt)
                }
                val backup = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<BenchmarkBackupPayload>(store.exportJson())
                assertTrue(backup.attempts.none { it.runId == id })
            }
        } finally {
            store.close()
        }
    }

    @Test fun corruptOptionalMirrorAndFailedRecoveryCommitCannotBlockCanonicalHistory() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val prefs = application.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val first = BenchmarkRun("canonical", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1)
        val initial = BenchmarkStore(application)
        initial.save(first)
        initial.close()
        val corrupt = "[{broken optional mirror"
        prefs.edit().putString("history", corrupt).commit()
        val failing = object : android.content.SharedPreferences by prefs {
            override fun edit(): android.content.SharedPreferences.Editor {
                val editor = prefs.edit()
                return object : android.content.SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor {
                        editor.putString(key, value)
                        return this
                    }
                    override fun commit() = false
                }
            }
        }
        val context = object : android.content.ContextWrapper(application) {
            override fun getSharedPreferences(name: String, mode: Int) = if (name == "profile_benchmarks_v1") failing else super.getSharedPreferences(name, mode)
        }
        val store = BenchmarkStore(context)
        try {
            store.load()
            assertEquals(listOf(first), store.history.value)
            assertTrue(store.warning.value.orEmpty().contains("recovery copy could not be saved"))
            store.save(first.copy(id = "next", startedAt = 2))
            assertEquals(setOf("canonical", "next"), store.history.value.map { it.id }.toSet())
            assertEquals(corrupt, prefs.getString("history", null))
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(application)
        try {
            reopened.load()
            assertEquals(setOf("canonical", "next"), reopened.history.value.map { it.id }.toSet())
        } finally {
            reopened.close()
        }
    }

    @Test fun derivedSnapshotFailureIsObservableAndCannotLoseCommittedQueueOrLaterRuns() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = BenchmarkStore(context)
        try {
            store.load()
            rejectSnapshotWrites(context)
            val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "profile", name = "Name", model = "model", apiUrl = "https://example.org/private", token = "private-credential")
            val batch = BenchmarkBatch("batch", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "run", "key", BenchmarkQueueState.COMPLETED)), state = BenchmarkBatchState.COMPLETED)
            val sample = BenchmarkSample("instruction", "Instruction", "task", BenchmarkOutcome.PASSED, preview = "READY", canonicalAnswer = "READY", outputCharacters = 5, requestDispatched = true)
            val run = BenchmarkRun("run", profile.uid, profile.name, "OPENAI", "model", "key", false, BenchmarkMode.QUICK, System.currentTimeMillis(), listOf(sample), suiteVersion = 8, measurementVersion = 3, batchId = batch.id)
            store.checkpoint(batch, run)
            kotlinx.coroutines.withTimeout(5000) { store.warning.first { it?.contains("Derived scores could not refresh") == true } }
            assertEquals(BenchmarkBatchState.COMPLETED, store.batch(batch.id)?.state)
            assertEquals(listOf("run"), store.history.value.map { it.id })
            store.save(run.copy(id = "next", startedAt = run.startedAt + 1))
            assertEquals(setOf("run", "next"), store.history.value.map { it.id }.toSet())
            assertTrue(store.snapshot.value?.rows.orEmpty().isEmpty())
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(setOf("run", "next"), reopened.history.value.map { it.id }.toSet())
            assertTrue(reopened.warning.value.orEmpty().contains("Derived scores could not refresh"))
        } finally {
            reopened.close()
        }
    }

    @Test fun failedFirstSnapshotCannotResurrectDeletedHistoryFromAnOldMirror() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val initial = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        initial.openHelper.writableDatabase
        initial.close()
        rejectSnapshotWrites(context)
        val run = BenchmarkRun("legacy", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1)
        val prefs = context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("history", kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(BenchmarkRun.serializer()), listOf(run))).commit()
        val store = BenchmarkStore(context)
        try {
            store.load()
            assertEquals(listOf(run), store.history.value)
            store.delete(run.id)
            assertTrue(store.history.value.isEmpty())
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertTrue(reopened.history.value.isEmpty())
        } finally {
            reopened.close()
        }
    }

    @Test
    fun `bad records do not disable benchmarks or discard recoverable history`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
        val valid = BenchmarkRun("valid", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 100)
        val original = "[" + kotlinx.serialization.json.Json.encodeToString(BenchmarkRun.serializer(), valid) + ", {\"mode\":\"UNKNOWN_MODE\"}]"
        prefs.edit().clear().putString("history", original).commit()
        val store = BenchmarkStore(context)
        store.load()
        assertEquals(listOf(valid), store.history.value)
        assertTrue(store.loadWarning != null)
        assertEquals(original, prefs.getString("recovery_history", null))
        store.save(valid.copy(id = "new"))
        assertEquals(2, store.history.value.size)
        assertEquals(original, prefs.getString("recovery_history", null))
        store.close()
    }

    @Test
    fun `checkpoints survive recreation replace same run and delete permanently`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = BenchmarkStore(context)
        val run = BenchmarkRun("id", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 100, finished = false)
        store.save(run)
        val restored = BenchmarkStore(context)
        restored.load()
        assertEquals(listOf(run), restored.history.value)
        restored.save(run.copy(finished = true))
        assertEquals(1, restored.history.value.size)
        assertTrue(restored.history.value.single().finished)
        restored.delete(run.id)
        val deleted = BenchmarkStore(context)
        deleted.load()
        assertTrue(deleted.history.value.isEmpty())
        store.close()
        restored.close()
        deleted.close()
    }

    @Test fun pendingRemoteOwnershipSurvivesRestartAndRejectedHistoryDeletion() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val run = pendingRemoteRun(fixture, "remote")
        val batch = BenchmarkBatch(
            fixture.plan.id, BenchmarkMode.GITHUB_INTEGRATION, run.startedAt,
            BenchmarkEngineeringRegistry.queue(fixture.profiles, fixture.plan).mapIndexed { index, item ->
                if (index == 0) item.copy(runId = run.id, state = BenchmarkQueueState.RUNNING) else item
            },
            state = BenchmarkBatchState.RUNNING, activeOrdinal = 0,
            caseManifest = fixture.cases, executionPolicy = fixture.plan.executionPolicy, engineeringPlan = fixture.plan
        )
        val initial = BenchmarkStore(context)
        try {
            initial.checkpoint(batch, run)
        } finally {
            initial.close()
        }
        val restored = BenchmarkStore(context)
        try {
            restored.markInterruptedRuns()
            restored.recoverBatches()
            val retained = restored.history.value.single()
            val retainedBatch = checkNotNull(restored.batch(batch.id))
            assertTrue(retainedBatch.canResume)
            assertEquals("original-remote", retained.samples.single().engineeringAttempts.single().logicalRequestId)
            val failure = runCatching { restored.delete(run.id) }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals("Remote benchmark work must be reconciled before this saved result can be deleted.", failure?.message)
            assertEquals(retained, restored.history.value.single())
            assertEquals(retainedBatch, restored.batch(batch.id))
        } finally {
            restored.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(run.samples, reopened.history.value.single().samples)
            assertTrue(checkNotNull(reopened.batch(batch.id)).canResume)
        } finally {
            reopened.close()
        }
    }

    @Test fun historyDeletionRechecksPersistedOwnershipWhenPublishedHistoryIsStale() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "remote")
        val beforeAdmission = pending.copy(samples = emptyList())
        val writer = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val store = BenchmarkStore(context)
        try {
            writer.dao().insertRuns(listOf(BenchmarkRunRecord(beforeAdmission.id, beforeAdmission.startedAt, kotlinx.serialization.json.Json.encodeToString(BenchmarkRun.serializer(), beforeAdmission))))
            store.load()
            writer.dao().insertRuns(listOf(BenchmarkRunRecord(pending.id, pending.startedAt, kotlinx.serialization.json.Json.encodeToString(BenchmarkRun.serializer(), pending))))
            assertEquals(beforeAdmission, store.history.value.single())
            assertTrue(runCatching { store.delete(pending.id) }.exceptionOrNull() is IllegalStateException)
        } finally {
            store.close()
            writer.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(pending, reopened.history.value.single())
        } finally {
            reopened.close()
        }
    }

    @Test fun ordinaryAndConfirmedRemoteResultsCanStillBeDeletedPermanently() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "remote")
        val ordinary = BenchmarkRun("ordinary", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1)
        val settled = pending.copy(id = "settled", samples = pending.samples.map { it.copy(cleanupReceipt = "gateway:terminal_readback_confirmed") })
        val neverSubmitted = pending.copy(id = "never-submitted", samples = pending.samples.map { it.copy(cleanupReceipt = "gateway:no_submission_dispatched") })
        val store = BenchmarkStore(context)
        try {
            val runs = listOf(ordinary, settled, neverSubmitted)
            runs.forEach { store.save(it) }
            runs.forEach { store.delete(it.id) }
            assertTrue(store.history.value.isEmpty())
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertTrue(reopened.history.value.isEmpty())
        } finally {
            reopened.close()
        }
    }

    @Test fun bulkBackupPreflightRefusesWhileDirectImportPreservesPendingJournal() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "pending-backup")
        val batch = BenchmarkBatch(
            fixture.plan.id,
            BenchmarkMode.GITHUB_INTEGRATION,
            pending.startedAt,
            listOf(BenchmarkQueueItem(0, fixture.profiles.first(), pending.id, pending.configKey, state = BenchmarkQueueState.RUNNING)),
            state = BenchmarkBatchState.RUNNING,
            activeOrdinal = 0,
            engineeringPlan = fixture.plan,
            caseManifest = fixture.cases
        )
        val attempt = BenchmarkAttempt("owned-attempt", batch.id, 0, pending.id, fixture.cases.first().id, 0, 1, 90_001, requestDispatched = true, logicalRequestId = "original-pending-backup")
        val canonical = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val store = BenchmarkStore(context)
        var canonicalPending: BenchmarkRun? = null
        try {
            store.checkpoint(batch, pending, listOf(attempt))
            val before = ownershipJournal(canonical)
            canonicalPending = kotlinx.serialization.json.Json.decodeFromString<BenchmarkRun>(canonical.dao().runs().single().payload)
            assertEquals(pending, checkNotNull(canonicalPending).copy(bookkeeping = pending.bookkeeping))
            val stale = pending.copy(samples = emptyList(), finished = true, state = "COMPLETED")
            val payloads = listOf("[]", "{\"schemaVersion\":3,\"runs\":[]}", kotlinx.serialization.json.Json.encodeToString(BenchmarkBackupPayload.serializer(), BenchmarkBackupPayload(runs = listOf(stale))))
            for (payload in payloads) {
                val failure = runCatching { store.ensureBackupReplacementAllowed() }.exceptionOrNull()
                assertTrue(failure is IllegalStateException)
                assertEquals("Remote benchmark work must be reconciled before saved results can be replaced.", failure?.message)
                store.importBackupJson(payload)
                assertEquals(before, ownershipJournal(canonical))
                assertEquals(canonicalPending, store.history.value.single())
                assertEquals(batch, store.batch(batch.id))
            }
        } finally {
            store.close()
            canonical.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(checkNotNull(canonicalPending), reopened.history.value.single())
            assertEquals(batch, reopened.batch(batch.id))
        } finally {
            reopened.close()
        }
    }

    @Test fun bulkPreflightReadsLatestCanonicalOwnerAndDirectImportRetainsIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "late-ownership")
        val beforeAdmission = pending.copy(samples = emptyList(), finished = true)
        val payload = kotlinx.serialization.json.Json.encodeToString(BenchmarkBackupPayload.serializer(), BenchmarkBackupPayload(runs = listOf(beforeAdmission)))
        val writer = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val store = BenchmarkStore(context)
        try {
            store.importBackupJson(payload)
            writer.dao().insertRuns(listOf(BenchmarkRunRecord(pending.id, pending.startedAt, kotlinx.serialization.json.Json.encodeToString(BenchmarkRun.serializer(), pending))))
            assertEquals(beforeAdmission, store.history.value.single())
            val canonical = ownershipJournal(writer)
            for (replacement in listOf("[]", payload)) {
                assertTrue(runCatching { store.ensureBackupReplacementAllowed() }.exceptionOrNull() is IllegalStateException)
                store.importBackupJson(replacement)
                assertEquals(canonical, ownershipJournal(writer))
                assertEquals(pending, store.history.value.single())
            }
        } finally {
            store.close()
            writer.close()
        }
    }

    @Test fun backupReplacementCannotSilentlyDiscardUnreadableCanonicalOwnership() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val writer = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val store = BenchmarkStore(context)
        try {
            store.load()
            val unreadable = BenchmarkRunRecord("unreadable-owner", 1, "{\"id\":\"unreadable-owner\",\"private\":\"credential-canary\"}")
            writer.dao().insertRuns(listOf(unreadable))
            val failures = listOf(
                runCatching { store.ensureBackupReplacementAllowed() }.exceptionOrNull(),
                runCatching { store.importBackupJson("[]") }.exceptionOrNull()
            )
            for (failure in failures) {
                assertTrue(failure is IllegalStateException)
                // Coroutine recovery may copy this safe exception and retain the original as its cause.
                var cause = failure
                repeat(8) {
                    cause?.let { current ->
                        assertEquals(IllegalStateException::class.java, current.javaClass)
                        assertEquals("Saved benchmark ownership could not be read. Recover the saved results before replacing them.", current.message)
                        assertTrue("Sanitized failures must not retain suppressed exceptions", current.suppressed.isEmpty())
                        cause = current.cause
                    }
                }
                assertEquals("Sanitized coroutine copies must form a bounded cause chain", null, cause)
                val rendered = checkNotNull(failure).stackTraceToString()
                assertTrue("Unreadable payloads must not leak into exception diagnostics", !rendered.contains(unreadable.payload) && !rendered.contains("credential-canary"))
            }
            assertEquals(listOf(unreadable), writer.dao().runs())
        } finally {
            store.close()
            writer.close()
        }
    }

    @Test fun restoredPendingOwnershipRejectsBulkPreflightButDirectImportKeepsIt() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val store = BenchmarkStore(context)
        try {
            for (lane in listOf(BenchmarkEngineeringLane.LIVE_GITHUB, BenchmarkEngineeringLane.EXECUTABLE_CODING)) {
                val fixture = BenchmarkEngineeringTestFixtures(lane = lane, families = 1, repeats = 1)
                val pending = pendingRemoteRun(fixture, "restored-${lane.name}")
                store.importBackupJson(kotlinx.serialization.json.Json.encodeToString(BenchmarkBackupPayload.serializer(), BenchmarkBackupPayload(runs = listOf(pending))))
                val restored = store.history.value.single()
                assertEquals("INTERRUPTED", restored.state)
                assertEquals(pending.samples, restored.samples)
                assertTrue(runCatching { store.ensureBackupReplacementAllowed() }.exceptionOrNull() is IllegalStateException)
                store.importBackupJson("[]")
                assertEquals(restored, store.history.value.single())
                store.save(restored.copy(samples = restored.samples.map { it.copy(cleanupReceipt = "gateway:terminal_readback_confirmed") }))
                store.importBackupJson("[]")
            }
        } finally {
            store.close()
        }
    }

    @Test fun ordinaryAndSettledRemoteResultsStillAllowBackupReplacement() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "settled-backup")
        val ordinary = BenchmarkRun("ordinary-backup", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1)
        val store = BenchmarkStore(context)
        try {
            for (receipt in listOf("gateway:terminal_readback_confirmed", "gateway:no_submission_dispatched")) {
                store.save(pending.copy(samples = pending.samples.map { it.copy(cleanupReceipt = receipt) }))
                store.ensureBackupReplacementAllowed()
                store.importBackupJson(kotlinx.serialization.json.Json.encodeToString(BenchmarkBackupPayload.serializer(), BenchmarkBackupPayload(runs = listOf(ordinary))))
                assertEquals(listOf(ordinary), store.history.value)
                store.importBackupJson("[]")
                assertTrue(store.history.value.isEmpty())
            }
        } finally {
            store.close()
        }
    }

    @Test fun coldCommittedRestoreRetainsEveryCanonicalTableAndRefreshesPendingHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "committed-owner")
        val ordinary = BenchmarkRun("retained-ordinary", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 2)
        val batch = BenchmarkBatch(fixture.plan.id, BenchmarkMode.GITHUB_INTEGRATION, pending.startedAt, listOf(BenchmarkQueueItem(0, fixture.profiles.first(), pending.id, pending.configKey, state = BenchmarkQueueState.RUNNING)), state = BenchmarkBatchState.RUNNING, activeOrdinal = 0, engineeringPlan = fixture.plan, caseManifest = fixture.cases)
        val attempt = BenchmarkAttempt("committed-attempt", batch.id, 0, pending.id, fixture.cases.first().id, 0, 1, 90_001, requestDispatched = true)
        val initial = BenchmarkStore(context)
        try {
            initial.checkpoint(batch, pending, listOf(attempt))
            initial.save(ordinary)
        } finally {
            initial.close()
        }
        val canonical = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val restored = BenchmarkStore(context)
        try {
            // Optional display damage must neither discard raw evidence nor block safe retention.
            canonical.dao().insertRuntimeTrials(listOf(RuntimeTrialRecord("optional-runtime", 3, "{unreadable runtime display")))
            canonical.dao().insertQualifications(listOf(RuntimeQualificationRecord("optional-qualification", "{unreadable qualification display")))
            canonical.dao().insertSnapshot(BenchmarkSnapshotRecord(99, 3, "{unreadable score display"))
            canonical.dao().pointTo(BenchmarkCurrentRecord(generation = 99))
            val before = canonicalBenchmarkSection(canonical)
            val canonicalRuns = canonical.dao().runs().map { kotlinx.serialization.json.Json.decodeFromString<BenchmarkRun>(it.payload) }.toSet()
            assertEquals(setOf(pending, ordinary), canonicalRuns.map { it.copy(bookkeeping = null) }.toSet())
            val stale = pending.copy(samples = emptyList(), finished = true, state = "COMPLETED")
            val payloads = listOf("[]", kotlinx.serialization.json.Json.encodeToString(BenchmarkBackupPayload.serializer(), BenchmarkBackupPayload(runs = listOf(stale))))
            for (payload in payloads) {
                assertEquals(BenchmarkBackupImportOutcome.RETAINED_PENDING_OWNERSHIP, restored.importCommittedBackupJson(payload))
                assertEquals(before, canonicalBenchmarkSection(canonical))
                assertEquals(canonicalRuns, restored.history.value.toSet())
                assertEquals(batch, restored.batch(batch.id))
                assertTrue(restored.warning.value.orEmpty().startsWith(BENCHMARK_BACKUP_RETAINED_NOTICE))
                assertTrue(restored.warning.value.orEmpty().contains("display data is unavailable"))
                assertEquals(null, restored.snapshot.value)
                assertTrue(restored.runtimeTrials.value.isEmpty())
                assertTrue(restored.runtimeQualifications.value.isEmpty())
            }
        } finally {
            restored.close()
            canonical.close()
        }
    }

    @Test fun committedRestoreRetryAfterFirstImportRetainsIncomingPendingOwnership() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "incoming-owner")
        val batch = BenchmarkBatch(fixture.plan.id, BenchmarkMode.GITHUB_INTEGRATION, pending.startedAt, listOf(BenchmarkQueueItem(0, fixture.profiles.first(), pending.id, pending.configKey, state = BenchmarkQueueState.RUNNING)), state = BenchmarkBatchState.RUNNING, activeOrdinal = 0, engineeringPlan = fixture.plan, caseManifest = fixture.cases)
        val attempt = BenchmarkAttempt("incoming-attempt", batch.id, 0, pending.id, fixture.cases.first().id, 0, 1, 90_001, requestDispatched = true)
        val payload = kotlinx.serialization.json.Json.encodeToString(BenchmarkBackupPayload.serializer(), BenchmarkBackupPayload(runs = listOf(pending), batches = listOf(batch), attempts = listOf(attempt), batchEvents = listOf(BenchmarkBatchEvent(batch.id, 1, "CHECKPOINT", 1, pending.id, attempt.id))))
        val initial = BenchmarkStore(context)
        try {
            assertEquals(BenchmarkBackupImportOutcome.REPLACED, initial.importCommittedBackupJson(payload))
        } finally {
            initial.close()
        }
        val canonical = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val restored = BenchmarkStore(context)
        try {
            val before = canonicalBenchmarkSection(canonical)
            repeat(2) {
                assertEquals(BenchmarkBackupImportOutcome.RETAINED_PENDING_OWNERSHIP, restored.importCommittedBackupJson(payload))
                assertEquals(before, canonicalBenchmarkSection(canonical))
                assertEquals(pending.samples, restored.history.value.single().samples)
                assertEquals(BenchmarkBatchState.INTERRUPTED, restored.batch(batch.id)?.state)
                assertEquals(BENCHMARK_BACKUP_RETAINED_NOTICE, restored.warning.value)
            }
            assertTrue(runCatching { restored.ensureBackupReplacementAllowed() }.exceptionOrNull() is IllegalStateException)
            assertEquals(before, canonicalBenchmarkSection(canonical))
            val retained = restored.history.value.single()
            restored.save(retained.copy(samples = retained.samples.map { it.copy(cleanupReceipt = "gateway:terminal_readback_confirmed") }))
            assertEquals(BenchmarkBackupImportOutcome.REPLACED, restored.importCommittedBackupJson("[]"))
            assertTrue(restored.history.value.isEmpty())
            assertEquals(null, restored.warning.value)
        } finally {
            restored.close()
            canonical.close()
        }
    }

    @Test fun committedRestoreDoesNotTurnUnreadableOwnershipIntoPartialSuccess() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val writer = androidx.room.Room.databaseBuilder(context, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        val store = BenchmarkStore(context)
        try {
            writer.dao().insertRuns(listOf(BenchmarkRunRecord("unknown-owner", 1, "{unreadable ownership")))
            val before = canonicalBenchmarkSection(writer)
            val failure = runCatching { store.importCommittedBackupJson("[]") }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertEquals("Saved benchmark ownership could not be read. Recover the saved results before replacing them.", failure?.message)
            assertEquals(before, canonicalBenchmarkSection(writer))
        } finally {
            store.close()
            writer.close()
        }
    }

    @Test fun legacyMirrorInitializationCannotOverwriteAConcurrentPendingOwner() = assertColdInitializationPreservesPendingOwner { it.importBackupJson("[]") }

    @Test fun publicLoadCannotOverwriteAConcurrentPendingOwnerDuringLegacyInitialization() = assertColdInitializationPreservesPendingOwner { it.load() }

    private fun assertColdInitializationPreservesPendingOwner(initialize: suspend (BenchmarkStore) -> Unit) = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val preferences = application.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
        preferences.edit().clear().commit()
        val fixture = BenchmarkEngineeringTestFixtures(lane = BenchmarkEngineeringLane.LIVE_GITHUB, families = 1, repeats = 1)
        val pending = pendingRemoteRun(fixture, "legacy-race-owner")
        val legacy = pending.copy(samples = emptyList(), finished = true, state = "COMPLETED")
        preferences.edit().putString("history", kotlinx.serialization.json.Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(BenchmarkRun.serializer()), listOf(legacy))).commit()
        val schema = androidx.room.Room.databaseBuilder(application, BenchmarkDatabase::class.java, "benchmark_v2.db").build()
        schema.openHelper.writableDatabase
        schema.close()
        val writer = android.database.sqlite.SQLiteDatabase.openDatabase(application.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE)
        writer.rawQuery("PRAGMA busy_timeout=0", null).use { it.moveToFirst() }
        val payload = kotlinx.serialization.json.Json.encodeToString(BenchmarkRun.serializer(), pending)
        fun admitOwner() = writer.execSQL("INSERT OR REPLACE INTO benchmark_runs(id, startedAt, payload) VALUES (?, ?, ?)", arrayOf<Any>(pending.id, pending.startedAt, payload))
        val attempted = java.util.concurrent.atomic.AtomicBoolean()
        var blockedByInitialization = false
        val hooked = object : android.content.SharedPreferences by preferences {
            override fun getString(key: String?, default: String?): String? {
                if (key == "history" && attempted.compareAndSet(false, true)) {
                    try {
                        admitOwner()
                    } catch (_: android.database.sqlite.SQLiteDatabaseLockedException) {
                        blockedByInitialization = true
                    }
                }
                return preferences.getString(key, default)
            }
        }
        val context = object : android.content.ContextWrapper(application) {
            override fun getSharedPreferences(name: String, mode: Int) = if (name == "profile_benchmarks_v1") hooked else super.getSharedPreferences(name, mode)
        }
        val store = BenchmarkStore(context)
        try {
            initialize(store)
            assertTrue(attempted.get())
            assertTrue("The pending writer must not commit between the empty canonical read and legacy publication.", blockedByInitialization)
            // Room may still be updating its invalidation log after the protected transaction returns.
            writer.rawQuery("PRAGMA busy_timeout=2000", null).use { it.moveToFirst() }
            admitOwner()
            val retained = writer.rawQuery("SELECT payload FROM benchmark_runs WHERE id = ?", arrayOf(pending.id)).use { cursor ->
                assertTrue(cursor.moveToFirst())
                kotlinx.serialization.json.Json.decodeFromString(BenchmarkRun.serializer(), cursor.getString(0))
            }
            assertEquals(pending, retained)
        } finally {
            store.close()
            writer.close()
        }
    }

    private fun canonicalBenchmarkSection(database: BenchmarkDatabase): Map<String, List<List<String?>>> =
        listOf("benchmark_runs", "benchmark_batches", "benchmark_queue", "benchmark_attempts", "benchmark_batch_events", "benchmark_snapshots", "benchmark_current", "runtime_trials", "runtime_qualifications", "runtime_decisions").associateWith { table ->
            database.openHelper.readableDatabase.query("SELECT * FROM $table ORDER BY rowid").use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(List(cursor.columnCount) { column -> if (cursor.isNull(column)) null else cursor.getString(column) })
                }
            }
        }

    private fun ownershipJournal(database: BenchmarkDatabase): Map<String, List<String>> =
        listOf("benchmark_runs", "benchmark_batches", "benchmark_queue", "benchmark_attempts", "benchmark_batch_events").associateWith { table ->
            database.openHelper.readableDatabase.query("SELECT payload FROM $table ORDER BY rowid").use { cursor ->
                buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
            }
        }

    private fun pendingRemoteRun(fixture: BenchmarkEngineeringTestFixtures, id: String): BenchmarkRun {
        val test = fixture.cases.first()
        val sample = fixture.sample(test, false).copy(
            outcome = BenchmarkOutcome.PARTIAL,
            attemptId = "$id:${test.id}:0", logicalRequestId = "logical-$id", physicalRequestIds = listOf("generation-$id"),
            inputTokens = 17, outputTokens = 23, engineeringVerification = null,
            cleanupReceipt = "gateway:submission_outcome_unknown",
            engineeringAttempts = listOf(BenchmarkEngineeringAttemptReceipt(0, "original-$id", benchmarkHash("candidate"), null, "VERIFICATION_PENDING", false, 17, 23, 100))
        )
        return fixture.runs().first().copy(id = id, samples = listOf(sample), finished = false, endedAt = null, state = "RUNNING", queueOrdinal = 0)
    }

    @Test fun canonicalQueueAndAttemptSurviveAStalePreferenceMirrorAndProcessInterruption() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "A", name = "A", model = "model")
        val batch = BenchmarkBatch(
            "batch",
            BenchmarkMode.QUICK,
            1,
            listOf(
                BenchmarkQueueItem(0, profile, "A-run", "key", state = BenchmarkQueueState.RUNNING),
                BenchmarkQueueItem(1, profile.copy(uid = "B"), "B-run", "key")
            ),
            state = BenchmarkBatchState.RUNNING,
            activeOrdinal = 0
        )
        val run = BenchmarkRun("A-run", "A", "A", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1, finished = false, batchId = batch.id, queueOrdinal = 0)
        val attempt = BenchmarkAttempt("attempt", batch.id, 0, run.id, "instruction", 0, 1, 90_001)
        val store = BenchmarkStore(context)
        store.checkpoint(batch, run, listOf(attempt))
        store.close()
        prefs.edit().putString("history", "[]").putLong("snapshot_generation", Long.MAX_VALUE).commit()
        val restored = BenchmarkStore(context)
        try {
            restored.load()
            assertEquals(run.id, restored.history.value.single().id)
            restored.markInterruptedRuns()
            restored.recoverBatches()
            val interrupted = checkNotNull(restored.batch(batch.id))
            assertEquals(BenchmarkBatchState.INTERRUPTED, interrupted.state)
            assertEquals(BenchmarkQueueState.INTERRUPTED, interrupted.items.first().state)
            assertEquals(listOf("B-run"), interrupted.pending.map { it.runId })
            assertTrue(interrupted.canResume)
            assertTrue(restored.history.value.single().finished)
            assertTrue(!restored.history.value.single().canceled)
            val exported = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<BenchmarkBackupPayload>(restored.exportJson())
            assertEquals("INTERRUPTED", exported.attempts.single().state)
            assertTrue(exported.attempts.single().dispatchUncertain)
        } finally {
            restored.close()
        }
    }

    @Test fun completeBackupRestoresQueueOrderAndDoesNotResumeDispatchedAttempts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "profile", name = "Name", model = "model")
        val batch = BenchmarkBatch("batch", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "run", "key", state = BenchmarkQueueState.RUNNING), BenchmarkQueueItem(1, profile.copy(uid = "next"), "next-run", "key")), state = BenchmarkBatchState.RUNNING, activeOrdinal = 0)
        val store = BenchmarkStore(context)
        try {
            store.checkpoint(batch, attempts = listOf(BenchmarkAttempt("attempt", batch.id, 0, "run", "case", 0, 1, 90_001)))
            val exported = benchmarkExport(store.exportJson(), false)
            store.importBackupJson(exported)
            val restored = checkNotNull(store.batch(batch.id))
            assertEquals(BenchmarkBatchState.INTERRUPTED, restored.state)
            assertEquals(listOf("profile", "next"), restored.items.map { it.profile.uid })
            assertTrue(restored.items.all { it.profile.apiUrl.isEmpty() && it.profile.token == null })
            assertEquals(BenchmarkQueueState.INTERRUPTED, restored.items.first().state)
            assertEquals(listOf("next"), restored.pending.map { it.profile.uid })
            assertTrue(restored.canResume)
        } finally {
            store.close()
        }
    }

    @Test fun localRestartRetainsSetupObservationButBackupImportClearsReuseAuthority() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val run = BenchmarkRun(
            "reuse-run", "profile", "Profile", "OPENAI", "model", "configuration", false, BenchmarkMode.STANDARD, 1,
            readinessBinding = "opaque-account-generation-and-config", firstCaseStartedAt = 5,
            readiness = BenchmarkReadinessReceipt(2, 4, listOf(BenchmarkReadinessCheck("configuration", BenchmarkReadinessStatus.PASSED)), setOf("configuration"))
        )
        val original = BenchmarkStore(context)
        val exported = try {
            original.save(run)
            original.exportJson()
        } finally {
            original.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(run.readinessBinding, reopened.history.value.single().readinessBinding)
            reopened.importBackupJson(exported)
            val imported = reopened.history.value.single()
            assertEquals(null, imported.readinessBinding)
            assertEquals(run.readiness, imported.readiness)
            assertEquals(5L, imported.firstCaseStartedAt)
            val payload = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<BenchmarkBackupPayload>(reopened.exportJson())
            assertEquals(null, payload.runs.single().readinessBinding)
        } finally {
            reopened.close()
        }
    }

    @Test fun failedRetestRevocationCommitsAtomicallyAndSurvivesDeletingItsHistory() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "revocation-profile", name = "Profile", model = "model")
        val source = BenchmarkRun("source", profile.uid, profile.name, "OPENAI", profile.model, "config", false, BenchmarkMode.STANDARD, 1, readinessBinding = "bound")
        val reuse = BenchmarkSetupReuse(source.id, 2, 200, "bound", status = "INVALIDATED")
        val quick = source.copy(id = "failed-retest", startedAt = 3, setupMode = BenchmarkSetupMode.QUICK_RETEST, readiness = BenchmarkReadinessReceipt(3, 4, emptyList(), emptySet(), reuse = reuse))
        val batch = BenchmarkBatch("retest-batch", BenchmarkMode.STANDARD, 3, listOf(BenchmarkQueueItem(0, profile, quick.id, "config", state = BenchmarkQueueState.FAILED)), state = BenchmarkBatchState.COMPLETED_WITH_FAILURES)
        val store = BenchmarkStore(context)
        try {
            store.save(source)
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("CREATE TRIGGER reject_retest BEFORE INSERT ON benchmark_runs WHEN NEW.id = 'failed-retest' BEGIN SELECT RAISE(FAIL, 'Injected checkpoint failure'); END")
            }
            assertTrue(runCatching { store.checkpoint(batch, quick, event = "READINESS_CHECKPOINT") }.isFailure)
            val unchanged = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<BenchmarkBackupPayload>(store.exportJson())
            assertEquals("bound", unchanged.runs.single { it.id == source.id }.readinessBinding)
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("DROP TRIGGER reject_retest") }
            store.checkpoint(batch, quick, event = "READINESS_CHECKPOINT")
            assertEquals(null, store.history.value.single { it.id == source.id }.readinessBinding)
            store.delete(quick.id)
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(null, reopened.history.value.single { it.id == source.id }.readinessBinding)
            assertTrue(reopened.history.value.none { it.id == quick.id })
        } finally {
            reopened.close()
        }
    }

    @Test fun preReceiptInterruptionRevokesSetupBeforeDeletingAndRestarting() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val source = BenchmarkRun("source", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 1, readinessBinding = "bound")
        val quick = source.copy(id = "pre-receipt-retest", startedAt = 3, finished = false, setupMode = BenchmarkSetupMode.QUICK_RETEST)
        val initial = BenchmarkStore(context)
        try {
            initial.save(source)
            initial.save(quick)
            assertEquals("bound", initial.history.value.single { it.id == source.id }.readinessBinding)
        } finally {
            initial.close()
        }
        val recovered = BenchmarkStore(context)
        try {
            recovered.markInterruptedRuns()
            val interrupted = recovered.history.value.single { it.id == quick.id }
            assertEquals("INTERRUPTED", interrupted.state)
            assertEquals(null, interrupted.readiness)
            assertTrue(interrupted.finished)
            assertEquals(null, recovered.history.value.single { it.id == source.id }.readinessBinding)
            recovered.delete(quick.id)
        } finally {
            recovered.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(null, reopened.history.value.single { it.id == source.id }.readinessBinding)
            assertTrue(reopened.history.value.none { it.id == quick.id })
        } finally {
            reopened.close()
        }
    }

    @Test fun deletingUnfinishedPreReceiptRetestRevokesOnlyMatchingOlderSetup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val source = BenchmarkRun("source", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 1, readinessBinding = "bound")
        val controls = listOf(source.copy(id = "different-binding", readinessBinding = "other"), source.copy(id = "different-profile", profileUid = "other-profile"), source.copy(id = "later-qualified", startedAt = 5))
        val quick = source.copy(id = "pre-receipt-retest", startedAt = 3, finished = false, setupMode = BenchmarkSetupMode.QUICK_RETEST)
        val store = BenchmarkStore(context)
        try {
            (listOf(source) + controls + quick).forEach { store.save(it) }
            assertEquals(null, store.history.value.single { it.id == quick.id }.readiness)
            store.delete(quick.id)
            assertEquals(null, store.history.value.single { it.id == source.id }.readinessBinding)
            controls.forEach { expected -> assertEquals(expected.readinessBinding, store.history.value.single { it.id == expected.id }.readinessBinding) }
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            assertEquals(null, reopened.history.value.single { it.id == source.id }.readinessBinding)
            assertTrue(reopened.history.value.none { it.id == quick.id })
            controls.forEach { expected -> assertEquals(expected.readinessBinding, reopened.history.value.single { it.id == expected.id }.readinessBinding) }
        } finally {
            reopened.close()
        }
    }

    @Test fun recoveryDoesNotRewriteArchivedInvalidatorsAndRevokesEveryChangedOwner() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val source = BenchmarkRun("source", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 100, readinessBinding = "bound")
        val archived = source.copy(id = "archived", startedAt = 1, readinessBinding = null, state = "INTERRUPTED", stoppedReason = "Previous interruption", readiness = BenchmarkReadinessReceipt(1, 2, emptyList(), emptySet(), reuse = BenchmarkSetupReuse("old-source", 1, 50, "bound", status = "INVALIDATED")))
        val secondSource = source.copy(id = "second-source", profileUid = "second-profile")
        val unfinished = source.copy(id = "unfinished", startedAt = 101, finished = false, setupMode = BenchmarkSetupMode.QUICK_RETEST)
        val preparing = secondSource.copy(id = "preparing", startedAt = 102, preparation = BenchmarkPreparationReceipt("preparing:setup", "admission", "WAITING", 102))
        val controls = listOf(source.copy(id = "different-binding", readinessBinding = "other"), source.copy(id = "different-profile", profileUid = "other-profile"), source.copy(id = "later-qualified", startedAt = 200))
        val store = BenchmarkStore(context)
        try {
            (listOf(archived, source, secondSource, unfinished, preparing) + controls).forEach { store.save(it) }
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("CREATE TRIGGER reject_archive_rewrite BEFORE INSERT ON benchmark_runs WHEN NEW.id = 'archived' BEGIN SELECT RAISE(FAIL, 'Unchanged history must not participate in recovery writes'); END")
            }
            // Optional derived-score publication may fail this trigger; canonical
            // recovery must commit without rewriting or re-revoking the archive.
            store.markInterruptedRuns()
            assertEquals(archived, store.history.value.single { it.id == archived.id })
            assertEquals("INTERRUPTED", store.history.value.single { it.id == unfinished.id }.state)
            assertEquals("PROCESS_INTERRUPTION", store.history.value.single { it.id == preparing.id }.preparation?.failure?.code)
            listOf(source, secondSource).forEach { expected -> assertEquals(null, store.history.value.single { it.id == expected.id }.readinessBinding) }
            controls.forEach { expected -> assertEquals(expected.readinessBinding, store.history.value.single { it.id == expected.id }.readinessBinding) }
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { it.execSQL("DROP TRIGGER reject_archive_rewrite") }
        } finally {
            store.close()
        }
        val reopened = BenchmarkStore(context)
        try {
            reopened.load()
            listOf(source, secondSource).forEach { expected -> assertEquals(null, reopened.history.value.single { it.id == expected.id }.readinessBinding) }
            assertEquals(archived, reopened.history.value.single { it.id == archived.id })
            controls.forEach { expected -> assertEquals(expected.readinessBinding, reopened.history.value.single { it.id == expected.id }.readinessBinding) }
        } finally {
            reopened.close()
        }
    }

    @Test fun recoveryRevocationFailureRollsBackTheNewInterruptionBeforeRetry() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val source = BenchmarkRun("source", "profile", "Profile", "OPENAI", "model", "config", false, BenchmarkMode.STANDARD, 1, readinessBinding = "bound")
        val unfinished = source.copy(id = "unfinished", startedAt = 3, finished = false, setupMode = BenchmarkSetupMode.QUICK_RETEST)
        val store = BenchmarkStore(context)
        try {
            store.save(source)
            store.save(unfinished)
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use {
                it.execSQL("CREATE TRIGGER reject_recovery_revocation BEFORE INSERT ON benchmark_runs WHEN NEW.id = 'source' AND instr(NEW.payload, '\"readinessBinding\":null') > 0 BEGIN SELECT RAISE(FAIL, 'Injected recovery revocation failure'); END")
            }
            assertTrue(runCatching { store.markInterruptedRuns() }.isFailure)
            assertEquals(source, store.history.value.single { it.id == source.id })
            assertEquals(unfinished, store.history.value.single { it.id == unfinished.id })
            android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { database ->
                val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
                listOf(source, unfinished).forEach { expected ->
                    database.rawQuery("SELECT payload FROM benchmark_runs WHERE id = ?", arrayOf(expected.id)).use { cursor ->
                        assertTrue(cursor.moveToFirst())
                        assertEquals(expected, json.decodeFromString<BenchmarkRun>(cursor.getString(0)))
                    }
                }
                database.execSQL("DROP TRIGGER reject_recovery_revocation")
            }
            store.markInterruptedRuns()
            assertEquals(null, store.history.value.single { it.id == source.id }.readinessBinding)
            assertEquals("INTERRUPTED", store.history.value.single { it.id == unfinished.id }.state)
        } finally {
            store.close()
        }
    }

    @Test fun canonicalBackupRetainsEndpointsAndInterruptsDispatchedAttempts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "profile", name = "Name", model = "model", apiUrl = "https://private.example/custom-provider", batchMode = true)
        val primary = profile.copy(uid = "primary", systemPrompt = "Private saved instructions")
        val reviewer = profile.copy(uid = "reviewer", batchApiUrl = "https://private.example/batch")
        val batch = BenchmarkBatch("canonical-backup", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "run", "key", state = BenchmarkQueueState.RUNNING), BenchmarkQueueItem(1, profile.copy(uid = "next"), "next-run", "key")), state = BenchmarkBatchState.RUNNING, activeOrdinal = 0, delegationPrimary = primary, delegationReviewer = reviewer)
        val store = BenchmarkStore(context)
        try {
            store.checkpoint(batch, attempts = listOf(BenchmarkAttempt("attempt", batch.id, 0, "run", "case", 0, 1, 90_001, requestDispatched = true)))
            store.importBackupJson(store.exportJson())
            val restored = checkNotNull(store.batch(batch.id))
            assertEquals(BenchmarkBatchState.INTERRUPTED, restored.state)
            assertEquals(listOf("profile", "next"), restored.items.map { it.profile.uid })
            assertEquals(profile, restored.items.first().profile)
            assertEquals(primary, restored.delegationPrimary)
            assertEquals(reviewer, restored.delegationReviewer)
            assertTrue(restored.redactedEndpointProfileUids.isEmpty())
            assertEquals(listOf("next"), restored.pending.map { it.profile.uid })
            val restoredPayload = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString<BenchmarkBackupPayload>(store.exportJson())
            assertEquals("INTERRUPTED", restoredPayload.attempts.single().state)
            assertTrue(restoredPayload.attempts.single().dispatchUncertain)
        } finally {
            store.close()
        }
    }

    @Test fun redactedQueueAndDelegationEndpointsStayMarkedThroughCompleteBackup() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "target", name = "Name", model = "model", apiUrl = "https://private.example/custom-provider", batchMode = true, batchApiUrl = "https://private.example/batch", token = "private-token", secretRef = "private-vault-reference", systemPrompt = "Private saved instructions")
        val batch = BenchmarkBatch("redacted-backup", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "run", "key")), delegationPrimary = profile.copy(uid = "primary"), delegationReviewer = profile.copy(uid = "reviewer"))
        val store = BenchmarkStore(context)
        try {
            store.checkpoint(batch)
            val report = benchmarkExport(store.exportJson(), false)
            listOf("private.example", "private-token", "private-vault-reference", "Private saved instructions").forEach { assertTrue(!report.contains(it)) }
            store.importBackupJson(report)
            val restored = checkNotNull(store.batch(batch.id))
            assertEquals(setOf("target", "primary", "reviewer"), restored.redactedEndpointProfileUids)
            assertEquals(BenchmarkBatchState.INTERRUPTED, restored.state)
            val restoredProfiles = listOf(restored.items.single().profile, checkNotNull(restored.delegationPrimary), checkNotNull(restored.delegationReviewer))
            assertTrue(restoredProfiles.all { it.apiUrl.isEmpty() && it.batchApiUrl == null && it.token == null && it.secretRef == null && it.systemPrompt == null })
            store.importBackupJson(store.exportJson())
            assertEquals(restored.redactedEndpointProfileUids, checkNotNull(store.batch(batch.id)).redactedEndpointProfileUids)
        } finally {
            store.close()
        }
    }

    @Test fun malformedBackupsCannotMutateHistoryOrExposeTheirPayloadInErrors() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "profile", name = "Name", model = "model")
        val batch = BenchmarkBatch("preserved", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "run", "key")))
        val run = BenchmarkRun("run", profile.uid, profile.name, "OPENAI", profile.model, "key", false, BenchmarkMode.QUICK, 1)
        val store = BenchmarkStore(context)
        try {
            store.checkpoint(batch, run)
            val malformed = listOf(
                "{\"private-diagnostic-marker\":",
                "{\"runs\":[{\"id\":null,\"profileUid\":\"private-diagnostic-marker\"}]}",
                "[{\"id\":null,\"profileUid\":\"private-diagnostic-marker\"}]",
                "{\"format\":\"gptmobile.benchmarks.v3\",\"attempts\":[{\"id\":\"attempt\",\"sample\":null,\"benchmarkSampleRef\":\"private-diagnostic-marker\"}]}",
                "{\"runs\":[{\"id\":\"same\",\"profileUid\":\"private-diagnostic-marker\"},{\"id\":\"same\",\"profileUid\":\"conflicting-private-marker\"}]}"
            )
            for (payload in malformed) {
                val failures = listOf(runCatching { store.validateBackupJson(payload) }.exceptionOrNull(), runCatching { store.importBackupJson(payload) }.exceptionOrNull())
                for (failure in failures) {
                    assertTrue(failure is IllegalArgumentException)
                    // Coroutine stack-trace recovery can retain the already-sanitized
                    // exception as a cause when import crosses withContext(IO).
                    // Every reachable error must still be sanitized, including that cause.
                    val visited = mutableSetOf<Throwable>()
                    var current = failure
                    while (current != null) {
                        assertTrue("Backup errors must not contain causal cycles", visited.add(current))
                        assertEquals(IllegalArgumentException::class.java, current.javaClass)
                        assertEquals("Invalid benchmark backup data. The JSON structure does not match a supported benchmark backup.", current.message)
                        assertTrue("Backup errors must not attach suppressed failures", current.suppressed.isEmpty())
                        current = current.cause
                    }
                    assertTrue(!checkNotNull(failure).stackTraceToString().contains("private-diagnostic-marker"))
                }
                assertEquals(listOf(run), store.history.value)
                assertEquals(batch, store.batch(batch.id))
            }
        } finally {
            store.close()
        }
    }

    @Test fun redactedActiveBatchEndpointIsMarkedWhenThePrimaryEndpointIsRetained() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val report = """{"format":"gptmobile.benchmarks.v2","schemaVersion":2,"storageSchemaVersion":3,"batches":[{"id":"batch-route","mode":"QUICK","createdAt":1,"items":[{"ordinal":0,"profile":{"uid":"profile","name":"Name","apiUrl":"https://example.org/v1","batchMode":true,"batchApiUrl":null},"runId":"run","configKey":"key"}]}]}"""
        val store = BenchmarkStore(context)
        try {
            store.importBackupJson(report)
            val restored = checkNotNull(store.batch("batch-route"))
            assertEquals("https://example.org/v1", restored.items.single().profile.apiUrl)
            assertEquals(setOf("profile"), restored.redactedEndpointProfileUids)
        } finally {
            store.close()
        }
    }

    @Test fun mirrorCommitFailureCannotRollBackCanonicalResultsOrPoisonTheNextSave() = runBlocking {
        val application = ApplicationProvider.getApplicationContext<Context>()
        val original = application.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE)
        original.edit().clear().commit()
        val attempted = kotlinx.coroutines.CompletableDeferred<Unit>()
        val failing = object : android.content.SharedPreferences by original {
            override fun edit(): android.content.SharedPreferences.Editor {
                val editor = original.edit()
                return object : android.content.SharedPreferences.Editor by editor {
                    override fun putString(key: String, value: String?): android.content.SharedPreferences.Editor {
                        editor.putString(key, value)
                        return this
                    }
                    override fun putLong(key: String, value: Long): android.content.SharedPreferences.Editor {
                        editor.putLong(key, value)
                        return this
                    }
                    override fun commit(): Boolean {
                        attempted.complete(Unit)
                        return false
                    }
                }
            }
        }
        val context = object : android.content.ContextWrapper(application) {
            override fun getSharedPreferences(name: String, mode: Int) = if (name == "profile_benchmarks_v1") failing else super.getSharedPreferences(name, mode)
        }
        val store = BenchmarkStore(context)
        try {
            val first = BenchmarkRun("first", "profile", "Name", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1)
            store.save(first)
            kotlinx.coroutines.withTimeout(5000) { attempted.await() }
            assertEquals(listOf("first"), store.history.value.map { it.id })
            store.save(first.copy(id = "second", startedAt = 2))
            assertEquals(setOf("first", "second"), store.history.value.map { it.id }.toSet())
            val reopened = BenchmarkStore(application)
            try {
                reopened.load()
                assertEquals(setOf("first", "second"), reopened.history.value.map { it.id }.toSet())
            } finally {
                reopened.close()
            }
        } finally {
            store.close()
        }
    }

    @Test fun finalCaseCommitIsRecoveredAsCompletedWithoutReplayingTheProfile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "A", name = "A", model = "model")
        val suite = benchmarkSuite(BenchmarkMode.QUICK)
        val batch = BenchmarkBatch("batch", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "A-run", "key", state = BenchmarkQueueState.RUNNING), BenchmarkQueueItem(1, profile.copy(uid = "B"), "B-run", "key")), state = BenchmarkBatchState.RUNNING, activeOrdinal = 0)
        val run = BenchmarkRun("A-run", "A", "A", "OPENAI", "model", "key", false, BenchmarkMode.QUICK, 1, samples = suite.map { BenchmarkSample(it.id, it.label, it.category, BenchmarkOutcome.PASSED, workload = it.workload, requestDispatched = true, outputCharacters = 20, cleanupReceipt = "not_required") }, suiteVersion = 8, plannedTrials = suite.size, finished = false, batchId = batch.id, queueOrdinal = 0)
        val store = BenchmarkStore(context)
        try {
            store.checkpoint(batch, run, event = "CASE_FINISHED")
            store.markInterruptedRuns()
            store.recoverBatches()
            val recovered = checkNotNull(store.batch(batch.id))
            assertEquals(BenchmarkQueueState.COMPLETED, recovered.items[0].state)
            assertEquals(listOf("B"), recovered.pending.map { it.profile.uid })
            assertEquals("COMPLETED", store.history.value.single().state)
            assertTrue(store.history.value.single().finished)
        } finally {
            store.close()
        }
    }

    @Test fun duplicateCaseRowsDoNotInflateCanonicalHistoryOrAttempts() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = BenchmarkStore(context)
        try {
            val batch = BenchmarkBatch("duplicate-logical-case", BenchmarkMode.QUICK, 1, emptyList())
            store.checkpoint(batch)
            val original = BenchmarkSample(
                "fixture-case",
                "Fixture case",
                "tools",
                BenchmarkOutcome.FAILED,
                requestDispatched = true,
                failureCategory = "MODEL_QUALITY"
            )
            val accidentalDuplicate = original.copy(
                outcome = BenchmarkOutcome.SKIPPED,
                failureCategory = "SKIPPED_DEPENDENCY"
            )
            val run = BenchmarkRun(
                "duplicate-case-run",
                "profile",
                "Profile",
                "OPENAI",
                "model",
                "config",
                false,
                BenchmarkMode.QUICK,
                1,
                listOf(original, accidentalDuplicate),
                batchId = batch.id,
                plannedTrials = 1
            )
            store.checkpoint(batch, run, event = "PROFILE_COMPLETED")
            val saved = store.history.value.single { it.id == run.id }
            assertEquals(1, saved.samples.size)
            assertEquals(BenchmarkOutcome.FAILED, saved.samples.single().outcome)
            assertEquals(1, benchmarkCoverage(saved).accounted)
            val attempts = kotlinx.serialization.json.Json {
                ignoreUnknownKeys = true
            }.decodeFromString<BenchmarkBackupPayload>(store.exportJson()).attempts
            assertEquals(1, attempts.count { it.runId == run.id })
        } finally {
            store.close()
        }
    }
}
