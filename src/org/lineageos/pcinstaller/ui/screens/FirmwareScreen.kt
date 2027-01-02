package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SystemUpdateAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.lineageos.pcinstaller.FirmwareViewModel
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.FirmwareAfter
import org.lineageos.pcinstaller.core.FirmwareDevice
import org.lineageos.pcinstaller.core.FirmwareHistoryEntry
import org.lineageos.pcinstaller.core.FirmwareMessage
import org.lineageos.pcinstaller.core.FirmwarePower
import org.lineageos.pcinstaller.core.FirmwarePowerProblem
import org.lineageos.pcinstaller.core.FirmwareResult
import org.lineageos.pcinstaller.core.FirmwareState

/** What the Firmware page can do; FirmwareActivity wires it to FirmwareViewModel. */
class FirmwareActions(
    val setOn: (Boolean) -> Unit,
    val check: () -> Unit,
    val ask: (FirmwareDevice) -> Unit,
    val cancel: () -> Unit,
    val confirm: () -> Unit,
    val back: () -> Unit,
    val restart: () -> Unit,
)

private val AFTER_TEXTS = mapOf(
    FirmwareAfter.RESTART to R.string.firmware_after_restart,
    FirmwareAfter.SHUTDOWN to R.string.firmware_after_shutdown,
    FirmwareAfter.KEEP_USING to R.string.firmware_after_keep_using,
    FirmwareAfter.WAIT to R.string.firmware_after_wait,
    FirmwareAfter.KEEP_CONNECTED to R.string.firmware_after_connected,
)

private val MESSAGE_TEXTS = mapOf(
    FirmwareMessage.UNAVAILABLE to R.string.firmware_unavailable,
    FirmwareMessage.CHECK_FAILED to R.string.firmware_check_failed,
    FirmwareMessage.CHECK_REJECTED to R.string.firmware_check_rejected,
    FirmwareMessage.DOWNLOAD_FAILED to R.string.firmware_download_failed,
    FirmwareMessage.INSTALL_FAILED to R.string.firmware_install_failed,
    FirmwareMessage.INSTALLED to R.string.firmware_installed,
    FirmwareMessage.RESTART_TO_FINISH to R.string.firmware_restart_to_finish,
)

private val ERROR_MESSAGES = setOf(
    FirmwareMessage.UNAVAILABLE, FirmwareMessage.CHECK_FAILED, FirmwareMessage.CHECK_REJECTED, FirmwareMessage.DOWNLOAD_FAILED,
    FirmwareMessage.INSTALL_FAILED,
)

private val RESULT_TEXTS = mapOf(
    FirmwareResult.SUCCESS to R.string.firmware_result_success,
    FirmwareResult.FAILED to R.string.firmware_result_failed,
    FirmwareResult.PENDING to R.string.firmware_result_pending,
    FirmwareResult.UNKNOWN to R.string.firmware_result_unknown,
)

@Composable
fun FirmwareScreen(viewModel: FirmwareViewModel, onBack: () -> Unit, onRestart: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = FirmwareActions(
        setOn = viewModel::setOn,
        check = viewModel::check,
        ask = viewModel::ask,
        cancel = viewModel::cancel,
        confirm = viewModel::confirm,
        back = onBack,
        restart = onRestart,
    )
    FirmwarePage(state, actions)
}

/** System updates > Firmware: the switch (off by default), the devices with their updates, and what was installed. */
@Composable
fun FirmwarePage(state: FirmwareState, actions: FirmwareActions) {
    val checkLabel = stringResource(R.string.firmware_check)
    Page(
        icon = Icons.Rounded.DeveloperBoard,
        title = stringResource(R.string.firmware_name),
        body = null,
        maxWidth = WIDE_PAGE_WIDTH,
        onBack = actions.back,
        isBusy = state.isBusy,
        primary = PrimaryAction(checkLabel, actions.check).takeIf { state.isOn },
    ) {
        ContentCard {
            SwitchRow(stringResource(R.string.firmware_switch), stringResource(R.string.firmware_switch_body), state.isOn,
                enabled = !state.isBusy, onChange = actions.setOn)
        }
        state.message?.let { MessageNote(it, actions) }
        state.powerProblem?.let { PowerNote(it) }
        state.installing?.let { InstallingCard(it, state) }
        if (state.isOn) DevicesCard(state, actions)
        if (state.history.isNotEmpty()) HistoryCard(state.history)
        Gap()
    }
    state.confirming?.let { FirmwareConfirmDialog(it, actions) }
}

@Composable
private fun MessageNote(message: FirmwareMessage, actions: FirmwareActions) {
    Note(stringResource(MESSAGE_TEXTS.getValue(message)), isError = message in ERROR_MESSAGES)
    if (message == FirmwareMessage.RESTART_TO_FINISH) {
        MainButton(stringResource(R.string.firmware_restart), icon = Icons.Rounded.RestartAlt, onClick = actions.restart)
    }
}

@Composable
private fun PowerNote(problem: FirmwarePowerProblem) {
    val texts = mapOf(
        FirmwarePowerProblem.CHARGER_NEEDED to stringResource(R.string.firmware_charger_needed),
        FirmwarePowerProblem.BATTERY_LOW to stringResource(R.string.firmware_battery_low, FirmwarePower.MIN_PERCENT),
    )
    Note(texts.getValue(problem), isError = true)
}

@Composable
private fun InstallingCard(device: FirmwareDevice, state: FirmwareState) {
    ContentCard(title = stringResource(R.string.firmware_installing, device.name), icon = Icons.Rounded.SystemUpdateAlt) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            ProgressBar(state.percent / 100f)
            Hint(stringResource(R.string.firmware_installing_hint))
            state.request?.let { Note(it) }
        }
    }
}

@Composable
private fun DevicesCard(state: FirmwareState, actions: FirmwareActions) {
    ContentCard(title = stringResource(R.string.firmware_devices), icon = Icons.Rounded.Memory) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!state.isLoaded) Hint(stringResource(R.string.firmware_loading))
            if (state.isLoaded && state.devices.isEmpty()) Hint(stringResource(R.string.firmware_no_devices))
            state.devices.forEach { DeviceTile(it, state.isBusy, actions) }
        }
    }
}

@Composable
private fun DeviceTile(device: FirmwareDevice, busy: Boolean, actions: FirmwareActions) {
    val newest = device.newest
    val version = stringResource(R.string.firmware_version, device.version)
    val status = newest?.let { stringResource(R.string.firmware_available, it.version) } ?: stringResource(R.string.firmware_up_to_date)
    ActionTile(isSelected = newest != null) {
        IconTile(Icons.Rounded.Memory, Accent.PRIMARY, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(device.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(listOf(device.vendor, version).filter { it.isNotEmpty() }.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(status, style = MaterialTheme.typography.bodyMedium)
        }
        if (newest != null) {
            Button(onClick = { actions.ask(device) }, enabled = !busy, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) {
                Text(stringResource(R.string.firmware_update))
            }
        }
    }
}

@Composable
private fun HistoryCard(history: List<FirmwareHistoryEntry>) {
    ContentCard(title = stringResource(R.string.firmware_history), icon = Icons.Rounded.History, accent = Accent.NEUTRAL) {
        history.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SummaryRow(entry.name, stringResource(RESULT_TEXTS.getValue(entry.result), entry.version))
        }
    }
}

/** Nothing installs without this: the size, the release notes and what happens after. The notes can be long: they scroll. */
@Composable
private fun FirmwareConfirmDialog(device: FirmwareDevice, actions: FirmwareActions) {
    val release = device.newest ?: return
    val context = LocalContext.current
    val noNotes = stringResource(R.string.firmware_no_notes)
    val notes = release.notes.ifEmpty { release.summary }.ifEmpty { noNotes }
    AlertDialog(
        onDismissRequest = actions.cancel,
        shape = CARD_SHAPE,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = { Icon(Icons.Rounded.SystemUpdateAlt, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.firmware_confirm_title, device.name, release.version)) },
        text = {
            Column(Modifier.heightIn(max = CONFIRM_TEXT_MAX).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.firmware_size, Texts.bytes(context, release.sizeBytes)),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(notes, style = MaterialTheme.typography.bodyMedium)
                Note(stringResource(AFTER_TEXTS.getValue(device.afterUpdate)))
            }
        },
        confirmButton = { MainButton(stringResource(R.string.firmware_update), onClick = actions.confirm) },
        dismissButton = {
            TextButton(onClick = actions.cancel, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

private val CONFIRM_TEXT_MAX = 360.dp
