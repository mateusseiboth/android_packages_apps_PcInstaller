package org.lineageos.pcinstaller.ui

import android.content.Context
import android.text.format.Formatter
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.lineageos.pcinstaller.R
import org.lineageos.pcinstaller.core.Changelog
import org.lineageos.pcinstaller.core.DataForm
import org.lineageos.pcinstaller.core.DownloadPhase
import org.lineageos.pcinstaller.core.DownloadProgress
import org.lineageos.pcinstaller.core.InstallError
import org.lineageos.pcinstaller.core.LoadersResult
import org.lineageos.pcinstaller.core.RoomShortage
import org.lineageos.pcinstaller.core.RunningBuild
import org.lineageos.pcinstaller.core.InstallStep
import org.lineageos.pcinstaller.core.SystemForm

/** User-facing texts for the core's codes. */
object Texts {
    private val ERRORS = mapOf(
        InstallError.BITLOCKER to R.string.error_bitlocker,
        InstallError.ENCRYPTED to R.string.error_encrypted,
        InstallError.LVM to R.string.error_lvm,
        InstallError.RAID to R.string.error_raid,
        InstallError.FS_UNSUPPORTED to R.string.error_fs_unsupported,
        InstallError.SOURCE_PARTITION to R.string.error_source_partition,
        InstallError.NO_SPACE to R.string.error_no_space,
        InstallError.FS_IMAGES_ONLY to R.string.error_fs_images_only,
        InstallError.FILE_TOO_LARGE to R.string.error_file_too_large,
        InstallError.DATA_TOO_SMALL to R.string.error_data_too_small,
        InstallError.NO_ESP to R.string.error_no_esp,
        InstallError.NO_BOOT_ROOM to R.string.error_no_boot_room,
        InstallError.SOURCE_MISSING to R.string.error_source_missing,
        InstallError.UNKNOWN_PARTITION to R.string.error_unknown_partition,
        InstallError.MOUNT_FAILED to R.string.error_mount_failed,
        InstallError.COPY_FAILED to R.string.error_copy_failed,
        InstallError.DATA_FAILED to R.string.error_data_failed,
        InstallError.ESP_FAILED to R.string.error_esp_failed,
        InstallError.ESP_NO_SPACE to R.string.error_esp_no_space,
        InstallError.ESP_FULL to R.string.error_esp_full,
        InstallError.PARTITION_FAILED to R.string.error_partition_failed,
        InstallError.SHRINK_FAILED to R.string.error_shrink_failed,
        InstallError.SHRINK_NO_ROOM to R.string.error_shrink_no_room,
        InstallError.SHRINK_MOUNTED to R.string.error_shrink_mounted,
        InstallError.NTFS_HIBERNATED to R.string.error_ntfs_hibernated,
        InstallError.NTFS_DIRTY to R.string.error_ntfs_dirty,
        InstallError.DISK_BUSY to R.string.error_disk_busy,
        InstallError.DISK_NOT_EMPTY to R.string.error_disk_not_empty,
        InstallError.FORMAT_DISK_FAILED to R.string.error_format_disk_failed,
        InstallError.MOUNT_FAILED_GENERIC to R.string.error_mount_failed_generic,
        InstallError.EFI_FAILED to R.string.error_efi_failed,
        InstallError.IO_ERROR to R.string.error_io_error,
        InstallError.BOOT_FAILED to R.string.error_boot_failed,
        InstallError.MENU_FAILED to R.string.error_menu_failed,
        InstallError.NO_LOADERS to R.string.error_no_loaders,
        InstallError.NOT_INSTALLED to R.string.error_not_installed,
        InstallError.RUNNING_SYSTEM to R.string.error_running_system,
        InstallError.NO_UPDATE_SOURCE to R.string.error_no_update_source,
        InstallError.NO_MENU to R.string.error_no_menu,
        InstallError.NO_ENV to R.string.error_no_env,
        InstallError.DAEMON_UNREACHABLE to R.string.error_daemon_unreachable,
        InstallError.BAD_PACKAGE to R.string.error_bad_package,
        InstallError.BAD_SIGNATURE to R.string.error_bad_signature,
        InstallError.NO_CERTIFICATE to R.string.error_no_certificate,
        InstallError.BAD_KEY to R.string.error_bad_key,
        InstallError.WRONG_FLAVOR to R.string.error_wrong_flavor,
        InstallError.ADDON_INCLUDED to R.string.error_addon_included,
        InstallError.ADDON_REQUIRES to R.string.error_addon_requires,
        InstallError.WRONG_BASE to R.string.error_wrong_base,
        InstallError.ADDON_OTHER_BUILD to R.string.error_addon_other_build,
        InstallError.UPDATE_PENDING to R.string.error_update_pending,
        InstallError.NO_ROOM to R.string.error_no_room,
        InstallError.PREVIOUS_RUNNING to R.string.error_previous_running,
        InstallError.IO to R.string.error_io_error,
        InstallError.FILE_UNREADABLE to R.string.error_file_unreadable,
        InstallError.NETWORK to R.string.error_network,
        InstallError.CATALOG_UNREADABLE to R.string.error_catalog_unreadable,
        InstallError.DOWNLOAD_FAILED to R.string.error_download_failed,
        InstallError.DOWNLOAD_DAMAGED to R.string.error_download_damaged,
        InstallError.DOWNLOAD_NO_ROOM to R.string.error_download_no_room,
        InstallError.ADDON_NOT_FOUND to R.string.error_addon_not_found,
        InstallError.GOOGLE_APPS_OFFLINE to R.string.error_google_apps_offline,
        InstallError.GOOGLE_APPS_MISSING to R.string.error_google_apps_missing,
    )

    /** An update's flavor, as the edition the person downloaded. */
    private val EDITIONS = mapOf(
        "gapps" to R.string.edition_gapps,
        "microg" to R.string.edition_microg,
        "none" to R.string.edition_none,
    )

    /** The edition key of a microG install with the google-apps add-on; its flavor stays microg. */
    private const val GOOGLE_APPS_EDITION = "microg+google-apps"

    /** The running system's edition inside a sentence ("Installed system: <date>, <edition>."). */
    private val INSTALLED_EDITIONS = mapOf(
        "gapps" to R.string.installed_edition_gapps,
        "microg" to R.string.installed_edition_microg,
        "none" to R.string.installed_edition_none,
        GOOGLE_APPS_EDITION to R.string.installed_edition_microg_google_apps,
    )

    private val STEPS = mapOf(
        InstallStep.PREPARE to R.string.step_prepare,
        InstallStep.KERNEL to R.string.step_kernel,
        InstallStep.SYSTEM to R.string.step_system,
        InstallStep.ADDON to R.string.step_addon,
        InstallStep.DATA to R.string.step_data,
        InstallStep.BOOT to R.string.step_boot,
        InstallStep.REMOVE to R.string.step_remove,
        InstallStep.FINISH to R.string.step_finish,
    )

    /** The short names of the steps in the install's step list. */
    private val STAGES = mapOf(
        InstallStep.PREPARE to R.string.stage_prepare,
        InstallStep.KERNEL to R.string.stage_kernel,
        InstallStep.SYSTEM to R.string.stage_system,
        InstallStep.ADDON to R.string.stage_addon,
        InstallStep.DATA to R.string.stage_data,
        InstallStep.BOOT to R.string.stage_boot,
    )

    /** How a disk connects, as a person says it. */
    private val TRANSPORTS = mapOf(
        "nvme" to R.string.transport_nvme,
        "sata" to R.string.transport_sata,
        "usb" to R.string.transport_usb,
        "mmc" to R.string.transport_mmc,
        "virtio" to R.string.transport_virtio,
    )

    private val SYSTEM_FORMS = mapOf(SystemForm.IMAGE to R.string.system_image, SystemForm.FOLDER to R.string.system_folder)

    private val DATA_FORMS = mapOf(
        DataForm.IMAGE to R.string.data_image,
        DataForm.FOLDER to R.string.data_folder,
        DataForm.KEEP to R.string.data_keep,
    )

    private val FILE_SYSTEMS = mapOf(
        "ext4" to "ext4", "f2fs" to "F2FS", "btrfs" to "Btrfs", "ntfs" to "NTFS", "exfat" to "exFAT",
        "vfat" to "FAT32", "iso9660" to "ISO 9660", "erofs" to "EROFS", "swap" to "swap",
        "bitlocker" to "BitLocker", "luks" to "LUKS", "lvm" to "LVM",
    )

    private val LOADERS = mapOf(
        LoadersResult.UPDATED to R.string.loaders_updated,
        LoadersResult.SAME to R.string.loaders_same,
        LoadersResult.NOT_OURS to R.string.loaders_not_ours,
        LoadersResult.OTHER_KEY to R.string.loaders_other_key,
        LoadersResult.BAD to R.string.loaders_bad,
        LoadersResult.FAILED to R.string.loaders_failed,
    )

    fun loaders(result: LoadersResult): Int = LOADERS.getValue(result)

    fun error(error: InstallError): Int = ERRORS[error] ?: R.string.error_unknown

    fun step(step: InstallStep): Int = STEPS[step] ?: R.string.step_finish

    fun stage(step: InstallStep): Int = STAGES.getValue(step)

    fun transport(transport: String): Int = TRANSPORTS[transport] ?: R.string.transport_other

    fun system(form: SystemForm): Int = SYSTEM_FORMS.getValue(form)

    fun data(form: DataForm): Int = DATA_FORMS.getValue(form)

    fun fileSystem(context: Context, fs: String): String = FILE_SYSTEMS[fs] ?: context.getString(R.string.fs_unknown)

    fun edition(context: Context, flavor: String): String = EDITIONS[flavor]?.let(context::getString) ?: flavor

    /** A build time (seconds) as a date in the app's language, e.g. "27 de nov. de 2026". */
    fun date(utcSeconds: Long, locale: Locale): String =
        DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(utcSeconds * 1000))

    /**
     * "version 20261216-1540, edition with microG" for the running system: the release stamp of the update and ISO
     * file names (ro.build.version.incremental), the build date on builds without one, the edition alone when both
     * are unknown. Settings > About shows the same stamp.
     */
    fun installedSystem(context: Context, running: RunningBuild): String {
        val locale = context.resources.configuration.locales[0]
        val editionKey = GOOGLE_APPS_EDITION.takeIf { running.googleApps } ?: running.flavor
        val edition = INSTALLED_EDITIONS[editionKey]?.let(context::getString)
        val version = Changelog.readStamp(running.incremental)?.let { context.getString(R.string.installed_version, it) }
            ?: date(running.dateUtc, locale).takeIf { running.dateUtc > 0 }
        return listOfNotNull(version, edition).joinToString(", ")
    }

    private val DOWNLOAD_PHASES = mapOf(
        DownloadPhase.CONNECTING to R.string.download_connecting,
        DownloadPhase.DOWNLOADING to R.string.step_download,
        DownloadPhase.CHECKING to R.string.download_checking,
    )

    /** Seconds left: under a minute, minutes, or hours and minutes. */
    private val TIME_LEFT: List<Pair<Long, (Context, Long) -> String>> = listOf(
        60L to { c, _ -> c.getString(R.string.time_left_under_minute) },
        3_600L to { c, s -> c.getString(R.string.time_left_minutes, (s + 59) / 60) },
        Long.MAX_VALUE to { c, s -> c.getString(R.string.time_left_hours, s / 3_600, s % 3_600 / 60) },
    )

    fun downloadPhase(phase: DownloadPhase): Int = DOWNLOAD_PHASES.getValue(phase)

    fun timeLeft(context: Context, seconds: Long): String = TIME_LEFT.first { seconds < it.first }.second(context, seconds)

    /** "235 MB of 1.9 GB · 6.1 MB/s · 4 min left", leaving out what is not known yet. */
    fun downloadDetails(context: Context, p: DownloadProgress): String = listOfNotNull(
        context.getString(R.string.download_bytes, bytes(context, p.done), bytes(context, p.total)).takeIf { p.total > 0 },
        context.getString(R.string.download_speed, bytes(context, p.bytesPerSecond)).takeIf { p.bytesPerSecond > 0 },
        p.secondsLeft?.let { timeLeft(context, it) },
    ).joinToString(" · ")

    fun bytes(context: Context, bytes: Long): String = Formatter.formatFileSize(context, bytes)

    /** The partition that is short and by how much; the previous system is mentioned when deleting it is enough. */
    fun noRoom(context: Context, room: RoomShortage): String = listOfNotNull(
        context.getString(R.string.error_no_room_disk, room.disk, bytes(context, room.missing)),
        context.getString(R.string.error_no_room_previous, bytes(context, room.previousSystemBytes))
            .takeIf { room.isFixedByDroppingPrevious },
    ).joinToString(" ")
}
