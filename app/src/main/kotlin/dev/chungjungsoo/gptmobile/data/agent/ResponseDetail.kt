package dev.chungjungsoo.gptmobile.data.agent

import dev.chungjungsoo.gptmobile.data.github.GitHubRequestMaterial
import kotlinx.serialization.Serializable

/** An explicit instruction on the current turn takes precedence over remembered style. */
@Serializable
enum class ResponseDetail {
    CONCISE,
    NORMAL,
    DETAILED;

    fun instruction(): String = when (this) {
        CONCISE -> "The current request asks for a concise answer. Give the direct answer with only the supporting detail needed to preserve its requested scope, evidence and qualifications. Explicit word limits, item counts and formats still apply."
        DETAILED -> "The current request asks for a detailed answer. Develop the requested reasoning, evidence and useful examples while avoiding repetition. Explicit word limits, item counts and formats still apply."
        NORMAL -> ""
    }

    /** Default length never replaces the current request or reduces required checking. */
    fun preferenceInstruction(request: String): String = if (from(request) != NORMAL) {
        ""
    } else {
        when (this) {
            CONCISE -> "The answer-length preference is concise. Keep the final answer brief while preserving requested scope, evidence and qualifications. Do not reduce the depth of checking because the answer is short. Explicit turn instructions take precedence."
            DETAILED -> "The answer-length preference is detailed. Develop the relevant explanation, supporting evidence and useful examples without repetition. Start with the direct answer, also for a simple question, then add the background and context the evidence supports. Greetings, arithmetic and other self-contained requests need no added context. Additional length must not stand in for checking. Explicit turn instructions take precedence."
            NORMAL -> ""
        }
    }

    companion object {
        /** Resolve automatic style only for a fresh message; accepted retries keep their saved value. */
        fun forNewMessage(effort: IntelligenceEffort?, preference: ResponseDetail?, voiceResponse: Boolean = false): ResponseDetail? =
            preference ?: if (voiceResponse) null else forEffort(effort)

        /** A null effort inherits the profile; output budgets distinguish all five selected levels. */
        fun forEffort(effort: IntelligenceEffort?): ResponseDetail? = when (effort) {
            IntelligenceEffort.INSTANT, IntelligenceEffort.FAST -> CONCISE
            IntelligenceEffort.MEDIUM, IntelligenceEffort.BALANCED -> NORMAL
            IntelligenceEffort.DEEP, IntelligenceEffort.PRO, IntelligenceEffort.ULTRA -> DETAILED
            null -> null
        }

        /** Accepted overrides belong to that run, including older independent length choices. */
        fun forRequest(request: String, effort: IntelligenceEffort?, acceptedDetail: ResponseDetail?, voiceResponse: Boolean = false): ResponseDetail =
            from(request).takeUnless { it == NORMAL } ?: forNewMessage(effort, acceptedDetail, voiceResponse) ?: NORMAL

        private const val ANSWER = "(?:answers?|responses?|explanations?|summar(?:y|ies)|overviews?|analys(?:is|es)|comparisons?|guides?|reports?|discussions?|accounts?|reasoning)"
        private val concise = Regex("(?iu)\\b(?:(?:concise|brief|succinct|short)(?=\\s+$ANSWER\\b)|(?:be|stay|keep (?:it|this|the answer|your answer)|make (?:it|the answer)) (?:concise|brief|succinct|short)|briefly|concisely|succinctly|resposta (?:breve|concisa)|de forma (?:breve|concisa)|r[eé]ponse (?:courte|concise)|respuesta (?:breve|concisa)|kurz(?:e Antwort)?)\\b")
        private val detailed = Regex("(?iu)\\b(?:(?:detailed|comprehensive|thorough)(?=\\s+$ANSWER\\b)|(?:be|make (?:it|the answer)) (?:detailed|comprehensive|thorough)|in[- ]depth|in detail|comprehensively|thoroughly|detalhad[oa]|em detalhes|en d[eé]tail|d[eé]taill[eé]e?|en detalle|detallad[oa]|ausf[uü]hrlich)\\b")
        private val negative = Regex("(?iu)\\b(?:do not|don['’]t|not|never|avoid|without|n[aã]o|pas|sans|no|nicht|ohne)\\s+(?:(?:be|make it|make the answer|give a|give|a|an|uma|una|une|ser|seja)\\s+){0,3}$")

        fun from(request: String): ResponseDetail {
            val intent = GitHubRequestMaterial.project(request).intent
            return listOf(CONCISE to concise, DETAILED to detailed).flatMap { (detail, pattern) ->
                pattern.findAll(intent).filter { match ->
                    !negative.containsMatchIn(intent.substring(maxOf(0, match.range.first - 64), match.range.first))
                }.map { it.range.first to detail }.toList()
            }.maxByOrNull { it.first }?.second ?: NORMAL
        }
    }
}
