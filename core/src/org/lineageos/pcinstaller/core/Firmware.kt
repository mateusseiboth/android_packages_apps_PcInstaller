package org.lineageos.pcinstaller.core

import java.security.MessageDigest

/*
 * System updates > Firmware (README, "Firmware updates"): what the page knows about fwupd's devices and updates,
 * the order it shows them in, the battery check before an update and what each result means. Plain Kotlin, no
 * Android types; FirmwareRepository fills it from fwupd's binder interface.
 */

/** fwupd's device flags the page reads (libfwupd/fwupd-device.rs). */
object FirmwareFlags {
    const val INTERNAL = 1L shl 0
    const val UPDATABLE = 1L shl 1
    const val REQUIRE_AC = 1L shl 3
    const val NEEDS_REBOOT = 1L shl 8
    const val NEEDS_SHUTDOWN = 1L shl 17
    const val USABLE_DURING_UPDATE = 1L shl 29

    fun has(flags: Long, flag: Long): Boolean = (flags and flag) != 0L
}

/** What the confirmation says happens after an update, from the device's flags. */
enum class FirmwareAfter { RESTART, SHUTDOWN, KEEP_USING, WAIT, KEEP_CONNECTED }

data class FirmwareRelease(
    val version: String,
    val summary: String,
    /** The release notes as plain lines (fwupd sends AppStream markup; see FirmwareList.plainNotes). */
    val notes: String,
    val sizeBytes: Long,
    /** fwupd's urgency: 0 unknown, 1 low, 2 medium, 3 high, 4 critical. */
    val urgency: Int,
    /** The cabinet file's https address; System updates downloads it and hands fwupd the file. */
    val location: String,
)

data class FirmwareDevice(
    val id: String,
    val name: String,
    val vendor: String,
    val version: String,
    val flags: Long,
    /** Newest first, as fwupd lists them. */
    val updates: List<FirmwareRelease>,
) {
    val newest: FirmwareRelease? get() = updates.firstOrNull()

    val afterUpdate: FirmwareAfter
        get() = AFTER_UPDATE.firstOrNull { (flag, _) -> FirmwareFlags.has(flags, flag) }?.second
            ?: FirmwareAfter.KEEP_CONNECTED

    /** The computer's own firmware and devices that say so are updated on the charger only. */
    val needsCharger: Boolean get() = CHARGER_FLAGS.any { FirmwareFlags.has(flags, it) }

    private companion object {
        val AFTER_UPDATE = listOf(
            FirmwareFlags.NEEDS_REBOOT to FirmwareAfter.RESTART,
            FirmwareFlags.NEEDS_SHUTDOWN to FirmwareAfter.SHUTDOWN,
            FirmwareFlags.USABLE_DURING_UPDATE to FirmwareAfter.KEEP_USING,
            FirmwareFlags.INTERNAL to FirmwareAfter.WAIT,
        )
        val CHARGER_FLAGS = listOf(FirmwareFlags.REQUIRE_AC, FirmwareFlags.NEEDS_REBOOT, FirmwareFlags.NEEDS_SHUTDOWN)
    }
}

/** fwupd's update states (libfwupd/fwupd-enums.rs FwupdUpdateState), as the history shows them. */
enum class FirmwareResult { SUCCESS, FAILED, PENDING, UNKNOWN }

data class FirmwareHistoryEntry(val name: String, val version: String, val result: FirmwareResult)

object FirmwareHistory {
    private val RESULTS = mapOf(
        1 to FirmwareResult.PENDING,
        2 to FirmwareResult.SUCCESS,
        3 to FirmwareResult.FAILED,
        4 to FirmwareResult.PENDING,
        5 to FirmwareResult.FAILED,
    )

    fun resultOf(updateState: Int): FirmwareResult = RESULTS[updateState] ?: FirmwareResult.UNKNOWN
}

object FirmwareList {
    /** Devices with an update first (the most urgent first), then the others by name. */
    fun sort(devices: List<FirmwareDevice>): List<FirmwareDevice> = devices.sortedWith(ORDER)

    private val ORDER = compareBy<FirmwareDevice>({ it.newest == null }, { -(it.newest?.urgency ?: 0) }, { it.name.lowercase() })

    /** AppStream description to plain text: each paragraph and list item on its own line, items with a bullet. */
    fun plainNotes(markup: String): String =
        markup.replace(LINE_ENDS, "\n").replace(ITEM_STARTS, "• ").replace(TAGS, "")
            .lines().map(String::trim).filter(String::isNotEmpty).joinToString("\n")

    private val LINE_ENDS = Regex("</p>|</li>|<br\\s*/?>")
    private val ITEM_STARTS = Regex("<li>")
    private val TAGS = Regex("<[^>]+>")
}

/** Why an update cannot start now. */
enum class FirmwarePowerProblem { CHARGER_NEEDED, BATTERY_LOW }

data class PowerState(val hasBattery: Boolean, val isPlugged: Boolean, val percent: Int)

object FirmwarePower {
    /** Below this, an update on battery waits for the charger (fwupd's own floor is lower). */
    const val MIN_PERCENT = 30

    private val RULES = listOf(
        { device: FirmwareDevice, _: PowerState -> device.needsCharger } to FirmwarePowerProblem.CHARGER_NEEDED,
        { _: FirmwareDevice, power: PowerState -> power.percent < MIN_PERCENT } to FirmwarePowerProblem.BATTERY_LOW,
    )

    /** On the charger, or on a computer without a battery, any update can start. */
    fun findProblem(device: FirmwareDevice, power: PowerState): FirmwarePowerProblem? {
        if (!power.hasBattery || power.isPlugged) return null
        return RULES.firstOrNull { (rule, _) -> rule(device, power) }?.second
    }
}

/** How "Check for updates" ended (FirmwareRepository.refresh). */
enum class FirmwareCheck { UPDATED, CURRENT, DOWNLOAD_FAILED, REJECTED }

object FirmwareRefresh {
    /** fwupd's FWUPD_ERROR_NOTHING_TO_DO (libfwupd/fwupd-error.rs): the metadata is not newer than the one it has. */
    const val NOTHING_TO_DO = 9

    /** fwupd_checksum_guess_kind: the checksum's length names its algorithm, SHA-1 otherwise. */
    private val ALGORITHMS = mapOf(32 to "MD5", 40 to "SHA-1", 64 to "SHA-256", 96 to "SHA-384", 128 to "SHA-512")

    private val MESSAGES = mapOf(
        FirmwareCheck.DOWNLOAD_FAILED to FirmwareMessage.CHECK_FAILED,
        FirmwareCheck.REJECTED to FirmwareMessage.CHECK_REJECTED,
    )

    /**
     * The signature fwupd already has (its remote's checksumSig) means the metadata did not change: fwupd's own client
     * skips the refresh then, because fwupd refuses metadata that is not newer.
     */
    fun isCurrent(signature: ByteArray, checksumSig: String?): Boolean {
        if (checksumSig.isNullOrEmpty()) return false
        val algorithm = ALGORITHMS[checksumSig.length] ?: "SHA-1"
        return hexOf(MessageDigest.getInstance(algorithm).digest(signature)).equals(checksumSig, ignoreCase = true)
    }

    /** fwupd's error code for a refused updateMetadata. */
    fun checkOf(errorCode: Int): FirmwareCheck =
        FirmwareCheck.CURRENT.takeIf { errorCode == NOTHING_TO_DO } ?: FirmwareCheck.REJECTED

    fun messageOf(check: FirmwareCheck): FirmwareMessage? = MESSAGES[check]

    private fun hexOf(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
}

/** What the page tells the person after something it did. */
enum class FirmwareMessage {
    /** The service did not answer after the switch went on. */
    UNAVAILABLE,
    /** The list of updates could not be downloaded. */
    CHECK_FAILED,
    /** The list was downloaded, but the service refused it (its reason is in the log, tag PcFirmware). */
    CHECK_REJECTED,
    /** The update file could not be downloaded. */
    DOWNLOAD_FAILED,
    INSTALL_FAILED,
    INSTALLED,
    /** Installed; the computer finishes it at the next start. */
    RESTART_TO_FINISH,
}

/** Everything System updates > Firmware shows; FirmwareViewModel keeps it. */
data class FirmwareState(
    val isOn: Boolean = false,
    val isBusy: Boolean = false,
    /** Devices and history were read from the service at least once since the switch went on. */
    val isLoaded: Boolean = false,
    val devices: List<FirmwareDevice> = emptyList(),
    val history: List<FirmwareHistoryEntry> = emptyList(),
    /** The update the person is asked to confirm. */
    val confirming: FirmwareDevice? = null,
    /** The update being installed and how far it is (0 to 100). */
    val installing: FirmwareDevice? = null,
    val percent: Int = 0,
    /** What a device asks the person to do during its update (fwupd's request message), e.g. to replug it. */
    val request: String? = null,
    val message: FirmwareMessage? = null,
    val powerProblem: FirmwarePowerProblem? = null,
)
