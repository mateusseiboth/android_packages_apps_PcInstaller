package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.FlowState

/** One line of the review: what, and the choice made for it. */
private class ReviewLine(val icon: ImageVector, val label: String, val value: String)

private val SUMMARY_TITLES = mapOf(true to R.string.summary_update_title, false to R.string.summary_title)
private val SUMMARY_BODIES = mapOf(true to R.string.summary_update_body, false to R.string.summary_body)
private val SUMMARY_BUTTONS = mapOf(true to R.string.update, false to R.string.install)

@Composable
private fun reviewLines(state: FlowState, isLive: Boolean): List<ReviewLine> {
    val context = LocalContext.current
    val p = state.selected!!
    val dataText = stringResource(Texts.data(state.data)) +
        (" · " + Texts.bytes(context, state.dataSize)).takeIf { state.data == DataForm.IMAGE }.orEmpty()
    val partitionText = "${p.label.ifEmpty { stringResource(R.string.partition_no_label) }} (${p.name}, ${Texts.fileSystem(context, p.fs)})"
    return listOf(
        ReviewLine(Icons.Rounded.Storage, stringResource(R.string.summary_partition), partitionText),
        ReviewLine(Icons.Rounded.FolderOpen, stringResource(R.string.summary_folder), state.folder),
        ReviewLine(Icons.Rounded.Android, stringResource(R.string.summary_system), stringResource(Texts.system(state.system))),
        ReviewLine(Icons.Rounded.Restore, stringResource(R.string.summary_data), dataText),
    ) + listOfNotNull(
        ReviewLine(Icons.Rounded.Lock, stringResource(R.string.summary_encryption), stringResource(R.string.summary_encryption_on))
            .takeIf { state.plan().encrypt },
        ReviewLine(Icons.Rounded.Sync, stringResource(R.string.summary_settings), stringResource(R.string.summary_settings_kept))
            .takeIf { isLive && state.update == null && state.keepSettings },
    )
}

@Composable
fun SummaryScreen(state: FlowState, busy: Boolean, isLive: Boolean, actions: Actions) {
    val check = state.check!!
    Page(
        icon = Icons.Rounded.TaskAlt,
        title = stringResource(SUMMARY_TITLES.getValue(check.isUpdate)),
        body = stringResource(SUMMARY_BODIES.getValue(check.isUpdate)),
        onBack = actions.back,
        isBusy = busy,
        primary = PrimaryAction(stringResource(SUMMARY_BUTTONS.getValue(check.isUpdate)), actions.install, icon = Icons.Rounded.Download),
    ) {
        ContentCard {
            reviewLines(state, isLive).forEachIndexed { index, line ->
                if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                ReviewRow(line)
            }
        }
        SpaceCard(state)
        Note(stringResource(R.string.summary_keep_files))
        Note(stringResource(R.string.summary_boot))
        if (!check.isUefi) Note(stringResource(R.string.summary_bios))
        KeyNote(state, busy, actions)
    }
}

@Composable
private fun ReviewRow(line: ReviewLine) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        IconTile(line.icon, Accent.SECONDARY, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(line.label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(line.value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** The partition as a bar: what is already there, what this takes, what stays free. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpaceCard(state: FlowState) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val p = state.selected!!
    val need = state.check!!.need
    val used = (p.size - p.free).coerceAtLeast(0)
    val left = (p.free - need).coerceAtLeast(0)
    val whole = (used + need + left).coerceAtLeast(1).toFloat()
    val parts = listOf(
        Triple(R.string.bar_used, used, colors.outline),
        Triple(R.string.bar_new, need, colors.primary),
        Triple(R.string.bar_free, left, Color.Transparent),
    )
    ContentCard(title = stringResource(R.string.summary_space), icon = Icons.Rounded.Unarchive, accent = Accent.SECONDARY) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SizeBar(parts.map { (_, bytes, color) -> BarSegment(bytes / whole, color) }, height = 16.dp)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                parts.forEach { (label, bytes, color) ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(Modifier.size(12.dp).clip(CircleShape).background(color.takeIf { it != Color.Transparent } ?: colors.surfaceContainerHighest))
                        Text(stringResource(label) + " · " + Texts.bytes(context, bytes), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
    }
}
