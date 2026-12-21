package org.lineageos.pcinstaller.ui

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.rounded.RestartAlt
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
// ---- the startup menu: its entries, the default one, the time to choose, old installs --------

/** The choices offered for the time the menu waits, in seconds. */
private val BOOT_TIMEOUTS = listOf(3, 5, 10, 30)

/** Pixels the GRUB fonts come in (0: by the screen) and the label of each. */
private val BOOT_TEXT_SIZES = listOf(
    0 to R.string.boot_text_size_auto, 16 to R.string.boot_text_size_small, 24 to R.string.boot_text_size_medium,
    32 to R.string.boot_text_size_large, 40 to R.string.boot_text_size_huge,
)

private val ENTRY_ICONS = mapOf(true to Icons.Rounded.Android, false to Icons.Rounded.Computer)

/** The pills next to an entry's title, each shown when its test holds. */
private val ENTRY_STATES: List<Triple<(BootEntry) -> Boolean, Int, Accent>> = listOf(
    Triple(BootEntry::isRunning, R.string.boot_chip_running, Accent.SECONDARY),
    Triple(BootEntry::isDefault, R.string.boot_chip_default, Accent.PRIMARY),
    Triple(BootEntry::isHidden, R.string.boot_chip_hidden, Accent.NEUTRAL),
    Triple(BootEntry::isCopy, R.string.boot_chip_copy, Accent.TERTIARY),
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

/** The parameters the person toggles with one tap: the text each adds to the entry's command line. */
private val BOOT_PRESETS = listOf(
    "nomodeset" to R.string.boot_preset_nomodeset,
    "androidboot.pc.mem_sleep=s2idle" to R.string.boot_preset_sleep,
    "printk.devkmsg=on" to R.string.boot_preset_logs,
    "androidboot.pc.bootlog=0" to R.string.boot_preset_nolog,
)

/** What grub.cfg cannot hold (pc-installd refuses the same): quotes, expansions, separators. */
private const val BOOT_TEXT_FORBIDDEN = "\"'\\\$`{}();|&<>#"
private const val BOOT_NAME_MAX_BYTES = 95
private const val BOOT_PARAMS_MAX = 159
/** pc-installd's BOOT_OPTIONS_MAX less the terminating byte. */
private const val BOOT_OPTIONS_MAX = 255

private fun isValidBootParams(text: String): Boolean =
    text.length <= BOOT_PARAMS_MAX && text.all { it.code in 0x20..0x7e && it !in BOOT_TEXT_FORBIDDEN }

private fun isValidBootOptions(text: String): Boolean =
    text.length <= BOOT_OPTIONS_MAX && text.all { it.code in 0x20..0x7e && it !in BOOT_TEXT_FORBIDDEN }

private fun isValidBootName(text: String): Boolean =
    text.isNotBlank() && text.toByteArray(Charsets.UTF_8).size <= BOOT_NAME_MAX_BYTES &&
        text.all { it.code >= 0x20 && it.code != 0x7f && it !in BOOT_TEXT_FORBIDDEN }

private fun String.hasBootToken(token: String): Boolean = split(' ').contains(token)

/** Adds the parameter when it is not there, takes it out when it is. */
private fun String.toggleBootToken(token: String): String {
    val tokens = split(' ').filter { it.isNotEmpty() }
    return (if (tokens.contains(token)) tokens - token else tokens + token).joinToString(" ")
}

/** What the edit dialog is for: the entry it changes, or the install a new copy starts from. */
private data class BootEdit(val entry: BootEntry, val isNewCopy: Boolean)

@Composable
fun BootMenuScreen(state: FlowState, busy: Boolean, actions: Actions) {
    Page(
        icon = Icons.Rounded.PowerSettingsNew,
        title = stringResource(R.string.boot_menu_title),
        body = stringResource(R.string.boot_menu_body),
        maxWidth = WIDE_PAGE_WIDTH,
        onBack = actions.back,
        isBusy = busy,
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
    var edit by remember { mutableStateOf<BootEdit?>(null) }
    var restartTarget by remember { mutableStateOf<BootEntry?>(null) }
    if (menu.menus == 0) Note(stringResource(R.string.error_no_menu))
    if (menu.menus > 0) {
        CardGrid(380.dp, listOf(
            { BootTimeoutCard(menu.timeout, busy, actions) },
            { BootOptionsCard(menu, busy, actions) },
            { BootTextSizeCard(menu, busy, actions) },
            { BootKernelOptionsCard(menu, busy, actions) },
        ))
    }
    ContentCard(title = stringResource(R.string.boot_entries_section), icon = Icons.Rounded.Computer, accent = Accent.SECONDARY) {
        CardGrid(460.dp, menu.entries.mapIndexed { index, entry ->
            composable {
                BootEntryTile(entry, index, menu.entries.size, busy, menu.canRememberChoice, actions,
                    onRestart = { restartTarget = it }) { edit = it }
            }
        }, gap = 10.dp)
    }
    restartTarget?.let { target ->
        AskDialog(Icons.Rounded.RestartAlt, stringResource(R.string.boot_restart_to_title, target.shownTitle),
            stringResource(R.string.boot_restart_to_body, target.shownTitle), stringResource(R.string.boot_restart_confirm),
            onConfirm = { restartTarget = null; actions.restartTo(target) }, onCancel = { restartTarget = null })
    }
    edit?.let { target ->
        BootEditDialog(target, onDismiss = { edit = null }) { name, params ->
            edit = null
            if (target.isNewCopy) actions.addBootCopy(target.entry, name, params)
            if (!target.isNewCopy) actions.setBootEntry(target.entry, name, params)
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

@Composable
private fun BootTextSizeCard(menu: BootMenu, busy: Boolean, actions: Actions) {
    ContentCard(
        title = stringResource(R.string.boot_text_size_section),
        subtitle = stringResource(if (menu.canSizeText) R.string.boot_text_size_body else R.string.boot_text_size_unavailable),
        icon = Icons.Rounded.Tune,
    ) {
        SegmentedChoice(
            labels = BOOT_TEXT_SIZES.map { stringResource(it.second) },
            selectedIndex = BOOT_TEXT_SIZES.indexOfFirst { it.first == menu.textSize }.coerceAtLeast(0),
            enabled = !busy && menu.canSizeText,
        ) { actions.setBootTextSize(BOOT_TEXT_SIZES[it].first) }
        SwitchRow(stringResource(R.string.boot_theme_title), stringResource(if (menu.canTheme) R.string.boot_theme_body else R.string.boot_theme_unavailable),
            menu.isThemed && menu.canTheme, !busy && menu.canTheme, actions.setBootTheme)
    }
}

/** The person's own kernel options: pc-installd adds them to every LineageOS start, so updates keep them. */
@Composable
private fun BootKernelOptionsCard(menu: BootMenu, busy: Boolean, actions: Actions) {
    var options by remember(menu.bootOptions) { mutableStateOf(menu.bootOptions) }
    val isValid = isValidBootOptions(options)
    val isChanged = options.trim().split(' ').filter { it.isNotEmpty() }.joinToString(" ") != menu.bootOptions
    ContentCard(
        title = stringResource(R.string.boot_kernel_options_section),
        subtitle = stringResource(R.string.boot_kernel_options_body),
        icon = Icons.Rounded.Tune,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                value = options, onValueChange = { options = it.replace('\n', ' ').take(BOOT_OPTIONS_MAX) },
                singleLine = true, isError = !isValid, enabled = !busy,
                label = { Text(stringResource(R.string.boot_kernel_options_label)) },
                supportingText = {
                    Text(stringResource(R.string.boot_params_invalid).takeIf { !isValid }
                        ?: stringResource(R.string.boot_kernel_options_hint))
                },
                modifier = Modifier.fillMaxWidth(),
            )
            FilledTonalButton(onClick = { actions.setBootOptions(options.trim()) }, enabled = !busy && isValid && isChanged) {
                Text(stringResource(R.string.boot_save))
            }
        }
    }
}

@Composable
private fun BootOptionsCard(menu: BootMenu, busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.boot_options_section), icon = Icons.Rounded.Tune, accent = Accent.TERTIARY) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            SwitchRow(stringResource(R.string.boot_hide_menu_title), stringResource(R.string.boot_hide_menu_body),
                menu.isMenuHidden, !busy, actions.setBootMenuHidden)
            // The daemon says remember_ok only where the GRUB on every ESP has save_env (#200).
            if (REMEMBER_OFFERED) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                SwitchRow(stringResource(R.string.boot_remember_title), stringResource(if (menu.canRememberChoice) R.string.boot_remember_body else R.string.boot_remember_unavailable),
                    menu.isLastChoiceRemembered && menu.canRememberChoice, !busy && menu.canRememberChoice, actions.setBootRemember)
            }
        }
    }
}

/** One system of the menu: its kind, name, state pills and where it lives, then what can be done with it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BootEntryTile(
    entry: BootEntry, index: Int, count: Int, busy: Boolean, canStartNext: Boolean, actions: Actions,
    onRestart: (BootEntry) -> Unit, onEdit: (BootEdit) -> Unit,
) {
    val accent = Accent.ERROR.takeIf { entry.isInstall && !entry.isFound }
        ?: Accent.TERTIARY.takeIf { entry.isCopy } ?: Accent.PRIMARY.takeIf { entry.isInstall } ?: Accent.NEUTRAL
    ActionTile(isSelected = entry.isDefault) {
        IconTile(ENTRY_ICONS.getValue(entry.isInstall || entry.isCopy), accent, size = 48.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(entry.shownTitle, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ENTRY_STATES.filter { it.first(entry) }.forEach { TonalLabel(stringResource(it.second), it.third) }
            }
            if (entry.isFound) Hint(stringResource(R.string.boot_entry_place, entry.folder, entry.partition))
            if (entry.params.isNotEmpty()) Hint(entry.params)
            BootEntryButtons(entry, busy, canStartNext, actions, onRestart, onEdit)
        }
        BootMoveButtons(entry, index, count, busy, actions)
    }
}

@Composable
private fun BootMoveButtons(entry: BootEntry, index: Int, count: Int, busy: Boolean, actions: Actions) {
    Column {
        IconButton(onClick = { actions.moveBootEntry(entry, index - 1) }, enabled = !busy && index > 0) {
            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = stringResource(R.string.boot_move_up))
        }
        IconButton(onClick = { actions.moveBootEntry(entry, index + 1) }, enabled = !busy && index < count - 1) {
            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = stringResource(R.string.boot_move_down))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BootEntryButtons(
    entry: BootEntry, busy: Boolean, canStartNext: Boolean, actions: Actions, onRestart: (BootEntry) -> Unit,
    onEdit: (BootEdit) -> Unit,
) {
    FlowRow(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // The daemon writes next_entry only where every menu's GRUB can empty it again (remember_ok).
        if (canStartNext && entry.canBeStartedNext) {
            FilledTonalButton(onClick = { onRestart(entry) }, enabled = !busy) {
                IconLabel(Icons.Rounded.RestartAlt, stringResource(R.string.boot_restart_to))
            }
        }
        if (entry.canBeDefault) {
            FilledTonalButton(onClick = { actions.chooseBootDefault(entry) }, enabled = !busy) {
                IconLabel(Icons.Rounded.Star, stringResource(R.string.boot_make_default))
            }
        }
        if (entry.isInMenu) {
            TextButton(onClick = { onEdit(BootEdit(entry, false)) }, enabled = !busy) {
                IconLabel(Icons.Rounded.Edit, stringResource(R.string.boot_edit))
            }
        }
        if (entry.canBeCopied) {
            TextButton(onClick = { onEdit(BootEdit(entry, true)) }, enabled = !busy) {
                IconLabel(Icons.Rounded.ContentCopy, stringResource(R.string.boot_copy_add))
            }
        }
        if (entry.canBeHidden) {
            val (icon, text) = HIDE_BUTTONS.getValue(entry.isHidden)
            TextButton(onClick = { actions.hideBootEntry(entry, !entry.isHidden) }, enabled = !busy) {
                IconLabel(icon, stringResource(text))
            }
        }
        if (entry.isCopy) {
            TextButton(
                onClick = { actions.removeBootCopy(entry) },
                enabled = !busy,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { IconLabel(Icons.Rounded.DeleteOutline, stringResource(R.string.boot_copy_remove)) }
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

/** Name and extra kernel parameters of an entry, or of a new copy: toggles for the common ones, a field for any other. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BootEditDialog(target: BootEdit, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    val entry = target.entry
    val defaultName = if (target.isNewCopy) stringResource(R.string.boot_copy_default_name, entry.shownTitle) else entry.shownTitle
    var name by remember { mutableStateOf(defaultName) }
    var params by remember { mutableStateOf(entry.params.takeUnless { target.isNewCopy }.orEmpty()) }
    val isNameValid = isValidBootName(name)
    val isParamsValid = isValidBootParams(params)
    val title = if (target.isNewCopy) R.string.boot_copy_title else R.string.boot_edit_title
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(Modifier.widthIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name, onValueChange = { name = it }, singleLine = true, isError = !isNameValid,
                    label = { Text(stringResource(R.string.boot_name_label)) },
                    supportingText = { if (!isNameValid) Text(stringResource(R.string.boot_name_invalid)) },
                    modifier = Modifier.fillMaxWidth(),
                )
                if (entry.takesParams) {
                    Text(stringResource(R.string.boot_presets_label), style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        BOOT_PRESETS.forEach { (token, label) ->
                            FilterChip(
                                selected = params.hasBootToken(token),
                                onClick = { params = params.toggleBootToken(token) },
                                label = { Text(stringResource(label)) },
                            )
                        }
                    }
                    OutlinedTextField(
                        value = params, onValueChange = { params = it }, isError = !isParamsValid,
                        label = { Text(stringResource(R.string.boot_params_label)) },
                        supportingText = {
                            Text(stringResource(R.string.boot_params_invalid).takeIf { !isParamsValid }
                                ?: stringResource(R.string.boot_params_hint))
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (entry.cmdline.isNotEmpty()) {
                        Text(stringResource(R.string.boot_cmdline_label), style = MaterialTheme.typography.labelLarge)
                        Text(entry.cmdline, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(name.trim(), params.trim()) }, enabled = isNameValid && isParamsValid) {
                Text(stringResource(R.string.boot_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val REMEMBER_OFFERED = true
