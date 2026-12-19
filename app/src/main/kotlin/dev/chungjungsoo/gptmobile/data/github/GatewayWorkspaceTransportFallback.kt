package dev.chungjungsoo.gptmobile.data.github

import java.io.IOException
import java.security.cert.CertificateException
import javax.net.ssl.SSLException
import kotlinx.coroutines.CancellationException

/** Only a transport outage may substitute local history. Rejection or identity failure clears the view. */
internal object GatewayWorkspaceTransportFallback {
    fun allowed(failure: Throwable): Boolean {
        val causes = generateSequence(failure) { it.cause }.take(16).toList()
        if (causes.any { it is CancellationException || it is SecurityException || it is SSLException || it is CertificateException || it is GatewayEngineeringRequestRejected }) return false
        if (causes.any { it is GatewayAdmissionException && (it.reason != GatewayAdmissionReason.TRANSPORT_INTERRUPTED || it.httpStatus != null) }) return false
        return causes.any {
            it is IOException ||
                it is GatewayAdmissionException &&
                it.reason == GatewayAdmissionReason.TRANSPORT_INTERRUPTED ||
                it.javaClass.simpleName in setOf("HttpRequestTimeoutException", "ConnectTimeoutException", "SocketTimeoutException")
        }
    }

    /** Pollers may report a failed observation instead of throwing it. Either form clears live authority. */
    suspend fun afterObservation(
        failure: Exception?,
        current: GatewayAgentWorkspace?,
        transportUnavailable: Boolean = false,
        saved: suspend () -> GatewayAgentWorkspace?
    ): GatewayAgentWorkspace? {
        if (failure == null && !transportUnavailable) return current
        if (failure != null && !allowed(failure)) return null
        val historical = try {
            saved()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return historical?.takeIf { it.historicalObservation != null && it.state == "HISTORICAL" && it.availableActions.isEmpty() }
    }

    suspend fun read(live: suspend () -> GatewayAgentWorkspace, saved: suspend () -> GatewayAgentWorkspace?): GatewayAgentWorkspace = try {
        live().also { check(it.historicalObservation == null) { "A live workspace read cannot grant authority to a saved observation" } }
    } catch (failure: Exception) {
        if (!allowed(failure)) throw failure
        val historical = saved() ?: throw failure
        check(historical.historicalObservation != null && historical.availableActions.isEmpty()) { "Saved workspace history must be read-only" }
        historical
    }
}
