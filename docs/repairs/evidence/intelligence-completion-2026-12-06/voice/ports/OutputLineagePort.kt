package dev.chungjungsoo.gptmobile.data.diagnostics
@kotlinx.serialization.Serializable enum class OutputOrigin { APPLICATION_REPORT,UNKNOWN }
@kotlinx.serialization.Serializable data class OutputLineage(val origin:OutputOrigin=OutputOrigin.UNKNOWN)
