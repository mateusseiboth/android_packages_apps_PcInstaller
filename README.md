# PcInstaller

Installer for LineageOS for PCs (`lineage_pc_x86_64`, device tree `device/pc/pc_x86_64`). It runs inside the
live ISO session and installs LineageOS into a folder on a partition the computer already has; nothing is
repartitioned unless the person asks for it (format an empty disk, add a boot partition, a partition in free space,
or shrink a partition to make that space).

| Part | Where | What |
|---|---|---|
| `PcInstaller` | `src/`, `res/` | Compose (Material 3) app, privileged, platform certificate, `android.uid.system` |
| `PcInstallerCore` | `core/` | the app's logic in plain Kotlin: protocol client, install rules, screen state machine |
| `pc-installd` | `installd/` | root service in C: disks, mounts, copies, GRUB for UEFI and BIOS, boot entries, menus |

The service lives here, not in the device tree, because it and the app share one protocol and change together;
the device tree only adds both to `PRODUCT_PACKAGES`.

## What the app does

- **Live USB session:** install into a folder on a partition (UEFI or BIOS), update an install that is
  already in that folder (data kept), or remove it.
  - **Empty disk:** a disk with no partitions and no file system (and that is not the live drive) is offered as
    "Found an empty disk. Format it and use it?". The confirmation names the disk's model and size; it then writes a
    GPT table, a 512 MiB boot partition (FAT32, type EFI system partition) and the rest as an ext4 partition labeled
    `lineage`, and lists that partition for the install. The app checks that the disk is still empty right before it
    writes (it reads the disks again); pc-disksd's own check of the disk that holds the system is the second line.
  - **No boot partition (`no_esp`):** on a disk with a GPT or MBR table and no EFI system partition the form offers
    "Create the boot partition": 512 MiB in the free gap nearest the start of the disk, never by shrinking or moving
    a partition (`esp_no_space` when no gap of 260 MiB fits, or an MBR table has its four primary entries used). It
    is typed `C12A7328-...` on GPT and `0xef` on MBR; UEFI starts from either (#361).
  - **Free space (#361):** every unpartitioned gap of at least 1 GiB (primary space only; on MBR only while a primary
    entry is free) is a "Free space" tile under its disk. Clicking it asks "Create a partition for LineageOS?", naming
    the size and the disk; it then makes an ext4 partition labeled `lineage` over the whole gap through pc-disksd and
    opens its options, as if the person had picked it. On UEFI with no boot partition on any other disk, a 512 MiB
    boot partition is made first at the start of that gap. Before writing, the app reads the disks again and refuses
    a gap that changed (`partition_failed`), a full table, the live drive, or a gap smaller than the system, the
    smallest data and the margin (plus the boot partition); the tile already says when it is too small. Nothing
    else on the disk is touched.
  - **Make room by shrinking a partition (#574):** a partition pc-disksd can shrink (NTFS, ext4 and Btrfs on a GPT
    or MBR table, primary entries only; not a boot partition, the live drive or the running system; NTFS only when
    the build has `ntfsresize`, LIST's `shrinks=`) gets a "Resize..." button under its tile. It is never done unless
    the person asks for it. The button reads the partition's limits through pc-disksd's `RESIZE_INFO` (for NTFS,
    `ntfsresize --info`, which reads the whole volume) and opens a dialog in the style of GNOME Disks' Resize: the new
    size on a slider and as a number in GB, the free space it leaves for LineageOS, the smallest and largest sizes, and
    a warning to back up first (for NTFS also that Windows checks the partition on its next start). The size goes
    from the file system's minimum (plus 1%) to the partition's size less 1 GiB, cut to a whole MiB; it starts at
    32 GiB freed. "Resize" reads the disks again, refuses a partition that changed size or is no longer offered, then
    `RESIZE` shrinks the file system first (NTFS: a `--no-action` test run, then the real one) and the partition entry
    after it. The freed space then shows as a "Free space" tile under the disk, used as above. Refusals:
    `shrink_mounted` (mounted in Files or Disks), `shrink_no_room` (it cannot give 1 GiB), `ntfs_hibernated` (Windows
    hibernated or with Fast Startup), `ntfs_dirty` (Windows did not shut down cleanly or wants a disk check, also
    right after a shrink until Windows started once), `shrink_failed`. A BitLocker partition is not offered. FAT32 and
    exFAT cannot shrink: there is no tool for them in the tree (pc-disksd README, "Limits").
  - **Keep the settings:** a checkbox on the install screen (on by default, live installs only). See "Keep the
    settings" below.
  - **Include Google apps:** a switch on the install screen (live installs only; on by default when the USB drive has
    the add-on, see below, otherwise off: it is a download of several hundred MB, and the first start setup offers the
    same add-on). When it is on, the new install gets the
    `google-apps` add-on in its `addons/` before its first start, written exactly as System updates > Add-ons writes
    it, so the first start already has Google Play services, the Play Store and the Google apps, and updates keep it
    (the install reads as `microg` with the add-on, like any install that added it later). The add-on must be the one
    made for the live system's build (`build` of the list entry and of its `addon.json` equal to
    `ro.system.build.date.utc`); one made for another build is never taken. Where it comes from:
    - **The USB drive:** a `google-apps-*.zip` in `lineage-pc-addons/` at the root of the partition that holds the live
      system (the same folder pc-init lays over the live session, see the device README, "Google apps in the live
      session"). pc-installd looks there itself (`INFO stick_google_apps=`, the image size, 0 without one) and the
      hint says it is copied from the drive. A drive that is only the ISO (written with dd or Etcher) has no such
      folder; then the add-on is downloaded.
    - **A download:** "Continue" fetches the online list and looks up the add-on for this build; without a connection
      the form says "Could not get the Google apps. Connect to the internet, or turn off Google apps." and a list
      without one for this build says to turn the switch off and add the apps after the first start. Like every error
      note (`ErrorNote`), it is scrolled into view and read out by TalkBack when it appears, and each press of
      Continue clears the last one first, so pressing again speaks it again (#603). While the page works, the spinner
      next to the turned off button is read as "Please wait". "Install" then downloads
      the zip (into the app's files, which is RAM in the live session; Cancel keeps the part for a retry), checks size
      and sha256 like System updates, and only then starts the install with the zip's descriptor. A failed download
      returns to the review with a dialog: press Install to try again, or "Install without them".
    - The add-on step never fails the install. When it could not be written the install finishes anyway and the last
      screen says "Google apps were not added. Add them on the first start or in System updates."
- **Window:** a centered, adaptive container (`ui/components/Shell.kt`): a step rail on the left (Welcome, Disk,
  Options, Review, Install) on wide windows, the same steps as a header with a progress bar on narrow ones. Disks
  are cards with a size bar of their partitions; Back is bottom left and the main action bottom right; Esc goes
  back, Enter does the main action, arrows and Tab move the focus. Screens slide on the step direction (about
  300 ms) and stand still when the animator scale is 0. Same look and colors as Files and Disks.
- **Installed system:** the app is "System updates" (launcher, and Settings > System > "System update") and
  opens on its updates screen, under a line naming the installed system by its release stamp and edition
  ("Installed system: version 20261216-1540, edition with microG."). The stamp is `ro.build.version.incremental`
  (BUILD_NUMBER, set from the stamp of the update and ISO file names) as YYYYMMDD-HHMM, the build date on builds
  without one; with the google-apps add-on the edition reads "edition with microG and Google apps". Settings >
  About > Version shows the same stamp. Package format and daemon side:
  `device/pc/pc_x86_64/docs/UPDATES.md`.
  - **Check for updates:** fetches the online list,
    `https://raw.githubusercontent.com/mateusseiboth/lineage-pc-updates/main/updates.json` (format in that
    repository's README). It offers the one update of the list, `system` (the microG edition, for every
    install), when its `build` is newer than the running `ro.system.build.date.utc`, it has a `url` and the
    running edition can take it (`Updates.findRoute`): the microG edition alone, the Google apps edition (`gapps`)
    only together with the add-on `system.requires.gapps` names (`google-apps`) and only when the list has that
    add-on with the same `build`; otherwise no update is offered. It also offers the patches whose `build` is the
    running one and that are not applied yet (same name and version). The per-edition `updates` object is what
    updaters up to 20261216-1540 read; it stays frozen at that release, and this updater ignores it.
    **The Google apps edition moves to the microG edition with Google's apps kept:** "Download" fetches the
    update and then the add-on (`files/downloads-addon/`), after checking that both fit in the app's folder
    (`download_no_room`); a failed or cancelled download applies nothing. Then one `APPLY_PACKAGE` carries both
    (below), so the first start of the new system already has Google Play services, the Play Store and the
    Google apps with their data (same GSF ID). From then on the install reads as `microg` (the add-on's folder)
    and gets the update without it, and add-on updates in Add-ons.
    **The add-ons come with the update (#790):** every installed add-on that follows no build (`gemini`, `chrome`,
    `webview`) and that the list has with a newer `version` for the update's edition is downloaded with the update and
    goes in the same `APPLY_PACKAGE`, so one restart brings the new system and its newer add-ons
    (`Offer.companions`, `Updates.findCompanions`; at most `UPDATE_ADDONS_MAX`, 6). An installed add-on with no newer
    version stays as it is, a bundled one or one without a version is left alone, `chrome` and `webview` are left out
    while `google-apps` is installed or comes along, and none of them holds the update back. They still go over any
    build on their own too (Add-ons). The update's tile says which add-ons it also updates, and its size counts them.
    Each add-on downloads into its own folder (`files/downloads-addon/<name>/`); anything else in that folder is
    deleted when a download starts. "Download" saves the file in the app's files
    (`files/downloads/package.tar`, one file at most, with `package.source` holding its url and sha256), shows
    received and total size, speed over the last seconds and time left, checks size and sha256 over the whole
    file, and goes on as a picked file. Otherwise: "Your system is up to date.", or a plain message when the
    list or the download cannot be reached.
  - **What's new (#364):** the changelog is the "## Changelog" of the same repository's `README.md` (fetched
    raw from the same branch as `updates.json`, after a check that found the list, or when an update file is
    opened). Each `### <stamp>` section (`20261214-1847`, optionally followed by a note such as
    `(withdrawn)` or `(microG edition)`, which limits it to that edition) holds bullets, nested bullets and
    paragraphs with `**bold**`, `` `code` `` and links (shown as their text). The offered update tile and the
    update file screen have a "What's new" button that opens the sections newer than the running system up to
    the offered version, newest first, in a dialog that scrolls. When the system is up to date, "What's new in
    this version" opens the running version's section. The running version is `ro.build.version.incremental`
    read as `yyyyMMdd-HHmm` (`build-all.sh` sets `BUILD_NUMBER` to the release stamp, so 20261214-1847 has
    `202612141847`) when a changelog section or the offered version has exactly that stamp
    (`Changelog.findInstalledVersion`, core). Older builds carry their build time there (or `eng.<user>`), not
    the published stamp, so their section is told by time: the oldest section of their edition stamped from
    1 hour before to 13 hours after `ro.system.build.date.utc`, reading stamps as GMT-4 (the build machines'
    clock). For those, two releases of one build, or one stamped within that window of the previous build,
    make it show one section more; a build with no section shows only the offered one. When the README cannot
    be fetched or has no matching section, the button is not shown and nothing else changes.
  - **Add-ons online:** the same list has an `addons` array. After "Check for updates", the Add-ons card offers
    the entries that are not installed, or installed with an older `version` (an installed add-on that has no
    version is left alone), skipping those whose `flavors` do not include the running edition. Install or Update
    downloads the zip like an update, checks its size and sha256, and goes on as a picked add-on file. `title`
    and `description` are a text or an object per language (`{"en": "...", "pt": "..."}`).
    - **Resume:** a download that stopped (network error, Cancel, app closed) continues from the bytes already
      saved with a `Range` request when the server answers 206, and starts over on 200 (or after 416). Only
      the same package resumes (same url and sha256); a file that fails the final check is deleted.
    - **Slow mirror:** when a connection stays under about 200 KB/s for 20 s (after a first 5 s window), or
      sends nothing for 20 s, the app drops it and asks the original url again, so SourceForge picks another
      mirror, resuming with `Range`. After three such switches it keeps the mirror it gets.
    - **Cancel** stops the download and keeps the partial file for the next "Download".
  - **Install from a file:** "Choose the update file" opens the system file picker (every file type: a `.tar` a
    browser saved as `application/octet-stream` is offered too, and pc-installd tells the file by its first bytes;
    the picker has a Cancel button from the device's DocumentsUI overlay, #606/#709); pick the
    `lineage-pc-update-*.tar` downloaded from SourceForge. The app shows its version, the installed system,
    the edition (with Google services, microG, or without) and its size, or a plain message when it is for
    another edition or the file is damaged or not signed by this build's key. "Install update" shows the
    progress, then "Restart to finish the update".
  - **Patches:** the applied patches (name, description, version), each with "Remove" (after a confirmation;
    restart to finish). "Apply a patch" picks a `lineage-pc-patch-*.tar` the same way; a patch made for
    another build is refused with "This patch is for another version of the system."
  - **Free up space (#709):** shown when the install keeps previous systems. It names what they take (`PREVIOUS`) and
    "Remove previous systems" deletes them after a confirmation (`DROP_PREVIOUS`): `system.old.img` or `system.old/`,
    plus `kernel.old` and `initrd.old.img` unless an update is staged (the next start makes the current system the
    previous one, started with them) or a patch replaced them (`REMOVE_PATCH` puts them back). Never the running
    system, the data, a staged update, patches, add-ons or the loaders; refused while the previous system is the one
    running (`previous_running`). Every menu gets the install's entry again, so "previous system" leaves it (it
    stays, for after the restart, while an update is staged).
  - **Update from a USB drive:** plug in a newer live USB drive, the app finds it, shows the installed and the
    new version, and updates the running install in place (data kept).
  - **Startup menu:** "Manage the startup menu" opens a page with every entry of the GRUB menu: each LineageOS
    install found (by its `install-<id>.id`, in the folder its menu entry names or one folder down on any
    partition), marking the one in use, and the other systems (Windows, other Linux). For each entry:
    "Start by default", "Hide" / "Show", and for an install other than the running one "Remove" after a
    confirmation that it cannot be undone: the install's files and folder go (`UNINSTALL`'s rules: files the
    user put there stay), or only its menu entry when its folder was not found. The time the menu waits is
    3, 5, 10 or 30 seconds. "Restart to this system" (any other system the menu shows, when every menu's GRUB
    can write `grubenv`, the same condition as remembering the last choice) asks once, then pc-installd writes
    `next_entry` and the computer restarts: GRUB starts that entry and empties `next_entry` with `save_env` before
    it starts anything, so the starts after that go back to the usual default. On a tablet without its keyboard it is
    the way to start another system. pc-installd keeps these choices in every menu directory (`boot-menu.conf`) and
    applies them each time it rebuilds a `grub.cfg`, so installs, updates, patches and removals keep them.
    Two more choices depend on the GRUB that sits on the ESP (see "The loaders on the ESP"): "Remember the last
    choice" and "Text size" (Automatic, Small, Medium, Large, Extra large: 16, 24, 32, 40 px) with a "Use the menu theme" switch under it (`theme=0` in `boot-menu.conf`; off with the size on Automatic keeps the plain firmware-console menu, off with a chosen size keeps that font without the theme). Both are offered only
    when every ESP's GRUB has `save_env` / the built-in fonts; an older install gets them after an update that
    carries the loaders.
    "Kernel options" (`options=` in `boot-menu.conf`, up to 255 characters, the same characters as an entry's
    parameters) is the supported place for the person's own kernel options (`i915.enable_psr=0
    i915.enable_dc=0`): every rebuild appends them to the kernel line of each install's own entry, of its
    previous system and of its entry without KernelSU (and of the copies), before the entry's own `params=`; safe graphics,
    without system changes and debug start as they are. A PC that needs `nouveau.modeset=0` (there is no NVIDIA entry any more) puts it here. Kernel arguments need nothing from GRUB, so they work with any GRUB on the ESP. Options typed
    into `grub.cfg` by hand are not imported (an older grub.cfg made that bring pc.previous=1 into the normal
    entry): they are lost on the next rebuild, so type them in the startup menu page.

  **The loaders on the ESP.** An update or patch may carry a `bootloader` member (`make_update.py --bootloader`:
  a ustar of `shimx64.efi`, `mmx64.efi`, `grubx64.efi` and the builder's `.der`). After the commit pc-installd
  refreshes `EFI/LineageOS` on every ESP that has our menu (`bootfiles.c`): it checks that the files are signed
  x86-64 EFI programs and that the `.der` is the one already on the ESP (another builder's key: left alone), writes
  each file to `NAME.tmp` and renames it, keeps what it replaces in `EFI/LineageOS/backup/`, puts everything back if
  a write fails, and also refreshes `EFI/BOOT` when that holds our loader. It reads nothing of other systems. The
  update stands whatever the result is; the final `OK` carries `loaders=updated|same|not_ours|other_key|bad|failed`.
  What the GRUB can do is read from its binary (`save_env`, `fonts/pc-<px>.pf2`, `theme/icons/lineage.png`), so
  `grub.cfg` only gets `save_env` lines, the font and the theme where that GRUB has them (#200, #203). The text size
  follows the panel's short side (`/sys/class/drm`, `display.c`): up to 1200 px the firmware console stays, 24 up to
  1600, 32 up to 2159, 40 above; the person's choice wins. The fonts and the theme (the capybara, entry icons) are in
  the signed GRUB's memdisk (`iso/build_iso.py`, `iso/grub_theme.py`). `pc-installd --grub-menu DIR PANEL_PX` writes
  that `grub.cfg` on the host; `iso/test_grub_menu.py` shows it in QEMU.

  Each package command reopens the file and sends its descriptor with the command line
  (`LocalSocket.setFileDescriptorsForSend`, cleared right after the write); `APPLY_PACKAGE` carries the app's
  language tag (`locale=pt-BR`) for the boot screen that finishes an update. The edition is read like
  pc-installd reads it (`Phonesky` or `GmsCore` under `/system`), the build from `ro.system.build.date.utc`.

  **Replaces LineageOS's Updater.** `Android.bp` declares `overrides: ["Updater"]`, so the image leaves
  `org.lineageos.updater` out. The `UpdatesEntry` alias (launcher entry of an installed system) also answers
  `android.settings.SYSTEM_UPDATE_SETTINGS`, which Settings resolves for its own "System update" entry in
  Settings > System; there is no separate injected Settings tile, so the entry appears once. `LauncherEntry`
  disables the alias in the live session, where Settings then hides that entry.

## Welcome tour

The live session also shows a short welcome tour ("Welcome tour" / "Tour de boas-vindas", `src/.../tour/`): nine
pages about the live session, the Google apps (how to add them, and the Play Store and Google certification:
register the device ID from Diagnostics > Google certification, with the first start setup's words), Linux, where
to install, updates, keyboard and mouse,
getting help, and a last page with **Install now** (opens this app's installer and closes the tour) and **Keep
trying live** (closes it). Arrows, Page Up and Page Down move between pages, Home and End jump to the first and
the last, Esc closes; the pages also swipe and the dots are clickable. Texts in English, Portuguese, Polish,
Russian and Chinese; screen names inside the texts are the ones those screens show in each language. The first and
last pages show the installer's capybara; the other illustrations are drawn in code (`TourArt.kt`) with the
theme's colors, so they follow the wallpaper and dark mode.

- **Only in the live session.** `TourActivity`, its launcher alias `TourEntry` and the job `TourOpenJob` are
  `enabled="false"` in the manifest; `LauncherEntry` turns them on at boot when the kernel command line has
  `pc.live=1` and off otherwise, so an installed system has no tour entry and never opens it.
- **Opens by itself once.** The live session has no first start setup (SetupWizard's `LiveSession` skips it and
  shows the home screen), so at `BOOT_COMPLETED` of the person's user (not the headless user 0) `LiveTour`
  schedules `TourOpenJob` 4 seconds later, for the launcher to be up, without holding the boot broadcast. The
  app runs as `android.uid.system`, which may start an activity from the background
  (`BackgroundActivityStartController`, "Important callingUid"). A `shown` flag in the app's own preferences
  (`live_tour`) keeps it to one time: a live session in RAM starts with empty data, so it opens on every boot; a
  persistent stick keeps the flag and opens it only the first time. The launcher entry stays for later.

## What an install produces

```
<partition>/<folder>/            folder: default lineage (kernel argument pc.src=)
    kernel, initrd.img           from the live ISO
    system.img  or  system/      the image, or its files extracted (Linux file systems only)
    data.img    or  userdata/    sparse ext4 image of the chosen size, or a folder (Linux file systems only)
    install-<id>.id              random id, kept by updates; GRUB and pc-init (pc.id=<id>) find the folder by it
    system.old.img / system.old/ the previous system, after an update
    kernel.old, initrd.old.img   the kernel and initrd before the last update or kernel patch
    system.new.img / system.new/ an update from a package, staged; pc-init puts it in place on the next boot
    update-locale                the app's language for pc-init's update screen
    patches/NAME.img, NAME.json  a patch's overlay image and manifest (plus replaced_kernel/replaced_initrd)
    addons/NN-NAME.img, .json    add-ons laid over the system (the install's Google apps choice, System updates)
    misc.img                     made by pc-init: the bootloader message Erase all data leaves for the next boot
                                 (device README, "Factory reset"); new data removes it, uninstall too

`data.img` is made with ext4's `encrypt` and `verity` features, which alone encrypt nothing. New data is encrypted
(file-based encryption, each person's files protected by their PIN or password) only when the person turned on
**Encrypt data** on the install screen (off by default, new data only; offered for a data image and for a `userdata/` folder on an ext4 partition, hidden for
other file systems): `INSTALL` then writes an empty `metadata/pc-encrypt` in the install folder, which the system
reads at boot. For a folder on ext4 the installer first unmounts the partition, runs `tune2fs -O verity` on it (fs-verity,
which Play needs to install apps with a v4 signature, #311), or `-O verity,encrypt` when encryption was asked (the
`sys_ops` call `enable_features`), and mounts it again; if that fails the install stops with `data_failed` when
encryption was asked, and goes on without verity otherwise (the system then falls back, see the device README). The same request on
another file system writes no marker. Data kept from an earlier install stays as it was (see the device README,
"Data encryption").

UEFI
<ESP>/EFI/LineageOS/shimx64.efi  shim, signed by Microsoft (from the live ISO)
<ESP>/EFI/LineageOS/mmx64.efi    MokManager, which shim starts to enroll a key
<ESP>/EFI/LineageOS/grubx64.efi  GRUB built by build_iso.py (prefix /EFI/LineageOS), signed with the builder's key
<ESP>/EFI/LineageOS/ENROLL_THIS_KEY_IN_MOKMANAGER.der  the builder's public key, for MokManager
<ESP>/EFI/BOOT/{BOOTX64.EFI,grubx64.efi,mmx64.efi}  shim as BOOTX64.EFI with GRUB and MokManager next to it,
                                 only when BOOTX64.EFI did not exist or is ours (see below)
Boot#### + BootOrder             UEFI entry "LineageOS" starting shimx64.efi, first in the boot order (reused on
                                 reinstall; the older entry that started grubx64.efi directly is removed)

32-bit UEFI on a 64-bit PC (fw_platform_size 32: Bay Trail tablets, #762), besides the above
<ESP>/EFI/LineageOS/grubia32.efi GRUB for i386-efi from the live folder, unsigned (no 32-bit shim, so Secure Boot
                                 off); it starts the 64-bit kernel and reads the same grub.cfg
<ESP>/EFI/BOOT/BOOTIA32.EFI      the same GRUB, only when BOOTIA32.EFI did not exist or is ours (identical to
                                 EFI/LineageOS/grubia32.efi); removed with the last menu
Boot#### + BootOrder             the entry "LineageOS" starts grubia32.efi instead of shimx64.efi
                                 Updates do not replace grubia32.efi yet; the menus only use what both GRUBs can do.

BIOS
sector 0 of the target disk      GRUB's boot.img; partition table and disk id kept, old boot code saved
core.img                         in the GPT BIOS boot partition, else the free sectors before the first
                                 partition (from LBA 34 on GPT, LBA 1 on MBR)
<partition>/pc-grub/i386-pc/     GRUB's modules; core.img finds /pc-grub/grub.cfg and loads them from here
<partition>/pc-grub/mbr-<disk>.bak  the boot code GRUB replaced
(a UEFI install on a GPT disk writes the same, when safe: "GRUB for BIOS next to UEFI" below)

Every menu directory (EFI/LineageOS, pc-grub)
    entries/<id>.cfg             one per install: its entry plus a submenu with safe graphics (nomodeset)
                                 , the previous system (pc.previous=1, with kernel.old/initrd.old.img when kept;
                                 --id lineage-<id>-previous, for the start check), without KernelSU (pc.ksu=0:
                                 pc-init loads KernelSU's module on every other start; --id lineage-<id>-noksu, so
                                 the kernel options reach it), without system changes (pc.rw=0: pc-init leaves out
                                 what root wrote to the system, system-rw/ in the install folder)
                                 and adb over the network (androidboot.pc.adb=1: a root shell from the PC itself
                                 through adb connect 127.0.0.1:5555)
    grub.cfg                     rebuilt from all entries + the other systems found + (UEFI) firmware settings
    boot-menu.conf               the startup menu page's choices (timeout=, default=<id>, hidden=<id>, menu=, remember= (kept in a 1024-byte `grubenv` next to grub.cfg, created by pc-installd on ext4/vfat only; the entries call `save_env` only when that file exists), title=, params=, copy=, order= and options= lines),
                                 written into every menu directory; a new menu directory gets a copy
    grubenv                      also the start check's counts, lineage_<id>_tries (kept while the file is whole),
                                 and next_entry ("Restart to this system", SET_NEXT_BOOT); kept in every menu
                                 GRUB can write (ext4/vfat, and on UEFI a GRUB with save_env)
```

**The start check** (like ChromeOS's slot tries; `grubcfg.h`). An update (`APPLY_PACKAGE` of an update, or an install
over an installed system) sets `lineage_<id>_tries=0` in the `grubenv` of every menu that keeps one. Only menus whose
GRUB can write `grubenv` count (ext4/vfat, and on UEFI a GRUB with `save_env`); elsewhere the menu is as before. In such
a menu the install's own entry (not its copies) turns 0 into 1 and anything else into 2 with `save_env` before it
starts the kernel, and passes the count as `androidboot.pc.tries`. Once Android reaches `sys.boot_completed`, init runs
`pc-installd --boot-done` (`pc-installd.rc`, only when `ro.boot.pc.tries` is 1 or 2), which removes the variable from
every menu and then writes the install's entry again with its own build's variants: the update was written by the
pc-installd of the system before it, so a variant a build dropped (the NVIDIA one, which started with
`nouveau.modeset=0` and left a desktop with only an NVIDIA GPU without a screen) leaves the menu at the first start
that completes, not after one more update. A failed rewrite only logs (dmesg, `pc-installd:`). When the count is 2 and the install's entry is the default, `grub.cfg` starts
`lineage-<id>-more>lineage-<id>-previous` instead and prints "The last start didn't finish. Starting the previous
system." (5 seconds where the GRUB has `sleep`). The previous system's entry passes the count as
`androidboot.pc.fallback`; with 2, PcInstaller (`StartCheck`) posts a notification on every start until the person
picks "Restart and try again" (`SET_BOOT_TRIES state=retry`: the count goes back to 0, then a restart) or "Keep this
system" (`state=keep`: the previous system goes on starting, without the message). Picking the install's entry in
the menu tries the new system again; a start that completes ends the count. An install without a previous system,
or whose entry was written before the start check, is not counted. Changing the startup menu's settings keeps the
counts (only the remembered choice is cleared).

**Menu ids.** Each install's entry is `--id lineage-<id>`, each other system's `--id other-<16 hex>` (FNV-1a of
its file system UUID and loader path, so it stays the same across scans). `set default=` names one of them: the
default chosen on the startup menu page when that entry is in this menu and not hidden, else the install just
written, else the menu's current default, else the first install. Hidden entries keep their `entries/<id>.cfg`
(they still count as installs) but are left out of `grub.cfg`; the running install cannot be hidden.

**The fallback path is ours** when EFI/BOOT holds our GRUB: `EFI/BOOT/grubx64.efi`, or (installs from before
shim) `BOOTX64.EFI` itself, identical to `EFI/LineageOS/grubx64.efi`. Never by shim alone: other systems put the
very same Microsoft-signed shim there. Ours is replaced on every install and removed with the last menu.

**One menu for every install.** An install adds its `entries/<id>.cfg` to every menu directory on the
computer and rebuilds each `grub.cfg`, so whichever GRUB starts lists every install; an update replaces only
its own entry; a removal deletes it, and the last removal takes GRUB with it (EFI directory, our fallback
loader, the UEFI entry, or the BIOS boot code put back from the backup).

**Other systems.** UEFI menus chainload Windows Boot Manager (`EFI/Microsoft/Boot/bootmgfw.efi`) and other
Linux loaders (`EFI/<distro>/shimx64.efi`, `grubx64.efi`, `EFI/systemd/systemd-bootx64.efi`) found on any ESP.
BIOS menus chainload the boot sector of partitions holding `bootmgr`/`ntldr` (Windows) and open other
Linux GRUB menus (`boot/grub2/grub.cfg`, `boot/grub/grub.cfg`, ...) with `configfile`. Each is found by its
file system UUID, which pc-installd reads from the superblock the way GRUB prints it.

File system rules: ext4, F2FS and Btrfs take every form; NTFS (`ntfs3`), exFAT and FAT32 take only
`system.img` + `data.img` (FAT32 also caps each file below 4 GiB). Disks formatted without a partition table
are listed like partitions. BitLocker, LUKS, LVM, RAID members, swap, ISO 9660 and unknown partitions, and
every partition of the live USB stick, are refused with a one-sentence reason.

BIOS needs room for core.img (255 sectors): disks partitioned in the last 15 years leave 1 MiB before the first
partition. Only a disk whose first partition starts at sector 63 (or a disk with 4 KiB sectors, which BIOS
cannot boot from) is refused (`no_boot_room`). An MBR entry with no sectors is not a partition, whatever its type
byte (as the kernel reads it), so a stray entry never closes the gap.

**GRUB for BIOS next to UEFI** (#237). Some firmware (a Dell OptiPlex 390 with SATA in ATA mode) lists the UEFI
entry but cannot read the disk in UEFI, while Legacy works. So a UEFI install also writes GRUB for BIOS on the
target disk (`save_bios_next_to_uefi` in `install.c`), and the same disk then starts in either mode without a
reinstall: boot.img in the protective MBR's boot code (partition entry and disk id kept, the old code saved as
`pc-grub/mbr-<disk>.bak`), core.img in the GPT BIOS boot partition (`21686148-6449-6E6F-744E-656564454649`), and
`pc-grub/` on the target partition. That BIOS menu is kept like every menu directory, so it lists the same installs
and startup menu settings as `EFI/LineageOS/grub.cfg` (with the BIOS way of starting other systems, no firmware
settings entry). It is done only when all of these hold, else skipped and the reason logged
(`pc-installd: BIOS boot next to UEFI on <disk>: ...`, stderr, sent to dmesg by `stdio_to_kmsg`); the install goes
on either way:
- the target disk is not removable: no `removable` media flag, no `/usb` in its sysfs path, not an SD card;
- it is GPT with 512-byte sectors;
- its first sector holds no boot code (all zero), or GRUB's that we wrote (a `pc-grub/` on that disk). Another
  system's code, including another GRUB, stays: a BIOS-mode install keeps its current rules (save and replace);
- core.img fits a BIOS boot partition, or else the gap after the GPT entries, only when nothing is written from
  LBA 34 to the first partition (or to 1 MiB, if that partition starts later). A gap we filled ourselves is reused.

The last removal puts the saved code back (`restore_bios_boot`) and clears the core.img its boot code pointed at,
only when that lies wholly in the gap before the first partition (never inside a partition), so the gap is unused
again for the next install. Uninstall reads the target's own `pc-grub/` from its read-write mount, since the kernel
refuses the scan's second, read-only mount of it.

An update removes `system.old*`, renames the system to `system.old*`, writes the new one and puts the old one
back if that fails. It keeps the kernel and initrd it replaces as `kernel.old`/`initrd.old.img` (a new install
drops stale ones), and both drop the patches and any staged update. A removal deletes only the files an install
and its system write (including pc-init's `metadata/` and `addons/`); other files in the folder stay.

**Update and patch packages** (format: `device/pc/pc_x86_64/docs/UPDATES.md`). pc-installd reads the package
strictly front to back from the descriptor the app passes (a pipe works): `manifest.json`, `manifest.sig`
(RSA-SHA256 checked against `EFI/LineageOS/ENROLL_THIS_KEY_IN_MOKMANAGER.der` on the ESP of the install's disk,
else the first ESP that is not on the live USB drive), then each listed file, whose size and sha256 are checked as it streams. Every file is
written as `*.tmp` and renamed only once the whole package checked out; images are decompressed (zstd) as they
arrive, zero blocks left as holes, and checked against `image_sha256`. An update becomes `system.new.img`, or for
an extracted install the image's files copied into `system.new/` (through a read-only loop mount); a patch
becomes `patches/NAME.img` and `NAME.json`. A new kernel or initrd moves the current one to `kernel.old`/
`initrd.old.img` (a second kernel patch keeps the first one's `kernel.old`), and the install's GRUB entry is
rewritten. The flavor comes from the running system's files: `priv-app/Phonesky` (the Play Store) is `gapps`,
`priv-app/GmsCore` without it is `microg`, otherwise `none` (microG's FakeStore also calls itself
`com.android.vending`).

The kernel command line is the live ISO's `kernel_cmdline()` (`build_iso.py`) plus `pc.id=<id>`:
`androidboot.hardware=pc firmware_class.path=/vendor/firmware console=tty0 loglevel=4 printk.devkmsg=on
pc.src=<folder> pc.id=<id> quiet`. There is no `androidboot.selinux`: SELinux enforces. An install made before
gets the new line at the first completed start after its update: the previous system's pc-installd writes the
update's entry, and the start check (`--boot-done`) writes it again with the new build's line. Someone who needs
SELinux permissive to start (to collect the denials) adds `androidboot.selinux=permissive` by hand (`e` on the
entry, or Startup menu > Kernel options); the live ISO has a debug entry for it.

## How pc-installd finds the systems

**Live session.** pc-init mounts the ISO's partition at `/mnt/src`, loop-mounts `<folder>/system.img` as
Android's root and switches root, which hides `/mnt/src`. pc-installd reads `pc.live=1` and `pc.src=` from
`/proc/cmdline`, takes the device of `/` from `/proc/self/mountinfo` (a loop device), asks the loop device for
its backing device (`LOOP_GET_STATUS64`) and mounts that partition again, read-only, at `/mnt/pc-installd/src`.
With add-ons from the USB drive laid over the live session, `/` is an overlay with no device: the loop device whose
`loop/backing_file` (sysfs) ends in `/<folder>/system.img` is taken instead. The partition holding the live system
(the source, or behind the ISO's loop device for an ISO file on Ventoy) is mounted at `/mnt/pc-installd/stick` only to
look into `lineage-pc-addons/`, read-only or, when pc-init keeps it read-write for the boot logs, read-write.
The ISO must hold `<folder>/{kernel,initrd.img,system.img,grubx64.efi,shimx64.efi,mmx64.efi,
ENROLL_THIS_KEY_IN_MOKMANAGER.der,install-live.id}` and `<folder>/grub-pc/{boot.img,core.img,i386-pc/}`; an install on
32-bit UEFI also needs `<folder>/grubia32.efi`.

**Installed system.** `pc.src=` and `pc.id=` come from `/proc/cmdline`; the install's partition is the device
behind `/` (through its loop device for `system.img`). A live USB drive is any other partition holding
`lineage/install-live.id`; its version is `ro.build.date.utc` / `ro.lineage.display.version` from the
`system/build.prop` inside its `system.img`, compared with `/system/build.prop`. The running install can be
updated (the loop device keeps the old image open until the reboot) but not removed.

Android does not mount efivarfs; pc-installd mounts it on `/sys/firmware/efi/efivars` before reading
`SecureBoot` or writing boot entries. A partition that cannot be mounted read-only to measure its free space
(Windows hibernated or with Fast Startup) is listed with `reason=mount_failed`. The mount is tried twice, with a short
wait between them: a file system made seconds ago, or a drive still spinning up, may not mount at the first try. The
Windows hint belongs to `ntfs`, `exfat` and `bitlocker` only; any other file system that will not mount is
`reason=mount_failed_generic`.

**Live drive in a USB enclosure (#272).** An SSD in a USB enclosure can take a while to show up (the bridge spins up,
sysfs and the loop device are not ready at the first call). pc-installd used to keep the first failed look for the
live source for good: the live disk was then never marked as the source, and its partition (it holds
`lineage/system.img` and `install-live.id`) was offered as a normal target, which made the form say that LineageOS is
already in the folder. Now a failed look is not kept: the next request looks again (up to 8 failures); the live disk
is marked as the source as soon as it is found, even when it cannot be mounted yet; while it is not found, any
partition that holds `lineage/install-live.id` is taken for a live medium and never a target, and so is every other
partition on its disk; and a partition is matched to its disk by name (`sdb1`, `nvme0n1p2`) as well as by the disk the
kernel reports.

**An old copy of the live folder on another disk.** Once the medium the live system booted from is found (the loop
device behind `/`), it is the only live drive: a `lineage/install-live.id` on any other disk is a copy (the ISO's
files copied to a Linux partition, an earlier try) and does not make that disk the live drive. Before, the marker made
the whole internal disk of an HP Pavilion "the LineageOS USB drive", with its three partitions greyed out, while it
was booted from a stick. The marker only decides when the boot medium cannot be found. The ISO's id is always `live`,
so it cannot tell two live folders apart.

**The live drive behind two loop devices (#435).** pc-init mounts a stick written with the ISO through a loop device on
the whole disk (#510), and an ISO file (Ventoy) through one on its partition, so the system's loop device reads a file
on another loop device. The live drive is the disk at the end of that chain (up to four loop devices), followed
through each loop device's backing device. pc-installd used to stop at the first loop device: the live drive was
`loop0`, none of the stick's partitions was marked as the source, and on a target disk without an ESP the stick's own
EFI partition was taken for the ESP. The kernel refused to mount it, and the UEFI install ended with `esp_failed`
after copying the whole system. The source is still mounted from the first loop device, the one the ISO's file system
is on.

A loop device's backing device is `lo_rdevice` of `LOOP_GET_STATUS64` when its backing file is a device node, and
`lo_device` (the device of the file system holding the file) otherwise. pc-init's loop device on a whole stick reads the
node `/dev/sdX`, whose `lo_device` is the tmpfs of `/dev` (major 0, no block device): reading only `lo_device` still ended the
chain at `loop0` on a stick written with dd or Linux Mint's USB image writer, and the install took the stick's EFI
partition again (20261224-2034, Lenovo E41-25). Ventoy was not affected (its ISO is a file on the stick's partition).

**An ISO file on the computer's own disk (#755).** Ventoy also boots an ISO file kept on an internal disk (a Windows
or data partition), and pc-init then finds the live system on that disk. Marking the whole disk at the end of the loop
chain made the internal SSD of a Dell Latitude 5490 "the LineageOS USB drive", with every partition greyed out and no
place left to install. Only a drive that leaves with the live system (removable, on USB or an SD card,
`is_removable_disk`) is now out whole, its EFI partition too; on the computer's own disk only the partition at the end of
the chain (`live_source.part`, the one holding the ISO file or the live folder) is the source. The disk itself still
shows as the live drive in the app, so formatting it, creating a partition in its free space and shrinking its
partitions stay refused.

**The live drive by its ISO, not its name (#574).** A stick that is reset or plugged in again comes back under another
name, while the loop devices of the live system still point at the old one. On the way along the loop chain pc-installd
reads the ISO 9660 primary volume descriptor (at 32 KiB) and keeps its volume name and creation time as the ISO's id.
Every listing then also marks as the source each disk that holds that same ISO, or any ISO with our volume name
(`LINEAGE_PC`, `build_iso.py`), whatever its name is now; the name from the loop chain still marks it too. And no ESP on
a disk written with an ISO image (any ISO, ours or another system's) is ever taken for the install's ESP: its EFI image
is sized to its own files and has no room for ours (`find_esp`).

**A full boot partition (#574).** Before anything is copied, a UEFI install mounts the ESP read-only and compares its
free space with what the loaders still need there (`find_efi_need`: shim, MokManager, GRUB and the key in
`EFI/LineageOS`, the same in `EFI/BOOT` when that is free or ours, each in whole clusters, less what our own earlier copy
takes, plus 1 MiB for the menus). A 100 MB Windows ESP can be that full: the install stops with `esp_full` instead of
failing with `esp_failed` after copying the whole system. A copy to the ESP that fails later with less than 1 MiB left
is `esp_full` too. An ESP that does not mount at that point is left to the boot step, as before.

**Which boot partition (#630).** `find_esp` takes only an ESP the firmware can read and the scan could mount: FAT
(`vfat`), measured read-only without failing, not on the live drive, not on a disk written with an ISO. Of those, the one
on the target's disk comes first; else the one the firmware starts (`boot_rank`: the first entry of `BootCurrent`, then
`BootOrder`, whose hard drive node names that partition, matched by partition number and GPT GUID or MBR id); else one
on an internal disk; else any other. An ESP on another disk than the install is normal on UEFI (a second disk added
next to the system's, with the ESP of the first one), and an "ESP" that is not FAT, such as a data partition with
GParted's boot flag on GPT, is no longer taken (it failed with `esp_failed` at the end of the install). A partition the
kernel already holds read-only somewhere is mounted read-only too and then remounted read-write (`mount_shared` in
`sysmount.c`): a second read-write mount of it fails with `EBUSY`. The other way round, a partition held read-write
(the ESP on `/mnt/vendor/pc-esp` while firmware updates are on) is mounted read-write and a bind remount makes only that
mount read-only, so the scans of the boot menu and the disks still see it (#781). The log names the boot partition and, when it fails, whether mounting
or copying failed and why.

## Secure Boot

The computer starts shim (signed by Microsoft, trusted by every Secure Boot firmware), shim starts our GRUB and
GRUB the kernel, both signed with the key of whoever built the ISO. shim trusts that key once it is enrolled as a
Machine Owner Key (MOK). The installer never assumes a key: it copies `ENROLL_THIS_KEY_IN_MOKMANAGER.der` from the
live source and compares that file with what shim trusts.

- **Already enrolled** (the live USB drive started with Secure Boot on, so the key was enrolled on this computer):
  nothing to do. pc-installd reads `MokListRT`, `MokListRT1`... (shim's runtime copy of its key list) and the
  firmware's `db`.
- **Not enrolled:** the app offers to prepare the key. `ENROLL_KEY` does what `mokutil --import` does: it writes
  `MokNew` (an X.509 `EFI_SIGNATURE_LIST` owned by shim, appended to a pending request) and `MokAuth` (SHA-256 of
  `MokNew` followed by the password in UTF-16LE) under shim's GUID `605dab50-e046-4300-abb6-3dd810dd8b23`. At the
  next start MokManager asks to enroll it: press a key, Enroll MOK, Continue, Yes, the password, Reboot. The
  password is eight random digits, because MokManager reads a US keyboard.
- **Without the app:** with Secure Boot on and the key missing, shim cannot verify GRUB and opens MokManager;
  choose "Enroll key from disk" and pick `ENROLL_THIS_KEY_IN_MOKMANAGER.der` (on the ESP in `EFI/LineageOS`, or on
  the live USB drive).

With Secure Boot off, shim starts GRUB without checking, so the same files work either way.

## Protocol (version 4)

Unix stream socket `/dev/socket/pc_installd` (0660 root:system); only uid 0 and 1000 are served, one client at
a time. The app starts the service with `ctl.start pc_installd`.

Every line is `WORD key=value key=value...\n`. Values are percent-encoded UTF-8: every byte outside
`[A-Za-z0-9._/:+,-]` is written as `%XX`, so values hold no spaces, `=` or newlines. A request gets zero or more
data lines, then `OK` or `ERR code=<error>`.

| Request | Data lines | Meaning |
|---|---|---|
| `INFO` | `INFO version=4 uefi= secure_boot= mok_enrolled= mok_queued= live= source= folder= kernel= initrd= system= stick_google_apps= installed= install_part= install_folder= install_system=image/folder install_version= install_build_utc=` | the live source (sizes in bytes; `stick_google_apps`: the image size of the Google apps add-on in `lineage-pc-addons/` on the live USB drive made for the source's build, 0 without one) or the running install; `mok_enrolled`: shim trusts the source's key, `mok_queued`: MokManager will ask for it (both 0 without a source or UEFI) |
| `LIST` | `PART name= disk= fs= label= size= free= esp= source= usable= reason= folders= max_file=` | one per partition or whole-disk file system; `reason` is an error code when `usable=0` |
| `INSPECT part= folder=` | `STATE system= data= old=<bytes>` | what the folder already holds |
| `CHECK part= folder= system=image/folder data=image/folder/keep data_size= encrypt=0/1 [addon_size=]` | `PLAN mode=install/update need= free= boot=uefi/bios esp=` | validates without writing; `need` is kernel, initrd, the system (`system=folder`: the extracted files, measured once from the source's image in whole 4 KiB blocks, as the compressed EROFS image is far smaller), the data (`image`: its size, a new `folder`: 2 GiB left free for it, `keep`: nothing), the add-on the install will lay in (`addon_size`) and a 256 MiB margin (#361) |
| `INSTALL` (same fields as `CHECK`, plus `keep_settings=0/1 carry0= ... carry6=` and `addon=` [+fd]) | `PROGRESS step=prepare/kernel/system/addon/data/boot/finish percent=0..100`, then `OK [addon=]` | validates again, then installs or updates; `keep_settings=1` with the blob in `carry0..carry6` (pieces of at most 160 bytes, joined in order, 1024 bytes in all) keeps the live session's settings (see "Keep the settings"); `addon=google-apps` lays that add-on into the new install's `addons/` (the descriptor sent with the line, or else the newest matching zip in `lineage-pc-addons/` of the live USB drive): it must be made for the build being installed (`wrong_base`; `addon_not_found` when the drive has none), counts in `need`, and never fails the install: `OK addon=added`, or `addon=<error>` when it was left out |
| `UNINSTALL part= folder=` | `PROGRESS step=prepare/remove/boot/finish percent=` | removes the install and its menu entries |
| `FIND_UPDATE` | `UPDATE source= version= build_utc= current_version= current_utc= newer=0/1 mok_enrolled= mok_queued=` | installed system: finds a live USB drive and makes it the source of the next `INSTALL` |
| `ENROLL_KEY` | `MOK password=<8 digits>` | queues the source's key for MokManager (`source_missing` without it, `efi_failed` when the variables cannot be written) |
| `PACKAGE_INFO` (+fd) | none: `OK type= version= name= description= flavor= build= current_build= current_flavor= kernel= initrd= system= overlay= size= developer=` | installed system: reads an update or patch file; the app also refuses an update of another flavor and a patch whose `build` is not `current_build` |
| `APPLY_PACKAGE locale=` (+fd [+fd...]) | `PROGRESS step= percent=`, then `OK reboot=1 [loaders=]` | stages the update (next boot) or applies the patch; `loaders` only when the package carried the `bootloader` member; the descriptors after an update's are the add-ons that go in with it, at most 6 (below) |
| `PATCHES` | `PATCH name= version= description= kernel= initrd= developer=` | the applied patches, in name order; `developer=1`: applied with the developer mode's key (see "Developer mode") |
| `PREVIOUS` | none: `OK bytes= running_previous=0/1` | installed system: what `DROP_PREVIOUS` would free now; `bytes=0` while the previous system is the one running (`running_previous=1`) |
| `DROP_PREVIOUS` | none: `OK freed=<bytes>` | deletes the previous systems (see "Free up space") and rewrites the install's entry in every menu; `previous_running` while the previous system runs |
| `REMOVE_PATCH name=` | none: `OK reboot=1` | deletes the patch (it stops at the next boot) and puts back `kernel.old`/`initrd.old.img` when it replaced them and no other patch did; `bad_request` for an unknown name |
| `DEVELOPER_MODE` | none: `OK enabled=0/1 fingerprint=` | installed system: whether patches signed with the person's own key are accepted, and the sha256 of that public key (empty when off) |
| `SET_DEVELOPER_KEY` (+fd) | none: `OK fingerprint=` | turns developer mode on (or changes the key) with the public key behind the descriptor: DER SubjectPublicKeyInfo or certificate, RSA of 2048 to 8192 bits, at most 16 KiB (`bad_key` otherwise); the app turns PEM into DER first |
| `REMOVE_DEVELOPER_KEY` | none: `OK reboot=0/1` | turns developer mode off: every patch applied with the key is removed (as `REMOVE_PATCH`), then the key; `reboot=1` when patches went |
| `ADDONS` | `ADDON name= title= version= size= bundled=` | the add-ons laid over the system at boot (`addons/*.img`), in name order; `bundled=1`: the installer wrote it (no json next to it, or `google`/`none`), so it cannot be removed here |
| `REMOVE_ADDON name=` | none: `OK reboot=1` | deletes the add-on (it stops at the next boot); `bad_request` for an unknown or bundled one |
| `BOOT_MENU` | `MENU menus= timeout= hide_menu= remember= remember_ok= text_size= text_size_ok= theme= theme_ok= options=`, then `ENTRY key= kind=lineage/other/copy title= id= part= folder= found= running= hidden= default= in_menu= copy= base= name= params= cmdline=` | the startup menu: `menus` counts the menu directories (0: no menu of ours), each install of the menus and each one found on a disk (`found=0`: its folder is gone, `in_menu=0`: it has no entry), then the other systems and the copies, in the order the person chose; `default=1` on what `grub.cfg` starts; `name`: the title the person gave it, `params`: the kernel parameters they added, `cmdline`: the install's own parameters, `base`: the install a copy starts from; `hide_menu=1`: only Esc shows the menu, `remember=1`: the last system started is the next default, `remember_ok=0`: a menu directory sits on a file system GRUB cannot write (only ext4 and vfat/ESP can), so no `grubenv` is kept and no `save_env` is written there; the page says remembering is unavailable |
| `SET_BOOT_MENU default= timeout= hide_menu=0/1 remember=0/1 text_size=0/16/24/32/40 theme=0/1 options=` | none | any of the fields (`options`: the person's own kernel options for every LineageOS start, spaces tidied, empty clears them, `bad_request` past 255 characters or with the characters `SET_BOOT_ENTRY` refuses; `text_size` 0: by the panel; `theme=0`: no gfxmenu theme, and with `text_size` 0 no gfxterm either, the plain console menu of before, while a chosen size still gets its font; written to `boot-menu.conf` as `theme=0`, absent means on; `remember_ok`, `text_size_ok` and `theme_ok` say whether the GRUBs on the ESPs can do it): the entry started by default (one with `in_menu=1`; it is shown again if hidden) and the seconds the menu waits (1 to 300); `bad_request` otherwise, `no_menu` without a menu |
| `HIDE_BOOT_ENTRY key= hidden=0/1` | none | hides an entry from every menu or shows it again; hiding the default entry drops that choice; `running_system` for the running install |
| `SET_BOOT_ENTRY key= name= params=` | none | the menu title and the extra kernel parameters of an entry (`name` of any entry, `params` of an install or a copy); an empty value clears it; printable text without quotes, `$`, backslash, backtick, braces, `;`, `|`, `&`, `<`, `>`, `#`, parentheses (`bad_request`) |
| `ADD_BOOT_COPY base= name= params=` | `OK key=copy-N` | a copy of the install entry `base` with its own title and parameters (`bad_request` unless `base` is an install in the menu); `menu_failed` when the table is full |
| `REMOVE_BOOT_COPY key=` | none | removes a copy; `bad_request` for any other entry |
| `SET_BOOT_ORDER key= to=` | none | moves the entry to position `to` (0 is first) of the menu; the whole order is kept |
| `SET_NEXT_BOOT key=` | none | "Restart to this system": rebuilds every menu (so each `grub.cfg` reads `next_entry` and each menu has its `grubenv`), then sets `next_entry=<key>` in every menu's `grubenv`; GRUB starts that entry at the next start only. `bad_request` for a key the menu does not show (hidden, or an install without an entry), `no_env` when a menu sits where GRUB cannot write `grubenv` (`remember_ok=0`), `no_menu`, `menu_failed`; the app restarts the computer after `OK` |
| `SET_BOOT_TRIES state=done/retry/keep` | none | the start check of the running install in every menu's `grubenv`: `done` ends the count (a start completed; `pc-installd --boot-done` sends it) and then writes the install's entry again with this build's variants (only logged when that fails), `retry` gives the new system two more starts, `keep` leaves the previous system starting without the message; `not_installed` in the live session, `menu_failed` when a menu cannot be written |
| `REMOVE_INSTALL id=` | `PROGRESS step=prepare/remove/boot/finish percent=` | removes the install with that id like `UNINSTALL`, found by its `install-<id>.id`; when its folder was not found, only its entries leave the menus. `running_system` for the running install, `not_installed` for an unknown id |

`(+fd)`: the package's file descriptor travels with the line (`SCM_RIGHTS`); pc-installd closes it after the
command. The four package commands are specified in `device/pc/pc_x86_64/docs/UPDATES.md`; pc-installd answers
errors with `ERR code=` like every other command (the app also accepts `ERROR code=`). `PACKAGE_INFO` and `APPLY_PACKAGE` also take an add-on zip (`addon.img` and `addon.json` stored without
compression, as `device/pc/pc_x86_64/addons/make_addon.py` writes it), told by its first bytes: `PACKAGE_INFO` answers
`OK type=addon name= description=<title> size=`, and `APPLY_PACKAGE` writes `addons/<NN>-<name>.img` (NN above every
existing one, or the same file when the name is already there) with a `.json` next to it (name, title, the optional `version` and `requires` of `addon.json`; `ADDONS` reports them, empty when there is none), then `OK reboot=1`. An add-on
is not signed: `bad_package` unless `addon.json` says format 1, Android 17, arch x86_64 and a name of `a-z0-9-`, and the
image is ext4; `bad_request` for the names `google` and `none`. Updates keep `addons/`.
The add-on `google-apps` (everything of the Google apps edition, Chrome and Google's WebView included, over the microG edition: Google Play services, Play Store, the Googlebook apps; it replaces the `chrome` and `webview` add-ons: installing it removes them, and they are refused with `addon_included` while it is in, `INCLUDED_IN_GOOGLE_APPS` in `addon.c` and `Updates.kt`; see the
device README) is the one case where the edition is not told by Phonesky: its image carries the folder
`product/etc/pc-addons/google-apps`, which `find_running_flavor` (and `Updates.findEdition`) read first as `microg`, so
the install keeps getting the microG update with the add-on on top. `APPLY_PACKAGE` refuses that add-on alone on a system
that already is the `gapps` edition (`wrong_flavor`).
An add-on can need another one: `addon.json` `"requires": ["<name>"]` (at most one name; a list that cannot be read, or
names more, is `bad_package`). The `gemini` add-on (Gemini and Magic Pointer, device README) requires `google-apps`.
`APPLY_PACKAGE` refuses it with `addon_requires` while `google-apps` is not in `addons/`; the `.json` next to the image
keeps `requires`, `ADDONS` reports it (`requires=`), and `REMOVE_ADDON` of `google-apps` removes every add-on that
requires it in the same call (the app's dialog names them, `Updates.findDependents`). System updates offers an add-on
whose `updates.json` entry has `"requires"` only once those add-ons are installed (`Updates.findAddonOffers`).
**Add-ons made for one build.** `google-apps` is made and published with every release, for that release's system
(`addon.json` `build`, the `ro.system.build.date.utc` it was made for; `BUILD_BOUND_ADDONS` in `Updates.kt`, `BUILD_BOUND`
in `addon.c`). `APPLY_PACKAGE` takes it only when the next start runs the build it was made for: over a running system
of another build it is `addon_other_build`, with an update waiting for the restart `update_pending`, and from the previous
system `previous_running` (`NEXT_BUILD_RULES`, `addon.c`; #790: the add-on of 20261230-1648 over a 20261227-2101 system
bootlooped). The first start setup (`AddonSetup.findAddon`) refuses it before the download, and System updates offers it only when made for the
running build (`CatalogAddon.isFor`). The first start setup of a 20261228-1403 install once took the add-on of
20261230-1648, and zygote died at every start (#687). An update of the microG edition with `google-apps` installed
brings the `google-apps` add-on of its own build in the same apply, like the Google apps edition's (`Updates.findRoute`
`kept`): without it the add-on of the build before stayed over the new system (#735). The update is offered once the
list has that add-on. pc-init also leaves out, at boot, an installed add-on made for another build that replaces files
of the system (device README, `is_foreign_layer`). `gemini`, `chrome` and `webview` only add files and go over any build.

**An update with its add-ons (the Google apps edition moving to microG, the microG edition keeping google-apps, and
the installed add-ons the list has newer).** `APPLY_PACKAGE` of an update takes more descriptors on the same write: the
add-on zips that go in with it (`job.addons`, `apply.h`; `check_update_addons`, `addon.c`), at most `UPDATE_ADDONS_MAX`
(6; more is `bad_request` before anything is read; pc-installd keeps one descriptor more than that, so too many are
refused, never cut). `google-apps` only with a microG update (`bad_request` otherwise), and only the one made for the
update's build: its `addon.json` `build` must equal the manifest's `build` (`wrong_base`; `make_addon.py --build`). The
other add-ons go over any build. Each name once (`bad_request`), never `chrome` or `webview` next to `google-apps`
(`addon_included`), and an add-on that requires another one only when that one is in `addons/` (`addon_requires`). With
`google-apps` among them the microG update is accepted on a `gapps` system. The room checked first is the update's plus
every add-on image. The add-ons are copied after the package was read to its end, as `addons/<NN>-<name>.img.tmp`,
which pc-init never reads, each in the place of the one it replaces; right after the system is staged every image is
renamed into place with its json (`commit_addons`; `google-apps` also removes the `chrome` and `webview` add-ons). The
add-ons that follow no build go first and `google-apps` last. If anything fails before that, the update's files and
the add-on copies are all deleted; if an add-on cannot be put in place, the staged system is removed too, so the
install keeps starting the old system, and an add-on made for the new build is never left over it (the ones already
renamed go over any build). The previous system (the Google apps edition) also gets
the add-on laid over it when GRUB falls back to it: the add-on is the same set of Google apps with microG hidden, so it
still starts.
`PACKAGE_INFO` reads the
whole package to check every hash and writes nothing; its `size` is what the package writes (images
decompressed, kernel, initrd). `APPLY_PACKAGE` checks the room first (`no_room`) and reports the steps
`prepare`, `kernel`, `system`, `boot`, `finish`. The room is the free space of the partition that holds the
install folder, not Android's `/data`. On `no_room` a `ROOM disk=<partition> free=<bytes> need=<bytes>
old=<bytes>` line comes before the `ERR`: the app names the disk and how much is missing, and when `old` (the
previous system, `system.old.img` or `system.old/`) covers the gap it offers `DROP_PREVIOUS`, which deletes it
(with the kernel and initrd kept for it, as "Free up space" does), refreshes the boot menus and answers
`OK freed=<bytes>`; the app then sends the same file again.

Loaders kept: when a package carries the `bootloader` member, `APPLY_PACKAGE` also keeps it in `<install>/boot/`
(only the latest copy). `LOADERS` answers `OK loaders_kept=0|1`; the update screen enables "Reinstall startup
menu" only when it is 1. `REINSTALL_LOADERS` puts that copy on every ESP with our menu through the same checks
(same key only, our folders only, backup and rollback in `EFI/LineageOS/backup/`), rewrites every `grub.cfg`
and answers `OK loaders=updated|same|not_ours|other_key|bad|failed`, or `ERR code=no_loaders` when no copy is kept.

### Add-ons from other apps

The first start setup (the SetupWizard page of the microG edition) installs the Google apps add-on through this app,
with the same download and `APPLY_PACKAGE` as System updates > Add-ons. Both entry points need the signature permission
`org.lineageos.pcinstaller.permission.MANAGE_ADDONS` (`signature|privileged`; the caller declares `<uses-permission>`
and is platform-signed).

**Status** (`AddonStatusProvider`): `contentResolver.call(Uri.parse("content://org.lineageos.pcinstaller.addons"),
"status", "google-apps", null)` returns a Bundle:

| Key | Values |
| --- | --- |
| `edition` | `gapps` (Google apps edition: the page is not shown), `microg`, `none` |
| `state` | `active` (laid over the running system), `pending` (installed, waits for a restart), `absent` |

The page shows only when `edition` is `microg` and `state` is `absent`. The call blocks up to a few seconds (it asks
pc-installd); make it off the main thread. Any other method returns null.

**Install** (`AddonInstallActivity`): `startActivityForResult(Intent("org.lineageos.pcinstaller.action.INSTALL_ADDON")
.setPackage("org.lineageos.pcinstaller").putExtra("name", "google-apps"), ...)`. The page reads the add-on from
`updates.json` (title, description and size in the app's language), offers "Install" and "Not now", shows the download
(speed, time left) and the install steps, and ends with "Restart now" and "Restart later". Results:

| Result | When |
| --- | --- |
| `RESULT_OK` | installed and waiting for a restart ("Restart later" or Back after the install); "Restart now" restarts right away |
| `RESULT_CANCELED`, no extra | "Not now" or Back before anything failed (a started download stops, its partial file stays for a later try) |
| `RESULT_CANCELED`, extra `error` | `offline` (list or download unreachable), `no_room`, `not_found` (no such add-on in the list), `wrong_flavor` (an edition the add-on is not for, such as `gapps`), `io` (anything else) |

After a failure the page stays open with the message and "Install" tries again; the result is sent when the person
leaves it.

### Restart to Windows

The power menu (and Settings) can offer "Restart to Windows": the computer restarts and GRUB starts Windows once; the
starts after that go back to the usual entry. It is the startup menu page's "Restart to this system" for the Windows
entry, reachable without opening System updates.

- **Where the system learns that Windows is there**: every rebuild of a `grub.cfg` whose menu shows a Windows entry
  (`--class windows`: the EFI `bootmgfw.efi` or, for BIOS, `bootmgr`/`ntldr`; renamed entries keep the class) and whose
  GRUB can write `grubenv` adds `androidboot.pc.windows=<other-key>` to every LineageOS entry (`find_windows_key`,
  `build_windows_options` in `grubcfg.c`, `add_windows_option` in `menus.c`). Android reads it as `ro.boot.pc.windows`.
  A hidden Windows entry, a menu on NTFS, or an old GRUB without `save_env` gives no property. It is not written to
  `boot-menu.conf` and does not show among the person's kernel options.
- **When it appears**: from the first start after a rebuild with this code. An OTA's own install writes `grub.cfg` with
  the old build's pc-installd; the first start of the new build rewrites the running install's entry
  (`pc-installd --boot-done`), so the property is there from the second start on. Any startup menu change rebuilds too.
- **The restart** (`RestartToWindowsActivity`): `startActivity(Intent("org.lineageos.pcinstaller.action.RESTART_TO_WINDOWS")
  .setPackage("org.lineageos.pcinstaller"))`, for platform-signed callers that declare
  `org.lineageos.pcinstaller.permission.RESTART_TO_WINDOWS` (`signature|privileged`; SystemUI does not hold `REBOOT`).
  In HSUM start it as the current user (`startActivityAsUser(intent, UserHandle.CURRENT)`). A translucent dialog asks "Restart to Windows?", then `SET_NEXT_BOOT
  key=<ro.boot.pc.windows>` and `PowerManager.reboot`. Errors stay in the dialog (`no_env`, `bad_request` when the entry
  was hidden since the start, `daemon_unreachable`). Without the property the activity closes at once, so callers show
  the item only when `ro.boot.pc.windows` is not empty.
- Several Windows entries (two disks): the first one in menu order. The others stay on the startup menu page.

### Firmware updates

System updates > **Firmware** (`FirmwareActivity`, opened from the Firmware card of the updates page) updates the
firmware of the computer and its devices with upstream fwupd's binder daemon, which the device tree builds into vendor
(device README, "Firmware updates"). The card shows only when `/vendor/bin/fwupd-binder` exists.

- **Off by default.** The page's switch sets `persist.sys.pc.firmware`. `pc-installd.rc` then runs
  `pc-installd --mount-esp /mnt/vendor/pc-esp`, which mounts the ESP the running install starts from read-write
  (`find_running_esp` in `disks.c`: `find_esp`'s choice for the running install's partition, found from the partition
  tables and `BootCurrent`/`BootOrder` without mounting any other partition; nothing in the live session), and starts
  `vendor.fwupd` once that ran. Turning the switch off stops the daemon and runs `pc-installd --umount-esp`.
- **The page** (`FirmwareScreen.kt`, `FirmwareViewModel`, `FirmwareRepository`; pure parts in `core/.../Firmware.kt`):
  the devices fwupd can update (updates first, the most urgent first), "Check for updates" (the app downloads the LVFS
  signature from the `lvfs` remote's addresses; when its checksum is the remote's `checksumSig` the metadata did not
  change and nothing else happens, as in fwupd's own client, since fwupd refuses metadata that is not newer; otherwise
  it downloads the metadata and hands both to `updateMetadata`), and the history of installed updates. A failed
  download says to check the internet connection; metadata fwupd refuses gets its own message, and both write the
  real reason (the exception, or fwupd's error code and text) to logcat with the tag `PcFirmware` (#797). The app talks to `org.freedesktop.fwupd.IFwupd/default` through the Java stubs of
  `external/fwupd`'s `aidl_interface` (`org.freedesktop.fwupd-V1-java`); fwupd accepts the system uid of any user
  (fork commit "binder: also authorize the Android system uid").
- **Every update asks first**: a dialog with the download size, the release notes and what happens after it (the
  computer restarts, keep the device connected, ...). Before it, the battery check (`FirmwarePower`): on battery an
  update that restarts the computer or that the device marks as needing power asks for the charger, and any other
  waits below 30%. Then the app downloads the cabinet file (https only, 512 MiB at most) and calls `install` with it;
  fwupd checks it against the signed metadata. Progress and the device's requests ("unplug and plug it back") come
  through an `IFwupdEventListener`. An update that finishes at the next start offers "Restart now".

### Developer mode: test patches signed with your own key

For contributors who build a fix and want to try it on their own hardware before sending it (#582). Off by default.
The project's key keeps working exactly as before, with or without the mode.

- **Turning it on**: System updates > Developer mode > Turn on. The app warns first, then asks for your **public** key
  file (PEM or DER; a private key is refused and never stored). pc-installd keeps it as
  `<install folder>/developer-key.der` (mode 0600 where the file system keeps modes; only pc-installd writes it). The
  card shows the key's fingerprint.
- **What it accepts**: `PACKAGE_INFO`/`APPLY_PACKAGE` verify `manifest.sig` with the project's certificate first, and
  only when that fails with your key. A package accepted with your key must be a **patch** without the `bootloader`
  member (an update or a loaders bundle signed with it is `bad_signature`), and its manifest may not carry the `developer_signed` key, which pc-installd writes itself into
  `patches/NAME.json`. Everything else is checked as for an official patch (the `build` it was made for, sizes,
  sha256 of every member). The patch screen and the patch list say "Test patch signed with your key".
- **Turning it off**: Developer mode > Turn off removes every patch applied with your key, then the key. Restart to
  get the system back as it was. Patches signed by the project stay.
- **Kernel patches**: with Secure Boot on, a kernel must be signed with the key enrolled in MokManager, so a
  contributor's kernel patch only starts with Secure Boot off. Overlay patches (apps, libraries, HALs) work either
  way.

Signing a patch with your own key, on the computer where you build (device tree, `iso/make_update.py`):

```sh
# Once: a key pair in a folder only you can read; the private key never leaves this computer.
device/pc/pc_x86_64/iso/make_update.py keygen ~/.pc-dev-key
# The patch, made for the build installed on the test computer (--base: that build's system image).
device/pc/pc_x86_64/iso/make_update.py patch out/my-fix.tar --name my-fix --description "My fix" \
    --base system.img --file system/vendor/bin/hw/android.hardware.health-service.pc \
    --sign-key ~/.pc-dev-key/developer.key
```

Copy `~/.pc-dev-key/developer.pub.pem` to the test computer, turn developer mode on with it, then open
`out/my-fix.tar` in System updates. The fingerprint on the card is the one `keygen` printed
(`openssl pkey -pubin -in developer.pub.pem -outform DER | sha256sum`). Without `make_update.py`, any RSA key works:
the signature is `openssl dgst -sha256 -sign developer.key -out manifest.sig manifest.json` over the exact bytes of
`manifest.json` (format in `device/pc/pc_x86_64/docs/UPDATES.md`).

### Errors

`bad_request`, `bad_folder`, `unknown_partition`, `source_missing`, `source_partition`, `no_esp`,
`no_boot_room`, `fs_unsupported`, `bitlocker`, `encrypted`, `lvm`, `raid`, `fs_images_only`, `file_too_large`,
`no_space`, `data_too_small`, `data_exists`, `no_data_to_keep`, `mount_failed` (ntfs, exfat and bitlocker: the Windows
hint), `mount_failed_generic` (any other file system), `copy_failed`, `data_failed`,
`esp_failed`, `esp_full` (the ESP has no room for the loaders), `efi_failed`, `boot_failed`, `menu_failed`, `no_loaders`, `io_error`, `not_installed`, `running_system`, `previous_running`,
`no_update_source`, `no_menu`, and for the package commands `bad_package`, `bad_signature`, `no_certificate`, `bad_key` (developer mode),
`wrong_flavor`, `wrong_base`, `no_room`, `io`, and for add-ons `addon_included`, `addon_requires`, `addon_other_build`
(a build-bound add-on made for another build), `update_pending` (a build-bound add-on while an update waits for the restart) and `addon_not_found` (`INSTALL addon=` without a
descriptor and no such zip on the USB drive). The app adds `google_apps_offline` and `google_apps_missing` (the
install's Google apps choice: the online list cannot be reached, or has no add-on for this build), `daemon_unreachable`, `file_unreadable` (the
picked file cannot be opened), `network` and `catalog_unreadable` (the online list), `download_failed` and
`download_damaged` (size or sha256 not the list's), and for the disk work through pc-disksd `disk_busy` (the disk is
the live drive, in use, or protected), `disk_not_empty`, `format_disk_failed`, `esp_no_space`, `partition_failed`
(a partition in free space could not be made, or the space changed), and for shrinking a partition `shrink_failed`,
`shrink_no_room`, `shrink_mounted`, `ntfs_hibernated` and `ntfs_dirty`. Each has a one or two sentence text in
`res/values*/strings.xml`.

### Keep the settings

A live session boots straight to the desktop with sane defaults, so the person's choices (time zone, language,
keyboard, dark mode, Wi-Fi) are made there. With "Keep the settings from this session" on, the new install's first
start finds them and its setup does not ask again. The app reads them from the running session
(`SessionSettings.kt`, platform APIs) and sends them in the `INSTALL` line (`carry0..carry6`, `keep_settings=1`);
`Carry` (core) builds the blob and splits it in pieces so that no field is longer than the line allows.

`misc/pc-setup/carry.conf`, `key=value` lines:

| Key | Value |
|---|---|
| `time_zone` | the zone id, `America/Sao_Paulo` |
| `locales` | BCP-47 tags, comma separated, first is the main language |
| `keyboard_layouts` | layout descriptors the person chose for the physical keyboards, comma separated; empty when none (a keyboard on automatic is not carried) |
| `night_mode` | `0` automatic, `1` light, `2` dark |
| `time_24h` | `0` 12 hours, `1` 24 hours, empty when the clock follows the language |
| `source` | `live` |

pc-installd (root) validates the blob (at most 1024 bytes, no NUL, every line `key=value` with a key of `[a-z_]`, no
control characters in the value; a blob that is not valid is dropped, never half kept) and, after the data is made,
writes under the new data: `misc/pc-setup/carry.conf` (0600, uid and gid 1000, folders 0770 system:system made as
needed) and, when the session has one and it is at most 1 MiB, the Wi-Fi store `/data/misc/apexdata/com.android.wifi/
WifiConfigStore.xml` as `misc/apexdata/com.android.wifi/WifiConfigStore.xml` (0600, 1010:1010). A data image is
mounted read-write for it (`mount_image_rw`) and unmounted; a `userdata/` folder is written as it is; existing data
(an update, `data=keep`) is never written. Any failure here only logs: the install goes on and the first start asks
as usual.

## Tests

```sh
make -C installd test          # 177 C tests (fake sysfs/dev/efivars machine) + socket and cmdline tests (Python)
core/run_tests.sh              # 44 JUnit tests of the app core, with external/kotlinc and JUnit from prebuilts
python3 -m unittest discover -s tests   # UI strings: every language has the same keys, placeholders, no em dash
tools/typecheck.sh             # compiles core + Compose UI against the prebuilts (needs a previous build's out/)
tools/bios_boot_test.sh        # boots GRUB for BIOS written by biosboot.c in QEMU/SeaBIOS (three disk layouts)
```

The C tests use `mke2fs`, `mkfs.vfat`, `sgdisk`, `sfdisk` and `grub2-script-check` (every generated menu goes
through GRUB's own parser) from the host when present and skip otherwise. The BIOS boot code was also booted
in QEMU/SeaBIOS from an MBR gap, a GPT gap and a GPT BIOS boot partition: GRUB found `/pc-grub/grub.cfg` each
time. In Soong: `PcInstallerCoreTests` (`java_test_host`, `atest`-able).

## Build integration

- local manifest: `<project path="packages/apps/PcInstaller" name="android_packages_apps_PcInstaller" remote="pc" revision="lineage-24.0" />`
- `device.mk`: `PRODUCT_PACKAGES += PcInstaller pc-installd`
- `BoardConfig.mk`: `SYSTEM_EXT_PRIVATE_SEPOLICY_DIRS += packages/apps/PcInstaller/installd/sepolicy/private`
- Firmware updates: `external/fwupd` in the local manifest (the app links `org.freedesktop.fwupd-V1-java`); the daemon,
  its init script and VINTF fragments come from the device tree (`firmware/`)
- `pc-installd` links BoringSSL's `libcrypto` (OpenSSL's `-lcrypto` on the host) and loads the platform's
  `libzstd.so` with `dlopen`: external/zstd's `Android.bp` does not make the library visible to this package
- the device tree's `iso/build_iso.py` puts `grubx64.efi`, `shimx64.efi`, `mmx64.efi`,
  `ENROLL_THIS_KEY_IN_MOKMANAGER.der`, `grub-pc/` and `install-live.id` on the ISO

## Limits

- **SELinux.** `pc_installd` is enforcing (`installd/sepolicy/private/pc_installd.te`). The disks are
  `pc_disk_block_device` (device tree), the EFI variables `pc_efivarfs` (pc-init mounts efivarfs), and what it mounts
  is labeled (`context=` or `defcontext=pc_install_file`, `src/sysops_linux.c`). Mounting labeledfs, dac_override,
  setfcap and writing and relabeling system and vendor files in an install folder are AOSP neverallows for a core
  domain: the domain carries the `pc_system_installer` attribute of our system/sepolicy fork, which excepts it.
- **LVM and RAID.** Android has no LVM or md tools to assemble the volumes, so their members are listed with
  the reason instead of being offered.

## Screenshots

Taken in QEMU/KVM at 1920x1080 from the live ISO.

![Installer, first page.](docs/screenshots/14-installer.png)

Installer, first page.

## License

Apache License 2.0, see [LICENSE](LICENSE). Copyright 2026 Mateus Seiboth. Third-party code keeps its own
license (see Credits).

## Credits

- [LineageOS](https://lineageos.org) ([GitHub](https://github.com/LineageOS)): the base system and build this is part of.
- [Android Open Source Project](https://source.android.com): the platform, its APIs and build system.
- [BlissOS](https://blissos.org) ([GitHub](https://github.com/BlissOS)) and the [Android-Generic Project](https://github.com/android-generic): the approach to running Android on PCs that this project follows. Its installer, [aaropa](https://github.com/BlissOS/bootable_aaropa), inspired the install layout (no code is shared).
- [Android-x86](https://www.android-x86.org): the original Android-on-PC work, including installing into a folder and booting through GRUB. Its `newinstaller` defined the folder install this follows.
- [GRUB](https://www.gnu.org/software/grub/): the boot loader the installer sets up.
- [shim](https://github.com/rhboot/shim) and its MokManager (Fedora's Microsoft-signed build): Secure Boot with the builder's own key.
- [mokutil](https://github.com/lcp/mokutil): the reference for the `MokNew`/`MokAuth` format `ENROLL_KEY` writes.
- Icon: capybara artwork by Mateus Seiboth (art/installer-capybara.png).

Thanks to everyone behind these projects. Files taken from them keep their original licenses and copyright notices.
