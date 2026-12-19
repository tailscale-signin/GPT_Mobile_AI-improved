package dev.chungjungsoo.gptmobile.presentation.common

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chungjungsoo.gptmobile.data.model.FeatureMaturity

/** The badge is merged into its owning selection control, not a separate action. */
@Composable
internal fun FeatureMaturityBadge(maturity: FeatureMaturity, modifier: Modifier = Modifier, accent: Color = MaterialTheme.colorScheme.primary) {
    if (maturity != FeatureMaturity.BETA) return
    Surface(modifier.testTag("feature_beta_badge"), shape = RoundedCornerShape(6.dp), color = accent.copy(alpha = 0.12f), contentColor = accent) {
        Text("BETA", Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.SemiBold)
    }
}
