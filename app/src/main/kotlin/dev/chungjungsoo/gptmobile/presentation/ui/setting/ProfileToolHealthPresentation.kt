package dev.chungjungsoo.gptmobile.presentation.ui.setting

import dev.chungjungsoo.gptmobile.data.agent.ToolCatalogDiscoveryState
import dev.chungjungsoo.gptmobile.data.agent.tool.ProfileInventoryStatus

internal data class ProfileToolSourceHealth(val title: String, val detail: String, val refreshAvailable: Boolean)

internal object ProfileToolHealthPresentation {
    fun source(source: ProfileInventoryStatus, now: Long): ProfileToolSourceHealth {
        val state = source.discovery?.state
        return when {
            state == ToolCatalogDiscoveryState.AUTHENTICATION_REQUIRED -> ProfileToolSourceHealth("Sign-in needed", "Open connection settings to restore this connection's sign-in, then refresh its tools.", false)
            state == ToolCatalogDiscoveryState.CONFIGURATION_REQUIRED -> ProfileToolSourceHealth("Settings need attention", "Review this connection's address and credential in connection settings, then refresh its tools.", false)
            state == ToolCatalogDiscoveryState.PENDING -> ProfileToolSourceHealth("Checking tools", "This connection is still loading its tool list. The previous complete inventory remains available.", false)
            state == ToolCatalogDiscoveryState.RECOVERY_BACKOFF && (source.discovery.retryAtMillis ?: Long.MAX_VALUE) > now -> ProfileToolSourceHealth("Waiting to reconnect", "This connection has a retry wait. Its available tools and saved history remain separate from that wait.", false)
            source.refreshFailed || state == ToolCatalogDiscoveryState.FAILED -> ProfileToolSourceHealth("Refresh incomplete", "This source could not refresh. Retry this source or review its connection settings.", true)
            source.blocked -> ProfileToolSourceHealth("Connection unavailable", "Review this connection before using its tools.", true)
            source.snapshot == null -> ProfileToolSourceHealth("Inventory not loaded", "Load this source's tool list to check what is available.", true)
            source.snapshot.recovered -> ProfileToolSourceHealth("Previous inventory restored", "An earlier verified inventory was recovered. Refresh this source before relying on its current contracts.", true)
            !source.snapshot.fresh(now) -> ProfileToolSourceHealth("Inventory needs refresh", "The saved tool list is due for a refresh. A saved entry does not establish current availability.", true)
            source.snapshot.tools.any { it.unavailableReason != null } -> ProfileToolSourceHealth("Some schemas are unsupported", "The complete tool list is retained. Expand the unavailable tools to review their schema compatibility reasons.", true)
            source.snapshot.tools.any { (source.health[it.fingerprint]?.consecutiveFailures ?: 0) > 0 } -> ProfileToolSourceHealth("Some tools need attention", "Recent calls failed under a current tool contract. Review their errors below; refreshing this source can repair changed definitions.", true)
            else -> ProfileToolSourceHealth("Inventory available", "The complete tool list is saved. Successful execution is shown separately for each tool.", true)
        }
    }
}
