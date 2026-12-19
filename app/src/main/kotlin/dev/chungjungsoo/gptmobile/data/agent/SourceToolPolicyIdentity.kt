package dev.chungjungsoo.gptmobile.data.agent

import java.security.MessageDigest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The same query under a changed source filter is a different reusable observation. */
internal object SourceToolPolicyIdentity {
    fun build(connectionUid: String?, realToolName: String, searchPolicy: String?, nativeModes: Set<String>?): String {
        val identity = "${connectionUid ?: "builtin"}:$realToolName"
        if (searchPolicy == null && nativeModes == null) return identity
        val policy = buildJsonObject {
            put("policy", searchPolicy?.let(::JsonPrimitive) ?: JsonNull)
            put("native_modes", nativeModes?.sorted()?.map(::JsonPrimitive)?.let(::JsonArray) ?: JsonNull)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(policy.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return "$identity:source-policy:$digest"
    }
}
