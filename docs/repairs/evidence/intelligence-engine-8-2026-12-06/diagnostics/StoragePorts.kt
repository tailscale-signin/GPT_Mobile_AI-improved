package dev.chungjungsoo.gptmobile.data.database.entity
// Host compile-only entity ports. Archive scalar tests do not construct Android rows.
data class MessageV2(val content: String = "", val thoughts: String = "")
data class ToolEvent(val arguments: String = "", val result: String? = null, val error: String? = null)
data class ToolConnection(val connectionUid: String, val endpointUrl: String?)
