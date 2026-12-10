package org.lineageos.pcinstaller.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.Task

/** Title and text of the last screen: installed from the USB drive, updated, or removed. */
private val FINISHED_TEXTS = mapOf(
    Task.INSTALL to (R.string.done_title to R.string.done_body),
    Task.UPDATE to (R.string.updated_title to R.string.updated_body),
    Task.REMOVE to (R.string.removed_title to R.string.removed_body),
    Task.APPLY_UPDATE to (R.string.update_ready_title to R.string.update_ready_body),
    Task.APPLY_PATCH to (R.string.patch_ready_title to R.string.patch_ready_body),
    Task.REMOVE_PATCH to (R.string.patch_removed_title to R.string.patch_removed_body),
    Task.APPLY_ADDON to (R.string.addon_ready_title to R.string.addon_ready_body),
    Task.REMOVE_ADDON to (R.string.addon_removed_title to R.string.addon_removed_body),
)

/** The tasks that write GRUB from a USB drive, which may need that drive's key. */
private val KEY_TASKS = setOf(Task.INSTALL, Task.UPDATE)

@Composable
fun DoneScreen(state: FlowState, busy: Boolean, actions: Actions) {
    val (title, body) = FINISHED_TEXTS.getValue(state.task)
    HeroPage(
        title = stringResource(title),
        body = stringResource(body),
        primary = PrimaryAction(stringResource(R.string.done_reboot), actions.reboot, icon = Icons.Rounded.PowerSettingsNew),
        actions = { SecondaryButton(stringResource(R.string.done_close), onClick = actions.close) },
    ) {
        if (state.task in KEY_TASKS) KeyNote(state, busy, actions)
    }
}

@Composable
fun FailedScreen(state: FlowState, actions: Actions) {
    val context = LocalContext.current
    val error = state.error ?: InstallError.UNKNOWN
    val room = state.room?.takeIf { error == InstallError.NO_ROOM }
    HeroPage(
        title = stringResource(R.string.failed_title),
        body = room?.let { Texts.noRoom(context, it) } ?: stringResource(Texts.error(error)),
        accent = Accent.ERROR,
        badge = Icons.Rounded.ErrorOutline,
        primary = PrimaryAction(stringResource(R.string.failed_retry), actions.start, icon = Icons.Rounded.Refresh),
        actions = {
            if (room?.isFixedByDroppingPrevious == true) SecondaryButton(stringResource(R.string.no_room_drop), onClick = actions.askDropPrevious)
        },
    ) {
        ErrorDetails(error)
        if (state.isConfirmingDropPrevious) {
            ConfirmDialog(stringResource(R.string.no_room_drop_title), stringResource(R.string.no_room_drop_body),
                actions.dropPreviousAndApply, actions.cancelDropPrevious, R.string.no_room_drop_confirm)
        }
    }
}

/** The technical code, for whoever helps: closed until asked. */
@Composable
private fun ErrorDetails(error: InstallError) {
    var isOpen by remember { mutableStateOf(false) }
    val toggle = mapOf(
        true to (Icons.Rounded.ExpandLess to R.string.failed_details_hide),
        false to (Icons.Rounded.ExpandMore to R.string.failed_details),
    ).getValue(isOpen)
    Column(Modifier.fillMaxWidth().animateContentSize(motionSpec())) {
        TextButton(onClick = { isOpen = !isOpen }, modifier = Modifier.fillMaxWidth()) { IconLabel(toggle.first, stringResource(toggle.second)) }
        if (isOpen) {
            Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceContainer) {
                Text(
                    stringResource(R.string.failed_code, error.code),
                    Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }
    }
}
