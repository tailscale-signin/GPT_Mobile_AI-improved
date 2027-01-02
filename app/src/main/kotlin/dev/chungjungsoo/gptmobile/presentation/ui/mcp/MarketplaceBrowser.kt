package dev.chungjungsoo.gptmobile.presentation.ui.mcp

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.presentation.common.ThemeIcon as Icon

internal enum class MarketplaceTab(val label: String) {
    PLUGINS("Plugins"),
    GATEWAY("Gateway"),
    MCP("MCP tools"),
    ENGINES("Engines")
}

@Composable
internal fun MarketplaceTabs(selectedTab: MarketplaceTab, onSelect: (MarketplaceTab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        MarketplaceTab.entries.forEach { tab ->
            val selected = selectedTab == tab
            Surface(
                selected = selected,
                onClick = { onSelect(tab) },
                modifier = Modifier.weight(1f).testTag("marketplace.tab.${tab.name}").semantics { role = Role.Tab },
                color = if (selected) colors.primary else colors.surfaceContainer,
                contentColor = if (selected) colors.onPrimary else colors.onSurfaceVariant,
                shape = RoundedCornerShape(14.dp)
            ) {
                androidx.compose.foundation.layout.Box(
                    Modifier.padding(horizontal = 4.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(tab.label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
internal fun MarketplaceSearch(
    query: String,
    onQuery: (String) -> Unit,
    free: Boolean,
    onFree: () -> Unit,
    installed: Boolean,
    onInstalled: () -> Unit,
    filters: Int,
    onFilters: () -> Unit,
    results: Int
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        OutlinedTextField(
            value = query,
            onValueChange = onQuery,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Search marketplace" },
            placeholder = { Text("Search by name or task", maxLines = 1) },
            singleLine = true,
            shape = RoundedCornerShape(16.dp),
            leadingIcon = { Icon(Icons.Rounded.Search, null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQuery("") }) { Icon(Icons.Rounded.Close, "Clear search") }
                }
            }
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = filters > 0,
                onClick = onFilters,
                leadingIcon = { Icon(Icons.Rounded.Tune, null) },
                label = { Text(if (filters == 0) "Filters" else "Filters ($filters)") }
            )
            FilterChip(selected = free, onClick = onFree, label = { Text("Free · no key") })
            FilterChip(selected = installed, onClick = onInstalled, label = { Text("Installed") })
            Text(if (results == 1) "1 result" else "$results results", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
internal fun MarketplaceGroupHeading(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
        Text(count.toString(), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
