package dev.chungjungsoo.gptmobile.data.agent.tool

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Resolves the effective registrable domain locally. No page, DNS or favicon request. */
internal fun installWebPublisherDomains() {
    SearchEvidenceContract.registrableDomain = ::webPublisherDomain
}

internal fun webPublisherDomain(host: String): String? = runCatching {
    "https://$host/".toHttpUrlOrNull()?.topPrivateDomain()
}.getOrNull()
