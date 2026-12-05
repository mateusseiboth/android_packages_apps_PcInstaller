package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// The look shared by the PC apps (Files, Network manager, Task Manager): pages of big rounded cards on the
// window's container color, tonal icon tiles and pills.

val CARD_SHAPE = RoundedCornerShape(24.dp)
val TILE_SHAPE = RoundedCornerShape(16.dp)
val ROW_SHAPE = RoundedCornerShape(16.dp)
val PILL_SHAPE = RoundedCornerShape(percent = 50)
val GAP = 16.dp
val CARD_PADDING = 24.dp

/** Digits of equal width, so numbers that change in place do not jitter. */
fun TextStyle.tabular(): TextStyle = copy(fontFeatureSettings = "tnum")

/** The tonal role an icon, a pill or a banner is drawn with. */
enum class Accent { PRIMARY, SECONDARY, TERTIARY, ERROR, NEUTRAL }

/** A tonal container and the color drawn on it. */
data class AccentColors(val container: Color, val onContainer: Color)

private val ACCENT_COLORS: Map<Accent, (ColorScheme) -> AccentColors> = mapOf(
    Accent.PRIMARY to { AccentColors(it.primaryContainer, it.onPrimaryContainer) },
    Accent.SECONDARY to { AccentColors(it.secondaryContainer, it.onSecondaryContainer) },
    Accent.TERTIARY to { AccentColors(it.tertiaryContainer, it.onTertiaryContainer) },
    Accent.ERROR to { AccentColors(it.errorContainer, it.onErrorContainer) },
    Accent.NEUTRAL to { AccentColors(it.surfaceContainerHighest, it.onSurfaceVariant) },
)

@Composable
fun Accent.colors(): AccentColors = ACCENT_COLORS.getValue(this)(MaterialTheme.colorScheme)

/** An icon on a tonal rounded square, as pages, cards and rows show their kind. */
@Composable
fun IconTile(icon: ImageVector, accent: Accent = Accent.PRIMARY, size: Dp = 48.dp, shape: Shape = TILE_SHAPE) {
    val colors = accent.colors()
    Box(Modifier.size(size).clip(shape).background(colors.container), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = colors.onContainer, modifier = Modifier.size(size * 0.5f))
    }
}

/** A card's title row: its icon tile, title, optional subtitle and actions on the right. */
@Composable
fun CardHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    accent: Accent = Accent.PRIMARY,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        icon?.let { IconTile(it, accent, size = 40.dp, shape = RoundedCornerShape(12.dp)) }
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            subtitle?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically, content = actions)
    }
}

/** A big rounded card on the window's container color, with an optional title row. */
@Composable
fun ContentCard(
    modifier: Modifier = Modifier,
    title: String? = null,
    subtitle: String? = null,
    icon: ImageVector? = null,
    accent: Accent = Accent.PRIMARY,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(modifier.fillMaxWidth(), shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(CARD_PADDING)) {
            title?.let { CardHeader(it, Modifier.padding(bottom = 16.dp), subtitle, icon, accent, actions) }
            content()
        }
    }
}

/** A message on a tonal card with its icon: errors on the error container, notes on a neutral one. */
@Composable
fun Banner(icon: ImageVector, text: String, modifier: Modifier = Modifier, accent: Accent = Accent.ERROR) {
    val colors = accent.colors()
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp), color = colors.container, contentColor = colors.onContainer) {
        Row(
            Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

/** A small tonal pill with a short text, as a status next to a name. */
@Composable
fun TonalLabel(text: String, accent: Accent, modifier: Modifier = Modifier) {
    val colors = accent.colors()
    Text(
        text,
        modifier.clip(PILL_SHAPE).background(colors.container).padding(horizontal = 10.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelMedium,
        color = colors.onContainer,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}
