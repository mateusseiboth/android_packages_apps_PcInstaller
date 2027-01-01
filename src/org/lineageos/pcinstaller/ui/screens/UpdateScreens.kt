package org.lineageos.pcinstaller.ui

import android.content.Context
import android.content.Intent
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
import androidx.compose.material.icons.rounded.DeveloperBoard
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
import org.lineageos.pcinstaller.FirmwareActivity
import org.lineageos.pcinstaller.FirmwareRepository
import org.lineageos.pcinstaller.R
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.rounded.NewReleases
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.withStyle
import org.lineageos.pcinstaller.core.ChangeKind
import org.lineageos.pcinstaller.core.ChangeLine
import org.lineageos.pcinstaller.core.ChangeStyle
import org.lineageos.pcinstaller.core.Changelog
import org.lineageos.pcinstaller.core.ChangelogSection
import org.lineageos.pcinstaller.core.BootEntry
import org.lineageos.pcinstaller.core.BootMenu
import org.lineageos.pcinstaller.core.CatalogEntry
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.DeveloperDialog
import org.lineageos.pcinstaller.core.DeveloperMode
import org.lineageos.pcinstaller.core.DeveloperResult
import org.lineageos.pcinstaller.core.DownloadPhase
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.GOOGLE_APPS_ADDON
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
import org.lineageos.pcinstaller.core.Updates
import org.lineageos.pcui.scroll.desktopVerticalScroll
/** Width of a card on the update home: two or three of them side by side on a large window. */
private val HOME_CARD = 380.dp
private val TILE_CELL = 320.dp

@Composable
fun UpdateHomeScreen(state: FlowState, busy: Boolean, actions: Actions) {
    // Firmware updates are in the image only when its build had fwupd (README, "Firmware updates").
    val hasFirmware = remember { FirmwareRepository.isAvailable() }
    Page(
        icon = Icons.Rounded.SystemUpdate,
        title = stringResource(R.string.updates_name),
        body = null,
        maxWidth = WIDE_PAGE_WIDTH,
    ) {
        ErrorNote(state.error)
        ContentCard(
            title = stringResource(R.string.updates_online_title),
            subtitle = stringResource(R.string.installed_system, installedSystem(state)),
            icon = Icons.Rounded.CloudDownload,
            actions = {
                if (busy) BusyIndicator()
                Button(onClick = actions.checkForUpdates, enabled = !busy) {
                    IconLabel(Icons.Rounded.CloudDownload, stringResource(R.string.check_for_updates))
                }
            },
        ) { state.offer?.let { OfferGrid(it, state, busy, actions) } }

        CardGrid(HOME_CARD, listOfNotNull(
            composable { FileCard(busy, actions) },
            composable { PatchesCard(state, busy, actions) },
            composable { AddonsCard(state, busy, actions) },
            composable { UsbCard(busy, actions) },
            composable { BootMenuCard(state, busy, actions) },
            composable { PreviousCard(state, busy, actions) }.takeIf { state.previousBytes > 0 || state.previousFreed != null },
            composable { FirmwareCard(busy) }.takeIf { hasFirmware },
            state.developerMode?.let { mode -> composable { DeveloperCard(mode, state, busy, actions) } },
        ))
        state.patchToRemove?.let {
            ConfirmDialog(stringResource(R.string.patch_remove_title, it.name), stringResource(R.string.patch_remove_body),
                actions.removePatch, actions.cancelRemovePatch)
        }
        state.addonToRemove?.let {
            ConfirmDialog(stringResource(R.string.addon_remove_title, it.title), buildRemoveAddonBody(state, it),
                actions.removeAddon, actions.cancelRemoveAddon)
        }
        Gap()
    }
}

/** Removing an add-on takes the ones added over it (gemini goes with google-apps): the dialog names them. */
@Composable
private fun buildRemoveAddonBody(state: FlowState, addon: Addon): String {
    val dependents = Updates.findDependents(state.addons, addon.name)
    if (dependents.isEmpty()) return stringResource(R.string.patch_remove_body)
    return stringResource(R.string.addon_remove_dependents_body, dependents.joinToString { it.title })
}

@Composable
private fun FileCard(busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.updates_file_section), icon = Icons.Rounded.FileOpen, accent = Accent.SECONDARY) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint(stringResource(R.string.updates_file_body))
            OutlinedButton(onClick = actions.pickPackage, enabled = !busy) {
                IconLabel(Icons.Rounded.FileOpen, stringResource(R.string.updates_file_choose))
            }
        }
    }
}

/** System updates > Firmware: its own page (FirmwareActivity), off until the person turns it on there. */
@Composable
private fun FirmwareCard(busy: Boolean) {
    val context = LocalContext.current
    ContentCard(title = stringResource(R.string.firmware_name), icon = Icons.Rounded.DeveloperBoard, accent = Accent.SECONDARY) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint(stringResource(R.string.firmware_card_body))
            FilledTonalButton(onClick = { context.startActivity(Intent(context, FirmwareActivity::class.java)) }, enabled = !busy) {
                IconLabel(Icons.Rounded.DeveloperBoard, stringResource(R.string.firmware_open))
            }
        }
    }
}

@Composable
private fun PatchesCard(state: FlowState, busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.patches_section), icon = Icons.Rounded.Build, accent = Accent.TERTIARY) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.patches.isNotEmpty()) CardGrid(TILE_CELL, state.patches.map { patch -> composable { PatchTile(patch, busy, actions) } }, gap = 10.dp)
            if (state.patches.isEmpty()) Hint(stringResource(R.string.patches_none))
            OutlinedButton(onClick = actions.pickPackage, enabled = !busy) { Text(stringResource(R.string.patch_apply)) }
        }
    }
}

private val DEVELOPER_RESULTS = mapOf(
    DeveloperResult.ON to R.string.developer_on_done,
    DeveloperResult.OFF to R.string.developer_off_done,
    DeveloperResult.OFF_RESTART to R.string.developer_off_restart,
)

/** Developer mode: test patches signed with the person's own key. Off by default; the person turns it on here. */
@Composable
private fun DeveloperCard(mode: DeveloperMode, state: FlowState, busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.developer_section), icon = Icons.Rounded.Lock, accent = Accent.NEUTRAL) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (mode.isOn) DeveloperOn(mode, busy, actions) else DeveloperOff(busy, actions)
            state.developerResult?.let { Note(stringResource(DEVELOPER_RESULTS.getValue(it))) }
        }
    }
    DeveloperDialogs(state.developerDialog, actions)
}

@Composable
private fun DeveloperOff(busy: Boolean, actions: Actions) {
    Hint(stringResource(R.string.developer_off_hint))
    OutlinedButton(onClick = actions.askDeveloperOn, enabled = !busy) { Text(stringResource(R.string.developer_turn_on)) }
}

@Composable
private fun DeveloperOn(mode: DeveloperMode, busy: Boolean, actions: Actions) {
    Note(stringResource(R.string.developer_on_hint), isError = true)
    Text(stringResource(R.string.developer_fingerprint, mode.fingerprint), style = MaterialTheme.typography.bodySmall,
        fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton(onClick = actions.askDeveloperOff, enabled = !busy) { Text(stringResource(R.string.developer_turn_off)) }
}

@Composable
private fun DeveloperDialogs(dialog: DeveloperDialog?, actions: Actions) {
    when (dialog) {
        DeveloperDialog.TURN_ON -> DangerDialog(Icons.Rounded.ErrorOutline, stringResource(R.string.developer_on_title),
            stringResource(R.string.developer_on_warning), stringResource(R.string.developer_choose_key),
            actions.pickDeveloperKey, actions.closeDeveloperDialog)
        DeveloperDialog.TURN_OFF -> DangerDialog(Icons.Rounded.Lock, stringResource(R.string.developer_off_title),
            stringResource(R.string.developer_off_warning), stringResource(R.string.developer_turn_off),
            actions.turnOffDeveloperMode, actions.closeDeveloperDialog)
        null -> Unit
    }
}

@Composable
private fun AddonsCard(state: FlowState, busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.addons_section), icon = Icons.Rounded.Extension, accent = Accent.TERTIARY) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            val offers = addonOfferTiles(state.offer, busy, actions)
            val tiles = offers + state.addons.map { addon -> composable { AddonTile(addon, busy, actions) } }
            if (state.offer == null) Hint(stringResource(R.string.addons_online_hint))
            if (tiles.isNotEmpty()) CardGrid(TILE_CELL, tiles, gap = 10.dp)
            if (state.addons.isEmpty()) Hint(stringResource(R.string.addons_none))
            OutlinedButton(onClick = actions.pickPackage, enabled = !busy) { Text(stringResource(R.string.addon_add)) }
        }
    }
}

@Composable
private fun UsbCard(busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.usb_section), icon = Icons.Rounded.Usb, accent = Accent.SECONDARY) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint(stringResource(R.string.update_body))
            OutlinedButton(onClick = actions.findUpdate, enabled = !busy) {
                IconLabel(Icons.Rounded.Usb, stringResource(R.string.update_search))
            }
        }
    }
}

@Composable
private fun BootMenuCard(state: FlowState, busy: Boolean, actions: Actions) {
    ContentCard(title = stringResource(R.string.boot_menu_title), icon = Icons.Rounded.PowerSettingsNew, accent = Accent.NEUTRAL) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Hint(stringResource(R.string.boot_menu_hint))
            FilledTonalButton(onClick = actions.openBootMenu, enabled = !busy) {
                IconLabel(Icons.Rounded.PowerSettingsNew, stringResource(R.string.boot_menu_open))
            }
            if (busy) BusyIndicator()
            OutlinedButton(onClick = actions.askReinstallLoaders, enabled = !busy && state.isLoadersKept) {
                Text(stringResource(R.string.loaders_reinstall))
            }
            state.loadersResult?.let { Note(stringResource(Texts.loaders(it))) }
            if (state.isConfirmingLoaders) {
                ConfirmDialog(stringResource(R.string.loaders_reinstall), stringResource(R.string.loaders_confirm),
                    actions.reinstallLoaders, actions.cancelReinstallLoaders, R.string.loaders_confirm_button)
            }
        }
    }
}

/** Free up space (#709): the previous systems an update keeps for the startup menu, with what removing them frees. */
@Composable
private fun PreviousCard(state: FlowState, busy: Boolean, actions: Actions) {
    val context = LocalContext.current
    ContentCard(title = stringResource(R.string.previous_section), icon = Icons.Rounded.Storage, accent = Accent.NEUTRAL) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (state.previousBytes > 0) {
                Hint(stringResource(R.string.previous_hint, Texts.bytes(context, state.previousBytes)))
                OutlinedButton(onClick = actions.askCleanPrevious, enabled = !busy) {
                    IconLabel(Icons.Rounded.DeleteOutline, stringResource(R.string.previous_remove))
                }
            }
            state.previousFreed?.let { Note(stringResource(R.string.previous_freed, Texts.bytes(context, it))) }
        }
    }
    if (state.isConfirmingPreviousClean) {
        ConfirmDialog(stringResource(R.string.previous_remove_title),
            stringResource(R.string.previous_remove_body, Texts.bytes(context, state.previousBytes)),
            actions.cleanPrevious, actions.cancelCleanPrevious, R.string.previous_remove_confirm)
    }
}

/** What "Check for updates" found: a newer system and patches for this one, or that it is up to date. */
@Composable
private fun OfferGrid(offer: Offer, state: FlowState, busy: Boolean, actions: Actions) {
    val context = LocalContext.current
    if (offer.isEmpty) return UpToDate(state)
    // The Google apps edition gets the microG update with the google-apps add-on, and the installed add-ons the list has
    // newer come along: one download of all, one apply, one restart.
    val language = Locale.getDefault().language
    val withGoogleApps = offer.companions.firstOrNull { it.name == GOOGLE_APPS_ADDON }?.let { stringResource(R.string.offer_update_with_addon) }
    val refreshed = offer.companions.filter { it.name != GOOGLE_APPS_ADDON }.map { pickLanguage(it.title, language).ifEmpty { it.name } }
    val withRefreshed = refreshed.takeIf { it.isNotEmpty() }?.let { stringResource(R.string.offer_update_with_addons, it.joinToString(", ")) }
    val withAddons = listOfNotNull(withGoogleApps, withRefreshed).joinToString(" ").ifEmpty { null }
    val system = listOfNotNull(offer.update).map { u ->
        composable {
            OfferTile(Icons.Rounded.SystemUpdate, stringResource(R.string.offer_update_title), withAddons,
                stringResource(R.string.offer_details, u.version, Texts.bytes(context, u.size + offer.companions.sumOf { it.size })), busy,
                news = findNews(state, u.version)) { actions.download(u) }
        }
    }
    val tiles = system + offer.patches.map { p ->
        composable {
            OfferTile(Icons.Rounded.Build, p.name, p.description.ifEmpty { null },
                stringResource(R.string.offer_details, p.version, Texts.bytes(context, p.size)), busy) { actions.download(p) }
        }
    }
    CardGrid(TILE_CELL, tiles, gap = 12.dp)
}

/** Up to date: the changelog of the running version, when the README has it. */
@Composable
private fun UpToDate(state: FlowState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Note(stringResource(R.string.up_to_date))
        WhatsNewButton(listOfNotNull(state.running?.let { Changelog.findInstalled(state.changelog, it) }), R.string.whats_new_installed)
    }
}

/** The changelog from the running system up to the offered version; empty until the README was read. */
private fun findNews(state: FlowState, version: String): List<ChangelogSection> =
    state.running?.let { Changelog.findNews(state.changelog, it, version) }.orEmpty()

/** The add-ons the online list offers for this system (after Check for updates); none until it was asked. */
@Composable
private fun addonOfferTiles(offer: Offer?, busy: Boolean, actions: Actions): List<@Composable () -> Unit> {
    val context = LocalContext.current
    val language = Locale.getDefault().language
    return offer?.addons.orEmpty().map { offered ->
        composable {
            val addon = offered.addon
            val label = if (offered.isUpdate) R.string.addon_update else R.string.addon_install
            OfferTile(Icons.Rounded.Extension, pickLanguage(addon.title, language).ifEmpty { addon.name },
                pickLanguage(addon.description, language).ifEmpty { null },
                stringResource(R.string.offer_details, addon.version, Texts.bytes(context, addon.size)), busy,
                stringResource(label)) { actions.download(addon.toEntry(language)) }
        }
    }
}

@Composable
private fun OfferTile(
    icon: ImageVector, title: String, body: String?, details: String, busy: Boolean,
    buttonLabel: String = stringResource(R.string.offer_download), news: List<ChangelogSection> = emptyList(),
    onDownload: () -> Unit,
) {
    ActionTile(isSelected = true) {
        IconTile(icon, Accent.PRIMARY, size = 44.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            body?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
            Text(details, style = MaterialTheme.typography.bodySmall)
            WhatsNewButton(news)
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
            if (patch.isDeveloperSigned) Text(stringResource(R.string.patch_developer), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error)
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
        onBack = actions.back,
        isBusy = busy,
        primary = PACKAGE_BUTTONS[info.type]?.takeIf { blocked == null }
            ?.let { PrimaryAction(stringResource(it), actions.applyPackage) },
    ) {
        if (rows.isNotEmpty()) RowsCard(rows)
        ErrorNote(blocked)
        if (info.isDeveloperSigned) Note(stringResource(R.string.package_developer_note), isError = true)
        if (blocked == null) PACKAGE_NOTES[info.type]?.let { Note(stringResource(it)) }
        if (info.type == PackageType.UPDATE && blocked == null) WhatsNewButton(findNews(state, info.version))
    }
}

@Composable
fun UpdateFoundScreen(state: FlowState, busy: Boolean, actions: Actions) {
    val update = state.update!!
    Page(
        icon = Icons.Rounded.SystemUpdate,
        title = stringResource(R.string.update_found_title),
        body = null,
        onBack = actions.back,
        isBusy = busy,
        primary = if (update.isNewer) PrimaryAction(stringResource(R.string.update), actions.install)
        else PrimaryAction(stringResource(R.string.update_search_again), actions.findUpdate),
    ) {
        RowsCard(listOf(
            stringResource(R.string.update_installed_label) to update.currentVersion,
            stringResource(R.string.update_new_label) to update.version,
        ))
        Note(stringResource(R.string.update_keeps_data).takeIf { update.isNewer } ?: stringResource(R.string.update_not_newer),
            isError = !update.isNewer)
    }
}

/** "What's new": opens the changelog sections in a dialog that scrolls; nothing when there are none. */
@Composable
private fun WhatsNewButton(sections: List<ChangelogSection>, label: Int = R.string.whats_new) {
    if (sections.isEmpty()) return
    var isOpen by remember { mutableStateOf(false) }
    TextButton(onClick = { isOpen = true }, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) {
        IconLabel(Icons.Rounded.NewReleases, stringResource(label))
    }
    if (isOpen) ChangelogDialog(sections, stringResource(label)) { isOpen = false }
}

@Composable
private fun ChangelogDialog(sections: List<ChangelogSection>, title: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        shape = CARD_SHAPE,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        icon = { Icon(Icons.Rounded.NewReleases, null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(title) },
        text = {
            Column(Modifier.desktopVerticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(20.dp)) {
                sections.forEach { ChangelogSectionText(it) }
            }
        },
        confirmButton = {
            TextButton(onClick = onClose, modifier = Modifier.heightIn(min = BUTTON_HEIGHT)) { Text(stringResource(R.string.close)) }
        },
    )
}

@Composable
private fun ChangelogSectionText(section: ChangelogSection) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(listOf(section.version, section.note).filter { it.isNotEmpty() }.joinToString(" "),
            style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
        section.lines.forEach { ChangeLineText(it) }
    }
}

private val LINE_INDENT = mapOf(ChangeKind.PARAGRAPH to 0.dp, ChangeKind.BULLET to 0.dp, ChangeKind.SUB_BULLET to 20.dp)
private val LINE_MARK = mapOf(ChangeKind.BULLET to "\u2022", ChangeKind.SUB_BULLET to "\u25E6")
private val SPAN_STYLES = mapOf(
    ChangeStyle.PLAIN to SpanStyle(),
    ChangeStyle.BOLD to SpanStyle(fontWeight = FontWeight.SemiBold),
    ChangeStyle.CODE to SpanStyle(fontFamily = FontFamily.Monospace),
)

@Composable
private fun ChangeLineText(line: ChangeLine) {
    Row(Modifier.padding(start = LINE_INDENT.getValue(line.kind)), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LINE_MARK[line.kind]?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        Text(buildAnnotatedString { line.spans.forEach { withStyle(SPAN_STYLES.getValue(it.style)) { append(it.text) } } },
            style = MaterialTheme.typography.bodyMedium)
    }
}
