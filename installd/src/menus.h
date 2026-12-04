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

/* What the person chose on the boot menu screen. Each menu directory keeps it in boot-menu.conf and
 * grub.cfg is rebuilt from it every time, so installs, updates and removals never undo it. */
struct menu_settings {
	int timeout;                    /* seconds */
	char default_key[MENU_KEY_MAX]; /* empty: the install written last */
	char hidden[MAX_HIDDEN][MENU_KEY_MAX];
	int hidden_count;
};

/* An install's entry as its file in entries/ holds it. */
struct menu_install {
	char id[64];
	char title[96];
	char folder[128];
};

int save_menu_entry(const char *dir, const char *id, const char *entry);
/* A missing entry is not an error. */
int remove_menu_entry(const char *dir, const char *id);
int count_menu_entries(const char *dir);
/* default_id: the install just written; NULL keeps the menu's current default when it is still there, else
 * the first entry. A default chosen in boot-menu.conf wins over both; hidden entries are left out. */
int rebuild_menu(const char *dir, const char *others, const char *default_id, int is_efi);

/* The defaults (timeout 5, nothing hidden) and -1 when dir has no boot-menu.conf. */
int read_menu_settings(const char *dir, struct menu_settings *out);
int save_menu_settings(const char *dir, const struct menu_settings *s);
int is_valid_menu_key(const char *key);
int is_hidden_entry(const struct menu_settings *s, const char *key);
/* Hiding the default entry drops the choice; choosing a hidden entry shows it again. */
void apply_hidden_entry(struct menu_settings *s, const char *key, int hidden);
void apply_default_entry(struct menu_settings *s, const char *key);
/* The entries in entries/, in menu order. */
int list_menu_installs(const char *dir, struct menu_install *out, int max);
/* The id grub.cfg starts by default (set default=), empty without one. */
void read_menu_default(const char *dir, char *out, size_t cap);
