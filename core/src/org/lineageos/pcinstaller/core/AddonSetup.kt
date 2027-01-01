package org.lineageos.pcinstaller.core

/**
 * One add-on installed from another app (the first start setup: INSTALL_ADDON, README "Add-ons from other apps"):
 * the list's entry, its download, the same APPLY_PACKAGE as System updates > Add-ons, then a restart.
 */
enum class AddonSetupStage { LOADING, READY, DOWNLOADING, INSTALLING, DONE, FAILED }

data class AddonSetupState(
    val stage: AddonSetupStage = AddonSetupStage.LOADING,
    val addon: CatalogAddon? = null,
    val download: DownloadProgress? = null,
    val step: InstallStep = InstallStep.PREPARE,
    val percent: Int = 0,
    val error: InstallError? = null,
)

/** Where an add-on stands on this install (ADDON_STATUS): laid over the running system, waiting for a restart, or not there. */
enum class AddonPresence(val wire: String) { ACTIVE("active"), PENDING("pending"), ABSENT("absent") }

object AddonSetup {
    /** The error extra of INSTALL_ADDON's RESULT_CANCELED: what the calling page can tell apart. */
    private val RESULT_CODES = mapOf(
        InstallError.NETWORK to "offline",
        InstallError.CATALOG_UNREADABLE to "offline",
        InstallError.DOWNLOAD_FAILED to "offline",
        InstallError.NO_ROOM to "no_room",
        InstallError.DOWNLOAD_NO_ROOM to "no_room",
        InstallError.ADDON_NOT_FOUND to "not_found",
        InstallError.WRONG_FLAVOR to "wrong_flavor",
        InstallError.ADDON_OTHER_BUILD to "other_build",
    )

    fun findResultCode(error: InstallError): String = RESULT_CODES[error] ?: "io"

    /**
     * The list's add-on of that name for this edition and this system's build (ro.system.build.date.utc); an error when
     * it is missing, made for another edition, or build-bound and made for another build (CatalogAddon.isFor: #687).
     */
    fun findAddon(catalog: Catalog, name: String, flavor: String, build: String): DaemonResult<CatalogAddon> {
        val named = catalog.addons.filter { it.name == name && it.url.isNotEmpty() }
        if (named.isEmpty()) return DaemonResult.Failed(InstallError.ADDON_NOT_FOUND)
        val addon = named.firstOrNull { it.isFor(build) } ?: return DaemonResult.Failed(InstallError.ADDON_OTHER_BUILD)
        if (addon.flavors.isNotEmpty() && flavor !in addon.flavors) return DaemonResult.Failed(InstallError.WRONG_FLAVOR)
        return DaemonResult.Ok(addon)
    }

    /**
     * The Google apps add-on of the list made for build, the live system an install copies (the install's Google apps
     * choice): one made for another build could stop that system from starting, so it is never taken.
     */
    fun findGoogleAppsFor(catalog: Catalog, build: String): DaemonResult<CatalogAddon> =
        catalog.addons.firstOrNull { it.name == GOOGLE_APPS_ADDON && it.url.isNotEmpty() && it.build.isNotEmpty() && it.build == build }
            ?.let { DaemonResult.Ok(it) } ?: DaemonResult.Failed(InstallError.GOOGLE_APPS_MISSING)

    /** isActive: the running system has the add-on's folder (product/etc/pc-addons/<name>); listed: ADDONS has it. */
    fun findPresence(isActive: Boolean, listed: List<Addon>, name: String): AddonPresence = when {
        isActive -> AddonPresence.ACTIVE
        listed.any { it.name == name } -> AddonPresence.PENDING
        else -> AddonPresence.ABSENT
    }
}
