package dev.chungjungsoo.gptmobile.data.agent

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/** Portable exercise of admission, checkpoint identity, research selection and opt-in team handoff. */
fun main() {
    for (line in generateSequence(::readlnOrNull)) {
        val request = Json.parseToJsonElement(line).jsonObject
        val level = request.getValue("level").jsonPrimitive.content
        val question = request.getValue("question").jsonPrimitive.content
        val ultra = level == "ULTRA"
        val effort = if (ultra) IntelligenceEffort.PRO else IntelligenceEffort.valueOf(level)
        val record = request.getValue("source").jsonPrimitive.content
        val evidence = listOf(
            IntelligenceResearchPacket.Observation("Data unavailable", false),
            IntelligenceResearchPacket.Observation("Weather overview and timetables.", true),
            IntelligenceResearchPacket.Observation(record, true),
            IntelligenceResearchPacket.Observation(record, true)
        )
        val start = System.nanoTime()
        val allocation = allocationFor(question, effort, level)
        val policy = IntelligenceExecutionPolicy.accept(
            task = question,
            effort = effort,
            owner = IntelligenceExecutionOwner.ORDINARY,
            routeKey = "host-fixture",
            hardToolCalls = effort.ordinaryToolCalls,
            requiredToolCalls = 1,
            outputTokens = allocation.output,
            maxAdvisoryCalls = effort.budget.advisoryCalls,
            acceptedAtMillis = 0
        )
        val restored = IntelligenceExecutionPolicy.restore(policy.receipt())
        val selected = IntelligenceResearchPacket.select(question, evidence, limit = allocation.reads)
        val packet = selected.joinToString("\n") { IntelligenceResearchPacket.excerpt(question, evidence[it].text, 512) }
        val brief = if (ultra) {
            UltraAgentPolicy.handoff(
                listOf(
                    DelegationStepCheckpoint("analyst", PlanStepState.COMPLETE, output = packet),
                    DelegationStepCheckpoint("critic", PlanStepState.COMPLETE, output = "Check against the cited record.")
                ),
                1024
            )
        } else {
            packet
        }
        val elapsed = System.nanoTime() - start
        println(
            buildJsonObject {
                put("level", level)
                put("elapsed_ns", elapsed)
                put("completed", policy.id == restored.id && restored.effectiveToolCalls >= 1)
                put("correct", selected.filter { evidence[it].successful } == listOf(2) && brief.contains(record) && (!ultra || brief.contains("critic")))
                put("packet", brief)
                put("searches", allocation.searches)
                put("reads", allocation.reads)
                put("parallelism", allocation.parallelism)
                put("answer_ceiling", policy.outputTokens)
                put("optional_deadline_ms", policy.optionalDeadlineMillis)
                put("review_passes", policy.reviewPasses)
                put("plan", policy.planningEnabled)
                put("review_ceiling", if (policy.reviewPasses == 0) 0 else policy.outputFor(IntelligenceWorkflowSession.REVIEW_ROLE))
            }
        )
    }
}
