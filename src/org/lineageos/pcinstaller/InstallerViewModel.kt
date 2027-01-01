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
import java.util.Locale
import org.lineageos.pcinstaller.core.AddonSetup
import org.lineageos.pcinstaller.core.CatalogAddon
import org.lineageos.pcinstaller.core.BootEntry
import org.lineageos.pcinstaller.core.Carry
import org.lineageos.pcinstaller.core.CatalogEntry
import org.lineageos.pcinstaller.core.DaemonResult
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.DeveloperDialog
import org.lineageos.pcinstaller.core.DeveloperKeys
import org.lineageos.pcinstaller.core.DeveloperMode
import org.lineageos.pcinstaller.core.DeveloperResult
import org.lineageos.pcinstaller.core.DiskInfo
import org.lineageos.pcinstaller.core.DiskPreparation
import org.lineageos.pcinstaller.core.FreeGap
import org.lineageos.pcinstaller.core.FlowEvent
import org.lineageos.pcinstaller.core.FlowState
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.InstallerClient
import org.lineageos.pcinstaller.core.InstallerFlow
import org.lineageos.pcinstaller.core.InstallPlan
import org.lineageos.pcinstaller.core.InstallStep
import org.lineageos.pcinstaller.core.Partition
import org.lineageos.pcinstaller.core.Addon
import org.lineageos.pcinstaller.core.PackageInfo
import org.lineageos.pcinstaller.core.PackageType
import org.lineageos.pcinstaller.core.Patch
import org.lineageos.pcinstaller.core.SourceInfo
import org.lineageos.pcinstaller.core.ShrinkOffer
import org.lineageos.pcinstaller.core.SpaceOffer
import org.lineageos.pcinstaller.core.SystemForm
import org.lineageos.pcinstaller.core.Updates
import org.lineageos.pcinstaller.core.fold
import org.lineageos.pcinstaller.core.foldWithRoom

/** A public key file is a few KiB at most; anything larger is not one. */
private const val KEY_FILE_MAX = 16 * 1024

private val DEVELOPER_OFF_RESULTS = mapOf(true to DeveloperResult.OFF_RESTART, false to DeveloperResult.OFF)

/** Opens the update, patch or add-on file the person chose; each command gets a fresh descriptor at offset 0. */
typealias PackageOpener = () -> ParcelFileDescriptor?

/** Runs the daemon calls off the main thread and feeds their results to InstallerFlow. */
class InstallerViewModel(application: Application) : AndroidViewModel(application) {
    private var openPackage: PackageOpener? = null

    /** Holds the one file downloaded from the online list, until it is applied or another download starts. */
    private val downloadDir = File(application.filesDir, "downloads")
    /**
     * The add-ons downloaded to go in with an update (Offer.companions), one folder each, named after the add-on; in the
     * live session, the Google apps add-on downloaded for the install.
     */
    private val companionDir = File(application.filesDir, "downloads-addon")
    private var companionFiles: List<File> = emptyList()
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
        { source -> client.partitions().fold({ FlowEvent.Loaded(source, it, findPatches(client, source), RunningSystem.read(), findAddons(client, source), findLoadersKept(client, source), findDeveloperMode(client, source), findPreviousBytes(client, source)) }, FlowEvent::LoadFailed) },
        FlowEvent::LoadFailed,
    )

    /** Only an installed system has patches; a daemon without PATCHES shows none. */
    private fun findPatches(client: InstallerClient, source: SourceInfo): List<Patch> =
        source.installed?.let { client.patches().fold({ it }, { emptyList() }) }.orEmpty()

    /** Only an installed system has add-ons; a daemon without ADDONS shows none. */
    private fun findAddons(client: InstallerClient, source: SourceInfo): List<Addon> =
        source.installed?.let { client.addons().fold({ it }, { emptyList() }) }.orEmpty()

    /** Only an installed system has developer mode; a daemon without DEVELOPER_MODE hides the card. */
    private fun findDeveloperMode(client: InstallerClient, source: SourceInfo): DeveloperMode? =
        source.installed?.let { client.developerMode().fold({ it }, { null }) }

    /** Only an installed system has previous systems; a daemon without PREVIOUS shows none. */
    private fun findPreviousBytes(client: InstallerClient, source: SourceInfo): Long =
        source.installed?.let { client.previousBytes().fold({ it }, { 0L }) } ?: 0L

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
        companionFiles = emptyList()
        runDaemon(FlowEvent::PackageFailed) { client -> readPackageWith(client, open) }
    }

    /** companions: the names of the add-ons downloaded to go in with this update. */
    private fun readPackageWith(client: InstallerClient, open: PackageOpener, companions: List<String> = emptyList()): FlowEvent =
        usePackage(open, FlowEvent::PackageFailed) { file ->
            client.packageInfo(file).fold({ info -> loadChangelogFor(info); FlowEvent.PackageRead(info.copy(companions = companions)) }, FlowEvent::PackageFailed)
        }

    /** Fetches the online update list and keeps what it has for this system. */
    fun checkForUpdates() {
        val running = state.value.running ?: return
        runTask {
            OnlineUpdates.fetchCatalog().fold(
                { loadChangelog(); FlowEvent.OfferFound(Updates.findOffer(it, running, state.value.patches, state.value.addons)) },
                FlowEvent::OfferFailed,
            )
        }
    }

    /** "What's new" is a bonus next to an update: read once on its own thread, and a failure only leaves it out. */
    private fun loadChangelog() {
        if (state.value.changelog.isNotEmpty()) return
        viewModelScope.launch(Dispatchers.IO) { on(FlowEvent.ChangelogRead(OnlineUpdates.fetchChangelog())) }
    }

    private fun loadChangelogFor(info: PackageInfo) = info.takeIf { it.type == PackageType.UPDATE }?.let { loadChangelog() }

    /**
     * Downloads (or resumes) an update or patch from the online list, then reads it like a picked file. The offered
     * update also brings its add-ons (Offer.companions: google-apps for the Google apps edition, and the installed
     * add-ons the list has newer): all are downloaded before anything is applied, so a failed add-on download leaves
     * the system as it is.
     */
    fun download(entry: CatalogEntry) {
        if (_busy.value) return
        val companions = state.value.offer?.takeIf { it.update == entry }?.companions.orEmpty()
        val cancel = DownloadCancel().also { downloadCancel = it }
        on(FlowEvent.DownloadStarted)
        runTask { downloadWith(entry, companions, cancel) }
    }

    private fun downloadWith(entry: CatalogEntry, companions: List<CatalogAddon>, cancel: DownloadCancel): FlowEvent {
        companionFiles = emptyList()
        keepCompanionDirs(companions)
        val missing = PackageDownload.findMissingBytes(entry, downloadDir) +
            companions.sumOf { PackageDownload.findMissingBytes(it.toEntry(Locale.getDefault().language), findCompanionDir(it)) }
        if (companions.isNotEmpty() && missing > downloadDir.parentFile!!.usableSpace) return FlowEvent.DownloadFailed(InstallError.DOWNLOAD_NO_ROOM)
        return PackageDownload(entry, downloadDir, cancel) { on(FlowEvent.DownloadProgressed(it)) }.run()
            .fold({ file -> downloadCompanions(file, companions, cancel) }, FlowEvent::DownloadFailed)
    }

    /** PackageDownload keeps one file per folder: each add-on gets its own. */
    private fun findCompanionDir(addon: CatalogAddon) = File(companionDir, addon.name)

    /** Partial downloads of these add-ons stay for a resume; anything else in the folder goes. */
    private fun keepCompanionDirs(companions: List<CatalogAddon>) {
        val names = companions.map { it.name }.toSet()
        companionDir.listFiles()?.filter { it.name !in names }?.forEach { it.deleteRecursively() }
    }

    /** One add-on after the other; done holds the files of those already downloaded, and the first failure stops. */
    private fun downloadCompanions(update: File, companions: List<CatalogAddon>, cancel: DownloadCancel, done: List<File> = emptyList()): FlowEvent {
        val next = companions.getOrNull(done.size) ?: return onCompanionsDownloaded(update, companions, done)
        return PackageDownload(next.toEntry(Locale.getDefault().language), findCompanionDir(next), cancel) { on(FlowEvent.DownloadProgressed(it)) }.run()
            .fold({ file -> downloadCompanions(update, companions, cancel, done + file) }, FlowEvent::DownloadFailed)
    }

    private fun onCompanionsDownloaded(update: File, companions: List<CatalogAddon>, files: List<File>): FlowEvent {
        companionFiles = files
        return readDownloaded(update, companions.map { it.name })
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

    private fun readDownloaded(file: File, companions: List<String> = emptyList()): FlowEvent {
        val open: PackageOpener = { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
        openPackage = open
        return DaemonConnection.withClient { client -> readPackageWith(client, open, companions) }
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
            useCompanions { addons ->
                client.applyPackage(file, locale, ::onProgress, addons)
                    .foldWithRoom({ onApplied() }, { error, room -> FlowEvent.InstallFailed(error, room) })
            }
        }

    /**
     * The add-ons that go in with the update read last, open for the same APPLY_PACKAGE, in the offer's order; none when
     * it brings none. One that cannot be opened stops the apply: the update never goes without them.
     */
    private fun useCompanions(block: (List<FileDescriptor>) -> FlowEvent): FlowEvent {
        val wanted = state.value.packageInfo?.companions.orEmpty()
        if (wanted.isEmpty()) return block(emptyList())
        val opened = companionFiles.mapNotNull { runCatching { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull() }
        return try {
            opened.takeIf { it.size == wanted.size }?.let { files -> block(files.map { it.fileDescriptor }) }
                ?: FlowEvent.InstallFailed(InstallError.FILE_UNREADABLE)
        } finally {
            opened.forEach { it.close() }
        }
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
        companionDir.deleteRecursively()
        companionFiles = emptyList()
        return FlowEvent.Installed
    }

    fun askCleanPrevious() = on(FlowEvent.PreviousCleanAsked)

    fun cancelCleanPrevious() = on(FlowEvent.PreviousCleanCancelled)

    /** System updates > Free up space: deletes the previous systems; the screen stays and shows what was freed. */
    fun cleanPrevious() {
        if (_busy.value || !state.value.isConfirmingPreviousClean) return
        runDaemon(FlowEvent::PreviousCleanFailed) { client ->
            client.dropPrevious().fold(FlowEvent::PreviousCleaned, FlowEvent::PreviousCleanFailed)
        }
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

    fun askDeveloperOn() = on(FlowEvent.DeveloperOnAsked)

    fun askDeveloperOff() = on(FlowEvent.DeveloperOffAsked)

    fun closeDeveloperDialog() = on(FlowEvent.DeveloperDialogClosed)

    /** The person confirmed the warning and picked their public key: developer mode turns on with it. */
    fun setDeveloperKey(open: PackageOpener) = runDaemon(FlowEvent::DeveloperModeFailed) { client ->
        val der = readKeyFile(open) ?: return@runDaemon FlowEvent.DeveloperModeFailed(InstallError.BAD_KEY)
        withPipe(der) { key ->
            client.setDeveloperKey(key).fold({ FlowEvent.DeveloperModeChanged(it, DeveloperResult.ON) }, FlowEvent::DeveloperModeFailed)
        }
    }

    /** Turns developer mode off: the key goes, and with it every test patch it signed. */
    fun turnOffDeveloperMode() {
        if (state.value.developerDialog != DeveloperDialog.TURN_OFF) return
        runDaemon(FlowEvent::DeveloperModeFailed) { client ->
            client.removeDeveloperKey().fold(
                { isRestartNeeded -> FlowEvent.DeveloperModeChanged(DeveloperMode.OFF, DEVELOPER_OFF_RESULTS.getValue(isRestartNeeded)) },
                FlowEvent::DeveloperModeFailed,
            )
        }
    }

    private fun readKeyFile(open: PackageOpener): ByteArray? = runCatching {
        open()?.let { file -> ParcelFileDescriptor.AutoCloseInputStream(file).use { it.readNBytes(KEY_FILE_MAX + 1) } }
    }.getOrNull()?.let(DeveloperKeys::toDer)

    /** The key goes to pc-installd through a pipe: the DER is a few hundred bytes, far below the pipe's buffer. */
    private fun withPipe(data: ByteArray, block: (FileDescriptor) -> FlowEvent): FlowEvent {
        val (read, write) = runCatching { ParcelFileDescriptor.createPipe() }.getOrNull()
            ?: return FlowEvent.DeveloperModeFailed(InstallError.IO)
        runCatching { ParcelFileDescriptor.AutoCloseOutputStream(write).use { it.write(data) } }
        return read.use { block(it.fileDescriptor) }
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

    /**
     * With the Google apps chosen and not on the USB drive, the online list must have them for this system first. The
     * last error goes first, so the same error pressed twice is shown and read out again (ErrorNote).
     */
    fun review() {
        if (_busy.value) return
        on(FlowEvent.ReviewStarted)
        runDaemon(FlowEvent::CheckFailed) { client ->
            findGoogleApps().fold({ client.check(state.value.plan()).fold(FlowEvent::Checked, FlowEvent::CheckFailed) }, FlowEvent::CheckFailed)
        }
    }

    private fun findGoogleApps(): DaemonResult<Unit> {
        val s = state.value
        if (!s.wantsGoogleApps() || s.hasGoogleAppsOnStick() || s.googleAppsAddon != null) return DaemonResult.Ok(Unit)
        return OnlineUpdates.fetchCatalog()
            .fold({ AddonSetup.findGoogleAppsFor(it, RunningSystem.read().build) }, { DaemonResult.Failed(InstallError.GOOGLE_APPS_OFFLINE) })
            .fold({ addon -> on(FlowEvent.GoogleAppsFound(addon)); DaemonResult.Ok(Unit) }, { DaemonResult.Failed(it) })
    }

    /** The Google apps to download go first (the install starts once they are checked); otherwise the install starts now. */
    fun install() {
        if (_busy.value) return
        val download = state.value.findGoogleAppsDownload()
        if (download != null) return downloadGoogleApps(download)
        runTask { installNow(null) }
    }

    fun chooseGoogleApps(include: Boolean) = on(FlowEvent.GoogleAppsChosen(include))

    /** "Install without them": the download failed and the person goes on without the Google apps. */
    fun installWithoutGoogleApps() {
        if (_busy.value) return
        on(FlowEvent.GoogleAppsSkipped)
        install()
    }

    fun closeGoogleAppsDialog() = on(FlowEvent.GoogleAppsDialogClosed)

    /** Like System updates downloads an add-on: resumed, size and sha256 checked; Cancel keeps the part for this session. */
    private fun downloadGoogleApps(addon: CatalogAddon) {
        val cancel = DownloadCancel().also { downloadCancel = it }
        on(FlowEvent.GoogleAppsDownloadStarted)
        runTask {
            PackageDownload(addon.toEntry(Locale.getDefault().language), companionDir, cancel) { on(FlowEvent.DownloadProgressed(it)) }.run()
                .fold({ file -> installNow(file) }, FlowEvent::GoogleAppsDownloadFailed)
        }
    }

    /** On the task's thread. addonFile: the downloaded Google apps; null for none, or for the copy on the USB drive. */
    private fun installNow(addonFile: File?): FlowEvent {
        val plan = withCarry(state.value.plan())
        on(FlowEvent.InstallStarted)
        return DaemonConnection.withClient { client -> installWith(client, plan, addonFile) }
            ?: FlowEvent.InstallFailed(InstallError.DAEMON_UNREACHABLE)
    }

    private fun installWith(client: InstallerClient, plan: InstallPlan, addonFile: File?): FlowEvent {
        val onStep = { step: InstallStep, percent: Int -> on(FlowEvent.Progressed(step, percent)) }
        if (plan.addon.isEmpty()) return client.install(plan, onStep).fold({ FlowEvent.Installed }, FlowEvent::InstallFailed)
        val file = addonFile?.let { runCatching { ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }.getOrNull() }
        if (addonFile != null && file == null) return FlowEvent.InstallFailed(InstallError.FILE_UNREADABLE)
        return file.use { client.installWithAddon(plan, it?.fileDescriptor, onStep) }
            .fold({ result -> onAddonInstalled(result) }, FlowEvent::InstallFailed)
    }

    /** The add-on is in the new install (or was left out): its download, in RAM on the live session, goes. */
    private fun onAddonInstalled(result: String): FlowEvent {
        companionDir.deleteRecursively()
        return FlowEvent.InstalledWithAddon(result)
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

    /** The person clicked free space of a disk: the confirmation names the disk and the size. */
    fun askUseSpace(disk: DiskInfo, gap: FreeGap) = on(FlowEvent.SpaceAsked(disk, gap))

    fun cancelUseSpace() = on(FlowEvent.SpaceCancelled)

    /** A partition for LineageOS in that space (a boot partition first when needed), then it is chosen. */
    fun confirmUseSpace() {
        val offer = state.value.spaceToUse ?: return
        if (_busy.value) return
        val source = state.value.source
        on(FlowEvent.SpaceStarted)
        runTask { createPartitionIn(offer, source) }
    }

    private fun createPartitionIn(offer: SpaceOffer, source: SourceInfo?): FlowEvent =
        withPreparation { prep, installer ->
            prep.createSystemPartition(offer, source) { onProgress(InstallStep.PREPARE, it) }
                .fold({ name -> chooseCreated(prep, installer, source, name) }, FlowEvent::SpaceFailed)
        } ?: FlowEvent.SpaceFailed(InstallError.DAEMON_UNREACHABLE)

    /** Back on the list with the new partition, then straight to its options, as if the person had picked it. */
    private fun chooseCreated(prep: DiskPreparation, installer: InstallerClient, source: SourceInfo?, name: String): FlowEvent =
        installer.partitions().fold({ partitions ->
            on(FlowEvent.SpaceCreated(partitions, prep.findDisks(source).fold({ it }, { state.value.disks })))
            val partition = partitions.firstOrNull { it.name == name } ?: return@fold FlowEvent.InspectFailed(InstallError.UNKNOWN_PARTITION)
            installer.inspect(partition.name, state.value.folder).fold({ FlowEvent.PartitionChosen(partition, it) }, FlowEvent::InspectFailed)
        }, FlowEvent::SpaceFailed)

    /**
     * "Resize..." on a partition (#574): pc-disksd measures how far it can shrink (ntfsresize reads the whole volume,
     * which can take a while), then the dialog opens.
     */
    fun askShrink(disk: DiskInfo, partition: Partition) {
        val source = state.value.source
        runTask { readShrink(disk, partition, source) }
    }

    private fun readShrink(disk: DiskInfo, partition: Partition, source: SourceInfo?): FlowEvent =
        withPreparation { prep, _ ->
            prep.readShrinkLimits(partition, source).fold({ FlowEvent.ShrinkReady(disk, partition, it) }, FlowEvent::ShrinkFailed)
        } ?: FlowEvent.ShrinkFailed(InstallError.DAEMON_UNREACHABLE)

    fun chooseShrinkSize(bytes: Long) = on(FlowEvent.ShrinkSizeChosen(bytes))

    fun cancelShrink() = on(FlowEvent.ShrinkCancelled)

    /** The person confirmed the size: the file system, then the partition; the freed space then shows under the disk. */
    fun confirmShrink() {
        val offer = state.value.shrink ?: return
        if (_busy.value) return
        val source = state.value.source
        on(FlowEvent.ShrinkStarted)
        runTask { shrinkPartition(offer, source) }
    }

    private fun shrinkPartition(offer: ShrinkOffer, source: SourceInfo?): FlowEvent =
        withPreparation { prep, installer ->
            prep.shrinkPartition(offer, source) { onProgress(InstallStep.PREPARE, it) }
                .fold({ findShrunk(prep, installer, source) }, FlowEvent::ShrinkFailed)
        } ?: FlowEvent.ShrinkFailed(InstallError.DAEMON_UNREACHABLE)

    private fun findShrunk(prep: DiskPreparation, installer: InstallerClient, source: SourceInfo?): FlowEvent =
        installer.partitions().fold(
            { partitions -> FlowEvent.ShrinkDone(partitions, prep.findDisks(source).fold({ it }, { state.value.disks })) },
            FlowEvent::ShrinkFailed,
        )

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

    /** "Restart to": GRUB starts the entry at the next start only (pc-installd's SET_NEXT_BOOT), then the restart. */
    fun restartTo(entry: BootEntry, reboot: () -> Unit) = runDaemon(FlowEvent::BootMenuFailed) { client ->
        client.setNextBoot(entry.key).fold({ reboot(); loadBootMenu(client) }, FlowEvent::BootMenuFailed)
    }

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
