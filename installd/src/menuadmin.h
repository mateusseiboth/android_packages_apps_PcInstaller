/*
 * The boot menu screen of System updates (BOOT_MENU, SET_BOOT_MENU, HIDE_BOOT_ENTRY, REMOVE_INSTALL): every
 * entry the menus show, where each LineageOS install lives on the disks, and the person's choices, which
 * pc-installd keeps in boot-menu.conf next to each grub.cfg (menus.h).
 */
#pragma once
#include "bootmenu.h"
#include "model.h"
#include "source.h"
#include "sysops.h"

#define MAX_BOOT_ENTRIES (MAX_MENU_INSTALLS + 2 * MAX_OTHERS + MAX_TWEAKS)

struct menu_admin {
	const struct sys_env *env;
	const struct sys_ops *ops;
	const struct partition *parts;
	int count;
	const struct running_install *running; /* NULL in the live session */
	const struct partition *running_part;  /* its partition */
};

struct boot_entry {
	char key[MENU_KEY_MAX]; /* the entry's GRUB id */
	int is_install;         /* else another system */
	char title[96];
	char id[64];            /* an install's id */
	char part[32];          /* where its install-<id>.id was found; empty when not found */
	char folder[128];
	int is_running, is_hidden, is_default;
	int is_in_menu; /* an install found on a disk may have lost its entry */
	int is_copy;    /* added by the person: a copy of the install entry base */
	char base[MENU_KEY_MAX];
	char name[TWEAK_TITLE_MAX];     /* the title the person gave it; empty: title */
	char params[TWEAK_PARAMS_MAX];  /* the kernel arguments the person added */
	char cmdline[400];              /* the install's own kernel arguments (a copy: its base's) */
};

struct boot_menu {
	struct machine_scan scan;
	struct menu_settings settings;
	struct boot_entry entries[MAX_BOOT_ENTRIES];
	int count;
};

/* -1 when the computer has no menu of ours (out still lists the installs found on the disks). */
int read_boot_menu(const struct menu_admin *a, struct boot_menu *out);
const struct boot_entry *find_boot_entry(const struct boot_menu *m, const char *key);
