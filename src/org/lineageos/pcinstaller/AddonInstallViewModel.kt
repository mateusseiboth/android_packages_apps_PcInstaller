package org.lineageos.pcinstaller

import android.app.Application
import android.os.ParcelFileDescriptor
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.lineageos.pcinstaller.core.AddonSetup
import org.lineageos.pcinstaller.core.AddonSetupStage
import org.lineageos.pcinstaller.core.AddonSetupState
import org.lineageos.pcinstaller.core.CatalogAddon
import org.lineageos.pcinstaller.core.DaemonResult
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.InstallerClient
import org.lineageos.pcinstaller.core.PackageType
import org.lineageos.pcinstaller.core.fold

/** AddonInstallActivity's work: the list's entry, the download, APPLY_PACKAGE, as System updates > Add-ons does them. */
class AddonInstallViewModel(application: Application) : AndroidViewModel(application) {
    /** The same folder System updates uses for the add-on that goes with an update: one copy, resumed by either. */
    private val downloadDir = File(application.filesDir, "downloads-addon")
    private var cancel: DownloadCancel? = null

    private val _state = MutableStateFlow(AddonSetupState())
    val state: StateFlow<AddonSetupState> = _state.asStateFlow()

    private fun fail(error: InstallError) = _state.update { it.copy(stage = AddonSetupStage.FAILED, error = error) }

    private fun launch(block: () -> Unit) = viewModelScope.launch(Dispatchers.IO) { block() }

    /**
     * Reads the online list for the add-on called name; an edition it is not for, or a build-bound one made for another
     * build, is refused before any download.
     */
    fun load(name: String) {
        if (_state.value.addon != null) return
        launch {
            val running = RunningSystem.read()
            OnlineUpdates.fetchCatalog().fold({ catalog -> AddonSetup.findAddon(catalog, name, running.flavor, running.build) }, { DaemonResult.Failed(it) })
                .fold({ addon -> _state.update { it.copy(stage = AddonSetupStage.READY, addon = addon, error = null) } }, ::fail)
        }
    }

    fun install(locale: String) {
        val addon = _state.value.addon ?: return
        if (_state.value.stage != AddonSetupStage.READY && _state.value.stage != AddonSetupStage.FAILED) return
        val token = DownloadCancel().also { cancel = it }
        _state.update { it.copy(stage = AddonSetupStage.DOWNLOADING, download = null, error = null) }
        launch { download(addon, token).fold({ file -> apply(file, locale) }, ::fail) }
    }

    private fun download(addon: CatalogAddon, token: DownloadCancel): DaemonResult<File> =
        PackageDownload(addon.toEntry(Locale.getDefault().language), downloadDir, token) { p ->
            _state.update { it.copy(download = p, percent = p.percent) }
        }.run()

    private fun apply(file: File, locale: String) {
        _state.update { it.copy(stage = AddonSetupStage.INSTALLING, percent = 0) }
        val result = DaemonConnection.withClient { client -> applyWith(client, file, locale) } ?: DaemonResult.Failed(InstallError.DAEMON_UNREACHABLE)
        result.fold({ onInstalled() }, ::fail)
    }

    private fun applyWith(client: InstallerClient, file: File, locale: String): DaemonResult<Unit> =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            client.packageInfo(pfd.fileDescriptor).fold({ info ->
                if (info.type != PackageType.ADDON) return@fold DaemonResult.Failed(InstallError.BAD_PACKAGE)
                ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { again ->
                    client.applyPackage(again.fileDescriptor, locale, { step, percent ->
                        _state.update { it.copy(step = step, percent = percent) }
                    })
                }
            }, { DaemonResult.Failed(it) })
        }

    private fun onInstalled() {
        downloadDir.deleteRecursively()
        _state.update { it.copy(stage = AddonSetupStage.DONE, percent = 100) }
    }

    /** Stops the download; its partial file stays for the next try. Closes a socket, so off the main thread. */
    fun cancelDownload() {
        val token = cancel ?: return
        Thread(token::cancel).start()
    }

    override fun onCleared() = cancelDownload()
}
