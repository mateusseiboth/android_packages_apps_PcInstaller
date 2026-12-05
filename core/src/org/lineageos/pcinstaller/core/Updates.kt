package org.lineageos.pcinstaller.core

/** The running system as the update list names it, read on the device (build.prop and the installed apps). */
data class RunningBuild(
    /** ro.build.date.utc in seconds: when the system was built, shown as a date. */
    val dateUtc: Long,
    /** ro.system.build.date.utc as a decimal string: what updates and patches are compared with. */
    val build: String,
    /** gapps, microg or none. */
    val flavor: String,
)

/** One file of the online update list (updates.json): an update of one edition, or a patch. */
data class CatalogEntry(
    val name: String,
    val version: String,
    val build: String,
    val description: String,
    val url: String,
    val size: Long,
    val sha256: String,
)

/** One add-on of the online list. Title and description are text per language ("en", "pt"); see pickLanguage. */
data class CatalogAddon(
    val name: String,
    val title: Map<String, String>,
    val description: Map<String, String>,
    val version: String,
    val url: String,
    val size: Long,
    val sha256: String,
    /** gapps and microg: the editions it is shown on; empty means every edition. */
    val flavors: List<String>,
) {
    /** What PackageDownload fetches; the add-on has no build, it is told by its version. */
    fun toEntry(language: String) = CatalogEntry(name, version, "", pickLanguage(title, language), url, size, sha256)
}

/** The text in the person's language, else English, else whatever the list has. */
fun pickLanguage(texts: Map<String, String>, language: String): String =
    texts[language] ?: texts["en"] ?: texts.values.firstOrNull().orEmpty()

/** An add-on the list offers: not installed yet (installedVersion null), or installed with an older version. */
data class AddonOffer(val addon: CatalogAddon, val installedVersion: String?) {
    val isUpdate: Boolean get() = installedVersion != null
}

/** updates.json: the latest update of each edition, the patches published for each build, and the add-ons. */
data class Catalog(
    val updates: Map<String, CatalogEntry>,
    val patches: List<CatalogEntry>,
    val addons: List<CatalogAddon> = emptyList(),
)

/** What the online list has for this system. isEmpty is about the system itself: add-ons are listed apart. */
data class Offer(val update: CatalogEntry?, val patches: List<CatalogEntry>, val addons: List<AddonOffer> = emptyList()) {
    val isEmpty: Boolean get() = update == null && patches.isEmpty()
}

object Updates {
    /** The marks pc-installd reads for the edition (installd/src/source.c, FLAVOR_MARKS), relative to /system. */
    private val EDITION_MARKS = listOf(
        "product/priv-app/Phonesky" to "gapps",
        "system_ext/priv-app/Phonesky" to "gapps",
        "priv-app/Phonesky" to "gapps",
        "product/priv-app/GmsCore" to "microg",
        "system_ext/priv-app/GmsCore" to "microg",
        "priv-app/GmsCore" to "microg",
    )

    /** microG's FakeStore also answers to the Play Store's package, so the edition is told by folders. */
    fun findEdition(isDir: (String) -> Boolean): String = EDITION_MARKS.firstOrNull { isDir(it.first) }?.second ?: "none"

    /** An update of the running edition with a newer build and a file to download; patches for this build not applied yet. */
    fun findOffer(catalog: Catalog, running: RunningBuild, applied: List<Patch>, installed: List<Addon> = emptyList()): Offer = Offer(
        update = catalog.updates[running.flavor]?.takeIf { it.url.isNotEmpty() && isNewer(it.build, running.build) },
        patches = catalog.patches.filter { it.url.isNotEmpty() && it.build == running.build && !isApplied(it, applied) },
        addons = findAddonOffers(catalog.addons, running.flavor, installed),
    )

    /** Add-ons for this edition that are missing, or installed with an older version (an installed one without a version is left alone). */
    fun findAddonOffers(addons: List<CatalogAddon>, flavor: String, installed: List<Addon>): List<AddonOffer> {
        val byName = installed.associateBy { it.name }
        return addons
            .filter { it.name.isNotEmpty() && it.url.isNotEmpty() && (it.flavors.isEmpty() || flavor in it.flavors) }
            .mapNotNull { offerFor(it, byName[it.name]) }
    }

    private fun offerFor(addon: CatalogAddon, installed: Addon?): AddonOffer? = when {
        installed == null -> AddonOffer(addon, null)
        installed.isBundled || installed.version.isEmpty() -> null
        isNewerVersion(addon.version, installed.version) -> AddonOffer(addon, installed.version)
        else -> null
    }

    /** Versions compare piece by piece: numbers as numbers ("1.10" is newer than "1.9"), other text as text. */
    fun isNewerVersion(candidate: String, installed: String): Boolean {
        val a = VERSION_PIECES.findAll(candidate).map { it.value }.toList()
        val b = VERSION_PIECES.findAll(installed).map { it.value }.toList()
        val order = a.zip(b).map { (x, y) -> comparePiece(x, y) }.firstOrNull { it != 0 } ?: a.size.compareTo(b.size)
        return order > 0
    }

    private fun comparePiece(x: String, y: String): Int {
        val nx = x.toBigIntegerOrNull()
        val ny = y.toBigIntegerOrNull()
        return if (nx != null && ny != null) nx.compareTo(ny) else x.compareTo(y)
    }

    private val VERSION_PIECES = Regex("""\d+|[^\d.\-_ ]+""")

    /** Builds are decimal seconds; an unreadable one is never newer. */
    fun isNewer(build: String, current: String): Boolean {
        val candidate = build.toBigIntegerOrNull() ?: return false
        val running = current.toBigIntegerOrNull() ?: return true
        return candidate > running
    }

    private fun isApplied(entry: CatalogEntry, applied: List<Patch>): Boolean =
        applied.any { it.name == entry.name && it.version == entry.version }
}
