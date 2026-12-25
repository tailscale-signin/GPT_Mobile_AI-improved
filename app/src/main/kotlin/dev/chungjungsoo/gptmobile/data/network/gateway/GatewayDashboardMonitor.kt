package dev.chungjungsoo.gptmobile.data.network.gateway

import dev.chungjungsoo.gptmobile.data.database.entity.PlatformV2
import dev.chungjungsoo.gptmobile.data.github.engineeringConfig
import dev.chungjungsoo.gptmobile.data.github.engineeringGatewayProfile
import dev.chungjungsoo.gptmobile.data.network.ProviderRequestConfig
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

internal data class GatewayDashboardTarget(
    val selectedProfileUid: String,
    val name: String,
    val host: String,
    val explicit: Boolean,
    val config: ProviderRequestConfig?,
    val problem: String? = null,
    val model: String? = null
) {
    val identity: String get() = config?.let(::gatewayDashboardIdentity) ?: "unavailable:$selectedProfileUid"
}

/** The selected engineering connection owns status; an inference address is not gateway discovery. */
internal fun gatewayDashboardTarget(selectedProfileUid: String, profiles: List<PlatformV2>, gatewayProfileUid: String?): GatewayDashboardTarget? {
    val selected = profiles.singleOrNull { it.uid == selectedProfileUid && it.enabled } ?: return null
    if (gatewayProfileUid.isNullOrBlank()) {
        return GatewayDashboardTarget(selectedProfileUid, "Gateway", "", false, null, "Select an engineering gateway connection in GitHub settings to view its status.")
    }
    val profile = engineeringGatewayProfile(profiles, gatewayProfileUid)
        ?: return GatewayDashboardTarget(selectedProfileUid, "Gateway", "", true, null, "The selected gateway connection is unavailable. Choose an enabled private Llama or Ollama connection in GitHub settings.")
    val address = runCatching { URI(profile.apiUrl.trim()) }.getOrNull()
    if (address == null || address.scheme !in setOf("http", "https") || address.host.isNullOrBlank() || address.rawUserInfo != null || address.rawQuery != null || address.rawFragment != null) {
        return GatewayDashboardTarget(selectedProfileUid, profile.name, "", true, null, "Check this gateway address in GitHub settings.")
    }
    val host = address.host + if (address.port >= 0) ":${address.port}" else ""
    return GatewayDashboardTarget(selectedProfileUid, profile.name, host, true, profile.engineeringConfig(), model = selected.model.takeIf(String::isNotBlank))
}

internal enum class GatewayDashboardPhase { HIDDEN, CONNECTING, LIVE, STALE, UNAVAILABLE, DENIED, RECONNECTING, DEGRADED, OFFLINE }

internal data class GatewayDashboardState(
    val target: GatewayDashboardTarget? = null,
    val phase: GatewayDashboardPhase = GatewayDashboardPhase.HIDDEN,
    val observation: GatewayDashboardObservation? = null,
    val message: String? = null,
    val readiness: GatewayReadinessObservation? = null,
    val resourceHistory: GatewayResourceHistory = GatewayResourceHistory(),
    val longHistory: GatewayLongHistory = GatewayLongHistory()
) {
    // Fresh statistics are independent of model readiness. A reachable gateway
    // with an unavailable model can still report accurate devices and jobs.
    fun isFresh(now: Long): Boolean = phase in setOf(GatewayDashboardPhase.LIVE, GatewayDashboardPhase.DEGRADED) && observation?.let { now - it.receivedAtMillis in 0L..15_000L } == true
    fun recentDevices(now: Long): Int? = observation?.snapshot?.devices?.takeIf { devices -> devices.all { it.state in setOf("active", "recent", "idle") } }?.count { it.state in setOf("active", "recent") }?.takeIf { isFresh(now) }
    fun openJobs(now: Long): Long? = observation?.snapshot?.openJobs?.takeIf { isFresh(now) }
}

@Serializable
internal enum class GatewayResourceMetric(val label: String, val temperature: Boolean = false) {
    SYSTEM_CPU("System CPU"),
    PROCESS_CPU("Process CPU"),
    RAM("RAM"),
    GPU("GPU utilization"),
    VRAM("VRAM"),
    CPU_TEMPERATURE("CPU temperature", true),
    GPU_TEMPERATURE("GPU temperature", true)
}

@Serializable
internal data class GatewayResourcePoint(val atMillis: Long, val percent: Double?, val source: String?)

internal data class GatewayResourceHistory(
    val instanceId: String? = null,
    val lastReceiptAt: Long? = null,
    val series: Map<GatewayResourceMetric, List<GatewayResourcePoint>> = emptyMap()
) {
    fun append(observation: GatewayDashboardObservation): GatewayResourceHistory {
        val resources = observation.snapshot.resources ?: return GatewayResourceHistory()
        val at = observation.receivedAtMillis
        val base = if (instanceId == observation.snapshot.instanceId && (lastReceiptAt == null || at >= lastReceiptAt)) this else GatewayResourceHistory()
        if (base.lastReceiptAt == at) return base
        val memory = resources.hostMemory
        val gpu = resources.gpu
        val system = resources.systemCpu
        fun fraction(total: Long, available: Long) = (total - available).toDouble() / total * 100
        val measured = mapOf(
            GatewayResourceMetric.SYSTEM_CPU to GatewayResourcePoint(at - resources.sampleAgeMs, system?.utilizationPercent, system?.source),
            GatewayResourceMetric.PROCESS_CPU to GatewayResourcePoint(at - resources.sampleAgeMs, resources.processCpuPercent, "PROCESS_CPU"),
            GatewayResourceMetric.RAM to GatewayResourcePoint(at - resources.sampleAgeMs, memory?.let { fraction(it.totalBytes, it.availableBytes) }, memory?.source),
            GatewayResourceMetric.GPU to GatewayResourcePoint(at - (gpu?.sampleAgeMs ?: 0), gpu?.utilizationPercent, gpu?.let { "NVIDIA_SMI" }),
            GatewayResourceMetric.VRAM to GatewayResourcePoint(at - (gpu?.sampleAgeMs ?: 0), gpu?.let { fraction(it.totalBytes, it.availableBytes) }, gpu?.let { "NVIDIA_SMI" }),
            GatewayResourceMetric.CPU_TEMPERATURE to GatewayResourcePoint(at - resources.sampleAgeMs, resources.cpuTemperature, resources.cpuTemperature?.let { "LINUX_CPU_THERMAL" }),
            GatewayResourceMetric.GPU_TEMPERATURE to GatewayResourcePoint(at - (gpu?.sampleAgeMs ?: 0), gpu?.temperatureCelsius, gpu?.temperatureCelsius?.let { "NVIDIA_SMI" })
        )
        val next = measured.mapValues { (metric, point) ->
            val retained = base.series[metric].orEmpty().filter { it.atMillis >= at - 900_000 }
            val last = retained.lastOrNull()
            // Cached refreshes are not additional measured samples. A missing observation is a gap.
            val accept = last == null ||
                point.atMillis > last.atMillis &&
                (point.atMillis - last.atMillis >= 3_000 || point.percent == null || point.source != last.source)
            (if (accept) retained + point else retained).takeLast(240)
        }
        return GatewayResourceHistory(observation.snapshot.instanceId, at, next)
    }
}

internal fun gatewayResourceSegments(points: List<GatewayResourcePoint>): List<Pair<GatewayResourcePoint, GatewayResourcePoint>> =
    points.zipWithNext().filter { (left, right) ->
        left.percent != null && right.percent != null && left.source == right.source && right.atMillis - left.atMillis in 1L..15_000L
    }

/** Owned by the visible screen's coroutine: leaving Status cancels HTTP and the poll timer. */
internal class GatewayDashboardMonitor(private val source: GatewayDashboardSource, private val routeAvailable: Flow<Boolean> = flowOf(true), private val historyStore: GatewayResourceHistoryStore? = null) {
    private val refresh = Channel<Unit>(Channel.CONFLATED)

    fun refresh() {
        refresh.trySend(Unit)
    }

    suspend fun observe(target: GatewayDashboardTarget?, previous: GatewayDashboardState, publish: (GatewayDashboardState) -> Unit) {
        if (target == null) {
            publish(GatewayDashboardState())
            return
        }
        val config = target.config
        if (config == null) {
            publish(GatewayDashboardState(target, GatewayDashboardPhase.UNAVAILABLE, message = target.problem))
            return
        }
        val sameTarget = previous.target?.identity == target.identity && previous.target?.selectedProfileUid == target.selectedProfileUid && previous.target?.model == target.model
        var saved = previous.observation.takeIf { sameTarget }
        var history = previous.resourceHistory.takeIf { sameTarget } ?: GatewayResourceHistory()
        var longHistory = previous.longHistory.takeIf { sameTarget } ?: GatewayLongHistory()
        suspend fun emit(state: GatewayDashboardState) {
            history = when {
                state.phase == GatewayDashboardPhase.DENIED -> GatewayResourceHistory()
                state.phase in setOf(GatewayDashboardPhase.LIVE, GatewayDashboardPhase.DEGRADED) -> state.observation?.let(history::append) ?: GatewayResourceHistory()
                state.observation == null -> GatewayResourceHistory()
                else -> history
            }
            if (state.phase == GatewayDashboardPhase.DENIED) {
                longHistory = GatewayLongHistory()
                historyStore?.clear()
            } else if (state.phase in setOf(GatewayDashboardPhase.LIVE, GatewayDashboardPhase.DEGRADED)) {
                val observation = state.observation
                if (observation != null && historyStore != null) {
                    longHistory = historyStore.record(target.identity + ":" + target.selectedProfileUid, observation)
                }
            }
            publish(state.copy(resourceHistory = history, longHistory = longHistory))
        }
        var reconnecting = previous.phase in setOf(GatewayDashboardPhase.OFFLINE, GatewayDashboardPhase.STALE, GatewayDashboardPhase.UNAVAILABLE)
        routeAvailable.distinctUntilChanged().collectLatest { available ->
            if (!available) {
                reconnecting = true
                emit(GatewayDashboardState(target, GatewayDashboardPhase.OFFLINE, saved, "No network route. Saved jobs remain on the gateway; reconnect to check them."))
                return@collectLatest
            }
            // Refresh taps while offline or during a cancelled request share the
            // first recovery probe; they do not create a second polling loop.
            refresh.tryReceive()
            emit(
                GatewayDashboardState(
                    target,
                    if (reconnecting) {
                        GatewayDashboardPhase.RECONNECTING
                    } else if (saved == null) {
                        GatewayDashboardPhase.CONNECTING
                    } else {
                        GatewayDashboardPhase.STALE
                    },
                    saved
                )
            )
            var failures = 0
            while (true) {
                var pause = 5_000L
                if (failures > 0) emit(GatewayDashboardState(target, GatewayDashboardPhase.RECONNECTING, saved, "Checking gateway readiness…"))
                val next = try {
                    // A network callback proves only that Android has a route.
                    // Readiness is observed on the selected authenticated gateway.
                    val readiness = source.readiness(config, target.model)
                    val observation = source.read(config)
                    currentCoroutineContext().ensureActive()
                    check(readiness == null || observation == null || readiness.instanceId == observation.snapshot.instanceId) { "Gateway restarted during refresh." }
                    failures = 0
                    reconnecting = false
                    saved = observation
                    if (observation == null) {
                        pause = 60_000
                        GatewayDashboardState(target, if (target.explicit) GatewayDashboardPhase.UNAVAILABLE else GatewayDashboardPhase.HIDDEN, message = "Update the desktop gateway to view live statistics.")
                    } else {
                        val message = when {
                            readiness?.selectedModelAvailable == false -> "Gateway connected. The selected model is unavailable."
                            readiness?.draining == true -> "Gateway connected. New work is paused."
                            readiness?.canQueue == true && !readiness.ready -> "Gateway connected. Saved requests can queue while the selected model loads."
                            readiness?.ready == false -> "Gateway connected. Generation or durable storage is not ready."
                            readiness == null -> "Gateway connected. Model readiness was not reported."
                            else -> null
                        }
                        GatewayDashboardState(target, if (readiness?.ready == false && readiness.canQueue != true) GatewayDashboardPhase.DEGRADED else GatewayDashboardPhase.LIVE, observation, message, readiness)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: GatewayDashboardAccessDenied) {
                    saved = null
                    GatewayDashboardState(target, GatewayDashboardPhase.DENIED, message = "Check gateway access in GitHub settings.")
                } catch (_: Exception) {
                    failures = (failures + 1).coerceAtMost(3)
                    reconnecting = true
                    pause = 15_000L * (1L shl (failures - 1))
                    GatewayDashboardState(target, if (saved == null) GatewayDashboardPhase.UNAVAILABLE else GatewayDashboardPhase.STALE, saved, if (saved == null) "Gateway is unavailable. Check its connection." else "Refresh paused. Showing saved measurements.")
                }
                currentCoroutineContext().ensureActive()
                emit(next)
                if (next.phase == GatewayDashboardPhase.DENIED) refresh.receive() else withTimeoutOrNull(pause) { refresh.receive() }
            }
        }
    }
}
