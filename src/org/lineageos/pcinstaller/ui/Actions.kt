package org.lineageos.pcinstaller.ui

import org.lineageos.pcinstaller.core.Addon
import org.lineageos.pcinstaller.core.BootEntry
import org.lineageos.pcinstaller.core.CatalogEntry
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.DiskInfo
import org.lineageos.pcinstaller.core.FreeGap
import org.lineageos.pcinstaller.core.Partition
import org.lineageos.pcinstaller.core.Patch
import org.lineageos.pcinstaller.core.SystemForm

/** What a screen can ask the view model to do. */
class Actions(
    val close: () -> Unit,
    /** Starts the Disks app; null when this system has none. */
    val openDisks: (() -> Unit)?,
    val askFormatDisk: (DiskInfo) -> Unit,
    val cancelFormatDisk: () -> Unit,
    val confirmFormatDisk: () -> Unit,
    val askCreateEsp: (Partition) -> Unit,
    val cancelCreateEsp: () -> Unit,
    val confirmCreateEsp: () -> Unit,
    /** Free space of a disk was clicked: ask to make a partition for LineageOS there. */
    val askUseSpace: (DiskInfo, FreeGap) -> Unit,
    val cancelUseSpace: () -> Unit,
    val confirmUseSpace: () -> Unit,
    val setKeepSettings: (Boolean) -> Unit,
    /** "Include Google apps" on a live install; the dialog after a failed download: go on without them, or close it. */
    val chooseGoogleApps: (Boolean) -> Unit,
    val installWithoutGoogleApps: () -> Unit,
    val closeGoogleAppsDialog: () -> Unit,
    val start: () -> Unit,
    val back: () -> Unit,
    val choosePartition: (Partition) -> Unit,
    val chooseSystem: (SystemForm) -> Unit,
    val chooseData: (DataForm) -> Unit,
    val chooseDataSize: (Long) -> Unit,
    val chooseEncrypt: (Boolean) -> Unit,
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
    /** Developer mode: the warning before turning it on, the key picker after it, and turning it off. */
    val askDeveloperOn: () -> Unit,
    val askDeveloperOff: () -> Unit,
    val closeDeveloperDialog: () -> Unit,
    val pickDeveloperKey: () -> Unit,
    val turnOffDeveloperMode: () -> Unit,
    val askRemoveAddon: (Addon) -> Unit,
    val cancelRemoveAddon: () -> Unit,
    val removeAddon: () -> Unit,
    val checkForUpdates: () -> Unit,
    val download: (CatalogEntry) -> Unit,
    val cancelDownload: () -> Unit,
    val openBootMenu: () -> Unit,
    val chooseBootDefault: (BootEntry) -> Unit,
    /** "Restart to": the entry starts once at the next start, and the computer restarts now. */
    val restartTo: (BootEntry) -> Unit,
    val chooseBootTimeout: (Int) -> Unit,
    val hideBootEntry: (BootEntry, Boolean) -> Unit,
    val setBootMenuHidden: (Boolean) -> Unit,
    val setBootRemember: (Boolean) -> Unit,
    val setBootTextSize: (Int) -> Unit,
    val setBootTheme: (Boolean) -> Unit,
    val setBootOptions: (String) -> Unit,
    val setBootEntry: (BootEntry, String, String) -> Unit,
    val addBootCopy: (BootEntry, String, String) -> Unit,
    val removeBootCopy: (BootEntry) -> Unit,
    val moveBootEntry: (BootEntry, Int) -> Unit,
    val askRemoveInstall: (BootEntry) -> Unit,
    val cancelRemoveInstall: () -> Unit,
    val removeInstall: () -> Unit,
    val askDropPrevious: () -> Unit,
    val cancelDropPrevious: () -> Unit,
    val dropPreviousAndApply: () -> Unit,
    val askReinstallLoaders: () -> Unit,
    val cancelReinstallLoaders: () -> Unit,
    val reinstallLoaders: () -> Unit,
)
