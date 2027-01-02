package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.GatewayAdmissionSetting
import dev.chungjungsoo.gptmobile.data.github.GitHubAutonomousEngineeringPolicy
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import dev.chungjungsoo.gptmobile.data.security.SecretVault
import java.io.IOException
import java.net.URI
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** Both Android entry points use this installation-bound store. No settings write is queued offline. */
@Singleton
internal class GatewayControlRepository @Inject constructor(
    private val vault: SecretVault,
    private val keys: GatewayControlDeviceKeys,
    private val transport: GatewayControlTransport
) : GatewayPairedRequestSource,
    GatewayReadRouteRegistry {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val locks = mutableMapOf<String, Mutex>()
    private val mutable = MutableStateFlow<Map<String, GatewayControlState>>(emptyMap())
    val states = mutable.asStateFlow()
    private fun mutex(uid: String) = synchronized(locks) { locks.getOrPut(uid) { Mutex() } }
    private fun reference(uid: String) = "gateway_scope_control_${gatewayControlDigest(uid)}"
    private fun pairingReference(uid: String) = "gateway_scope_control_pair_${gatewayControlDigest(uid)}"
    private fun original(profile: PlatformV2): String {
        require(GitHubAutonomousEngineeringPolicy.supportsSavedJobs(profile)) { "Choose an enabled private Gateway connection." }
        return profile.apiUrl.trim().trimEnd('/')
    }

    private suspend fun load(uid: String): GatewayControlBinding? = vault.read(reference(uid))?.let { bytes ->
        try {
            json.decodeFromString<GatewayControlBinding>(bytes.toString(Charsets.UTF_8)).also {
                require(it.profileUid == uid && it.qualifiedReadRoutes.size <= MAX_READ_ROUTES)
                require(it.qualifiedReadRoutes.map { route -> route.id }.distinct().size == it.qualifiedReadRoutes.size)
                require(it.qualifiedReadRoutes.map { route -> route.endpoint }.distinct().size == it.qualifiedReadRoutes.size)
            }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun pairing(uid: String): GatewayControlPairing? = vault.read(pairingReference(uid))?.let { bytes ->
        try {
            json.decodeFromString<GatewayControlPairing>(bytes.toString(Charsets.UTF_8)).also { require(it.profileUid == uid) }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun save(binding: GatewayControlBinding) {
        val previous = load(binding.profileUid)
        val updated = if (binding.revoked || binding.revocationPending || previous != null && readRouteAuthority(previous) != readRouteAuthority(binding)) {
            binding.copy(qualifiedReadRoutes = emptyList())
        } else {
            binding
        }
        val bytes = json.encodeToString(updated).toByteArray(Charsets.UTF_8)
        try {
            withContext(NonCancellable) {
                vault.put(reference(binding.profileUid), bytes)
                if (previous != null &&
                    (
                        gatewayControlConnectionAuthority(previous) != gatewayControlConnectionAuthority(binding) ||
                            binding.revoked &&
                            !previous.revoked ||
                            binding.revocationPending &&
                            !previous.revocationPending
                        )
                ) {
                    transport.retire(previous)
                }
                previous?.qualifiedReadRoutes.orEmpty().filter { route ->
                    updated.qualifiedReadRoutes.none { it == route }
                }.forEach { route -> transport.retire(requireNotNull(previous).copy(endpoint = route.endpoint)) }
            }
        } finally {
            bytes.fill(0)
        }
    }

    private suspend fun savePairing(value: GatewayControlPairing) {
        val bytes = json.encodeToString(value).toByteArray(Charsets.UTF_8)
        try {
            vault.put(pairingReference(value.profileUid), bytes)
        } finally {
            bytes.fill(0)
        }
    }

    // A verified grant survives a restart even if the first /settings read was interrupted.
    private val GatewayControlBinding.awaitingFirstSettings: Boolean
        get() = snapshot == null &&
            engineeringBindingConfirmed &&
            role == "owner" &&
            !connectedAccount &&
            !revoked &&
            !revocationPending &&
            pending == null &&
            token.isNotBlank() &&
            principalId == "paired:$deviceId"

    private fun publish(profile: PlatformV2, phase: GatewayControlPhase, binding: GatewayControlBinding? = null, message: String? = null, fresh: Boolean = false, deviceFingerprint: String? = null, pairingExpiresAt: Long? = null) {
        mutable.update {
            val previous = it[profile.uid]
            it + (
                profile.uid to GatewayControlState(
                    phase,
                    if (binding != null) binding.snapshot else previous?.snapshot,
                    binding?.lastConfirmedAtMillis ?: if (fresh) System.currentTimeMillis() else previous?.receivedAtMillis.takeIf { binding == null },
                    message,
                    binding?.engineeringBindingConfirmed ?: false,
                    profile.name.take(120),
                    if (phase == GatewayControlPhase.PAIRING) deviceFingerprint ?: previous?.deviceFingerprint else null,
                    binding?.endpoint,
                    binding?.revocationPending == true,
                    binding?.pending,
                    binding?.qualifiedReadRoutes.orEmpty().filter { route -> binding != null && usableReadRoute(binding, route) },
                    binding != null && !binding.connectedAccount && !binding.revoked && !binding.revocationPending && binding.engineeringBindingConfirmed,
                    pairingExpiresAt,
                    awaitingFirstSettings = phase == GatewayControlPhase.STALE && binding?.awaitingFirstSettings == true
                )
                )
        }
    }

    private suspend fun exchange(binding: GatewayControlBinding, method: String, path: String, body: String = ""): GatewayControlResponse {
        check(!binding.revoked) { "This phone's Gateway access was revoked. Pair it again on the PC." }
        if (binding.connectedAccount) return transport.accountExchange(binding, method, path, body)
        return transport.exchange(binding.endpoint, binding.fingerprint, binding.installationId, binding.token, binding.keyAlias, method, path, body)
    }

    private suspend fun snapshot(binding: GatewayControlBinding): GatewayControlSnapshot {
        val response = exchange(binding, "GET", "/gateway/settings")
        if (!binding.connectedAccount && response.status in setOf(401, 403)) throw GatewayControlRevoked()
        check(response.status == 200) { "Gateway settings are unavailable. Reconnect to read their current state." }
        return json.decodeFromString<GatewayControlSnapshot>(response.body).validate(binding.installationId, binding.principalId)
    }

    /** Does not contact the PC, refresh a session, or finish an invitation. */
    suspend fun hasSavedPluginOwner(profile: PlatformV2): Boolean = mutex(profile.uid).withLock {
        val binding = load(profile.uid) ?: return@withLock false
        binding.originalEndpoint == original(profile) &&
            binding.role == "owner" &&
            binding.engineeringBindingConfirmed &&
            !binding.revoked &&
            !binding.revocationPending &&
            canRememberGatewayOwner(profile.apiUrl, binding.principalId)
    }

    /** Background reconnect only reads previously approved controls. Never claim a pending invitation here. */
    suspend fun refreshExistingOwner(profile: PlatformV2): GatewayControlState? = mutex(profile.uid).withLock {
        val binding = load(profile.uid) ?: return@withLock null
        if (binding.originalEndpoint != original(profile) ||
            binding.role != "owner" ||
            !binding.engineeringBindingConfirmed ||
            binding.revocationPending ||
            binding.pending != null ||
            pairing(profile.uid)?.let { it.expiresAt > System.currentTimeMillis() / 1000 } == true ||
            !canRememberGatewayOwner(profile.apiUrl, binding.principalId)
        ) {
            return@withLock null
        }
        refreshLocked(profile, binding)
        states.value[profile.uid]
    }

    suspend fun refresh(profile: PlatformV2) = mutex(profile.uid).withLock {
        val endpoint = original(profile)
        val binding = load(profile.uid)
        val pendingPair = pairing(profile.uid)
        val waiting = pendingPair?.originalEndpoint == endpoint && pendingPair.expiresAt > System.currentTimeMillis() / 1000
        if (waiting) {
            requireNotNull(pendingPair)
            // A restarted phone can still cancel an in-flight request when the PC is offline.
            if (pendingPair.code.startsWith("ask_") && states.value[profile.uid]?.phase != GatewayControlPhase.PAIRING) {
                publishWaiting(profile, pendingPair, "Checking the request on the PC…")
            }
            finishLocked(profile, pendingPair)
            return@withLock
        }
        val expired = pendingPair?.originalEndpoint == endpoint
        if (expired) vault.delete(pairingReference(profile.uid))
        if (binding == null || binding.originalEndpoint != endpoint) {
            publish(profile, GatewayControlPhase.UNPAIRED, message = if (expired) "Pairing expired. Connect again for a new request." else null)
            return@withLock
        }
        refreshLocked(profile, binding)
    }

    private suspend fun refreshLocked(profile: PlatformV2, binding: GatewayControlBinding) {
        if (binding.revoked) {
            publish(profile, GatewayControlPhase.REVOKED, binding, "Access revoked. Ask the PC owner to allow this phone again.")
            return
        }
        try {
            if (binding.pending != null) {
                reconcile(profile, binding)
            } else {
                val observed = if (binding.awaitingFirstSettings) {
                    withTimeoutOrNull(8_000) { snapshot(binding) } ?: throw IOException("Could not read Gateway settings.")
                } else {
                    snapshot(binding)
                }
                check(observed.revision >= (binding.snapshot?.revision ?: 0))
                val updated = binding.copy(snapshot = observed, lastConfirmedAtMillis = System.currentTimeMillis())
                save(updated)
                publish(profile, GatewayControlPhase.LIVE, updated, if (binding.revocationPending) "The previous revoke request was not confirmed. Review and revoke again if needed." else null, fresh = true)
            }
        } catch (revoked: GatewayControlRevoked) {
            val cleared = binding.copy(token = "", revoked = true, revocationPending = false)
            save(cleared)
            publish(profile, GatewayControlPhase.REVOKED, cleared, "This phone no longer has access. Saved jobs remain on the Gateway.")
        } catch (failure: Exception) {
            if (failure is CancellationException && !binding.awaitingFirstSettings) throw failure
            val message = when {
                binding.awaitingFirstSettings -> "The PC approved this phone. Reconnect to load settings."
                binding.pending != null -> "The original change has no confirmed receipt yet. Refresh checks it without resending."
                else -> "Offline or changed certificate. Refresh to check the last confirmed settings before applying changes."
            }
            publish(profile, if (binding.pending == null) GatewayControlPhase.STALE else GatewayControlPhase.RECONCILING, binding, message)
            if (failure is CancellationException) throw failure
        }
    }

    suspend fun connectAccount(profile: PlatformV2, admission: GatewayAdmissionSetting) = mutex(profile.uid).withLock {
        require(admission.connectedSettings && (admission.principalId.startsWith("tailnet:device-") || admission.principalId == "local:single-user"))
        val endpoint = original(profile)
        val saved = load(profile.uid)
        if (saved?.originalEndpoint == endpoint) {
            check(saved.connectedAccount && saved.principalId == admission.principalId && saved.installationId == admission.gatewayId)
            check(saved.pending == null && !saved.revoked)
        } else {
            check(saved?.pending == null)
        }
        val binding = GatewayControlBinding(
            profileUid = profile.uid, originalEndpoint = endpoint, endpoint = endpoint, fingerprint = "",
            installationId = admission.gatewayId, principalId = admission.principalId, deviceId = "", role = "owner",
            token = "", keyAlias = "", engineeringBindingConfirmed = true, connectedAccount = true
        )
        val updated = binding.copy(snapshot = snapshot(binding), lastConfirmedAtMillis = System.currentTimeMillis())
        save(updated)
        publish(profile, GatewayControlPhase.LIVE, updated, fresh = true)
    }

    suspend fun connectionSettings(profile: PlatformV2, command: JsonObject? = null): JsonObject = mutex(profile.uid).withLock {
        val binding = requireNotNull(load(profile.uid))
        check(binding.originalEndpoint == original(profile) && !binding.revoked && !binding.revocationPending && binding.pending == null)
        val state = requireNotNull(binding.snapshot)
        check(state.role == "owner" && state.capabilities["connectionSettings.v1"] == JsonPrimitive(true))
        val response = exchange(binding, if (command == null) "GET" else "PATCH", "/gateway/settings/connection", command?.toString().orEmpty())
        if (response.status == 409) throw GatewayConnectionSettingsChanged()
        check(response.status == 200)
        json.decodeFromString<JsonObject>(response.body)
    }

    /** Opening Marketplace must not start enrollment, change chat routing or finish a pending settings write. */
    suspend fun marketplaceOwner(profile: PlatformV2): GatewayControlSnapshot? = mutex(profile.uid).withLock {
        val binding = load(profile.uid) ?: return@withLock null
        if (binding.originalEndpoint != original(profile) || binding.role != "owner") return@withLock null
        check(!binding.revoked && !binding.revocationPending && binding.pending == null)
        check(pairing(profile.uid)?.let { it.expiresAt > System.currentTimeMillis() / 1000 } != true)
        refreshLocked(profile, binding)
        val current = checkNotNull(states.value[profile.uid])
        check(current.writable)
        checkNotNull(current.snapshot)
    }

    suspend fun plugins(profile: PlatformV2, expected: GatewayControlSnapshot, request: GatewayPluginRequest?): GatewayPluginResponse = mutex(profile.uid).withLock {
        val binding = requireNotNull(load(profile.uid))
        check(binding.originalEndpoint == original(profile) && !binding.revoked && !binding.revocationPending && binding.pending == null)
        check(expected.offersPlugins && binding.role == "owner" && binding.snapshot?.offersPlugins == true)
        check(binding.installationId == expected.installationId && binding.principalId == expected.principalId)
        if (request?.action == "install_enable") {
            check(expected.offersInstallAndEnable && binding.snapshot?.offersInstallAndEnable == true)
        }
        if (request?.managedBy != null) {
            check(binding.engineeringBindingConfirmed && canRememberGatewayOwner(profile.apiUrl, binding.principalId))
            check(request.managedBy == gatewayControlDigest("${binding.installationId}|${binding.principalId}"))
            check(pairing(profile.uid)?.let { it.expiresAt > System.currentTimeMillis() / 1000 } != true)
        }
        val response = exchange(binding, if (request == null) "GET" else "POST", PLUGIN_PATH, request?.encode().orEmpty())
        response.pluginResult(request, json)
    }

    suspend fun marketplace(
        profile: PlatformV2,
        packageId: String? = null,
        expected: GatewayControlSnapshot? = null,
        testOnly: Boolean = false
    ): JsonObject = mutex(profile.uid).withLock {
        require(packageId == null || packageId in setOf("core", "browser", "documents"))
        val binding = requireNotNull(load(profile.uid))
        check(binding.originalEndpoint == original(profile) && !binding.revoked && !binding.revocationPending && binding.pending == null)
        val state = requireNotNull(binding.snapshot)
        check(binding.role == "owner" && state.role == "owner" && "update_mode" in state.writableFields && state.capabilities["marketplace.v1"] == JsonPrimitive(true))
        if (expected != null) {
            check(expected.installationId == binding.installationId && expected.principalId == binding.principalId)
            check(expected.role == "owner" && "update_mode" in expected.writableFields && expected.capabilities["marketplace.v1"] == JsonPrimitive(true))
        }
        if (testOnly) check(packageId != null && state.capabilities["marketplace.verify.v1"] == JsonPrimitive(true))
        val payload = packageId?.let {
            buildJsonObject {
                put("profile", JsonPrimitive(it))
                put("confirmed", JsonPrimitive(true))
                if (testOnly) put("action", JsonPrimitive("test"))
            }
        }
        val result = exchange(binding, if (payload == null) "GET" else "POST", "/gateway/marketplace", payload?.toString().orEmpty())
        check(result.status == 200)
        json.decodeFromString<JsonObject>(result.body).also { check(it["version"] == JsonPrimitive(1) && it["packages"] is JsonObject) }
    }

    suspend fun updateGateway(profile: PlatformV2, target: String?) = mutex(profile.uid).withLock {
        val binding = requireNotNull(load(profile.uid))
        check(binding.originalEndpoint == original(profile) && !binding.revoked && !binding.revocationPending && binding.pending == null)
        val observed = snapshot(binding)
        val updates = requireNotNull(observed.updates)
        check(observed.role == "owner" && "update_mode" in observed.writableFields)
        if (target != null) check(updates.state == "available" && updates.available == target)
        val body = buildJsonObject {
            put("action", JsonPrimitive(if (target == null) "check" else "install"))
            if (target != null) put("target", JsonPrimitive(target))
        }
        check(exchange(binding, "POST", "/gateway/updates", body.toString()).status == 200)
        publish(profile, GatewayControlPhase.LIVE, binding, "Request accepted. Waiting for the Gateway to report its update status.")
    }

    suspend fun pair(profile: PlatformV2, link: String) = beginConnection(profile, GatewayPairingLink.parse(link, System.currentTimeMillis() / 1000), false)

    /** User action only. Refresh and process recovery never send request_approval. */
    suspend fun requestPairing(profile: PlatformV2, offer: GatewayPairingLink, deviceName: String) =
        claimOffer(profile, offer, null, gatewayPairingDeviceName(deviceName))

    /** Keep the human-entered code out of the vault and every automatic retry. */
    suspend fun pairWithCode(profile: PlatformV2, offer: GatewayPairingLink, input: String) =
        claimOffer(profile, offer, requireNotNull(gatewayPairingCode(input)), null)

    private suspend fun claimOffer(profile: PlatformV2, offer: GatewayPairingLink, code: String?, deviceName: String?) = mutex(profile.uid).withLock {
        require((code == null) != (deviceName == null))
        val endpoint = original(profile)
        val now = System.currentTimeMillis() / 1000
        if (offer.expiresAt <= now) throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.UNAVAILABLE)
        if (offer.profileEndpoint != endpoint || !offer.code.matches(Regex("ask_${offer.expiresAt}_[a-f0-9]{24}_[a-f0-9]{64}"))) {
            throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.CHANGED)
        }
        if (pairing(profile.uid)?.let { it.expiresAt > now } == true) {
            throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.ALREADY_PENDING)
        }
        val previous = load(profile.uid)
        if (previous != null) {
            check(previous.revoked && previous.pending == null && !previous.revocationPending)
            if (previous.originalEndpoint != endpoint ||
                previous.endpoint != offer.endpoint ||
                previous.installationId != offer.installationId ||
                previous.fingerprint != offer.fingerprint
            ) {
                throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.CHANGED)
            }
        }
        val alias = "gptmobile_gateway_control_${gatewayControlDigest(profile.uid + offer.endpoint)}"
        val pending = GatewayControlPairing(
            profile.uid, endpoint, offer.endpoint, offer.fingerprint, offer.installationId,
            offer.code, offer.expiresAt, alias, keys.publicKey(alias), gatewayPort = offer.gatewayPort,
            requestedApproval = deviceName != null
        )
        // Persist only the discovery ticket and key. After an interruption the PC can look up
        // an existing claim without receiving the short code or a second popup request.
        savePairing(pending)
        val accepted = try {
            claim(pending, code, deviceName)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SSLException) {
            vault.delete(pairingReference(profile.uid))
            throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.CHANGED)
        } catch (_: IOException) {
            publishWaiting(profile, pending, "Checking whether the request reached the PC…")
            return@withLock
        } catch (failure: Exception) {
            vault.delete(pairingReference(profile.uid))
            throw failure
        }
        withContext(NonCancellable) {
            savePairing(accepted)
            publishWaiting(profile, accepted)
        }
    }

    private fun publishWaiting(profile: PlatformV2, pending: GatewayControlPairing, message: String = "Waiting for approval on the PC.") {
        publish(profile, GatewayControlPhase.PAIRING, message = message, deviceFingerprint = approvalText(pending), pairingExpiresAt = pending.expiresAt)
    }

    suspend fun connectPrivate(profile: PlatformV2, address: GatewayPairingLink) = beginConnection(profile, address, true)

    suspend fun connectAccountAddress(profile: PlatformV2, address: GatewayPairingLink, account: GatewayAddressAccountKey) = beginConnection(profile, address, true, account)

    private suspend fun beginConnection(profile: PlatformV2, parsed: GatewayPairingLink, privateAddress: Boolean, account: GatewayAddressAccountKey? = null) = mutex(profile.uid).withLock {
        val endpoint = original(profile)
        require(parsed.profileEndpoint == null || parsed.profileEndpoint == endpoint) { "This link belongs to another Gateway address." }
        val alias = "gptmobile_gateway_control_${gatewayControlDigest(profile.uid + parsed.endpoint)}"
        val previous = load(profile.uid)
        if (privateAddress &&
            previous != null &&
            !previous.revoked &&
            previous.engineeringBindingConfirmed &&
            previous.installationId == parsed.installationId &&
            previous.originalEndpoint == endpoint &&
            previous.endpoint == parsed.endpoint &&
            previous.fingerprint == parsed.fingerprint
        ) {
            val confirmed = try {
                snapshot(previous)
            } catch (_: GatewayControlRevoked) {
                null
            }
            if (confirmed?.capabilities?.get("privateAddress.v1") == JsonPrimitive(true)) {
                if (previous.pending != null) {
                    reconcile(profile, previous)
                } else {
                    val updated = previous.copy(snapshot = confirmed, lastConfirmedAtMillis = System.currentTimeMillis())
                    save(updated)
                    publish(profile, GatewayControlPhase.LIVE, updated, fresh = true)
                }
                return@withLock
            }
        }
        check(previous?.pending == null) { "Reconcile the original Gateway change before replacing its connection." }
        val publicKey = keys.publicKey(alias)
        val proof = account?.deviceProof(parsed, publicKey) ?: parsed.code
        val pending = GatewayControlPairing(profile.uid, endpoint, parsed.endpoint, parsed.fingerprint, parsed.installationId, proof, parsed.expiresAt, alias, publicKey, gatewayPort = parsed.gatewayPort, privateAddress = privateAddress)
        savePairing(pending)
        if (!privateAddress) publish(profile, GatewayControlPhase.PAIRING, previous, "Requesting owner confirmation on the selected PC…", deviceFingerprint = approvalText(pending), pairingExpiresAt = pending.expiresAt)
        finishLocked(profile, pending)
    }

    private fun approvalText(pending: GatewayControlPairing): String = if (pending.code.startsWith("ask_")) {
        gatewayApprovalText(pending.installationId, pending.fingerprint, pending.code, pending.publicKey)
    } else {
        gatewayControlDigest(pending.publicKey)
    }

    private fun errorCode(result: GatewayControlResponse): String? {
        val data = runCatching { json.parseToJsonElement(result.body) as? JsonObject }.getOrNull()
        val error = data?.get("error") as? JsonObject
        return (error?.get("code") as? JsonPrimitive)?.contentOrNull
    }

    private suspend fun pairingExchange(pending: GatewayControlPairing, path: String, body: String): GatewayControlResponse {
        val remaining = pending.expiresAt * 1000 - System.currentTimeMillis()
        return withTimeoutOrNull(remaining.coerceIn(1, 8_000)) {
            transport.exchange(pending.endpoint, pending.fingerprint, pending.installationId, pending.code, pending.keyAlias, "POST", path, body)
        } ?: throw IOException("The PC did not respond to the pairing request.")
    }

    private suspend fun claim(pending: GatewayControlPairing, pairingCode: String? = null, requestDevice: String? = null): GatewayControlPairing {
        val body = buildJsonObject {
            put("installation_id", pending.installationId)
            put("device_name", requestDevice ?: "Nexus AI Android")
            if (requestDevice != null) put("request_approval", true)
            put("public_key", pending.publicKey)
            if (pairingCode != null) put("pairing_code", pairingCode)
        }.toString()
        val result = pairingExchange(pending, "/gateway/pairing/claim", body)
        if (result.status == 408 || result.status in 500..599) throw IOException("Could not confirm the pairing request.")
        if (pending.code.startsWith("ask_") && pairingCode == null && result.status !in setOf(200, 201, 202)) {
            when (errorCode(result)) {
                "access_revoked" -> throw GatewayPairingCodeRejected(GatewayPairingCodeRejected.Reason.REVOKED)
                "installation_changed", "approval_unverified" -> throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.CHANGED)
                "too_many_approval_requests" -> throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.BUSY)
                else -> throw GatewayPairingRequestRejected(GatewayPairingRequestRejected.Reason.UNAVAILABLE)
            }
        }
        if (pairingCode != null && result.status in setOf(401, 429)) {
            when (errorCode(result)) {
                "pairing_code_locked" -> throw GatewayPairingCodeRejected(GatewayPairingCodeRejected.Reason.LOCKED)
                "pairing_code_required", "pairing_code_invalid" -> throw GatewayPairingCodeRejected(GatewayPairingCodeRejected.Reason.INVALID)
                "access_revoked" -> throw GatewayPairingCodeRejected(GatewayPairingCodeRejected.Reason.REVOKED)
                "too_many_approval_requests" -> throw GatewayPairingCodeRejected(GatewayPairingCodeRejected.Reason.PENDING_LIMIT)
            }
        }
        check(result.status in setOf(200, 201, 202)) { "The pairing code was not accepted. Create a new code on the PC." }
        val data = json.parseToJsonElement(result.body) as? JsonObject ?: error("Invalid pairing response.")
        val id = (data["pairing_id"] as? JsonPrimitive)?.contentOrNull
        require(id?.matches(Regex("[A-Za-z0-9_-]{1,160}")) == true)
        require(data["state"] in setOf(JsonPrimitive("awaiting_confirmation"), JsonPrimitive("approved")))
        // Older Windows builds return SQLite REAL values such as 1700000000.0.
        val rawExpiry = requireNotNull((data["expires_at"] as? JsonPrimitive)?.takeUnless { it.isString }?.doubleOrNull)
        val expires = rawExpiry.toLong()
        require(expires.toDouble() == rawExpiry)
        require(expires > System.currentTimeMillis() / 1000 && expires <= pending.expiresAt)
        return pending.copy(pairingId = id, expiresAt = expires)
    }

    suspend fun finishPairing(profile: PlatformV2) = mutex(profile.uid).withLock {
        finishLocked(profile, requireNotNull(pairing(profile.uid)) { "Open a connection link from the PC." })
    }

    private suspend fun pairingAction(pending: GatewayControlPairing, path: String): GatewayControlResponse {
        val body = buildJsonObject {
            put("pairing_id", requireNotNull(pending.pairingId))
            put("public_key", pending.publicKey)
        }.toString()
        return pairingExchange(pending, path, body)
    }

    /** Stop locally before attempting a withdrawal. A dropped response must never restart polling. */
    suspend fun cancelPairing(profile: PlatformV2, expectedFingerprint: String? = null) = mutex(profile.uid).withLock {
        val pending = pairing(profile.uid) ?: return@withLock
        require(pending.originalEndpoint == original(profile))
        check(expectedFingerprint == null || expectedFingerprint == approvalText(pending))
        withContext(NonCancellable) {
            vault.delete(pairingReference(profile.uid))
            publish(profile, GatewayControlPhase.UNPAIRED, message = "Pairing cancelled on this phone.")
        }
        if (!pending.code.startsWith("ask_") || pending.expiresAt <= System.currentTimeMillis() / 1000) return@withLock
        val result = try {
            withTimeoutOrNull(4_000) {
                val existing = if (pending.pairingId == null) claim(pending) else pending
                val response = pairingAction(existing, "/gateway/pairing/cancel")
                if (response.status == 200) {
                    val receipt = json.decodeFromString<JsonObject>(response.body)
                    check(receipt["pairing_id"] == JsonPrimitive(existing.pairingId) && receipt["state"] == JsonPrimitive("cancelled"))
                }
                response
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        val message = when {
            result?.status == 200 -> "Pairing cancelled."
            result != null && errorCode(result) == "pairing_already_completed" -> "Approval finished before cancellation. Remove this phone in Devices on the PC."
            else -> "Stopped on this phone. Dismiss any remaining request on the PC."
        }
        publish(profile, GatewayControlPhase.UNPAIRED, message = message)
    }

    private suspend fun finishLocked(profile: PlatformV2, saved: GatewayControlPairing) {
        var pending = saved
        require(pending.originalEndpoint == original(profile) && pending.expiresAt > System.currentTimeMillis() / 1000)
        val response = if (pending.privateAddress) {
            val body = buildJsonObject { put("public_key", pending.publicKey) }.toString()
            transport.exchange(pending.endpoint, pending.fingerprint, pending.installationId, pending.code, pending.keyAlias, "POST", "/gateway/connect", body)
        } else {
            if (pending.pairingId == null) {
                pending = try {
                    claim(pending).also { savePairing(it) }
                } catch (failure: IllegalStateException) {
                    if (failure !is GatewayPairingRequestRejected && failure !is GatewayPairingCodeRejected) throw failure
                    vault.delete(pairingReference(profile.uid))
                    publish(profile, GatewayControlPhase.UNPAIRED, message = "The PC could not confirm the request. Try pairing again.")
                    return
                }
            }
            pairingAction(pending, "/gateway/pairing/finish")
        }
        if (response.status == 202) {
            publishWaiting(profile, pending)
            return
        }
        if (pending.code.startsWith("ask_") && response.status in setOf(400, 401, 403, 404, 409, 410)) {
            val message = when (errorCode(response)) {
                "pairing_denied" -> "The PC declined this request. You can send a new one."
                "pairing_cancelled" -> "Pairing cancelled."
                "access_revoked" -> "This phone’s access was revoked. Review Devices on the PC."
                "approval_unavailable" -> "The request expired. Try pairing again."
                "approval_scope_changed" -> "Access changed on the PC. Send a new request."
                else -> "The PC could not confirm this request. Try pairing again."
            }
            vault.delete(pairingReference(profile.uid))
            publish(profile, GatewayControlPhase.UNPAIRED, message = message)
            return
        }
        check(response.status == 200) { if (pending.privateAddress) "Gateway could not confirm this connection. Reconnect using the PC’s address." else "Pairing is unavailable or expired. Create a new link on the PC." }
        val data = json.parseToJsonElement(response.body) as? JsonObject ?: error("Invalid pairing response.")
        fun text(name: String) = requireNotNull((data[name] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull).also { require(it.length in 1..2048 && it.none(Char::isISOControl)) }
        require(text("installation_id") == pending.installationId && gatewayControlEndpoint(text("endpoint")) == pending.endpoint && text("fingerprint") == pending.fingerprint)
        pending.gatewayPort?.let { require(data["engineering_connection"] == JsonPrimitive(true) && data["gateway_port"] == JsonPrimitive(it)) }
        val principal = text("principal_id")
        require(principal.matches(Regex("paired:[a-f0-9]{32}")) && text("role") in setOf("owner", "viewer"))
        val deviceId = text("device_id")
        require(principal == "paired:$deviceId")
        val previous = load(profile.uid)
        require(previous?.pending == null || previous.installationId == pending.installationId && previous.principalId == principal && previous.endpoint == pending.endpoint && previous.fingerprint == pending.fingerprint)
        val gatewayPort = (data["gateway_port"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull?.takeIf { it in 1..65535 }
        val verifiedEndpoint = gatewayPort?.let { URI("http", null, URI(pending.endpoint).host, it, "/v1", null, null) }
        val sameOwner = previous?.takeIf {
            !it.revoked &&
                !it.revocationPending &&
                it.role == "owner" &&
                it.originalEndpoint == pending.originalEndpoint &&
                it.installationId == pending.installationId &&
                it.principalId == principal &&
                it.endpoint == pending.endpoint &&
                it.fingerprint == pending.fingerprint
        }
        var binding = GatewayControlBinding(
            profile.uid, pending.originalEndpoint, pending.endpoint, pending.fingerprint, pending.installationId, principal, deviceId, text("role"), text("token"), pending.keyAlias,
            engineeringBindingConfirmed = text("role") == "owner" && (verifiedEndpoint == URI(pending.originalEndpoint) || sameOwner?.engineeringBindingConfirmed == true),
            pending = previous?.pending
        )
        withContext(NonCancellable) {
            save(binding)
            vault.delete(pairingReference(profile.uid))
        }
        if (binding.awaitingFirstSettings) {
            refreshLocked(profile, binding)
            return
        }
        binding = binding.copy(snapshot = snapshot(binding), lastConfirmedAtMillis = System.currentTimeMillis())
        save(binding)
        publish(profile, GatewayControlPhase.LIVE, binding, "Connected to this PC.", fresh = true)
    }

    suspend fun apply(profile: PlatformV2, expectedRevision: Long, changes: JsonObject, confirmEngineeringBinding: Boolean = false) = mutex(profile.uid).withLock {
        var binding = requireNotNull(load(profile.uid))
        require(binding.originalEndpoint == original(profile) && !binding.revoked && !binding.revocationPending)
        check(binding.pending == null) { "Read the original change receipt before requesting another change." }
        check(pairing(profile.uid)?.expiresAt?.let { it > System.currentTimeMillis() / 1000 } != true) { "Finish the requested pairing before changing Gateway settings." }
        val observed = snapshot(binding)
        if (observed.revision != expectedRevision) {
            binding = binding.copy(snapshot = observed, lastConfirmedAtMillis = System.currentTimeMillis())
            save(binding)
            publish(profile, GatewayControlPhase.CONFLICT, binding, "Changed on another device. Review the current values before applying your draft again.", fresh = true)
            return@withLock
        }
        observed.validateChanges(changes)
        val bindingOn = changes["engineering_enabled"] == JsonPrimitive(true)
        check(!bindingOn || binding.engineeringBindingConfirmed || confirmEngineeringBinding) { "Confirm the target PC and owner scope before enabling Engineering." }
        val command = GatewayControlCommand(binding.installationId, observed.revision, UUID.randomUUID().toString().replace("-", ""), changes)
        // Persist before dispatch. Only an explicit retry after a missing receipt may resend this exact command.
        binding = binding.copy(pending = command, snapshot = observed, lastConfirmedAtMillis = System.currentTimeMillis())
        save(binding)
        publish(profile, GatewayControlPhase.SAVING, binding, "Applying the requested setting on ${profile.name.take(80)}…")
        dispatchPrepared(profile, binding)
    }

    private suspend fun dispatchPrepared(profile: PlatformV2, prepared: GatewayControlBinding) {
        var binding = prepared
        val command = requireNotNull(binding.pending)
        try {
            val response = exchange(binding, "PATCH", "/gateway/settings", json.encodeToString(command))
            val receipt = runCatching { json.decodeFromString<GatewayControlReceipt>(response.body).validate(command, binding.principalId) }.getOrNull()
            when {
                receipt != null -> acceptReceipt(profile, binding, receipt)
                response.status in setOf(401, 403) -> {
                    binding = binding.copy(token = "", revoked = true)
                    save(binding)
                    publish(profile, GatewayControlPhase.REVOKED, binding, "Access revoked. This change was refused.")
                }
                else -> publish(profile, GatewayControlPhase.RECONCILING, binding, "Change outcome unknown. Refresh checks the original receipt without resending.")
            }
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { publish(profile, GatewayControlPhase.RECONCILING, binding, "The saved change needs its original receipt checked.") }
            throw cancelled
        } catch (_: Exception) {
            publish(profile, GatewayControlPhase.RECONCILING, binding, "Change outcome unknown. Refresh checks the original receipt without resending.")
        }
    }

    /** User action only. Refresh/reconnect never calls this method or repeats a mutation. */
    suspend fun retryPending(profile: PlatformV2, expected: GatewayControlCommand, expectedPrincipal: String, expectedEndpoint: String) = mutex(profile.uid).withLock {
        var binding = requireNotNull(load(profile.uid))
        require(binding.originalEndpoint == original(profile) && !binding.revoked && !binding.revocationPending)
        require(binding.pending == expected && binding.installationId == expected.installationId && binding.principalId == expectedPrincipal && binding.endpoint == expectedEndpoint) {
            "The original change or paired target changed. Review its retained receipt before retrying."
        }
        require(expected.commandId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
        publish(profile, GatewayControlPhase.RECONCILING, binding, "Checking whether this original change already reached the PC…")
        try {
            val response = exchange(binding, "GET", "/gateway/settings/commands/${expected.commandId}")
            when (response.status) {
                200 -> acceptReceipt(profile, binding, json.decodeFromString<GatewayControlReceipt>(response.body))
                401, 403 -> throw GatewayControlRevoked()
                404 -> {
                    // Preserve the original revision and body even if a host edit now makes them stale.
                    // The host can return a durable rejection; a replacement command is never invented.
                    binding = binding.copy(snapshot = snapshot(binding), lastConfirmedAtMillis = System.currentTimeMillis())
                    save(binding)
                    publish(profile, GatewayControlPhase.SAVING, binding, "Retrying the original reviewed change on ${profile.name.take(80)}…", fresh = true)
                    dispatchPrepared(profile, binding)
                }
                else -> publish(profile, GatewayControlPhase.RECONCILING, binding, "The original receipt could not be checked. This change was not resent.")
            }
        } catch (revoked: GatewayControlRevoked) {
            binding = binding.copy(token = "", revoked = true)
            save(binding)
            publish(profile, GatewayControlPhase.REVOKED, binding, "This phone's access was revoked. The original change is retained.")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            publish(profile, GatewayControlPhase.RECONCILING, binding, "The original receipt remains unconfirmed. Refresh to check its saved outcome.")
        }
    }

    private suspend fun acceptReceipt(profile: PlatformV2, binding: GatewayControlBinding, receipt: GatewayControlReceipt) {
        val command = requireNotNull(binding.pending)
        receipt.validate(command, binding.principalId)
        val updated = binding.copy(
            snapshot = receipt.snapshot,
            lastConfirmedAtMillis = System.currentTimeMillis(),
            pending = null,
            engineeringBindingConfirmed = binding.engineeringBindingConfirmed || receipt.status != "rejected" && command.changes["engineering_enabled"] == JsonPrimitive(true)
        )
        save(updated)
        publish(
            profile,
            if (receipt.status == "rejected" && receipt.httpStatus == 409) GatewayControlPhase.CONFLICT else GatewayControlPhase.LIVE,
            updated,
            when (receipt.status) {
                "rejected" -> "The Gateway refused this change before applying it. Review its current values and supported settings."
                "superseded" -> "This change was saved earlier, then changed on another device. Showing the latest Gateway values."
                "waiting_for_jobs" -> "Saved. Waiting for the listed jobs before applying the remaining settings."
                "setup_required" -> "Saved. Complete the listed prerequisites on the PC."
                "waiting_pc" -> "Request saved for review on the PC. The requested host action has not been performed."
                "reviewed" -> "The PC marked this request as reviewed. This receipt does not confirm a host operation."
                else -> if (GatewayControlField.LLAMA_STARTUP.wire in command.changes) {
                    "Saved on ${profile.name.take(80)} for the next llama-server launch. The server was not restarted."
                } else {
                    "Applied on ${profile.name.take(80)}."
                }
            },
            fresh = true
        )
    }

    private suspend fun reconcile(profile: PlatformV2, binding: GatewayControlBinding) {
        val command = requireNotNull(binding.pending)
        val response = exchange(binding, "GET", "/gateway/settings/commands/${command.commandId}")
        if (!binding.connectedAccount && response.status in setOf(401, 403)) throw GatewayControlRevoked()
        if (response.status == 200) {
            acceptReceipt(profile, binding, json.decodeFromString<GatewayControlReceipt>(response.body))
        } else {
            publish(profile, GatewayControlPhase.RECONCILING, binding, "The original change receipt is unavailable. No replacement change was sent.")
        }
    }

    suspend fun revoke(profile: PlatformV2) = mutex(profile.uid).withLock {
        var binding = requireNotNull(load(profile.uid))
        require(!binding.connectedAccount && binding.originalEndpoint == original(profile) && binding.pending == null)
        binding = binding.copy(revocationPending = true)
        save(binding)
        val response = exchange(binding, "DELETE", "/gateway/devices/self")
        if (response.status in setOf(200, 204, 401, 403)) {
            binding = binding.copy(token = "", revoked = true, revocationPending = false)
            save(binding)
            publish(profile, GatewayControlPhase.REVOKED, binding, "This phone's control access is revoked. Saved work remains on the Gateway.")
        } else {
            publish(profile, GatewayControlPhase.STALE, binding, "Revocation is unconfirmed. Refresh to check this original grant.")
        }
    }

    /** The user supplies this address explicitly. The original pin and device grant authenticate it. */
    suspend fun qualifyReadRoute(profile: PlatformV2, address: String) {
        val endpoint = gatewayControlEndpoint(address.trim())
        val captured = mutex(profile.uid).withLock {
            requireNotNull(load(profile.uid)).also {
                require(it.originalEndpoint == original(profile))
                requireReadRouteOwner(it)
                require(endpoint != it.endpoint && endpoint.length <= 2048) { "Use a different secure address for this same Gateway." }
            }
        }
        val observed = readRouteSnapshot(captured, endpoint)
        mutex(profile.uid).withLock {
            val current = requireSameReadOwner(captured)
            val before = current.qualifiedReadRoutes.singleOrNull { it.endpoint == endpoint }
            val others = current.qualifiedReadRoutes.filterNot { it.endpoint == endpoint }
            check(others.size < MAX_READ_ROUTES) { "Remove an unused alternate address before adding another." }
            val now = System.currentTimeMillis()
            val route = GatewayQualifiedReadRoute(
                before?.id ?: UUID.randomUUID().toString().replace("-", ""),
                UUID.randomUUID().toString().replace("-", ""), endpoint, readRouteAuthority(current),
                current.installationId, current.principalId, current.role, now, now + READ_ROUTE_LIFETIME_MILLIS
            )
            val updated = current.copy(qualifiedReadRoutes = others + route)
            save(updated)
            publish(
                profile,
                states.value[profile.uid]?.phase ?: GatewayControlPhase.STALE,
                updated,
                "Alternate address verified for saved-task reads."
            )
            check(observed.installationId == route.installationId && observed.principalId == route.principalId)
        }
    }

    suspend fun removeReadRoute(profile: PlatformV2, routeId: String) = mutex(profile.uid).withLock {
        val current = requireNotNull(load(profile.uid))
        require(current.originalEndpoint == original(profile))
        val updated = current.copy(qualifiedReadRoutes = current.qualifiedReadRoutes.filterNot { it.id == routeId })
        save(updated)
        publish(
            profile,
            states.value[profile.uid]?.phase ?: GatewayControlPhase.STALE,
            updated,
            "Alternate address removed. Saved handoff receipts remain with their tasks."
        )
    }

    override suspend fun qualifiedReadRoutes(config: ProviderRequestConfig): List<GatewayQualifiedReadRoute> {
        val current = gatewayControlRoute(config.copy(gatewayReadRoute = null), config.profileUid?.let { load(it) }) ?: return emptyList()
        if (current.connectedAccount || !current.engineeringBindingConfirmed) return emptyList()
        return listOf(originalReadRoute(current)) + current.qualifiedReadRoutes.filter { usableReadRoute(current, it) }
    }

    override suspend fun prepareReadHandoff(config: ProviderRequestConfig, scope: GatewayReadRouteScope, routeId: String, revision: Int, cursor: Int): GatewayReadRouteHandoff {
        scope.validate()
        config.gatewayReadRoute?.let { previous ->
            previous.validate()
            require(previous.scope == scope) { "The previous read handoff belongs to a different original task." }
        }
        val captured = requireNotNull(gatewayControlRoute(config.copy(gatewayReadRoute = null), config.profileUid?.let { load(it) })) {
            "Restore the original paired Gateway before selecting another read address."
        }
        requireReadRouteOwner(captured)
        requireScope(config, captured, scope)
        val primary = originalReadRoute(captured)
        val route = requireNotNull(primary.takeIf { it.id == routeId } ?: captured.qualifiedReadRoutes.singleOrNull { it.id == routeId && usableReadRoute(captured, it) }) {
            "Verify this alternate address in Gateway settings before using it for a saved task."
        }
        readRouteSnapshot(captured, route.endpoint)
        return mutex(captured.profileUid).withLock {
            val current = requireSameReadOwner(captured)
            check(if (route.originalRoute) originalReadRoute(current) == route else current.qualifiedReadRoutes.any { it == route && usableReadRoute(current, it) }) { "The verified read address changed." }
            GatewayReadRouteHandoff(
                GatewayReadRouteSelection(
                    UUID.randomUUID().toString().replace("-", ""), route.id, route.qualificationId, route.endpoint,
                    config.gatewayReadRoute?.endpoint ?: current.endpoint, readRouteAuthority(current), scope,
                    System.currentTimeMillis(), revision, cursor, originalRoute = route.originalRoute
                )
            ).also { it.validate() }
        }
    }

    override suspend fun requireReadHandoff(config: ProviderRequestConfig) {
        if (config.gatewayReadRoute == null) return
        val current = requireNotNull(gatewayControlRoute(config, config.profileUid?.let { load(it) }))
        readRouteBinding(config, current, "GET", "/gateway/engineering/capabilities")
    }

    private fun readRouteAuthority(binding: GatewayControlBinding): String =
        gatewayControlDigest("${gatewayControlConnectionAuthority(binding)}|${binding.role}|${binding.engineeringBindingConfirmed}")

    private fun requireReadRouteOwner(binding: GatewayControlBinding) {
        check(!binding.connectedAccount && !binding.revoked && !binding.revocationPending && binding.engineeringBindingConfirmed) {
            "A current paired device grant is required for alternate read addresses."
        }
    }

    /** The original address remains available by explicit choice, authenticated again during preparation. */
    private fun originalReadRoute(binding: GatewayControlBinding): GatewayQualifiedReadRoute {
        val authority = readRouteAuthority(binding)
        return GatewayQualifiedReadRoute(
            gatewayControlDigest("original-route|$authority").take(32),
            gatewayControlDigest("original-qualification|$authority").take(32), binding.endpoint, authority,
            binding.installationId, binding.principalId, binding.role, 0, Long.MAX_VALUE, originalRoute = true
        )
    }

    private fun usableReadRoute(binding: GatewayControlBinding, route: GatewayQualifiedReadRoute): Boolean {
        val now = System.currentTimeMillis()
        return !binding.connectedAccount &&
            !binding.revoked &&
            !binding.revocationPending &&
            binding.engineeringBindingConfirmed &&
            !route.originalRoute &&
            route.id.matches(Regex("[a-f0-9]{32}")) &&
            route.qualificationId.matches(Regex("[a-f0-9]{32}")) &&
            route.endpoint != binding.endpoint &&
            runCatching { gatewayControlEndpoint(route.endpoint) == route.endpoint }.getOrDefault(false) &&
            route.authoritySha256 == readRouteAuthority(binding) &&
            route.installationId == binding.installationId &&
            route.principalId == binding.principalId &&
            route.role == binding.role &&
            route.qualifiedAtMillis in 1..now &&
            route.expiresAtMillis == route.qualifiedAtMillis + READ_ROUTE_LIFETIME_MILLIS &&
            now < route.expiresAtMillis
    }

    private suspend fun requireSameReadOwner(expected: GatewayControlBinding): GatewayControlBinding =
        requireNotNull(load(expected.profileUid)).also {
            requireReadRouteOwner(it)
            check(readRouteAuthority(it) == readRouteAuthority(expected)) { "The original paired Gateway authority changed." }
        }

    private fun requireScope(config: ProviderRequestConfig, binding: GatewayControlBinding, scope: GatewayReadRouteScope) {
        require(
            scope.profileUid == binding.profileUid &&
                scope.profileUid == config.profileUid &&
                scope.originalEndpoint == binding.originalEndpoint &&
                scope.originalEndpoint == config.apiUrl.trim().trimEnd('/') &&
                scope.installationId == binding.installationId &&
                scope.principalId == binding.principalId
        ) {
            "The saved task belongs to another Gateway connection or account."
        }
    }

    private fun readRouteBinding(config: ProviderRequestConfig, binding: GatewayControlBinding, method: String, path: String): GatewayControlBinding {
        val selected = config.gatewayReadRoute ?: return binding
        selected.validate()
        requireReadRouteOwner(binding)
        requireScope(config, binding, selected.scope)
        check(selected.authoritySha256 == readRouteAuthority(binding)) { "The saved handoff's original paired authority changed." }
        if (method != "GET") return binding
        check(selected.permits(path)) { "This alternate address is limited to the original saved task's reads." }
        if (selected.originalRoute) {
            val primary = originalReadRoute(binding)
            check(selected.endpoint == primary.endpoint && selected.routeId == primary.id && selected.qualificationId == primary.qualificationId) {
                "The original read address or authority changed."
            }
            return binding
        }
        val route = binding.qualifiedReadRoutes.singleOrNull { it.id == selected.routeId && it.qualificationId == selected.qualificationId }
        check(route != null && route.endpoint == selected.endpoint && usableReadRoute(binding, route)) {
            "The saved alternate address is expired, removed or changed. Verify it again before selecting a new handoff."
        }
        return binding.copy(endpoint = route.endpoint)
    }

    private suspend fun readRouteSnapshot(binding: GatewayControlBinding, endpoint: String): GatewayControlSnapshot {
        requireSameReadOwner(binding)
        val signed = transport.signed(endpoint, binding.fingerprint, binding.installationId, binding.token, binding.keyAlias, "GET", "/gateway/settings")
        signed.guardDispatch { start ->
            mutex(binding.profileUid).withLock {
                requireSameReadOwner(binding)
                start()
            }
        }
        signed.guardResponse { mutex(binding.profileUid).withLock { requireSameReadOwner(binding) } }
        val response = transport.exchangePrepared(signed, "GET")
        check(response.status == 200) { "The alternate address did not authenticate the original paired grant." }
        return json.decodeFromString<GatewayControlSnapshot>(response.body).validate(binding.installationId, binding.principalId).also {
            check(it.role == binding.role) { "The alternate address returned a different account role." }
        }
    }

    override suspend fun prepare(config: ProviderRequestConfig, method: String, path: String, body: String): GatewaySignedRequest? {
        val original = gatewayControlRoute(config, config.profileUid?.let { load(it) })
        check(original != null || config.gatewayReadRoute == null) { "The saved read handoff requires its original paired connection." }
        if (original == null) return null
        val binding = readRouteBinding(config, original, method, path)
        if (method == "GET" && config.gatewayReadRoute != null) require(body.isEmpty())
        val signed = transport.signed(binding.endpoint, binding.fingerprint, binding.installationId, binding.token, binding.keyAlias, method, path, body)
        try {
            // Signing may suspend while the owner re-pairs or revokes this grant.
            // A newer saved binding cannot lend its authority to an older request.
            val current = gatewayControlRoute(config, config.profileUid?.let { load(it) })?.let { readRouteBinding(config, it, method, path) }
            check(
                current != null &&
                    current.principalId == binding.principalId &&
                    current.deviceId == binding.deviceId &&
                    current.originalEndpoint == binding.originalEndpoint &&
                    gatewayControlConnectionAuthority(current) == gatewayControlConnectionAuthority(binding)
            ) { "The paired Gateway authority changed before dispatch. Restore the original connection." }
            signed.guardDispatch { start ->
                // Serialize the final start fence with durable re-pair/revoke.
                // Release the repository lock before awaiting any HTTP outcome.
                mutex(binding.profileUid).withLock {
                    val active = gatewayControlRoute(config, load(binding.profileUid))?.let { readRouteBinding(config, it, method, path) }
                    check(active != null && gatewayControlConnectionAuthority(active) == gatewayControlConnectionAuthority(binding)) {
                        "The paired Gateway authority changed before dispatch. Restore the original connection."
                    }
                    start()
                }
            }
            if (method == "GET" && config.gatewayReadRoute != null) {
                signed.guardResponse {
                    mutex(binding.profileUid).withLock {
                        val active = gatewayControlRoute(config, load(binding.profileUid))?.let { readRouteBinding(config, it, method, path) }
                        check(active != null && gatewayControlConnectionAuthority(active) == gatewayControlConnectionAuthority(binding)) {
                            "The read-route authority changed before its response was accepted."
                        }
                    }
                }
            }
            return signed
        } catch (failure: Throwable) {
            transport.retire(binding)
            signed.release()
            throw failure
        }
    }

    override suspend fun identity(config: ProviderRequestConfig): String? {
        val original = gatewayControlRoute(config, config.profileUid?.let { load(it) })
        check(original != null || config.gatewayReadRoute == null) { "The saved read handoff requires its original paired connection." }
        if (original == null) return null
        val binding = readRouteBinding(config, original, "GET", "/gateway/engineering/capabilities")
        // Read caches must observe replacement of the paired grant even when
        // its installation, principal and device identifiers remain unchanged.
        return gatewayControlDigest("${readRouteAuthority(binding)}|${config.gatewayReadRoute?.handoffId.orEmpty()}")
    }

    private companion object {
        const val MAX_READ_ROUTES = 8
        const val READ_ROUTE_LIFETIME_MILLIS = 24 * 60 * 60 * 1000L
    }
}

private class GatewayControlRevoked : IllegalStateException()

internal class GatewayConnectionSettingsChanged : IllegalStateException()
