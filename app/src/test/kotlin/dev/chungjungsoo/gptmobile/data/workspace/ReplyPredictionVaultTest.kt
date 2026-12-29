package dev.chungjungsoo.gptmobile.data.workspace

import dev.chungjungsoo.gptmobile.data.security.SecretVault
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPredictionVaultTest {
    private class FakeSecrets : SecretVault {
        var record: ByteArray? = null
        var failWrite = false

        override suspend fun read(secretRef: String): ByteArray? = record?.copyOf()
        override suspend fun put(secretRef: String, secret: ByteArray) {
            check(!failWrite)
            assertEquals(ReplyPredictionVault.KEY, secretRef)
            check(secret.size <= 65536)
            record = secret.copyOf()
        }
        override suspend fun delete(secretRef: String) {
            record = null
        }
    }

    private val now = 100L * ASSIST_DAY

    private fun source(id: Int, at: Long = now, route: String = "personal", text: String = "Double check and enhance") =
        ReplySource(id % 2 + 1, id + 1000, id, at, replyIdentity(route), replyIdentity("$id", text), replyIdentity(route, ReplyLearner.normalize(text)))

    @Test
    fun encryptedPayloadKeepsNoMessageTextAndOptInSurvivesReopen() = runBlocking {
        val secrets = FakeSecrets()
        val vault = ReplyPredictionVault(secrets)
        assertFalse(vault.read().active)
        assertFalse(vault.update { it.copy(enabled = true) }.active)
        val full = vault.update { it.copy(learning = true).add(source(1)) }
        val stored = requireNotNull(secrets.record).decodeToString()
        assertFalse(ReplyWording(1, "Double check and enhance", true, 1).toString().contains("Double check"))
        assertFalse(stored.contains("Double check"))
        assertFalse(stored.contains("personal"))
        val reopened = ReplyPredictionVault(secrets)
        assertEquals(full, reopened.read())
        assertTrue(reopened.settings.value.enabled)
        assertTrue(reopened.settings.value.learning)
        reopened.update { it.copy(learning = false) }
        assertFalse(reopened.read().active)
        assertEquals(1, reopened.read().sources.size)
        reopened.reset()
        assertEquals(ReplyPatterns(), ReplyPredictionVault(secrets).read())
        assertFalse(reopened.settings.value.enabled)
    }

    @Test
    fun queuedLearningSurvivesOtherSendsButNeverClearOrReenable() = runBlocking {
        val vault = ReplyPredictionVault(FakeSecrets())
        vault.update { it.copy(enabled = true, learning = true) }
        val original = vault.settings.value.learningRevision
        vault.update { it.add(source(1)) }
        assertEquals(original, vault.settings.value.learningRevision)
        vault.update { it.copy(learning = false) }
        vault.update { it.copy(learning = true) }
        val renewed = vault.settings.value.learningRevision
        assertNotEquals(original, renewed)
        vault.update(cleared = true) { it.copy(sources = emptyList(), since = now) }
        val cleared = vault.settings.value.learningRevision
        assertNotEquals(renewed, cleared)
        // Two clears in the same clock tick still invalidate any send captured between them.
        vault.update(cleared = true) { it.copy(sources = emptyList(), since = now) }
        assertNotEquals(cleared, vault.settings.value.learningRevision)
    }

    @Test
    fun duplicateSendsAndManualPromotionDoNotManufactureEvidence() {
        val first = source(1)
        val initial = ReplyPatterns().add(first).add(first.copy(at = now + 60_000))
        assertEquals(listOf(first), initial.sources)
        val promoted = initial.add(first.copy(manual = true)).add(first)
        assertEquals(listOf(first.copy(manual = true)), promoted.sources)
        assertTrue(promoted.add(source(1, text = "Edited wording")).sources.isEmpty())
        assertNotEquals(replyIdentity("ab", "c"), replyIdentity("a", "bc"))
    }

    @Test
    fun dismissalsArePerAnswerRevisionAndForgettingIsScopedToOnePhrase() {
        val first = source(1)
        val state = ReplyPatterns().add(first)
            .add(source(2, text = "double check and enhance!"))
            .add(source(3, route = "other profile"))
        val dismissed = ReplyDismissal(1, 8, now, "original")
        val vote = state.dismiss(dismissed, listOf(1L, 2L)).dismiss(dismissed.copy(at = now + 1), listOf(1L, 2L))
        assertEquals(listOf(0, 1, 1), vote.sources.map { it.dismissals })
        val revised = vote.dismiss(dismissed.copy(digest = "regenerated"), listOf(1L, 2L))
        assertEquals(listOf(0, 2, 2), revised.sources.map { it.dismissals })
        assertEquals(1, revised.dismissed.size)
        assertEquals(listOf(3), revised.forget(1).sources.map { it.reply })
        assertTrue(revised.add(first.copy(manual = true)).sources.all { it.dismissals == 0 })
    }

    @Test
    fun boundedHistoryRespectsAssistantClearAndShorterMemoryRetention() = runBlocking {
        val secrets = FakeSecrets()
        val vault = ReplyPredictionVault(secrets)
        val state = vault.update {
            (1..155).fold(it) { data, id ->
                data.add(source(id, now - id)).dismiss(ReplyDismissal(1, id, now - id, replyIdentity("answer $id")), emptyList())
            }
        }
        assertEquals(96, state.sources.size)
        assertEquals(48, state.dismissed.size)
        assertTrue(state.retained(now, 0, now).sources.isEmpty())
        assertTrue(state.retained(now + ASSIST_DAY, 1, 0).dismissed.isEmpty())
        assertTrue(state.retained(now + 41 * ASSIST_DAY, 365, 0).sources.isEmpty())
        assertTrue(state.retained(now + 39 * ASSIST_DAY, 0, 0).sources.isNotEmpty())
        assertTrue(state.retained(now - 300, 30, 0).sources.isEmpty())
    }

    @Test
    fun chatOnlyScopeSurvivesLaterChangesInConsent() {
        val restricted = source(2).copy(chatOnly = true)
        assertTrue(restricted.mayUseIn(restricted.chat, true))
        assertFalse(restricted.mayUseIn(null, false))
        assertFalse(restricted.mayUseIn(restricted.chat + 1, false))
        assertFalse(source(2).mayUseIn(7, true))
        assertTrue(source(2).mayUseIn(null, false))
    }

    @Test
    fun concurrentWritesAreSerializedAndFailedConsentIsNeverPublished() = runBlocking {
        val secrets = FakeSecrets()
        val vault = ReplyPredictionVault(secrets)
        val requests = (1..12).map { id -> async { vault.update { it.add(source(id)) } } }
        requests.awaitAll()
        val before = vault.read()
        assertEquals(12, before.sources.size)
        val revision = vault.settings.value.revision
        secrets.failWrite = true
        val failure = runCatching { vault.update { it.copy(learning = true) } }
        assertTrue(failure.isFailure)
        assertFalse(vault.settings.value.learning)
        assertEquals(revision, vault.settings.value.revision)
        assertEquals(before, ReplyPredictionVault(secrets).read())
    }

    @Test
    fun pausingClearingAndForgettingRevokePendingSendsWithoutDroppingOtherChats() = runBlocking {
        val secrets = FakeSecrets()
        val vault = ReplyPredictionVault(secrets)
        vault.update { it.copy(enabled = true, learning = true) }
        val first = vault.settings.value.learningRevision
        vault.update { it.add(source(1)) }
        vault.update { it.add(source(2)) }
        assertEquals(first, vault.settings.value.learningRevision)
        vault.update(cleared = true) { it.forget(1) }
        assertNotEquals(first, vault.settings.value.learningRevision)
        val forgotten = vault.settings.value.learningRevision
        vault.update(cleared = true) { it.copy(sources = emptyList()) }
        assertNotEquals(forgotten, vault.settings.value.learningRevision)
        val cleared = vault.settings.value.learningRevision
        vault.update { it.copy(learning = false) }
        vault.update { it.copy(learning = true) }
        assertNotEquals(cleared, vault.settings.value.learningRevision)
        val resumed = vault.settings.value.learningRevision
        secrets.failWrite = true
        assertTrue(runCatching { vault.update { it.copy(enabled = false) } }.isFailure)
        assertEquals(resumed, vault.settings.value.learningRevision)
        vault.reset()
        assertNotEquals(resumed, vault.settings.value.learningRevision)
    }
}
