package org.lineageos.pcinstaller.core

/** What the live session can install: sizes in bytes of what gets copied. */
data class SourceInfo(
    val uefi: Boolean,
    val live: Boolean,
    val folder: String,
    val kernel: Long,
    val initrd: Long,
    val system: Long,
    /** On an installed system (not live): which install is running. */
    val installed: RunningInstall? = null,
    /** The firmware only starts signed loaders (shim, then our GRUB signed with the builder's key). */
    val secureBoot: Boolean = false,
    /** shim already trusts the live source's key (MokListRT or db). */
    val mokEnrolled: Boolean = false,
    /** MokManager will ask to enroll the key on the next start. */
    val mokQueued: Boolean = false,
    /** Live: the image size of the Google apps add-on in lineage-pc-addons/ on the USB drive, made for this system; 0 without one. */
    val stickGoogleApps: Long = 0,
) {
    val copyBytes: Long get() = kernel + initrd + system
}

data class RunningInstall(val partition: String, val folder: String, val system: SystemForm, val version: String)

/** A live USB drive plugged into an installed system. */
data class UpdateInfo(
    val source: String,
    val version: String,
    val currentVersion: String,
    val isNewer: Boolean,
    /** The same as SourceInfo's, for the key on this USB drive. */
    val mokEnrolled: Boolean = false,
    val mokQueued: Boolean = false,
)

data class Partition(
    val name: String,
    val disk: String,
    val fs: String,
    val label: String,
    val size: Long,
    val free: Long,
    val isEsp: Boolean,
    val isSource: Boolean,
    /** Why the daemon refuses this partition outright, or null. */
    val blockedBy: InstallError?,
    /** Extracted system and userdata/ folders need a Linux file system. */
    val allowsFolders: Boolean,
    /** Largest file the file system holds (FAT32), or 0 for no limit. */
    val maxFile: Long,
)

/**
 * A disk as the disk cards show it. isEmpty: not the live source, not read-only, optical or loop, big enough for an
 * install, no partitions and no file system on the whole disk.
 */
data class DiskInfo(
    val name: String,
    val model: String,
    val size: Long,
    /** nvme, sata, usb, mmc, virtio or other. */
    val transport: String,
    val isRemovable: Boolean,
    val isSource: Boolean,
    /** gpt, mbr or none. */
    val table: String,
    val partitionCount: Int,
    val hasEsp: Boolean,
    val isEmpty: Boolean,
    /** Unpartitioned space a partition for LineageOS can be created in (none on the live drive or an empty disk). */
    val freeSpaces: List<FreeGap> = emptyList(),
    /** How many more partitions the table takes (MBR: four primary ones). */
    val freeSlots: Int = 0,
    /** Partitions of this disk that can be shrunk to free space (#574): their names. */
    val shrinkable: Set<String> = emptySet(),
)

/**
 * A partition the person asked to shrink (#574): [target] is its new size, between [ShrinkLimits.min] and [maxTarget]
 * (whole MiB). What it gives up becomes free space of the disk, which the disk card then offers for LineageOS.
 */
data class ShrinkOffer(val disk: DiskInfo, val partition: Partition, val limits: ShrinkLimits, val target: Long) {
    /** It keeps at least its file system's minimum and gives at least [DiskCatalog.MIN_FREE_SPACE]. */
    val maxTarget: Long get() = DiskCatalog.floorMib(limits.size - DiskCatalog.MIN_FREE_SPACE)
    val freed: Long get() = limits.size - target
}

/** Free space the person clicked to make a partition for LineageOS in; withEsp: a boot partition goes first. */
data class SpaceOffer(val disk: DiskInfo, val gap: FreeGap, val withEsp: Boolean)

/** What <partition>/<folder> already holds. */
data class InstallState(val hasSystem: Boolean, val hasData: Boolean, val oldSystemBytes: Long)

data class PlanCheck(val isUpdate: Boolean, val need: Long, val free: Long, val isUefi: Boolean)

data class InstallPlan(
    val partition: String,
    val folder: String,
    val system: SystemForm,
    val data: DataForm,
    val dataSize: Long,
    /** New data is encrypted (file-based encryption). */
    val encrypt: Boolean = false,
    /** A live install: the session's settings go to the new system (the daemon writes [carry] and the Wi-Fi store). */
    val keepSettings: Boolean = false,
    /** The key=value lines of the session's settings (SessionSettings), sent only with [keepSettings]. */
    val carry: String = "",
    /** A live install: the add-on laid in with the system (the Google apps choice), or empty; [addonSize] bytes. */
    val addon: String = "",
    val addonSize: Long = 0,
)

enum class SystemForm(val wire: String) {
    IMAGE("image"), FOLDER("folder");

    companion object {
        fun fromWire(wire: String?): SystemForm = entries.firstOrNull { it.wire == wire } ?: IMAGE
    }
}

enum class DataForm(val wire: String) { IMAGE("image"), FOLDER("folder"), KEEP("keep") }

enum class InstallStep(val wire: String) {
    PREPARE("prepare"), KERNEL("kernel"), SYSTEM("system"), ADDON("addon"), DATA("data"), BOOT("boot"), REMOVE("remove"),
    FINISH("finish"), UNKNOWN("");

    companion object {
        fun fromWire(wire: String?): InstallStep = entries.firstOrNull { it.wire == wire } ?: UNKNOWN
    }
}

/** What a package file is: a whole new system, a patch laid over this one, or an add-on zip. */
enum class PackageType(val wire: String) {
    UPDATE("update"), PATCH("patch"), ADDON("addon"), UNKNOWN("");

    companion object {
        fun fromWire(wire: String?): PackageType = entries.firstOrNull { it.wire == wire } ?: UNKNOWN
    }
}

/** What PACKAGE_INFO read from an update or patch file, next to the running system's build and flavor. */
data class PackageInfo(
    val type: PackageType,
    val version: String,
    /** Patches and add-ons: short id. The description is a patch's line in English, or an add-on's title. */
    val name: String,
    val description: String,
    /** Updates only: gapps, microg or none. */
    val flavor: String,
    /** ro.system.build.date.utc: of the new system (update), or of the only system it applies to (patch). */
    val build: String,
    val currentBuild: String,
    val currentFlavor: String,
    val hasKernel: Boolean,
    val hasInitrd: Boolean,
    val hasSystem: Boolean,
    val hasOverlay: Boolean,
    val size: Long,
    /**
     * Updates only: the add-ons downloaded to go in with it (Offer.companions): google-apps for the Google apps edition,
     * and the installed add-ons the list has newer.
     */
    val companions: List<String> = emptyList(),
    /** A test patch signed with the person's own key (developer mode), not with the project's. */
    val isDeveloperSigned: Boolean = false,
) {
    /** Why this file does not fit the running system, or null; pc-installd checks it again on APPLY_PACKAGE. */
    fun blockedBy(): InstallError? = MISMATCHES.getValue(type)(this)
}

/** Unknown values (an empty field) never block: the daemon has the last word. */
private fun isDifferent(a: String, b: String): Boolean = a.isNotEmpty() && b.isNotEmpty() && a != b

/** The Google apps edition takes the microG update together with the google-apps add-on (Updates.findRoute). */
private fun isMoveToAddon(p: PackageInfo): Boolean =
    GOOGLE_APPS_ADDON in p.companions && p.flavor == "microg" && p.currentFlavor == "gapps"

const val GOOGLE_APPS_ADDON = "google-apps"

private val MISMATCHES: Map<PackageType, (PackageInfo) -> InstallError?> = mapOf(
    PackageType.UPDATE to { p -> InstallError.WRONG_FLAVOR.takeIf { isDifferent(p.flavor, p.currentFlavor) && !isMoveToAddon(p) } },
    PackageType.PATCH to { p -> InstallError.WRONG_BASE.takeIf { isDifferent(p.build, p.currentBuild) } },
    PackageType.ADDON to { null },
    PackageType.UNKNOWN to { InstallError.BAD_PACKAGE },
)

/** A patch applied to the running system (PATCHES). */
data class Patch(
    val name: String,
    val version: String,
    val description: String,
    val replacesKernel: Boolean,
    val replacesInitrd: Boolean,
    /** Applied with the person's own key (developer mode); turning the mode off removes it. */
    val isDeveloperSigned: Boolean = false,
)

/**
 * Developer mode (DEVELOPER_MODE): patches signed with the person's own key are accepted while it is on. fingerprint:
 * the sha256 of that public key, as `openssl pkey -pubin -outform DER | sha256sum` prints it.
 */
data class DeveloperMode(val isOn: Boolean, val fingerprint: String) {
    companion object {
        val OFF = DeveloperMode(false, "")
    }
}

/** An add-on laid over the running system at boot (ADDONS); isBundled: the installer wrote it, so it stays. */
data class Addon(
    val name: String,
    val title: String,
    val size: Long,
    val isBundled: Boolean,
    /** From the add-on's own addon.json; empty for one added without a version. */
    val version: String = "",
    /** The add-on it was added over (addon.json "requires"): removing that one removes this one too. */
    val requires: String = "",
)

/** One entry of the startup menu (BOOT_MENU): a LineageOS install, or another system the menu starts. */
data class BootEntry(
    /** The entry's GRUB id: lineage-<install id> or other-<hash>. */
    val key: String,
    val isInstall: Boolean,
    val title: String,
    /** Installs only: the id, and where its folder was found (empty when it was not). */
    val id: String = "",
    val partition: String = "",
    val folder: String = "",
    val isFound: Boolean = false,
    val isRunning: Boolean = false,
    val isHidden: Boolean = false,
    val isDefault: Boolean = false,
    /** An install found on a disk can be missing from the menu (an install that stopped half-way). */
    val isInMenu: Boolean = true,
    /** Added by the person: a copy of the install entry [base], with its own title and arguments. */
    val isCopy: Boolean = false,
    val base: String = "",
    /** The title the person gave it (empty: [title]) and the kernel arguments they added. */
    val name: String = "",
    val params: String = "",
    /** The install's own kernel arguments, for reference. */
    val cmdline: String = "",
) {
    /** What the menu shows. */
    val shownTitle: String get() = name.ifEmpty { title }
    /** Only an entry that starts a kernel takes arguments. */
    val takesParams: Boolean get() = isInstall || isCopy
    /** A copy can be added only from an install that is in the menu. */
    val canBeCopied: Boolean get() = isInstall && isInMenu
    /** pc-installd refuses the running install; removing one whose folder is gone only drops its entry. */
    val isRemovable: Boolean get() = isInstall && !isRunning
    val canBeDefault: Boolean get() = isInMenu && !isDefault && !isHidden
    /** "Restart to": a system the menu shows, other than the one running now. */
    val canBeStartedNext: Boolean get() = isInMenu && !isHidden && !isRunning
    /** The running install stays in the menu: it is the way back here. */
    val canBeHidden: Boolean get() = isInMenu && !isRunning
}

/** menus: how many menu directories pc-installd found (0: no LineageOS menu on this computer). */
data class BootMenu(
    val menus: Int,
    val timeout: Int,
    val entries: List<BootEntry>,
    /** The menu shows only on Esc or Shift. */
    val isMenuHidden: Boolean = false,
    /** The entry started last is the default of the next start. */
    val isLastChoiceRemembered: Boolean = false,
    /** Every menu sits on a file system GRUB can write to; false: remembering does nothing there. */
    val canRememberChoice: Boolean = true,
    /** Text size of the menu in pixels (16, 24, 32 or 40); 0: by the screen's size. */
    val textSize: Int = 0,
    /** Every ESP's GRUB has the fonts; false: the size cannot be chosen yet (a GRUB from before the fonts). */
    val canSizeText: Boolean = false,
    /** The menu is drawn with the theme (the capybara); false: the plain menu. */
    val isThemed: Boolean = true,
    /** Some ESP's GRUB has the theme built in; false: there is nothing to switch yet. */
    val canTheme: Boolean = false,
    /** The person's own kernel options for every LineageOS start; updates keep them (boot-menu.conf options=). */
    val bootOptions: String = "",
)

/** The daemon's error codes (README, "Errors"), plus the client's own. */
enum class InstallError(val code: String) {
    BAD_REQUEST("bad_request"),
    BAD_FOLDER("bad_folder"),
    SOURCE_PARTITION("source_partition"),
    FS_UNSUPPORTED("fs_unsupported"),
    FS_IMAGES_ONLY("fs_images_only"),
    FILE_TOO_LARGE("file_too_large"),
    BITLOCKER("bitlocker"),
    ENCRYPTED("encrypted"),
    LVM("lvm"),
    RAID("raid"),
    NO_SPACE("no_space"),
    DATA_TOO_SMALL("data_too_small"),
    DATA_EXISTS("data_exists"),
    NO_DATA_TO_KEEP("no_data_to_keep"),
    NO_ESP("no_esp"),
    NO_BOOT_ROOM("no_boot_room"),
    SOURCE_MISSING("source_missing"),
    UNKNOWN_PARTITION("unknown_partition"),
    MOUNT_FAILED("mount_failed"),
    /** A partition that would not mount and is not NTFS, exFAT or BitLocker: no Windows hint. */
    MOUNT_FAILED_GENERIC("mount_failed_generic"),
    COPY_FAILED("copy_failed"),
    DATA_FAILED("data_failed"),
    ESP_FAILED("esp_failed"),
    ESP_NO_SPACE("esp_no_space"),
    /** The boot partition has no room for the loaders (a full 100 MB Windows ESP, #574). */
    ESP_FULL("esp_full"),
    /** A partition in free space could not be made, or the free space changed. */
    PARTITION_FAILED("partition_failed"),
    /** Shrinking a partition (#574): it failed or the partition changed; it has too little free space to give. */
    SHRINK_FAILED("shrink_failed"),
    SHRINK_NO_ROOM("shrink_no_room"),
    /** The partition to shrink is mounted (in Files or Disks). */
    SHRINK_MOUNTED("shrink_mounted"),
    /** Windows is hibernated (or uses Fast Startup), or left its NTFS volume unclean or marked for a check. */
    NTFS_HIBERNATED("ntfs_hibernated"),
    NTFS_DIRTY("ntfs_dirty"),
    /** The disk is in use, is the live drive, or the disk service refused it. */
    DISK_BUSY("disk_busy"),
    /** The disk to format has partitions or a file system now. */
    DISK_NOT_EMPTY("disk_not_empty"),
    FORMAT_DISK_FAILED("format_disk_failed"),
    EFI_FAILED("efi_failed"),
    BOOT_FAILED("boot_failed"),
    MENU_FAILED("menu_failed"),
    /** REINSTALL_LOADERS: no update has left a copy of the loaders. */
    NO_LOADERS("no_loaders"),
    NOT_INSTALLED("not_installed"),
    RUNNING_SYSTEM("running_system"),
    /** DROP_PREVIOUS while the previous system is the one running (pc.previous=1). */
    PREVIOUS_RUNNING("previous_running"),
    NO_UPDATE_SOURCE("no_update_source"),
    NO_MENU("no_menu"),
    /** SET_NEXT_BOOT: a menu sits where GRUB cannot write grubenv, or its GRUB has no save_env. */
    NO_ENV("no_env"),
    IO_ERROR("io_error"),
    BAD_PACKAGE("bad_package"),
    BAD_SIGNATURE("bad_signature"),
    NO_CERTIFICATE("no_certificate"),
    /** SET_DEVELOPER_KEY: the file is not an RSA public key of 2048 to 8192 bits. */
    BAD_KEY("bad_key"),
    WRONG_FLAVOR("wrong_flavor"),
    /** The chrome or webview add-on while google-apps (which carries Chrome and the WebView) is installed. */
    ADDON_INCLUDED("addon_included"),
    /** An add-on whose addon.json "requires" names one that is not installed: gemini without google-apps. */
    ADDON_REQUIRES("addon_requires"),
    WRONG_BASE("wrong_base"),
    /** A build-bound add-on (google-apps) made for another build than the running system's (BUILD_BOUND_ADDONS). */
    ADDON_OTHER_BUILD("addon_other_build"),
    /** A build-bound add-on while a system update waits for the restart: the next start runs the update's build. */
    UPDATE_PENDING("update_pending"),
    NO_ROOM("no_room"),
    IO("io"),
    DAEMON_UNREACHABLE("daemon_unreachable"),
    /** The chosen update or patch file could not be opened. */
    FILE_UNREADABLE("file_unreadable"),
    /** The online update list could not be fetched, or could not be read. */
    NETWORK("network"),
    CATALOG_UNREADABLE("catalog_unreadable"),
    /** A download stopped, or its size or sha256 is not the list's. */
    DOWNLOAD_FAILED("download_failed"),
    DOWNLOAD_DAMAGED("download_damaged"),
    /** The person cancelled a download; its partial file stays for a later resume. */
    DOWNLOAD_CANCELLED("download_cancelled"),
    /** The update and the add-on that comes with it do not both fit in the app's download folder. */
    DOWNLOAD_NO_ROOM("download_no_room"),
    /** INSTALL_ADDON: the online list has no add-on of that name. INSTALL: the add-on left the USB drive. */
    ADDON_NOT_FOUND("addon_not_found"),
    /** The Google apps choice of an install: the online list could not be reached, or has none for this system's build. */
    GOOGLE_APPS_OFFLINE("google_apps_offline"),
    GOOGLE_APPS_MISSING("google_apps_missing"),
    UNKNOWN("unknown");

    companion object {
        fun fromCode(code: String?): InstallError = entries.firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/** How the loaders on the disk went when they were put there again (the `loaders` field of the reply). */
enum class LoadersResult(val wire: String) {
    UPDATED("updated"), SAME("same"), NOT_OURS("not_ours"), OTHER_KEY("other_key"), BAD("bad"), FAILED("failed");

    companion object {
        fun fromWire(wire: String?): LoadersResult = entries.firstOrNull { it.wire == wire } ?: FAILED
    }
}

/**
 * The start check (pc-installd's grubcfg.h): after an update GRUB counts the starts of the new system, and after two
 * that never completed it starts the previous system by itself, passing the count as androidboot.pc.fallback. What
 * the person picks then (SET_BOOT_TRIES).
 */
enum class StartChoice(val wire: String) {
    /** The new system gets two more starts, from the next restart. */
    RETRY("retry"),

    /** The previous system goes on starting, without the message. */
    KEEP("keep");

    companion object {
        /** androidboot.pc.fallback of a previous system GRUB started because the new one did not finish twice. */
        private const val FAILED_STARTS = "2"

        fun isFallback(fallback: String?): Boolean = fallback == FAILED_STARTS

        fun fromWire(wire: String?): StartChoice? = entries.firstOrNull { it.wire == wire }
    }
}

/** An update that did not fit: the partition that holds the install folder, in bytes. */
data class RoomShortage(val disk: String, val free: Long, val need: Long, val previousSystemBytes: Long) {
    val missing: Long get() = (need - free).coerceAtLeast(0)

    /** Deleting the previous system gives enough room, so it is worth offering. */
    val isFixedByDroppingPrevious: Boolean get() = previousSystemBytes > 0 && previousSystemBytes >= missing
}

sealed interface DaemonResult<out T> {
    data class Ok<T>(val value: T) : DaemonResult<T>
    data class Failed(val error: InstallError, val room: RoomShortage? = null) : DaemonResult<Nothing>
}

/** Like [fold], with the shortage an update that did not fit reports. */
inline fun <T, R> DaemonResult<T>.foldWithRoom(onOk: (T) -> R, onFailed: (InstallError, RoomShortage?) -> R): R = when (this) {
    is DaemonResult.Ok -> onOk(value)
    is DaemonResult.Failed -> onFailed(error, room)
}

inline fun <T, R> DaemonResult<T>.fold(onOk: (T) -> R, onFailed: (InstallError) -> R): R = when (this) {
    is DaemonResult.Ok -> onOk(value)
    is DaemonResult.Failed -> onFailed(error)
}
