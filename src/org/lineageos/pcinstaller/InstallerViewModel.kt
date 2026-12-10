package org.lineageos.pcinstaller

import android.app.Application
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileDescriptor
import org.lineageos.pcinstaller.core.BootEntry
import org.lineageos.pcinstaller.core.Carry
import org.lineageos.pcinstaller.core.CatalogEntry
import org.lineageos.pcinstaller.core.DaemonResult
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.DiskInfo
import org.lineageos.pcinstaller.core.DiskPreparation
import org.lineageos.pcinstaller.core.FlowEvent
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.InstallerClient
import org.lineageos.pcinstaller.core.InstallerFlow
import org.lineageos.pcinstaller.core.InstallPlan
import org.lineageos.pcinstaller.core.InstallStep
import org.lineageos.pcinstaller.core.Partition
import org.lineageos.pcinstaller.core.Addon
import org.lineageos.pcinstaller.core.Patch
import org.lineageos.pcinstaller.core.SourceInfo
import org.lineageos.pcinstaller.core.SystemForm
import org.lineageos.pcinstaller.core.Updates
import org.lineageos.pcinstaller.core.fold
import org.lineageos.pcinstaller.core.foldWithRoom

/** Opens the update, patch or add-on file the person chose; each command gets a fresh descriptor at offset 0. */
typealias PackageOpener = () -> ParcelFileDescriptor?

/** Runs the daemon calls off the main thread and feeds their results to InstallerFlow. */
class InstallerViewModel(application: Application) : AndroidViewModel(application) {
    private var openPackage: PackageOpener? = null

    /** Holds the one file downloaded from the online list, until it is applied or another download starts. */
    private val downloadDir = File(application.filesDir, "downloads")
    private var downloadCancel: DownloadCancel? = null

    private val _state = MutableStateFlow(FlowState())
    val state: StateFlow<FlowState> = _state.asStateFlow()

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private fun on(event: FlowEvent) = _state.update { InstallerFlow.reduce(it, event) }

    private fun runTask(task: () -> FlowEvent) {
        if (!_busy.compareAndSet(expect = false, update = true)) return
        viewModelScope.launch(Dispatchers.IO) {
            on(task())
            _busy.value = false
        }
    }

    private fun runDaemon(onFailed: (InstallError) -> FlowEvent, task: (InstallerClient) -> FlowEvent) = runTask {
        DaemonConnection.withClient(task) ?: onFailed(InstallError.DAEMON_UNREACHABLE)
    }

    fun start() {
        on(FlowEvent.Start)
        runDaemon(FlowEvent::LoadFailed) { client -> load(client).also(::loadDisksAfter) }
    }

    /** The disk cards are a bonus: a live install lists them, and a failure only leaves them out. */
    private fun loadDisksAfter(event: FlowEvent) {
        val source = (event as? FlowEvent.Loaded)?.source?.takeIf { it.live } ?: return
        viewModelScope.launch(Dispatchers.IO) { findDisks(source)?.let { on(FlowEvent.DisksLoaded(it)) } }
    }

    private fun findDisks(source: SourceInfo?): List<DiskInfo>? = withPreparation { prep, _ ->
        prep.findDisks(source).fold({ it }, { null })
    }

    /** Both daemons on their own connections; null when either cannot be reached. */
    private fun <T> withPreparation(block: (DiskPreparation, InstallerClient) -> T): T? =
        DaemonConnection.withClient { installer ->
            DaemonConnection.withDisksClient { disks -> block(DiskPreparation(disks, installer), installer) }
        }

    private fun load(client: InstallerClient): FlowEvent = client.info().fold(
        { source -> client.partitions().fold({ FlowEvent.Loaded(source, it, findPatches(client, source), RunningSystem.read(), findAddons(client, source), findLoadersKept(client, source)) }, FlowEvent::LoadFailed) },
        FlowEvent::LoadFailed,
    )

    /** Only an installed system has patches; a daemon without PATCHES shows none. */
    private fun findPatches(client: InstallerClient, source: SourceInfo): List<Patch> =
        source.installed?.let { client.patches().fold({ it }, { emptyList() }) }.orEmpty()

    /** Only an installed system has add-ons; a daemon without ADDONS shows none. */
    private fun findAddons(client: InstallerClient, source: SourceInfo): List<Addon> =
        source.installed?.let { client.addons().fold({ it }, { emptyList() }) }.orEmpty()

    /** Only an installed system keeps loaders; a daemon without LOADERS has none. */
    private fun findLoadersKept(client: InstallerClient, source: SourceInfo): Boolean =
        source.installed != null && client.loadersKept().fold({ it }, { false })

    private fun onProgress(step: InstallStep, percent: Int) =
        on(FlowEvent.Progressed(step, percent))

    /** Runs block with the chosen file open, closing it afterwards. */
    private fun usePackage(
        open: PackageOpener,
        onFailed: (InstallError) -> FlowEvent,
        block: (FileDescriptor) -> FlowEvent,
    ): FlowEvent {
        val file = runCatching(open).getOrNull() ?: return onFailed(InstallError.FILE_UNREADABLE)
        return file.use { block(it.fileDescriptor) }
    }

    /** The person picked an update, patch or add-on file: ask pc-installd what it is. */
    fun readPackage(open: PackageOpener) {
        openPackage = open
        runDaemon(FlowEvent::PackageFailed) { client -> readPackageWith(client, open) }
    }

    private fun readPackageWith(client: InstallerClient, open: PackageOpener): FlowEvent =
        usePackage(open, FlowEvent::PackageFailed) { file ->
            client.packageInfo(file).fold(FlowEvent::PackageRead, FlowEvent::PackageFailed)
        }

    /** Fetches the online update list and keeps what it has for this system. */
    fun checkForUpdates() {
        val running = state.value.running ?: return
        runTask {
            OnlineUpdates.fetchCatalog().fold(
                { FlowEvent.OfferFound(Updates.findOffer(it, running, state.value.patches, state.value.addons)) },
                FlowEvent::OfferFailed,
            )
        }
    }

    /** Downloads (or resumes) an update or patch from the online list, then reads it like a picked file. */
    fun download(entry: CatalogEntry) {
        if (_busy.value) return
        val cancel = DownloadCancel().also { downloadCancel = it }
        on(FlowEvent.DownloadStarted)
        runTask {
            PackageDownload(entry, downloadDir, cancel) { on(FlowEvent.DownloadProgressed(it)) }.run()
                .fold(::readDownloaded, FlowEvent::DownloadFailed)
        }
    }

    /** Stops the download and keeps its partial file; the task then ends with DOWNLOAD_CANCELLED. */
    fun cancelDownload() {
        val cancel = downloadCancel ?: return
        Thread(cancel::cancel).start()
    }

    /** The app is closing: stop the download thread; the next download resumes the file. */
    override fun onCleared() {
        cancelDownload()
    }

    private fun readDownloaded(file: File): FlowEvent {
        val open: PackageOpener = { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
        openPackage = open
        return DaemonConnection.withClient { client -> readPackageWith(client, open) }
            ?: FlowEvent.PackageFailed(InstallError.DAEMON_UNREACHABLE)
    }

    /** Stages the update or applies the patch read by readPackage; locale is the app's language tag. */
    fun applyPackage(locale: String) {
        val open = openPackage ?: return
        if (_busy.value || state.value.packageInfo?.blockedBy() != null) return
        on(FlowEvent.PackageStarted)
        runDaemon(FlowEvent::InstallFailed) { client -> applyWith(client, open, locale) }
    }

    private fun applyWith(client: InstallerClient, open: PackageOpener, locale: String): FlowEvent =
        usePackage(open, FlowEvent::InstallFailed) { file ->
            client.applyPackage(file, locale, ::onProgress).foldWithRoom({ onApplied() }, { error, room -> FlowEvent.InstallFailed(error, room) })
        }

    fun askDropPrevious() = on(FlowEvent.DropPreviousAsked)

    fun cancelDropPrevious() = on(FlowEvent.DropPreviousCancelled)

    /** The update did not fit: deletes the previous system, then stages the same file again. */
    fun dropPreviousAndApply(locale: String) {
        val open = openPackage ?: return
        if (_busy.value || state.value.room?.isFixedByDroppingPrevious != true) return
        on(FlowEvent.DropPreviousStarted)
        runDaemon(FlowEvent::InstallFailed) { client ->
            client.dropPrevious().fold({ applyWith(client, open, locale) }, FlowEvent::InstallFailed)
        }
    }

    /** pc-installd has copied what it needs: the downloaded file is no longer needed. */
    private fun onApplied(): FlowEvent {
        downloadDir.deleteRecursively()
        return FlowEvent.Installed
    }

    fun askReinstallLoaders() = on(FlowEvent.LoadersAsked)

    fun cancelReinstallLoaders() = on(FlowEvent.LoadersCancelled)

    /** Puts the loaders an update left behind on the disk again; the screen stays and shows the result. */
    fun reinstallLoaders() {
        if (_busy.value || !state.value.isConfirmingLoaders) return
        runDaemon(FlowEvent::LoadersFailed) { client ->
            client.reinstallLoaders().fold(FlowEvent::LoadersReinstalled, FlowEvent::LoadersFailed)
        }
    }

    fun askRemovePatch(patch: Patch) = on(FlowEvent.PatchRemoveAsked(patch))

    fun cancelRemovePatch() = on(FlowEvent.PatchRemoveCancelled)

    fun removePatch() {
        val patch = state.value.patchToRemove ?: return
        if (_busy.value) return
        on(FlowEvent.PatchRemoveStarted)
        runDaemon(FlowEvent::InstallFailed) { client ->
            client.removePatch(patch.name).fold({ FlowEvent.Installed }, FlowEvent::InstallFailed)
        }
    }

    fun askRemoveAddon(addon: Addon) = on(FlowEvent.AddonRemoveAsked(addon))

    fun cancelRemoveAddon() = on(FlowEvent.AddonRemoveCancelled)

    fun removeAddon() {
        val addon = state.value.addonToRemove ?: return
        if (_busy.value) return
        on(FlowEvent.AddonRemoveStarted)
        runDaemon(FlowEvent::InstallFailed) { client ->
            client.removeAddon(addon.name).fold({ FlowEvent.Installed }, FlowEvent::InstallFailed)
        }
    }

    fun choosePartition(partition: Partition) = runDaemon(FlowEvent::InspectFailed) { client ->
        client.inspect(partition.name, state.value.folder)
            .fold({ FlowEvent.PartitionChosen(partition, it) }, FlowEvent::InspectFailed)
    }

    fun chooseSystem(form: SystemForm) = on(FlowEvent.SystemChosen(form))

    fun chooseData(form: DataForm) = on(FlowEvent.DataChosen(form))

    fun chooseDataSize(bytes: Long) = on(FlowEvent.DataSizeChosen(bytes))

    fun chooseEncrypt(encrypt: Boolean) = on(FlowEvent.EncryptChosen(encrypt))

    fun review() = runDaemon(FlowEvent::CheckFailed) { client ->
        client.check(state.value.plan()).fold(FlowEvent::Checked, FlowEvent::CheckFailed)
    }

    fun install() {
        if (_busy.value) return
        val plan = state.value.plan()
        on(FlowEvent.InstallStarted)
        runDaemon(FlowEvent::InstallFailed) { client ->
            client.install(withCarry(plan)) { step, percent -> on(FlowEvent.Progressed(step, percent)) }
                .fold({ FlowEvent.Installed }, FlowEvent::InstallFailed)
        }
    }

    /** "Keep the settings from this session": the live session's settings travel with the install request. */
    fun setKeepSettings(keep: Boolean) = on(FlowEvent.KeepSettingsChosen(keep))

    private fun withCarry(plan: InstallPlan): InstallPlan =
        plan.takeIf { it.keepSettings }?.copy(carry = Carry.build(SessionSettings.read(getApplication()))) ?: plan

    fun askFormatDisk(disk: DiskInfo) = on(FlowEvent.FormatDiskAsked(disk))

    fun cancelFormatDisk() = on(FlowEvent.FormatDiskCancelled)

    /** The person confirmed the dialog that names the disk: GPT, a boot partition and the system partition. */
    fun confirmFormatDisk() {
        val disk = state.value.diskToFormat ?: return
        if (_busy.value) return
        val source = state.value.source
        on(FlowEvent.FormatDiskStarted)
        runTask { formatDisk(disk, source) }
    }

    private fun formatDisk(disk: DiskInfo, source: SourceInfo?): FlowEvent =
        withPreparation { prep, installer ->
            prep.formatDisk(disk.name, source) { onProgress(InstallStep.PREPARE, it) }
                .fold({ findFormatted(prep, installer, source) }, FlowEvent::FormatDiskFailed)
        } ?: FlowEvent.FormatDiskFailed(InstallError.DAEMON_UNREACHABLE)

    private fun findFormatted(prep: DiskPreparation, installer: InstallerClient, source: SourceInfo?): FlowEvent =
        installer.partitions().fold(
            { partitions -> FlowEvent.DiskFormatted(partitions, prep.findDisks(source).fold({ it }, { state.value.disks })) },
            FlowEvent::FormatDiskFailed,
        )

    fun askCreateEsp(partition: Partition) = on(FlowEvent.EspAsked(partition))

    fun cancelCreateEsp() = on(FlowEvent.EspCancelled)

    /** The boot partition for the chosen partition's disk, in free space only. */
    fun confirmCreateEsp() {
        val partition = state.value.espFor ?: return
        if (_busy.value) return
        val source = state.value.source
        on(FlowEvent.EspStarted)
        runTask { createEsp(partition, source) }
    }

    private fun createEsp(partition: Partition, source: SourceInfo?): FlowEvent =
        withPreparation { prep, installer ->
            prep.createEsp(partition) { onProgress(InstallStep.PREPARE, it) }
                .fold({ findCreated(prep, installer, source) }, FlowEvent::EspFailed)
        } ?: FlowEvent.EspFailed(InstallError.DAEMON_UNREACHABLE)

    private fun findCreated(prep: DiskPreparation, installer: InstallerClient, source: SourceInfo?): FlowEvent {
        prep.findDisks(source).fold({ on(FlowEvent.DisksLoaded(it)) }, { })
        return installer.partitions().fold(FlowEvent::EspCreated, FlowEvent::EspFailed)
    }

    /** On an installed system: look for a live USB drive with a newer system. */
    fun findUpdate() = runDaemon(FlowEvent::UpdateMissing) { client ->
        client.findUpdate().fold(FlowEvent::UpdateFound, FlowEvent::UpdateMissing)
    }

    /** Queues the live source's key for MokManager on the next start. */
    fun prepareKey() = runDaemon(FlowEvent::KeyFailed) { client ->
        client.enrollKey().fold(FlowEvent::KeyQueued, FlowEvent::KeyFailed)
    }

    fun askUninstall() = on(FlowEvent.UninstallAsked)

    fun cancelUninstall() = on(FlowEvent.UninstallCancelled)

    fun uninstall() {
        if (_busy.value) return
        val partition = state.value.selected!!.name
        val folder = state.value.folder
        on(FlowEvent.UninstallStarted)
        runDaemon(FlowEvent::InstallFailed) { client ->
            client.uninstall(partition, folder) { step, percent -> on(FlowEvent.Progressed(step, percent)) }
                .fold({ FlowEvent.Installed }, FlowEvent::InstallFailed)
        }
    }

    /** The startup menu screen: reads the menus, then each change rereads them to show what they now hold. */
    fun openBootMenu() {
        if (_busy.value) return
        on(FlowEvent.BootMenuOpened)
        runDaemon(FlowEvent::BootMenuFailed, ::loadBootMenu)
    }

    private fun loadBootMenu(client: InstallerClient): FlowEvent =
        client.bootMenu().fold(FlowEvent::BootMenuLoaded, FlowEvent::BootMenuFailed)

    private fun changeBootMenu(change: (InstallerClient) -> DaemonResult<Unit>) =
        runDaemon(FlowEvent::BootMenuFailed) { client -> change(client).fold({ loadBootMenu(client) }, FlowEvent::BootMenuFailed) }

    fun chooseBootDefault(entry: BootEntry) = changeBootMenu { it.setBootDefault(entry.key) }

    fun chooseBootTimeout(seconds: Int) = changeBootMenu { it.setBootTimeout(seconds) }

    fun hideBootEntry(entry: BootEntry, hidden: Boolean) = changeBootMenu { it.hideBootEntry(entry.key, hidden) }

    fun setBootMenuHidden(hidden: Boolean) = changeBootMenu { it.setBootMenuHidden(hidden) }

    fun setBootRemember(remember: Boolean) = changeBootMenu { it.setBootRemember(remember) }

    fun setBootTextSize(size: Int) = changeBootMenu { it.setBootTextSize(size) }

    fun setBootTheme(themed: Boolean) = changeBootMenu { it.setBootTheme(themed) }

    fun setBootOptions(options: String) = changeBootMenu { it.setBootOptions(options) }

    fun setBootEntry(entry: BootEntry, name: String, params: String) =
        changeBootMenu { it.setBootEntry(entry.key, name, params) }

    fun addBootCopy(base: BootEntry, name: String, params: String) =
        changeBootMenu { client -> client.addBootCopy(base.key, name, params).fold({ DaemonResult.Ok(Unit) }, { DaemonResult.Failed(it) }) }

    fun removeBootCopy(entry: BootEntry) = changeBootMenu { it.removeBootCopy(entry.key) }

    fun moveBootEntry(entry: BootEntry, to: Int) = changeBootMenu { it.moveBootEntry(entry.key, to) }

    fun askRemoveInstall(entry: BootEntry) = on(FlowEvent.InstallRemoveAsked(entry))

    fun cancelRemoveInstall() = on(FlowEvent.InstallRemoveCancelled)

    /** The install confirmed in the dialog; its progress lines are not shown, the screen stays busy. */
    fun removeInstall() {
        val entry = state.value.installToRemove ?: return
        if (_busy.value) return
        on(FlowEvent.InstallRemoveCancelled)
        changeBootMenu { it.removeInstall(entry.id) { _, _ -> } }
    }

    fun back() {
        if (_busy.value) return
        on(FlowEvent.Back)
    }
}
