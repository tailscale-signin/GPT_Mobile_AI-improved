package dev.chungjungsoo.gptmobile.data.database.entity
@kotlinx.serialization.Serializable data class ChatRoomV2(val id:Int=0)
data class AgentRun(val runId:String,val chatId:Int,val userMessageId:Int,val assistantMessageId:Int,val profileUid:String)
@kotlinx.serialization.Serializable data class CombinedSourceReference(val id:String="")
@kotlinx.serialization.Serializable data class ResponseSource(val id:String="")
internal fun List<AssistantTimelineItem>.uniformResponseSource():ResponseSource? = null

data class PlatformV2(val uid:String,val name:String,val compatibleType:dev.chungjungsoo.gptmobile.data.model.ClientType=dev.chungjungsoo.gptmobile.data.model.ClientType.OPENAI,val apiUrl:String="",val model:String="")
