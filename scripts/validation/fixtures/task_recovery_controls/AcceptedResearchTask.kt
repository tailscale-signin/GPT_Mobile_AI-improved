package dev.chungjungsoo.gptmobile.data.research

/** Accepted queue transfer is neither instantiated nor qualified by the selected tests. */
class AcceptedResearchTask private constructor() {
    val chatId: Int get() = error("Accepted queue binding is not executed")
    val originatingUserMessageId: Int get() = error("Accepted queue binding is not executed")
    val rootWorkId: String get() = error("Accepted queue binding is not executed")
    val taskText: String get() = error("Accepted queue binding is not executed")
}
