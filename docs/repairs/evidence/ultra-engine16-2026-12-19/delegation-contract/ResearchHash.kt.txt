package dev.chungjungsoo.gptmobile.data.research
import java.security.MessageDigest
fun researchHash(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
