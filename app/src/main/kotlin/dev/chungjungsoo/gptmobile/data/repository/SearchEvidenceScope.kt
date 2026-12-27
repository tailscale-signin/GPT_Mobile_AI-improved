package dev.chungjungsoo.gptmobile.data.repository

import dev.chungjungsoo.gptmobile.data.agent.tool.SearchMergePolicy
import dev.chungjungsoo.gptmobile.data.research.researchHash
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray

/** Bind reusable evidence to current authority and engine identity, independent of effort. */
internal object SearchEvidenceScope {
    fun create(chatId: Int, profile: String, authority: String, engines: List<Pair<String, String?>>, policy: SearchMergePolicy = SearchMergePolicy()): String {
        val identity = buildJsonArray {
            add(JsonPrimitive("search-scope-v2"))
            add(JsonPrimitive(chatId))
            add(JsonPrimitive(profile))
            add(JsonPrimitive(authority))
            add(
                buildJsonArray {
                    add(JsonPrimitive(policy.version))
                    add(JsonPrimitive(policy.fetchLimitPerEngine))
                    add(JsonPrimitive(policy.totalResultLimit))
                    add(JsonPrimitive(policy.resultOrder.name))
                    add(JsonPrimitive(policy.reuseIdenticalRequests))
                    add(JsonPrimitive(policy.dedupeUrls))
                    add(JsonPrimitive(policy.contentMode.name))
                    add(JsonPrimitive(policy.snippetThreshold))
                    add(JsonPrimitive(policy.titleThreshold))
                    add(JsonPrimitive(policy.maxCandidates))
                    add(JsonPrimitive(policy.maxContentComparisons))
                    add(JsonPrimitive(policy.recoverTransientReadMembers))
                    add(policy.safeSearch?.name?.let(::JsonPrimitive) ?: JsonNull)
                }
            )
            engines.forEach { (selection, authorization) ->
                add(
                    buildJsonArray {
                        add(JsonPrimitive(selection))
                        add(authorization?.let(::JsonPrimitive) ?: JsonNull)
                    }
                )
            }
        }
        return researchHash(identity.toString())
    }
}
