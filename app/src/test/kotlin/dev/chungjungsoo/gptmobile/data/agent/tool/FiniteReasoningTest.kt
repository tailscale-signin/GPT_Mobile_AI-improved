package dev.chungjungsoo.gptmobile.data.agent.tool

import dev.chungjungsoo.gptmobile.data.agent.ToolContractValidation
import dev.chungjungsoo.gptmobile.data.agent.ToolResultContent
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FiniteReasoningTest {
    private fun calculate(task: String, input: String): JsonObject = runBlocking {
        val result = CalculatorTool(task = task).execute("verification", Json.parseToJsonElement(input).jsonObject)
        (result.content as ToolResultContent.Json).value.jsonObject.also { assertEquals(it.toString(), "error" in it, result.isError) }
    }

    @Test fun exclusiveLabelsPreserveAmbiguityAndContradiction() {
        val task = "Exactly one label is true. Which box contains the coin?"
        val premises = """{"logic":{"candidates":["A","B","C"],"true_for":[["B"],["A","C"],["A","B"]],"true_count":1}}"""
        assertTrue(ToolContractValidation.errors(Json.parseToJsonElement(premises), CalculatorTool(task = task).definition.inputSchema).isEmpty())
        val unique = calculate(task, premises)
        assertEquals("UNIQUE", unique.getValue("status").jsonPrimitive.content)
        assertEquals("""["C"]""", unique.getValue("consistent_candidates").toString())
        assertEquals("AMBIGUOUS", calculate(task, premises.replace(":1}", ":2}")).getValue("status").jsonPrimitive.content)
        assertEquals("INCONSISTENT", calculate(task, premises.replace(":1}", ":3}")).getValue("status").jsonPrimitive.content)
        assertTrue("error" in calculate(task, premises.replace("""["B"],""", """["D"],""")))
    }

    @Test fun optimumUsesDependenciesAndAvailableWorkers() {
        val task = "Which schedule finishes first on two workers?"
        val independent = """{"id":"C","duration":4,"after":[]}"""
        val problem = """{"schedule":{"workers":2,"tasks":[{"id":"A","duration":2,"after":[]},{"id":"B","duration":3,"after":["A"]},$independent]}}"""
        assertTrue(ToolContractValidation.errors(Json.parseToJsonElement(problem), CalculatorTool(task = task).definition.inputSchema).isEmpty())
        fun minimum(input: String) = calculate(task, input).getValue("minimum_duration").jsonPrimitive.content
        val result = calculate(task, problem)
        assertEquals("5", minimum(problem))
        assertEquals("""{"A":0,"B":2,"C":0}""", result.getValue("start_times").toString())
        assertEquals("9", minimum(problem.replace("workers\":2", "workers\":1")))
        val dependent = independent.replace("[]", """["B"]""")
        assertEquals("9", minimum(problem.replace(independent, dependent)))
        assertTrue("error" in calculate(task, problem.replace("""["A"]""", """["B"]""")))
        assertTrue("error" in calculate(task, problem.replace("""["A"]""", """["unknown"]""")))
    }

    @Test fun irrelevantSchemasAndUnadvertisedCalculationsAreExcluded() {
        fun names(task: String) = CalculatorTool(task = task).definition.inputSchema.getValue("properties").jsonObject.keys
        assertEquals(setOf("expression"), names("Calculate 4+2"))
        assertEquals(setOf("expression", "logic"), names("Check this truth table"))
        assertEquals(setOf("expression", "schedule"), names("Verify task dependencies"))
        assertFalse("error" in calculate("Calculate 4+2", """{"expression":"4+2"}"""))
        assertTrue("error" in calculate("Calculate 4+2", """{"logic":{}}"""))
        assertTrue("error" in calculate("Check this logic", """{"expression":"4+2","logic":{}}"""))
    }
}
