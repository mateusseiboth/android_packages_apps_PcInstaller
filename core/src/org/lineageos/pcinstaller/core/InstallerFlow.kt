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
}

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
    /** While Task.DOWNLOAD runs. */
    val download: DownloadProgress? = null,
    /** The startup menu screen: what pc-installd read (null while loading), and the install to remove. */
    val bootMenu: BootMenu? = null,
    val installToRemove: BootEntry? = null,
    /** Update home: a copy of the startup menu's loaders is kept, the confirmation, and how the last reinstall went. */
    val isLoadersKept: Boolean = false,
    val isConfirmingLoaders: Boolean = false,
    val loadersResult: LoadersResult? = null,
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
        ?: InstallPlan(selected!!.name, folder, system, data, dataSize, encrypt && InstallRules.canEncryptData(selected, data), keepSettings = keepSettings && source!!.live)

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
}

/** The installer's screens as a pure state machine; the view model runs the daemon calls and feeds events. */
object InstallerFlow {
    private val PREFERRED_DATA = listOf(DataForm.KEEP, DataForm.FOLDER, DataForm.IMAGE)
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
        FlowEvent.InstallStarted -> startTask(s, findTask(s))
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
    }

    /** NO_ESP on a GPT disk is not a dead end: a boot partition can be added there. */
    private fun findEspOffer(s: FlowState, error: InstallError): Partition? {
        val partition = s.selected?.takeIf { error == InstallError.NO_ESP } ?: return null
        val disk = s.disks.firstOrNull { it.name == partition.disk } ?: return null
        return partition.takeIf { disk.table == "gpt" && !disk.hasEsp }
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
            screen = screen, error = error)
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
