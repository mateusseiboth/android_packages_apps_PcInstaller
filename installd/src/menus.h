/*
 * A menu directory (EFI/LineageOS on an ESP, or pc-grub on a partition for BIOS): one entry file per
 * install in entries/<id>.cfg, and grub.cfg rebuilt from all of them. Every install registers its
 * entry in every menu directory on the computer, so whichever GRUB starts lists every install.
 */
#pragma once
#include <stddef.h>

#include "grubcfg.h"

#define MAX_HIDDEN 32
#define MAX_TIMEOUT 300
#define MAX_TWEAKS 24
#define MAX_ORDER 128

/* What the person chose on the boot menu screen. Each menu directory keeps it in boot-menu.conf and
 * grub.cfg is rebuilt from it every time, so installs, updates and removals never undo it. */
struct menu_settings {
	int timeout;                    /* seconds */
	char default_key[MENU_KEY_MAX]; /* empty: the install written last */
	char hidden[MAX_HIDDEN][MENU_KEY_MAX];
	int hidden_count;
	int is_hidden_menu;   /* the menu shows only on Esc or Shift; the timeout still counts */
	int is_remembered;    /* the last entry started is the default of the next start */
	int text_size;        /* UEFI menu text in pixels (16, 24, 32 or 40); 0: by the panel's size */
	int is_theme_off;     /* theme=0: no gfxmenu theme; with the size on auto that is the plain console menu again */
	struct entry_tweak tweaks[MAX_TWEAKS]; /* renamed entries, extra kernel arguments, copies */
	int tweak_count;
	char order[MAX_ORDER][MENU_KEY_MAX]; /* the menu order the person chose; entries not listed follow, as before */
	int order_count;
	char options[BOOT_OPTIONS_MAX]; /* the person's own kernel options for every LineageOS start (grubcfg.h) */
};

/* An install's entry as its file in entries/ holds it. */
struct menu_install {
	char id[64];
	char title[96];
	char folder[128];
	char cmdline[400]; /* the kernel arguments of its first entry, as the install wrote them */
};

int save_menu_entry(const char *dir, const char *id, const char *entry);
/* A missing entry is not an error. */
int remove_menu_entry(const char *dir, const char *id);
int count_menu_entries(const char *dir);
/* default_id: the install just written; NULL keeps the menu's current default when it is still there, else
 * the first entry. A default chosen in boot-menu.conf wins over both; hidden entries are left out. */
int rebuild_menu(const char *dir, const char *others, const char *default_id, int is_efi);
/* can_remember 0: the file system under dir is one GRUB cannot write to, so no grubenv and no save_env lines. */
int rebuild_menu_for(const char *dir, const char *others, const char *default_id, int is_efi, int can_remember);
/* What a menu directory is written for: the file system under it and the GRUB that starts it. */
struct menu_target {
	int is_efi;
	int can_remember;  /* 0: the file system is one GRUB cannot write to, or the GRUB has no save_env */
	unsigned caps;     /* GRUB_CAP_* of the GRUB on the ESP (bootfiles.h); ignored for BIOS */
	int display_size;  /* short side of the panel in pixels, 0 when unknown (display.h) */
};
/* Before writing, a grub.cfg changed by hand since pc-installd wrote it (its last line, "# pc-installd sum <hash>",
 * no longer matches; or a grub.cfg from before that line) gives its extra kernel options on the installs' own entries
 * to boot-menu.conf options=, once: the grub.cfg written next carries them and a matching sum. */
int rebuild_menu_with(const char *dir, const char *others, const char *default_id, const struct menu_target *t);
/* Whether GRUB can save the last choice on this file system type (see fsprobe.h): ext4 and vfat only. */
int is_env_fs(const char *fs);

/* The defaults (timeout 5, nothing hidden) and -1 when dir has no boot-menu.conf. */
int read_menu_settings(const char *dir, struct menu_settings *out);
int save_menu_settings(const char *dir, const struct menu_settings *s);
int is_valid_menu_key(const char *key);
int is_hidden_entry(const struct menu_settings *s, const char *key);
/* Hiding the default entry drops the choice; choosing a hidden entry shows it again. */
void apply_hidden_entry(struct menu_settings *s, const char *key, int hidden);
void apply_default_entry(struct menu_settings *s, const char *key);
/* Where an entry sits in the chosen order (an entry without a place comes after those with one). */
int find_order_index(const struct menu_settings *s, const char *key);
/* keys: every entry in its current order; key moves to position to (clamped) and the whole list is kept. */
void apply_entry_move(struct menu_settings *s, const char *const *keys, int count, const char *key, int to);
/* The tweak of an entry (NULL without one). */
const struct entry_tweak *find_entry_tweak(const struct menu_settings *s, const char *key);
/* Sets what is not NULL (empty clears it); a tweak left empty goes away. -1 when the table is full. */
int apply_entry_tweak(struct menu_settings *s, const char *key, const char *title, const char *params);
/* The person's own kernel options, with the spaces tidied (empty clears them). -1 when they are not valid
 * (is_valid_boot_options), and the settings stay as they were. */
int apply_boot_options(struct menu_settings *s, const char *text);
/* A copy of the install entry base: the key it gets (copy-N) is written to key. -1 when the table is full. */
int apply_entry_copy(struct menu_settings *s, const char *base, const char *title, const char *params, char *key,
		     size_t cap);
/* The copy goes away with its tweak, its hidden mark and the default choice. */
void drop_entry_copy(struct menu_settings *s, const char *key);
int is_entry_copy(const struct menu_settings *s, const char *key);
/* The entries in entries/, in menu order. */
int list_menu_installs(const char *dir, struct menu_install *out, int max);
/* The id grub.cfg starts by default (set default=), empty without one. */
void read_menu_default(const char *dir, char *out, size_t cap);
