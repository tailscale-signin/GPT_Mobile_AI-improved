package dev.chungjungsoo.gptmobile.data.repository

import android.content.Context
import dev.chungjungsoo.gptmobile.data.agent.IntelligenceEffort
import dev.chungjungsoo.gptmobile.data.agent.tool.AdaptiveWebSearch
import dev.chungjungsoo.gptmobile.data.agent.tool.AgentToolResolver
import dev.chungjungsoo.gptmobile.data.agent.tool.WebTurnRules
import dev.chungjungsoo.gptmobile.data.agent.tool.admitSearchTransport
import dev.chungjungsoo.gptmobile.data.context.RequestAuthorizationGuard
import dev.chungjungsoo.gptmobile.data.database.entity.MessageV2
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputLineage
import dev.chungjungsoo.gptmobile.data.diagnostics.OutputOrigin
import dev.chungjungsoo.gptmobile.data.dto.ApiState
import dev.chungjungsoo.gptmobile.data.model.AppFeatureSettings
import dev.chungjungsoo.gptmobile.data.model.ChatMcpToolConfig
import dev.chungjungsoo.gptmobile.data.model.PluginExecutionSettings
import dev.chungjungsoo.gptmobile.data.model.SearchSafeSearch
import dev.chungjungsoo.gptmobile.data.model.ToolPluginId
import dev.chungjungsoo.gptmobile.data.model.WebPhotoMode
import dev.chungjungsoo.gptmobile.data.model.WebSearchOptions
import dev.chungjungsoo.gptmobile.data.network.gateway.GatewayExclusiveTurn
import dev.chungjungsoo.gptmobile.data.network.gateway.LocalGatewayTurn
import dev.chungjungsoo.gptmobile.data.network.gateway.gatewayExclusiveConnectionKey
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoPlan
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSearch
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSource
import dev.chungjungsoo.gptmobile.data.photos.FreePhotoSources
import dev.chungjungsoo.gptmobile.data.photos.GatewayPhotoTransport
import dev.chungjungsoo.gptmobile.data.photos.PhotoDetail
import dev.chungjungsoo.gptmobile.data.photos.PhotoHit
import dev.chungjungsoo.gptmobile.data.photos.PhotoRequest
import dev.chungjungsoo.gptmobile.data.photos.PhotoTopic
import dev.chungjungsoo.gptmobile.data.privacy.ConversationPrivacyContext
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyModeStore
import dev.chungjungsoo.gptmobile.data.privacy.PrivateTurn
import dev.chungjungsoo.gptmobile.data.retrieval.RetrievalDeadline
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** False leaves the original chat request untouched. A deliberate gallery or its retry stays local. */
internal suspend fun FlowCollector<ApiState>.photoUnavailable(
    tools: ChatMcpToolConfig?,
    reason: String,
    code: String = "PHOTO_SEARCH_UNAVAILABLE"
): Boolean {
    currentCoroutineContext().ensureActive()
    if (tools?.galleryOnly != true && tools?.webSearch?.photoMode != WebPhotoMode.PHOTOS) return false
    emit(ApiState.Error(reason, errorCode = code, taskOutcome = "BLOCKED"))
    return true
}

/** Re-parsing ordinary text must never start an unreviewed search on a retry. */
internal fun acceptsPhotoDelivery(tools: ChatMcpToolConfig?): Boolean =
    tools?.isPhotoTurn == true || tools?.webSearch?.photoMode == WebPhotoMode.PHOTOS

/** Only a delivered gallery owns an automatic turn. Never add search results to the model request. */
internal suspend fun FlowCollector<ApiState>.deliverFreePhotos(
    context: Context,
    settings: SettingRepository,
    resolver: AgentToolResolver,
    platform: PlatformV2,
    tools: ChatMcpToolConfig?,
    message: MessageV2
): Boolean {
    val turn = currentCoroutineContext()
    val gateway = turn[GatewayExclusiveTurn]
    if (message.platformType != null ||
        turn[PrivateTurn] != null ||
        turn[ConversationPrivacyContext]?.enabled == true ||
        (turn[LocalGatewayTurn] != null && gateway == null) ||
        !acceptsPhotoDelivery(tools) ||
        PrivacyModeStore.active() ||
        tools?.githubDraftRepair != null ||
        tools?.voiceResponsePolicy?.translationOnly == true ||
        tools?.research?.researchToggle == true ||
        tools?.reviewedResearchPlan != null
    ) {
        return false
    }
    val explicit = tools?.webSearch?.photoMode == WebPhotoMode.PHOTOS
    val effort = turn[AdaptiveWebSearch]?.effort ?: tools?.intelligenceEffort ?: IntelligenceEffort.BALANCED
    if (!explicit && FreePhotoPlan.topics(message.content, effort).isEmpty()) return false

    fun AppFeatureSettings.options() = (tools?.webSearch ?: profileBehavior[platform.uid]?.webSearch ?: WebSearchOptions()).normalized()
    fun AppFeatureSettings.photoConfig() = (pluginExecution[ToolPluginId.WEB_SEARCH] ?: PluginExecutionSettings()).normalized()
    val features = settings.getFeatureSettings()
    val options = features.options()
    val config = features.photoConfig()
    if (options.photoMode == WebPhotoMode.OFF || !explicit && !config.freePhotoSearch) return false

    val denied = "Photo search needs Web access, built-in search and Free photo search enabled for this chat."
    val key = gatewayExclusiveConnectionKey(platform.uid, platform.apiUrl)
    fun AppFeatureSettings.allowsGallery(): Boolean {
        if (gateway != null) {
            val selection = gateway.selection ?: return false
            return gatewayAutomatic &&
                gatewayExclusiveChats[message.chatId] == key &&
                conversationGateway[message.chatId] == selection &&
                selection.validate(platform) == null &&
                gatewayVerifiedConnections[key] != null &&
                gatewayVerifiedConnections[key] == features.gatewayVerifiedConnections[key]
        }
        val workspace = dev.chungjungsoo.gptmobile.data.github.GitHubChatPolicy.settings(this, platform.uid, tools?.github)
        return platform.uid !in localOnlyGatewayProfiles &&
            message.chatId !in gatewayExclusiveChats &&
            message.chatId !in conversationGateway &&
            !dev.chungjungsoo.gptmobile.data.github.GatewayChatProfilePolicy.requiresGatewayOwnership(platform, gatewayExclusiveConnections) &&
            (tools?.github == null || workspace?.webSearch == true && workspace.gatewayExecutionPolicy != dev.chungjungsoo.gptmobile.data.github.GatewayExecutionPolicy.GATEWAY_REQUIRED)
    }
    if (!features.allowsGallery()) return photoUnavailable(tools, denied)
    options.validationError()?.let { return photoUnavailable(tools, it) }
    val web = WebTurnBindings.capture(context, features, platform.uid, tools, message.content)
    val rules = web.rules
    val budget = turn[AdaptiveWebSearch] ?: requireNotNull(AdaptiveWebSearch.forEffort(effort, web.search, rules = rules))
    val callLimit = minOf(platform.maxToolCalls, tools?.maxToolCalls ?: Int.MAX_VALUE, budget.dispatches)
    if (!config.freePhotoSearch ||
        !web.search ||
        !budget.searchAllowed ||
        !platform.enabled ||
        platform.disableAllTools ||
        platform.disableRemoteTools ||
        tools?.isToolEnabled("web_search") == false ||
        (tools?.maxTools ?: 1) <= 0 ||
        callLimit <= 0 ||
        "builtin-duckduckgo" in rules.avoid ||
        !features.isToolPluginEnabled(ToolPluginId.WEB_ACCESS) ||
        !features.isToolPluginEnabledForProfile(platform.uid, ToolPluginId.WEB_SEARCH)
    ) {
        return photoUnavailable(tools, denied)
    }
    if (rules.allowedLinks != null) return photoUnavailable(tools, denied)
    if (!rules.acceptsDate(null)) return photoUnavailable(tools, "These photo sources lack reliable publication dates. Allow undated results to search them.")
    val topics = FreePhotoPlan.topics(message.content, effort, explicit, rules.conserve, reviewedQuery = rules.publicQuery)
    if (topics.isEmpty()) return photoUnavailable(tools, "Enter a short, public photo subject without private details or links.", "PHOTO_SUBJECT_REQUIRED")

    // Reuse the same native grant as web_search. Never execute a connected search tool.
    val grant = resolver.resolve(
        platform.uid,
        tools,
        message,
        cachedCataloguesOnly = true,
        requestedModel = platform.model,
        webEvidenceOnly = true
    ).firstOrNull { it.connectionUid == null && it.realToolName == "web_search" }?.canReuseResult ?: return photoUnavailable(tools, denied)
    suspend fun permitted(): Boolean {
        turn[RequestAuthorizationGuard]?.validate?.invoke()
        if (PrivacyModeStore.active() || !grant()) return false
        val live = settings.getFeatureSettings()
        return live.allowsGallery() && live.photoConfig() == config && live.options() == options
    }
    if (!permitted()) return photoUnavailable(tools, denied)
    if (explicit || tools?.galleryOnly == true) {
        emit(ApiState.Notice(if (gateway != null) "Searching for photos on your Gateway…" else "Searching free photo sources…"))
    }
    val voice = tools?.voiceResponsePolicy?.let { it.targetLanguageTag ?: "en" }
    if (gateway != null) {
        val session = resolver.gatewayPhotoSession(platform, features)
        if (session == null || !GatewayPhotoTransport.supported(session, gateway.selection)) {
            return photoUnavailable(tools, "Enable photo search on the verified Gateway and start its SearXNG service.", "PHOTO_GATEWAY_UNAVAILABLE")
        }
        val remote = GatewayPhotoTransport(session, rules, gatewayPreviewLimit(topics, config, budget), resolver.photoStorageChat(message.chatId), ::permitted)
        if (!collectFreePhotoResults(topics, config, rules, budget, callLimit, ::permitted, remote::search, remote::preview, voice, remote)) {
            if (!permitted()) return photoUnavailable(tools, denied)
            return gatewayPhotosUnavailable(tools, remote.engineUnavailable)
        }
        return true
    }
    val transport = resolver.freePhotoTransport(resolver.photoStorageChat(message.chatId), ::permitted)
    val requests = PhotoContinuationBudget(budget, callLimit)
    val delivered = collectFreePhotoResults(
        topics, config, rules, budget, callLimit, ::permitted,
        search = { request -> transport.search(request) { requests.reserve() } },
        preview = transport::preview,
        voiceLanguage = voice,
        canSearch = transport::canSearch
    )
    if (!delivered) {
        if (!permitted()) return photoUnavailable(tools, denied)
        if (transport.accessDenied) return photoUnavailable(tools, "The source declined access to these previews. Try a different photo source.", "PHOTO_PREVIEW_DENIED")
        if (transport.rateLimitEncountered) return photoUnavailable(tools, "A photo source is temporarily limiting requests. Wait before trying again or choose another source.", "PHOTO_SOURCE_LIMITED")
        return photoUnavailable(tools, "No pictures were available from the allowed free sources. Try a shorter subject or retry later.", "PHOTO_RESULTS_EMPTY")
    }
    return true
}

internal suspend fun FlowCollector<ApiState>.gatewayPhotosUnavailable(tools: ChatMcpToolConfig?, engineUnavailable: Boolean): Boolean =
    if (engineUnavailable) {
        photoUnavailable(tools, "A Gateway photo source is unavailable. Try again later or choose another source.", "PHOTO_ENGINE_UNAVAILABLE")
    } else {
        photoUnavailable(tools, "No previews were available from the selected Gateway photo engines.", "PHOTO_GATEWAY_EMPTY")
    }

/** Don't wait for six remote downloads when only one or two slots can be displayed. */
internal fun gatewayPreviewLimit(topics: List<PhotoTopic>, config: PluginExecutionSettings, budget: AdaptiveWebSearch): Int {
    if (topics.singleOrNull()?.single == true) return 1
    val total = minOf(config.searchTotalResults, budget.sources, 24)
    val rows = topics.size.coerceIn(1, 6)
    return minOf(config.searchResults, (total + rows - 1) / rows).coerceIn(1, 4)
}

/** First requests are admitted on the parent. Continuations can race only with each other. */
internal class PhotoContinuationBudget(private val budget: AdaptiveWebSearch, private val limit: Int) {
    private val lock = Mutex()

    suspend fun reserve(): Boolean = lock.withLock {
        budget.usedSearches < limit && withContext(budget) { admitSearchTransport() }
    }
}

internal suspend fun FlowCollector<ApiState>.collectFreePhotoResults(
    topics: List<PhotoTopic>,
    config: PluginExecutionSettings,
    rules: WebTurnRules,
    budget: AdaptiveWebSearch,
    callLimit: Int,
    permitted: suspend () -> Boolean,
    search: suspend (PhotoRequest) -> String?,
    preview: suspend (PhotoHit) -> PhotoHit?,
    voiceLanguage: String? = null,
    gateway: GatewayPhotoTransport? = null,
    canSearch: (FreePhotoSource) -> Boolean = { true }
): Boolean {
    val turn = currentCoroutineContext()
    val deadline = RetrievalDeadline.after(config.timeoutSeconds * 1_000L + 250)
    fun remaining() = minOf(
        deadline.optionalMillis(),
        budget.remainingAcquisitionMillis(),
        turn[RetrievalDeadline]?.optionalMillis() ?: Long.MAX_VALUE
    )
    val detail = PhotoDetail.forEffort(budget.effort, rules.conserve)
    val collector = FreePhotoSearch(
        detail = detail,
        perSearch = config.searchResults,
        strict = config.searchSafeSearch == SearchSafeSearch.STRICT,
        maxResults = minOf(config.searchTotalResults, budget.sources),
        parallelism = budget.parallelism,
        allowed = { provider ->
            gateway?.available(provider) != false &&
                rules.avoid.none {
                    it.equals(provider.name, true) ||
                        it.equals(provider.label, true) ||
                        it.equals(provider.engine, true) ||
                        it.equals(provider.label.removeSuffix(" Images"), true)
                } &&
                canSearch(provider)
        },
        accepts = { rules.acceptsLink(it) },
        reserve = {
            if (budget.usedSearches >= callLimit || remaining() <= 0 || !permitted()) {
                false
            } else {
                withContext(budget) { admitSearchTransport() }.also { if (it) budget.query() }
            }
        },
        search = { request ->
            val left = remaining()
            // A batch waits for all metadata before decoding previews. Keep a stalled subject
            // from consuming the entire turn, even when the last search slot has been used.
            val shared = topics.size > 1 || (topics.first().source == null && budget.usedSearches < callLimit)
            // Gateway previews are already in the response. Leave only local decode time.
            val previewReserve = when {
                gateway != null -> minOf(left / 8, 300L)
                shared -> left / 2
                else -> minOf(left / 4, 1_500L)
            }
            withTimeoutOrNull(minOf(left - previewReserve, budget.timeoutMillis)) { search(request) }
        },
        preview = { hit ->
            // A Gateway owns all its bytes. On the phone give a larger same-card variant
            // part of the existing window, leaving time to recover the ordinary thumbnail.
            val preferred = if (gateway == null) detail.preferredPreview(hit) else null
            withTimeoutOrNull(minOf(remaining(), budget.timeoutMillis)) {
                val larger = preferred?.let { withTimeoutOrNull(minOf(remaining() / 2, 1_500L)) { preview(it) } }
                larger ?: if (preferred == null || permitted()) preview(hit) else null
            }
        },
        parse = if (gateway == null) FreePhotoSources::parse else gateway::parse
    )
    val owner = OutputLineage(OutputOrigin.APPLICATION_REPORT)
    var rows = 0
    val found = mutableSetOf<String>()
    collector.collect(topics) { group ->
        if (permitted()) {
            budget.firstUsefulSource()
            val heading = if (rows > 0) {
                ""
            } else {
                when (voiceLanguage?.substringBefore('-')) {
                    "fr" -> "Voici les photos demandées."
                    "pt" -> "Aqui estão as fotos que pediu."
                    "es" -> "Aquí tienes las fotos."
                    "it" -> "Ecco le foto richieste."
                    "de" -> "Hier sind die gewünschten Fotos."
                    "nl" -> "Hier zijn de gevraagde foto's."
                    "hi" -> "ये रही आपकी तस्वीरें।"
                    "zh" -> "这是您要的照片。"
                    "ja" -> "こちらがご希望の写真です。"
                    null -> topics.singleOrNull()?.let { "Here ${if (it.single) "is a photo" else "are photos"} of ${it.title}." } ?: "Here are the photos I found."
                    else -> "Here are the results. Tap a photo to see its source."
                }
            }
            emit(ApiState.Success(heading, owner, photoGroup = group))
            rows++
            found += group.title
        }
    }
    if (rows == 0) return false
    if (voiceLanguage != null) return true
    val missing = topics.map { it.title }.filterNot { it in found }.map { it.substringBefore(" — ") }
    if (missing.isNotEmpty()) emit(ApiState.Success(" Nothing turned up for ${missing.joinToString(", ")}.", owner))
    return true
}
