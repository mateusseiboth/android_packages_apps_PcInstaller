/*
 * The computer's GRUB menus. A scan finds every menu directory we keep (EFI/LineageOS on an ESP,
 * pc-grub on a partition for BIOS) and every other system GRUB can start; an install adds its entry
 * to all of them, a removal takes it out and deletes a menu left without installs.
 */
#pragma once
#include "bootfiles.h"
#include "menus.h"
#include "model.h"
#include "others.h"
#include "sysops.h"

#define MAX_MENU_PLACES 16

struct menu_place {
	const struct partition *part;
	int is_efi;
	unsigned caps; /* GRUB_CAP_* of the GRUB on this ESP, read by the scan (0: not read, or no GRUB of ours) */
};

struct machine_scan {
	struct menu_place places[MAX_MENU_PLACES];
	int place_count;
	struct other_system efi[MAX_OTHERS];
	int efi_count;
	struct other_system bios[MAX_OTHERS];
	int bios_count;
	/* The first boot-menu.conf found: a menu directory without one (a new ESP) gets it when written. */
	struct menu_settings settings;
	int has_settings;
};

#define MAX_MENU_INSTALLS 64

/* What the menus hold, for the boot menu screen. */
struct menu_reading {
	struct menu_install installs[MAX_MENU_INSTALLS]; /* every entry of every menu, once */
	int install_count;
	char default_key[MENU_KEY_MAX]; /* what the first menu starts by default */
	struct menu_settings settings;  /* the scan's, or the defaults */
};

/* The menu directory inside a partition: EFI/LineageOS or pc-grub. */
const char *find_menu_dir(int is_efi);
void scan_machine(const struct sys_env *env, const struct sys_ops *ops, const struct partition *parts, int count,
		  struct machine_scan *out);
/* The same, plus the BIOS menu on writable: the running install's partition, which the kernel will not mount
 * read-only a second time (NULL in the live session). */
void scan_machine_with(const struct sys_env *env, const struct sys_ops *ops, const struct partition *parts, int count,
		       const struct partition *writable, struct machine_scan *out);
void add_menu_place(struct machine_scan *s, const struct partition *part, int is_efi);
/* The entry of the install whose folder (named folder on place, mounted at dir) holds install-<id>.id,
 * built from what that folder holds, in every menu of the scan. */
int apply_install_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			const struct partition *place, const char *folder, const char *dir, const char *id);
int apply_menu_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     const char *id, const char *entry);
/* The start check (grubcfg.h): sets lineage_<id>_tries to value (NULL removes it) in the grubenv of every menu of the
 * scan that keeps one; a menu without grubenv is left as it is. TRIES_ARMED after an update, NULL after a start that
 * completed, TRIES_KEEP when the person keeps the previous system. -1 when a menu could not be mounted or written. */
int apply_install_tries(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			const char *id, const char *value);
/* "Restart to": the menu entry key GRUB starts at the next start only (next_entry, emptied by GRUB as it reads it),
 * in the grubenv of every menu of the scan that keeps one. -1 when a menu could not be mounted or written. */
int apply_next_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     const char *key);
/* A menu left without installs is removed, with the GRUB we put next to it. */
int drop_menu_entry(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		    const char *id);
int count_efi_menus(const struct machine_scan *s);
/* Saves settings in every menu of the scan and rebuilds each grub.cfg with them. */
int apply_menu_settings(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
			const struct menu_settings *settings);
int read_menu_places(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     struct menu_reading *out);
/* Refreshes the loaders of every ESP of the scan that holds our menu from bundle_dir (bootfiles.h). Returns the
 * most telling outcome: failed, then updated, then a refusal, then same; -1 when no ESP is in the scan. */
int apply_bootloader(const struct sys_env *env, const struct sys_ops *ops, const struct machine_scan *s,
		     const char *bundle_dir, enum boot_refresh *result);
