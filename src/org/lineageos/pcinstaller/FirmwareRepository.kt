package org.lineageos.pcinstaller

import android.os.ParcelFileDescriptor
import android.os.ServiceManager
import android.os.ServiceSpecificException
import android.os.SystemClock
import android.os.SystemProperties
import android.util.Log
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import org.freedesktop.fwupd.FwupdDevice
import org.freedesktop.fwupd.FwupdInstallRequest
import org.freedesktop.fwupd.FwupdMetadata
import org.freedesktop.fwupd.FwupdProperties
import org.freedesktop.fwupd.FwupdRelease
import org.freedesktop.fwupd.FwupdRequest
import org.freedesktop.fwupd.IFwupd
import org.freedesktop.fwupd.IFwupdEventListener
import org.lineageos.pcinstaller.core.FirmwareCheck
import org.lineageos.pcinstaller.core.FirmwareDevice
import org.lineageos.pcinstaller.core.FirmwareFlags
import org.lineageos.pcinstaller.core.FirmwareHistory
import org.lineageos.pcinstaller.core.FirmwareHistoryEntry
import org.lineageos.pcinstaller.core.FirmwareList
import org.lineageos.pcinstaller.core.FirmwareRefresh
import org.lineageos.pcinstaller.core.FirmwareRelease

/**
 * System updates > Firmware (README, "Firmware updates"): upstream fwupd's binder daemon on vendor
 * (org.freedesktop.fwupd.IFwupd/default, device/pc/pc_x86_64/firmware). The switch is persist.sys.pc.firmware:
 * pc-installd.rc mounts the ESP and starts the daemon while it is 1. The daemon downloads nothing: this app fetches the
 * LVFS metadata and each update's cabinet file and hands fwupd the files, which checks their signature. Every call
 * blocks; run them off the main thread.
 */
object FirmwareRepository {
    private const val TAG = "PcFirmware"
    private const val SERVICE = "org.freedesktop.fwupd.IFwupd/default"
    private const val SWITCH = "persist.sys.pc.firmware"
    /** In the image only when the build had out/pc-fwupd (device.mk). */
    private const val DAEMON = "/vendor/bin/fwupd-binder"
    private const val LVFS = "lvfs"
    /** The daemon reads every device when it starts: a few seconds on a large PC. */
    private const val WAIT_MS = 20_000L
    private const val WAIT_STEP_MS = 250L
    private const val METADATA_MAX = 64L * 1024 * 1024
    private const val CABINET_MAX = 512L * 1024 * 1024
    private const val BUFFER = 1 shl 16
    private val SWITCH_VALUES = mapOf(true to "1", false to "0")

    fun isAvailable(): Boolean = File(DAEMON).exists()

    fun isOn(): Boolean = SystemProperties.getBoolean(SWITCH, false)

    fun setOn(on: Boolean) = SystemProperties.set(SWITCH, SWITCH_VALUES.getValue(on))

    /** The daemon, waited for while it starts after the switch went on; null when it does not come. */
    fun connect(): IFwupd? {
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            ServiceManager.checkService(SERVICE)?.let { return IFwupd.Stub.asInterface(it) }
            SystemClock.sleep(WAIT_STEP_MS)
        }
        return null
    }

    /** Progress of an update and the devices' requests (replug it, press a button) come through here. */
    fun listen(fwupd: IFwupd, listener: FirmwareListener) = runCatching { fwupd.addEventListener(listener) }.isSuccess

    /** The devices fwupd can update, each with the updates the metadata has for it. */
    fun findDevices(fwupd: IFwupd): List<FirmwareDevice> {
        val bases = findFirmwareBases(fwupd)
        val devices = fwupd.devices.filter { FirmwareFlags.has(it.flags, FirmwareFlags.UPDATABLE) }
        return FirmwareList.sort(devices.map { it.toModel(fwupd, bases) })
    }

    /** What was installed before and how it went (a UEFI update shows its result after the restart). */
    fun findHistory(fwupd: IFwupd): List<FirmwareHistoryEntry> = runCatching {
        fwupd.history.map { device ->
            FirmwareHistoryEntry(device.name.orEmpty(), device.releases?.firstOrNull()?.version ?: device.version.orEmpty(),
                FirmwareHistory.resultOf(device.updateState))
        }
    }.getOrDefault(emptyList())

    /**
     * The LVFS metadata: the .jcat signature, then firmware.xml.xz from the "lvfs" remote's addresses, downloaded into
     * dir and handed to fwupd, which checks the signature before it uses them. A signature fwupd already has means the
     * metadata did not change (fwupd refuses metadata that is not newer). Every failure is logged with its reason.
     */
    fun refresh(fwupd: IFwupd, dir: File): FirmwareCheck {
        val remote = fwupd.remotes.firstOrNull { it.id == LVFS } ?: return rejected("no $LVFS remote")
        val dataUrl = remote.metadataUri ?: return rejected("$LVFS has no metadata address")
        val signatureUrl = remote.metadataUriSig ?: return rejected("$LVFS has no signature address")
        dir.mkdirs()
        val data = File(dir, "metadata")
        val signature = File(dir, "metadata.jcat")
        if (!download(signatureUrl, signature, METADATA_MAX)) return FirmwareCheck.DOWNLOAD_FAILED
        if (FirmwareRefresh.isCurrent(signature.readBytes(), remote.checksumSig)) return FirmwareCheck.CURRENT
        if (!download(dataUrl, data, METADATA_MAX)) return FirmwareCheck.DOWNLOAD_FAILED
        return try {
            updateMetadata(fwupd, remote.id, data, signature)
            FirmwareCheck.UPDATED
        } catch (e: ServiceSpecificException) {
            Log.w(TAG, "fwupd refused the $LVFS metadata (error ${e.errorCode}): ${e.message}")
            FirmwareRefresh.checkOf(e.errorCode)
        }
    }

    private fun rejected(reason: String): FirmwareCheck {
        Log.w(TAG, "check for updates: $reason")
        return FirmwareCheck.REJECTED
    }

    /** One update, after the person confirmed it: its cabinet file downloaded into dir, then installed by fwupd. */
    fun install(fwupd: IFwupd, device: FirmwareDevice, dir: File): InstallStep {
        val release = device.newest ?: return InstallStep.INSTALL_FAILED
        dir.mkdirs()
        val cabinet = File(dir, "firmware.cab")
        if (!download(release.location, cabinet, CABINET_MAX)) return InstallStep.DOWNLOAD_FAILED
        val isInstalled = runCatching { installFile(fwupd, device.id, cabinet) }
            .onFailure { Log.w(TAG, "fwupd refused the update of ${device.name}", it) }.isSuccess
        cabinet.delete()
        return InstallStep.DONE.takeIf { isInstalled } ?: InstallStep.INSTALL_FAILED
    }

    /** Where an install stopped. */
    enum class InstallStep { DONE, DOWNLOAD_FAILED, INSTALL_FAILED }

    private fun installFile(fwupd: IFwupd, deviceId: String, cabinet: File) {
        ParcelFileDescriptor.open(cabinet, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            fwupd.install(FwupdInstallRequest().apply {
                id = deviceId
                firmwareFd = fd
                flags = 0L
                filenameHint = cabinet.name
            })
        }
    }

    private fun updateMetadata(fwupd: IFwupd, remoteId: String, data: File, signature: File) {
        ParcelFileDescriptor.open(data, ParcelFileDescriptor.MODE_READ_ONLY).use { dataFd ->
            ParcelFileDescriptor.open(signature, ParcelFileDescriptor.MODE_READ_ONLY).use { signatureFd ->
                fwupd.updateMetadata(FwupdMetadata().apply {
                    this.remoteId = remoteId
                    this.dataFd = dataFd
                    this.signatureFd = signatureFd
                })
            }
        }
    }

    /** Remote id to the address its relative firmware locations start from. */
    private fun findFirmwareBases(fwupd: IFwupd): Map<String, String> = runCatching {
        fwupd.remotes.associate { it.id to it.firmwareBaseUri.orEmpty() }
    }.getOrDefault(emptyMap())

    private fun FwupdDevice.toModel(fwupd: IFwupd, bases: Map<String, String>) = FirmwareDevice(
        id = id,
        name = name.orEmpty(),
        vendor = vendor.orEmpty(),
        version = version.orEmpty(),
        flags = flags,
        // No update for a device is an error from fwupd ("nothing to do"): an empty list here.
        updates = runCatching { fwupd.getUpdates(id).map { it.toModel(bases) } }.getOrDefault(emptyList()),
    )

    private fun FwupdRelease.toModel(bases: Map<String, String>) = FirmwareRelease(
        version = version.orEmpty(),
        summary = summary.orEmpty(),
        notes = FirmwareList.plainNotes(description.orEmpty()),
        sizeBytes = size,
        urgency = urgency,
        location = resolveLocation(locations?.firstOrNull().orEmpty(), bases[remoteId].orEmpty()),
    )

    /** LVFS lists full https addresses; a relative one starts from its remote's FirmwareBaseURI. */
    private fun resolveLocation(location: String, base: String): String =
        location.takeIf { it.startsWith("https://") } ?: "${base.trimEnd('/')}/${location.trimStart('/')}"

    /** https only (OnlineUpdates.openConnection); a file over max is refused. */
    private fun download(url: String, file: File, max: Long): Boolean = runCatching {
        val connection = OnlineUpdates.openConnection(url)
        try {
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("HTTP ${connection.responseCode}")
            connection.inputStream.use { input -> file.outputStream().use { output -> copyAtMost(input, output, max) } }
        } finally {
            connection.disconnect()
        }
    }.onFailure {
        Log.w(TAG, "download of $url failed", it)
        file.delete()
    }.isSuccess

    private fun copyAtMost(input: InputStream, output: OutputStream, max: Long) {
        val buffer = ByteArray(BUFFER)
        var total = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return
            total += n
            if (total > max) throw IOException("larger than $max bytes")
            output.write(buffer, 0, n)
        }
    }
}

/**
 * fwupd's events: a device's progress while it is updated, and what it asks the person to do. fwupd keeps the
 * listener until this process ends; the callbacks come on a binder thread.
 */
class FirmwareListener(
    private val onProgress: (Int) -> Unit,
    private val onRequest: (String) -> Unit,
) : IFwupdEventListener.Stub() {
    override fun onChanged() = Unit

    override fun onDeviceAdded(device: FwupdDevice?) = Unit

    override fun onDeviceRemoved(device: FwupdDevice?) = Unit

    override fun onDeviceChanged(device: FwupdDevice?) {
        device?.let { onProgress(it.percentage) }
    }

    override fun onDeviceRequest(request: FwupdRequest?) {
        request?.message?.takeIf { it.isNotBlank() }?.let(onRequest)
    }

    override fun onPropertiesChanged(properties: FwupdProperties?) = Unit

    // Stable AIDL: the Java stub leaves these to the implementation.
    override fun getInterfaceVersion(): Int = IFwupdEventListener.VERSION

    override fun getInterfaceHash(): String = IFwupdEventListener.HASH
}
