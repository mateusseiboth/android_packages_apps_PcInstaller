/*
 * The GRUB menu. Every install owns one entry block (finding its folder by its id file); a menu
 * directory keeps one block per install and grub.cfg is rebuilt from all of them plus the other
 * systems found on the computer. The base kernel arguments match kernel_cmdline() in
 * device/pc/pc_x86_64/iso/build_iso.py (tests/test_daemon.py).
 */
#pragma once
#include <stddef.h>

struct entry_params {
	const char *folder;
	const char *id;    /* GRUB and pc-init find the folder by <folder>/install-<id>.id */
	const char *title; /* where the install lives: partition label or name */
	int previous;      /* PREVIOUS_* flags: what an update or a kernel patch kept */
};

#define PREVIOUS_SYSTEM 1 /* system.old (or a staged update that makes the system system.old) */
#define PREVIOUS_KERNEL 2 /* kernel.old: the previous system starts with its own kernel */
#define PREVIOUS_INITRD 4 /* initrd.old.img */

/*
 * The start check, like ChromeOS's slot tries: after an update GRUB counts the starts of the new system in grubenv
 * (lineage_<id>_tries) and Android ends the count once a start completes (pc-installd --boot-done, run by init on
 * sys.boot_completed). Two starts that never completed make the menu start the previous system by itself. Only menus
 * whose GRUB can write grubenv count (menu_target.can_remember); elsewhere nothing changes.
 *   unset   nothing to check (no update since the last good start)
 *   0       armed by an update; the next start of the install's entry makes it 1, the one after 2
 *   2       the previous system starts by default, with a message; picking the install's entry tries it again
 *   keep    the person chose to keep the previous system (no message)
 * The install's entry passes the count as androidboot.pc.tries, the previous system's as androidboot.pc.fallback.
 */
#define TRIES_ARMED "0"
#define TRIES_FAILED "2"
#define TRIES_KEEP "keep"
#define PREVIOUS_KEY_SUFFIX "-previous" /* lineage-<id>-previous, in the submenu lineage-<id>-more */
#define KSU_KEY_SUFFIX "-noksu"         /* lineage-<id>-noksu, the entry without KernelSU in the same submenu */

enum other_kind {
	OTHER_EFI,         /* chainload an EFI loader on an ESP */
	OTHER_BOOT_SECTOR, /* BIOS: chainload a partition's boot sector (Windows) */
	OTHER_CONFIGFILE,  /* BIOS: read another Linux's GRUB menu */
};

struct other_system {
	char title[96];
	char uuid[40];    /* file system holding the loader, for search --fs-uuid */
	char loader[160]; /* path of the loader or menu on it */
	enum other_kind kind;
};

struct menu_params {
	const char *const *entries; /* install entry blocks, in menu order */
	int count;
	const char *others;         /* entry blocks of the other systems */
	const char *default_id;     /* install whose entry starts by default */
	int is_efi;
};

/* Every entry the boot menu screen can choose or hide has a GRUB id: lineage-<install id>, or other-<16 hex>
 * for another system (from its file system and loader, so it stays the same across rebuilds). */
#define MENU_KEY_MAX 32
#define DEFAULT_TIMEOUT 5

#define TWEAK_TITLE_MAX 96
#define TWEAK_PARAMS_MAX 160

/* What the person changed in one entry: its menu title, extra kernel arguments, or (a copy) the install
 * entry it is a copy of. Empty fields leave the entry as the install wrote it. */
struct entry_tweak {
	char key[MENU_KEY_MAX];
	char title[TWEAK_TITLE_MAX];
	char params[TWEAK_PARAMS_MAX];
	char base[MENU_KEY_MAX]; /* lineage-<id> of the install a copy starts from; empty on a plain tweak */
};

/* What the person chose for the menu (boot-menu.conf, menus.h). */
struct menu_choice {
	const char *default_key; /* a whole menu id; it wins over menu_params.default_id */
	int timeout;             /* seconds */
	int is_hidden;           /* timeout_style=hidden: the menu shows only on Esc or Shift */
	int is_remembered;       /* the entry started last is the default of the next start */
	const char *menu_dir;    /* where the menu keeps grubenv (EFI/LineageOS or pc-grub); NULL: GRUB cannot write it */
	int font_px;             /* UEFI: text drawn by gfxterm with the font of this size built into GRUB; 0: console */
	int has_theme;           /* with the font: the theme built into GRUB for that size draws the menu */
	const char *const *checked_ids; /* installs whose starts are counted (TWEAK_TRIES), with menu_dir */
	int checked_count;
	int has_sleep;           /* the GRUB has sleep: the start check's message stays a few seconds */
};

/* Titles and kernel arguments the person types go into grub.cfg: printable only, nothing GRUB would parse. */
int is_valid_entry_title(const char *text);
int is_valid_entry_params(const char *text);

/* The person's own kernel options (boot-menu.conf options=, the startup menu page): every LineageOS entry that has an
 * id gets them, that is an install's own entry and its previous system (and the copies made from it); safe graphics,
 * NVIDIA and debug start as they are. An entry's own params= come after them. */
#define BOOT_OPTIONS_MAX 256
int is_valid_boot_options(const char *text);
/* text (an install's entry blocks) with options after the kernel arguments of each block whose id is lineage-*.
 * 0, or -1 when cap is too small. */
int build_optioned_entry(char *out, size_t cap, const char *text, const char *options);
/* Options typed into grub.cfg by hand (pc-installd rewrites it on every update): the arguments on the kernel line of
 * the block with --id key in menu that the same block of entry (as pc-installd wrote it) lacks. Each one that is not
 * in known (the entry's own params) nor already in options, and is safe, is appended to options while it fits. */
void find_hand_options(const char *menu, const char *entry, const char *key, const char *known, char *options,
		       size_t cap);

#define TWEAK_REMEMBER 1u /* lines that save the entry's id as the next default */
#define TWEAK_TRIES 2u    /* an install's own entry (not a copy): the start check's count (TRIES_*) */

/* The first entry block of text with the tweak applied (title, arguments after the kernel path), and the lines
 * of TWEAK_* in lines. as_key replaces its id (a copy); keep_rest copies what follows the first block (a submenu)
 * as it is, else it is left out. Each returns 0, or -1 when cap is too small. */
int build_tweaked_entry(char *out, size_t cap, const char *text, const struct entry_tweak *t, const char *as_key,
			unsigned lines, int keep_rest);
/* lineage_<id>_tries: the grubenv variable of the start check. */
void build_tries_name(char *out, size_t cap, const char *id);
/* An install's entry block that offers the previous system with its own id (entries written since the start check). */
int has_previous_entry(const char *text, const char *id);

void build_install_key(char *out, size_t cap, const char *id);
void build_other_key(char *out, size_t cap, const struct other_system *o);
void build_kernel_cmdline(char *out, size_t cap, const char *folder, const char *extra);
void build_id_file(char *out, size_t cap, const char *folder, const char *id);
/* Each returns 0, or -1 when cap is too small. */
int build_install_entry(char *out, size_t cap, const struct entry_params *p);
int build_other_entry(char *out, size_t cap, const struct other_system *o);
/* The same entry with --id <key>, so the menu can start it by default. */
int build_keyed_other_entry(char *out, size_t cap, const struct other_system *o, const char *key);
/* default lineage-<default_id>, timeout DEFAULT_TIMEOUT */
int build_menu(char *out, size_t cap, const struct menu_params *m);
int build_chosen_menu(char *out, size_t cap, const struct menu_params *m, const struct menu_choice *c);
