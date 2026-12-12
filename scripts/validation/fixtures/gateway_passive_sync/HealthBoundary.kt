package dev.chungjungsoo.gptmobile.data.network

enum class ConnectionHealth { UNKNOWN }
object LocalServiceHealth {
    fun networkChanged() = Unit
    fun classify(failure: Exception) = ConnectionHealth.UNKNOWN
}
