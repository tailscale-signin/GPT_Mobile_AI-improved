package dev.chungjungsoo.gptmobile.data.research

/** The ordinary Continue button finishes an answer without reopening a saved task or starting a new report. */
internal const val CONTINUE_PREVIOUS_ANSWER = "Finish the previous answer from where it stopped. Give only the missing part, without repeating earlier sections or taking external actions."

/** Only unambiguous conversational turns bypass research; substantive requests remain eligible. */
fun isResearchConversationOnly(task: String): Boolean = task.trim() == CONTINUE_PREVIOUS_ANSWER ||
    task.trim().lowercase().trimEnd('.', '!', '?') in
    setOf("hi", "hello", "hey", "good morning", "good afternoon", "good evening", "thanks", "thank you", "ok", "okay", "test", "testing", "connection test", "test connection")
