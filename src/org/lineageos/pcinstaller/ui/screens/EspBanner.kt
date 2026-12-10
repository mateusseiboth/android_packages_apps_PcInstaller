package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddCircleOutline
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallError

/**
 * The chosen partition's disk has a GPT table but no boot partition: offer to create one, with a confirmation.
 * When there is no room for it, the error says so (and that Legacy mode is the way), so the button goes away.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EspBanner(state: FlowState, busy: Boolean, actions: Actions) {
    val partition = state.espFor ?: return
    var isConfirming by remember { mutableStateOf(false) }
    val diskLabel = state.disks.firstOrNull { it.name == partition.disk }?.let { diskName(it) } ?: partition.disk
    val canCreate = state.error != InstallError.ESP_NO_SPACE
    val colors = Accent.TERTIARY.colors()
    Surface(Modifier.fillMaxWidth(), shape = CARD_SHAPE, color = colors.container, contentColor = colors.onContainer) {
        Column(Modifier.padding(horizontal = 24.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                IconTile(Icons.Rounded.Flag, Accent.TERTIARY, size = 48.dp)
                Text(stringResource(R.string.esp_banner), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            if (canCreate) {
                FlowRow {
                    MainButton(stringResource(R.string.esp_create), enabled = !busy, icon = Icons.Rounded.AddCircleOutline) {
                        isConfirming = true
                        actions.askCreateEsp(partition)
                    }
                }
            }
        }
    }
    if (isConfirming) {
        AskDialog(
            icon = Icons.Rounded.AddCircleOutline,
            title = stringResource(R.string.esp_confirm_title),
            body = stringResource(R.string.esp_confirm_body, diskLabel),
            confirmText = stringResource(R.string.esp_confirm),
            onConfirm = { isConfirming = false; actions.confirmCreateEsp() },
            onCancel = { isConfirming = false; actions.cancelCreateEsp() },
        )
    }
}
