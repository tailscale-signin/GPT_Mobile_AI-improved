package dev.chungjungsoo.gptmobile.data.rag

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryLearningTest {
    @Test fun installationTokensCannotBecomeExplicitOrModelSelectedMemories() {
        val stateless = "ghs_" + "12345_" + "header_a-".repeat(16) + "." + "payload_b-".repeat(20) + "." + "signature_c-".repeat(16)
        for (token in listOf(stateless, "ghs_" + "A".repeat(36))) {
            val source = "Remember that my deployment handle is $token"
            val observation = buildJsonObject {
                put("quote", source)
                put("kind", "profile")
            }
            val proposal = buildJsonObject {
                put("observations", JsonArray(listOf(observation)))
            }
            assertTrue(MemoryLearning.statements(source).isEmpty())
            assertTrue(MemoryLearning.extract(source, 100).isEmpty())
            assertTrue(MemoryLearning.modelObservations(source, proposal, 100).isEmpty())
            assertTrue(RecurringTopicLearning.observe(emptyList(), source, 1, 2, "personal", 1000).isEmpty())
        }
        val safe = "Remember that my favorite editor is Vim"
        assertEquals(listOf(safe), MemoryLearning.statements(safe))
        assertFalse(MemoryLearning.extract(safe, 100).isEmpty())
    }
}
