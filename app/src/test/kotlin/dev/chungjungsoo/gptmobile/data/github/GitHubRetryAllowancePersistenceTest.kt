package dev.chungjungsoo.gptmobile.data.github

import android.util.AtomicFile
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class GitHubRetryAllowancePersistenceTest {
    @Test fun legacyBooleanTargetDebtAcquiresAnExactAttemptWithoutResettingItsBudget() {
        val file = File.createTempFile("retry-legacy", ".json")
        val key = GitHubEvidenceBook.digest("task:read")
        val target = GitHubEvidenceBook.digest("/read")
        try {
            file.writeText(
                buildJsonObject {
                    put("version", 1)
                    put("binding", "task")
                    put(
                        "operations",
                        JsonObject(
                            mapOf(
                                key to buildJsonObject {
                                    put("deadline", 20_000)
                                    put("targets", JsonObject(mapOf(target to JsonPrimitive(true))))
                                    put("retries", 1)
                                    put("physicalAttempts", 2)
                                }
                            )
                        )
                    )
                }.toString()
            )
            val restored = GitHubRetryAllowance(file, "task") { 1000 }.operation("read", 60_000)
            val claim = restored.claim("/read")
            assertEquals(JsonPrimitive(2), restored.receipt()["retries_used"])
            assertEquals(JsonPrimitive(20_000), restored.receipt()["deadline_ms"])
            restored.observed("/read", 200, claim)
            restored.claim("/read")
            assertEquals(JsonPrimitive(2), restored.receipt()["retries_used"])
        } finally {
            AtomicFile(file).delete()
        }
    }

    @Test fun longCooldownSurvivesReopeningWithoutRenewingTheDeadline() {
        val file = File.createTempFile("retry-cooldown", ".json").apply { delete() }
        var now = 1000L
        try {
            val original = GitHubRetryAllowance(file, "task") { now }.operation("read", 120_000)
            original.claim("/read")
            original.retainCooldown(90_000)
            val restored = GitHubRetryAllowance(file, "task") { now }.operation("read", 240_000)
            assertEquals(JsonPrimitive(91_000), restored.receipt()["retry_not_before_ms"])
            assertEquals(JsonPrimitive(121_000), restored.receipt()["deadline_ms"])
            assertTrue(runCatching { restored.claim("/read") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            now = 91_000
            restored.claim("/read")
            assertEquals(JsonPrimitive(1), restored.receipt()["retries_used"])
        } finally {
            AtomicFile(file).delete()
        }
    }

    @Test fun taskDeletionFencesAnActiveWriterAndAllAlreadyOpenedScopes() {
        val file = File.createTempFile("retry-deleted", ".json").apply { delete() }
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val workers = Executors.newFixedThreadPool(2)
        var blockClaim = false
        try {
            val store = GitHubRetryAllowance(file, "task") {
                if (blockClaim) {
                    entered.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                1000
            }
            val scope = store.operation("read", 20_000)
            blockClaim = true
            val claim = workers.submit { scope.claim("/read") }
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            val deletion = workers.submit { GitHubRetryAllowance.delete(file) }
            release.countDown()
            claim.get(5, TimeUnit.SECONDS)
            deletion.get(5, TimeUnit.SECONDS)
            assertFalse(file.exists())
            assertTrue(runCatching { scope.claim("/read") }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertTrue(runCatching { scope.observed("/read", 200) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertTrue(runCatching { GitHubRetryAllowance(file, "task").operation("read", 20_000) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            assertFalse(File(file.path + ".new").exists())
            assertFalse(file.exists())
        } finally {
            release.countDown()
            workers.shutdownNow()
            AtomicFile(file).delete()
        }
    }

    @Test fun interruptedPhysicalAttemptsRemainChargedAfterReopenAndCorruptionFailsClosed() {
        val file = File.createTempFile("retry-allowance", ".json").apply { delete() }
        try {
            GitHubRetryAllowance(file, "task") { 1000 }.operation("read", 10_000).claim("/read")
            val restored = GitHubRetryAllowance(file, "task") { 1000 }.operation("read", 20_000)
            restored.claim("/read")
            assertEquals(JsonPrimitive(1), restored.receipt()["retries_used"])
            assertEquals(JsonPrimitive(11000), restored.receipt()["deadline_ms"])
            assertTrue(runCatching { GitHubRetryAllowance(file, "other").operation("read", 20_000) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
            file.writeText("corrupt")
            assertTrue(runCatching { GitHubRetryAllowance(file, "task").operation("read", 20_000) }.exceptionOrNull() is GitHubRetryAllowanceExhausted)
        } finally {
            AtomicFile(file).delete()
        }
    }
}
