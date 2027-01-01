package org.lineageos.pcinstaller.core

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** The running system as the update list names it, read on the device (build.prop and the installed apps). */
data class RunningBuild(
    /** ro.build.date.utc in seconds: when the system was built, shown as a date. */
    val dateUtc: Long,
    /** ro.system.build.date.utc as a decimal string: what updates and patches are compared with. */
    val build: String,
    /** gapps, microg or none. */
    val flavor: String,
    /** ro.build.version.incremental: the release stamp without its dash (202612141847) on recent builds. */
    val incremental: String = "",
    /** The google-apps add-on is installed: the flavor stays microg, the person sees the Google apps too. */
    val googleApps: Boolean = false,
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
    /** The ro.system.build.date.utc it was made and checked for; empty for add-ons that follow no build. */
    val build: String = "",
    /** The add-ons it needs installed first (gemini: google-apps); pc-installd refuses it without them. */
    val requires: List<String> = emptyList(),
) {
    /** What PackageDownload fetches; the add-on has no build, it is told by its version. */
    fun toEntry(language: String) = CatalogEntry(name, version, "", pickLanguage(title, language), url, size, sha256)

    /**
     * True when it can go over the system of systemBuild (ro.system.build.date.utc): it follows no build
     * (BUILD_BOUND_ADDONS), or it was made for that one. Unknown builds never block, as in pc-installd's
     * is_addon_for_build.
     */
    fun isFor(systemBuild: String): Boolean =
        name !in BUILD_BOUND_ADDONS || build.isEmpty() || systemBuild.isEmpty() || build == systemBuild
}

/**
 * The add-ons made for one system build: google-apps is made and published with every release (make_gapps_addon.sh),
 * and one made for another build is never offered or downloaded; pc-installd refuses it too (addon_other_build). The
 * google-apps add-on of 20261230-1648, downloaded by the first start setup of a 20261228-1403 install, stopped zygote
 * at every start (#687). Gemini, Chrome and the WebView only add files and go over any build.
 */
val BUILD_BOUND_ADDONS = setOf(GOOGLE_APPS_ADDON)

/** How many add-ons one update may bring (installd/src/addon.h, UPDATE_ADDONS_MAX); pc-installd refuses more. */
const val UPDATE_ADDONS_MAX = 6

/** The text in the person's language, else English, else whatever the list has. */
fun pickLanguage(texts: Map<String, String>, language: String): String =
    texts[language] ?: texts["en"] ?: texts.values.firstOrNull().orEmpty()

/** An add-on the list offers: not installed yet (installedVersion null), or installed with an older version. */
data class AddonOffer(val addon: CatalogAddon, val installedVersion: String?) {
    val isUpdate: Boolean get() = installedVersion != null
}

/**
 * updates.json "system": the one update for every edition (the microG edition, from 20261216-1540 on). requires names,
 * per running edition, the add-on that goes in with it in the same apply: the Google apps edition takes the microG
 * update with the google-apps add-on made for the same build.
 */
data class SystemFeed(val entry: CatalogEntry, val flavor: String, val requires: Map<String, String> = emptyMap())

/** The add-on an update must bring for the running edition, or null when it goes alone. */
data class UpdateRoute(val addon: CatalogAddon?)

/**
 * updates.json. system is what this updater reads for the system; updates (one entry per edition) is what updaters
 * up to 20261216-1540 read, frozen at that release. Patches are published for each build; add-ons apart.
 */
data class Catalog(
    val updates: Map<String, CatalogEntry>,
    val patches: List<CatalogEntry>,
    val addons: List<CatalogAddon> = emptyList(),
    val system: SystemFeed? = null,
)

/**
 * What the online list has for this system. isEmpty is about the system itself: add-ons are listed apart. companions
 * are the add-ons downloaded and applied together with the update, with one restart for all (Updates.findCompanions).
 */
data class Offer(
    val update: CatalogEntry?,
    val patches: List<CatalogEntry>,
    val addons: List<AddonOffer> = emptyList(),
    val companions: List<CatalogAddon> = emptyList(),
) {
    val isEmpty: Boolean get() = update == null && patches.isEmpty()
}

object Updates {
    /** The add-ons whose files the google-apps add-on carries too (installd/src/addon.c, INCLUDED_IN_GOOGLE_APPS). */
    private val INCLUDED_IN_GOOGLE_APPS = setOf("chrome", "webview")
    private const val GOOGLE_APPS_MARK = "product/etc/pc-addons/google-apps"

    /** The marks pc-installd reads for the edition (installd/src/source.c, FLAVOR_MARKS), relative to /system. */
    private val EDITION_MARKS = listOf(
        // The google-apps add-on over microG: still the microG edition, so it keeps getting the microG update.
        GOOGLE_APPS_MARK to "microg",
        "product/priv-app/Phonesky" to "gapps",
        "system_ext/priv-app/Phonesky" to "gapps",
        "priv-app/Phonesky" to "gapps",
        "product/priv-app/GmsCore" to "microg",
        "system_ext/priv-app/GmsCore" to "microg",
        "priv-app/GmsCore" to "microg",
    )

    /** microG's FakeStore also answers to the Play Store's package, so the edition is told by folders. */
    fun findEdition(isDir: (String) -> Boolean): String = EDITION_MARKS.firstOrNull { isDir(it.first) }?.second ?: "none"

    /** The google-apps add-on leaves its folder in the system it lays over. */
    fun hasGoogleAppsAddon(isDir: (String) -> Boolean): Boolean = isDir(GOOGLE_APPS_MARK)

    /**
     * The single update (updates.json "system") when its build is newer and this edition can take it, with the add-on
     * it needs; patches for this build not applied yet. The per-edition "updates" are for older updaters only.
     */
    fun findOffer(catalog: Catalog, running: RunningBuild, applied: List<Patch>, installed: List<Addon> = emptyList()): Offer {
        val feed = catalog.system?.takeIf { it.entry.url.isNotEmpty() && isNewer(it.entry.build, running.build) }
        val kept = GOOGLE_APPS_ADDON.takeIf { keepsGoogleApps(running, installed) }
        val route = feed?.let { findRoute(it, catalog.addons, running.flavor, kept) }
        return Offer(
            update = feed?.entry?.takeIf { route != null },
            patches = catalog.patches.filter { it.url.isNotEmpty() && it.build == running.build && !isApplied(it, applied) },
            addons = findAddonOffers(catalog.addons, running.flavor, installed, running.build),
            companions = feed?.let { f -> route?.let { findCompanions(f, it, catalog.addons, installed) } }.orEmpty(),
        )
    }

    /**
     * What goes in with the update, in the same apply and the same restart: the add-on its route brings (google-apps
     * made for the update's build), then every installed add-on that follows no build and that the list has newer
     * (gemini, Chrome, the WebView), so the person never restarts into the new system with the add-ons of before. An
     * installed add-on with no newer version stays as it is, and none of these holds the update back.
     */
    fun findCompanions(feed: SystemFeed, route: UpdateRoute, addons: List<CatalogAddon>, installed: List<Addon>): List<CatalogAddon> {
        val brought = listOfNotNull(route.addon)
        return brought + findRefreshes(addons, feed.flavor, installed, brought).take(UPDATE_ADDONS_MAX - brought.size)
    }

    /**
     * The installed add-ons that follow no build with a newer version in the list for flavor (the update's edition), the
     * newest of each name. A build-bound one comes through the route instead, made for the update's build. Chrome and the
     * WebView are left out while google-apps is installed or comes along: it carries their files.
     */
    private fun findRefreshes(addons: List<CatalogAddon>, flavor: String, installed: List<Addon>, brought: List<CatalogAddon>): List<CatalogAddon> {
        val hasGoogleApps = (installed.map { it.name } + brought.map { it.name }).contains(GOOGLE_APPS_ADDON)
        return findAddonOffers(addons, flavor, installed)
            .filter { it.isUpdate && it.addon.name !in BUILD_BOUND_ADDONS }
            .map { it.addon }
            .filterNot { hasGoogleApps && it.name in INCLUDED_IN_GOOGLE_APPS }
            .groupBy { it.name }.values
            .map { same -> same.reduce { newest, next -> next.takeIf { isNewerVersion(it.version, newest.version) } ?: newest } }
    }

    /**
     * The microG edition with the google-apps add-on (active, or waiting for a restart): its update must bring the
     * add-on made for the update's build, as the Google apps edition's does. An update that went alone kept the add-on
     * of the build before over the new system, which could stop at the boot animation (#735). A google-apps image the
     * installer wrote without its json (bundled) cannot be replaced by pc-installd, so it is left as it is.
     */
    private fun keepsGoogleApps(running: RunningBuild, installed: List<Addon>): Boolean =
        (running.googleApps || installed.any { it.name == GOOGLE_APPS_ADDON }) &&
            installed.none { it.name == GOOGLE_APPS_ADDON && it.isBundled }

    /**
     * How this edition takes the update: alone for the update's own edition, with the add-on requires names for
     * another one (made for the update's build, so the first start already has it); null when it cannot take it.
     * kept: the build-bound add-on this install has (google-apps), which the update's own edition takes along too,
     * made for the update's build; the update waits until the list has that one.
     */
    fun findRoute(feed: SystemFeed, addons: List<CatalogAddon>, flavor: String, kept: String? = null): UpdateRoute? {
        val name = feed.requires[flavor] ?: kept?.takeIf { flavor == feed.flavor }
            ?: return UpdateRoute(null).takeIf { flavor == feed.flavor }
        return addons.firstOrNull { it.name == name && it.url.isNotEmpty() && it.build == feed.entry.build }?.let(::UpdateRoute)
    }

    /**
     * Add-ons for this edition that are missing, or installed with an older version (an installed one without a version
     * is left alone). A build-bound add-on is offered only when made for systemBuild (CatalogAddon.isFor).
     */
    fun findAddonOffers(addons: List<CatalogAddon>, flavor: String, installed: List<Addon>, systemBuild: String = ""): List<AddonOffer> {
        val byName = installed.associateBy { it.name }
        return addons
            // The google-apps add-on carries Chrome and the WebView: with it installed their add-ons are not offered.
            .filter { !(it.name in INCLUDED_IN_GOOGLE_APPS && GOOGLE_APPS_ADDON in byName) }
            .filter { it.name.isNotEmpty() && it.url.isNotEmpty() && (it.flavors.isEmpty() || flavor in it.flavors) }
            .filter { it.isFor(systemBuild) }
            // An add-on that needs another one (gemini needs google-apps) is offered once that one is installed.
            .filter { it.requires.all(byName::containsKey) }
            .mapNotNull { offerFor(it, byName[it.name]) }
    }

    /** The installed add-ons that were added over name: pc-installd removes them together with it. */
    fun findDependents(installed: List<Addon>, name: String): List<Addon> = installed.filter { it.requires == name }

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

/** How a changelog line is laid out: a paragraph, a bullet, or a bullet under a bullet. */
enum class ChangeKind { PARAGRAPH, BULLET, SUB_BULLET }

/** The markdown the changelog uses: **bold** and `code`; a link keeps only its text. */
enum class ChangeStyle { PLAIN, BOLD, CODE }

data class ChangeSpan(val text: String, val style: ChangeStyle)

data class ChangeLine(val kind: ChangeKind, val spans: List<ChangeSpan>)

/**
 * One "### <version> <note>" section of the changelog. version is the release stamp (20261214-1847), note what
 * follows it ("(withdrawn)"), flavor the edition a note like "(microG edition)" names, or null for every edition.
 */
data class ChangelogSection(val version: String, val note: String, val lines: List<ChangeLine>, val flavor: String? = null) {
    fun isFor(edition: String): Boolean = flavor == null || flavor == edition
}

/** The "## Changelog" of the update list's README (github.com/mateusseiboth/lineage-pc-updates), newest first. */
object Changelog {
    private const val HEADING = "## Changelog"
    private val SECTION = Regex("""###\s+(\S+)\s*(.*)""")
    private val BULLET = Regex("""(\s*)[-*]\s+(.*)""")
    private val INLINE = Regex("""\*\*(.+?)\*\*|`([^`]+)`|\[([^\]]+)]\([^)]*\)""")
    private val STAMP = Regex("""\d{8}-\d{4}""")
    private val INCREMENTAL = Regex("""(\d{8})(\d{4})""")
    private val STAMP_FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd-HHmm")

    /** Release stamps are the build machine's clock (after_build_isos.sh, date +%Y%m%d-%H%M), GMT-4. */
    private val STAMP_ZONE = ZoneOffset.ofHours(-4)

    /**
     * A release is stamped after its build starts, up to half a day later; a rebuilt one was stamped up to an hour
     * before its build date. A build with no section in that window (one never released) has none.
     */
    private const val STAMP_EARLY_SECONDS = 3600L
    private const val STAMP_LATE_SECONDS = 13 * 3600L

    /** Headings that name one edition. */
    private val EDITION_NOTES = mapOf("microG edition" to "microg", "Google apps edition" to "gapps")

    /** The sections whose heading starts with a release stamp, in the README's order; empty without a changelog. */
    fun parse(readme: String): List<ChangelogSection> {
        val sections = mutableListOf<SectionReader>()
        readme.lineSequence().dropWhile { it.trim() != HEADING }.drop(1).takeWhile { !it.startsWith("## ") }.forEach { line ->
            SECTION.matchEntire(line.trim())?.let { sections += SectionReader(it.groupValues[1], it.groupValues[2].trim()) }
                ?: sections.lastOrNull()?.add(line)
        }
        return sections.filter { STAMP.matches(it.version) }.map { it.build() }
    }

    /** The section of the running system, when the changelog has one. */
    fun findInstalled(sections: List<ChangelogSection>, running: RunningBuild): ChangelogSection? =
        findInstalledVersion(sections, running, "")?.let { version -> sections.firstOrNull { it.version == version } }

    /** What changed after the running system up to the offered version, newest first; only the offered one when the running one is unknown. */
    fun findNews(sections: List<ChangelogSection>, running: RunningBuild, offered: String): List<ChangelogSection> {
        val installed = findInstalledVersion(sections, running, offered) ?: return sections.filter { it.version == offered }
        return sections.filter { it.isFor(running.flavor) && it.version > installed && it.version <= offered }
            .sortedByDescending { it.version }
    }

    /**
     * The running system's release stamp: its incremental as yyyyMMdd-HHmm when a changelog section or the offered
     * version (updates.json) has exactly that stamp, else guessed by time (older builds, whose incremental is
     * their build time and not the published stamp).
     */
    fun findInstalledVersion(sections: List<ChangelogSection>, running: RunningBuild, offered: String): String? =
        readStamp(running.incremental)?.takeIf { stamp -> stamp == offered || sections.any { it.version == stamp } }
            ?: guessInstalled(sections, running)?.version

    /** 202612141847 as 20261214-1847; null for anything else (eng.user on the oldest builds). */
    fun readStamp(incremental: String): String? =
        INCREMENTAL.matchEntire(incremental.trim())?.let { "${it.groupValues[1]}-${it.groupValues[2]}" }

    /**
     * The oldest section of the running edition stamped from an hour before its build (ro.system.build.date.utc)
     * to 13 hours after it.
     */
    private fun guessInstalled(sections: List<ChangelogSection>, running: RunningBuild): ChangelogSection? {
        val build = running.build.toLongOrNull() ?: return null
        val window = (build - STAMP_EARLY_SECONDS)..(build + STAMP_LATE_SECONDS)
        return sections.filter { it.isFor(running.flavor) && stampSeconds(it.version)?.let { stamp -> stamp in window } == true }
            .minByOrNull { it.version }
    }

    private fun stampSeconds(version: String): Long? =
        runCatching { LocalDateTime.parse(version, STAMP_FORMAT).toEpochSecond(STAMP_ZONE) }.getOrNull()

    /** **bold**, `code` and [text](url) in a line; the rest is plain text. */
    fun readSpans(text: String): List<ChangeSpan> {
        val spans = mutableListOf<ChangeSpan>()
        var at = 0
        INLINE.findAll(text).forEach { match ->
            spans += plain(text.substring(at, match.range.first))
            spans += styled(match)
            at = match.range.last + 1
        }
        spans += plain(text.substring(at))
        return spans
    }

    private fun plain(text: String): List<ChangeSpan> = listOfNotNull(text.takeIf { it.isNotEmpty() }?.let { ChangeSpan(it, ChangeStyle.PLAIN) })

    private fun styled(match: MatchResult): ChangeSpan {
        val (bold, code, link) = match.destructured
        val (text, style) = listOf(bold to ChangeStyle.BOLD, code to ChangeStyle.CODE, link to ChangeStyle.PLAIN).first { it.first.isNotEmpty() }
        return ChangeSpan(text, style)
    }

    /** The lines of one section: a bullet or a paragraph starts a line, the lines after it continue it up to a blank one. */
    private class SectionReader(val version: String, val note: String) {
        private val lines = mutableListOf<Pair<ChangeKind, StringBuilder>>()
        private var isOpen = false

        fun add(line: String) {
            val bullet = BULLET.matchEntire(line)
            when {
                line.isBlank() -> isOpen = false
                bullet != null -> start(kindOf(bullet.groupValues[1]), bullet.groupValues[2])
                isOpen -> lines.last().second.append(' ').append(line.trim())
                else -> start(ChangeKind.PARAGRAPH, line)
            }
        }

        private fun kindOf(indent: String) = ChangeKind.SUB_BULLET.takeIf { indent.length >= 2 } ?: ChangeKind.BULLET

        private fun start(kind: ChangeKind, text: String) {
            lines += kind to StringBuilder(text.trim())
            isOpen = true
        }

        fun build() = ChangelogSection(
            version, note, lines.map { (kind, text) -> ChangeLine(kind, readSpans(text.toString())) },
            EDITION_NOTES.entries.firstOrNull { note.contains(it.key, ignoreCase = true) }?.value,
        )
    }
}
