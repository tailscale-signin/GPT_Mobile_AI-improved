package dev.chungjungsoo.gptmobile.data.benchmark

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class BenchmarkBookkeepingStoreTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Before fun reset() {
        context.deleteDatabase("benchmark_v2.db")
        context.getSharedPreferences("profile_benchmarks_v1", Context.MODE_PRIVATE).edit().clear().commit()
    }

    private fun run(id: String, startedAt: Long) = BenchmarkRun(id, "p", "P", "OPENAI", "m", "k", false, BenchmarkMode.QUICK, startedAt, suiteVersion = 16, measurementVersion = 4)

    @Test fun publishingNewResultsDoesNotRewriteAnUnchangedHistoricalRunAndRetainsMeasuredPhases() = runBlocking {
        val store = BenchmarkStore(context)
        try {
            store.save(run("old", 1))
            SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.execSQL("CREATE TABLE benchmark_write_probe (runId TEXT NOT NULL)")
                database.execSQL("CREATE TRIGGER observe_run_write AFTER INSERT ON benchmark_runs BEGIN INSERT INTO benchmark_write_probe(runId) VALUES (NEW.id); END")
            }
            store.save(run("new", 2).copy(finished = false))
            store.save(run("new", 2).copy(finished = true, endedAt = 3))
            SQLiteDatabase.openDatabase(context.getDatabasePath("benchmark_v2.db").path, null, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.rawQuery("SELECT COUNT(*) FROM benchmark_write_probe WHERE runId = 'old'", null).use { cursor ->
                    assertTrue(cursor.moveToFirst())
                    assertEquals(0, cursor.getInt(0))
                }
            }
            val measured = store.history.value.single { it.id == "new" }.bookkeeping
            assertNotNull(measured)
            assertTrue(requireNotNull(measured).phases.getValue("canonical_persistence").count >= 2)
            assertTrue(measured.phases.getValue("state_publication").count >= 2)
            assertTrue(measured.phases.getValue("score_aggregation").count >= 1)
        } finally {
            store.close()
        }
    }

    @Test fun normalizedExportRestoresAttemptEvidenceAndOverlappingRecordsDoNotMultiplyHistory() = runBlocking {
        val sample = BenchmarkSample("case", "Case", "task", BenchmarkOutcome.PASSED, 10, canonicalAnswer = "DONE", outputCharacters = 4, attemptId = "attempt", requestDispatched = true, terminalReceived = true)
        val retained = run("run", 1).copy(samples = listOf(sample), plannedTrials = 1)
        val attempt = BenchmarkAttempt("attempt", "batch", 0, "run", "case", 0, 1, 11, state = "PASSED", sample = sample, dispatchUncertain = false)
        val profile = dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2(uid = "p", name = "P", model = "m")
        val batch = BenchmarkBatch("batch", BenchmarkMode.QUICK, 1, listOf(BenchmarkQueueItem(0, profile, "run", "k", state = BenchmarkQueueState.COMPLETED)), state = BenchmarkBatchState.COMPLETED)
        val source = BenchmarkBackupPayload(runs = listOf(retained, retained), attempts = listOf(attempt, attempt), batches = listOf(batch))
        val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }
        val exported = benchmarkExport(json.encodeToString(BenchmarkBackupPayload.serializer(), source), true)
        val store = BenchmarkStore(context)
        try {
            store.importBackupJson(exported)
            assertEquals(1, store.history.value.size)
            val restored = json.decodeFromString(BenchmarkBackupPayload.serializer(), store.exportJson(includeScoreHistory = true))
            assertEquals(sample, restored.attempts.single().sample)
            val output = ByteArrayOutputStream()
            store.writeExport(output, detailed = true)
            assertTrue(output.toString(Charsets.UTF_8).contains("benchmarkSampleRef"))
        } finally {
            store.close()
        }
    }
}
