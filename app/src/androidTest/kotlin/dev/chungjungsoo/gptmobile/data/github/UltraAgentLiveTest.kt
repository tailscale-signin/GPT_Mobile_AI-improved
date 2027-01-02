package dev.chungjungsoo.gptmobile.data.github

import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.melo.gguf.GgufNative
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.DigestInputStream
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Runs against the actual shrunken app. A model receipt is never a GitHub acceptance decision. */
@RunWith(AndroidJUnit4::class)
class UltraAgentLiveTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    private fun input(extension: String) = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/ultra-agents.$extension")
    )

    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun JsonObject.field(key: String) = getValue(key).jsonPrimitive.content

    @Test(timeout = 360_000)
    fun everyNotebookReachesNativeInference() {
        val packet = input("json").bufferedReader().use { Json.parseToJsonElement(it.readText()).jsonObject }
        val expected = when (packet.field("model")) {
            "smol" -> "a1dfdc8bc860f56fa6b55de2b5406990ee7e7611f25b8a349d220dce6ad7b269"
            "qwen" -> "32f6f7ec659438377387f380b4d7709a5972dafa25363710fa01dfda1e5cb83c"
            else -> error("Unrecognized inference fixture")
        }
        val weights = File.createTempFile("ultra-agent", ".gguf", instrumentation.targetContext.cacheDir)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            DigestInputStream(input("gguf"), digest).use { source -> weights.outputStream().use { source.copyTo(it) } }
            assertEquals(expected, digest.digest().hex())
            val handle = GgufNative.load(weights.absolutePath.toByteArray(), 1024, 2, 0)
            try {
                exercise(handle, packet)
            } finally {
                GgufNative.unload(handle)
            }
        } finally {
            weights.delete()
        }
    }

    private fun exercise(handle: Long, packet: JsonObject) {
        val phase = packet.field("phase").toInt()
        require(phase in 0..1)
        val rows = packet.getValue("rows").jsonArray.map { it.jsonObject }
        val board = GitHubAgentNotebook.records(rows, packet.field("head"), true)
        val assignments = packet.getValue("assignments").jsonObject
        assertEquals(12, board.size)
        assertEquals(assignments.keys, board.map { it.id }.toSet())
        assertEquals(GitHubAgentRole.entries.toSet(), board.map { requireNotNull(it.notebook).role }.toSet())
        assertEquals(12, board.map { requireNotNull(it.notebook).goal }.toSet().size)
        assertTrue(GitHubAgentNotebook.records(rows, packet.field("head"), false).all { it.notebook == null })
        val seen = mutableSetOf<String>()
        for (agent in board) {
            val book = requireNotNull(agent.notebook)
            val assignment = assignments.getValue(agent.id).jsonObject
            assertEquals(agent.id, assignment.field("instance"))
            assertEquals(book.role.name.lowercase(), assignment.field("role"))
            assertEquals(book.goal, assignment.field("goal"))
            assertEquals(book.tasks, assignment.getValue("tasks").jsonArray.map { it.jsonPrimitive.content })
            assertEquals(book.next, assignment.field("next_task"))
            assertEquals(book.tasks.last(), assignment.field("exit_condition"))
            assertEquals("ADVISORY_ONLY", assignment.field("authority"))
            assertEquals(phase, book.index)
            assertEquals(phase, book.observations)
            assertEquals(phase, book.failures)
            assertEquals(if (phase == 0) emptyList<String>() else listOf("Failed"), book.recent)
            val memory = assignment.getValue("personal_memory") as JsonArray
            assertEquals(phase, memory.size)
            val recalled = if (phase == 0) {
                "empty"
            } else {
                val entry = memory.single().jsonObject
                assertEquals("FAILED", entry.field("state"))
                assertTrue("recovery" in assignment)
                entry.getValue("references").jsonArray.single().jsonPrimitive.content.also { assertTrue(seen.add(it)) }
            }
            generate(handle, packet, assignment, recalled)
        }
    }

    private fun generate(handle: Long, packet: JsonObject, assignment: JsonObject, recalled: String) {
        val op = GgufNative.nextOperationId()
        val output = ByteArrayOutputStream()
        val question = "Give one concrete next step for this engineering assignment. Use the goal, task list and personal memory.\n$assignment"
        GgufNative.prepareOperation(handle, op)
        val usage = GgufNative.generateBudgeted(
            handle, arrayOf("user"), arrayOf(question.toByteArray()), 16, 1, 1f, 0f,
            { bytes ->
                output.write(bytes)
                true
            },
            null, 16, op
        )
        assertEquals(19, usage.size)
        assertEquals(op, usage[12])
        assertTrue(usage[0] > 0 && usage[1] in 1L..16L && usage[4] in 0L..1L)
        assertEquals(usage[0], usage[5] + usage[6])
        assertTrue(output.toString("UTF-8").isNotBlank())
        val identity = GgufNative.generationPromptIdentity(handle, op)
        val answer = MessageDigest.getInstance("SHA-256").digest(output.toByteArray()).hex()
        val receipt = listOf(
            packet.field("nonce"),
            packet.field("model"),
            packet.field("phase"),
            assignment.field("instance"),
            identity,
            answer,
            usage[1].toString(),
            recalled
        ).joinToString("|")
        instrumentation.sendStatus(2, Bundle().apply { putString("ultra", receipt) })
    }
}
