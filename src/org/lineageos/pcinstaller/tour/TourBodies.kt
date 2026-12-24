package org.lineageos.pcinstaller.tour

import android.graphics.Typeface
import android.text.Spanned
import android.text.style.StyleSpan
import android.text.style.TypefaceSpan
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Button
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.ui.BUTTON_HEIGHT

/** What the buttons of the last page and the window do. */
class TourActions(val onInstall: () -> Unit, val onKeepLive: () -> Unit, val onClose: () -> Unit)

/** What a page shows under its lead. */
sealed interface TourBody {
    @Composable fun Content(actions: TourActions)
}

/** A list of lines with their icons. */
class Points(private vararg val items: TourPoint) : TourBody {
    @Composable override fun Content(actions: TourActions) {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) { items.forEach { PointRow(it) } }
    }
}

/** Groups of lines under small titles, closer together so two groups fit a small screen. */
class Sections(private vararg val sections: TourSection) : TourBody {
    @Composable override fun Content(actions: TourActions) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            sections.forEach { section ->
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SectionTitle(section)
                    section.points.forEach { PointRow(it, chipSize = 36.dp) }
                }
            }
        }
    }
}

/** The two places to install side by side, with short tips under them. */
class Places(private val cards: List<TourCard>, private val tips: List<TourPoint>) : TourBody {
    @Composable override fun Content(actions: TourActions) {
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max).padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            cards.forEach { PlaceCard(it, Modifier.weight(1f).fillMaxHeight()) }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { tips.forEach { TipRow(it) } }
    }
}

/** The last page: what the installer keeps, then install or keep trying. */
object Ready : TourBody {
    @OptIn(ExperimentalLayoutApi::class)
    @Composable override fun Content(actions: TourActions) {
        Surface(Modifier.fillMaxWidth().padding(bottom = 22.dp), shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surfaceContainer) {
            Row(
                Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                ChipIcon(Icons.Rounded.Check, background = MaterialTheme.colorScheme.surface)
                Text(stringResource(R.string.tour_ready_note), style = MaterialTheme.typography.bodyLarge)
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(onClick = actions.onInstall, modifier = Modifier.heightIn(min = BIG_BUTTON_HEIGHT)) {
                Icon(Icons.Rounded.Download, null, Modifier.padding(end = 8.dp))
                Text(stringResource(R.string.tour_ready_install), style = MaterialTheme.typography.titleMedium)
            }
            FilledTonalButton(onClick = actions.onKeepLive, modifier = Modifier.heightIn(min = BIG_BUTTON_HEIGHT)) {
                Text(stringResource(R.string.tour_ready_keep), style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

private val BIG_BUTTON_HEIGHT = BUTTON_HEIGHT + 4.dp
private val CARD_SHAPE = RoundedCornerShape(18.dp)

@Composable
private fun SectionTitle(section: TourSection) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        section.mark?.let { Image(painterResource(it), null, Modifier.size(20.dp)) }
        Text(stringResource(section.title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PointRow(point: TourPoint, chipSize: Dp = 40.dp) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        ChipIcon(point.icon, size = chipSize)
        Column(Modifier.weight(1f)) {
            Text(richText(point.text), style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp, lineHeight = 22.sp))
            point.link?.let { IssueLink(it) }
        }
    }
}

/** The issues page, opened in the browser. */
@Composable
private fun IssueLink(url: String) {
    val uri = LocalUriHandler.current
    Text(
        url.removePrefix("https://"),
        Modifier.clip(RoundedCornerShape(6.dp)).clickable { runCatching { uri.openUri(url) } }.padding(vertical = 4.dp),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun TipRow(tip: TourPoint) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(tip.icon, null, Modifier.size(20.dp).padding(top = 1.dp), tint = MaterialTheme.colorScheme.tertiary)
        Text(
            richText(tip.text),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun PlaceCard(card: TourCard, modifier: Modifier) {
    Surface(modifier, shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ChipIcon(card.icon, size = 36.dp, background = MaterialTheme.colorScheme.surface)
                Text(stringResource(card.title), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            }
            Text(
                richText(card.body),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** A line's icon: the primary color on a rounded tile. */
@Composable
fun ChipIcon(icon: ImageVector, size: Dp = 40.dp, background: Color = MaterialTheme.colorScheme.surfaceContainer) {
    Box(
        Modifier.size(size).clip(RoundedCornerShape(size * 0.3f)).background(background),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, Modifier.size(size * 0.55f), tint = MaterialTheme.colorScheme.primary)
    }
}

/** How the marks inside a string are drawn: <b> names a screen or an option, <tt> is a key shortcut. */
private val MARKS: Map<Class<*>, (Any, ColorScheme) -> SpanStyle?> = mapOf(
    StyleSpan::class.java to { span, colors ->
        SpanStyle(fontWeight = FontWeight.SemiBold, color = colors.onSurface).takeIf { (span as StyleSpan).style == Typeface.BOLD }
    },
    TypefaceSpan::class.java to { _, colors ->
        SpanStyle(fontWeight = FontWeight.Medium, color = colors.onSurface, background = colors.surfaceContainerHighest)
    },
)

/** A string with its <b> and <tt> marks, which stringResource would drop. */
@Composable
fun richText(id: Int): AnnotatedString {
    val resources = LocalContext.current.resources
    val configuration = LocalConfiguration.current
    val colors = MaterialTheme.colorScheme
    return remember(id, configuration, colors) {
        val text = resources.getText(id)
        buildAnnotatedString {
            append(text.toString())
            (text as? Spanned)?.getSpans(0, text.length, Any::class.java)?.forEach { span ->
                MARKS[span.javaClass]?.invoke(span, colors)?.let { addStyle(it, text.getSpanStart(span), text.getSpanEnd(span)) }
            }
        }
    }
}

/** The text style of a page's lead. */
@Composable
fun leadStyle(): TextStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = 16.5.sp, lineHeight = 24.sp)
