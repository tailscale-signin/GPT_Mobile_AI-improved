package dev.chungjungsoo.gptmobile.data.backup

import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.ResponseDetail
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettings
import dev.chungjungsoo.gptmobile.data.model.ConversationCombinedSettingsSerializer
import dev.chungjungsoo.gptmobile.data.model.FeatureSettingsJson
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationCombinedPortableTest {
    private val current = """{"edgeFades":false,"futureGlobal":{"keep":1},"conversationIdentities":{"4":"local"},"conversationCombined":{"4":{"effort":0,"revision":5}}}"""
    private fun snapshot(identity: String = "remote", effort: Int = 100) = ConversationCombinedPortableSnapshot(conversations = listOf(PortableConversationCombinedSettings(identity, 4, ConversationCombinedSettings(effort = effort))))

    @Test fun conversationsOnlyRestoreCarriesPolicyWithoutGenericPreferences() {
        val restored = ConversationCombinedPortable.restore(current, null, snapshot(), mapOf(4 to 4), setOf(4), false)
        val decoded = FeatureSettingsJson.decode(restored)
        assertEquals("remote", decoded.conversationIdentities[4])
        assertEquals(100, decoded.conversationCombined.getValue(4).effort)
        assertFalse(decoded.edgeFades)
        assertEquals(Json.parseToJsonElement("""{"keep":1}"""), Json.parseToJsonElement(restored).jsonObject["futureGlobal"])
    }

    @Test fun settingsOnlyNeverAttachesByReusedIntegerId() {
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, "{}", snapshot(), null, setOf(4), true))
        assertEquals("local", restored.conversationIdentities[4])
        assertEquals(0, restored.conversationCombined.getValue(4).effort)
        assertEquals(100, restored.deferredConversationCombined.getValue("remote").effort)
    }

    @Test fun settingsOnlyMatchesStableIdentityAndInvalidatesStaleDraftRevision() {
        val matching = current.replace("\"4\":\"local\"", "\"99\":\"remote\"").replace("\"4\":{\"effort\"", "\"99\":{\"effort\"")
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(matching, "{}", snapshot(), null, setOf(99), true))
        assertFalse(4 in restored.conversationCombined)
        assertEquals(100, restored.conversationCombined.getValue(99).effort)
        assertEquals(6L, restored.conversationCombined.getValue(99).revision)
        assertTrue(restored.deferredConversationCombined.isEmpty())
    }

    @Test fun settingsOnlyIndexesLiveIdentitiesOnceForBothPoliciesAndPreferences() {
        val count = 300
        val identities = (1..count).joinToString { """"${it + count}":"chat-$it"""" }
        val local = """{"conversationIdentities":{$identities}}"""
        val records = (1..count).map {
            PortableConversationCombinedSettings("chat-$it", it, ConversationCombinedSettings(effort = 75), IntelligenceEffort.PRO, ResponseDetail.DETAILED)
        }
        val live = (count + 1..count * 2).toSet()
        // Count lookups rather than relying on device timing to detect a full scan per record.
        var lookups = 0
        val ids = object : Set<Int> by live {
            override fun contains(element: Int): Boolean {
                lookups++
                return element in live
            }
        }
        val portable = ConversationCombinedPortableSnapshot(conversations = records)
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, null, portable, null, ids, true))
        assertEquals(live, restored.conversationCombined.keys)
        assertEquals(live, restored.conversationIntelligenceEffort.keys)
        assertEquals(live, restored.conversationAnswerDetail.keys)
        assertTrue("Matching $count records needed $lookups live chat lookups", lookups <= count * 3)
    }

    @Test fun legacySettingsOnlyDefersAmbiguousIdentitiesAndIgnoresStaleDuplicates() {
        val local = """{"conversationIdentities":{"7":"shared","8":"shared","9":"shared","10":"unique","11":"unique"}}"""
        val incoming = """{"conversationIdentities":{"1":"shared","2":"unique"},"conversationCombined":{"1":{"effort":75},"2":{"effort":100}},"conversationIntelligenceEffort":{"1":"DEEP","2":"FAST"},"conversationAnswerDetail":{"1":"DETAILED","2":"CONCISE"}}"""
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, null, null, setOf(7, 8, 9, 10), true))
        assertEquals(100, restored.conversationCombined.getValue(10).effort)
        assertEquals(setOf(10), restored.conversationCombined.keys)
        assertEquals(mapOf(10 to IntelligenceEffort.FAST), restored.conversationIntelligenceEffort)
        assertEquals(mapOf(10 to ResponseDetail.CONCISE), restored.conversationAnswerDetail)
        assertEquals(75, restored.deferredConversationCombined.getValue("shared").effort)
        assertEquals(mapOf("shared" to "DEEP"), restored.deferredConversationIntelligenceEffort)
        assertEquals(mapOf("shared" to "DETAILED"), restored.deferredConversationAnswerDetail)
    }

    @Test fun explicitIdRemappingPreservesFutureSchemaPayload() {
        val future = Json.decodeFromString(ConversationCombinedSettingsSerializer, """{"schemaVersion":8,"effort":{"next":true},"opaque":[1,2]}""")
        val portable = snapshot().copy(conversations = listOf(PortableConversationCombinedSettings("future", 4, future)))
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, null, portable, mapOf(4 to 12), setOf(12), false))
        assertEquals("future", restored.conversationIdentities[12])
        assertEquals(future.preservedFields, restored.conversationCombined.getValue(12).preservedFields)
        assertFalse(4 in restored.conversationCombined)
    }

    @Test fun legacyIntegerPoliciesAreDeferredUnlessTheirConversationsAreRestored() {
        val incoming = """{"conversationCombined":{"4":{"effort":75}}}"""
        val settingsOnly = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, incoming, null, null, setOf(4), true))
        assertEquals(0, settingsOnly.conversationCombined.getValue(4).effort)
        assertEquals(75, settingsOnly.deferredConversationCombined.values.single().effort)
        val full = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, incoming, null, mapOf(4 to 7), setOf(7), true))
        assertEquals(75, full.conversationCombined.getValue(7).effort)
    }

    @Test fun deferredSettingsAttachWhenTheirConversationArrivesLater() {
        val deferred = ConversationCombinedPortable.restore(current, null, snapshot(), null, setOf(4), true)
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, null, snapshot(effort = 25), mapOf(4 to 9), setOf(9), false))
        assertEquals(100, restored.conversationCombined.getValue(9).effort)
        assertTrue(restored.deferredConversationCombined.isEmpty())
    }

    @Test fun legacyConversationsOnlyImportDoesNotBorrowLocalPolicyForSameInteger() {
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, null, null, mapOf(4 to 4), setOf(4), false))
        assertEquals(50, restored.conversationCombined.getValue(4).effort)
        assertTrue(restored.conversationIdentities.getValue(4) != "local")
    }

    @Test fun incomingGlobalChangesAndFutureFieldsSurviveScopedPolicyRestore() {
        val incoming = """{"edgeFades":true,"newGlobal":{"nested":9}}"""
        val restored = ConversationCombinedPortable.restore(current, incoming, snapshot(), null, setOf(4), true, baseRaw = incoming)
        assertTrue(FeatureSettingsJson.decode(restored).edgeFades)
        assertEquals(Json.parseToJsonElement("""{"nested":9}"""), Json.parseToJsonElement(restored).jsonObject["newGlobal"])
        assertEquals(0, FeatureSettingsJson.decode(restored).conversationCombined.getValue(4).effort)
    }

    @Test fun duplicateAndFuturePortableSchemasFailBeforeRestore() {
        assertTrue(runCatching { ConversationCombinedPortable.validate(snapshot().copy(schemaVersion = 2)) }.isFailure)
        val one = snapshot().conversations.single()
        assertTrue(runCatching { ConversationCombinedPortable.validate(snapshot().copy(conversations = listOf(one, one.copy(sourceChatId = 5)))) }.isFailure)
    }

    @Test fun exportPersistsStableIdentitiesAndRetainsBothControls() {
        val raw = ConversationCombinedPortable.ensureIdentities("""{"conversationCombined":{"8":{"collectionBias":75,"effort":100}}}""", setOf(8))
        val first = ConversationCombinedPortable.capture(raw, setOf(8))
        val second = ConversationCombinedPortable.capture(ConversationCombinedPortable.ensureIdentities(raw, setOf(8)), setOf(8))
        assertEquals(first, second)
        assertEquals(75, first.conversations.single().settings.collectionBias)
        assertEquals(100, first.conversations.single().settings.effort)
    }

    @Test fun effortRoundTripsAllLevelsWithRemappingAndWithoutGenericSettings() {
        IntelligenceEffort.entries.take(6).forEach { effort ->
            val raw = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"${effort.name}"}}"""
            val portable = ConversationCombinedPortable.capture(raw, setOf(4))
            assertEquals(effort, portable.conversations.single().intelligenceEffort)
            val encoded = Json.encodeToString(ConversationCombinedPortableSnapshot.serializer(), portable)
            val decoded = Json.decodeFromString(ConversationCombinedPortableSnapshot.serializer(), encoded)
            val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, null, decoded, mapOf(4 to 12), setOf(12), false))
            assertEquals(mapOf(12 to effort), restored.conversationIntelligenceEffort)
            assertEquals("remote", restored.conversationIdentities[12])
        }
    }

    @Test fun settingsOnlyEffortRequiresLiveIdentityAndPreservesUnrelatedLocalChoice() {
        val local = """{"conversationIdentities":{"4":"local","9":"remote","10":"deleted"},"conversationIntelligenceEffort":{"4":"FAST","9":"DEEP","10":"INSTANT"}}"""
        val records = listOf(
            PortableConversationCombinedSettings("remote", 4, ConversationCombinedSettings(), IntelligenceEffort.PRO),
            PortableConversationCombinedSettings("deleted", 10, ConversationCombinedSettings(), IntelligenceEffort.PRO)
        )
        val portable = ConversationCombinedPortableSnapshot(conversations = records)
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, null, portable, null, setOf(4, 9), true))
        assertEquals(mapOf(4 to IntelligenceEffort.FAST, 9 to IntelligenceEffort.PRO), restored.conversationIntelligenceEffort)
        val unrelated = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, null, snapshot(), null, setOf(4, 9), true))
        assertEquals(mapOf(4 to IntelligenceEffort.FAST, 9 to IntelligenceEffort.DEEP), unrelated.conversationIntelligenceEffort)
    }

    @Test fun legacyEffortUsesExplicitRemapOrStableIdentityNeverRawIntegerCoincidence() {
        val raw = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"}}"""
        val local = """{"conversationIdentities":{"4":"local"},"conversationIntelligenceEffort":{"4":"FAST"}}"""
        val settingsOnly = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, raw, null, null, setOf(4), true))
        assertEquals(mapOf(4 to IntelligenceEffort.FAST), settingsOnly.conversationIntelligenceEffort)
        val full = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, raw, snapshot(), mapOf(4 to 12), setOf(12), true))
        assertEquals(mapOf(12 to IntelligenceEffort.PRO), full.conversationIntelligenceEffort)
        val mismatch = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, raw, snapshot(identity = "other"), mapOf(4 to 12), setOf(12), true))
        assertTrue(mismatch.conversationIntelligenceEffort.isEmpty())
        val legacy = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, raw, null, mapOf(4 to 12), setOf(12), true))
        assertEquals(mapOf(12 to IntelligenceEffort.PRO), legacy.conversationIntelligenceEffort)
        val absent = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, null, snapshot(), mapOf(4 to 4), setOf(4), false))
        assertTrue(absent.conversationIntelligenceEffort.isEmpty())
    }

    @Test fun pendingDeletionCannotExportOrOverwriteEffort() {
        val raw = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"},"combinedSettingsDeletions":{"4":"remote"}}"""
        val portable = ConversationCombinedPortable.capture(raw, setOf(4))
        assertEquals(null, portable.conversations.single().intelligenceEffort)
        val requested = portable.copy(conversations = listOf(portable.conversations.single().copy(intelligenceEffort = IntelligenceEffort.FAST)))
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(raw, null, requested, null, setOf(4), true))
        assertEquals(mapOf(4 to IntelligenceEffort.PRO), restored.conversationIntelligenceEffort)
    }

    @Test fun settingsFirstEffortSurvivesSerializationAndLaterConversationRemappingAtEveryLevel() {
        IntelligenceEffort.entries.take(6).forEach { effort ->
            val selected = snapshot().let { portable -> portable.copy(conversations = portable.conversations.map { it.copy(intelligenceEffort = effort) }) }
            val deferred = ConversationCombinedPortable.restore(current, null, selected, null, setOf(4), false)
            val decoded = FeatureSettingsJson.decode(deferred)
            assertTrue(decoded.conversationIntelligenceEffort.isEmpty())
            assertEquals(effort.name, decoded.deferredConversationIntelligenceEffort["remote"])
            val older = snapshot(effort = 25).let { portable -> portable.copy(conversations = portable.conversations.map { it.copy(intelligenceEffort = IntelligenceEffort.FAST) }) }
            val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, null, older, mapOf(4 to 19), setOf(19), false))
            assertEquals(mapOf(19 to effort), restored.conversationIntelligenceEffort)
            assertEquals("remote", restored.conversationIdentities[19])
            assertTrue(restored.deferredConversationIntelligenceEffort.isEmpty())
            assertEquals(100, restored.conversationCombined.getValue(19).effort)
            assertEquals(Json.parseToJsonElement("""{"keep":1}"""), Json.parseToJsonElement(deferred).jsonObject["futureGlobal"])
        }
    }

    @Test fun legacySettingsFirstEffortDefersByIdentityWithoutInventingACombinedPolicy() {
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"}}"""
        val deferred = ConversationCombinedPortable.restore(current, incoming, null, null, setOf(4), false)
        val decoded = FeatureSettingsJson.decode(deferred)
        assertEquals(mapOf("remote" to "PRO"), decoded.deferredConversationIntelligenceEffort)
        assertEquals(0, decoded.conversationCombined.getValue(4).effort)
        assertTrue(decoded.deferredConversationCombined.isEmpty())
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, null, snapshot(), mapOf(4 to 9), setOf(9), false))
        assertEquals(mapOf(9 to IntelligenceEffort.PRO), restored.conversationIntelligenceEffort)
    }

    @Test fun deferredEffortNeverAttachesToAReusedIntegerOrDuplicateLiveIdentity() {
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"}}"""
        val local = """{"conversationIdentities":{"4":"local"},"conversationIntelligenceEffort":{"4":"FAST"}}"""
        val deferred = ConversationCombinedPortable.restore(local, incoming, null, null, setOf(4), false)
        assertEquals(mapOf(4 to IntelligenceEffort.FAST), FeatureSettingsJson.decode(deferred).conversationIntelligenceEffort)
        val unrelated = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, null, snapshot(identity = "replacement"), mapOf(4 to 4), setOf(4), false))
        assertTrue(unrelated.conversationIntelligenceEffort.isEmpty())
        assertEquals(mapOf("remote" to "PRO"), unrelated.deferredConversationIntelligenceEffort)
        val duplicate = """{"conversationIdentities":{"9":"remote","10":"remote"},"conversationIntelligenceEffort":{"9":"FAST","10":"DEEP"}}"""
        val ambiguous = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(duplicate, incoming, null, null, setOf(9, 10), false))
        assertEquals(mapOf(9 to IntelligenceEffort.FAST, 10 to IntelligenceEffort.DEEP), ambiguous.conversationIntelligenceEffort)
        assertEquals(mapOf("remote" to "PRO"), ambiguous.deferredConversationIntelligenceEffort)
    }

    @Test fun newerMatchingSettingsConsumeTheOlderDeferredEffort() {
        val local = """{"conversationIdentities":{"9":"remote"},"conversationIntelligenceEffort":{"9":"FAST"},"deferredConversationIntelligenceEffort":{"remote":"INSTANT","unrelated":"DEEP"}}"""
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"}}"""
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, null, null, setOf(9), false))
        assertEquals(mapOf(9 to IntelligenceEffort.PRO), restored.conversationIntelligenceEffort)
        assertEquals(mapOf("unrelated" to "DEEP"), restored.deferredConversationIntelligenceEffort)
    }

    @Test fun partiallyRestoredSnapshotDefersTheUnrestoredConversationsEffort() {
        val portable = ConversationCombinedPortableSnapshot(
            conversations = listOf(
                PortableConversationCombinedSettings("remote", 4, ConversationCombinedSettings(), IntelligenceEffort.DEEP),
                PortableConversationCombinedSettings("later", 5, ConversationCombinedSettings(), IntelligenceEffort.PRO)
            )
        )
        val first = ConversationCombinedPortable.restore(current, null, portable, mapOf(4 to 9), setOf(9), false)
        val decoded = FeatureSettingsJson.decode(first)
        assertEquals(mapOf(9 to IntelligenceEffort.DEEP), decoded.conversationIntelligenceEffort)
        assertEquals(mapOf("later" to "PRO"), decoded.deferredConversationIntelligenceEffort)
        val second = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(first, null, portable, mapOf(5 to 12), setOf(12), false))
        assertEquals(mapOf(12 to IntelligenceEffort.PRO), second.conversationIntelligenceEffort)
        assertFalse("later" in second.deferredConversationIntelligenceEffort)
    }

    @Test fun pendingDeletionDiscardsDeferredEffortWithoutChangingExistingOrOtherIdentityChoices() {
        val local = """{"conversationIdentities":{"9":"remote"},"conversationIntelligenceEffort":{"9":"FAST"},"combinedSettingsDeletions":{"9":"remote"},"deferredConversationIntelligenceEffort":{"remote":"PRO","other":"DEEP"}}"""
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"},"deferredConversationIntelligenceEffort":{"remote":"PRO"}}"""
        val settingsOnly = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, null, null, setOf(9), false))
        assertEquals(mapOf(9 to IntelligenceEffort.FAST), settingsOnly.conversationIntelligenceEffort)
        assertEquals(mapOf("other" to "DEEP"), settingsOnly.deferredConversationIntelligenceEffort)
        val full = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, snapshot(), mapOf(4 to 12), setOf(12), false))
        assertTrue(full.conversationIntelligenceEffort.isEmpty())
        assertEquals(mapOf("other" to "DEEP"), full.deferredConversationIntelligenceEffort)
        val deletingIncoming = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"},"combinedSettingsDeletions":{"4":"remote"},"deferredConversationIntelligenceEffort":{"remote":"PRO"}}"""
        val deferred = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, deletingIncoming, snapshot(), null, setOf(4), false))
        assertTrue(deferred.deferredConversationIntelligenceEffort.isEmpty())
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, deletingIncoming, snapshot(), mapOf(4 to 12), setOf(12), false))
        assertTrue(restored.conversationIntelligenceEffort.isEmpty())
    }

    @Test fun futureDeferredEffortNamesRemainDormantAndRoundTrippable() {
        val incoming = """{"deferredConversationIntelligenceEffort":{"remote":"FUTURE_EFFORT"},"futureGlobal":{"keep":2}}"""
        val deferred = ConversationCombinedPortable.restore(current, incoming, null, null, setOf(4), true)
        val restoredRaw = ConversationCombinedPortable.restore(deferred, null, snapshot(), mapOf(4 to 19), setOf(19), false)
        val restored = FeatureSettingsJson.decode(restoredRaw)
        assertTrue(restored.conversationIntelligenceEffort.isEmpty())
        assertEquals(mapOf("remote" to "FUTURE_EFFORT"), restored.deferredConversationIntelligenceEffort)
        assertEquals(Json.parseToJsonElement("""{"keep":2}"""), Json.parseToJsonElement(restoredRaw).jsonObject["futureGlobal"])
    }

    @Test fun legacyConversationImportUsesItsStableIdentityToConsumeDeferredEffort() {
        val newerSettings = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"PRO"}}"""
        val deferred = ConversationCombinedPortable.restore(current, newerSettings, null, null, setOf(4), false)
        val olderConversationSettings = """{"conversationIdentities":{"4":"remote"},"conversationIntelligenceEffort":{"4":"FAST"}}"""
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, olderConversationSettings, null, mapOf(4 to 19), setOf(19), false))
        assertEquals(mapOf(19 to IntelligenceEffort.PRO), restored.conversationIntelligenceEffort)
        assertEquals(mapOf(19 to "remote"), restored.conversationIdentities)
        assertTrue(restored.deferredConversationIntelligenceEffort.isEmpty())
    }

    @Test fun legacyConversationImportRejectsDuplicateIncomingStableIdentities() {
        val incoming = """{"conversationIdentities":{"4":"remote","5":"remote"},"conversationIntelligenceEffort":{"4":"PRO","5":"FAST"}}"""
        assertTrue(runCatching { ConversationCombinedPortable.restore(current, incoming, null, mapOf(4 to 9, 5 to 10), setOf(9, 10), false) }.isFailure)
    }

    @Test fun partialConversationImportDoesNotOverwriteANewerUnrestoredEffort() {
        val local = """{"deferredConversationIntelligenceEffort":{"later":"PRO"}}"""
        val portable = ConversationCombinedPortableSnapshot(
            conversations = listOf(
                PortableConversationCombinedSettings("remote", 4, ConversationCombinedSettings(), IntelligenceEffort.DEEP),
                PortableConversationCombinedSettings("later", 5, ConversationCombinedSettings(), IntelligenceEffort.FAST)
            )
        )
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, null, portable, mapOf(4 to 9), setOf(9), false))
        assertEquals(mapOf(9 to IntelligenceEffort.DEEP), restored.conversationIntelligenceEffort)
        assertEquals(mapOf("later" to "PRO"), restored.deferredConversationIntelligenceEffort)
    }

    @Test fun settingsFirstAnswerDetailSurvivesSerializationAndWinsTheLaterOlderPayload() {
        for (detail in ResponseDetail.entries) {
            val selected = snapshot().let { it.copy(conversations = it.conversations.map { record -> record.copy(answerDetail = detail) }) }
            val deferred = ConversationCombinedPortable.restore(current, null, selected, null, setOf(4), false)
            val decoded = FeatureSettingsJson.decode(deferred)
            assertTrue(decoded.conversationAnswerDetail.isEmpty())
            assertTrue(decoded.conversationIntelligenceEffort.isEmpty())
            assertEquals(mapOf("remote" to detail.name), decoded.deferredConversationAnswerDetail)
            val roundTripped = FeatureSettingsJson.merge(deferred, decoded, decoded.copy(edgeFades = true))
            val olderDetail = if (detail == ResponseDetail.DETAILED) ResponseDetail.CONCISE else ResponseDetail.DETAILED
            val older = snapshot(effort = 25).let { it.copy(conversations = it.conversations.map { record -> record.copy(answerDetail = olderDetail) }) }
            val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(roundTripped, null, older, mapOf(4 to 19), setOf(19), false))
            assertEquals(mapOf(19 to detail), restored.conversationAnswerDetail)
            assertEquals("remote", restored.conversationIdentities[19])
            assertTrue(restored.deferredConversationAnswerDetail.isEmpty())
            assertTrue(restored.conversationIntelligenceEffort.isEmpty())
            assertEquals(100, restored.conversationCombined.getValue(19).effort)
            assertEquals(Json.parseToJsonElement("""{"keep":1}"""), Json.parseToJsonElement(roundTripped).jsonObject["futureGlobal"])
        }
    }

    @Test fun legacyDetailOnlySettingsDeferByIdentityWithoutInventingAnEffortOrCombinedPolicy() {
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationAnswerDetail":{"4":"DETAILED"}}"""
        val deferred = ConversationCombinedPortable.restore(current, incoming, null, null, setOf(4), false)
        val decoded = FeatureSettingsJson.decode(deferred)
        assertEquals(mapOf("remote" to "DETAILED"), decoded.deferredConversationAnswerDetail)
        assertTrue(decoded.conversationAnswerDetail.isEmpty())
        assertTrue(decoded.conversationIntelligenceEffort.isEmpty())
        assertTrue(decoded.deferredConversationCombined.isEmpty())
        val older = """{"conversationIdentities":{"4":"remote"},"conversationAnswerDetail":{"4":"CONCISE"}}"""
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, older, null, mapOf(4 to 9), setOf(9), false))
        assertEquals(mapOf(9 to ResponseDetail.DETAILED), restored.conversationAnswerDetail)
        assertTrue(restored.deferredConversationAnswerDetail.isEmpty())
    }

    @Test fun deferredAnswerDetailNeverAttachesToReusedIntegersOrDuplicateLiveIdentities() {
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationAnswerDetail":{"4":"DETAILED"}}"""
        val local = """{"conversationIdentities":{"4":"local"},"conversationAnswerDetail":{"4":"CONCISE"}}"""
        val deferred = ConversationCombinedPortable.restore(local, incoming, null, null, setOf(4), false)
        assertEquals(mapOf(4 to ResponseDetail.CONCISE), FeatureSettingsJson.decode(deferred).conversationAnswerDetail)
        val unrelated = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(deferred, null, snapshot(identity = "replacement"), mapOf(4 to 4), setOf(4), false))
        assertTrue(unrelated.conversationAnswerDetail.isEmpty())
        assertEquals(mapOf("remote" to "DETAILED"), unrelated.deferredConversationAnswerDetail)
        val duplicate = """{"conversationIdentities":{"9":"remote","10":"remote"},"conversationAnswerDetail":{"9":"CONCISE","10":"NORMAL"}}"""
        val ambiguous = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(duplicate, incoming, null, null, setOf(9, 10), false))
        assertEquals(mapOf(9 to ResponseDetail.CONCISE, 10 to ResponseDetail.NORMAL), ambiguous.conversationAnswerDetail)
        assertEquals(mapOf("remote" to "DETAILED"), ambiguous.deferredConversationAnswerDetail)
    }

    @Test fun matchingDetailOnlySettingsConsumeOlderDeferredDetailAndPreserveEffort() {
        val local = """{"conversationIdentities":{"9":"remote"},"conversationIntelligenceEffort":{"9":"DEEP"},"conversationAnswerDetail":{"9":"NORMAL"},"deferredConversationAnswerDetail":{"remote":"CONCISE","other":"DETAILED"}}"""
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationAnswerDetail":{"4":"DETAILED"}}"""
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, null, null, setOf(9), false))
        assertEquals(mapOf(9 to ResponseDetail.DETAILED), restored.conversationAnswerDetail)
        assertEquals(mapOf(9 to IntelligenceEffort.DEEP), restored.conversationIntelligenceEffort)
        assertEquals(mapOf("other" to "DETAILED"), restored.deferredConversationAnswerDetail)
    }

    @Test fun partialRestorePreservesTheNewerDetailForAnUnrestoredConversation() {
        val local = """{"deferredConversationAnswerDetail":{"later":"DETAILED"}}"""
        val portable = ConversationCombinedPortableSnapshot(
            conversations = listOf(
                PortableConversationCombinedSettings("remote", 4, ConversationCombinedSettings(), answerDetail = ResponseDetail.CONCISE),
                PortableConversationCombinedSettings("later", 5, ConversationCombinedSettings(), answerDetail = ResponseDetail.NORMAL)
            )
        )
        val first = ConversationCombinedPortable.restore(local, null, portable, mapOf(4 to 9), setOf(9), false)
        val decoded = FeatureSettingsJson.decode(first)
        assertEquals(mapOf(9 to ResponseDetail.CONCISE), decoded.conversationAnswerDetail)
        assertEquals(mapOf("later" to "DETAILED"), decoded.deferredConversationAnswerDetail)
        val second = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(first, null, portable, mapOf(5 to 12), setOf(12), false))
        assertEquals(mapOf(12 to ResponseDetail.DETAILED), second.conversationAnswerDetail)
        assertFalse("later" in second.deferredConversationAnswerDetail)
    }

    @Test fun pendingDeletionPreventsDeferredDetailPromotionAndExport() {
        val local = """{"conversationIdentities":{"9":"remote"},"conversationAnswerDetail":{"9":"CONCISE"},"combinedSettingsDeletions":{"9":"remote"},"deferredConversationAnswerDetail":{"remote":"DETAILED","other":"NORMAL"}}"""
        val incoming = """{"conversationIdentities":{"4":"remote"},"conversationAnswerDetail":{"4":"DETAILED"},"deferredConversationAnswerDetail":{"remote":"DETAILED"}}"""
        val settingsOnly = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, null, null, setOf(9), false))
        assertEquals(mapOf(9 to ResponseDetail.CONCISE), settingsOnly.conversationAnswerDetail)
        assertEquals(mapOf("other" to "NORMAL"), settingsOnly.deferredConversationAnswerDetail)
        val full = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(local, incoming, snapshot(), mapOf(4 to 12), setOf(12), false))
        assertTrue(full.conversationAnswerDetail.isEmpty())
        assertEquals(mapOf("other" to "NORMAL"), full.deferredConversationAnswerDetail)
        val deletingIncoming = """{"conversationIdentities":{"4":"remote"},"conversationAnswerDetail":{"4":"DETAILED"},"combinedSettingsDeletions":{"4":"remote"},"deferredConversationAnswerDetail":{"remote":"DETAILED"}}"""
        assertEquals(null, ConversationCombinedPortable.capture(deletingIncoming, setOf(4)).conversations.single().answerDetail)
        val deferred = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, deletingIncoming, snapshot(), null, setOf(4), false))
        assertTrue(deferred.deferredConversationAnswerDetail.isEmpty())
        val restored = FeatureSettingsJson.decode(ConversationCombinedPortable.restore(current, deletingIncoming, snapshot(), mapOf(4 to 12), setOf(12), false))
        assertTrue(restored.conversationAnswerDetail.isEmpty())
    }

    @Test fun futureDeferredAnswerDetailRemainsDormantAndRoundTrippable() {
        val incoming = """{"deferredConversationAnswerDetail":{"remote":"FUTURE_DETAIL"},"futureGlobal":{"keep":2}}"""
        val deferred = ConversationCombinedPortable.restore(current, incoming, null, null, setOf(4), true)
        val restoredRaw = ConversationCombinedPortable.restore(deferred, null, snapshot(), mapOf(4 to 19), setOf(19), false)
        val restored = FeatureSettingsJson.decode(restoredRaw)
        assertTrue(restored.conversationAnswerDetail.isEmpty())
        assertEquals(mapOf("remote" to "FUTURE_DETAIL"), restored.deferredConversationAnswerDetail)
        val roundTripped = FeatureSettingsJson.merge(restoredRaw, restored, restored.copy(edgeFades = false))
        assertEquals(mapOf("remote" to "FUTURE_DETAIL"), FeatureSettingsJson.decode(roundTripped).deferredConversationAnswerDetail)
        assertEquals(Json.parseToJsonElement("""{"keep":2}"""), Json.parseToJsonElement(roundTripped).jsonObject["futureGlobal"])
    }
}
