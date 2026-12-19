package dev.chungjungsoo.gptmobile.data.github

import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubClaimStorageTest {
    @Test fun checkpointsSurviveRestartAndCorruptionIsReported() = runBlocking {
        val directory = Files.createTempDirectory("github-claim-storage").toFile()
        try {
            val key = "claim_extraction_current_" + "a".repeat(24)
            val window = "claim_extraction_window_" + "b".repeat(24)
            val value = buildJsonObject { put("pending", true) }
            val store = GitHubRepositoryStateStore(directory)
            store.write("scope", key, value)
            store.write("scope", window, value)
            val restarted = GitHubRepositoryStateStore(directory)
            assertEquals(value, restarted.read("scope", key))
            assertEquals(value, restarted.read("scope", window))
            val file = directory.resolve("claim-checkpoints").resolve(GitHubRepositoryStateStore.digest("scope:$key") + ".record")
            assertTrue(file.isFile)
            file.writeText("invalid checkpoint")
            val failure = runCatching { GitHubRepositoryStateStore(directory).read("scope", key) }.exceptionOrNull()
            assertTrue(failure is GitHubCheckpointStorageFailure)
            assertEquals(GitHubCheckpointStorageFailure.Reason.CORRUPT, (failure as GitHubCheckpointStorageFailure).reason)
            assertFalse(file.readText().contains("pending"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun legacyCheckpointMigratesWithoutChangingIdentity() = runBlocking {
        val directory = Files.createTempDirectory("github-claim-migration").toFile()
        try {
            val key = "claim_extraction_current_" + "c".repeat(24)
            val value = buildJsonObject { put("pending", true) }
            val legacy = directory.resolve(GitHubRepositoryStateStore.digest("scope:$key") + ".record")
            legacy.writeText(value.toString())
            assertEquals(value, GitHubRepositoryStateStore(directory).read("scope", key))
            assertTrue(directory.resolve("claim-checkpoints").resolve(legacy.name).isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun corruptLegacyCheckpointCannotBeTreatedAsNewWork() = runBlocking {
        val directory = Files.createTempDirectory("github-claim-corrupt-legacy").toFile()
        try {
            val key = "claim_extraction_current_" + "d".repeat(24)
            val legacy = directory.resolve(GitHubRepositoryStateStore.digest("scope:$key") + ".record")
            for (contents in listOf("", "not-json", "[]")) {
                legacy.writeText(contents)
                var transformed = false
                val failure = runCatching {
                    GitHubRepositoryStateStore(directory).update("scope", key) {
                        transformed = true
                        buildJsonObject { put("pending", true) }
                    }
                }.exceptionOrNull()
                assertTrue(failure is GitHubCheckpointStorageFailure)
                assertEquals(GitHubCheckpointStorageFailure.Reason.CORRUPT, (failure as GitHubCheckpointStorageFailure).reason)
                assertFalse(transformed)
                assertEquals(contents, legacy.readText())
            }
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun checkpointUpdateReportsUnavailableDirectory() = runBlocking {
        val directory = Files.createTempDirectory("github-claim-update-io").toFile()
        try {
            directory.resolve("claim-checkpoints").writeText("occupied")
            val failure = runCatching {
                GitHubRepositoryStateStore(directory).update("scope", "claim_extraction_current_" + "e".repeat(24)) {
                    buildJsonObject { put("pending", true) }
                }
            }.exceptionOrNull()
            assertTrue(failure is GitHubCheckpointStorageFailure)
            assertEquals(GitHubCheckpointStorageFailure.Reason.IO, (failure as GitHubCheckpointStorageFailure).reason)
        } finally {
            directory.deleteRecursively()
        }
    }
}
