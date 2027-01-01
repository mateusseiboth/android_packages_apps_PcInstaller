package org.lineageos.pcinstaller.core

import java.io.FileDescriptor
import java.io.IOException

/** One connection to pc-installd. Implementations block; call them off the main thread. */
interface Transport {
    fun send(line: String)

    /** Sends line with file's descriptor attached to the same write (SCM_RIGHTS), for the package commands. */
    fun sendWithFile(line: String, file: FileDescriptor): Unit = throw IOException("this transport cannot pass files")

    /** Sends line with several descriptors on the same write, in order (an update and the add-ons that come with it). */
    fun sendWithFiles(line: String, files: List<FileDescriptor>): Unit =
        files.singleOrNull()?.let { sendWithFile(line, it) } ?: throw IOException("this transport cannot pass several files")

    /** The next line without its newline, or null when the daemon hung up. */
    fun readLine(): String?
}

class InstallerClient(private val transport: Transport) {

    fun info(): DaemonResult<SourceInfo> = request("INFO") { lines -> lines.single("INFO").toSourceInfo() }

    fun partitions(): DaemonResult<List<Partition>> =
        request("LIST") { lines -> lines.filter { it.word == "PART" }.map { it.toPartition() } }

    fun inspect(partition: String, folder: String): DaemonResult<InstallState> =
        request("INSPECT", "part" to partition, "folder" to folder) { lines -> lines.single("STATE").toInstallState() }

    fun check(plan: InstallPlan): DaemonResult<PlanCheck> =
        request("CHECK", *plan.fields(), *plan.addonSizeFields()) { lines -> lines.single("PLAN").toPlanCheck() }

    fun install(plan: InstallPlan, onProgress: (InstallStep, Int) -> Unit): DaemonResult<Unit> =
        request("INSTALL", *plan.fields(), *plan.carryFields(), onLine = { m -> m.reportProgress(onProgress) }) { }

    /**
     * INSTALL with the add-on of [InstallPlan.addon]: [addon] is the zip the app downloaded, or null for the copy on the
     * USB drive. The result is the reply's addon= field: "added", or why the install went on without it.
     */
    fun installWithAddon(plan: InstallPlan, addon: FileDescriptor?, onProgress: (InstallStep, Int) -> Unit): DaemonResult<String> =
        request("INSTALL", *plan.fields(), "addon" to plan.addon, *plan.carryFields(), files = listOfNotNull(addon),
            onLine = { m -> m.reportProgress(onProgress) }) { lines -> lines.single("OK")["addon"].orEmpty() }

    fun uninstall(partition: String, folder: String, onProgress: (InstallStep, Int) -> Unit): DaemonResult<Unit> =
        request("UNINSTALL", "part" to partition, "folder" to folder, onLine = { m -> m.reportProgress(onProgress) }) { }

    fun findUpdate(): DaemonResult<UpdateInfo> = request("FIND_UPDATE") { lines -> lines.single("UPDATE").toUpdateInfo() }

    /** Queues the source's key for MokManager; the password the user types at the next start. */
    fun enrollKey(): DaemonResult<String> = request("ENROLL_KEY") { lines -> lines.single("MOK")["password"].orEmpty() }

    /** Reads an update, patch or add-on file; the reply's fields are on its OK line. */
    fun packageInfo(file: FileDescriptor): DaemonResult<PackageInfo> =
        request("PACKAGE_INFO", files = listOf(file)) { lines -> lines.single("OK").toPackageInfo() }

    /**
     * Stages an update, applies a patch or adds an add-on; it takes effect on the next start. locale: the app's language
     * tag. addons: with an update, the add-on zips that go in with it, up to UPDATE_ADDONS_MAX (all or none).
     */
    fun applyPackage(
        file: FileDescriptor, locale: String, onProgress: (InstallStep, Int) -> Unit, addons: List<FileDescriptor> = emptyList(),
    ): DaemonResult<Unit> =
        request("APPLY_PACKAGE", "locale" to locale, files = listOf(file) + addons, onLine = { m -> m.reportProgress(onProgress) }) { }

    /** Whether an update left a copy of the startup menu's loaders to reinstall. */
    fun loadersKept(): DaemonResult<Boolean> = request("LOADERS") { lines -> lines.single("OK").flag("loaders_kept") }

    /** Puts the kept loaders on the disk again and rewrites the startup menu. */
    fun reinstallLoaders(): DaemonResult<LoadersResult> =
        request("REINSTALL_LOADERS") { lines -> LoadersResult.fromWire(lines.single("OK")["loaders"]) }

    /** Deletes the previous systems (the one before the last update, and the kernel it starts with); the bytes freed. */
    fun dropPrevious(): DaemonResult<Long> = request("DROP_PREVIOUS") { lines -> lines.single("OK").long("freed") }

    /** What [dropPrevious] would free now; 0 when there is nothing or while the previous system is the one running. */
    fun previousBytes(): DaemonResult<Long> = request("PREVIOUS") { lines -> lines.single("OK").long("bytes") }

    fun patches(): DaemonResult<List<Patch>> =
        request("PATCHES") { lines -> lines.filter { it.word == "PATCH" }.map { it.toPatch() } }

    /** Takes effect on the next start. */
    fun removePatch(name: String): DaemonResult<Unit> = request("REMOVE_PATCH", "name" to name) { }

    /** Whether patches signed with the person's own key are accepted, and that key's fingerprint. */
    fun developerMode(): DaemonResult<DeveloperMode> =
        request("DEVELOPER_MODE") { lines -> lines.single("OK").let { DeveloperMode(it.flag("enabled"), it["fingerprint"].orEmpty()) } }

    /** Turns developer mode on with the public key in key (DER); the reply's fingerprint names it. */
    fun setDeveloperKey(key: FileDescriptor): DaemonResult<DeveloperMode> =
        request("SET_DEVELOPER_KEY", files = listOf(key)) { lines -> DeveloperMode(true, lines.single("OK")["fingerprint"].orEmpty()) }

    /** Turns developer mode off; true when test patches were removed and a restart is needed. */
    fun removeDeveloperKey(): DaemonResult<Boolean> = request("REMOVE_DEVELOPER_KEY") { lines -> lines.single("OK").flag("reboot") }

    fun addons(): DaemonResult<List<Addon>> =
        request("ADDONS") { lines -> lines.filter { it.word == "ADDON" }.map { it.toAddon() } }

    /** Takes effect on the next start. */
    fun removeAddon(name: String): DaemonResult<Unit> = request("REMOVE_ADDON", "name" to name) { }

    /** The startup menu's entries: every LineageOS install found and the other systems. */
    fun bootMenu(): DaemonResult<BootMenu> = request("BOOT_MENU") { lines -> lines.toBootMenu() }

    fun setBootDefault(key: String): DaemonResult<Unit> = request("SET_BOOT_MENU", "default" to key) { }

    fun setBootTimeout(seconds: Int): DaemonResult<Unit> = request("SET_BOOT_MENU", "timeout" to seconds) { }

    fun setBootMenuHidden(hidden: Boolean): DaemonResult<Unit> =
        request("SET_BOOT_MENU", "hide_menu" to FLAGS.getValue(hidden)) { }

    fun setBootRemember(remember: Boolean): DaemonResult<Unit> =
        request("SET_BOOT_MENU", "remember" to FLAGS.getValue(remember)) { }

    /** size 0: by the screen's size, else 16, 24, 32 or 40 pixels. */
    fun setBootTextSize(size: Int): DaemonResult<Unit> = request("SET_BOOT_MENU", "text_size" to size) { }

    fun setBootTheme(themed: Boolean): DaemonResult<Unit> =
        request("SET_BOOT_MENU", "theme" to FLAGS.getValue(themed)) { }

    /** "Restart to": the entry GRUB starts at the next start only (next_entry in grubenv); the caller then restarts. */
    fun setNextBoot(key: String): DaemonResult<Unit> = request("SET_NEXT_BOOT", "key" to key) { }

    /** Kernel options added to every LineageOS start (the install's entry and its previous system); empty clears them. */
    fun setBootOptions(options: String): DaemonResult<Unit> = request("SET_BOOT_MENU", "options" to options) { }

    /** Sets the title and the extra kernel arguments of an entry; an empty text clears it. */
    fun setBootEntry(key: String, name: String, params: String): DaemonResult<Unit> =
        request("SET_BOOT_ENTRY", "key" to key, "name" to name, "params" to params) { }

    /** A copy of an install's entry with its own title and arguments; the reply holds its key. */
    fun addBootCopy(base: String, name: String, params: String): DaemonResult<String> =
        request("ADD_BOOT_COPY", "base" to base, "name" to name, "params" to params) { lines -> lines.single("OK")["key"].orEmpty() }

    fun removeBootCopy(key: String): DaemonResult<Unit> = request("REMOVE_BOOT_COPY", "key" to key) { }

    /** Puts the entry at position to of the menu (0 is the first). */
    fun moveBootEntry(key: String, to: Int): DaemonResult<Unit> = request("SET_BOOT_ORDER", "key" to key, "to" to to) { }

    fun hideBootEntry(key: String, hidden: Boolean): DaemonResult<Unit> =
        request("HIDE_BOOT_ENTRY", "key" to key, "hidden" to FLAGS.getValue(hidden)) { }

    /** After the previous system started in place of an update: try the update again or keep this system. */
    fun setStartChoice(choice: StartChoice): DaemonResult<Unit> = request("SET_BOOT_TRIES", "state" to choice.wire) { }

    /** Deletes the install's folder, or only its menu entry when the folder is gone. */
    fun removeInstall(id: String, onProgress: (InstallStep, Int) -> Unit): DaemonResult<Unit> =
        request("REMOVE_INSTALL", "id" to id, onLine = { m -> m.reportProgress(onProgress) }) { }

    private fun <T> request(
        word: String,
        vararg fields: Pair<String, Any>,
        files: List<FileDescriptor> = emptyList(),
        onLine: (Message) -> Unit = {},
        build: (List<Message>) -> T,
    ): DaemonResult<T> = try {
        send(LineCodec.format(word, *fields), files)
        readReply(onLine, build)
    } catch (e: IOException) {
        DaemonResult.Failed(InstallError.DAEMON_UNREACHABLE)
    }

    private fun send(line: String, files: List<FileDescriptor>) {
        if (files.isEmpty()) return transport.send(line)
        transport.sendWithFiles(line, files)
    }

    /** build gets the data lines and then the OK line, which carries fields for some commands. */

    private fun <T> readReply(onLine: (Message) -> Unit, build: (List<Message>) -> T): DaemonResult<T> {
        val lines = mutableListOf<Message>()
        while (true) {
            val m = transport.readLine()?.let(LineCodec::parse) ?: return DaemonResult.Failed(InstallError.DAEMON_UNREACHABLE)
            when (m.word) {
                "OK" -> return DaemonResult.Ok(build(lines + m))
                "ERR", "ERROR" ->
                    return DaemonResult.Failed(InstallError.fromCode(m["code"]), lines.firstOrNull { it.word == "ROOM" }?.toRoomShortage())
            }
            onLine(m)
            lines += m
        }
    }
}

private fun List<Message>.single(word: String): Message = first { it.word == word }

private val FLAGS = mapOf(true to "1", false to "0")

private fun InstallPlan.fields(): Array<Pair<String, Any>> = arrayOf(
    "part" to partition, "folder" to folder, "system" to system.wire, "data" to data.wire, "data_size" to dataSize,
    "encrypt" to FLAGS.getValue(encrypt),
)

/** The add-on's size, so the check counts it; nothing without one. */
private fun InstallPlan.addonSizeFields(): Array<Pair<String, Any>> =
    if (addon.isEmpty()) emptyArray() else arrayOf("addon_size" to addonSize)

/** keep_settings=1 and the blob in pieces carry0, carry1, ... (the line's fields are short); only a live install. */
private fun InstallPlan.carryFields(): Array<Pair<String, Any>> {
    if (!keepSettings) return emptyArray()
    val pieces = Carry.split(carry).mapIndexed { i, piece -> "carry$i" to (piece as Any) }
    return arrayOf("keep_settings" to FLAGS.getValue(true), *pieces.toTypedArray())
}

private fun Message.reportProgress(onProgress: (InstallStep, Int) -> Unit) {
    if (word != "PROGRESS") return
    onProgress(InstallStep.fromWire(this["step"]), long("percent").toInt())
}

private fun Message.toSourceInfo() = SourceInfo(
    uefi = flag("uefi"), live = flag("live"), folder = this["folder"].orEmpty(),
    kernel = long("kernel"), initrd = long("initrd"), system = long("system"),
    installed = toRunningInstall().takeIf { flag("installed") },
    secureBoot = flag("secure_boot"), mokEnrolled = flag("mok_enrolled"), mokQueued = flag("mok_queued"),
    stickGoogleApps = long("stick_google_apps"),
)

private fun Message.toRunningInstall() = RunningInstall(
    this["install_part"].orEmpty(), this["install_folder"].orEmpty(), SystemForm.fromWire(this["install_system"]),
    this["install_version"].orEmpty(),
)

private fun Message.toUpdateInfo() = UpdateInfo(
    this["source"].orEmpty(), this["version"].orEmpty(), this["current_version"].orEmpty(), flag("newer"),
    mokEnrolled = flag("mok_enrolled"), mokQueued = flag("mok_queued"),
)

private fun Message.toPartition() = Partition(
    name = this["name"].orEmpty(), disk = this["disk"].orEmpty(), fs = this["fs"].orEmpty(),
    label = this["label"].orEmpty(), size = long("size"), free = long("free"), isEsp = flag("esp"),
    isSource = flag("source"), blockedBy = this["reason"].takeUnless { flag("usable") }?.let(InstallError::fromCode),
    allowsFolders = flag("folders"), maxFile = long("max_file"),
)

private fun Message.toInstallState() = InstallState(flag("system"), flag("data"), long("old"))

private fun Message.toRoomShortage() = RoomShortage(this["disk"].orEmpty(), long("free"), long("need"), long("old"))

private fun Message.toPlanCheck() = PlanCheck(this["mode"] == "update", long("need"), long("free"), this["boot"] == "uefi")

private fun Message.toPackageInfo() = PackageInfo(
    type = PackageType.fromWire(this["type"]), version = this["version"].orEmpty(), name = this["name"].orEmpty(),
    description = this["description"].orEmpty(), flavor = this["flavor"].orEmpty(), build = this["build"].orEmpty(),
    currentBuild = this["current_build"].orEmpty(), currentFlavor = this["current_flavor"].orEmpty(),
    hasKernel = flag("kernel"), hasInitrd = flag("initrd"), hasSystem = flag("system"), hasOverlay = flag("overlay"),
    size = long("size"), isDeveloperSigned = flag("developer"),
)

private fun Message.toPatch() = Patch(
    this["name"].orEmpty(), this["version"].orEmpty(), this["description"].orEmpty(),
    replacesKernel = flag("kernel"), replacesInitrd = flag("initrd"), isDeveloperSigned = flag("developer"),
)

private fun Message.toAddon() = Addon(
    this["name"].orEmpty(), this["title"].orEmpty(), long("size"), isBundled = flag("bundled"),
    requires = this["requires"].orEmpty(),
    version = this["version"].orEmpty(),
)

private fun List<Message>.toBootMenu(): BootMenu {
    val menu = single("MENU")
    return BootMenu(
        menu.long("menus").toInt(), menu.long("timeout").toInt(), filter { it.word == "ENTRY" }.map { it.toBootEntry() },
        isMenuHidden = menu.flag("hide_menu"), isLastChoiceRemembered = menu.flag("remember"),
        canRememberChoice = menu.flag("remember_ok"), textSize = menu.long("text_size").toInt(),
        canSizeText = menu.flag("text_size_ok"), isThemed = menu.flag("theme"), canTheme = menu.flag("theme_ok"),
        bootOptions = menu["options"].orEmpty(),
    )
}

private fun Message.toBootEntry() = BootEntry(
    key = this["key"].orEmpty(), isInstall = this["kind"] == "lineage", title = this["title"].orEmpty(),
    id = this["id"].orEmpty(), partition = this["part"].orEmpty(), folder = this["folder"].orEmpty(),
    isFound = flag("found"), isRunning = flag("running"), isHidden = flag("hidden"), isDefault = flag("default"),
    isInMenu = flag("in_menu"), isCopy = this["kind"] == "copy", base = this["base"].orEmpty(),
    name = this["name"].orEmpty(), params = this["params"].orEmpty(), cmdline = this["cmdline"].orEmpty(),
)
