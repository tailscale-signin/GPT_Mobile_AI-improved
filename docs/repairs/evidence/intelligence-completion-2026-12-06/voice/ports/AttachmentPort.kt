package dev.chungjungsoo.gptmobile.data.model
enum class ClientType { OPENAI,ANTHROPIC,GOOGLE,GROQ,NVIDIA,OLLAMA,OPENROUTER,CUSTOM,FREE,LLAMA,LITERT_LM }
@kotlinx.serialization.Serializable data class ChatAttachment(val localFilePath:String="",val preparedFilePath:String="",val displayName:String="",val mimeType:String="",val sizeBytes:Long=0,val extractedText:String?=null,val extractionNote:String?=null) { val filePathForDisplay:String get()=preparedFilePath.ifBlank { localFilePath } }
