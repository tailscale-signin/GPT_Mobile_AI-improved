package dev.chungjungsoo.gptmobile.data.workspace

import kotlinx.serialization.json.JsonObject

/** Host checkpoint port; production Room/Android vault encryption is outside this host qualification. */
class WorkspaceRepository {
    val records = mutableMapOf<String, JsonObject>()
    var reads = 0
    var saves = 0
    var allowWrite = true
    var beforeRead: () -> Unit = {}
    var afterWrite: () -> Unit = {}
    var readFailure: Exception? = null
    suspend fun protectedSynthesisCheckpoint(reference: String): JsonObject? {
        reads++
        beforeRead()
        readFailure?.let { throw it }
        return records[reference]
    }
    suspend fun saveProtectedSynthesisCheckpoint(reference: String, chatId: Int, runId: String, payload: JsonObject): Boolean {
        require(chatId > 0 && runId.isNotBlank())
        saves++
        if (allowWrite) records[reference] = payload
        afterWrite()
        return allowWrite
    }
}
