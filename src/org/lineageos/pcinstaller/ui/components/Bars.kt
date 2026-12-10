package org.lineageos.pcinstaller.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.core.InstallStep

/** One stretch of a size bar: its share of the whole and its color. */
class BarSegment(val weight: Float, val color: Color)

/** A bar cut into parts (the partitions of a disk, what a partition holds); it grows in from the left when it appears. */
@Composable
fun SizeBar(segments: List<BarSegment>, modifier: Modifier = Modifier, height: Dp = 14.dp) {
    val reveal = animatedFraction(1f, "size-bar")
    Box(modifier.fillMaxWidth().height(height).clip(PILL_SHAPE).background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        Row(Modifier.fillMaxHeight().fillMaxWidth(reveal), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            segments.filter { it.weight > 0f }.forEach { Box(Modifier.weight(it.weight).fillMaxHeight().background(it.color)) }
        }
    }
}

/** Used against free space of one partition. */
@Composable
fun UsageBar(usedFraction: Float, modifier: Modifier = Modifier, height: Dp = 8.dp) {
    val used = usedFraction.coerceIn(0f, 1f)
    SizeBar(
        listOf(BarSegment(used, MaterialTheme.colorScheme.primary), BarSegment(1f - used, Color.Transparent)),
        modifier, height,
    )
}

/** A bar that follows a percent: it eases between the values the daemon reports. */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, height: Dp = 16.dp) {
    val shown by animateFloatAsState(fraction.coerceIn(0f, 1f), motionSpec(), label = "progress")
    LinearProgressIndicator(
        progress = { shown },
        modifier = modifier.fillMaxWidth().height(height),
        strokeCap = StrokeCap.Round,
        gapSize = 0.dp,
        drawStopIndicator = {},
    )
}

/** The steps of an install, each done, being done or waiting. */
@Composable
fun StepList(steps: List<InstallStep>, current: InstallStep) {
    val active = steps.indexOf(current).takeIf { it >= 0 } ?: steps.size.takeIf { current == InstallStep.FINISH } ?: 0
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        steps.forEachIndexed { index, step -> StepListRow(Texts.stage(step), index, active) }
    }
}

@Composable
private fun StepListRow(title: Int, index: Int, active: Int) {
    val colors = MaterialTheme.colorScheme
    val isActive = index == active
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            if (index < active) Icon(Icons.Rounded.CheckCircle, null, Modifier.size(28.dp), tint = colors.primary)
            if (isActive) CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 3.dp)
            if (index > active) Icon(Icons.Rounded.RadioButtonUnchecked, null, Modifier.size(28.dp), tint = colors.outline)
        }
        Text(
            stringResource(title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold.takeIf { isActive } ?: FontWeight.Normal,
            color = colors.onSurfaceVariant.takeIf { index > active } ?: colors.onSurface,
        )
    }
}
