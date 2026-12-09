package org.lineageos.pcinstaller.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R

private val PAGE_WIDTH = 840.dp
/** Pages that lay their cards in a grid use the room a large window gives. */
val WIDE_PAGE_WIDTH = 1280.dp
private val HERO_WIDTH = 560.dp

const val STEP_COUNT = 3

/**
 * A page of the installer on the window's container color: icon tile, title, text and the step markers on
 * top, the content as cards, and an action bar pinned at the bottom when [actions] is given.
 */
@Composable
fun Page(
    icon: ImageVector,
    title: String,
    body: String?,
    step: Int? = null,
    maxWidth: Dp = PAGE_WIDTH,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = maxWidth).fillMaxSize().padding(horizontal = 24.dp, vertical = 20.dp)) {
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(GAP),
                ) {
                    Header(icon, title, body, step)
                    content()
                }
                actions?.let { ActionBar(it) }
            }
        }
    }
}

@Composable
private fun ActionBar(actions: @Composable RowScope.() -> Unit) {
    Surface(Modifier.fillMaxWidth().padding(top = GAP), shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surface) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}

@Composable
private fun Header(icon: ImageVector, title: String, body: String?, step: Int?) {
    Column(Modifier.padding(top = 12.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            IconTile(icon, Accent.PRIMARY, size = 56.dp, shape = RoundedCornerShape(18.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                step?.let {
                    Text(
                        stringResource(R.string.step_of, it, STEP_COUNT),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
            }
        }
        step?.let { StepMarkers(it) }
        body?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

/** One pill per step, filled up to the current one. */
@Composable
private fun StepMarkers(step: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (1..STEP_COUNT).forEach { index ->
            val color = mapOf(true to MaterialTheme.colorScheme.primary, false to MaterialTheme.colorScheme.outlineVariant)
                .getValue(index <= step)
            Box(Modifier.weight(1f).height(6.dp).clip(PILL_SHAPE).background(color))
        }
    }
}

/** A centered card for the pages that say one thing: welcome, finished, failed. */
@Composable
fun HeroPage(
    icon: ImageVector,
    title: String,
    body: String?,
    accent: Accent = Accent.PRIMARY,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit = {},
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Box(
            Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(Modifier.widthIn(max = HERO_WIDTH).fillMaxWidth(), shape = CARD_SHAPE, color = MaterialTheme.colorScheme.surface) {
                Column(
                    Modifier.padding(horizontal = 32.dp, vertical = 40.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    IconTile(icon, accent, size = 96.dp, shape = RoundedCornerShape(28.dp))
                    Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
                    body?.let {
                        Text(it, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                    }
                    content()
                    Row(
                        Modifier.padding(top = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                        content = actions,
                    )
                }
            }
        }
    }
}

/** A tappable tile inside a card: tonal, with hover, a ripple and a primary outline while selected. */
@Composable
fun ActionTile(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    isSelected: Boolean = false,
    content: @Composable RowScope.() -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val target = listOf(isSelected to colors.primaryContainer, (isHovered && onClick != null && enabled) to colors.surfaceContainerHigh)
        .firstOrNull { it.first }?.second ?: colors.surfaceContainer
    val background by animateColorAsState(target, label = "tile")
    val outline = mapOf(true to BorderStroke(2.dp, colors.primary), false to BorderStroke(1.dp, colors.outlineVariant))
        .getValue(isSelected)
    val click = onClick?.let { Modifier.clickable(interactionSource = interaction, indication = ripple(), enabled = enabled, onClick = it) }
        ?: Modifier
    Row(
        modifier.fillMaxWidth().alpha(1f.takeIf { enabled } ?: 0.6f).clip(TILE_SHAPE).background(background)
            .border(outline, TILE_SHAPE).hoverable(interaction).then(click).padding(16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        content = content,
    )
}

/** A selectable option with an icon; disabled options say why. */
@Composable
fun ChoiceCard(
    icon: ImageVector,
    title: String,
    body: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    ActionTile(onClick = onClick, enabled = enabled, isSelected = selected) {
        IconTile(icon, Accent.PRIMARY.takeIf { selected } ?: Accent.NEUTRAL, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        RadioButton(selected = selected, onClick = null, enabled = enabled)
    }
}

/** Room on each side of a segment's label. */
private val SEGMENT_PADDING = 16.dp

/** Half a segment's height plus the frame: one line of segments is a pill, more lines keep the same corners. */
private val SEGMENTS_SHAPE = RoundedCornerShape(26.dp)

/**
 * Exclusive choices as one pill: the chosen one is filled. Every segment is at least as wide as the widest label,
 * so a label never breaks inside a word (#203); what does not fit on one line goes to the next.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SegmentedChoice(labels: List<String>, selectedIndex: Int, enabled: Boolean, onSelect: (Int) -> Unit) {
    val style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val segmentWidth = remember(labels, style, density) {
        with(density) { (labels.maxOfOrNull { measurer.measure(it, style).size.width } ?: 0).toDp() } + SEGMENT_PADDING * 2
    }
    FlowRow(
        Modifier.fillMaxWidth().clip(SEGMENTS_SHAPE).background(MaterialTheme.colorScheme.surfaceContainer).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        labels.forEachIndexed { index, label ->
            Segment(label, style, segmentWidth, index == selectedIndex, enabled) { onSelect(index) }
        }
    }
}

@Composable
private fun FlowRowScope.Segment(label: String, style: TextStyle, minWidth: Dp, isSelected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val isHovered by interaction.collectIsHoveredAsState()
    val colors = MaterialTheme.colorScheme
    val target = listOf(isSelected to colors.primary, (isHovered && enabled) to colors.surfaceContainerHighest)
        .firstOrNull { it.first }?.second ?: colors.surfaceContainer
    val background by animateColorAsState(target, label = "segment")
    val content = colors.onPrimary.takeIf { isSelected } ?: colors.onSurface
    Box(
        Modifier.weight(1f).widthIn(min = minWidth).heightIn(min = 44.dp).alpha(1f.takeIf { enabled } ?: 0.6f).clip(PILL_SHAPE)
            .background(background)
            .hoverable(interaction).clickable(interactionSource = interaction, indication = ripple(), enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, Modifier.padding(horizontal = SEGMENT_PADDING), style = style, color = content, textAlign = TextAlign.Center)
    }
}

/** A short note: information, or an error when isError. */
@Composable
fun Note(text: String, isError: Boolean = false) {
    val icon = mapOf(true to Icons.Rounded.ErrorOutline, false to Icons.Rounded.Info).getValue(isError)
    val accent = mapOf(true to Accent.ERROR, false to Accent.SECONDARY).getValue(isError)
    Banner(icon, text, accent = accent)
}

@Composable
fun BusyIndicator() {
    CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 3.dp)
}

@Composable
fun SummaryRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, Modifier.weight(2f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun Gap() = Spacer(Modifier.height(4.dp))

/** Cards or tiles in a grid that grows to as many columns as the width allows, each at least minCell wide. */
@Composable
fun CardGrid(minCell: Dp, items: List<@Composable () -> Unit>, gap: Dp = GAP) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = ((maxWidth + gap) / (minCell + gap)).toInt().coerceAtLeast(1)
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            items.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { item -> Box(Modifier.weight(1f)) { item() } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}
