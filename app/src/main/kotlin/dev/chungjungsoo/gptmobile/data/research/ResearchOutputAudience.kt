package dev.chungjungsoo.gptmobile.data.research

/** The caller chooses visibility; model text cannot promote an internal stage to conversation output. */
internal enum class ResearchOutputAudience {
    CONVERSATION,
    INTERNAL_STAGE;

    val permitsConversationPreview: Boolean get() = this == CONVERSATION
}
