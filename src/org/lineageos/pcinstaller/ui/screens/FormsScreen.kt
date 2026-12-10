package org.lineageos.pcinstaller.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallRules
import org.lineageos.pcinstaller.core.SystemForm

private val SYSTEM_ICONS = mapOf(SystemForm.IMAGE to Icons.AutoMirrored.Rounded.InsertDriveFile, SystemForm.FOLDER to Icons.Rounded.FolderOpen)
private val SYSTEM_BODIES = mapOf(SystemForm.IMAGE to R.string.system_image_body, SystemForm.FOLDER to R.string.system_folder_body)
private val DATA_ICONS = mapOf(
    DataForm.FOLDER to Icons.Rounded.FolderOpen,
    DataForm.IMAGE to Icons.AutoMirrored.Rounded.InsertDriveFile,
    DataForm.KEEP to Icons.Rounded.Restore,
)
private val DATA_BODIES = mapOf(
    DataForm.FOLDER to R.string.data_folder_body,
    DataForm.IMAGE to R.string.data_image_body,
    DataForm.KEEP to R.string.data_keep_body,
)

private const val ENCRYPT_OFFERED = true

@Composable
fun FormsScreen(state: FlowState, busy: Boolean, isLive: Boolean, actions: Actions) {
    val partition = state.selected!!
    val existing = state.existing!!
    Page(
        icon = Icons.Rounded.Tune,
        title = stringResource(R.string.forms_title),
        body = stringResource(R.string.forms_body),
        onBack = actions.back,
        isBusy = busy,
        primary = PrimaryAction(stringResource(R.string.next), actions.review, icon = Icons.AutoMirrored.Rounded.ArrowForward),
    ) {
        ErrorNote(state.error)
        EspBanner(state, busy, actions)
        if (existing.hasSystem) Note(stringResource(R.string.forms_update))
        if (!partition.allowsFolders) Note(stringResource(R.string.partition_images_only))
        TargetCard(state)

        ContentCard(title = stringResource(R.string.system_section), icon = Icons.Rounded.Android) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val systemForms = InstallRules.systemForms(partition)
                SystemForm.entries.forEach { form ->
                    FormChoice(SYSTEM_ICONS.getValue(form), Texts.system(form), SYSTEM_BODIES.getValue(form),
                        selected = state.system == form, allowed = form in systemForms) { actions.chooseSystem(form) }
                }
            }
        }

        ContentCard(title = stringResource(R.string.data_section), icon = Icons.Rounded.Storage) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val dataForms = InstallRules.dataForms(partition, existing)
                DataForm.entries.filter { it in dataForms || (it != DataForm.KEEP && !existing.hasData) }.forEach { form ->
                    FormChoice(DATA_ICONS.getValue(form), Texts.data(form), DATA_BODIES.getValue(form),
                        selected = state.data == form, allowed = form in dataForms) { actions.chooseData(form) }
                }
                if (state.data == DataForm.IMAGE) DataSizeSlider(state, actions)
                // The data image holds encrypted files; a folder only on ext4, where pc-installd turns the feature on.
                if (ENCRYPT_OFFERED && InstallRules.canEncryptData(partition, state.data)) {
                    SwitchRow(stringResource(R.string.data_encrypt), stringResource(R.string.data_encrypt_body),
                        state.encrypt, !busy, actions.chooseEncrypt)
                }
            }
        }
        if (isLive && state.update == null) KeepSettingsCard(state, busy, actions)
        if (existing.hasSystem) UninstallButton(busy, actions)
        if (state.isConfirmingUninstall) {
            ConfirmDialog(stringResource(R.string.uninstall_title), stringResource(R.string.uninstall_body),
                actions.uninstall, actions.cancelUninstall)
        }
        Gap()
    }
}

/** Where it goes: the partition, its folder and how full it is. */
@Composable
private fun TargetCard(state: FlowState) {
    val context = LocalContext.current
    val p = state.selected!!
    val name = p.label.ifEmpty { stringResource(R.string.partition_no_label) }
    ContentCard(
        title = stringResource(R.string.forms_target_title),
        subtitle = stringResource(R.string.forms_target, "$name (${p.name}, ${Texts.fileSystem(context, p.fs)})", state.folder),
        icon = Icons.Rounded.Storage,
        accent = Accent.SECONDARY,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            UsageBar(1f - p.free.toFloat() / p.size.coerceAtLeast(1).toFloat())
            Hint(stringResource(R.string.partition_free, Texts.bytes(context, p.free), Texts.bytes(context, p.size)))
        }
    }
}

/** Live install only: the session's language, keyboard, time zone, dark mode and Wi-Fi go along. On by default. */
@Composable
private fun KeepSettingsCard(state: FlowState, busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.keep_settings_title), icon = Icons.Rounded.Sync, accent = Accent.TERTIARY) {
        ActionTile(onClick = { actions.setKeepSettings(!state.keepSettings) }, enabled = !busy, isSelected = state.keepSettings) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.keep_settings_title), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Hint(stringResource(R.string.keep_settings_hint))
            }
            Checkbox(checked = state.keepSettings, onCheckedChange = null, enabled = !busy)
        }
    }
}

@Composable
private fun UninstallButton(busy: Boolean, actions: Actions) {
    OutlinedButton(
        onClick = actions.askUninstall,
        enabled = !busy,
        modifier = Modifier.padding(top = 4.dp),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) { IconLabel(Icons.Rounded.DeleteOutline, stringResource(R.string.uninstall)) }
}

@Composable
private fun FormChoice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: Int, body: Int, selected: Boolean, allowed: Boolean, onClick: () -> Unit) {
    val text = stringResource(body).takeIf { allowed } ?: stringResource(R.string.only_on_linux)
    ChoiceCard(icon, stringResource(title), text, selected, allowed, onClick)
}

@Composable
private fun DataSizeSlider(state: FlowState, actions: Actions) {
    val context = LocalContext.current
    val minGib = InstallRules.MIN_DATA / InstallRules.GIB
    val maxGib = (state.maxDataSize() / InstallRules.GIB).coerceAtLeast(minGib)
    Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
        Text(
            stringResource(R.string.data_size, Texts.bytes(context, state.dataSize)),
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )
        if (maxGib > minGib) {
            Slider(
                value = (state.dataSize / InstallRules.GIB).toFloat(),
                onValueChange = { actions.chooseDataSize(it.toLong() * InstallRules.GIB) },
                valueRange = minGib.toFloat()..maxGib.toFloat(),
                steps = (maxGib - minGib - 1).toInt().coerceIn(0, 254),
            )
        }
    }
}
