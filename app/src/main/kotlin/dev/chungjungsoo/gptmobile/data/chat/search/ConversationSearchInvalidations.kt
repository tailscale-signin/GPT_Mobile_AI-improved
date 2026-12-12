package dev.chungjungsoo.gptmobile.data.chat.search

import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.sample

/** Coalesce indexing before SQL; canonical owner deletion/privacy changes remain immediate. */
@OptIn(FlowPreview::class)
internal fun conversationSearchInvalidations(owners: Flow<Unit>, indexed: StateFlow<Long>): Flow<Unit> =
    merge(owners, indexed.drop(1).sample(350).map { Unit }).conflate()
