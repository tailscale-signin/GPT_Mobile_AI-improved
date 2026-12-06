package dev.chungjungsoo.gptmobile.data.research
fun researchHash(text:String):String=java.security.MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it)}
