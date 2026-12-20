package dev.chungjungsoo.gptmobile.data.privacy

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.model.ClientType
import dev.chungjungsoo.gptmobile.data.network.BoundedResponseText
import dev.chungjungsoo.gptmobile.data.openrouter.account.AccountFailure
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccountClient
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterAccountException
import dev.chungjungsoo.gptmobile.data.openrouter.account.OpenRouterIdentity
import dev.chungjungsoo.gptmobile.data.privacy.PrivacyProfileEligibility.Reason
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

@Singleton
class PrivacyProviderVerifier @Inject constructor(
    @ApplicationContext private val context: Context,
    network: dev.chungjungsoo.gptmobile.data.network.NetworkClient,
    internal val authority: ProviderApprovalSource,
    private val router: OpenRouterAccountClient,
    private val routerSettings: dev.chungjungsoo.gptmobile.data.repository.OpenRouterSettingsRepository
) {
    internal data class Result(val decision: PrivacyProfileEligibility.Decision, val route: VerifiedPrivateRoute? = null)

    internal val preparation = dev.chungjungsoo.gptmobile.data.network.ModelRequestPreparation(network)
    internal val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .retryOnConnectionFailure(false).callTimeout(120, TimeUnit.SECONDS).build()

    // Dispatch-boundary account checks must not queue behind the inference calls awaiting them.
    private val metadataHttp = http.newBuilder().dispatcher(okhttp3.Dispatcher()).connectionPool(okhttp3.ConnectionPool())
        .callTimeout(8, TimeUnit.SECONDS).build()

    internal suspend fun alternatives(profiles: List<PlatformV2>, excludedUid: String): String {
        val available = profiles.filter { it.enabled && it.uid != excludedUid }
        val names = available.filter { it.compatibleType == ClientType.LITERT_LM }.take(3).map { it.name }.toMutableList()
        if (names.isEmpty()) {
            val recent = context.getSharedPreferences("privacy_route_checks", Context.MODE_PRIVATE)
            val now = System.currentTimeMillis()
            for (profile in available.filter { profile ->
                val record = recent.getString(identity(profile), null)?.split('|')
                record?.getOrNull(1) == "true" && record.firstOrNull()?.toLongOrNull()?.let { it in (now - 60000)..now } == true
            }.take(3)) {
                if (verify(profile).decision.eligible) names += profile.name
            }
        }
        return if (names.isEmpty()) "Open New Chat to recheck available profiles." else "Available profiles: " + names.joinToString() + "."
    }

    private fun identity(profile: PlatformV2) = OpenRouterIdentity.digest(listOf(profile.uid, profile.compatibleType.name, profile.apiUrl, profile.model, OpenRouterIdentity.digest(profile.token.orEmpty())).joinToString("\u0000"))

    internal fun approval(profile: PlatformV2, url: String, terms: String): ProviderApproval? = runCatching {
        authority.records().singleOrNull { it.covers(profile, url, terms, System.currentTimeMillis()) }
    }.getOrNull()

    internal suspend fun verify(profile: PlatformV2): Result = withContext(Dispatchers.IO) {
        val base = PrivacyProfileEligibility.evaluate(profile, true)
        val gateway = VerifiedPrivateRoute.gateway(profile)
        val remote = VerifiedPrivateRoute.providerEndpoint(profile)
        val result = try {
            when {
                profile.compatibleType == ClientType.LITERT_LM -> Result(base)
                gateway != null && !profile.batchMode -> {
                    val request = Request.Builder().url(gateway).apply {
                        profile.token?.takeIf(String::isNotBlank)?.let { header("Authorization", "Bearer $it") }
                    }.build()
                    val direct = metadataHttp.newBuilder().proxy(java.net.Proxy.NO_PROXY).build()
                    val route = VerifiedPrivateRoute.gatewayRoute(profile, readJson(direct, request))
                    if (route != null) {
                        Result(PrivacyProfileEligibility.Decision(true, "Private Windows Gateway · local model verified"), route)
                    } else {
                        Result(PrivacyProfileEligibility.Decision(false, "Update the Windows Gateway and recheck this local model. The private route could not be verified."))
                    }
                }
                // OpenRouter discovery is read-only. The current inference key can read its
                // own effective policy and model catalogs without any account administration.
                remote != null && profile.compatibleType == ClientType.OPENROUTER -> verifyOpenRouter(profile, remote)
                remote != null && base.policyUrl != null -> {
                    val proof = requireApproval(profile, remote, base.policyUrl)
                    if (!matchesPublishedPolicy(proof)) throw VerificationBlocked(Reason.PUBLISHED_POLICY_CHANGED)
                    Result(PrivacyProfileEligibility.Decision(true, "Verified for stateless text · " + proof.upstream, base.policyUrl), VerifiedPrivateRoute(remote, profile.compatibleType, proof))
                }
                else -> Result(base)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (blocked: VerificationBlocked) {
            Result(blocked.reason.decision(base.policyUrl))
        } catch (error: OpenRouterAccountException) {
            val reason = when (error.category) {
                AccountFailure.INVALID, AccountFailure.EXPIRED, AccountFailure.ROLE -> Reason.KEY_UNAVAILABLE
                AccountFailure.RATE_LIMITED -> Reason.VERIFICATION_RATE_LIMITED
                AccountFailure.MALFORMED -> Reason.CATALOG_MALFORMED
                else -> Reason.VERIFICATION_UNAVAILABLE
            }
            Result(reason.decision(base.policyUrl))
        } catch (_: Exception) {
            Result(Reason.VERIFICATION_UNAVAILABLE.decision(base.policyUrl))
        }
        // Audit only. A previous receipt is never consulted to authorize a request.
        context.getSharedPreferences("privacy_route_checks", Context.MODE_PRIVATE).edit()
            .putString(identity(profile), listOf(System.currentTimeMillis(), result.decision.eligible, result.decision.policyUrl.orEmpty(), result.decision.status.name, result.decision.code.orEmpty()).joinToString("|")).apply()
        result
    }

    private class VerificationBlocked(val reason: Reason) : Exception()

    private data class RoutingSnapshot(val options: JsonObject, val revision: String)

    private suspend fun routing(profile: PlatformV2): RoutingSnapshot {
        val settings = profile.providerConnectionUid?.let { routerSettings.loadSettings(it) }
        val defaults = settings?.routing?.normalized()?.let { Json.encodeToString(it) }
        val base = PrivateOpenRouterRouting.options(defaults) ?: throw VerificationBlocked(Reason.ROUTING_UNSUPPORTED)
        val override = PrivateOpenRouterRouting.options(profile.openRouterRouting) ?: throw VerificationBlocked(Reason.ROUTING_UNSUPPORTED)
        val resolved = PrivateOpenRouterRouting.mergeOptions(base, override) ?: throw VerificationBlocked(Reason.PROVIDER_RESTRICTIONS)
        val revision = OpenRouterIdentity.digest(listOf(profile.providerConnectionUid.orEmpty(), settings?.revision?.toString().orEmpty(), defaults.orEmpty(), profile.openRouterRouting.orEmpty()).joinToString("\u0000"))
        return RoutingSnapshot(resolved, revision)
    }

    internal suspend fun routingUnchanged(profile: PlatformV2, route: VerifiedPrivateRoute): Boolean =
        route.kind != ClientType.OPENROUTER || route.routingRevision == routing(profile).revision

    internal suspend fun accountUnchanged(profile: PlatformV2, route: VerifiedPrivateRoute): Boolean =
        route.kind != ClientType.OPENROUTER ||
            (route.approval == null && route.openRouterProfile == identity(profile) && route.url == VerifiedPrivateRoute.providerEndpoint(profile))

    private fun requireApproval(profile: PlatformV2, url: String, terms: String): ProviderApproval {
        val records = try {
            authority.records()
        } catch (_: Exception) {
            throw VerificationBlocked(Reason.ACCOUNT_APPROVAL_INVALID)
        }
        val now = System.currentTimeMillis()
        val matching = records.filter { it.covers(profile, url, terms, now) }
        if (matching.size > 1) throw VerificationBlocked(Reason.ACCOUNT_APPROVAL_AMBIGUOUS)
        matching.singleOrNull()?.let { return it }
        val sameAccount = records.filter { it.endpoint == url && it.credentialSha256 == OpenRouterIdentity.digest(profile.token.orEmpty()) }
        val reason = when {
            records.isEmpty() -> Reason.ACCOUNT_PRIVACY_UNVERIFIED
            sameAccount.isNotEmpty() && sameAccount.all { it.expiresAtMillis <= now } -> Reason.ACCOUNT_APPROVAL_EXPIRED
            else -> Reason.ACCOUNT_APPROVAL_INVALID
        }
        throw VerificationBlocked(reason)
    }

    private suspend fun verifyOpenRouter(profile: PlatformV2, url: String): Result {
        val routing = routing(profile)
        val api = profile.apiUrl.trimEnd('/')
        val key = profile.token.orEmpty()
        val account = router.key(api, key)
        if (account.expired || account.isManagement) throw VerificationBlocked(Reason.KEY_UNAVAILABLE)
        var metadata = router.objectResource(api, key, "model/" + profile.model)
        val alias = PrivateOpenRouterRouting.aliasTarget(metadata, profile.model)
        if (alias != null) {
            if (profile.model.endsWith(":free") != alias.endsWith(":free")) throw VerificationBlocked(Reason.MODEL_RESOLUTION_UNVERIFIED)
            metadata = router.objectResource(api, key, "model/" + alias)
        }
        val target = PrivateOpenRouterRouting.concreteTarget(metadata, alias ?: profile.model, alias == null)
            ?: throw VerificationBlocked(Reason.MODEL_RESOLUTION_UNVERIFIED)
        if (alias != null && target.model != alias) throw VerificationBlocked(Reason.MODEL_RESOLUTION_UNVERIFIED)
        val catalog = router.objectResource(api, key, "endpoints/zdr")["data"] as? JsonArray
            ?: throw VerificationBlocked(Reason.CATALOG_MALFORMED)
        val inventory = router.objectResource(api, key, "models/" + target.model + "/endpoints")
        val selected = PrivateOpenRouterRouting.select(catalog, inventory, target.model, null, routing.options, target.canonical)
        selected.failure?.let { throw VerificationBlocked(Reason.valueOf(it.name)) }
        val upstream = selected.upstream ?: throw VerificationBlocked(Reason.CATALOG_MALFORMED)
        // The key may require ZDR for this model family, but it cannot prove that
        // the account excludes Safety Retention. Require a strict catalog row either way.
        val scope = if (PrivateOpenRouterRouting.keyRequiresZdr(account.data, target.model)) {
            "Key requires ZDR for this model group."
        } else {
            "The app will request ZDR for this message."
        }
        return Result(
            PrivacyProfileEligibility.Decision(
                true,
                "ZDR endpoint listed · " + target.model + " · " + upstream + ". " + scope + " Actual retention is unverified.",
                PrivacyProfileEligibility.OPENROUTER_TERMS,
                code = "OPENROUTER_ZDR_ROUTE_AVAILABLE"
            ),
            VerifiedPrivateRoute(
                url,
                profile.compatibleType,
                upstream = upstream,
                providerOptions = routing.options,
                model = target.model,
                routingRevision = routing.revision,
                openRouterProfile = identity(profile)
            )
        )
    }

    internal fun guardrailUpdateClient(profile: PlatformV2, url: String, proof: ProviderApproval): OkHttpClient {
        val attempted = java.util.concurrent.atomic.AtomicBoolean(false)
        return http.newBuilder().addNetworkInterceptor { chain ->
            if (!attempted.compareAndSet(false, true) || chain.call().isCanceled() || !proof.allowGuardrailTightening || !authority.mayUpdateGuardrail() || approval(profile, url, proof.policyUrl) != proof) {
                throw IOException("Guardrail authorization changed before dispatch.")
            }
            chain.proceed(chain.request())
        }.build()
    }

    private suspend fun matchesPublishedPolicy(proof: ProviderApproval): Boolean {
        var url = proof.policyDocument
        repeat(4) {
            if (!proof.permitsDocument(url)) return false
            val request = Request.Builder().url(url).header("Accept", "text/markdown, text/plain, text/html")
                .header("Cache-Control", "no-cache").build()
            val observed = fetch(metadataHttp, request) { response ->
                if (response.isRedirect) {
                    val location = response.header("Location") ?: return@fetch null
                    response.request.url.resolve(location)?.toString()
                } else {
                    if (!response.isSuccessful) return@fetch null
                    val body = response.body ?: return@fetch null
                    val text = body.byteStream().use { BoundedResponseText.read(it, 4 * 1024 * 1024) }
                    OpenRouterIdentity.digest(text)
                }
            } ?: return false
            if (!observed.startsWith("https://")) return observed == proof.policySha256
            url = observed
        }
        return false
    }

    internal suspend fun readJson(client: OkHttpClient, request: Request): JsonObject = fetch(client, request) { response ->
        check(response.isSuccessful) { "The verified endpoint rejected this request (HTTP " + response.code + ")." }
        val body = requireNotNull(response.body)
        Json.parseToJsonElement(body.byteStream().use { BoundedResponseText.read(it, 2 * 1024 * 1024) }) as JsonObject
    }

    private suspend fun <T> fetch(client: OkHttpClient, request: Request, read: (Response) -> T): T = suspendCancellableCoroutine { waiting ->
        val call = client.newCall(request)
        waiting.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                waiting.resumeWithException(IOException("Privacy verification or private inference is unavailable."))
            }

            override fun onResponse(call: Call, response: Response) {
                waiting.resumeWith(runCatching { response.use(read) })
            }
        })
    }
}
