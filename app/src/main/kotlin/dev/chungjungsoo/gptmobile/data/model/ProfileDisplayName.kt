package dev.chungjungsoo.gptmobile.data.model

/** A missing label must never expose a provider/model identifier as its replacement. */
fun aiProfileDisplayName(name: String): String = name.ifBlank { "Unnamed profile" }
