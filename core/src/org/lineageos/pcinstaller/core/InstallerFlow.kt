package org.lineageos.pcinstaller.core

enum class Screen {
    WELCOME, LOADING, PARTITIONS, FORMS, SUMMARY, INSTALLING, DONE, REMOVED, FAILED, UPDATE_HOME, UPDATE_FOUND, PACKAGE,
    BOOT_MENU,
}

/** The key shim needs to start our GRUB with Secure Boot on: nothing to do, offer it, or queued for MokManager. */
enum class KeyStep { NONE, NEEDED, QUEUED }

/** What the progress screen is doing. */
enum class Task { INSTALL, UPDATE, REMOVE, APPLY_UPDATE, APPLY_PATCH, REMOVE_PATCH, APPLY_ADDON, REMOVE_ADDON, DOWNLOAD,
    /** Formatting an empty disk (GPT, boot partition, system partition), and adding a boot partition. */
    FORMAT_DISK, CREATE_ESP,
    /** A partition for LineageOS in the free space the person clicked (and a boot partition first when needed). */
    CREATE_PARTITION,
    /** The Google apps add-on for a live install, downloaded before the install starts (it ends in InstallStarted). */
    DOWNLOAD_GOOGLE_APPS,
}

/** The confirmation that is open on the developer mode card. */
enum class DeveloperDialog { TURN_ON, TURN_OFF }

/** What the last change of developer mode did; OFF_RESTART: test patches were removed and a restart finishes it. */
enum class DeveloperResult { ON, OFF, OFF_RESTART }

data class FlowState(
    val screen: Screen = Screen.WELCOME,
    val source: SourceInfo? = null,
    val partitions: List<Partition> = emptyList(),
    val selected: Partition? = null,
    val existing: InstallState? = null,
    val folder: String = "lineage",
    val system: SystemForm = SystemForm.IMAGE,
    val data: DataForm = DataForm.IMAGE,
    val dataSize: Long = InstallRules.MIN_DATA,
    /** Off by default: only a new install the person asked to encrypt. */
    val encrypt: Boolean = false,
    val check: PlanCheck? = null,
    val update: UpdateInfo? = null,
    val task: Task = Task.INSTALL,
    val isConfirmingUninstall: Boolean = false,
    val step: InstallStep = InstallStep.PREPARE,
    val percent: Int = 0,
    val error: InstallError? = null,
    /** An update that did not fit: where, and by how much. */
    val room: RoomShortage? = null,
    val isConfirmingDropPrevious: Boolean = false,
    /** Set once the key is queued: MokManager asks for it on the next start. */
    val keyPassword: String? = null,
    val keyError: InstallError? = null,
    /** Installed system: the patches applied to it, the file the person chose, and the patch to remove. */
    val patches: List<Patch> = emptyList(),
    val packageInfo: PackageInfo? = null,
    val patchToRemove: Patch? = null,
    /** Installed system: the add-ons laid over it, and the one to remove. */
    val addons: List<Addon> = emptyList(),
    val addonToRemove: Addon? = null,
    /** Installed system: its build and edition, and what the online list offers (null until checked). */
    val running: RunningBuild? = null,
    val offer: Offer? = null,
    /** The changelog of the update list's README; empty until read or when it cannot be. */
    val changelog: List<ChangelogSection> = emptyList(),
    /** While Task.DOWNLOAD runs. */
    val download: DownloadProgress? = null,
    /** The startup menu screen: what pc-installd read (null while loading), and the install to remove. */
    val bootMenu: BootMenu? = null,
    val installToRemove: BootEntry? = null,
    /** Update home: a copy of the startup menu's loaders is kept, the confirmation, and how the last reinstall went. */
    val isLoadersKept: Boolean = false,
    val isConfirmingLoaders: Boolean = false,
    val loadersResult: LoadersResult? = null,
    /** Update home: developer mode (null when unknown or not an installed system), its open dialog, and the last change. */
    val developerMode: DeveloperMode? = null,
    val developerDialog: DeveloperDialog? = null,
    val developerResult: DeveloperResult? = null,
    /** Every disk the daemon and Disks know, for the disk cards. */
    val disks: List<DiskInfo> = emptyList(),
    /** "Keep the settings from this session": a live install only. */
    val keepSettings: Boolean = true,
    /** The empty disk the person is asked to format (the confirmation names its model and size). */
    val diskToFormat: DiskInfo? = null,
    /** A chosen partition whose disk has a GPT table but no ESP: offer "Create the boot partition". */
    val espFor: Partition? = null,
    /** The person asked to create the boot partition for [espFor] and the confirmation is showing. */
    val isConfirmingEsp: Boolean = false,
    /** Free space the person clicked: the confirmation to make a partition there is showing. */
    val spaceToUse: SpaceOffer? = null,
    /**
     * "Include Google apps": a live install only. On by default only when the USB drive has the add-on (the person put it
     * there); otherwise off: it is a download of several hundred MB, and the first start setup offers it too.
     */
    val googleApps: Boolean = false,
    /** The online list's Google apps add-on for the live system's build, looked up by the review when it is downloaded. */
    val googleAppsAddon: CatalogAddon? = null,
    /** The Google apps could not be downloaded for the install: the dialog that offers to go on without them. */
    val googleAppsError: InstallError? = null,
    /** The install went on without the Google apps (the reply's addon= was not "added"). */
    val isGoogleAppsMissing: Boolean = false,
) {
    fun keyStep(): KeyStep = when {
        source?.uefi != true -> KeyStep.NONE
        keyPassword != null -> KeyStep.QUEUED
        isKeyEnrolled() -> KeyStep.NONE
        else -> KeyStep.NEEDED
    }

    /** An update installs the USB drive's GRUB, signed with that drive's key. */
    private fun isKeyEnrolled(): Boolean = update?.mokEnrolled ?: source!!.mokEnrolled

    /** An update from a USB drive rewrites the running install as it is; otherwise the user's choices. */
    fun plan(): InstallPlan = update?.let { updatePlan() }
        ?: InstallPlan(selected!!.name, folder, system, data, dataSize, encrypt && InstallRules.canEncryptData(selected, data), keepSettings = keepSettings && source!!.live,
            addon = GOOGLE_APPS_ADDON.takeIf { wantsGoogleApps() }.orEmpty(), addonSize = findGoogleAppsSize().takeIf { wantsGoogleApps() } ?: 0)

    /** The Google apps go in with this install: chosen, on a live install (not an update from a USB drive). */
    fun wantsGoogleApps(): Boolean = googleApps && source?.live == true && update == null

    /** The USB drive has them for this system (lineage-pc-addons/): copied from there, nothing to download. */
    fun hasGoogleAppsOnStick(): Boolean = (source?.stickGoogleApps ?: 0) > 0

    /** What the install downloads first, or null when it needs no download. */
    fun findGoogleAppsDownload(): CatalogAddon? = googleAppsAddon.takeIf { wantsGoogleApps() && !hasGoogleAppsOnStick() }

    private fun findGoogleAppsSize(): Long = source?.stickGoogleApps?.takeIf { it > 0 } ?: googleAppsAddon?.size ?: 0

    private fun updatePlan(): InstallPlan {
        val running = source!!.installed!!
        return InstallPlan(running.partition, running.folder, running.system, DataForm.KEEP, 0)
    }

    fun maxDataSize(): Long = InstallRules.maxDataSize(selected!!, source!!, existing!!)
}

sealed interface FlowEvent {
    data object Start : FlowEvent
    data class Loaded(
        val source: SourceInfo,
        val partitions: List<Partition>,
        val patches: List<Patch> = emptyList(),
        val running: RunningBuild? = null,
        val addons: List<Addon> = emptyList(),
        val isLoadersKept: Boolean = false,
        val developerMode: DeveloperMode? = null,
    ) : FlowEvent
    data class LoadFailed(val error: InstallError) : FlowEvent
    data class PartitionChosen(val partition: Partition, val state: InstallState) : FlowEvent
    data class InspectFailed(val error: InstallError) : FlowEvent
    data class SystemChosen(val form: SystemForm) : FlowEvent
    data class DataChosen(val form: DataForm) : FlowEvent
    data class DataSizeChosen(val bytes: Long) : FlowEvent
    data class EncryptChosen(val encrypt: Boolean) : FlowEvent
    data class Checked(val check: PlanCheck) : FlowEvent
    data class CheckFailed(val error: InstallError) : FlowEvent
    data class UpdateFound(val update: UpdateInfo) : FlowEvent
    data class UpdateMissing(val error: InstallError) : FlowEvent
    data object UninstallAsked : FlowEvent
    data object UninstallCancelled : FlowEvent
    data object UninstallStarted : FlowEvent
    data object InstallStarted : FlowEvent
    data class Progressed(val step: InstallStep, val percent: Int) : FlowEvent
    data object Installed : FlowEvent
    data class InstallFailed(val error: InstallError, val room: RoomShortage? = null) : FlowEvent
    data object DropPreviousAsked : FlowEvent
    data object DropPreviousCancelled : FlowEvent
    data object DropPreviousStarted : FlowEvent
    data object Back : FlowEvent
    data class KeyQueued(val password: String) : FlowEvent
    data class KeyFailed(val error: InstallError) : FlowEvent
    data class PackageRead(val info: PackageInfo) : FlowEvent
    data class PackageFailed(val error: InstallError) : FlowEvent
    data object PackageStarted : FlowEvent
    data class PatchRemoveAsked(val patch: Patch) : FlowEvent
    data object PatchRemoveCancelled : FlowEvent
    data object PatchRemoveStarted : FlowEvent
    data class AddonRemoveAsked(val addon: Addon) : FlowEvent
    data object AddonRemoveCancelled : FlowEvent
    data object AddonRemoveStarted : FlowEvent
    data class OfferFound(val offer: Offer) : FlowEvent
    data class OfferFailed(val error: InstallError) : FlowEvent
    data class ChangelogRead(val sections: List<ChangelogSection>) : FlowEvent
    data object DownloadStarted : FlowEvent
    data class DownloadFailed(val error: InstallError) : FlowEvent
    data class DownloadProgressed(val progress: DownloadProgress) : FlowEvent
    data object BootMenuOpened : FlowEvent
    data class BootMenuLoaded(val menu: BootMenu) : FlowEvent
    /** A change failed or the menu could not be read; the screen keeps what it showed. */
    data class BootMenuFailed(val error: InstallError) : FlowEvent
    data class InstallRemoveAsked(val entry: BootEntry) : FlowEvent
    data object InstallRemoveCancelled : FlowEvent
    data object LoadersAsked : FlowEvent
    data object LoadersCancelled : FlowEvent
    data class LoadersReinstalled(val result: LoadersResult) : FlowEvent
    data class LoadersFailed(val error: InstallError) : FlowEvent
    data object DeveloperOnAsked : FlowEvent
    data object DeveloperOffAsked : FlowEvent
    data object DeveloperDialogClosed : FlowEvent
    data class DeveloperModeChanged(val mode: DeveloperMode, val result: DeveloperResult) : FlowEvent
    data class DeveloperModeFailed(val error: InstallError) : FlowEvent
    data class DisksLoaded(val disks: List<DiskInfo>) : FlowEvent
    data class FormatDiskAsked(val disk: DiskInfo) : FlowEvent
    data object FormatDiskCancelled : FlowEvent
    data object FormatDiskStarted : FlowEvent
    /** Back on the partitions with the new ext4 partition listed. */
    data class DiskFormatted(val partitions: List<Partition>, val disks: List<DiskInfo>) : FlowEvent
    data class FormatDiskFailed(val error: InstallError) : FlowEvent
    data class EspAsked(val partition: Partition) : FlowEvent
    data object EspCancelled : FlowEvent
    data object EspStarted : FlowEvent
    data class EspCreated(val partitions: List<Partition>) : FlowEvent
    data class EspFailed(val error: InstallError) : FlowEvent
    data class KeepSettingsChosen(val keep: Boolean) : FlowEvent
    data class SpaceAsked(val disk: DiskInfo, val gap: FreeGap) : FlowEvent
    data object SpaceCancelled : FlowEvent
    data object SpaceStarted : FlowEvent
    /** Back on the partitions with the new partition listed (the view model then chooses it). */
    data class SpaceCreated(val partitions: List<Partition>, val disks: List<DiskInfo>) : FlowEvent
    data class SpaceFailed(val error: InstallError) : FlowEvent
    data class GoogleAppsChosen(val include: Boolean) : FlowEvent
    data class GoogleAppsFound(val addon: CatalogAddon) : FlowEvent
    data object GoogleAppsDownloadStarted : FlowEvent
    /** Back on the review; a cancelled download shows nothing, any other failure the dialog. */
    data class GoogleAppsDownloadFailed(val error: InstallError) : FlowEvent
    /** "Install without them" in that dialog: the install then starts without the add-on. */
    data object GoogleAppsSkipped : FlowEvent
    data object GoogleAppsDialogClosed : FlowEvent
    /** INSTALL with the add-on finished; result is its addon= field ("added", or why it was left out). */
    data class InstalledWithAddon(val result: String) : FlowEvent
}

/** Why clicked free space cannot take a partition for LineageOS. */
enum class SpaceRefusal { GONE, TABLE_FULL, TOO_SMALL }

/** The installer's screens as a pure state machine; the view model runs the daemon calls and feeds events. */
object InstallerFlow {
    private val PREFERRED_DATA = listOf(DataForm.KEEP, DataForm.FOLDER, DataForm.IMAGE)
    private val ESP_TABLES = setOf("gpt", "mbr")
    private val BACK = mapOf(
        Screen.PARTITIONS to Screen.WELCOME,
        Screen.FORMS to Screen.PARTITIONS,
        Screen.SUMMARY to Screen.FORMS,
        Screen.FAILED to Screen.WELCOME,
        Screen.UPDATE_FOUND to Screen.UPDATE_HOME,
        Screen.PACKAGE to Screen.UPDATE_HOME,
        Screen.BOOT_MENU to Screen.UPDATE_HOME,
    )
    private val FINISHED = mapOf(
        Task.INSTALL to Screen.DONE, Task.UPDATE to Screen.DONE, Task.REMOVE to Screen.REMOVED,
        Task.APPLY_UPDATE to Screen.DONE, Task.APPLY_PATCH to Screen.DONE, Task.REMOVE_PATCH to Screen.DONE,
        Task.APPLY_ADDON to Screen.DONE, Task.REMOVE_ADDON to Screen.DONE,
    )
    private val PACKAGE_TASKS = mapOf(PackageType.UPDATE to Task.APPLY_UPDATE, PackageType.PATCH to Task.APPLY_PATCH,
        PackageType.ADDON to Task.APPLY_ADDON,
    )

    fun reduce(s: FlowState, e: FlowEvent): FlowState = when (e) {
        FlowEvent.Start -> s.copy(screen = Screen.LOADING, error = null, update = null, packageInfo = null)
        is FlowEvent.Loaded -> onLoaded(s, e)
        is FlowEvent.LoadFailed -> s.copy(screen = Screen.FAILED, error = e.error)
        is FlowEvent.PartitionChosen -> onPartitionChosen(s, e)
        is FlowEvent.InspectFailed -> s.copy(screen = Screen.PARTITIONS, error = e.error)
        is FlowEvent.SystemChosen -> onSystemChosen(s, e.form)
        is FlowEvent.DataChosen -> onDataChosen(s, e.form)
        is FlowEvent.DataSizeChosen -> onDataSizeChosen(s, e.bytes)
        is FlowEvent.EncryptChosen -> s.copy(encrypt = e.encrypt)
        is FlowEvent.Checked -> s.copy(screen = Screen.SUMMARY, check = e.check, error = null)
        is FlowEvent.CheckFailed -> s.copy(screen = Screen.FORMS, error = e.error, espFor = findEspOffer(s, e.error))
        is FlowEvent.UpdateFound -> s.copy(screen = Screen.UPDATE_FOUND, update = e.update, error = null)
        is FlowEvent.UpdateMissing -> s.copy(screen = Screen.UPDATE_HOME, update = null, error = e.error)
        FlowEvent.UninstallAsked -> s.copy(isConfirmingUninstall = s.existing?.hasSystem == true)
        FlowEvent.UninstallCancelled -> s.copy(isConfirmingUninstall = false)
        FlowEvent.UninstallStarted -> startTask(s, Task.REMOVE)
        FlowEvent.InstallStarted -> startTask(s.copy(isGoogleAppsMissing = false, googleAppsError = null), findTask(s))
        is FlowEvent.Progressed -> s.copy(step = e.step, percent = e.percent)
        FlowEvent.Installed -> s.copy(screen = FINISHED.getValue(s.task), percent = 100)
        is FlowEvent.InstallFailed -> s.copy(screen = Screen.FAILED, error = e.error, room = e.room)
        FlowEvent.DropPreviousAsked -> s.copy(isConfirmingDropPrevious = s.room?.isFixedByDroppingPrevious == true)
        FlowEvent.DropPreviousCancelled -> s.copy(isConfirmingDropPrevious = false)
        FlowEvent.DropPreviousStarted -> onDropPreviousStarted(s)
        FlowEvent.Back -> s.copy(screen = BACK[s.screen] ?: s.screen, error = null)
        is FlowEvent.KeyQueued -> s.copy(keyPassword = e.password, keyError = null)
        is FlowEvent.KeyFailed -> s.copy(keyError = e.error)
        is FlowEvent.PackageRead -> s.copy(screen = Screen.PACKAGE, packageInfo = e.info, error = null)
        is FlowEvent.PackageFailed -> s.copy(screen = Screen.UPDATE_HOME, packageInfo = null, error = e.error)
        FlowEvent.PackageStarted -> onPackageStarted(s)
        is FlowEvent.PatchRemoveAsked -> s.copy(patchToRemove = e.patch)
        FlowEvent.PatchRemoveCancelled -> s.copy(patchToRemove = null)
        FlowEvent.PatchRemoveStarted -> startTask(s, Task.REMOVE_PATCH)
        is FlowEvent.AddonRemoveAsked -> s.copy(addonToRemove = e.addon.takeUnless { it.isBundled })
        FlowEvent.AddonRemoveCancelled -> s.copy(addonToRemove = null)
        FlowEvent.AddonRemoveStarted -> startTask(s, Task.REMOVE_ADDON)
        is FlowEvent.OfferFound -> s.copy(offer = e.offer, error = null)
        is FlowEvent.OfferFailed -> s.copy(offer = null, error = e.error)
        is FlowEvent.ChangelogRead -> s.copy(changelog = e.sections)
        // A download ends in PackageRead (the package screen) or DownloadFailed, never in Installed.
        FlowEvent.DownloadStarted -> startTask(s.copy(error = null, download = null), Task.DOWNLOAD)
        is FlowEvent.DownloadFailed -> s.copy(screen = Screen.UPDATE_HOME, download = null, error = shownError(e.error))
        is FlowEvent.DownloadProgressed -> s.copy(download = e.progress, percent = e.progress.percent)
        FlowEvent.BootMenuOpened -> s.copy(screen = Screen.BOOT_MENU, bootMenu = null, installToRemove = null, error = null)
        is FlowEvent.BootMenuLoaded -> s.copy(bootMenu = e.menu, error = null)
        is FlowEvent.BootMenuFailed -> s.copy(error = e.error)
        is FlowEvent.InstallRemoveAsked -> s.copy(installToRemove = e.entry.takeIf { it.isRemovable })
        FlowEvent.InstallRemoveCancelled -> s.copy(installToRemove = null)
        FlowEvent.LoadersAsked -> s.copy(isConfirmingLoaders = s.isLoadersKept, loadersResult = null, error = null)
        FlowEvent.LoadersCancelled -> s.copy(isConfirmingLoaders = false)
        is FlowEvent.LoadersReinstalled -> s.copy(isConfirmingLoaders = false, loadersResult = e.result, error = null)
        is FlowEvent.LoadersFailed -> s.copy(isConfirmingLoaders = false, loadersResult = null, error = e.error)
        FlowEvent.DeveloperOnAsked -> s.copy(developerDialog = DeveloperDialog.TURN_ON, developerResult = null, error = null)
        FlowEvent.DeveloperOffAsked -> s.copy(developerDialog = DeveloperDialog.TURN_OFF, developerResult = null, error = null)
        FlowEvent.DeveloperDialogClosed -> s.copy(developerDialog = null)
        is FlowEvent.DeveloperModeChanged -> s.copy(developerMode = e.mode, developerDialog = null, developerResult = e.result, error = null)
        is FlowEvent.DeveloperModeFailed -> s.copy(developerDialog = null, developerResult = null, error = e.error)
        is FlowEvent.DisksLoaded -> s.copy(disks = e.disks)
        is FlowEvent.FormatDiskAsked -> s.copy(diskToFormat = e.disk.takeIf { it.isEmpty && !it.isSource })
        FlowEvent.FormatDiskCancelled -> s.copy(diskToFormat = null)
        FlowEvent.FormatDiskStarted -> startTask(s, Task.FORMAT_DISK)
        is FlowEvent.DiskFormatted -> s.copy(screen = Screen.PARTITIONS, partitions = e.partitions, disks = e.disks, diskToFormat = null, error = null)
        is FlowEvent.FormatDiskFailed -> s.copy(screen = Screen.PARTITIONS, diskToFormat = null, error = e.error)
        is FlowEvent.EspAsked -> s.copy(espFor = e.partition, isConfirmingEsp = true)
        FlowEvent.EspCancelled -> s.copy(isConfirmingEsp = false)
        FlowEvent.EspStarted -> startTask(s.copy(isConfirmingEsp = false), Task.CREATE_ESP)
        is FlowEvent.EspCreated -> onEspCreated(s, e.partitions)
        is FlowEvent.EspFailed -> s.copy(screen = findScreenAfterEsp(s), isConfirmingEsp = false, espFor = null, error = e.error)
        is FlowEvent.KeepSettingsChosen -> s.copy(keepSettings = e.keep)
        is FlowEvent.SpaceAsked -> s.copy(spaceToUse = findSpaceOffer(s, e.disk, e.gap))
        FlowEvent.SpaceCancelled -> s.copy(spaceToUse = null)
        FlowEvent.SpaceStarted -> s.spaceToUse?.let { startTask(s, Task.CREATE_PARTITION) } ?: s
        is FlowEvent.SpaceCreated -> s.copy(screen = Screen.PARTITIONS, partitions = e.partitions, disks = e.disks, spaceToUse = null, error = null)
        is FlowEvent.SpaceFailed -> s.copy(screen = Screen.PARTITIONS, spaceToUse = null, error = e.error)
        is FlowEvent.GoogleAppsChosen -> s.copy(googleApps = e.include, error = null)
        is FlowEvent.GoogleAppsFound -> s.copy(googleAppsAddon = e.addon)
        FlowEvent.GoogleAppsDownloadStarted -> startTask(s.copy(googleAppsError = null, download = null), Task.DOWNLOAD_GOOGLE_APPS)
        is FlowEvent.GoogleAppsDownloadFailed -> s.copy(screen = Screen.SUMMARY, download = null, googleAppsError = shownError(e.error))
        FlowEvent.GoogleAppsSkipped -> s.copy(googleApps = false, googleAppsError = null)
        FlowEvent.GoogleAppsDialogClosed -> s.copy(googleAppsError = null)
        is FlowEvent.InstalledWithAddon -> s.copy(screen = FINISHED.getValue(s.task), percent = 100, isGoogleAppsMissing = e.result != ADDON_ADDED)
    }

    /** The addon= field of an install whose add-on went in. */
    private const val ADDON_ADDED = "added"

    /**
     * Free space of a disk that is not the live drive, big enough for the system. On UEFI with no boot partition on any
     * other disk, a boot partition goes first, so the space must hold both and the table must take two entries.
     */
    private fun findSpaceOffer(s: FlowState, disk: DiskInfo, gap: FreeGap): SpaceOffer? =
        offerSpace(s, disk, gap).takeIf { findSpaceRefusal(s, it) == null }

    fun offerSpace(s: FlowState, disk: DiskInfo, gap: FreeGap): SpaceOffer =
        SpaceOffer(disk, gap, withEsp = s.source?.uefi == true && s.disks.none { it.hasEsp && !it.isSource })

    /** Why the space cannot take the partition (the disk cards say it), or null. */
    fun findSpaceRefusal(s: FlowState, offer: SpaceOffer): SpaceRefusal? {
        val slots = if (offer.withEsp) 2 else 1
        val refusals = listOf(
            (offer.disk.isSource || offer.gap !in offer.disk.freeSpaces) to SpaceRefusal.GONE,
            (offer.disk.freeSlots < slots) to SpaceRefusal.TABLE_FULL,
            (DiskCatalog.alignedSize(offer.gap) < DiskCatalog.findSpaceNeed(s.source, offer.withEsp)) to SpaceRefusal.TOO_SMALL,
        )
        return refusals.firstOrNull { it.first }?.second
    }

    /** NO_ESP on a GPT or MBR disk is not a dead end: a boot partition can be added there (#361). */
    private fun findEspOffer(s: FlowState, error: InstallError): Partition? {
        val partition = s.selected?.takeIf { error == InstallError.NO_ESP } ?: return null
        val disk = s.disks.firstOrNull { it.name == partition.disk } ?: return null
        return partition.takeIf { disk.table in ESP_TABLES && !disk.hasEsp }
    }

    private fun findScreenAfterEsp(s: FlowState): Screen = if (s.selected != null) Screen.FORMS else Screen.PARTITIONS

    /** Back to the form the person was on, with the partition's numbers read again. */
    private fun onEspCreated(s: FlowState, partitions: List<Partition>): FlowState = s.copy(
        screen = findScreenAfterEsp(s), partitions = partitions, selected = partitions.firstOrNull { it.name == s.selected?.name } ?: s.selected,
        espFor = null, isConfirmingEsp = false, error = null,
    )

    /** Cancelling is the person's choice, not an error to show. */
    private fun shownError(error: InstallError): InstallError? = error.takeUnless { it == InstallError.DOWNLOAD_CANCELLED }

    private fun onDropPreviousStarted(s: FlowState): FlowState =
        onPackageStarted(s.copy(error = null, room = null, isConfirmingDropPrevious = false))

    /** A file that does not fit the running system never starts. */
    private fun onPackageStarted(s: FlowState): FlowState {
        val info = s.packageInfo ?: return s
        if (info.blockedBy() != null) return s
        return startTask(s, PACKAGE_TASKS.getValue(info.type))
    }

    private fun findTask(s: FlowState): Task = when {
        s.update != null || s.check?.isUpdate == true -> Task.UPDATE
        else -> Task.INSTALL
    }

    private fun startTask(s: FlowState, task: Task) = s.copy(
        screen = Screen.INSTALLING, task = task, isConfirmingUninstall = false, patchToRemove = null, addonToRemove = null,
        step = InstallStep.PREPARE, percent = 0,
    )

    /** The live USB drive installs; an installed system updates from one; anything else cannot go on. */
    private fun findLoadedScreen(source: SourceInfo): Screen = when {
        source.live -> Screen.PARTITIONS
        source.installed != null -> Screen.UPDATE_HOME
        else -> Screen.FAILED
    }

    private fun onLoaded(s: FlowState, e: FlowEvent.Loaded): FlowState {
        val screen = findLoadedScreen(e.source)
        val error = InstallError.SOURCE_MISSING.takeIf { screen == Screen.FAILED }
        return s.copy(source = e.source, partitions = e.partitions, patches = e.patches, addons = e.addons, running = e.running, offer = null, isLoadersKept = e.isLoadersKept, loadersResult = null,
            developerMode = e.developerMode, developerDialog = null, developerResult = null,
            screen = screen, error = error, googleApps = e.source.stickGoogleApps > 0)
    }

    private fun onPartitionChosen(s: FlowState, e: FlowEvent.PartitionChosen): FlowState {
        val dataForms = InstallRules.dataForms(e.partition, e.state)
        val max = InstallRules.maxDataSize(e.partition, s.source!!, e.state)
        return s.copy(
            screen = Screen.FORMS, selected = e.partition, existing = e.state, folder = s.source.folder,
            system = SystemForm.IMAGE, data = PREFERRED_DATA.first { it in dataForms },
            dataSize = InstallRules.defaultDataSize(max).coerceAtLeast(InstallRules.MIN_DATA), encrypt = false, error = null, espFor = null, isConfirmingEsp = false,
        )
    }

    private fun onSystemChosen(s: FlowState, form: SystemForm): FlowState {
        if (form !in InstallRules.systemForms(s.selected!!)) return s
        return s.copy(system = form, error = null)
    }

    private fun onDataChosen(s: FlowState, form: DataForm): FlowState {
        if (form !in InstallRules.dataForms(s.selected!!, s.existing!!)) return s
        return s.copy(data = form, encrypt = s.encrypt && InstallRules.canEncryptData(s.selected, form), error = null)
    }

    private fun onDataSizeChosen(s: FlowState, bytes: Long): FlowState {
        val max = s.maxDataSize().coerceAtLeast(InstallRules.MIN_DATA)
        return s.copy(dataSize = InstallRules.floorGib(bytes).coerceIn(InstallRules.MIN_DATA, max), error = null)
    }
}
