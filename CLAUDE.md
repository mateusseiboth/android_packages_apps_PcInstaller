# PcInstaller: notes for agents

- Never run `m`/`lunch`/soong here to test: use the host tests (README, "Tests"). `tools/typecheck.sh`
  compiles the Compose UI without a build; keep JVMs at -Xmx1.5g or less.
- TDD: test first (`installd/tests/test_*.c` with `check.h`, `core/tests/*Test.kt`), see it fail, then code.
- The daemon's privileged calls go through `sys_ops`/`sys_env` (`installd/src/sysops.h`); host tests use the
  fake machine in `installd/tests/fakesys.h` (mounts are symlinks to `mnt-<dev>` dirs).
- Tables over if/else: commands (`server.c` HANDLERS), steps (`install.c` STEPS), file system rules
  (`plan.c` FS_RULES), signatures (`fsprobe.c`). Names start with an English verb or prefix.
- UI text: pt-BR in `res/values-pt`, English in `res/values`; what happened and what to do, one or two
  sentences, no em dash, no design explanations (`tests/test_strings.py` checks parity and dashes).
- GRUB menus: every install owns `entries/<id>.cfg` in every menu directory (`bootmenu.c`, `menus.c`); never write
  a whole grub.cfg for one install. Tests run menus through `grub2-script-check`; `tools/bios_boot_test.sh` boots
  the BIOS code in QEMU (128 MiB).
- The startup menu page's choices (default entry, timeout, hidden entries) live in `boot-menu.conf` in every menu
  directory and `rebuild_menu` applies them on every rebuild (also `menu=`/`remember=` lines, `title=`/`params=`/`copy=` per entry key, `order=` and `options=`, the person's own kernel options on every install's own and previous-system entry; copies are `copy-N` blocks cut from their install's entry, remembered default is a 1024-byte `grubenv` next to grub.cfg, created by `rebuild_menu_for` only on ext4/vfat; `save_env` is guarded by `-f`); never write `set default=`/`set timeout=` elsewhere.
  `grub.cfg` ends with `# pc-installd sum <hash>`; options typed into grub.cfg by hand are NOT imported (that
  import put pc.previous=1 on the normal entry and broke boots).
  Entry ids: `lineage-<id>`, `other-<hash>` (`grubcfg.c`). The running install's partition is scanned read-write
  (`scan_machine_with`): the kernel refuses a second read-only mount of it.
- Secure Boot (README, "Secure Boot"): never assume a key; the `.der` always comes from the live source (each
  builder signs with their own). EFI/BOOT is ours only when it holds our GRUB, never because BOOTX64.EFI is shim.
  Randomness goes through `sys_ops.fill_random` so tests stay deterministic.
- Protocol changes: update `installd/src/server.c`, `core/.../InstallerClient.kt` and the README table together.
- The ESP's loaders (`bootfiles.c`): refreshed only from a package's `bootloader` member, never any other way; what
  the GRUB there can do (save_env, fonts, theme) is read from its binary, so `grub.cfg` never uses a command the GRUB
  lacks. New menu features check `read_grub_caps`, not a version.
- Start check (`grubcfg.h`, README "The start check"): GRUB counts an updated install's starts in `grubenv`
  (`lineage_<id>_tries`), `pc-installd --boot-done` ends the count after `sys.boot_completed`, two failed starts boot
  `lineage-<id>-more>lineage-<id>-previous`. `grubenv` is edited only through `grubenv.c` (in place, never removed
  while counts are in it); only menus with `can_remember` count; `sleep` only with `GRUB_CAP_SLEEP`.
- Kept loaders: the last `bootloader` member stays in `<install>/boot/` (`keep_boot_bundle`); `REINSTALL_LOADERS` reapplies it through `refresh_bootloader`, never another way.
- GRUB for BIOS next to UEFI (#237, README): a UEFI install adds it only through `BIOS_NEXT_TO_UEFI_RULES`
  (`install.c`); it never fails the install and never touches another system's boot code or a used gap.
- Commits: no AI attribution lines.
- Disks (`DiskPreparation`, core): formatting an empty disk and creating an ESP go through pc-disksd only (`DisksClient`);
  the app re-reads the disks right before writing and refuses a disk that is not empty or is the live drive. Never write a
  partition table from the app or from pc-installd for this.
- Keep the settings: INSTALL's `keep_settings`/`carry0..6` are validated in `installd/src/carry.c`; writing them never
  fails an install (log only). The keys of `carry.conf` are a contract with the first-start setup (README, "Keep the settings").
- A live drive is never a target: `ensure_source` (server.c) retries a failed look, `disks.c` marks any partition with
  `lineage/install-live.id`. Do not cache a failed look again.
- Welcome tour (`src/.../tour/`, README "Welcome tour"): its components are off in the manifest and turned on only
  in the live session through `LauncherEntry.ALIASES`; its strings exist in all five `values*` folders.
