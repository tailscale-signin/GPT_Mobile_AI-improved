package dev.chungjungsoo.gptmobile.data.delegation
import kotlinx.serialization.Serializable
class DelegationTemplate {
    @Serializable enum class Role { RESEARCH, DOCUMENT_EXTRACTION, REPOSITORY_ANALYSIS, STRUCTURED_COMPARISON }
}
