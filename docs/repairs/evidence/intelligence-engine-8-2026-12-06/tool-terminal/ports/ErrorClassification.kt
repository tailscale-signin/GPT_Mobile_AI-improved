package dev.chungjungsoo.gptmobile.data.network.error
object ErrorClassification {
    data class Value(val errorCode: String, val userMessage: String)
    fun classify(error: Throwable) = Value("UNKNOWN", "Unknown")
}
