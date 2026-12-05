package org.lineageos.pcinstaller.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.InstallDesktop
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Usb
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.BootEntry
import org.lineageos.pcinstaller.core.BootMenu
import org.lineageos.pcinstaller.core.CatalogEntry
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.DownloadPhase
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.InstallRules
import org.lineageos.pcinstaller.core.KeyStep
import org.lineageos.pcinstaller.core.Offer
import org.lineageos.pcinstaller.core.PackageInfo
import org.lineageos.pcinstaller.core.PackageType
import org.lineageos.pcinstaller.core.Partition
import org.lineageos.pcinstaller.core.Addon
import org.lineageos.pcinstaller.core.Patch
import org.lineageos.pcinstaller.core.pickLanguage
import java.util.Locale
import org.lineageos.pcinstaller.core.SystemForm
import org.lineageos.pcinstaller.core.Task

/** What a screen can ask the view model to do. */
class Actions(
    val start: () -> Unit,
    val back: () -> Unit,
    val choosePartition: (Partition) -> Unit,
    val chooseSystem: (SystemForm) -> Unit,
    val chooseData: (DataForm) -> Unit,
    val chooseDataSize: (Long) -> Unit,
    val review: () -> Unit,
    val install: () -> Unit,
    val reboot: () -> Unit,
    val findUpdate: () -> Unit,
    val askUninstall: () -> Unit,
    val cancelUninstall: () -> Unit,
    val uninstall: () -> Unit,
    val prepareKey: () -> Unit,
    /** Opens the file picker for an update, patch or add-on file (told apart by content). */
    val pickPackage: () -> Unit,
    val applyPackage: () -> Unit,
    val askRemovePatch: (Patch) -> Unit,
    val cancelRemovePatch: () -> Unit,
    val removePatch: () -> Unit,
    val askRemoveAddon: (Addon) -> Unit,
    val cancelRemoveAddon: () -> Unit,
    val removeAddon: () -> Unit,
    val checkForUpdates: () -> Unit,
    val download: (CatalogEntry) -> Unit,
    val cancelDownload: () -> Unit,
    val openBootMenu: () -> Unit,
    val chooseBootDefault: (BootEntry) -> Unit,
    val chooseBootTimeout: (Int) -> Unit,
    val hideBootEntry: (BootEntry, Boolean) -> Unit,
    val askRemoveInstall: (BootEntry) -> Unit,
    val cancelRemoveInstall: () -> Unit,
    val removeInstall: () -> Unit,
)

@Composable
private fun BackButton(actions: Actions, busy: Boolean) {
    TextButton(onClick = actions.back, enabled = !busy) { Text(stringResource(R.string.back)) }
}

@Composable
private fun MainButton(text: String, busy: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    if (busy) BusyIndicator()
    Button(onClick = onClick, enabled = enabled && !busy) { Text(text) }
}

@Composable
private fun ErrorNote(error: InstallError?) {
    error?.let { Note(stringResource(Texts.error(it)), isError = true) }
}

@Composable
private fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** A button with its icon in front. */
@Composable
private fun IconLabel(icon: ImageVector, text: String) {
    Icon(icon, null, Modifier.padding(end = 8.dp))
    Text(text)
}

/** The confirmation every removal asks: a destructive confirm button and a cancel one. */
@Composable
private fun ConfirmDialog(title: String, body: String, onConfirm: () -> Unit, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = onCancel,
        shape = CARD_SHAPE,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = { Icon(Icons.Rounded.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.uninstall_confirm)) }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}

/** shim needs the live source's key to start our GRUB with Secure Boot on: offer it, or say what comes next. */
@Composable
private fun KeyNote(state: FlowState, busy: Boolean, actions: Actions) {
    val step = state.keyStep()
    if (step == KeyStep.QUEUED) Note(stringResource(R.string.key_queued, state.keyPassword!!))
    if (step != KeyStep.NEEDED) return
    Note(stringResource(R.string.key_needed))
    ErrorNote(state.keyError)
    OutlinedButton(onClick = actions.prepareKey, enabled = !busy) { Text(stringResource(R.string.key_prepare)) }
}

// ---- welcome and loading -------------------------------------------------------------------

private class WelcomeTexts(val title: Int, val body: Int, val loading: Int)

/** The live session installs; an installed system opens on its updates. */
private val WELCOME_TEXTS = mapOf(
    true to WelcomeTexts(R.string.welcome_title, R.string.welcome_body, R.string.loading),
    false to WelcomeTexts(R.string.updates_name, R.string.updates_welcome_body, R.string.updates_loading),
)

@Composable
fun WelcomeScreen(actions: Actions, isLive: Boolean, loading: Boolean) {
    val texts = WELCOME_TEXTS.getValue(isLive)
    HeroPage(
        icon = Icons.Rounded.InstallDesktop,
        title = stringResource(texts.title),
        body = stringResource(texts.body),
        actions = {
            if (loading) Text(stringResource(texts.loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
            MainButton(stringResource(R.string.welcome_start), busy = loading, onClick = actions.start)
        },
    )
}

// ---- partitions ----------------------------------------------------------------------------

private val BLOCKED_ICONS = mapOf(
    InstallError.SOURCE_PARTITION to Icons.Rounded.Usb,
    InstallError.BITLOCKER to Icons.Rounded.Lock,
    InstallError.ENCRYPTED to Icons.Rounded.Lock,
)

@Composable
fun PartitionsScreen(state: FlowState, busy: Boolean, actions: Actions) {
    Page(
        icon = Icons.Rounded.Storage,
        title = stringResource(R.string.partitions_title),
        body = stringResource(R.string.partitions_body),
        step = 1,
        actions = {
            BackButton(actions, busy)
            if (busy) BusyIndicator()
        },
    ) {
        ErrorNote(state.error)
        val source = state.source!!
        ContentCard {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.partitions.sortedBy { InstallRules.blockReason(it, source) != null }.forEach { p ->
                    PartitionTile(p, InstallRules.blockReason(p, source), enabled = !busy) { actions.choosePartition(p) }
                }
            }
        }
    }
}

@Composable
private fun PartitionTile(p: Partition, blocked: InstallError?, enabled: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val usedFraction = (1f - p.free.toFloat() / p.size.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    ActionTile(onClick = onClick, enabled = enabled && blocked == null) {
        IconTile(BLOCKED_ICONS[blocked] ?: Icons.Rounded.Storage, Accent.NEUTRAL.takeIf { blocked != null } ?: Accent.PRIMARY, size = 48.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    p.label.ifEmpty { stringResource(R.string.partition_no_label) },
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                TonalLabel("${Texts.fileSystem(context, p.fs)} · ${p.name}", Accent.SECONDARY)
            }
            LinearProgressIndicator(
                progress = { usedFraction },
                modifier = Modifier.fillMaxWidth().height(8.dp),
                strokeCap = StrokeCap.Round,
            )
            Hint(stringResource(R.string.partition_free, Texts.bytes(context, p.free), Texts.bytes(context, p.size)))
            PartitionHint(p, blocked)
        }
    }
}

@Composable
private fun PartitionHint(p: Partition, blocked: InstallError?) {
    val hint = blocked?.let { Texts.error(it) } ?: R.string.partition_images_only.takeUnless { p.allowsFolders }
    hint?.let {
        Text(
            stringResource(it),
            style = MaterialTheme.typography.bodyMedium,
            color = mapOf(true to MaterialTheme.colorScheme.error, false to MaterialTheme.colorScheme.tertiary).getValue(blocked != null),
        )
    }
}

// ---- forms ---------------------------------------------------------------------------------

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

@Composable
fun FormsScreen(state: FlowState, busy: Boolean, actions: Actions) {
    val partition = state.selected!!
    val existing = state.existing!!
    Page(
        icon = Icons.Rounded.Tune,
        title = stringResource(R.string.forms_title),
        body = null,
        step = 2,
        actions = {
            BackButton(actions, busy)
            MainButton(stringResource(R.string.next), busy, onClick = actions.review)
        },
    ) {
        ErrorNote(state.error)
        if (existing.hasSystem) Note(stringResource(R.string.forms_update))
        if (!partition.allowsFolders) Note(stringResource(R.string.partition_images_only))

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
            }
        }
        if (existing.hasSystem) UninstallButton(busy, actions)
        if (state.isConfirmingUninstall) {
            ConfirmDialog(stringResource(R.string.uninstall_title), stringResource(R.string.uninstall_body),
                actions.uninstall, actions.cancelUninstall)
        }
        Gap()
    }
}

@Composable
private fun UninstallButton(busy: Boolean, actions: Actions) {
    OutlinedButton(
        onClick = actions.askUninstall,
        enabled = !busy,
        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
    ) { IconLabel(Icons.Rounded.DeleteOutline, stringResource(R.string.uninstall)) }
}

@Composable
private fun FormChoice(icon: ImageVector, title: Int, body: Int, selected: Boolean, allowed: Boolean, onClick: () -> Unit) {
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

// ---- summary -------------------------------------------------------------------------------

/** Label and value rows in one card, a divider between them. */
@Composable
private fun RowsCard(rows: List<Pair<String, String>>) {
    ContentCard {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            SummaryRow(label, value)
        }
    }
}

@Composable
fun SummaryScreen(state: FlowState, busy: Boolean, actions: Actions) {
    val context = LocalContext.current
    val p = state.selected!!
    val check = state.check!!
    val titles = mapOf(true to R.string.summary_update_title, false to R.string.summary_title)
    val buttons = mapOf(true to R.string.update, false to R.string.install)
    val dataText = stringResource(Texts.data(state.data)) +
        (" · " + Texts.bytes(context, state.dataSize)).takeIf { state.data == DataForm.IMAGE }.orEmpty()
    val rows = listOf(
        stringResource(R.string.summary_partition) to
            "${p.label.ifEmpty { stringResource(R.string.partition_no_label) }} (${p.name}, ${Texts.fileSystem(context, p.fs)})",
        stringResource(R.string.summary_folder) to state.folder,
        stringResource(R.string.summary_system) to stringResource(Texts.system(state.system)),
        stringResource(R.string.summary_data) to dataText,
        stringResource(R.string.summary_space) to Texts.bytes(context, check.need),
    )
    Page(
        icon = Icons.Rounded.TaskAlt,
        title = stringResource(titles.getValue(check.isUpdate)),
        body = null,
        step = 3,
        actions = {
            BackButton(actions, busy)
            MainButton(stringResource(buttons.getValue(check.isUpdate)), busy, onClick = actions.install)
        },
    ) {
        RowsCard(rows)
        Note(stringResource(R.string.summary_keep_files))
        Note(stringResource(R.string.summary_boot))
        if (!check.isUefi) Note(stringResource(R.string.summary_bios))
        KeyNote(state, busy, actions)
    }
}

// ---- progress, done, failed ----------------------------------------------------------------

private val TASK_TITLES = mapOf(
    Task.INSTALL to R.string.installing_title,
    Task.UPDATE to R.string.updating_title,
    Task.REMOVE to R.string.removing_title,
    Task.APPLY_UPDATE to R.string.updating_title,
    Task.APPLY_PATCH to R.string.applying_patch_title,
    Task.REMOVE_PATCH to R.string.removing_patch_title,
    Task.APPLY_ADDON to R.string.applying_addon_title,
    Task.REMOVE_ADDON to R.string.removing_addon_title,
)

/** Only the installs and updates from a USB drive need the drive to stay in. Downloads: DownloadingScreen. */
private val TASK_BODIES = mapOf(
    Task.INSTALL to R.string.installing_body,
    Task.UPDATE to R.string.installing_body,
    Task.REMOVE to R.string.installing_body,
    Task.APPLY_UPDATE to R.string.package_progress_body,
    Task.APPLY_PATCH to R.string.package_progress_body,
    Task.REMOVE_PATCH to R.string.package_progress_body,
    Task.APPLY_ADDON to R.string.package_progress_body,
    Task.REMOVE_ADDON to R.string.package_progress_body,
)

/** What is being done, its percent and a bar, in one card. */
@Composable
private fun ProgressCard(label: String, percent: Int, fraction: Float, detail: String? = null) {
    ContentCard {
        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                Text("$percent%", style = MaterialTheme.typography.headlineSmall.tabular(), color = MaterialTheme.colorScheme.primary)
            }
            LinearProgressIndicator(
                progress = { fraction },
                modifier = Modifier.fillMaxWidth().height(12.dp),
                strokeCap = StrokeCap.Round,
            )
            detail?.let { Hint(it) }
        }
    }
}

@Composable
fun InstallingScreen(state: FlowState, actions: Actions) {
    if (state.task == Task.DOWNLOAD) return DownloadingScreen(state, actions)
    Page(
        icon = Icons.Rounded.Downloading,
        title = stringResource(TASK_TITLES.getValue(state.task)),
        body = stringResource(TASK_BODIES.getValue(state.task)),
    ) {
        ProgressCard(stringResource(Texts.step(state.step)), state.percent, state.percent / 100f)
    }
}

/** Received and total size, speed and time left, with a bar that moves by fractions; Cancel keeps the part. */
@Composable
private fun DownloadingScreen(state: FlowState, actions: Actions) {
    val context = LocalContext.current
    val progress = state.download
    Page(
        icon = Icons.Rounded.Downloading,
        title = stringResource(R.string.downloading_title),
        body = stringResource(R.string.downloading_body),
        actions = { OutlinedButton(onClick = actions.cancelDownload) { Text(stringResource(R.string.cancel)) } },
    ) {
        ProgressCard(
            stringResource(Texts.downloadPhase(progress?.phase ?: DownloadPhase.CONNECTING)),
            state.percent,
            progress?.fraction ?: 0f,
            progress?.let { Texts.downloadDetails(context, it) },
        )
    }
}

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
        icon = Icons.Rounded.CheckCircle,
        title = stringResource(title),
        body = stringResource(body),
        actions = { Button(onClick = actions.reboot) { Text(stringResource(R.string.done_reboot)) } },
    ) {
        if (state.task in KEY_TASKS) KeyNote(state, busy, actions)
    }
}

// ---- an installed system: update files, patches, update from a USB drive ----------------------

/** "27 de nov. de 2026, edição com serviços do Google": the running system in plain words. */
@Composable
private fun installedSystem(state: FlowState): String {
    val running = state.running ?: return state.source!!.installed!!.version
    return Texts.installedSystem(LocalContext.current, running.dateUtc, running.flavor)
}

@Composable
fun UpdateHomeScreen(state: FlowState, busy: Boolean, actions: Actions) {
    Page(
        icon = Icons.Rounded.SystemUpdate,
        title = stringResource(R.string.updates_name),
        body = stringResource(R.string.installed_system, installedSystem(state)),
    ) {
        ErrorNote(state.error)
        ContentCard(title = stringResource(R.string.updates_online_title), icon = Icons.Rounded.CloudDownload,
            actions = { if (busy) BusyIndicator() }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                state.offer?.let { OfferList(it, busy, actions) }
                Button(onClick = actions.checkForUpdates, enabled = !busy) {
                    IconLabel(Icons.Rounded.CloudDownload, stringResource(R.string.check_for_updates))
                }
            }
        }

        ContentCard(title = stringResource(R.string.updates_file_section), icon = Icons.Rounded.FileOpen, accent = Accent.SECONDARY) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint(stringResource(R.string.updates_file_body))
                OutlinedButton(onClick = actions.pickPackage, enabled = !busy) {
                    IconLabel(Icons.Rounded.FileOpen, stringResource(R.string.updates_file_choose))
                }
            }
        }

        ContentCard(title = stringResource(R.string.patches_section), icon = Icons.Rounded.Build, accent = Accent.TERTIARY) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.patches.forEach { PatchTile(it, busy, actions) }
                if (state.patches.isEmpty()) Hint(stringResource(R.string.patches_none))
                OutlinedButton(onClick = actions.pickPackage, enabled = !busy) { Text(stringResource(R.string.patch_apply)) }
            }
        }

        ContentCard(title = stringResource(R.string.addons_section), icon = Icons.Rounded.Extension, accent = Accent.TERTIARY) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                AddonOffers(state.offer, busy, actions)
                state.addons.forEach { AddonTile(it, busy, actions) }
                if (state.addons.isEmpty()) Hint(stringResource(R.string.addons_none))
                OutlinedButton(onClick = actions.pickPackage, enabled = !busy) { Text(stringResource(R.string.addon_add)) }
            }
        }

        ContentCard(title = stringResource(R.string.usb_section), icon = Icons.Rounded.Usb, accent = Accent.SECONDARY) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint(stringResource(R.string.update_body))
                OutlinedButton(onClick = actions.findUpdate, enabled = !busy) {
                    IconLabel(Icons.Rounded.Usb, stringResource(R.string.update_search))
                }
            }
        }

        ContentCard(title = stringResource(R.string.boot_menu_title), icon = Icons.Rounded.PowerSettingsNew, accent = Accent.NEUTRAL) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Hint(stringResource(R.string.boot_menu_hint))
                FilledTonalButton(onClick = actions.openBootMenu, enabled = !busy) {
                    IconLabel(Icons.Rounded.PowerSettingsNew, stringResource(R.string.boot_menu_open))
                }
            }
        }
        state.patchToRemove?.let {
            ConfirmDialog(stringResource(R.string.patch_remove_title, it.name), stringResource(R.string.patch_remove_body),
                actions.removePatch, actions.cancelRemovePatch)
        }
        state.addonToRemove?.let {
            ConfirmDialog(stringResource(R.string.addon_remove_title, it.title), stringResource(R.string.patch_remove_body),
                actions.removeAddon, actions.cancelRemoveAddon)
        }
        Gap()
    }
}

/** What "Check for updates" found: a newer system and patches for this one, or that it is up to date. */
@Composable
private fun OfferList(offer: Offer, busy: Boolean, actions: Actions) {
    val context = LocalContext.current
    if (offer.isEmpty) Note(stringResource(R.string.up_to_date))
    offer.update?.let {
        OfferTile(Icons.Rounded.SystemUpdate, stringResource(R.string.offer_update_title), null,
            stringResource(R.string.offer_details, it.version, Texts.bytes(context, it.size)), busy) { actions.download(it) }
    }
    offer.patches.forEach {
        OfferTile(Icons.Rounded.Build, it.name, it.description.ifEmpty { null },
            stringResource(R.string.offer_details, it.version, Texts.bytes(context, it.size)), busy) { actions.download(it) }
    }
}

/** The add-ons the online list offers for this system (after Check for updates); nothing to say until it was asked. */
@Composable
private fun AddonOffers(offer: Offer?, busy: Boolean, actions: Actions) {
    val context = LocalContext.current
    val language = Locale.getDefault().language
    if (offer == null) return Hint(stringResource(R.string.addons_online_hint))
    offer.addons.forEach {
        val addon = it.addon
        val label = if (it.isUpdate) R.string.addon_update else R.string.addon_install
        OfferTile(Icons.Rounded.Extension, pickLanguage(addon.title, language).ifEmpty { addon.name },
            pickLanguage(addon.description, language).ifEmpty { null },
            stringResource(R.string.offer_details, addon.version, Texts.bytes(context, addon.size)), busy,
            stringResource(label)) { actions.download(addon.toEntry(language)) }
    }
}

@Composable
private fun OfferTile(
    icon: ImageVector, title: String, body: String?, details: String, busy: Boolean,
    buttonLabel: String = stringResource(R.string.offer_download), onDownload: () -> Unit,
) {
    ActionTile(isSelected = true) {
        IconTile(icon, Accent.PRIMARY, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            body?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text(details, style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = onDownload, enabled = !busy) { Text(buttonLabel) }
    }
}

@Composable
private fun PatchTile(patch: Patch, busy: Boolean, actions: Actions) {
    ActionTile {
        IconTile(Icons.Rounded.Build, Accent.TERTIARY, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(patch.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (patch.description.isNotEmpty()) Hint(patch.description)
            Text(stringResource(R.string.patch_version, patch.version), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        TextButton(
            onClick = { actions.askRemovePatch(patch) },
            enabled = !busy,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text(stringResource(R.string.uninstall_confirm)) }
    }
}

@Composable
private fun AddonTile(addon: Addon, busy: Boolean, actions: Actions) {
    val context = LocalContext.current
    ActionTile {
        IconTile(Icons.Rounded.Extension, Accent.TERTIARY, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(addon.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                if (addon.isBundled) stringResource(R.string.addon_bundled) else Texts.bytes(context, addon.size),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (!addon.isBundled) TextButton(
            onClick = { actions.askRemoveAddon(addon) },
            enabled = !busy,
            colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
        ) { Text(stringResource(R.string.uninstall_confirm)) }
    }
}

private val PACKAGE_TITLES = mapOf(
    PackageType.UPDATE to R.string.package_update_title,
    PackageType.PATCH to R.string.package_patch_title,
    PackageType.ADDON to R.string.package_addon_title,
    PackageType.UNKNOWN to R.string.package_unknown_title,
)
private val PACKAGE_BUTTONS = mapOf(PackageType.UPDATE to R.string.package_install, PackageType.PATCH to R.string.package_apply,
    PackageType.ADDON to R.string.package_add)
private val PACKAGE_NOTES = mapOf(PackageType.UPDATE to R.string.package_update_note, PackageType.PATCH to R.string.package_patch_note,
    PackageType.ADDON to R.string.package_addon_note)

/** The card's label and value rows for each kind of file; empty values are left out. */
private val PACKAGE_ROWS: Map<PackageType, (Context, PackageInfo, String) -> List<Pair<Int, String>>> = mapOf(
    PackageType.UPDATE to { c, info, installed ->
        listOf(
            R.string.update_new_label to info.version,
            R.string.installed_label to installed,
            R.string.package_edition to Texts.edition(c, info.flavor),
            R.string.package_size to Texts.bytes(c, info.size),
        )
    },
    PackageType.PATCH to { c, info, _ ->
        listOf(
            R.string.package_name to info.name,
            R.string.package_description to info.description,
            R.string.package_version to info.version,
            R.string.package_size to Texts.bytes(c, info.size),
        )
    },
    PackageType.ADDON to { c, info, _ ->
        listOf(
            R.string.package_addon_name to info.name,
            R.string.package_addon_about to info.description,
            R.string.package_size to Texts.bytes(c, info.size),
        )
    },
    PackageType.UNKNOWN to { _, _, _ -> emptyList() },
)

/** What the chosen update or patch file holds, and the button to apply it when it fits this system. */
@Composable
fun PackageScreen(state: FlowState, busy: Boolean, actions: Actions) {
    val info = state.packageInfo!!
    val blocked = info.blockedBy()
    val rows = PACKAGE_ROWS.getValue(info.type)(LocalContext.current, info, installedSystem(state))
        .filter { it.second.isNotEmpty() }
        .map { stringResource(it.first) to it.second }
    Page(
        icon = Icons.Rounded.SystemUpdate,
        title = stringResource(PACKAGE_TITLES.getValue(info.type)),
        body = null,
        actions = {
            BackButton(actions, busy)
            PACKAGE_BUTTONS[info.type]?.takeIf { blocked == null }
                ?.let { MainButton(stringResource(it), busy, onClick = actions.applyPackage) }
        },
    ) {
        if (rows.isNotEmpty()) RowsCard(rows)
        ErrorNote(blocked)
        if (blocked == null) PACKAGE_NOTES[info.type]?.let { Note(stringResource(it)) }
    }
}

@Composable
fun UpdateFoundScreen(state: FlowState, busy: Boolean, actions: Actions) {
    val update = state.update!!
    Page(
        icon = Icons.Rounded.SystemUpdate,
        title = stringResource(R.string.update_found_title),
        body = null,
        actions = {
            BackButton(actions, busy)
            if (update.isNewer) MainButton(stringResource(R.string.update), busy, onClick = actions.install)
            if (!update.isNewer) MainButton(stringResource(R.string.update_search_again), busy, onClick = actions.findUpdate)
        },
    ) {
        RowsCard(listOf(
            stringResource(R.string.update_installed_label) to update.currentVersion,
            stringResource(R.string.update_new_label) to update.version,
        ))
        Note(stringResource(R.string.update_keeps_data).takeIf { update.isNewer } ?: stringResource(R.string.update_not_newer),
            isError = !update.isNewer)
    }
}

// ---- the startup menu: its entries, the default one, the time to choose, old installs --------

/** The choices offered for the time the menu waits, in seconds. */
private val BOOT_TIMEOUTS = listOf(3, 5, 10, 30)

private val ENTRY_ICONS = mapOf(true to Icons.Rounded.Android, false to Icons.Rounded.Computer)

/** The pills next to an entry's title, each shown when its test holds. */
private val ENTRY_STATES: List<Triple<(BootEntry) -> Boolean, Int, Accent>> = listOf(
    Triple(BootEntry::isRunning, R.string.boot_chip_running, Accent.SECONDARY),
    Triple(BootEntry::isDefault, R.string.boot_chip_default, Accent.PRIMARY),
    Triple(BootEntry::isHidden, R.string.boot_chip_hidden, Accent.NEUTRAL),
    Triple({ e: BootEntry -> e.isInstall && !e.isFound }, R.string.boot_chip_missing, Accent.ERROR),
    Triple({ e: BootEntry -> !e.isInMenu }, R.string.boot_chip_not_in_menu, Accent.ERROR),
)

private val HIDE_BUTTONS = mapOf(
    true to (Icons.Rounded.Visibility to R.string.boot_show),
    false to (Icons.Rounded.VisibilityOff to R.string.boot_hide),
)

/** A folder found on a disk is deleted; an entry whose folder is gone only leaves the menu. */
private val REMOVE_TEXTS = mapOf(
    true to (R.string.boot_remove_title to R.string.boot_remove_body),
    false to (R.string.boot_forget_title to R.string.boot_forget_body),
)

@Composable
fun BootMenuScreen(state: FlowState, busy: Boolean, actions: Actions) {
    Page(
        icon = Icons.Rounded.PowerSettingsNew,
        title = stringResource(R.string.boot_menu_title),
        body = stringResource(R.string.boot_menu_body),
        actions = {
            BackButton(actions, busy)
            if (busy) BusyIndicator()
        },
    ) {
        ErrorNote(state.error)
        state.bootMenu?.let { BootMenuContent(it, busy, actions) }
        state.installToRemove?.let {
            val (title, body) = REMOVE_TEXTS.getValue(it.isFound)
            ConfirmDialog(stringResource(title), stringResource(body, it.folder, it.partition),
                actions.removeInstall, actions.cancelRemoveInstall)
        }
        Gap()
    }
}

@Composable
private fun BootMenuContent(menu: BootMenu, busy: Boolean, actions: Actions) {
    if (menu.menus == 0) Note(stringResource(R.string.error_no_menu))
    if (menu.menus > 0) BootTimeoutCard(menu.timeout, busy, actions)
    ContentCard(title = stringResource(R.string.boot_entries_section), icon = Icons.Rounded.Computer, accent = Accent.SECONDARY) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            menu.entries.forEach { BootEntryTile(it, busy, actions) }
        }
    }
}

@Composable
private fun BootTimeoutCard(current: Int, busy: Boolean, actions: Actions) {
    ContentCard(
        title = stringResource(R.string.boot_timeout_section),
        subtitle = stringResource(R.string.boot_timeout_body),
        icon = Icons.Rounded.Timer,
    ) {
        SegmentedChoice(
            labels = BOOT_TIMEOUTS.map { stringResource(R.string.boot_timeout_seconds, it) },
            selectedIndex = BOOT_TIMEOUTS.indexOf(current),
            enabled = !busy,
        ) { actions.chooseBootTimeout(BOOT_TIMEOUTS[it]) }
    }
}

/** One system of the menu: its kind, name, state pills and where it lives, then what can be done with it. */
@Composable
private fun BootEntryTile(entry: BootEntry, busy: Boolean, actions: Actions) {
    val accent = Accent.ERROR.takeIf { entry.isInstall && !entry.isFound }
        ?: Accent.PRIMARY.takeIf { entry.isInstall } ?: Accent.NEUTRAL
    ActionTile(isSelected = entry.isDefault) {
        IconTile(ENTRY_ICONS.getValue(entry.isInstall), accent, size = 48.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(entry.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ENTRY_STATES.filter { it.first(entry) }.forEach { TonalLabel(stringResource(it.second), it.third) }
            }
            if (entry.isFound) Hint(stringResource(R.string.boot_entry_place, entry.folder, entry.partition))
            BootEntryButtons(entry, busy, actions)
        }
    }
}

@Composable
private fun BootEntryButtons(entry: BootEntry, busy: Boolean, actions: Actions) {
    if (!entry.canBeDefault && !entry.canBeHidden && !entry.isRemovable) return
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (entry.canBeDefault) {
            FilledTonalButton(onClick = { actions.chooseBootDefault(entry) }, enabled = !busy) {
                IconLabel(Icons.Rounded.Star, stringResource(R.string.boot_make_default))
            }
        }
        if (entry.canBeHidden) {
            val (icon, text) = HIDE_BUTTONS.getValue(entry.isHidden)
            TextButton(onClick = { actions.hideBootEntry(entry, !entry.isHidden) }, enabled = !busy) {
                IconLabel(icon, stringResource(text))
            }
        }
        if (entry.isRemovable) {
            TextButton(
                onClick = { actions.askRemoveInstall(entry) },
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { IconLabel(Icons.Rounded.DeleteOutline, stringResource(R.string.uninstall_confirm)) }
        }
    }
}

@Composable
fun FailedScreen(state: FlowState, actions: Actions) {
    HeroPage(
        icon = Icons.Rounded.ErrorOutline,
        title = stringResource(R.string.failed_title),
        body = stringResource(Texts.error(state.error ?: InstallError.UNKNOWN)),
        accent = Accent.ERROR,
        actions = { Button(onClick = actions.start) { Text(stringResource(R.string.failed_retry)) } },
    )
}
