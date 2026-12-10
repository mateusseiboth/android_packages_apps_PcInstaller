package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.KeyStep

/** Every button is at least 48dp tall, so a finger or a pointer hits it easily. */
val BUTTON_HEIGHT = 48.dp

@Composable
fun BackButton(onBack: () -> Unit, enabled: Boolean) {
    TextButton(onClick = onBack, enabled = enabled, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) {
        Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, Modifier.padding(end = 8.dp))
        Text(stringResource(R.string.back))
    }
}

/** The main action of a page: filled, bottom right. */
@Composable
fun MainButton(text: String, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    Button(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) {
        icon?.let { Icon(it, null, Modifier.padding(end = 8.dp)) }
        Text(text)
    }
}

@Composable
fun SecondaryButton(text: String, enabled: Boolean = true, icon: ImageVector? = null, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) {
        icon?.let { Icon(it, null, Modifier.padding(end = 8.dp)) }
        Text(text)
    }
}

@Composable
fun ErrorNote(error: InstallError?) {
    error?.let { Note(stringResource(Texts.error(it)), isError = true) }
}

@Composable
fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A button with its icon in front. */
@Composable
fun IconLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.padding(end = 8.dp))
    Text(text)
}

/** A dialog for what cannot be undone: the confirm button is the error color and says what it does. */
@Composable
fun DangerDialog(
    icon: ImageVector,
    title: String,
    body: String,
    confirmText: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    AlertDialog(
        onDismissRequest = onCancel,
        shape = CARD_SHAPE,
        containerColor = colors.surfaceContainerHigh,
        icon = { Icon(icon, null, tint = colors.error) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            Button(
                onClick = onConfirm,
                modifier = Modifier.heightIn(min = BUTTON_HEIGHT),
                colors = ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError),
            ) { Text(confirmText) }
        },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** A question with a plain confirm button, for what changes a disk but erases nothing. */
@Composable
fun AskDialog(icon: ImageVector, title: String, body: String, confirmText: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        shape = CARD_SHAPE,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { MainButton(confirmText, onClick = onConfirm) },
        dismissButton = {
            TextButton(onClick = onCancel, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) { Text(stringResource(R.string.cancel)) }
        },
    )
}

/** The confirmation every removal asks. */
@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
    confirmLabel: Int = R.string.uninstall_confirm,
) = DangerDialog(Icons.Rounded.DeleteOutline, title, body, stringResource(confirmLabel), onConfirm, onCancel)

/** A title and a hint with a switch at the end. */
@Composable
fun SwitchRow(title: String, body: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Hint(body)
        }
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

/** Label and value rows in one card, a divider between them. */
@Composable
fun RowsCard(rows: List<Pair<String, String>>) {
    ContentCard {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SummaryRow(label, value)
        }
    }
}

/** Names a composable block so a list of them keeps its type. */
fun composable(content: @Composable () -> Unit): @Composable () -> Unit = content

/** shim needs the live source's key to start our GRUB with Secure Boot on: offer it, or say what comes next. */
@Composable
fun KeyNote(state: FlowState, busy: Boolean, actions: Actions) {
    val step = state.keyStep()
    if (step == KeyStep.QUEUED) Note(stringResource(R.string.key_queued, state.keyPassword!!))
    if (step != KeyStep.NEEDED) return
    Note(stringResource(R.string.key_needed))
    ErrorNote(state.keyError)
    SecondaryButton(stringResource(R.string.key_prepare), enabled = !busy, onClick = actions.prepareKey)
}

/** "27 de nov. de 2026, edição com serviços do Google": the running system in plain words. */
@Composable
fun installedSystem(state: FlowState): String {
    val running = state.running ?: return state.source!!.installed!!.version
    return Texts.installedSystem(LocalContext.current, running.dateUtc, running.flavor)
}
