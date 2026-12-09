/*
 * The loaders on the ESP, refreshed from the files an update or patch carries (role "bootloader", a ustar of
 * BOOT_BUNDLE_FILES): shim, MokManager and our signed GRUB replace the ones the install put there, so an old
 * install gets the GRUB the new menus need. Only EFI/LineageOS (and EFI/BOOT when it holds our loader) is
 * touched, each file by a write to NAME.tmp and a rename, with the file it replaces kept in
 * EFI/LineageOS/backup/. Nothing of another system is read or written.
 */
#pragma once

#define BOOT_BUNDLE_FILE_COUNT 4
#define BOOT_BACKUP_DIR "backup"

/* Names inside the bundle: shim, MokManager, GRUB and the builder's certificate (the last one is only compared). */
extern const char *const BOOT_BUNDLE_FILES[BOOT_BUNDLE_FILE_COUNT];

enum boot_refresh {
	BOOT_REFRESH_UPDATED,   /* at least one file replaced */
	BOOT_REFRESH_SAME,      /* the ESP already has these files */
	BOOT_REFRESH_NOT_OURS,  /* no EFI/LineageOS with our GRUB: left alone */
	BOOT_REFRESH_OTHER_KEY, /* the bundle is signed for another key than the one enrolled here: left alone */
	BOOT_REFRESH_BAD,       /* a bundle file is missing or is not a signed x86-64 EFI program */
	BOOT_REFRESH_FAILED,    /* a write failed; what was replaced is back as it was */
};

/* Reads a ustar from fd into dir: only the BOOT_BUNDLE_FILES names, each at most 16 MiB. -1 otherwise. */
int extract_boot_bundle(int fd, const char *dir);
/* The copy kept in the install folder (<install>/boot), so the loaders can be put back later. Only the latest. */
#define BOOT_KEPT_DIR "boot"
/* Copies a valid bundle (signed x86-64 programs and the certificate) to keep_dir, replacing the copy there only
 * once the new one is complete. -1 when the bundle is not valid or a write failed (the old copy stays). */
int keep_boot_bundle(const char *bundle_dir, const char *keep_dir);
/* 1 when keep_dir holds a complete, valid bundle. */
int is_boot_bundle_kept(const char *keep_dir);
/* bundle_dir holds the files of BOOT_BUNDLE_FILES. */
enum boot_refresh refresh_bootloader(const char *esp, const char *bundle_dir);
const char *find_refresh_name(enum boot_refresh r);

/* What the GRUB on the ESP can do, read from its binary (the module and font names it carries). */
#define GRUB_CAP_ENV 1u /* load_env/save_env: remembering the last choice */
#define GRUB_CAP_FONT_BASE 2u /* bit (GRUB_CAP_FONT_BASE << i) set: font size GRUB_FONT_SIZES[i] is built in */
#define GRUB_CAP_THEME (GRUB_CAP_FONT_BASE << 4) /* the gfxmenu theme (theme/pc-<px>.txt and its pictures) */
#define GRUB_CAP_SLEEP (GRUB_CAP_FONT_BASE << 5) /* sleep: the start check's message stays on screen (grubcfg.h) */
#define GRUB_FONT_COUNT 4
extern const int GRUB_FONT_SIZES[GRUB_FONT_COUNT];
/* The memdisk path of a size's font, e.g. fonts/pc-32.pf2 */
void build_font_path(char *out, unsigned long cap, int px);
/* The memdisk path of a size's theme, e.g. theme/pc-32.txt */
void build_theme_path(char *out, unsigned long cap, int px);
/* menu_dir is EFI/LineageOS on a mounted ESP. Every GRUB firmware may start from this ESP (ours in
 * EFI/LineageOS and in EFI/BOOT) must have the capability; no GRUB found: 0. */
unsigned read_grub_caps(const char *menu_dir);
