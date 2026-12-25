package dev.chungjungsoo.gptmobile.data.agent.tool

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Lets several topics be searched side by side without sending all of them to every engine.
 * Each topic asks two engines, in turn. That keeps bursts small enough for free engines,
 * spends no more paid requests than one topic at a time did, and still mixes the sources.
 */
internal class SearchEngineShare(private val position: Int) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<SearchEngineShare> {
        const val ENGINES_PER_TOPIC = 2
    }

    /** Engines for this topic, or null when there are too few to share. */
    fun select(available: List<Int>): Set<Int>? = if (available.size <= ENGINES_PER_TOPIC) {
        null
    } else {
        (0 until ENGINES_PER_TOPIC).mapTo(linkedSetOf()) { available[(position * ENGINES_PER_TOPIC + it) % available.size] }
    }
}
