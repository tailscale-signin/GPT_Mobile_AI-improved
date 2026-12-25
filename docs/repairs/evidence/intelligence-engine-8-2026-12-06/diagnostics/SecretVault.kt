package dev.chungjungsoo.gptmobile.data.security
// Compile-only vault boundary; credential redaction tests do not call this interface.
interface SecretVault {
    suspend fun read(ref: String): ByteArray?
    suspend fun put(ref: String, value: ByteArray)
}
