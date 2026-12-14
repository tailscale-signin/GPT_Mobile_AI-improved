package dev.chungjungsoo.gptmobile.data.agent

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** A reserved final delivery round, never a new accepted task or permission to call tools. */
internal class AnswerOnlySynthesisScope : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AnswerOnlySynthesisScope>
}
